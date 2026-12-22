package dev.lyo.hortay.data.transcribe

import android.os.SystemClock
import android.util.Log
import dev.lyo.hortay.data.TdClient
import dev.lyo.hortay.data.TdSender
import dev.lyo.hortay.data.suspendRunCatching
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.drinkless.tdlib.TdApi

/**
 * Telegram's own speech recognition (`recognizeSpeech`) — the "Telegram" source.
 *
 * One user-initiated request per tap, through [TdSender] (the [TdClient] FLOOD_WAIT gate).
 * Flow of one request:
 *
 *  1. `GetMessageLocally` (offline, bypasses the gate): a message recognised before — by this
 *     app or another client — already carries `speechRecognitionResult` in its voice / video
 *     note, and no request is spent.
 *  2. Rate limit armed ([floodWaitUntilMs] in the future) → [FailReason.RateLimited] at once,
 *     instead of parking a tap behind a minutes-long sanction.
 *  3. Subscribe to `updateMessageContent` for that message FIRST, then send `RecognizeSpeech`
 *     (td_api.tl: the result arrives "through updateMessageContent"; it may land before the
 *     `ok`). `Pending.partialText` streams as [TranscriptionState.Working.partial]; `Text`
 *     settles; `Error` maps like a request error.
 *  4. Nothing settled after [RESULT_TIMEOUT_MS] → [FailReason.Other].
 *
 * Non-Premium accounts get a weekly trial: `updateSpeechRecognitionTrial` is collected into
 * [trial] by [bind] (must run at graph build — TDLib sends it once, early, and [TdSender.updates]
 * has no replay). A request over the trial is refused by the server; its error is mapped to
 * [UnavailableReason.PremiumRequired] / [UnavailableReason.TooLong].
 */
class TelegramTranscriber(
    private val td: TdSender,
    private val floodWaitUntilMs: () -> Long,
    /** Same timebase as [floodWaitUntilMs]: [TdClient.floodWaitUntilMs] is monotonic, not wall clock. */
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
) : VoiceTranscriber {

    private val _trial = MutableStateFlow<SpeechTrial?>(null)
    val trial: StateFlow<SpeechTrial?> = _trial.asStateFlow()

    fun bind(scope: CoroutineScope) {
        scope.launch {
            td.updates.filterIsInstance<TdApi.UpdateSpeechRecognitionTrial>().collect { u ->
                _trial.value = SpeechTrial(
                    maxMediaDurationSec = u.maxMediaDuration,
                    weeklyCount = u.weeklyCount,
                    leftCount = u.leftCount,
                    nextResetDate = u.nextResetDate,
                )
            }
        }
    }

    /** Session end: the next account receives its own trial update. */
    fun clear() {
        _trial.value = null
    }

    override fun transcribe(request: TranscriptionRequest): Flow<TranscriptionState> = channelFlow {
        if (!request.telegramMessage) {
            send(TranscriptionState.Unavailable(UnavailableReason.NoPack))
            return@channelFlow
        }
        val key = request.key
        val local = suspendRunCatching { td.send(TdApi.GetMessageLocally(key.chatId, key.messageId)) }.getOrNull()
        when (val known = local?.content?.speechResult()) {
            is TdApi.SpeechRecognitionResultText -> {
                send(TranscriptionState.Done(known.text.orEmpty().trim(), TranscriptSource.Telegram))
                return@channelFlow
            }
            else -> Unit
        }
        val trialNow = _trial.value
        if (trialNow != null && trialNow.weeklyCount > 0 && trialNow.leftCount == 0 &&
            trialNow.maxMediaDurationSec in 1 until request.durationSec
        ) {
            // Over the trial's duration cap with nothing left: the server would refuse anyway.
            send(TranscriptionState.Unavailable(UnavailableReason.PremiumRequired))
            return@channelFlow
        }
        if (floodWaitUntilMs() > nowMs()) {
            send(TranscriptionState.Failed(FailReason.RateLimited, TranscriptSource.Telegram))
            return@channelFlow
        }
        send(TranscriptionState.Working(TranscriptSource.Telegram))

        val terminal = CompletableDeferred<TranscriptionState>()
        val listener = launch(start = CoroutineStart.UNDISPATCHED) {
            td.updates.filterIsInstance<TdApi.UpdateMessageContent>().collect { u ->
                if (u.chatId != key.chatId || u.messageId != key.messageId) return@collect
                when (val r = u.newContent?.speechResult()) {
                    is TdApi.SpeechRecognitionResultPending ->
                        send(TranscriptionState.Working(TranscriptSource.Telegram, partial = r.partialText?.takeIf { it.isNotBlank() }))
                    is TdApi.SpeechRecognitionResultText ->
                        terminal.complete(textState(r.text))
                    is TdApi.SpeechRecognitionResultError ->
                        terminal.complete(mapError(r.error?.code ?: 0, r.error?.message.orEmpty()))
                    else -> Unit
                }
            }
        }
        val sent = suspendRunCatching { td.send(TdApi.RecognizeSpeech(key.chatId, key.messageId)) }
        sent.exceptionOrNull()?.let { e ->
            val state = if (e is TdClient.TdException) mapError(e.code, e.message.orEmpty()) else {
                Log.w(TAG, "recognizeSpeech failed", e)
                TranscriptionState.Failed(FailReason.Other, TranscriptSource.Telegram)
            }
            terminal.complete(state)
        }
        val result = withTimeoutOrNull(RESULT_TIMEOUT_MS) { terminal.await() }
            ?: TranscriptionState.Failed(FailReason.Other, TranscriptSource.Telegram)
        listener.cancel()
        send(result)
    }

    private fun textState(text: String?): TranscriptionState {
        val t = text.orEmpty().trim()
        return if (t.isEmpty()) {
            TranscriptionState.Failed(FailReason.NoSpeech, TranscriptSource.Telegram)
        } else {
            TranscriptionState.Done(t, TranscriptSource.Telegram)
        }
    }

    companion object {
        private const val TAG = "TelegramTranscriber"

        /** Server-side recognition of a long voice note can take a while; past this, give up. */
        const val RESULT_TIMEOUT_MS = 90_000L

        internal fun TdApi.MessageContent.speechResult(): TdApi.SpeechRecognitionResult? = when (this) {
            is TdApi.MessageVoiceNote -> voiceNote?.speechRecognitionResult
            is TdApi.MessageVideoNote -> videoNote?.speechRecognitionResult
            else -> null
        }

        /**
         * Telegram's error strings for `messages.transcribeAudio` / TDLib's own checks. Matched on
         * the error TEXT only for classification — FLOOD_WAIT itself is recognised by code, as
         * [TdClient.isFloodWaitCode] requires.
         */
        internal fun mapError(code: Int, message: String): TranscriptionState {
            val m = message.uppercase()
            return when {
                TdClient.isFloodWaitCode(code) ->
                    TranscriptionState.Failed(FailReason.RateLimited, TranscriptSource.Telegram)
                "TOO_LONG" in m ->
                    TranscriptionState.Unavailable(UnavailableReason.TooLong)
                "PREMIUM" in m || "TRIAL" in m || code == 403 ->
                    TranscriptionState.Unavailable(UnavailableReason.PremiumRequired)
                "EMPTY" in m || "NO_SPEECH" in m ->
                    TranscriptionState.Failed(FailReason.NoSpeech, TranscriptSource.Telegram)
                else -> {
                    Log.w(TAG, "recognizeSpeech error $code")
                    TranscriptionState.Failed(FailReason.Other, TranscriptSource.Telegram)
                }
            }
        }
    }
}
