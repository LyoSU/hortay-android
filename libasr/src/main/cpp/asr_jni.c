// JNI surface of tinyasr for dev.lyo.hortay.asr.AsrNative.
//
// Handles are raw pointers passed as jlong. Ownership and threading live on the Kotlin side
// (OnDeviceTranscriber): one dedicated thread loads the models, runs every file and frees
// both, and a file never outlives the models it was made from (tinyasr_file_new borrows them).
//
// Strings from tinyasr are standard UTF-8 (JSON with emoji and other supplementary characters
// possible). JNI's NewStringUTF takes *modified* UTF-8 and aborts under CheckJNI on 4-byte
// sequences, so text crosses the boundary as a byte[] that Kotlin decodes.

#define _GNU_SOURCE
#include <jni.h>
#include <errno.h>
#include <fcntl.h>
#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include "tinyasr.h"

#define JNI_FN(ret, name) JNIEXPORT ret JNICALL Java_dev_lyo_hortay_asr_AsrNative_##name
#define MAX_CPUS 32

typedef struct {
    void *data;
    size_t len;
} mapped_file;

static int map_file(const char *path, mapped_file *out) {
    out->data = NULL;
    out->len = 0;
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return -1;
    struct stat st;
    if (fstat(fd, &st) != 0 || st.st_size <= 0) {
        close(fd);
        return -1;
    }
    void *p = mmap(NULL, (size_t) st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (p == MAP_FAILED) return -1;
    out->data = p;
    out->len = (size_t) st.st_size;
    return 0;
}

static void unmap_file(mapped_file *f) {
    if (f->data != NULL) munmap(f->data, f->len);
    f->data = NULL;
    f->len = 0;
}

static void throw_state(JNIEnv *env, const char *msg) {
    jclass cls = (*env)->FindClass(env, "java/lang/IllegalStateException");
    if (cls != NULL) (*env)->ThrowNew(env, cls, msg);
}

static jbyteArray to_bytes(JNIEnv *env, const char *s) {
    if (s == NULL) return NULL;
    jsize n = (jsize) strlen(s);
    jbyteArray out = (*env)->NewByteArray(env, n);
    if (out == NULL) return NULL;
    (*env)->SetByteArrayRegion(env, out, 0, n, (const jbyte *) s);
    return out;
}

JNI_FN(jint, nativeVersion)(JNIEnv *env, jclass cls) {
    (void) env;
    (void) cls;
    return (jint) tinyasr_version();
}

// Loads a decompressed recognizer (.tzf) and Silero VAD (.onnx) from disk. tinyasr copies both
// buffers, so the mappings are released before returning. Throws IllegalStateException with
// tinyasr's reason on a corrupt or mismatched file.
JNI_FN(jlong, nativeLoad)(JNIEnv *env, jclass cls, jstring asr_path, jstring vad_path) {
    (void) cls;
    const char *asr = (*env)->GetStringUTFChars(env, asr_path, NULL);
    const char *vad = (*env)->GetStringUTFChars(env, vad_path, NULL);
    if (asr == NULL || vad == NULL) {
        if (asr != NULL) (*env)->ReleaseStringUTFChars(env, asr_path, asr);
        if (vad != NULL) (*env)->ReleaseStringUTFChars(env, vad_path, vad);
        return 0;
    }
    mapped_file a, v;
    int ra = map_file(asr, &a);
    int rv = map_file(vad, &v);
    (*env)->ReleaseStringUTFChars(env, asr_path, asr);
    (*env)->ReleaseStringUTFChars(env, vad_path, vad);
    if (ra != 0 || rv != 0) {
        unmap_file(&a);
        unmap_file(&v);
        throw_state(env, "model file unreadable");
        return 0;
    }
    char err[256];
    err[0] = '\0';
    tinyasr_models *m = tinyasr_load((const uint8_t *) a.data, a.len, (const uint8_t *) v.data, v.len, err, sizeof(err));
    unmap_file(&a);
    unmap_file(&v);
    if (m == NULL) {
        err[sizeof(err) - 1] = '\0';
        throw_state(env, err[0] != '\0' ? err : "tinyasr_load failed");
        return 0;
    }
    return (jlong) (intptr_t) m;
}

JNI_FN(void, nativeFree)(JNIEnv *env, jclass cls, jlong models) {
    (void) env;
    (void) cls;
    tinyasr_free((tinyasr_models *) (intptr_t) models);
}

// The header's Android guidance: pin the calling thread to the big cores (cpu_capacity >= 90 %
// of the maximum) with sched_setaffinity BEFORE the first file call, then let tinyasr start
// count - 1 helper threads, which inherit that affinity. Returns the thread count used.
// Must run on the thread that will call nativeFileNew / nativeFileNext.
JNI_FN(jint, nativePinAndSetThreads)(JNIEnv *env, jclass cls, jlong models) {
    (void) env;
    (void) cls;
    long capacity[MAX_CPUS];
    long max = 0;
    int cpus = 0;
    for (int i = 0; i < MAX_CPUS; i++) {
        char path[96];
        snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpu_capacity", i);
        FILE *f = fopen(path, "re");
        capacity[i] = -1;
        if (f == NULL) continue;
        long c = -1;
        if (fscanf(f, "%ld", &c) == 1 && c > 0) {
            capacity[i] = c;
            if (c > max) max = c;
            cpus = i + 1;
        }
        fclose(f);
    }
    uint32_t threads = 1;
    if (max > 0) {
        cpu_set_t set;
        CPU_ZERO(&set);
        uint32_t big = 0;
        for (int i = 0; i < cpus; i++) {
            if (capacity[i] > 0 && capacity[i] * 10 >= max * 9) {
                CPU_SET(i, &set);
                big++;
            }
        }
        if (big > 0 && sched_setaffinity(0, sizeof(set), &set) == 0) threads = big;
    }
    tinyasr_set_threads((tinyasr_models *) (intptr_t) models, threads);
    return (jint) threads;
}

// Starts a whole-file transcription of [pcm] (mono float, 16 kHz, [-1, 1]); tinyasr copies the
// samples and runs the VAD here. [langs] is a comma-separated code list, null = every language
// of the model. Returns 0 on failure.
JNI_FN(jlong, nativeFileNew)(JNIEnv *env, jclass cls, jlong models, jfloatArray pcm, jint count, jstring langs) {
    (void) cls;
    jsize len = (*env)->GetArrayLength(env, pcm);
    if (count < 0 || count > len) return 0;
    const char *l = langs != NULL ? (*env)->GetStringUTFChars(env, langs, NULL) : NULL;
    jfloat *samples = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (samples == NULL) {
        if (l != NULL) (*env)->ReleaseStringUTFChars(env, langs, l);
        return 0;
    }
    tinyasr_file *f = tinyasr_file_new((const tinyasr_models *) (intptr_t) models, samples, (size_t) count, l, 0);
    (*env)->ReleaseFloatArrayElements(env, pcm, samples, JNI_ABORT);
    if (l != NULL) (*env)->ReleaseStringUTFChars(env, langs, l);
    return (jlong) (intptr_t) f;
}

// The next piece's final words as UTF-8 JSON ([{"text","start","end"[,"join":true]}, …]), or
// null when the file is done. The native buffer is only valid until the next call, so it is
// copied out here.
JNI_FN(jbyteArray, nativeFileNext)(JNIEnv *env, jclass cls, jlong file) {
    (void) cls;
    return to_bytes(env, tinyasr_file_next((tinyasr_file *) (intptr_t) file));
}

JNI_FN(jfloat, nativeFileProgress)(JNIEnv *env, jclass cls, jlong file) {
    (void) env;
    (void) cls;
    return (jfloat) tinyasr_file_progress((const tinyasr_file *) (intptr_t) file);
}

JNI_FN(jbyteArray, nativeFileLang)(JNIEnv *env, jclass cls, jlong file) {
    (void) cls;
    return to_bytes(env, tinyasr_file_lang((const tinyasr_file *) (intptr_t) file));
}

JNI_FN(void, nativeFileFree)(JNIEnv *env, jclass cls, jlong file) {
    (void) env;
    (void) cls;
    tinyasr_file_free((tinyasr_file *) (intptr_t) file);
}
