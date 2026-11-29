#!/usr/bin/env bash
#
# Build the pinned TDLib (scripts/tdlib-version.txt) on the HOST — no Docker — and install it
# into :libtdlib, exactly where scripts/update-tdlib.sh puts it. For build servers that compile
# everything from source and can't run containers: F-Droid (scripts/fdroid/dev.lyo.hortay.yml)
# and anyone reproducing a release.
#
#   ANDROID_NDK_HOME=/path/to/ndk/27.2.12479018 ./scripts/build-tdlib-host.sh [TD_SOURCE_DIR]
#
# TD_SOURCE_DIR: a TDLib checkout (F-Droid passes its `tdlib` srclib). Without it the script
# clones tdlib/td and checks out the pinned commit. A checkout at another commit is refused.
#
# Needs (Debian/Ubuntu): build-essential cmake ninja-build gperf php-cli perl default-jdk-headless
# git unzip curl. Linux x86_64 or macOS — the NDK ships no other host toolchains.
# Takes ~30-60 min: OpenSSL, then TDLib, for each ABI in the pin (arm64-v8a).
#
# Reproducible: release CI (setup-tdlib) and F-Droid both build with this script, and F-Droid
# compares its APK with ours byte for byte. TDLib embeds __FILE__ paths and OpenSSL a build
# date, so the build always runs from the same absolute directory (NATIVE_ROOT, never under
# the checkout) with SOURCE_DATE_EPOCH set to the TDLib commit time.
set -euo pipefail

ROOT="$(cd "$(dirname -- "${BASH_SOURCE[0]}")/.." >/dev/null && pwd -P)"
PIN="$ROOT/scripts/tdlib-version.txt"
NATIVE_ROOT="/tmp/hortay-native"
WORK="$NATIVE_ROOT/tdlib"

log() { printf '\033[1;34m==>\033[0m %s\n' "$*"; }
die() { printf '\033[1;31m==> error:\033[0m %s\n' "$*" >&2; exit 1; }

pin() { sed -n "s/^$1=//p" "$PIN" | head -n1; }
TDLIB_SHA="$(pin TDLIB_SHA)"
NDK_VERSION="$(pin ANDROID_NDK_VERSION)"
OPENSSL_VERSION="${OPENSSL_VERSION:-$(pin OPENSSL_VERSION)}"
ABIS="${ABIS:-$(pin ABIS)}"
[ -n "$TDLIB_SHA" ] && [ -n "$NDK_VERSION" ] || die "incomplete pin in $PIN"

NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [ -z "$NDK" ] && [ -n "${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}" ]; then
  NDK="${ANDROID_HOME:-$ANDROID_SDK_ROOT}/ndk/$NDK_VERSION"
fi
[ -d "$NDK/toolchains/llvm" ] || die "Android NDK $NDK_VERSION not found (set ANDROID_NDK_HOME)"

mkdir -p "$WORK"

# ---------------------------------------------------------------------------
# TDLib source at the pinned commit.
TD_SRC="${1:-}"
if [ -z "$TD_SRC" ]; then
  TD_SRC="$ROOT/build/tdlib-host/td"   # kept across runs: a full clone is slow
  if [ ! -d "$TD_SRC/.git" ]; then
    log "Cloning tdlib/td"
    git clone --quiet https://github.com/tdlib/td.git "$TD_SRC"
  fi
  git -C "$TD_SRC" fetch --quiet origin "$TDLIB_SHA" 2>/dev/null || true
  git -C "$TD_SRC" checkout --quiet --force "$TDLIB_SHA"
fi
TD_SRC="$(cd "$TD_SRC" && pwd -P)"
[ -d "$TD_SRC/.git" ] || die "$TD_SRC is not a git checkout (TDLib embeds its commit hash)"
head_sha="$(git -C "$TD_SRC" rev-parse HEAD)"
[ "$head_sha" = "$TDLIB_SHA" ] || die "TDLib checkout is at $head_sha, pin is $TDLIB_SHA"

# A clean tree at the fixed path: a local clone is quick, leaves out any earlier in-place
# build output, and keeps .git for TDLib's GitCommitHash.
export SOURCE_DATE_EPOCH
SOURCE_DATE_EPOCH="$(git -C "$TD_SRC" log -1 --format=%ct "$TDLIB_SHA")"
rm -rf "$WORK/td"
git clone --quiet --no-checkout "$TD_SRC" "$WORK/td"
git -C "$WORK/td" checkout --quiet --detach "$TDLIB_SHA"
TD_SRC="$WORK/td"
log "TDLib $TDLIB_SHA · NDK $NDK_VERSION · $OPENSSL_VERSION · ABIs: $ABIS · built in $TD_SRC"

# The upstream helpers want an SDK-shaped dir: <sdk>/ndk/<version> (and optionally
# <sdk>/cmake/3.22.1). Point a throwaway one at the real NDK; cmake comes from PATH.
SDK="$WORK/sdk"
mkdir -p "$SDK/ndk"
ln -sfn "$NDK" "$SDK/ndk/$NDK_VERSION"

ANDROID_DIR="$TD_SRC/example/android"
[ -f "$ANDROID_DIR/build-openssl.sh" ] || die "$ANDROID_DIR/build-openssl.sh missing — not a TDLib checkout?"

# ---------------------------------------------------------------------------
# OpenSSL (static, per ABI) via TDLib's own script. Upstream hardcodes all four Android ABIs;
# a copy limited to $ABIS saves three full OpenSSL builds (hours on a slow build server).
OPENSSL_DIR="$WORK/openssl-$OPENSSL_VERSION"
openssl_done=1
for ABI in $ABIS; do [ -d "$OPENSSL_DIR/$ABI" ] || openssl_done=0; done
if [ "$openssl_done" = 0 ]; then
  rm -rf "$OPENSSL_DIR"
  log "Building $OPENSSL_VERSION"
  abi_loop='^for ABI in arm64-v8a armeabi-v7a x86_64 x86 ; do$'
  grep -q "$abi_loop" "$ANDROID_DIR/build-openssl.sh" \
    || die "build-openssl.sh changed upstream: ABI loop not found"
  sed "s/$abi_loop/for ABI in $ABIS ; do/" "$ANDROID_DIR/build-openssl.sh" \
    > "$ANDROID_DIR/build-openssl-abis.sh"
  chmod +x "$ANDROID_DIR/build-openssl-abis.sh"
  ( cd "$ANDROID_DIR" && ./build-openssl-abis.sh "$SDK" "$NDK_VERSION" "$OPENSSL_DIR" "$OPENSSL_VERSION" )
fi

# ---------------------------------------------------------------------------
# TDLib — the same parallel per-ABI script the Docker builder runs.
log "Building TDLib"
cp "$ROOT/scripts/tdlib-builder/build-tdlib-parallel.sh" "$ANDROID_DIR/build-tdlib-parallel.sh"
chmod +x "$ANDROID_DIR/build-tdlib-parallel.sh"
( cd "$ANDROID_DIR" && ABIS="$ABIS" ./build-tdlib-parallel.sh "$SDK" "$NDK_VERSION" "$OPENSSL_DIR" c++_static )

ZIP="$ANDROID_DIR/tdlib/tdlib.zip"
[ -f "$ZIP" ] || die "tdlib.zip missing after the build"

# ---------------------------------------------------------------------------
# Install into :libtdlib (same layout as scripts/update-tdlib.sh).
EXTRACT="$WORK/extracted"
rm -rf "$EXTRACT"; mkdir -p "$EXTRACT"
unzip -qq "$ZIP" -d "$EXTRACT"
JAVA_DST="$ROOT/libtdlib/src/main/java/org/drinkless/tdlib"
LIBS_DST="$ROOT/libtdlib/src/main/jniLibs"
mkdir -p "$JAVA_DST"
cp -f "$EXTRACT/tdlib/java/org/drinkless/tdlib/TdApi.java" "$JAVA_DST/TdApi.java"
cp -f "$EXTRACT/tdlib/java/org/drinkless/tdlib/Client.java" "$JAVA_DST/Client.java"
rm -rf "$LIBS_DST"/*/
for ABI in $ABIS; do
  [ -d "$EXTRACT/tdlib/libs/$ABI" ] || die "ABI $ABI missing from the build output"
  mkdir -p "$LIBS_DST/$ABI"
  cp -f "$EXTRACT/tdlib/libs/$ABI"/*.so "$LIBS_DST/$ABI/"
done
log "Installed TDLib into libtdlib/ (pin unchanged)."
