package dev.lyo.hortay.ui.timeline

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.lyo.hortay.R
import dev.lyo.hortay.data.FeedViewScope
import dev.lyo.hortay.data.SettingsStore
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.UserMessageBus
import dev.lyo.hortay.data.newsfeed.ForYouItem
import dev.lyo.hortay.data.newsfeed.ForYouState
import dev.lyo.hortay.ui.main.LocalUserMessageBus
import dev.lyo.hortay.ui.media.LocalScrollGate
import dev.lyo.hortay.ui.theme.HortayExpressive
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * The merged feed's "For you" tab: Telegram's server-ranked recommendations
 * ([ForYouState], from `NewsfeedRepository`), in the server's order.
 *
 * Deliberately NOT routed through the feed's machinery: no latcher, no read cursors, no
 * scope predicate, no unread / arrivals pills, no away card and no cold-start anchor —
 * recommended posts come from channels the reader mostly doesn't follow, so there is no read
 * position to keep or land on. Rows go through the shared [FeedPostItem] / [PostCard] path
 * with the host's [interactions] (tap opens the post with its comments, as in the feed); the
 * view is the tab's own ([FeedViewScope.FOR_YOU]) and pinch switches it. Row swipes are off:
 * a recommended channel has no read cursor to move.
 *
 * Seen posts are reported through [onViewed] (the repository dedups per session) with the
 * feed's dwell rule: ≥ 60 % of the row (or of the viewport, for a taller row) on screen,
 * the list idle, for [FOR_YOU_DWELL_MS], while [active] and the screen is RESUMED — ONE
 * collector for the whole list.
 *
 * Pull-to-refresh belongs to the host's pull container (the feed's own, redirected to a
 * fresh ranking while this tab is shown), so the indicator and its header offset are the
 * feed's. The empty / loading states sit in [PullableFill] so a pull reaches it.
 */
@Composable
internal fun ForYouColumn(
    state: ForYouState,
    listState: LazyListState,
    interactions: PostInteractions,
    settings: SettingsStore?,
    active: Boolean,
    topPadding: Dp,
    bottomPadding: Dp,
    onLoad: () -> Unit,
    onRetry: () -> Unit,
    onOpenTopics: () -> Unit,
    onViewed: (TimelinePost) -> Unit,
    onTapRevisions: (TimelinePost) -> Unit,
    modifier: Modifier = Modifier,
) {
    // First appearance: the repository makes this a no-op while a list is already loaded,
    // so re-entering the tab spends no request.
    LaunchedEffect(Unit) { onLoad() }

    // A refresh that failed over a list keeps the list and says so once per failure.
    val bus = LocalUserMessageBus.current
    val errorText = stringResource(R.string.newsfeed_for_you_error)
    LaunchedEffect(state) {
        if (state is ForYouState.Error && state.items.isNotEmpty()) {
            bus?.post(text = errorText, severity = UserMessageBus.Severity.Warning)
        }
    }

    val items: PersistentList<ForYouItem> = when (state) {
        is ForYouState.Ready -> state.items
        is ForYouState.Error -> state.items
        ForYouState.Idle, ForYouState.Loading -> persistentListOf()
    }
    when {
        state is ForYouState.Idle || state is ForYouState.Loading -> {
            PullableFill(modifier) { SkeletonFeed(modifier = Modifier.fillMaxSize()) }
        }
        state is ForYouState.Error && items.isEmpty() -> {
            PullableFill(modifier) {
                ForYouEmpty(
                    symbol = "cloud_off",
                    title = R.string.newsfeed_for_you_error,
                    body = null,
                    action = R.string.newsfeed_retry,
                    onAction = onRetry,
                    topPadding = topPadding,
                )
            }
        }
        items.isEmpty() -> {
            PullableFill(modifier) {
                ForYouEmpty(
                    symbol = "category",
                    title = R.string.newsfeed_for_you_empty_title,
                    body = R.string.newsfeed_for_you_empty_body,
                    action = R.string.newsfeed_topics_card_action,
                    onAction = onOpenTopics,
                    topPadding = topPadding,
                )
            }
        }
        else -> ForYouList(
            items = items,
            listState = listState,
            interactions = interactions,
            settings = settings,
            active = active,
            topPadding = topPadding,
            bottomPadding = bottomPadding,
            onOpenTopics = onOpenTopics,
            onViewed = onViewed,
            onTapRevisions = onTapRevisions,
            modifier = modifier,
        )
    }
}

@Composable
private fun ForYouList(
    items: PersistentList<ForYouItem>,
    listState: LazyListState,
    interactions: PostInteractions,
    settings: SettingsStore?,
    active: Boolean,
    topPadding: Dp,
    bottomPadding: Dp,
    onOpenTopics: () -> Unit,
    onViewed: (TimelinePost) -> Unit,
    onTapRevisions: (TimelinePost) -> Unit,
    modifier: Modifier,
) {
    val feedView = rememberFeedViewController(settings, FeedViewScope.FOR_YOU, listState)
    val rowActions = rememberFeedRowActions(
        interactions = interactions,
        swipeEnabled = false,
        onSwipeUsed = feedView.markSwipeHintSeen,
    )
    val expansion = rememberFeedExpansion(listState)
    // Same centre rule as the feed (media priority, autoplay); kept as a State so only the
    // two rows whose answer flips recompose.
    val centeredItemKey: State<Any?> = remember(listState) {
        derivedStateOf {
            val info = listState.layoutInfo
            val visible = info.visibleItemsInfo
            if (visible.isEmpty()) return@derivedStateOf null
            val centre = (info.viewportStartOffset + info.viewportEndOffset) / 2
            visible.minByOrNull { kotlin.math.abs(it.offset + it.size / 2 - centre) }?.key
        }
    }
    val rowContext = rememberFeedRowContext(
        view = feedView.view,
        actions = rowActions,
        interactions = interactions,
        expansion = expansion,
        centeredItemKey = centeredItemKey,
    )
    val scrollGate = remember(listState) { derivedStateOf { !listState.isScrollInProgress } }

    ForYouViewDwell(listState = listState, items = items, active = active, onViewed = onViewed)

    val recommendedLabel = stringResource(R.string.newsfeed_for_you_a11y_recommended)
    Box(
        modifier = modifier
            .fillMaxSize()
            .feedPinchToSwitch(feedView.pinchEnabled, feedView.view, feedView.switchTo),
    ) {
        CompositionLocalProvider(LocalScrollGate provides scrollGate) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(top = topPadding, bottom = bottomPadding),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .widthIn(max = READING_WIDTH_CAP)
                    .fillMaxWidth()
                    .fillMaxHeight(),
            ) {
                itemsIndexed(
                    items = items,
                    key = { _, item -> item.key },
                    contentType = { _, item ->
                        when (item) {
                            is ForYouItem.Post -> feedRowContentType(feedView.view, item.post.content.javaClass)
                            ForYouItem.InterestPicker -> INTEREST_PICKER_CONTENT_TYPE
                        }
                    },
                ) { index, item ->
                    when (item) {
                        is ForYouItem.Post -> FeedPostItem(
                            post = item.post,
                            rowKey = item.key,
                            context = rowContext,
                            dividerBelow = items.getOrNull(index + 1) is ForYouItem.Post,
                            onTapRevisions = onTapRevisions,
                            modifier = Modifier.semantics { stateDescription = recommendedLabel },
                        ) { rowInteractions ->
                            PostCard(post = item.post, interactions = rowInteractions, onTapRevisions = onTapRevisions)
                        }
                        ForYouItem.InterestPicker -> ForYouInterestsCard(onOpenTopics = onOpenTopics)
                    }
                }
            }
        }
        FeedViewOverlays(controller = feedView, swipesEnabled = false, topInset = topPadding)
    }
}

/**
 * Reports recommended posts the reader actually looked at: a row counts once ≥ 60 % of it
 * (or of the viewport, for a row taller than it) has stayed on screen with the list idle
 * for [FOR_YOU_DWELL_MS]. One collector for the list; the repository dedups per session.
 */
@Composable
private fun ForYouViewDwell(
    listState: LazyListState,
    items: PersistentList<ForYouItem>,
    active: Boolean,
    onViewed: (TimelinePost) -> Unit,
) {
    val itemsState = rememberUpdatedState(items)
    val onViewedState = rememberUpdatedState(onViewed)
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(listState, active, lifecycleOwner) {
        if (!active) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow<List<Any>> {
                if (listState.isScrollInProgress) return@snapshotFlow emptyList()
                val info = listState.layoutInfo
                val start = info.viewportStartOffset
                val end = info.viewportEndOffset
                val viewport = (end - start).coerceAtLeast(1)
                info.visibleItemsInfo.mapNotNull { row ->
                    val shown = (minOf(row.offset + row.size, end) - maxOf(row.offset, start)).coerceAtLeast(0)
                    val basis = minOf(row.size, viewport).coerceAtLeast(1)
                    if (shown.toFloat() / basis >= FOR_YOU_VISIBLE_FRACTION) row.key else null
                }
            }
                .distinctUntilChanged()
                .collectLatest { keys ->
                    if (keys.isEmpty()) return@collectLatest
                    delay(FOR_YOU_DWELL_MS)
                    val byKey = itemsState.value
                    for (key in keys) {
                        val post = (byKey.firstOrNull { it.key == key } as? ForYouItem.Post)?.post ?: continue
                        onViewedState.value(post)
                    }
                }
        }
    }
}

/** The server's in-list ask for interest topics: a quiet card, not a post. */
@Composable
private fun ForYouInterestsCard(onOpenTopics: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
            Text(
                text = stringResource(R.string.newsfeed_topics_card_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(12.dp))
            FilledTonalButton(
                onClick = onOpenTopics,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.newsfeed_topics_card_action))
            }
        }
    }
}

/** Empty or failed "For you", in the feed's empty-state language ([ExpressiveEmptyHero]). */
@Composable
private fun ForYouEmpty(
    symbol: String,
    @StringRes title: Int,
    @StringRes body: Int?,
    @StringRes action: Int,
    onAction: () -> Unit,
    topPadding: Dp,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = topPadding)
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ExpressiveEmptyHero(symbol = symbol, shape = HortayExpressive.EmptyStateMask)
        Spacer(Modifier.height(20.dp))
        Text(
            text = stringResource(title),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        if (body != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(body),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.height(20.dp))
        Button(onClick = onAction, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(text = stringResource(action))
        }
    }
}

private const val INTEREST_PICKER_CONTENT_TYPE = "foryou_interests"
private const val FOR_YOU_DWELL_MS = 500L
private const val FOR_YOU_VISIBLE_FRACTION = 0.6f
