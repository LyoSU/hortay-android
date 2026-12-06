package dev.lyo.hortay.data.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import dev.lyo.hortay.data.TimelinePost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/** What "Listen to post" is doing; drives the speaking strip. */
@Immutable
sealed interface SpeechState {
    /** The post being read (or that failed), `null` when idle. */
    val key: SpeechKey?

    data object Idle : SpeechState {
        override val key: SpeechKey? get() = null
    }

    /** Language detection and engine start-up are under way. [title] is the post's sender. */
    @Immutable
    data class Preparing(override val key: SpeechKey, val title: String) : SpeechState

    /**
     * Reading utterance [index] (0-based) of [count]. [missingVoiceLanguage] is the post's
     * detected language (ISO 639 code) when the engine has no voice for it and the default
     * voice reads instead; `null` when the right voice reads or nothing was detected.
     */
    @Immutable
    data class Speaking(
        override val key: SpeechKey,
        val title: String,
        val index: Int,
        val count: Int,
        val missingVoiceLanguage: String?,
    ) : SpeechState

    /** Reading could not start or broke off; clears itself after a few seconds. */
    @Immutable
    data class Failed(override val key: SpeechKey, val title: String, val reason: Reason) : SpeechState

    enum class Reason {
        /** No text-to-speech engine is installed, or the installed one failed to start. */
        EngineMissing,

        /** Another app holds audio focus (a call) and refused to let go. */
        AudioBusy,

        /** The engine reported an error while synthesising. */
        EngineError,
    }
}

/**
 * "Listen to post": reads a post's plain text aloud through the platform [TextToSpeech] with
 * whatever engine the device has (Google, Samsung, RHVoice, eSpeak — no Google dependency).
 * Process-wide, one post at a time; [toggle] on the post being read stops it.
 *
 * - **Text.** [SpeechText.clean] drops links, emoji noise and separator lines; the rest is cut
 *   into utterances below [TextToSpeech.getMaxSpeechInputLength] ([SpeechText.chunks]), queued
 *   at once, and [state] follows the engine's progress (`Speaking.index / count`).
 * - **Voice.** The post's language comes from [PostLanguage] (API 29+). A language the engine
 *   can't speak, or none detected, falls back to the engine's default voice; the state names
 *   the missing language so the strip can say so.
 * - **Other audio.** Before speaking, [pauseOtherAudio] pauses the app's own playback session
 *   (a plain pause the reader resumes themselves — the session would otherwise hold the focus
 *   it requested). Then the speaker takes transient audio focus, so other apps' music pauses
 *   and resumes when reading ends. Losing focus — a call, or the reader starting a voice
 *   message, whose ExoPlayer requests focus — stops reading. A transient may-duck loss (a
 *   navigation prompt) is ignored: speech keeps going under it.
 * - **Audio attributes.** [AudioAttributes.USAGE_MEDIA] + [AudioAttributes.CONTENT_TYPE_SPEECH],
 *   the same pair the playback session gives voice messages: reading a post is content the
 *   reader chose to hear, on the media volume and route (Bluetooth headphones) they expect.
 *   `USAGE_ASSISTANCE_ACCESSIBILITY` is for accessibility services (TalkBack); on many devices
 *   it plays on the accessibility volume stream and is exempt from ducking — wrong for an
 *   in-app feature.
 * - **Lifetime.** The engine starts on the first [speak] and shuts down after [IDLE_RELEASE_MS]
 *   idle. Nothing account-bound is kept here (the text lives only in the engine's queue), so no
 *   session wipe is needed beyond stopping; [PostLanguage]'s cache is cleared separately.
 *
 * Threading: call every public method on the main thread. Engine callbacks arrive on a binder
 * thread; they only touch [state] (a thread-safe flow) and hop to the main thread for anything
 * else, dropping themselves when [generation] moved on.
 */
@Stable
class PostSpeaker(
    context: Context,
    private val pauseOtherAudio: () -> Unit,
) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val audioManager: AudioManager? = app.getSystemService(AudioManager::class.java)

    private val _state = MutableStateFlow<SpeechState>(SpeechState.Idle)
    val state: StateFlow<SpeechState> = _state.asStateFlow()

    private var engine: TextToSpeech? = null
    private var engineReady: CompletableDeferred<Boolean>? = null
    private var speakJob: Job? = null
    private var releaseJob: Job? = null
    private var clearJob: Job? = null
    private var focusRequest: AudioFocusRequest? = null
    private var holdingFocus = false

    /** Bumped on every start / stop; utterance ids carry it so stale callbacks are dropped. */
    private val generation = AtomicInteger(0)

    @Volatile
    private var utteranceCount = 0

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            -> {
                if (_state.value.isActive()) stop()
            }
            else -> Unit
        }
    }

    private val progressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            val (gen, index) = parseUtteranceId(utteranceId) ?: return
            if (gen != generation.get()) return
            _state.update { s -> if (s is SpeechState.Speaking && s.index != index) s.copy(index = index) else s }
        }

        override fun onDone(utteranceId: String?) {
            val (gen, index) = parseUtteranceId(utteranceId) ?: return
            if (gen != generation.get() || index < utteranceCount - 1) return
            scope.launch { if (generation.get() == gen) finish() }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) = onUtteranceError(utteranceId)

        override fun onError(utteranceId: String?, errorCode: Int) = onUtteranceError(utteranceId)
    }

    /** Whether [post] has anything to read aloud — the menu hides "Listen" otherwise. */
    fun canSpeak(post: TimelinePost): Boolean = SpeechText.hasSpeakableText(post.content.captionPlain)

    /** Whether [post] is the one being prepared or read right now. */
    fun isSpeaking(post: TimelinePost): Boolean {
        val s = _state.value
        return s.isActive() && s.key == keyOf(post)
    }

    /** Menu action: stop when [post] is the one being read, otherwise read it. */
    fun toggle(post: TimelinePost) {
        if (isSpeaking(post)) stop() else speak(post)
    }

    /** Read [post] aloud from its start, replacing whatever is being read. */
    fun speak(post: TimelinePost) {
        val raw = post.content.captionPlain
        val text = SpeechText.clean(raw)
        if (text.isEmpty()) return
        val key = keyOf(post)
        val title = post.senderName
        haltEngine()
        releaseJob?.cancel()
        clearJob?.cancel()
        val gen = generation.incrementAndGet()
        _state.value = SpeechState.Preparing(key, title)
        speakJob = scope.launch {
            val detected = PostLanguage.detect(app, key, raw)
            val tts = obtainEngine()
            if (generation.get() != gen) return@launch
            if (tts == null) {
                fail(key, title, SpeechState.Reason.EngineMissing)
                return@launch
            }
            pauseOtherAudio()
            if (!requestFocus()) {
                fail(key, title, SpeechState.Reason.AudioBusy)
                return@launch
            }
            val missing = applyVoice(tts, detected)
            val maxInput = runCatching { TextToSpeech.getMaxSpeechInputLength() }.getOrDefault(DEFAULT_MAX_INPUT)
            val parts = SpeechText.chunks(text, hardMax = maxInput - 1)
            if (parts.isEmpty()) {
                finish()
                return@launch
            }
            utteranceCount = parts.size
            _state.value = SpeechState.Speaking(key, title, index = 0, count = parts.size, missingVoiceLanguage = missing)
            parts.forEachIndexed { i, part ->
                val mode = if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                val queued = runCatching { tts.speak(part, mode, null, utteranceId(gen, i)) }
                    .getOrDefault(TextToSpeech.ERROR)
                if (queued != TextToSpeech.SUCCESS) {
                    fail(key, title, SpeechState.Reason.EngineError)
                    return@launch
                }
            }
        }
    }

    /** Stop reading (the strip's stop button, focus loss, logout). Also dismisses a failure. */
    fun stop() {
        haltEngine()
        clearJob?.cancel()
        _state.value = SpeechState.Idle
        scheduleRelease()
    }

    /** Halt the engine and the start-up job, give back focus; [state] is left to the caller. */
    private fun haltEngine() {
        generation.incrementAndGet()
        speakJob?.cancel()
        speakJob = null
        runCatching { engine?.stop() }
        abandonFocus()
    }

    private fun finish() {
        abandonFocus()
        _state.value = SpeechState.Idle
        scheduleRelease()
    }

    private fun fail(key: SpeechKey, title: String, reason: SpeechState.Reason) {
        haltEngine()
        _state.value = SpeechState.Failed(key, title, reason)
        clearJob?.cancel()
        clearJob = scope.launch {
            delay(FAILED_VISIBLE_MS)
            if (_state.value is SpeechState.Failed) _state.value = SpeechState.Idle
        }
        scheduleRelease()
    }

    private fun onUtteranceError(utteranceId: String?) {
        val (gen, _) = parseUtteranceId(utteranceId) ?: return
        if (gen != generation.get()) return
        scope.launch {
            if (generation.get() != gen) return@launch
            val s = _state.value
            if (s is SpeechState.Speaking) fail(s.key, s.title, SpeechState.Reason.EngineError)
        }
    }

    /**
     * The started engine, or `null` when none is installed or it failed to start within
     * [ENGINE_INIT_TIMEOUT_MS]. A failed engine is shut down so the next attempt starts fresh
     * (the reader may install one meanwhile).
     */
    private suspend fun obtainEngine(): TextToSpeech? {
        val existing = engine
        val pending = engineReady
        if (existing != null && pending != null) {
            val ok = withTimeoutOrNull(ENGINE_INIT_TIMEOUT_MS) { pending.await() } == true
            if (ok) return existing
            shutdownEngine()
            return null
        }
        val ready = CompletableDeferred<Boolean>()
        val created = runCatching {
            TextToSpeech(app) { status -> ready.complete(status == TextToSpeech.SUCCESS) }
        }.getOrNull() ?: return null
        // Wired before init completes: a start-up job cancelled mid-wait hands the engine to
        // the next one through the branch above, which must find it configured.
        runCatching {
            created.setOnUtteranceProgressListener(progressListener)
            created.setAudioAttributes(SPEECH_ATTRIBUTES)
        }
        engine = created
        engineReady = ready
        val ok = withTimeoutOrNull(ENGINE_INIT_TIMEOUT_MS) { ready.await() } == true
        if (!ok) {
            if (engine === created) shutdownEngine()
            return null
        }
        return created
    }

    /**
     * Pick the voice for [detected]. Returns the detected language when the engine can't
     * speak it and the default voice reads instead, else `null`.
     */
    private fun applyVoice(tts: TextToSpeech, detected: PostLanguage.Detected?): String? {
        val wanted = detected?.takeIf { it.confidence >= PostLanguage.VOICE_CONFIDENCE }
        if (wanted != null) {
            val locale = Locale.forLanguageTag(wanted.language)
            val available = runCatching { tts.isLanguageAvailable(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            if (available >= TextToSpeech.LANG_AVAILABLE) {
                val set = runCatching { tts.setLanguage(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
                if (set >= TextToSpeech.LANG_AVAILABLE) return null
            }
        }
        runCatching {
            val fallback = tts.defaultVoice
            if (fallback != null) tts.setVoice(fallback) else tts.setLanguage(Locale.getDefault())
        }
        return wanted?.language
    }

    private fun requestFocus(): Boolean {
        val am = audioManager ?: return true
        if (holdingFocus) return true
        val request = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(SPEECH_ATTRIBUTES)
            .setOnAudioFocusChangeListener(focusListener, Handler(Looper.getMainLooper()))
            .build()
            .also { focusRequest = it }
        holdingFocus = runCatching { am.requestAudioFocus(request) }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED) ==
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return holdingFocus
    }

    private fun abandonFocus() {
        if (!holdingFocus) return
        holdingFocus = false
        val request = focusRequest ?: return
        runCatching { audioManager?.abandonAudioFocusRequest(request) }
    }

    private fun scheduleRelease() {
        releaseJob?.cancel()
        releaseJob = scope.launch {
            delay(IDLE_RELEASE_MS)
            if (!_state.value.isActive()) shutdownEngine()
        }
    }

    private fun shutdownEngine() {
        val tts = engine ?: return
        engine = null
        engineReady = null
        runCatching { tts.shutdown() }
    }

    private fun SpeechState.isActive(): Boolean = this is SpeechState.Preparing || this is SpeechState.Speaking

    private companion object {
        /** Engine shut down after this long without reading. */
        const val IDLE_RELEASE_MS = 60_000L

        /** A failure stays on the strip this long. */
        const val FAILED_VISIBLE_MS = 4_000L

        /** An engine that hasn't called back by then counts as missing. */
        const val ENGINE_INIT_TIMEOUT_MS = 8_000L

        /** The platform's documented limit, used if the static call fails. */
        const val DEFAULT_MAX_INPUT = 4000

        val SPEECH_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        fun keyOf(post: TimelinePost) = SpeechKey(post.chatId, post.id)

        fun utteranceId(generation: Int, index: Int) = "hortay-post:$generation:$index"

        fun parseUtteranceId(id: String?): Pair<Int, Int>? {
            val parts = id?.split(':') ?: return null
            if (parts.size != 3 || parts[0] != "hortay-post") return null
            val gen = parts[1].toIntOrNull() ?: return null
            val index = parts[2].toIntOrNull() ?: return null
            return gen to index
        }
    }
}
