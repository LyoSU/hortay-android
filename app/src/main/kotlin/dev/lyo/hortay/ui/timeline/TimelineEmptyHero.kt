@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    kotlinx.coroutines.ExperimentalCoroutinesApi::class,
)

package dev.lyo.hortay.ui.timeline

import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.data.FeedSource
import dev.lyo.hortay.data.IgnoredChannelsStore
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.bookmarkKey
import dev.lyo.hortay.data.posts.PostsRepository
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.main.openTelegramApp
import dev.lyo.hortay.ui.theme.asComposeShape

/**
 * Distinct empty-state variants surfaced inside the timeline. Each carries its
 * own M3E hero (polygon + glyph), copy and — where one exists — the next step, so an
 * empty feed says WHY it is empty instead of always claiming "no channels":
 *
 *  - [Default]     — the account (or guest list) really has no channels.
 *  - [Saved]       — nothing bookmarked yet.
 *  - [CaughtUp]    — everything in scope is read; new posts wait behind the arrivals pill.
 *  - [AllHidden]   — every channel is hidden from the feed → "Show channels".
 *  - [Filtered]    — channels have posts, the word filter drops all of them.
 *  - [ScopeEmpty]  — a folder / the Archive tab has nothing → "Show all channels".
 *  - [AllArchived] — the "All" tab is empty because every channel with posts is archived
 *    → "Open archive".
 *  - [NotLoaded]   — channels exist (or the chat list never arrived) but no post did:
 *    offline, rate-limited or a stalled first sync → "Try again".
 *
 * Picked by [resolveFeedEmptyKind].
 */
internal enum class EmptyKind { Default, Saved, CaughtUp, AllHidden, Filtered, ScopeEmpty, AllArchived, NotLoaded }

/**
 * Why the home feed has no rows, from what the screen already knows. Pure, so the
 * precedence below is unit-tested:
 *
 *  1. [savedOnly] → [EmptyKind.Saved].
 *  2. Posts exist in the feed that the selected tab's predicate rejects
 *     ([postsOutsideScope]) — the tab is the filter: [EmptyKind.AllArchived] on "All" (archived chats are the only thing
 *     "All" leaves out), [EmptyKind.ScopeEmpty] on a folder or the Archive tab.
 *  3. Posts in scope wait behind the arrivals pill ([pendingInScope]) → [EmptyKind.CaughtUp].
 *  4. Every channel is hidden → [EmptyKind.AllHidden]. [feedChannelIds] is the account's
 *     channel set (null in guest mode, where the channels with a post stand in for it).
 *  5. A channel that is not hidden has a post the feed still dropped — the word filter →
 *     [EmptyKind.Filtered]. [postChatIds] holds the chats with a readable post in the
 *     source, before the hidden / word filters.
 *  6. Channels exist but delivered nothing, or the first sync never completed
 *     ([syncDone] false after its wait ran out) → [EmptyKind.NotLoaded].
 *  7. Otherwise there really are no channels → [EmptyKind.Default].
 */
internal fun resolveFeedEmptyKind(
    savedOnly: Boolean,
    scopeIsAll: Boolean,
    postsOutsideScope: Boolean,
    pendingInScope: Boolean,
    syncDone: Boolean,
    feedChannelIds: Set<Long>?,
    hiddenChatIds: Set<Long>,
    postChatIds: Set<Long>,
): EmptyKind {
    if (savedOnly) return EmptyKind.Saved
    if (postsOutsideScope) return if (scopeIsAll) EmptyKind.AllArchived else EmptyKind.ScopeEmpty
    if (pendingInScope) return EmptyKind.CaughtUp
    val channels = feedChannelIds ?: postChatIds
    if (channels.isNotEmpty() && hiddenChatIds.containsAll(channels)) return EmptyKind.AllHidden
    val visible = channels.filterTo(HashSet()) { it !in hiddenChatIds }
    if (postChatIds.any { it in visible }) return EmptyKind.Filtered
    if (!syncDone || visible.isNotEmpty()) return EmptyKind.NotLoaded
    return EmptyKind.Default
}

/**
 * Telegram-Android-style "New messages" rule — a horizontal divider with a
 * centered tonal label, drawn above the first unread post in
 * [dev.lyo.hortay.data.FeedOrder.OldestUnreadFirst]. Structural separation reads
 * stronger than opacity: the read-history block above is visibly closed off
 * from the unread queue below, so the user navigating up into history doesn't
 * confuse what's been seen with what hasn't.
 *
 * Style: a small tonal pill ("Нові пости", `labelSmall` SemiBold on `primaryContainer`)
 * centred in a ~32 dp row. It used to be flanked by two divider lines, which stacked on the
 * hairline every card and List row draws under itself and read as a double rule. Restrained
 * on purpose: this is peripheral orientation ("you came in here"), not a CTA.
 */
@Composable
internal fun UnreadBoundaryRow() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            // Announce as a structural boundary so screen-reader users hear the
            // read-history / unread-queue divide the sighted pill conveys.
            .semantics(mergeDescendants = true) { heading() },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.timeline_unread_boundary),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer)
                .padding(horizontal = 12.dp, vertical = 4.dp),
        )
    }
}

/**
 * [onAction] is the kind's own next step — Show channels ([EmptyKind.AllHidden]), Show all
 * channels ([EmptyKind.ScopeEmpty]), Open archive ([EmptyKind.AllArchived]), Try again
 * ([EmptyKind.NotLoaded]); the button is left out when it is null. [EmptyKind.Default]
 * keeps its own actions ([onAddChannel], Open Telegram).
 */
@Composable
internal fun EmptyState(
    kind: EmptyKind,
    guestMode: Boolean = false,
    onAddChannel: (() -> Unit)? = null,
    onAction: (() -> Unit)? = null,
    /** Drawn under everything else, e.g. [FeedEmptyRecommendations]. */
    footer: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // All heroes ride the Flower mask. The Saved hero previously used the Heart
        // polygon (echoing the bookmark-active morph), but a heart-shaped blob with a
        // bookmark glyph inside stacked two different "saved" metaphors into one image —
        // it read as a mistake, not a motif. One mask + per-kind glyph keeps the
        // empty-state family coherent; the Heart still lives where it's unambiguous,
        // on the bookmark toggle morph itself.
        val symbol = when (kind) {
            EmptyKind.Saved -> "bookmark"
            EmptyKind.CaughtUp -> "check_box"
            EmptyKind.Default -> "forum"
            EmptyKind.AllHidden -> "visibility_off"
            EmptyKind.Filtered -> "search_off"
            EmptyKind.ScopeEmpty, EmptyKind.AllArchived -> "dynamic_feed"
            EmptyKind.NotLoaded -> "cloud_off"
        }
        ExpressiveEmptyHero(symbol = symbol, shape = dev.lyo.hortay.ui.theme.HortayExpressive.EmptyStateMask)
        Spacer(Modifier.height(20.dp))
        val titleRes = when (kind) {
            EmptyKind.Saved -> R.string.timeline_empty_saved_title
            EmptyKind.CaughtUp -> R.string.timeline_empty_caught_up_title
            EmptyKind.Default -> R.string.timeline_empty_default_title
            EmptyKind.AllHidden -> R.string.feed_empty_hidden_title
            EmptyKind.Filtered -> R.string.feed_empty_filtered_title
            EmptyKind.ScopeEmpty -> R.string.feed_empty_scope_title
            EmptyKind.AllArchived -> R.string.feed_empty_archived_title
            EmptyKind.NotLoaded -> R.string.feed_empty_not_loaded_title
        }
        val helperRes = when (kind) {
            EmptyKind.Saved -> R.string.timeline_empty_saved_helper
            EmptyKind.CaughtUp -> R.string.timeline_empty_caught_up_helper
            EmptyKind.AllHidden -> R.string.feed_empty_hidden_helper
            EmptyKind.Filtered -> R.string.feed_empty_filtered_helper
            EmptyKind.ScopeEmpty -> R.string.feed_empty_scope_helper
            EmptyKind.AllArchived -> R.string.feed_empty_archived_helper
            EmptyKind.NotLoaded -> R.string.feed_empty_not_loaded_helper
            // Default helper points the user at where subscriptions come from.
            // In guest mode that's a locally-added public channel (the "+" FAB /
            // Channels tab) — NOT a Telegram account subscription, which never
            // reaches the t.me/s/ guest feed — so swap in the web-mode copy.
            EmptyKind.Default -> if (guestMode || onAddChannel != null) {
                R.string.web_empty_channels_body
            } else {
                R.string.timeline_empty_default_helper
            }
        }
        Text(
            text = stringResource(titleRes),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(helperRes),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        // Default empty (no subscriptions): turn the dead-end into a conversion
        // point by launching the official Telegram client. Subscriptions made
        // there land in Hortay via the existing UpdateNewChat stream — no
        // explicit refresh needed. Saved + CaughtUp don't add a CTA: Saved
        // already explains the action ("tap the bookmark"), and CaughtUp is a
        // feel-good "all done" moment that a CTA would cheapen.
        //
        // Guest mode suppresses this CTA entirely: opening Telegram to subscribe
        // does nothing for the t.me/s/ guest feed (no account is read there), so
        // the button was both redundant and false. Guest channels are added via
        // the always-present "Add channel" FAB / Channels tab instead.
        //
        // With [onAddChannel] (the signed-in feed) the primary action stays in the app:
        // the add-channel sheet with its suggestions. Leaving for Telegram on a first run
        // is where new users got lost; it stays as the quieter secondary action.
        if (kind == EmptyKind.Default && !guestMode) {
            Spacer(Modifier.height(20.dp))
            val context = LocalContext.current
            if (onAddChannel != null) {
                Button(onClick = onAddChannel) {
                    Symbol(name = "add", contentDescription = null, size = 18.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(text = stringResource(R.string.web_add_channel))
                }
                Spacer(Modifier.height(4.dp))
            }
            TextButton(onClick = { openTelegramApp(context) }) {
                Text(text = stringResource(R.string.empty_action_open_telegram))
            }
        }
        val actionRes = when (kind) {
            EmptyKind.AllHidden -> R.string.feed_empty_hidden_action
            EmptyKind.ScopeEmpty -> R.string.feed_empty_scope_action
            EmptyKind.AllArchived -> R.string.feed_empty_archived_action
            EmptyKind.NotLoaded -> R.string.feed_empty_retry
            EmptyKind.Default, EmptyKind.Saved, EmptyKind.CaughtUp, EmptyKind.Filtered -> null
        }
        if (actionRes != null && onAction != null) {
            Spacer(Modifier.height(20.dp))
            Button(onClick = onAction) {
                Text(text = stringResource(actionRes))
            }
        }
        footer?.invoke()
    }
}

/**
 * The home feed's empty state: works out which [EmptyKind] applies ([resolveFeedEmptyKind])
 * from data the feed already holds, and wires each kind's next step. Collects the extra
 * inputs (the source's unfiltered posts, the hidden set, the account's chat lists) only
 * while the feed is actually empty, so a populated feed never subscribes to them.
 *
 * [posts] / [pendingNew] are the ViewModel's feed before the tab ([scopePredicate]) is
 * applied; [onShowAllScope] / [onOpenArchive] switch the folder tab, [onRetry] refreshes.
 */
@Composable
internal fun FeedEmptyState(
    feed: FeedSource,
    tdlibRepo: PostsRepository?,
    ignoredChannels: IgnoredChannelsStore?,
    showOnlyBookmarked: Boolean,
    scopeIsAll: Boolean,
    posts: ImmutableList<TimelinePost>,
    pendingNew: ImmutableList<TimelinePost>,
    scopePredicate: (TimelinePost) -> Boolean,
    feedExcludedKeys: ImmutableSet<String>,
    syncDone: Boolean,
    guestMode: Boolean,
    onAddChannel: (() -> Unit)?,
    onShowAllScope: () -> Unit,
    onOpenArchive: () -> Unit,
    onRetry: () -> Unit,
    /**
     * [EmptyKind.AllHidden]: opens the place where hidden channels are listed so the reader
     * picks what to bring back. Null (guest mode, previews) falls back to un-hiding this
     * account's channels in place.
     */
    onShowHiddenChannels: (() -> Unit)? = null,
    /** Opens a recommended channel tapped in the empty feed; null leaves the cards Join-only. */
    onOpenChannel: ((Long) -> Unit)? = null,
) {
    if (showOnlyBookmarked) {
        EmptyState(EmptyKind.Saved, guestMode = guestMode, onAddChannel = onAddChannel)
        return
    }
    val scope = rememberCoroutineScope()
    val rawPosts by feed.posts.collectAsStateWithLifecycle()
    val hiddenFlow = remember(ignoredChannels) {
        ignoredChannels?.ignored ?: flowOf<ImmutableSet<Long>>(persistentSetOf())
    }
    val hidden: Set<Long> by hiddenFlow.collectAsStateWithLifecycle(initialValue = persistentSetOf())
    // Read only to recompute [feedChannelIds] when the account's chat lists change.
    val mainChatIds = tdlibRepo?.mainChatIds?.collectAsStateWithLifecycle()?.value
    val archivedChatIds = tdlibRepo?.archivedChatIds?.collectAsStateWithLifecycle()?.value
    val memberChatIds = tdlibRepo?.memberChatIds?.collectAsStateWithLifecycle()?.value
    val feedChannelIds: Set<Long>? = remember(tdlibRepo, mainChatIds, memberChatIds, archivedChatIds) {
        tdlibRepo?.feedChannelIds()
    }
    // Guest mode names its channels by their posts, so rows kept only for the Saved tab (of a
    // hidden or unfollowed channel) must not count as feed posts the word filter took away.
    val savedOnlyRows = if (guestMode) feedExcludedKeys else persistentSetOf()
    val postChatIds: Set<Long> = remember(rawPosts, savedOnlyRows) {
        rawPosts.asSequence()
            .filter { it.isReadableInFeed() && it.bookmarkKey() !in savedOnlyRows }
            .mapTo(HashSet()) { it.chatId }
    }
    val kind = remember(
        posts, pendingNew, scopePredicate, feedExcludedKeys, scopeIsAll, syncDone, feedChannelIds, hidden, postChatIds,
    ) {
        resolveFeedEmptyKind(
            savedOnly = false,
            scopeIsAll = scopeIsAll,
            postsOutsideScope = hasPostsOutsideScope(posts, feedExcludedKeys, scopePredicate),
            pendingInScope = pendingNew.any { it.isReadableInFeed() && scopePredicate(it) },
            syncDone = syncDone,
            feedChannelIds = feedChannelIds,
            hiddenChatIds = hidden,
            postChatIds = postChatIds,
        )
    }
    val onAction: (() -> Unit)? = when (kind) {
        EmptyKind.AllHidden -> onShowHiddenChannels ?: ignoredChannels?.let { store ->
            {
                // The Channels tab's "Show all in feed", scoped to this account's channels:
                // the store is shared with guest mode, whose hidden channels must stay hidden.
                val unhide = (feedChannelIds ?: postChatIds).filter { it in hidden }
                scope.launch { withContext(NonCancellable) { store.removeAll(unhide) } }
                Unit
            }
        }
        EmptyKind.ScopeEmpty -> onShowAllScope
        EmptyKind.AllArchived -> onOpenArchive
        EmptyKind.NotLoaded -> onRetry
        EmptyKind.Default, EmptyKind.Saved, EmptyKind.CaughtUp, EmptyKind.Filtered -> null
    }
    // Signed in only: guest mode has no TDLib session to recommend from.
    val recommends = !guestMode && tdlibRepo != null && kind.showsRecommendations()
    val footer: (@Composable () -> Unit)? = remember(kind, recommends, onOpenChannel) {
        if (recommends) {
            { FeedEmptyRecommendations(kind, onOpenChannel) }
        } else {
            null
        }
    }
    EmptyState(kind, guestMode = guestMode, onAddChannel = onAddChannel, onAction = onAction, footer = footer)
}

/**
 * Whether the feed keeps a readable post that the selected tab's [scopePredicate] rejects —
 * the input behind [EmptyKind.AllArchived] / [EmptyKind.ScopeEmpty]. Not merely "any post":
 * a post the tab accepts means its list isn't really empty (the rows are still on their
 * way), which must not be named "outside this tab". In guest mode "All" rejects nothing but
 * [feedExcludedKeys], so "everything is archived" can't come up there.
 */
internal fun hasPostsOutsideScope(
    posts: List<TimelinePost>,
    feedExcludedKeys: Set<String>,
    scopePredicate: (TimelinePost) -> Boolean,
): Boolean = posts.any {
    it.isReadableInFeed() && it.bookmarkKey() !in feedExcludedKeys && !scopePredicate(it)
}

/** Posts the feed can show at all: service notices and expired media never reach it. */
private fun TimelinePost.isReadableInFeed(): Boolean =
    content !is PostContent.Service && content !is PostContent.ExpiredMedia

/**
 * Hosts a non-list state (skeleton, empty hero) inside a pull-to-refresh container. A
 * plain column never scrolls, so it sends the container no nested-scroll events and the
 * pull did nothing — an empty feed could not be refreshed. This wraps [content] in a
 * vertical scroll of exactly the viewport's height: there is nothing to scroll, but the
 * drag reaches the pull-to-refresh connection. [content] is laid out at the full viewport
 * height, so `fillMaxSize` children keep their centring.
 */
@Composable
internal fun PullableFill(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val viewport = maxHeight
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = viewport),
            propagateMinConstraints = true,
        ) {
            content()
        }
    }
}

/**
 * Expressive empty-state hero badge: a 96 dp polygon-masked tile in `secondaryContainer`
 * with a 40 dp glyph centred inside. The polygon (Flower / Heart / Cookie7) is the
 * single largest expressive form on screen at this moment, which is the canonical use
 * Google designers reach for in the M3 Expressive guidelines: hero for personality,
 * dense surfaces stay calm. Pre-allocates the Compose Shape via `asComposeShape` so
 * recompositions don't allocate a fresh PolygonShape per frame.
 */
@Composable
internal fun ExpressiveEmptyHero(
    symbol: String,
    shape: androidx.graphics.shapes.RoundedPolygon,
) {
    val composeShape = shape.asComposeShape()
    // No clip — Flower / Heart / Cookie polygons have dips that would slice the
    // central glyph. Painting the polygon as the backdrop only keeps the icon
    // fully visible while the silhouette reads as the expressive shape.
    Box(
        modifier = Modifier
            .size(96.dp)
            .background(MaterialTheme.colorScheme.secondaryContainer, composeShape),
        contentAlignment = Alignment.Center,
    ) {
        Symbol(
            name = symbol,
            tint = MaterialTheme.colorScheme.onSecondaryContainer,
            size = 40.dp,
        )
    }
}
