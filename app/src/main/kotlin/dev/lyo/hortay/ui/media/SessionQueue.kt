package dev.lyo.hortay.ui.media

import dev.lyo.hortay.data.AudioQueueRepository
import dev.lyo.hortay.data.QueuedAudio
import dev.lyo.hortay.data.QueuedKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The [AudioPlaybackSession]'s queue holder: the current [PlayQueue] and the look-ups that
 * extend it through [AudioQueueRepository]. Main thread only (the session's scope).
 *
 * One look-up at a time, newer or older ([lookupJob]): a second caller (auto-next while the
 * sheet's "Up next" look-up runs, a second next press) awaits the one in flight instead of
 * sending another request. A look-up is skipped while TDLib's FLOOD_WAIT gate is armed
 * ([floodGateArmed]) — it would only sleep in the gate and start a track minutes later — and
 * dropped after [timeoutMs]. Its result lands only on the queue it started from: a fresh tap
 * meanwhile replaced the queue, and a stale window must not be glued onto the new one. Comment
 * sources never look up (no thread id to keep the search inside the thread), nor do guest or
 * rich-block tracks (no source at all).
 */
internal class SessionQueue(
    private val scope: CoroutineScope,
    private val repo: AudioQueueRepository?,
    private val floodGateArmed: () -> Boolean,
    private val timeoutMs: Long,
) {
    val state = MutableStateFlow(PlayQueue.EMPTY)

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private var lookupJob: Deferred<Unit>? = null

    /** The source a look-up may start from: a channel post (not a comment) of [entry]. */
    fun lookupRef(entry: QueueEntry?): AudioPlaybackSession.MessageRef? {
        if (repo == null) return null
        return entry?.track?.source?.takeIf { !it.isComment }
    }

    /** Whether "next" can reach another track: one is queued, or a look-up may find one. */
    fun canNext(): Boolean {
        val queue = state.value
        return queue.next != null || (!queue.newerExhausted && lookupRef(queue.entries.lastOrNull()) != null)
    }

    /** Whether a look-up of older tracks may run for the queue's first entry. */
    fun canLookupOlder(): Boolean {
        val queue = state.value
        return !queue.olderExhausted && lookupRef(queue.entries.firstOrNull()) != null
    }

    /** Whether "previous" can reach another track (else it only restarts the loaded one). */
    fun canPrevious(): Boolean = state.value.previous != null || canLookupOlder()

    /** Extend the queue past its last entry with ONE look-up (or join the one in flight). */
    suspend fun fetchNewer() = runLookup(newer = true)

    /** Extend the queue before its first entry with ONE look-up (or join the one in flight). */
    suspend fun fetchOlder() = runLookup(newer = false)

    private suspend fun runLookup(newer: Boolean) {
        lookupJob?.takeIf { it.isActive }?.let {
            it.await()
            return
        }
        val repo = repo ?: return
        val queue = state.value
        val anchor = (if (newer) queue.entries.lastOrNull() else queue.entries.firstOrNull()) ?: return
        val ref = lookupRef(anchor) ?: return
        if (if (newer) queue.newerExhausted else queue.olderExhausted) return
        if (floodGateArmed()) return
        val music = anchor.track.kind == AudioPlaybackSession.TrackKind.Audio
        val job = scope.async {
            _loading.value = true
            try {
                val found = withTimeoutOrNull(timeoutMs) {
                    if (newer) repo.windowAfter(ref.chatId, ref.messageId, ref.threadId, music)
                    else repo.windowBefore(ref.chatId, ref.messageId, ref.threadId, music)
                } ?: return@async
                val entries = found.map { it.toQueueEntry(ref) }
                state.update { now ->
                    val sameEnd = if (newer) now.entries.lastOrNull() === anchor else now.entries.firstOrNull() === anchor
                    when {
                        !sameEnd -> now
                        newer -> now.appendNewer(entries)
                        else -> now.prependOlder(entries)
                    }
                }
            } finally {
                _loading.value = false
            }
        }
        lookupJob = job
        job.await()
    }
}

/** A looked-up message as a queue entry; [previous] lends its thread to the new source. */
internal fun QueuedAudio.toQueueEntry(previous: AudioPlaybackSession.MessageRef): QueueEntry = QueueEntry(
    key = fileId,
    media = AudioPlaybackSession.MediaSource.TdFile(fileId),
    durationMs = durationSec * 1000L,
    track = AudioPlaybackSession.TrackInfo(
        title = title,
        performer = performer,
        kind = when (kind) {
            QueuedKind.Voice -> AudioPlaybackSession.TrackKind.Voice
            QueuedKind.VideoNote -> AudioPlaybackSession.TrackKind.VideoNote
            QueuedKind.Audio -> AudioPlaybackSession.TrackKind.Audio
        },
        artwork = artwork,
        source = AudioPlaybackSession.MessageRef(chatId, messageId, threadId = previous.threadId),
    ),
)
