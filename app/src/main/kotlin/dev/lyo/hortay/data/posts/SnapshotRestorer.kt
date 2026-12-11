package dev.lyo.hortay.data.posts

import android.util.Log
import dev.lyo.hortay.data.PostFilterStrategy
import dev.lyo.hortay.data.TimelinePost
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.toPersistentList

/**
 * Cold-start snapshot helpers and the canonical raw → live-feed fold.
 *
 * Lives next to [PostsRepository] in the same package so the class can keep
 * the cache / mutex / scope ownership while the pure pieces (decision logic
 * on a snapshot of the feed list) stay independently unit-testable.
 *
 *  - [foldRawIntoCurrent] — single merge primitive used by refresh / deep
 *    load / pagination / live ingest / snapshot upgrade. Same partial-album
 *    downgrade guard + album-id-aware dedup the long-form KDoc below
 *    describes.
 */

/**
 * Album-aware fold of a fresh per-message batch into the live feed snapshot.
 *
 * Canonical merge for every code path that ingests a `GetChatHistory` /
 * `SearchChatMessages` result into [PostsRepository]'s `_posts`: full-feed
 * refresh, single-channel deep load, and pagination. They all share two hazards.
 *
 *  1. **Partial-album downgrade.** [raw] is the per-message expansion of an
 *     album: 5 [TimelinePost]s with [TimelinePost.mediaAlbumId] set, each
 *     carrying a 1-item album content. `AlbumCoalescer.coalesce`
 *     normally plugs members lost to the GetChatHistory window edge, but its
 *     surround fetch can come up short — TDLib FLOOD_WAIT, transient network
 *     blip, or members aged out of the local store. The naive merge ("drop any
 *     current entry that overlaps raw, re-run PostFilterStrategy") then replaces
 *     a known-complete 5-photo merged anchor with a single raw fragment;
 *     mergeAlbumMembers passes a 1-member group through unchanged and the user
 *     sees a 1-photo card. A subsequent `saveSnapshotNow` persists
 *     `albumMessageIds=[]`, the next cold start restores 1 message and never
 *     re-discovers the siblings — stable corruption.
 *
 *  2. **Album duplication on append.** Pagination paths used to drop only
 *     entries whose `(chatId, id)` matched something in `current`, but `current`
 *     only carries the anchor's id. Other album members slipped through, and
 *     PostFilterStrategy would mergeAlbumMembers([merged-anchor (5 items), M2,
 *     M3, M4, M5]) → 5 items flat-mapped from anchor + 1 each from M2..M5 = 9
 *     items with duplicates.
 *
 * Strategy:
 *  - For every (chatId, mediaAlbumId) raw covers, count members against the
 *    known [TimelinePost.albumMessageIds] size on the existing merged anchor.
 *    Strictly fewer raw members than known size → partial → drop the raw
 *    fragment, preserve the anchor.
 *  - Drop existing entries whose anchor.id OR any albumMessageIds member is in
 *    raw's per-message id set, so a raw batch covering the full album cleanly
 *    replaces the anchor instead of stacking on top of it.
 *  - A standalone raw entry older by editDate than the feed's copy keeps the feed's
 *    edited content (see [keepNewerEdit]); its counters still come from raw.
 *  - Run [PostFilterStrategy.apply] on the union; it re-merges album members,
 *    drops Unsupported, and resorts.
 */
internal fun foldRawIntoCurrent(
    current: PersistentList<TimelinePost>,
    raw: List<TimelinePost>,
): PersistentList<TimelinePost> {
    val rawByAlbum = raw
        .filter { it.mediaAlbumId != 0L }
        .groupBy { it.chatId to it.mediaAlbumId }
    val knownAlbumSizes = current
        .filter { it.albumMessageIds.size > 1 }
        .associate { (it.chatId to it.mediaAlbumId) to it.albumMessageIds.size }
    val partialAlbumKeys = rawByAlbum.entries
        .mapNotNullTo(HashSet()) { (key, members) ->
            val knownSize = knownAlbumSizes[key]
            // Count member ids, not raw entries: on the snapshot-restore path raw
            // is the live feed, where a merged card is ONE entry standing for
            // albumMessageIds.size members. Counting entries would flag a complete
            // live card as "partial" against a merged current copy and drop it.
            val rawMemberCount = members.flatMapTo(HashSet()) { it.memberIds() }.size
            if (knownSize != null && rawMemberCount < knownSize) key else null
        }
    if (partialAlbumKeys.isNotEmpty()) {
        // Surface this — partial coverage is the symptom of an album that's
        // either aging out of the channel's window or hitting transient
        // FLOOD_WAIT in AlbumCoalescer.coalesce. Either way the existing merged
        // anchor is the more reliable rendering and we skip the raw fragment;
        // the next refresh that catches the album whole will overwrite cleanly.
        // runCatching keeps the helper unit-testable on the JVM where the
        // android.util.Log static stubs throw "not mocked" by default.
        runCatching {
            Log.w("PostsRepository", "preserving ${partialAlbumKeys.size} merged album(s) over partial raw batch")
        }
    }
    val rawSafe = if (partialAlbumKeys.isEmpty()) raw
        else raw.filterNot { (it.chatId to it.mediaAlbumId) in partialAlbumKeys }

    // Every member id of a raw entry counts as fresh, not just its anchor id. Raw
    // is usually per-message, but [PostsRepository.mergeSnapshotIntoFeed] folds the
    // LIVE feed in as raw, and that holds already-merged album cards. Keying on the
    // anchor alone let the snapshot's unmerged M2..Mn survive `keptOld`, and
    // mergeAlbumMembers flat-mapped the merged card's n items plus n-1 fragments
    // again (5-photo album → 9 photos). A degraded live stub (one member,
    // albumMessageIds empty or [id]) still covers only its own id, so the snapshot's
    // other members survive and complete the album.
    val freshKeys = rawSafe.flatMapTo(HashSet()) { post -> post.memberIds().map { post.chatId to it } }
    val keptOld = current.filterNot { post ->
        // Match against EVERY member id, not just the anchor — otherwise a raw
        // batch that contains the album's non-anchor members slips past the
        // de-dup and PostFilterStrategy ends up merging the existing anchor
        // with raw fragments of itself, doubling the items list.
        val keys = post.albumMessageIds.ifEmpty { listOf(post.id) }
        keys.any { id -> (post.chatId to id) in freshKeys }
    }
    // Carry archive-derived state (revisionCount, isDeleted) forward when a raw
    // batch replaces a post we already had in memory. MessageMapper rebuilds posts
    // from TdApi.Message with revisionCount = 0 — without this merge, every PTR /
    // scroll-up / cold-start-backfill resets the EditedChip counter to zero even
    // though [handleContentChanged] correctly bumped it on the original update.
    val carryByKey = HashMap<Pair<Long, Long>, TimelinePost>(current.size)
    current.forEach { post ->
        val keys = post.albumMessageIds.ifEmpty { listOf(post.id) }
        keys.forEach { id -> carryByKey[post.chatId to id] = post }
    }
    val rawMerged = rawSafe.map { fresh ->
        val carry = carryByKey[fresh.chatId to fresh.id]
            ?: fresh.albumMessageIds.firstNotNullOfOrNull { id -> carryByKey[fresh.chatId to id] }
        if (carry == null) fresh
        else fresh.keepNewerEdit(carry).copy(
            revisionCount = maxOf(fresh.revisionCount, carry.revisionCount),
            isDeleted = carry.isDeleted || fresh.isDeleted,
        )
    }
    return PostFilterStrategy.apply(rawMerged + keptOld).toPersistentList()
}

/**
 * Guards a standalone post against a stale history page: when [carry] (the feed's copy)
 * carries a later [TimelinePost.editDate] than this freshly mapped entry, the page was
 * mapped before an `UpdateMessageEdited` / `UpdateMessageContent` that the live handlers
 * already applied, but published after it. Replacing by key unconditionally put the old
 * text back until the next refresh.
 *
 * Only the edit-owned fields come from [carry]: content with its ephemeral side
 * ([TimelinePost.ephemeralOriginal] / [TimelinePost.protectedContent] travel with
 * [TimelinePost.content], see EphemeralContent), the inline keyboard an edit carries, and
 * the edit date itself. Everything else stays fresh: the stale-edit page is still the
 * newest read of views, forwards, reactions, comment counters, pin state and sender
 * metadata, and keeping the feed copy wholesale would roll those back instead.
 *
 * Albums are left alone. A merged card's editDate stands for the member an edit stamped,
 * a raw member's for itself, so the two are not comparable, and splicing a merged card's
 * content into one member would make `PostFilterStrategy.mergeAlbumMembers` stack its
 * items on top of the siblings'. Album edits re-ingest the whole group from
 * `GetMessage` (see `PostsRepository.handleContentChanged`), which lands after the edit.
 *
 * Pure: a function of the two entries, safe inside a StateFlow `update` lambda.
 */
private fun TimelinePost.keepNewerEdit(carry: TimelinePost): TimelinePost {
    if (mediaAlbumId != 0L || carry.mediaAlbumId != 0L) return this
    if (carry.id != id || carry.editDate <= editDate) return this
    return copy(
        content = carry.content,
        editDate = carry.editDate,
        inlineKeyboard = carry.inlineKeyboard,
        protectedContent = carry.protectedContent,
        ephemeralOriginal = carry.ephemeralOriginal,
    )
}

/** Every message id a feed entry stands for: all album members of a merged card, else its own id. */
private fun TimelinePost.memberIds(): List<Long> = albumMessageIds.ifEmpty { listOf(id) }

/**
 * Message ids of [chatId] that a fold made newly present in the feed: every member
 * id (album members expanded via [TimelinePost.albumMessageIds]) in [after] that no
 * entry of [before] covered. Unlike an anchor-id diff this includes album members
 * 2..n of a freshly merged card, and the members a degraded album card gains when its
 * siblings arrive later — the archive baseline in [PostsRepository] keys on it.
 * Pure: safe to call inside a StateFlow `update` lambda.
 */
internal fun newlyAddedMemberIds(
    before: List<TimelinePost>,
    after: List<TimelinePost>,
    chatId: Long,
): Set<Long> {
    val known = HashSet<Long>()
    for (post in before) if (post.chatId == chatId) known.addAll(post.memberIds())
    val added = HashSet<Long>()
    for (post in after) {
        if (post.chatId != chatId) continue
        for (id in post.memberIds()) if (id !in known) added.add(id)
    }
    return added
}
