package dev.lyo.hortay.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.drinkless.tdlib.TdApi
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Mirror of the user's Telegram chat folders ("filters"). Both the folder *list*
 * ([folders], lightweight `ChatFolderInfo`) and the per-folder *rules* ([fullFolders],
 * the heavier `ChatFolder` with included/excluded chat ids) are published as
 * [StateFlow]s so the top-bar tabs can reflect changes without a manual refresh AND
 * the UI can pre-filter folders that would land on an empty tab (no subscribed
 * channels match, or the rule is equivalent to the "All" scope) without paying a
 * per-tap RPC.
 *
 * Eager resolution of full rules is keyed on [TdApi.UpdateChatFolders]: that update
 * is rare (only when the user creates / renames / reorders folders in any client),
 * so doing a parallel `GetChatFolder × N` once per emission is well within the
 * FLOOD_WAIT budget — TDLib serves from local state when it can.
 *
 * Per-folder *membership* (which concrete chat ids match the folder rule right now)
 * is delegated to TDLib via `LoadChats(ChatListFolder)` + `GetChats(ChatListFolder)`:
 * TDLib documents these as offline-when-not-a-bot and already applies every
 * include/exclude/pinned/excludeArchived/excludeMuted/excludeRead rule itself.
 * Reimplementing the rule evaluator in-process would silently drift if Telegram
 * ever adds a new exclude_* flag (it has shipped several in TDLib history) — by
 * round-tripping the resolved id list we always agree with the official client.
 *
 * The id-set cache is maintained by:
 *   • [TdApi.UpdateChatFolders] — folder structure or rule changed; every cached
 *     set is now potentially stale.
 *   • [TdApi.UpdateChatAddedToList] / [TdApi.UpdateChatRemovedFromList] targeting
 *     a [TdApi.ChatListFolder] — a single membership flipped; the chat id is
 *     added to / removed from the cached set INCREMENTALLY via [MutableStateFlow.update].
 *     Eviction here used to race with the eager warm-up: TDLib fires a burst of
 *     `UpdateChatAddedToList` while `LoadChats(ChatListFolder)` drains, and an
 *     eviction landing *after* the warm-up wrote `(id → set)` left the entry
 *     `null`. The tab-visibility predicate in [TimelineScreen] treats `null` as
 *     "not yet resolved → keep the chip", so empty / out-of-scope folders stayed
 *     visible until the user tapped them — the tap path called [folderChatIds]
 *     under the mutex and finally let the chip drop. Incremental updates kill
 *     the race: the cache is monotonically maintained from the warm-up snapshot
 *     onwards. Updates that arrive before the entry exists are ignored (warm-up
 *     is the source of truth for initial population).
 */
class ChatFoldersRepository(
    private val td: TdSender,
    private val scope: CoroutineScope,
) {
    private val _folders = MutableStateFlow<List<TdApi.ChatFolderInfo>>(emptyList())
    val folders: StateFlow<List<TdApi.ChatFolderInfo>> = _folders.asStateFlow()

    private val _fullFolders = MutableStateFlow<Map<Int, TdApi.ChatFolder>>(emptyMap())
    val fullFolders: StateFlow<Map<Int, TdApi.ChatFolder>> = _fullFolders.asStateFlow()

    private val fullFoldersCache = ConcurrentHashMap<Int, TdApi.ChatFolder>()

    private val _folderChatIds = MutableStateFlow<Map<Int, Set<Long>>>(emptyMap())
    val folderChatIds: StateFlow<Map<Int, Set<Long>>> = _folderChatIds.asStateFlow()

    // Serialises the drain+get pair so two concurrent callers don't both pay the
    // LoadChats round-trip when the answer is already in flight. ONE mutex for the
    // repository's lifetime: [clear] used to swap out a per-folder mutex map, but a
    // [folderChatIds] call already holding the old mutex kept running and wrote the
    // previous account's membership into the freshly-cleared cache. The mutex can't
    // fence that on its own — [generation] does.
    private val folderChatIdsMutex = Mutex()

    // Bumped by [clear] (logout) and [onChatFolders] (rules changed) BEFORE the membership
    // cache is reset. [folderChatIds] captures it before its RPCs and drops its result if
    // it moved meanwhile, so a resolve that straddles a logout or a folder-rule change can
    // never re-populate the cache with stale membership.
    // The rule-definition writes ([fullFoldersCache], [_fullFolders]) are fenced the same way,
    // under [definitionsLock] so a check-then-write can't straddle the bump: an older
    // [resolveAll] or [fullFolder] finishing after a folder edit or a logout used to overwrite
    // the newer definitions (or bring the previous account's back).
    private val generation = AtomicLong(0L)
    private val definitionsLock = Any()

    /** The running [resolveAll]; a newer folder list or [clear] cancels it. */
    @Volatile private var resolveJob: kotlinx.coroutines.Job? = null

    init {
        // TDLib emits an UpdateChatFolders shortly after auth, then again whenever the user
        // creates / renames / reorders folders in any client. Keep our state mirror in sync;
        // evict the per-folder cache (ids may have moved) and re-resolve every folder so the
        // [fullFolders] map matches the new [folders] list. One collector for the three
        // update types, so a folder reset and the membership flips after it stay in
        // TDLib's order.
        td.updates
            .onEach { update ->
                when (update) {
                    is TdApi.UpdateChatFolders -> onChatFolders(update)
                    is TdApi.UpdateChatAddedToList -> onFolderMembership(update.chatList, update.chatId, added = true)
                    is TdApi.UpdateChatRemovedFromList -> onFolderMembership(update.chatList, update.chatId, added = false)
                    else -> Unit
                }
            }
            .launchIn(scope)
    }

    private fun onChatFolders(update: TdApi.UpdateChatFolders) {
        val list = update.chatFolders.orEmpty().toList()
        _folders.value = list
        val gen = synchronized(definitionsLock) {
            val next = generation.incrementAndGet()
            fullFoldersCache.clear()
            _fullFolders.value = emptyMap()
            next
        }
        _folderChatIds.value = emptyMap()
        resolveJob?.cancel()
        resolveJob = scope.launch { resolveAll(list, gen) }
    }

    /**
     * Live membership flips: TDLib fires Update{Added,Removed}ToList both as part
     * of the LoadChats drain that the warm-up triggers AND for runtime changes
     * (user pins/excludes a chat in any client). Update incrementally rather than
     * evicting the whole entry — an eviction landing after the warm-up wrote
     * `(id → set)` would silently re-null the cache and keep an empty folder
     * chip visible until the user tapped it. CAS via [MutableStateFlow.update]
     * serialises concurrent writes from this collector and the warm-up. Updates
     * for folders that haven't been warmed up yet are ignored — the warm-up's
     * `GetChats` snapshot is the source of truth for initial population.
     */
    private fun onFolderMembership(chatList: TdApi.ChatList, chatId: Long, added: Boolean) {
        val folderId = (chatList as? TdApi.ChatListFolder)?.chatFolderId ?: return
        _folderChatIds.update { current ->
            val existing = current[folderId] ?: return@update current
            when {
                added && chatId !in existing -> current + (folderId to (existing + chatId))
                !added && chatId in existing -> current + (folderId to (existing - chatId))
                else -> current
            }
        }
    }

    private suspend fun resolveAll(list: List<TdApi.ChatFolderInfo>, gen: Long) {
        if (list.isEmpty()) return
        val resolved = coroutineScope {
            list.map { info ->
                async {
                    val full = runCatching { td.send(TdApi.GetChatFolder(info.id)) }
                        .warnUnlessCancelled(TAG, "resolveAll(${info.id})")
                        .getOrNull()
                    info.id to full
                }
            }.awaitAll()
        }
        val current = synchronized(definitionsLock) {
            if (generation.get() != gen) return
            val map = resolved.mapNotNull { (id, full) -> full?.let { id to it } }.toMap()
            fullFoldersCache.putAll(map)
            _fullFolders.value = map
            true
        }
        if (!current) return
        // Warm the membership cache so the tab bar can hide empty folders on the
        // first composition that sees [fullFolders] populated — without this the
        // visibility check has nothing to test against and falls back to "keep".
        list.forEach { info ->
            scope.launch {
                if (generation.get() == gen) runCatching { folderChatIds(info.id) }
            }
        }
    }

    /**
     * Resolve the full per-folder rules. Cached after the first hit; cleared whenever
     * [TdApi.UpdateChatFolders] arrives. Returns null when TDLib rejects (e.g. the folder
     * was deleted between the list emit and the user selecting it). Prefer [fullFolders]
     * for reactive use — this remains for one-shot suspending callers.
     */
    suspend fun fullFolder(folderId: Int): TdApi.ChatFolder? {
        fullFoldersCache[folderId]?.let { return it }
        val gen = generation.get()
        val full = runCatching { td.send(TdApi.GetChatFolder(folderId)) }
            .warnUnlessCancelled(TAG, "fullFolder($folderId)")
            .getOrNull() ?: return null
        synchronized(definitionsLock) {
            // A folder edit or logout meanwhile: the answer may be stale; hand it to this
            // one caller but keep it out of the shared state.
            if (generation.get() != gen) return full
            fullFoldersCache[folderId] = full
            _fullFolders.update { it + (folderId to full) }
        }
        return full
    }

    /**
     * Resolve the chat-id set that belongs to [folderId] right now, delegating the rule
     * evaluation (include/exclude/pinned/excludeArchived/excludeMuted/excludeRead, plus
     * the include* category flags) to TDLib. Pattern mirrors `PostsRepository.refreshLocked`
     * for [TdApi.ChatListMain]: drain via [TdApi.LoadChats] until TDLib stops paging,
     * then snapshot via [TdApi.GetChats]. Cached and evicted as documented on the class.
     */
    suspend fun folderChatIds(folderId: Int): Set<Long> {
        _folderChatIds.value[folderId]?.let { return it }
        return folderChatIdsMutex.withLock {
            _folderChatIds.value[folderId]?.let { return@withLock it }
            val startGeneration = generation.get()
            val list = TdApi.ChatListFolder(folderId)
            // A failed drain or GetChats is NOT cached: an empty set would read as "this
            // folder has no channels" and hide its tab for the whole session, while an
            // absent entry keeps the chip ("not yet resolved") and the next tap retries.
            if (!drainChatList(list)) return@withLock emptySet()
            val ids: Set<Long> = runCatching { td.send(TdApi.GetChats(list, Int.MAX_VALUE)) }
                .warnUnlessCancelled(TAG, "folderChatIds($folderId)")
                .getOrNull()
                ?.chatIds
                ?.toHashSet()
                ?: return@withLock emptySet()
            // Generation re-checked INSIDE the CAS lambda: [clear] bumps it before resetting
            // the map, so a write that loses the race either sees the new generation and
            // skips, or lands first and is then wiped by the reset (a CAS retry re-reads).
            _folderChatIds.update { current ->
                if (generation.get() != startGeneration) current else current + (folderId to ids)
            }
            ids
        }
    }

    /**
     * Drain `LoadChats(ChatListFolder)` until TDLib runs out of pages (404). Returns
     * `true` when the drain is good enough to snapshot with `GetChats`: the 404 was
     * reached, OR [MAX_LOAD_CHATS_PAGES] pages all loaded without one. A page may load
     * fewer chats than the hint (see `PostsRepository.drainChatList`), so a large folder
     * can legitimately exhaust the cap — treating that as a failure resolved it to an
     * empty folder on every tap; GetChats snapshots whatever has loaded instead.
     *
     * [CancellationException] is rethrown; any other error — including
     * [TdClient.SEND_TIMEOUT_CODE] — stops the drain and returns `false`. The old shape
     * swallowed every non-404 error, cancellation included, and retried it ten times: a hung TDLib held [folderChatIdsMutex] for ten
     * send timeouts, and a cancelled caller kept issuing LoadChats.
     */
    private suspend fun drainChatList(list: TdApi.ChatList): Boolean {
        repeat(MAX_LOAD_CHATS_PAGES) {
            val err = runCatching { td.send(TdApi.LoadChats(list, CHAT_LIST_HINT)) }.exceptionOrNull()
            when {
                err == null -> Unit // a page loaded; more may remain
                err is kotlinx.coroutines.CancellationException -> throw err
                err is TdClient.TdException && err.code == 404 -> return true
                else -> {
                    android.util.Log.w(TAG, "drainChatList(${list.javaClass.simpleName}) failed", err)
                    return false
                }
            }
        }
        return true // page cap reached without an error: snapshot what loaded
    }

    /**
     * True when the folder's effective channel-membership is indistinguishable from the
     * "All" scope: it pulls in every channel by rule with nothing pinned, nothing excluded,
     * and no archive/mute/read filter that would narrow the set. Hortay only renders
     * channels, so other include* flags (groups/contacts/bots) don't change what the user
     * sees — a folder with `includeChannels=true` and no narrowing rules duplicates the
     * default tab and is hidden.
     *
     * Archive handling follows what "All" currently means. A Telegram folder includes
     * archived chats unless `excludeArchived` is set, while "All" includes them only
     * when [archiveInAllFeed] is on ([dev.lyo.hortay.data.SettingsStore.archiveInAllFeed]).
     * So with the setting off, a folder WITHOUT `excludeArchived` is a superset of "All"
     * and stays visible; with it on, the folder WITH `excludeArchived` is the narrower one.
     */
    fun isEquivalentToAll(folder: TdApi.ChatFolder, archiveInAllFeed: Boolean): Boolean {
        if (!folder.includeChannels) return false
        if ((folder.pinnedChatIds?.size ?: 0) > 0) return false
        if ((folder.includedChatIds?.size ?: 0) > 0) return false
        if ((folder.excludedChatIds?.size ?: 0) > 0) return false
        if (folder.excludeArchived == archiveInAllFeed) return false
        if (folder.excludeMuted) return false
        if (folder.excludeRead) return false
        return true
    }

    /**
     * Wipe the folder list + per-folder rule cache. Called from [AppGraph]
     * on logout — folder ids and chat-id membership are account-scoped, and
     * TDLib will fire fresh [TdApi.UpdateChatFolders] for the new account
     * after re-sign-in to repopulate.
     */
    fun clear() {
        synchronized(definitionsLock) {
            generation.incrementAndGet()
            _fullFolders.value = emptyMap()
            fullFoldersCache.clear()
        }
        resolveJob?.cancel()
        _folders.value = emptyList()
        _folderChatIds.value = emptyMap()
    }

    private companion object {
        const val TAG = "ChatFoldersRepository"
        const val CHAT_LIST_HINT = 200
        const val MAX_LOAD_CHATS_PAGES = 10
    }
}
