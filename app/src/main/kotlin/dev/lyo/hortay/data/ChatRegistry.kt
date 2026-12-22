package dev.lyo.hortay.data

import dev.lyo.hortay.data.discover.isChannelMember
import dev.lyo.hortay.data.subscriptions.supergroupChatId
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi
import java.util.concurrent.ConcurrentHashMap

/**
 * Session-scoped mirror of the TDLib users, supergroups and chats the update stream has
 * announced — the one place per-account entity metadata is cached.
 *
 * **Users / supergroups** are fed by this class's own collector. TDLib guarantees `updateUser` / `updateSupergroup` arrive before any id
 * that references them, and every later change re-sends the whole object — so a map
 * fed ONLY by those updates is always as fresh as TDLib's own store.
 *
 * This is deliberately not an LRU of RPC results: the old mapper-side LRU went stale on
 * renames / avatar changes because it was filled from `GetUser` answers and never
 * refreshed. Here the update stream owns every entry. A miss (the update landed before
 * this collector subscribed, or a different collector of the same SharedFlow ran first)
 * falls back to the offline `GetUser` / `GetSupergroup` RPC, whose answer is stored only
 * if no update has filled the slot meanwhile.
 *
 * **Chats** are written by `PostsRepository` ([rememberChat] on `UpdateNewChat`,
 * [forgetChat] on `UpdateChatTitle` / `UpdateChatPhoto` / `UpdateChatAccentColors`), not by a collector here. Its
 * `UpdateChatLastMessage` race gate checks "is the chat known yet?" and relies on the
 * write landing in the SAME coroutine that then flushes the parked last-messages; a
 * second collector here would reopen that window (a last-message parked after the flush
 * stays parked forever). Title / photo changes evict rather than mutate: [TdApi.Chat] is
 * an unsynchronised POJO read by concurrent workers, and the next [chat] call re-reads a
 * fresh object from TDLib's local store.
 *
 * Because of that eviction, "is the chat cached?" is NOT "has `UpdateNewChat` landed?".
 * The race gate asks [isKnownChat] instead: a chat id stays known from its first
 * [rememberChat] until [clear], surviving [forgetChat]. Gating on [cachedChat] parked every
 * last-message of a renamed / re-photographed channel forever — `UpdateNewChat` never
 * fires again for a known chat, so nothing flushed the park.
 *
 * **Membership.** [memberChatIds] is derived from the same supergroup mirror: the chat id
 * of every supergroup / channel whose `status` says the account is a member. It is the
 * authoritative "joined" signal — chat-list membership (`PostsRepository.mainChatIds` /
 * `archivedChatIds`) is not: a channel the account belongs to can reach the feed slice
 * before, or without, its `ChatListMain` / `ChatListArchive` entry being reported.
 */
class ChatRegistry(
    private val td: TdSender,
    maxUsers: Int = MAX_USERS,
) {
    /**
     * Bounded, unlike the other maps: TDLib sends `UpdateUser` for every comment author,
     * reaction sender and mention it ever resolves, so an unbounded mirror grew for the
     * whole session. Eviction is safe because the only reader is [user], whose miss
     * falls back to `GetUser` — an offline request served from TDLib's local store
     * (always as fresh as the update stream), never a network RPC.
     */
    private val users = LruMap<Long, TdApi.User>(maxUsers)
    private val supergroups = ConcurrentHashMap<Long, TdApi.Supergroup>()

    /**
     * Supergroups TDLib answered "Supergroup not found" for (400). A chat seen only as a
     * message's sender or forward source can be in TDLib's store without its supergroup, so
     * every post mapped from it asked again and logged a stack trace. Not asked again until
     * an `UpdateSupergroup` for it lands (which fills [supergroups] first) or [clear].
     */
    private val missingSupergroups: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private val chats = ConcurrentHashMap<Long, TdApi.Chat>()
    private val knownChatIds: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private val _memberChatIds = MutableStateFlow<PersistentSet<Long>>(persistentSetOf())

    /**
     * Chat ids of the supergroups / channels this account is a member of, per the
     * update-fed [TdApi.Supergroup.status] ([isChannelMember]). Live: a join or leave in any
     * client re-sends `UpdateSupergroup`. Wiped by [clear].
     */
    val memberChatIds: StateFlow<PersistentSet<Long>> = _memberChatIds.asStateFlow()

    private val _hiddenFromChatListIds = MutableStateFlow<PersistentSet<Long>>(persistentSetOf())

    /**
     * Chat ids of the channels the account joined "only for the newsfeed" — td_api.tl
     * `supergroup.is_hidden_from_chat_lists`, toggled by `toggleChatIsHiddenFromChatLists`.
     * Such a channel is a member ([memberChatIds]) yet sits in no chat list, so the chat-list
     * sets can't tell it apart from a joined channel whose list entry is merely late; this
     * set can. Fed by the same supergroup mirror as [memberChatIds] (live on every
     * `UpdateSupergroup`); wiped by [clear].
     */
    val hiddenFromChatListIds: StateFlow<PersistentSet<Long>> = _hiddenFromChatListIds.asStateFlow()

    /**
     * Collect user/supergroup updates. Call once at graph build; [clear] runs on logout
     * from `AppGraph.runLogoutCleanup`, AFTER `PostsRepository.clear()` (an in-flight
     * history load would otherwise re-insert the old account's chats behind the wipe).
     */
    fun bind(scope: CoroutineScope) {
        scope.launch { td.updates.collect(::onUpdate) }
    }

    internal fun onUpdate(update: TdApi.Update) {
        when (update) {
            is TdApi.UpdateUser -> users[update.user.id] = update.user
            is TdApi.UpdateSupergroup -> update.supergroup?.let { group ->
                supergroups[group.id] = group
                missingSupergroups -= group.id
                recordMembership(group)
            }
            else -> Unit
        }
    }

    private fun recordMembership(group: TdApi.Supergroup) {
        val chatId = supergroupChatId(group.id)
        val member = isChannelMember(group.status)
        _memberChatIds.update { if (member) it.adding(chatId) else it.removing(chatId) }
        val hidden = group.isChannel && group.isHiddenFromChatLists
        _hiddenFromChatListIds.update { if (hidden) it.adding(chatId) else it.removing(chatId) }
    }

    /**
     * Fills [memberChatIds] for supergroup chats in [chatIds] whose supergroup the mirror
     * has not seen (an update that landed before [bind] subscribed): one offline
     * `GetSupergroup` each, served from TDLib's local store — never the network. Ids the
     * mirror already holds cost nothing; non-supergroup chat ids are skipped.
     */
    suspend fun resolveMemberships(chatIds: Collection<Long>) {
        chatIds.asSequence()
            .filter { it < SUPERGROUP_CHAT_ID_BASE }
            .map { SUPERGROUP_CHAT_ID_BASE - it }
            .filterNot { supergroups.containsKey(it) }
            .forEach { supergroup(it) }
    }

    suspend fun user(userId: Long): TdApi.User? =
        users[userId] ?: runCatching { td.send(TdApi.GetUser(userId)) }
            .warnUnlessCancelled("ChatRegistry", "getUser")
            .getOrNull()
            ?.let { fetched -> users.putIfAbsent(userId, fetched) ?: fetched }

    suspend fun supergroup(supergroupId: Long): TdApi.Supergroup? {
        supergroups[supergroupId]?.let { return it }
        if (supergroupId in missingSupergroups) return null
        val result = runCatching { td.send(TdApi.GetSupergroup(supergroupId)) }
        val error = result.exceptionOrNull()
        if (error is TdClient.TdException && error.code == NOT_FOUND_CODE) {
            missingSupergroups += supergroupId
            return null
        }
        return result.warnUnlessCancelled("ChatRegistry", "getSupergroup $supergroupId")
            .getOrNull()
            ?.let { fetched ->
                supergroups.putIfAbsent(supergroupId, fetched) ?: fetched.also(::recordMembership)
            }
    }

    /** Synchronous supergroup read — no RPC; `null` until `UpdateSupergroup` lands. */
    fun cachedSupergroup(supergroupId: Long): TdApi.Supergroup? = supergroups[supergroupId]

    /** Synchronous chat read — no RPC. */
    fun cachedChat(chatId: Long): TdApi.Chat? = chats[chatId]

    /**
     * Cached chat, else the offline `GetChat` (TDLib serves it from its local store once
     * the chat has been seen). A fetched chat is stored unless a fresher one landed
     * meanwhile. Failures are logged and read as `null`.
     */
    suspend fun chat(chatId: Long): TdApi.Chat? =
        chats[chatId] ?: runCatching { td.send(TdApi.GetChat(chatId)) }
            .warnUnlessCancelled("ChatRegistry", "getChat")
            .getOrNull()
            ?.let { fetched -> chats.putIfAbsent(chatId, fetched) ?: fetched }

    fun rememberChat(chat: TdApi.Chat) {
        chats[chat.id] = chat
        knownChatIds += chat.id
    }

    /** True once [rememberChat] ran for [chatId] this session; [forgetChat] keeps it known. */
    fun isKnownChat(chatId: Long): Boolean = chatId in knownChatIds

    fun forgetChat(chatId: Long) {
        chats.remove(chatId)
    }

    fun clear() {
        users.clear()
        supergroups.clear()
        missingSupergroups.clear()
        chats.clear()
        knownChatIds.clear()
        _memberChatIds.value = persistentSetOf()
        _hiddenFromChatListIds.value = persistentSetOf()
    }

    internal companion object {
        /** TDLib's answer to `GetSupergroup` for a supergroup it holds no data for. */
        private const val NOT_FOUND_CODE = 400

        /** A few screens of comment threads; a miss costs one offline `GetUser`. */
        const val MAX_USERS = 2_048

        /** Supergroup chat ids are `-10^12 - supergroupId` (see [supergroupChatId]). */
        const val SUPERGROUP_CHAT_ID_BASE = -1_000_000_000_000L
    }
}

/** Minimal thread-safe access-ordered LRU — just the three operations [ChatRegistry] needs. */
private class LruMap<K : Any, V : Any>(private val capacity: Int) {
    private val map = object : LinkedHashMap<K, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > capacity
    }

    @Synchronized operator fun get(key: K): V? = map[key]

    @Synchronized operator fun set(key: K, value: V) {
        map[key] = value
    }

    @Synchronized fun putIfAbsent(key: K, value: V): V? = map[key] ?: run {
        map[key] = value
        null
    }

    @Synchronized fun clear() = map.clear()
}
