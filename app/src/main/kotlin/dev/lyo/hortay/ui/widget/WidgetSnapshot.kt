package dev.lyo.hortay.ui.widget

import dev.lyo.hortay.data.ReplyMediaKind
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.isUnreadAt
import dev.lyo.hortay.ui.timeline.postHeadline
import kotlinx.serialization.Serializable

/**
 * What the home-screen widget draws: the feed's unread total and its newest posts, reduced
 * to one line of headline each. Built by [WidgetSync] from data the app already holds and
 * persisted by [WidgetSnapshotStore]; the widget never asks anything of its own.
 *
 * Small on purpose — at most [WIDGET_MAX_ROWS] rows of short strings — so a write is a few
 * hundred bytes and an equality check is cheap enough to dedupe every feed emission.
 */
@Serializable
data class WidgetSnapshot(
    val unread: Int,
    val rows: List<WidgetRow>,
)

/**
 * One headline row. [link] is the VIEW link MainActivity already routes (see [WidgetLinkStyle]);
 * [mediaKind] is a [ReplyMediaKind] name, used only when [headline] is empty so the widget can
 * show a localised "Photo" / "Video" label resolved at render time (language may change after
 * the push). [date] is epoch milliseconds, like [TimelinePost.date].
 */
@Serializable
data class WidgetRow(
    val chatId: Long,
    val messageId: Long,
    val channel: String,
    val headline: String,
    val mediaKind: String,
    val date: Long,
    val link: String,
)

/**
 * How a row's tap target is spelled. Both forms go through MainActivity's existing VIEW
 * handling (`TelegramLinkResolver` → `DeepLinkDispatcher`), so the widget needs no routing.
 */
enum class WidgetLinkStyle {
    /**
     * `tg://privatepost?channel=<raw id>&post=<server id>` — addresses the chat by id, so
     * public and private channels alike open without a username lookup. TDLib-mode post ids
     * pack the server number as `serverId shl 20`.
     */
    TdLib,

    /**
     * `https://t.me/<handle>/<seq>` — guest-mode posts carry the raw t.me sequence number as
     * their id and always have a public handle.
     */
    Guest,
}

internal const val WIDGET_MAX_ROWS = 4

private const val TD_SERVER_ID_SHIFT = 20
private const val SUPERGROUP_ID_PREFIX = "-100"

/**
 * Picks the newest [maxRows] feed posts (deleted tombstones and comments skipped) without
 * sorting the whole pool, and derives each headline with the feed's own [postHeadline].
 */
internal fun buildWidgetSnapshot(
    posts: List<TimelinePost>,
    unread: Int,
    style: WidgetLinkStyle,
    maxRows: Int = WIDGET_MAX_ROWS,
): WidgetSnapshot {
    val newest = ArrayList<TimelinePost>(maxRows + 1)
    for (post in posts) {
        if (post.isDeleted || post.parentId != null) continue
        val at = newest.indexOfFirst { post.date > it.date }
        when {
            at >= 0 -> newest.add(at, post)
            newest.size < maxRows -> newest.add(post)
        }
        if (newest.size > maxRows) newest.removeAt(newest.lastIndex)
    }
    val rows = newest.mapNotNull { post -> post.toWidgetRow(style) }
    return WidgetSnapshot(unread = unread.coerceAtLeast(0), rows = rows)
}

private fun TimelinePost.toWidgetRow(style: WidgetLinkStyle): WidgetRow? {
    val link = rowLink(style) ?: return null
    // The home screen shows what the channel published, never a bot's private version.
    val headline = postHeadline(if (isEphemeral) copy(content = publishedContent) else this)
    return WidgetRow(
        chatId = chatId,
        messageId = id,
        // A personal-author post shows the author as sender; the widget names the channel.
        channel = channelContext?.name ?: senderName,
        headline = headline.title,
        mediaKind = headline.mediaKind.name,
        date = date,
        link = link,
    )
}

private fun TimelinePost.rowLink(style: WidgetLinkStyle): String? = when (style) {
    WidgetLinkStyle.TdLib -> {
        val raw = chatId.toString()
        val serverId = id ushr TD_SERVER_ID_SHIFT
        if (!raw.startsWith(SUPERGROUP_ID_PREFIX) || serverId <= 0L) {
            null
        } else {
            "tg://privatepost?channel=${raw.removePrefix(SUPERGROUP_ID_PREFIX)}&post=$serverId"
        }
    }
    WidgetLinkStyle.Guest -> {
        val handle = (channelContext?.handle ?: senderHandle)?.removePrefix("@")
        if (handle.isNullOrBlank() || id <= 0L) null else "https://t.me/$handle/$id"
    }
}

/**
 * Unread total across the channels that reach the feed ([posts] is the feed pool after the
 * hidden-channel filter). Joined channels use TDLib's own per-chat count; channels read
 * without joining ([followedIds]) have none, so their pooled posts past the local read
 * cursor are counted instead — the same split the Channels tab's badge uses.
 */
internal fun feedUnreadTotal(
    posts: List<TimelinePost>,
    unreadCounts: Map<Long, Int>,
    readCursors: Map<Long, Long>,
    followedIds: Set<Long>,
): Int {
    val joined = HashSet<Long>()
    var total = 0
    for (post in posts) {
        if (post.parentId != null || post.isDeleted) continue
        if (post.chatId in followedIds) {
            val newestId = post.albumMessageIds.maxOrNull()?.coerceAtLeast(post.id) ?: post.id
            if (newestId > (readCursors[post.chatId] ?: 0L)) total++
        } else if (joined.add(post.chatId)) {
            total += (unreadCounts[post.chatId] ?: 0).coerceAtLeast(0)
        }
    }
    return total
}

/**
 * Guest-mode unread total: pooled feed posts past their channel's local read cursor
 * (`web.db`). Guest mode keeps no per-chat counts, and a channel without a cursor counts as
 * read — the same rule the guest feed's unread strip follows (`isUnreadIn`).
 */
internal fun guestFeedUnreadTotal(posts: List<TimelinePost>, readCursors: Map<Long, Long>): Int {
    var total = 0
    for (post in posts) {
        if (post.parentId != null || post.isDeleted) continue
        if (post.isUnreadAt(readCursors[post.chatId])) total++
    }
    return total
}
