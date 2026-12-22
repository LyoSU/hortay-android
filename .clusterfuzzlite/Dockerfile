# ClusterFuzzLite builder for the :libwebm native decoder — the one piece of app code that parses
# untrusted bytes (channel stickers / custom emoji) in C. Same ffmpeg + libvpx pins as
# scripts/build-ffmpeg.sh, built for the host with the fuzzing sanitizers instead of the NDK.
FROM gcr.io/oss-fuzz-base/base-builder@sha256:418fb26ed23f0bd75d002ac0954684ccf2de766d72d3c809ff3f4a5ae2906bfd
RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg zip zlib1g-dev && rm -rf /var/lib/apt/lists/*
# Tag + commit, as scripts/build-ffmpeg.sh pins them: a re-pointed upstream tag fails the build.
RUN git clone --depth 1 --branch v1.17.0 https://chromium.googlesource.com/webm/libvpx $SRC/libvpx && \
    test "$(git -C $SRC/libvpx rev-parse 'HEAD^{commit}')" = 6df3ec34557879fff673706f4a1d9fbd0f3a6f0e && \
    git clone --depth 1 --branch n7.1.6 https://github.com/FFmpeg/FFmpeg.git $SRC/ffmpeg && \
    test "$(git -C $SRC/ffmpeg rev-parse 'HEAD^{commit}')" = bfc1195a2bc9b3d88cd4d1fddfb23193a6ef08ee
COPY . $SRC/hortay
WORKDIR $SRC/hortay
COPY .clusterfuzzlite/build.sh $SRC/
