package dev.lyo.hortay.data.transcribe

import android.content.Context
import android.util.Log
import dev.lyo.hortay.asr.AsrNative
import dev.lyo.hortay.asr.asrEngineSupported
import dev.lyo.hortay.data.DownloadPriority
import dev.lyo.hortay.data.MediaCache
import dev.lyo.hortay.data.MediaState
import dev.lyo.hortay.data.suspendRunCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.Executors

/**
 * tinyasr on this device — the "On device" source. Nothing leaves the phone except, in guest
 * mode, the voice file itself, fetched from t.me like the player does.
 *
 * Steps of one request, all off the main thread:
 *  1. Pick the pack ([AsrModelStore.preferredPack]); none installed → [UnavailableReason.NoPack].
 *  2. Get the audio as a local file: TDLib mode through [MediaCache.ensure] — the same download
 *     path the player uses, so a played note is already on disk — and guest mode through
 *     [httpClient] (`webMediaHttpClient`, proxy-routed) into `cacheDir/asr-audio/`.
 *  3. Decode + resample to 16 kHz mono ([AudioPcmDecoder]), capped at [MAX_AUDIO_SECONDS].
 *  4. One whole-file tinyasr pass on [asrThread], reporting progress between pieces and checking
 *     cancellation there (a piece itself is not interruptible).
 *
 * Single flight: [runLock] serialises passes; a second tap queues behind the first. Models stay
 * loaded for [MODEL_IDLE_MS] after the last pass, then are freed (~46 MB for a 38 MB model).
 * Load, pin, run and free all happen on [asrThread]: tinyasr's file borrows the models, and its
 * helper threads inherit the big-core affinity set on that thread.
 */
class OnDeviceTranscriber(
    context: Context,
    private val models: AsrModelStore,
    private val mediaCache: MediaCache?,
    private val httpClient: () -> OkHttpClient,
    private val appLanguage: () -> String?,
) : VoiceTranscriber {
    private val appContext = context.applicationContext
    /** Lazy: `Context.cacheDir` touches the disk, and the graph is built on the main thread. */
    private val cacheDir by lazy { File(appContext.cacheDir, "asr-audio") }
    private val asrThread = Executors.newSingleThreadExecutor { r -> Thread(r, "tinyasr") }.asCoroutineDispatcher()
    private val idleScope = CoroutineScope(SupervisorJob() + asrThread)
    private val runLock = Mutex()

    // Confined to asrThread.
    private var loadedPackId: String? = null
    private var loadedHandle = 0L
    private var idleJob: Job? = null

    /**
     * Whether this build and device can run tinyasr, decided without loading the library
     * (`AsrNative`'s initialiser calls `System.loadLibrary`, a ~100 ms disk read the UI must
     * not wait for). [transcribe] checks the loaded library itself, off the main thread.
     */
    val isSupported: Boolean get() = asrEngineSupported()

    override fun transcribe(request: TranscriptionRequest): Flow<TranscriptionState> = channelFlow {
        if (!withContext(Dispatchers.IO) { AsrNative.isAvailable }) {
            send(TranscriptionState.Unavailable(UnavailableReason.NoPack))
            return@channelFlow
        }
        val pack = models.preferredPack(appLanguage())
        val files = pack?.let(models::filesOf)
        if (pack == null || files == null) {
            send(TranscriptionState.Unavailable(UnavailableReason.NoPack))
            return@channelFlow
        }
        if (request.durationSec > MAX_AUDIO_SECONDS) {
            send(TranscriptionState.Unavailable(UnavailableReason.TooLong))
            return@channelFlow
        }
        send(TranscriptionState.Working(TranscriptSource.OnDevice))
        val audio = localAudio(request)
        if (audio == null) {
            send(TranscriptionState.Failed(FailReason.Audio, TranscriptSource.OnDevice))
            return@channelFlow
        }
        val text = try {
            // Decoded inside the lock: a queued tap would otherwise hold its whole PCM
            // (tens of MB for a long recording) while another pass runs.
            runLock.withLock {
                val pcm = try {
                    withContext(Dispatchers.Default) {
                        AudioPcmDecoder.decode(audio.path, AsrNative.SAMPLE_RATE, MAX_AUDIO_SECONDS)
                    }
                } catch (_: AudioPcmDecoder.TooLongException) {
                    send(TranscriptionState.Unavailable(UnavailableReason.TooLong))
                    return@channelFlow
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                    // MediaExtractor / MediaCodec throw a mix of IO, IllegalState and IllegalArgument.
                    Log.w(TAG, "decode failed", e)
                    send(TranscriptionState.Failed(FailReason.Audio, TranscriptSource.OnDevice))
                    return@channelFlow
                }
                if (pcm.isEmpty()) {
                    send(TranscriptionState.Failed(FailReason.NoSpeech, TranscriptSource.OnDevice))
                    return@channelFlow
                }
                withContext(asrThread) {
                    runPass(pack, files, pcm) { p -> trySend(TranscriptionState.Working(TranscriptSource.OnDevice, progress = p)) }
                }
            }
        } finally {
            if (audio.temporary) audio.delete()
        }
        send(
            when {
                text == null -> TranscriptionState.Failed(FailReason.Other, TranscriptSource.OnDevice)
                text.isBlank() -> TranscriptionState.Failed(FailReason.NoSpeech, TranscriptSource.OnDevice)
                else -> TranscriptionState.Done(text, TranscriptSource.OnDevice)
            },
        )
    }

    /** Frees loaded models now, after a pass that is running (its pack was deleted). */
    fun release() {
        idleScope.launch { unload() }
    }

    // --- asrThread only below ---

    private suspend fun runPass(pack: AsrPack, files: Pair<File, File>, pcm: FloatArray, onProgress: (Float) -> Unit): String? {
        idleJob?.cancel()
        // The idle unload is cancelled above, so every way out from here re-arms it.
        try {
            val models = ensureLoaded(pack, files) ?: return null
            val file = AsrNative.nativeFileNew(models, pcm, pcm.size, null)
            if (file == 0L) return null
            val text = StringBuilder()
            try {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val piece = AsrNative.nativeFileNext(file) ?: break
                    appendWords(piece.toString(Charsets.UTF_8), text)
                    onProgress(AsrNative.nativeFileProgress(file).coerceIn(0f, 1f))
                }
            } finally {
                AsrNative.nativeFileFree(file)
            }
            return text.toString().trim()
        } finally {
            scheduleUnload()
        }
    }

    private fun ensureLoaded(pack: AsrPack, files: Pair<File, File>): Long? {
        if (loadedPackId == pack.id && loadedHandle != 0L) return loadedHandle
        unload()
        val handle = try {
            AsrNative.nativeLoad(files.first.absolutePath, files.second.absolutePath)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "model load failed for ${pack.id}: ${e.message}")
            return null
        }
        if (handle == 0L) return null
        val threads = AsrNative.nativePinAndSetThreads(handle)
        Log.i(TAG, "loaded ${pack.id}, $threads thread(s)")
        loadedHandle = handle
        loadedPackId = pack.id
        return handle
    }

    private fun scheduleUnload() {
        idleJob?.cancel()
        idleJob = idleScope.launch {
            delay(MODEL_IDLE_MS)
            unload()
        }
    }

    private fun unload() {
        if (loadedHandle != 0L) AsrNative.nativeFree(loadedHandle)
        loadedHandle = 0L
        loadedPackId = null
    }

    // --- audio ---

    private class LocalAudio(val path: String, val temporary: Boolean) {
        fun delete() {
            File(path).delete()
        }
    }

    private suspend fun localAudio(request: TranscriptionRequest): LocalAudio? {
        val fileId = request.fileId
        if (fileId != null && mediaCache != null) {
            // A tap on Transcribe is an explicit request: a download the reader cancelled
            // (Paused) or one that failed is started again — [MediaCache.ensure] leaves both
            // as they are, and the wait below would end on the old state at once. [retry]
            // resets the slot before it returns, so the terminal state awaited below is one
            // that follows this request.
            val current = mediaCache.observe(fileId).value
            if (current is MediaState.Paused || current is MediaState.Failed) {
                mediaCache.retry(fileId, DownloadPriority.Foreground)
            } else {
                mediaCache.ensure(fileId, DownloadPriority.Foreground)
            }
            val state = withTimeoutOrNull(AUDIO_DOWNLOAD_TIMEOUT_MS) {
                mediaCache.observe(fileId).first {
                    it is MediaState.Ready || it is MediaState.Failed || it is MediaState.Paused
                }
            }
            return (state as? MediaState.Ready)?.let { LocalAudio(it.path, temporary = false) }
        }
        val url = request.remoteUrl ?: return null
        return withContext(Dispatchers.IO) {
            suspendRunCatching { fetchGuestAudio(url, request.key) }
                .onFailure { Log.w(TAG, "guest audio fetch failed", it) }
                .getOrNull()
        }
    }

    @OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)
    private suspend fun fetchGuestAudio(url: String, key: TranscriptKey): LocalAudio {
        cacheDir.mkdirs()
        val target = File(cacheDir, "${key.chatId}_${key.messageId}.audio")
        val call = httpClient().newCall(Request.Builder().url(url).build())
        val hook = currentCoroutineContext()[Job]?.invokeOnCompletion(onCancelling = true) { call.cancel() }
        var complete = false
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                response.body.byteStream().use { input ->
                    FileOutputStream(target).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > MAX_GUEST_AUDIO_BYTES) throw IOException("guest audio over cap")
                            output.write(buffer, 0, n)
                        }
                    }
                }
            }
            complete = true
        } finally {
            hook?.dispose()
            // A failed or cancelled fetch leaves no partial file behind.
            if (!complete) target.delete()
        }
        return LocalAudio(target.path, temporary = true)
    }

    companion object {
        private const val TAG = "OnDeviceTranscriber"

        /** 10 min of 16 kHz float = ~38 MB on the Java heap, copied once more natively. */
        const val MAX_AUDIO_SECONDS = 600
        const val MODEL_IDLE_MS = 90_000L
        const val AUDIO_DOWNLOAD_TIMEOUT_MS = 120_000L
        const val MAX_GUEST_AUDIO_BYTES = 32L * 1024 * 1024

        /** Joins tinyasr's word objects: a space before each word unless it carries `"join": true`. */
        internal fun appendWords(json: String, out: StringBuilder) {
            val words = runCatching { JSONArray(json) }.getOrNull() ?: return
            for (i in 0 until words.length()) {
                val w = words.optJSONObject(i)
                val text = w?.optString("text").orEmpty()
                if (w == null || text.isEmpty()) continue
                if (out.isNotEmpty() && !w.optBoolean("join", false)) out.append(' ')
                out.append(text)
            }
        }
    }
}
