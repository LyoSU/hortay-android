#!/usr/bin/env bash
# SHA-256 of every native build output that ends up in the APK, one "<hash>  <path>" per line,
# sorted, paths relative to the repository root. native-repro.yml diffs two of these lists:
# the GitHub runner's build against one made in F-Droid's buildserver image.
set -euo pipefail
cd "$(dirname -- "${BASH_SOURCE[0]}")/.."
{
  find libtdlib/src/main/jniLibs libwebm/src/main/jniLibs -type f \( -name '*.so' -o -name '*.a' \)
  find libwebm/src/main/cpp -path '*/include-*' -type f
  find libasr/src/main/cpp/lib-arm64-v8a libasr/src/main/cpp/include -type f 2>/dev/null || true
  echo libtdlib/src/main/java/org/drinkless/tdlib/TdApi.java
  echo libtdlib/src/main/java/org/drinkless/tdlib/Client.java
} | LC_ALL=C sort | while IFS= read -r f; do
  sha256sum "$f" 2>/dev/null || shasum -a 256 "$f"
done
