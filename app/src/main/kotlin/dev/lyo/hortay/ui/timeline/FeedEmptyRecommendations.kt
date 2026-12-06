package dev.lyo.hortay.ui.timeline

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.HortayApp
import dev.lyo.hortay.R
import dev.lyo.hortay.data.discover.DiscoverChannel
import dev.lyo.hortay.data.discover.RecommendedChannel
import dev.lyo.hortay.ui.channels.SimilarChannelCards
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

/**
 * Empty-feed kinds that show channel recommendations under the hero, signed in only:
 *  - [EmptyKind.CaughtUp] — everything is read: what "Recommended by your channels" has
 *    ALREADY stored, zero requests (no scan is started from here).
 *  - [EmptyKind.Default] — the account has no channels: the stored list first, and when it
 *    is empty (the usual case for a new account) ONE `GetRecommendedChats`, on demand while
 *    this state is on screen, skipped under FLOOD_WAIT and asked at most once per session.
 *
 * Every other kind leaves them out: Saved (about bookmarks), AllHidden / Filtered (the
 * reader's own hiding or word filter emptied the feed — new channels are noise there),
 * ScopeEmpty / AllArchived (a tab choice with its own next step) and NotLoaded (offline or
 * rate-limited: the real problem is the connection, and a request would fail anyway).
 */
internal fun EmptyKind.showsRecommendations(): Boolean =
    this == EmptyKind.CaughtUp || this == EmptyKind.Default

/** Most recommendations the empty feed shows. */
internal const val FEED_EMPTY_RECOMMENDED_MAX = 5

/**
 * Recommendations under the empty feed's hero (see [showsRecommendations]); draws nothing
 * when there is nothing to show. Cards offer one-tap Join — a joined channel's posts then
 * fill the feed, which replaces this state. Channels the account has joined or reads
 * without joining are left out. The graph is read from the application so the feed screen's
 * signature stays unchanged; null in previews.
 */
@Composable
internal fun FeedEmptyRecommendations(kind: EmptyKind, onOpenChannel: ((Long) -> Unit)? = null) {
    val graph = (LocalContext.current.applicationContext as? HortayApp)?.graph ?: return
    val recommended = graph.recommendedChannels
    val discovery = graph.channelDiscovery
    val followedStore = graph.followedChannelsStore
    val followed by followedStore.ids.collectAsStateWithLifecycle()
    val stored by recommended.state.collectAsStateWithLifecycle()
    val storedCards = remember(stored.items, followed) { storedCards(stored.items, followed) }
    val forNewAccount by produceState<ImmutableList<DiscoverChannel>>(persistentListOf(), kind, recommended, discovery) {
        // Local first: publishes what the store holds, no request.
        recommended.loadStored()
        val haveStored = storedCards(recommended.state.value.items, followedStore.ids.value).isNotEmpty()
        if (kind == EmptyKind.Default && !haveStored) {
            value = discovery.recommendedForEmptyAccount()
                .filter { it.chatId !in followedStore.ids.value }
                .take(FEED_EMPTY_RECOMMENDED_MAX)
                .toImmutableList()
        }
    }
    val channels = if (storedCards.isNotEmpty() || kind != EmptyKind.Default) storedCards else forNewAccount
    if (channels.isEmpty()) return
    val actions = graph.channelActions
    val join = remember(actions) {
        val f: suspend (DiscoverChannel) -> Boolean = { channel -> actions.joinChat(channel.chatId) }
        f
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Spacer(Modifier.height(28.dp))
        Text(
            text = stringResource(
                if (storedCards.isNotEmpty()) R.string.discover_recommended_title else R.string.feed_empty_recommended_title,
            ),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { heading() },
        )
        Spacer(Modifier.height(12.dp))
        SimilarChannelCards(
            channels = channels,
            onJoin = join,
            onOpen = onOpenChannel,
            contentPadding = PaddingValues(0.dp),
        )
    }
}

/** Stored recommendations as cards: not joined, not followed, at most [FEED_EMPTY_RECOMMENDED_MAX]. */
internal fun storedCards(
    items: List<RecommendedChannel>,
    followed: Set<Long>,
): ImmutableList<DiscoverChannel> = items.asSequence()
    .map { it.channel }
    .filter { !it.isMember && it.chatId !in followed }
    .take(FEED_EMPTY_RECOMMENDED_MAX)
    .toList()
    .toImmutableList()
