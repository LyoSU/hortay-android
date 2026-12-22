package dev.lyo.hortay.data

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.lyo.hortay.data.stories.StoriesPrefs
import dev.lyo.hortay.data.stories.StoryOrder
import dev.lyo.hortay.data.stories.storyMinSourcesFromStored
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * How the merged feed is ordered. The post data is ALWAYS sorted descending
 * (newest = index 0); this enum selects only the LazyColumn's layout direction
 * via [dev.lyo.hortay.ui.timeline.reverseLayout]. `Newest` is the canonical
 * Twitter / Telegram top-down chronology — newest at the top
 * (reverseLayout = false), scroll DOWN for older. `OldestUnreadFirst` is the
 * reverse-feed / chat-app idiom — reverseLayout = true, so NEWEST sits at the
 * BOTTOM and scrolling DOWN advances forward in time, exactly like a chat
 * (new posts arrive at the bottom and the view follows them when you're there).
 * Because both orders share the same descending data, switching mid-session does
 * NOT reshuffle the list — only the layout edge flips, and TimelineScreen scrolls
 * back to the home target so the new order has a clear starting point. On cold
 * start the screen lands the user at the first unread post (= where to resume
 * reading) when there's a backlog, otherwise at index 0 (= newest, which sits at
 * the bottom under reverseLayout). Default is [OldestUnreadFirst] — matches the
 * Telegram-channel reading idiom (open at the unread boundary, read forward
 * in time). Users who explicitly picked a value in Settings keep it; the
 * fallback applies only when the DataStore key is unset.
 */
enum class FeedOrder { Newest, OldestUnreadFirst }

/**
 * Light / dark choice for the whole app. [System] follows the platform night mode
 * (`isSystemInDarkTheme()`); [Light] and [Dark] pin the scheme regardless of it.
 * Persisted by [name]; an unknown or missing stored value falls back to [System].
 */
enum class ThemeMode {
    System, Light, Dark;

    /** Effective dark flag: only [System] consults the platform's [systemDark]. */
    fun isDark(systemDark: Boolean): Boolean = when (this) {
        System -> systemDark
        Light -> false
        Dark -> true
    }

    companion object {
        fun fromStored(value: String?): ThemeMode =
            entries.firstOrNull { it.name == value } ?: System
    }
}

/**
 * Reading text size — scales ONLY reading text (post bodies in the feed, channels and
 * comments, and rich-article paragraphs / headings), never chrome, labels or counters.
 * The factors live here and nowhere else: [scale] multiplies both font size and line
 * height, so the line rhythm stays proportional at every step. Steps are deliberately
 * coarse — four named sizes read as a choice, a slider reads as fiddling — and bounded:
 * Small (15 sp body → ~13.8 sp) still reads comfortably, Extra large (→ ~18.75 sp) keeps a
 * typical post inside one screen. Rich-article headings scale with their paragraphs, so
 * the article's heading ladder keeps its proportions at every step.
 *
 * Applied through `LocalReadingScale` (`ui/theme/ReadingScale.kt`), on top of the
 * system font scale, which keeps working as before for everything else.
 * Persisted by [name]; an unknown or missing stored value falls back to [Default].
 */
enum class ReadingTextSize(val scale: Float) {
    Small(0.92f),
    Default(1.0f),
    Large(1.12f),
    ExtraLarge(1.25f);

    companion object {
        fun fromStored(value: String?): ReadingTextSize =
            entries.firstOrNull { it.name == value } ?: Default
    }
}

/**
 * How standard (unicode) emoji reactions are drawn under posts and comments.
 * [Telegram] draws Telegram's own reaction artwork (the static icon TDLib exposes via
 * `GetEmojiReaction`), so reactions look the same on every vendor's phone; [System]
 * draws the device's emoji font, exactly as before the setting existed, and issues no
 * TDLib request at all. Guest mode always behaves as [System] — there is no TDLib
 * session to resolve the artwork from. Persisted by [name]; an unknown or missing
 * stored value falls back to [Telegram].
 *
 * Kept out of [AppearancePrefs] on purpose: the window theme recomposes on every
 * [AppearancePrefs] change, and the emoji style only concerns reaction glyphs.
 */
enum class EmojiStyle {
    System, Telegram;

    companion object {
        fun fromStored(value: String?): EmojiStyle =
            entries.firstOrNull { it.name == value } ?: Telegram
    }
}

/**
 * The appearance preferences the window theme is built from, read as one value so the
 * theme recomposes once per change instead of once per key.
 */
@Immutable
data class AppearancePrefs(
    val themeMode: ThemeMode = ThemeMode.System,
    val pureBlack: Boolean = false,
    val textSize: ReadingTextSize = ReadingTextSize.Default,
)

/**
 * How much of a long post a collapsed card shows before "Show more": [textLines] for a text
 * post, [captionLines] for a media caption. [Full] never clamps, so the card has no
 * "Show more" at all. Persisted by [name]; an unknown or missing value falls back to [Medium],
 * the length every card had before the setting existed.
 */
enum class PostLength(val textLines: Int, val captionLines: Int) {
    Short(textLines = 8, captionLines = 5),
    Medium(textLines = 18, captionLines = 12),
    Full(textLines = Int.MAX_VALUE, captionLines = Int.MAX_VALUE);

    companion object {
        fun fromStored(value: String?): PostLength =
            entries.firstOrNull { it.name == value } ?: Medium
    }
}

/**
 * Reading preferences the post card draws from, provided as one value through
 * `LocalReadingPrefs`. Kept out of [AppearancePrefs] for the same reason as [EmojiStyle]: the
 * window theme need not rebuild for them.
 *
 * @property postLength collapsed length of a long post ([PostLength]).
 * @property quietCards hide view and forward counts and other people's reactions under a
 *   post; the reader's own reaction, the comment count and the actions stay.
 */
@Immutable
data class ReadingPrefs(
    val postLength: PostLength = PostLength.Medium,
    val quietCards: Boolean = false,
)

/**
 * How a feed renders its posts. [Cards] is the full post card (the shipped look); [BigPhotos]
 * leads each post with a full-width image and a large headline; [List] is a compact row with a
 * headline, one line of text and a small thumbnail. Persisted by [name]; an unknown or missing
 * stored value falls back to [Cards], so a reader who never touches the setting keeps today's feed.
 *
 * Declaration order is not the density order — use [denser] / [sparser], which walk
 * BigPhotos → Cards → List (the order a pinch-in moves through; a pinch-out walks it back).
 */
enum class FeedView {
    Cards, BigPhotos, List;

    /** The next denser view (pinch in), or null when this is already the densest. */
    fun denser(): FeedView? = DENSITY_ORDER.getOrNull(DENSITY_ORDER.indexOf(this) + 1)

    /** The next sparser view (pinch out), or null when this is already the sparsest. */
    fun sparser(): FeedView? = DENSITY_ORDER.getOrNull(DENSITY_ORDER.indexOf(this) - 1)

    companion object {
        /** Least to most dense. Lives here, not in declaration order, so storage never depends on it. */
        private val DENSITY_ORDER = listOf(BigPhotos, Cards, List)

        fun fromStored(value: String?): FeedView =
            entries.firstOrNull { it.name == value } ?: Cards
    }
}

/**
 * Scope keys for per-tab feed views ([FeedViewPrefs.viewFor]). The merged feed passes the
 * `scopeKey` TimelineScreen already derives for its scene identity ([ALL], [ALL_WITH_ARCHIVE],
 * [ARCHIVE], [folder]) so a view follows exactly the tab the reader pinched on; every channel
 * screen shares [CHANNEL] — one view for "inside a channel", not one per channel.
 */
object FeedViewScope {
    const val ALL = "all"
    const val ALL_WITH_ARCHIVE = "all+archive"
    const val ARCHIVE = "archive"
    const val CHANNEL = "channel"

    /** The merged feed's "For you" tab (Telegram's recommended posts). */
    const val FOR_YOU = "foryou"

    fun folder(id: Int): String = "folder:$id"
}

/**
 * Pure storage and resolution rules for per-scope feed views, kept free of DataStore so they are
 * unit-testable. Stored as `scope=Value;scope=Value`; parsing is defensive — a malformed entry,
 * a blank scope or an unknown view name is skipped instead of failing the whole map, so a value
 * written by a future version (a new view) degrades to the default for that scope only.
 */
object FeedViewOverrides {
    private const val ENTRY_SEPARATOR = ';'
    private const val VALUE_SEPARATOR = '='

    fun parse(stored: String?): PersistentMap<String, FeedView> {
        if (stored.isNullOrEmpty()) return persistentMapOf()
        return stored.split(ENTRY_SEPARATOR).mapNotNull(::parseEntry).toMap().toPersistentMap()
    }

    private fun parseEntry(entry: String): Pair<String, FeedView>? {
        val cut = entry.lastIndexOf(VALUE_SEPARATOR)
        if (cut <= 0) return null
        val scope = entry.substring(0, cut).trim()
        val view = FeedView.entries.firstOrNull { it.name == entry.substring(cut + 1).trim() }
        return if (scope.isEmpty() || view == null) null else scope to view
    }

    /** Scopes that would break the format (containing a separator) are dropped, never written. */
    fun serialize(overrides: Map<String, FeedView>): String =
        overrides.entries
            .filter { (scope, _) -> isStorableScope(scope) }
            .joinToString(ENTRY_SEPARATOR.toString()) { (scope, view) -> "$scope$VALUE_SEPARATOR${view.name}" }

    fun isStorableScope(scope: String): Boolean =
        scope.isNotBlank() && ENTRY_SEPARATOR !in scope && VALUE_SEPARATOR !in scope

    /** The view [scope] shows: its own override while per-tab views are on, else [default]. */
    fun resolve(
        default: FeedView,
        perTab: Boolean,
        overrides: Map<String, FeedView>,
        scope: String,
    ): FeedView = if (perTab) overrides[scope] ?: default else default
}

/**
 * Feed view preferences as one value, so a feed collects a single pre-warmed StateFlow
 * ([SettingsStore.feedViewPrefs]) and resolves its own scope with [viewFor] — no per-scope flow.
 *
 * Device preferences, not account state: they survive sign-out like the text size.
 */
@Immutable
data class FeedViewPrefs(
    /** The view of every scope without an override, and of all scopes while [perTab] is off. */
    val defaultView: FeedView = FeedView.Cards,
    /** Whether a pinch on a tab changes only that tab ([overrides]) or the [defaultView]. */
    val perTab: Boolean = true,
    /** Whether a pinch on the feed switches the view at all. */
    val pinch: Boolean = true,
    /** Per-scope views keyed by [FeedViewScope] keys; empty while [perTab] is off. */
    val overrides: ImmutableMap<String, FeedView> = persistentMapOf(),
    /** The one-time hint about switching views with a gesture has been shown. */
    val swipeHintSeen: Boolean = false,
) {
    fun viewFor(scope: String): FeedView = FeedViewOverrides.resolve(defaultView, perTab, overrides, scope)
}

/**
 * User preferences persisted across launches: feed order, scroll and playback toggles, etc.
 * Backed by Preferences DataStore for async, blocking-free reads/writes.
 */
class SettingsStore(context: Context) {

    private val dataStore = context.applicationContext.settingsDataStore

    val feedOrder: Flow<FeedOrder> = dataStore.data.map { prefs ->
        prefs[KEY_FEED_ORDER]?.let { runCatching { FeedOrder.valueOf(it) }.getOrNull() } ?: FeedOrder.OldestUnreadFirst
    }

    suspend fun setFeedOrder(order: FeedOrder) {
        dataStore.edit { it[KEY_FEED_ORDER] = order.name }
    }

    /**
     * Material You (wallpaper-derived) dynamic colour vs. the Hortay brand palette.
     * Only meaningful on Android 12+ ([Build.VERSION_CODES.S]) — below that the
     * platform has no dynamic-colour API and [HortayTheme] always renders the brand
     * periwinkle scheme regardless of this flag. The Settings row that drives it is
     * gated to S+ so the toggle never appears as a dead control.
     *
     * Default `false` — the brand periwinkle scheme ships as the out-of-the-box
     * identity (Telegram / Threads never let the wallpaper repaint their brand, and
     * wallpaper-derived Material You palettes are frequently desaturated and muddy).
     * Users who prefer wallpaper-matched colours opt in via the Settings toggle;
     * an explicit earlier choice persisted in DataStore is honoured either way.
     */
    val dynamicColor: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_DYNAMIC_COLOR] ?: false
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        dataStore.edit { it[KEY_DYNAMIC_COLOR] = enabled }
    }

    /**
     * Theme mode, pure-black dark surfaces and reading text size as one value.
     * Defaults: [ThemeMode.System], pure black off, [ReadingTextSize.Default] — so a user
     * who never opens these settings sees exactly the previous behaviour.
     */
    val appearance: Flow<AppearancePrefs> = dataStore.data.map { prefs ->
        AppearancePrefs(
            themeMode = ThemeMode.fromStored(prefs[KEY_THEME_MODE]),
            pureBlack = prefs[KEY_PURE_BLACK] ?: false,
            textSize = ReadingTextSize.fromStored(prefs[KEY_TEXT_SCALE]),
        )
    }.distinctUntilChanged()

    /**
     * [appearance], pre-warmed from construction (the store is built in
     * `HortayApp.onCreate`, long before the first frame). `MainActivity` themes the whole
     * window from it; a lazily started collector with a guessed `initialValue` would paint
     * the first frame light for a user who pinned Dark, then flip. Same reasoning as
     * `AppGraph.dynamicColorState`; kept here so the store owns its own warm-up. The scope
     * lives as long as the process-singleton store and only ever runs this one collector.
     */
    val appearanceState: StateFlow<AppearancePrefs> = appearance.stateIn(
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
        SharingStarted.Eagerly,
        AppearancePrefs(),
    )

    suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[KEY_THEME_MODE] = mode.name }
    }

    /** Pure-black (#000000) background and surfaces in the dark scheme, for OLED screens. */
    suspend fun setPureBlack(enabled: Boolean) {
        dataStore.edit { it[KEY_PURE_BLACK] = enabled }
    }

    suspend fun setTextSize(size: ReadingTextSize) {
        dataStore.edit { it[KEY_TEXT_SCALE] = size.name }
    }

    /** [ReadingPrefs], pre-warmed for the first frame like [appearanceState]. */
    val readingPrefsState: StateFlow<ReadingPrefs> = dataStore.data.map { prefs ->
        ReadingPrefs(
            postLength = PostLength.fromStored(prefs[KEY_POST_LENGTH]),
            quietCards = prefs[KEY_QUIET_CARDS] ?: false,
        )
    }.distinctUntilChanged().stateIn(
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
        SharingStarted.Eagerly,
        ReadingPrefs(),
    )

    suspend fun setPostLength(length: PostLength) {
        dataStore.edit { it[KEY_POST_LENGTH] = length.name }
    }

    suspend fun setQuietCards(enabled: Boolean) {
        dataStore.edit { it[KEY_QUIET_CARDS] = enabled }
    }

    /** Reaction emoji artwork — see [EmojiStyle]. Default [EmojiStyle.Telegram]. */
    val emojiStyle: Flow<EmojiStyle> = dataStore.data.map { prefs ->
        EmojiStyle.fromStored(prefs[KEY_EMOJI_STYLE])
    }.distinctUntilChanged()

    /**
     * [emojiStyle], pre-warmed from construction like [appearanceState]: the Settings
     * segmented control opens on the persisted choice instead of flicking from the default,
     * and the reaction-artwork resolver gates its TDLib calls on the current value.
     */
    val emojiStyleState: StateFlow<EmojiStyle> = emojiStyle.stateIn(
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
        SharingStarted.Eagerly,
        EmojiStyle.Telegram,
    )

    suspend fun setEmojiStyle(style: EmojiStyle) {
        dataStore.edit { it[KEY_EMOJI_STYLE] = style.name }
    }

    /**
     * The reaction a double tap on a post leaves, or null when the gesture is off.
     *
     * A setting and not a fixed behaviour because the gesture is not free: with a double
     * tap to wait for, a single tap on a post opens it a beat later (the card cannot know
     * a second tap is not coming). Off restores the instant open. Default off, like every
     * feature beyond plain reading: an absent `quick_reaction_off` means off, and turning
     * the switch on (or picking a reaction) stores `false`, which reacts with the picked
     * emoji or [DEFAULT_QUICK_REACTION]. The emoji and the off switch are stored apart, so
     * switching the gesture off and back on returns the reaction the reader had picked
     * instead of the default.
     */
    val quickReaction: Flow<String?> = dataStore.data.map { prefs ->
        if (prefs[KEY_QUICK_REACTION_OFF] ?: true) {
            null
        } else {
            prefs[KEY_QUICK_REACTION]?.takeIf { it.isNotEmpty() } ?: DEFAULT_QUICK_REACTION
        }
    }.distinctUntilChanged()

    /** [quickReaction], pre-warmed like [emojiStyleState] so cards and Settings never start from the default. */
    val quickReactionState: StateFlow<String?> = quickReaction.stateIn(
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
        SharingStarted.Eagerly,
        null,
    )

    /** Picks the reaction; picking one also switches the gesture on. */
    suspend fun setQuickReaction(emoji: String) {
        dataStore.edit {
            it[KEY_QUICK_REACTION] = emoji
            it[KEY_QUICK_REACTION_OFF] = false
        }
    }

    suspend fun setQuickReactionEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_QUICK_REACTION_OFF] = !enabled }
    }

    /**
     * Feed view preferences ([FeedViewPrefs]), pre-warmed from construction like
     * [appearanceState]: a feed that guessed [FeedView.Cards] for its first frame and then
     * switched to the reader's List would visibly re-lay out every row on launch.
     */
    val feedViewPrefs: StateFlow<FeedViewPrefs> = dataStore.data.map { prefs ->
        val perTab = prefs[KEY_FEED_VIEW_PER_TAB] ?: true
        FeedViewPrefs(
            defaultView = FeedView.fromStored(prefs[KEY_FEED_VIEW]),
            perTab = perTab,
            pinch = prefs[KEY_FEED_VIEW_PINCH] ?: true,
            overrides = if (perTab) FeedViewOverrides.parse(prefs[KEY_FEED_VIEW_BY_SCOPE]) else persistentMapOf(),
            swipeHintSeen = prefs[KEY_FEED_SWIPE_HINT_SEEN] ?: false,
        )
    }.distinctUntilChanged().stateIn(
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
        SharingStarted.Eagerly,
        FeedViewPrefs(),
    )

    /**
     * Picks the view for every tab, from Settings. Clears the per-tab overrides on purpose: a
     * reader choosing "List" on the settings page expects the feed to show a list, not the
     * Cards a pinch once left on the All tab. Per-tab choices start again from the next pinch.
     */
    suspend fun setDefaultFeedView(view: FeedView) {
        dataStore.edit {
            it[KEY_FEED_VIEW] = view.name
            it.remove(KEY_FEED_VIEW_BY_SCOPE)
        }
    }

    /**
     * The view a pinch picked on [scope] (a [FeedViewScope] key). With per-tab views off it
     * changes the default instead, so the pinch still applies everywhere. One transaction, so a
     * concurrent per-tab toggle can't interleave with the read of the flag.
     */
    suspend fun setFeedViewForScope(scope: String, view: FeedView) {
        dataStore.edit { prefs ->
            val perTab = prefs[KEY_FEED_VIEW_PER_TAB] ?: true
            if (perTab && FeedViewOverrides.isStorableScope(scope)) {
                val next = FeedViewOverrides.parse(prefs[KEY_FEED_VIEW_BY_SCOPE]).putting(scope, view)
                prefs[KEY_FEED_VIEW_BY_SCOPE] = FeedViewOverrides.serialize(next)
            } else {
                prefs[KEY_FEED_VIEW] = view.name
            }
        }
    }

    /** Turning per-tab views off drops every tab's own view, so all tabs show the default again. */
    suspend fun setFeedViewPerTab(enabled: Boolean) {
        dataStore.edit {
            it[KEY_FEED_VIEW_PER_TAB] = enabled
            if (!enabled) it.remove(KEY_FEED_VIEW_BY_SCOPE)
        }
    }

    suspend fun setFeedViewPinch(enabled: Boolean) {
        dataStore.edit { it[KEY_FEED_VIEW_PINCH] = enabled }
    }

    suspend fun markFeedSwipeHintSeen() {
        dataStore.edit { it[KEY_FEED_SWIPE_HINT_SEEN] = true }
    }

    /**
     * Reels-style snap-fling toggle. When enabled, fling gestures on the
     * timeline LazyColumn settle on the nearest item boundary — each post
     * "clicks into place" at the top of the viewport instead of free-coasting
     * past. Implementation uses `rememberSnapFlingBehavior(SnapPosition.Start)`,
     * so drag scrolling continues to work naturally (free movement until the
     * user releases). Default off — opt-in via Settings.
     *
     * Applies to BOTH FeedOrder.Newest and FeedOrder.OldestUnreadFirst — the
     * snap is a presentation mode independent of ordering semantics.
     */
    val snapScroll: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_SNAP_SCROLL] ?: false
    }

    suspend fun setSnapScroll(enabled: Boolean) {
        dataStore.edit { it[KEY_SNAP_SCROLL] = enabled }
    }

    /**
     * Whether the "All" feed tab also shows posts from archived channels. Telegram's
     * archive is a chat-list housekeeping tool — users park busy news channels there to
     * keep their inbox clean, yet still want to READ them in one feed (issue #54). Off
     * keeps the Telegram split ("All" = main list, archive in its own tab); on merges
     * the archive into "All". The Archive tab stays either way. Folder membership is
     * unaffected (TDLib resolves it, archive rules included); only the "this folder
     * duplicates All" hiding rule follows the setting — see
     * [ChatFoldersRepository.isEquivalentToAll].
     *
     * Default false — matches the shipped behaviour and Telegram's own split.
     */
    val archiveInAllFeed: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_ARCHIVE_IN_ALL_FEED] ?: false
    }

    suspend fun setArchiveInAllFeed(enabled: Boolean) {
        dataStore.edit { it[KEY_ARCHIVE_IN_ALL_FEED] = enabled }
    }

    /** The feed tab a fresh launch opens on; see [FeedStartTab]. Default "All". */
    val feedStartTab: Flow<FeedStartTab> = dataStore.data.map { prefs ->
        FeedStartTab.parse(prefs[KEY_FEED_START_TAB])
    }

    suspend fun setFeedStartTab(tab: FeedStartTab) {
        dataStore.edit { it[KEY_FEED_START_TAB] = tab.serialize() }
    }

    /** Logout: a folder id means nothing to the next account; All and Archive stay. */
    suspend fun forgetFeedStartFolder() {
        dataStore.edit {
            if (FeedStartTab.parse(it[KEY_FEED_START_TAB]) is FeedStartTab.Folder) it.remove(KEY_FEED_START_TAB)
        }
    }

    /**
     * How the merged feed is decluttered — three independent switches, so none of the
     * folding is imposed: forwards of one original collapse into the earliest copy ("also
     * forwarded by…"), a channel's burst folds under its first post ("N more posts in this
     * series"), and posts of different channels about one story say "Also covered by…".
     * See `ui/timeline/FeedClustering.kt`.
     *
     * Each switch falls back to the former single `group_feed` switch, so a reader who
     * turned grouping off (or on) before the split keeps that choice for all three. Default
     * false, like every feature beyond plain reading — the feed shows every post as it came.
     */
    val feedGrouping: Flow<FeedGrouping> = dataStore.data.map { prefs ->
        val legacy = prefs[KEY_GROUP_FEED] ?: false
        FeedGrouping(
            forwards = prefs[KEY_GROUP_FORWARDS] ?: legacy,
            series = prefs[KEY_GROUP_SERIES] ?: legacy,
            coverage = prefs[KEY_GROUP_COVERAGE] ?: legacy,
        )
    }

    suspend fun setGroupForwards(enabled: Boolean) {
        dataStore.edit { it[KEY_GROUP_FORWARDS] = enabled }
    }

    suspend fun setGroupSeries(enabled: Boolean) {
        dataStore.edit { it[KEY_GROUP_SERIES] = enabled }
    }

    suspend fun setGroupCoverage(enabled: Boolean) {
        dataStore.edit { it[KEY_GROUP_COVERAGE] = enabled }
    }

    /**
     * Settings → Feed → Channel topics: the Channels tab sorts channels by topic (chips, the
     * row menu's and the info card's "Topic" entry). Off by default, like every feature beyond
     * plain reading; off, [dev.lyo.hortay.data.topics.ChannelTopicsHolder] classifies nothing.
     * Both modes.
     */
    val channelTopics: Flow<Boolean> = dataStore.data
        .map { it[KEY_CHANNEL_TOPICS] ?: false }
        .distinctUntilChanged()

    suspend fun setChannelTopics(enabled: Boolean) {
        dataStore.edit { it[KEY_CHANNEL_TOPICS] = enabled }
    }

    /**
     * Silent inline autoplay of short videos in the feed. Only videos already on
     * disk (TDLib mode: [MediaState.Ready], i.e. fetched by the user's configured
     * [AutoDownloadStore] policy) auto-play; non-cached posts keep the static
     * poster + play-badge until tapped. The toggle is the on/off switch around
     * that whole behaviour — set to false and even cached short videos stay
     * still until the user opens them.
     *
     * Web (anonymous) mode has no on-disk cache concept, so the toggle simply
     * gates whether ExoPlayer streams inline from the t.me/s/ URL or waits for
     * an explicit tap.
     *
     * Default true — matches the existing shipped behaviour ("short videos
     * autoplay silently") for the common case where auto-download keeps the
     * cache full of recent clips.
     */
    val inlineVideoAutoplay: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_INLINE_VIDEO_AUTOPLAY] ?: true
    }

    suspend fun setInlineVideoAutoplay(enabled: Boolean) {
        dataStore.edit { it[KEY_INLINE_VIDEO_AUTOPLAY] = enabled }
    }

    /**
     * Invisible reading mode. When enabled, [TdLifecycleBridge] stops issuing
     * `SetOption("online", true)` on foreground — so contacts no longer see a
     * green dot / "online" while the user reads Hortay. TDLib's network type,
     * `OpenChat` for active surfaces, and reaction RPCs continue as before;
     * only the explicit presence signal is suppressed.
     *
     * Scope notes:
     *   - Local-only. Does NOT touch the server-side privacy.lastSeen
     *     setting — that's a global property of the Telegram account
     *     configured in the official client and applies across every
     *     logged-in session.
     *   - Per Aliaksei Levin (`tdlib/td#3144`): the `online` option is
     *     "about the user, not the network" and the Telegram server only
     *     bumps last-seen on `account.updateStatus`, which TDLib derives
     *     1:1 from this option. Suppressing the option therefore reliably
     *     hides the green dot without breaking content updates.
     *   - Does NOT apply in guest (anonymous) mode — TDLib is not running,
     *     so the toggle has nothing to gate. The Settings row hides itself
     *     when [stats] is null.
     *
     * Default is `false` so existing users keep their familiar behaviour;
     * the toggle is opt-in.
     */
    val hideOnlineStatus: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_HIDE_ONLINE_STATUS] ?: false
    }

    suspend fun setHideOnlineStatus(enabled: Boolean) {
        dataStore.edit { it[KEY_HIDE_ONLINE_STATUS] = enabled }
    }

    /**
     * Guest mode only: report the posts the user reads to `t.me/v/`, so they count in the
     * channel's view counter like a browser reader on t.me/s/ would. Telegram then learns
     * which posts this device read (it already sees which pages it fetches). Default
     * true — a reader who counts is what channel owners expect, and the setting sits in
     * Settings → Privacy for anyone who'd rather not. See
     * [dev.lyo.hortay.data.web.WebViewReporter].
     */
    val countWebViews: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_COUNT_WEB_VIEWS] ?: true
    }

    suspend fun setCountWebViews(enabled: Boolean) {
        dataStore.edit { it[KEY_COUNT_WEB_VIEWS] = enabled }
    }

    /**
     * Guest mode: the background check for new posts (the channels with their bell on) runs
     * only on an unmetered network. Default off — any connected network.
     */
    val webNotifyWifiOnly: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_WEB_NOTIFY_WIFI_ONLY] ?: false
    }

    suspend fun setWebNotifyWifiOnly(enabled: Boolean) {
        dataStore.edit { it[KEY_WEB_NOTIFY_WIFI_ONLY] = enabled }
    }

    /**
     * Playback speed of the inline audio session, one per bucket: [speechPlaybackSpeed] for
     * voice messages and round videos, [musicPlaybackSpeed] for audio tracks — a voice note
     * at 2× must not make the next song play at 2×. A reading preference like the text size,
     * so it is kept across sign-outs. Default 1×.
     */
    val speechPlaybackSpeed: Flow<Float> = dataStore.data.map { prefs ->
        prefs[KEY_SPEECH_SPEED] ?: 1f
    }

    val musicPlaybackSpeed: Flow<Float> = dataStore.data.map { prefs ->
        prefs[KEY_MUSIC_SPEED] ?: 1f
    }

    suspend fun setPlaybackSpeed(speech: Boolean, speed: Float) {
        dataStore.edit { it[if (speech) KEY_SPEECH_SPEED else KEY_MUSIC_SPEED] = speed }
    }

    /**
     * Whether the playback notification and lock screen show what is playing — the track
     * title, performer and cover — instead of only "Hortay" and the kind of recording
     * ("Voice message", "Audio track", "Video message"). Default true (Telegram shows details too);
     * Settings → Privacy turns it off for readers who don't want a channel's audio titles on
     * the lock screen.
     */
    val lockScreenTrackDetails: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_LOCK_SCREEN_DETAILS] ?: true
    }

    suspend fun setLockScreenTrackDetails(enabled: Boolean) {
        dataStore.edit { it[KEY_LOCK_SCREEN_DETAILS] = enabled }
    }

    /**
     * Epoch-ms of the last successful TDLib [TdApi.OptimizeStorage] sweep. Read by
     * [TdClient] to throttle the cleanup to once per day —
     * scanning a multi-GB tdlib-files directory on every cold start used to add real
     * latency to the splash → feed handoff.
     */
    suspend fun lastStorageOptimizeAt(): Long =
        dataStore.data.first()[KEY_LAST_STORAGE_OPTIMIZE_AT] ?: 0L

    suspend fun setLastStorageOptimizeAt(epochMs: Long) {
        dataStore.edit { it[KEY_LAST_STORAGE_OPTIMIZE_AT] = epochMs }
    }

    /**
     * Settings → Головне ([StoriesPrefs]), pre-warmed like [readingPrefsState] so the feed
     * doesn't fold or unfold its stories, or gain the header's "Головне · N" button, a frame
     * after launch.
     */
    val storiesPrefs: StateFlow<StoriesPrefs> = dataStore.data.map { prefs ->
        StoriesPrefs(
            inFeed = prefs[KEY_STORIES_TAB] ?: false,
            awayCard = prefs[KEY_STORIES_AWAY_CARD] ?: false,
            minSources = storyMinSourcesFromStored(prefs[KEY_STORIES_MIN_SOURCES]),
            minSourcesChosen = prefs[KEY_STORIES_MIN_SOURCES] != null,
            order = StoryOrder.fromStored(prefs[KEY_STORIES_ORDER]),
            reprintsOneSource = prefs[KEY_STORIES_REPRINTS_ONE_SOURCE] ?: true,
            pictureEvidence = prefs[KEY_STORIES_PICTURE_EVIDENCE] ?: true,
        )
    }.distinctUntilChanged().stateIn(
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
        SharingStarted.Eagerly,
        StoriesPrefs(),
    )

    suspend fun setStoriesInFeed(enabled: Boolean) {
        dataStore.edit { it[KEY_STORIES_TAB] = enabled }
    }

    suspend fun setStoriesAwayCard(enabled: Boolean) {
        dataStore.edit { it[KEY_STORIES_AWAY_CARD] = enabled }
    }

    suspend fun setStoriesMinSources(count: Int) {
        dataStore.edit { it[KEY_STORIES_MIN_SOURCES] = storyMinSourcesFromStored(count) }
    }

    suspend fun setStoriesOrder(order: StoryOrder) {
        dataStore.edit { it[KEY_STORIES_ORDER] = order.name }
    }

    suspend fun setStoriesReprintsOneSource(enabled: Boolean) {
        dataStore.edit { it[KEY_STORIES_REPRINTS_ONE_SOURCE] = enabled }
    }

    suspend fun setStoriesPictureEvidence(enabled: Boolean) {
        dataStore.edit { it[KEY_STORIES_PICTURE_EVIDENCE] = enabled }
    }

    /**
     * The "while you were away" marks of [dev.lyo.hortay.data.stories.StoryBreakTracker]:
     * when the app last left the foreground, and the start and end of the last break long
     * enough to count. Epoch ms, 0 = never.
     */
    suspend fun storiesBreakMarks(): Triple<Long, Long, Long> {
        val prefs = dataStore.data.first()
        return Triple(
            prefs[KEY_STORIES_LAST_SEEN_AT] ?: 0L,
            prefs[KEY_STORIES_BREAK_START] ?: 0L,
            prefs[KEY_STORIES_BREAK_END] ?: 0L,
        )
    }

    suspend fun setStoriesLastSeenAt(epochMs: Long) {
        dataStore.edit { it[KEY_STORIES_LAST_SEEN_AT] = epochMs }
    }

    suspend fun setStoriesBreak(startMs: Long, endMs: Long) {
        dataStore.edit {
            it[KEY_STORIES_BREAK_START] = startMs
            it[KEY_STORIES_BREAK_END] = endMs
        }
    }

    private companion object {
        // Named for the former "Головне" tab; now "group stories in the feed" (same switch,
        // so a reader who turned the tab off keeps stories out of the feed too).
        val KEY_STORIES_TAB = booleanPreferencesKey("stories_tab")
        val KEY_STORIES_AWAY_CARD = booleanPreferencesKey("stories_away_card")
        val KEY_STORIES_MIN_SOURCES = intPreferencesKey("stories_min_sources")
        val KEY_STORIES_ORDER = stringPreferencesKey("stories_order")
        val KEY_STORIES_REPRINTS_ONE_SOURCE = booleanPreferencesKey("stories_reprints_one_source")
        val KEY_STORIES_PICTURE_EVIDENCE = booleanPreferencesKey("stories_picture_evidence")
        val KEY_STORIES_LAST_SEEN_AT = longPreferencesKey("stories_last_seen_at")
        val KEY_STORIES_BREAK_START = longPreferencesKey("stories_break_start")
        val KEY_STORIES_BREAK_END = longPreferencesKey("stories_break_end")
        val KEY_LAST_STORAGE_OPTIMIZE_AT = longPreferencesKey("last_storage_optimize_at")
        val KEY_FEED_ORDER = stringPreferencesKey("feed_order")
        val KEY_DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val KEY_SNAP_SCROLL = booleanPreferencesKey("snap_scroll")
        val KEY_ARCHIVE_IN_ALL_FEED = booleanPreferencesKey("archive_in_all_feed")
        val KEY_FEED_START_TAB = stringPreferencesKey("feed_start_tab")
        /** Pre-split single grouping switch; read only as the fallback of the three below. */
        val KEY_GROUP_FEED = booleanPreferencesKey("group_feed")
        val KEY_GROUP_FORWARDS = booleanPreferencesKey("group_forwards")
        val KEY_GROUP_SERIES = booleanPreferencesKey("group_series")
        val KEY_GROUP_COVERAGE = booleanPreferencesKey("group_coverage")
        val KEY_CHANNEL_TOPICS = booleanPreferencesKey("channel_topics")
        val KEY_QUICK_REACTION_OFF = booleanPreferencesKey("quick_reaction_off")
        val KEY_INLINE_VIDEO_AUTOPLAY = booleanPreferencesKey("inline_video_autoplay")
        val KEY_HIDE_ONLINE_STATUS = booleanPreferencesKey("hide_online_status")
        val KEY_COUNT_WEB_VIEWS = booleanPreferencesKey("count_web_views")
        val KEY_WEB_NOTIFY_WIFI_ONLY = booleanPreferencesKey("web_notify_wifi_only")
        val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        val KEY_PURE_BLACK = booleanPreferencesKey("pure_black")
        val KEY_TEXT_SCALE = stringPreferencesKey("text_scale")
        val KEY_POST_LENGTH = stringPreferencesKey("post_length")
        val KEY_QUIET_CARDS = booleanPreferencesKey("quiet_cards")
        val KEY_EMOJI_STYLE = stringPreferencesKey("emoji_style")
        val KEY_QUICK_REACTION = stringPreferencesKey("quick_reaction")
        val KEY_SPEECH_SPEED = floatPreferencesKey("playback_speed_speech")
        val KEY_MUSIC_SPEED = floatPreferencesKey("playback_speed_music")
        val KEY_LOCK_SCREEN_DETAILS = booleanPreferencesKey("lock_screen_track_details")
        val KEY_FEED_VIEW = stringPreferencesKey("feed_view")
        val KEY_FEED_VIEW_BY_SCOPE = stringPreferencesKey("feed_view_by_scope")
        val KEY_FEED_VIEW_PER_TAB = booleanPreferencesKey("feed_view_per_tab")
        val KEY_FEED_VIEW_PINCH = booleanPreferencesKey("feed_view_pinch")
        val KEY_FEED_SWIPE_HINT_SEEN = booleanPreferencesKey("feed_swipe_hint_seen")
    }
}

private val Context.settingsDataStore by preferencesDataStore(
    name = "settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/** Telegram's heart reaction is the bare U+2764, without a variation selector. */
const val DEFAULT_QUICK_REACTION = "\u2764"

/** What Settings offers for the double-tap reaction: free reactions most channels allow. */
val QUICK_REACTION_CHOICES: List<String> =
    listOf("\u2764", "\uD83D\uDC4D", "\uD83D\uDD25", "\uD83D\uDE01", "\uD83D\uDC4F", "\uD83C\uDF89")

/** Which of the merged feed's declutter features are on; see [SettingsStore.feedGrouping]. */
@androidx.compose.runtime.Immutable
data class FeedGrouping(
    val forwards: Boolean = false,
    val series: Boolean = false,
    val coverage: Boolean = false,
)
