package dev.lyo.hortay.data

import androidx.compose.runtime.Immutable
import org.drinkless.tdlib.TdApi

/**
 * The queue of the inline audio session ("Up next", auto-advance, previous / next on the
 * mini-player, the Now playing sheet and the notification): the playable messages of the same
 * family as the current track in the same chat (and thread) — a channel of podcast episodes, a
 * run of voice notes, an artist's album posted as one group of files or as consecutive audio
 * posts plays through like Telegram's.
 *
 * ONE `searchChatMessages` per lookup, filtered server-side by
 * [TdApi.SearchMessagesFilterVoiceAndVideoNote] or [TdApi.SearchMessagesFilterAudio], returns a
 * whole WINDOW of up to [QUEUE_WINDOW] messages ([windowAfter]: newer than the anchor, oldest
 * first; [windowBefore]: older). The session caches the window per current track and walks it,
 * so a run of tracks costs one request, not one per track; it asks again only when the cached
 * window runs out. Lookups happen only on demand: a track ending on its own, a next / previous
 * press, or the reader opening the Now playing sheet — never a cold-start fan-out, never a
 * background prefetch, never polling — so they sit outside that rule (see ARCHITECTURE.md →
 * TDLib usage). They go through [TdSender] and the global FLOOD_WAIT gate in [TdClient.send];
 * the session also skips them while the gate is armed and keeps one in flight. A failure
 * (including FLOOD_WAIT) is logged and answers "nothing there"; playback just stops at the end
 * as it always did. Stateless itself: the cache lives in the session and goes with it.
 */
class AudioQueueRepository(private val td: TdSender) {

    /**
     * Up to [QUEUE_WINDOW] playable messages NEWER than [messageId] in [chatId], oldest first —
     * of the voice / round-video family when [music] is false, audio tracks when true. Empty
     * when there are none, `null` when the lookup failed. [threadId] narrows the search to a
     * thread.
     */
    suspend fun windowAfter(chatId: Long, messageId: Long, threadId: Long?, music: Boolean): List<QueuedAudio>? =
        // A negative offset returns messages NEWER than fromMessageId (plus it); TDLib
        // requires limit > -offset.
        search(chatId, messageId, threadId, music, offset = -QUEUE_WINDOW, limit = QUEUE_WINDOW + 1)
            ?.let { upcomingWindow(it, messageId) }

    /**
     * Up to [QUEUE_WINDOW] playable messages OLDER than [messageId], oldest first (so the last
     * one is the track right before it). Same family, thread and failure rules as [windowAfter].
     */
    suspend fun windowBefore(chatId: Long, messageId: Long, threadId: Long?, music: Boolean): List<QueuedAudio>? =
        // Offset 0 starts at fromMessageId and walks back in history.
        search(chatId, messageId, threadId, music, offset = 0, limit = QUEUE_WINDOW)
            ?.let { olderWindow(it, messageId) }

    private suspend fun search(
        chatId: Long,
        messageId: Long,
        threadId: Long?,
        music: Boolean,
        offset: Int,
        limit: Int,
    ): List<QueuedAudio>? =
        suspendRunCatching {
            td.send(
                TdApi.SearchChatMessages(
                    chatId,
                    threadId?.let { TdApi.MessageTopicThread(it) },
                    /* query */ "",
                    /* senderId */ null,
                    messageId,
                    offset,
                    limit,
                    if (music) TdApi.SearchMessagesFilterAudio() else TdApi.SearchMessagesFilterVoiceAndVideoNote(),
                ),
            )
        }
            .warnUnlessCancelled(TAG, "search($chatId, $messageId, $offset)")
            .getOrNull()
            ?.messages
            ?.mapNotNull { it.toQueuedAudio() }

    private companion object {
        const val TAG = "AudioQueue"

        /**
         * Messages fetched per lookup: an album of a dozen tracks, or a long run of voice notes,
         * fits in one request, and a few unplayable ones in between are skipped.
         */
        const val QUEUE_WINDOW = 20
    }
}

/** What kind of message a [QueuedAudio] is. */
enum class QueuedKind { Voice, VideoNote, Audio }

/** One playable message the session can start next. */
@Immutable
data class QueuedAudio(
    val chatId: Long,
    val messageId: Long,
    val kind: QueuedKind,
    val fileId: Int,
    val durationSec: Int,
    /** Track title (audio only; blank for voice / round video, which title themselves by kind). */
    val title: String = "",
    val performer: String? = null,
    /** Album cover (audio) or the round video's poster. */
    val artwork: TdMedia? = null,
)

/**
 * The next message to play after [currentId]: the one with the smallest id above it. TDLib's
 * window may include [currentId] itself and, on a misbehaving answer, older messages — both
 * are skipped. Pure, for the unit tests.
 */
internal fun pickNextMessage(candidates: List<QueuedAudio>, currentId: Long): QueuedAudio? =
    upcomingWindow(candidates, currentId).firstOrNull()

/**
 * The messages of a lookup newer than [currentId], oldest first, each once. TDLib's answer may
 * include [currentId] itself and, on a misbehaving answer, older messages — both are dropped.
 */
internal fun upcomingWindow(candidates: List<QueuedAudio>, currentId: Long): List<QueuedAudio> =
    candidates.filter { it.messageId > currentId }.distinctBy { it.messageId }.sortedBy { it.messageId }

/** The messages of a lookup older than [currentId], oldest first, each once. */
internal fun olderWindow(candidates: List<QueuedAudio>, currentId: Long): List<QueuedAudio> =
    candidates.filter { it.messageId < currentId }.distinctBy { it.messageId }.sortedBy { it.messageId }

/** A voice note, round video or audio track with a playable file; anything else is `null`. */
internal fun TdApi.Message.toQueuedAudio(): QueuedAudio? = when (val c = content) {
    is TdApi.MessageVoiceNote -> c.voiceNote.voice?.id?.takeIf { it != 0 }?.let { fileId ->
        QueuedAudio(chatId, id, QueuedKind.Voice, fileId, c.voiceNote.duration)
    }
    is TdApi.MessageVideoNote -> c.videoNote.video?.id?.takeIf { it != 0 }?.let { fileId ->
        QueuedAudio(
            chatId,
            id,
            QueuedKind.VideoNote,
            fileId,
            c.videoNote.duration,
            artwork = c.videoNote.thumbnail?.toMedia(),
        )
    }
    is TdApi.MessageAudio -> c.audio.audio?.id?.takeIf { it != 0 }?.let { fileId ->
        QueuedAudio(
            chatId,
            id,
            QueuedKind.Audio,
            fileId,
            c.audio.duration,
            title = c.audio.title.orEmpty().ifBlank { c.audio.fileName.orEmpty() },
            performer = c.audio.performer?.takeIf { it.isNotBlank() },
            artwork = c.audio.albumCoverMedia(),
        )
    }
    else -> null
}
