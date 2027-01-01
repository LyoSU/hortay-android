@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.main

import androidx.compose.foundation.layout.Column
import dev.lyo.hortay.ui.speech.SpeakingStrip
import dev.lyo.hortay.ui.components.HortaySnackbarHost
import dev.lyo.hortay.ui.timeline.PostSummarizer
import dev.lyo.hortay.ui.timeline.LocalPostSummarizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import dev.lyo.hortay.ui.search.ChannelsSearchScreen
import dev.lyo.hortay.ui.search.rememberSearchOverlayState
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import dev.lyo.hortay.ui.theme.LocalGlassBackdrop
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import dev.lyo.hortay.AppGraph
import dev.lyo.hortay.R
import dev.lyo.hortay.data.nav.ArchiveKey
import dev.lyo.hortay.data.nav.ArchiveSettingsKey
import dev.lyo.hortay.data.nav.ChannelKey
import dev.lyo.hortay.data.nav.ChannelMediaKey
import dev.lyo.hortay.data.nav.CommentsKey
import dev.lyo.hortay.data.nav.HomeKey
import dev.lyo.hortay.data.nav.StoriesKey
import dev.lyo.hortay.data.nav.TranscriptionSettingsKey
import dev.lyo.hortay.data.nav.StoryKey
import dev.lyo.hortay.data.nav.WebChannelKey
import dev.lyo.hortay.data.nav.WebChannelMediaKey
import dev.lyo.hortay.data.PublicHandleResult
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.UserMessageBus
import dev.lyo.hortay.data.report.ReportTarget
import dev.lyo.hortay.ui.media.AudioMiniPlayer
import dev.lyo.hortay.ui.media.FloatingVideoNote
import dev.lyo.hortay.ui.media.rememberAudioMiniPlayerState
import dev.lyo.hortay.ui.theme.HortaySpacing
import dev.lyo.hortay.ui.timeline.LocalReadCursors
import dev.lyo.hortay.ui.users.LocalUserProfileOpener
import dev.lyo.hortay.ui.users.UserProfileOpener
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * How long a channel-open tap is allowed to wait for
 * [PostsRepository.loadChannelHistory] before pushing [ChannelKey]
 * anyway. See the KDoc on `pushChannel` for the rationale on awaiting the
 * prefetch instead of pushing in parallel.
 *
 * 400 ms sits inside the "feels responsive" perceptual band (under 500 ms is
 * not consciously read as lag), but well above the typical local-cache /
 * Wi-Fi RPC time for `GetChatHistory` (~100-250 ms in steady state). The
 * common case is the tap looks instant; only slow paths cross the timeout,
 * and the destination's [ChannelUiState.Resolving] gate paints a skeleton
 * once mounted so the user gets visible feedback rather than a hanging tap.
 */
private const val CHANNEL_PUSH_PREFETCH_TIMEOUT_MS = 400L

/** Approximate height of [FloatingNavBar] (excluding system insets) a snackbar must clear on Home. */
private val FLOATING_NAV_BAR_CLEARANCE = 76.dp

/**
 * 0..1 collapse fraction for the bottom nav-bar's hide-on-scroll, shared between the feed
 * (writer: [dev.lyo.hortay.ui.timeline.TimelineScreen], from its header scrollBehavior's
 * `collapsedFraction`) and the [FloatingNavBar] (reader). 0 = fully shown, 1 = slid off-screen.
 * Null when no collapsing feed is driving it, in which case the bar stays put.
 */
val LocalNavBarCollapse = staticCompositionLocalOf<MutableFloatState?> { null }

/**
 * Top-level container that owns nav-tab state, the global channel filter and the comments
 * overlay, then dispatches the four primary surfaces.
 *
 * Sub-composables split out (all in this package):
 *  - [DeepLinkDispatcher]  — collects [AppGraph.deepLinkRouter] events and routes to nav pushes.
 *  - [TabContentSwitcher]  — Feed / Channels / Saved / Profile AnimatedContent crossfade.
 *  - [RenderNavKey]        — maps one Navigation 3 detail key to its screen (per `entry<T>`).
 *  - [MainScaffoldDialogs] — invite preview, report flow sheet, user profile sheet.
 */
@Composable
fun MainScaffold(graph: AppGraph) {
    // Navigation state — plain `remember`, deliberately NOT `rememberSaveable`. Tab
    // selection and the channel back-stack reset to defaults on every fresh Activity
    // create (cold launch, swipe-from-recents, memory-pressure restart), so opening
    // the app always lands on the Feed top. The previous saveable form caused a
    // recurring UX complaint: closing on the Saved tab (or several channels deep)
    // reopened the app exactly there, even after an overnight gap. Twitter / Telegram
    // / Instagram all reset their top-level navigation on cold launch — restoring
    // multi-hour-old navigation reads as the app teleporting the user somewhere
    // stale.
    //
    // Trade-off: a recreated activity also resets navigation. MainActivity handles
    // size and orientation changes itself, so that only happens when the system kills it. Scroll
    // positions inside individual screens stay `rememberSaveable` (via the parent
    // `SaveableStateProvider` chain) so configuration changes and memory-pressure
    // recoveries within a session preserve in-screen state — only the top-level
    // route resets.
    //
    // Detail navigation runs on the Navigation 3 back stack [AppGraph.backStack]
    // (a SnapshotStateList of [AppNavKey]); each push appends a key — permits
    // unlimited nesting in the Telegram-Android pattern: channel → comments →
    // channel → comments → …
    //
    // NavDisplay owns back gestures + predictive back, and its entry decorators
    // give every entry its own saveable-state bag and ViewModelStore (cleared on
    // pop) — replacing the old per-entryId SaveableStateProvider + viewModel(key)
    // wiring and the per-chatId ViewModelStore leak it caused.
    var selectedTab by remember { mutableStateOf(NavTab.Feed) }
    // Navigation 3 back stack on the graph. Root is always [HomeKey] (the tab scaffold renders
    // beneath the NavDisplay), detail keys push on top, so `size > 1` ⇔ an overlay is showing.
    val backStack = graph.backStack
    val hasOverlay = backStack.size > 1

    // Wide windows (tablets, unfolded phones, desktop): a rail instead of the bottom bar and,
    // wider still, the tab's list beside the open detail. Profile brings its own two panes
    // (SettingsScreen), so it takes the whole width.
    val layout = rememberWindowLayout()
    val twoPane = layout == WindowLayout.TwoPane && selectedTab != NavTab.Profile
    // The tabs are on screen: nothing is open, or it is open beside them.
    val homeVisible = !hasOverlay || twoPane

    val scope = rememberCoroutineScope()

    // Nav helpers route through [AppGraph.nav]. The active tab is NOT
    // touched on push — under the nav-overlay the user's originating tab
    // (Channels, Saved, …) keeps rendering, so a predictive-back swipe
    // reveals the right content underneath. Pop just removes the top
    // overlay layer; tab restoration is automatic because we never moved
    // away from it.
    //
    // Await-prefetch contract for channel-opens. The push waits for the
    // deep history load to settle (up to [CHANNEL_PUSH_PREFETCH_TIMEOUT_MS])
    // before mounting [ChannelKey]. On warm re-entry the cooldown
    // short-circuit inside [PostsRepository.loadChannelHistory] returns
    // immediately, so the tap → push transition is still effectively
    // instant. On cold first entry — the case where
    // [PostsRepository.refreshLocked]'s cold-start harvest has populated
    // exactly one post per channel from `Chat.lastMessage` — the wait
    // ensures the [_posts] slice is full BEFORE the destination mounts.
    // Otherwise the user would see the LazyColumn lay out with one post,
    // then 79 older posts merge in above mid-frame; in OldestUnreadFirst
    // (asc-by-date, newer at the bottom) the visible row reads as
    // "stretching" while older history pops in over the top — the
    // user-reported "стрімає, посто двигається" symptom.
    //
    // The timeout is a safety: slow networks / FLOOD_WAIT can stall
    // loadChannelHistory past the perceptible-lag threshold, and a
    // tap that hangs forever is worse than a brief skeleton. After
    // [CHANNEL_PUSH_PREFETCH_TIMEOUT_MS] we push regardless, and the
    // destination's existing [ChannelUiState.Resolving] gate paints
    // the skeleton until the load finally lands.
    //
    // This deliberately walks back the "push is instant; prefetch is
    // fire-and-forget" rule from the earlier tap-navigation contract
    // (see [data/TapNavigation.kt]). The earlier rationale assumed the
    // destination-side anti-flicker grace alone was enough — it is for
    // Newest sort where the single cold-harvest post happens to sit at
    // the LazyColumn's lastIndex and 79 history posts merge in below
    // the viewport, invisible. In OldestUnreadFirst the geometry
    // inverts: the cold-harvest post sits at the bottom (newest) of
    // an asc-sort, and history insertions land above — squarely in
    // the user's field of view.
    //
    // Pushes waiting on their prefetch: one prefetch per channel, and only the latest tap
    // lands (see [ChannelPushRequests]).
    val channelPushes = remember { ChannelPushRequests() }
    // Cross-channel search overlay. Query, results and scroll are hoisted here (plain
    // `remember`, see [SearchOverlayState]) so reopening search shows what the reader looked
    // for last, and Back from a result reopens it as it was.
    val searchOverlay = rememberSearchOverlayState()
    // Opens a detail from a tab's list. Beside the detail pane it takes the place of what is
    // open there; otherwise it is a push like any other.
    val openFromList: (dev.lyo.hortay.data.nav.AppNavKey) -> Unit = remember(backStack, searchOverlay, twoPane) {
        { key ->
            if (twoPane) searchOverlay.disarmReturn()
            backStack.openDetail(key, replace = twoPane, isSame = ::isSameDetail)
        }
    }
    // [onPushed] runs right after the ChannelKey lands on the stack (not when the push is
    // dropped: a dedupe, or the user navigated elsewhere during the prefetch await).
    val pushChannelThen: (Long, Long?, Boolean, (() -> Unit)?) -> Unit = { chatId, scrollTo, fromList, onPushed ->
        if (channelPushes.request(chatId, scrollTo, graph.backStack.lastOrNull(), onPushed, replace = fromList)) {
            scope.launch {
                try {
                    kotlinx.coroutines.withTimeoutOrNull(CHANNEL_PUSH_PREFETCH_TIMEOUT_MS) {
                        graph.postsRepository.loadChannelHistory(chatId)
                    }
                    // The user may have navigated elsewhere during the await (e.g. the same
                    // tap also opened comments); a late channel must not land on top of that.
                    channelPushes.landing(chatId, top = graph.backStack.lastOrNull())?.let { push ->
                        val key = ChannelKey(chatId = chatId, scrollToMessageId = push.scrollTo)
                        if (push.replace) openFromList(key) else graph.backStack.add(key)
                        graph.channelShortcuts.onChannelOpened(chatId)
                        push.onPushed?.invoke()
                    }
                } finally {
                    channelPushes.finish(chatId)
                }
            }
        }
        Unit
    }
    val pushChannel: (Long, Long?) -> Unit = { chatId, scrollTo -> pushChannelThen(chatId, scrollTo, false, null) }
    val pushChannelFromList: (Long, Long?) -> Unit = { chatId, scrollTo ->
        pushChannelThen(chatId, scrollTo, true, null)
    }
    // A channel opened while the search overlay is up (a result tap, or a link / mention
    // tapped inside a result): close search first — it is a full-screen dialog and the pushed
    // channel would sit under it — and have Back from that channel reopen it.
    val pushChannelOverSearch: (Long, Long?) -> Unit = { chatId, scrollTo ->
        if (searchOverlay.isOpen) {
            searchOverlay.close()
            pushChannelThen(chatId, scrollTo, false) { searchOverlay.armReturn(graph.backStack.size) }
        } else {
            pushChannel(chatId, scrollTo)
        }
    }
    // Back from a result's channel: once the stack drops below the depth recorded at the
    // push, the overlay comes back with its results.
    LaunchedEffect(searchOverlay, graph) {
        snapshotFlow { graph.backStack.size }.collect { searchOverlay.onBackStackSize(it) }
    }
    // Same parallel-prefetch contract as [pushChannel], applied to the
    // comments overlay. [primeCommentsForOpen] kicks off [prefetchThread]
    // so the anchor resolve and one batch of history land in TDLib's
    // local DB. The screen-side grace decides whether to paint the
    // loading overlay.
    val pushComments: (TimelinePost) -> Unit = { post ->
        graph.commentsRepository.primeCommentsForOpen(post)
        graph.backStack.add(CommentsKey(anchor = post))
    }
    // Hero-open from a feed/channel post tap or its "Показати більше": open the full post
    // positioned at [anchorY] — the post's absolute on-screen Y captured in the feed — so it
    // lands exactly where it sat (can be negative for a long post scrolled past its top).
    val pushCommentsHero: (TimelinePost, Int) -> Unit = { post, anchorY ->
        graph.commentsRepository.primeCommentsForOpen(post)
        graph.backStack.add(CommentsKey(anchor = post, heroAnchorY = anchorY))
    }
    // The same two taps from a tab's list. In the pane beside it the post has no place on
    // screen to open from, so it opens from its top.
    val openCommentsFromList: (TimelinePost) -> Unit = { post ->
        graph.commentsRepository.primeCommentsForOpen(post)
        openFromList(CommentsKey(anchor = post))
    }
    val openCommentsHeroFromList: (TimelinePost, Int) -> Unit = { post, anchorY ->
        if (twoPane) openCommentsFromList(post) else pushCommentsHero(post, anchorY)
    }
    // Pop a detail entry. Guarded so the [HomeKey] root is never removed (NavDisplay always
    // needs a root; an empty stack would crash it).
    val popNav: () -> Unit = {
        if (graph.backStack.size > 1) graph.backStack.removeAt(graph.backStack.lastIndex)
    }

    // Monotonic counter: each re-tap on Home (or brand) bumps it once. The Feed observes the
    // value and decides scroll-to-top vs refresh based on its own scroll position.
    var homeTapTrigger by remember { mutableLongStateOf(0L) }
    // Same for a re-tap on the active Saved tab; Channels / Profile hear [tabReselect].
    var savedTapTrigger by remember { mutableLongStateOf(0L) }
    // Bumped by the feed's "every channel is hidden" empty state: the Channels tab selects
    // its Hidden filter once per new value.
    var channelsHiddenFilterRequest by remember { mutableLongStateOf(0L) }
    val tabReselect = remember { TabReselectSignal() }
    // Shared by the bottom bar and the rail. Re-tapping the active tab scrolls it to its top:
    // Feed / Saved bump their trigger (scroll-to-top, or refresh if already there), every tab
    // hears [tabReselect]. On the rail a detail may cover the tabs: then any tap uncovers them.
    val onSelectTab: (NavTab) -> Unit = { tab ->
        if (tab == selectedTab && homeVisible) {
            when (tab) {
                NavTab.Feed -> homeTapTrigger = System.nanoTime()
                NavTab.Saved -> savedTapTrigger = System.nanoTime()
                NavTab.Channels, NavTab.Profile -> Unit
            }
            tabReselect.reselect(tab)
        }
        if (hasOverlay && (!twoPane || tab == NavTab.Profile)) {
            searchOverlay.disarmReturn()
            backStack.popToRoot()
        }
        selectedTab = tab
    }
    val paneStrategies = rememberPaneStrategies<dev.lyo.hortay.data.nav.AppNavKey>(twoPane) {
        DetailPlaceholder(symbol = "newspaper", text = stringResource(R.string.detail_pane_empty))
    }
    val openDetailKey = remember(backStack) { derivedStateOf { backStack.getOrNull(1) } }
    val navBarClearance = if (hasOverlay || layout.hasRail) 0.dp else FLOATING_NAV_BAR_CLEARANCE
    val connection by graph.tdClient.connection.collectAsStateWithLifecycle()
    val floodWaitUntilMs by graph.tdClient.floodWaitUntilMs.collectAsStateWithLifecycle()

    // Single SnackbarHost owned by the scaffold so transient errors land on whichever
    // tab the user is currently looking at. Subscribing to the bus only while composed
    // means messages buffered during foreground transitions get delivered as soon as
    // we resume; a flooded bus drops oldest (see [UserMessageBus]) so we never queue
    // a stale apology that no longer reflects the current state.
    val snackbarHostState = remember { SnackbarHostState() }
    UserMessageSnackbarRelay(graph = graph, hostState = snackbarHostState)
    // Bottom chrome a detail screen floats (channel join bar) that the host lifts above.
    val snackbarObstruction = remember { dev.lyo.hortay.ui.components.SnackbarBottomObstruction() }

    val res = LocalContext.current.resources

    // User-profile sheet pendant. Local state — unlike the report flow, no TDLib write
    // is staged in here, so a rotation just re-fetches the profile (cheap, three cached
    // local reads in the steady state). [UserProfileOpener] is a `fun interface` so
    // re-providing the local on every recomposition still preserves equality identity
    // for skippable propagation under the provider.
    //
    // Declared above the channel-open gates and the DeepLinkDispatcher so both can
    // route `PublicHandleResult.User` straight to the in-app sheet — same surface as
    // an in-text `TextEntityTypeMentionName` tap, no Telegram-client bounce.
    var pendingUserId by remember { mutableStateOf<Long?>(null) }
    // Soft-gated by design — the sheet renders with `null` profile and the
    // seed name / avatar from the trigger (PostCard sender row, in-text
    // mention, forward chip), so it's never blank on first frame. The
    // sheet's own `LaunchedEffect(userId)` then runs `GetUser` +
    // `GetUserFullInfo`; bio / personal-channel rows fade in as fields
    // populate. No push-side prefetch — the sheet enters its animation
    // and fetches in parallel, like every other tap target in the app.
    val userProfileOpener = remember {
        UserProfileOpener { userId -> pendingUserId = userId }
    }

    /**
     * Gated channel-open for in-app gestures (forward-source chip, cross-channel
     * quote-tap, post-channel-name tap when it differs from the host, channel /
     * author-chip / reply-quote affordances inside a Comments overlay). Mirrors
     * the type-gate the deep-link dispatcher runs against
     * [dev.lyo.hortay.data.DeepLink]. Non-channel targets (basic group,
     * supergroup-chat) surface a kind-keyed snackbar; 1:1 user / bot targets
     * open the in-app user-profile sheet, matching how `@username` mentions
     * resolve. Hortay's product scope is broadcast channels only, so the right
     * answer for groups is the snackbar — same as the deep-link path.
     *
     * Smart back-stack shortcut: when the destination matches the [ChannelKey]
     * directly below the current top and no scroll target is requested, this acts
     * as a pop instead of a push. The user is asking to return to a channel that
     * is already one swipe-back away — stacking a duplicate would force a
     * double-back to exit AND remount the original. Pop preserves both the existing
     * entry's scroll / ViewModel and natural back semantics. Two surfaces hit
     * this uniformly: tap-channel-chip / tap-author-header inside a Comments
     * overlay anchored at a post of its own channel, and tap-forward-source
     * inside Channel-B for a post originally from Channel-A when A sits directly
     * below in the stack.
     *
     * The shortcut is gated on `scrollTo == null`: a reply-quote tap with an
     * explicit `replyToMessageId` needs a fresh entry to honour the target —
     * the already-mounted channel below holds its own scroll state and won't
     * react to a different anchor. The redundant duplicate is the lesser evil
     * there (back-swipe sequence is still correct).
     *
     * User-case overlay collapse: when the resolved kind is a 1:1 user / bot
     * AND we're currently inside a Comments overlay, pop it before surfacing
     * the user-profile sheet — the "go to original" promise can't resolve to a
     * channel screen, so the overlay has nothing left to show. For feed /
     * channel surfaces the top isn't Comments and the overlay stays put.
     */
    val openChannelSafely: (Long, Long?, Boolean) -> Unit = { chatId, scrollTo, fromList ->
        scope.launch {
            when (val resolved = graph.channelDirectory.resolveChatKind(chatId)) {
                is PublicHandleResult.Channel -> {
                    val below = graph.backStack.getOrNull(graph.backStack.lastIndex - 1)
                    val matchesBelow = !fromList && scrollTo == null &&
                        below is ChannelKey &&
                        below.chatId == resolved.chatId
                    if (matchesBelow) popNav()
                    else pushChannelThen(resolved.chatId, scrollTo, fromList, null)
                }
                is PublicHandleResult.User -> {
                    if (!fromList && graph.backStack.lastOrNull() is CommentsKey) popNav()
                    userProfileOpener.open(resolved.userId)
                }
                is PublicHandleResult.Unsupported -> {
                    graph.userMessages.post(
                        res.getString(unsupportedHandleMessageId(resolved.kind)),
                        UserMessageBus.Severity.Info,
                    )
                }
                is PublicHandleResult.NotFound -> {
                    graph.userMessages.post(res.getString(R.string.link_not_found))
                }
            }
        }
        Unit
    }

    val safelyOpenChannel: (Long, Long?) -> Unit = { chatId, scrollTo -> openChannelSafely(chatId, scrollTo, false) }
    val safelyOpenChannelFromList: (Long, Long?) -> Unit = { chatId, scrollTo ->
        openChannelSafely(chatId, scrollTo, true)
    }

    DeepLinkDispatcher(
        router = graph.deepLinkRouter,
        userMessages = graph.userMessages,
        linkDialogs = graph.linkDialogs,
        resolvePublicHandle = graph.channelDirectory::resolvePublicHandle,
        resolveChatKind = graph.channelDirectory::resolveChatKind,
        previewChatInvite = graph.channelActions::previewChatInvite,
        onPushChannel = pushChannelOverSearch,
        onOpenUser = { userId -> userProfileOpener.open(userId) },
        // Hashtag taps land in the all-channels search, prefilled with the tag.
        onHashtagSearch = { tag, _ -> searchOverlay.open(prefill = tag) },
    )

    // Pending report: (chatId, messageId, token). Hoisted off local state onto
    // [AppGraph.reportDialogs] so a rotation mid-flow doesn't drop the sheet on
    // the floor — `ReportFlowViewModel` keeps partial answers across TDLib
    // roundtrips, and a re-created composition starting with null target would
    // erase the user's progress visibly.
    val openReport: (Long, Long?) -> Unit = { chatId, messageId ->
        graph.reportDialogs.open(ReportTarget(chatId, messageId, System.nanoTime()))
    }
    val onLinkNotFound: () -> Unit = {
        graph.userMessages.post(res.getString(R.string.link_not_found), UserMessageBus.Severity.Info)
    }
    // Bottom inset handed to full-screen detail screens that aren't self-contained Scaffolds for
    // the bottom edge (ChannelScreen reads contentPadding.bottom for its list clearance). The
    // tab scaffold under HomeKey owns the FloatingNavBar inset itself; details only need to clear
    // the system navigation bar. CommentsScreen / ArchiveScreen are full Scaffolds and ignore it.
    //
    // Audio mini-player: while it shows (a track is loaded, its row is off screen) it floats
    // above the nav bar on Home and above the system bar inset on details and over the search
    // overlay. Details get its height added to this bottom inset so lists and corner buttons
    // clear it; on Home it is part of the bottomBar slot ([HomeBottomChrome]), so the tab
    // content's padding already includes it, and it stays on screen when the nav bar collapses.
    val audioMini = rememberAudioMiniPlayerState()
    val audioMiniWanted = audioMini.wanted
    val openAudioSource: (dev.lyo.hortay.ui.media.AudioPlaybackSession.MessageRef) -> Unit = remember(safelyOpenChannel) {
        { ref -> safelyOpenChannel(ref.chatId, ref.messageId) }
    }
    val detailContentPadding = (
        // Beside the tabs' list the strip stays in the list.
        if (audioMiniWanted && !homeVisible) WindowInsets.navigationBars.add(WindowInsets(bottom = audioMini.clearance))
        else WindowInsets.navigationBars
        ).asPaddingValues()

    // Predictive back for the detail stack is owned by NavDisplay now (it animates the leaving
    // entry and reveals the one below during the gesture — what the hand-rolled top-2 renderer
    // used to do). Only the "at root, not on Feed → return to Feed" case stays a plain
    // BackHandler; when a detail overlay is up, NavDisplay consumes back first.
    BackHandler(enabled = !hasOverlay && selectedTab != NavTab.Feed) {
        selectedTab = NavTab.Feed
    }

    // Saveable-state holder for the tab AnimatedContent inside the HomeKey scene. Each tab
    // (Feed / Channels / Saved / Profile) gets its own SaveableStateProvider scope keyed by
    // tab name, so rememberSaveable / list-state / scroll-state inside each tab survives the
    // AnimatedContent mount/unmount cycle. Detail-screen state (channel, comments) is NOT held
    // here — NavDisplay's entry decorators own per-entry saveable state + ViewModelStore.
    val tabStateHolder = rememberSaveableStateHolder()

    // Live cursor holder collected once, mutated in place via diff-apply so
    // per-key Compose snapshot subscribers (PostCard, ↓N counter, boundary
    // derivedStateOf) are invalidated only when their own chat's cursor
    // changes. The previous `collectAsStateWithLifecycle()` over a
    // PersistentMap-typed flow swapped a fresh map identity into the
    // `staticCompositionLocalOf<ReadCursors>` on every put — which
    // invalidated the entire CompositionLocalProvider subtree (including
    // the feed LazyColumn) for every dwell-ack and external read sync,
    // producing the per-frame jank the user reported during scroll.
    val cursorHolder =
        dev.lyo.hortay.ui.timeline.rememberCursorHolder(graph.postsRepository.chatReadCursors)
    val feedOrder by graph.settingsStore.feedOrder.collectAsStateWithLifecycle(
        initialValue = dev.lyo.hortay.data.FeedOrder.OldestUnreadFirst,
    )
    val snapScroll by graph.settingsStore.snapScroll.collectAsStateWithLifecycle(
        initialValue = false,
    )
    val archiveInAllFeed by graph.archiveInAllFeedState.collectAsStateWithLifecycle()
    val inlineVideoAutoplay by graph.settingsStore.inlineVideoAutoplay.collectAsStateWithLifecycle(
        initialValue = true,
    )

    // Mode-agnostic read-state ack handed to TimelineScreen / ChannelScreen. TDLib
    // mode groups the dwell-batch by chatId and bridges to viewMessages(forceRead=true)
    // — the canonical TDLib path that advances `lastReadInboxMessageId` server-side
    // and surfaces the read through to the official Telegram client.
    //
    // `remember`-wrapped on the stable AppGraph identity so the lambda referenced
    // by `markAsRead` keeps the same instance across MainScaffold recompositions.
    // Without this, every recomposition allocates a fresh closure, breaking
    // skippability of TimelineScreen's `interactions = remember(...)` and
    // `ackedRead = remember(markAsRead)` blocks — which would trigger redundant
    // `viewMessages` RPCs on every dwell-batch evaluation.
    val tdlibMarkAsRead: suspend (List<TimelinePost>) -> Unit = remember(graph) {
        { batch ->
            // Side by side, each started at once: one chat's ack can wait minutes on a rate
            // limit, and the chats behind it would lose theirs when this screen goes away.
            coroutineScope {
                batch.groupBy { it.chatId }.forEach { (chatId, group) ->
                    // Expand each post to every album-member id so TDLib advances
                    // lastReadInboxMessageId past the LAST member, not just the
                    // anchor (anchor = lowest id, so an album-aware comparison in
                    // isUnreadIn would otherwise re-light the card as unread until
                    // the cursor crossed every member). Solo posts contribute
                    // their own id via the ifEmpty fallback.
                    val ids = group.flatMap { post ->
                        post.albumMessageIds.ifEmpty { listOf(post.id) }
                    }.distinct()
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        graph.postsRepository.viewMessages(chatId, ids)
                    }
                }
            }
        }
    }
    // Same stability concern as [tdlibMarkAsRead]: TimelineScreen / ChannelScreen
    // hold `onReportClick` and `canReport` as parameters that feed into
    // `interactions = remember(...)`. Fresh lambdas per recomposition would invalidate
    // that remember block and propagate unstable callbacks down to PostCard.
    val onPostReportClick = remember(graph) {
        { post: TimelinePost ->
            graph.reportDialogs.open(
                ReportTarget(
                    post.chatId,
                    if (post.id != 0L) post.id else null,
                    System.nanoTime(),
                ),
            )
        }
    }
    val canReportPost = remember { { post: TimelinePost -> post.canReportChat } }

    // Wrap the entire content tree with the in-app UriHandler. Every descendant call
    // — LinkAnnotation.Url taps in post bodies, WebPreviewCard opens, AddChannelSheet
    // affordances, settings author rows — goes through this handler, which checks each
    // URL against the Telegram link resolver before falling back to the OS. One
    // interceptor wired here is cheaper than wrapping every Text call-site individually
    // and guarantees no path leaks straight to ACTION_VIEW.
    // Summaries come back in the app's language (TDLib translates when the post differs).
    val postSummarizer = remember(graph) {
        PostSummarizer { post ->
            graph.postsRepository.summarize(post.chatId, post.id, java.util.Locale.getDefault().language)
        }
    }
    // Callback buttons of posts' inline keyboards; guest mode leaves this null.
    val inlineCallbackPresser: dev.lyo.hortay.ui.timeline.InlineCallbackPresser = remember(graph) {
        { chatId, messageId, data -> graph.inlineKeyboards.pressCallback(chatId, messageId, data) }
    }
    // "Show original" on a post a bot replaced for this reader; guest mode leaves this null.
    val ephemeralRestorer: dev.lyo.hortay.ui.timeline.EphemeralRestorer = remember(graph) {
        { chatId, messageId -> graph.postsRepository.restoreEphemeral(chatId, messageId) }
    }
    // Static map pictures on location cards; guest mode (no TDLib) leaves this null.
    val mapThumbnailResolver: dev.lyo.hortay.ui.timeline.MapThumbnailResolver = remember(graph) {
        { request -> graph.mapThumbnails.resolve(request) }
    }
    // "Language packs" under a voice message that needs one. Search is a full-screen dialog:
    // it closes first and comes back on Back, as in [pushChannelOverSearch].
    val openTranscriptionSettings: () -> Unit = remember(graph, searchOverlay) {
        {
            val fromSearch = searchOverlay.isOpen
            if (fromSearch) searchOverlay.close()
            graph.backStack.add(TranscriptionSettingsKey)
            if (fromSearch) searchOverlay.armReturn(graph.backStack.size)
        }
    }
    LinkAwareScaffold(graph, feed = graph.postsRepository) {
        CompositionLocalProvider(
            dev.lyo.hortay.ui.transcribe.LocalOpenTranscriptionSettings provides openTranscriptionSettings,
            dev.lyo.hortay.ui.timeline.LocalInlineCallbackPresser provides inlineCallbackPresser,
            dev.lyo.hortay.ui.timeline.LocalEphemeralRestorer provides ephemeralRestorer,
            dev.lyo.hortay.ui.timeline.LocalMapThumbnailResolver provides mapThumbnailResolver,
            LocalReadCursors provides cursorHolder,
            dev.lyo.hortay.ui.media.LocalInlineVideoAutoplay provides inlineVideoAutoplay,
            LocalUserProfileOpener provides userProfileOpener,
            LocalUserMessageBus provides graph.userMessages,
            LocalPostSummarizer provides postSummarizer,
            dev.lyo.hortay.ui.components.LocalSnackbarBottomObstruction provides snackbarObstruction,
        ) {
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                snackbarHost = {
                    // Scaffold's own insets are zeroed, so clear the system nav bar / IME here,
                    // and lift above the floating tab bar while Home (no detail pushed) shows it.
                    HortaySnackbarHost(
                        snackbarHostState,
                        modifier = Modifier
                            .navigationBarsPadding()
                            .imePadding()
                            .padding(
                                bottom = navBarClearance +
                                    (if (audioMiniWanted) audioMini.clearance else 0.dp),
                            ),
                    )
                },
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
            ) { scaffoldPadding ->
                Row(modifier = Modifier.fillMaxSize().padding(scaffoldPadding)) {
                if (layout.hasRail) HortayNavRail(selected = selectedTab, onSelect = onSelectTab)
                Box(modifier = Modifier.weight(1f).fillMaxHeight().besideNavRail(layout.hasRail)) {
                    // Navigation 3 owns every scene. HomeKey renders the tab scaffold (feed +
                    // bottom nav bar); detail keys render full-screen over it. A predictive-back
                    // swipe therefore parallaxes BOTH the leaving detail and the entering tab
                    // content (the canonical system motion) — no hand-rolled overlay stacking,
                    // nav-bar hide animation, or transparent-root tricks. Entry decorators give
                    // each entry its own saveable state + ViewModelStore (cleared on pop),
                    // replacing the old per-entryId holder and fixing the per-chatId VM leak.
                    NavDisplay(
                        backStack = backStack,
                        onBack = { popNav() },
                        entryDecorators = listOf(
                            rememberSaveableStateHolderNavEntryDecorator(),
                            rememberViewModelStoreNavEntryDecorator(),
                        ),
                        // Two panes on wide windows; see [rememberPaneStrategies].
                        sceneStrategies = paneStrategies,
                        // Horizontal shared axis, BARE specs: see [detailPush] before touching it.
                        transitionSpec = { detailPush() },
                        popTransitionSpec = { detailPop() },
                        predictivePopTransitionSpec = { detailPop() },
                        entryProvider = entryProvider {
                            entry<HomeKey> {
                                // Bottom nav-bar hides in sync with the feed's collapsing header:
                                // TimelineScreen writes the header scrollBehavior's collapsedFraction
                                // (0 shown .. 1 hidden) into this state, and the FloatingNavBar slides
                                // off-screen by it. Reusing the header's existing Material signal keeps
                                // both in lockstep with no extra scroll plumbing; it resets to 0 (shown)
                                // when the feed leaves composition (tab switch) via TimelineScreen's
                                // DisposableEffect.
                                val navBarCollapse = remember { mutableFloatStateOf(0f) }
                                val pinnedBottomChrome = remember { mutableFloatStateOf(0f) }
                                // The tab content is the backdrop the glass nav bar blurs.
                                val glassBackdrop = rememberHazeState()
                                CompositionLocalProvider(
                                    // The rail doesn't hide on scroll.
                                    LocalNavBarCollapse provides navBarCollapse.takeUnless { layout.hasRail },
                                    LocalOpenDetail provides openDetailKey.takeIf { twoPane },
                                    LocalPinnedBottomChrome provides pinnedBottomChrome,
                                    LocalGlassBackdrop provides glassBackdrop,
                                    LocalTabReselect provides tabReselect,
                                ) {
                                Scaffold(
                                    modifier = Modifier.fillMaxSize(),
                                    bottomBar = {
                                        // The audio mini-player stacks above the nav bar in the
                                        // same slot, so the tab content's bottom padding (and the
                                        // feed's floating split button, which sits on it) clears
                                        // both; on scroll the bar slides away and the strip stays.
                                        HomeBottomChrome(
                                            navBarCollapse = navBarCollapse,
                                            miniPlayerVisible = audioMiniWanted && homeVisible,
                                            miniPlayer = audioMini,
                                            pinned = pinnedBottomChrome,
                                            onOpenSource = openAudioSource,
                                            speechStrip = { stripHost, stripGutters ->
                                                if (homeVisible) {
                                                    SpeakingStrip(
                                                        speaker = graph.postSpeaker,
                                                        modifier = stripHost,
                                                        stripModifier = stripGutters,
                                                    )
                                                }
                                            },
                                        ) { navBarModifier ->
                                            if (layout.hasRail) {
                                                NavRailBottomSpace(navBarModifier)
                                            } else {
                                                FloatingNavBar(modifier = navBarModifier, selected = selectedTab, onSelect = onSelectTab)
                                            }
                                        }
                                    },
                                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                                ) { homePadding ->
                                    Box(Modifier.fillMaxSize().hazeSource(glassBackdrop)) {
                                    TabContentSwitcher(
                                        selectedTab = selectedTab,
                                        tabStateHolder = tabStateHolder,
                                        graph = graph,
                                        padding = homePadding,
                                        feedOrder = feedOrder,
                                        snapScroll = snapScroll,
                                        archiveInAllFeed = archiveInAllFeed,
                                        homeTapTrigger = homeTapTrigger,
                                        coveredByOverlay = !homeVisible,
                                        scope = scope,
                                        onHomeTapTriggerBump = { homeTapTrigger = System.nanoTime() },
                                        onSafelyOpenChannel = safelyOpenChannelFromList,
                                        onPushChannel = pushChannelFromList,
                                        onPushComments = openCommentsFromList,
                                        onShowFullPost = openCommentsHeroFromList,
                                        onOpenDetail = openFromList,
                                        onPostReportClick = onPostReportClick,
                                        canReportPost = canReportPost,
                                        tdlibMarkAsRead = tdlibMarkAsRead,
                                        onSearchClick = { searchOverlay.open() },
                                        savedTapTrigger = savedTapTrigger,
                                        channelsHiddenFilterRequest = channelsHiddenFilterRequest,
                                        onShowHiddenChannels = {
                                            selectedTab = NavTab.Channels
                                            channelsHiddenFilterRequest = System.nanoTime()
                                        },
                                        onOpenChannels = { selectedTab = NavTab.Channels },
                                    )
                                    }
                                }
                                }
                            }
                            entry<ChannelKey> { key ->
                                RenderNavKey(
                                    key, graph, detailContentPadding, feedOrder, scope, popNav,
                                    pushComments, pushCommentsHero, safelyOpenChannel,
                                    openReport, onPostReportClick, canReportPost, onLinkNotFound,
                                )
                            }
                            entry<CommentsKey> { key ->
                                RenderNavKey(
                                    key, graph, detailContentPadding, feedOrder, scope, popNav,
                                    pushComments, pushCommentsHero, safelyOpenChannel,
                                    openReport, onPostReportClick, canReportPost, onLinkNotFound,
                                )
                            }
                            entry<ChannelMediaKey> { key ->
                                RenderNavKey(
                                    key, graph, detailContentPadding, feedOrder, scope, popNav,
                                    pushComments, pushCommentsHero, safelyOpenChannel,
                                    openReport, onPostReportClick, canReportPost, onLinkNotFound,
                                )
                            }
                            entry<ArchiveKey> { key ->
                                RenderNavKey(
                                    key, graph, detailContentPadding, feedOrder, scope, popNav,
                                    pushComments, pushCommentsHero, safelyOpenChannel,
                                    openReport, onPostReportClick, canReportPost, onLinkNotFound,
                                )
                            }
                            entry<ArchiveSettingsKey> { key ->
                                RenderNavKey(
                                    key, graph, detailContentPadding, feedOrder, scope, popNav,
                                    pushComments, pushCommentsHero, safelyOpenChannel,
                                    openReport, onPostReportClick, canReportPost, onLinkNotFound,
                                )
                            }
                            entry<TranscriptionSettingsKey> {
                                dev.lyo.hortay.ui.transcribe.TranscriptionSettingsScreen(
                                    transcription = graph.voiceTranscription,
                                    contentPadding = detailContentPadding,
                                    onBack = popNav,
                                )
                            }
                            // Defensive: [WebChannelKey] is guest-mode only and never pushed by this
                            // scaffold. But the back stack is shared across both scaffolds (see
                            // [AppGraph.backStack]); a guest→auth sign-in performed while a guest drill
                            // was on the stack can leave a foreign key on top for the first frame after
                            // MainActivity re-routes here. NavDisplay requires an entry for every key on
                            // the stack — without this it would crash on that frame. The entry renders
                            // nothing and pops itself, self-healing the stack back to a valid auth state
                            // (the Nav3 equivalent of the old guest renderer's defensive `is`-skip).
                            entry<WebChannelKey> { LaunchedEffect(Unit) { popNav() } }
                            entry<WebChannelMediaKey> { LaunchedEffect(Unit) { popNav() } }
                            entry<StoriesKey> {
                                val digest by graph.storiesRepository.digest.collectAsStateWithLifecycle()
                                val updating by graph.storiesRepository.updating.collectAsStateWithLifecycle()
                                val prefs by graph.settingsStore.storiesPrefs.collectAsStateWithLifecycle()
                                val smartWork by graph.embedderHolder.workStatus.state.collectAsStateWithLifecycle()
                                dev.lyo.hortay.ui.stories.StoriesListScreen(
                                    digest = digest,
                                    updating = updating,
                                    onBack = popNav,
                                    onOpenStory = { id -> graph.backStack.add(StoryKey(id)) },
                                    onMarkRead = { story ->
                                        graph.session.scope.launch { graph.storiesRepository.markRead(story) }
                                    },
                                    // A lone popular post: open it with its comments, as a feed tap does.
                                    onOpenPost = pushComments,
                                    contentPadding = detailContentPadding,
                                    minSources = digest?.minSources ?: prefs.minSources,
                                    modelProgress = (smartWork as? dev.lyo.hortay.data.embed.SmartWorkState.Working)
                                        ?.takeIf { it.total > 0 }
                                        ?.let { it.done.toFloat() / it.total },
                                )
                            }
                            entry<StoryKey> { key ->
                                val digest by graph.storiesRepository.digest.collectAsStateWithLifecycle()
                                dev.lyo.hortay.ui.stories.StoryScreen(
                                    storyId = key.storyId,
                                    digest = digest,
                                    onBack = popNav,
                                    onOpenPost = { chatId, messageId -> safelyOpenChannel(chatId, messageId) },
                                    onMarkRead = { story ->
                                        graph.session.scope.launch { graph.storiesRepository.markRead(story) }
                                    },
                                    contentPadding = detailContentPadding,
                                )
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )

                    // Detail screens: the mini-player floats above the system bar inset;
                    // [detailContentPadding] already reserves its height.
                    // The read-aloud strip stacks above it on detail screens.
                    Column(modifier = Modifier.align(Alignment.BottomCenter)) {
                        if (!homeVisible) {
                            SpeakingStrip(
                                speaker = graph.postSpeaker,
                                stripModifier = Modifier
                                    .navigationBarsPadding()
                                    .padding(horizontal = HortaySpacing.lg)
                                    .padding(bottom = HortaySpacing.sm),
                            )
                        }
                        AudioMiniPlayer(
                            visible = audioMiniWanted && !homeVisible,
                            state = audioMini,
                            onOpenSource = openAudioSource,
                            stripModifier = Modifier
                                .navigationBarsPadding()
                                .padding(horizontal = HortaySpacing.lg)
                                .padding(bottom = HortaySpacing.sm),
                        )
                    }

                    // A round video playing with its bubble off screen floats here, over every
                    // scene; on Home it rests above the floating tab bar.
                    FloatingVideoNote(
                        bottomReserved = navBarClearance,
                        onOpenSource = openAudioSource,
                    )

                    ConnectionBanner(
                        status = connection,
                        floodWaitUntilMs = floodWaitUntilMs,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .statusBarsPadding(),
                    )
                }
                }
            }

            if (searchOverlay.isOpen) {
                ChannelsSearchScreen(
                    state = searchOverlay,
                    repo = graph.postsRepository,
                    channels = graph.channelDirectory,
                    bookmarks = graph.bookmarkStore,
                    newsfeed = graph.newsfeedRepository,
                    publicSearch = graph.publicPostSearch,
                    // Closes search, opens the channel at the post; Back reopens search.
                    onOpenPost = pushChannelOverSearch,
                    onDismiss = { searchOverlay.close() },
                    // The search bar is a full-screen dialog: a pushed channel would sit under it.
                    onOpenAudioSource = { ref ->
                        searchOverlay.close()
                        openAudioSource(ref)
                    },
                )
            }

            MainScaffoldDialogs(
                graph = graph,
                scope = scope,
                pendingUserId = pendingUserId,
                onUserSheetDismiss = { pendingUserId = null },
                onPushChannel = pushChannel,
            )
        }
    }
}
