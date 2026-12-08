package dev.lyo.hortay.data.topics

import dev.lyo.hortay.data.AccountSession
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.subscriptions.FollowedChannel
import dev.lyo.hortay.data.web.ChannelEntry
import dev.lyo.hortay.data.web.WebPostAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap

/**
 * Channel topics for both modes: [account] (signed in, keyed by TDLib chat id, wiped on
 * logout) and [guest] (keyed by the guest channel's stable chat id, kept — guest mode has no
 * session). Inputs come only from what the device already holds — the feed pool's post text,
 * channel titles, @usernames from TDLib's local store (offline `GetChat` / `GetSupergroup`)
 * and, in guest mode, the about text read off the channel page. No request of its own, and
 * no embedding pass: see [ChannelTopicClassifier].
 *
 * Opt-in: [enabled] is Settings → Feed → Channel topics, off by default. While it is off,
 * [watchAccount] / [watchGuest] load nothing and classify nothing; turning it on starts the
 * pass, turning it off cancels the running one.
 *
 * [watchAccount] / [watchGuest] run while the Channels tab is on screen; the store skips
 * channels whose result is still fresh, so a pass over an unchanged pool is a grouping and a
 * map lookup per channel. Every channel in the input gets a result — one without posts is
 * classified from its name, one the rules can't place lands in Other — and is refined as
 * posts arrive.
 *
 * A pass always runs to the end and the next one takes the newest pool ([conflate]), at most
 * one per [WATCH_GAP_MS]. Tried `debounce` + `collectLatest`: the pool changes every few
 * hundred milliseconds (view and reaction counts), so the debounce never fired and a pass,
 * once started, was cancelled by the next emission — a 444-channel account had a third of
 * its channels classified after minutes on the tab. All work runs off the main thread.
 */
class ChannelTopicsHolder(
    dir: File,
    session: AccountSession,
    private val enabled: Flow<Boolean>,
    private val accountPosts: () -> StateFlow<List<TimelinePost>>,
    private val followed: () -> StateFlow<Map<Long, FollowedChannel>>,
    private val publicUsername: suspend (Long) -> String?,
    private val guestPosts: () -> StateFlow<List<TimelinePost>>,
    private val guestChannels: () -> StateFlow<List<ChannelEntry>>,
) {
    val account: ChannelTopics = ChannelTopics(File(dir, "account.json"))
    val guest: ChannelTopics = ChannelTopics(File(dir, "guest.json"))

    /** @usernames looked up once per channel per session (offline, but one lookup each). */
    private val usernames = ConcurrentHashMap<Long, Optional<String>>()

    init {
        session.onEnd("channelTopics") {
            usernames.clear()
            account.wipe()
        }
    }

    /** Keeps [account] up to date with the pool while the caller's scope lives and [enabled] is on. */
    suspend fun watchAccount() {
        enabled.distinctUntilChanged().collectLatest { on -> if (on) runAccount() }
    }

    private suspend fun runAccount() {
        account.load()
        // The wipe generation is read when the pool emits, before the pass is built: a
        // logout while the pass waits in the conflated buffer or builds drops it.
        combine(accountPosts(), followed()) { posts, f -> Triple(posts, f, account.generation) }
            .conflate()
            .collect { (posts, f, generation) ->
                account.refresh(withContext(Dispatchers.Default) { accountInputs(posts, f) }, generation)
                delay(WATCH_GAP_MS)
            }
    }

    /** Keeps [guest] up to date with `web.db`'s channels and posts while the caller's scope lives and [enabled] is on. */
    suspend fun watchGuest() {
        enabled.distinctUntilChanged().collectLatest { on -> if (on) runGuest() }
    }

    private suspend fun runGuest() {
        guest.load()
        combine(guestPosts(), guestChannels()) { posts, channels -> posts to channels }
            .conflate()
            .collect { (posts, channels) ->
                guest.refresh(withContext(Dispatchers.Default) { guestInputs(posts, channels) })
                delay(WATCH_GAP_MS)
            }
    }

    private suspend fun accountInputs(
        posts: List<TimelinePost>,
        followed: Map<Long, FollowedChannel>,
    ): List<ChannelTopicInput> {
        val byChat = posts.groupBy { it.chatId }
        val ids = byChat.keys + followed.keys
        return ids.map { chatId ->
            val list = byChat[chatId].orEmpty()
            val title = list.firstNotNullOfOrNull { it.channelContext?.name }
                ?: list.maxByOrNull { it.date }?.senderName
                ?: followed[chatId]?.title.orEmpty()
            val username = followed[chatId]?.username
                ?: usernames.getOrPut(chatId) { Optional.ofNullable(publicUsername(chatId)) }.orElse(null)
            input(chatId, title, username, null, list)
        }
    }

    private fun guestInputs(posts: List<TimelinePost>, channels: List<ChannelEntry>): List<ChannelTopicInput> {
        val byChat = posts.groupBy { it.chatId }
        return channels.filter { it.isSubscribed }.map { entry ->
            val chatId = WebPostAdapter.stableChatId(entry.info.username)
            input(chatId, entry.info.title, entry.info.username, entry.info.description, byChat[chatId].orEmpty())
        }
    }

    private fun input(
        chatId: Long,
        title: String,
        username: String?,
        description: String?,
        posts: List<TimelinePost>,
    ): ChannelTopicInput {
        val recent = posts.sortedByDescending { it.date }.take(MAX_POSTS)
        return ChannelTopicInput(
            chatId = chatId,
            text = ChannelTopicText(
                title = title,
                username = username,
                description = description?.takeIf { it.isNotBlank() },
                posts = recent.map { it.publishedContent.captionPlain },
            ),
            newestPostDate = recent.firstOrNull()?.date ?: 0L,
        )
    }

    private companion object {
        /** Pause between two passes; the newest pool is picked up after it. */
        const val WATCH_GAP_MS = 2_000L

        /** Newest posts per channel the classifier reads. */
        const val MAX_POSTS = 30
    }
}
