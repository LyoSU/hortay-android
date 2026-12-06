package dev.lyo.hortay.data.transcribe

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.Flow

/**
 * Identity of a transcribed message. In TDLib mode the real chat / message ids; in guest mode
 * the channel id and post number of the t.me page ([dev.lyo.hortay.ui.media.GuestTrackId]).
 * The two id spaces never collide in practice and the cache is wiped on logout anyway.
 */
@Immutable
data class TranscriptKey(val chatId: Long, val messageId: Long)

/** Where a transcript came from — shown under the text as "Telegram" / "On device". */
enum class TranscriptSource { Telegram, OnDevice }

/** What the user asked to transcribe. */
@Immutable
data class TranscriptionRequest(
    val key: TranscriptKey,
    val kind: Kind,
    val durationSec: Int,
    /** TDLib file of the voice note / round video; null in guest mode. */
    val fileId: Int?,
    /** Guest-mode stream URL (t.me CDN); null in TDLib mode. */
    val remoteUrl: String?,
    /** True for a real TDLib message: Telegram's RecognizeSpeech is possible. */
    val telegramMessage: Boolean,
) {
    enum class Kind { Voice, RoundVideo }
}

@Immutable
sealed interface TranscriptionState {
    data object Idle : TranscriptionState

    /**
     * Running. [progress] 0..1 when the source reports one (on-device), null otherwise;
     * [partial] is Telegram's provisional text while its recognition is pending.
     */
    data class Working(
        val source: TranscriptSource,
        val progress: Float? = null,
        val partial: String? = null,
    ) : TranscriptionState

    data class Done(val text: String, val source: TranscriptSource) : TranscriptionState

    /** Can't be done right now for a reason the reader can act on (or not); not an error. */
    data class Unavailable(val reason: UnavailableReason) : TranscriptionState

    data class Failed(val reason: FailReason, val source: TranscriptSource?) : TranscriptionState
}

enum class UnavailableReason {
    /** No speech pack installed and Telegram can't be used (guest mode, or no trial left). */
    NoPack,
    /** Telegram transcription needs Premium (the weekly trial is used up or not offered). */
    PremiumRequired,
    /** Longer than the source accepts (Telegram's trial limit, or the on-device cap). */
    TooLong,
}

enum class FailReason {
    /** The audio file couldn't be fetched or decoded. */
    Audio,
    /** Telegram's rate limit is armed. */
    RateLimited,
    /** Recognition ran and heard nothing. */
    NoSpeech,
    /** Anything else. */
    Other,
}

/**
 * Telegram's weekly transcription trial for non-Premium accounts (`updateSpeechRecognitionTrial`).
 * [weeklyCount] 0 means the account gets no trial.
 */
@Immutable
data class SpeechTrial(
    val maxMediaDurationSec: Int,
    val weeklyCount: Int,
    val leftCount: Int,
    /** Unix seconds when [leftCount] resets; 0 when unknown. */
    val nextResetDate: Int,
)

/** One transcription source, or the composite of both. */
interface VoiceTranscriber {
    /**
     * Cold flow: collecting starts the work, cancelling the collector stops it. Ends with a
     * terminal state ([TranscriptionState.Done], [TranscriptionState.Unavailable] or
     * [TranscriptionState.Failed]).
     */
    fun transcribe(request: TranscriptionRequest): Flow<TranscriptionState>
}
