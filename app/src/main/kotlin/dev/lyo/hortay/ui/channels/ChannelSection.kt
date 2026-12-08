package dev.lyo.hortay.ui.channels

/**
 * The Channels tab's sections in signed-in mode. [Joined]: the account is a member (see
 * [joinedChatIds]). [NotJoined]: read without joining (the followed store).
 *
 * A channel that is neither is not listed at all ([channelSection] returns null). The raw
 * pool still carries such rows — a channel the account left, an opened preview, a drill
 * into a reply's or forward's source — but the merged feed's gate (`FeedMembership.admits`:
 * the same chat lists, member set and followed store) never shows them, so they are not
 * "your channels". An earlier "Other" section listed them and read as a list of every
 * channel the reader had unsubscribed from.
 */
internal enum class ChannelSection { Joined, NotJoined }

/**
 * Chats that count as joined: the supergroup member set (TDLib's `Supergroup.status`, the
 * authoritative signal) plus the main and archive chat lists. The lists alone are not
 * enough — a member channel's posts can reach the slice before, or without, its chat-list
 * entry being reported, and it was then left out of the tab.
 */
internal fun joinedChatIds(members: Set<Long>, main: Set<Long>, archived: Set<Long>): Set<Long> =
    when {
        main.isEmpty() && archived.isEmpty() -> members
        members.isEmpty() && archived.isEmpty() -> main
        else -> HashSet<Long>(members.size + main.size + archived.size).apply {
            addAll(members)
            addAll(main)
            addAll(archived)
        }
    }

/**
 * The section [chatId] is listed under, or null when the tab doesn't list it (neither
 * joined nor followed). A joined channel still in the followed store is mid hand-off and
 * already counts as joined.
 */
internal fun channelSection(chatId: Long, joined: Set<Long>, followed: Set<Long>): ChannelSection? = when (chatId) {
    in joined -> ChannelSection.Joined
    in followed -> ChannelSection.NotJoined
    else -> null
}

/** [rows] the tab lists — joined or followed — in their order. */
internal fun listedChannels(
    rows: List<ChannelSummary>,
    joined: Set<Long>,
    followed: Set<Long>,
): List<ChannelSummary> = rows.filter { channelSection(it.chatId, joined, followed) != null }

/**
 * [rows] split by [channelSection], each section keeping the rows' order; every section is
 * present (possibly empty), in display order. Rows the tab doesn't list are dropped.
 */
internal fun partitionChannels(
    rows: List<ChannelSummary>,
    joined: Set<Long>,
    followed: Set<Long>,
): Map<ChannelSection, List<ChannelSummary>> {
    val bySection = rows.groupBy { channelSection(it.chatId, joined, followed) }
    return ChannelSection.entries.associateWith { bySection[it].orEmpty() }
}
