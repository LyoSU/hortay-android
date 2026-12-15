package dev.lyo.hortay.data.subscriptions

import dev.lyo.hortay.data.TdSender
import dev.lyo.hortay.data.discover.isChannelMember
import dev.lyo.hortay.data.posts.FollowedRefresh
import dev.lyo.hortay.data.posts.PostsRepository
import dev.lyo.hortay.data.suspendRunCatching
import dev.lyo.hortay.data.warnUnlessCancelled
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.drinkless.tdlib.TdApi

/**
 * "Read without joining" for the signed-in account: follow / unfollow a public channel, the
 * cold-start restore of followed channels, and the hand-off to Telegram when the user joins
 * one. The store is [FollowedChannelsStore]; the periodic refresh is
 * [FollowedChannelsRefresher]; the feed side lives in [PostsRepository]. See ARCHITECTURE.md
 * → "Read without joining".
 *
 * The account never calls `JoinChat` here: a followed channel is read through
 * `GetChatHistory`, which works for a public channel the account is not a member of, and
 * the read position is kept locally because Telegram keeps none for a non-member.
 */
class FollowedChannels(
    private val td: TdSender,
    private val store: FollowedChannelsStore,
    private val posts: PostsRepository,
    private val nowMs: () -> Long = System::currentTimeMillis,
    /** App in the foreground; a false → true edge retries the pending hand-offs. */
    private val foreground: Flow<Boolean> = posts.foregroundState,
) {
    enum class FollowResult { Followed, AlreadyFollowed, LimitReached, AlreadyMember, NotPublicChannel, Unavailable }

    private val startLock = Any()

    /** The current session's watchers; guarded by [startLock]. */
    private var sessionJob: Job? = null

    /**
     * One hand-off at a time: the join watcher and the foreground retry can reach the same
     * chat together, and two pushes of one cursor would be one `ViewMessages` too many.
     */
    private val handOffLock = Mutex()

    /**
     * Follow [chatId]. Only a public CHANNEL the account is not a member of qualifies —
     * checked offline (`GetChat` / `GetSupergroup` are served from TDLib's local store, the
     * same reads as [KnownChannelMembership]). The membership answer comes from
     * `GetSupergroup`, not `GetChat`: a chat object exists for a channel the account left or
     * only previewed.
     *
     * On success the entry is stored, then seeded with ONE user-initiated `GetChatHistory`
     * of [FOLLOWED_SEED_LIMIT] (no window wait — the user is waiting; TdClient still counts
     * it). The seeded history enters the feed AS READ: the read cursor and last-seen id both
     * move to its newest id. A seed that fails offline keeps the entry; the refresher's first
     * successful pass seeds the cursor the same way.
     *
     * @param restoring an entry [unfollow] returned, for an undo: its read cursor is kept,
     *   so posts published since the unfollow show as unread.
     */
    suspend fun follow(chatId: Long, restoring: FollowedChannel? = null): FollowResult {
        val chat = suspendRunCatching { td.send(TdApi.GetChat(chatId)) }.getOrNull()
            ?: return FollowResult.Unavailable
        val type = chat.type as? TdApi.ChatTypeSupergroup
        if (type == null || !type.isChannel) return FollowResult.NotPublicChannel
        val group = suspendRunCatching { td.send(TdApi.GetSupergroup(type.supergroupId)) }.getOrNull()
            ?: return FollowResult.Unavailable
        if (!group.isChannel) return FollowResult.NotPublicChannel
        if (isChannelMember(group.status)) return FollowResult.AlreadyMember
        val username = group.usernames?.activeUsernames?.firstOrNull() ?: return FollowResult.NotPublicChannel

        val entry = restoring?.copy(title = chat.title.orEmpty(), username = username, status = FollowedChannel.Status.Ok)
            ?: FollowedChannel(
                chatId = chatId,
                username = username,
                title = chat.title.orEmpty(),
                addedAtMs = nowMs(),
                readCursor = 0L,
                lastSeenMessageId = 0L,
                status = FollowedChannel.Status.Ok,
            )
        // Marked seeding BEFORE the entry is visible: the refresher wakes on the store's ids
        // and must not send its own GetChatHistory for the channel while the seed's is out.
        store.beginSeeding(chatId)
        try {
            when (store.add(entry)) {
                AddResult.AlreadyFollowed -> return FollowResult.AlreadyFollowed
                AddResult.LimitReached -> return FollowResult.LimitReached
                AddResult.Added -> Unit
            }
            val seed = suspendRunCatching {
                // No catch-up hold: the user is waiting, and a channel TDLib has no tail for
                // is fetched from the server by the page itself. The refresher's first check
                // catches up one that had a stale tail.
                posts.refreshFollowedChannel(
                    chatId,
                    limit = FOLLOWED_SEED_LIMIT,
                    sinceMessageId = entry.lastSeenMessageId,
                    catchUp = false,
                )
            }.warnUnlessCancelled(TAG, "seed($chatId)").getOrDefault(FollowedRefresh.Failed)
            when (seed) {
                is FollowedRefresh.NewPosts -> {
                    if (entry.readCursor <= 0L) store.advanceReadCursor(chatId, seed.newestId)
                    store.markSeen(chatId, seed.newestId)
                }
                FollowedRefresh.Unavailable -> {
                    store.remove(chatId)
                    return FollowResult.Unavailable
                }
                else -> Unit
            }
            return FollowResult.Followed
        } finally {
            store.endSeeding(chatId)
        }
    }

    /** Stop following [chatId]; returns the removed entry for an undo ([follow] `restoring`). */
    suspend fun unfollow(chatId: Long): FollowedChannel? = store.remove(chatId)

    /**
     * Start this session's background work in [scope] (the account session scope — a logout
     * cancels it): the offline cold-start restore, the join hand-off and title / username
     * upkeep. Idempotent while the previous start is still running, so a repeated `Ready`
     * edge does not double the watchers.
     */
    fun start(scope: CoroutineScope) {
        synchronized(startLock) {
            if (sessionJob?.isActive == true) return
            sessionJob = scope.launch {
                launch { restoreLocally() }
                launch { watchJoins() }
                launch { retryOnForeground() }
                launch { watchMeta() }
            }
        }
    }

    /** One `GetMessageLocally` per followed channel — see [PostsRepository.restoreFollowedLocally]. */
    private suspend fun restoreLocally() {
        store.awaitLoaded()
        val lastSeen = store.channels.value.mapValues { it.value.lastSeenMessageId }
        if (lastSeen.isNotEmpty()) posts.restoreFollowedLocally(lastSeen)
    }

    /**
     * Join hand-off. A followed channel showing up in a chat list (or in the supergroup
     * member set, which can land first) means the account joined
     * it — in another client, or through a Join button here. Its LOCAL read position is
     * pushed to Telegram first and only then is the entry dropped: the server held no cursor
     * for the account while it wasn't a member, so the joined channel would otherwise open
     * with every post unread. The push is NonCancellable inside the repository.
     *
     * A push that fails (offline, a FLOOD_WAIT outlasting the send timeout) used to drop the
     * entry anyway — the one record of the read position — and the joined channel opened
     * all-unread. Now the entry becomes a pending hand-off
     * ([FollowedChannelsStore.markHandOffPending]) and is retried on the next emission of
     * this watcher and on the next foreground edge ([retryOnForeground]) — never in a loop
     * or on a timer. The emitted set is the joined followed channels PLUS the pending ones,
     * so moving an entry from one to the other leaves it unchanged and does not re-fire.
     */
    private suspend fun watchJoins() {
        combine(
            posts.mainChatIds,
            posts.archivedChatIds,
            posts.memberChatIds,
            store.ids,
            store.pendingHandOffs,
        ) { main, archived, members, followed, pending ->
            followed.filterTo(HashSet()) { it in main || it in archived || it in members } + pending.keys
        }
            .distinctUntilChanged()
            .filter { it.isNotEmpty() }
            .collect { joined -> joined.forEach { handOff(it) } }
    }

    /**
     * Retries every pending hand-off when the app comes back to the foreground. The first
     * value is skipped: at session start [watchJoins]' first emission already covers the
     * pending entries restored from disk.
     */
    private suspend fun retryOnForeground() {
        foreground.distinctUntilChanged().drop(1).filter { it }.collect {
            store.pendingHandOffs.value.keys.forEach { handOff(it) }
        }
    }

    /**
     * Push [chatId]'s local read position and drop the entry, or park it as a pending
     * hand-off when the push fails. Skips the push when the server's cursor is already at or
     * past the local one — the reader caught up in another client, or an earlier push landed
     * without its answer reaching us.
     */
    private suspend fun handOff(chatId: Long) {
        handOffLock.withLock {
            // The push suspends; the reader may read further meanwhile. Drop the entry only
            // if it still holds the pushed position — else push the newer one. Bounded: a
            // position still moving after that is parked as pending and retried later.
            repeat(HAND_OFF_ATTEMPTS) {
                val entry = store.channels.value[chatId] ?: store.pendingHandOffs.value[chatId] ?: return
                val pushed = serverCursorAtLeast(chatId, entry.readCursor) ||
                    posts.pushFollowedReadPosition(chatId, entry.readCursor)
                if (!pushed) {
                    store.markHandOffPending(chatId)
                    return
                }
                when (store.removeHandedOff(chatId, entry)) {
                    FollowedChannelsStore.HandOffRemoval.Removed,
                    FollowedChannelsStore.HandOffRemoval.Replaced -> return
                    FollowedChannelsStore.HandOffRemoval.Newer -> Unit
                }
            }
            store.markHandOffPending(chatId)
        }
    }

    /** `chat.last_read_inbox_message_id` ≥ [cursor], from TDLib's local chat object (offline). */
    private suspend fun serverCursorAtLeast(chatId: Long, cursor: Long): Boolean {
        if (cursor <= 0L) return true
        val chat = suspendRunCatching { td.send(TdApi.GetChat(chatId)) }.getOrNull() ?: return false
        return chat.lastReadInboxMessageId >= cursor
    }

    /**
     * A pending hand-off whose server cursor caught up needs no push: drop it. Not under
     * [handOffLock] — this runs on the update collector, which must never wait behind a push
     * parked on the FLOOD_WAIT gate. A push in flight for the same chat finds the entry gone
     * afterwards, and both of its outcomes are then no-ops.
     */
    private suspend fun dropCaughtUp(chatId: Long, serverCursor: Long) {
        val entry = store.pendingHandOffs.value[chatId] ?: return
        if (serverCursor >= entry.readCursor) store.remove(chatId)
    }

    /**
     * Keeps the stored title and handle current from the update stream, so a list built from
     * the store (the Channels tab) does not show a renamed channel's old name. Cheap:
     * a non-followed chat is one map lookup, and the store writes only on a real change.
     * Also drops a pending hand-off once `UpdateChatReadInbox` shows the server's cursor at
     * or past the local one.
     */
    private suspend fun watchMeta() {
        td.updates.collect { update ->
            when (update) {
                is TdApi.UpdateChatReadInbox -> {
                    if (update.chatId in store.pendingHandOffs.value) {
                        dropCaughtUp(update.chatId, update.lastReadInboxMessageId)
                    }
                }
                is TdApi.UpdateChatTitle -> {
                    val entry = store.channels.value[update.chatId] ?: return@collect
                    store.updateMeta(update.chatId, update.title.orEmpty(), entry.username)
                }
                is TdApi.UpdateSupergroup -> {
                    val group = update.supergroup ?: return@collect
                    val chatId = supergroupChatId(group.id)
                    val entry = store.channels.value[chatId] ?: return@collect
                    store.updateMeta(chatId, entry.title, group.usernames?.activeUsernames?.firstOrNull())
                }
                else -> Unit
            }
        }
    }

    private companion object {
        const val TAG = "FollowedChannels"

        /** Pushes per hand-off while the read position keeps moving under it. */
        const val HAND_OFF_ATTEMPTS = 3
    }
}

/** TDLib's chat id for supergroup / channel [supergroupId] (`-10^12 - id`). */
internal fun supergroupChatId(supergroupId: Long): Long = -1_000_000_000_000L - supergroupId

/**
 * History a fresh follow is seeded with: one user-initiated `GetChatHistory`, so the channel
 * lands in the feed with a screenful of context. All of it enters as read.
 */
const val FOLLOWED_SEED_LIMIT = 20
