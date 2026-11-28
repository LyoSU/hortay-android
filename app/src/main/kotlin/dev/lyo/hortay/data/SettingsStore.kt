package dev.lyo.hortay.data

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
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
     * a second tap is not coming). Off restores the instant open. Default on with
     * [DEFAULT_QUICK_REACTION] — the one-gesture "like" readers know from other feeds.
     * The emoji and the off switch are stored apart, so switching the gesture off and
     * back on returns the reaction the reader had picked instead of the default.
     */
    val quickReaction: Flow<String?> = dataStore.data.map { prefs ->
        if (prefs[KEY_QUICK_REACTION_OFF] == true) {
            null
        } else {
            prefs[KEY_QUICK_REACTION]?.takeIf { it.isNotEmpty() } ?: DEFAULT_QUICK_REACTION
        }
    }.distinctUntilChanged()

    /** [quickReaction], pre-warmed like [emojiStyleState] so cards and Settings never start from the default. */
    val quickReactionState: StateFlow<String?> = quickReaction.stateIn(
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
        SharingStarted.Eagerly,
        DEFAULT_QUICK_REACTION,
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

    /**
     * Declutter the merged feed: copies of one forwarded post collapse into the earliest
     * one ("also forwarded by…"), and a channel's burst of posts folds under its first
     * post ("N more posts in this series"). See `ui/timeline/FeedClustering.kt`.
     * Default true — the feed reads better, and every folded post is one tap away.
     */
    val groupFeed: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_GROUP_FEED] ?: true
    }

    suspend fun setGroupFeed(enabled: Boolean) {
        dataStore.edit { it[KEY_GROUP_FEED] = enabled }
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
     * [TdClient] to throttle the cleanup to once per [STORAGE_OPTIMIZE_INTERVAL_MS] —
     * scanning a multi-GB tdlib-files directory on every cold start used to add real
     * latency to the splash → feed handoff.
     */
    suspend fun lastStorageOptimizeAt(): Long =
        dataStore.data.first()[KEY_LAST_STORAGE_OPTIMIZE_AT] ?: 0L

    suspend fun setLastStorageOptimizeAt(epochMs: Long) {
        dataStore.edit { it[KEY_LAST_STORAGE_OPTIMIZE_AT] = epochMs }
    }

    private companion object {
        val KEY_LAST_STORAGE_OPTIMIZE_AT = longPreferencesKey("last_storage_optimize_at")
        val KEY_FEED_ORDER = stringPreferencesKey("feed_order")
        val KEY_DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val KEY_SNAP_SCROLL = booleanPreferencesKey("snap_scroll")
        val KEY_ARCHIVE_IN_ALL_FEED = booleanPreferencesKey("archive_in_all_feed")
        val KEY_GROUP_FEED = booleanPreferencesKey("group_feed")
        val KEY_QUICK_REACTION_OFF = booleanPreferencesKey("quick_reaction_off")
        val KEY_INLINE_VIDEO_AUTOPLAY = booleanPreferencesKey("inline_video_autoplay")
        val KEY_HIDE_ONLINE_STATUS = booleanPreferencesKey("hide_online_status")
        val KEY_COUNT_WEB_VIEWS = booleanPreferencesKey("count_web_views")
        val KEY_WEB_NOTIFY_WIFI_ONLY = booleanPreferencesKey("web_notify_wifi_only")
        val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        val KEY_PURE_BLACK = booleanPreferencesKey("pure_black")
        val KEY_TEXT_SCALE = stringPreferencesKey("text_scale")
        val KEY_EMOJI_STYLE = stringPreferencesKey("emoji_style")
        val KEY_QUICK_REACTION = stringPreferencesKey("quick_reaction")
        val KEY_SPEECH_SPEED = floatPreferencesKey("playback_speed_speech")
        val KEY_MUSIC_SPEED = floatPreferencesKey("playback_speed_music")
        val KEY_LOCK_SCREEN_DETAILS = booleanPreferencesKey("lock_screen_track_details")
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
