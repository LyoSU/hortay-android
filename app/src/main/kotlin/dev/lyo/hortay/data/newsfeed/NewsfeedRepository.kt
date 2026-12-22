package dev.lyo.hortay.data.newsfeed

import dev.lyo.hortay.data.ChatPresence
import dev.lyo.hortay.data.TdSender
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.suspendRunCatching
import dev.lyo.hortay.data.warnUnlessCancelled
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Telegram's server newsfeed for the signed-in account: the "For you" recommendations
 * (`getRecommendedNewsfeed`), their search (`searchRecommendedNewsfeed`), the reader's
 * interest topics, "not interesting" feedback, and joining a channel for the newsfeed only
 * (`toggleChatIsHiddenFromChatLists`).
 *
 * **Gate.** Every method is server-gated (td_api.tl: "Can be used only if
 * getOption("is_newsfeed_available")", Premium-only while `need_premium_for_newsfeed`).
 * [available] mirrors both options — the initial value from the offline `GetOption`, live
 * changes from `UpdateOption`, as [dev.lyo.hortay.data.ChatFoldersRepository] follows its
 * updates — combined with [me]'s Premium flag. Nothing is sent while it is false, and a
 * flip to false drops the list back to [ForYouState.Idle].
 *
 * **Requests are user-driven only.** [load] runs when the "For you" surface asks for it
 * (once; afterwards only pull-to-refresh or a topic change refresh it), single flight, in
 * the session scope; there is no background poll. Every request goes through [td], i.e.
 * `TdClient.send` and its FLOOD_WAIT gate.
 *
 * **Never sent, by policy:** `sendNewsfeedEvent` / any `newsfeedAction*` (behavioural
 * telemetry the server can't observe on its own — the app has no analytics, see
 * ARCHITECTURE.md hard rules) and any `*NewsfeedSponsoredMessage*` (no ads). The only
 * feedback that leaves the device is the explicit "not interesting" / "interesting" tap
 * ([setInterest]) and the plain view report of a recommended post the reader saw
 * ([markForYouViewed], the same `viewMessages` every Telegram client sends).
 *
 * **Recommended posts never enter the feed pool.** They are mapped by [mapMessages]
 * (`PostsRepository.mapForeignMessages`: offline chat + album lookups, no `_posts` write),
 * so a stranger channel's post never reaches the merged feed, the snapshot, read cursors
 * or the widget.
 *
 * **Newsfeed-only channels seed.** Once per session, when the gate is open and the
 * chat-list drain succeeded ([initialSyncDone]), [seedChannels] runs
 * (`PostsRepository.seedNewsfeedChannels`: ONE `getNewsfeed`) so channels joined only for
 * the newsfeed — in no chat list, so invisible to the cold-start drain — get their recent
 * posts. Triggered from here rather than `AppGraph`'s Ready edge because availability may
 * land after the drain (the options arrive as updates).
 *
 * Session-scoped: [clear] runs from `AppGraph.session.onEnd("newsfeed")`.
 */
class NewsfeedRepository(
    private val td: TdSender,
    me: StateFlow<TdApi.User?>,
    /** App-lifetime scope for the option / availability collectors. */
    private val scope: CoroutineScope,
    /** Current account session's scope; loads and fire-and-forget sends run here. */
    private val sessionScope: () -> CoroutineScope,
    /** Maps foreign messages to cards in input order, outside the pool. */
    private val mapMessages: suspend (List<TdApi.Message>) -> List<TimelinePost>,
    /** The signed-in chat-list drain succeeded this session. */
    initialSyncDone: StateFlow<Boolean>,
    /** One-shot per-session seed of newsfeed-only channels into the feed pool. */
    private val seedChannels: suspend () -> Unit,
) {
    private val optionAvailable = MutableStateFlow(false)
    /**
     * Null until read: unknown counts as "Premium needed". With both flags starting false, an
     * `is_newsfeed_available = true` read before `need_premium_for_newsfeed` opened the gate
     * for a non-Premium account until the second answer closed it again — long enough to
     * show the tab and fire the one-shot seed.
     */
    private val optionNeedPremium = MutableStateFlow<Boolean?>(null)

    /**
     * Whether the server newsfeed may be used by this account right now:
     * `is_newsfeed_available` and, when `need_premium_for_newsfeed`, a Premium [me].
     */
    val available: StateFlow<Boolean> =
        combine(optionAvailable, optionNeedPremium, me) { isAvailable, needPremium, user ->
            newsfeedAvailable(isAvailable, needPremium ?: true, user?.isPremium == true)
        }.stateIn(scope, SharingStarted.Eagerly, initialValue = false)

    private val _forYou = MutableStateFlow<ForYouState>(ForYouState.Idle)

    /** The "For you" list; [ForYouState.Idle] until the first [load]. */
    val forYou: StateFlow<ForYouState> = _forYou.asStateFlow()

    /** Bumped by [clear]: a load or rollback that started before a logout must not write after it. */
    private val generation = AtomicLong(0L)

    /** Bumped by [clear] only: an option read of the ending account must not apply after it. */
    private val optionGeneration = AtomicLong(0L)

    @Volatile private var loadJob: Job? = null

    /** `chatId/messageId` of recommended posts already reported as viewed this session. */
    private val viewed: MutableSet<String> = ConcurrentHashMap.newKeySet()

    init {
        scope.launch {
            td.updates.collect { update ->
                when (update) {
                    is TdApi.UpdateOption -> onOption(update.name, update.value)
                    // A new sign-in (the next account after a logout included): its instance
                    // announces the options as updates, the offline read covers any that
                    // landed before this point. Never re-read from [clear] — the old instance,
                    // still logging out, could answer and carry its gate to the next account.
                    is TdApi.UpdateAuthorizationState ->
                        if (update.authorizationState is TdApi.AuthorizationStateReady) {
                            scope.launch { readOptions() }
                        }
                    else -> Unit
                }
            }
        }
        // Process start: the instance may already be Ready before the collector above runs.
        scope.launch { readOptions() }
        scope.launch {
            available.collect { if (!it) dropList() }
        }
        scope.launch {
            combine(available, initialSyncDone) { ok, synced -> ok && synced }
                .distinctUntilChanged()
                .filter { it }
                .collect { sessionScope().launch { seedChannels() } }
        }
    }

    /**
     * Loads "For you". The first call asks for [FIRST_PAGE_LIMIT] recommendations with
     * `refresh = false`; while a list is [ForYouState.Ready], further `refresh = false` calls
     * are no-ops (re-entering the tab must not spend a request). [refresh] = `true` — only
     * pull-to-refresh or a topic change — asks the server for a fresh ranking (td_api.tl:
     * "Pass true if the user explicitly requested to refresh"). Single flight; no-op while
     * [available] is false.
     */
    fun load(refresh: Boolean) {
        if (!available.value) return
        if (loadJob?.isActive == true) return
        if (!refresh && _forYou.value is ForYouState.Ready) return
        val gen = generation.get()
        val previous = _forYou.value.items()
        _forYou.value = if (previous.isEmpty()) ForYouState.Loading else ForYouState.Ready(previous, refreshing = true)
        loadJob = sessionScope().launch {
            val result = suspendRunCatching {
                val recommendations = td.send(TdApi.GetRecommendedNewsfeed(FIRST_PAGE_LIMIT, refresh))
                val posts = mapMessages(newsfeedMessages(recommendations.items))
                buildForYouItems(recommendations.items, posts)
            }.warnUnlessCancelled(TAG, "getRecommendedNewsfeed(refresh=$refresh)")
            if (generation.get() != gen || !available.value) return@launch
            _forYou.value = result.fold(
                onSuccess = { ForYouState.Ready(it) },
                onFailure = { ForYouState.Error(it.message, previous) },
            )
        }
    }

    /**
     * Tells the server whether [post] is interesting (`setNewsfeedMessageInterest`, the
     * reader's explicit choice). "Not interesting" removes the row at once and puts it back
     * at its index if the server refuses — the reader shouldn't keep looking at a post they
     * just dismissed while the request is in flight.
     */
    fun setInterest(post: TimelinePost, interesting: Boolean) {
        if (!available.value) return
        val gen = generation.get()
        val key = ForYouItem.Post(post, 0).key
        var removed: ForYouItem? = null
        var removedAt = -1
        if (!interesting) {
            _forYou.update { state ->
                val (items, index) = state.items().withoutKey(key)
                if (index < 0) return@update state
                removed = state.items()[index]
                removedAt = index
                state.withItems(items)
            }
        }
        sessionScope().launch {
            val ok = suspendRunCatching {
                td.send(TdApi.SetNewsfeedMessageInterest(post.chatId, post.id, interesting))
            }.warnUnlessCancelled(TAG, "setNewsfeedMessageInterest").isSuccess
            val row = removed ?: return@launch
            if (ok || generation.get() != gen) return@launch
            _forYou.update { state ->
                val items = state.items()
                if (items.any { it.key == key } || state is ForYouState.Idle || state is ForYouState.Loading) {
                    return@update state
                }
                state.withItems(items.addingAt(removedAt.coerceAtMost(items.size), row))
            }
        }
    }

    /** The interest topics on offer and the reader's picks; null when unavailable or on failure. */
    suspend fun interestCategories(): NewsfeedInterests? {
        if (!available.value) return null
        val result = suspendRunCatching { td.send(TdApi.GetNewsfeedInterestCategories()) }
            .warnUnlessCancelled(TAG, "getNewsfeedInterestCategories")
            .getOrNull() ?: return null
        return NewsfeedInterests(
            categories = result.categories.orEmpty().mapNotNull { c ->
                c?.let { NewsfeedInterest(it.id, it.title.orEmpty(), it.emoji.orEmpty(), it.customEmojiId) }
            }.toPersistentList(),
            selected = (result.selectedCategoryIds ?: IntArray(0)).toSet().toPersistentSet(),
        )
    }

    /**
     * Replaces the reader's interest topics, then reloads "For you" with a fresh ranking —
     * cancelling a load still running on the old topics. Returns whether the server took it.
     */
    suspend fun setInterestCategories(ids: Set<Int>): Boolean {
        if (!available.value) return false
        val ok = suspendRunCatching { td.send(TdApi.SetNewsfeedInterestCategories(ids.toIntArray())) }
            .warnUnlessCancelled(TAG, "setNewsfeedInterestCategories")
            .isSuccess
        if (ok) {
            loadJob?.cancel()
            loadJob = null
            load(refresh = true)
        }
        return ok
    }

    /**
     * Recommended posts relevant to [query] (`searchRecommendedNewsfeed`, up to
     * [SEARCH_LIMIT]), in the server's order. Empty when unavailable, for a blank query or
     * on failure. Mapped outside the feed pool like [forYou].
     */
    suspend fun searchRecommended(query: String): PersistentList<TimelinePost> {
        val trimmed = query.trim()
        if (!available.value || trimmed.isEmpty()) return persistentListOf()
        val result = suspendRunCatching { td.send(TdApi.SearchRecommendedNewsfeed(trimmed, SEARCH_LIMIT)) }
            .warnUnlessCancelled(TAG, "searchRecommendedNewsfeed")
            .getOrNull() ?: return persistentListOf()
        return mapMessages(newsfeedMessages(result.items)).toPersistentList()
    }

    /**
     * Joins [chatId] for the newsfeed only ([hidden] = true: the channel stays out of every
     * chat list, its posts reach the newsfeed) or moves it back into the chat lists
     * (`toggleChatIsHiddenFromChatLists`). Returns whether TDLib answered
     * `chatJoinResultSuccess`; a join request awaiting approval or any failure is `false`.
     */
    suspend fun setHiddenFromChatLists(chatId: Long, hidden: Boolean): Boolean {
        if (!available.value) return false
        return suspendRunCatching { td.send(TdApi.ToggleChatIsHiddenFromChatLists(chatId, hidden)) }
            .warnUnlessCancelled(TAG, "toggleChatIsHiddenFromChatLists($chatId, $hidden)")
            .getOrNull() is TdApi.ChatJoinResultSuccess
    }

    /**
     * Reports that the reader saw recommended [post] (all its album members), with
     * `messageSourceNewsfeed` and no `OpenChat` — see [ChatPresence.viewNewsfeedMessages].
     * Fire-and-forget in the session scope, once per post per session: the UI may call it on
     * every dwell without repeating the request.
     */
    fun markForYouViewed(post: TimelinePost) {
        if (!viewed.add("${post.chatId}/${post.id}")) return
        val ids = post.albumMessageIds.takeIf { it.isNotEmpty() }?.toLongArray() ?: longArrayOf(post.id)
        sessionScope().launch { ChatPresence.viewNewsfeedMessages(td, post.chatId, ids) }
    }

    /** Logout: stop in-flight work, forget the list, the view dedup and the options. */
    fun clear() {
        generation.incrementAndGet()
        loadJob?.cancel()
        loadJob = null
        _forYou.value = ForYouState.Idle
        viewed.clear()
        // Options read for the ending account and still in flight must not land after this.
        optionGeneration.incrementAndGet()
        optionAvailable.value = false
        optionNeedPremium.value = null
        // No re-read here: the next account's options come with its Ready edge (see init).
    }

    private fun dropList() {
        generation.incrementAndGet()
        loadJob?.cancel()
        loadJob = null
        _forYou.value = ForYouState.Idle
    }

    private suspend fun readOptions() {
        val gen = optionGeneration.get()
        for (name in listOf(OPTION_AVAILABLE, OPTION_NEED_PREMIUM)) {
            val value = suspendRunCatching { td.send(TdApi.GetOption(name)) }
                .warnUnlessCancelled(TAG, "getOption($name)")
                .getOrNull()
                ?: continue
            if (gen != optionGeneration.get()) return
            onOption(name, value)
        }
    }

    internal fun onOption(name: String?, value: TdApi.OptionValue?) {
        val flag = (value as? TdApi.OptionValueBoolean)?.value ?: false
        when (name) {
            OPTION_AVAILABLE -> optionAvailable.value = flag
            OPTION_NEED_PREMIUM -> optionNeedPremium.value = flag
        }
    }

    private fun ForYouState.items(): PersistentList<ForYouItem> = when (this) {
        is ForYouState.Ready -> items
        is ForYouState.Error -> items
        ForYouState.Idle, ForYouState.Loading -> persistentListOf()
    }

    private fun ForYouState.withItems(items: PersistentList<ForYouItem>): ForYouState = when (this) {
        is ForYouState.Ready -> copy(items = items)
        is ForYouState.Error -> copy(items = items)
        ForYouState.Idle, ForYouState.Loading -> this
    }

    internal companion object {
        private const val TAG = "NewsfeedRepository"
        const val OPTION_AVAILABLE = "is_newsfeed_available"
        const val OPTION_NEED_PREMIUM = "need_premium_for_newsfeed"

        /** Recommendations asked for per load (td_api.tl allows 1–200). */
        const val FIRST_PAGE_LIMIT = 50

        /** Results of one recommended search. */
        const val SEARCH_LIMIT = 20
    }
}
