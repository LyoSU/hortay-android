@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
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
import dev.lyo.hortay.BuildConfig
import dev.lyo.hortay.R
import dev.lyo.hortay.data.about.LicensedComponent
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
import dev.lyo.hortay.ui.components.labelRes
import dev.lyo.hortay.data.resolveEmojiStatusId
import dev.lyo.hortay.ui.components.PremiumStatusBadge
import dev.lyo.hortay.ui.media.TdAvatar
import dev.lyo.hortay.ui.theme.HortaySpacing
import dev.lyo.hortay.ui.theme.LocalHortayDarkTheme
import dev.lyo.hortay.ui.icons.Symbol
import org.drinkless.tdlib.TdApi
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import androidx.compose.runtime.LaunchedEffect
import dev.lyo.hortay.ui.main.LocalTabReselect
import dev.lyo.hortay.ui.main.DetailPlaceholder
import dev.lyo.hortay.ui.main.WindowLayout
import dev.lyo.hortay.ui.main.detailPop
import dev.lyo.hortay.ui.main.detailPush
import dev.lyo.hortay.ui.main.openDetail
import dev.lyo.hortay.ui.main.popToRoot
import dev.lyo.hortay.ui.main.rememberPaneStrategies
import dev.lyo.hortay.ui.main.rememberWindowLayout
import dev.lyo.hortay.ui.main.NavTab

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
     * the Proxy screen spells out in guest mode. When null the Profile page hides its "Connection & proxy" row.
     */
    proxy: dev.lyo.hortay.data.proxy.ProxyRepository? = null,
    /**
     * Pre-warmed [SettingsStore.archiveInAllFeed] ([dev.lyo.hortay.AppGraph.archiveInAllFeedState]).
     * Passed instead of collecting the cold flow with a guessed `initialValue`, which made the
     * toggle flick from off to on when the screen opened for a user who had it on. TDLib mode
     * only; when null (guest mode — no Telegram chat lists, so no archive) the row is hidden.
     */
    archiveInAllFeedState: StateFlow<Boolean>? = null,
    /** TDLib mode only: the "Open on launch" row ([FeedStartTabRow]) of the Feed page. */
    feedStartTabRow: (@Composable () -> Unit)? = null,
    /** Pre-warmed [SettingsStore.feedGrouping]; null hides the rows. Both modes pass it. */
    feedGroupingState: StateFlow<dev.lyo.hortay.data.FeedGrouping>? = null,
    /**
     * Guest mode only: how many channels have new-post notifications on. Non-null shows the
     * Notifications section ([WebNotifySection]).
     */
    webNotifyChannelCount: kotlinx.coroutines.flow.Flow<Int>? = null,
    /** Voice / round-video transcription; non-null shows its row under Data & storage. */
    voiceTranscription: dev.lyo.hortay.data.transcribe.VoiceTranscription? = null,
    /** Smart grouping's model store and embedder; shown with the feed grouping rows (both modes). */
    embeddingModelStore: dev.lyo.hortay.data.embed.EmbeddingModelStore? = null,
    embedderHolder: dev.lyo.hortay.data.embed.EmbedderHolder? = null,
    /**
     * Channels the account reads (joined + followed without joining), shown on the hero card as
     * an "N channels ›" link; 0 hides the link. Signed-in only, like the hero itself.
     */
    channelCount: Int = 0,
    /** Switches the host scaffold to the Channels tab; null hides the hero's channels link. */
    onOpenChannels: (() -> Unit)? = null,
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
    val twoPane = rememberWindowLayout() == WindowLayout.TwoPane
    // A page picked on the Main page: beside it, it replaces the one open there.
    val openFromMain: (SettingsNavKey) -> Unit = { settingsBackStack.openDetail(it, replace = twoPane) }
    // Re-tapping the active Profile tab returns to the Settings root; [SettingsMain] scrolls
    // itself to the top on the same signal.
    val reselect = LocalTabReselect.current
    LaunchedEffect(reselect) {
        reselect?.events?.filter { it == NavTab.Profile }?.collect {
            settingsBackStack.popToRoot()
        }
    }

    NavDisplay(
        backStack = settingsBackStack,
        onBack = { pop() },
        modifier = Modifier.fillMaxSize(),
        entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator()),
        // On a wide window the pages open beside the Main page instead of over it.
        sceneStrategies = rememberPaneStrategies(twoPane) {
            DetailPlaceholder(symbol = "category", text = stringResource(R.string.settings_pane_empty))
        },
        // Same shared axis as the app's top-level NavDisplay, bare specs included.
        transitionSpec = { detailPush() },
        popTransitionSpec = { detailPop() },
        predictivePopTransitionSpec = { detailPop() },
        entryProvider = entryProvider {
            entry<SettingsNavKey.Main> {
                SettingsMain(
                    settings = settings,
                    openPage = if (twoPane) settingsBackStack.getOrNull(1) else null,
                    contentPadding = contentPadding,
                    scrollState = rememberScrollState(),
                    onLogout = onLogout,
                    onSignIn = onSignIn,
                    onOpenAppearance = { openFromMain(SettingsNavKey.Appearance) },
                    onOpenReading = { openFromMain(SettingsNavKey.Reading) },
                    onOpenFeed = { openFromMain(SettingsNavKey.Feed) },
                    onOpenNotifications = webNotifyChannelCount?.let {
                        { openFromMain(SettingsNavKey.Notifications) }
                    },
                    onOpenDataStorage = { openFromMain(SettingsNavKey.DataStorage) },
                    onOpenPrivacy = { openFromMain(SettingsNavKey.Privacy) },
                    onOpenProxy = proxy?.let { { openFromMain(SettingsNavKey.Proxy) } },
                    proxyState = proxy?.state,
                    onOpenAbout = { openFromMain(SettingsNavKey.About) },
                    me = me,
                    onNavigateToArchiveSettings = onNavigateToArchiveSettings,
                    archiveLossOnLogout = archiveLossOnLogout,
                    webNotifyChannelCount = webNotifyChannelCount,
                    channelCount = channelCount,
                    onOpenChannels = onOpenChannels,
                )
            }
            entry<SettingsNavKey.Appearance> {
                AppearanceScreen(
                    settings = settings,
                    contentPadding = contentPadding,
                    emojiStyleAvailable = stats != null,
                    onOpenFeedView = { settingsBackStack.add(SettingsNavKey.FeedView) },
                    onBack = pop,
                )
            }
            entry<SettingsNavKey.Reading> {
                ReadingScreen(settings = settings, contentPadding = contentPadding, onBack = pop)
            }
            entry<SettingsNavKey.Feed> {
                FeedSettingsScreen(
                    settings = settings,
                    contentPadding = contentPadding,
                    onBack = pop,
                    userMessages = userMessages,
                    // [channelActions] is the TDLib-mode marker (null in guest mode).
                    archiveInAllFeedState = archiveInAllFeedState.takeIf { channelActions != null },
                    startTabRow = feedStartTabRow,
                    // Grouping, smart grouping and "Головне" run on the guest feed too.
                    feedGroupingState = feedGroupingState,
                    quickReactionAvailable = channelActions != null,
                    onOpenGrouping = { settingsBackStack.add(SettingsNavKey.Grouping) },
                    ignoredChannels = ignoredChannels,
                    onOpenHiddenChannels = { settingsBackStack.add(SettingsNavKey.HiddenChannels) },
                    mutedWords = mutedWords,
                    onOpenMutedWords = { settingsBackStack.add(SettingsNavKey.MutedWords) },
                    // "For you" topics: signed-in only (the newsfeed needs an account).
                    newsfeed = if (channelActions != null) {
                        (androidx.compose.ui.platform.LocalContext.current.applicationContext as? dev.lyo.hortay.HortayApp)
                            ?.graph?.newsfeedRepository
                    } else {
                        null
                    },
                )
            }
            entry<SettingsNavKey.Grouping> {
                feedGroupingState?.let { state ->
                    GroupingSettingsScreen(
                        settings = settings,
                        feedGroupingState = state,
                        embeddingModelStore = embeddingModelStore,
                        embedderHolder = embedderHolder,
                        contentPadding = contentPadding,
                        onOpenStories = { settingsBackStack.add(SettingsNavKey.Stories) },
                        onBack = pop,
                    )
                }
            }
            entry<SettingsNavKey.Notifications> {
                webNotifyChannelCount?.let { count ->
                    NotificationsScreen(
                        settings = settings,
                        notifyChannelCount = count,
                        contentPadding = contentPadding,
                        onBack = pop,
                    )
                }
            }
            entry<SettingsNavKey.Stories> {
                dev.lyo.hortay.ui.stories.StoriesSettingsScreen(
                    settings = settings,
                    contentPadding = contentPadding,
                    onBack = pop,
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
                    onOpenTranscription = voiceTranscription?.let {
                        { settingsBackStack.add(SettingsNavKey.Transcription) }
                    },
                )
            }
            entry<SettingsNavKey.Transcription> {
                voiceTranscription?.let { transcription ->
                    dev.lyo.hortay.ui.transcribe.TranscriptionSettingsScreen(
                        transcription = transcription,
                        contentPadding = contentPadding,
                        onBack = pop,
                    )
                }
            }
            entry<SettingsNavKey.Privacy> {
                PrivacyScreen(
                    settings = settings,
                    contentPadding = contentPadding,
                    privacyTogglesAvailable = stats != null,
                    // Guest mode is the one with a web cache to clear (see the class KDoc).
                    countViewsAvailable = onClearWebCache != null,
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
                AboutScreen(
                    contentPadding = contentPadding,
                    onOpenLicenses = { settingsBackStack.add(SettingsNavKey.Licenses) },
                    onBack = pop,
                )
            }
            entry<SettingsNavKey.Licenses> {
                LicensesScreen(
                    contentPadding = contentPadding,
                    onOpen = { settingsBackStack.add(SettingsNavKey.LicenseText(it)) },
                    onBack = pop,
                )
            }
            entry<SettingsNavKey.LicenseText> { key ->
                LicenseTextScreen(component = key.component, contentPadding = contentPadding, onBack = pop)
            }
            entry<SettingsNavKey.FeedView> {
                FeedViewScreen(settings = settings, contentPadding = contentPadding, onBack = pop)
            }
        },
    )
}

/**
 * In-tab settings sub-screen key for the nested NavDisplay's entryProvider. [Main] is the
 * always-present root — the profile header and one row per category, as in Telegram's settings;
 * the rest push on top as opaque full-screen scenes. Category → detail paths (Appearance →
 * FeedView, Feed → HiddenChannels, Data&storage → AutoDownload, …) are two deep — the
 * saveable-state decorator preserves every level so a predictive-back drag peeks the real
 * parent beneath, not a blank.
 */
private sealed interface SettingsNavKey : NavKey {
    data object Main : SettingsNavKey
    data object Appearance : SettingsNavKey
    data object Reading : SettingsNavKey
    data object Feed : SettingsNavKey
    data object Grouping : SettingsNavKey
    data object Notifications : SettingsNavKey
    data object DataStorage : SettingsNavKey
    data object Privacy : SettingsNavKey
    data object Proxy : SettingsNavKey
    data object About : SettingsNavKey
    data object Licenses : SettingsNavKey
    data class LicenseText(val component: LicensedComponent) : SettingsNavKey
    data object FeedView : SettingsNavKey
    data object HiddenChannels : SettingsNavKey
    data object MutedWords : SettingsNavKey
    data object AutoDownload : SettingsNavKey
    data object Transcription : SettingsNavKey
    data object Stories : SettingsNavKey
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsMain(
    settings: SettingsStore,
    /** The page shown beside this one, whose row is marked; null when pages open full screen. */
    openPage: SettingsNavKey?,
    contentPadding: PaddingValues,
    /** Hoisted at [SettingsScreen] scope so the page scroll survives a sub-screen round-trip. */
    scrollState: ScrollState,
    onLogout: (() -> Unit)?,
    onSignIn: (() -> Unit)?,
    onOpenAppearance: () -> Unit,
    onOpenReading: () -> Unit,
    onOpenFeed: () -> Unit,
    /** Guest mode only; null hides the Notifications row. */
    onOpenNotifications: (() -> Unit)?,
    onOpenDataStorage: () -> Unit,
    onOpenPrivacy: () -> Unit,
    /** Opens the proxy page; null (no proxy support) hides the top-level row. */
    onOpenProxy: (() -> Unit)?,
    /** The proxy pool, for the connection row's current value (the enabled proxy's server). */
    proxyState: StateFlow<dev.lyo.hortay.data.proxy.ProxyPoolUiState>?,
    onOpenAbout: () -> Unit,
    me: TdApi.User?,
    onNavigateToArchiveSettings: (() -> Unit)? = null,
    archiveLossOnLogout: Boolean = false,
    /** Guest mode only; see [SettingsScreen]. Feeds the Notifications row's summary. */
    webNotifyChannelCount: kotlinx.coroutines.flow.Flow<Int>? = null,
    /** See [SettingsScreen]: the hero card's "N channels" link. */
    channelCount: Int = 0,
    onOpenChannels: (() -> Unit)? = null,
) {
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

    // The hub is a tinted canvas with lighter row blocks on it (light), or the dark canvas with
    // raised blocks (dark) — the M3 Expressive segmented list. The top bar rests on the same
    // canvas so it doesn't read as a separate strip.
    val dark = LocalHortayDarkTheme.current
    val scheme = MaterialTheme.colorScheme
    val canvas = if (dark) scheme.background else scheme.surfaceContainer
    val rowColor = if (dark) scheme.surfaceContainer else scheme.surfaceContainerLowest

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            HortayTopBar(
                title = { ProfileTopBarTitle(stringResource(R.string.settings_profile_title)) },
                size = HortayTopBarSize.Large,
                scrollBehavior = scrollBehavior,
                containerColor = canvas,
            )
        },
        containerColor = canvas,
    ) { padding ->
        // Outer column scrolls across the FULL width (so a drag in a tablet's side margin still
        // scrolls); the inner column carries the content, capped at [SETTINGS_WIDTH_CAP] and
        // centred — the same reading-width cap the feed applies. On phones the cap never binds.
        Column(
            modifier = Modifier
                .fillMaxSize()
                // verticalScroll: with the hero card and the update banner the list still
                // overflows shorter phones and large font scales. The state is hoisted (param)
                // so it isn't reset on a sub-screen return.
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
                verticalArrangement = Arrangement.spacedBy(HUB_SECTION_GAP),
            ) {
                // ---- Hero block: "this is you" ------------------------------------------
                // Anchors the screen the same way Telegram's own Settings does: the user sees
                // who they're signed in as before any settings rows. Skipped in guest mode (no
                // [TdApi.User] to render) and during the cold-start window between
                // AuthStage.Ready and the first GetMe — both surface as [me] == null, which
                // collapses to "no hero, start directly with the categories" instead of
                // stubbing fake data.
                if (me != null) ProfileHero(me, channelCount, onOpenChannels)

                // ---- Update offer (GitHub builds only; hides itself otherwise) ----------
                dev.lyo.hortay.ui.update.UpdateBanner()

                // ---- How the app looks and reads ------------------------------------------
                // Each row carries a one-line summary of its page's current state, so the
                // common choices read without opening anything. Every category has its own
                // tile hue (see [SettingsHue]).
                val appearance by settings.appearanceState.collectAsStateWithLifecycle()
                val feedViewPrefs by settings.feedViewPrefs.collectAsStateWithLifecycle()
                val reading by settings.readingPrefsState.collectAsStateWithLifecycle()
                val feedOrder by settings.feedOrder.collectAsStateWithLifecycle(FeedOrder.OldestUnreadFirst)
                HubSection(stringResource(R.string.settings_hub_group_look)) {
                    SettingsRow(
                        symbol = "palette",
                        title = stringResource(R.string.settings_section_appearance),
                        subtitle = stringResource(appearance.themeMode.labelRes()) + stringResource(R.string.meta_separator) +
                            stringResource(feedViewPrefs.defaultView.labelRes()),
                        chevron = true,
                        grouped = true,
                        hue = SettingsHue.Rose,
                        containerColor = rowColor,
                        selected = openPage == SettingsNavKey.Appearance,
                        onClick = onOpenAppearance,
                    )
                    SettingsRow(
                        symbol = "description",
                        title = stringResource(R.string.settings_section_reading),
                        subtitle = stringResource(
                            R.string.settings_reading_summary,
                            stringResource(reading.postLength.labelRes()),
                        ),
                        chevron = true,
                        grouped = true,
                        hue = SettingsHue.Amber,
                        containerColor = rowColor,
                        selected = openPage == SettingsNavKey.Reading,
                        onClick = onOpenReading,
                    )
                    SettingsRow(
                        symbol = "dynamic_feed",
                        title = stringResource(R.string.settings_section_feed),
                        subtitle = stringResource(
                            when (feedOrder) {
                                FeedOrder.Newest -> R.string.settings_feed_order_newest_title
                                FeedOrder.OldestUnreadFirst -> R.string.settings_feed_order_oldest_title
                            },
                        ),
                        chevron = true,
                        grouped = true,
                        hue = SettingsHue.Indigo,
                        containerColor = rowColor,
                        selected = openPage == SettingsNavKey.Feed,
                        onClick = onOpenFeed,
                    )
                    LanguageRow(hue = SettingsHue.Teal, containerColor = rowColor)
                }

                // ---- Data, privacy, connection ---------------------------------------------
                HubSection(stringResource(R.string.settings_hub_group_data)) {
                    if (onOpenNotifications != null && webNotifyChannelCount != null) {
                        val count by webNotifyChannelCount.collectAsStateWithLifecycle(initialValue = 0)
                        // Guest mode only, where the archive row (also orange) never shows.
                        SettingsRow(
                            symbol = "notifications_active",
                            title = stringResource(R.string.settings_section_notifications),
                            subtitle = if (count == 0) {
                                stringResource(R.string.settings_web_notify_subtitle_empty)
                            } else {
                                pluralStringResource(R.plurals.settings_web_notify_count, count, count)
                            },
                            chevron = true,
                            grouped = true,
                            hue = SettingsHue.Orange,
                            containerColor = rowColor,
                            selected = openPage == SettingsNavKey.Notifications,
                            onClick = onOpenNotifications,
                        )
                    }
                    SettingsRow(
                        symbol = "storage",
                        title = stringResource(R.string.settings_category_data_title),
                        subtitle = stringResource(R.string.settings_category_data_subtitle),
                        chevron = true,
                        grouped = true,
                        hue = SettingsHue.Green,
                        containerColor = rowColor,
                        selected = openPage == SettingsNavKey.DataStorage,
                        onClick = onOpenDataStorage,
                    )
                    if (onNavigateToArchiveSettings != null) {
                        // "history", not "delete_sweep": the archive row is about keeping
                        // edit/delete history, and a trash glyph read as "wipe my data" —
                        // the opposite of what the tap does. That signing out erases it is
                        // said where it matters: the sign-out dialog (archiveLossOnLogout),
                        // which is also the archive's on / off state shown here.
                        SettingsRow(
                            symbol = "history",
                            title = stringResource(R.string.settings_archive_title),
                            subtitle = stringResource(
                                if (archiveLossOnLogout) R.string.settings_value_on else R.string.settings_value_off,
                            ),
                            chevron = true,
                            grouped = true,
                            hue = SettingsHue.Orange,
                            containerColor = rowColor,
                            onClick = onNavigateToArchiveSettings,
                        )
                    }
                    SettingsRow(
                        symbol = "shield",
                        title = stringResource(R.string.settings_section_privacy),
                        // Invisible reading is a signed-in setting; the guest page holds
                        // "Count my views" and the policies instead.
                        subtitle = stringResource(
                            if (onSignIn != null) {
                                R.string.settings_category_privacy_subtitle_guest
                            } else {
                                R.string.settings_category_privacy_subtitle
                            },
                        ),
                        chevron = true,
                        grouped = true,
                        hue = SettingsHue.Blue,
                        containerColor = rowColor,
                        selected = openPage == SettingsNavKey.Privacy,
                        onClick = onOpenPrivacy,
                    )
                    // Top-level: a reader on a network that blocks Telegram looks for "proxy" on
                    // the main page. The subtitle is the current value — the enabled proxy's
                    // server, or "No proxy" — read from the pool the repository already holds.
                    if (onOpenProxy != null) {
                        val activeProxy = proxyState?.collectAsStateWithLifecycle()?.value
                            ?.entries?.firstOrNull { it.isEnabled }
                        SettingsRow(
                            symbol = "vpn_key",
                            title = stringResource(R.string.chrome_settings_connection_title),
                            subtitle = activeProxy?.server ?: stringResource(R.string.proxy_row_subtitle_none),
                            chevron = true,
                            grouped = true,
                            hue = SettingsHue.Violet,
                            containerColor = rowColor,
                            selected = openPage == SettingsNavKey.Proxy,
                            onClick = onOpenProxy,
                        )
                    }
                }

                // ---- About ------------------------------------------------------------
                HubSection(stringResource(R.string.settings_hub_group_app)) {
                    SettingsRow(
                        symbol = "info",
                        title = stringResource(R.string.settings_section_about),
                        subtitle = BuildConfig.VERSION_NAME,
                        chevron = true,
                        grouped = true,
                        hue = SettingsHue.Slate,
                        containerColor = rowColor,
                        selected = openPage == SettingsNavKey.About,
                        onClick = onOpenAbout,
                    )
                }

                // ---- Account ----------------------------------------------------------
                if (onLogout != null) {
                    SettingsGroup {
                        SettingsRow(
                            symbol = "logout",
                            title = stringResource(R.string.settings_logout_title),
                            tint = MaterialTheme.colorScheme.error,
                            grouped = true,
                            containerColor = rowColor,
                            onClick = { confirmLogout = true },
                        )
                    }
                }
                if (onSignIn != null) {
                    SettingsGroup {
                        SettingsRow(
                            symbol = "login",
                            title = stringResource(R.string.web_settings_signin),
                            subtitle = stringResource(R.string.web_settings_signin_helper),
                            grouped = true,
                            hue = SettingsHue.Indigo,
                            containerColor = rowColor,
                            onClick = onSignIn,
                        )
                    }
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

/** A labelled block of the Profile hub: a small primary label over one [SettingsGroup]. */
@Composable
private fun HubSection(label: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        SectionLabel(label, accent = true)
        SettingsGroup(content = content)
    }
}

/**
 * The hub's large title, a step below the bar's own expanded size ([HUB_TITLE_SIZE]): the hero
 * card under it carries the page's identity now, so the title only names the tab. The bar draws
 * this slot for both its expanded and collapsed title; only the expanded (display-size) style is
 * scaled, so the collapsed one stays the bar's default.
 */
@Composable
private fun ProfileTopBarTitle(text: String) {
    val base = LocalTextStyle.current
    val style = if (base.fontSize.isSp && base.fontSize > HUB_TITLE_SIZE) {
        base.copy(fontSize = HUB_TITLE_SIZE, lineHeight = HUB_TITLE_LINE_HEIGHT)
    } else {
        base
    }
    Text(text = text, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/**
 * Max width of the Settings content column on tablets / desktop windows — the same 640 dp
 * reading-width cap the feed uses (`READING_WIDTH_CAP` in `ui/timeline/TimelineFeedColumn.kt`),
 * mirrored here so Settings doesn't reach into the timeline package. Never binds on phones.
 */
private val SETTINGS_WIDTH_CAP = 640.dp

/** Space between the hub's blocks (hero, labelled sections, sign-out). */
private val HUB_SECTION_GAP = 20.dp

private val HUB_TITLE_SIZE = 28.sp
private val HUB_TITLE_LINE_HEIGHT = 34.sp

// ---- Profile hero ------------------------------------------------------------

/**
 * "This is you" header card: the account's photo in a soft cookie silhouette at the start, the
 * name (bold) and @handle beside it, and under them an "N channels ›" link that opens the
 * Channels tab. A tonal `primaryContainer` card — the former peer-accent gradient cover fought
 * the category tiles' colours under it.
 *
 * Display name composition follows Telegram's own resolution: `firstName lastName` trimmed;
 * falls back to `@activeUsername` when both name fields are empty (an uncommon but legitimate
 * state for accounts that signed up with a username only). The premium star / emoji status sits
 * next to the name, same affordance the official client uses.
 *
 * Side by side normally; stacked (photo above the text, the name free to wrap) when the font
 * scale is ≥ [HERO_STACK_FONT_SCALE] or the name doesn't fit one line beside the photo — a name
 * ellipsised to three letters at font scale 2.0 says less than a taller card.
 *
 * No tap action on the card itself — Hortay is a reader, not a profile editor.
 */
@Composable
private fun ProfileHero(me: TdApi.User, channelCount: Int, onOpenChannels: (() -> Unit)?) {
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
    val emojiStatusId = remember(me.emojiStatus) { resolveEmojiStatusId(me.emojiStatus) }
    val hasBadge = me.isPremium || emojiStatusId != null
    val nameStyle = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold)
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .clip(HERO_SHAPE)
            .background(MaterialTheme.colorScheme.primaryContainer)
            .padding(HERO_PADDING),
    ) {
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        val nameWidthPx = remember(displayName, nameStyle, density) {
            measurer.measure(displayName, nameStyle, maxLines = 1, softWrap = false).size.width
        }
        val besideRoom = maxWidth - HERO_AVATAR_SIZE - HERO_GAP - if (hasBadge) HERO_BADGE_ROOM else 0.dp
        val stacked = density.fontScale >= HERO_STACK_FONT_SCALE ||
            nameWidthPx > with(density) { besideRoom.toPx() }
        val avatar = @Composable {
            TdAvatar(
                name = displayName,
                thumb = me.profilePhoto?.minithumbnail?.data,
                fileId = me.profilePhoto?.small?.id,
                size = HERO_AVATAR_SIZE,
                // A soft wavy silhouette instead of the circle every other avatar wears: the
                // one expressive moment on this page (doctrine: one per screen).
                modifier = Modifier.clip(MaterialShapes.Cookie9Sided.toShape()),
                textStyle = MaterialTheme.typography.headlineSmall,
                nameColor = remember(me.accentColorId, me.upgradedGiftColors) { PeerNameColor.of(me) },
            )
        }
        if (stacked) {
            Column(verticalArrangement = Arrangement.spacedBy(HortaySpacing.md)) {
                avatar()
                HeroIdentity(
                    displayName, subtitle, nameStyle, stacked = true,
                    isPremium = me.isPremium, emojiStatusId = emojiStatusId,
                    channelCount = channelCount, onOpenChannels = onOpenChannels,
                )
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HERO_GAP),
            ) {
                avatar()
                HeroIdentity(
                    displayName, subtitle, nameStyle, stacked = false,
                    isPremium = me.isPremium, emojiStatusId = emojiStatusId,
                    channelCount = channelCount, onOpenChannels = onOpenChannels,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun HeroIdentity(
    displayName: String,
    subtitle: String,
    nameStyle: TextStyle,
    stacked: Boolean,
    isPremium: Boolean,
    emojiStatusId: Long?,
    channelCount: Int,
    onOpenChannels: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val onCard = MaterialTheme.colorScheme.onPrimaryContainer
    Column(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = displayName,
                style = nameStyle,
                color = onCard,
                maxLines = if (stacked) HERO_STACKED_NAME_LINES else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (isPremium || emojiStatusId != null) {
                Spacer(Modifier.width(6.dp))
                PremiumStatusBadge(
                    isPremium = isPremium,
                    emojiStatusId = emojiStatusId,
                    size = 18.dp,
                )
            }
        }
        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = onCard.copy(alpha = HERO_HANDLE_ALPHA),
            )
        }
        // Hidden while the count is still 0 (cold start, before the chat lists arrive), so the
        // link doesn't flash "0 channels" and then jump.
        if (onOpenChannels != null && channelCount > 0) {
            val label = pluralStringResource(R.plurals.settings_profile_channels_count, channelCount, channelCount)
            val openLabel = stringResource(R.string.nav_channels)
            Row(
                modifier = Modifier
                    // Pulled out by its own padding, so the text lines up with the name above
                    // while the touch target stays 48 dp tall.
                    .offset(x = -HERO_LINK_PADDING)
                    .heightIn(min = 48.dp)
                    .clip(MaterialTheme.shapes.small)
                    .clickable(role = Role.Button, onClickLabel = openLabel, onClick = onOpenChannels)
                    .padding(horizontal = HERO_LINK_PADDING),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Symbol(
                    name = "chevron_right",
                    tint = MaterialTheme.colorScheme.primary,
                    size = 18.dp,
                )
            }
        }
    }
}

private val HERO_SHAPE = RoundedCornerShape(28.dp)
private val HERO_PADDING = 18.dp
private val HERO_AVATAR_SIZE = 76.dp
private val HERO_GAP = 16.dp

/** Room the premium star / emoji status (18 dp + 6 dp gap) takes beside the name. */
private val HERO_BADGE_ROOM = 24.dp
private val HERO_LINK_PADDING = 4.dp
private const val HERO_STACK_FONT_SCALE = 1.5f
private const val HERO_STACKED_NAME_LINES = 3
private const val HERO_HANDLE_ALPHA = 0.8f
