package dev.lyo.hortay.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.AppGraph
import dev.lyo.hortay.ui.channels.joinedChatIds

/**
 * How many channels the signed-in account reads, for the Profile hero's "N channels" link:
 * exactly the rows the Channels tab lists under Joined and Not joined — every channel with a
 * post in the feed pool that the account is a member of, plus every channel followed without
 * joining. Channels only met through a forward (the tab's collapsed "Other") don't count.
 * Offline: the same flows the Channels tab reads, no request.
 */
@Composable
internal fun rememberAccountChannelCount(graph: AppGraph): Int {
    val posts by graph.postsRepository.posts.collectAsStateWithLifecycle()
    val followed by graph.followedChannelsStore.channels.collectAsStateWithLifecycle()
    val members by graph.channelDirectory.memberChatIds.collectAsStateWithLifecycle()
    val main by graph.postsRepository.mainChatIds.collectAsStateWithLifecycle()
    val archived by graph.postsRepository.archivedChatIds.collectAsStateWithLifecycle()
    return remember(posts, followed, members, main, archived) {
        profileChannelCount(posts.map { it.chatId }, joinedChatIds(members, main, archived), followed.keys)
    }
}

/** See [rememberAccountChannelCount]. */
internal fun profileChannelCount(postChatIds: Iterable<Long>, joined: Set<Long>, followed: Set<Long>): Int {
    val ids = HashSet<Long>(followed)
    for (id in postChatIds) if (id in joined) ids.add(id)
    return ids.size
}
