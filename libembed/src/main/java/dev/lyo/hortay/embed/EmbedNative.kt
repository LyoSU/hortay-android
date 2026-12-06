package dev.lyo.hortay.embed

/**
 * JNI surface of `libhortayembed.so`: llama.cpp (CPU only, built from the pinned
 * `third_party/llama.cpp` submodule) running a GGUF text-embedding model.
 *
 * Raw declarations only. Threading, model selection and the download that brings the model
 * live in `:app` (`data/embed/`). A handle must never be used from two threads at once, nor
 * after [nativeClose].
 *
 * Failure never throws across JNI: a missing / truncated / foreign GGUF is refused by
 * [nativeValidate] (also run inside [nativeOpen]) with a short English reason for the log,
 * and [nativeEmbed] answers null.
 */
object EmbedNative {
    // Touching this object loads the library (System.loadLibrary, a disk read): only from a
    // background thread. The UI asks [embedEngineSupported] instead.


    /** False on devices without the library (32-bit ABIs) — smart grouping stays unavailable. */
    val isAvailable: Boolean = runCatching { System.loadLibrary("hortayembed") }.isSuccess

    /** Null when [path] is a GGUF this engine accepts, otherwise why not. Reads the header only. */
    @JvmStatic external fun nativeValidate(path: String): String?

    /**
     * Memory-maps [path] and prepares an embedding context. [threads] ≤ 0 picks 2;
     * [maxTokens] caps each text (also clamped to the model's training context and 512);
     * [flags]: [OPEN_REPACK_WEIGHTS], [OPEN_REPACK_LAYERS] or 0. Returns 0 on failure with the reason in `error[0]`
     * (pass a one-element array).
     */
    @JvmStatic external fun nativeOpen(path: String, threads: Int, maxTokens: Int, flags: Int, error: Array<String?>): Long

    /** Tokens the last successful [nativeEmbed] on [handle] evaluated (for timing logs). */
    @JvmStatic external fun nativeLastTokenCount(handle: Long): Int

    /**
     * [nativeOpen] flag: keep ggml's repacked (interleaved, heap-copied) matmul weights.
     * Faster matmuls for a model whose weights are all used; leave it off for one whose tied
     * output head is its token embedding (EmbeddingGemma), which would be repacked — ~200 MB
     * of heap — and never read.
     */
    const val OPEN_REPACK_WEIGHTS = 1

    /**
     * [nativeOpen] flag: repack only the transformer blocks' matmul weights; the token
     * embedding and a tied output head stay views of the mapped file. EmbeddingGemma's
     * matmuls at repacked speed without the ~200 MB head copy. The engine applies it only
     * when every such weight is a shape the repacked kernels take, else it loads unrepacked.
     */
    const val OPEN_REPACK_LAYERS = 2

    /** Length of the vectors [nativeEmbed] returns. */
    @JvmStatic external fun nativeDimension(handle: Long): Int

    /**
     * One L2-normalised vector per text, in order, pooled the way the GGUF says (mean for
     * EmbeddingGemma and e5). Texts are tokenised with the model's special tokens and cut to
     * the handle's token cap. Null on failure (an empty text is a failure).
     */
    @JvmStatic external fun nativeEmbed(handle: Long, texts: Array<String>): Array<FloatArray>?

    /** Frees the model and context. The handle is invalid afterwards. */
    @JvmStatic external fun nativeClose(handle: Long)
}

/**
 * Whether this process can run the engine, without loading it: the library ships for arm64
 * only, so a 64-bit process on an arm64 device. Main-thread safe (no disk). [EmbedNative.isAvailable]
 * is the real answer, read where the library is about to be used anyway.
 */
fun embedEngineSupported(): Boolean =
    android.os.Process.is64Bit() && android.os.Build.SUPPORTED_64_BIT_ABIS.contains("arm64-v8a")
