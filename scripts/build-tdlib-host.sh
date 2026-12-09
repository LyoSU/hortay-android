#!/usr/bin/env bash
#
# Build TDLib from the third_party/td submodule, with the OpenSSL pinned in
# scripts/tdlib-version.txt, and install it into :libtdlib. The one TDLib build: local
# development, CI (.github/actions/setup-tdlib) and F-Droid (scripts/fdroid/dev.lyo.hortay.yml)
# all run it. scripts/bump-tdlib.sh moves both pins.
#
#   ANDROID_NDK_HOME=/path/to/ndk/27.2.12479018 ./scripts/build-tdlib-host.sh
#
# The submodule is initialised if it is empty. OpenSSL comes from OPENSSL_SRC, a git checkout
# (F-Droid passes its OpenSSL srclib), or is cloned at the pinned tag. Either way the commit
# must be OPENSSL_SHA from the pin, and the build reads it through `git archive`, so both get
# the same files as OpenSSL's release tarball. Nothing else is downloaded.
#
# Needs (Debian/Ubuntu): build-essential cmake ninja-build gperf perl default-jdk-headless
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
NDK_VERSION="$(pin ANDROID_NDK_VERSION)"
OPENSSL_VERSION="$(pin OPENSSL_VERSION)"
OPENSSL_SHA="$(pin OPENSSL_SHA)"
ABIS="${ABIS:-$(pin ABIS)}"
[ -n "$NDK_VERSION" ] && [ -n "$OPENSSL_VERSION" ] && [ -n "$OPENSSL_SHA" ] \
  || die "incomplete pin in $PIN"
# The commit the superproject records for the submodule, not whatever it has checked out.
# Read from the index, which equals HEAD on a plain checkout and holds the new commit right
# after scripts/bump-tdlib.sh (it stages the gitlink before anything is committed).
TDLIB_SHA="$(git -C "$ROOT" rev-parse :third_party/td 2>/dev/null)" \
  || die "third_party/td is not a submodule of this checkout"

NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [ -z "$NDK" ] && [ -n "${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}" ]; then
  NDK="${ANDROID_HOME:-$ANDROID_SDK_ROOT}/ndk/$NDK_VERSION"
fi
[ -d "$NDK/toolchains/llvm" ] || die "Android NDK $NDK_VERSION not found (set ANDROID_NDK_HOME)"

mkdir -p "$WORK"

# ---------------------------------------------------------------------------
# TDLib source: the submodule, at the commit the superproject records.
TD_SRC="$ROOT/third_party/td"
if [ ! -e "$TD_SRC/.git" ]; then
  log "Fetching the third_party/td submodule"
  git -C "$ROOT" submodule update --init --depth 1 third_party/td
fi
head_sha="$(git -C "$TD_SRC" rev-parse HEAD)"
[ "$head_sha" = "$TDLIB_SHA" ] \
  || die "third_party/td is at $head_sha, the checkout records $TDLIB_SHA (git submodule update)"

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
# The copy also builds the source tree put next to it here instead of downloading a tarball.
OPENSSL_DIR="$WORK/openssl-$OPENSSL_VERSION"
openssl_done=1
for ABI in $ABIS; do [ -d "$OPENSSL_DIR/$ABI" ] || openssl_done=0; done
if [ "$openssl_done" = 0 ]; then
  rm -rf "$OPENSSL_DIR"
  OPENSSL_SRC="${OPENSSL_SRC:-}"
  if [ -z "$OPENSSL_SRC" ]; then
    OPENSSL_SRC="$ROOT/build/tdlib-host/openssl"
    if [ "$(git -C "$OPENSSL_SRC" rev-parse HEAD 2>/dev/null)" != "$OPENSSL_SHA" ]; then
      log "Cloning OpenSSL $OPENSSL_VERSION"
      rm -rf "$OPENSSL_SRC"
      git clone --quiet --depth 1 --branch "$OPENSSL_VERSION" \
        https://github.com/openssl/openssl.git "$OPENSSL_SRC"
    fi
  fi
  openssl_head="$(git -C "$OPENSSL_SRC" rev-parse HEAD)"
  [ "$openssl_head" = "$OPENSSL_SHA" ] \
    || die "OpenSSL source is at $openssl_head, the pin is $OPENSSL_SHA ($OPENSSL_VERSION)"
  log "Building $OPENSSL_VERSION ($OPENSSL_SHA)"
  # The directory upstream's script would get from GitHub's tarball of the tag.
  OPENSSL_TREE="$ANDROID_DIR/openssl-$OPENSSL_VERSION"
  rm -rf "$OPENSSL_TREE"; mkdir -p "$OPENSSL_TREE"
  git -C "$OPENSSL_SRC" archive --format=tar HEAD | tar -x -C "$OPENSSL_TREE"
  abi_loop='^for ABI in arm64-v8a armeabi-v7a x86_64 x86 ; do$'
  grep -q "$abi_loop" "$ANDROID_DIR/build-openssl.sh" \
    || die "build-openssl.sh changed upstream: ABI loop not found"
  # Upstream downloads, unpacks and deletes the tarball in these six lines; drop them where
  # they come before it enters the source tree (the same rm at the end is its cleanup).
  cat > "$WORK/openssl-fetch-lines" <<'LINES'
echo "Downloading OpenSSL sources..."
rm -f $OPENSSL_VERSION.tar.gz || exit 1
$WGET https://github.com/openssl/openssl/archive/refs/tags/$OPENSSL_VERSION.tar.gz || exit 1
rm -rf ./openssl-$OPENSSL_VERSION || exit 1
tar xzf $OPENSSL_VERSION.tar.gz || exit 1
rm $OPENSSL_VERSION.tar.gz || exit 1
LINES
  # Upstream's check-environment.sh insists on php (and javadoc, unzip, wget/curl), which an
  # OpenSSL build never runs; F-Droid's buildserver image has no php, so sourcing it failed
  # there. The copy sets the two variables the OpenSSL script reads from it instead.
  env_line='source ./check-environment.sh || exit 1'
  grep -qxF "$env_line" "$ANDROID_DIR/build-openssl.sh" \
    || die "build-openssl.sh changed upstream: check-environment.sh line not found"
  env_inline='case "$OSTYPE" in linux*) OS_NAME=linux; HOST_ARCH=linux-x86_64 ;; darwin*) OS_NAME=mac; HOST_ARCH=darwin-x86_64 ;; *) echo "Error: Linux or macOS only."; exit 1 ;; esac'
  awk 'NR == FNR { drop[$0] = 1; next }
       !entered && ($0 in drop) { next }
       { print }
       $0 == "cd openssl-$OPENSSL_VERSION" { entered = 1 }' \
    "$WORK/openssl-fetch-lines" "$ANDROID_DIR/build-openssl.sh" \
    | sed "s/$abi_loop/for ABI in $ABIS ; do/" \
    | ENV_LINE="$env_line" ENV_INLINE="$env_inline" awk '$0 == ENVIRON["ENV_LINE"] { print ENVIRON["ENV_INLINE"]; next } { print }' \
    > "$ANDROID_DIR/build-openssl-abis.sh"
  [ "$(wc -l < "$ANDROID_DIR/build-openssl-abis.sh")" -eq \
    "$(( $(wc -l < "$ANDROID_DIR/build-openssl.sh") - 6 ))" ] \
    && ! grep -qE 'WGET|tar xzf' "$ANDROID_DIR/build-openssl-abis.sh" \
    || die "build-openssl.sh changed upstream: its OpenSSL download is not the one expected"
  chmod +x "$ANDROID_DIR/build-openssl-abis.sh"
  ( cd "$ANDROID_DIR" && ./build-openssl-abis.sh "$SDK" "$NDK_VERSION" "$OPENSSL_DIR" "$OPENSSL_VERSION" )
fi

# ---------------------------------------------------------------------------
# TDLib — upstream build-tdlib.sh, reworked to build the ABIs in parallel.
log "Building TDLib"
cp "$ROOT/scripts/build-tdlib-parallel.sh" "$ANDROID_DIR/build-tdlib-parallel.sh"
chmod +x "$ANDROID_DIR/build-tdlib-parallel.sh"
( cd "$ANDROID_DIR" && ABIS="$ABIS" ./build-tdlib-parallel.sh "$SDK" "$NDK_VERSION" "$OPENSSL_DIR" c++_static )

ZIP="$ANDROID_DIR/tdlib/tdlib.zip"
[ -f "$ZIP" ] || die "tdlib.zip missing after the build"

# ---------------------------------------------------------------------------
# Install into :libtdlib.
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
