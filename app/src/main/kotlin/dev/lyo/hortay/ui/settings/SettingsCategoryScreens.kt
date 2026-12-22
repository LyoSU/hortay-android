@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.settings

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.R
import dev.lyo.hortay.data.FeedGrouping
import dev.lyo.hortay.data.FeedOrder
import dev.lyo.hortay.data.IgnoredChannelsStore
import dev.lyo.hortay.data.MutedWordsStore
import dev.lyo.hortay.data.PostLength
import dev.lyo.hortay.data.SettingsStore
import dev.lyo.hortay.data.ThemeMode
import dev.lyo.hortay.data.UserMessageBus
import dev.lyo.hortay.data.embed.EmbedderHolder
import dev.lyo.hortay.data.embed.EmbeddingModelStore
import dev.lyo.hortay.data.newsfeed.NewsfeedRepository
import dev.lyo.hortay.ui.components.HortayTopBar
import dev.lyo.hortay.ui.components.HortayTopBarSize
import dev.lyo.hortay.ui.components.labelRes
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.theme.HortaySpacing
import dev.lyo.hortay.ui.timeline.NewsfeedInterestsSheet
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/*
 * The category pages of the Profile tab: Appearance, Reading, Feed and (guest mode)
 * Notifications. Each holds the rows that used to sit inline on the Profile page, with the same
 * state wiring; the Profile page itself is now a short list of category rows, as in Telegram's
 * settings. Pushed on the Settings tab's nested NavDisplay (see [SettingsScreen]).
 */

/**
 * Shared frame of a Settings category page: a large collapsing title with a back arrow, and a
 * scrolling column of blocks capped at the Settings reading width.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsSubPage(
    title: String,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            HortayTopBar(
                title = title,
                size = HortayTopBarSize.Large,
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Symbol(
                            name = "arrow_back",
                            contentDescription = stringResource(R.string.action_back),
                            tint = MaterialTheme.colorScheme.onSurface,
                            size = 24.dp,
                        )
                    }
                },
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(
                    start = HortaySpacing.lg,
                    end = HortaySpacing.lg,
                    top = padding.calculateTopPadding(),
                    bottom = contentPadding.calculateBottomPadding() + HortaySpacing.lg,
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier.widthIn(max = SUB_PAGE_WIDTH_CAP).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(HortaySpacing.lg),
                content = content,
            )
        }
    }
}

/** Same reading-width cap as the main Settings page. */
private val SUB_PAGE_WIDTH_CAP = 640.dp

/** Profile → Appearance: theme, colours, reaction emoji, text size and the feed view. */
@Composable
internal fun AppearanceScreen(
    settings: SettingsStore,
    contentPadding: PaddingValues,
    /** TDLib mode only — shows the reaction emoji style choice. */
    emojiStyleAvailable: Boolean,
    onOpenFeedView: () -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    // Pre-warmed by SettingsStore (same StateFlow MainActivity themes the window from),
    // so the segmented controls open on the persisted choice instead of flicking.
    val appearance by settings.appearanceState.collectAsStateWithLifecycle()
    SettingsSubPage(
        title = stringResource(R.string.settings_section_appearance),
        contentPadding = contentPadding,
        onBack = onBack,
    ) {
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
        }
        SettingsGroup {
            TextSizeRows(
                current = appearance.textSize,
                onSelect = { size -> if (size != appearance.textSize) scope.launch { settings.setTextSize(size) } },
            )
            // Both modes: the guest feed renders the same three views.
            val feedViewPrefs by settings.feedViewPrefs.collectAsStateWithLifecycle()
            SettingsRow(
                symbol = "dynamic_feed",
                title = stringResource(R.string.feed_view_title),
                subtitle = stringResource(feedViewPrefs.defaultView.labelRes()),
                chevron = true,
                grouped = true,
                onClick = onOpenFeedView,
            )
        }
    }
}

/** Profile → Reading: how long a post shows, quiet cards, snap scroll and video autoplay. */
@Composable
internal fun ReadingScreen(
    settings: SettingsStore,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val reading by settings.readingPrefsState.collectAsStateWithLifecycle()
    val currentSnapScroll by settings.snapScroll.collectAsStateWithLifecycle(false)
    val currentInlineAutoplay by settings.inlineVideoAutoplay.collectAsStateWithLifecycle(true)
    SettingsSubPage(
        title = stringResource(R.string.settings_section_reading),
        contentPadding = contentPadding,
        onBack = onBack,
    ) {
        SettingsGroup {
            PostLengthRows(
                current = reading.postLength,
                onSelect = { length -> if (length != reading.postLength) scope.launch { settings.setPostLength(length) } },
            )
            SettingsSwitchRow(
                symbol = "visibility_off",
                title = stringResource(R.string.settings_quiet_cards_title),
                subtitle = stringResource(R.string.settings_quiet_cards_subtitle),
                checked = reading.quietCards,
                onToggle = { next -> scope.launch { settings.setQuietCards(next) } },
            )
        }
        SettingsGroup {
            SnapScrollRow(
                enabled = currentSnapScroll,
                onToggle = { next -> if (next != currentSnapScroll) scope.launch { settings.setSnapScroll(next) } },
            )
            InlineAutoplayRow(
                enabled = currentInlineAutoplay,
                onToggle = { next -> if (next != currentInlineAutoplay) scope.launch { settings.setInlineVideoAutoplay(next) } },
            )
        }
    }
}

/**
 * Profile → Feed: order and gestures, grouping (with smart grouping and Top stories), and what
 * stays out of the feed. Rows hidden in guest mode stay hidden: their state holders arrive null.
 */
@Composable
internal fun FeedSettingsScreen(
    settings: SettingsStore,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    userMessages: UserMessageBus?,
    /** TDLib mode only — guest mode has no Telegram chat lists, so no archive. Null hides the row. */
    archiveInAllFeedState: StateFlow<Boolean>?,
    /** The "Open on launch" row; null in guest mode, which has no folders. */
    startTabRow: (@Composable () -> Unit)?,
    /** Pre-warmed [SettingsStore.feedGrouping]; null hides the grouping rows. Both modes pass it. */
    feedGroupingState: StateFlow<FeedGrouping>?,
    /** TDLib mode only — the double-tap quick reaction row. */
    quickReactionAvailable: Boolean,
    onOpenGrouping: () -> Unit,
    ignoredChannels: IgnoredChannelsStore?,
    onOpenHiddenChannels: () -> Unit,
    mutedWords: MutedWordsStore?,
    onOpenMutedWords: () -> Unit,
    /**
     * Telegram's recommendations ("For you"), signed-in only; null hides the topics row. The
     * row itself shows only while the server allows the newsfeed.
     */
    newsfeed: NewsfeedRepository? = null,
) {
    val scope = rememberCoroutineScope()
    val currentFeedOrder by settings.feedOrder.collectAsStateWithLifecycle(FeedOrder.OldestUnreadFirst)
    val feedOrderToNewestSnackbar = stringResource(R.string.settings_feed_order_snackbar_to_newest)
    val feedOrderToOldestSnackbar = stringResource(R.string.settings_feed_order_snackbar_to_oldest)
    SettingsSubPage(
        title = stringResource(R.string.settings_section_feed),
        contentPadding = contentPadding,
        onBack = onBack,
    ) {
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
            startTabRow?.invoke()
            // Reactions need an account: the double-tap gesture is signed-in only.
            if (quickReactionAvailable) {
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
        }
        if (feedGroupingState != null) {
            val grouping by feedGroupingState.collectAsStateWithLifecycle()
            SettingsGroup {
                SettingsRow(
                    symbol = "category",
                    title = stringResource(R.string.settings_grouping_title),
                    subtitle = groupingSummary(grouping),
                    chevron = true,
                    grouped = true,
                    onClick = onOpenGrouping,
                )
            }
        }
        // Channel topics sort the Channels tab (both modes); off by default.
        SettingsGroup {
            val channelTopics by settings.channelTopics.collectAsStateWithLifecycle(initialValue = false)
            SettingsSwitchRow(
                symbol = "newspaper",
                title = stringResource(R.string.settings_channel_topics_title),
                subtitle = stringResource(R.string.settings_channel_topics_subtitle),
                checked = channelTopics,
                onToggle = { next -> scope.launch { settings.setChannelTopics(next) } },
            )
        }
        if (newsfeed != null) NewsfeedTopicsGroup(newsfeed)
        if (ignoredChannels != null || mutedWords != null) {
            SettingsGroup {
                if (ignoredChannels != null) {
                    val hidden by ignoredChannels.ignored.collectAsStateWithLifecycle(initialValue = persistentSetOf())
                    SettingsRow(
                        symbol = "visibility_off",
                        title = stringResource(R.string.settings_hidden_channels_title),
                        subtitle = if (hidden.isEmpty()) {
                            stringResource(R.string.settings_value_none)
                        } else {
                            pluralStringResource(R.plurals.settings_profile_channels_count, hidden.size, hidden.size)
                        },
                        chevron = true,
                        grouped = true,
                        onClick = onOpenHiddenChannels,
                    )
                }
                if (mutedWords != null) {
                    val hideAds by mutedWords.hideAds.collectAsStateWithLifecycle(
                        initialValue = MutedWordsStore.DEFAULT_HIDE_ADS,
                    )
                    SettingsSwitchRow(
                        symbol = "campaign",
                        title = stringResource(R.string.settings_hide_ads_title),
                        subtitle = stringResource(R.string.settings_hide_ads_subtitle),
                        checked = hideAds,
                        onToggle = { next -> scope.launch { mutedWords.setHideAds(next) } },
                    )
                    val muted by mutedWords.words.collectAsStateWithLifecycle(initialValue = persistentSetOf())
                    SettingsRow(
                        symbol = "block",
                        title = stringResource(R.string.settings_muted_words_title),
                        subtitle = if (muted.isEmpty()) {
                            stringResource(R.string.settings_value_none)
                        } else {
                            pluralStringResource(R.plurals.settings_muted_words_count, muted.size, muted.size)
                        },
                        chevron = true,
                        grouped = true,
                        onClick = onOpenMutedWords,
                    )
                }
            }
        }
    }
}

/**
 * Profile → Feed → "Topics for For you": how many topics the reader picked (read once per
 * page visit through [NewsfeedRepository.interestCategories]), opening the topics sheet.
 * Hidden while the server doesn't offer the newsfeed to this account.
 */
@Composable
private fun NewsfeedTopicsGroup(newsfeed: NewsfeedRepository) {
    val available by newsfeed.available.collectAsStateWithLifecycle()
    if (!available) return
    var selectedCount by remember { mutableStateOf<Int?>(null) }
    var sheetOpen by remember { mutableStateOf(false) }
    LaunchedEffect(newsfeed) { selectedCount = newsfeed.interestCategories()?.selected?.size }
    val count = selectedCount
    SettingsGroup {
        SettingsRow(
            symbol = "dynamic_feed",
            title = stringResource(R.string.newsfeed_topics_settings_row),
            subtitle = when {
                count == null -> null
                count == 0 -> stringResource(R.string.newsfeed_topics_none_selected)
                else -> pluralStringResource(R.plurals.newsfeed_topics_settings_summary, count, count)
            },
            chevron = true,
            grouped = true,
            onClick = { sheetOpen = true },
        )
    }
    if (sheetOpen) {
        NewsfeedInterestsSheet(
            repository = newsfeed,
            onDismiss = { sheetOpen = false },
            onSaved = { ids -> selectedCount = ids.size },
        )
    }
}

/**
 * Profile → Feed → Grouping and Top stories: the three feed grouping switches, the smart grouping
 * model block and the Top stories row. Split off the Feed page to keep it short; shown in both
 * modes, as these features run on the guest feed too.
 */
@Composable
internal fun GroupingSettingsScreen(
    settings: SettingsStore,
    feedGroupingState: StateFlow<FeedGrouping>,
    embeddingModelStore: EmbeddingModelStore?,
    embedderHolder: EmbedderHolder?,
    contentPadding: PaddingValues,
    onOpenStories: () -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val grouping by feedGroupingState.collectAsStateWithLifecycle()
    // A shorter title than the Feed page's row: the large top bar keeps it to one line.
    SettingsSubPage(
        title = stringResource(R.string.settings_grouping_page_title),
        contentPadding = contentPadding,
        onBack = onBack,
    ) {
        SettingsGroup {
            FeedGroupingRows(
                grouping = grouping,
                onForwards = { next -> scope.launch { settings.setGroupForwards(next) } },
                onSeries = { next -> scope.launch { settings.setGroupSeries(next) } },
                onCoverage = { next -> scope.launch { settings.setGroupCoverage(next) } },
            )
            if (embeddingModelStore != null && embedderHolder != null) {
                SmartGroupingSettings(
                    store = embeddingModelStore,
                    holder = embedderHolder,
                    coverageOn = grouping.coverage,
                )
            }
            SettingsRow(
                symbol = "dynamic_feed",
                title = stringResource(R.string.stories_settings_title),
                subtitle = stringResource(R.string.stories_settings_row_subtitle),
                chevron = true,
                grouped = true,
                onClick = onOpenStories,
            )
        }
    }
}

/**
 * One-word state of the grouping page for its row on the Feed page: on, off, or partly on,
 * counted over the three grouping switches. Smart grouping isn't reported — it is a refinement
 * of "Also covered by", not a separate state, and a status line for it read as noise.
 */
@Composable
private fun groupingSummary(grouping: FeedGrouping): String {
    val onCount = listOf(grouping.forwards, grouping.series, grouping.coverage).count { it }
    return stringResource(
        when (onCount) {
            3 -> R.string.settings_value_on
            0 -> R.string.settings_value_off
            else -> R.string.settings_value_partial
        },
    )
}

/** Guest mode: Profile → Notifications ([WebNotifySection]). */
@Composable
internal fun NotificationsScreen(
    settings: SettingsStore,
    notifyChannelCount: Flow<Int>,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
) {
    SettingsSubPage(
        title = stringResource(R.string.settings_section_notifications),
        contentPadding = contentPadding,
        onBack = onBack,
    ) {
        WebNotifySection(settings = settings, notifyChannelCount = notifyChannelCount)
    }
}

/** Short name of a theme mode, as its segment in [ThemeModeRows] shows it. */
@androidx.annotation.StringRes
internal fun ThemeMode.labelRes(): Int = when (this) {
    ThemeMode.System -> R.string.settings_theme_mode_system
    ThemeMode.Light -> R.string.settings_theme_mode_light
    ThemeMode.Dark -> R.string.settings_theme_mode_dark
}

/** Short name of a post length, as its segment in [PostLengthRows] shows it. */
@androidx.annotation.StringRes
internal fun PostLength.labelRes(): Int = when (this) {
    PostLength.Short -> R.string.settings_post_length_short
    PostLength.Medium -> R.string.settings_post_length_medium
    PostLength.Full -> R.string.settings_post_length_full
}
