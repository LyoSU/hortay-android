// JNI entry point of the WebM (VP9 + alpha) decoder. The decode itself lives in webm_decode.c,
// kept free of JNI so the ClusterFuzzLite harness (.clusterfuzzlite/) can link it on the host.
#include <jni.h>
#include <stdlib.h>
#include "webm_decode.h"

// Clears a pending Java exception (typically OutOfMemoryError from an array allocation) and reports
// whether there was one. The Kotlin caller already treats a null result as "no frames", so a failed
// allocation degrades to the static thumb instead of aborting the process on the next JNI call.
static int clear_pending(JNIEnv *env) {
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        return 1;
    }
    return 0;
}

JNIEXPORT jobject JNICALL
Java_dev_lyo_hortay_webm_WebmAlphaNative_nativeDecode(JNIEnv *env, jclass clazz,
        jstring jpath, jint outW, jint outH) {
    (void)clazz;
    if (!jpath) return NULL;
    const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
    if (!path) { clear_pending(env); return NULL; }
    Decoded *d = decode_all(path, outW, outH);
    (*env)->ReleaseStringUTFChars(env, jpath, path);
    if (!d) return NULL;

    // Bounded by MAX_DECODE_BYTES / 4, so it fits a jsize.
    jsize total = (jsize)((size_t)d->count * d->w * d->h);
    jintArray pixels = (*env)->NewIntArray(env, total);
    if (!pixels || clear_pending(env)) { free_decoded(d); return NULL; }
    (*env)->SetIntArrayRegion(env, pixels, 0, total, d->pixels);
    jintArray delays = (*env)->NewIntArray(env, d->count);
    if (!delays || clear_pending(env)) { free_decoded(d); return NULL; }
    (*env)->SetIntArrayRegion(env, delays, 0, d->count, d->delays);

    jclass holder = (*env)->FindClass(env, "dev/lyo/hortay/webm/WebmAlphaNative$Raw");
    // JNI descriptor for Raw(int[] pixels, int[] delays, int count, int width, int height).
    // NOTE: no spaces allowed in JNI signatures — 2× int[] (`[I`) + 3× int (`I`).
    jmethodID ctor = holder ? (*env)->GetMethodID(env, holder, "<init>", "([I[IIII)V") : NULL;
    // Degrade gracefully on any JNI lookup miss: clear the pending exception and return null
    // (callers fall back to the static thumb) rather than letting NewObject abort the process.
    if (!holder || !ctor) {
        clear_pending(env);
        free_decoded(d);
        return NULL;
    }
    jobject obj = (*env)->NewObject(env, holder, ctor, pixels, delays, d->count, d->w, d->h);
    free_decoded(d);
    if (!obj || clear_pending(env)) return NULL;
    return obj;
}
