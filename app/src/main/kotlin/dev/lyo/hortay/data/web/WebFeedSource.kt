package dev.lyo.hortay.data.web

import android.os.SystemClock
import android.util.Log
import dev.lyo.hortay.data.FeedSource
import dev.lyo.hortay.data.GuestBookmarks
import dev.lyo.hortay.data.BookmarkStore
import dev.lyo.hortay.data.ChannelIdAlias
import dev.lyo.hortay.data.IgnoredChannelsStore
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.bookmarkKey
import dev.lyo.hortay.data.suspendRunCatching
import dev.lyo.hortay.data.warnUnlessCancelled
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.SharingStarted
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Multi-channel orchestrator for the anonymous web pipeline. Co-ordinates:
 *
 *   - SubscriptionsStore changes → DB sync ([WebRepository.subscribe] /
 *     [WebRepository.unsubscribe]) so the user's intent in DataStore always
 *     mirrors into the channel table that the feed query joins against.
 *   - Refresh runs that fan out [WebTelegramClient.fetchChannelPage] across
 *     every subscribed channel, write each successful result through
 *     [WebRepository.ingestPage] (one transaction per channel), and stamp
 *     per-channel status for non-success outcomes.
 *   - Single-flight refresh guarding via [Mutex] so pull-to-refresh can't
 *     overlap an ongoing tier-2 sweep.
 *   - Concurrency cap via [Semaphore] so a 200-channel sweep doesn't open
 *     200 sockets at once. The HTTP client also has a global gate (429 / 5xx /
 *     connection-error backoff) that all in-flight calls share, and a sweep
 *     stops early at a rate limit or a run of failures ([SweepBrake]).
 *   - A per-sweep plan ([planSweep]): channels the last sweep didn't reach go first,
 *     and at most [FULL_PAGES_PER_SWEEP] channels download the full newest page —
 *     the rest catch up through the cheap `?after=` shell.
 *
 * The [posts] / [channels] StateFlows are derived from [WebRepository] —
 * SQLDelight emits whenever underlying tables mutate, so callers (UI screens,
 * tests) get the merged feed without manual recomputation.
 *
 * Why the StateFlow indirection over exposing [WebRepository.observeFeed]
 * directly: callers that need a snapshot value (e.g. computing whether to
 * trigger an initial refresh) shouldn't have to set up a `stateIn` of their
 * own. Centralising it here also lets the source itself peek at the current
 * feed length to drive UX decisions like "show empty state or refreshing
 * indicator".
 */
class WebFeedSource(
    private val client: WebTelegramClient,
    private val repository: WebRepository,
    private val subscriptions: SubscriptionsStore,
    private val scope: CoroutineScope,
    /**
     * Same cross-mode hidden-channels store wired into TDLib's PostsRepository.
     * Optional so existing tests that construct a WebFeedSource without a
     * DataStore still compile and behave identically (filter is a no-op).
     * See [IgnoredChannelsStore] KDoc for the rationale on a single Long-keyed
     * store across both modes.
     */
    private val ignoredChannels: IgnoredChannelsStore? = null,
    /** Muted words for the merged feed; same read-side contract as [ignoredChannels]. */
    private val mutedWords: dev.lyo.hortay.data.MutedWordsStore? = null,
    private val maxConcurrentFetches: Int = DEFAULT_CONCURRENCY,
    private val stalenessWindowMs: Long = DEFAULT_STALENESS_WINDOW_MS,
    private val mediaTtlMs: Long = DEFAULT_MEDIA_TTL_MS,
    /**
     * Archive capture hook. Optional (default null) so existing tests and guest-
     * mode without archive enabled don't require the dependency. When present,
     * [fetchOne] captures edits (changed text or media filenames) and deletions
     * (posts that vanished within the 30-minute CDN age-out window) into the
     * archive DB before [WebRepository.ingestPage] overwrites them.
     */
    private val archiveRepository: dev.lyo.hortay.data.archive.ArchiveRepository? = null,
    /**
     * Gets the `data-view` tokens of every page this source fetches — the full page,
     * `?after=` walks, gap back-fill and older-page media repairs — whether or not the
     * ingest then writes anything. Optional so tests don't need one. See [WebViewReporter].
     */
    private val viewReporter: WebViewReporter? = null,
    /**
     * Timebase of every in-process interval here (staleness window, cooldowns, full-fetch
     * age, vacuum period): monotonic, because a wall clock set back would hold refreshes
     * off until it caught up. Stamps stored in web.db stay wall clock.
     */
    private val elapsedMs: () -> Long = { SystemClock.elapsedRealtime() },
) : FeedSource {

    private val webPostDiff = WebPostDiff()

    private val refreshMutex = Mutex()
    private val fetchSemaphore = Semaphore(maxConcurrentFetches)

    // Dedup map for UI-initiated retries: two fast taps + a background sweep
    // could otherwise launch 3 concurrent fetches for the same channel. The
    // tier-2 sweep (doRefresh) does not yet register its per-username jobs
    // here — refreshMutex single-flights the whole sweep, so any in-flight
    // doRefresh is already mutually-exclusive with other sweeps, and racing
    // a retry against an in-flight sweep is benign (both write the same
    // channel page; SQLDelight upserts are idempotent). If/when the sweep
    // gains per-username concurrency it should register its jobs here too.
    private val inFlightRetries = ConcurrentHashMap<String, Job>()

    // Cooldowns for the stale-media re-fetch path (see [refetchForStalePost] /
    // [refetchForStaleMediaUrl]). Keyed by channel username and by URL respectively
    // so a screen of expired images doesn't storm t.me. Entries are tiny and only
    // added on the rare event of an actual image-load failure, so unbounded growth
    // over a session is a non-issue in practice.
    private val staleRefetchCooldown = ConcurrentHashMap<String, Long>()
    private val staleUrlCooldown = ConcurrentHashMap<String, Long>()
    // (username, top seq) → launch time; guarded by synchronized(itself). See
    // [claimOlderPageRefetch].
    private val staleOlderPageCooldown = HashMap<Pair<String, Long>, Long>()

    // Last-known DataStore subscription set, used for delta computation in
    // [handleSubscriptionsChanged]. We deliberately diff against THIS rather
    // than against `repository.subscribedUsernames()` because direct-write paths
    // ([subscribeAndRefresh] writes to the channel table immediately) would
    // otherwise corrupt the diff (a freshly-direct-subscribed channel would
    // look like "should be removed" when the DataStore Flow finally emits the
    // pre-write value). Tracking DataStore-only deltas keeps direct-channel
    // writes out of the diff entirely. Initialised lazily on first emit.
    @Volatile
    private var lastKnownSubscriptionsSet: Set<String>? = null
    private val subscriptionsMutex = Mutex()

    /**
     * The channel table, read once for both [channels] and [channelAliases]. A replayed
     * share rather than [channels] itself: that StateFlow starts from an empty list, and
     * the feed composition must not run its hidden-channel filter on "no pairs known yet"
     * — a channel hidden while signed in would flash into the feed until the table loaded.
     */
    private val channelRows: Flow<PersistentList<ChannelEntry>> =
        repository.observeAllChannels()
            .shareIn(scope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    /**
     * Guest synthetic id ↔ real chat id for every channel whose real id a page fetch has
     * read (`channel.channel_id`) — web.db's half of [IgnoredChannelsStore]'s cross-mode
     * matching. Offline and free: the table is already observed for [channels]. The graph
     * hands this to the store too, so TDLib mode's filter and un-hides can use the pairs.
     */
    val channelAliases: Flow<List<ChannelIdAlias>> =
        channelRows
            .map { rows -> rows.mapNotNull(::aliasOf) }
            .distinctUntilChanged()

    /**
     * Chat ids the guest feed and its notifications treat as hidden: [IgnoredChannelsStore.ignored]
     * expanded through [channelAliases], so a channel hidden while signed in (by its real
     * id) also stays out of the guest feed once its real id is known. Built here from
     * web.db's own pairs, not from the store's [IgnoredChannelsStore.ignoredAcrossModes],
     * so the guest side doesn't depend on how the store's alias source is wired. For
     * filtering and per-row hidden state; not for counting hidden channels.
     */
    val hiddenChatIds: Flow<ImmutableSet<Long>> =
        if (ignoredChannels == null) {
            flowOf(persistentSetOf())
        } else {
            combine(ignoredChannels.ignored, channelAliases) { hidden, pairs ->
                IgnoredChannelsStore.expandAcrossModes(hidden, pairs)
            }
                .distinctUntilChanged()
        }

    /**
     * Whether [username]'s posts are kept out of the guest feed — under its synthetic id
     * or, once a fetch has read it, its real id. The notification check's eligibility test
     * ([WebNotifyCheck]'s `isHidden`), so a channel hidden while signed in doesn't notify
     * in guest mode either. One DataStore read and one indexed web.db lookup.
     */
    suspend fun isChannelHiddenFromFeed(username: String): Boolean {
        val store = ignoredChannels ?: return false
        return isHiddenIn(store.ignored.first(), username, repository.channelIdFor(username))
    }

    /**
     * Merged feed from the DB, mapped to [TimelinePost] so the existing
     * [dev.lyo.hortay.ui.timeline.PostCard] (and its children Avatar, HeaderRow,
     * PostBody, ActionRow, ReactionChip) renders web content with no parallel
     * Composable tree. Mapping happens inside the same Flow chain so the
     * StateFlow consumer sees one already-converted list per emit, not a raw
     * WebFeedEntry list that needs per-item adaptation downstream.
     *
     * One composition feeds both [posts] and [savedOnlyKeys] so the two never come
     * from different DB snapshots.
     */
    private val mutedWordsFilter = dev.lyo.hortay.data.MutedWordsFilter()

    // Null until the first web.db answer: "not read yet" must not look like an empty feed
    // (see [FeedSource.loadedSubscribedPosts]).
    private val composition: StateFlow<FeedComposition?> =
        combine(
            repository.observeFeed(),
            repository.observeBookmarked(),
            // Read-side filter for hidden channels. The merged guest feed is
            // capped at 1000 rows so the additional `filter` is trivial; the
            // alternative — pushing exclusion into the SQL `selectFeed` query —
            // would force a SQLDelight migration (`channel.is_ignored INTEGER`)
            // for a feature whose primary cost is a tiny in-memory set test.
            // chatId comparison against the cross-mode expansion ([hiddenChatIds]):
            // guest rows keep their synthetic chat id, and a channel hidden while
            // signed in is matched through its real id (see [IgnoredChannelsStore]).
            hiddenChatIds,
            mutedWords?.rules ?: flowOf(dev.lyo.hortay.data.MuteRules.NONE),
        ) { feed, saved, ignored, muted ->
            // Muted words and ads leave the feed only; a saved post stays in Saved whatever it says.
            composeFeed(mutedWordsFilter.apply(feed, muted).toPersistentList(), saved, ignored)
        }
            // WhileSubscribed(5s) instead of Eagerly so authenticated users
            // who never enter guest mode don't pay for the SQL query at
            // AppGraph construction time. 5s grace matches the rest of the
            // TDLib-mode SharedFlow / StateFlow lifecycle (CommentsRepository,
            // PostsRepository) so a brief tab-switch doesn't tear down and
            // re-establish the SQLDelight subscription.
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * Feed window ∪ bookmarked posts. Bookmarked posts are merged in so the Saved tab
     * (which renders this same source, filtered to bookmark keys) keeps every saved
     * post even after it ages out of the feed's newest-N window or its channel is
     * unsubscribed. The Saved tab must share this source
     * rather than get its own: TimelineViewModel is keyed by FeedSource class, and a
     * separate VM would classify a freshly bookmarked recent post as "pending new"
     * and hide it. The ordinary Feed route must therefore drop [savedOnlyKeys].
     */
    override val posts: StateFlow<PersistentList<TimelinePost>> =
        composition.map { it?.posts ?: kotlinx.collections.immutable.persistentListOf() }
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), kotlinx.collections.immutable.persistentListOf())

    override val loadedSubscribedPosts: StateFlow<PersistentList<TimelinePost>?> =
        composition.map { it?.posts }
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    override fun currentLoadedSubscribedPosts(): PersistentList<TimelinePost>? = composition.value?.posts

    /**
     * [TimelinePost.bookmarkKey]s of the rows in [posts] that are there ONLY because
     * they are bookmarked — outside the feed window or from an unsubscribed channel.
     * The Saved route shows them; the Feed route must filter them out, or saved posts
     * of unsubscribed channels would stay in the feed forever and saved posts older
     * than the window would reappear at its tail. Saved posts of a hidden channel are
     * here too: hiding takes a channel out of the feed, not out of Saved.
     */
    val savedOnlyKeys: StateFlow<ImmutableSet<String>> =
        composition.map { it?.savedOnlyKeys ?: persistentSetOf() }
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), persistentSetOf())

    // From [composition], not [savedOnlyKeys]: that one updates on its own, so a consumer of
    // [posts] could pair new rows with the previous key set.
    override fun currentSavedOnlyKeys(): Set<String> = composition.value?.savedOnlyKeys ?: persistentSetOf()

    /** All known channels, with subscription + fetch status for UI affordances. */
    val channels: StateFlow<PersistentList<ChannelEntry>> =
        channelRows
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), kotlinx.collections.immutable.persistentListOf())

    /**
     * Per-channel read cursors mirrored from the local `channel_read_cursor`
     * table. Direct parallel to [dev.lyo.hortay.data.posts.PostsRepository.chatReadCursors]
     * — drives the unread strip on PostCard in guest
     * mode by feeding [dev.lyo.hortay.ui.timeline.LocalReadCursors]. Cursors are
     * advanced through [WebRepository.markChannelRead] from the same
     * dwell collector that TDLib mode uses, so the two modes feel identical at
     * the read-state layer.
     */
    val chatReadCursors: StateFlow<dev.lyo.hortay.data.ReadCursors> =
        repository.observeReadCursors()
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), dev.lyo.hortay.data.EmptyReadCursors)


    @Volatile
    private var lastSuccessfulRefreshAtMs: Long? = null

    /**
     * Set once [syncBookmarks] has mirrored the bookmark set into
     * `post.is_bookmarked` in this process. [maybeVacuum] waits for it: vacuum
     * keeps only flagged rows, so running it before the first mirror (e.g. the
     * first launch after upgrading) would delete saved posts outright.
     */
    @Volatile
    private var bookmarksSynced = false

    /**
     * Mirror guest mode's bookmark key set into web.db (see
     * [WebRepository.syncBookmarks]), treating [keys] as the reader's whole set. Every
     * toggle site (feed, Saved, channel, search, post detail) writes the one store, so one
     * collector covers them all, and its first emission is the backfill. The guest scaffold
     * should run [mirrorGuestBookmarks], which also survives a replaced bookmarks file.
     */
    suspend fun syncBookmarks(keys: Set<String>) {
        applyBookmarks(GuestBookmarks(keys, known = true))
    }

    /** The latest guest bookmark set handed to [applyBookmarks]; written under [bookmarkSyncMutex]. */
    private var lastGuestBookmarks: GuestBookmarks? = null

    /** Keeps [reapplyBookmarks] from writing an older set over the one a collector is applying. */
    private val bookmarkSyncMutex = Mutex()

    private suspend fun applyBookmarks(state: GuestBookmarks): Set<String> = bookmarkSyncMutex.withLock {
        lastGuestBookmarks = state
        repository.syncBookmarks(state.keys, authoritative = state.known).also { bookmarksSynced = true }
    }

    /**
     * Flags once more the saved posts whose row was stored after the last mirror pass (the
     * mirror runs on a change of the set, not on ingest). Must run right before anything that
     * deletes unflagged rows: [maybeVacuum] and [clearCacheAndRefresh].
     */
    private suspend fun reapplyBookmarks() = bookmarkSyncMutex.withLock {
        lastGuestBookmarks?.let { repository.syncBookmarks(it.keys, authoritative = it.known) }
    }

    /**
     * The guest bookmark mirror, run by the guest scaffold until it leaves composition:
     * [syncBookmarks] for every emission of [BookmarkStore.guestBookmarkState], except that
     * a set the store doesn't know (guest key missing — e.g. the bookmarks file was corrupt
     * and replaced by an empty one) never un-flags web.db's saved posts; their keys are
     * written back into the store instead, whose next emission is then a no-op sync.
     * A failed round is logged and the next emission retries.
     */
    suspend fun mirrorGuestBookmarks(store: BookmarkStore) {
        store.guestBookmarkState.collect { state ->
            suspendRunCatching {
                val kept = applyBookmarks(state)
                if (kept.isNotEmpty()) store.restoreGuestBookmarks(kept)
            }.warnUnlessCancelled(TAG, "bookmark sync")
        }
    }

    /** [elapsedMs] of the last [WebRepository.vacuum]; process-local, so the first good sweep of a launch runs it. */
    @Volatile
    private var lastVacuumAtMs: Long? = null

    // Adaptive backoff signal for [WebFeedScheduler]. Incremented on each
    // sweep that ingested NO new posts (every channel returned 304 NotModified
    // or the same seq it already had). Reset to 0 when a sweep brings new
    // content or the user explicitly forces a refresh. Scheduler uses this to
    // double its interval — a feed where nothing's been published in an hour
    // shouldn't pay the radio cost of a full sweep every 5 minutes.
    private val _consecutiveNoOpSweeps = MutableStateFlow(0)
    val consecutiveNoOpSweeps: StateFlow<Int> = _consecutiveNoOpSweeps.asStateFlow()

    /**
     * Guest-mode activity signal, attached by [WebFeedScheduler.bind] (the one
     * place that already knows foreground + auth + guest flag). Gates the
     * self-initiated first-emit sweep in [handleSubscriptionsChanged]: a
     * signed-in user with leftover guest subscriptions in DataStore must not hit
     * t.me on every cold start. Null (not yet attached) reads as "inactive" —
     * the scheduler's own first iteration covers the sweep once it binds.
     */
    @Volatile
    private var autoRefreshGate: Flow<Boolean>? = null

    internal fun attachAutoRefreshGate(gate: Flow<Boolean>) {
        autoRefreshGate = gate
    }

    /**
     * Where this source's own detached fetches run (a channel added or imported, a retry, a
     * stale-media refetch, the subscription diff's sweep): a child of [scope] that
     * [stopGuestNetwork] cancels and replaces when guest mode ends. The scheduler's polling
     * already stopped there, but these were launched straight into the app scope, so an
     * import followed by a sign-in kept sending anonymous t.me requests behind the signed-in
     * UI. Local work (clearing stale rows, archive capture, a user-started cache clear)
     * stays on [scope].
     */
    private val networkScopeRef = java.util.concurrent.atomic.AtomicReference(newNetworkScope())

    private val networkScope: CoroutineScope get() = networkScopeRef.get()

    private fun newNetworkScope(): CoroutineScope =
        CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))

    /** Guest mode ended (sign-in, leaving guest mode): cancel every guest fetch under way. */
    fun stopGuestNetwork() {
        networkScopeRef.getAndSet(newNetworkScope()).cancel()
    }

    init {
        // Mirror DataStore subscription set into the channel table on every change.
        // Distinct so a no-op DataStore write (which does happen — every edit emits
        // even if the set didn't actually mutate) doesn't trigger a sync round.
        subscriptions.subscriptions
            .distinctUntilChanged()
            .onEach { handleSubscriptionsChanged(it) }
            .launchIn(scope)
        // Recover from any 'loading' status rows left behind by a prior process
        // kill mid-fetch. fetchOne stamps Loading on entry and clears it on exit;
        // without this sweep, a row that crashed mid-fetch sticks at Loading and
        // surfaces a permanent spinner in the Channels tab.
        scope.launch { repository.clearStaleLoading() }
    }

    private suspend fun handleSubscriptionsChanged(latest: Set<String>) {
        // The DB diff is applied under [subscriptionsMutex]; the network refresh it
        // may call for is launched AFTER the lock is released. Awaiting a
        // 200-channel sweep inline used to hold the mutex (and stall this
        // collector) for the whole sweep, so an unsubscribe tapped meanwhile only
        // reached the channel table after the sweep — or never, if the process
        // died first.
        val refresh: Boolean? = subscriptionsMutex.withLock {
            // Diff against the LAST DataStore value we saw, not against the channel
            // table — see field doc on [lastKnownSubscriptionsSet]. First emit is
            // a special case: previous=null means "we have nothing to compare
            // against yet", so the table is reconciled against DataStore instead.
            val previous = lastKnownSubscriptionsSet
            lastKnownSubscriptionsSet = latest
            if (previous == null) {
                // Fold legacy mixed-case channel rows into their lowercase spelling
                // first, so the reconcile below sees one row per channel.
                runCatching { repository.normalizeUsernameCase() }
                    .warnUnlessCancelled(TAG, "username case normalisation")
                // First emit on this process. DataStore is the source of truth for
                // intent — every subscribe path writes it ([subscribeAndRefresh]), every
                // unsubscribe path removes from it ([unsubscribe], the migration
                // coordinator). A name in DataStore missing from the table is an add
                // whose table write was lost. A row subscribed in the table but absent
                // from DataStore is, normally, an unsubscribe whose table write was lost
                // (process death between the two writes) — but on the first run after
                // upgrading from the one-way-reconcile builds it can be a legitimate
                // subscription DataStore never held. Those are adopted into DataStore
                // once ([SubscriptionsStore.isLegacyTableAdopted]); only after that does
                // the reconcile go two-way. See [planFirstEmitReconcile].
                val currentDb = repository.subscribedUsernames().toSet()
                // Unreadable marker: stay one-way (never unsubscribe on a guess).
                val legacyAdopted = runCatching { subscriptions.isLegacyTableAdopted() }
                    .warnUnlessCancelled(TAG, "legacy-adoption marker read")
                    .getOrDefault(false)
                val plan = planFirstEmitReconcile(latest, currentDb, legacyAdopted)
                for (username in plan.subscribe) {
                    repository.subscribe(username)
                }
                for (username in plan.unsubscribe) {
                    repository.unsubscribe(username)
                }
                var effective: Set<String> = latest
                if (!legacyAdopted) {
                    // On failure: retried next launch; the table keeps the rows meanwhile.
                    runCatching { subscriptions.adoptLegacySubscriptions(plan.adopt) }
                        .warnUnlessCancelled(TAG, "legacy subscription adoption")
                        .onSuccess {
                            effective = latest + plan.adopt
                            // The adoption's own DataStore emission is then a no-op delta.
                            lastKnownSubscriptionsSet = effective
                        }
                }
                // Populate a stale empty feed if we have any subs — non-forced, and
                // only while guest mode is actually active (see [autoRefreshGate]).
                return@withLock if (effective.isNotEmpty() && lastSuccessfulRefreshAtMs == null) false else null
            }
            val added = latest - previous
            val removed = previous - latest
            for (username in added) {
                repository.subscribe(username)
            }
            for (username in removed) {
                repository.unsubscribe(username)
            }
            if (added.isNotEmpty()) true else null
        }
        when (refresh) {
            true -> networkScope.launch { doRefresh(force = true) }
            false -> networkScope.launch {
                if (autoRefreshGate?.first() == true) doRefresh(force = false)
            }
            null -> Unit
        }
    }

    /**
     * Unsubscribe path for the Channels tab. Mirrors [subscribeAndRefresh]: the
     * channel table flips immediately (feed JOIN drops the channel's posts within
     * one emit) instead of waiting for the DataStore round-trip, and
     * [lastKnownSubscriptionsSet] is pre-updated so the imminent DataStore emit is
     * a no-op delta.
     */
    suspend fun unsubscribe(username: String) = withContext(NonCancellable) {
        // NonCancellable: called from a composition scope; leaving the screen
        // between the table write and the DataStore write must not split them.
        val normalized = username.lowercase()
        repository.unsubscribe(normalized)
        subscriptionsMutex.withLock {
            val previous = lastKnownSubscriptionsSet
            if (previous != null) {
                lastKnownSubscriptionsSet = previous - normalized
            }
        }
        subscriptions.remove(normalized)
    }

    /**
     * Refresh every subscribed channel. [force] bypasses the staleness window —
     * pull-to-refresh always passes true; foreground-resume passes false so a
     * second open-within-30s doesn't re-fan-out a 200-channel sweep that just
     * completed.
     *
     * Returns the launched job so callers can join() if they want to await
     * completion (test harnesses, in particular).
     */
    /**
     * FeedSource: pull-to-refresh path. Bypasses the staleness window. Suspends
     * until the sweep completes (or returns immediately when another refresh
     * already holds the mutex).
     */
    override suspend fun refresh() = doRefresh(force = true)

    /**
     * FeedSource: foreground-resume path. Returns immediately when the previous
     * sweep finished within [stalenessWindowMs].
     */
    override suspend fun refreshIfStale() = doRefresh(force = false)

    /**
     * FeedSource: "mark all read" over the feed's channels. Web posts carry a synthetic chat
     * id ([WebPostAdapter.stableChatId]), so the followed handles are mapped back through it;
     * the cursors move to each channel's newest STORED post in one transaction. No view
     * report — the reader did not see those posts. The undo restores the previous cursors.
     */
    override suspend fun markAllRead(chatIds: Collection<Long>): (suspend () -> Unit)? {
        if (chatIds.isEmpty()) return null
        val wanted = chatIds.toHashSet()
        val usernames = subscriptions.subscriptions.first()
            .map { it.lowercase() }
            .filter { WebPostAdapter.stableChatId(it) in wanted }
        val changed = repository.markChannelsReadToNewest(usernames)
        if (changed.isEmpty()) return null
        return { repository.restoreReadCursors(changed) }
    }

    private suspend fun doRefresh(force: Boolean) {
        if (!refreshMutex.tryLock()) {
            // Another refresh in progress — silent skip is the desired pull-to-refresh
            // semantic (UI shows the in-flight indicator already).
            return
        }
        try {
            refreshLocked(force)
        } finally {
            refreshMutex.unlock()
        }
    }

    /**
     * The sweep body. Caller MUST hold [refreshMutex] — [doRefresh] via `tryLock`,
     * [clearCacheAndRefresh] via `withLock` (the mutex isn't reentrant, so the latter
     * can't call [doRefresh] from inside its lock).
     */
    private suspend fun refreshLocked(force: Boolean) {
        val nowMs = System.currentTimeMillis()
        val lastFetched = repository.subscribedLastFetched()
        val targets = lastFetched.keys.toList()
        if (targets.isEmpty()) return
        val lastSuccess = lastSuccessfulRefreshAtMs
        if (!force && lastSuccess != null && elapsedMs() - lastSuccess < stalenessWindowMs) return

        val staleMediaSet = repository.channelsWithStaleMedia(nowMs - mediaTtlMs).toSet()

        try {
            // Order and full-page budget of this sweep; see [planSweep].
            val plan = planSweep(
                targets = targets,
                staleMedia = staleMediaSet,
                lastFullFetch = lastFullFetchMs,
                lastAttempt = lastSweepAttemptMs,
                lastStored = lastFetched,
                nowMs = nowMs,
                elapsedMs = elapsedMs(),
                force = force,
            )
            // The sweep's own concurrency cap and brake: a channel starts only once a
            // permit frees up, and not at all after the brake tripped ([SweepBrake]).
            // Every async used to enter fetchOne at once and queue inside it, so with
            // t.me unreachable all 200 channels still made their connect attempt.
            val brake = SweepBrake()
            val sweepPermits = Semaphore(maxConcurrentFetches)
            val outcomes = coroutineScope {
                plan.map { item ->
                    async {
                        sweepPermits.withPermit {
                            // Skipped: left for the next sweep, status untouched; counts
                            // as transient so the adaptive backoff holds its streak.
                            if (brake.tripped) return@withPermit FetchOutcome.Transient
                            val startedAtMs = System.currentTimeMillis()
                            lastSweepAttemptMs[item.username] = elapsedMs()
                            fetchOne(
                                username = item.username,
                                forceNetwork = item.fullPage && (force || item.mediaStale),
                                fetchedAtMs = startedAtMs,
                                // Only bypass the ingest fingerprint guard for channels
                                // whose media aged past the TTL — NOT for a blanket
                                // pull-to-refresh (force), which would erode the guard's
                                // ~80% skip rate across every post. A plateaued post whose
                                // media rotated between plain refreshes still self-heals
                                // reactively via [refetchForStalePost].
                                forceMediaRefresh = item.fullPage && item.mediaStale,
                                fullPageAllowed = item.fullPage,
                            ).also { brake.record(it, rateLimited = client.isRateLimited) }
                        }
                    }
                }.awaitAll()
            }
            _consecutiveNoOpSweeps.value = nextNoOpStreak(outcomes, _consecutiveNoOpSweeps.value)
            lastSuccessfulRefreshAtMs = elapsedMs()
            maybeVacuum()
        } catch (t: Throwable) {
            // The scheduler cancels a sweep when guest mode ends or the app goes to the background.
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.w(TAG, "refresh failed: ${t.message}")
        }
    }

    /** Re-fetch a single channel — used after an explicit error chip tap. */
    fun retry(username: String): Job {
        val key = username.lowercase()
        // Dedup: if a retry for this username is still in flight, hand back
        // the existing Job. Prevents two fast taps from launching parallel
        // fetches that race on the same channel's status / media writes.
        inFlightRetries[key]?.let { existing ->
            if (!existing.isCompleted) return existing
        }
        val job = networkScope.launch {
            fetchOne(key, forceNetwork = true, fetchedAtMs = System.currentTimeMillis())
        }
        inFlightRetries[key] = job
        job.invokeOnCompletion { inFlightRetries.remove(key, job) }
        return job
    }

    /**
     * Re-fetch the channel a post belongs to after Coil reports an expired media
     * URL (HTTP 401/403/410). Marks the specific post's media stale (zeroes its
     * `fetched_at_ms`) and forces a fresh channel fetch that re-ingests rotated CDN
     * URLs. Coalesced per channel via [staleRefetchCooldown]: a viewport full of one
     * channel's expired images fires ONE re-fetch, not one per card — the channel's
     * post tokens rotate together, so the channel is the right dedup key. A post
     * older than the channel's newest page is repaired from its own `?before=`
     * page instead, under a per-page cooldown ([claimOlderPageRefetch]). Returns
     * null only for a malformed id; the launched job itself does nothing while the
     * relevant cooldown is active.
     */
    fun refetchForStalePost(postId: String): Job? {
        val username = postId.substringBefore('/')
        if (username.isBlank()) return null
        val seq = postId.substringAfterLast('/').toLongOrNull()
        return networkScope.launch {
            // A post older than the channel's newest page is NOT on page 1, so
            // re-downloading page 1 would never deliver its fresh URL — the image
            // stayed broken and re-triggered this path every cooldown. Fetch the
            // page that actually holds it (`?before=<seq+1>`) instead.
            if (seq != null && needsOlderPage(seq, repository.newestPageFloorSeq(username))) {
                if (!claimOlderPageRefetch(username, seq)) return@launch
                repository.markMediaStale(postId)
                refetchOlderPage(username, seq)
                return@launch
            }
            val now = elapsedMs()
            val previous = staleRefetchCooldown[username]
            if (previous != null && now - previous < STALE_REFETCH_COOLDOWN_MS) return@launch
            // Atomic claim: concurrent reports for one channel race here, only one wins.
            val claimed = if (previous == null) {
                staleRefetchCooldown.putIfAbsent(username, now) == null
            } else {
                staleRefetchCooldown.replace(username, previous, now)
            }
            if (!claimed) return@launch
            repository.markMediaStale(postId)
            // forceMediaRefresh so the WHOLE channel's rotated URLs are re-ingested,
            // not just the one post markMediaStale flagged — its siblings' images are
            // expiring in lockstep and the per-channel cooldown blocks a second pass.
            val outcome = fetchOne(
                username = username,
                forceNetwork = true,
                fetchedAtMs = System.currentTimeMillis(),
                forceMediaRefresh = true,
            )
            // The page-1 decision above used the PREVIOUS fetch's floor. If the channel
            // published a full page since, the page just fetched no longer reaches
            // [seq] — compare against the floor that fetch wrote and fetch the older
            // page holding the post, under the same per-page cooldown.
            if (outcome == FetchOutcome.Fresh &&
                seq != null &&
                needsOlderPage(seq, repository.newestPageFloorSeq(username)) &&
                claimOlderPageRefetch(username, seq)
            ) {
                refetchOlderPage(username, seq)
            }
        }
    }

    /**
     * Cooldown for older-page refetches. One `?before=<seq+1>` page holds up to
     * [OLDER_PAGE_SPAN] posts at or below `seq`, so a claim covers that seq range:
     * a viewport of expired images from the same older page fires one fetch, while
     * an expired post on a different older page still gets its own.
     */
    private fun claimOlderPageRefetch(username: String, seq: Long): Boolean = synchronized(staleOlderPageCooldown) {
        val now = elapsedMs()
        staleOlderPageCooldown.entries.removeAll { now - it.value >= STALE_REFETCH_COOLDOWN_MS }
        val covered = staleOlderPageCooldown.keys.any { (user, top) ->
            user == username && seq <= top && seq > top - OLDER_PAGE_SPAN
        }
        if (covered) return false
        staleOlderPageCooldown[username to seq] = now
        true
    }

    /**
     * Re-fetch the older page holding [seq] and rewrite only the posts already
     * stored (see [WebRepository.refreshExistingPosts]). Status handling is
     * deliberately silent: the channel's row describes its newest page, and a
     * failed media repair must not paint an error chip over a healthy channel.
     */
    private suspend fun refetchOlderPage(username: String, seq: Long) {
        try {
            channelLock(username).withLock {
                val result = fetchSemaphore.withPermit {
                    client.fetchChannelPage(username, before = (seq + 1).toString(), useCache = false)
                }
                if (result is FetchResult.Page) {
                    viewReporter?.recordPage(result.page)
                    repository.refreshExistingPosts(username, result.page.posts, System.currentTimeMillis())
                } else {
                    Log.w(TAG, "older-page media refetch: ${result.javaClass.simpleName}")
                }
            }
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.w(TAG, "older-page media refetch failed: ${t.message}")
        }
    }

    /**
     * Entry point for the UI image-error path: [dev.lyo.hortay.ui.media.TdMediaImage]
     * only knows the failed remote URL, not the post id, so we resolve the URL back
     * to its post ([WebRepository.postIdForMediaUrl]) before delegating to
     * [refetchForStalePost]. Deduped per URL so the same broken image re-mounting /
     * retrying doesn't launch repeat DB lookups; the channel-level cooldown in
     * [refetchForStalePost] then bounds the actual network re-fetches. Returns null
     * when the URL was reported again within the cooldown; otherwise the lookup job
     * (which itself may resolve to no work if the URL matches no stored post).
     */
    fun refetchForStaleMediaUrl(remoteUrl: String): Job? {
        if (remoteUrl.isBlank()) return null
        val now = elapsedMs()
        val previous = staleUrlCooldown[remoteUrl]
        if (previous != null && now - previous < STALE_REFETCH_COOLDOWN_MS) return null
        staleUrlCooldown[remoteUrl] = now
        return networkScope.launch {
            val postId = repository.postIdForMediaUrl(remoteUrl) ?: return@launch
            refetchForStalePost(postId)
        }
    }

    /**
     * The cheap sweep: ask only for posts newer than the newest one stored
     * (`?after=<seq>`), instead of downloading and re-ingesting the whole newest page.
     *
     * t.me/s/ answers every request `Cache-Control: no-store` with no ETag or
     * Last-Modified (checked against the live site), so a conditional GET can never
     * come back 304 — without this every periodic sweep cost a full ~130 KB page per
     * channel and always counted as "fresh", which also kept the adaptive backoff from
     * ever engaging. An up-to-date channel now costs a ~19 KB shell and reports
     * [FetchOutcome.NoOp].
     *
     * What it does NOT refresh is the posts already stored — their view counts,
     * reactions, edits and CDN URLs — nor the channel header. So it only stands in for
     * a full fetch that happened within [FULL_FETCH_INTERVAL_MS] in this process;
     * a pull-to-refresh, a media-TTL sweep and the first sweep after launch always
     * take the full page.
     *
     * Pages come oldest-first, so following them forward also closes the gap a busy
     * channel opened since the last sweep, up to [NEWER_MAX_PAGES].
     *
     * @return the outcome, or null to fall back to the full fetch — nothing stored yet,
     *   no recent full fetch, or any non-page answer (the full path owns error status).
     */
    private suspend fun fetchNewerOnly(
        username: String,
        fetchedAtMs: Long,
        ignoreFullAge: Boolean = false,
    ): FetchOutcome? {
        // [ignoreFullAge]: the sweep's full-page budget is spent ([planSweep]); new posts
        // still come in now, the stored ones are refreshed by a later sweep's full page.
        if (!ignoreFullAge) {
            val lastFull = lastFullFetchMs[username] ?: return null
            if (elapsedMs() - lastFull >= FULL_FETCH_INTERVAL_MS) return null
        }
        var after = repository.maxSeq(username) ?: return null
        var gotNew = false
        repeat(NEWER_MAX_PAGES) {
            val result = fetchSemaphore.withPermit {
                client.fetchChannelPage(username, after = after.toString(), useCache = false)
            }
            if (result !is FetchResult.Page) {
                // A rate limit or a network error is the answer for this sweep: asking
                // again for the full page would only repeat the failure at six times
                // the size. Posts already ingested stay; the walk resumes from the
                // stored maximum next time. Anything else (a parse failure, a redirect)
                // goes to the full fetch, which owns those statuses.
                if (result is FetchResult.RateLimited || result is FetchResult.NetworkError) {
                    return recordFailure(username, result)
                }
                if (!gotNew) return null
                repository.markNotModified(username, fetchedAtMs)
                return FetchOutcome.Fresh
            }
            viewReporter?.recordPage(result.page)
            val posts = result.page.posts
            val newest = posts.maxOfOrNull { it.seq }
            if (newest == null || newest <= after) {
                repository.markNotModified(username, fetchedAtMs)
                return if (gotNew) FetchOutcome.Fresh else FetchOutcome.NoOp
            }
            repository.ingestOlderPosts(username, posts, fetchedAtMs)
            gotNew = true
            after = newest
        }
        repository.markNotModified(username, fetchedAtMs)
        return FetchOutcome.Fresh
    }

    /**
     * t.me/s/ serves about twenty posts per page, and a sweep reads only the newest page.
     * A channel that posted more than that since the last sweep (a busy news channel
     * overnight) therefore left a hole between the stored posts and the new page, with
     * nothing in the feed to show for it. [fetchOneLocked] records such a hole
     * ([WebRepository.saveGap]); this walks older pages with `?before=` until it closes,
     * at most [GAP_FILL_MAX_PAGES] per sweep.
     *
     * The record is what makes the walk resumable: it used to live only in this call,
     * so a cap, a network error or a cancelled sweep left the rest of the hole behind
     * for good — the next sweep started from the new maximum. Now every sweep of the
     * channel continues where the last one stopped. A hole reaching further back than
     * [GAP_MAX_SEQ_SPAN] ids is dropped instead: a channel unread for weeks must not
     * cost dozens of requests for posts the retention sweep would delete anyway.
     *
     * Best effort and silent: the newest page is already ingested, and a failed
     * back-fill must not paint an error over a channel that just refreshed fine.
     */
    private suspend fun fillGap(username: String, fetchedAtMs: Long) {
        val gap = repository.pendingGap(username) ?: return
        val newest = repository.maxSeq(username) ?: return
        var floor = gap.beforeSeq
        try {
            repeat(GAP_FILL_MAX_PAGES) {
                if (floor <= gap.untilSeq + 1 || newest - floor > GAP_MAX_SEQ_SPAN) {
                    repository.clearGap(username)
                    return
                }
                val result = fetchSemaphore.withPermit {
                    client.fetchChannelPage(username, before = floor.toString(), useCache = false)
                }
                // Not a page: keep the record, the next sweep retries from [floor].
                val page = (result as? FetchResult.Page)?.page ?: return
                viewReporter?.recordPage(page)
                val posts = page.posts
                val olderFloor = posts.minOfOrNull { it.seq }
                // No posts, or a page that doesn't go further back: nothing left below.
                if (olderFloor == null || olderFloor >= floor) {
                    repository.clearGap(username)
                    return
                }
                repository.ingestOlderPosts(username, posts, fetchedAtMs)
                floor = olderFloor
                repository.saveGap(username, WebRepository.PendingGap(floor, gap.untilSeq))
            }
            if (floor <= gap.untilSeq + 1) repository.clearGap(username)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.w(TAG, "gap fill failed: ${t.javaClass.simpleName}")
        }
    }

    /**
     * @return [FetchOutcome] describing the sweep's contribution. The caller
     *   ([doRefresh]) aggregates these to drive the adaptive backoff counter
     *   exposed via [consecutiveNoOpSweeps].
     *
     * The Loading status set on entry is cleared by every branch of `when` —
     * AND additionally by the outer try/catch, so a thrown exception (process
     * kill is handled by [WebRepository.clearStaleLoading] on init; everything
     * else lands here) doesn't leave a stuck spinner in the Channels tab.
     */
    /** When ([elapsedMs]) each channel's newest page was last fetched in full, this process. */
    private val lastFullFetchMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** When ([elapsedMs]) a sweep last started a fetch of each channel, this process; orders [planSweep]. */
    private val lastSweepAttemptMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * One lock per channel, held from the request through the ingest commit. A sweep,
     * an error-chip retry and a stale-media repair all fetch the same channel on their
     * own; [fetchSemaphore] only bounds the HTTP part, so without this an older
     * response could commit after a newer one and put back an outdated text or an
     * already-rotated CDN URL (the post upsert has no freshness predicate).
     */
    private val channelLocks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()

    private fun channelLock(username: String): Mutex = channelLocks.getOrPut(username) { Mutex() }

    /** User-driven older pages of one channel; see [loadOlder]. */
    private val olderHistory = WebChannelHistoryLoader(
        repository = repository,
        scope = scope,
        isGated = { client.isGateActive },
        lockFor = ::channelLock,
        fetchBefore = { username, beforeSeq ->
            fetchSemaphore.withPermit {
                client.fetchChannelPage(username, before = beforeSeq.toString(), useCache = false)
            }
        },
        onPage = { page -> viewReporter?.recordPage(page) },
    )

    /**
     * The guest channel screen reached its older edge: fetch the page before the oldest
     * stored post of [username]. Joins a request already in flight for the channel and
     * never waits on the rate-limit gate — see [WebChannelHistoryLoader].
     */
    suspend fun loadOlder(username: String): OlderPageResult = olderHistory.loadOlder(username)

    /** One post of a guest channel by id, for a tapped reply quote; see [WebPostLocator]. */
    private val postLocator = WebPostLocator(
        repository = repository,
        isGated = { client.isGateActive },
        lockFor = ::channelLock,
        fetchBefore = { username, beforeSeq ->
            fetchSemaphore.withPermit {
                client.fetchChannelPage(username, before = beforeSeq.toString(), useCache = false)
            }
        },
        onPage = { page -> viewReporter?.recordPage(page) },
    )

    /**
     * The parent of a tapped reply quote for the peek sheet: stored, or read (not stored)
     * from the one t.me/s/ page ending at it. [chatId] is a guest id
     * ([WebPostAdapter.stableChatId]) of a followed channel or of any channel a mapped post
     * named; null when it can't be resolved or loaded.
     */
    suspend fun peekPost(chatId: Long, messageId: Long): TimelinePost? {
        val username = usernameForChatId(chatId) ?: return null
        return postLocator.peek(username, messageId)
    }

    /**
     * "Go to post" in a followed guest channel: makes sure post [seq] of [username] is
     * stored, fetching at most the one page that ends at it. See [WebPostLocator.loadAround].
     */
    suspend fun loadAround(username: String, seq: Long): AroundResult = postLocator.loadAround(username, seq)

    /** Post search inside one guest channel; see [WebChannelSearch]. */
    private val channelSearch = WebChannelSearch(
        strings = repository.strings,
        isGated = { client.isGateActive },
        fetch = { username, query, before ->
            fetchSemaphore.withPermit { client.searchChannelPage(username, query, before) }
        },
        onPage = { page -> viewReporter?.recordPage(page) },
    )

    /** One page of [username]'s posts matching [query], searched by t.me; nothing is stored. */
    suspend fun searchChannel(username: String, query: String, before: Long? = null): WebSearchResult =
        channelSearch.search(username, query, before)

    /** The handle behind a guest [chatId]: a followed channel first, then any mapped source. */
    fun usernameForChatId(chatId: Long): String? =
        channels.value.firstOrNull { WebPostAdapter.stableChatId(it.info.username) == chatId }?.info?.username
            ?: WebPostAdapter.handleForChatId(chatId)

    /**
     * Tier-3 background check of one channel for new-post notifications ([WebNotifyCheck]).
     * Deliberately narrower than a sweep's [fetchOne]:
     *  - the newest page only — no `?after=` walk and no gap back-fill. t.me/s/ sends
     *    `no-store` without validators (see [fetchNewerOnly]), so even a quiet channel costs
     *    the full newest page (~130 KB) per run, not a 304. A hole it opens is recorded
     *    ([WebRepository.saveGap]) for the next foreground sweep to close;
     *  - never waits on the rate-limit gate: with it up, the caller ends the run and tries
     *    again next period;
     *  - no view report — views count posts the reader saw, and nobody saw these.
     * Same [channelLock] and [fetchSemaphore] as every other fetch of the channel.
     */
    suspend fun fetchNewestInBackground(username: String): BackgroundFetch = channelLock(username).withLock {
        if (client.isGateActive) return@withLock BackgroundFetch.Gated
        val fetchedAtMs = System.currentTimeMillis()
        val result = fetchSemaphore.withPermit { client.fetchChannelPage(username, useCache = true) }
        when (result) {
            is FetchResult.Page -> {
                val posts = result.page.posts
                // Same degraded-parse guard as the sweep; leave the status to the sweep.
                if (posts.isEmpty()) return@withLock BackgroundFetch.Failed
                val storedMaxSeq = repository.maxSeq(username)
                captureArchiveDiff(username, posts, fetchedAtMs)
                repository.ingestPage(
                    page = result.page,
                    etag = result.etag,
                    lastModified = result.lastModified,
                    fetchedAtMs = fetchedAtMs,
                    pruneAboveNewest = result.fromNetwork,
                )
                val pageFloor = posts.minOf { it.seq }
                if (storedMaxSeq != null && pageFloor > storedMaxSeq + 1) {
                    repository.saveGap(username, WebRepository.PendingGap(pageFloor, storedMaxSeq))
                }
                lastFullFetchMs[username] = elapsedMs()
                BackgroundFetch.Fresh
            }
            FetchResult.NotModified -> {
                repository.markNotModified(username, fetchedAtMs)
                BackgroundFetch.NoChange
            }
            is FetchResult.RateLimited -> {
                recordFailure(username, result)
                BackgroundFetch.Gated
            }
            is FetchResult.NetworkError -> {
                recordFailure(username, result)
                BackgroundFetch.Offline
            }
            else -> {
                recordFailure(username, result)
                BackgroundFetch.Failed
            }
        }
    }

    /**
     * Outcome of [fetchNewestInBackground]. [Failed] is this channel's own problem (not
     * found, private, unparseable) and the run goes on; [Offline] (a connection error,
     * a 5xx, a cut-off page) and [Gated] end it.
     */
    enum class BackgroundFetch { Fresh, NoChange, Failed, Offline, Gated }

    /**
     * @param fullPageAllowed false when a sweep's full-page budget is spent ([planSweep]):
     *   the channel takes the cheap `?after=` path even past [FULL_FETCH_INTERVAL_MS], and
     *   falls back to the full page only when that path can't answer (nothing stored yet,
     *   a page that isn't one).
     */
    private suspend fun fetchOne(
        username: String,
        forceNetwork: Boolean,
        fetchedAtMs: Long,
        forceMediaRefresh: Boolean = false,
        fullPageAllowed: Boolean = true,
    ): FetchOutcome = channelLock(username).withLock {
        fetchOneLocked(username, forceNetwork, fetchedAtMs, forceMediaRefresh, fullPageAllowed)
    }

    /** Status + outcome for an answer that carries no page. Shared by both fetch paths. */
    private suspend fun recordFailure(username: String, result: FetchResult): FetchOutcome = when (result) {
        is FetchResult.RateLimited -> {
            repository.markFetchStatus(
                username = username,
                status = ChannelFetchStatus.RateLimited,
                retryAfterMs = result.retryAfterMs,
            )
            FetchOutcome.Transient
        }
        is FetchResult.NetworkError -> {
            repository.markFetchStatus(
                username = username,
                status = ChannelFetchStatus.Error,
                error = result.cause.message,
            )
            FetchOutcome.Transient
        }
        FetchResult.NotFound -> {
            repository.markFetchStatus(username, ChannelFetchStatus.NotFound, error = null)
            FetchOutcome.NoOp
        }
        FetchResult.PrivateChannel -> {
            repository.markFetchStatus(username, ChannelFetchStatus.Private)
            FetchOutcome.NoOp
        }
        FetchResult.ParseFailure -> {
            repository.markFetchStatus(
                username = username,
                status = ChannelFetchStatus.ParseFailure,
                error = "parse failed",
            )
            FetchOutcome.NoOp
        }
        // Not failures; the callers handle these before reaching here.
        is FetchResult.Page, FetchResult.NotModified -> FetchOutcome.NoOp
    }

    private suspend fun fetchOneLocked(
        username: String,
        forceNetwork: Boolean,
        fetchedAtMs: Long,
        forceMediaRefresh: Boolean,
        fullPageAllowed: Boolean = true,
    ): FetchOutcome {
        repository.markFetchStatus(username, ChannelFetchStatus.Loading)
        try {
            if (!fullPageAllowed || (!forceNetwork && !forceMediaRefresh)) {
                fetchNewerOnly(username, fetchedAtMs, ignoreFullAge = !fullPageAllowed)?.let { outcome ->
                    if (outcome != FetchOutcome.Transient) fillGap(username, fetchedAtMs)
                    return outcome
                }
            }
            val result = fetchSemaphore.withPermit {
                client.fetchChannelPage(username, useCache = !forceNetwork)
            }
            when (result) {
                is FetchResult.Page -> {
                    viewReporter?.recordPage(result.page)
                    // A page with zero posts for a channel we already hold posts for
                    // is a degraded parse (selectors silently stopped matching), not
                    // a channel that deleted its history — surface it as such instead
                    // of stamping "ok" over a feed that has stopped updating.
                    if (result.page.posts.isEmpty() && repository.hasPosts(username)) {
                        repository.markFetchStatus(
                            username = username,
                            status = ChannelFetchStatus.ParseFailure,
                            error = "parse failed",
                        )
                        return FetchOutcome.NoOp
                    }
                    val storedMaxSeq = repository.maxSeq(username)
                    captureArchiveDiff(username, result.page.posts, fetchedAtMs)
                    repository.ingestPage(
                        page = result.page,
                        etag = result.etag,
                        lastModified = result.lastModified,
                        fetchedAtMs = fetchedAtMs,
                        // Bypass the ingest fingerprint guard only when this fetch was
                        // triggered specifically to refresh media (TTL sweep or reactive
                        // stale-URL re-fetch), so a plateaued post whose CDN URL rotated
                        // still persists the fresh URL. A plain pull-to-refresh keeps the
                        // guard — see the callers in doRefresh / refetchForStalePost.
                        forceMediaRefresh = forceMediaRefresh,
                        // The newest page, fresh from the server: a stored post above it
                        // was deleted (see WebRepository.dropDeletedPosts).
                        pruneAboveNewest = result.fromNetwork,
                    )
                    // The page doesn't reach down to what was stored: record the hole
                    // (replacing an older unfinished one — the newest hole is the one
                    // the reader meets first) and start closing it.
                    val pageFloor = result.page.posts.minOfOrNull { it.seq }
                    if (storedMaxSeq != null && pageFloor != null && pageFloor > storedMaxSeq + 1) {
                        repository.saveGap(username, WebRepository.PendingGap(pageFloor, storedMaxSeq))
                    }
                    fillGap(username, fetchedAtMs)
                    lastFullFetchMs[username] = elapsedMs()
                    return FetchOutcome.Fresh
                }
                FetchResult.NotModified -> {
                    repository.markNotModified(username, fetchedAtMs)
                    return FetchOutcome.NoOp
                }
                else -> return recordFailure(username, result)
            }
        } catch (t: Throwable) {
            // Belt: an exception thrown anywhere between the Loading marker and
            // a successful when-branch would otherwise leave the row stuck at
            // Loading until the next process restart. Demote to Error so the
            // Channels tab paints a real failure chip instead of a permanent
            // spinner. We re-throw cancellation so the caller's structured
            // concurrency stays intact.
            if (t is kotlinx.coroutines.CancellationException) {
                // A cancelled fetch (sweep / scope cancelled) would otherwise leave the
                // row at Loading — a permanent spinner until the next process start's
                // clearStaleLoading. NonCancellable: we're already cancelled, so a plain
                // suspending write would throw before reaching the DB.
                withContext(NonCancellable) {
                    runCatching { repository.clearLoading(username) }
                }
                throw t
            }
            repository.markFetchStatus(
                username = username,
                status = ChannelFetchStatus.Error,
                error = t.message,
            )
            return FetchOutcome.Transient
        }
    }

    /**
     * Run [WebRepository.vacuum] at most once per [VACUUM_INTERVAL_MS]. Called after a
     * successful sweep (still under [refreshMutex], so it never races a sweep's
     * ingest). A failure is logged and retried on the next interval — maintenance
     * must never fail the refresh that triggered it.
     */
    private suspend fun maybeVacuum() {
        if (!bookmarksSynced) return
        val now = elapsedMs()
        lastVacuumAtMs?.let { if (now - it < VACUUM_INTERVAL_MS) return }
        lastVacuumAtMs = now
        try {
            reapplyBookmarks()
            val foldDone = subscriptions.isSearchTextFoldDone()
            repository.vacuum(foldSearchText = !foldDone)
            if (!foldDone) subscriptions.markSearchTextFoldDone()
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.w(TAG, "vacuum failed: ${t.message}")
        }
    }

    /**
     * Diff the freshly-fetched [freshPosts] list against the previously-stored
     * snapshot for [username] and fire archive captures for any edits before
     * the ingest overwrites them.
     *
     * Edit detection: a post whose content changed (text, media filenames, web
     * preview, or forwarded-from) triggers [captureWebVersion] with the OLD
     * snapshot. [WebPostDiff] intentionally ignores CDN URL token rotation
     * (same filename, different query-string) and view/reaction churn.
     *
     * Web-mode deletion capture is intentionally not surfaced yet: ghost-feed
     * reconstruction is wired only for the TDLib path (see
     * [ArchiveRepository.observeTdlibTombstones]); writing WEB-source DELETED
     * rows that never reach the user would just waste storage.
     *
     * All captures are fire-and-forget via [scope].launch — they must NOT block
     * the ingest path. A capture failure only means the archive misses one event;
     * the feed itself is unaffected.
     */
    private suspend fun captureArchiveDiff(
        username: String,
        freshPosts: List<WebPost>,
        fetchedAtMs: Long,
    ) {
        val archive = archiveRepository ?: return
        val chat = dev.lyo.hortay.data.archive.ChatRef.web(username)
        // Bail out before decoding the channel's stored history: with the archive
        // off (the default) or this channel excluded, the decode is pure waste on
        // every sweep. captureWebVersion re-checks the same settings at write time.
        if (!archive.capturesEditsFor(chat)) return
        val previousById = repository.readWebPostsForChannel(username, onlyIds = freshPosts.mapTo(HashSet()) { it.id })
        if (previousById.isEmpty()) return

        for (fresh in freshPosts) {
            val previous = previousById[fresh.id] ?: continue
            if (webPostDiff.detectChange(previous, fresh) != null) {
                scope.launch {
                    archive.captureWebVersion(
                        chat = chat,
                        messageKey = previous.seq.toString(),
                        previous = previous,
                        seenAtOverrideMs = fetchedAtMs,
                    )
                }
            }
        }
    }

    internal enum class FetchOutcome { Fresh, NoOp, Transient }

    /**
     * Ends a sweep's fan-out early: at the first fetch that leaves t.me's rate limit up
     * (a 429 — the gate would only hold the remaining channels until it lifts, then let
     * them all run into it again), or after [maxConsecutiveFailures] transient failures
     * in a row (a dead network: without this every subscribed channel made its connect
     * attempt, six at a time, on every tier-2 tick). Any other outcome resets the run.
     * The channels not fetched wait for the next sweep. Thread-safe: the sweep's fetches
     * record from several coroutines.
     */
    internal class SweepBrake(
        private val maxConsecutiveFailures: Int = WebFeedSource.SWEEP_MAX_CONSECUTIVE_FAILURES,
    ) {
        private val consecutiveFailures = AtomicInteger(0)

        @Volatile
        var tripped: Boolean = false
            private set

        fun record(outcome: FetchOutcome, rateLimited: Boolean) {
            if (outcome != FetchOutcome.Transient) {
                consecutiveFailures.set(0)
                return
            }
            if (rateLimited || consecutiveFailures.incrementAndGet() >= maxConsecutiveFailures) tripped = true
        }
    }

    /** One DB snapshot's worth of [posts] + [savedOnlyKeys]; see [composeFeed]. */
    internal data class FeedComposition(
        val posts: PersistentList<TimelinePost>,
        val savedOnlyKeys: PersistentSet<String>,
    )

    /**
     * One channel of a sweep ([planSweep]). [fullPage] false: the budget is spent, take the
     * `?after=` path even past the full-fetch interval. A channel that doesn't want a full
     * page anyway is planned with [fullPage] true — it goes `?after=` on its own.
     */
    internal data class SweepItem(val username: String, val fullPage: Boolean, val mediaStale: Boolean)

    /** Output of [planFirstEmitReconcile]. */
    internal data class FirstEmitReconcile(
        val subscribe: Set<String>,
        val unsubscribe: Set<String>,
        val adopt: Set<String>,
    )

    /**
     * First fetches still running for channels just added; drives [contentFetchPending].
     * Guarded by `this` so the count and the published flag can't be written out of
     * order by two completions on different threads.
     */
    private var firstFetchesInFlight = 0
    private val _contentFetchPending = MutableStateFlow(false)
    override val contentFetchPending: StateFlow<Boolean> = _contentFetchPending.asStateFlow()

    @Synchronized
    private fun trackFirstFetch(delta: Int) {
        firstFetchesInFlight += delta
        _contentFetchPending.value = firstFetchesInFlight > 0
    }

    /**
     * Convenience "subscribe and refresh" that's the common path from the
     * Add-channel screen. Idempotent: subscribing to an already-followed channel
     * still triggers a fetch (user might be expecting fresh content) but the DB
     * upsert is a no-op.
     *
     * Writes go to BOTH stores:
     *   • [repository] direct write — channel table mirrors immediately so the
     *     UI (Channels tab row, FAB collapse, feed JOIN) reflects the new
     *     subscription within one frame, no DataStore round-trip required.
     *   • [subscriptions] DataStore — the source of truth for the migration
     *     coordinator (post sign-in, the user is offered each anonymous
     *     subscription as a TDLib JoinChat candidate). Without this write,
     *     migration would silently surface zero candidates regardless of how
     *     many channels the user accumulated in guest mode.
     */
    suspend fun subscribeAndRefresh(username: String, placeholderTitle: String = username) {
        // Lower-case at the entry boundary: SQLite's PK on `channel.username` is
        // case-sensitive by default, and a duplicate subscription with mixed
        // casing (`@Durov` vs `@durov`) would surface as two rows pointing at
        // the same Telegram channel. parseUsernameFromInput normalises too, but
        // direct callers (deep-link arrivals, curated rows, future code paths)
        // might pass a raw handle — this defends the data layer regardless.
        val normalized = username.lowercase()
        // NonCancellable, mirroring [unsubscribe]: the caller is a composition scope
        // (Add-channel sheet), and leaving it between the channel-table write and the
        // DataStore write left a channel subscribed in web.db but missing from the
        // DataStore set — invisible to migration, and dropped as "removed" by the next
        // subscriptions diff. Only the persistent pair is shielded; the network fetch
        // below stays detached and cancellable.
        withContext(NonCancellable) {
            persistSubscription(normalized, placeholderTitle)
        }
        // Targeted fetch of just this one channel. Detached from the suspension
        // chain via scope.launch so the Add-Channel UI can dismiss without
        // awaiting the network round-trip — see [PostsRepository.refresh]'s
        // similar fire-and-forget rationale; the user expects "added — feed
        // updates as content lands" not a blocking spinner.
        // Counted from before the launch so the feed never sees a gap between "added"
        // and "fetching"; released on completion, which also fires when the job is
        // cancelled before it ever started.
        trackFirstFetch(+1)
        networkScope.launch {
            fetchOne(normalized, forceNetwork = true, fetchedAtMs = System.currentTimeMillis())
        }.invokeOnCompletion { trackFirstFetch(-1) }
    }

    /**
     * Bulk subscribe for the channel-list import. Persists the whole list the way
     * [subscribeAndRefresh] persists one channel — channel table first (rows show up at
     * once), [lastKnownSubscriptionsSet] pre-updated, then ONE DataStore edit — and then
     * runs ONE forced sweep instead of a [fetchOne] per channel: the sweep's
     * [fetchSemaphore] bounds the HTTP fan-out, where N detached fetches would each queue
     * on it with their own Loading row and job.
     *
     * The sweep waits for an in-flight one (`withLock`, not [doRefresh]'s `tryLock`):
     * a sweep that began before the import read its targets before the new rows existed,
     * so skipping would leave the imported channels empty until the next scheduler tick.
     */
    suspend fun subscribeAll(usernames: Collection<String>) {
        val normalized = usernames.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        if (normalized.isEmpty()) return
        // NonCancellable for the same reason as [subscribeAndRefresh]: the table and the
        // DataStore set must not be split by a cancelled caller.
        withContext(NonCancellable) {
            repository.subscribeAll(normalized.associateWith { it })
            subscriptionsMutex.withLock {
                val previous = lastKnownSubscriptionsSet
                if (previous != null) lastKnownSubscriptionsSet = previous + normalized
            }
            subscriptions.addAll(normalized)
        }
        trackFirstFetch(+1)
        networkScope.launch {
            refreshMutex.withLock { refreshLocked(force = true) }
        }.invokeOnCompletion { trackFirstFetch(-1) }
    }

    /** The persistent half of [subscribeAndRefresh]: channel table + DataStore. */
    private suspend fun persistSubscription(normalized: String, placeholderTitle: String) {
        repository.subscribe(normalized, placeholderTitle)
        // Pre-populate [lastKnownSubscriptionsSet] under the same lock that
        // [handleSubscriptionsChanged] takes BEFORE we write DataStore. Without
        // this, the imminent DataStore emission lands in handleSubscriptionsChanged
        // with the new username appearing as "added" to the diff, which kicks
        // a force-refresh of EVERY subscribed channel. The user's intent was
        // "subscribe + fetch this one channel"; the side-effect was a full
        // N-channel sweep every time a single Add-Channel sheet completed.
        // The targeted fetchOne below handles the actual content load — and
        // it's already direct against the new username, so nothing is missed.
        subscriptionsMutex.withLock {
            val previous = lastKnownSubscriptionsSet
            if (previous != null) {
                lastKnownSubscriptionsSet = previous + normalized
            }
            // previous == null: first-emit path will fan out a force refresh
            // anyway via the normal flow; pre-populating the set on cold start
            // would suppress the legitimate first-load case. Leave alone.
        }
        subscriptions.add(normalized)
    }

    /**
     * Wipe cached posts + channel payload, then trigger a forced refresh so
     * the user immediately sees fresh content instead of an empty feed
     * (cached) followed by a 5-minute scheduler tick before anything appears.
     * Subscriptions survive the wipe — they're user intent, not cache. Mirrors
     * the user expectation of a "Clear cache" button: short blank moment,
     * then the same channels re-populate.
     *
     * Wipe and refetch run under ONE hold of [refreshMutex]: `withLock` waits for an
     * in-flight sweep to finish before the wipe, so that sweep can't write its pages
     * into the freshly emptied DB, and the forced refetch can't be dropped by
     * [doRefresh]'s `tryLock` skip. The mutex isn't reentrant, hence [refreshLocked]
     * rather than [doRefresh] inside the lock.
     *
     * Runs on the feed source's own [scope]; the caller only awaits it. The caller is
     * a Settings composition scope, and leaving the screen used to cancel the refetch
     * half-way, leaving the user with the emptied feed until the next scheduler tick.
     */
    suspend fun clearCacheAndRefresh() {
        scope.launch {
            refreshMutex.withLock {
                // Now on the feed source's scope, an escaping storage error would crash
                // the process instead of failing a UI coroutine; log it and refetch
                // anyway — fresh pages over a partly cleared DB are still an improvement.
                try {
                    reapplyBookmarks()
                    repository.clearAllCache()
                } catch (t: Throwable) {
                    if (t is kotlinx.coroutines.CancellationException) throw t
                    Log.w(TAG, "clearAllCache failed: ${t.message}")
                }
                // In-memory state that described the wiped rows. lastFullFetchMs would
                // otherwise make the next fetch treat each channel as fully fetched
                // moments ago; the stale-media cooldowns would hold back repairs for
                // posts that no longer exist in their cached form.
                lastFullFetchMs.clear()
                lastSweepAttemptMs.clear()
                staleRefetchCooldown.clear()
                staleUrlCooldown.clear()
                synchronized(staleOlderPageCooldown) { staleOlderPageCooldown.clear() }
                // Tokens of the wiped pages; the refetch below brings fresh ones.
                viewReporter?.clear()
                // Reset the staleness gate so the refresh below isn't bounced by the
                // 30-second cooldown — the user just asked for fresh data.
                lastSuccessfulRefreshAtMs = null
                refreshLocked(force = true)
            }
        }.join()
    }

    companion object {
        private const val TAG = "WebFeedSource"

        /** Minimum gap between [WebRepository.vacuum] runs. */
        private const val VACUUM_INTERVAL_MS = 24L * 60 * 60 * 1000

        /**
         * The cross-mode pair of a guest channel row, or null while no fetch has read its
         * real id. `channel_id` is bare and positive; anything else is not an id.
         */
        internal fun aliasOf(entry: ChannelEntry): ChannelIdAlias? {
            val bare = entry.channelId?.takeIf { it > 0 } ?: return null
            return ChannelIdAlias(
                guestChatId = WebPostAdapter.stableChatId(entry.info.username),
                realChatId = WebPostAdapter.realChatId(bare),
            )
        }

        /** [username] is hidden under its synthetic id, or under its real id [bareChannelId]. */
        internal fun isHiddenIn(hidden: Set<Long>, username: String, bareChannelId: Long?): Boolean {
            if (hidden.isEmpty()) return false
            if (WebPostAdapter.stableChatId(username) in hidden) return true
            val bare = bareChannelId?.takeIf { it > 0 } ?: return false
            return WebPostAdapter.realChatId(bare) in hidden
        }

        /**
         * Union of the (hidden-channel-filtered) feed window and the bookmarked rows,
         * plus the keys of rows present only as bookmarks — see [savedOnlyKeys]. The
         * common case — every saved post already inside the visible feed — returns
         * the feed untouched and an empty key set; otherwise the extra saved posts are
         * appended and the list re-sorted in the feed's own order (date DESC, then seq
         * DESC). Pure for testability.
         */
        internal fun composeFeed(
            feed: PersistentList<TimelinePost>,
            saved: PersistentList<TimelinePost>,
            ignored: Set<Long>,
        ): FeedComposition {
            val visible = if (ignored.isEmpty()) feed else feed.filter { it.chatId !in ignored }.toPersistentList()
            if (saved.isEmpty()) return FeedComposition(visible, persistentSetOf())
            val inFeed = visible.mapTo(HashSet(visible.size)) { it.chatId to it.id }
            // A hidden channel's saved posts stay, as saved-only rows: the Saved tab keeps
            // them (signed-in mode does the same, `PostsRepository.mutedSavedKeys`), and every
            // feed-like consumer of [posts] drops [savedOnlyKeys].
            val extra = saved.filter { (it.chatId to it.id) !in inFeed }
            if (extra.isEmpty()) return FeedComposition(visible, persistentSetOf())
            val merged = (visible + extra)
                .sortedWith(compareByDescending<TimelinePost> { it.date }.thenByDescending { it.id })
                .toPersistentList()
            return FeedComposition(merged, extra.map { it.bookmarkKey() }.toPersistentSet())
        }

        /**
         * First-emit reconcile between the DataStore subscription set ([dataStore]) and
         * the channel table's subscribed rows ([table]). Names only in DataStore are
         * always (re)subscribed in the table. Names only in the table are adopted into
         * DataStore while [legacyAdopted] is false (the one-time upgrade pass from the
         * one-way-reconcile builds), and unsubscribed from the table afterwards (an
         * unsubscribe whose table write was lost). Pure for testability.
         */
        internal fun planFirstEmitReconcile(
            dataStore: Set<String>,
            table: Set<String>,
            legacyAdopted: Boolean,
        ): FirstEmitReconcile {
            val tableOnly = table - dataStore
            return FirstEmitReconcile(
                subscribe = dataStore - table,
                unsubscribe = if (legacyAdopted) tableOnly else emptySet(),
                adopt = if (legacyAdopted) emptySet() else tableOnly,
            )
        }

        /**
         * Order and full-page budget of one sweep.
         *
         * **Order:** channels the sweep reached longest ago (or never, this process)
         * first. The table order is alphabetical, and a sweep that stops early ([SweepBrake]
         * on a flaky network or a rate limit) used to stop at the same place every time,
         * so the end of the alphabet never refreshed. Now an unreached channel is first in
         * line next time, and a channel that keeps failing moves to the back once tried.
         *
         * **Full-page budget:** a full newest page is ~130 KB to download and a jsoup parse,
         * the `?after=` shell ~19 KB and no posts to parse when nothing is new. A channel
         * *wants* the full page on a pull-to-refresh ([force]), when its media aged past the
         * TTL, or when its last full fetch in this process is missing or older than
         * [FULL_FETCH_INTERVAL_MS] — on the first sweep after a launch that was every
         * followed channel at once: 200 channels were 26 MB and 200 parses in one go, the
         * heat and lag readers saw. At most [budget] channels get it per sweep, media-stale
         * ones first, then in the order above; the rest take the `?after=` path, so new
         * posts still arrive for every channel, and their views, reactions and media URLs
         * are refreshed by the next sweeps' budget (5-minute sweeps × 40 cover 200
         * channels inside the 30-minute interval).
         *
         * Outside the budget, always a full page: a channel never fetched, or last fetched
         * ([lastStored], persisted) more than [BUDGET_AFTER_MAX_AGE_MS] ago. `?after=` walks
         * forward from the newest stored post, oldest page first, at most
         * [NEWER_MAX_PAGES] pages — after a long absence that would fill the feed with the
         * oldest of the missed posts and leave the newest ones out until the full page.
         *
         * Two timebases: [lastFullFetch] and [lastAttempt] are this process's monotonic
         * times, compared with [elapsedMs]; [lastStored] is wall clock, compared with [nowMs].
         *
         * Pure for testability.
         */
        internal fun planSweep(
            targets: List<String>,
            staleMedia: Set<String>,
            lastFullFetch: Map<String, Long>,
            lastAttempt: Map<String, Long>,
            lastStored: Map<String, Long?>,
            nowMs: Long,
            elapsedMs: Long,
            force: Boolean,
            budget: Int = FULL_PAGES_PER_SWEEP,
        ): List<SweepItem> {
            val ordered = targets.withIndex()
                .sortedWith(compareBy({ lastAttempt[it.value] ?: Long.MIN_VALUE }, { it.index }))
                .map { it.value }
            fun wantsFull(username: String): Boolean {
                if (force || username in staleMedia) return true
                val lastFull = lastFullFetch[username] ?: return true
                return elapsedMs - lastFull >= FULL_FETCH_INTERVAL_MS
            }
            var left = budget
            val granted = HashSet<String>()
            // Media-stale channels claim the budget first: their images are the ones
            // breaking. Then everyone else who wants a full page, in sweep order.
            for (username in ordered) {
                if (left > 0 && username in staleMedia) { granted += username; left-- }
            }
            for (username in ordered) {
                if (left > 0 && username !in granted && wantsFull(username)) { granted += username; left-- }
            }
            fun needsFull(username: String): Boolean {
                val stored = lastStored[username] ?: return true
                return nowMs - stored > BUDGET_AFTER_MAX_AGE_MS
            }
            return ordered.map { username ->
                val full = username in granted || !wantsFull(username) || needsFull(username)
                SweepItem(username, fullPage = full, mediaStale = username in staleMedia)
            }
        }

        /**
         * Whether a post with [seq] lies below the channel's newest fetched page
         * ([newestPageFloor] = its smallest seq) and so needs a `?before=` fetch.
         * Unknown on either side means "assume page 1".
         */
        internal fun needsOlderPage(seq: Long?, newestPageFloor: Long?): Boolean =
            seq != null && newestPageFloor != null && seq < newestPageFloor

        /**
         * Adaptive-backoff aggregator. Three outcome buckets matter:
         *   - any [FetchOutcome.Fresh] → reset; the user wants prompt
         *     updates after silence breaks.
         *   - any [FetchOutcome.Transient] (RateLimited / NetworkError)
         *     without Fresh → leave the counter alone. A 429-burst that
         *     returned zero new content is NOT a "feed has been quiet"
         *     signal — conflating it would push the scheduler to 30-min
         *     idle intervals after a single t.me throttle blip, costing
         *     an hour of update lag for what's actually a transient
         *     network condition. Edge already told us via Retry-After
         *     when to come back; the gate in [WebTelegramClient] honours
         *     that on the next fetch.
         *   - all [FetchOutcome.NoOp] (304 / ParseFailure / NotFound /
         *     Private) → increment, this really was a quiet sweep.
         *
         * Pure function: extracted from [doRefresh] so the bucket logic
         * is testable without spinning up an HTTP / SQLite stack.
         */
        internal fun nextNoOpStreak(outcomes: List<FetchOutcome>, current: Int): Int = when {
            outcomes.any { it == FetchOutcome.Fresh } -> 0
            outcomes.any { it == FetchOutcome.Transient } -> current
            else -> current + 1
        }

        /**
         * Cap on simultaneous in-flight HTTP requests. 6 picked empirically — high
         * enough that a 200-channel sweep finishes inside a 30-second window on a
         * decent connection, low enough that we don't fingerprint as a scraper.
         * The OkHttp connection pool is sized to match (8 sockets) so we never
         * starve the limiter on TCP setup.
         */
        const val DEFAULT_CONCURRENCY = 6

        /** Transient failures in a row that end a sweep; see [SweepBrake]. */
        internal const val SWEEP_MAX_CONSECUTIVE_FAILURES = 3

        /**
         * Shortest interval between auto-refreshes triggered by foreground-resume.
         * Pull-to-refresh always bypasses this. 30 s tracks the TDLib-mode value
         * for consistency.
         */
        const val DEFAULT_STALENESS_WINDOW_MS = 30_000L

        /**
         * After this long, post media URLs are considered likely-expired (signed
         * CDN tokens rotate). Channels whose latest post is older than the TTL
         * get FORCE_NETWORK on the next sweep so we pick up fresh URLs even
         * inside the OkHttp Cache validity window.
         */
        const val DEFAULT_MEDIA_TTL_MS = 4 * 60 * 60 * 1000L // 4 hours

        /**
         * Coalescing window for the reactive stale-media re-fetch. A channel whose
         * CDN tokens just expired will surface many near-simultaneous Coil errors
         * (every visible card of that channel); one re-fetch inside this window is
         * enough to refresh them all, so repeat reports are dropped. A few minutes
         * balances "recover promptly" against "don't re-fetch on every scroll".
         */
        const val STALE_REFETCH_COOLDOWN_MS = 3 * 60 * 1000L // 3 minutes

        /**
         * Posts per t.me/s/ page. Seq gaps (deleted posts) only make a real page
         * span MORE seqs, so treating a page as covering this many is conservative.
         */
        private const val OLDER_PAGE_SPAN = 20L

        /** Older pages a sweep may fetch per channel to close a gap (~20 posts each). */
        private const val GAP_FILL_MAX_PAGES = 3

        /** A hole reaching further back than this many ids is abandoned, not walked. */
        private const val GAP_MAX_SEQ_SPAN = 400L

        /** Pages of newer posts one cheap sweep follows per channel (~20 posts each). */
        private const val NEWER_MAX_PAGES = 4

        /**
         * How long a full newest-page fetch keeps a channel on cheap newer-only sweeps;
         * also the longest stored posts go without fresh view counts and reactions
         * while the app stays open.
         */
        private const val FULL_FETCH_INTERVAL_MS = 30 * 60 * 1000L

        /** Full newest pages one sweep may fetch; the rest go `?after=`. See [planSweep]. */
        internal const val FULL_PAGES_PER_SWEEP = 40

        /**
         * Longest a channel may go unfetched and still be caught up with `?after=` when the
         * budget is spent; [NEWER_MAX_PAGES] pages (~80 posts) cover two hours of any
         * channel. See [planSweep].
         */
        internal const val BUDGET_AFTER_MAX_AGE_MS = 2 * 60 * 60 * 1000L

    }
}
