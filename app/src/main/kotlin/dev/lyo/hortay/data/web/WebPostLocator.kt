package dev.lyo.hortay.data.web

import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.StringResolver
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.suspendRunCatching
import dev.lyo.hortay.data.warnUnlessCancelled
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Outcome of [WebPostLocator.loadAround]. */
sealed interface AroundResult {
    /**
     * The post is stored (it was, or the fetched page brought it) as the row [seq]: the
     * requested id itself, or the first member of the album it belongs to.
     */
    data class Found(val seq: Long) : AroundResult

    /** The channel's page doesn't list a showable post with that id (deleted, service row). */
    data object NotFound : AroundResult

    /** The shared t.me rate-limit backoff holds or t.me answered 429; nothing was waited on. */
    data object RateLimited : AroundResult

    /** Network error, or an answer that carried no page. */
    data object Failed : AroundResult
}

/**
 * Finds one post of a guest channel by id — what a tapped reply quote needs: the parent for
 * the peek sheet ([peek]) and the landing of "Go to post" ([loadAround]). The guest
 * counterpart of the signed-in `PostsRepository.peekPost` / `loadHistoryAround`.
 *
 * Both read web.db first and then make at most ONE request per call: the t.me/s/ page that
 * ends at the post (`?before=<id+1>`, about twenty posts up to and including it). Neither
 * waits on the shared rate-limit gate — a tap answers now or falls back.
 *
 * Albums: t.me/s/ shows an album as ONE message keyed by its first member's id; the other
 * members exist only as their media's `?single` links, and a guest row carries no member
 * ids. A reply to a later member (the caption often sits on it) is resolved to the album's
 * row through [albumRowFor] — channel album members have consecutive ids — so the jump
 * lands on the album instead of missing.
 *
 *  - [peek] is read-only: a parent fetched from the page is mapped in memory and never
 *    stored, so a peek leaves the channel's history as it was (and works for a channel the
 *    reader doesn't follow).
 *  - [loadAround] stores the page through [WebRepository.ingestOlderPosts] (the gap
 *    back-fill path: fingerprint guard, channel-mismatch drop, channel row untouched),
 *    under the channel's lock. The page is an island when the post sits below everything
 *    stored; the hole between it and the stored posts is recorded as the channel's pending
 *    gap ([islandGap]) when none is pending, so the next foreground sweep closes it within
 *    its usual page budget instead of the reader scrolling straight over it for good.
 */
internal class WebPostLocator(
    private val repository: WebRepository,
    private val isGated: () -> Boolean,
    private val lockFor: (username: String) -> Mutex,
    private val fetchBefore: suspend (username: String, beforeSeq: Long) -> FetchResult,
    private val onPage: (WebChannelPage) -> Unit = {},
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    suspend fun peek(username: String, seq: Long): TimelinePost? {
        val key = username.lowercase()
        storedRow(key, seq)?.let { return it }
        if (isGated()) return null
        return suspendRunCatching {
            val page = (fetchBefore(key, seq + 1) as? FetchResult.Page)?.page ?: return@suspendRunCatching null
            onPage(page)
            val own = page.posts.filter { it.belongsTo(key) }
            val row = albumRowFor(seq, own.map { AlbumRow(it.seq, it.media.size) }) ?: return@suspendRunCatching null
            own.first { it.seq == row }.toUnstoredTimelinePost(page, repository.strings)
        }.warnUnlessCancelled(TAG, "peek").getOrNull()
    }

    suspend fun loadAround(username: String, seq: Long): AroundResult {
        val key = username.lowercase()
        storedRow(key, seq)?.let { return AroundResult.Found(it.id) }
        if (isGated()) return AroundResult.RateLimited
        return suspendRunCatching { lockFor(key).withLock { loadLocked(key, seq) } }
            .warnUnlessCancelled(TAG, "around")
            .getOrElse { AroundResult.Failed }
    }

    private suspend fun loadLocked(username: String, seq: Long): AroundResult {
        // A sweep may have brought it while this call waited on the lock.
        storedRow(username, seq)?.let { return AroundResult.Found(it.id) }
        val page = when (val result = fetchBefore(username, seq + 1)) {
            is FetchResult.Page -> result.page
            is FetchResult.RateLimited -> return AroundResult.RateLimited
            FetchResult.NotFound, FetchResult.PrivateChannel -> return AroundResult.NotFound
            else -> return AroundResult.Failed
        }
        onPage(page)
        val own = page.posts.filter { it.belongsTo(username) }
        val row = albumRowFor(seq, own.map { AlbumRow(it.seq, it.media.size) }) ?: return AroundResult.NotFound
        val cursor = repository.olderWalk.state(username).cursorSeq
        repository.ingestOlderPosts(username, page.posts, nowMs())
        val gap = islandGap(islandTop = own.maxOf { it.seq }, storedCursor = cursor)
        if (gap != null && repository.pendingGap(username) == null) repository.saveGap(username, gap)
        return AroundResult.Found(row)
    }

    /**
     * The stored row showing [seq]: the post itself, else the nearest stored post below it
     * when that is an album reaching up to [seq] ([albumRowFor]).
     */
    private suspend fun storedRow(username: String, seq: Long): TimelinePost? {
        repository.postBySeq(username, seq)?.let { return it }
        for (below in seq - 1 downTo (seq - MAX_ALBUM_SIZE + 1).coerceAtLeast(1L)) {
            val post = repository.postBySeq(username, below) ?: continue
            val size = (post.content as? PostContent.PhotoAlbum)?.items?.size ?: 1
            return post.takeIf { albumRowFor(seq, listOf(AlbumRow(below, size))) != null }
        }
        return null
    }

    private companion object {
        const val TAG = "WebPostLocator"
    }
}

/** [this] post of a fetched [page] mapped like a stored one, without storing it. */
internal fun WebPost.toUnstoredTimelinePost(page: WebChannelPage, strings: StringResolver): TimelinePost =
    WebPostAdapter.toTimelinePost(
        seq = seq,
        publishedAtIso = publishedAt,
        textHtml = textHtml,
        mediaList = media,
        webPreview = webPreview,
        forwarded = forwardedFrom,
        viewsRaw = views,
        reactionsList = reactions,
        extras = extras,
        channelUsername = id.substringBefore('/').lowercase(),
        channelTitle = page.channel.title,
        channelAvatarUrl = page.channel.avatarUrl,
        channelPeerId = page.channelId,
        strings = strings,
    )

/** Whether [this] is [username]'s own post, not one of another channel embedded in its page. */
internal fun WebPost.belongsTo(username: String): Boolean =
    id.substringBefore('/').equals(username, ignoreCase = true)

/** Telegram's album limit: a channel album has at most ten members. */
internal const val MAX_ALBUM_SIZE = 10

/** A guest row as [albumRowFor] sees it: its id and how many media items it shows. */
internal data class AlbumRow(val seq: Long, val mediaCount: Int)

/**
 * The row of [rows] that shows message [target]: the row with that id, else the album row
 * just below it whose consecutive member ids reach [target] (`seq + mediaCount - 1`). Null
 * when neither — a deleted post, or a gap the rows don't cover.
 */
internal fun albumRowFor(target: Long, rows: List<AlbumRow>): Long? {
    if (rows.any { it.seq == target }) return target
    val below = rows.filter { it.seq < target }.maxByOrNull { it.seq } ?: return null
    return below.seq.takeIf { below.mediaCount > 1 && target < below.seq + below.mediaCount }
}

/**
 * The hole between a page fetched around one post (topped by [islandTop]) and the oldest
 * post stored before it ([storedCursor]), as a gap the sweep's back-fill walks down
 * (`?before=`[storedCursor] down to [islandTop]); null when they touch or overlap, or
 * nothing was stored.
 */
internal fun islandGap(islandTop: Long, storedCursor: Long?): WebRepository.PendingGap? =
    if (storedCursor != null && storedCursor > islandTop + 1) {
        WebRepository.PendingGap(beforeSeq = storedCursor, untilSeq = islandTop)
    } else {
        null
    }
