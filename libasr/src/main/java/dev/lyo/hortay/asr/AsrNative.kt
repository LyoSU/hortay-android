package dev.lyo.hortay.asr

/**
 * JNI surface of tinyasr (libhortayasr.so, built from `scripts/build-tinyasr.sh`). Declarations
 * only; handles are native pointers.
 *
 * Contract (from tinyasr.h at the pinned commit): audio is mono float at 16 kHz in [-1, 1];
 * the recognizer (.tzf) and the Silero VAD (.onnx) are loaded from DECOMPRESSED files; a file
 * borrows its models, so [nativeFree] must not run while a file handle is alive. Every call
 * accepts a 0 handle and does nothing. The caller owns threading: load, pin, run and free on
 * one dedicated thread.
 */
object AsrNative {
    /**
     * False when the library is missing (32-bit device, or a build without the archive).
     * Loads it: touch this object only off the main thread; the UI asks [asrEngineSupported].
     */
    @JvmStatic
    val isAvailable: Boolean = runCatching { System.loadLibrary("hortayasr") }.isSuccess

    /** Sample rate tinyasr expects. */
    const val SAMPLE_RATE = 16_000

    @JvmStatic external fun nativeVersion(): Int

    /** Throws [IllegalStateException] with tinyasr's reason when a file is corrupt or mismatched. */
    @JvmStatic external fun nativeLoad(asrPath: String, vadPath: String): Long

    @JvmStatic external fun nativeFree(models: Long)

    /** Pins the CALLING thread to the big cores and sets tinyasr's thread count; returns it. */
    @JvmStatic external fun nativePinAndSetThreads(models: Long): Int

    /** Starts a whole-file pass over the first [count] samples of [pcm]; 0 on failure. */
    @JvmStatic external fun nativeFileNew(models: Long, pcm: FloatArray, count: Int, langs: String?): Long

    /** Next piece as UTF-8 JSON `[{"text","start","end"[,"join":true]}]`, null when done. */
    @JvmStatic external fun nativeFileNext(file: Long): ByteArray?

    /** 0..1, -1 for a 0 handle. */
    @JvmStatic external fun nativeFileProgress(file: Long): Float

    /** UTF-8 language code the pass settled on, or null. */
    @JvmStatic external fun nativeFileLang(file: Long): ByteArray?

    @JvmStatic external fun nativeFileFree(file: Long)
}

/**
 * Whether this build carries the engine and this process can load it, decided without loading
 * it (main-thread safe): the archive was present at build time ([BuildConfig.HAS_ENGINE]) and
 * the process is 64-bit arm64, the only ABI it is built for. [AsrNative.isAvailable] stays the
 * final word, read where the library is used.
 */
fun asrEngineSupported(): Boolean =
    BuildConfig.HAS_ENGINE && android.os.Process.is64Bit() &&
        android.os.Build.SUPPORTED_64_BIT_ABIS.contains("arm64-v8a")
