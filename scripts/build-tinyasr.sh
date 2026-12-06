#!/usr/bin/env bash
# tinyasr (on-device speech recognition, GPL-3.0-or-later, zero crates) as a static library for
# :libasr. The JNI wrapper in libasr/src/main/cpp links it into libhortayasr.so.
#
# Output (all gitignored):
#   libasr/src/main/cpp/lib-arm64-v8a/libtinyasr.a
#   libasr/src/main/cpp/include/tinyasr.h
#
# Source: the third_party/tinyasr git submodule, pinned in scripts/tinyasr-version.txt. An empty
# submodule is initialised here WITHOUT models/ and web/ (~470 MB of speech packs and prebuilt
# wasm the build never reads; the app downloads packs on demand): a sparse, blob-filtered fetch
# of exactly the gitlink commit, then absorbed into .git/modules like any `git submodule update`.
# A full checkout (F-Droid, `git submodule update --init`) works the same. The crate has no
# dependencies, so the build runs with --offline and touches no network.
#
# Toolchain: the Rust version in scripts/tinyasr-version.txt (RUST_TOOLCHAIN). The archive's
# bytes depend on it, and F-Droid's reproducible-build check compares libhortayasr.so with the
# release's, so a different rustc is an error (TINYASR_ALLOW_TOOLCHAIN_MISMATCH=1 overrides it
# for a local, non-release build). With rustup the pinned toolchain is used even when it isn't
# the default.
#
# CPU features: do NOT pass -C target-cpu / target-feature. tinyasr picks its i8mm / dotprod
# kernels at run time (getauxval(AT_HWCAP/HWCAP2) in src/kernels.rs) and falls back to plain
# NEON; a compile-time +i8mm would SIGILL on pre-ARMv8.6 phones, the same trap libvpx's RTCD
# note in build-ffmpeg.sh describes.
#
# Requires: git, Rust RUST_TOOLCHAIN with the aarch64-linux-android std
# (`rustup toolchain install <RUST_TOOLCHAIN> --profile minimal --target aarch64-linux-android`;
# a Homebrew rustc has host std only), and the Android NDK (sdkmanager "ndk;27.2.12479018").
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SUB=third_party/tinyasr
SRC="$ROOT/$SUB"
PIN="$ROOT/scripts/tinyasr-version.txt"

pin() { sed -n "s/^$1=//p" "$PIN" | head -1; }
TINYASR_COMMIT="$(pin TINYASR_COMMIT)"
RUST_TOOLCHAIN="$(pin RUST_TOOLCHAIN)"
TARGET="$(pin RUST_TARGET)"
API="$(pin ANDROID_API)"
[ -n "$TINYASR_COMMIT" ] && [ -n "$RUST_TOOLCHAIN" ] && [ -n "$TARGET" ] && [ -n "$API" ] \
  || { echo "ERROR: $PIN is missing TINYASR_COMMIT / RUST_TOOLCHAIN / RUST_TARGET / ANDROID_API"; exit 1; }

# The gitlink (index, so an uncommitted bump counts too) must agree with the version file.
if git -C "$ROOT" rev-parse --git-dir >/dev/null 2>&1; then
  GITLINK="$(git -C "$ROOT" ls-files -s -- "$SUB" | awk '$1 == "160000" { print $2 }')"
  [ -n "$GITLINK" ] || { echo "ERROR: $SUB is not a submodule of this checkout"; exit 1; }
  [ "$GITLINK" = "$TINYASR_COMMIT" ] || {
    echo "ERROR: the $SUB submodule points at $GITLINK but $PIN says $TINYASR_COMMIT — move both together"
    exit 1
  }
fi

find_ndk() {
  if [ -n "${ANDROID_NDK_HOME:-}" ] && [ -d "$ANDROID_NDK_HOME" ]; then echo "$ANDROID_NDK_HOME"; return; fi
  local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/homebrew/share/android-commandlinetools}}"
  if [ -d "$sdk/ndk" ]; then ls -d "$sdk"/ndk/* 2>/dev/null | sort -V | tail -1; return; fi
}
NDK="$(find_ndk)"
[ -n "$NDK" ] && [ -d "$NDK" ] || { echo "ERROR: Android NDK not found. Install: sdkmanager \"ndk;$(pin ANDROID_NDK_VERSION)\""; exit 1; }
case "$(uname -s)" in Darwin) HOST_TAG=darwin-x86_64 ;; Linux) HOST_TAG=linux-x86_64 ;; *) echo "unsupported host"; exit 1 ;; esac
TOOL="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin"
[ -x "$TOOL/clang" ] || { echo "ERROR: NDK toolchain missing at $TOOL"; exit 1; }

# --- Rust toolchain: absolute rustc / cargo of the pinned version. RUSTC is exported so cargo
# never falls back to another rustc on PATH (a Homebrew one ahead of rustup's proxies). ---
pick_rust() {
  local rustup tc v
  rustup="$(command -v rustup || true)"
  for d in "${CARGO_HOME:-$HOME/.cargo}/bin" /opt/homebrew/opt/rustup/bin; do
    [ -n "$rustup" ] || { [ -x "$d/rustup" ] && rustup="$d/rustup"; }
  done
  if [ -n "$rustup" ]; then
    for tc in "$RUST_TOOLCHAIN" stable; do
      v="$("$rustup" run "$tc" rustc -V 2>/dev/null || true)"
      if [[ "$v" == "rustc $RUST_TOOLCHAIN "* ]]; then
        RUSTC="$("$rustup" which --toolchain "$tc" rustc)"
        CARGO_BIN="$("$rustup" which --toolchain "$tc" cargo)"
        return
      fi
    done
  fi
  RUSTC="$(command -v rustc || true)"
  CARGO_BIN="$(command -v cargo || true)"
  v="$([ -n "$RUSTC" ] && "$RUSTC" -V 2>/dev/null || true)"
  [[ "$v" == "rustc $RUST_TOOLCHAIN "* ]] && [ -n "$CARGO_BIN" ] && return
  if [ "${TINYASR_ALLOW_TOOLCHAIN_MISMATCH:-0}" = 1 ] && [ -n "$v" ] && [ -n "$CARGO_BIN" ]; then
    echo "WARNING: building with '$v', not the pinned Rust $RUST_TOOLCHAIN — this archive will not match the release"
    return
  fi
  echo "ERROR: Rust $RUST_TOOLCHAIN not found (have: ${v:-no rustc})."
  echo "       rustup toolchain install $RUST_TOOLCHAIN --profile minimal --target $TARGET"
  echo "       (or TINYASR_ALLOW_TOOLCHAIN_MISMATCH=1 for a local, non-release build)"
  exit 1
}
pick_rust
export RUSTC
SYSROOT="$("$RUSTC" --print sysroot)"
if [ ! -d "$SYSROOT/lib/rustlib/$TARGET" ]; then
  echo "ERROR: the Rust std for $TARGET is not installed in $SYSROOT."
  echo "       With rustup: rustup target add --toolchain $RUST_TOOLCHAIN $TARGET"
  exit 1
fi

# --- Source: the submodule, initialised sparse when empty. ---
if [ ! -f "$SRC/Cargo.toml" ]; then
  echo "Initialising $SUB at $TINYASR_COMMIT (sources only, no models/ or web/)"
  URL="$(git -C "$ROOT" config -f .gitmodules "submodule.$SUB.url")"
  [ -n "$URL" ] || { echo "ERROR: no URL for $SUB in .gitmodules"; exit 1; }
  git -C "$ROOT" submodule init -- "$SUB"
  rm -rf "$SRC" "$(git -C "$ROOT" rev-parse --git-common-dir)/modules/$SUB"
  mkdir -p "$SRC"
  git -C "$SRC" init -q
  git -C "$SRC" remote add origin "$URL"
  git -C "$SRC" config core.sparseCheckout true
  printf '/*\n!/models/\n!/web/\n' > "$SRC/.git/info/sparse-checkout"
  git -C "$SRC" fetch -q --depth 1 --filter=blob:none origin "$TINYASR_COMMIT"
  git -C "$SRC" checkout -q --detach FETCH_HEAD
  git -C "$ROOT" submodule absorbgitdirs -- "$SUB"
fi
HAVE="$(git -C "$SRC" rev-parse HEAD 2>/dev/null || echo unknown)"
[ "$HAVE" = "$TINYASR_COMMIT" ] || {
  echo "ERROR: $SRC is at $HAVE, expected $TINYASR_COMMIT — run: git submodule update --init $SUB"
  exit 1
}

# Fixed build directory and remapped paths, so the archive does not depend on the checkout path.
WORK="/tmp/hortay-native/tinyasr"
rm -rf "$WORK"; mkdir -p "$WORK"
export CARGO_TARGET_DIR="$WORK/target"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$TOOL/${TARGET}${API}-clang"
export CC_aarch64_linux_android="$TOOL/${TARGET}${API}-clang"
export AR_aarch64_linux_android="$TOOL/llvm-ar"
export RUSTFLAGS="--remap-path-prefix=$SRC=/tinyasr --remap-path-prefix=$SYSROOT=/rust --remap-path-prefix=${CARGO_HOME:-$HOME/.cargo}=/cargo"
export SOURCE_DATE_EPOCH=0

echo "Building tinyasr $TINYASR_COMMIT with $("$RUSTC" -V)"
(cd "$SRC" && "$CARGO_BIN" build --offline --release --features c-api --target "$TARGET")

OUT="$ROOT/libasr/src/main/cpp"
mkdir -p "$OUT/lib-arm64-v8a" "$OUT/include"
cp "$CARGO_TARGET_DIR/$TARGET/release/libtinyasr.a" "$OUT/lib-arm64-v8a/libtinyasr.a"
cp "$SRC/include/tinyasr.h" "$OUT/include/tinyasr.h"
echo "OK: $OUT/lib-arm64-v8a/libtinyasr.a"
