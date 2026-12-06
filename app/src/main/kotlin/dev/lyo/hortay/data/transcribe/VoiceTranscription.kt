package dev.lyo.hortay.data.transcribe

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * The transcription entry point the UI talks to (`LocalVoiceTranscription`): picks the source,
 * runs one job per message, and keeps results in [store].
 *
 * Source order for a request:
 *  1. On device, when tinyasr is built in and a speech pack is installed — private, free, and
 *     no Telegram request is spent.
 *  2. Telegram's `recognizeSpeech`, for a real TDLib message (not guest mode).
 *  3. Otherwise [UnavailableReason.NoPack], which the UI turns into "download a speech pack".
 * A source that ends [TranscriptionState.Unavailable] hands over to the next one (an on-device
 * note over the length cap may still go to Telegram); a failure or a result does not.
 *
 * Jobs run in [scope] (the app scope: guest mode has no account session) and are all cancelled
 * by [clear], which `AppGraph.session.onEnd("transcripts")` calls together with the cache wipe.
 */
class VoiceTranscription(
    private val store: TranscriptStore,
    private val telegram: TelegramTranscriber?,
    private val onDevice: OnDeviceTranscriber,
    val models: AsrModelStore,
    private val scope: CoroutineScope,
) : VoiceTranscriber {
    private val jobs = ConcurrentHashMap<TranscriptKey, Job>()

    /** Telegram's weekly trial, null when unknown (or guest mode). */
    val trial: StateFlow<SpeechTrial?>? get() = telegram?.trial

    /** True when at least one speech pack is installed and the native library is present. */
    val onDeviceReady: Flow<Boolean> = models.states
        .map { states -> onDevice.isSupported && states.values.any { it is AsrPackState.Installed } }
        .distinctUntilChanged()

    /** Whether this build can run on-device recognition at all (arm64 with libhortayasr.so). */
    val onDeviceSupported: Boolean get() = onDevice.isSupported

    fun state(key: TranscriptKey): Flow<TranscriptionState> = store.stateOf(key)

    /** Starts a transcription for [request] unless one is running or a transcript is cached. */
    fun start(request: TranscriptionRequest) {
        val key = request.key
        if (jobs[key]?.isActive == true) return
        if (store.current(key) is TranscriptionState.Done) return
        // Lazy: registered in [jobs] before it can write, so it writes only while it is the
        // message's current job — a job cancelled by [reset] / [cancel] and replaced by a new
        // [start] may still be finishing, and must neither overwrite the new job's state nor,
        // on completion, remove the new job's spinner.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext.job
            transcribe(request).collect { state -> if (jobs[key] === self) store.put(key, state) }
        }
        jobs[key] = job
        job.invokeOnCompletion { cause ->
            jobs.remove(key, job)
            // A cancelled job must not leave a spinner behind — unless a newer job owns it.
            if (cause != null && jobs[key] == null && store.current(key) is TranscriptionState.Working) store.remove(key)
        }
        job.start()
    }

    fun cancel(key: TranscriptKey) {
        jobs.remove(key)?.cancel()
        if (store.current(key) is TranscriptionState.Working) store.remove(key)
    }

    /** Forgets a settled result or failure, so the next tap starts over. */
    fun reset(key: TranscriptKey) {
        cancel(key)
        store.remove(key)
    }

    override fun transcribe(request: TranscriptionRequest): Flow<TranscriptionState> = flow {
        val sources = buildList {
            if (onDevice.isSupported) add(onDevice)
            if (request.telegramMessage && telegram != null) add(telegram)
        }
        var last: TranscriptionState.Unavailable? = null
        for (source in sources) {
            var terminal: TranscriptionState? = null
            source.transcribe(request).collect { state ->
                if (state is TranscriptionState.Unavailable) {
                    terminal = state
                } else {
                    emit(state)
                    if (state !is TranscriptionState.Working) terminal = state
                }
            }
            val end = terminal ?: TranscriptionState.Failed(FailReason.Other, null)
            if (end !is TranscriptionState.Unavailable) return@flow
            // "Download a speech pack" is the reason the reader can act on; keep it over later ones.
            if (last?.reason != UnavailableReason.NoPack) last = end
        }
        emit(last ?: TranscriptionState.Unavailable(UnavailableReason.NoPack))
    }

    /** Session end: cancel everything and drop every transcript. */
    fun clear() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        store.clear()
    }
}
