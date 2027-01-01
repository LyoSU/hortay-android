package dev.lyo.hortay.ui.web

import dev.lyo.hortay.ui.speech.SpeakingStrip
import androidx.compose.foundation.layout.Column
import dev.lyo.hortay.ui.components.HortaySnackbarHost
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.background
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import dev.lyo.hortay.ui.theme.LocalGlassBackdrop
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import dev.lyo.hortay.AppGraph
import dev.lyo.hortay.R
import dev.lyo.hortay.data.DeepLink
import dev.lyo.hortay.data.nav.ArchiveKey
import dev.lyo.hortay.data.nav.ArchiveSettingsKey
import dev.lyo.hortay.data.nav.ChannelKey
import dev.lyo.hortay.data.nav.ChannelMediaKey
import dev.lyo.hortay.data.nav.CommentsKey
import dev.lyo.hortay.data.web.WebCommentsThread
import dev.lyo.hortay.data.toStringResolver
import dev.lyo.hortay.data.nav.HomeKey
import dev.lyo.hortay.data.nav.StoriesKey
import dev.lyo.hortay.data.nav.TranscriptionSettingsKey
import dev.lyo.hortay.data.nav.StoryKey
import dev.lyo.hortay.data.nav.WebChannelKey
import dev.lyo.hortay.data.nav.WebChannelMediaKey
import dev.lyo.hortay.data.web.WebPostAdapter
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.media.AudioMiniPlayer
import dev.lyo.hortay.ui.media.FloatingVideoNote
import dev.lyo.hortay.ui.media.rememberAudioMiniPlayerState
import dev.lyo.hortay.ui.theme.HortaySpacing
import dev.lyo.hortay.ui.main.FloatingNavBar
import dev.lyo.hortay.ui.main.LinkAwareScaffold
import dev.lyo.hortay.ui.main.DetailPlaceholder
import dev.lyo.hortay.ui.main.HortayNavRail
import dev.lyo.hortay.ui.main.LocalOpenDetail
import dev.lyo.hortay.ui.main.NavRailBottomSpace
import dev.lyo.hortay.ui.main.WindowLayout
import dev.lyo.hortay.ui.main.besideNavRail
import dev.lyo.hortay.ui.main.detailPop
import dev.lyo.hortay.ui.main.detailPush
import dev.lyo.hortay.ui.main.isSameDetail
import dev.lyo.hortay.ui.main.openDetail
import dev.lyo.hortay.ui.main.popToRoot
import dev.lyo.hortay.ui.main.rememberPaneStrategies
import dev.lyo.hortay.ui.main.rememberWindowLayout
import dev.lyo.hortay.ui.main.LocalNavBarCollapse
import dev.lyo.hortay.ui.main.LocalTabReselect
import dev.lyo.hortay.ui.main.NavTab
import dev.lyo.hortay.ui.main.TabReselectSignal
import dev.lyo.hortay.ui.search.rememberSearchOverlayState
import dev.lyo.hortay.ui.settings.SettingsScreen
import dev.lyo.hortay.ui.report.GuestReportDelegator
import dev.lyo.hortay.ui.report.ReportInstructionDialog
import dev.lyo.hortay.ui.timeline.LocalReadCursors
import dev.lyo.hortay.ui.timeline.TimelineScreen
import androidx.compose.runtime.CompositionLocalProvider
import dev.lyo.hortay.data.TimelinePost
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.Locale

/** Snackbar lift above the floating tab bar; mirrors MainScaffold's clearance. */
private val FLOATING_NAV_BAR_CLEARANCE = 76.dp

/**
 * Top-level container for guest (anonymous) reading mode. Uses the SAME
 * Composables as [dev.lyo.hortay.ui.main.MainScaffold]:
 *   - [FloatingNavBar] / [NavTab] — same bottom nav, same four tabs
 *   - [TimelineScreen] — same feed renderer, driven by [WebFeedSource] via the
 *     shared [dev.lyo.hortay.data.FeedSource] interface; TDLib-only services
 *     (commentsRepo, folders, translations, channelActions, tdlibRepo) are
 *     passed null so the screen hides those affordances cleanly.
 *   - [SettingsScreen] — same screen, same SectionLabel / SettingsRow primitives;
 *     guest-mode parameters (onSignIn, onClearWebCache) flip the rendered set
 *     of sections without forking the screen.
 *
 * Navigation is the SAME Navigation 3 model MainScaffold uses (migration stage 5):
 * a single [NavDisplay] over the shared [AppGraph.backStack], with [HomeKey] rendering
 * the tab scaffold beneath and detail keys pushing on top. Guest mode only ever pushes
 * [WebChannelKey] (channel drill) and [CommentsKey] (post detail with its read-only comments);
 * the auth-mode keys are owned by MainScaffold. Because the back stack is shared and the
 * two scaffolds never compose simultaneously ([dev.lyo.hortay.MainActivity] routes between
 * them), the entryProvider here also carries self-healing no-op entries for the auth-mode
 * keys — a foreign key can briefly survive a guest→auth→guest mode flip on the shared stack,
 * and NavDisplay requires an entry for every key it renders.
 *
 * Web-specific UI files remaining: this scaffold (mode router) and
 * [WebChannelsScreen] / [AddChannelSheet] (channel-list + smart-paste flow
 * tied to the web subscription store; nothing equivalent exists in TDLib mode).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun WebModeScaffold(graph: AppGraph) {
    // Plain `remember`, NOT `rememberSaveable` — top-level navigation state must reset on
    // process death so a cold launch always lands on Home top-of-feed (hard rule; MainScaffold
    // does the same). [addSheetOpen]/[deepLinkPrefill] below stay saveable: they are transient
    // input state (see their KDoc), not navigation.
    var selectedTab by remember { mutableStateOf(NavTab.Feed) }
    // Cross-channel local search: query, results and scroll hoisted (plain `remember`) so Back
    // from a result reopens it as it was — see [SearchOverlayState].
    val searchOverlay = rememberSearchOverlayState()
    // [addSheetOpen] + [deepLinkPrefill] are `rememberSaveable` so a user
    // mid-input in [AddChannelSheet] (typing a handle, reviewing a pasted URL)
    // doesn't lose the sheet and their typed text on rotation — the sheet's
    // own field state is saveable, but the parent's open/prefill flags need
    // to survive the same configuration change for the sheet to stay mounted.
    // Boolean and String? both serialise via the default Saver.
    //
    // Process-kill semantics are unchanged: rotation now preserves both flags,
    // and on a cold-launch after process death the deep-link router's
    // UNLIMITED channel on the graph re-delivers unconsumed events through the
    // collector path, which sets the pair again.
    var addSheetOpen by rememberSaveable { mutableStateOf(false) }
    var deepLinkPrefill by rememberSaveable { mutableStateOf<String?>(null) }
    // guest-mode report instruction: set to the post's senderHandle after delegation fires.
    var showReportInstruction by remember { mutableStateOf(false) }
    // Monotonic counter incremented on each "Home" re-tap — TimelineScreen
    // observes it and scrolls the feed to top (or refreshes when already at
    // top). Same mechanism as MainScaffold so the home-tap-to-scroll gesture
    // works identically in both modes.
    var homeTapTrigger by rememberSaveable { mutableLongStateOf(0L) }
    // Re-tap on the active Saved tab (same scroll-to-top-then-refresh as Feed); Channels and
    // Profile hear [tabReselect].
    var savedTapTrigger by remember { mutableLongStateOf(0L) }
    val tabReselect = remember { TabReselectSignal() }

    // Navigation 3 back stack on the graph — the SAME instance MainScaffold drives. Root is
    // always [HomeKey] (the tab scaffold renders beneath the NavDisplay); guest detail keys
    // push on top, so `size > 1` ⇔ a drill overlay is showing. See [AppGraph.backStack] and
    // the file KDoc for why the stack is shared across both scaffolds.
    val backStack = graph.backStack
    val hasOverlay = backStack.size > 1

    // Wide windows (tablets, unfolded phones, desktop): a rail instead of the bottom bar and,
    // wider still, the tab's list beside the open detail. Profile brings its own two panes
    // (SettingsScreen), so it takes the whole width.
    val layout = rememberWindowLayout()
    val twoPane = layout == WindowLayout.TwoPane && selectedTab != NavTab.Profile
    // The tabs are on screen: nothing is open, or it is open beside them.
    val homeVisible = !hasOverlay || twoPane
    // Opens a detail from a tab's list. Beside the detail pane it takes the place of what is
    // open there; otherwise it is a push like any other.
    val openFromList: (dev.lyo.hortay.data.nav.AppNavKey) -> Unit = remember(backStack, searchOverlay, twoPane) {
        { key ->
            if (twoPane) searchOverlay.disarmReturn()
            backStack.openDetail(key, replace = twoPane, isSame = ::isSameDetail)
        }
    }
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

    // The active tab is NOT touched on push — under the nav-overlay the
    // user's originating tab keeps rendering, so a predictive-back swipe
    // reveals the right content underneath. Pop just removes the overlay.
    fun pushWebChannel(name: String, targetMessageId: Long? = null, fromList: Boolean = false) {
        val key = WebChannelKey(username = name.lowercase(), targetMessageId = targetMessageId)
        if (fromList) openFromList(key) else backStack.add(key)
        graph.channelShortcuts.onWebChannelOpened(name)
    }

    // Pop a detail entry. Guarded so the [HomeKey] root is never removed (NavDisplay always
    // needs a root; an empty stack would crash it).
    fun popNav() {
        if (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
    }

    // A destination opened while the search overlay is up (a result tap, or a followed
    // channel's link tapped inside a result): close search first — it is a full-screen dialog
    // and the pushed screen would sit under it — and have Back from that screen reopen it.
    fun pushOverSearch(key: dev.lyo.hortay.data.nav.AppNavKey) {
        val fromSearch = searchOverlay.isOpen
        if (fromSearch) searchOverlay.close()
        backStack.add(key)
        if (fromSearch) searchOverlay.armReturn(backStack.size)
    }
    LaunchedEffect(searchOverlay, backStack) {
        snapshotFlow { backStack.size }.collect { searchOverlay.onBackStackSize(it) }
    }

    val scope = rememberCoroutineScope()
    // Settings → Notifications: channels with their bell on.
    val webNotifyChannelCount = remember(graph) {
        graph.webRepository.notify.observeNotifyUsernames().map { it.size }
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val haptics = LocalHapticFeedback.current
    val locale = remember { Locale.getDefault().language.lowercase() }
    val signInRequiredMsg = stringResource(R.string.web_deeplink_signin_required)
    val signInActionLabel = stringResource(R.string.action_sign_in)
    // Snackbar host lifted into the scaffold so deep-link rejection messages
    // ("sign in to open private channels") land regardless of which tab the
    // user is currently looking at. The bus-driven relay (shared with
    // MainScaffold) collects [graph.userMessages] — repositories post once and
    // the active scaffold renders it. Direct showSnackbar calls below (deep-link
    // info pings) still work against the same host state.
    val snackbarHostState = remember { SnackbarHostState() }
    dev.lyo.hortay.ui.main.UserMessageSnackbarRelay(graph = graph, hostState = snackbarHostState)
    // Bottom chrome a detail screen floats that the host lifts above (same as MainScaffold).
    val snackbarObstruction = remember { dev.lyo.hortay.ui.components.SnackbarBottomObstruction() }

    // Deep-link dispatcher. Mirrors MainScaffold's collector but speaks the
    // guest-mode dialect: only [DeepLink.PublicChannel] is actionable here
    // (we open AddChannelSheet pre-filled with the handle so the user can
    // confirm before subscribing — never auto-subscribing, which would join
    // arbitrary channels under the user's nose). Private and per-message
    // links require TDLib auth; we surface a snackbar nudging sign-in
    // instead of silently dropping them, which would feel broken when the
    // user clearly tapped a Telegram link.
    val systemUriHandler = LocalUriHandler.current
    LaunchedEffect(Unit) {
        graph.deepLinkRouter.events.collect { link ->
            // Per-link runCatching so a snackbar suspend cancellation or an unexpected
            // throw in one handler doesn't permanently silence the collector for the
            // rest of the process — matches the failure isolation MainScaffold uses.
            try {
                when (link) {
                    is DeepLink.PublicChannel -> {
                        // A channel the reader already follows opens right away (this is
                        // also where a new-post notification's tap lands); any other one
                        // goes through Add channel, so nothing is followed unasked.
                        val followed = graph.webRepository.observeAllChannels().first()
                            .any { it.isSubscribed && it.info.username.equals(link.handle, ignoreCase = true) }
                        if (followed) {
                            // A post link (t.me/<handle>/<n>, a widget row) lands on that post.
                            val key = WebChannelKey(
                                username = link.handle.lowercase(),
                                targetMessageId = link.serverPostId?.takeIf { it > 0L },
                            )
                            if (backStack.lastOrNull() != key) {
                                pushOverSearch(key)
                                graph.channelShortcuts.onWebChannelOpened(link.handle)
                            }
                        } else {
                            deepLinkPrefill = link.handle
                            addSheetOpen = true
                        }
                    }
                    is DeepLink.PrivateChannel,
                    is DeepLink.Message,
                    is DeepLink.ChatInvite -> {
                        // Auth-only surfaces: nudge sign-in with a tappable action that
                        // exits guest mode (MainActivity routes false → AuthScreen).
                        graph.userMessages.post(
                            text = signInRequiredMsg,
                            severity = dev.lyo.hortay.data.UserMessageBus.Severity.Info,
                            action = dev.lyo.hortay.data.UserMessageBus.Action.SignIn(signInActionLabel),
                        )
                    }
                    is DeepLink.External -> {
                        // Hortay registers for tg:// and t.me itself, so a plain ACTION_VIEW
                        // with no Telegram client installed relaunches Hortay on the very link
                        // it just declined, in a loop. Target a foreign handler only; with
                        // none, say the link needs Telegram. The URL handed out is the one
                        // rebuilt from the parsed link, never the original string as tapped
                        // (ARCHITECTURE.md hard rule; same as MainScaffold's fallback); with
                        // nothing safe to open, the same message.
                        val url = dev.lyo.hortay.data.TelegramLinkResolver.fallbackOpenUrl(link)
                        val opened = url != null && runCatching {
                            dev.lyo.hortay.ui.main.openUriOutsideHortay(context, systemUriHandler, url)
                        }.getOrDefault(false)
                        if (!opened) {
                            graph.userMessages.post(
                                text = context.resources.getString(R.string.link_unsupported_other),
                                severity = dev.lyo.hortay.data.UserMessageBus.Severity.Info,
                            )
                        }
                    }
                    is DeepLink.HashtagSearch -> {
                        // Mirrors MainScaffold: the local cross-channel search opens
                        // prefilled with the tag. A channel scope (`#tag@channel` suffix or
                        // PostBody's scoped LocalHashtagTap) doesn't narrow it — the local
                        // corpus is small, and the matching channel's posts are in it.
                        searchOverlay.open(prefill = link.tag)
                    }
                }
            } catch (t: Throwable) {
                if (t is kotlin.coroutines.cancellation.CancellationException) throw t
                // Link type only: never log the link itself.
                android.util.Log.w("WebModeScaffold", "deep-link dispatch failed for ${link::class.simpleName}", t)
            }
        }
    }

    // Mirror guest mode's bookmark set into web.db's is_bookmarked flag. Every guest
    // toggle site (feed, Saved, channel, search, post detail) writes the one
    // BookmarkStore, so collecting it here covers them all; the first emission is the
    // idempotent backfill for bookmarks made before the flag was written. The flag
    // keeps saved posts out of vacuum / "Clear cache" and feeds the Saved tab. A set
    // the store lost is restored from web.db's flags, never un-flagged.
    LaunchedEffect(graph) { graph.webFeedSource.mirrorGuestBookmarks(graph.bookmarkStore) }

    // Back at the tab root (no drill on top) but not on Feed → return to Feed.
    // When a detail overlay is up, NavDisplay consumes back first (its predictive
    // back animates the leaving entry and reveals the tab scaffold below).
    BackHandler(enabled = !hasOverlay && selectedTab != NavTab.Feed) {
        selectedTab = NavTab.Feed
    }

    // See MainScaffold.kt for the holder-vs-PersistentMap rationale — guest
    // mode applies the same diff-apply pattern over its own cursor flow.
    val cursorHolder =
        dev.lyo.hortay.ui.timeline.rememberCursorHolder(graph.webFeedSource.chatReadCursors)
    val feedOrder by graph.settingsStore.feedOrder.collectAsStateWithLifecycle(
        initialValue = dev.lyo.hortay.data.FeedOrder.OldestUnreadFirst,
    )
    val snapScroll by graph.settingsStore.snapScroll.collectAsStateWithLifecycle(
        initialValue = false,
    )
    val inlineVideoAutoplay by graph.settingsStore.inlineVideoAutoplay.collectAsStateWithLifecycle(
        initialValue = true,
    )
    // Guest-mode dwell-ack wrapper. Groups the viewport batch by channel
    // (recovered from `senderHandle` since web posts have no real chatId) and
    // advances each channel's local cursor to the highest seq in the batch.
    // Result mirrors TDLib's "lastReadInboxMessageId moved up to message X":
    // the channel_read_cursor row gets MAX-clamped to the freshest seen post.
    //
    // `remember`-wrapped on graph.webReadAck so the lambda instance is stable
    // across WebModeScaffold recompositions. TimelineScreen uses this as a key for
    // `interactions = remember(...)` / `ackedRead = remember(markAsRead)`; a fresh
    // closure per recompose would invalidate those blocks and trigger redundant
    // markChannelRead writes on every dwell-batch evaluation. [WebReadAck] also hands the
    // read posts to the view reporter (shared with WebChannelScreen).
    val webMarkAsRead: suspend (List<TimelinePost>) -> Unit = remember(graph.webReadAck) {
        { batch -> graph.webReadAck.onRead(batch) }
    }

    // Reverse-lookup chatId → username. WebPostAdapter.stableChatId is a stable
    // hash of the lowercased username; reading the live channels StateFlow at
    // tap time picks up newly-subscribed channels without needing a recomposition.
    // O(N) per tap is fine — N caps at the user's subscription set (≤200 in
    // practice), and the lambda only runs on a deliberate channel-name tap.
    val resolveUsername: (Long) -> String? = { chatId ->
        graph.webFeedSource.channels.value.firstOrNull {
            WebPostAdapter.stableChatId(it.info.username) == chatId
        }?.info?.username
    }
    // Post-tap in guest mode opens the same post-detail surface TDLib mode uses —
    // [CommentsScreen] with the frozen anchor pinned at the top and the comments read
    // through Telegram's public discussion widget ([dev.lyo.hortay.data.web.WebCommentsThread]).
    // Read-only: reaction taps and poll votes keep the sign-in nudge, and the screen's
    // failure states offer this same Sign in. Flipping guestMode → false makes
    // MainActivity re-route to AuthScreen — the deep-link snackbar's SignIn path.
    val onGuestSignIn: () -> Unit = remember(graph, scope) {
        { scope.launch { graph.guestMode.setGuest(false) } }
    }
    // The same taps from a tab's list: beside the detail pane they replace what is open there.
    val onListPostClick: (TimelinePost) -> Unit = remember(openFromList) {
        { post -> openFromList(CommentsKey(anchor = post)) }
    }
    val onListShowFull: (TimelinePost, Int) -> Unit = remember(openFromList, twoPane) {
        { post, anchorY -> openFromList(CommentsKey(anchor = post, heroAnchorY = anchorY.takeUnless { twoPane })) }
    }
    val onGuestOpenStory: (String) -> Unit = remember(graph) {
        { id -> backStack.add(StoryKey(id)) }
    }
    val onGuestPostClick: (TimelinePost) -> Unit = remember(graph) {
        { post -> backStack.add(CommentsKey(anchor = post)) }
    }
    // Hero open, as MainScaffold's pushCommentsHero: a card tap or "Show more" opens the
    // post screen pinned to where the card sits. Passing it also tells RichText that the
    // card can open its post, so clamped cards collapse expandable quotes like signed-in.
    val onGuestShowFull: (TimelinePost, Int) -> Unit = remember(graph) {
        { post, anchorY -> backStack.add(CommentsKey(anchor = post, heroAnchorY = anchorY)) }
    }
    // Feed → channel-name tap routes through the same WebChannelScreen overlay
    // that the Channels tab uses. resolveUsername returns null for channels not
    // in our subscriptions (e.g. a forwarded-from chip pointing at a stranger's
    // channel) — fall back to opening t.me/<u> in the system browser so the tap
    // is never silently dead.
    val openChannel: (Long, Long?, Boolean) -> Unit = remember(snackbarHostState, openFromList) {
        { chatId, messageId, fromList ->
            val u = resolveUsername(chatId)
            if (u != null) {
                // Lands on the post (reply quote's "Go to post", forward source, header tap)
                // with a highlight, as the signed-in ChannelKey does.
                pushWebChannel(u, messageId?.takeIf { it > 0L }, fromList)
            } else {
                // Not followed: the id is a one-way hash, but the adapter remembers the
                // handle of every forward source / reply target it mapped, so the link
                // can point at the channel — and the post — instead of the home page.
                val handle = WebPostAdapter.handleForChatId(chatId)
                val url = when {
                    handle == null -> "https://t.me/"
                    messageId != null && messageId > 0L -> "https://t.me/$handle/$messageId"
                    else -> "https://t.me/$handle"
                }
                // Same path as DeepLink.External above: a bare openUri on a t.me link
                // can hand it straight back to Hortay (it registers for t.me), and with
                // no handler at all it throws out of the click.
                val opened = runCatching {
                    dev.lyo.hortay.ui.main.openUriOutsideHortay(context, systemUriHandler, url)
                }.getOrDefault(false)
                if (!opened) {
                    graph.userMessages.post(
                        text = context.resources.getString(R.string.link_unsupported_other),
                        severity = dev.lyo.hortay.data.UserMessageBus.Severity.Info,
                    )
                }
            }
        }
    }
    val onFeedChannelOpen: (Long, Long?) -> Unit = remember(openChannel) {
        { chatId, messageId -> openChannel(chatId, messageId, false) }
    }
    val onListChannelOpen: (Long, Long?) -> Unit = remember(openChannel) {
        { chatId, messageId -> openChannel(chatId, messageId, true) }
    }
    // Guest-mode "Report": delegate to the Telegram app or t.me, then show how to finish
    // the report there. One stable lambda shared by the feed, Saved and the channel drill.
    val onGuestReport: (TimelinePost) -> Unit = remember(graph) {
        { post ->
            val outcome = graph.guestReportDelegator.report(
                channelUsername = post.senderHandle?.removePrefix("@"),
                postId = if (post.id != 0L) post.id else null,
            )
            if (outcome == GuestReportDelegator.Outcome.OpenedTelegram ||
                outcome == GuestReportDelegator.Outcome.OpenedWeb) {
                showReportInstruction = true
            }
        }
    }
    // Reported by [TdMediaImage] when a guest-mode image fails with an expired-CDN-URL
    // code (401/403/410); routes to the channel re-fetch. Stable lambda over the
    // process-singleton feed source so [LocalWebStaleMedia] readers never invalidate.
    val staleMediaReporter: (String) -> Unit = remember(graph) {
        { url -> graph.webFeedSource.refetchForStaleMediaUrl(url) }
    }

    // Asked by a card whose forward source the page left unnamed
    // ([dev.lyo.hortay.ui.media.LocalWebForwardResolver]).
    val forwardResolverRequest: (String, Long) -> Unit = remember(graph) {
        { channel, seq -> graph.webForwardResolver.request(channel, seq) }
    }

    // Bottom inset handed to the WebChannelScreen drill (not a self-contained Scaffold for the
    // bottom edge). The tab scaffold under HomeKey owns the FloatingNavBar/FAB insets itself;
    // a detail only needs to clear the system navigation bar. CommentsScreen is a full Scaffold
    // and ignores this. While the audio mini-player shows it floats above the system bar on
    // details, so its height joins this inset (same contract as MainScaffold).
    val audioMini = rememberAudioMiniPlayerState()
    val audioMiniWanted = audioMini.wanted
    val detailContentPadding = (
        // Beside the tabs' list the strip stays in the list.
        if (audioMiniWanted && !homeVisible) WindowInsets.navigationBars.add(WindowInsets(bottom = audioMini.clearance))
        else WindowInsets.navigationBars
        ).asPaddingValues()

    // "Language packs" under a voice message that needs one.
    val openTranscriptionSettings: () -> Unit = remember(backStack, searchOverlay) {
        { pushOverSearch(TranscriptionSettingsKey) }
    }
    LinkAwareScaffold(graph, feed = graph.webFeedSource) {
    CompositionLocalProvider(
        dev.lyo.hortay.ui.transcribe.LocalOpenTranscriptionSettings provides openTranscriptionSettings,
        LocalReadCursors provides cursorHolder,
        dev.lyo.hortay.ui.media.LocalInlineVideoAutoplay provides inlineVideoAutoplay,
        dev.lyo.hortay.ui.main.LocalUserMessageBus provides graph.userMessages,
        dev.lyo.hortay.ui.media.LocalWebStaleMedia provides staleMediaReporter,
        dev.lyo.hortay.ui.media.LocalWebForwardResolver provides forwardResolverRequest,
        dev.lyo.hortay.ui.components.LocalSnackbarBottomObstruction provides snackbarObstruction,
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            snackbarHost = {
                // Scaffold's own insets are zeroed, so clear the system nav bar / IME here,
                // and lift above the floating tab bar while Home (no detail pushed) shows it.
                // Same contract as MainScaffold.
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
                // Navigation 3 owns every scene (same model as MainScaffold). HomeKey renders the
                // tab scaffold (feed + bottom nav bar + add-channel FAB); detail keys render
                // full-screen over it, so a predictive-back swipe parallaxes BOTH the leaving
                // detail and the entering tab content. Entry decorators give each entry its own
                // saveable state + ViewModelStore (cleared on pop).
                NavDisplay(
                    backStack = backStack,
                    onBack = { popNav() },
                    entryDecorators = listOf(
                        rememberSaveableStateHolderNavEntryDecorator(),
                        rememberViewModelStoreNavEntryDecorator(),
                    ),
                    // Two panes on wide windows, bare shared axis: same as MainScaffold.
                    sceneStrategies = paneStrategies,
                    transitionSpec = { detailPush() },
                    popTransitionSpec = { detailPop() },
                    predictivePopTransitionSpec = { detailPop() },
                    entryProvider = entryProvider {
                        entry<HomeKey> {
                            // Bottom nav-bar hides in sync with the feed's collapsing brand header,
                            // mirroring the authenticated MainScaffold: the Feed/Saved TimelineScreen
                            // writes the header collapse fraction (0 shown .. 1 hidden) into this state
                            // via [LocalNavBarCollapse], and the FloatingNavBar slides off-screen by it.
                            // Resets to 0 (shown) when the feed leaves composition (tab switch) via
                            // TimelineScreen's own DisposableEffect. (The guest header is the brand row
                            // only — no folder tabs — but it still collapses, so the signal is live.)
                            val navBarCollapse = remember { mutableFloatStateOf(0f) }
                            // Measured nav-bar height, captured so the FAB can ride the same collapse
                            // fraction. The FAB descends by exactly this height (NOT the nav-bar's full
                            // `height + 24dp` hide distance) so it slides DOWN into the row the nav-bar
                            // vacates and stays fully on-screen, instead of sliding off the bottom with
                            // the bar.
                            val navBarHeightPx = remember { mutableIntStateOf(0) }
                            val pinnedBottomChrome = remember { mutableFloatStateOf(0f) }
                            val glassBackdrop = rememberHazeState()
                            // First-run channel picker ([GuestChannelPicker]) on the Feed tab while
                            // nothing is followed. [followedCount] is null until the channel table
                            // answered (the feed renders meanwhile, as before), then the live count.
                            val followedCount: Int? by remember(graph) {
                                flow {
                                    emit(graph.webRepository.subscribedUsernames().size)
                                    emitAll(
                                        graph.webRepository.observeAllChannels()
                                            .map { list -> list.count { it.isSubscribed } },
                                    )
                                }.distinctUntilChanged()
                            }.collectAsStateWithLifecycle(initialValue = null)
                            // "Is picking": once the picker showed, it stays — following the first
                            // channel must not swap it for the feed under the reader's finger —
                            // until "Start reading", or until the reader leaves the Feed tab with at
                            // least one channel followed. Plain in-memory UI state in this HomeKey
                            // entry: not `rememberSaveable` (a new process with channels must land
                            // on the feed, the top-level navigation rule) and not a flag on a nav
                            // key (the decision is this screen's own); a process start or a drill
                            // that disposes this entry simply re-derives it from the count.
                            var picking by remember { mutableStateOf(false) }
                            LaunchedEffect(followedCount) { if (followedCount == 0) picking = true }
                            LaunchedEffect(selectedTab) {
                                if (selectedTab != NavTab.Feed && followedCount != 0) picking = false
                            }
                            // Unknown for the few ms before the first count: the Feed tab draws a
                            // plain background then — no feed skeleton that a brand-new guest would
                            // see flash before the picker.
                            val feedMode = when {
                                followedCount == null -> GuestFeedMode.Unknown
                                followedCount == 0 || picking -> GuestFeedMode.Picker
                                else -> GuestFeedMode.Feed
                            }
                            CompositionLocalProvider(
                                // The rail doesn't hide on scroll.
                                LocalNavBarCollapse provides navBarCollapse.takeUnless { layout.hasRail },
                                LocalOpenDetail provides openDetailKey.takeIf { twoPane },
                                dev.lyo.hortay.ui.main.LocalPinnedBottomChrome provides pinnedBottomChrome,
                                LocalGlassBackdrop provides glassBackdrop,
                                LocalTabReselect provides tabReselect,
                            ) {
                            Scaffold(
                                modifier = Modifier.fillMaxSize(),
                                bottomBar = {
                                    // Audio mini-player stacked above the nav bar in one slot (see
                                    // [dev.lyo.hortay.ui.main.HomeBottomChrome]): content padding and
                                    // the FAB clear both; on scroll the bar slides away and the strip
                                    // stays above the system bar. The FAB's collapse distance is the
                                    // slot's height minus what stays on screen.
                                    dev.lyo.hortay.ui.main.HomeBottomChrome(
                                        navBarCollapse = navBarCollapse,
                                        miniPlayerVisible = audioMiniWanted && homeVisible,
                                        miniPlayer = audioMini,
                                        pinned = pinnedBottomChrome,
                                        // Guest tracks have no source post to open.
                                        onOpenSource = null,
                                        modifier = Modifier.onSizeChanged { navBarHeightPx.intValue = it.height },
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
                                floatingActionButton = {
                                    // Primary "add channel" action. It lives on Channels, where the list
                                    // of subscriptions is. The Feed tab never shows it: with nothing
                                    // followed the Feed is the channel picker, which has its own
                                    // "Find by name or link" and "Start reading" (the FAB sat on top
                                    // of them), and once the feed has channels the corner belongs to
                                    // its "↓ N unread" / new-posts button. Settings and Saved never
                                    // show it.
                                    //
                                    // Subscribed via Lifecycle so the label reacts the moment the user
                                    // adds their first channel (a raw StateFlow read in composition
                                    // never re-subscribed).
                                    val channels by graph.webFeedSource.channels.collectAsStateWithLifecycle()
                                    val hasChannels = channels.any { it.isSubscribed }
                                    val showAdd = selectedTab == NavTab.Channels
                                    if (showAdd) {
                                        ExtendedFloatingActionButton(
                                            onClick = {
                                                // Discrete "open add-channel sheet" action — ContextClick
                                                // before the sheet opens.
                                                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                                                addSheetOpen = true
                                            },
                                            // Ride the same nav-bar collapse fraction: descend by the
                                            // nav-bar's height as it hides so the FAB drops into the
                                            // vacated row. Capped at the bar height (not its full hide
                                            // distance) so the FAB lowers but never slides off-screen,
                                            // and less what stays on screen (a resting mini-player).
                                            modifier = Modifier.graphicsLayer {
                                                translationY = navBarCollapse.floatValue *
                                                    (navBarHeightPx.intValue - pinnedBottomChrome.floatValue).coerceAtLeast(0f)
                                            },
                                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                            expanded = !hasChannels,
                                            icon = {
                                                Symbol(
                                                    name = "add",
                                                    contentDescription = stringResource(R.string.web_add_channel),
                                                    size = 24.dp,
                                                )
                                            },
                                            text = { Text(stringResource(R.string.web_add_channel)) },
                                        )
                                    }
                                },
                                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                            ) { homePadding ->
                                // Tab swap = pure crossfade (no spatial component) — destination
                                // switch, not depth. fastEffectsSpec is M3E's correct channel for
                                // non-spatial state changes. Captured here for the non-composable
                                // transitionSpec lambda.
                                val tabEffectsSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()

                                // SaveableStateHolder for tab-level state preservation. Each tab gets
                                // its own independent saveable scope via SaveableStateProvider(tab.name),
                                // so rememberSaveable / rememberLazyListState / rememberScrollState
                                // inside each tab survive AnimatedContent's mount/unmount lifecycle.
                                val tabStateHolder = rememberSaveableStateHolder()

                                AnimatedContent(
                                    targetState = selectedTab,
                                    transitionSpec = {
                                        fadeIn(tabEffectsSpec) togetherWith fadeOut(tabEffectsSpec)
                                    },
                                    label = "web-tab-switch",
                                    // The tab content is the backdrop the glass nav bar blurs.
                                    modifier = Modifier.fillMaxSize().hazeSource(glassBackdrop),
                                ) { tab ->
                                    tabStateHolder.SaveableStateProvider(key = tab.name) {
                                        when (tab) {
                                            NavTab.Feed -> AnimatedContent(
                                                targetState = feedMode,
                                                // Leaving Unknown is instant (the first real frame just
                                                // appears). Picker ↔ feed, e.g. "Start reading": a short
                                                // fade-through, no slide; the feed's own cold-start
                                                // entrance plays after.
                                                transitionSpec = {
                                                    if (initialState == GuestFeedMode.Unknown) {
                                                        EnterTransition.None togetherWith ExitTransition.None
                                                    } else {
                                                        fadeIn(tabEffectsSpec) togetherWith fadeOut(tabEffectsSpec)
                                                    }
                                                },
                                                label = "guest-picker-feed",
                                            ) { mode ->
                                                if (mode == GuestFeedMode.Unknown) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxSize()
                                                            .background(MaterialTheme.colorScheme.background),
                                                    )
                                                } else if (mode == GuestFeedMode.Picker) {
                                                    GuestChannelPicker(
                                                        feedSource = graph.webFeedSource,
                                                        client = graph.webClient,
                                                        suggestionsRepo = graph.channelSuggestions,
                                                        locale = locale,
                                                        contentPadding = homePadding,
                                                        onFindChannel = { addSheetOpen = true },
                                                        onSignIn = onGuestSignIn,
                                                        onStartReading = { picking = false },
                                                    )
                                                } else {
                                                // TimelineScreen stays mounted in the Feed tab; the
                                                // WebChannelScreen drill renders as a NavDisplay scene
                                                // over this whole tab scaffold. Keeping the feed mounted
                                                // preserves scroll position across channel drills without
                                                // the SaveableStateProvider serialise/restore cycle that
                                                // would otherwise mis-anchor the user when the underlying
                                                // post list mutates while they're away.
                                                tabStateHolder.SaveableStateProvider(key = "web-feed:__all__") {
                                                    TimelineScreen(
                                                        feed = graph.webFeedSource,
                                                        bookmarks = graph.bookmarkStore,
                                                        settings = graph.settingsStore,
                                                        contentPadding = homePadding,
                                                        showOnlyBookmarked = false,
                                                        feedExcludedKeys = graph.webFeedSource.savedOnlyKeys
                                                            .collectAsStateWithLifecycle().value,
                                                        onChannelOpen = onListChannelOpen,
                                                        onOpenComments = onListPostClick,
                                                        onShowFullPost = onListShowFull,
                                                        homeTapTrigger = homeTapTrigger,
                                                        onBrandTap = { homeTapTrigger = System.nanoTime() },
                                                        onSearchClick = { searchOverlay.open() },
                                                        onReportClick = onGuestReport,
                                                        canReport = { true },
                                                        markAsRead = webMarkAsRead,
                                                        ignoredChannels = graph.ignoredChannels,
                                                        feedOrder = feedOrder,
                                                        snapScroll = snapScroll,
                                                        // Same declutter switches and "Головне" digest as the
                                                        // signed-in feed, over the guest pool.
                                                        feedGrouping = graph.feedGroupingState
                                                            .collectAsStateWithLifecycle().value,
                                                        stories = graph.guestStoriesRepository,
                                                        onOpenStory = remember(openFromList) { { id: String -> openFromList(StoryKey(id)) } },
                                                        onOpenStories = remember(openFromList) { { openFromList(StoriesKey) } },
                                                        onMarkStoryRead = remember(graph) {
                                                            { story: dev.lyo.hortay.data.stories.Story ->
                                                                graph.session.scope.launch {
                                                                    graph.guestStoriesRepository.markRead(story)
                                                                }
                                                                Unit
                                                            }
                                                        },
                                                        // No extra bottom inset for the "↓ N" unread button:
                                                        // the add-channel button never shows on this tab.
                                                        guestMode = true,
                                                    )
                                                }
                                                }
                                            }

                                            NavTab.Channels -> WebChannelsScreen(
                                                graph = graph,
                                                contentPadding = homePadding,
                                                onChannelClick = { username ->
                                                    pushWebChannel(username, fromList = true)
                                                },
                                                onAddChannel = { addSheetOpen = true },
                                            )

                                            NavTab.Saved -> TimelineScreen(
                                                feed = graph.webFeedSource,
                                                bookmarks = graph.bookmarkStore,
                                                contentPadding = homePadding,
                                                showOnlyBookmarked = true,
                                                onChannelOpen = onListChannelOpen,
                                                onOpenComments = onListPostClick,
                                                onShowFullPost = onListShowFull,
                                                homeTapTrigger = savedTapTrigger,
                                                onReportClick = onGuestReport,
                                                canReport = { true },
                                                markAsRead = webMarkAsRead,
                                                feedOrder = feedOrder,
                                                snapScroll = snapScroll,
                                            )

                                            NavTab.Profile -> SettingsScreen(
                                                settings = graph.settingsStore,
                                                stats = null,
                                                contentPadding = homePadding,
                                                onLogout = null,
                                                onSignIn = { scope.launch { graph.guestMode.setGuest(false) } },
                                                voiceTranscription = graph.voiceTranscription,
                                                // TDLib runs (unauthorised) in guest mode too, so the
                                                // same proxy pool routes guest HTTPS — see WebProxyRouting.
                                                proxy = graph.proxyRepository,
                                                // Combined wipe-and-refetch so the user sees fresh
                                                // content immediately, not an empty feed waiting for
                                                // the next tier-2 sweep. Subscriptions survive. The
                                                // emoji bridge is reset FIRST so the refetch below
                                                // re-resolves custom emoji from scratch — clearing
                                                // only the DB/LRU would leave the bridge's dedup set
                                                // blocking re-resolution (stale emoji until restart).
                                                onClearWebCache = {
                                                    graph.webCustomEmojiBridge.reset()
                                                    graph.webFeedSource.clearCacheAndRefresh()
                                                },
                                                ignoredChannels = graph.ignoredChannels,
                                                mutedWords = graph.mutedWords,
                                                // Guest-mode resolver: walk the in-memory channels
                                                // list for a row whose username hashes to the given
                                                // chatId. Cheap — typical subscription set is < 200,
                                                // resolution happens once per hidden chatId on screen
                                                // entry, and the StateFlow is already a snapshot the
                                                // composable holds.
                                                webChannelByChatId = { chatId ->
                                                    graph.webFeedSource.channels.value
                                                        .firstOrNull {
                                                            dev.lyo.hortay.data.web.WebPostAdapter.stableChatId(
                                                                it.info.username,
                                                            ) == chatId
                                                        }
                                                        ?.let {
                                                            dev.lyo.hortay.ui.settings.WebChannelDescriptor(
                                                                title = it.info.title,
                                                                username = it.info.username,
                                                            )
                                                        }
                                                },
                                                userMessages = graph.userMessages,
                                                webNotifyChannelCount = webNotifyChannelCount,
                                                feedGroupingState = graph.feedGroupingState,
                                                embeddingModelStore = graph.embeddingModelStore,
                                                embedderHolder = graph.embedderHolder,
                                            )
                                        }
                                    }
                                }
                            }
                            }
                        }

                        entry<WebChannelKey> { key ->
                            WebChannelScreen(
                                username = key.username,
                                graph = graph,
                                contentPadding = detailContentPadding,
                                onBack = { popNav() },
                                onPostClick = onGuestPostClick,
                                feedOrder = feedOrder,
                                targetMessageId = key.targetMessageId,
                                onChannelOpen = onFeedChannelOpen,
                                onReportClick = onGuestReport,
                                onShowFullPost = onGuestShowFull,
                                onOpenMedia = { backStack.add(WebChannelMediaKey(username = key.username)) },
                            )
                        }

                        entry<WebChannelMediaKey> { key ->
                            WebChannelMediaScreen(
                                username = key.username,
                                graph = graph,
                                contentPadding = detailContentPadding,
                                onBack = { popNav() },
                            )
                        }

                        entry<CommentsKey> { key ->
                            GuestCommentsEntry(
                                post = key.anchor,
                                heroAnchorY = key.heroAnchorY,
                                graph = graph,
                                onDismiss = { popNav() },
                                onSignIn = onGuestSignIn,
                                onChannelOpen = onFeedChannelOpen,
                            )
                        }

                        entry<TranscriptionSettingsKey> {
                            dev.lyo.hortay.ui.transcribe.TranscriptionSettingsScreen(
                                transcription = graph.voiceTranscription,
                                contentPadding = detailContentPadding,
                                onBack = { popNav() },
                            )
                        }
                        // Defensive self-healing entries for the auth-mode keys. They are owned by
                        // MainScaffold and never pushed here, but the back stack is shared (see
                        // [AppGraph.backStack] + file KDoc) so a foreign key can briefly survive an
                        // auth→guest mode flip on the first frame after MainActivity re-routes. NavDisplay
                        // requires an entry for every key on the stack; these render nothing and pop
                        // themselves, healing the stack to a valid guest state (the Nav3 equivalent of the
                        // old guest renderer's defensive `is`-skip).
                        entry<ChannelKey> { LaunchedEffect(Unit) { popNav() } }
                        entry<ChannelMediaKey> { LaunchedEffect(Unit) { popNav() } }
                        entry<ArchiveKey> { LaunchedEffect(Unit) { popNav() } }
                        entry<ArchiveSettingsKey> { LaunchedEffect(Unit) { popNav() } }
                        entry<StoriesKey> {
                            val digest by graph.guestStoriesRepository.digest.collectAsStateWithLifecycle()
                            val updating by graph.guestStoriesRepository.updating.collectAsStateWithLifecycle()
                            val prefs by graph.settingsStore.storiesPrefs.collectAsStateWithLifecycle()
                            val smartWork by graph.embedderHolder.workStatus.state.collectAsStateWithLifecycle()
                            dev.lyo.hortay.ui.stories.StoriesListScreen(
                                digest = digest,
                                updating = updating,
                                onBack = { popNav() },
                                onOpenStory = onGuestOpenStory,
                                onMarkRead = { story ->
                                    graph.session.scope.launch { graph.guestStoriesRepository.markRead(story) }
                                },
                                // A lone popular post: open it with its comments, as a feed tap does.
                                onOpenPost = onGuestPostClick,
                                contentPadding = detailContentPadding,
                                minSources = digest?.minSources ?: prefs.minSources,
                                modelProgress = (smartWork as? dev.lyo.hortay.data.embed.SmartWorkState.Working)
                                    ?.takeIf { it.total > 0 }
                                    ?.let { it.done.toFloat() / it.total },
                            )
                        }
                        entry<StoryKey> { key ->
                            val digest by graph.guestStoriesRepository.digest.collectAsStateWithLifecycle()
                            dev.lyo.hortay.ui.stories.StoryScreen(
                                storyId = key.storyId,
                                digest = digest,
                                onBack = { popNav() },
                                // A followed channel opens at the post; any other goes to t.me.
                                onOpenPost = { chatId, messageId -> onFeedChannelOpen(chatId, messageId) },
                                onMarkRead = { story ->
                                    graph.session.scope.launch { graph.guestStoriesRepository.markRead(story) }
                                },
                                contentPadding = detailContentPadding,
                            )
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )

                // Detail screens: mini-player above the system bar inset; [detailContentPadding]
                // already reserves its height.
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
                        stripModifier = Modifier
                            .navigationBarsPadding()
                            .padding(horizontal = HortaySpacing.lg)
                            .padding(bottom = HortaySpacing.sm),
                    )
                }

                // A round video playing with its bubble off screen floats here, over every
                // scene; on Home it rests above the floating tab bar. Guest tracks have no
                // source post, so there is no jump to it.
                FloatingVideoNote(
                    bottomReserved = navBarClearance,
                )
            }
            }
        }

        if (addSheetOpen) {
            AddChannelSheet(
                feedSource = graph.webFeedSource,
                repository = graph.webRepository,
                client = graph.webClient,
                suggestionsRepo = graph.channelSuggestions,
                locale = locale,
                // One-shot: clear the prefill on dismiss so a manual reopen lands
                // back on the clipboard auto-paste path instead of looping the user
                // through the same deep-link target every time they tap "Add channel".
                onDismiss = {
                    addSheetOpen = false
                    deepLinkPrefill = null
                },
                onSignIn = { scope.launch { graph.guestMode.setGuest(false) } },
                prefilledUsername = deepLinkPrefill,
            )
        }

        // Cross-channel local search overlay. Lives at the scaffold level (not as
        // a tab) so it can grab the full screen, including the area normally
        // occupied by the FloatingNavBar — search-as-an-overlay is the canonical
        // Material 3 pattern, and pinning it under nav would make the keyboard
        // collide with results.
        if (searchOverlay.isOpen) {
            WebSearchScreen(
                state = searchOverlay,
                repository = graph.webRepository,
                bookmarks = graph.bookmarkStore,
                onDismiss = { searchOverlay.close() },
                // A result opens the guest post detail (the post with its public comments);
                // Back from it reopens search. A post with no channel handle has no thread to
                // read, so it keeps the t.me fallback inside WebSearchScreen.
                onOpenPost = { post ->
                    if (post.senderHandle.isNullOrBlank()) {
                        scope.launch {
                            dev.lyo.hortay.ui.actions.PostActions.openInTelegram(context, null, post)
                        }
                    } else {
                        pushOverSearch(CommentsKey(anchor = post))
                    }
                },
            )
        }

        // Instruction dialog: shown after guest-mode delegation opens Telegram or a
        // web tab. Tells the user how to complete the report in the external surface.
        if (showReportInstruction) {
            ReportInstructionDialog(onDismiss = { showReportInstruction = false })
        }
    }
    }
}

/**
 * Guest-mode post detail: [dev.lyo.hortay.ui.comments.CommentsScreen] over a
 * [WebCommentsThread] for the post's channel. Guest mode has no TDLib session, so there is
 * no CommentsRepository and no PostsRepository to live-sync the anchor against — the
 * frozen CommentsKey snapshot is the anchor, and the thread comes from the public widget.
 *
 * The thread lives in this entry's composition scope: leaving the screen cancels its
 * requests and its live poll. A post without a channel handle (never produced by the
 * guest adapter) gets no thread and the screen shows its failure state.
 */
@Composable
private fun GuestCommentsEntry(
    post: TimelinePost,
    heroAnchorY: Int?,
    graph: dev.lyo.hortay.AppGraph,
    onDismiss: () -> Unit,
    onSignIn: () -> Unit,
    onChannelOpen: (chatId: Long, messageId: Long?) -> Unit,
) {
    val threadScope = rememberCoroutineScope()
    val resources = androidx.compose.ui.platform.LocalContext.current.resources
    val channel = post.senderHandle?.removePrefix("@")?.lowercase()
    val thread = remember(channel, post.id) {
        channel?.let {
            WebCommentsThread(
                client = graph.webDiscussion,
                channel = it,
                postId = post.id,
                strings = resources.toStringResolver(),
                scope = threadScope,
            )
        }
    }
    val reactionNudge = dev.lyo.hortay.ui.timeline.rememberGuestReactionNudge()
    dev.lyo.hortay.ui.comments.CommentsScreen(
        post = post,
        repo = null,
        feedRepo = null,
        onDismiss = onDismiss,
        bookmarks = graph.bookmarkStore,
        onBeforeSave = { p -> channel == null || graph.storeBeforeSaving(channel, p, resources) },
        onReactionToggle = { _, _, _, _, _ -> reactionNudge() },
        onPollVote = { _, _, _ -> reactionNudge() },
        guestThread = thread,
        onSignIn = onSignIn,
        heroAnchorY = heroAnchorY,
        // The anchor's reply quote: peek at the parent, then "Go to post" opens its channel
        // on it (a followed one in-app, any other on t.me).
        onQuotedSourceClick = { anchor ->
            anchor.reply?.let { onChannelOpen(it.replyToChatId, it.replyToMessageId) }
        },
        replyPeekLoader = graph.webFeedSource::peekPost,
    )
}

/** What the guest Feed tab shows: nothing yet (count unknown), the channel picker, or the feed. */
private enum class GuestFeedMode { Unknown, Picker, Feed }
