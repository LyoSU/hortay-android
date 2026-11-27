package dev.lyo.hortay.ui.channels

/**
 * The Channels tab's sections in signed-in mode. [Joined]: the account is a member (see
 * [joinedChatIds]). [NotJoined]: read without joining (the followed store). [Other]: a
 * channel the app only met through updates — a forward, an opened preview — that is
 * neither; it sits last and starts collapsed.
 */
internal enum class ChannelSection { Joined, NotJoined, Other }

/**
 * Chats that count as joined: the supergroup member set (TDLib's `Supergroup.status`, the
 * authoritative signal) plus the main and archive chat lists. The lists alone are not
 * enough — a member channel's posts can reach the slice before, or without, its chat-list
 * entry being reported, and it then landed in Other.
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

/** A joined channel still in the followed store is mid hand-off and already counts as joined. */
internal fun channelSection(chatId: Long, joined: Set<Long>, followed: Set<Long>): ChannelSection = when (chatId) {
    in joined -> ChannelSection.Joined
    in followed -> ChannelSection.NotJoined
    else -> ChannelSection.Other
}

/**
 * [rows] split by [channelSection], each section keeping the rows' order; every section is
 * present (possibly empty), in display order.
 */
internal fun partitionChannels(
    rows: List<ChannelSummary>,
    joined: Set<Long>,
    followed: Set<Long>,
): Map<ChannelSection, List<ChannelSummary>> {
    val bySection = rows.groupBy { channelSection(it.chatId, joined, followed) }
    return ChannelSection.entries.associateWith { bySection[it].orEmpty() }
}
