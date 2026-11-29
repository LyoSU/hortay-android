#!/bin/bash -eu
# Builds libvpx + a minimal ffmpeg (the configure set of scripts/build-ffmpeg.sh, same
# --size-limit as the app) with the sanitizer flags ClusterFuzzLite passes in $CC/$CFLAGS, then
# links the decoder core
# (libwebm/src/main/cpp/webm_decode.c) into a libFuzzer target. Assembly is off in both libraries:
# sanitizers don't instrument it, and the fuzz target is our parsing/scaling glue, not SIMD kernels.
DEPS="$WORK/deps"

mkdir -p "$WORK/vpx" && cd "$WORK/vpx"
CC="$CC" CXX="$CXX" LD="$CC" CFLAGS="$CFLAGS" CXXFLAGS="$CXXFLAGS" LDFLAGS="$CFLAGS" \
  "$SRC/libvpx/configure" --target=generic-gnu \
    --disable-examples --disable-tools --disable-docs --disable-unit-tests \
    --disable-webm-io --disable-libyuv --enable-vp9-decoder --disable-vp9-encoder --disable-vp8 \
    --enable-static --disable-shared --size-limit=2048x2048 --prefix="$DEPS"
make -j"$(nproc)" && make install

mkdir -p "$WORK/ffmpeg" && cd "$WORK/ffmpeg"
PKG_CONFIG_PATH="$DEPS/lib/pkgconfig" "$SRC/ffmpeg/configure" \
  --cc="$CC" --cxx="$CXX" --ld="$CXX" \
  --extra-cflags="$CFLAGS -I$DEPS/include" --extra-cxxflags="$CXXFLAGS" \
  --extra-ldflags="$CFLAGS -L$DEPS/lib" \
  --disable-asm --disable-inline-asm --disable-x86asm \
  --disable-everything --disable-programs --disable-doc --disable-avdevice --disable-postproc \
  --enable-avformat --enable-avcodec --enable-avutil --enable-swscale \
  --enable-libvpx --enable-decoder=libvpx_vp9 --enable-decoder=vp9 --enable-parser=vp9 \
  --enable-demuxer=matroska --enable-protocol=file \
  --enable-static --disable-shared --prefix="$DEPS"
make -j"$(nproc)" && make install

CPP="$SRC/hortay/libwebm/src/main/cpp"
$CC $CFLAGS -I"$CPP" -I"$DEPS/include" -c "$CPP/webm_decode.c" -o "$WORK/webm_decode.o"
$CC $CFLAGS -I"$CPP" -I"$DEPS/include" -c "$SRC/hortay/.clusterfuzzlite/webm_decode_fuzzer.c" -o "$WORK/webm_decode_fuzzer.o"
$CXX $CXXFLAGS $LIB_FUZZING_ENGINE "$WORK/webm_decode_fuzzer.o" "$WORK/webm_decode.o" \
  -L"$DEPS/lib" -Wl,--start-group -lavformat -lavcodec -lswscale -lswresample -lavutil -lvpx -Wl,--end-group \
  -lz -lm -lpthread -o "$OUT/webm_decode_fuzzer"

# Seed corpus: tiny VP9 WebM loops shaped like Telegram stickers (with and without the alpha
# stream, square and odd sizes), encoded by the distro ffmpeg. Each seed is prefixed with the
# harness's size byte: 0x40 (a 72 px box) and 0x00 (intrinsic size).
SEEDS="$WORK/seeds"; mkdir -p "$SEEDS"
ffmpeg -loglevel error -f lavfi -i "testsrc=size=32x32:rate=10:duration=0.5,format=yuva420p" \
  -c:v libvpx-vp9 -pix_fmt yuva420p -auto-alt-ref 0 "$SEEDS/alpha_32.webm"
ffmpeg -loglevel error -f lavfi -i "testsrc=size=17x9:rate=30:duration=0.3" \
  -c:v libvpx-vp9 -pix_fmt yuv420p "$SEEDS/opaque_17x9.webm"
ffmpeg -loglevel error -f lavfi -i "color=c=red@0.5:size=64x64:rate=5:duration=1,format=yuva420p" \
  -c:v libvpx-vp9 -pix_fmt yuva420p -auto-alt-ref 0 "$SEEDS/alpha_64.webm"
CORPUS="$WORK/corpus"; mkdir -p "$CORPUS"
for f in "$SEEDS"/*.webm; do
  n="$(basename "$f" .webm)"
  { printf '\x40'; cat "$f"; } > "$CORPUS/${n}_box"
  { printf '\x00'; cat "$f"; } > "$CORPUS/${n}_intrinsic"
done
(cd "$CORPUS" && zip -q "$OUT/webm_decode_fuzzer_seed_corpus.zip" ./*)
