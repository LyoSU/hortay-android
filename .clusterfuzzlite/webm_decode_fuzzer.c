// libFuzzer target for the WebM (VP9 + alpha) sticker decoder (libwebm/src/main/cpp/webm_decode.c).
// decode_all() reads through ffmpeg's file protocol, exactly as the app hands it a TDLib cache
// path, so each input is written to a per-process file first. The first byte picks the output
// box: 0 = intrinsic size (exercises the MAX_SIDE / byte-budget guards), otherwise a small square
// like the feed's decode sizes.
#include <stdint.h>
#include <stdio.h>
#include <unistd.h>
#include <libavutil/log.h>
#include "webm_decode.h"

int LLVMFuzzerInitialize(int *argc, char ***argv) {
    (void)argc;
    (void)argv;
    av_log_set_level(AV_LOG_QUIET); // corrupt inputs are the point; their log lines are noise
    return 0;
}

int LLVMFuzzerTestOneInput(const uint8_t *data, size_t size) {
    if (size < 2) return 0;
    int side = data[0] == 0 ? 0 : 8 + data[0] % 120;
    char path[64];
    snprintf(path, sizeof(path), "/tmp/webm_fuzz_%d.webm", (int)getpid());
    FILE *f = fopen(path, "wb");
    if (!f) return 0;
    fwrite(data + 1, 1, size - 1, f);
    fclose(f);
    free_decoded(decode_all(path, side, side));
    return 0;
}
