package dev.lyo.hortay.data

import kotlinx.collections.immutable.toImmutableList

/**
 * Feed-shaping rules applied right after raw → [TimelinePost] mapping.
 *
 *   1. **Drop unsupported** — service messages, sponsored, restricted; they don't belong
 *      in a Twitter-style read feed.
 *   2. **Merge media albums** — Telegram represents an album as N separate messages with
 *      the same `mediaAlbumId`. Show one card per album. `mediaAlbumId == 0` means a
 *      standalone post; never group those.
 *   3. **Sort** by date, newest first.
 */
object PostFilterStrategy {

    fun apply(raw: List<TimelinePost>): List<TimelinePost> = raw
        // Drop only the "we can't render this at all" bucket here. Service / expired-media
        // content stays in the data layer because callers want it conditionally — the
        // global timeline hides them as noise, but a single-channel filter view shows
        // them ("📌 pinned a message", "🚀 boosted") because in that context they're the
        // record of what actually happened in the channel. UI applies the contextual
        // filter (see TimelineScreen.visiblePosts).
        .filterNot { it.content is PostContent.Unsupported }
        .let(::mergeAlbums)
        // Tie-break by id descending so same-date posts have a deterministic
        // order across refreshes. Telegram channels routinely emit several
        // posts within the same whole second (cross-poster bots, schedule
        // bursts), and the upstream input order is non-deterministic — it
        // comes from a `groupBy { chatId to mediaAlbumId }` HashMap iteration
        // plus the standalones-then-grouped concat order in [mergeAlbums].
        // Without the secondary key, two posts with `date = 1715607123` would
        // swap places between refreshes, reading as "feed jumps" or "post
        // disappeared and came back lower" in the UI.
        .sortedWith(compareByDescending<TimelinePost> { it.date }.thenByDescending { it.id })

    /**
     * Group by `(chatId, mediaAlbumId)` and collapse each non-trivial group into one
     * [TimelinePost]. `internal` so [CommentsRepository.buildTree] can reuse it: a
     * discussion thread carries the same `mediaAlbumId`-marked siblings whenever a user
     * posts an album AS A COMMENT (Telegram-Android renders those as one bubble with N
     * photos, not N stacked bubbles). Single source of truth for album merging.
     */
    internal fun mergeAlbums(posts: List<TimelinePost>): List<TimelinePost> {
        val standalones = posts.filter { it.mediaAlbumId == 0L }
        val grouped = posts
            .filter { it.mediaAlbumId != 0L }
            .groupBy { it.chatId to it.mediaAlbumId }
            .map { (_, members) -> mergeAlbumMembers(members) }
        return standalones + grouped
    }

    private fun mergeAlbumMembers(members: List<TimelinePost>): TimelinePost {
        if (members.size == 1) return members.first()

        // Sort by message id, NOT by date. Telegram emits all members of an album
        // with the same `date` (whole-second resolution); a stable sortedBy { date }
        // therefore preserves whatever order the upstream stage handed us — which
        // varies between paths (refresh, snapshot restore, live ingest, pagination)
        // and HashMap groupBy iteration. The anchor (sorted.first()) flipped per
        // refresh, with three knock-on regressions:
        //   • LazyColumn key churn — anchor.id changes between renders, the card
        //     remounts mid-scroll.
        //   • Card disappears from the feed — when TimelineViewModel still tracked
        //     pending by message-id sets, a flipped anchor.id fell out of the seen
        //     set and re-surfaced under the "новi пости" pill instead of in the
        //     visible list ("пропадає все окрім одного"). The pill is now date-
        //     based (TimelineViewModel.seenHighWater) so this specific re-surface
        //     no longer happens — every member shares the same date, so an anchor
        //     flip is a no-op for pending classification — but the LazyColumn
        //     re-key churn (point 1) and the reaction-anchor mismatch (point 3)
        //     still demand a stable id, so the lowest-id sort is load-bearing.
        //   • commentCount drops to null and reactions stop counting — TDLib's
        //     interactionInfo only fills `replyInfo` / `reactions` on the FIRST
        //     message of an album (tdlib/td#2312: "only the first message in an
        //     album can receive reactions"). The first message is the lowest id;
        //     anchor-ing anything else means the per-member maxOf aggregation
        //     pulls from members that never carry the data.
        // TDLib message ids are monotonic per chat, and an album lives in one chat
        // by construction (groupBy { chatId to mediaAlbumId }), so `sortedBy { id }`
        // is canonical chronological order with no ties.
        val sorted = members.sortedBy { it.id }
        val anchor = sorted.first()

        val items = sorted.flatMap { post ->
            when (val c = post.content) {
                is PostContent.PhotoAlbum -> c.items
                is PostContent.Video -> listOf(
                    AlbumItem.Video(
                        media = c.media,
                        durationSec = c.durationSec,
                        playbackFileId = c.playbackFileId,
                        qualities = c.qualities,
                        hasSpoiler = c.hasSpoiler,
                        isSecret = c.isSecret,
                    ),
                )
                is PostContent.Animation -> listOf(
                    AlbumItem.Animation(
                        media = c.media,
                        playbackFileId = c.playbackFileId,
                        hasSpoiler = c.hasSpoiler,
                        isSecret = c.isSecret,
                        remoteVideoUrl = c.remoteVideoUrl,
                    ),
                )
                else -> emptyList()
            }
        }
        val captionCarrier = sorted.firstOrNull { it.content.captionPlain.isNotBlank() }
        val caption = captionCarrier?.content?.toFormattedCaption() ?: FormattedText.Empty
        val captionAbove = captionCarrier?.content?.captionAbove() ?: false

        // Keep the oldest member's id as the card's stable list key (so LazyColumn doesn't
        // remount when interaction-info updates land). The discussion thread, however,
        // may live on any member — we pass all ids to CommentsRepository, which probes
        // GetMessageProperties to find the canonical carrier.
        val merged = anchor.copy(
            views = members.maxOf { it.views },
            commentCount = members.mapNotNull { it.commentCount }.maxOrNull(),
            // Like the count, the repliers ride a single member of the album.
            recentRepliers = members.firstOrNull { it.recentRepliers.isNotEmpty() }?.recentRepliers ?: anchor.recentRepliers,
            reactions = members.map { it.reactions }.maxByOrNull { it.totalCount } ?: Reactions(0, emptyList()),
            albumMessageIds = sorted.map { it.id },
            isPinned = members.any { it.isPinned },
            // The keyboard rides the member that carries it; its id travels inside.
            inlineKeyboard = sorted.firstNotNullOfOrNull { it.inlineKeyboard },
        )
        if (items.isEmpty()) return mergeFileMembers(sorted, merged)
        return merged.copy(
            content = PostContent.PhotoAlbum(items = items, caption = caption, captionAbove = captionAbove),
        )
    }

    /**
     * Document / audio media groups: no member maps to an [AlbumItem], so they become a
     * [PostContent.FileAlbum] of every member in id (posting) order, each keeping its own
     * caption. Before, the card kept only the anchor's content — the first file, without
     * the caption a bot puts on the LAST member. A member already merged into a FileAlbum
     * (a re-merge of a merged card with fresh siblings) contributes its items; duplicates
     * collapse by message id. Anything else (a lone member, content that is neither a file
     * nor a file album) keeps the anchor's own content; [merged] still carries every member
     * id, so read-ack, fold dedup and the degraded-album checks stay album-aware.
     */
    private fun mergeFileMembers(sorted: List<TimelinePost>, merged: TimelinePost): TimelinePost {
        val files = ArrayList<FileAlbumItem>(sorted.size)
        for (post in sorted) {
            when (val c = post.content) {
                is PostContent.FileMember -> files += FileAlbumItem(post.id, c)
                is PostContent.FileAlbum -> files += c.items
                else -> return merged
            }
        }
        val ordered = files.distinctBy { it.messageId }.sortedBy { it.messageId }
        if (ordered.size < 2) return merged
        return merged.copy(content = PostContent.FileAlbum(ordered.toImmutableList()))
    }

    private fun PostContent.toFormattedCaption(): FormattedText = when (this) {
        is PostContent.Text -> formatted
        is PostContent.PhotoAlbum -> caption
        is PostContent.Video -> caption
        is PostContent.Animation -> caption
        is PostContent.Document -> caption
        else -> FormattedText.plain(captionPlain)
    }

    private fun PostContent.captionAbove(): Boolean = when (this) {
        is PostContent.PhotoAlbum -> captionAbove
        is PostContent.Video -> captionAbove
        is PostContent.Animation -> captionAbove
        else -> false
    }
}
