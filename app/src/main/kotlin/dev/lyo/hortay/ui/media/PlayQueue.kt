package dev.lyo.hortay.ui.media

import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList

/** One track the session can play from its queue: what [AudioPlaybackSession.toggle] takes. */
@Immutable
data class QueueEntry(
    val key: Int,
    val media: AudioPlaybackSession.MediaSource,
    val durationMs: Long,
    val track: AudioPlaybackSession.TrackInfo,
) {
    /** The owning message's id, when known (TDLib tracks); queue order follows it. */
    val messageId: Long? get() = track.source?.messageId
}

/**
 * The session's queue around the loaded track: [entries] in playback order (oldest message
 * first) and the [index] of the loaded one. Pure value, for the unit tests; the session holds
 * one and replaces it.
 *
 * Built two ways. Tapping a track starts a queue of that track alone ([single]); the first next /
 * previous / Now-playing look-up fills it from ONE `searchChatMessages` window
 * ([appendNewer] / [prependOlder]), and later steps walk the cached window without asking
 * again. "Play all" on a post of several audio files hands the album over at once ([of]), so
 * it plays through in order with no request at all (and, in guest mode, where there is no
 * look-up, at all). A look-up that found nothing newer / older marks that end [newerExhausted]
 * / [olderExhausted], so the session doesn't ask again for this queue.
 */
@Immutable
data class PlayQueue(
    val entries: PersistentList<QueueEntry> = persistentListOf(),
    val index: Int = -1,
    val newerExhausted: Boolean = false,
    val olderExhausted: Boolean = false,
) {
    val current: QueueEntry? get() = entries.getOrNull(index)
    val next: QueueEntry? get() = if (index >= 0) entries.getOrNull(index + 1) else null
    val previous: QueueEntry? get() = if (index > 0) entries[index - 1] else null

    /** The tracks after the loaded one, in playback order ("Up next"). */
    val upcoming: List<QueueEntry> get() = if (index < 0) emptyList() else entries.subList(index + 1, entries.size)

    fun indexOfKey(key: Int): Int = entries.indexOfFirst { it.key == key }

    /** The same queue with [i] as the loaded track. */
    fun moveTo(i: Int): PlayQueue = if (i in entries.indices) copy(index = i) else this

    /**
     * Add a look-up's [found] tracks after the last entry: only those newer than it (by message
     * id) and not queued yet, oldest first. Nothing new marks the newer end exhausted.
     */
    fun appendNewer(found: List<QueueEntry>): PlayQueue {
        val tailId = entries.lastOrNull()?.messageId ?: return copy(newerExhausted = true)
        val known = entries.mapNotNullTo(HashSet()) { it.messageId }
        val fresh = found
            .filter { val id = it.messageId; id != null && id > tailId && id !in known }
            .distinctBy { it.messageId }
            .sortedBy { it.messageId }
        if (fresh.isEmpty()) return copy(newerExhausted = true)
        return copy(entries = entries.addingAll(fresh))
    }

    /**
     * Add a look-up's [found] tracks before the first entry (older than it, not queued yet),
     * keeping [index] on the same track. Nothing new marks the older end exhausted.
     */
    fun prependOlder(found: List<QueueEntry>): PlayQueue {
        val headId = entries.firstOrNull()?.messageId ?: return copy(olderExhausted = true)
        val known = entries.mapNotNullTo(HashSet()) { it.messageId }
        val fresh = found
            .filter { val id = it.messageId; id != null && id < headId && id !in known }
            .distinctBy { it.messageId }
            .sortedBy { it.messageId }
        if (fresh.isEmpty()) return copy(olderExhausted = true)
        return copy(entries = entries.addingAllAt(0, fresh), index = index + fresh.size)
    }

    companion object {
        val EMPTY = PlayQueue()

        /** A queue of [entry] alone — a track the reader just tapped. */
        fun single(entry: QueueEntry): PlayQueue = PlayQueue(persistentListOf(entry), index = 0)

        /** A queue of [entries] (an album's tracks, in order) starting at [start]. */
        fun of(entries: List<QueueEntry>, start: Int): PlayQueue =
            if (entries.isEmpty()) EMPTY else PlayQueue(entries.toPersistentList(), start.coerceIn(0, entries.lastIndex))
    }
}

/** What "previous" does for the loaded track. */
internal enum class PreviousAction {
    /** Seek back to 0:00 — past the first seconds, or with nothing before it. */
    Restart,

    /** Play the track before it, already in the queue. */
    PlayCached,

    /** Look up the tracks before it (one `searchChatMessages`), then play the last of them. */
    LookupOlder,
}

/**
 * Telegram's / every music player's previous rule: [positionMs] past
 * [PREVIOUS_RESTART_THRESHOLD_MS] restarts the track; at its very start it goes to the track
 * before, from the queue when [hasCachedPrevious], else through a look-up when
 * [canLookupOlder], and restarts when neither is possible.
 */
internal fun previousAction(positionMs: Long, hasCachedPrevious: Boolean, canLookupOlder: Boolean): PreviousAction = when {
    positionMs > PREVIOUS_RESTART_THRESHOLD_MS -> PreviousAction.Restart
    hasCachedPrevious -> PreviousAction.PlayCached
    canLookupOlder -> PreviousAction.LookupOlder
    else -> PreviousAction.Restart
}

/** Past this point "previous" restarts the track instead of going back one. */
internal const val PREVIOUS_RESTART_THRESHOLD_MS = 3_000L
