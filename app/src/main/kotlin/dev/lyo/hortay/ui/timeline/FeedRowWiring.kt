package dev.lyo.hortay.ui.timeline

import dev.lyo.hortay.ui.main.markWhenOpenBeside
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.R
import dev.lyo.hortay.data.FeedView
import dev.lyo.hortay.data.FeedViewPrefs
import dev.lyo.hortay.data.SettingsStore
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.UserMessageBus
import dev.lyo.hortay.ui.main.LocalUserMessageBus
import dev.lyo.hortay.ui.media.LocalIsCenteredItem
import dev.lyo.hortay.ui.media.LocalIsHighlightedItem
import dev.lyo.hortay.ui.text.LocalInlineExpansion
import dev.lyo.hortay.ui.text.LocalShowFullPost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Everything a post list hands each of its rows that is the same for every row: the active
 * [view], the swipe/series actions, the card's [interactions], the in-place "Show more" state and the viewport-centre key. One
 * instance per list (see [rememberFeedRowContext]), so the merged feed, the channel screen
 * and the guest channel screen build their rows through the single [FeedPostItem] path
 * instead of three copies of the same wiring.
 *
 * @property centeredItemKey the row key nearest the viewport centre, or null on a surface
 *   that doesn't track it (the row then inherits [LocalIsCenteredItem]).
 */
@Stable
internal class FeedRowContext(
    val view: FeedView,
    val actions: FeedRowActions,
    val interactions: PostInteractions,
    val expansion: FeedExpansion,
    val centeredItemKey: State<Any?>?,
    val showChannel: Boolean,
) {
    /**
     * Whether the [FeedView.List] row at [index] of [items] draws its bottom hairline: only
     * when the row visually below it is another post. Above the "New posts" boundary the line
     * doubled up with the boundary's own edge. [reverseLayout] lists draw index − 1 below index.
     */
    fun dividerBelow(items: List<FeedItem>, index: Int, reverseLayout: Boolean): Boolean =
        items.getOrNull(if (reverseLayout) index - 1 else index + 1) is FeedItem.Post

    /**
     * Lazy-list `contentType` for [item]: a post row's slot is reusable only for a row of the
     * same view and content kind ([feedRowContentType]); other rows keep theirs.
     */
    fun contentTypeOf(item: FeedItem): Any = when (item) {
        is FeedItem.Boundary -> feedRowContentType(item)
        is FeedItem.Post -> feedRowContentType(view, feedRowContentType(item))
    }
}

@Composable
internal fun rememberFeedRowContext(
    view: FeedView,
    actions: FeedRowActions,
    interactions: PostInteractions,
    expansion: FeedExpansion,
    centeredItemKey: State<Any?>?,
    showChannel: Boolean = true,
): FeedRowContext = remember(view, actions, interactions, expansion, centeredItemKey, showChannel) {
    FeedRowContext(view, actions, interactions, expansion, centeredItemKey, showChannel)
}

/**
 * One post row of a feed-like list. Owns the per-row wiring every list used to repeat:
 * the centred / highlighted flags for media priority, the card's window top for the hero
 * open ([CardWindowTop], [rememberRowHandlers]), the in-place expansion, and the
 * view-dependent row itself ([FeedPostRow]). [card] draws the screen's own fully wired
 * [PostCard] with the row's [PostInteractions] (hero-open taps already folded in).
 *
 * A List / Big photos row's tap does what a tap on that card's body does
 * ([PostCard]'s `onClick`): a deleted post (an archive tombstone) opens its versions through
 * [onTapRevisions] — pass the same handler the card gets — and any other post goes to the
 * row's [PostInteractions.onPostClick] (the hero open of the post with its comments where the
 * surface has one, else the screen's own post tap).
 *
 * [modifier] wraps the whole row — cards and compact rows alike — so a dissolve source or
 * an entrance animation covers whatever the view draws.
 *
 * A row whose [annotation] carries a folded story ([FeedAnnotation.story]) draws the story
 * instead ([StoryFeedRow]); its key stays the kept post's.
 */
@Composable
internal fun FeedPostItem(
    post: TimelinePost,
    rowKey: String,
    context: FeedRowContext,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    annotation: FeedAnnotation? = null,
    dividerBelow: Boolean = true,
    onTapRevisions: (TimelinePost) -> Unit = {},
    card: @Composable (interactions: PostInteractions) -> Unit,
) {
    val centeredKey = context.centeredItemKey
    // Per-row derivedStateOf: a centre flip invalidates only the two rows whose answer
    // changed, never every row in the viewport.
    val isCentered = if (centeredKey == null) {
        LocalIsCenteredItem.current
    } else {
        remember(rowKey, centeredKey) { derivedStateOf { centeredKey.value == rowKey } }
    }
    val cardTop = remember(rowKey) { CardWindowTop() }
    val handlers = rememberRowHandlers(rowKey, post, context.interactions, cardTop)
    val rowExpansion = remember(rowKey, context.expansion) { context.expansion.row(rowKey) }
    val latestPost = rememberUpdatedState(post)
    val latestOnTapRevisions = rememberUpdatedState(onTapRevisions)
    val onOpen = remember(handlers) {
        {
            val current = latestPost.value
            if (current.isDeleted) latestOnTapRevisions.value(current) else handlers.interactions.onPostClick(current)
        }
    }
    val story = annotation?.story
    if (story != null) {
        // A folded "Головне" story: its own row in every view, no card and no morph.
        StoryFeedRow(
            post = post,
            rowKey = rowKey,
            story = story,
            annotation = annotation,
            view = context.view,
            actions = context.actions,
            dividerBelow = dividerBelow,
            modifier = modifier.then(cardTop.modifier),
        )
        return
    }
    CompositionLocalProvider(
        LocalIsCenteredItem provides isCentered,
        LocalIsHighlightedItem provides highlighted,
        LocalShowFullPost provides handlers.showFull,
        LocalInlineExpansion provides rowExpansion,
    ) {
        FeedPostRow(
            post = post,
            view = context.view,
            rowKey = rowKey,
            actions = context.actions,
            interactions = handlers.interactions,
            onOpen = onOpen,
            modifier = modifier.then(cardTop.modifier).markWhenOpenBeside(post),
            annotation = annotation,
            showChannel = context.showChannel,
            dividerBelow = dividerBelow,
        ) { cardModifier ->
            Box(modifier = cardModifier) { card(handlers.interactions) }
        }
    }
}

/**
 * The row actions of a list, built from its [interactions]:
 *  - swipe toward the end marks the post read through [PostInteractions.onMarkRead] — the
 *    chat's read position moves to it, so every older post of that channel reads too;
 *  - swipe toward the start toggles the bookmark through [PostInteractions.onBookmarkClick],
 *    silently: the row's own bookmark mark shows the new state, and a snackbar is kept for
 *    actions whose result is off screen (the channel read above);
 *  - series / "also covered by" / a folded story go to the merged feed's [annotations]
 *    (null elsewhere); a story row's swipe marks the whole story read.
 *
 * [onSwipeUsed] runs after either swipe (the one-time hint is no longer needed).
 */
@Composable
internal fun rememberFeedRowActions(
    interactions: PostInteractions,
    swipeEnabled: Boolean,
    onSwipeUsed: () -> Unit,
    annotations: FeedAnnotations? = null,
): FeedRowActions {
    val bus = LocalUserMessageBus.current
    val channelReadText = stringResource(R.string.feed_swipe_channel_read)
    val swipeUsed = rememberUpdatedState(onSwipeUsed)
    return remember(interactions, swipeEnabled, annotations, bus, channelReadText) {
        FeedRowActions(
            onMarkRead = { post ->
                interactions.onMarkRead(post)
                swipeUsed.value()
                // The swipe reads the whole channel, most of it off screen: say so, or the
                // reader sees nothing change on rows that the dwell had already read.
                val name = post.rowChannel().name
                bus?.post(text = channelReadText.format(name), severity = UserMessageBus.Severity.Info)
            },
            onToggleSaved = { post ->
                interactions.onBookmarkClick(post)
                swipeUsed.value()
            },
            isSaved = interactions.isBookmarked,
            onExpandSeries = { annotation ->
                // The series key IS the row key of the kept row (see [FeedAnnotation.seriesKey]).
                annotation.seriesKey?.let { key -> annotations?.onExpandSeries?.invoke(key) }
            },
            onOpenCoverage = { post -> annotations?.onOpenCoverage?.invoke(feedItemKey(post)) },
            swipeEnabled = swipeEnabled,
            onOpenStory = { id -> annotations?.onOpenStory?.invoke(id) },
            onMarkStoryRead = annotations?.onMarkStoryRead?.takeIf { swipeEnabled }?.let { mark ->
                { rowKey: String ->
                    mark(rowKey)
                    swipeUsed.value()
                }
            },
        )
    }
}

/**
 * A list's feed view and what goes with it: whether a pinch may switch it, whether the
 * one-time swipe hint is due, and the switch itself.
 */
@Stable
internal class FeedViewController(
    val view: FeedView,
    val pinchEnabled: Boolean,
    val swipeHintDue: Boolean,
    val announcer: FeedViewAnnouncer,
    val switchTo: (FeedView) -> Unit,
    val markSwipeHintSeen: () -> Unit,
)

/**
 * The view of [scope] ([dev.lyo.hortay.data.FeedViewScope]) from [settings], with the
 * pinch switch wired to it. Null [settings] (Saved, previews) is plain Cards with no pinch
 * and no hint.
 *
 * A switch shows at once: the new view is held locally until the DataStore write echoes
 * back, so the rows start morphing in the same frame instead of one frame of the old view.
 * Visible rows morph into the new view ([FeedPostRow]); the list keeps the reader's post
 * where it is through the morph ([ViewSwitchPin]). The screen-reader announcement rides
 * [FeedViewAnnouncer]; there is no visual confirmation — the rows changing is one.
 */
@Composable
internal fun rememberFeedViewController(
    settings: SettingsStore?,
    scope: String,
    listState: LazyListState,
): FeedViewController {
    val prefsFlow: StateFlow<FeedViewPrefs> = remember(settings) {
        settings?.feedViewPrefs ?: MutableStateFlow(FeedViewPrefs())
    }
    val prefs by prefsFlow.collectAsStateWithLifecycle()
    val stored = if (settings == null) FeedView.Cards else prefs.viewFor(scope)
    val pending = remember(scope) { mutableStateOf<FeedView?>(null) }
    LaunchedEffect(stored, pending.value) {
        if (pending.value == stored) pending.value = null
    }
    val view = pending.value ?: stored
    val latestView = rememberUpdatedState(view)
    val latestPrefs = rememberUpdatedState(prefs)
    val hintSeenLocally = remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()
    val announcer = remember { FeedViewAnnouncer() }
    val pin = remember(listState) { ViewSwitchPin(listState) }
    val switchTo = remember(settings, scope, listState, announcer, coroutineScope) {
        { next: FeedView ->
            if (settings != null && next != latestView.value) {
                pin.start(coroutineScope)
                pending.value = next
                announcer.announce(next)
                coroutineScope.launch {
                    withContext(NonCancellable) { settings.setFeedViewForScope(scope, next) }
                }
            }
        }
    }
    val markSwipeHintSeen = remember(settings, coroutineScope) {
        {
            if (settings != null && !hintSeenLocally.value && !latestPrefs.value.swipeHintSeen) {
                hintSeenLocally.value = true
                coroutineScope.launch { withContext(NonCancellable) { settings.markFeedSwipeHintSeen() } }
            }
        }
    }
    val pinchEnabled = settings != null && prefs.pinch
    val hintDue = settings != null && view != FeedView.Cards && !prefs.swipeHintSeen && !hintSeenLocally.value
    return remember(view, pinchEnabled, hintDue, announcer, switchTo, markSwipeHintSeen) {
        FeedViewController(view, pinchEnabled, hintDue, announcer, switchTo, markSwipeHintSeen)
    }
}

/**
 * Keeps the post the reader was on in place while the rows morph into a new view. The anchor
 * is the first row whose start is on screen (else the row at the viewport centre): its key and
 * its offset from the list's start edge are taken BEFORE the switch, and every frame of the
 * morph the list is asked to put that row back at that offset. Row keys don't change between
 * views, but row heights do: the list's own anchor (the first visible row and a pixel offset
 * into it) would let a card above shrink to a one-line row and drag the reader's post up by
 * the difference, or skip it outright.
 *
 * Every row above the anchor shrinks or grows smoothly instead, so where there is no longer
 * enough content above the anchor the list settles at its top (the measure clamps a negative
 * offset there). The pin lets go after [VIEW_SWITCH_PIN_MS], when the reader starts scrolling,
 * or when the anchor leaves the laid-out rows. Under reduced motion the rows snap and the
 * first frame of the pin already lands.
 */
@Stable
private class ViewSwitchPin(private val listState: LazyListState) {
    private var job: Job? = null

    fun start(scope: CoroutineScope) {
        val info = listState.layoutInfo
        val visible = info.visibleItemsInfo
        if (visible.isEmpty()) return
        val anchor = visible.firstOrNull { it.offset >= info.viewportStartOffset }
            ?: run {
                val centre = (info.viewportStartOffset + info.viewportEndOffset) / 2
                visible.minBy { kotlin.math.abs(it.offset + it.size / 2 - centre) }
            }
        val key = anchor.key
        val offset = anchor.offset
        job?.cancel()
        job = scope.launch {
            val start = withFrameMillis { it }
            var now = start
            while (now - start < VIEW_SWITCH_PIN_MS && !listState.isScrollInProgress) {
                val index = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }?.index ?: break
                listState.requestScrollToItem(index, -offset)
                now = withFrameMillis { it }
            }
        }
    }
}

/** How long a view switch holds the reader's post in place: the quiet spring's settle, with margin. */
private const val VIEW_SWITCH_PIN_MS = 700L

/**
 * The feed view's overlays inside a list's box: the one-time swipe hint at the top (below
 * [topInset], the space the list's header takes) while [swipesEnabled] and the hint is due,
 * and the screen-reader announcement of a view switch ([FeedViewSwitchAnnouncement]).
 */
@Composable
internal fun BoxScope.FeedViewOverlays(
    controller: FeedViewController,
    swipesEnabled: Boolean,
    topInset: Dp,
) {
    if (swipesEnabled && controller.swipeHintDue) {
        FeedSwipeHint(
            onDismiss = controller.markSwipeHintSeen,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = topInset)
                .widthIn(max = READING_WIDTH_CAP)
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        )
    }
    FeedViewSwitchAnnouncement(announcer = controller.announcer)
}
