@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    kotlinx.coroutines.ExperimentalCoroutinesApi::class,
)

package dev.lyo.hortay.ui.timeline

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import dev.lyo.hortay.R
import dev.lyo.hortay.data.SettingsStore
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.main.BrandRow
import dev.lyo.hortay.data.UserMessageBus
import dev.lyo.hortay.ui.main.LocalUserMessageBus
import dev.lyo.hortay.ui.main.rememberFloatingTopBarBehavior
import dev.lyo.hortay.ui.theme.islandContainerColor
import dev.lyo.hortay.ui.theme.islandSurface
import dev.lyo.hortay.ui.theme.scrollEdgeFade
import kotlin.math.roundToInt
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.PaddingValues
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.viewmodel.initializer
import dev.lyo.hortay.data.BookmarkStore
import dev.lyo.hortay.data.isUnplayableVideo
import dev.lyo.hortay.data.ChannelActionsRepository
import dev.lyo.hortay.data.ChannelDirectory
import dev.lyo.hortay.data.ChatFoldersRepository
import dev.lyo.hortay.data.CommentsRepository
import dev.lyo.hortay.data.DownloadPriority
import dev.lyo.hortay.data.TranslationsStore
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.posts.PostsRepository
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.bookmarkKey
import dev.lyo.hortay.data.suspendRunCatching
import dev.lyo.hortay.data.FeedViewScope
import dev.lyo.hortay.data.archive.ArchiveRepository
import dev.lyo.hortay.data.archive.ChatRef
import dev.lyo.hortay.ui.archive.PostRevisionSheet
import dev.lyo.hortay.ui.actions.PostActions
import dev.lyo.hortay.ui.media.LocalMediaCache
import dev.lyo.hortay.ui.media.LocalMediaViewer
import dev.lyo.hortay.ui.media.LocalScrollGate
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import androidx.compose.foundation.gestures.ScrollableDefaults
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.repeatOnLifecycle

/**
 * Mode-agnostic home-feed screen. Drives both the authenticated TDLib mode and
 * the anonymous (guest) web mode through a single Composable.
 *
 *   - [feed] — required, mode-defining data source (TDLib's [PostsRepository]
 *     or web's [dev.lyo.hortay.data.web.WebFeedSource]). Both implement
 *     [FeedSource] so the inner [TimelineViewModel] is mode-blind.
 *   - All other parameters except [bookmarks] are nullable: when null, the
 *     corresponding affordance is hidden. Guest mode passes [tdlibRepo] /
 *     [commentsRepo] / [folders] / [translations] / [channelActions] = null
 *     and gets a clean feed view. TDLib mode passes them all.
 *
 * What's gated by nullability:
 *   - Folders bar — needs [folders]
 *   - Comments tap — needs [commentsRepo]
 *   - Translation chip — needs [translations]
 *   - Channel actions (mute/unmute) — needs [channelActions]
 *   - Archived chats, view receipts — need [tdlibRepo]
 *
 * What's always present (works in both modes):
 *   - Pull-to-refresh, scroll gate, prefetch, bookmark, "new posts" pill,
 *     HortayTopBar (Medium) with BrandRow / saved title, empty state.
 *
 * A single channel is a separate composable, [ChannelScreen] (backed by
 * [ChannelViewModel]), so each channel visit has its own lazy-list state and
 * search state.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimelineScreen(
    feed: dev.lyo.hortay.data.FeedSource,
    bookmarks: BookmarkStore,
    contentPadding: PaddingValues,
    showOnlyBookmarked: Boolean,
    /**
     * Bookmark keys of rows the source carries only for the Saved route (guest mode:
     * [dev.lyo.hortay.data.web.WebFeedSource.savedOnlyKeys]). Dropped from the feed and
     * from the arrivals pill whenever [showOnlyBookmarked] is false.
     */
    feedExcludedKeys: kotlinx.collections.immutable.ImmutableSet<String> =
        kotlinx.collections.immutable.persistentSetOf(),
    /**
     * Called when the user taps a post's channel header, a forward-source chip,
     * or an inline reply / quote card. The second parameter is the optional
     * messageId to land on inside the destination channel — used by the quote-tap
     * path so the new [ChannelScreen] highlights the replied-to message instead
     * of opening cold. Header / forward-source taps pass null.
     */
    onChannelOpen: (chatId: Long, scrollToMessageId: Long?) -> Unit = { _, _ -> },
    tdlibRepo: PostsRepository? = null,
    /** Share / open-in-Telegram links; null in guest mode (hand-rolled URLs). */
    channels: ChannelDirectory? = null,
    commentsRepo: CommentsRepository? = null,
    folders: ChatFoldersRepository? = null,
    translations: TranslationsStore? = null,
    channelActions: ChannelActionsRepository? = null,
    onOpenComments: (TimelinePost) -> Unit = {},
    onShowFullPost: ((dev.lyo.hortay.data.TimelinePost, Int) -> Unit)? = null,
    homeTapTrigger: Long = 0L,
    onBrandTap: () -> Unit = {},
    /**
     * One-shot "scroll to this message in the active feed" request. TDLib-mode
     * deep-link dispatcher only; guest mode passes null.
     *
     * Note: deep-link scroll to a specific channel's message is now owned by
     * [ChannelScreen] (which gets [scrollToMessage] directly from [MainScaffold]).
     * This parameter remains for the all-feed case where a deep link needs the
     * feed to scroll to a post that happens to be in the merged view already.
     */
    scrollToMessage: Pair<Long, Long>? = null,
    onScrollHandled: () -> Unit = {},
    /**
     * Fired exactly once when a deep-link scroll request resolves dead — TDLib's
     * `GetChatHistory` returned an empty window around the anchor (chat became
     * inaccessible / message deleted / FLOOD_WAIT exhausted the retry budget /
     * permission revoked between link share and tap). Scaffold wires it to a
     * snackbar ("Пост недоступний") so the user gets the same feedback
     * Telegram-Android offers via its "Message is no longer available" toast,
     * instead of staring at a frozen preview skeleton.
     */
    onScrollMissed: () -> Unit = {},
    /**
     * When non-null, a search action is shown in the default top bar (no filter,
     * not bookmarked-only) and tapping it invokes this callback. Guest mode wires
     * it to a cross-channel local search overlay; TDLib mode leaves this null and
     * keeps the global feed bar minimal.
     */
    onSearchClick: (() -> Unit)? = null,
    /**
     * Saved tab only ([showOnlyBookmarked]): opens the post archive browser — edited and
     * deleted posts — from a quiet icon button in the Saved header, its second entry next to
     * Settings → Post archive. The caller passes it only while the archive is on and reachable
     * (TDLib mode); null hides the button.
     */
    onOpenArchive: (() -> Unit)? = null,
    /**
     * Empty feed with every channel hidden: opens the Channels tab on its Hidden filter.
     * Null keeps the in-place "un-hide all" fallback (see [FeedEmptyState]).
     */
    onShowHiddenChannels: (() -> Unit)? = null,
    /**
     * "Головне" (the merged feed, signed-in or guest): the stories digest whose stories fold
     * into one feed row each ([clusterFeed] step 3), behind the header's "Головне · N" button
     * and the "While you were away" card. Null (Saved) shows none of them.
     */
    stories: dev.lyo.hortay.data.stories.StoriesRepository? = null,
    /** Opens one story's screen; used with [stories]. */
    onOpenStory: (String) -> Unit = {},
    /** Opens the list of every story (`StoriesKey`); null hides the header button. */
    onOpenStories: (() -> Unit)? = null,
    /**
     * Marks every post of a story read (a story row's swipe or accessibility action) — the
     * same path as the story screen's button; the host runs `StoriesRepository.markRead` in
     * the session scope. Null hides the swipe.
     */
    onMarkStoryRead: ((dev.lyo.hortay.data.stories.Story) -> Unit)? = null,
    /**
     * Optional trailing badge rendered in the default top bar (the brand-row
     * variant). Currently used by guest mode to surface a persistent "Guest
     * mode" chip so the user doesn't forget they're unauthenticated. TDLib
     * mode passes null (default) and the slot collapses.
     */
    topBarBadge: (@Composable () -> Unit)? = null,
    /**
     * Report callback forwarded into [PostInteractions.onReportClick]. Scaffold wires this
     * to open [dev.lyo.hortay.ui.report.ReportFlowSheet] (auth) or
     * [dev.lyo.hortay.ui.report.GuestReportDelegator] (guest). Default no-op keeps callers
     * that don't wire reporting from crashing.
     */
    onReportClick: (TimelinePost) -> Unit = {},
    /**
     * Predicate forwarded into [PostInteractions.canReport]. Auth mode returns
     * [TimelinePost.canReportChat]; guest mode returns true for all posts. Default false
     * hides the Report affordance in the sheet when the callback is not wired.
     */
    canReport: (TimelinePost) -> Boolean = { false },
    /**
     * Mode-agnostic read-state ack. Fires once per posts batch the viewport
     * dwell collector promotes from "in view" to "read". TDLib mode bridges to
     * [dev.lyo.hortay.data.posts.PostsRepository.viewMessages] (advances
     * `lastReadInboxMessageId` server-side and bumps view counters); guest
     * mode bridges to [dev.lyo.hortay.data.web.WebRepository.markChannelRead]
     * (advances the local `channel_read_cursor` row). Null disables the ack —
     * the auth screen and other surfaces that mount TimelineScreen without a
     * connected backend pass null so the dwell collector stays inert.
     */
    markAsRead: (suspend (List<TimelinePost>) -> Unit)? = null,
    /**
     * Hidden-channels store behind the post menu's "Hide channel from feed". Passed by
     * the Feed route only — the Saved route leaves it null, so the entry is not offered
     * there.
     */
    ignoredChannels: dev.lyo.hortay.data.IgnoredChannelsStore? = null,
    /**
     * User-chosen feed ordering (defaults to
     * [dev.lyo.hortay.data.FeedOrder.OldestUnreadFirst] — the Telegram-channel
     * chat-app idiom: oldest read posts on top, unread queue below, newest at
     * the bottom). Scaffolds collect from
     * [SettingsStore.feedOrder] and pass in; the sort runs in a
     * keyed `remember` over [visiblePosts] + [LocalReadCursors] so switching the
     * setting at runtime reshuffles the feed without any extra wiring. Per UX
     * guard: a runtime switch also auto-scrolls the LazyColumn back to the home
     * target so the new order has a clear starting point.
     */
    feedOrder: dev.lyo.hortay.data.FeedOrder = dev.lyo.hortay.data.FeedOrder.OldestUnreadFirst,
    /**
     * Snap-fling toggle from [SettingsStore.snapScroll].
     * When true, the LazyColumn fling settles on the nearest item boundary
     * — each post "clicks into place" at the viewport start. Drag scrolling
     * stays free; only the inertia animation snaps. Applies regardless of
     * [feedOrder] (presentation mode independent of ordering).
     */
    snapScroll: Boolean = false,
    /**
     * [SettingsStore.archiveInAllFeed]: when true the "All" scope
     * also shows archived channels. The Archive tab and folder tabs are unaffected.
     */
    archiveInAllFeed: Boolean = false,
    /** [SettingsStore.feedStartTab]: the tab a fresh launch opens on. Read once, at first mount. */
    startTab: dev.lyo.hortay.data.FeedStartTab = dev.lyo.hortay.data.FeedStartTab.All,
    /**
     * Which declutter features run ([clusterFeed] folding of forwards and series, "Also
     * covered by"), one Settings → Feed switch each. The merged feed only (signed-in and
     * guest) — the Saved view keeps every post; null = all off.
     */
    feedGrouping: dev.lyo.hortay.data.FeedGrouping? = null,
    /**
     * True while a channel/comments nav overlay covers this feed. The feed stays
     * mounted so Back is instant and scroll state is retained, but viewport-driven
     * background effects must pause: under an overlay the user is not actually
     * looking at these rows, so auto-accepting new posts or dwell-acking read
     * state would mutate the feed behind their back.
     */
    coveredByOverlay: Boolean = false,
    /**
     * Process-wide cold-start gate, TDLib mode only. While in
     * [StartupCoordinator.Phase.Booting] the comments-thread prefetch
     * collector silently skips its work to keep the TDLib RPC pipe clear for
     * TDLib's own initial sync. Guest mode passes null and the collector runs
     * unguarded — it doesn't make TDLib RPC anyway. See [StartupCoordinator] KDoc.
     */
    startupPhase: kotlinx.coroutines.flow.StateFlow<dev.lyo.hortay.data.StartupCoordinator.Phase>? = null,
    /**
     * Extra space to reserve below the floating "↓ N" unread chip so it stacks
     * above another bottom-anchored affordance that lives in the host Scaffold
     * (e.g. guest mode's "Add channel" FAB). Scaffold's [contentPadding] does
     * not include the FAB inset by design — content scrolls under it — so the
     * pill, anchored to the same BottomEnd corner, would otherwise sit right
     * under the FAB and become un-tappable. Default 0.dp matches TDLib mode
     * where no FAB is present; the guest-mode Feed tab passes a value sized to
     * the FAB height + a 16.dp gap.
     */
    unreadPillExtraBottomPadding: androidx.compose.ui.unit.Dp = 0.dp,
    /**
     * Optional archive repository for showing [PostRevisionSheet] when the user
     * taps [dev.lyo.hortay.ui.archive.components.EditedChip] on an edited post.
     * Null in guest mode and any surface that doesn't wire archive support — the
     * chip is still rendered, but tapping it is a no-op.
     */
    archiveRepository: ArchiveRepository? = null,
    /**
     * Companion to [archiveRepository] for rendering archived media sharp in the
     * revision sheet (archive copy, else the same TDLib photo). When null, the
     * sheet falls back to the blurred minithumb.
     */
    archiveMediaResolver: dev.lyo.hortay.data.archive.ArchivedMediaResolver? = null,
    /**
     * True when this feed is rendered inside guest (anonymous) mode. Only affects
     * the no-subscriptions empty state: the "Open Telegram to subscribe" CTA is
     * suppressed (a Telegram account subscription never reaches the t.me/s/ guest
     * feed, so the button was false) and the helper copy points at adding a public
     * channel instead. TDLib mode leaves the default and keeps the Telegram CTA.
     */
    guestMode: Boolean = false,
    /**
     * Opens the in-app add-channel sheet. When set, the no-subscriptions empty state
     * leads with it and keeps "Open Telegram" as a secondary action. Signed-in feed only.
     */
    onAddChannel: (() -> Unit)? = null,
    /**
     * "Read without joining" (signed-in feed only): a followed channel's hide sheet also
     * offers "Stop reading this channel". Null in guest mode and the Saved tab.
     */
    followedUi: dev.lyo.hortay.ui.channels.FollowedChannelsUi? = null,
    /**
     * Source of this feed's [dev.lyo.hortay.data.FeedView] (per tab, keyed by [scopeKey]),
     * the pinch switch and the one-time swipe hint. Null (Saved, previews) keeps the full
     * cards with no pinch — Saved reads every post whole.
     */
    settings: SettingsStore? = null,
) {
    // Holders read by long-lived LaunchedEffects (home-tap, scope-switch) so
    // their captures stay live across recomposition without restarting the
    // effect bodies. `.intValue = …` / `.value = …` assignments happen inside
    // a single [LaunchedEffect] below the [latchedUiState] / [feedItems]
    // computation, NOT during composition — keeps the writes outside the
    // composition critical path. Default `0` / empty are the right
    // pre-landing fallbacks.
    val homeScrollIndexState = androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableIntStateOf(0)
    }
    val feedItemsForEffectsState = androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf<List<FeedItem>>(emptyList())
    }

    // viewModel() keys the cached instance by VM class only; the `factory`
    // parameter is consulted *just* on first creation. With both MainScaffold
    // (feed = postsRepository) and WebModeScaffold (feed = webFeedSource)
    // mounting TimelineScreen in the same Activity-scoped ViewModelStore, the
    // mode the user enters first wins — every subsequent switch reuses that
    // cached VM and silently observes the wrong feed (web posts ingested but
    // VM watches PostsRepository.posts, or vice versa). User-visible: "added a
    // channel in web mode, no posts appear" and "after sign-in I still see
    // anon posts". Distinct-key per feed class lets both VMs coexist; the
    // routing (MainActivity) already shows only one tree at a time, so they
    // never collide visually.
    val context = LocalContext.current
    // Smart grouping's embedder (null until the reader downloads a model in Settings).
    val embedders = (context.applicationContext as? dev.lyo.hortay.HortayApp)?.graph?.embedderHolder
    val vm: TimelineViewModel = viewModel(
        key = feed.javaClass.name,
        factory = remember(feed, bookmarks, embedders) {
            viewModelFactory {
                initializer {
                    TimelineViewModel(
                        feed,
                        bookmarks,
                        smartEmbedder = { embedders?.current() },
                        smartModel = { embedders?.installedModel() },
                        smartWorkStatus = embedders?.workStatus,
                        smartCache = embedders?.cache ?: dev.lyo.hortay.data.embed.EmbeddingCache(),
                    )
                }
            }
        },
    )
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    // Posts deleted live while on screen dissolve (see [DissolveController]).
    val dissolve = dev.lyo.hortay.ui.media.rememberDissolveController(feed.liveDeletions)

    // Null = the feed's posts aren't loaded yet ([TimelineViewModel.posts]); the empty
    // list then stands in for every list computation, and [contentPending] holds Loading.
    val loadedPosts by vm.posts.collectAsStateWithLifecycle()
    val posts: PersistentList<TimelinePost> = loadedPosts ?: persistentListOf()
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    val bookmarkedKeys by vm.bookmarkedKeys.collectAsStateWithLifecycle()
    val pendingNew by vm.pendingNew.collectAsStateWithLifecycle()
    val foldersList: List<org.drinkless.tdlib.TdApi.ChatFolderInfo> = folders?.folders
        ?.collectAsStateWithLifecycle()?.value
        ?: emptyList()
    // Resolved per-folder rules (kept hot by ChatFoldersRepository). Used to hide tabs
    // that the user can't act on:
    //   • folders whose membership rule matches none of the subscribed channels — the
    //     tab would just open onto an empty feed;
    //   • folders whose rule is indistinguishable from the default "All" scope — the
    //     tab would duplicate the already-present "Усі" chip.
    // Filtering is gated on rules being resolved: while [fullFolders] is empty (cold
    // start, between UpdateChatFolders and the parallel GetChatFolder fan-out landing),
    // we render the raw list as before so the bar doesn't flicker / lose tabs.
    val fullFoldersMap: Map<Int, org.drinkless.tdlib.TdApi.ChatFolder> = folders?.fullFolders
        ?.collectAsStateWithLifecycle()?.value
        ?: emptyMap()
    // Per-folder resolved chat-id sets (TDLib applies the rule, we just consume the answer).
    // Used by the tab-visibility check below to hide folders that contain none of the
    // currently-subscribed channels — same UX as before, just sourced from TDLib instead of
    // an in-process rule reimplementation.
    val folderChatIdsMap: Map<Int, Set<Long>> = folders?.folderChatIds
        ?.collectAsStateWithLifecycle()?.value
        ?: emptyMap()
    val archivedChatIds: Set<Long> = tdlibRepo?.archivedChatIds
        ?.collectAsStateWithLifecycle()?.value
        ?: emptySet()
    val translationsMap = translations?.translations
        ?.collectAsStateWithLifecycle()?.value
        ?: emptyMap()

    // Pill is suppressed during a refresh: repo.refresh() replaces _posts, briefly making
    // the post-refresh delta look like "everything is new" until acceptPending() lands.
    // Without this guard the pill flashes a misleading huge count for ~1 frame.

    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    // Revision sheet: set to the post whose EditedChip was tapped; null when closed.
    var revisionsForPost by remember { mutableStateOf<TimelinePost?>(null) }
    // Single scroll-position holder. Scroll preservation across unmounts (detail
    // push/pop, tab swap, scope revisit) is owned by the KEY-based
    // [TimelineViewModel.feedScrollAnchor] — captured on dispose, resolved back to a
    // row index at the next mount. See the KDoc on the [listState] block below for
    // why this replaced the `rememberSaveable + LazyListState.Saver` design.
    //
    // Cold-start positioning is owned by the `LazyListState(initialIndex, 0)`
    // constructor arg: the seed is derived SYNCHRONOUSLY from [latchedUiState]
    // at the [remember] call site, so when the latcher flips to
    // [TimelineUiState.Ready(initialIndex = N)] the very next composition pass
    // re-keys the holder and instantiates a fresh [LazyListState] at
    // index N. No `LaunchedEffect → MutableIntState → re-key` chain → no
    // one-frame paint at index 0 before the seed updates. Mirrors the pattern
    // [ChannelScreen] uses (see ChannelScreen.kt around line 294).
    //
    // [feedOrder] is part of [routeKey] so flipping Newest ↔ OldestUnreadFirst
    // re-keys the holder directly: the latched [Ready.initialIndex]
    // would otherwise be preserved across the order flip (reducer's Ready→Ready
    // branch keeps the previous index), and a `LaunchedEffect(feedOrder)`
    // mutating a seed holder could no-op when old and new boundaries collide
    // (both `0`, for example), stranding the user on the old sort's anchor.
    //
    // We don't try to bridge scroll across process death — the VM (and with it
    // the anchor map) dies with the process, the seed re-evaluates from 0 and
    // jumps to its real value on the next Ready transition. See the "Cold
    // launch always lands on Home top-of-feed" guarantee.
    // ────────────────────────────────────────────────────────────────────────
    // Latcher chain — every input to [buildTimelineUiState] + [rememberLatchedTimelineUiState]
    // is computed here, BEFORE [listState], so the [readySeed] read into the
    // [remember] key is the LATCHED Ready.initialIndex (not a stale 0 seeded
    // by a LaunchedEffect that runs after composition). ChannelScreen uses the same
    // shape.
    //
    // Order matters:
    //   scope_filter + folder vars → scopePredicate → filteredPosts → visiblePosts →
    //   readCursors → cursorsHaveLanded → boundaryCursors → feedItems → candidateUiState →
    //   latchedUiState → routeKey (includes feedOrder) → listState seeded from latched.
    // ────────────────────────────────────────────────────────────────────────

    // Selected folder/archive scope. Starts on [startTab] ("All" by default). Stored as a
    // saveable so the user's tab survives process death; folder tabs get rebuilt against the freshest folders
    // list each composition, so a folder removed in another client falls back gracefully.
    var selectedFolderId by rememberSaveable {
        mutableStateOf((startTab as? dev.lyo.hortay.data.FeedStartTab.Folder)?.id)
    }
    var archiveSelected by rememberSaveable { mutableStateOf(startTab == dev.lyo.hortay.data.FeedStartTab.Archive) }
    // The tab this mount opened on; see [startTabPending].
    val mountedFolderId = remember { selectedFolderId }
    val mountedOnArchive = remember { archiveSelected }
    // "For you" — Telegram's recommended posts — as a tab of the signed-in merged feed, only
    // while the server allows it ([NewsfeedRepository.available]). A tab selection like
    // [archiveSelected], never a feed scope: [scope_filter] keeps the feed's own scope, and
    // the For you list ([ForYouColumn]) never touches the latcher, read cursors, the scope
    // predicate, the pills or the cold-start anchor. If availability goes away while the tab
    // is selected (Premium lapsed, server switched it off) the bar falls back to All.
    val newsfeed: dev.lyo.hortay.data.newsfeed.NewsfeedRepository? = remember(guestMode, tdlibRepo, showOnlyBookmarked) {
        if (guestMode || tdlibRepo == null || showOnlyBookmarked) null
        else (context.applicationContext as? dev.lyo.hortay.HortayApp)?.graph?.newsfeedRepository
    }
    val forYouAvailable = newsfeed?.available?.collectAsStateWithLifecycle()?.value == true
    var forYouSelectedSaved by rememberSaveable { mutableStateOf(false) }
    val forYouSelected = forYouSelectedSaved && forYouAvailable
    // Availability starts false until the account's options land; only a true → false edge
    // drops the selection, so a restored selection survives the cold-start options read.
    var forYouWasAvailable by remember { mutableStateOf(false) }
    LaunchedEffect(forYouAvailable) {
        if (forYouAvailable) forYouWasAvailable = true
        else if (forYouWasAvailable) forYouSelectedSaved = false
    }
    val forYouState = newsfeed?.forYou?.collectAsStateWithLifecycle()?.value
    // Saved, not plain [remember]: opening a post unmounts this screen, and a fresh state on
    // the way back dropped the reader at the top of For you. A raw (index, offset) restore
    // is safe here, unlike in the feed below: this list is a fixed snapshot between
    // refreshes, so nothing is ingested above the saved row while the screen is away.
    val forYouListState = rememberSaveable(newsfeed, saver = androidx.compose.foundation.lazy.LazyListState.Saver) {
        androidx.compose.foundation.lazy.LazyListState()
    }
    var forYouTopicsOpen by remember { mutableStateOf(false) }
    // The feed's viewport effects (read-ack dwell, focus-chat tracking, comments prefetch,
    // deep-link scroll) pause while For you replaces the feed column, as under an overlay.
    val feedCovered = coveredByOverlay || forYouSelected
    // "Головне": a story several channels wrote folds into one feed row, and the header's
    // "Головне · N" button opens the list of every story. Not on Saved. Off by default: with
    // both the in-feed rows and the away card off nothing collects the digest, and its
    // `WhileSubscribed` flow runs no pass at all.
    val storiesPrefs = settings?.storiesPrefs?.collectAsStateWithLifecycle()?.value
    val storiesWanted = storiesPrefs != null && (storiesPrefs.inFeed || storiesPrefs.awayCard)
    val storiesDigest = if (storiesWanted) stories?.digest?.collectAsStateWithLifecycle()?.value else null
    val storiesInFeed = stories != null && !showOnlyBookmarked && storiesPrefs?.inFeed == true
    val scope_filter: FilterScope = remember(selectedFolderId, archiveSelected, foldersList) {
        when {
            archiveSelected -> FilterScope.Archive
            selectedFolderId != null -> {
                val match = foldersList.firstOrNull { it.id == selectedFolderId }
                if (match == null) FilterScope.All
                else FilterScope.Folder(match.id, match.name?.text?.text.orEmpty())
            }
            else -> FilterScope.All
        }
    }
    // Stable string identity for the active scope. Used as part of [routeKey]
    // so every piece of scene-level state (latcher, pinnedScrollSeedKeys,
    // LazyListState.Saver bundle) re-keys on scope swap — that makes the
    // swap behave like a mini cold-start: composition produces a fresh
    // initialIndex for the new scope, LazyListState mounts at it on the
    // SAME frame, no LaunchedEffect-scrolled second-frame flash. We key
    // on the folder `id` only (not the title) so a TDLib `UpdateChatFolders`
    // emit with a translated name doesn't invalidate the scene by mistake.
    // The archive-in-All toggle changes what "all" contains, so it re-keys the scene
    // like a scope swap instead of splicing archived posts into a latched list.
    // "While you were away" — All scope only, drawn with the newest row (see
    // [TimelineFeedColumn]'s leadingContent), so no row index moves.
    val awayStories = remember(storiesDigest, storiesPrefs) {
        if (stories == null || storiesPrefs == null) kotlinx.collections.immutable.persistentListOf()
        else dev.lyo.hortay.ui.stories.awayCardStories(storiesDigest, storiesPrefs)
    }
    val awayCardShown = scope_filter == FilterScope.All && !showOnlyBookmarked && storiesDigest != null && awayStories.isNotEmpty()
    val awayCard: (@Composable () -> Unit)? = remember(awayCardShown, storiesDigest, awayStories, onOpenStories, onOpenStory) {
        if (awayCardShown && storiesDigest != null) {
            {
                dev.lyo.hortay.ui.stories.WhileAwayCard(
                    stories = awayStories,
                    onOpenStory = onOpenStory,
                    onOpenAll = {
                        val openAll = onOpenStories
                        if (openAll != null) openAll()
                        else awayStories.firstOrNull()?.let { onOpenStory(it.id) }
                    },
                )
            }
        } else {
            null
        }
    }
    val scopeKey = remember(scope_filter, archiveInAllFeed) {
        when (val s = scope_filter) {
            FilterScope.All -> if (archiveInAllFeed) FeedViewScope.ALL_WITH_ARCHIVE else FeedViewScope.ALL
            FilterScope.Archive -> FeedViewScope.ARCHIVE
            // Never the feed's scope (see [forYouSelected]); its column keys its own view.
            FilterScope.ForYou -> FeedViewScope.FOR_YOU
            is FilterScope.Folder -> FeedViewScope.folder(s.id)
        }
    }
    // Membership for the active folder, resolved by TDLib via GetChats(ChatListFolder).
    // We deliberately do NOT re-evaluate the include/exclude/excludeArchived/etc. rules in
    // process — TDLib already applies them and reimplementing them silently drifted any
    // time Telegram added a new exclude_* flag. `null` means the membership hasn't landed
    // yet (cold start, or non-Folder scope); the scope predicate treats that as "show
    // nothing folder-scoped" so the user doesn't see a flash of unfiltered posts under a
    // folder tab.
    //
    // Sticky for the visit: a folder that excludes read (or muted) chats loses a channel the
    // moment reading it here marks it read, and its posts vanished under the reader's finger —
    // the list shrank and jumped every dwell. Telegram keeps such a chat in the folder while
    // the folder is open; so do we: membership only grows while the tab is shown, and starts
    // over from TDLib's set when the reader comes back to it.
    //
    // Composition only reads the remembered union; it is written back in a SideEffect, so a
    // discarded composition never grows it.
    val folderSeenChatIds = remember(scope_filter, forYouSelected) { mutableStateOf<Set<Long>>(emptySet()) }
    val folderChatIdsForScope: Set<Long>? = (scope_filter as? FilterScope.Folder)
        ?.let { folderChatIdsMap[it.id] }
        ?.let { live -> stickyFolderMembership(folderSeenChatIds.value, live) }
    SideEffect {
        if (folderChatIdsForScope != null) folderSeenChatIds.value = folderChatIdsForScope
    }
    LaunchedEffect(scope_filter) {
        val folderScope = scope_filter as? FilterScope.Folder ?: return@LaunchedEffect
        // Suspend-prime the cache so a freshly-selected folder tab gets its membership
        // populated even if the eager warm-up in ChatFoldersRepository hasn't completed.
        suspendRunCatching { folders?.folderChatIds(folderScope.id) }
    }

    // Scope predicate shared by the visible feed and the "X нових постів" pill — so the
    // pill can't surface pending posts the user can't actually see (e.g. archived chats
    // while the user is in "Усі", or out-of-folder channels while a folder is active).
    //
    // Saved (showOnlyBookmarked) has no folder bar, so it is pinned to "All" — without
    // the bypass a bookmark from an archived channel could never be seen anywhere.
    val scopePredicate = remember(
        scope_filter, archivedChatIds, folderChatIdsForScope, archiveInAllFeed, showOnlyBookmarked, feedExcludedKeys,
    ) {
        { p: TimelinePost ->
            val isArchived = p.chatId in archivedChatIds
            if (!showOnlyBookmarked && feedExcludedKeys.isNotEmpty() && p.bookmarkKey() in feedExcludedKeys) {
                false
            } else when (scope_filter) {
                FilterScope.All, FilterScope.ForYou -> showOnlyBookmarked || archiveInAllFeed || !isArchived
                FilterScope.Archive -> isArchived
                is FilterScope.Folder -> folderChatIdsForScope?.contains(p.chatId) == true
            }
        }
    }

    // Bookmarks matter to the filter on the Saved tab only; elsewhere saving a post must not
    // re-filter (and re-cluster) the whole feed.
    val savedFilter = bookmarkedKeys.takeIf { showOnlyBookmarked }
    val filteredPosts = remember(posts, scopePredicate, savedFilter) {
        buildList {
            posts.forEach { p ->
                if (savedFilter != null && p.bookmarkKey() !in savedFilter) return@forEach
                if (p.content is PostContent.Service) return@forEach
                if (p.content is PostContent.ExpiredMedia) return@forEach
                if (!scopePredicate(p)) return@forEach
                add(p)
            }
        }
    }

    // Live cursor holder from LocalReadCursors — drives the unread strip fade
    // per visible card (PostCard reads `holder[post.chatId]`), the
    // "next unread" counter, and the cold-start scroll target. The
    // sort itself is independent of cursors (strict ascending by date for
    // OldestUnreadFirst), so cursor-arrival never re-orders the list.
    //
    // The [dev.lyo.hortay.ui.timeline.UnreadBoundaryRow] divider does NOT
    // read this live holder — see [boundaryCursorsState] below for why.
    val cursorHolder = LocalReadCursors.current

    // Recency floor for OldestUnreadFirst landing — see
    // [BOUNDARY_RECENCY_WINDOW_MS]. Captured once per mount so the cutoff is
    // stable across recompositions; on re-entry (tab swap / cold start) it
    // re-samples, which is correct because the floor IS "recent relative to
    // when the user opened the feed". One source of truth: every boundary
    // pick — cold-start latcher, home-tap, scope switch, pill fallback — goes
    // through the same value via [homeScrollTarget] / [buildTimelineUiState].
    val recencyCutoffMs = remember { System.currentTimeMillis() - BOUNDARY_RECENCY_WINDOW_MS }

    // Repository order (newest first) is final for both FeedOrder values — FeedOrder
    // only flips `reverseLayout`; see [dev.lyo.hortay.data.FeedOrder].
    // Series the user opened with "N more posts in this series" stay expanded for the
    // session; the set only ever grows, so an opened burst never folds back under them.
    // Held by the VM so it survives this screen leaving composition (tab switch, detail
    // push) — see [TimelineViewModel.expandedSeries].
    val expandedSeries by vm.expandedSeries.collectAsStateWithLifecycle()
    val grouping = feedGrouping.takeUnless { showOnlyBookmarked }
    val foldForwards = grouping?.forwards == true
    val foldSeries = grouping?.series == true
    // Step 3: the digest's multi-source stories, read once per digest pass (the flow emits only
    // on a recompute), so a view / reaction tick re-clusters with the same sources.
    val storySources = remember(storiesDigest, storiesInFeed) {
        if (storiesInFeed) feedStorySources(storiesDigest) else kotlinx.collections.immutable.persistentListOf<FeedStorySource>()
    }
    val clustered = remember(filteredPosts, foldForwards, foldSeries, expandedSeries, storySources) {
        if (foldForwards || foldSeries || storySources.isNotEmpty()) {
            clusterFeed(
                posts = filteredPosts,
                expandedSeries = expandedSeries,
                badgeFor = ::feedChannelBadge,
                foldForwards = foldForwards,
                foldSeries = foldSeries,
                stories = storySources,
            )
        } else {
            ClusteredFeed(filteredPosts, kotlinx.collections.immutable.persistentMapOf())
        }
    }
    // "Also covered by" has its own Settings → Feed switch, on the merged feed only. The
    // Saved route shares this VM but never writes the flag.
    val storyCoverageOn = grouping?.coverage == true
    if (!showOnlyBookmarked) {
        LaunchedEffect(vm, storyCoverageOn) { vm.setStoryCoverageEnabled(storyCoverageOn) }
    }
    val storyPeers = if (storyCoverageOn) {
        vm.storyPeers.collectAsStateWithLifecycle().value
    } else {
        kotlinx.collections.immutable.persistentMapOf()
    }
    // Keyed on the per-chat badges, NOT on filteredPosts: a view / reaction tick re-emits the
    // post list (and an equal-but-new clustered.annotations) yet leaves this scope equal, so
    // every remember key compares equal and FeedAnnotations stays the same instance. A new
    // instance through the static LocalFeedAnnotations would invalidate the whole feed on
    // every tick. See [storyScopeOf].
    val storyScope = remember(filteredPosts, storyPeers) {
        if (storyPeers.isEmpty()) {
            kotlinx.collections.immutable.persistentMapOf()
        } else {
            storyScopeOf(filteredPosts, ::feedChannelBadge)
        }
    }
    // Row key whose "Also covered by" sheet is open. The State object is remembered once, so
    // the setter below is a stable reference and adds nothing to the FeedAnnotations keys.
    val coverageSheetKey = remember { mutableStateOf<String?>(null) }
    // Story row actions read the digest and the clustering through State, so they stay stable
    // references and add nothing to the FeedAnnotations keys.
    val latestStoriesDigest = rememberUpdatedState(storiesDigest)
    val latestStoryCompanions = rememberUpdatedState(clustered.storyCompanions)
    val latestOnMarkStoryRead = rememberUpdatedState(onMarkStoryRead)
    val latestMarkAsRead = rememberUpdatedState(markAsRead)
    val feedAnnotations = remember(clustered.annotations, storyPeers, storyScope, vm, onOpenStory) {
        val byKey = withStoryCoverage(clustered.annotations, storyPeers, storyScope)
        FeedAnnotations(
            byKey = byKey,
            onExpandSeries = { key ->
                // Record every member of the run, not just the kept row: the kept row moves
                // when older history joins the burst, and the series must stay open anyway.
                vm.expandSeries(clustered.annotations[key]?.seriesMemberKeys?.takeIf { it.isNotEmpty() } ?: listOf(key))
            },
            onOpenCoverage = { key -> coverageSheetKey.value = key },
            onOpenStory = onOpenStory,
            onMarkStoryRead = { rowKey ->
                val storyId = byKey[rowKey]?.story?.id
                val story = storyId?.let { latestStoriesDigest.value?.story(it) }
                if (story != null) latestOnMarkStoryRead.value?.invoke(story)
                // The story's read marks cover its own posts; the forward copies its hidden
                // rows stood for sit in other chats.
                val copies = latestStoryCompanions.value[rowKey]
                val mark = latestMarkAsRead.value
                if (!copies.isNullOrEmpty() && mark != null) {
                    scope.launch { withContext(NonCancellable) { mark(copies) } }
                }
            },
        )
    }
    // Read through State by the long-lived effects and click handlers below (dwell,
    // arrivals tap, next-unread tap) so they always see the current clustering.
    val clusteredState = rememberUpdatedState(clustered)
    val visiblePosts = clustered.posts

    // Cold-start "cursors usable for the boundary picker" signal. Source of
    // truth is [TimelineViewModel.coldStartCursorsSettled] — an Activity-scoped
    // latched flag that flips `false → true` exactly once per session and stays
    // true across [dev.lyo.hortay.ui.main.TabContentSwitcher] AnimatedContent
    // unmount / remount. Holding the flag in the VM avoids the previous
    // screen-local `remember(feed, feedOrder) { mutableStateOf(false) }` that
    // reset on every Feed-tab remount and re-armed the grace timer, painting a
    // `SkeletonFeed` for ~800 ms on every Feed → Channels → Feed swap.
    //
    // Gated on `initialSyncDone + refresh idle + COLD_START_CURSOR_GRACE_MS` — NOT on
    // "first cursor put landed", which was a race: the flag would flip true
    // the moment ANY chat's `UpdateChatReadInbox` arrived, but the boundary
    // picker then ran against a partially-seeded cursor map. Chats whose
    // `UpdateNewChat` hadn't been processed yet had `cursor == null` and
    // looked "read" per [isUnreadIn] — so an early-flipping cursor could pin
    // the LazyColumn at the wrong [items] row, and the latcher would freeze
    // that wrong landing for the rest of the session.
    //
    // `refreshLocked` drains [TdApi.LoadChats] for `ChatListMain` before it
    // harvests `Chat.lastMessage`, and `UpdateNewChat` (which seeds the
    // cursor for every chat with `lastReadInboxMessageId > 0`) flushes before
    // the harvest's `awaitAll`. So by the time `refreshing` falls true →
    // false, the cursor map is as complete as TDLib will get it for this
    // cold-start window. The grace delay covers in-flight
    // `UpdateChatReadInbox` deltas the daemon sends just after `LoadChats`
    // resolves. Refs: tdlib/td#1369 (state via updates, not getChats
    // response), #1034 (`unreadCount` ↔ `lastReadInboxMessageId` invariant).
    val cursorsHaveLanded by vm.coldStartCursorsSettled.collectAsStateWithLifecycle()
    LaunchedEffect(feed, feedOrder, cursorsHaveLanded) {
        if (cursorsHaveLanded) return@LaunchedEffect
        if (feedOrder != dev.lyo.hortay.data.FeedOrder.OldestUnreadFirst) {
            vm.markColdStartCursorsSettled()
            return@LaunchedEffect
        }
        // Two ways to settle, whichever comes first:
        //  • the snapshot restore painted the previous session's posts. Their chats' read
        //    cursors are already seeded — the restore seeds every chat object it maps
        //    against (the registry can answer from GetChat before that chat's
        //    UpdateNewChat reached PostsRepository's handler) — so the landing can be
        //    picked at once. Waiting for the whole chat-list sync here held
        //    a restored, paintable feed behind the skeleton for seconds on a large account
        //    (444 channels: sync + grace ≈ 2.5 s after mount, more on a slow network).
        //    Posts arriving later keep their place by key; newer ones land below the
        //    reader, which is where OldestUnreadFirst wants unread.
        //  • the real session-start sync (no snapshot: first sign-in, cleared cache).
        //    `refreshing` alone is not that signal: the cold-start LoadChats drain runs
        //    from AppGraph and never touches the VM's PTR flag, so a `refreshing` wait
        //    returned immediately and the gate degraded into a bare
        //    COLD_START_CURSOR_GRACE_MS timer. Capped so a stalled / offline drain can't
        //    hold the skeleton forever.
        kotlinx.coroutines.coroutineScope {
            val viaSnapshot = async { vm.snapshotPainted.first { it } }
            val viaSync = async {
                kotlinx.coroutines.withTimeoutOrNull(COLD_START_SYNC_MAX_WAIT_MS) {
                    vm.initialSyncDone.first { it }
                }
                androidx.compose.runtime.snapshotFlow { refreshing }.first { !it }
                kotlinx.coroutines.delay(COLD_START_CURSOR_GRACE_MS)
            }
            kotlinx.coroutines.selects.select {
                viaSnapshot.onAwait {}
                viaSync.onAwait {}
            }
            viaSnapshot.cancel()
            viaSync.cancel()
        }
        androidx.compose.runtime.snapshotFlow { refreshing }.first { !it }
        vm.markColdStartCursorsSettled()
    }

    // Frozen cursor snapshot for the [UnreadBoundaryRow] divider. Latches on
    // discrete boundary events — never on the per-card dwell-acks that flow
    // through [readCursors] continuously. Triggers:
    //   1. Cold-start landing: snapshot the moment `cursorsHaveLanded`
    //      first flips true (= TDLib's UpdateChatReadInbox burst arrived,
    //      or the grace timeout fired).
    //   2. Pull-to-refresh completion: `refreshing` falls true → false. The
    //      user explicitly asked for a fresh view of the world, so it's
    //      legitimate to move the boundary.
    //   3. Feed identity change (logout / mode switch / scope-level VM
    //      rebuild): `remember(feed, feedOrder)` resets the snapshot.
    //
    // Why not the live map: the boundary divider is a ~28dp LazyColumn item
    // keyed by FeedItem. When it migrates from above item A to above
    // item B (because A just got dwell-acked), every item below A jumps up
    // by the divider's height and every item above shifts the other way —
    // a visible "skip" under the user's scroll. Telegram-Android, Slack,
    // and Discord all latch the New-messages rule on chat-open and refuse
    // to move it mid-session for the same reason: the divider is meant to
    // be an ANCHOR ("here is where you came in"), not a live read-edge
    // ("here is where you are now"). The per-card unread strip in
    // [PostCard.kt] keeps the live signal — and it can afford to, because
    // `Modifier.drawBehind` shifts zero pixels of layout.
    //
    // The per-card live strip + frozen divider + live `↓ N` pill answer
    // three different questions ("is this read?", "where did I come in?",
    // "how many left?") with three different cadences. That separation is
    // load-bearing — collapsing them costs either clarity (drop the
    // divider) or stability (let it migrate).
    // Seeded with the live snapshot when cursors are already settled (= the
    // VM-resident cold-start flag is true), so a tab-swap remount lands the
    // divider in the right place on the first frame instead of flashing the
    // empty-cursor fallback until the [LaunchedEffect] below catches up.
    val boundaryCursorsState = remember(feed, feedOrder) {
        androidx.compose.runtime.mutableStateOf(
            if (cursorsHaveLanded) cursorHolder.snapshot()
            else dev.lyo.hortay.data.EmptyReadCursors,
        )
    }
    // Epoch counter that rotates in lock-step with [boundaryCursorsState]. The
    // [FeedItem.Boundary] key embeds this epoch (`boundary_$epoch`) so the divider
    // row keeps a stable LazyColumn identity across per-card dwell-acks (which
    // don't rotate the snapshot and don't advance the epoch) but rotates on the
    // discrete session-anchor events that DO re-latch the snapshot — cold-start
    // landing, PTR completion, and feed/order identity change (the `remember`
    // key list below).
    val cursorEpochState = remember(feed, feedOrder) {
        androidx.compose.runtime.mutableLongStateOf(0L)
    }
    LaunchedEffect(feed, feedOrder, cursorsHaveLanded, refreshing) {
        if (feedOrder != dev.lyo.hortay.data.FeedOrder.OldestUnreadFirst) return@LaunchedEffect
        if (!cursorsHaveLanded) return@LaunchedEffect
        // Re-latch on (a) the first cold-start landing — `cursorsHaveLanded`
        // just flipped, capture the current map — and (b) refresh idle
        // transitions. The `!refreshing` gate covers both: it's true on
        // the cold-start landing turn (refresh has already completed by
        // then in nearly every path) AND it's true the instant a
        // pull-to-refresh round-trip ends.
        if (!refreshing) {
            // .snapshot() reads under Snapshot.withoutReadObservation, so
            // this LaunchedEffect does NOT subscribe to subsequent cursor
            // advances — the frozen reference only refreshes when the
            // effect re-keys (cold-start landing, refresh idle, feed swap).
            boundaryCursorsState.value = cursorHolder.snapshot()
            cursorEpochState.longValue = cursorEpochState.longValue + 1L
        }
    }
    val boundaryCursors = boundaryCursorsState.value
    val cursorEpoch = cursorEpochState.longValue

    // One TimelinePost → one [FeedItem] row. Single source of row identity through
    // [FeedItem.key], stable across every ingest path (`loadChannelHistory`,
    // `UpdateNewMessage`, `loadOlder`, album-coalesce). LazyColumn's keyed-scroll
    // preservation carries the user's anchor through any reorder. The previous
    // `groupReplies` reshape that promoted Single → Thread on the fly was deleted —
    // see [FeedItem] for the full rationale.
    val feedItems: List<FeedItem> = remember(
        visiblePosts, clustered.annotations, boundaryCursors, feedOrder, cursorEpoch, recencyCutoffMs,
    ) {
        val postItems = visiblePosts.map { FeedItem.Post(it) }
        if (feedOrder == dev.lyo.hortay.data.FeedOrder.OldestUnreadFirst) {
            withBoundary(
                items = postItems,
                cursors = boundaryCursors,
                epoch = cursorEpoch,
                recencyCutoffMs = recencyCutoffMs,
                annotations = clustered.annotations,
            )
        } else {
            postItems
        }
    }
    // Keep the forward-declared holder current so the home-tap LaunchedEffect
    // can read the latest list without capturing a stale reference. Wrapped
    // in [SideEffect] so the snapshot mutation happens after composition
    // completes — writing State during composition is an antipattern that
    // can confuse the snapshot system and trip "State was modified during
    // composition" diagnostics under aggressive recomposition timing.
    androidx.compose.runtime.SideEffect {
        feedItemsForEffectsState.value = feedItems
    }

    // Row-space scroll target for user-initiated jumps (home tap, scope switch,
    // ↑ N / ↓ N pills). MUST be computed against [feedItems] — the LazyColumn
    // renders FeedItem rows, and although the merged feed maps 1:1 to posts
    // today, keeping the computation row-space makes the call sites resilient
    // to future grouping (e.g. day-separators) and matches the latcher's own
    // row-space [Ready.initialIndex] (see [buildTimelineUiState] using
    // items.map { it.posts().first() }).
    // Per-key snapshot reads inside the derivedStateOf body: the closure
    // touches `cursorHolder[anchor.chatId]` for each [FeedItem] (this is
    // home-tap scroll target, computed against the whole feed — NOT just
    // visible rows — because "home" can jump from any scroll position to
    // the read→unread boundary). Compose subscribes to exactly the
    // per-chatId keys the closure reads (which is the union of chat ids
    // across the feed), and `derivedStateOf` dedupes its output —
    // downstream (homeScrollIndexState mirror) flips only when the
    // boundary index actually moves. So an `UpdateChatReadInbox` for a
    // chat not in the feed is a free no-op; for an in-feed chat the
    // scan re-runs but most cursor advances don't move the integer
    // boundary, so the mirror does not re-emit.
    // Single source of truth for "where should I scroll now" boundary picks:
    // cold-start latcher, NavBar home re-tap, scope/folder switch, and the
    // "next unread" button's fallback all read this value. Applies the
    // same [recencyCutoffMs] floor the latcher uses
    // so a folder switch can't auto-scroll the user onto a weeks-old dormant
    // unread that the cold-start picker would have rejected.
    val homeScrollTarget = remember(feedItems, clustered.annotations, feedOrder, cursorsHaveLanded, recencyCutoffMs) {
        derivedStateOf {
            when (feedOrder) {
                dev.lyo.hortay.data.FeedOrder.Newest -> 0
                dev.lyo.hortay.data.FeedOrder.OldestUnreadFirst -> {
                    if (feedItems.isEmpty()) 0
                    else if (!cursorsHaveLanded) 0
                    else {
                        // Row-space scan that skips [FeedItem.Boundary] divider rows
                        // (the divider never qualifies as a landing target). Mirrors
                        // the row scan in [buildTimelineUiState] —
                        // unread block on the low indices, read block on the high
                        // indices, boundary = oldest unread = last unread row that
                        // also satisfies the recency floor.
                        //
                        // Per-key live read (`cursorHolder[post.chatId]`), NOT
                        // `cursorHolder.snapshot()`: snapshot() reads under
                        // Snapshot.withoutReadObservation, so the derivedStateOf would
                        // register NO dependency on cursor advances and the target would
                        // go stale as the user reads — the "pill lands on the same /
                        // already-read post until you scroll" bug. The per-key read
                        // subscribes to exactly the chat cursors this scan touches, and
                        // derivedStateOf dedupes the integer output, so the target
                        // advances the instant a dwell/tap/jump ack moves a cursor.
                        // Row-level: a kept row stays a target while any post it folds
                        // ([clusterFeed]) is unread — except a story row's hidden reports
                        // once its own post is read, see [rowNeedsVisit].
                        val annotations = clustered.annotations
                        val boundary = feedItems.indexOfLast { row ->
                            val post = (row as? FeedItem.Post)?.post ?: return@indexOfLast false
                            rowNeedsVisit(post, annotations[row.key], recencyCutoffMs) { cursorHolder[it] }
                        }
                        // Fall back to newest (index 0) when no unread boundary
                        // qualifies.
                        if (boundary >= 0) boundary else 0
                    }
                }
            }
        }
    }
    // Mirror into the forward-declared holder so the cold-start pin /
    // home-tap / scope-switch effects further up the composable see the
    // current target. Collected, not read in composition: a read here recomposed this whole
    // screen each time the reader moved past a post.
    LaunchedEffect(homeScrollTarget) {
        snapshotFlow { homeScrollTarget.value }.collect { homeScrollIndexState.intValue = it }
    }

    // Single source of truth for what TimelineScreen renders — derived from the
    // already-filtered, already-ordered, already-grouped [feedItems], the live
    // [ReadCursors] map, and the [feedOrder] / [refreshing] flags. The latching
    // wrapper enforces the one-shot contract on [TimelineUiState.Ready.initialIndex]:
    // captured on the first Ready transition and held stable across recompositions
    // — live cursor advances and post arrivals can't yank the user's scroll. PTR
    // completion only re-latches [frozenCursors] (not [initialIndex]) so the unread
    // boundary divider can update while the user keeps their scroll. [routeKey]
    // includes [feedOrder] so an order flip invalidates the saver bundle directly
    // (the latched initialIndex would otherwise be preserved across the flip and a
    // seed-bump LaunchedEffect could no-op when old/new boundaries collide).
    val persistentFeedItems = remember(feedItems) { feedItems.toPersistentList() }
    // Empty-list gate for the first content (see [buildTimelineUiState] `contentPending`):
    // the session-start sync in TDLib mode, a just-added channel's first fetch in guest
    // mode. The sync half is capped by [EMPTY_FEED_SYNC_MAX_WAIT_MS] so an offline first
    // launch falls through to the empty state instead of a skeleton that never resolves.
    // Saved is exempt — an empty bookmark list is never "still loading".
    val syncDone by vm.initialSyncDone.collectAsStateWithLifecycle()
    val firstFetchPending by feed.contentFetchPending.collectAsStateWithLifecycle()
    var syncWaitExpired by remember(feed) { mutableStateOf(false) }
    LaunchedEffect(feed) {
        kotlinx.coroutines.delay(EMPTY_FEED_SYNC_MAX_WAIT_MS)
        syncWaitExpired = true
    }
    val contentPending = feedContentPending(
        postsLoaded = loadedPosts != null,
        showOnlyBookmarked = showOnlyBookmarked,
        syncDone = syncDone,
        syncWaitExpired = syncWaitExpired,
        firstFetchPending = firstFetchPending,
    )
    // The tab the feed opened on waits for its folder / archive, capped so an offline or stuck
    // lookup can't hold the skeleton: then a tab with nothing to show gives way to All.
    val tabPending = startTabPending(
        folderId = mountedFolderId?.takeIf { it == selectedFolderId },
        archive = mountedOnArchive && archiveSelected,
        knownFolderIds = remember(foldersList) { foldersList.map { it.id } },
        membershipKnown = mountedFolderId != null && mountedFolderId in folderChatIdsMap,
        syncDone = syncDone,
    )
    var tabWaitExpired by remember { mutableStateOf(false) }
    val tabStillPending by rememberUpdatedState(tabPending)
    val archiveKnownEmpty by rememberUpdatedState(archivedChatIds.isEmpty())
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(START_TAB_MAX_WAIT_MS)
        if (tabStillPending) {
            if (archiveSelected) archiveSelected = !archiveKnownEmpty else selectedFolderId = null
        }
        tabWaitExpired = true
    }
    val holdForTab = tabPending && !tabWaitExpired
    // Scene-level identity. Includes [scopeKey] so a scope swap (Archive ↔
    // All ↔ Folder) re-keys the latcher, the VM pinned-anchor map, AND the
    // LazyListState saver bundle in one shot. The LazyColumn then mounts
    // at the new scope's `Ready.initialIndex` on the SAME frame the
    // composition produced it — no LaunchedEffect-scrolled second-frame
    // flash, no `layoutInfo`-vs-`feedItems` race. Scroll within a scope is
    // still preserved (saver bundle keyed on the same triple stays
    // intact), and switching back to a previously-visited scope restores
    // the captured anchor via [TimelineViewModel.pinnedScrollSeedKey].
    val routeKey = Triple(if (showOnlyBookmarked) "saved" else "home", feedOrder, scopeKey)
    // Reuses [boundaryCursorsState] as the frozenCursors source: both
    // need a snapshot of the cursor map captured at first cold-start
    // landing + PTR completion, which is exactly what
    // [boundaryCursorsState]'s LaunchedEffect already latches. Avoids
    // allocating a fresh PersistentMap on every TimelineScreen
    // recomposition via [cursorHolder.snapshot()] — for OldestUnreadFirst
    // the latched value is what the latcher would have captured anyway;
    // for Newest mode the state stays at [EmptyReadCursors] which the
    // builder maps to initialIndex=0 (the correct Newest landing).
    //
    // Memoised on exactly its inputs: the builder is pure, and un-remembered it re-ran its
    // O(n) boundary scan on every recomposition of this screen. `remember` evaluates
    // synchronously in the composition whose inputs changed, so the latch below still sees
    // the first Ready in the same frame — the seeding contract of [listState] is untouched.
    val candidateUiState: TimelineUiState = remember(
        persistentFeedItems, cursorsHaveLanded, boundaryCursors, feedOrder, refreshing,
        recencyCutoffMs, clustered.annotations, contentPending, holdForTab,
    ) {
        if (holdForTab) TimelineUiState.Loading else buildTimelineUiState(
            items = persistentFeedItems,
            cursorsLanded = cursorsHaveLanded,
            frozenCursors = boundaryCursors,
            feedOrder = feedOrder,
            refreshing = refreshing,
            minUnreadDate = recencyCutoffMs,
            annotations = clustered.annotations,
            contentPending = contentPending,
        )
    }
    val latchedUiState = rememberLatchedTimelineUiState(
        candidate = candidateUiState,
        refreshing = refreshing,
        routeKey = routeKey,
    )

    // The feed's [LazyListState] is plain [remember] — NOT `rememberSaveable` +
    // `LazyListState.Saver` (the original design). The saver restores a raw
    // `(index, offset)` pair, and row indices silently rot while the screen is
    // unmounted under a detail push: a channel drill calls
    // [PostsRepository.loadChannelHistory], ~80 older posts of that channel
    // merge into `_posts`, and in OldestUnreadFirst's asc-by-date sort they
    // land ABOVE the saved row — on pop the restored index named a completely
    // different post ("coming back from a channel loses my place"). Album
    // repair and tombstone filtering mutate row counts the same way. Instead,
    // [TimelineViewModel.feedScrollAnchor] captures the first visible
    // [FeedItem.key] + pixel offset on dispose (see the [DisposableEffect]
    // below) and the init lambda here resolves it back to the CURRENT index of
    // that same item — immune to any background ingest.
    //
    // The remember key is the BOOLEAN "latched candidate has produced an
    // initial index" — NOT the index value itself.
    //
    // Why the boolean:
    //   • Cold start: it flips `false→true` in lockstep with [latchedUiState]
    //     reaching its first [TimelineUiState.Ready] (because
    //     [candidateInitialIndex] is derived from latched in the same
    //     composition). The init lambda runs synchronously on that re-key
    //     and captures the current frame's [readySeed], so the LazyColumn
    //     mounts at the unread boundary on the very same frame it first
    //     becomes visible.
    //   • Steady state, ingest, drill / drill-back, PTR, dwell-acks:
    //     [reduceTimelineUiState] preserves `initialIndex` across every
    //     Ready→Ready transition (one-shot latcher contract — see its
    //     KDoc), so the boolean stays `true` and the key stays stable. The
    //     live listState is owned by the user's scroll; LazyColumn carries
    //     the visual anchor through any feedItems mutation via
    //     keyed-scroll preservation on [FeedItem.key].
    //   • Remount (tab swap via TabContentSwitcher, detail pop remounting
    //     HomeKey): the latcher cold-starts again (Loading → Ready), the
    //     boolean transitions `false → true` once more, and the init on the
    //     `true` frame resolves the VM anchor against the CURRENT feedItems
    //     — the user lands on the exact item they left, not on whatever row
    //     number it used to occupy. The anchor read is deliberately
    //     non-consuming: the `false` frame may init against a not-yet-
    //     hydrated feedItems (anchor unresolvable → seed fallback), and the
    //     `true` frame must be able to re-read it.
    //
    // Why NOT key on the index value (the original design): every time the
    // resolved row of the pinned anchor drifts (the loadChannelHistory
    // backfill above shifts it from row ~5 to ~85), the key changes and the
    // listState reinitialises at the new anchor row. On overlay pop the user
    // lands at the unread boundary instead of where they were reading.
    //
    // Why NOT key on `cursorsHaveLanded`: that flag flips `false→true` one
    // composition BEFORE [latchedUiState] becomes Ready (the latcher
    // updates `effective.value` through a [LaunchedEffect] that commits
    // after composition). On the flip frame [candidateInitialIndex] is
    // still null, so re-init would seed the listState at row 0 — the
    // oldest post in OldestUnreadFirst's asc-by-date sort, which surfaces
    // as "cold start lands on 2017 posts".
    //
    // The init lambda captures [readySeed] / [feedItems] DIRECTLY (no
    // [rememberUpdatedState] hop) because remember invokes init
    // synchronously inside the same composition that recomputed
    // [readySeed]. rememberUpdatedState would defer the update to a
    // SideEffect that runs AFTER composition — reading its `.value` from
    // an init lambda invoked during composition returns the previous
    // frame's value.
    val candidateInitialIndex = (latchedUiState as? TimelineUiState.Ready)?.initialIndex
    val pinnedKey: String? = vm.pinnedScrollSeedKey(routeKey)
    LaunchedEffect(routeKey, candidateInitialIndex, feedItems) {
        if (pinnedKey != null) return@LaunchedEffect
        val anchorKey = candidateInitialIndex?.let { feedItems.getOrNull(it)?.key }
            ?: return@LaunchedEffect
        vm.capturePinnedScrollSeedKey(routeKey, anchorKey)
    }
    // Resolve the pinned key back to the current row index. If the post
    // was deleted / filtered out between sessions of this composable, fall
    // back to the freshest candidate.
    val pinnedIndex: Int? = remember(pinnedKey, feedItems) {
        if (pinnedKey == null) null
        else {
            val key = clustered.resolveKey(pinnedKey)
            feedItems.indexOfFirst { it.key == key }.takeIf { it >= 0 }
        }
    }
    val readySeed = pinnedIndex ?: candidateInitialIndex ?: 0
    // Whether [listState] came back at the reader's saved position for this route (a tab or a
    // detail they return to): then the boundary reveal below has nothing to land on.
    var listRestored = false
    val listState = remember(routeKey, candidateInitialIndex != null) {
        val anchor = vm.feedScrollAnchor(routeKey)
        val anchorIndex = anchor?.let { a ->
            feedItems.indexOfFirst { it.key == a.itemKey }.takeIf { idx -> idx >= 0 }
        }
        // The anchored post may have been folded since it was captured — older history
        // joined its burst or its forward cluster while the screen was away, and a
        // still-older post became the kept row ([clusterFeed]). Resolve it to the row that
        // swallowed it instead of losing the position and re-seeding at the boundary. The
        // pixel offset belonged to the hidden row, so the kept row lands at offset 0.
        val foldedAnchorIndex = if (anchorIndex != null || anchor == null) null else {
            val keptKey = clustered.keptKeyOf[anchor.itemKey]
            keptKey?.let { k -> feedItems.indexOfFirst { it.key == k }.takeIf { idx -> idx >= 0 } }
        }
        if (anchorIndex != null) {
            listRestored = true
            androidx.compose.foundation.lazy.LazyListState(anchorIndex, anchor.offsetPx.coerceAtLeast(0))
        } else if (foldedAnchorIndex != null) {
            listRestored = true
            androidx.compose.foundation.lazy.LazyListState(foldedAnchorIndex, 0)
        } else {
            androidx.compose.foundation.lazy.LazyListState(readySeed, 0)
        }
    }
    // Read in the composition that created [listState]; cached with it afterwards.
    val listRestoredForRoute = remember(listState) { listRestored }
    // Capture the leave position on every unmount (detail push, tab swap) AND on a
    // scope swap re-keying this effect mid-composition — onDispose closes over the
    // OLD routeKey, so the position files under the scope the user is leaving.
    // Reading layoutInfo in onDispose is safe: the state object retains its last
    // layout pass. A mount disposed before its first layout has empty
    // visibleItemsInfo and keeps the previous anchor — which is still the user's
    // last real position.
    DisposableEffect(routeKey, listState) {
        onDispose {
            leaveAnchorOf(listState.layoutInfo.visibleItemsInfo, listState.firstVisibleItemIndex)
                ?.let { vm.captureFeedScrollAnchor(routeKey, it) }
        }
    }
    // Twitter-style collapsing header in the NON-CONSUMING (overlay) variant — see
    // [rememberFloatingTopBarBehavior]'s `consumeScroll` KDoc. The feed's header is tall (brand row
    // OVER the folder tabs, ~112dp), so the old Material `enterAlwaysScrollBehavior` — which collapses
    // by CONSUMING that many pixels of scroll before the list moves — read as "the scroll brakes; you
    // spend effort closing the bar first". Here the bar is an overlay over a list whose top
    // `contentPadding` is a constant (the bar's full measured height) that scrolls off with the
    // content, so the connection consumes nothing: the list tracks the finger 1:1 and the bar glides
    // away in parallel. `offsetPx` (0 → -fullHeightPx) drives both the overlay's [Modifier.layout]
    // shrink and the bottom nav-bar collapse below.
    val headerBehavior = rememberFloatingTopBarBehavior(consumeScroll = false)
    val headerFullHeightPx = headerBehavior.fullHeightPx
    val headerOffsetPx = headerBehavior.offsetPx
    val density = LocalDensity.current

    // Drive the bottom nav-bar's hide-on-scroll from the SAME header collapse signal, so the bar
    // slides away in lockstep with the brand + folders. Provided by the tab scaffold of both hosts
    // (auth MainScaffold and guest WebModeScaffold); [LocalNavBarCollapse] is null only for hosts
    // that don't mount a hiding nav-bar, where this is a no-op. Reset to 0 (shown) when the feed
    // leaves composition (tab switch) so Channels / Profile never inherit a hidden bar.
    val navBarCollapse = dev.lyo.hortay.ui.main.LocalNavBarCollapse.current
    val pinnedBottomChrome = dev.lyo.hortay.ui.main.LocalPinnedBottomChrome.current
    if (navBarCollapse != null) {
        LaunchedEffect(headerBehavior, navBarCollapse) {
            snapshotFlow {
                val full = headerFullHeightPx.floatValue
                if (full <= 0f) 0f else (-headerOffsetPx.floatValue / full).coerceIn(0f, 1f)
            }.collect { navBarCollapse.floatValue = it }
        }
        DisposableEffect(navBarCollapse) {
            onDispose { navBarCollapse.floatValue = 0f }
        }
    }

    // Folder tabs shown in the header. Hoisted above the Scaffold so the single-row header (in the
    // topBar slot) can render them inline next to the brand. A folder is hidden when its resolved
    // rule is equivalent to "All" (would duplicate "Усі") or no visible channel falls inside it.
    // A folder whose rule or membership hasn't resolved yet stays hidden too, so cold start only
    // ever ADDS tabs: showing unresolved ones flashed every folder (people, groups, bots) for a
    // couple of seconds before the channel-less ones dropped out. The selected folder is the
    // exception — its tab stays so the selection never loses its label.
    val headerVisibleChatIds = remember(posts) {
        posts.asSequence().map { it.chatId }.toSet()
    }
    //
    // The folder on screen is judged by its sticky membership ([folderChatIdsForScope]), not
    // TDLib's live set: in a folder that hides read chats, reading its last unread channel
    // would otherwise drop the tab — and the fallback below would throw the reader to All
    // while the content stayed. It goes only after the reader leaves it.
    val stickyFolderId = (scope_filter as? FilterScope.Folder)?.id
    val headerTabs = remember(
        foldersList, fullFoldersMap, folderChatIdsMap, headerVisibleChatIds, folders, archiveInAllFeed, selectedFolderId,
        stickyFolderId, folderChatIdsForScope,
    ) {
        val repo = folders
        foldersList.mapNotNull { info ->
            val full = fullFoldersMap[info.id]
            val ids = if (info.id == stickyFolderId) folderChatIdsForScope else folderChatIdsMap[info.id]
            val keep = when {
                repo == null -> true
                full == null || ids == null || headerVisibleChatIds.isEmpty() -> info.id == selectedFolderId
                repo.isEquivalentToAll(full, archiveInAllFeed) -> false
                else -> headerVisibleChatIds.any { it in ids }
            }
            if (keep) FolderTab(info.id, info.name?.text?.text.orEmpty()) else null
        }
    }
    val hasFolderUi = headerTabs.isNotEmpty() || archivedChatIds.isNotEmpty()
    // The tab bar also shows when "For you" is its only tab besides All.
    val showFolderBar = !showOnlyBookmarked && (hasFolderUi || forYouAvailable)
    // Tab switching, shared by the strip's taps and the content's swipe. Before leaving a tab
    // its picture is taken, so a later swipe back shows it sliding in ([FeedTabSwipe]).
    val tabSwipe = rememberFeedTabSwipeState()
    val currentTab: FilterScope = if (forYouSelected) FilterScope.ForYou else scope_filter
    val tabOrder: List<FilterScope> = remember(forYouAvailable, headerTabs, archivedChatIds.isNotEmpty()) {
        buildList {
            add(FilterScope.All)
            if (forYouAvailable) add(FilterScope.ForYou)
            headerTabs.forEach { add(FilterScope.Folder(it.id, it.title)) }
            if (archivedChatIds.isNotEmpty()) add(FilterScope.Archive)
        }
    }
    val currentTabIndex = tabOrder.indexOfFirst { it.sameTabAs(currentTab) }
    val applyTab: (FilterScope) -> Unit = { sel ->
        when (sel) {
            FilterScope.All -> {
                selectedFolderId = null
                archiveSelected = false
                forYouSelectedSaved = false
            }
            // Picking For you keeps the feed's own scope underneath, so leaving it for that
            // tab lands where the reader was.
            FilterScope.ForYou -> forYouSelectedSaved = true
            FilterScope.Archive -> {
                selectedFolderId = null
                archiveSelected = true
                forYouSelectedSaved = false
            }
            is FilterScope.Folder -> {
                selectedFolderId = sel.id
                archiveSelected = false
                forYouSelectedSaved = false
            }
        }
    }
    val leavingTab by rememberUpdatedState(currentTab)
    val selectTab: (FilterScope) -> Unit = { sel ->
        val leaving = leavingTab
        if (!sel.sameTabAs(leaving)) {
            // Best effort, never in the way of the tap: started undispatched it pictures the
            // layer as last drawn (the leaving tab) before the switch below recomposes it —
            // on API 28+ entirely before [applyTab]. A picture that can't be taken is skipped.
            scope.launch(start = CoroutineStart.UNDISPATCHED) { tabSwipe.capture(leaving.tabKey()) }
        }
        applyTab(sel)
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) {
        tabSwipe.clearSnapshots()
    }
    // The selected folder can drop out of [headerTabs] while selected — every channel in
    // it hidden from the feed, or the "archive in All" toggle making it equivalent to All.
    // Left as is, the feed would scope to an invisible tab (empty feed, nothing
    // highlighted). Fall back to All. Only when the folder still exists in [foldersList]:
    // a folder missing from the list entirely is the cold-start / not-yet-loaded case,
    // which [scope_filter] already renders as All without discarding the saved selection.
    // Also only after the session's initial sync: mid cold start the slice is partial, so a
    // folder whose channels haven't landed yet would look hidden and lose the selection.
    LaunchedEffect(selectedFolderId, headerTabs, foldersList, syncDone) {
        if (!syncDone) return@LaunchedEffect
        val selected = selectedFolderId ?: return@LaunchedEffect
        val exists = foldersList.any { it.id == selected }
        if (exists && headerTabs.none { it.id == selected }) selectedFolderId = null
    }
    // The archive's tab goes with its last chat, so a feed opened on an empty one shows All.
    LaunchedEffect(archivedChatIds.isEmpty(), syncDone) {
        if (syncDone && mountedOnArchive && archivedChatIds.isEmpty()) archiveSelected = false
    }

    // One-shot "scroll to this messageId once it lands in the list". Two producers feed
    // this: in-app quote-card taps (see [PostInteractions.onQuotedSourceClick]) and
    // external deep links (the [scrollToMessage] parameter from MainScaffold). One
    // consumer — the LaunchedEffect below — resolves the target by scanning
    // feedItems and clears the request on success. Cleared too on filter dismissal
    // (C2 fix) so a stale target from a previous channel doesn't yank the user later.
    var pendingScrollToMessage by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    // (chatId, messageId) of the post we just scrolled to via a deep link / quote tap.
    // Drives a brief surface-tint highlight on that PostCard so the user can locate it
    // post-scroll. Auto-clears after [HIGHLIGHT_DURATION_MS]; null when no highlight is
    // active.
    var highlightedPostKey by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    LaunchedEffect(scrollToMessage) {
        if (scrollToMessage != null) {
            pendingScrollToMessage = scrollToMessage
            onScrollHandled()
        }
    }
    val viewer = LocalMediaViewer.current

    // Twitter-style "tap home twice": first tap scrolls to top, second one (already at top)
    // refreshes. The trigger is a monotonic timestamp from the parent, so a single bump
    // produces a single reaction.
    //
    // Gotcha: `LaunchedEffect(homeTapTrigger)` by itself fires on every TimelineScreen
    // REMOUNT — the fresh effect has no memory of the previous key value. If the user
    // had ever tapped home in the session (`homeTapTrigger != 0`), then swapping
    // to another tab (Channels / Saved / Profile) and back to Feed remounts this
    // Composable and re-fires the effect with the same stale trigger value, yanking
    // the user to the top of the feed. Same class of bug we patched for `scope_filter`
    // and the cold-start clamp — track the last-handled timestamp in `rememberSaveable`
    // so only an actual NEW bump (re-tap on Home from the FloatingNavBar / BrandRow)
    // produces a reaction.
    var lastHandledHomeTap by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(homeTapTrigger) {
        if (homeTapTrigger == 0L) return@LaunchedEffect
        if (homeTapTrigger == lastHandledHomeTap) return@LaunchedEffect
        lastHandledHomeTap = homeTapTrigger
        if (forYouSelected) {
            // For you: top of its own list, and a re-tap there asks for a fresh ranking.
            if (forYouListState.firstVisibleItemIndex == 0 && forYouListState.firstVisibleItemScrollOffset == 0) {
                newsfeed?.load(refresh = true)
            } else {
                forYouListState.animateScrollToItem(0)
            }
            return@LaunchedEffect
        }
        // Mode-aware "Home" target via [homeScrollIndexState]:
        //   - Newest: index 0 (newest content — "show me what's fresh").
        //   - OldestUnreadFirst: first-unread boundary — "take me to where I
        //     should be reading". Top of the list is the oldest read post,
        //     not what the user expects from a Home tap.
        // Re-tap when already at the target = refresh (Twitter / TG idiom).
        val target = homeScrollIndexState.intValue
        // reverseLayout + target > 0 lands via [scrollToBoundary], which top-aligns the
        // row; there `firstVisibleItemIndex` is the visual-BOTTOM row, so the index check
        // would never match and the refresh tap would re-jump forever. Ask the measured
        // geometry instead (same math as the jump). Forward layout and the newest-edge
        // target (index 0) keep the plain index check.
        val atTarget = if (target > 0 && listState.layoutInfo.reverseLayout) {
            listState.isRowTopAligned(
                itemIndex = target,
                tolerancePx = with(density) { HOME_TAP_AT_TARGET_TOLERANCE.roundToPx() },
            )
        } else {
            listState.firstVisibleItemIndex == target &&
                listState.firstVisibleItemScrollOffset == 0
        }
        if (atTarget) {
            vm.refresh()
        } else {
            // Brief surface-tint pulse on the destination card — canonical
            // chat-UI pattern (Telegram/Slack/Discord: "you just landed here").
            // Reuses the same [highlightedPostKey] pipeline that deep-link and
            // quote-tap landings drive, so there is a single rendering path for
            // the highlight. The set happens after the scroll call so the card
            // is already in the visible viewport by the time Compose reads the key.
            // Land on the LIVE "continue reading" target ([homeScrollIndexState],
            // recomputed over the live cursor map), top-aligned in OldestUnreadFirst
            // so reading starts at the oldest-unread post's top. NOT the frozen
            // [FeedItem.Boundary] divider anchor, which doesn't advance as you read and
            // would land you back on an already-read post (same bug as the unread pill).
            val items = feedItemsForEffectsState.value
            if (target > 0) {
                listState.scrollToBoundary(rowIndex = target, animated = true)
            } else {
                // Newest mode / caught-up (target == 0): natural landing on newest.
                listState.smartScrollTo(target)
            }
            items.getOrNull(target)?.posts()?.firstOrNull()?.let { post ->
                highlightedPostKey = post.chatId to post.id
            }
        }
    }

    // Scope-swap landing is handled by composition, not by a LaunchedEffect:
    // [scopeKey] is part of [routeKey], so a swap re-keys the latcher AND the
    // LazyListState saver bundle in one shot. `Ready.initialIndex` for the
    // new scope is computed during composition (via [buildTimelineUiState]
    // with the same recency floor the cold-start latcher uses), and
    // LazyColumn mounts at that index on the very first paint — no
    // intermediate frame at the previous scope's `firstVisibleItemIndex`.
    //
    // The earlier LaunchedEffect-driven `smartScrollTo` flashed visibly on
    // Archive → All because Compose dispatches LaunchedEffect bodies on the
    // frame AFTER the one that drew the new collection with the stale
    // listState index. Re-keying lifts the landing into the same frame as
    // the collection change, where it belongs.


    // LaunchedEffect's block freezes its captures on the keys-last-changed composition
    // (Compose's [remember] under the hood holds the original lambda), so subsequent
    // changes to [feedItems] aren't seen by the long-running effect bodies below.
    // Routing the read through [rememberUpdatedState] gives us a [State] handle whose
    // .value is refreshed on every recomposition without restarting any effect — the
    // same pattern this composable already uses for [postsState], [translationsState],
    // [bookmarkedState] further down. Critical for the read-mark / focus-chat effects
    // because the feed list ref churns with every UpdateMessageInteractionInfo (~30 Hz
    // on a busy news day): a stale capture would have us ack the wrong posts as
    // forceRead=true and (worse) OpenChat the wrong chat.
    val feedItemsState = rememberUpdatedState(feedItems)
    // The row list the LazyColumn is actually composed with — the latched Ready items,
    // which trail [feedItems] by a frame (the latcher commits through a LaunchedEffect).
    // Click handlers that must wait for an ingest to reach the column read this.
    val renderedItemsState = rememberUpdatedState<List<FeedItem>>(
        (latchedUiState as? TimelineUiState.Ready)?.items ?: emptyList(),
    )

    // Resolve the queued "scroll to messageId" once the target row appears.
    // Extracted to [rememberPendingScrollToMessage] — shared with [ChannelScreen].
    // Highlight is set BEFORE the jump so it's composed by the time the new viewport
    // paints; [scrollToItem] is an instant jump (Telegram-Android also hard-jumps on a
    // link click — animating through 200+ intermediate rows for a deep-linked old post
    // made the app feel like it was searching for the post). On miss the helper invokes
    // [onScrollMissed] via the [onMissed] callback so the scaffold surfaces "Посилання
    // не знайдено" instead of leaving the user staring at a frozen skeleton.
    // Gate `pendingTarget` (NOT displayedItems) on Ready. The resolver's
    // LaunchedEffect keys on pendingTarget — a non-null target fires it
    // immediately, even with an empty items list, which makes loadHistoryAround
    // run and (on its `false` return, or after the 1500ms grace) trigger
    // onMissed before the column was ever mounted. Clearing the pending target
    // until Ready keeps the effect dormant: it re-fires only when both (a) the
    // user's deep-link is still pending AND (b) the column is actually mounted,
    // so the resolved index lands on a real row.
    val readyPendingTarget = pendingScrollToMessage
        ?.takeIf { latchedUiState is TimelineUiState.Ready && !feedCovered }
    rememberPendingScrollToMessage(
        displayedItems = feedItems,
        pendingTarget = readyPendingTarget,
        loadHistoryAround = { cid, mid -> tdlibRepo?.loadHistoryAround(cid, mid) ?: false },
        onLanded = { cid, mid, idx ->
            // scrollToTopAligned, not scrollToItem: in reverseLayout (OldestUnreadFirst
            // mode), scrollToItem(idx, 0) glues the target's BOTTOM to the viewport
            // bottom — for a tall post the header (top) ends up clipped above the
            // viewport. scrollToTopAligned reads the row's measured size and uses the
            // matching offset so the header is always visible.
            listState.scrollToTopAligned(idx)
            // After the scroll, so the fade plays on screen; a hand-picked quote marks
            // its words instead of the whole card.
            if (!quoteMarksLanding(feedItems.getOrNull(idx), cid)) highlightedPostKey = cid to mid
            pendingScrollToMessage = null
        },
        onMissed = {
            pendingScrollToMessage = null
            onScrollMissed()
        },
    )

    // Auto-clear: the highlight pulses for [HIGHLIGHT_DURATION_MS] then fades away.
    // Cleared one-shot per landing so the next scroll-to-message can re-trigger.
    LaunchedEffect(highlightedPostKey) {
        if (highlightedPostKey == null) return@LaunchedEffect
        kotlinx.coroutines.delay(HIGHLIGHT_DURATION_MS)
        highlightedPostKey = null
    }

    // Pill state, scoped to the active tab. Counting pending posts the user can't see
    // would flash a misleading "5 нових" while archive/out-of-folder posts arrive in the
    // background.
    val scopedPendingNew = remember(pendingNew, scopePredicate) {
        pendingNew.filter(scopePredicate)
    }

    // Warm the discussion-thread cache for posts that linger in the viewport.
    // Extracted to [rememberCommentsPrefetch] — shared with [ChannelScreen]. Cold
    // GetMessageThread is ~1.5–2 s per channel; after a single fetch TDLib answers
    // from local cache (~200 ms). Cap of [COMMENTS_PREFETCH_LIMIT] bounds the
    // speculative RPC volume so it can't crowd out user-driven requests (which share
    // the account's server-side rate limits), and the [StartupCoordinator] gate keeps us silent during the post-auth
    // storm. commentCount > 0 (not just != null) skips the typical "0 replies
    // forever" case that would otherwise burn 2 wasted RPCs per post on the
    // dominant share of first-launch volume.
    if (commentsRepo != null && !feedCovered) {
        rememberCommentsPrefetch(
            listState = listState,
            displayedItems = feedItems,
            startupPhase = startupPhase,
            prefetchThread = commentsRepo::prefetchThread,
            maxConcurrent = COMMENTS_PREFETCH_LIMIT,
        )
    }

    // Read-state acks: posts that stayed visible long enough get marked as seen via
    // viewMessages(forceRead=true). Bumps server-side view counters AND advances
    // lastReadInboxMessageId so the unread badge in the official Telegram client
    // clears as the user reads here — see PostsRepository.viewMessages doc for the
    // maintainer-aligned reasoning.
    //
    // Why collectLatest + delay instead of debounce(): a delay inside collectLatest is
    // cancelled on every viewport mutation, giving us a true "viewport stable for
    // READ_DWELL_MS" gate. debounce() also throttles, but it doesn't reset on shift
    // when the new emission lands inside the prior debounce window — collectLatest is
    // the cleaner primitive for "user must pause this long". The dwell guard matters
    // with forceRead=true because a fast 200-channel flick would otherwise zero out
    // unread badges for everything that briefly flickered past the screen.
    //
    // ackedRead deduplicates so we don't re-issue viewMessages for the same posts on
    // every viewport mutation. TDLib filters re-acks server-side anyway (issue #136),
    // but skipping the round-trip altogether is cheaper. Set size scales with what the
    // user actually reads in one session — bounded by TDLib's own history retention,
    // not by an in-process cap.
    // Read-ack dwell extracted to [rememberReadAckDwell] — shared with
    // [ChannelScreen]. Populates ackedRead BEFORE dispatching the suspending ack so
    // a mid-batch cancellation can't leave half the chats acked locally; the
    // mode-specific call is detached into [scope] so a viewport change a frame later
    // doesn't kill the in-flight ack. The returned set is the same one
    // [markPostReadState] below extends with explicit-tap acks.
    // [ackCompanions]: reading a kept row also acks the hidden forward copies it stands
    // for (same content). Folded SERIES members are deliberately not companions — they
    // have never been on screen; they keep the row unread until the series is expanded.
    val ackedRead = rememberReadAckDwell(
        listState = listState,
        displayedItems = feedItems,
        ackKey = markAsRead,
        markAsRead = if (feedCovered) null else markAsRead,
        scope = scope,
        dwellMs = READ_DWELL_MS,
        ackCompanions = clustered.ackCompanions,
    )

    // Focus-chat tracking: keep the chat of the post the user is actually LOOKING AT
    // OpenChat'd, and transition cleanly to the next chat as they scroll. This is what
    // makes reactions / views / comment-counts stream live for the post under their
    // gaze — per tdlib/td#2312, those updates arrive only for chats currently opened
    // in TDLib. The maintainer's canonical pattern is "usually one chat opened"
    // (tdlib/td#2695), so we honour that strictly: at most ONE merged-feed chat is
    // open at any time.
    //
    // Picking "the post under the gaze" — we use the item whose VISIBLE area in the
    // viewport is greatest, not `firstVisibleItem`. In a feed of full-width tall cards
    // the topmost item is usually partially scrolled out while the user reads the next
    // card centred on screen; `firstVisibleItem` would OpenChat the wrong chat (one
    // whose post is barely visible), leaving the actually-read chat closed and its
    // interaction stream silent. Max-visible-area survives albums spanning more height
    // than one card, near-equal splits at scroll boundaries (tie-break by index is
    // stable, so we don't oscillate), and the cold-start "no items yet" state (null,
    // skip). The previous KDoc claimed "topmost" was correct; observed in practice it
    // wasn't.
    //
    // Hysteresis: FOCUS_DWELL_MS keeps us from rapidly cycling open/close on a quick
    // scroll. collectLatest cancels the delay on every focus change — only a chat
    // that holds the dominant-visible slot for FOCUS_DWELL_MS straight gets opened.
    //
    // Cleanup: try/finally with NonCancellable on the close so a fast screen exit
    // still flushes CloseChat.
    //
    // Lifecycle: the whole tracker runs under repeatOnLifecycle(STARTED). The
    // composition outlives ON_STOP (screen locked, app in the background), and an
    // ungated tracker could finish a pending FOCUS_DWELL_MS after the stop and
    // OpenChat — and a chat opened before the stop stayed open for the whole
    // background period, with TDLib streaming its updates (battery, traffic) and
    // nothing to close it (TdLifecycleBridge only toggles online status). On stop
    // repeatOnLifecycle cancels the block, the finally CloseChats the opened chat,
    // and `opened` is declared inside the block, so on return it starts null and
    // the dominant-visible post's chat is opened again after the dwell.
    //
    // The dedup set is re-created when the mode-specific markAsRead wrapper changes;
    // read it through State so the long-lived focus effect below sees the live set.
    val ackedReadState = rememberUpdatedState(ackedRead)
    if (tdlibRepo != null && !feedCovered) {
        val focusLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(listState, tdlibRepo, focusLifecycle) {
            focusLifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                var opened: Long? = null
                try {
                    androidx.compose.runtime.snapshotFlow {
                        val layout = listState.layoutInfo
                        val viewportStart = layout.viewportStartOffset
                        val viewportEnd = layout.viewportEndOffset
                        layout.visibleItemsInfo
                            .maxByOrNull { item ->
                                val itemEnd = item.offset + item.size
                                val clippedStart = maxOf(item.offset, viewportStart)
                                val clippedEnd = minOf(itemEnd, viewportEnd)
                                (clippedEnd - clippedStart).coerceAtLeast(0)
                            }
                            ?.key
                    }
                        .distinctUntilChanged()
                        .collectLatest { focusKey ->
                            if (focusKey == null) return@collectLatest
                            kotlinx.coroutines.delay(FOCUS_DWELL_MS)
                            // Resolve by item KEY against the latest displayed list, not by the
                            // index captured before the dwell: an insert above the viewport
                            // (UpdateNewMessage, history hydration) during FOCUS_DWELL_MS shifts
                            // indices, and an index lookup would then focus — and re-ack — a
                            // post the user never looked at. Same reasoning as the read-ack
                            // dwell in [rememberReadAckDwell]. Non-feed rows (divider, header)
                            // have no matching FeedItem and drop out here.
                            val items = feedItemsState.value
                            val focusedPost = items.firstOrNull { it.key == focusKey }?.posts()?.firstOrNull()
                                ?: return@collectLatest
                            val focusChat = focusedPost.chatId
                            // Atomic close+open via NonCancellable, then the re-ack outside it:
                            //
                            // (1) ChatPresence decrements the local refcount BEFORE issuing
                            //     the network CloseChat, so a mid-flight cancellation here
                            //     would otherwise leak an opened chat in TDLib (refcount 0
                            //     locally, but TDLib never received CloseChat). Pinning the
                            //     swap means a subsequent collectLatest cancel waits for
                            //     both calls to land before letting the next emission start
                            //     its own swap.
                            // (2) viewMessages MUST run AFTER openChat so
                            //     [ChatPresence.isOpen] reports true and
                            //     [PostsRepository.viewMessages] picks force_read=false
                            //     (canonical "actively reading", which gates the
                            //     interaction-info stream). Without this explicit re-ack
                            //     the merged-feed focused post gets its only viewMessages
                            //     from the read-ack dwell at READ_DWELL_MS (500 ms) —
                            //     BEFORE this effect's FOCUS_DWELL_MS (600 ms) OpenChat —
                            //     with force_read=true, which deprioritises the stream we
                            //     want. ChannelScreen doesn't have this gap because OpenChat
                            //     fires from ChannelViewModel.init before any viewMessages.
                            // (3) The re-ack stays OUT of the NonCancellable block: it waits on
                            //     the FLOOD_WAIT gate (sendBuilt), which can last minutes. Inside
                            //     the block that wait also held back the finally's CloseChat when
                            //     the lifecycle stopped, so a sanction kept the focused chat open
                            //     in the background. OpenChat / CloseChat bypass the gate, so the
                            //     swap itself stays short. A cancelled re-ack loses nothing: the
                            //     local cursor moved before the send, and the dwell already acked.
                            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                                // Only the open/close swap is gated on a chat *transition*;
                                // the re-ack and the Layer-2 album repair below run for
                                // EVERY focused post. The previous shape early-returned on
                                // `focusChat == opened`, which silently skipped both for
                                // every subsequent card of the already-opened chat — and a
                                // run of consecutive cards from one channel is the norm in
                                // OldestUnreadFirst, so a degraded album inside such a run
                                // never got its repair requested and stayed a 1-photo card
                                // for the whole session.
                                if (focusChat != opened) {
                                    opened?.let { prev -> tdlibRepo.closeChat(prev) }
                                    // A failed open holds no reference; never pair a close with it.
                                    opened = if (tdlibRepo.openChat(focusChat)) focusChat else null
                                }
                            }
                            // Layer-2 album repair: if the focused card is a degraded album (one
                            // member, mediaAlbumId set — the cold-start residual the local index
                            // couldn't fill) or one the repository flags as possibly partial (it
                            // entered through a lead and couldn't be proven complete), request a
                            // throttled networked rebuild. No-op for healthy/non-album posts.
                            if (focusedPost.mediaAlbumId != 0L &&
                                (focusedPost.albumMessageIds.size <= 1 ||
                                    tdlibRepo.albumMayBeIncomplete(focusChat, focusedPost.mediaAlbumId))
                            ) {
                                tdlibRepo.requestAlbumRepair(focusChat, focusedPost.id, focusedPost.mediaAlbumId)
                            }
                            // Re-ack ONLY a post the read-ack dwell has already accepted
                            // (60 % visible, list idle, lifecycle RESUMED — see
                            // [rememberReadAckDwell]). viewMessages advances the local read
                            // cursor, and this effect has none of those gates: a card that
                            // merely dominated the viewport for FOCUS_DWELL_MS mid-drag, at
                            // ~35 % visibility, or right before Home must not be marked read.
                            // Gating on the dwell's own dedup set keeps one source of truth
                            // for "the user read this" while preserving the contract's point:
                            // an already-read post gets its force_read=false ack now that the
                            // chat is open. A post whose dwell lands AFTER this block runs
                            // needs no re-ack — the chat is already open, so the dwell's own
                            // viewMessages picks force_read=false.
                            if ((focusChat to focusedPost.id) in ackedReadState.value) {
                                val ids = focusedPost.albumMessageIds
                                    .ifEmpty { listOf(focusedPost.id) }
                                tdlibRepo.viewMessages(focusChat, ids)
                            }
                        }
                } finally {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                        opened?.let { tdlibRepo.closeChat(it) }
                    }
                }
            }
        }
    }

    // Frequently-changing state that the interactions lambdas need to read at the time
    // of invocation (not at construction time). Wrapping in rememberUpdatedState gives
    // the lambdas a stable [State] handle whose `.value` is always up-to-date — so we
    // don't have to rebuild [PostInteractions] (and trigger a recomposition cascade
    // through every PostCard in the viewport) on every TDLib update. Before this, an
    // UpdateMessageInteractionInfo for a single post (reaction, view counter) churned
    // `posts`, which churned `interactions`, which invalidated all PostCard skips.
    val postsState = rememberUpdatedState(posts)
    val translationsState = rememberUpdatedState(translationsMap)
    val bookmarkedState = rememberUpdatedState(bookmarkedKeys)
    val onChannelOpenState = rememberUpdatedState { chatId: Long, scrollTo: Long? ->
        onChannelOpen(chatId, scrollTo)
    }
    val onOpenCommentsState = rememberUpdatedState { post: TimelinePost ->
        onOpenComments(post)
    }
    val onShowFullState = rememberUpdatedState(onShowFullPost)

    // Explicit-tap read ack: any deliberate "open this post" action (open comments,
    // open media viewer, open in Telegram) marks the post as read immediately, instead
    // of waiting for the dwell threshold. A tap is a stronger signal than dwell — if
    // the user fast-tapped and bounced under READ_DWELL_MS, we still want the unread
    // badge in the official client to clear. ackedRead is the same set the dwell
    // effect populates, so a post that was tap-acked never re-fires from the dwell
    // pass and vice-versa. Captured via rememberUpdatedState so the closure inside
    // [interactions] always sees the current ackedRead reference (which is stable
    // across recomposition, but this keeps the wiring uniform with the rest of the
    // captured-state pattern in this composable).
    // While For you is shown, a tap on one of its posts reports a recommendation view
    // (`messageSourceNewsfeed`, no OpenChat) instead of acking a read cursor: the reader
    // mostly doesn't follow that channel, and the merged feed's ack would mis-source it.
    val forYouSelectedState = rememberUpdatedState(forYouSelected)
    val markPostReadState = rememberUpdatedState({ post: TimelinePost ->
        val mark = markAsRead
        val forYouRepo = newsfeed
        if (forYouSelectedState.value && forYouRepo != null) {
            forYouRepo.markForYouViewed(post)
        } else if (mark != null) {
            val ids = post.albumMessageIds.ifEmpty { listOf(post.id) }
            val unacked = ids.filter { (post.chatId to it) !in ackedRead }
            // Hidden forward copies of the same original go with the post (see
            // [ClusteredFeed.ackCompanions]); never folded series members.
            val companions = clusteredState.value.ackCompanions[FeedItem.Post(post).key]
                .orEmpty()
                .filter { (it.chatId to it.id) !in ackedRead }
            if (unacked.isNotEmpty() || companions.isNotEmpty()) {
                unacked.forEach { ackedRead.add(post.chatId to it) }
                companions.forEach { ackedRead.add(it.chatId to it.id) }
                // Synthesise a one-element batch carrying the resolved album ids
                // so the mode-specific wrapper sees the same shape it gets from
                // the dwell collector. TDLib mode flattens to viewMessages(chatId,
                // [albumIds]); guest mode picks the max seq and advances the
                // channel cursor. Either way, an explicit tap clears the unread
                // strip on every member of the album, not just the anchor.
                val ackPosts = unacked.map { id ->
                    if (id == post.id) post else post.copy(id = id, albumMessageIds = emptyList())
                }
                scope.launch { mark(ackPosts + companions) }
            }
        }
        Unit
    })

    // Key on every long-lived dependency the lambdas close over. Without these
    // keys, a logout/login that swaps `feed` (and with it the new vm instance,
    // a fresh PostsRepository, a re-mounted MediaViewerHost) would leave the
    // already-cached interactions object pointing at the previous account's
    // ViewModel + repos — every callback would silently route to torn-down
    // state. The same root cause as the per-account-state-survived-logout fix
    // on the data layer, just on the UI side.
    val guestReactionNudge = rememberGuestReactionNudge()
    var hideChannelTarget by remember { mutableStateOf<TimelinePost?>(null) }
    val follow = dev.lyo.hortay.ui.channels.rememberFollowController(followedUi)
    val followedIdsFlow = remember(followedUi) {
        followedUi?.store?.ids ?: kotlinx.coroutines.flow.MutableStateFlow(emptySet<Long>())
    }
    val followedIds by followedIdsFlow.collectAsStateWithLifecycle()
    hideChannelTarget?.let { target ->
        val bus = LocalUserMessageBus.current
        val channelName = target.channelContext?.name ?: target.senderName
        val hiddenText = stringResource(R.string.hide_channel_done, channelName)
        val undoLabel = stringResource(R.string.action_undo)
        HideChannelSheet(
            channelName = channelName,
            onDismiss = { hideChannelTarget = null },
            onStopReading = if (follow != null && target.chatId in followedIds) {
                {
                    hideChannelTarget = null
                    follow.stopReading(target.chatId, channelName)
                }
            } else {
                null
            },
            onPick = { duration ->
                hideChannelTarget = null
                val store = ignoredChannels ?: return@HideChannelSheet
                val chatId = target.chatId
                // The ViewModel's scope, not the composition's: the Undo action can be
                // tapped after a tab switch has disposed this screen, and a launch on the
                // cancelled composition scope silently did nothing.
                val actionScope = vm.viewModelScope
                actionScope.launch {
                    val millis = duration.millis
                    if (millis == null) store.add(chatId) else store.snooze(chatId, System.currentTimeMillis() + millis)
                    bus?.post(
                        text = hiddenText,
                        severity = UserMessageBus.Severity.Info,
                        action = UserMessageBus.Action.Undo(undoLabel) { actionScope.launch { store.remove(chatId) } },
                    )
                }
            },
        )
    }
    // Resolved while the sheet is open from the same inputs as the line it was opened from
    // (see [storyCoverageItems]). When the row loses its line or every listed post leaves the
    // feed (story recomputed, scope switched, coverage turned off, logout), the sheet closes.
    coverageSheetKey.value?.let { rowKey ->
        val coverageItems = remember(rowKey, storyPeers, clustered.annotations, storyScope, filteredPosts) {
            storyCoverageItems(rowKey, storyPeers, clustered.annotations[rowKey], storyScope, filteredPosts)
        }
        if (coverageItems.isEmpty()) {
            LaunchedEffect(rowKey) { coverageSheetKey.value = null }
        } else {
            StoryCoverageSheet(
                items = coverageItems,
                onDismiss = { coverageSheetKey.value = null },
                onOpen = { item ->
                    coverageSheetKey.value = null
                    onChannelOpenState.value(item.chatId, item.messageId)
                },
            )
        }
    }
    // A reply quote peeks at its parent first ([ReplyPeekSheet]); "Go to post" there opens the
    // channel at it, the jump the quote used to fire straight away. Guest mode (no TDLib repo)
    // reads the parent from web.db or the one t.me/s/ page ending at it.
    val replyPeek = rememberReplyPeekState(
        loader = tdlibRepo?.let { it::peekPost }
            ?: (feed as? dev.lyo.hortay.data.web.WebFeedSource)?.let { it::peekPost },
    )
    ReplyPeekSheet(state = replyPeek)
    val interactions = remember(
        replyPeek,
        ignoredChannels,
        guestReactionNudge,
        vm,
        viewer,
        translations,
        channelActions,
        tdlibRepo,
        channels,
        feed,
        bookmarks,
        onReportClick,
        canReport,
    ) {
        // Album members share the same translation — TDLib stores translations against the
        // caption-carrying message id, but for the UI any post in the album should look
        // translated. Fall back to scanning album members when the lookup misses.
        //
        // The cache is keyed by language as well: the user's system locale can change
        // mid-session and we don't want to serve a stale translation in the wrong target
        // tongue. We resolve the active target on every lookup so a post's render reacts
        // to a locale change as soon as the next recomposition reads translationsState.
        fun lookup(post: TimelinePost): dev.lyo.hortay.data.FormattedText? {
            val t = translations ?: return null
            val map = translationsState.value
            val lang = t.currentTargetLanguage()
            map[dev.lyo.hortay.data.TranslationsStore.Key(post.chatId, post.id, lang)]?.let { return it }
            post.albumMessageIds.forEach { id ->
                map[dev.lyo.hortay.data.TranslationsStore.Key(post.chatId, id, lang)]?.let { return it }
            }
            return null
        }
        PostInteractions(
            onMediaClick = { post, idx ->
                markPostReadState.value(post)
                // Unplayable videos (currently guest-mode "Media is too big" posts
                // where t.me drops the <video src>) hand the tap straight to the
                // Telegram client. The viewer would otherwise open with an empty
                // remoteVideoUrl and ExoPlayer would spin trying to prepare nothing.
                val items = (post.content as? dev.lyo.hortay.data.PostContent.PhotoAlbum)?.items.orEmpty()
                if (items.getOrNull(idx)?.isUnplayableVideo == true) {
                    scope.launch { dev.lyo.hortay.ui.actions.PostActions.openInTelegram(context, channels, post) }
                } else {
                    viewer.openFor(post.content, idx, protectedContent = post.protectedContent)
                }
            },
            // Tapping a feed post's channel name/avatar drills into that channel
            // landed ON the tapped post — anchored with a highlight pulse — instead
            // of at the read/unread boundary. Reuses the same loadHistoryAround +
            // highlight contract as the forward-chip and reply-quote taps; `post.id`
            // is the TDLib message id ChannelViewModel matches against scrollToMessageId.
            onChannelClick = { post -> onChannelOpenState.value(post.chatId, post.id) },
            onAuthorChatClick = { id -> onChannelOpenState.value(id, null) },
            onForwardSourceClick = { post ->
                openForwardSource(post, openChannel = { id, at -> onChannelOpenState.value(id, at) }, openUri = uriHandler::openUri)
            },
            onQuotedSourceClick = { post ->
                // Open the original in a ChannelScreen, with the replied-to messageId
                // baked into the nav-entry so the channel lands at that message and
                // pulses the highlight inside the new overlay. Critically, the feed's
                // own [pendingScrollToMessage] is NOT touched here — otherwise the
                // resolver would also scroll the feed underneath the overlay and flash
                // a highlight there, which the user reads as "the feed jumped under me"
                // (see bug: tap reply → channel opens AND feed highlights the post).
                // `replyToChatId` is already normalised at the mapping boundary —
                // see [MessageMapper.mapReply] for the rationale.
                post.reply?.let { r ->
                    val jump = { onChannelOpenState.value(r.replyToChatId, r.replyToMessageId) }
                    if (!replyPeek.openFor(post, postsState.value, jump)) jump()
                }
            },
            onBookmarkClick = { post -> vm.toggleBookmark(post) },
            onShareClick = { post -> scope.launch { PostActions.share(context, channels, post) } },
            onCopyClick = { post -> PostActions.copyText(context, post) },
            onCopyLinkClick = { post -> scope.launch { PostActions.copyLink(context, channels, post) } },
            onOpenClick = { post ->
                markPostReadState.value(post)
                scope.launch { PostActions.openInTelegram(context, channels, post) }
            },
            onTranslateClick = { post ->
                val t = translations ?: return@PostInteractions
                scope.launch {
                    val ids = post.albumMessageIds.ifEmpty { listOf(post.id) }
                    t.translate(post.chatId, ids.first())
                }
            },
            onClearTranslationClick = { post ->
                val t = translations ?: return@PostInteractions
                val ids = post.albumMessageIds.ifEmpty { listOf(post.id) }
                ids.forEach { t.clear(post.chatId, it) }
            },
            isTranslated = { post -> lookup(post) != null },
            translationFor = ::lookup,
            translateEnabled = translations != null,
            onReactionToggle = { post, item ->
                if (channelActions == null) {
                    guestReactionNudge()
                    return@PostInteractions
                }
                val ca = channelActions
                val repo = tdlibRepo ?: return@PostInteractions
                // Optimistic UI: flip the chip and adjust the count BEFORE the RPC so
                // the tap feels instant — the canonical pattern (Telegram-Android,
                // Twitter, Reddit, Slack). The eventual `UpdateMessageInteractionInfo`
                // overwrites the local guess with server truth via
                // [dev.lyo.hortay.data.posts.applyInteractionInfo]; on RPC failure we
                // revert by applying the inverse toggle.
                val target = post.albumMessageIds.ifEmpty { listOf(post.id) }.first()
                val nowChosen = !item.isChosen
                repo.applyOptimisticReaction(post.chatId, target, item.kind, nowChosen)
                // NonCancellable: leaving the screen mid-request cancels [scope], which
                // would skip the rollback and leave the optimistic flip in the shared
                // feed state. The RPC + revert pair always runs to completion.
                scope.launch {
                    withContext(NonCancellable) {
                        val ok = ca.toggleReaction(
                            chatId = post.chatId,
                            messageId = target,
                            kind = item.kind,
                            isChosen = item.isChosen,
                        )
                        if (!ok) repo.applyOptimisticReaction(post.chatId, target, item.kind, item.isChosen)
                    }
                }
            },
            availableReactions = { post ->
                val target = post.albumMessageIds.ifEmpty { listOf(post.id) }.first()
                channelActions?.availableReactions(post.chatId, target) ?: emptyList()
            },
            onPostClick = { post ->
                markPostReadState.value(post)
                onOpenCommentsState.value(post)
            },
            // Null in guest mode (no onShowFullPost) so the feed keeps onPostClick for taps.
            // "Показати більше" never goes through here: it expands the body in place (and
            // marks nothing read — the dwell does that, as for any post on screen).
            onShowFull = onShowFullPost?.let {
                { post: dev.lyo.hortay.data.TimelinePost, off: Int ->
                    markPostReadState.value(post)
                    onShowFullState.value?.invoke(post, off)
                }
            },
            // Optimistic poll vote: flip the local poll state (chosen rows light up, shimmer
            // ride the result bars) BEFORE the RPC, then dispatch SetPollAnswer. The eventual
            // `UpdateMessageContent` from TDLib carries the authoritative percentages and
            // overwrites our guess via [PostsRepository.handleContentChanged]; on RPC failure
            // [PostsRepository.clearPollPending] with revert=true undoes the local flip.
            onPollVote = { post, indices ->
                val ca = channelActions ?: return@PostInteractions
                val repo = tdlibRepo ?: return@PostInteractions
                val target = post.albumMessageIds.ifEmpty { listOf(post.id) }.first()
                repo.applyOptimisticPollAnswer(post.chatId, target, indices)
                // NonCancellable: a cancelled [scope] (screen left mid-request) would skip
                // clearPollPending and strand the poll in its pending state.
                scope.launch {
                    withContext(NonCancellable) {
                        val ok = ca.setPollAnswer(post.chatId, target, indices)
                        repo.clearPollPending(post.chatId, target, revert = !ok)
                    }
                }
            },
            pollVotingEnabled = channelActions != null && tdlibRepo != null,
            isBookmarked = { post -> post.bookmarkKey() in bookmarkedState.value },
            onReportClick = onReportClick,
            canReport = canReport,
            onHideChannelClick = if (ignoredChannels != null) ({ post -> hideChannelTarget = post }) else null,
            // A row's mark-read swipe reads the WHOLE channel, as a swipe on a chat does in
            // Telegram: a List row is dwell-acked half a second after it shows, so "read up to
            // this post" was already true by the time a finger got there. TDLib: the shared
            // mark-channel-read path (followed channels take its local branch); guest mode:
            // the channel's newest post the feed holds, through the same ack as a tap.
            onMarkRead = { post ->
                val repo = tdlibRepo
                if (repo != null) {
                    scope.launch { withContext(NonCancellable) { repo.markChannelRead(post.chatId) } }
                } else {
                    postsState.value.filter { it.chatId == post.chatId }.maxByOrNull { it.id }
                        ?.let { markPostReadState.value(it) }
                }
            },
        )
    }

    // Feed view of the active tab ([scopeKey] = its FeedViewScope key), the pinch switch and
    // the swipe hint. Row swipes exist only where reads can be acked; Saved shows cards.
    val feedView = rememberFeedViewController(settings, scopeKey, listState)
    val rowSwipesEnabled = markAsRead != null && !showOnlyBookmarked
    val rowActions = rememberFeedRowActions(
        interactions = interactions,
        swipeEnabled = rowSwipesEnabled,
        onSwipeUsed = feedView.markSwipeHintSeen,
        annotations = feedAnnotations,
    )

    // For you rows reuse the feed's [interactions] (open with comments, media, reactions,
    // share, report ...); only the feed-only menu entries change: no "Hide channel from
    // feed" or mark-read (a recommended channel isn't in the feed and has no read cursor),
    // plus the recommendation signals. Taps report a newsfeed view through
    // [markPostReadState] while the tab is selected.
    val forYouBus = LocalUserMessageBus.current
    val notInterestedText = stringResource(R.string.newsfeed_not_interested_done)
    val forYouInteractions = remember(interactions, newsfeed, forYouBus, notInterestedText) {
        val repo = newsfeed
        if (repo == null) {
            interactions
        } else {
            interactions.copy(
                onHideChannelClick = null,
                onMarkRead = {},
                onInterested = { post -> repo.setInterest(post, interesting = true) },
                onNotInterested = { post ->
                    repo.setInterest(post, interesting = false)
                    forYouBus?.post(text = notInterestedText, severity = UserMessageBus.Severity.Info)
                },
            )
        }
    }
    val forYouCallbacks = remember(newsfeed, archiveRepository) {
        val repo = newsfeed
        ForYouCallbacks(
            onLoad = { repo?.load(refresh = false) },
            onRetry = { repo?.load(refresh = false) },
            onOpenTopics = { forYouTopicsOpen = true },
            onViewed = { post -> repo?.markForYouViewed(post) },
            onTapRevisions = { post -> if (archiveRepository != null) revisionsForPost = post },
        )
    }
    val topicsRepo = newsfeed
    if (forYouTopicsOpen && topicsRepo != null) {
        NewsfeedInterestsSheet(repository = topicsRepo, onDismiss = { forYouTopicsOpen = false })
    }

    // Chrome separation while the feed is scrolled past its top and content passes UNDER the
    // header: floating islands over a canvas fade, not a tinted band. The status strip and the
    // brand row stay on the solid canvas (`background`), and below the brand row the canvas
    // fades out (`scrollEdgeFade`), so posts dissolve under the chrome; the brand-row buttons
    // gain an island. Hoisted ABOVE the Scaffold because both the pinned status strip in the
    // topBar slot and the collapsing brand/folders overlay in the body follow it.
    //
    // History: the whole chrome column used to crossfade to `surfaceContainer` here (tinting
    // only the overlay had left an untinted status-bar band above a tinted bar, a seam), and a
    // hairline bottom border tried alongside it read as a stray line on device. Both gave way
    // to the island look shared with the Channels tab and the nav bar.
    //
    // [headerPresence] (0 at rest, 1 scrolled, on `fastEffectsSpec`) is read in the draw and
    // layer phases only: a composition read of the old crossfade recomposed the whole Scaffold
    // content on every frame.
    val headerScrolled by remember(listState, forYouListState, forYouSelected) {
        val shown = if (forYouSelected) forYouListState else listState
        derivedStateOf {
            // "Content reaches under the header" is "the list can still scroll toward its
            // visual top": backward in the newest-first feed, forward in the reverse one,
            // whose index 0 sits at the bottom. The former index / offset test read the
            // reverse feed's resting place at the newest post as "not scrolled" while posts
            // ran under the header.
            if (shown.layoutInfo.reverseLayout) shown.canScrollForward else shown.canScrollBackward
        }
    }
    // A tab opened by a swipe while the header is hidden: resting at (or near) its top it would
    // show the header's empty padding above the first post, so the header comes back. A tab that
    // reopens further down keeps it hidden. Checked once the swipe has handed the screen over to
    // the new tab's list and that list has been laid out (the latched state trails by a frame).
    val shownListState by rememberUpdatedState(if (forYouSelected) forYouListState else listState)
    LaunchedEffect(currentTab.tabKey()) {
        repeat(2) { withFrameNanos { } }
        snapshotFlow { tabSwipe.committing }.first { !it }
        if (shownListState.layoutInfo.showsHeaderPadding(headerFullHeightPx.floatValue)) headerBehavior.reveal()
    }
    val headerPresence = animateFloatAsState(
        targetValue = if (headerScrolled) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "header-scroll-presence",
    )
    val headerCanvas = MaterialTheme.colorScheme.background
    // Natural height of the brand row, written in layout and read in draw: the overlay keeps
    // the canvas solid down to the brand row's bottom and fades it out below.
    val headerBrandHeightPx = remember { mutableIntStateOf(0) }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(headerBehavior.nestedScroll),
        topBar = {
            // Only the pinned zone-1 status strip lives in the Scaffold slot now, so the body
            // padding it produces is a CONSTANT (status-bar height) — nothing here shrinks on scroll.
            // The collapsing zone-2 (brand row over folder tabs) is rendered as an overlay at the top
            // of the body (see `CollapsingHeaderOverlay` below); reclaiming its space via the list's
            // constant top `contentPadding` instead of a shrinking Scaffold slot is what lets the
            // header NOT consume scroll (overlay model — see [headerBehavior] above).
            // Solid canvas under the status-bar icons, plus a short tail below it once the
            // overlay has slid away, so posts dissolve under the status bar instead of ending
            // at a hard edge. The slot draws over the body, so the tail would veil the brand
            // row while the overlay is out: it scales with how far the header is collapsed,
            // and with [headerPresence] so nothing is veiled at rest. Read in the draw phase.
            Spacer(modifier = Modifier
                .fillMaxWidth()
                .windowInsetsTopHeight(WindowInsets.statusBars)
                .drawBehind { drawRect(headerCanvas) }
                .scrollEdgeFade(
                    canvas = headerCanvas,
                    tail = STATUS_STRIP_TAIL,
                    presence = {
                        val full = headerFullHeightPx.floatValue
                        val collapsed = if (full <= 0f) 0f else (-headerOffsetPx.floatValue / full).coerceIn(0f, 1f)
                        collapsed * headerPresence.value
                    },
                    solidHeight = { it.height },
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        // Constant top inset for the collapsing zone-2 overlay: its measured full height once known,
        // else a per-state estimate so the very first cold-start frame paints content below the bar
        // instead of under it (the screen's no-flash-on-first-paint contract). Brand row ≈ 48dp (a 48dp
        // icon button), rounded up to 56dp; the folder-tab island adds 56dp when shown (a 48dp pill
        // plus 8dp of gaps). Overestimating only leaves a gap for one frame; underestimating would
        // paint the first post under the bar.
        val headerOverlayHeightDp = if (headerFullHeightPx.floatValue > 0f) {
            with(density) { headerFullHeightPx.floatValue.toDp() }
        } else if (showFolderBar) {
            112.dp
        } else {
            56.dp
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding()),
        ) {
            // M3 Expressive pull-to-refresh: the default indicator slot is the
            // 1.4 circular spinner; `PullToRefreshDefaults.LoadingIndicator()` is
            // the 1.5 expressive variant that morphs through the same polygon
            // cycle as the inline `LoadingIndicator` (Circle → SoftBurst →
            // Cookie9 → Pill → Sunny). Single visual idiom for "system loading"
            // across pull-to-refresh, auth submit, comments thread load, and
            // settings clear-cache.
            val pullState = androidx.compose.material3.pulltorefresh.rememberPullToRefreshState()
            // The pull gesture itself is invisible to accessibility services — TalkBack
            // users have no way to trigger a drag. Exposing the same `onRefresh` body as
            // a custom action surfaces "Refresh feed" in the TalkBack action menu.
            val refreshActionLabel = stringResource(R.string.feed_refresh_action)
            // One pull container for both lists: under For you it asks the server for a fresh
            // ranking instead of refreshing the feed, so the indicator and its header offset
            // stay the feed's (no nested pull-to-refresh).
            val forYouRefreshing = forYouSelected && (forYouState as? dev.lyo.hortay.data.newsfeed.ForYouState.Ready)?.refreshing == true
            val pullRefreshing = if (forYouSelected) forYouRefreshing else refreshing
            val onPullRefresh: () -> Unit = remember(vm, newsfeed, forYouSelected) {
                val repo = newsfeed
                if (forYouSelected && repo != null) {
                    { repo.load(refresh = true) }
                } else {
                    vm::refresh
                }
            }
            PullToRefreshBox(
                isRefreshing = pullRefreshing,
                onRefresh = onPullRefresh,
                state = pullState,
                modifier = Modifier
                    .fillMaxSize()
                    .semantics {
                        customActions = listOf(
                            CustomAccessibilityAction(label = refreshActionLabel) {
                                onPullRefresh()
                                true
                            },
                        )
                    },
                indicator = {
                    // Custom expressive indicator (I1) — morphs through
                    // [HortayExpressive.LoadingPolygons] with a threshold-crossed
                    // haptic tick. Sits below the collapsing header overlay (the body
                    // no longer pads down by the header — only the status strip — so
                    // without this the indicator would land behind the bar). PTR fires
                    // at the top where the bar is shown, so offsetting by its full
                    // height is correct.
                    FeedPullToRefreshIndicator(
                        state = pullState,
                        isRefreshing = pullRefreshing,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = headerOverlayHeightDp),
                    )
                },
            ) {
                // Swipe between the strip's tabs, the screen following the finger.
                FeedTabSwipe(
                    state = tabSwipe,
                    enabled = showFolderBar && !coveredByOverlay && currentTabIndex >= 0 && tabOrder.size > 1,
                    currentKey = currentTab.tabKey(),
                    previousKey = tabOrder.getOrNull(currentTabIndex - 1)?.takeIf { currentTabIndex > 0 }?.tabKey(),
                    nextKey = tabOrder.getOrNull(currentTabIndex + 1)?.takeIf { currentTabIndex >= 0 }?.tabKey(),
                    onSwitch = { toNext ->
                        tabOrder.getOrNull(currentTabIndex + if (toNext) 1 else -1)?.let(applyTab)
                    },
                    isScrolling = {
                        if (forYouSelected) forYouListState.isScrollInProgress else listState.isScrollInProgress
                    },
                    modifier = Modifier.fillMaxSize(),
                ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        // Posts, skeleton and empty state keep clear of a landscape navigation
                        // bar or display cutout; the Scaffold above passes no side insets.
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                ) {
                    // Folder tabs now live in the single-row header (topBar slot) next to the brand,
                    // so the body is just the feed render gate.
                    // Render gate. The latched [TimelineUiState] is the single source
                    // of truth for what gets mounted:
                    //   • Loading → [SkeletonFeed]: refresh in flight on an empty
                    //     feed, OR reverse-feed items present but cursors not yet
                    //     landed. The LazyColumn is intentionally NOT mounted so
                    //     no transient "wrong sort" / "wrong row at index 0" frame
                    //     can leak.
                    //   • Empty → [FeedEmptyState]: refresh finished and there is
                    //     nothing to show; it names the reason (Saved empty, every
                    //     channel hidden, word filter, tab / archive scope, nothing
                    //     loaded, no channels) and offers that reason's next step.
                    //   • Ready → [TimelineFeedColumn]: items non-empty, [listState]
                    //     was constructed with `LazyListState(initialIndex, 0)` so
                    //     first paint lands at the correct row in one frame. The
                    //     scroll-gate / prefetch / centered-key / boundary-key
                    //     scaffolding sits inside this branch so observers don't
                    //     attach to a column that isn't mounted.
                    val forYouRepo = newsfeed
                    if (forYouSelected && forYouRepo != null && forYouState != null) {
                        SideEffect { tabSwipe.heldListOrder = null }
                        ForYouColumn(
                            state = forYouState,
                            listState = forYouListState,
                            interactions = forYouInteractions,
                            settings = settings,
                            active = !coveredByOverlay,
                            topPadding = headerOverlayHeightDp + 8.dp,
                            bottomPadding = contentPadding.calculateBottomPadding(),
                            onLoad = forYouCallbacks.onLoad,
                            onRetry = forYouCallbacks.onRetry,
                            onOpenTopics = forYouCallbacks.onOpenTopics,
                            onViewed = forYouCallbacks.onViewed,
                            onTapRevisions = forYouCallbacks.onTapRevisions,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else when (val state = latchedUiState) {
                        // Both non-list states sit in [PullableFill] so a pull reaches the
                        // pull-to-refresh container — a static column sent it nothing.
                        TimelineUiState.Loading -> {
                            // Not a frame [tabSwipe] may hold (see the Ready branch).
                            SideEffect { tabSwipe.heldListOrder = null }
                            PullableFill { SkeletonFeed(modifier = Modifier.fillMaxSize()) }
                        }
                        // The latch commits a new candidate one frame late (see
                        // [rememberLatchedTimelineUiState]); on that frame posts that just
                        // arrived would be read against an empty tab and named a wrong
                        // reason, so a latched Empty whose candidate moved on draws the
                        // skeleton instead.
                        TimelineUiState.Empty -> if (candidateUiState != TimelineUiState.Empty) {
                            SideEffect { tabSwipe.heldListOrder = null }
                            PullableFill { SkeletonFeed(modifier = Modifier.fillMaxSize()) }
                        } else {
                            SideEffect { tabSwipe.heldListOrder = null }
                            PullableFill {
                                FeedEmptyState(
                                    feed = feed,
                                    tdlibRepo = tdlibRepo,
                                    ignoredChannels = ignoredChannels,
                                    showOnlyBookmarked = showOnlyBookmarked,
                                    scopeIsAll = scope_filter == FilterScope.All,
                                    posts = posts,
                                    pendingNew = pendingNew,
                                    scopePredicate = scopePredicate,
                                    feedExcludedKeys = feedExcludedKeys,
                                    syncDone = syncDone,
                                    guestMode = guestMode,
                                    onAddChannel = onAddChannel,
                                    onShowAllScope = {
                                        selectedFolderId = null
                                        archiveSelected = false
                                        forYouSelectedSaved = false
                                    },
                                    onOpenArchive = {
                                        selectedFolderId = null
                                        archiveSelected = true
                                        forYouSelectedSaved = false
                                    },
                                    onRetry = vm::refresh,
                                    onShowHiddenChannels = onShowHiddenChannels,
                                    onOpenChannel = remember { { chatId: Long -> onChannelOpenState.value(chatId, null) } },
                                )
                            }
                        }
                        is TimelineUiState.Ready -> {
                        // Scroll gate: while the LazyColumn is mid-scroll (drag, fling,
                        // animateScrollToItem) media composables defer their ensure() so
                        // we don't saturate TDLib's 4-slot pool with intermediate posts
                        // that are about to scroll past anyway. Flips to "open" the moment
                        // scroll settles, at which point the genuinely-visible posts
                        // burst-ensure in one frame. Telegram-Android's RecyclerView uses
                        // SCROLL_STATE_IDLE for the same purpose.
                        val scrollGate = remember(listState) {
                            derivedStateOf { !listState.isScrollInProgress }
                        }

                        // Eager prefetch: while the user reads what's on screen, warm
                        // the next [PREFETCH_AHEAD] posts' posters at
                        // [DownloadPriority.Prefetch] (8). Visible posts self-ensure at
                        // [DownloadPriority.VisibleMedia] (16) via [rememberMediaBinding] —
                        // the priority gap between the lanes is what makes TDLib's
                        // priority-aware scheduler serve visible first regardless of
                        // [Levin's LIFO same-priority rule](https://github.com/tdlib/td/issues/786).
                        // Gated on scroll-settled (prefetchAnchor=null while scrolling)
                        // so we don't fire ensure() while the user is mid-fling — that
                        // would saturate TDLib's per-DC pool with cards about to scroll
                        // past the cancel-debounce window anyway.
                        val cache = LocalMediaCache.current
                        val prefetchAnchor by remember(listState) {
                            derivedStateOf {
                                if (listState.isScrollInProgress) null
                                else listState.firstVisibleItemIndex
                            }
                        }
                        // Keyed on the anchor only — keyed on [feedItems] too, every view /
                        // reaction tick restarted it and re-issued the same ensure() calls.
                        // [prefetchWindow] re-emits only when the rows ahead really change.
                        val prefetchRowsState = rememberUpdatedState(feedItems)
                        LaunchedEffect(prefetchAnchor) {
                            val firstVisible = prefetchAnchor ?: return@LaunchedEffect
                            prefetchWindow(prefetchRowsState, firstVisible, PREFETCH_AHEAD).collect { window ->
                                for ((offset, item) in window.withIndex()) {
                                    val idx = firstVisible + 1 + offset
                                    // All prefetch at [DownloadPriority.Prefetch]. Visible posts
                                    // already self-ensure at [DownloadPriority.VisibleMedia] via
                                    // [rememberMediaBinding], so promoting prefetched neighbours
                                    // to the same lane just adds LIFO contention against what
                                    // the user is actively staring at — the very thing the
                                    // logcat audit (PREFETCH_AHEAD=4 era) caught as multi-second
                                    // bytes=0 stalls on user-facing files. Per Levin
                                    // (tdlib/td#2179): "the most recently seen file will be
                                    // downloaded first" — at the same priority that means our
                                    // newest prefetch jumps the queue ahead of the post on
                                    // screen. The fix is priority *separation*, not bump:
                                    // visible files own lane 16, prefetch owns lane 8, TDLib's
                                    // priority-aware scheduler then serves visible first
                                    // regardless of LIFO ordering inside each lane.
                                    for (post in item.posts()) {
                                        // Deleted-post tombstone: the message is gone server-side
                                        // and its media can't be re-fetched (tdlib/td#3493), so
                                        // prefetching its files only spins doomed downloads through
                                        // the reducer ahead of live posts. The card renders
                                        // observe-only via [LocalMediaPassive]; skip it here too.
                                        if (post.isDeleted) continue
                                        if (cache.allowsPosterPrefetch()) {
                                            for (fileId in post.content.posterFileIds()) {
                                                cache.ensure(fileId, DownloadPriority.Prefetch)
                                            }
                                        }
                                        // Inline-playable media (short videos, GIF animations) get the
                                        // playback file pre-warmed too, but ONLY for the immediate next
                                        // slot. Beyond +1 we'd burn megabytes speculating on posts the
                                        // user may never reach (a 30 s autoplay video is already ~5 MB).
                                        // Posters stay cheap to prefetch farther, since they're tens of
                                        // KB; playback is the heavyweight step we cap tightly.
                                        if (idx == firstVisible + 1 && cache.allowsPlaybackPrefetch()) {
                                            for (fileId in post.content.playbackFileIds()) {
                                                cache.ensure(fileId, DownloadPriority.Prefetch)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Viewport-centre key: the item whose centre is closest to
                        // the visible viewport centre. Each item composes its own
                        // [LocalIsCenteredItem] = (this.key == centeredItemKey),
                        // which [rememberMediaBinding] reads to promote
                        // [DownloadPriority.VisibleMedia] callers to
                        // [DownloadPriority.VisibleCenter] for the dominant card.
                        // On a tight TDLib pool (mobile/roaming, ~4 active slots
                        // per [tdlib/td#786](https://github.com/tdlib/td/issues/786))
                        // this guarantees the user-staring card always grabs a
                        // slot first regardless of LIFO ordering inside lane 16.
                        // `derivedStateOf` skips recomposition when the centre
                        // hasn't actually changed across snapshot reads.
                        // Kept as a [State] (not unwrapped via `by`) so the read
                        // of the centre-key value happens INSIDE each item's
                        // per-item `derivedStateOf { state.value == myKey }`
                        // rather than at the items() lambda level. Reading
                        // `.value` directly here would mark this whole branch
                        // as a centre-key reader, invalidating the entire
                        // CompositionLocalProvider subtree on every fling.
                        val centeredItemKeyState: androidx.compose.runtime.State<Any?> =
                            remember(listState) {
                                derivedStateOf {
                                    val info = listState.layoutInfo
                                    val visible = info.visibleItemsInfo
                                    if (visible.isEmpty()) return@derivedStateOf null
                                    val viewportCenter =
                                        (info.viewportStartOffset + info.viewportEndOffset) / 2
                                    visible.minByOrNull { item ->
                                        val itemCenter = item.offset + item.size / 2
                                        kotlin.math.abs(itemCenter - viewportCenter)
                                    }?.key
                                }
                            }

                        // Snap-fling: when [snapScroll] is enabled, route flings through
                        // [rememberFeedSnapFlingBehavior]. The stock
                        // `rememberSnapFlingBehavior(snapPosition = Start)` is the Reels
                        // idiom — great for fixed-height paginators, hostile to a feed
                        // with mixed-height posts (long posts can't be read mid-way;
                        // gentle flings snap back instead of advancing). Our wrapper
                        // does the discrete-swipe / paginator model: one post per fling
                        // in the gesture direction, a page at a time inside a tall post,
                        // and a free decay-fling below the velocity floor. Reference:
                        // Instagram's main feed (not Reels), Twitter and Telegram
                        // channels all skip snap entirely on mixed-height feeds for
                        // exactly these reasons.
                        val flingBehavior = if (snapScroll) {
                            rememberFeedSnapFlingBehavior(lazyListState = listState)
                        } else {
                            ScrollableDefaults.flingBehavior()
                        }

                        // The read→unread divider is now a real [FeedItem.Boundary]
                        // row inserted by [withBoundary] at the feedItems build site
                        // (see above). The LazyColumn renders it directly via
                        // [TimelineFeedColumn]; no derived key lookup is needed here.
                        //
                        // Cold-entry top-align reveal (reverseLayout only). LazyListState
                        // mounts seeded at `state.initialIndex` with scrollOffset = 0,
                        // which under reverseLayout glues the target item's BOTTOM to
                        // the viewport bottom — the divider + unread queue would be
                        // stranded off-screen below. The reveal waits one layout pass
                        // for the target row to measure, then one instant measured-delta
                        // ([topAlignDelta]) reposition lands it at the viewport
                        // top with no wrong-frame flash; the SkeletonFeed cover stays
                        // painted on top until the reveal flips true.
                        //
                        // Skipped in Newest mode (forward layout's scrollOffset = 0
                        // already top-aligns) and on drill-out/drill-in restore
                        // (routeKey unchanged → revealed flag preserved across re-mount).
                        val boundaryRevealed = rememberBoundaryReveal(
                            listState = listState,
                            boundaryIndex = state.initialIndex,
                            // A list restored at the reader's saved position (a tab they come
                            // back to) is not a cold entry: the boundary row is usually off
                            // screen, so waiting for it held the skeleton for the whole
                            // timeout on every return to a tab.
                            enabled = feedOrder.reverseLayout && !listRestoredForRoute,
                            routeKey = routeKey,
                        )

                        CompositionLocalProvider(LocalScrollGate provides scrollGate) {
                            // The reverse-feed cold-start gate is now upstream:
                            // [buildTimelineUiState] returns Loading in
                            // OldestUnreadFirst until [cursorsLanded] flips true,
                            // so we never reach this branch with cursors absent.
                            // First paint of [TimelineFeedColumn] lands at the
                            // [Ready.initialIndex] row in one frame — no
                            // animate-through, no transient wrong-order frame.
                            // In-place "Show more" state, hoisted above the rows (a row is disposed
                            // when it scrolls away) and keyed by row key; see [FeedExpansion].
                            val expansion = rememberFeedExpansion(listState)
                            val rowContext = rememberFeedRowContext(
                                view = feedView.view,
                                actions = rowActions,
                                interactions = interactions,
                                expansion = expansion,
                                centeredItemKey = centeredItemKeyState,
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .feedPinchToSwitch(feedView.pinchEnabled, feedView.view, feedView.switchTo),
                            ) {
                                CompositionLocalProvider(LocalFeedAnnotations provides feedAnnotations) {
                                TimelineFeedColumn(
                                    state = listState,
                                    flingBehavior = flingBehavior,
                                    reverseLayout = feedOrder.reverseLayout,
                                    // Constant top inset reserving the collapsing header-overlay's
                                    // full height (+ the 8dp gap the feed always had). This is what
                                    // the overlay model trades the shrinking Scaffold slot for: the
                                    // reserved space lives in the scrollable list, so it scrolls off
                                    // as the bar hides — no gap, and the bar consumes no scroll.
                                    topPadding = headerOverlayHeightDp + 8.dp,
                                    bottomPadding = contentPadding.calculateBottomPadding(),
                                    feedItems = state.items,
                                    highlightedPostKey = highlightedPostKey,
                                    rowContext = rowContext,
                                    onTapRevisions = { post ->
                                        if (archiveRepository != null) revisionsForPost = post
                                    },
                                    dissolve = dissolve,
                                    modifier = Modifier.fillMaxSize(),
                                    leadingContent = awayCard,
                                )
                                }
                                if (!boundaryRevealed) {
                                    SkeletonFeed(modifier = Modifier.fillMaxSize())
                                }
                                // A tab switch lands here too: the swipe container keeps the
                                // previous frame on screen until the reveal is done, so the
                                // skeleton above only ever shows on a cold start. Only when that
                                // previous frame was this list, revealed, in the same order: on a
                                // cold start the last frame is the Loading skeleton, whose nodes
                                // are already disposed — holding its recording left a blank feed
                                // with only the unread divider showing ([FeedTabSwipeState.holdFrame]).
                                SideEffect {
                                    if (boundaryRevealed) {
                                        tabSwipe.holdFrame = false
                                        tabSwipe.heldListOrder = feedOrder
                                    } else {
                                        tabSwipe.holdFrame = tabSwipe.heldListOrder == feedOrder
                                    }
                                }
                                DisposableEffect(Unit) { onDispose { tabSwipe.holdFrame = false } }
                                FeedViewOverlays(
                                    controller = feedView,
                                    swipesEnabled = rowSwipesEnabled,
                                    topInset = headerOverlayHeightDp + 8.dp,
                                )
                            }
                        }
                        }
                    }
                }
                }
            }

            // Floating feed cluster — [FeedFloatingControl] owns BOTH anchors in one
            // full-width slot: the arrivals ALERT (former NewPostsPill) centred, the
            // ambient "next unread" button in the trailing
            // corner one row below it, so they can never collide near the navbar AND
            // the unread button never changes identity or position under the finger
            // (see the control's KDoc for the iteration history). Both former
            // behaviours survive EXACTLY. See ARCHITECTURE.md → Load-bearing
            // "Arrivals commit only via NewPostsPill": no edge-based auto-accept; the
            // arrivals tap is the only commit path and [awaitRowsCommitted] (in
            // [onArrivalsTap]) is the sequencer — key-based, so an arrival that folds
            // into an existing row still commits promptly.
            //
            // Mode-dependent placement / direction:
            //   - Newest: TopCenter, ↑ glyph — fresh content lives above; there is
            //     no "unread queue" concept, so only the arrivals state is reachable.
            //   - OldestUnreadFirst: BottomCenter, ↓ glyph — arrivals sit at the END
            //     of the unread queue (asc by date), and the unread queue lives below
            //     the boundary.
            val pillAtTop = feedOrder != dev.lyo.hortay.data.FeedOrder.OldestUnreadFirst
            // Clear of the canvas fade drawn over the feed below the header ([HEADER_FADE_TAIL])
            // or, once the header has slid away, below the status strip ([STATUS_STRIP_TAIL]).
            val pillTopPadding = headerOverlayHeightDp + if (showFolderBar) STATUS_STRIP_TAIL else HEADER_FADE_TAIL
            val pillBottomPadding = contentPadding.calculateBottomPadding() + 16.dp
            val pillSpatial = MaterialTheme.motionScheme.defaultSpatialSpec<androidx.compose.ui.unit.IntOffset>()
            val pillEffects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()

            // Live remaining-unread count (OldestUnreadFirst only) — drives the
            // collapsed state. Same recency floor the jump target uses so the count
            // reflects exactly what the collapsed tap will navigate to.
            // Counts what the reader still has to see: a row and its forward copies as one,
            // plus every unread series member folded under a kept row — so a feed whose
            // unread posts are all folded doesn't claim "0 unread". A story row's hidden
            // reports count only while its own post is unread ([rowNavigationUnreadCount]),
            // the same rule the tap's target scan uses, so the badge reaches 0 with it.
            val unreadRemaining by remember(visiblePosts, clustered.annotations, feedOrder, recencyCutoffMs) {
                derivedStateOf {
                    if (feedOrder != dev.lyo.hortay.data.FeedOrder.OldestUnreadFirst) 0
                    else {
                        val annotations = clustered.annotations
                        visiblePosts.sumOf {
                            // Skip the key build on every cursor tick when nothing is folded.
                            val annotation = if (annotations.isEmpty()) null else annotations[it.feedKey()]
                            rowNavigationUnreadCount(it, annotation, recencyCutoffMs) { c -> cursorHolder[c] }
                        }
                    }
                }
            }

            // Both halves wait for the feed itself: over the cold-start skeleton a "↓ N"
            // counted posts the reader can't see yet and its tap had nothing to land on.
            // Hidden under For you too: its list has no unread queue or arrivals.
            val feedShown = latchedUiState is TimelineUiState.Ready && !forYouSelected
            val arrivalsActive = feedShown && !showOnlyBookmarked &&
                !refreshing && scopedPendingNew.isNotEmpty()
            // Collapsed unread only matters in OldestUnreadFirst (Newest has no queue).
            val unreadActive = feedShown && !pillAtTop && !showOnlyBookmarked && unreadRemaining > 0
            val controlVisible = arrivalsActive || unreadActive
            // Arrivals count fed to the control: 0 hides the arrivals pill. Hidden
            // during refresh (PTR runs vm.acceptPending() itself and would
            // double-commit).
            val controlPendingCount = if (arrivalsActive) scopedPendingNew.size else 0

            // Arrivals-commit body — the former NewPostsPill onClick, with the commit wait
            // made key-based for feed grouping (see [awaitRowsCommitted]).
            val onArrivalsTap: () -> Unit = onArrivalsTap@{
                // Ack only scope-visible pending; archive / other-folder pending stays
                // unread for those tabs. Scroll target lands the user at the OLDEST of
                // the just-accepted posts so the new batch reads forward in time —
                // canonical chat-app "New messages" jump. Data is descending
                // (newest = index 0), so the oldest arrival is the HIGHEST-index acked
                // row = indexOfLast. In Newest the home target IS index 0 = newest.
                val ackedKeys = scopedPendingNew.map { it.chatId to it.id }
                // Row keys of the accepted posts. With feed grouping on, an arrival can fold
                // into an existing row (it joins a series burst, or it is another channel's
                // copy of a forward already shown), so the row count does NOT necessarily
                // grow — the old "wait for totalItemsCount to grow" stalled its full timeout
                // and then scrolled to and highlighted an unrelated post. Instead wait until
                // every accepted post that reached the clustering is present in the column,
                // either as its own row or as the kept row that swallowed it.
                val acceptedRowKeys = scopedPendingNew.mapTo(HashSet()) { it.feedKey() }
                vm.acceptIds(ackedKeys)
                scope.launch {
                    val items = listState.awaitRowsCommitted(renderedItemsState) { rendered ->
                        val clustering = clusteredState.value
                        val visibleKeys = clustering.posts.mapTo(HashSet()) { it.feedKey() }
                        // Accepted posts the clustering has seen; one filtered out of the
                        // feed altogether (service message, expired media) never shows up.
                        val committed = acceptedRowKeys.filter { it in visibleKeys || it in clustering.keptKeyOf }
                        if (committed.isEmpty()) return@awaitRowsCommitted false
                        // The latched column list trails the source list by a frame.
                        if (rendered.size != feedItemsState.value.size) return@awaitRowsCommitted false
                        val renderedKeys = rendered.mapTo(HashSet()) { it.key }
                        committed.all { clustering.resolveKey(it) in renderedKeys }
                    }
                    val clustering = clusteredState.value
                    val targetKeys = acceptedRowKeys.mapTo(HashSet()) { clustering.resolveKey(it) }
                    val target = when (feedOrder) {
                        dev.lyo.hortay.data.FeedOrder.Newest -> homeScrollIndexState.intValue
                        dev.lyo.hortay.data.FeedOrder.OldestUnreadFirst -> {
                            val oldestNew = items.indexOfLast { it.key in targetKeys }
                            if (oldestNew >= 0) oldestNew
                            // Fallback: arrivals cluster at index 0 (newest) under the
                            // descending data model.
                            else 0
                        }
                    }
                    // Newest lands on the top of the list, whose padding is the header's height:
                    // bring a hidden header back over it, or an empty strip is left there.
                    if (pillAtTop) headerBehavior.reveal()
                    listState.smartScrollTo(target)
                    // Pulse on the landing post — matches the divider-anchored jump path.
                    val destinationPost = items
                        .getOrNull(target)?.posts()?.firstOrNull()
                    if (destinationPost != null) {
                        highlightedPostKey = destinationPost.chatId to destinationPost.id
                    }
                }
            }

            // "Next unread" body, made row-level
            // for feed grouping (a kept row stands for the posts [clusterFeed] folded).
            val onUnreadTap: () -> Unit = onUnreadTap@{
                // Jump to the LIVE oldest-unread post, top-aligned so reading starts
                // at its top, with a brief highlight. The target is the live
                // read→unread boundary (the divider's frozen anchor does NOT move as
                // you read, so jumping to it lands you back on an already-read post).
                // Read [feedItemsState] live so a refresh / arrival between composition
                // and the click can't index a stale list.
                //
                // One tap = one step. When you're already parked on the oldest unread
                // and tap again, that's a deliberate "I'm done, next": ack the post
                // you're leaving and resolve the jump against the post-ack cursor, so
                // the tap lands on the NEXT unread rather than re-landing on the row
                // you're already on. When you're NOT parked on it (you scrolled away),
                // the tap just navigates back to the oldest unread to continue reading.
                //
                // Why this is race-free: [PostsRepository.viewMessages] advances the
                // local read cursor optimistically, so the ack moves the cursor on the
                // same tap and the post-ack scan below sees the advance immediately.
                //
                // Folded rows: a kept row is unread while any post it stands for is
                // ([rowHasUnread]). Leaving it acks the post and its hidden forward copies
                // (same content) but NOT its folded series members — the reader has not
                // seen them. If any of those is still unread, the step EXPANDS the series
                // and lands on its oldest unread member instead; without that, the row
                // would stay the target and every tap would re-land on it. A story row's
                // hidden reports are never acked here (acking one moves that channel's whole
                // cursor); they stop counting for navigation once the row's own post is read
                // ([rowNeedsVisit]), so leaving the row is enough to move past it for good.
                val items = feedItemsState.value
                val clustering = clusteredState.value
                val current = homeScrollIndexState.intValue
                // "Parked on the target" = the boundary row is the post under the gaze
                // (greatest visible area), the same dominant-visible rule the focus
                // tracker uses. Direction-agnostic: in OldestUnreadFirst the feed is
                // reverseLayout over descending data, so the boundary (high index =
                // oldest unread) sits at the visual TOP and `firstVisibleItemIndex`
                // (the visual BOTTOM in reverseLayout) would never match it.
                val parkedOnTarget = listState.layoutInfo.let { layout ->
                    layout.visibleItemsInfo.maxByOrNull { item ->
                        val itemEnd = item.offset + item.size
                        val cs = maxOf(item.offset, layout.viewportStartOffset)
                        val ce = minOf(itemEnd, layout.viewportEndOffset)
                        (ce - cs).coerceAtLeast(0)
                    }?.index == current
                }
                val leavingRow = (items.getOrNull(current) as? FeedItem.Post)?.takeIf { parkedOnTarget }
                val leavingAnnotation = leavingRow?.let { clustering.annotations[it.key] }
                val leaving = leavingRow?.post
                    ?.takeIf { rowNeedsVisit(it, leavingAnnotation) { c -> cursorHolder[c] } }
                // When skipping, ack the post we're leaving and remember each chat + id
                // we advanced, so the scan below can simulate that advance locally —
                // the optimistic cursor put reaches [cursorHolder] a frame later via the
                // off-main diff, so reading it back synchronously here would still see
                // the pre-ack value.
                val simulated = HashMap<Long, Long>()
                fun advance(post: TimelinePost) {
                    val to = post.albumMessageIds.maxOrNull() ?: post.id
                    simulated[post.chatId] = maxOf(simulated[post.chatId] ?: 0L, to)
                }
                if (leaving != null) {
                    markPostReadState.value(leaving)
                    advance(leaving)
                    leavingRow?.let { clustering.ackCompanions[it.key] }?.forEach(::advance)
                }
                val cursorOf: (Long) -> Long? = { chat ->
                    val live = cursorHolder[chat]
                    val sim = simulated[chat]
                    if (sim == null) live else maxOf(live ?: 0L, sim)
                }
                val expandKeys = leavingAnnotation
                    ?.takeIf { leaving != null }
                    ?.takeIf { a -> a.seriesFolded.any { it.isUnreadAt(cursorOf(it.chatId)) } }
                    ?.seriesMemberKeys
                    ?.takeIf { it.isNotEmpty() }
                if (expandKeys != null) vm.expandSeries(expandKeys)
                scope.launch {
                    // Same boundary scan as [homeScrollTarget]; with nothing acked (not
                    // parked, or already read) it resolves to `current` verbatim.
                    var rows = items
                    var annotations = clustering.annotations
                    if (expandKeys != null) {
                        rows = listState.awaitRowsCommitted(renderedItemsState) { rendered ->
                            val keys = rendered.mapTo(HashSet()) { it.key }
                            expandKeys.all { it in keys }
                        }
                        annotations = clusteredState.value.annotations
                    }
                    val target = rows.indexOfLast { row ->
                        val p = (row as? FeedItem.Post)?.post ?: return@indexOfLast false
                        rowNeedsVisit(p, annotations[row.key], recencyCutoffMs, cursorOf)
                    }.let { if (it >= 0) it else 0 }
                    val landed = rows.getOrNull(target)?.posts()?.firstOrNull()
                    if (target > 0) {
                        listState.scrollToBoundary(rowIndex = target, animated = true)
                    } else {
                        // Caught up (target == 0): land on newest by its natural
                        // reverseLayout position, no top-align.
                        listState.smartScrollTo(target)
                    }
                    landed?.let { highlightedPostKey = it.chatId to it.id }
                }
            }

            // "Mark all read" — a long press on the "↓ N" half. Covers every channel of the
            // tab (the scope-filtered pool, so posts folded into a story row from another
            // channel count too). Runs in the session scope: signed in, the acks trickle out
            // to Telegram over a few seconds and must survive a tab switch, not a logout; they
            // can't be taken back, so the press asks first, as Channels → Mark all as read does. Guest
            // mode moves local cursors in one transaction and returns an undo, so its message
            // waits for that (milliseconds) and offers Undo ([FeedSource.markAllRead]).
            val markAllBus = LocalUserMessageBus.current
            val runScope = (context.applicationContext as? dev.lyo.hortay.HortayApp)?.graph?.session?.scope ?: scope
            val allReadText = stringResource(R.string.feed_all_read)
            val allReadUndo = stringResource(R.string.action_undo)
            var markTabReadAsked by remember { mutableStateOf(false) }
            val onUnreadLongPress: () -> Unit = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                if (guestMode) {
                    val chatIds = filteredPosts.mapTo(HashSet()) { it.chatId }
                    runScope.launch {
                        val undo = feed.markAllRead(chatIds)
                        markAllBus?.post(
                            text = allReadText,
                            severity = UserMessageBus.Severity.Info,
                            action = undo?.let { restore ->
                                UserMessageBus.Action.Undo(allReadUndo) { runScope.launch { restore() } }
                            },
                        )
                    }
                } else {
                    markTabReadAsked = true
                }
            }
            if (markTabReadAsked) {
                AlertDialog(
                    onDismissRequest = { markTabReadAsked = false },
                    title = { Text(stringResource(R.string.channels_mark_all_read)) },
                    text = { Text(stringResource(R.string.feed_mark_tab_read_confirm)) },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                markTabReadAsked = false
                                val chatIds = filteredPosts.mapTo(HashSet()) { it.chatId }
                                runScope.launch { feed.markAllRead(chatIds) }
                                markAllBus?.post(text = allReadText, severity = UserMessageBus.Severity.Info)
                            },
                        ) { Text(stringResource(R.string.channels_mark_all_read_action)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { markTabReadAsked = false }) { Text(stringResource(R.string.action_cancel)) }
                    },
                )
            }

            AnimatedVisibility(
                visible = controlVisible,
                // Slide from the same edge the control is anchored to — top slides
                // DOWN from above (-it), bottom slides UP from below (+it).
                enter = (if (pillAtTop) {
                    slideInVertically(pillSpatial) { -it }
                } else {
                    slideInVertically(pillSpatial) { it }
                }) + fadeIn(pillEffects),
                exit = (if (pillAtTop) {
                    slideOutVertically(pillSpatial) { -it }
                } else {
                    slideOutVertically(pillSpatial) { it }
                }) + fadeOut(pillEffects),
                modifier = Modifier
                    // Newest: arrivals-only, centred under the header (fresh content
                    // lives above). OldestUnreadFirst: a full-width bottom slot — the
                    // control centres the arrivals pill and pins the unread button to
                    // the trailing corner, overlap-free (see FeedFloatingControl KDoc).
                    .align(if (pillAtTop) Alignment.TopCenter else Alignment.BottomCenter)
                    // Bottom-anchored cluster (OldestUnreadFirst) rides the collapsing
                    // nav-bar: it translates down by exactly the bottom inset the bar
                    // vacates so it rests 16.dp above the screen edge when the bar is
                    // hidden — or above the audio mini-player, which stays on screen
                    // ([LocalPinnedBottomChrome]) — and rises back in lockstep on scroll-up.
                    // The top control (Newest) rides the collapsing header the same way: its top
                    // padding is the header's FULL height, so without the header's own offset it
                    // hung a header's height down over the posts once the header had slid away.
                    .graphicsLayer {
                        val travel = (
                            contentPadding.calculateBottomPadding().toPx() -
                                (pinnedBottomChrome?.floatValue ?: 0f)
                            ).coerceAtLeast(0f)
                        translationY = if (pillAtTop) {
                            headerOffsetPx.floatValue
                        } else {
                            (navBarCollapse?.floatValue ?: 0f) * travel
                        }
                    }
                    // Keeps the trailing unread button clear of a landscape navigation bar
                    // or display cutout.
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .padding(
                        top = if (pillAtTop) pillTopPadding else 0.dp,
                        bottom = if (pillAtTop) 0.dp else pillBottomPadding + unreadPillExtraBottomPadding,
                        end = if (pillAtTop) 0.dp else 16.dp,
                        start = if (pillAtTop) 0.dp else 16.dp,
                    ),
            ) {
                FeedFloatingControl(
                    pendingCount = controlPendingCount,
                    unreadCount = if (unreadActive) unreadRemaining else 0,
                    arrowGlyph = if (pillAtTop) "arrow_upward" else "arrow_downward",
                    onArrivalsClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                        onArrivalsTap()
                    },
                    onUnreadClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                        onUnreadTap()
                    },
                    onUnreadLongClick = onUnreadLongPress,
                )
            }

            // Collapsing zone-2 header overlay (brand row over folder tabs), rendered LAST so it
            // draws on top of the feed — content scrolls UNDERNEATH it. Sits at the top of the body,
            // just below the pinned status strip. It slides up via the same [Modifier.layout] shrink
            // the old in-slot header used, but reading [headerOffsetPx] (non-consuming) instead of
            // Material's heightOffset. The list reserves this height as a constant top contentPadding
            // (which scrolls off), so shrinking the overlay reclaims no layout space — it only clips
            // the draw — and the header therefore costs the scroll nothing. See [headerBehavior].
            //
            // Chrome separation (see [headerPresence] above the Scaffold): the brand row sits on
            // the solid canvas wherever it currently is, and below it the canvas fades out —
            // across the folder tabs when they are shown, so the tab island floats over
            // dissolving posts, else over a [HEADER_FADE_TAIL] tail under the brand row. The
            // fade scales with [headerPresence]; at rest nothing lies under the header (the
            // list's top padding is its full height), so nothing is veiled. Draw only — the
            // slide-away collapse ([headerBehavior]) is untouched.
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .drawBehind {
                        // The brand row's bottom in this column's coordinates: the content is
                        // placed [headerOffsetPx] up while the header collapses.
                        val brandBottom = (headerBrandHeightPx.intValue + headerOffsetPx.floatValue)
                            .coerceIn(0f, size.height)
                        if (brandBottom > 0f) {
                            drawRect(headerCanvas, size = androidx.compose.ui.geometry.Size(size.width, brandBottom))
                        }
                    }
                    .scrollEdgeFade(
                        canvas = headerCanvas,
                        tail = if (showFolderBar) 0.dp else HEADER_FADE_TAIL,
                        presence = { headerPresence.value },
                        solidHeight = { headerBrandHeightPx.intValue + headerOffsetPx.floatValue },
                    ),
            ) {
                Column(
                    modifier = Modifier
                        // The tint runs edge to edge; the brand row and folder tabs keep
                        // clear of a landscape navigation bar or display cutout.
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                        .clipToBounds()
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints)
                            // Publish the FULL measured height on EVERY measure, not just the first.
                            // `placeable.height` is always the natural uncollapsed height — the offset
                            // below only shifts placement and the reported layout height, never the
                            // measure — so it is the right value to publish at any time. Seeding it
                            // once and freezing it stranded the collapse limit, the list's top
                            // contentPadding, and the nav-bar fraction at the brand-row-only height
                            // whenever the folder / archive tabs appeared AFTER the first frame: cold
                            // start populates `headerTabs` / `archivedChatIds` late, so the tabs then
                            // covered the top of the first post, the bar could only half-collapse, and
                            // the nav-bar hid fully while the bar was still half-shown. The `!=` guard
                            // keeps this from looping the recompose it triggers via the read in
                            // [headerOverlayHeightDp].
                            if (placeable.height > 0 &&
                                headerFullHeightPx.floatValue != placeable.height.toFloat()
                            ) {
                                headerFullHeightPx.floatValue = placeable.height.toFloat()
                            }
                            val offset = headerOffsetPx.floatValue.roundToInt()
                            val height = (placeable.height + offset).coerceAtLeast(0)
                            layout(placeable.width, height) { placeable.place(0, offset) }
                        },
                ) {
                    // Brand wordmark (whole row is the home / scroll-to-top tap target) + search.
                    // 16 dp at both ends: the buttons' island keeps that distance from the screen
                    // edge whether it is drawn or not, so nothing shifts when it fades in.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onSizeChanged { headerBrandHeightPx.intValue = it.height }
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                // Saved has no home / scroll-to-top action behind its title, so
                                // it is a heading there, not a button that does nothing.
                                .then(
                                    if (showOnlyBookmarked) {
                                        Modifier.semantics { heading() }
                                    } else {
                                        Modifier.clickable(role = Role.Button, onClick = onBrandTap)
                                    },
                                ),
                        ) {
                            if (showOnlyBookmarked) {
                                Text(
                                    text = stringResource(R.string.timeline_saved_tab),
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    maxLines = 1,
                                )
                            } else {
                                BrandRow()
                            }
                        }
                        val storyCount = storiesDigest?.stories?.size ?: 0
                        val openStories = onOpenStories
                        val openArchive = if (showOnlyBookmarked) onOpenArchive else null
                        val hasIslandButtons = onSearchClick != null || openArchive != null
                        // The stories button is a filled tonal button with its own container, so it
                        // stays outside the island, next to it.
                        if (storiesInFeed && storyCount > 0 && openStories != null) {
                            StoriesHeaderButton(count = storyCount, onClick = openStories)
                            if (hasIslandButtons) Spacer(Modifier.width(8.dp))
                        }
                        // The plain icon buttons share one capsule island that fades in once posts
                        // are under the header ([headerPresence], read in the layer / draw phase
                        // only); at rest they sit bare on the canvas. Not composed at all when
                        // there is no button, so no island wraps an empty slot. A 48 dp icon
                        // button already keeps its glyph 12 dp in, so one button makes a circle
                        // and two a pill.
                        if (hasIslandButtons) {
                            Row(
                                modifier = Modifier
                                    .islandSurface(
                                        container = islandContainerColor(),
                                        outline = MaterialTheme.colorScheme.outlineVariant,
                                        presence = { headerPresence.value },
                                    )
                                    // The capsule swallows taps aimed at posts scrolled under it.
                                    .pointerInput(Unit) {}
                                    .heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                onSearchClick?.let { handler ->
                                    IconButton(onClick = handler) {
                                        Symbol(
                                            name = "search",
                                            contentDescription = stringResource(R.string.web_search_action),
                                        )
                                    }
                                }
                                openArchive?.let { handler ->
                                    IconButton(onClick = handler) {
                                        Symbol(
                                            name = "history",
                                            contentDescription = stringResource(R.string.feed_saved_open_archive),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                        // The badge is a chip with its own container: outside the island too.
                        topBarBadge?.invoke()
                    }
                    // Folder tabs below the brand: one tab island that hugs its tabs from the
                    // start edge and scrolls them inside its pill when they don't fit.
                    if (showFolderBar) {
                        FoldersBar(
                            modifier = Modifier.fillMaxWidth(),
                            selected = if (forYouSelected) FilterScope.ForYou else scope_filter,
                            folders = headerTabs,
                            showArchive = archivedChatIds.isNotEmpty(),
                            showForYou = forYouAvailable,
                            onSelected = selectTab,
                            swipe = tabSwipe,
                        )
                    }
                }
            }
        }
    }

    // Revision sheet: shown when the user taps EditedChip on a post.
    val currentRevisionPost = revisionsForPost
    if (currentRevisionPost != null && archiveRepository != null) {
        // Remember the Flow per post: observeRevisions builds a fresh SQLDelight Flow on
        // every call, and collectAsState keys on the instance — un-remembered, each root
        // recomposition cancelled the collection and reset the sheet to empty.
        val revisionsFlow = androidx.compose.runtime.remember(currentRevisionPost.chatId, currentRevisionPost.id) {
            archiveRepository.observeRevisions(
                ChatRef.tdlib(currentRevisionPost.chatId),
                currentRevisionPost.id.toString(),
            )
        }
        val revisions by revisionsFlow.collectAsStateWithLifecycle(
            initialValue = null as kotlinx.collections.immutable.ImmutableList<dev.lyo.hortay.data.archive.PostSnapshot>?,
        )
        PostRevisionSheet(
            revisions = revisions,
            onDismiss = { revisionsForPost = null },
            onOpenInTelegram = {
                scope.launch {
                    PostActions.openInTelegram(context, channels, currentRevisionPost)
                }
            },
            mediaResolver = archiveMediaResolver,
        )
    }

}

/**
 * Canvas fade below the brand row when no folder tabs are shown (with tabs, the fade runs across
 * the tabs row instead).
 */
private val HEADER_FADE_TAIL = 16.dp

/**
 * Canvas fade below the status strip once the header has slid away, so posts dissolve under
 * the status bar instead of ending at a hard edge.
 */
private val STATUS_STRIP_TAIL = 12.dp

/**
 * How long the OldestUnreadFirst cold-start gate waits AFTER refresh has
 * settled for TDLib's first `UpdateChatReadInbox` burst to arrive before
 * giving up and rendering the feed anyway. Without this fallback, a brand-new
 * account (no chats ever opened → no cursors ever sent by TDLib) would hang
 * on the empty placeholder forever — the cursor map only seeds when
 * `lastReadInboxMessageId > 0` (see [PostsRepository.chatReadCursors]).
 *
 * 800 ms is the empirical 95th-percentile for cursor arrival on a real
 * cold start. If they're going to come at all they're already here by then;
 * if not, the user is almost certainly on a fresh account and we should
 * land them on the bottom of the asc-by-date feed (= newest) rather than
 * stall.
 */
private const val COLD_START_CURSOR_GRACE_MS = 800L

/**
 * Upper bound on how long the cold-start boundary picker waits for
 * [dev.lyo.hortay.data.FeedSource.initialSyncDone]. A warm-cache LoadChats drain
 * returns well inside this; a first sign-in on a slow link or an offline launch
 * falls through to the snapshot after it rather than sitting on a skeleton.
 */
private const val COLD_START_SYNC_MAX_WAIT_MS = 3_000L

/**
 * Upper bound on how long an empty feed shows the skeleton instead of the empty state
 * while [dev.lyo.hortay.data.FeedSource.initialSyncDone] is still false. A first sign-in
 * normally delivers its first post well inside this; an offline launch whose sync never
 * completes then shows the real empty state rather than an endless skeleton.
 */
private const val EMPTY_FEED_SYNC_MAX_WAIT_MS = 15_000L

/** How long the feed waits for the folder / archive it opens on before it shows what it has. */
private const val START_TAB_MAX_WAIT_MS = 5_000L

/**
 * Recency floor for cold-start landing in [dev.lyo.hortay.data.FeedOrder.OldestUnreadFirst].
 *
 * The aggregated feed across 100+ subscriptions can have a single dormant channel
 * whose only unread post is weeks old; in asc-by-date sort that post sits at the
 * top, and the naive `indexOfFirst { isUnread }` boundary picker strands the user
 * there ("I open the feed, it shows an old post"). With this floor, only unread
 * posts dated within the window pull the landing — older unread is still rendered
 * above the boundary so the user can scroll up to it, it just doesn't anchor the
 * cold-start view. If nothing unread qualifies, the picker falls through to the
 * caught-up landing (newest, at the bottom).
 *
 * 7 days covers "back from a long weekend" comfortably while filtering out
 * months-old dormant unread that almost certainly isn't where the user wants to
 * resume. The boundary divider above this floor is unaffected — it tracks the
 * read-edge for display, not the landing target.
 */
private const val BOUNDARY_RECENCY_WINDOW_MS = 7L * 24L * 60L * 60L * 1000L

/**
 * Viewport-stable dwell required before a post counts as "read". Triggers
 * `viewMessages(forceRead=true)`, which advances `lastReadInboxMessageId` and clears
 * the unread badge in the official Telegram client. 500 ms starts AFTER scrolling stops
 * (the `isScrollInProgress == false` gate already filters fling-throughs), so in practice
 * this is "user settled on a post, held for half a second" — short enough to feel
 * responsive, long enough to avoid acking a post the user merely paused on while reaching
 * for back. Higher (≥1 s) reads as laggy: "I clearly read this, why is it still bold?".
 */
private const val READ_DWELL_MS = 500L

/**
 * Viewport-stable dwell before we promote the dominant-visible post's chat to OpenChat
 * in TDLib. Per tdlib/td#2312 only opened chats receive realtime reaction / view-counter
 * / comment-count updates, so this is what makes interaction info come alive on the
 * post the user is actually looking at. Slightly above [READ_DWELL_MS] so the
 * focus signal lags read-ack — a post that's still in transition past the centre when
 * the user resumes scrolling never gets OpenChat'd, while a deliberate stop fires
 * within human-perceptible latency. The pre-2026-05 value of 1500 ms was tuned for an
 * `firstVisibleItem`-based tracker that opened the wrong chat anyway; with the
 * max-visible-area picker the focus signal is accurate enough that we can shorten
 * the dwell without thrashing OpenChat on flings (collectLatest cancels in-flight
 * delays on every focus change, so a fling never accumulates open/close churn).
 */
private const val FOCUS_DWELL_MS = 600L

/**
 * How long the surface-tint "you just landed here" highlight lingers on the post a
 * deep link / quote tap scrolled to. Long enough for the eye to find it after the
 * scroll animation settles (~300ms) but short enough to fade before the user starts
 * scrolling away. Matches the ~2 s glow Telegram-iOS paints on the linked-to bubble.
 */
private const val HIGHLIGHT_DURATION_MS = 2200L

/**
 * Slack for the home re-tap "already at the target" check ([isRowTopAligned]). A
 * top-aligning scrollBy can land a pixel or two off the exact edge (rounding of the
 * float delta, padding that changed since the jump), and an exact-equality test would
 * then turn the refresh tap into yet another jump.
 */
private val HOME_TAP_AT_TARGET_TOLERANCE = 4.dp

/**
 * How many posts ahead of the first visible item to eagerly prefetch posters for.
 *
 * Tuned **down to 2** after live logcat showed pool saturation under the previous
 * value of 4. Per Levin (tdlib/td#786), TDLib serves same-priority `DownloadFile`
 * requests in **reverse order of issue** (LIFO): "files with the same priority are
 * downloaded in the reverse order of downloadFile requests... downloading recently
 * requested files first." Combined with TDLib's per-DC active-slot pool (~4
 * simultaneous), every additional ensure() at the same priority pushes earlier
 * (often *visible*) files toward the back of the queue. The watchdog reissue
 * partially compensates by re-promoting stuck files, but the underlying
 * contention is what costs end-user time. Value 2 matches Telegram-Android's
 * empirical neighbour-cell prefetch window.
 *
 * Lower starts to feel laggy on a forward flick; higher reintroduces the LIFO
 * eviction we just fixed. 2 is the sweet spot for a phone viewport rendering
 * 3-5 cards at a time.
 */
private const val PREFETCH_AHEAD = 2

/**
 * Cap on `prefetchThread` fan-out per viewport-stable burst. With ~5-10 visible
 * posts that have comments, fan-out without a cap fired
 * [TdApi.GetMessageProperties] + [TdApi.GetMessageThread] +
 * [TdApi.GetMessageThreadHistory] for each at once on TDLib's single RPC queue —
 * the user's interactive comments tap got stuck behind the burst until it
 * cleared (~hundreds of ms on a slow DC).
 *
 * Tightened 3 → 1 in the post-cold-start follow-up (2026-05-11): real-device
 * testing showed that a fast bottom→top scroll with several micro-pauses
 * stacked 3 × 3 = 9 RPCs per pause on top of the cold-start album-coalesce
 * tail, saturating the per-DC active-slot pool and surfacing FLOOD_WAIT on
 * subsequent OpenChat calls. With cap=1 we warm only the top-most visible
 * post per stable window; the user's tap on a neighbouring post pays a
 * single cache miss instead of fighting the queue.
 */
private const val COMMENTS_PREFETCH_LIMIT = 1

/** A merged-feed post's channel as the "forwarded by" / "covered by" lines draw it. */
private fun feedChannelBadge(p: TimelinePost): ChannelBadge = ChannelBadge(
    chatId = p.chatId,
    title = p.channelContext?.name ?: p.senderName,
    thumb = p.channelContext?.avatarThumb ?: p.avatarThumb,
    fileId = p.channelContext?.avatarFileId ?: p.avatarFileId,
    avatarUrl = p.avatarUrl,
    latestPostDate = p.date,
)

/** The For you column's host callbacks, built once per repository (see [ForYouColumn]). */
@Immutable
private class ForYouCallbacks(
    val onLoad: () -> Unit,
    val onRetry: () -> Unit,
    val onOpenTopics: () -> Unit,
    val onViewed: (TimelinePost) -> Unit,
    val onTapRevisions: (TimelinePost) -> Unit,
)

/**
 * A folder's membership for the visit: [seen] (what it held since the reader opened it) grown
 * by TDLib's [live] set, never shrunk. Returns [live] or [seen] themselves when one already
 * covers the other, so an unchanged membership keeps its instance. Pure.
 */
internal fun stickyFolderMembership(seen: Set<Long>, live: Set<Long>): Set<Long> = when {
    seen.isEmpty() || live.containsAll(seen) -> live
    seen.containsAll(live) -> seen
    else -> seen + live
}
