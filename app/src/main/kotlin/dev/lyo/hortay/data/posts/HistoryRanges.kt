package dev.lyo.hortay.data.posts

import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * A run of one channel's history that a `GetChatHistory` page proved contiguous: every
 * message with an id in `[low, high]` that still exists is in the post pool (or was a
 * non-card message — service, unsupported, album sibling — the page also returned).
 *
 * [open] marks the head run: the one loaded from the channel's newest message. Live
 * arrivals extend it, so its [high] is only the newest id a page carried, not a boundary.
 */
@Immutable
data class HistoryRange(val low: Long, val high: Long, val open: Boolean = false)

/**
 * The unloaded stretch between two [HistoryRange]s of one channel: messages with ids in
 * `(olderRangeHigh, newerRangeLow)` may exist but were never fetched. A screen can show a
 * loader at either edge; [PostsRepository.loadOlder] with `anchorMessageId = newerRangeLow`
 * fills it from above, [PostsRepository.loadNewerGap] with `anchorMessageId = olderRangeHigh`
 * from below.
 */
@Immutable
data class HistoryGap(val newerRangeLow: Long, val olderRangeHigh: Long)

/**
 * Per-channel contiguous history runs, kept so channel paging never skips a stretch.
 *
 * Why it exists: the post pool holds a channel's posts from several disjoint sources — the
 * head load ([PostsRepository.loadChannelHistory], 80 newest), a jump to a pinned post / reply /
 * search hit ([PostsRepository.loadHistoryAround], an "island" deep in the history), the
 * cold-start `lastMessage`, the snapshot. Older paging used to anchor on the oldest post of the
 * chat anywhere in the pool, so after a jump it paged BELOW the island and everything between
 * the island and the head stayed unreachable for the session; the same hole opened without a
 * jump whenever the pool already held older posts and more than a head page had arrived since.
 * Tracking which runs a page proved contiguous lets paging continue from the bottom of the run
 * the reader is in, and lets a gap between two runs be filled from either side.
 *
 * Only history pages record runs. Message ids are never compared for adjacency: a channel's
 * ids skip deleted messages, so "id + 1 is missing" proves nothing (ARCHITECTURE.md →
 * "Read without joining": no deletion inference from id gaps). Two runs merge only when they
 * overlap. Session state: [clear] on logout.
 *
 * Writes go through [MutableStateFlow.update] with pure lambdas (the same CAS discipline as
 * the post pool), so concurrent pages of one chat never lose a run.
 */
class HistoryRanges {

    private val _ranges = MutableStateFlow<PersistentMap<Long, ImmutableList<HistoryRange>>>(persistentMapOf())

    /** Every chat's runs, newest first. */
    val ranges: StateFlow<PersistentMap<Long, ImmutableList<HistoryRange>>> = _ranges.asStateFlow()

    fun of(chatId: Long): List<HistoryRange> = _ranges.value[chatId].orEmpty()

    /** The run holding [messageId], if a page ever proved one around it. */
    fun containing(chatId: Long, messageId: Long): HistoryRange? =
        of(chatId).firstOrNull { messageId in it.low..it.high }

    fun gaps(chatId: Long): List<HistoryGap> = gapsOf(of(chatId))

    /** A page proved `[low, high]` contiguous (an older page, a jump window, a gap page). */
    fun record(chatId: Long, low: Long, high: Long) {
        if (low > high) return
        _ranges.update { all -> all.putting(chatId, addRange(all[chatId].orEmpty(), HistoryRange(low, high), head = false)) }
    }

    /**
     * A head walk proved `[low, high]` contiguous, `high` being the newest message. The old
     * head run stays open only if the new one overlaps it; otherwise it closes at its last
     * page's newest id, and the stretch in between is reported as a gap — more posts arrived
     * since than one head page holds, or the chat sat closed while they did.
     */
    fun recordHead(chatId: Long, low: Long, high: Long) {
        if (low > high) return
        _ranges.update { all -> all.putting(chatId, addRange(all[chatId].orEmpty(), HistoryRange(low, high, open = true), head = true)) }
    }

    fun clear() {
        _ranges.value = persistentMapOf()
    }

    internal companion object {
        /**
         * Inserts [range] and merges every run it overlaps. With [head] the previous open
         * run is closed first; a merge result is open when any merged part is. Returns the
         * runs newest first. Pure.
         */
        fun addRange(existing: List<HistoryRange>, range: HistoryRange, head: Boolean): ImmutableList<HistoryRange> {
            var merged = range
            val rest = ArrayList<HistoryRange>(existing.size)
            for (r in existing) {
                val current = if (head && r.open) r.copy(open = false) else r
                if (current.low <= merged.high && merged.low <= current.high) {
                    merged = HistoryRange(
                        low = minOf(current.low, merged.low),
                        high = maxOf(current.high, merged.high),
                        open = current.open || merged.open,
                    )
                } else {
                    rest += current
                }
            }
            // A merge can make the result overlap a run it skipped earlier in the loop.
            val again = rest.filter { it.low <= merged.high && merged.low <= it.high }
            if (again.isNotEmpty()) {
                val remaining = rest - again.toSet()
                val widened = again.fold(merged) { acc, r ->
                    HistoryRange(minOf(acc.low, r.low), maxOf(acc.high, r.high), acc.open || r.open)
                }
                return (remaining + widened).sortedByDescending { it.high }.toPersistentList()
            }
            return (rest + merged).sortedByDescending { it.high }.toImmutableList()
        }

        /** Gaps between consecutive runs, newest first. Pure. */
        fun gapsOf(ranges: List<HistoryRange>): List<HistoryGap> {
            if (ranges.size < 2) return persistentListOf()
            val sorted = ranges.sortedByDescending { it.high }
            return sorted.zipWithNext { newer, older -> HistoryGap(newerRangeLow = newer.low, olderRangeHigh = older.high) }
        }
    }
}
