package dev.lyo.hortay.ui.web

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.AppGraph
import dev.lyo.hortay.data.AlbumItem
import dev.lyo.hortay.data.ChannelMediaItem
import dev.lyo.hortay.data.ChannelMediaState
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.isUnplayableVideo
import dev.lyo.hortay.ui.channels.ChannelMediaContent
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.map

/**
 * A guest channel's photos and videos — the signed-in Media grid ([ChannelMediaContent]) over
 * the posts already stored for the channel in web.db, newest first. It reads the same
 * per-channel query as the channel screen and fetches nothing: older media appears as the
 * channel screen pages older posts in, so the grid never adds a t.me request of its own.
 */
@Composable
fun WebChannelMediaScreen(
    username: String,
    graph: AppGraph,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
) {
    val state by remember(username) {
        graph.webRepository.observeFeedByChannel(username).map { posts ->
            ChannelMediaState(items = guestMediaItems(posts), status = ChannelMediaState.Status.End)
        }
    }.collectAsStateWithLifecycle(initialValue = ChannelMediaState())
    val channels by graph.webFeedSource.channels.collectAsStateWithLifecycle()
    val title = remember(channels, username) {
        channels.firstOrNull { it.info.username.equals(username, ignoreCase = true) }
            ?.info?.title?.takeIf { it.isNotBlank() }
    } ?: "@$username"
    ChannelMediaContent(
        state = state,
        channelTitle = title,
        contentPadding = contentPadding,
        onBack = onBack,
        onLoadMore = {},
        onRetry = {},
    )
}

/**
 * Every photo and playable video of [posts] (newest first), one cell per album item. Guest
 * posts carry all their media as [PostContent.PhotoAlbum]. A video t.me serves without a
 * file ("Media is too big") is left out — the viewer would spin on an empty URL. A cell's key
 * packs the post's seq with the item's position (an album has at most 10 items).
 */
internal fun guestMediaItems(posts: List<TimelinePost>) = posts.flatMap { post ->
    val items = (post.content as? PostContent.PhotoAlbum)?.items.orEmpty()
    items.mapIndexedNotNull { index, item ->
        if (!item.isGridMedia()) {
            null
        } else {
            ChannelMediaItem(
                messageId = (post.id shl ALBUM_INDEX_BITS) + index,
                viewerItem = item,
                protectedContent = post.protectedContent,
            )
        }
    }
}.toPersistentList()

/** Guest media cells are views over posts; true when [posts] has at least one. */
internal fun hasGuestMedia(posts: ImmutableList<TimelinePost>): Boolean = posts.any { post ->
    (post.content as? PostContent.PhotoAlbum)?.items?.any { it.isGridMedia() } == true
}

/** Photos and playable videos — the signed-in grid's kinds; GIFs stay out there too. */
private fun AlbumItem.isGridMedia(): Boolean =
    (this is AlbumItem.Photo || this is AlbumItem.Video) && !isUnplayableVideo

private const val ALBUM_INDEX_BITS = 4
