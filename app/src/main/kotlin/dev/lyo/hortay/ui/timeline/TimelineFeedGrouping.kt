@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    kotlinx.coroutines.ExperimentalCoroutinesApi::class,
)

package dev.lyo.hortay.ui.timeline

import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.runtime.Immutable
import dev.lyo.hortay.data.AlbumItem
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.ReadCursors
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.isUnreadIn

/**
 * Hard cap on inline-autoplay video duration we're willing to *speculatively* prefetch the
 * playback file for. Telegram's own autoplay threshold is 60 s, but at home-DC bitrates a
 * 60 s clip is ~10 MB — too much to gamble on a post the user may never scroll to. 30 s
 * keeps speculative cost ≤ ~5 MB per pre-warmed video, which on healthy Wi-Fi is sub-second
 * and on cellular is still tolerable. Longer autoplay clips fall back to the on-mount
 * download path; the user will see the standard loading overlay if needed.
 */
private const val INLINE_PREFETCH_MAX_DURATION_SEC = 30

/**
 * The fileIds whose **poster / preview** should be eagerly downloaded when this content is
 * about to enter viewport. Intentionally excludes playback files (full videos, audio,
 * documents) — those are too big for speculative download, and the user's tap is the right
 * trigger for them. The poster is what TdMediaImage paints behind the play badge / progress
 * overlay, so warming it is what makes "scrolled into view" feel instant.
 */
internal fun PostContent.posterFileIds(): List<Int> = buildList {
    when (val content = this@posterFileIds) {
        is PostContent.PhotoAlbum -> content.items.forEach { item ->
            when (item) {
                is AlbumItem.Photo -> item.media.fileId?.let(::add)
                is AlbumItem.Video -> item.media.fileId?.let(::add)
                is AlbumItem.Animation -> item.media.fileId?.let(::add)
            }
        }
        is PostContent.Video -> content.media.fileId?.let(::add)
        is PostContent.Animation -> content.media.fileId?.let(::add)
        is PostContent.Document -> content.thumb?.fileId?.let(::add)
        // Album art only; the track is a playback file and is never warmed.
        is PostContent.Audio -> content.cover?.fileId?.let(::add)
        is PostContent.FileAlbum -> content.items.forEach { item ->
            when (val file = item.file) {
                is PostContent.Document -> file.thumb?.fileId?.let(::add)
                is PostContent.Audio -> file.cover?.fileId?.let(::add)
            }
        }
        is PostContent.Sticker -> {
            // Stickers are tiny (<100 KB) — pulling both thumb and the playback file
            // up-front means the inline animation starts the moment the post settles,
            // without the placeholder→media swap.
            content.thumb?.fileId?.let(::add)
            content.media.fileId?.let(::add)
        }
        is PostContent.AnimatedEmoji -> {
            content.thumb?.fileId?.let(::add)
            content.sticker?.fileId?.let(::add)
        }
        is PostContent.VideoNote -> content.thumb?.fileId?.let(::add)
        // Video-note playback fileIds intentionally NOT added here — they are warmed
        // via [playbackFileIds] below alongside the autoplay-prewarm pass, where the
        // duration gate matches the actual autoplay eligibility.
        // Text/VoiceNote/Poll/Location/Contact/Dice/Checklist/Service/Expired/
        // Unsupported — no still preview to warm.
        else -> Unit
    }
}

/**
 * Playback file ids worth pre-warming for inline auto-play (short videos, GIF animations).
 * Honours the same spoiler/secret guards as the renderer — we never prefetch a file the
 * user hasn't explicitly opted into seeing yet, even speculatively. Returns the empty list
 * for content types that are *not* inline-played in the feed (long videos, photos, audio).
 */
internal fun PostContent.playbackFileIds(): List<Int> = buildList {
    when (val content = this@playbackFileIds) {
        is PostContent.Video -> {
            if (!content.hasSpoiler && !content.isSecret &&
                content.durationSec in 1..INLINE_PREFETCH_MAX_DURATION_SEC
            ) {
                add(content.playbackFileId)
            }
        }
        is PostContent.Animation -> {
            // 0 = guest-mode GIF streamed from its CDN URL: no TDLib file to warm.
            if (!content.hasSpoiler && !content.isSecret && content.playbackFileId != 0) {
                add(content.playbackFileId)
            }
        }
        is PostContent.VideoNote -> {
            // Round video messages are Telegram-capped at 60 s of square 240/384 source,
            // so the typical playback file is ≤ 5 MB — well within the speculative budget
            // [INLINE_PREFETCH_MAX_DURATION_SEC] guards for long-form video. Always prewarm.
            content.video?.fileId?.let(::add)
        }
        is PostContent.PhotoAlbum -> content.items.forEach { item ->
            when (item) {
                is AlbumItem.Video -> {
                    if (!item.hasSpoiler && !item.isSecret &&
                        item.durationSec in 1..INLINE_PREFETCH_MAX_DURATION_SEC
                    ) {
                        add(item.playbackFileId)
                    }
                }
                is AlbumItem.Animation -> {
                    if (!item.hasSpoiler && !item.isSecret) {
                        add(item.playbackFileId)
                    }
                }
                is AlbumItem.Photo -> Unit
            }
        }
        else -> Unit
    }
}

/**
 * One slot in a Compose `LazyColumn` of posts (feed, channel, or search results). A feed
 * item is a 1:1 wrapper around a [TimelinePost] — there is intentionally NO Single/Thread
 * sealed split. Reply continuity is conveyed by the inline reply quote ([ReplyQuote])
 * on the reply's card, NOT by collapsing parent + reply into a stacked Thread row. Every reply
 * shows its own quote, even next to its parent: a run of same-channel replies used to be linked
 * by a per-row thread connector that dropped the quote, and readers lost track of which post a
 * row answered once the parent scrolled away.
 *
 * Why "one post = one row" is load-bearing for scroll stability:
 *
 *   The previous design ran a `groupReplies` pass that promoted same-channel parent ↔
 *   reply pairs into a stacked Thread row keyed on `reply.id`. That reshape was the
 *   dominant cause of two distinct "scroll jumps to the start" reports:
 *
 *     1. Returning to the feed from a channel: `loadChannelHistory(A)` writes channel A's
 *        80-message slice into `_posts`. If the user's anchor row was a standalone parent
 *        P of channel A and the backfilled batch carried its reply R, grouping promoted
 *        `Single(P, key=P.id)` into `Thread(P, R, key=R.id)` — the anchor row's key
 *        disappeared from the new list, `LazyColumn`'s `firstVisibleItemKey` lookup
 *        missed, scroll fell back to the saved `firstVisibleItemIndex`, and the integer
 *        index pointed at a freshly-inserted channel-A row — exactly the user-reported
 *        "feed throws me onto an old post of that channel" symptom.
 *
 *     2. Scrolling inside a channel: a fresh same-channel reply arriving via
 *        `UpdateNewMessage` (or `loadOlder` paginating older history that included a
 *        chain) would re-run grouping; the visible parent's key would flip the same way
 *        and the channel's own LazyColumn would jump.
 *
 *   The cleanest fix is to remove the reshape entirely. There is no Thread variant, no
 *   `groupReplies` pass, no `THREAD_FRESH_WINDOW_MS` / "consecutive" heuristic — every
 *   row is keyed off its single backing [TimelinePost] for the lifetime of that post,
 *   regardless of what siblings appear around it later. The threaded VISUAL it replaced
 *   was a UX-nice-to-have; reply continuity is preserved by the inline reply-quote card.
 *
 * **Album anchor flip** invariant on [key]: album cards key on `(chatId, mediaAlbumId)`,
 * NOT on `post.id`. When the cold-start harvest ingests `Chat.lastMessage` and the
 * surround-fetch in `AlbumCoalescer.coalesce` fails (FLOOD_WAIT, transient network,
 * message aged out of the local store), the feed renders a 1-fragment card whose
 * `post.id` is `chat.lastMessage.id` — typically the *highest* album member id (TDLib
 * stamps `lastMessage` as the most recent message id, and album members are sent
 * sequentially so the last sibling has the highest id). When the user later opens that
 * channel, `loadChannelHistory` returns the full album and `foldRawIntoCurrent` /
 * `PostFilterStrategy.mergeAlbumMembers` rebuild the card with `anchor.id` = the
 * *lowest* member id (intentional; the lowest id is the only carrier of `replyInfo` /
 * `reactions` per tdlib/td#2312, and it's stable across interaction-info updates). With
 * a `post.id`-based key the row's identity would flip on that rebuild — `LazyColumn`
 * couldn't anchor by the saved `firstVisibleItemKey`, fell back to the integer
 * `firstVisibleItemIndex`, and the user saw the feed "throw them onto" a different post.
 * Keying albums on the TDLib-assigned `mediaAlbumId` makes both renderings of the same
 * conceptual album share a row identity, so the LazyColumn scroll-anchor survives the
 * rebuild. `mediaAlbumId` is per-session but `LazyListState.Saver` only persists raw
 * index + offset across process death, so we never need it to be globally unique — only
 * stable for the duration of one app process, which it is.
 */
/**
 * One row of the merged feed. Two variants:
 *
 * - [Post] — a regular post (or album). Carries [post] and uses [TimelinePost]'s
 *   chatId/mediaAlbumId for a stable key (see [feedItemKey]).
 * - [Boundary] — the "Нові пости" / "New posts" divider rendered between the
 *   read-history prefix and the unread queue. Inserted at most once per feed
 *   snapshot by `withBoundary` (added in a later task) using the snapshot's
 *   `epoch` so its key stays constant across per-card dwell-acks but advances
 *   on PTR / drill-out-in / FeedOrder switch (the canonical "session anchor"
 *   Telegram-Android uses).
 *
 * Implemented as a sealed interface (not `sealed class`) so [Post] and [Boundary]
 * stay simple Kotlin `@Immutable` data classes — Compose stability is preserved
 * end-to-end. The compatibility shim [posts] returns an empty list for
 * [Boundary], so iterators that fan visible rows into posts skip boundaries
 * naturally.
 */
@Immutable
sealed interface FeedItem {
    val key: String

    @Immutable
    data class Post(val post: TimelinePost) : FeedItem {
        // Stored, not computed: the lazy list reads the key of every row on each
        // measure pass, and building the string each time allocated per row per frame.
        override val key: String = feedItemKey(post)
    }

    @Immutable
    data class Boundary(val epoch: Long) : FeedItem {
        override val key: String get() = "$BOUNDARY_KEY_PREFIX$epoch"
    }
}

private const val BOUNDARY_KEY_PREFIX = "boundary_"

/**
 * The position to come back to when a posts list unmounts: the first post row at or after
 * [firstVisibleIndex] (`LazyListState.firstVisibleItemIndex`), with its offset; null when no
 * post row is laid out. Never the unread divider — its key carries the mount's epoch and
 * doesn't exist on the next one. Rows before [firstVisibleIndex] sit wholly under the top
 * content padding, though [visible] lists them.
 */
internal fun leaveAnchorOf(visible: List<LazyListItemInfo>, firstVisibleIndex: Int): FeedScrollAnchor? {
    val row = visible.firstOrNull { row ->
        row.index >= firstVisibleIndex && (row.key as? String)?.startsWith(BOUNDARY_KEY_PREFIX) == false
    } ?: return null
    return FeedScrollAnchor(row.key as String, (-row.offset).coerceAtLeast(0))
}

/**
 * Stable per-row key for a [TimelinePost]. Album posts key on `(chatId, mediaAlbumId)`
 * so a 1-fragment → full-album rebuild (anchor.id flip) keeps the same row identity;
 * standalones key on `post.id`. See [FeedItem] for the full rationale.
 */
internal fun feedItemKey(post: TimelinePost): String =
    if (post.mediaAlbumId != 0L) "album_${post.chatId}_${post.mediaAlbumId}"
    else "post_${post.chatId}_${post.id}"

/**
 * Compatibility shim for downstream call sites that derive a [TimelinePost] from a feed
 * row. After the Thread variant was removed there is always at most one post per item
 * (zero for [FeedItem.Boundary]); call sites that iterate visible-row → post lists
 * still read better as `item.posts().first()` than `item.post`.
 */
internal fun FeedItem.posts(): List<TimelinePost> = when (this) {
    is FeedItem.Post -> listOf(post)
    is FeedItem.Boundary -> emptyList()
}

/**
 * Inserts a single [FeedItem.Boundary] divider into a posts-only feed-item list at the
 * cut between read history and the unread queue. Returns the input unchanged when
 * everything is read, everything is unread, or no cursors are loaded yet.
 *
 * **Position.** Boundary is placed at `boundaryPostIndex + 1` — i.e. immediately AFTER
 * the oldest-unread post in data order. With descending data (newest = idx 0), the
 * oldest unread sits at the highest index of the unread block; the boundary then
 * separates that unread block (idx ≤ boundaryPostIndex) from the read prefix
 * (idx ≥ boundaryPostIndex + 2 after insertion).
 *
 * The visual position is decided by [TimelineFeedColumn]'s `reverseLayout` flag:
 *   - reverseLayout = true (Newest at the bottom): divider sits at the visual TOP of
 *     the unread block, read history flows above it (off-screen until scrolled).
 *   - reverseLayout = false (Newest on top): divider sits at the visual BOTTOM of the
 *     unread block, read history below it.
 *
 * **Epoch.** The caller's [epoch] must be stable across per-card dwell-acks and
 * advance on PTR / drill-out-in / FeedOrder switch — the canonical session anchor.
 *
 * **Recency floor.** Same as in [buildTimelineUiState]: [recencyCutoffMs] is an absolute
 * minimum-date floor (milliseconds since the Unix epoch — same units as
 * [TimelinePost.date], which [dev.lyo.hortay.data.MessageMapper] emits as
 * `message.date * 1000L`). When non-zero, posts older than the cutoff don't qualify
 * as the oldest unread for boundary placement. `0L` disables the floor.
 *
 * **Folded rows.** [annotations] (from [clusterFeed], keyed by row key) make a kept row
 * count as unread while any post it stands for — a hidden forward copy or a folded series
 * member — is unread, so the divider can't land below posts the reader has not seen just
 * because they are folded. A story row's hidden reports count only while its own post is
 * unread ([rowNeedsVisit]): the same rule as the landing and the "↓ N" step, so an old story
 * row the reader has read can't hold the divider forever. Empty = every row stands only
 * for itself.
 */
internal fun withBoundary(
    items: List<FeedItem.Post>,
    cursors: ReadCursors,
    epoch: Long,
    recencyCutoffMs: Long,
    annotations: Map<String, FeedAnnotation> = emptyMap(),
): List<FeedItem> {
    if (items.isEmpty()) return items
    val boundaryPostIdx = items.indexOfLast { feedItem ->
        val post = feedItem.post
        val annotation = if (annotations.isEmpty()) null else annotations[feedItem.key]
        if (annotation == null) {
            val isUnread = post.isUnreadIn(cursors)
            val recentEnough = recencyCutoffMs == 0L || post.date >= recencyCutoffMs
            isUnread && recentEnough
        } else {
            rowNeedsVisit(post, annotation, recencyCutoffMs) { cursors[it] }
        }
    }
    if (boundaryPostIdx < 0) return items
    // Every post is unread → no read prefix to separate from. Skip.
    if (boundaryPostIdx == items.lastIndex) return items
    return buildList(items.size + 1) {
        addAll(items.subList(0, boundaryPostIdx + 1))
        add(FeedItem.Boundary(epoch))
        addAll(items.subList(boundaryPostIdx + 1, items.size))
    }
}

/**
 * Compact subscriber count formatter — Telegram convention. 12 345 → "12.3K", 1 050 000
 * → "1.1M". Round numbers drop the decimal so the label reads as "12K" rather than "12.0K".
 */
internal fun formatSubscribers(count: Int): String {
    fun compact(value: Double, suffix: String): String {
        val rounded = ((value * 10).toLong()) / 10.0
        return if (rounded == rounded.toLong().toDouble()) "${rounded.toLong()}$suffix"
        else "%.1f%s".format(rounded, suffix)
    }
    return when {
        count < 1_000 -> count.toString()
        count < 1_000_000 -> compact(count / 1_000.0, "K")
        else -> compact(count / 1_000_000.0, "M")
    }
}
