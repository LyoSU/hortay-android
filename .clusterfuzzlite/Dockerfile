# ClusterFuzzLite builder for the :libwebm native decoder — the one piece of app code that parses
# untrusted bytes (channel stickers / custom emoji) in C. Same ffmpeg + libvpx pins as
# scripts/build-ffmpeg.sh, built for the host with the fuzzing sanitizers instead of the NDK.
FROM gcr.io/oss-fuzz-base/base-builder@sha256:418fb26ed23f0bd75d002ac0954684ccf2de766d72d3c809ff3f4a5ae2906bfd
RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg zip zlib1g-dev && rm -rf /var/lib/apt/lists/*
# Tag + commit, as scripts/build-ffmpeg.sh pins them: a re-pointed upstream tag fails the build.
RUN git clone --depth 1 --branch v1.14.1 https://chromium.googlesource.com/webm/libvpx $SRC/libvpx && \
    test "$(git -C $SRC/libvpx rev-parse 'HEAD^{commit}')" = 12f3a2ac603e8f10742105519e0cd03c3b8f71dd && \
    git clone --depth 1 --branch n7.1 https://github.com/FFmpeg/FFmpeg.git $SRC/ffmpeg && \
    test "$(git -C $SRC/ffmpeg rev-parse 'HEAD^{commit}')" = b08d7969c550a804a59511c7b83f2dd8cc0499b8
COPY . $SRC/hortay
WORKDIR $SRC/hortay
COPY .clusterfuzzlite/build.sh $SRC/
