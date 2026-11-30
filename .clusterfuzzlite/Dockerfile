# ClusterFuzzLite builder for the :libwebm native decoder — the one piece of app code that parses
# untrusted bytes (channel stickers / custom emoji) in C. Same ffmpeg + libvpx pins as
# scripts/build-ffmpeg.sh, built for the host with the fuzzing sanitizers instead of the NDK.
FROM gcr.io/oss-fuzz-base/base-builder@sha256:418fb26ed23f0bd75d002ac0954684ccf2de766d72d3c809ff3f4a5ae2906bfd
RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg zip zlib1g-dev && rm -rf /var/lib/apt/lists/*
RUN git clone --depth 1 --branch v1.14.1 https://chromium.googlesource.com/webm/libvpx $SRC/libvpx && \
    git clone --depth 1 --branch n7.1 https://github.com/FFmpeg/FFmpeg.git $SRC/ffmpeg
COPY . $SRC/hortay
WORKDIR $SRC/hortay
COPY .clusterfuzzlite/build.sh $SRC/
