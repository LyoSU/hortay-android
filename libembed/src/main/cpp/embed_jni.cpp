// JNI surface of the on-device text-embedding engine (llama.cpp, CPU only). The engine itself
// is embed_core.cpp, JNI-free so a host driver can run it against real GGUF files.
//
// Contract with dev.lyo.hortay.embed.EmbedNative:
//  - nativeValidate(path) parses the GGUF header with ggml's bounds-checked reader BEFORE
//    llama.cpp sees the file: an unknown architecture or a tensor whose data runs past the
//    end of the file (a truncated download) is refused with a message. llama.cpp's loader
//    reports most errors by returning NULL, but a few malformed-model paths end in
//    GGML_ABORT, which would take the whole app down. The Kotlin side checks the file's
//    SHA-256 against the curated list before it gets here; this is the second gate.
//  - nativeOpen returns an opaque handle (0 on failure, with the reason in err[0]).
//  - nativeEmbed returns one L2-normalised vector per text, or null on failure.
//  - Calls on one handle must not overlap (the Kotlin side owns a single-thread dispatcher).
//  - No C++ exception leaves this file: one unwinding through a JNI frame (std::bad_alloc on a
//    low-memory phone, a std::runtime_error from llama.cpp) would abort the process, so each
//    entry point reports failure the way it reports any other.
//  - Only primitives, strings and arrays cross the boundary: no app class is looked up by
//    name, so R8 renaming can't break a lookup.
#include <jni.h>

#include <exception>
#include <string>
#include <vector>

#include "embed_core.h"

namespace {

// GetStringUTFChars yields Modified UTF-8 (a surrogate pair as two 3-byte sequences), which
// the tokenizer would read as garbage for every emoji. Go through String.getBytes("UTF-8").
bool to_utf8(JNIEnv *env, jstring s, std::string &out) {
    out.clear();
    if (!s) return false;
    jclass string_class = env->GetObjectClass(s);
    jmethodID get_bytes = env->GetMethodID(string_class, "getBytes", "(Ljava/lang/String;)[B");
    jstring charset = env->NewStringUTF("UTF-8");
    auto bytes = get_bytes && charset
        ? static_cast<jbyteArray>(env->CallObjectMethod(s, get_bytes, charset))
        : nullptr;
    if (charset) env->DeleteLocalRef(charset);
    env->DeleteLocalRef(string_class);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
    }
    if (!bytes) return false;
    const jsize n = env->GetArrayLength(bytes);
    out.resize(static_cast<size_t>(n));
    if (n > 0) env->GetByteArrayRegion(bytes, 0, n, reinterpret_cast<jbyte *>(&out[0]));
    env->DeleteLocalRef(bytes);
    return true;
}

void set_error(JNIEnv *env, jobjectArray err, const std::string &message) {
    if (!err || env->GetArrayLength(err) < 1) return;
    jstring s = env->NewStringUTF(message.c_str());
    if (!s || env->ExceptionCheck()) {
        env->ExceptionClear();
        return;
    }
    env->SetObjectArrayElement(err, 0, s);
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(s);
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_dev_lyo_hortay_embed_EmbedNative_nativeValidate(JNIEnv *env, jclass, jstring jpath) {
    std::string path;
    if (!to_utf8(env, jpath, path) || path.empty()) return env->NewStringUTF("no model path");
    try {
        const std::string error = hortay_embed::validate(path.c_str());
        return error.empty() ? nullptr : env->NewStringUTF(error.c_str());
    } catch (const std::exception &) {
        return env->NewStringUTF("model check failed");
    }
}

JNIEXPORT jlong JNICALL
Java_dev_lyo_hortay_embed_EmbedNative_nativeOpen(JNIEnv *env, jclass, jstring jpath, jint threads,
                                                 jint maxTokens, jint flags, jobjectArray err) {
    std::string path;
    if (!to_utf8(env, jpath, path) || path.empty()) {
        set_error(env, err, "no model path");
        return 0;
    }
    std::string error;
    hortay_embed::Engine *engine = nullptr;
    try {
        engine = hortay_embed::open(path.c_str(), threads, maxTokens, flags, error);
    } catch (const std::exception &) {
        error = "model load failed";
    }
    if (!engine) {
        set_error(env, err, error);
        return 0;
    }
    return reinterpret_cast<jlong>(engine);
}

JNIEXPORT jint JNICALL
Java_dev_lyo_hortay_embed_EmbedNative_nativeDimension(JNIEnv *, jclass, jlong handle) {
    return hortay_embed::dimension(reinterpret_cast<hortay_embed::Engine *>(handle));
}

JNIEXPORT jint JNICALL
Java_dev_lyo_hortay_embed_EmbedNative_nativeLastTokenCount(JNIEnv *, jclass, jlong handle) {
    return hortay_embed::last_token_count(reinterpret_cast<hortay_embed::Engine *>(handle));
}

JNIEXPORT jobjectArray JNICALL
Java_dev_lyo_hortay_embed_EmbedNative_nativeEmbed(JNIEnv *env, jclass, jlong handle, jobjectArray texts) {
    auto *engine = reinterpret_cast<hortay_embed::Engine *>(handle);
    if (!engine || !texts) return nullptr;
    const jsize n = env->GetArrayLength(texts);
    std::vector<std::string> inputs(static_cast<size_t>(n));
    for (jsize i = 0; i < n; ++i) {
        auto s = static_cast<jstring>(env->GetObjectArrayElement(texts, i));
        const bool ok = to_utf8(env, s, inputs[static_cast<size_t>(i)]);
        if (s) env->DeleteLocalRef(s);
        if (!ok) return nullptr;
    }
    std::vector<float> flat;
    try {
        if (!hortay_embed::embed(engine, inputs, flat)) return nullptr;
    } catch (const std::exception &) {
        return nullptr;
    }
    const int dim = hortay_embed::dimension(engine);

    jclass float_array = env->FindClass("[F");
    if (!float_array) {
        env->ExceptionClear();
        return nullptr;
    }
    jobjectArray result = env->NewObjectArray(n, float_array, nullptr);
    env->DeleteLocalRef(float_array);
    if (!result || env->ExceptionCheck()) {
        env->ExceptionClear();
        return nullptr;
    }
    for (jsize i = 0; i < n; ++i) {
        jfloatArray v = env->NewFloatArray(dim);
        if (!v || env->ExceptionCheck()) {
            env->ExceptionClear();
            return nullptr;
        }
        env->SetFloatArrayRegion(v, 0, dim, flat.data() + static_cast<size_t>(i) * static_cast<size_t>(dim));
        env->SetObjectArrayElement(result, i, v);
        env->DeleteLocalRef(v);
    }
    return result;
}

JNIEXPORT void JNICALL
Java_dev_lyo_hortay_embed_EmbedNative_nativeClose(JNIEnv *, jclass, jlong handle) {
    hortay_embed::close(reinterpret_cast<hortay_embed::Engine *>(handle));
}

}  // extern "C"
