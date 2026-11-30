// JNI-free core of the WebM (VP9 + alpha) decoder; see webm_decode.c.
#ifndef HORTAY_WEBM_DECODE_H
#define HORTAY_WEBM_DECODE_H

typedef struct { int *pixels; int *delays; int count; int w; int h; } Decoded;

// Decodes the file at `path` into BGRA frames scaled to outW x outH (<= 0 = intrinsic size).
// Returns a malloc'd Decoded (release with free_decoded) or NULL.
Decoded *decode_all(const char *path, int outW, int outH);

void free_decoded(Decoded *d);

#endif
