package dev.lyo.hortay.ui.timeline

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.lyo.hortay.data.BookmarkStore
import dev.lyo.hortay.data.FeedSource
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.bookmarkKey
import dev.lyo.hortay.data.posts.PostsRepository
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Twitter-style "новi пости" semantics, anchored on a per-channel **date** high-water mark
 * rather than a set of message ids. A post is "pending new" iff `post.date > seenHighWater[chatId]`.
 *
 * Why date and not ids:
 * The repository writes `_posts` from many sources, only one of which is "actually new":
 *   • [FeedSource.refresh] — top-N per channel; on cold start everything here is the bootstrap
 *     baseline (and on PTR everything is acked immediately by [acceptPending]).
 *   • [PostsRepository.handleNewMessage] via [TdApi.UpdateNewMessage] — *real* new posts; their
 *     date is strictly greater than what the user has already seen.
 *   • [PostsRepository.loadOlder] — pagination scroll-down; intentionally *older* posts.
 *   • [PostsRepository.loadChannelHistory] — channel-filter open or fresh-join deep load;
 *     *older* posts back-filled into the per-channel slice.
 *   • [FeedSource.restoreFromSnapshot] — cold-start cache rehydration.
 *
 * The previous id-set model classified anything not in [seenPostIds] as pending, so paths
 * 3 / 4 / 5 (older posts, never-seen-before older posts) all surfaced under the "новi пости"
 * pill the moment they landed — the user-reported "якось дивно, рандомно" symptom: scroll
 * down, suddenly the pill claims "12 нових постів" pointing at posts weeks old.
 *
 * Date-based high-water makes pagination semantically invisible to the pill (older arrivals
 * never satisfy `date > hw`) while preserving correct behaviour for `UpdateNewMessage`
 * (newer date → pending). Telegram-Android, X, Mastodon all use the same per-channel
 * date / id high-water pattern.
 *
 * Bootstrap: on the first stable [livePosts] emission (`!refreshing && livePosts.isNotEmpty()`),
 * every channel is seeded with its current max-date. After bootstrap, brand-new chatIds
 * appearing in [livePosts] (e.g. user opens a channel filter that triggers
 * [PostsRepository.loadChannelHistory] for a channel never previously in the merged feed)
 * are auto-seeded with their initial max-date — so those 80 back-filled posts don't all
 * flash as pending, while a *subsequent* [UpdateNewMessage] for that same channel still
 * lands above the seeded mark and registers as pending.
 *
 * Bootstrap is gated on `!isRefreshing` because [PostsRepository.refreshLocked] streams
 * per-channel results (UX win: posts visible within ~100ms of cold start instead of after
 * the full ~5s drain). Seeding on the first non-empty emission would mark only one
 * channel's content as "seen" and tag every subsequent channel's streamed posts as pending.
 */
class TimelineViewModel(
    private val repo: FeedSource,
    private val bookmarks: BookmarkStore,
    /** Smart grouping's on-device embedder, or null when no model is installed / loadable. */
    private val smartEmbedder: suspend () -> dev.lyo.hortay.data.embed.TextEmbedder? = { null },
    /**
     * The installed model without opening it ([dev.lyo.hortay.data.embed.EmbedderHolder.installedModel]):
     * the pass opens [smartEmbedder] only when the vector cache misses a post. Null: no such
     * lookup is wired, and the pass opens the embedder to learn its model.
     */
    private val smartModel: (suspend () -> dev.lyo.hortay.data.embed.EmbeddingModel?)? = null,
    /** Where smart grouping's passes report their progress (Settings → Feed). */
    private val smartWorkStatus: dev.lyo.hortay.data.embed.SmartWorkStatus? = null,
    /** Post vectors shared with the "Головне" digest ([dev.lyo.hortay.data.embed.EmbedderHolder.cache]). */
    smartCache: dev.lyo.hortay.data.embed.EmbeddingCache = dev.lyo.hortay.data.embed.EmbeddingCache(),
) : ViewModel() {

    // Merged feed reads `subscribedPosts` so transient rows fetched into
    // `repo.posts` by a single-channel drill (e.g. tapping a comment-link into
    // a channel the user is NOT subscribed to → `loadChannelHistory` writes
    // 80 rows into `_posts`) don't leak into TimelineScreen. ChannelScreen
    // keeps using `repo.posts` directly with its own per-chat filter.
    private val livePosts: StateFlow<PersistentList<TimelinePost>> = repo.subscribedPosts
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), persistentListOf())

    /**
     * Bookmark keys of the rows [livePosts] carries only for the Saved tab (signed-in mode:
     * saved posts with a muted word, of hidden or left channels, and old bookmarks read back
     * from TDLib's local store — `PostsRepository.mutedSavedKeys`). This ViewModel backs both
     * the Feed and the Saved tab, so those rows stay in [posts] (the Feed route drops them by
     * key), but they are not feed: they must not seed or move a channel's "new posts"
     * high-water mark (an old saved post of a hidden channel would otherwise hold a stale
     * mark, and un-hiding the channel would raise its recent posts in the pill) and must not
     * lend "also covered by" annotations to feed posts.
     */
    private val savedOnlyKeys: StateFlow<Set<String>> =
        (repo as? PostsRepository)?.mutedSavedKeys ?: MutableStateFlow(emptySet())

    private fun List<TimelinePost>.feedOnly(): List<TimelinePost> {
        val keys = savedOnlyKeys.value
        return if (keys.isEmpty()) this else filterNot { it.bookmarkKey() in keys }
    }

    // chatId → max post.date the user has acknowledged seeing in this channel. Pending =
    // posts in livePosts whose date strictly exceeds this mark for their chatId. Empty
    // map until bootstrap completes — see [bootstrapped] below.
    private val seenHighWater = MutableStateFlow<Map<Long, Long>>(emptyMap())
    // True once the first stable livePosts emission has seeded [seenHighWater]. Both
    // pendingNew and posts gate on this so a fast first-paint (snapshot restore) doesn't
    // briefly classify the whole feed as either "all pending" (empty hw + filter `>`) or
    // "all visible" (empty hw + filter passthrough) before bootstrap settles.
    private val bootstrapped = MutableStateFlow(false)

    // Visible feed: pre-bootstrap, show everything live (avoid blank-screen during cold
    // start); post-bootstrap, hide posts that exceed the per-channel mark — those are the
    // user's pending. New chatIds (`mark == null`) are visible by default; they're auto-
    // seeded immediately after first sighting (see init block) so subsequent UpdateNewMessage
    // events on that channel are correctly pending.
    //
    // Null until this pipeline has produced its first result from LOADED source posts
    // ([FeedSource.loadedSubscribedPosts]): the source's placeholder and the `stateIn`
    // hand-off from [Dispatchers.Default] both used to read as an empty list, which the
    // screen painted as an empty state — a guest cold start showed "Your channels are
    // archived" for a second before its stored posts arrived. The initial value is the
    // source's posts when they are already in memory (pre-bootstrap the feed is exactly
    // `live`), so a feed built over loaded data paints on its first frame.
    val posts: StateFlow<PersistentList<TimelinePost>?> =
        combine(repo.loadedSubscribedPosts, seenHighWater, bootstrapped) { live, hw, ready ->
            if (live == null) null
            else if (!ready) live
            else {
                // Stale arrivals (post.date > hw but older than the recency
                // window) skip pendingNew and land directly in `posts` — see
                // [pendingNew] doc for why. They're slotted into the feed
                // in their natural date position (the consumer sorts by date)
                // rather than buffered under a "X новi постiв" pill that
                // would mislead the user about freshness.
                val cutoff = System.currentTimeMillis() - PENDING_NEW_RECENCY_WINDOW_MS
                live.filter { p ->
                    val mark = hw[p.chatId] ?: return@filter true
                    p.date <= mark || p.date < cutoff
                }.toPersistentList()
            }
        }
            .distinctUntilChanged()
            // The O(n) filter and the list comparison run off the main thread: the live
            // feed re-emits several times a second during a burst. Both are pure functions
            // of their inputs; only the `stateIn` hand-off lands on the VM scope.
            .flowOn(Dispatchers.Default)
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                repo.currentLoadedSubscribedPosts(),
            )

    val pendingNew: StateFlow<PersistentList<TimelinePost>> =
        combine(livePosts, seenHighWater, bootstrapped) { live, hw, ready ->
            if (!ready) persistentListOf()
            else {
                // Recency window: a post is "new" only when its server-side
                // timestamp is within [PENDING_NEW_RECENCY_WINDOW_MS] of now.
                // TDLib re-broadcasts UpdateNewMessage for messages it has had
                // in local cache but hadn't surfaced yet — typical triggers:
                // user opening a channel they hadn't visited in a while, TDLib
                // post-reconnect resync, or fetching linked-discussion-group
                // parents. Without the window, days-old posts would inflate
                // the "X нових" pill counter and surface as freshness when
                // they're really just sync catch-up. Both timestamps are in
                // milliseconds — [MessageMapper.toChannelPost] does the
                // `* 1000L` conversion on `TdApi.Message.date` (Unix seconds)
                // so `TimelinePost.date` is consistently ms.
                val cutoff = System.currentTimeMillis() - PENDING_NEW_RECENCY_WINDOW_MS
                live.filter { p ->
                    val mark = hw[p.chatId] ?: return@filter false
                    p.date > mark && p.date >= cutoff
                }.toPersistentList()
            }
        }
            .distinctUntilChanged()
            // Off the main thread for the same reason as [posts].
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), persistentListOf())

    val bookmarkedKeys: StateFlow<Set<String>> = bookmarks.bookmarks
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptySet())

    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    /**
     * Latched cold-start cursors-settled flag. Flips `false → true` exactly once
     * per ViewModel lifetime, when [TimelineScreen]'s grace timer fires for the
     * first time (TDLib's `UpdateChatReadInbox` burst has landed and the
     * boundary picker can run against a stable map). Stays true for the rest of
     * the session — including across [dev.lyo.hortay.ui.main.TabContentSwitcher]
     * AnimatedContent unmount / remount.
     *
     * Why VM-resident, not screen-local `remember`: the previous
     * `remember(feed, feedOrder) { mutableStateOf(false) }` reset on every
     * Feed-tab remount, so a Feed → Channels → Feed swap re-armed the
     * `COLD_START_CURSOR_GRACE_MS` grace and the candidate [TimelineUiState]
     * fell back to [TimelineUiState.Loading] for the duration — a visible
     * `SkeletonFeed` flash on every tab return. The flag is actually a
     * **session-scoped** property of "has TDLib delivered the cursor map
     * yet" — once observed true, it can never legitimately go back to false
     * within a session.
     *
     * ViewModel lifetime is the correct scope: Activity-scoped (survives tab
     * swaps, config changes, overlay re-mounts) and discarded on process
     * death (correct — a stale flag from the previous process is meaningless
     * before refresh + cursor map land in the new one). Same rationale as
     * [pinnedScrollSeedKeys] below.
     */
    /** Session-start sync completion from the feed source — see [FeedSource.initialSyncDone]. */
    val initialSyncDone: StateFlow<Boolean> = repo.initialSyncDone

    /**
     * True once the cold-start snapshot restore has put the previous session's posts in the
     * feed. Each restored post went through TDLib's `UpdateNewChat` for its chat first (a
     * chat object always precedes a message that references it), and [PostsRepository]
     * seeds that chat's read cursor in the same handler, so the cursors the restored posts
     * need are already in the map: [TimelineScreen] may settle the cold-start landing on
     * the snapshot instead of waiting for the whole chat-list sync. Session-scoped like
     * [coldStartCursorsSettled].
     */
    private val _snapshotPainted = MutableStateFlow(false)
    val snapshotPainted: StateFlow<Boolean> = _snapshotPainted.asStateFlow()

    private val _coldStartCursorsSettled = MutableStateFlow(false)
    val coldStartCursorsSettled: StateFlow<Boolean> = _coldStartCursorsSettled.asStateFlow()

    fun markColdStartCursorsSettled() {
        if (!_coldStartCursorsSettled.value) _coldStartCursorsSettled.value = true
    }

    /**
     * Per-route cold-start scroll anchor for [TimelineScreen]'s LazyColumn.
     * Captured the first time the screen renders a [TimelineUiState.Ready] for
     * the route, then held constant. Serves as the SEED fallback when a
     * remount has no live [feedScrollAnchor] yet (first visit of a scope) or
     * the anchored row vanished from the feed while the screen was away.
     *
     * Stored as a [dev.lyo.hortay.ui.timeline.FeedItem] key, NOT a row index.
     * Indices are positional and silently rot under any ingest: a channel
     * drill calling [dev.lyo.hortay.data.posts.PostsRepository.loadChannelHistory]
     * injects ~80 historical posts into `_posts` while the overlay is up; on
     * pop they merge above the previous anchor in asc-by-date sort and
     * "index N" now names a completely different row. Keys survive that —
     * `FeedItem.key` is `(chatId, mediaAlbumId)` for albums and
     * `(chatId, post.id)` for solos, both stable across the whole session.
     *
     * Why VM-resident, not `rememberSaveable`: the anchor must survive tab
     * swaps within a process AND deep nav re-mounts (TimelineScreen disposes
     * when the stack goes past 2) but MUST NOT survive process death — a
     * stale cold-start anchor from the previous process is almost always
     * wrong by the time refresh + cursor map land in the new one. ViewModel
     * lifetime matches that exactly: scoped to the Activity ViewModelStore
     * (alive through config changes, tab swaps, and overlay re-mounts),
     * discarded when the process ends.
     *
     * `mutableStateMapOf` so Composable reads subscribe to per-key changes —
     * setting an entry triggers exactly the recomposition that wants it.
     */
    private val pinnedScrollSeedKeys: SnapshotStateMap<Any, String> = mutableStateMapOf()

    fun pinnedScrollSeedKey(routeKey: Any): String? = pinnedScrollSeedKeys[routeKey]

    /** One-shot capture — subsequent boundary movements never override the anchor. */
    fun capturePinnedScrollSeedKey(routeKey: Any, key: String) {
        if (routeKey !in pinnedScrollSeedKeys) pinnedScrollSeedKeys[routeKey] = key
    }

    /**
     * Live leave-position anchor for [TimelineScreen]'s LazyColumn, captured
     * on every unmount (detail push, tab swap, scope swap) and resolved back
     * to a row index by the next mount of the same route.
     *
     * Exists because `LazyListState.Saver` restores a raw `(index, offset)`
     * pair, and row indices silently rot while the screen is unmounted (see
     * the ingest examples on [pinnedScrollSeedKeys] — same failure mode).
     * Restoring by [FeedItem.key] survives any background ingest; if the
     * anchored row was deleted while the user was away, the screen falls
     * back to its cold-start seed.
     *
     * Unlike [pinnedScrollSeedKeys] (one-shot, boundary-of-unread at first
     * Ready), this anchor is last-write-wins: it tracks where the user
     * ACTUALLY was, not where the session started. Same VM-residency
     * rationale as above — survives tab swaps and detail round-trips, dies
     * with the process so a cold launch lands at the top by design.
     *
     * Plain [HashMap], not `mutableStateMapOf`: reads happen only inside a
     * `remember` init on a fresh mount, writes only in `onDispose` — there is
     * never a composition subscribed to an entry when it changes.
     */
    private val feedScrollAnchors: MutableMap<Any, FeedScrollAnchor> = HashMap()

    fun feedScrollAnchor(routeKey: Any): FeedScrollAnchor? = feedScrollAnchors[routeKey]

    /** Last-write-wins — every unmount overwrites the route's anchor with the freshest position. */
    fun captureFeedScrollAnchor(routeKey: Any, anchor: FeedScrollAnchor) {
        feedScrollAnchors[routeKey] = anchor
    }

    /**
     * Post keys of the bursts the user opened with "N more posts in this series"
     * ([clusterFeed] keeps a run visible while ANY of its member keys is in here).
     *
     * VM-resident, not a screen `remember`: [TimelineScreen] leaves composition on every
     * tab switch and Nav3 detail push. A screen-local set re-folded an opened series on
     * return, and the leave anchor — often one of the series' now-hidden posts — no
     * longer resolved, so the feed re-seeded at the unread boundary. Session-scoped like
     * the scroll anchors: grows for the session, cleared by [resetSessionState] on logout.
     */
    private val _expandedSeries = MutableStateFlow<PersistentSet<String>>(persistentSetOf())
    val expandedSeries: StateFlow<PersistentSet<String>> = _expandedSeries.asStateFlow()

    /** Open a folded series for the rest of the session; pass every member key of the run. */
    fun expandSeries(memberKeys: Collection<String>) {
        if (memberKeys.isEmpty()) return
        _expandedSeries.update { it.addAll(memberKeys) }
    }

    /**
     * Whether [storyPeers] runs. Only the merged home feed with feed grouping on turns it on
     * ([TimelineScreen]); the Saved view never writes it, so sharing this VM with it is safe.
     */
    private val storyCoverageEnabled = MutableStateFlow(false)

    fun setStoryCoverageEnabled(enabled: Boolean) {
        storyCoverageEnabled.value = enabled
    }

    /**
     * Holds the per-post token cache, single-threaded behind its own monitor, which only
     * [Dispatchers.Default] passes take. A session reset bumps its generation instead.
     */
    private val storyClusterer = SessionStoryClusterer()

    /** Embedding-based "same story" pass, used instead of [storyClusterer] when a model is installed. */
    private val smartStoryClusterer = dev.lyo.hortay.data.embed.SmartStoryClusterer(smartCache)

    /** Mirror of [storyClusterer]'s generation, so a reset re-emits [storyPeers] at once. */
    private val storyGeneration = MutableStateFlow(storyClusterer.currentGeneration)

    /** A pass's result and the session generation its feed was read under. */
    private class StoryResult(val generation: Long, val peers: ImmutableMap<String, ImmutableList<StoryPeer>>)

    /**
     * "Also covered by": feed row key → other channels' posts about the same story
     * ([StoryClusterer]). Off the main thread and conflated: the feed is first projected to
     * the clustering input ([storyInputOf]) and repeats are dropped with
     * `distinctUntilChanged`, so a view / reaction / comment-count tick — which re-emits
     * [posts] without touching any input field — neither restarts the debounce nor re-runs a
     * pass. Only a real input change (new, edited or removed post, scope switch) gets
     * through; a burst of those is debounced by [STORY_DEBOUNCE_MS], and the pass runs on
     * [Dispatchers.Default] one at a time — `debounce` keeps only the newest input while a
     * pass is running, so passes never queue up. Each pass re-tokenises only new or edited
     * posts (the clusterer's cache).
     *
     * Session-safe: the generation joins AFTER the dedup, so a reset re-emits even when the
     * input is unchanged. Each pass carries the generation it was started under, and the
     * last `combine` shows a result only while that generation is current.
     * [resetSessionState] bumps the generation, so the exposed value drops to empty the
     * moment the session ends, and a pass still running for the previous account is
     * discarded, never published.
     *
     * Reads [posts], not the pending arrivals: a post behind the "new posts" pill is not on
     * screen, so it neither gets nor lends an annotation until it is accepted.
     */
    @OptIn(FlowPreview::class)
    val storyPeers: StateFlow<ImmutableMap<String, ImmutableList<StoryPeer>>> =
        combine(
            combine(posts, storyCoverageEnabled) { feed, enabled -> if (enabled && feed != null) storyInputOf(feed.feedOnly()) else null }
                .distinctUntilChanged()
                .combine(storyGeneration) { input, generation -> input to generation }
                .debounce(STORY_DEBOUNCE_MS)
                .map { (input, generation) ->
                    StoryResult(generation, if (input == null) persistentMapOf() else computeStoryPeers(input, generation))
                }
                .flowOn(Dispatchers.Default),
            storyGeneration,
        ) { result, generation -> if (result.generation == generation) result.peers else persistentMapOf() }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), persistentMapOf())

    private suspend fun computeStoryPeers(
        input: List<StoryPost>,
        generation: Long,
    ): ImmutableMap<String, ImmutableList<StoryPeer>> {
        // A cancelled pass (the flow restarting after WhileSubscribed) can still be running
        // when the next one starts; the clusterer's monitor keeps its cache single-threaded.
        // Null: the session ended during the pass, so its peers are dropped.
        // With a downloaded model the embedding pass decides; it falls back to the lexical
        // clusterer when the model can't be used (null).
        // The model reads only the last day ([SmartStoryClusterer.embedCutoff]); older posts
        // keep the word-matching annotation. The model is opened only when a post's vector
        // isn't cached yet, as for the digest: a restart or a scope with too few posts maps
        // nothing.
        val smart = smartStoryPeers(input)
        if (generation != storyClusterer.currentGeneration) return persistentMapOf()
        val peers = if (smart == null) {
            storyClusterer.cluster(input, generation) ?: return persistentMapOf()
        } else {
            val cutoff = smartStoryClusterer.embedCutoff()
            val older = if (input.any { it.date < cutoff }) {
                val olderKeys = input.filter { it.date < cutoff }.mapTo(HashSet()) { it.key }
                (storyClusterer.cluster(input, generation) ?: return persistentMapOf()).filterKeys { it in olderKeys }
            } else {
                emptyMap()
            }
            older + smart
        }
        return peers.mapValues { it.value.toImmutableList() }.toImmutableMap()
    }

    private suspend fun smartStoryPeers(input: List<StoryPost>): Map<String, List<StoryPeer>>? {
        val lookup = smartModel ?: return smartEmbedder()?.let { smartStoryClusterer.cluster(input, it, smartWorkStatus) }
        val model = lookup() ?: return null
        return smartStoryClusterer.cluster(input, model, smartEmbedder, smartWorkStatus)
    }

    init {
        // Bootstrap: first stable emission seeds [seenHighWater] for every chatId in
        // livePosts with that channel's max date, then flips [bootstrapped] true.
        // Gate is `livePosts.isNotEmpty() && !refreshing` — under the event-driven
        // ingest design `refreshing` only flips during a user-initiated PTR (the
        // session-start drain runs out of [AppGraph], not this ViewModel), so the
        // common cold path is "livePosts streams in, `refreshing` stays false,
        // bootstrap fires on the first non-empty emission". PTR keeps the
        // `refreshing=true` guard so the bootstrap doesn't run on a transient
        // mid-PTR snapshot.
        launchBootstrap()
        // Auto-seed brand-new channels: after bootstrap, any chatId entering livePosts
        // that's not yet in the high-water map gets its current max date stamped in.
        // Drives the "user opens a fresh channel filter → loadChannelHistory back-fills 80
        // older posts → none of those should be pending, but a later UpdateNewMessage on
        // that channel should be" path.
        //
        // The same pass PRUNES marks of channels that left the feed. A kept mark outlived
        // its posts: unfollowing a channel read without joining and undoing it re-seeds that
        // channel's history, and every seeded post newer than the stale mark raised the
        // "new posts" pill for history the user had already seen. Pruned, the returning
        // channel is "brand new" again and seeded at its max date like any other. Skipped
        // on an empty feed, which is a transient wipe rather than every channel leaving.
        // On [Dispatchers.Default]: [reconcileHighWater] walks the whole feed on every
        // emission. Every touch below is a thread-safe StateFlow read or CAS update, and a
        // CAS landing across a [resetSessionState] is overwritten by the re-armed bootstrap.
        viewModelScope.launch(Dispatchers.Default) {
            bootstrapped.first { it }
            livePosts.collect { live ->
                // Re-armed after a session end (see [resetSessionState]): the bootstrap
                // re-seeds the whole map, so seeding here first would be overwritten anyway.
                if (!bootstrapped.value) return@collect
                val feed = live.feedOnly()
                seenHighWater.update { current -> reconcileHighWater(current, feed) ?: current }
            }
        }
        // Snapshot restore is fired immediately. The session-start
        // [PostsRepository.triggerInitialSync] now runs out of [AppGraph]
        // against `auth.Ready` — this ViewModel does NOT kick another
        // refresh from `init`. The previous shape racing
        // `refreshIfStale() + first { !it }; restore` layered redundant
        // LoadChats on top of AppGraph's drain and put a `refreshing=true`
        // gate around the first-paint window, delaying the snapshot
        // fallback for offline / RPC-error cases.
        //
        // [restoreFromSnapshot] is order-independent against the ingest stream:
        // it folds the persisted history into `_posts` via foldRawIntoCurrent,
        // so the live cold-start stub (one post per channel) and the snapshot's
        // deeper history both survive regardless of which lands first. Offline
        // path: snapshot paints the empty feed within ~100 ms of construction.
        // Off the main thread: the restore reads DataStore, waits on a TDLib batch and maps
        // every restored message (reply previews, album coalescing). On viewModelScope's
        // Main dispatcher each resume queued behind the first-frame composition, and the
        // mapping itself ran on the UI thread — measured 2.9–3.9 s for a 59-post snapshot on
        // a 444-channel account, all of it under the skeleton. `_posts` is a CAS-updated
        // StateFlow, so the thread it is written from doesn't matter.
        val restoreGeneration = repo.sessionGeneration.value
        viewModelScope.launch(Dispatchers.Default) {
            // Only a restore that put posts in the feed counts: an empty snapshot (first
            // sign-in, cleared cache) leaves the cold-start landing to the sync gate. The
            // flag waits for the restored rows to reach the merged feed, so the landing
            // never settles on an empty list.
            //
            // Session-guarded: a logout while this waits for the feed must not let the next
            // account's first posts flip the flag — that account restored nothing, and its
            // landing belongs to the sync gate. The wait ends on either signal, and the
            // final check + write run on Main, the thread [resetSessionState] runs on, so a
            // reset can't land between them.
            if (!repo.restoreFromSnapshot()) return@launch
            val painted = merge(
                repo.subscribedPosts.filter { it.isNotEmpty() }.map { true },
                repo.sessionGeneration.filter { it != restoreGeneration }.map { false },
            ).first()
            if (!painted) return@launch
            withContext(Dispatchers.Main.immediate) {
                if (repo.sessionGeneration.value == restoreGeneration) _snapshotPainted.value = true
            }
        }
        // Session end: this ViewModel outlives the signed-in account, so every
        // session-derived field above would otherwise carry account A's high-water
        // marks, latched cursor flag and scroll anchors into account B's feed (B's posts
        // all classified against A's marks; B landing on A's anchor keys). Every change
        // of [FeedSource.sessionGeneration] is the reset signal — the source bumps it when
        // it wipes its session state on logout.
        //
        // Tried before: a true → false edge on [FeedSource.initialSyncDone]. It never
        // fired when the first sync had not completed (offline start, logout mid-sync),
        // so the next account inherited all of the above. A `session.onEnd` hook is not
        // an option either: a ViewModel can't unregister it, so it would outlive this VM.
        //
        // The baseline is read here, synchronously in `init`, so a logout racing the
        // collector's first subscription still counts as a change. Guest mode's source
        // exposes a constant — it has no account session to end.
        val startGeneration = repo.sessionGeneration.value
        viewModelScope.launch {
            var seen = startGeneration
            repo.sessionGeneration.collect { generation ->
                if (generation != seen) {
                    seen = generation
                    resetSessionState()
                }
            }
        }
    }

    private fun launchBootstrap() {
        viewModelScope.launch {
            combine(livePosts, refreshing) { posts, isRefreshing ->
                posts.takeIf { it.isNotEmpty() && !isRefreshing }
            }
                .filterNotNull()
                .first()
                .let { stable ->
                    if (!bootstrapped.value) {
                        seenHighWater.value = stable.feedOnly()
                            .groupBy { it.chatId }
                            .mapValues { (_, ps) -> ps.maxOf { it.date } }
                        bootstrapped.value = true
                    }
                }
        }
    }

    /**
     * Wipe every session-derived field and re-arm the bootstrap, as if the ViewModel
     * were freshly constructed for the next account. Runs on the main thread
     * ([viewModelScope]), the same thread that writes [pinnedScrollSeedKeys] and
     * [feedScrollAnchors] from composition.
     */
    private fun resetSessionState() {
        bootstrapped.value = false
        seenHighWater.value = emptyMap()
        _coldStartCursorsSettled.value = false
        _snapshotPainted.value = false
        pinnedScrollSeedKeys.clear()
        feedScrollAnchors.clear()
        _expandedSeries.value = persistentSetOf()
        // Never the clusterer's monitor here: a running pass may hold it for a long time.
        storyGeneration.value = storyClusterer.reset()
        smartStoryClusterer.clear()
        launchBootstrap()
    }

    /** Pull-to-refresh — always fires regardless of staleness. Reveals pending afterwards. */
    fun refresh() {
        if (_refreshing.value) return
        viewModelScope.launch {
            _refreshing.value = true
            try {
                repo.refresh()
                acceptPending()
            } finally {
                // Always clear the spinner — a cancelled scope (VM cleared mid-PTR)
                // or a throwing repo.refresh() must not strand `refreshing=true`,
                // which would wedge the pull-to-refresh indicator and block the
                // bootstrap gate (see [seenHighWater] init).
                _refreshing.value = false
            }
        }
    }

    /**
     * Reveal all pendingNew posts (used after PTR, where the whole list is fresh).
     * Bumps each channel's high-water to the live max-date — never lowers it, so a
     * concurrent [acceptIds] firing from auto-accept-at-top during the PTR window
     * (refresh takes seconds; UpdateNewMessage events can stream in and trigger
     * auto-accept while it runs) can't be clobbered by this full-rebuild.
     */
    fun acceptPending() {
        val live = livePosts.value.feedOnly()
        if (live.isEmpty()) return
        val maxByChat = HashMap<Long, Long>()
        for (p in live) {
            val prev = maxByChat[p.chatId]
            if (prev == null || p.date > prev) maxByChat[p.chatId] = p.date
        }
        if (maxByChat.isEmpty()) return
        seenHighWater.update { current ->
            val updated = HashMap(current)
            for ((chatId, date) in maxByChat) {
                val existing = updated[chatId]
                updated[chatId] = if (existing == null) date else maxOf(existing, date)
            }
            updated
        }
        if (!bootstrapped.value) bootstrapped.value = true
    }

    /**
     * Mark a specific subset of posts as seen — used by the pill / at-top auto-accept to
     * ack only the posts that are actually visible in the user's current scope (e.g.
     * tapping the pill in "All" must not silently clear pending counts that belong to the
     * Archive tab the user hasn't even opened yet). The call site passes (chatId, id)
     * pairs; we look up each pair's date in livePosts and bump that channel's high-water
     * to the max acked date — any older post the caller might have included is already
     * covered by the bump, no per-id state needed.
     */
    fun acceptIds(ids: Collection<Pair<Long, Long>>) {
        if (ids.isEmpty()) return
        val live = livePosts.value
        if (live.isEmpty()) return
        val targets = ids.toHashSet()
        val maxDateByChat = HashMap<Long, Long>()
        for (p in live) {
            if ((p.chatId to p.id) !in targets) continue
            val prev = maxDateByChat[p.chatId]
            if (prev == null || p.date > prev) maxDateByChat[p.chatId] = p.date
        }
        if (maxDateByChat.isEmpty()) return
        seenHighWater.update { current ->
            val updated = HashMap(current)
            for ((chatId, date) in maxDateByChat) {
                val existing = updated[chatId]
                updated[chatId] = if (existing == null) date else maxOf(existing, date)
            }
            updated
        }
    }

    fun toggleBookmark(post: TimelinePost) {
        viewModelScope.launch { bookmarks.toggle(post) }
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
        // Quiet period before an "also covered by" pass; a live burst lands as one pass.
        const val STORY_DEBOUNCE_MS = 500L
        // Pending-pill freshness gate, in milliseconds (matches
        // [TimelinePost.date]). Posts whose `date` is older than this
        // window are sync catch-up, not genuine new arrivals — they go
        // straight to [posts] without surfacing in the "X new posts" pill.
        // 6 h covers typical offline-and-back-in-the-evening cases while
        // catching deeper backfills (a user opening a channel they hadn't
        // looked at in days) as stale.
        const val PENDING_NEW_RECENCY_WINDOW_MS = 6L * 60L * 60L * 1000L
    }
}

/**
 * The post-bootstrap upkeep of [TimelineViewModel]'s per-channel high-water marks against the
 * live feed: channels new to the feed are seeded at their newest post's date (so back-filled
 * history never reads as pending), and channels no longer in the feed lose their mark (see
 * the init block for why a stale mark is harmful). An empty [live] prunes nothing — that is
 * a transient wipe, not every channel leaving. Returns null when nothing changes.
 */
internal fun reconcileHighWater(current: Map<Long, Long>, live: List<TimelinePost>): Map<Long, Long>? {
    val newestByChat = HashMap<Long, Long>()
    for (p in live) {
        val prev = newestByChat[p.chatId]
        if (prev == null || p.date > prev) newestByChat[p.chatId] = p.date
    }
    val unseen = newestByChat.keys.filter { it !in current }
    val gone = if (live.isEmpty()) emptyList() else current.keys.filter { it !in newestByChat }
    if (unseen.isEmpty() && gone.isEmpty()) return null
    val updated = HashMap(current)
    gone.forEach { updated.remove(it) }
    unseen.forEach { chatId -> updated[chatId] = newestByChat.getValue(chatId) }
    return updated
}

/**
 * A channel as the new-posts pill and the "forwarded by" / "covered by" lines draw it.
 *
 * Equality is structural, [thumb] bytes included (a data class alone compares a
 * `ByteArray` by reference). The feed annotations are keyed on badges
 * ([storyScopeOf], [FeedAnnotation]); a post re-mapped from TDLib carries a fresh thumb
 * array with the same bytes, and reference equality would make every such re-map look like
 * a change and rebuild the annotations the whole feed reads.
 */
@Immutable
data class ChannelBadge(
    val chatId: Long,
    val title: String,
    val thumb: ByteArray?,
    val fileId: Int?,
    /**
     * Web/guest-mode CDN avatar URL. Null in TDLib mode (where [fileId] /
     * [thumb] do the work); set in guest mode where TDLib services aren't
     * available. Without it the new-posts pill rendered guest-mode channels
     * as plain initial-letter circles.
     */
    val avatarUrl: String? = null,
    val latestPostDate: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ChannelBadge) return false
        return chatId == other.chatId &&
            title == other.title &&
            fileId == other.fileId &&
            avatarUrl == other.avatarUrl &&
            latestPostDate == other.latestPostDate &&
            (thumb === other.thumb || (thumb != null && other.thumb != null && thumb.contentEquals(other.thumb)))
    }

    override fun hashCode(): Int {
        var result = chatId.hashCode()
        result = 31 * result + title.hashCode()
        result = 31 * result + (fileId ?: 0)
        result = 31 * result + (avatarUrl?.hashCode() ?: 0)
        result = 31 * result + latestPostDate.hashCode()
        result = 31 * result + (thumb?.contentHashCode() ?: 0)
        return result
    }
}

/**
 * Leave-position scroll anchor: the first visible [FeedItem.key] + its pixel
 * scroll offset, captured when a posts list unmounts and resolved back to the
 * item's CURRENT row index on the next mount. Shared by
 * [TimelineViewModel.feedScrollAnchor] (home feed, per route) and
 * [ChannelViewModel.leaveScrollAnchor] (channel drill, per entry) — both exist
 * because `LazyListState.Saver`'s raw index silently rots while the screen is
 * unmounted and background ingest shifts the rows.
 */
data class FeedScrollAnchor(val itemKey: String, val offsetPx: Int)
