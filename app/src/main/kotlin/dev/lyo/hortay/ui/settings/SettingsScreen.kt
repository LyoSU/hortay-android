@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.settings

import android.os.Build
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import dev.lyo.hortay.R
import dev.lyo.hortay.data.AutoDownloadStore
import dev.lyo.hortay.data.ChannelActionsRepository
import dev.lyo.hortay.data.FeedOrder
import dev.lyo.hortay.data.IgnoredChannelsStore
import dev.lyo.hortay.data.PeerNameColor
import dev.lyo.hortay.data.SettingsStore
import dev.lyo.hortay.data.StatsRepository
import dev.lyo.hortay.data.UserMessageBus
import dev.lyo.hortay.ui.components.HortayTopBar
import dev.lyo.hortay.ui.components.HortayTopBarSize
import dev.lyo.hortay.data.resolveEmojiStatusId
import dev.lyo.hortay.ui.components.PremiumStatusBadge
import dev.lyo.hortay.ui.media.TdAvatar
import dev.lyo.hortay.ui.theme.HortaySpacing
import dev.lyo.hortay.ui.theme.profileCoverBrush
import dev.lyo.hortay.ui.theme.profileOnCoverColor
import org.drinkless.tdlib.TdApi
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import androidx.compose.runtime.LaunchedEffect
import dev.lyo.hortay.ui.main.LocalTabReselect
import dev.lyo.hortay.ui.main.NavTab
import kotlinx.coroutines.launch

/**
 * Single Settings screen used by both TDLib and guest (anonymous) modes.
 *
 * Mode is encoded by which optional services are passed:
 *   - [stats] non-null + [onLogout] non-null → authenticated TDLib mode.
 *     Renders Traffic + Storage cards backed by [StatsRepository], a Logout
 *     row, and the version row.
 *   - [stats] null + [onSignIn] non-null + [onClearWebCache] non-null → guest
 *     mode. Renders a "Sign in to Telegram" CTA, a guest-mode "Clear cache"
 *     row that wipes web.db, a privacy footer, and the version row.
 *
 * Why a single Composable rather than two: section labels, dividers, the
 * SettingsRow chip and the TopAppBar are identical across modes. Branching at
 * the data-source level (which sections render) keeps every visual primitive
 * in one place.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: SettingsStore,
    stats: StatsRepository?,
    contentPadding: PaddingValues,
    onLogout: (() -> Unit)? = null,
    onSignIn: (() -> Unit)? = null,
    onClearWebCache: (suspend () -> Unit)? = null,
    autoDownload: AutoDownloadStore? = null,
    /**
     * Authenticated user shown in the TG-style hero header (avatar + name +
     * @handle / phone). Null in guest mode and during the cold-start window
     * before [TdApi.GetMe] resolves; in either case the hero block is skipped
     * and the screen opens directly with the section grouping.
     */
    me: TdApi.User? = null,
    /**
     * Hidden-channels store. Surfaces a "Hidden channels (N)" row + manage
     * sub-screen. Optional so a test harness or a stripped build can drop it
     * without rewiring the call sites.
     */
    ignoredChannels: IgnoredChannelsStore? = null,
    /** Word-filter store behind the "Word filter" row and its sub-screen. */
    mutedWords: dev.lyo.hortay.data.MutedWordsStore? = null,
    /**
     * TDLib resolver for the Hidden Channels sub-screen — resolves channel
     * title / handle for each hidden chatId. Null in guest mode (the
     * web-channel resolver below covers that path).
     */
    channelActions: ChannelActionsRepository? = null,
    /**
     * Guest-mode resolver for the Hidden Channels sub-screen. Looks up a
     * channel by its stable hash-derived chatId from
     * [dev.lyo.hortay.data.web.WebPostAdapter.stableChatId]. Null in TDLib mode.
     */
    webChannelByChatId: ((Long) -> WebChannelDescriptor?)? = null,
    /**
     * Process-wide bus used to surface a confirmation snackbar after the user
     * flips the feed-order toggle. Optional so a test harness can omit it —
     * the toggle still persists the preference, just without the toast.
     */
    userMessages: UserMessageBus? = null,
    /**
     * Opens the post-archive settings screen. Wired in TDLib mode via ArchiveSettingsKey;
     * null in guest mode (archive requires an authenticated session).
     */
    onNavigateToArchiveSettings: (() -> Unit)? = null,
    /**
     * True when the post archive is enabled, so logging out will irreversibly wipe
     * the locally-stored edit/delete history (cleared in [AppGraph.runLogoutCleanup]).
     * Drives the logout dialog to add a data-loss warning — but only for users who
     * actually opted into archiving, so the 99% with it off see the plain message.
     */
    archiveLossOnLogout: Boolean = false,
    /**
     * Proxy support, in both modes: TDLib uses it for MTProto, and the app's own HTTPS (guest
     * mode's `t.me/s/` pages and media) follows it through
     * [dev.lyo.hortay.data.proxy.WebProxyRouting] — SOCKS5 and HTTP-with-CONNECT only, which
     * the Proxy screen spells out in guest mode. When null the Privacy page hides its proxy row.
     */
    proxy: dev.lyo.hortay.data.proxy.ProxyRepository? = null,
    /**
     * Pre-warmed [SettingsStore.archiveInAllFeed] ([dev.lyo.hortay.AppGraph.archiveInAllFeedState]).
     * Passed instead of collecting the cold flow with a guessed `initialValue`, which made the
     * toggle flick from off to on when the screen opened for a user who had it on. TDLib mode
     * only; when null (guest mode — no Telegram chat lists, so no archive) the row is hidden.
     */
    archiveInAllFeedState: StateFlow<Boolean>? = null,
    /** Pre-warmed [SettingsStore.groupFeed]; null hides the row (guest mode). */
    groupFeedState: StateFlow<Boolean>? = null,
    /**
     * Guest mode only: how many channels have new-post notifications on. Non-null shows the
     * Notifications section ([WebNotifySection]).
     */
    webNotifyChannelCount: kotlinx.coroutines.flow.Flow<Int>? = null,
) {
    // Settings sub-screens run on a NESTED Navigation 3 NavDisplay over a LOCAL back stack (not
    // the app-wide [dev.lyo.hortay.AppGraph.backStack]): the Settings master/detail is
    // self-contained and its sub-pages carry settings-only dependencies that don't belong on the
    // global stack. [SettingsNavKey.Main] is the always-present root; sub-pages push on top as
    // opaque full-screen scenes. NavDisplay owns predictive back (replacing the hand-rolled
    // PredictiveBackHandler + graphicsLayer peek) and its saveable-state decorator preserves the
    // Main page's scroll across a sub-screen round-trip. Plain `remember` (NOT rememberSaveable):
    // process death returns to Main, the same cold-launch-to-top rule the feed and top-level nav
    // follow. While at Main (size 1) NavDisplay doesn't consume back, so it falls through to the
    // host scaffold (→ Feed tab); a deeper page pops first.
    val settingsBackStack = remember { mutableStateListOf<SettingsNavKey>(SettingsNavKey.Main) }
    val pop: () -> Unit = {
        if (settingsBackStack.size > 1) settingsBackStack.removeAt(settingsBackStack.lastIndex)
    }
    // Re-tapping the active Profile tab returns to the Settings root; [SettingsMain] scrolls
    // itself to the top on the same signal.
    val reselect = LocalTabReselect.current
    LaunchedEffect(reselect) {
        reselect?.events?.filter { it == NavTab.Profile }?.collect {
            while (settingsBackStack.size > 1) settingsBackStack.removeAt(settingsBackStack.lastIndex)
        }
    }

    NavDisplay(
        backStack = settingsBackStack,
        onBack = { pop() },
        modifier = Modifier.fillMaxSize(),
        entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator()),
        // Same bare horizontal shared-axis as the app's top-level NavDisplay (see MainScaffold):
        // detail slides in from the side, the page below parallaxes a third so a predictive-back
        // swipe moves both layers. All three specs BARE so the predictive seek tracks the finger
        // smoothly — a spring spec here jerks the drag (see MainScaffold's spec KDoc).
        transitionSpec = {
            slideInHorizontally { it } togetherWith slideOutHorizontally { -it / 3 }
        },
        popTransitionSpec = {
            slideInHorizontally { -it / 3 } togetherWith slideOutHorizontally { it }
        },
        predictivePopTransitionSpec = {
            slideInHorizontally { -it / 3 } togetherWith slideOutHorizontally { it }
        },
        entryProvider = entryProvider {
            entry<SettingsNavKey.Main> {
                SettingsMain(
                    settings = settings,
                    contentPadding = contentPadding,
                    scrollState = rememberScrollState(),
                    onLogout = onLogout,
                    onSignIn = onSignIn,
                    ignoredChannels = ignoredChannels,
                    onOpenHiddenChannels = { settingsBackStack.add(SettingsNavKey.HiddenChannels) },
                    mutedWords = mutedWords,
                    onOpenMutedWords = { settingsBackStack.add(SettingsNavKey.MutedWords) },
                    onOpenDataStorage = { settingsBackStack.add(SettingsNavKey.DataStorage) },
                    onOpenPrivacy = { settingsBackStack.add(SettingsNavKey.Privacy) },
                    onOpenProxy = proxy?.let { { settingsBackStack.add(SettingsNavKey.Proxy) } },
                    onOpenAbout = { settingsBackStack.add(SettingsNavKey.About) },
                    me = me,
                    userMessages = userMessages,
                    onNavigateToArchiveSettings = onNavigateToArchiveSettings,
                    archiveLossOnLogout = archiveLossOnLogout,
                    // [channelActions] is the TDLib-mode marker (null in guest mode).
                    archiveInAllFeedState = archiveInAllFeedState.takeIf { channelActions != null },
                    groupFeedState = groupFeedState.takeIf { channelActions != null },
                    emojiStyleAvailable = stats != null,
                    webNotifyChannelCount = webNotifyChannelCount,
                )
            }
            entry<SettingsNavKey.AutoDownload> {
                autoDownload?.let { store ->
                    AutoDownloadHost(store = store, contentPadding = contentPadding, onBack = pop)
                }
            }
            entry<SettingsNavKey.HiddenChannels> {
                ignoredChannels?.let { store ->
                    HiddenChannelsScreen(
                        store = store,
                        contentPadding = contentPadding,
                        onBack = pop,
                        channelActions = channelActions,
                        webChannelByChatId = webChannelByChatId,
                    )
                }
            }
            entry<SettingsNavKey.MutedWords> {
                mutedWords?.let { store ->
                    MutedWordsScreen(store = store, contentPadding = contentPadding, onBack = pop)
                }
            }
            entry<SettingsNavKey.DataStorage> {
                DataStorageScreen(
                    stats = stats,
                    contentPadding = contentPadding,
                    onClearWebCache = onClearWebCache,
                    autoDownloadAvailable = autoDownload != null,
                    onOpenAutoDownload = { settingsBackStack.add(SettingsNavKey.AutoDownload) },
                    onBack = pop,
                )
            }
            entry<SettingsNavKey.Privacy> {
                PrivacyScreen(
                    settings = settings,
                    contentPadding = contentPadding,
                    privacyTogglesAvailable = stats != null,
                    // Guest mode is the one with a web cache to clear (see the class KDoc).
                    countViewsAvailable = onClearWebCache != null,
                    onOpenProxy = proxy?.let { { settingsBackStack.add(SettingsNavKey.Proxy) } },
                    onBack = pop,
                )
            }
            entry<SettingsNavKey.Proxy> {
                proxy?.let { repo ->
                    ProxyScreen(
                        repo = repo,
                        contentPadding = contentPadding,
                        onBack = pop,
                        // Guest mode is the one with a web cache to clear (see the class KDoc).
                        readingWithoutAccount = onClearWebCache != null,
                    )
                }
            }
            entry<SettingsNavKey.About> {
                AboutScreen(contentPadding = contentPadding, onBack = pop)
            }
        },
    )
}

/**
 * In-tab settings sub-screen key for the nested NavDisplay's entryProvider. [Main] is the
 * always-present root; the rest push on top as opaque full-screen scenes. Data&storage →
 * AutoDownload is a two-deep path — the saveable-state decorator preserves both so a
 * predictive-back drag peeks the real parent beneath, not a blank.
 */
private sealed interface SettingsNavKey : NavKey {
    data object Main : SettingsNavKey
    data object DataStorage : SettingsNavKey
    data object Privacy : SettingsNavKey
    data object Proxy : SettingsNavKey
    data object About : SettingsNavKey
    data object HiddenChannels : SettingsNavKey
    data object MutedWords : SettingsNavKey
    data object AutoDownload : SettingsNavKey
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsMain(
    settings: SettingsStore,
    contentPadding: PaddingValues,
    /** Hoisted at [SettingsScreen] scope so the page scroll survives a sub-screen round-trip. */
    scrollState: ScrollState,
    onLogout: (() -> Unit)?,
    onSignIn: (() -> Unit)?,
    ignoredChannels: IgnoredChannelsStore?,
    onOpenHiddenChannels: () -> Unit,
    mutedWords: dev.lyo.hortay.data.MutedWordsStore?,
    onOpenMutedWords: () -> Unit,
    onOpenDataStorage: () -> Unit,
    onOpenPrivacy: () -> Unit,
    /** Opens the proxy page; null (no proxy support) hides the top-level row. */
    onOpenProxy: (() -> Unit)?,
    onOpenAbout: () -> Unit,
    me: TdApi.User?,
    userMessages: UserMessageBus?,
    onNavigateToArchiveSettings: (() -> Unit)? = null,
    archiveLossOnLogout: Boolean = false,
    /** TDLib mode only — guest mode has no Telegram chat lists, so no archive. Null hides the row. */
    archiveInAllFeedState: StateFlow<Boolean>? = null,
    /** Pre-warmed [SettingsStore.groupFeed]; null hides the row (guest mode). */
    groupFeedState: StateFlow<Boolean>? = null,
    /** TDLib mode only — shows the reaction emoji style choice. */
    emojiStyleAvailable: Boolean = false,
    /** Guest mode only; see [SettingsScreen]. */
    webNotifyChannelCount: kotlinx.coroutines.flow.Flow<Int>? = null,
) {
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    var confirmLogout by remember { mutableStateOf(false) }
    // Re-tapping the active Profile tab scrolls back to the top and re-expands the large title
    // (a programmatic scroll never reaches the top bar's nested-scroll connection).
    val reselect = LocalTabReselect.current
    LaunchedEffect(reselect, scrollState) {
        reselect?.events?.filter { it == NavTab.Profile }?.collect {
            scrollBehavior.state.heightOffset = 0f
            scrollState.animateScrollTo(0)
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            HortayTopBar(
                title = { SettingsTopBarTitle(stringResource(R.string.settings_profile_title)) },
                subtitleSlot = { SettingsTopBarSubtitle(stringResource(R.string.settings_subtitle_profile)) },
                size = HortayTopBarSize.Large,
                scrollBehavior = scrollBehavior,
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        // Outer column scrolls across the FULL width (so a drag in a tablet's side margin still
        // scrolls); the inner column carries the content, capped at [SETTINGS_WIDTH_CAP] and
        // centred — the same reading-width cap the feed applies. On phones the cap never binds.
        Column(
            modifier = Modifier
                .fillMaxSize()
                // verticalScroll is essential here: the content overflows shorter phones, and
                // a non-scrollable Column would silently clip the "Вийти" / "Версія" rows below
                // the fold. The state is hoisted (param) so it isn't reset on a sub-screen return.
                .verticalScroll(scrollState)
                .padding(
                    start = HortaySpacing.lg,
                    end = HortaySpacing.lg,
                    top = padding.calculateTopPadding(),
                    bottom = contentPadding.calculateBottomPadding() + HortaySpacing.lg,
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = SETTINGS_WIDTH_CAP)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(HortaySpacing.md),
            ) {
                // ---- Hero block: TG-style profile card -----------------------------------
                // Anchors the screen the same way Telegram's own Settings → Profile does:
                // the user sees who they're signed in as before any settings rows. Skipped
                // in guest mode (no [TdApi.User] to render) and during the cold-start
                // window between AuthStage.Ready and the first GetMe — both surface as
                // [me] == null, which collapses to "no hero, start directly with the
                // section grouping" instead of stubbing fake data.
                if (me != null) {
                    ProfileHero(me)
                    Spacer(Modifier.height(HortaySpacing.xs))
                }

                // Pre-warmed by SettingsStore (same StateFlow MainActivity themes the window from),
                // so the segmented controls open on the persisted choice instead of flicking.
                val appearance by settings.appearanceState.collectAsStateWithLifecycle()

                // ---- Update offer (GitHub builds only; hides itself otherwise) ----------
                dev.lyo.hortay.ui.update.UpdateBanner()

                // ---- Appearance -------------------------------------------------------
                SectionLabel(stringResource(R.string.settings_section_appearance))
                SettingsGroup {
                    ThemeModeRows(
                        current = appearance.themeMode,
                        onSelect = { mode -> if (mode != appearance.themeMode) scope.launch { settings.setThemeMode(mode) } },
                    )
                    // Shown only while the app is actually dark: under "System" on a light phone the
                    // switch changed nothing visible and read as a broken control.
                    if (appearance.themeMode.isDark(systemDark = isSystemInDarkTheme())) {
                        PureBlackRow(
                            enabled = appearance.pureBlack,
                            onToggle = { next -> if (next != appearance.pureBlack) scope.launch { settings.setPureBlack(next) } },
                        )
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val currentDynamicColor by settings.dynamicColor.collectAsStateWithLifecycle(false)
                        DynamicColorRow(
                            enabled = currentDynamicColor,
                            onToggle = { next -> if (next != currentDynamicColor) scope.launch { settings.setDynamicColor(next) } },
                        )
                    }
                    // TDLib mode only: guest mode has no session to resolve Telegram's reaction
                    // artwork from and always draws the system emoji font.
                    if (emojiStyleAvailable) {
                        val emojiStyle by settings.emojiStyleState.collectAsStateWithLifecycle()
                        EmojiStyleRows(
                            current = emojiStyle,
                            onSelect = { style -> if (style != emojiStyle) scope.launch { settings.setEmojiStyle(style) } },
                        )
                    }
                    LanguageRow()
                }

                // ---- Reading ----------------------------------------------------------
                val currentSnapScroll by settings.snapScroll.collectAsStateWithLifecycle(false)
                val currentInlineAutoplay by settings.inlineVideoAutoplay.collectAsStateWithLifecycle(true)
                Spacer(Modifier.height(HortaySpacing.xs))
                SectionLabel(stringResource(R.string.settings_section_reading))
                SettingsGroup {
                    TextSizeRows(
                        current = appearance.textSize,
                        onSelect = { size -> if (size != appearance.textSize) scope.launch { settings.setTextSize(size) } },
                    )
                    SnapScrollRow(
                        enabled = currentSnapScroll,
                        onToggle = { next -> if (next != currentSnapScroll) scope.launch { settings.setSnapScroll(next) } },
                    )
                    InlineAutoplayRow(
                        enabled = currentInlineAutoplay,
                        onToggle = { next -> if (next != currentInlineAutoplay) scope.launch { settings.setInlineVideoAutoplay(next) } },
                    )
                }

                // ---- Feed -------------------------------------------------------------
                val currentFeedOrder by settings.feedOrder.collectAsStateWithLifecycle(FeedOrder.OldestUnreadFirst)
                Spacer(Modifier.height(HortaySpacing.xs))
                SectionLabel(stringResource(R.string.settings_section_feed))
                val feedOrderToNewestSnackbar = stringResource(R.string.settings_feed_order_snackbar_to_newest)
                val feedOrderToOldestSnackbar = stringResource(R.string.settings_feed_order_snackbar_to_oldest)
                SettingsGroup {
                    FeedOrderRows(
                        current = currentFeedOrder,
                        onSelect = { order ->
                            if (order != currentFeedOrder) {
                                scope.launch { settings.setFeedOrder(order) }
                                userMessages?.post(
                                    text = when (order) {
                                        FeedOrder.Newest -> feedOrderToNewestSnackbar
                                        FeedOrder.OldestUnreadFirst -> feedOrderToOldestSnackbar
                                    },
                                    severity = UserMessageBus.Severity.Info,
                                )
                            }
                        },
                    )
                    if (groupFeedState != null) {
                        val currentGroupFeed by groupFeedState.collectAsStateWithLifecycle()
                        GroupFeedRow(
                            enabled = currentGroupFeed,
                            onToggle = { next -> if (next != currentGroupFeed) scope.launch { settings.setGroupFeed(next) } },
                        )
                    }
                    // Reactions need an account, so the gesture is offered where the other
                    // signed-in feed rows are (groupFeedState is null in guest mode).
                    if (groupFeedState != null) {
                        val quickReaction by settings.quickReactionState.collectAsStateWithLifecycle()
                        QuickReactionRow(
                            current = quickReaction,
                            onEnabledChange = { on -> scope.launch { settings.setQuickReactionEnabled(on) } },
                            onPick = { emoji -> if (emoji != quickReaction) scope.launch { settings.setQuickReaction(emoji) } },
                        )
                    }
                    if (archiveInAllFeedState != null) {
                        val currentArchiveInAll by archiveInAllFeedState.collectAsStateWithLifecycle()
                        ArchiveInAllFeedRow(
                            enabled = currentArchiveInAll,
                            onToggle = { next -> if (next != currentArchiveInAll) scope.launch { settings.setArchiveInAllFeed(next) } },
                        )
                    }
                    if (ignoredChannels != null) {
                        val hidden by ignoredChannels.ignored.collectAsStateWithLifecycle(initialValue = persistentSetOf())
                        SettingsRow(
                            symbol = "visibility_off",
                            title = stringResource(R.string.settings_hidden_channels_title),
                            subtitle = if (hidden.isEmpty()) {
                                stringResource(R.string.settings_hidden_channels_subtitle_empty)
                            } else {
                                pluralStringResource(R.plurals.settings_hidden_channels_count, hidden.size, hidden.size)
                            },
                            chevron = true,
                            grouped = true,
                            onClick = onOpenHiddenChannels,
                        )
                    }
                    if (mutedWords != null) {
                        val muted by mutedWords.words.collectAsStateWithLifecycle(initialValue = persistentSetOf())
                        SettingsRow(
                            symbol = "block",
                            title = stringResource(R.string.settings_muted_words_title),
                            subtitle = if (muted.isEmpty()) {
                                stringResource(R.string.settings_muted_words_subtitle_empty)
                            } else {
                                pluralStringResource(R.plurals.settings_muted_words_count, muted.size, muted.size)
                            },
                            chevron = true,
                            grouped = true,
                            onClick = onOpenMutedWords,
                        )
                    }
                }

                // ---- Notifications (guest mode) ----------------------------------------
                if (webNotifyChannelCount != null) {
                    WebNotifySection(settings = settings, notifyChannelCount = webNotifyChannelCount)
                }

                // ---- Categories (drill into sub-screens) ------------------------------
                // Data & storage → (post archive) → Privacy → Connection & proxy → About.
                Spacer(Modifier.height(HortaySpacing.sm))
                Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                    // Index/count computed so the grouped card rounds correctly across the
                    // mode-conditional rows. Data&storage is always present (TDLib stats OR
                    // guest clear-cache); Archive only in TDLib mode.
                    val total = 3 + (if (onNavigateToArchiveSettings != null) 1 else 0) +
                        (if (onOpenProxy != null) 1 else 0)
                    var i = 0
                    SettingsRow(
                        symbol = "storage",
                        title = stringResource(R.string.settings_category_data_title),
                        subtitle = stringResource(R.string.settings_category_data_subtitle),
                        chevron = true, index = i++, count = total,
                        onClick = onOpenDataStorage,
                    )
                    if (onNavigateToArchiveSettings != null) {
                        // "history", not "delete_sweep": the archive row is about keeping
                        // edit/delete history, and a trash glyph read as "wipe my data" —
                        // the opposite of what the tap does.
                        SettingsRow(
                            symbol = "history",
                            title = stringResource(R.string.settings_archive_title),
                            subtitle = stringResource(R.string.archive_master_subtitle),
                            chevron = true, index = i++, count = total,
                            onClick = onNavigateToArchiveSettings,
                        )
                    }
                    SettingsRow(
                        symbol = "shield",
                        title = stringResource(R.string.settings_section_privacy),
                        // Invisible reading is a signed-in setting; the guest page holds
                        // "Count my views", the proxy and the policies instead.
                        subtitle = stringResource(
                            if (onSignIn != null) {
                                R.string.settings_category_privacy_subtitle_guest
                            } else {
                                R.string.settings_category_privacy_subtitle
                            },
                        ),
                        chevron = true, index = i++, count = total,
                        onClick = onOpenPrivacy,
                    )
                    // Top-level as well as under Privacy → Connection: a reader on a network
                    // that blocks Telegram looks for "proxy" on the main page, not inside
                    // Privacy. Same destination either way.
                    if (onOpenProxy != null) {
                        SettingsRow(
                            symbol = "vpn_key",
                            title = stringResource(R.string.chrome_settings_connection_title),
                            subtitle = stringResource(R.string.proxy_row_subtitle),
                            chevron = true, index = i++, count = total,
                            onClick = onOpenProxy,
                        )
                    }
                    SettingsRow(
                        symbol = "info",
                        title = stringResource(R.string.settings_section_about),
                        subtitle = stringResource(R.string.settings_category_about_summary),
                        chevron = true, index = i++, count = total,
                        onClick = onOpenAbout,
                    )
                }

                // ---- Account ----------------------------------------------------------
                Spacer(Modifier.height(HortaySpacing.sm))
                SectionLabel(stringResource(R.string.settings_section_account))
                if (onLogout != null) {
                    SettingsRow(
                        symbol = "logout",
                        title = stringResource(R.string.settings_logout_title),
                        subtitle = stringResource(R.string.settings_logout_subtitle),
                        tint = MaterialTheme.colorScheme.error,
                        onClick = { confirmLogout = true },
                    )
                }
                if (onSignIn != null) {
                    SettingsRow(
                        symbol = "login",
                        title = stringResource(R.string.web_settings_signin),
                        subtitle = stringResource(R.string.web_settings_signin_helper),
                        onClick = onSignIn,
                    )
                }
            }
        }
    }

    if (confirmLogout && onLogout != null) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            confirmButton = {
                TextButton(onClick = {
                    confirmLogout = false
                    onLogout()
                }) { Text(stringResource(R.string.settings_logout_confirm), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmLogout = false }) { Text(stringResource(R.string.settings_logout_cancel)) }
            },
            title = { Text(stringResource(R.string.settings_logout_dialog_title)) },
            text = {
                Text(
                    stringResource(
                        if (archiveLossOnLogout) {
                            R.string.settings_logout_dialog_text_archive
                        } else {
                            R.string.settings_logout_dialog_text
                        },
                    ),
                )
            },
        )
    }
}

/**
 * Max width of the Settings content column on tablets / desktop windows — the same 640 dp
 * reading-width cap the feed uses (`READING_WIDTH_CAP` in `ui/timeline/TimelineFeedColumn.kt`),
 * mirrored here so Settings doesn't reach into the timeline package. Never binds on phones.
 */
private val SETTINGS_WIDTH_CAP = 640.dp

// ---- Profile hero ------------------------------------------------------------

/**
 * TG-style "this is you" header card. Mirrors the layout of Telegram's own
 * Settings → Profile entry: a circular avatar pyramid (initial letter → minithumb →
 * small file) on the left, display name + secondary handle/phone on the right.
 *
 * Display name composition follows Telegram's own resolution: `firstName lastName`
 * trimmed; falls back to `@activeUsername` when both name fields are empty (an
 * uncommon but legitimate state for accounts that signed up with a username
 * only). The premium star sits next to the name as a tiny tint indicator, same
 * affordance the official client uses.
 *
 * No tap action — Hortay is a reader, not a profile editor. The card reads as
 * an identity badge, not a settings row.
 */
@Composable
private fun ProfileHero(me: TdApi.User) {
    val displayName = remember(me.firstName, me.lastName, me.usernames) {
        val joined = listOf(me.firstName, me.lastName)
            .map { it.orEmpty().trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ")
        joined.ifBlank {
            me.usernames?.activeUsernames?.firstOrNull()?.let { "@$it" }.orEmpty()
        }
    }
    val subtitle = remember(me.phoneNumber, me.usernames) {
        val handle = me.usernames?.activeUsernames?.firstOrNull()
        when {
            !handle.isNullOrBlank() -> "@$handle"
            me.phoneNumber.isNotBlank() -> "+${me.phoneNumber}"
            else -> ""
        }
    }
    val coverBrush = profileCoverBrush(me.profileAccentColorId)
    val onCover = profileOnCoverColor(me.profileAccentColorId)
    // The card is the peer accent, softened ~27% toward `surface` (see profileCoverBrush) so it
    // harmonises with the clean canvas; the name + handle ride on top in an adaptive black/white
    // colour for contrast. extraLarge corners read as a hero, not a list row.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.extraLarge)
            .background(coverBrush)
            .padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 3 dp `surface`-coloured ring separates any avatar colour from any cover colour, so a
        // dark avatar on a dark-ish blended cover (or vice versa) never melts into it.
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surface)
                .padding(3.dp),
        ) {
            TdAvatar(
                name = displayName,
                thumb = me.profilePhoto?.minithumbnail?.data,
                fileId = me.profilePhoto?.small?.id,
                size = 80.dp,
                textStyle = MaterialTheme.typography.headlineSmall,
                nameColor = remember(me.accentColorId, me.upgradedGiftColors) { PeerNameColor.of(me) },
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = displayName,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = onCover,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val emojiStatusId = remember(me.emojiStatus) { resolveEmojiStatusId(me.emojiStatus) }
            if (me.isPremium || emojiStatusId != null) {
                Spacer(Modifier.width(6.dp))
                PremiumStatusBadge(
                    isPremium = me.isPremium,
                    emojiStatusId = emojiStatusId,
                    size = 18.dp,
                )
            }
        }
        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = onCover.copy(alpha = 0.75f),
            )
        }
    }
}
