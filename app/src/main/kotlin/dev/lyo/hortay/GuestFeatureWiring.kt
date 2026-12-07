package dev.lyo.hortay

import android.content.Context
import dev.lyo.hortay.data.SettingsStore
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.bookmarkKey
import dev.lyo.hortay.data.embed.EmbedderHolder
import dev.lyo.hortay.data.stories.StoriesRepository
import dev.lyo.hortay.data.stories.StoryBreakTracker
import dev.lyo.hortay.data.stories.StoryLanguageDetector
import dev.lyo.hortay.data.stories.StoryReaderLanguage
import dev.lyo.hortay.data.web.WebFeedSource
import dev.lyo.hortay.data.web.WebNotifyCoordinator
import dev.lyo.hortay.data.web.WebPostAdapter
import dev.lyo.hortay.data.web.WebRepository
import dev.lyo.hortay.ui.media.MediaShareActions
import dev.lyo.hortay.ui.shortcuts.ChannelShortcuts
import dev.lyo.hortay.ui.widget.WidgetLinkStyle
import dev.lyo.hortay.ui.widget.WidgetSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.io.File

/*
 * Wiring that brings the signed-in reading features to guest mode over the `web.db` feed —
 * kept out of AppGraph so the graph stays a list of singletons. Nothing here makes a request:
 * every input is the guest pool, its local read cursors, or Coil's disk cache.
 */

/** Coil's on-disk copy of a URL, or null — a read of the cache only, never a request. */
internal fun coilCachedFileReader(context: Context): (String) -> File? {
    val appContext = context.applicationContext
    return { url -> MediaShareActions.coilCachePath(appContext, url)?.let { File(it) } }
}

/** What a guest channel's launcher shortcut shows, or null when it isn't followed. */
internal fun WebFeedSource.shortcutChannel(chatId: Long): ChannelShortcuts.GuestShortcutChannel? =
    channels.value
        .firstOrNull { it.isSubscribed && WebPostAdapter.stableChatId(it.info.username) == chatId }
        ?.let { ChannelShortcuts.GuestShortcutChannel(it.info.username, it.info.title, it.info.avatarUrl) }

/**
 * "Головне" over the guest feed: the same engine as the signed-in digest, fed the guest pool.
 * "Mark read" moves each channel's LOCAL read cursor (as the guest dwell ack does, without a
 * view report — the reader didn't look at those posts). Pictures count as evidence only when
 * Coil already holds them on disk. Smart grouping's model, when installed, helps as in the
 * signed-in digest (same holder, same vector cache). Not account state: no session hook.
 */
internal fun buildGuestStoriesRepository(
    feed: WebFeedSource,
    repository: WebRepository,
    notify: WebNotifyCoordinator,
    settings: SettingsStore,
    storyBreak: StoryBreakTracker,
    cachedFile: (String) -> File?,
    scope: CoroutineScope,
    embedders: EmbedderHolder,
    memoryFile: File? = null,
    languageDetector: StoryLanguageDetector? = null,
    readerLanguage: () -> StoryReaderLanguage? = { null },
): StoriesRepository = StoriesRepository(
    pool = feed.posts,
    excludedBookmarkKeys = feed.savedOnlyKeys,
    prefs = settings.storiesPrefs,
    storyBreak = storyBreak.current,
    markReadInChat = { chatId, messageIds ->
        val username = feed.channels.value
            .firstOrNull { WebPostAdapter.stableChatId(it.info.username) == chatId }
            ?.info?.username
        val seq = messageIds.maxOrNull()
        if (username != null && seq != null) {
            repository.markChannelRead(username, seq)
            notify.onChannelRead(username, seq)
        }
    },
    scope = scope,
    cachedPictureFile = cachedFile,
    embedders = embedders,
    memoryFile = memoryFile,
    languageDetector = languageDetector,
    readerLanguage = readerLanguage,
)

/**
 * Home-screen widget in guest mode: the guest feed (saved-only rows left out) and its local
 * unread, for as long as [guestActive] holds. Signing in starts the signed-in feed on the
 * Ready edge ([WidgetSync.start] cancels this run); leaving guest mode stops it.
 */
internal fun startGuestWidget(
    widget: WidgetSync,
    feed: WebFeedSource,
    guestActive: Flow<Boolean>,
    scope: CoroutineScope,
) {
    scope.launch {
        guestActive.collectLatest { active ->
            if (!active) return@collectLatest
            coroutineScope {
                val posts: Flow<List<TimelinePost>> = combine(feed.posts, feed.savedOnlyKeys) { all, savedOnly ->
                    if (savedOnly.isEmpty()) all else all.filterNot { it.bookmarkKey() in savedOnly }
                }
                widget.start(
                    scope = this,
                    posts = posts,
                    unread = WidgetSync.guestUnread(posts, feed.chatReadCursors),
                    style = WidgetLinkStyle.Guest,
                )
            }
        }
    }
}
