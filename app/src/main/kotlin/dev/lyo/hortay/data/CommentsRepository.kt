package dev.lyo.hortay.data

import dev.lyo.hortay.data.posts.PAGE_REPLY_NETWORK_BUDGET
import dev.lyo.hortay.data.posts.applyInteractionInfoUpdate
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import org.drinkless.tdlib.TdApi
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Live discussion-thread feed for a channel post. Emits a [ThreadState] that updates as new
 * comments arrive, reactions/views change, or messages get deleted upstream — without ever
 * requiring the consumer to refetch.
 *
 * Mapping is delegated to a shared [MessageMapper] so author / forward / reply preview
 * resolution + caches are common with [PostsRepository]. Each comment is mapped to a
 * [TimelinePost] (the same model channel posts use) — channel posts and discussion
 * comments are technically the same Telegram message kind with a small set of contextual
 * extras, and one mapper / one model means we don't duplicate content rendering, sender
 * resolution or update plumbing for what is essentially the same thing.
 *
 * Caching strategy (mirrors what TDesktop / Telegram-X do for chat re-entry):
 *   - Anchor resolution `(chatId, anchorId) → (threadChatId, rootId)` is permanent for
 *     the lifetime of the repo. The mapping doesn't change for a given post during a
 *     session, and a re-probe via [TdApi.GetMessageProperties] + [TdApi.GetMessageThread]
 *     is wasted work even when answered from the local TDLib cache.
 *   - The thread itself is shared between subscribers via [shareIn] with a 30-second
 *     `WhileSubscribed` linger. Within that window, a back-out + re-entry to the comments
 *     overlay reuses the live flow — no second history fetch, no second update fan-in,
 *     and the user sees their comment list instantly.
 *   - The cache map is bounded by an LRU of [MAX_CACHED_THREADS] entries. Without an
 *     upper bound a long session accumulates dead [SharedFlow] instances, each holding
 *     their last replayed [ThreadState] (a few KB for a busy thread). 64 covers any
 *     realistic reading session; entries past the cap drop their replay buffer the next
 *     time the map is mutated.
 */
class CommentsRepository(
    private val td: TdSender,
    private val mapper: MessageMapper,
    private val scope: CoroutineScope,
    private val res: StringResolver,
    /**
     * The single ordered archive writer shared with PostsRepository. Comment edits and
     * deletes are only enqueued here; null = no archive capture.
     */
    private val archiveRecorder: dev.lyo.hortay.data.archive.ArchiveRecorder? = null,
    /**
     * Scope of the signed-in account ([AccountSession.scope]), read per use because logout
     * replaces it. Read acks are sent from it ([viewMessages]).
     */
    private val sessionScope: () -> CoroutineScope = { scope },
) {
    // The user is reading a comments thread overlay — explicit source helps TDLib classify
    // the view (vs. plain chat history scrolling).
    private val viewAcks = ViewAckQueue(td, sessionScope) { TdApi.MessageSourceMessageThreadHistory() }

    private val unavailableMsg: String get() = res.getString(dev.lyo.hortay.R.string.comments_unavailable)


    sealed interface ThreadState {
        data object Loading : ThreadState
        /**
         * [totalCount] is the thread's full size when only part of it is loaded (guest mode
         * pages through the public widget); null means the size isn't known from the source.
         *
         * [older] says whether earlier comments than the oldest in [rows] can still be fetched
         * from this stream — a signed-in thread bootstraps only its newest [DEFAULT_LIMIT]
         * comments and pages back through [loadOlder] on demand. [OlderComments.None] means
         * [rows] reaches the start of the thread. Guest threads report this through
         * [CommentThreadSource.older] instead and leave it at None here.
         */
        data class Ready(
            val rows: ImmutableList<ThreadRow>,
            val threadChatId: Long,
            val totalCount: Int? = null,
            val older: OlderComments = OlderComments.None,
        ) : ThreadState
        data class Error(val message: String) : ThreadState
        /**
         * The thread exists but its history couldn't be fetched (network / rate limit) even
         * after retries. Distinct from [Error] (no discussion thread at all) so the screen can
         * offer a retry instead of claiming comments are off. The stream is evicted from the
         * cache when this is emitted, so the next [observeThread] call bootstraps afresh.
         */
        data object LoadFailed : ThreadState
    }

    private data class ResolvedAnchor(val threadChatId: Long, val rootId: Long)

    /**
     * Outcome of [ensureAnchor] for a `(chatId, anchorKey)` query. The negative
     * variant is just as important to cache as the positive one: a channel post
     * with no linked discussion group always answers `400 Message has no thread`,
     * and without negative caching every viewport-stable burst (debounced 700 ms)
     * + every tap-driven [observeThread] re-fired the same RPC — burning RTTs
     * for a permanently-fixed result and contributing to per-method rate limits
     * that surface as comments-load latency for *other* threads. Live logcat
     * confirmed this: same `(chatId, msgId)` queried twice in the same
     * millisecond by racing prefetch + observe paths, both unaware of each
     * other's in-flight call.
     */
    private sealed interface AnchorResolution {
        data class Resolved(val anchor: ResolvedAnchor) : AnchorResolution
        /** Server reported `Message has no thread` (or the album walk found no thread carrier). */
        data object NoThread : AnchorResolution
    }

    // Permanent for the lifetime of the repo. ~24 bytes per entry; even with
    // thousands of unique posts viewed in a session this is negligible. Both
    // positive (Resolved) and negative (NoThread) outcomes are cached so a
    // post that genuinely has no comments doesn't keep re-firing
    // GetMessageProperties + GetMessageThread on every viewport stable.
    private val resolvedAnchors = ConcurrentHashMap<Pair<Long, Long>, AnchorResolution>()

    /**
     * In-flight [ensureAnchor] requests. Concurrent callers (e.g. [prefetchThread]
     * fired by viewport-stable racing [observeThread] from a user tap) used to
     * both check `resolvedAnchors` (miss), both fire `GetMessageThread`, both
     * receive the same answer — doubling the per-method rate-limit pressure
     * for free. The second caller now awaits the first one's lookup; the entry is
     * removed once the lookup completes.
     *
     * The lookup runs as an `async` in this repository's [scope], NOT in the coroutine of
     * whichever caller happened to start it. It used to run in the first caller and hand
     * its result to the others through a CompletableDeferred: when that first caller was a
     * viewport prefetch cancelled by a scroll, every joiner (the comments screen the user
     * just opened) woke up with "no answer" and showed "Couldn't load comments / Retry"
     * although nothing had failed. A cancelled caller now only stops waiting.
     */
    private val inflightAnchors = ConcurrentHashMap<Pair<Long, Long>, Deferred<AnchorResolution?>>()

    // Anchors we already warmed in this session via [prefetchThread]. Without this
    // dedup the same thread re-runs `GetMessageThreadHistory` every time the
    // viewport stabilises around the corresponding post (debounced 700 ms); on a
    // feed where the user dwells, scrolls, returns — the same chat racks up
    // dozens of identical history requests per minute and Telegram rate-limits
    // it (live logcat caught a "[429] retry after 31" on prefetchHistory).
    // Permanent for the session (wiped by [clear] on logout): history doesn't decay
    // during a session, and a tap-driven [observeThread] still fetches fresh history if
    // the prefetched batch doesn't cover the viewport. ~16 bytes per entry, on
    // par with [resolvedAnchors].
    private val prefetchedAnchors = ConcurrentHashMap.newKeySet<Pair<Long, Long>>()

    /**
     * Optimistic reaction overrides keyed by `(threadChatId, messageId)`. Populated by
     * [applyOptimisticReaction] when the user taps a chip; consulted in [buildTree] so
     * the visible chip reflects the local guess instantly. Cleared on the next
     * authoritative `UpdateMessageInteractionInfo` for that message (see [applyUpdate])
     * — server truth always wins on reconciliation, even if our optimistic arithmetic
     * is slightly off.
     *
     * Survives the [SharingStarted.WhileSubscribed] linger so a scroll-out + scroll-in
     * inside the 30 s window picks the override back up. Cleared by [clear] on logout.
     */
    private val optimisticOverrides = ConcurrentHashMap<Pair<Long, Long>, Reactions>()

    /**
     * Side-channel that nudges the active [threadFlow] to re-emit when an override
     * lands, without going through `td.updates` (those are server-driven and would
     * mean fabricating fake `TdApi.MessageReactions` payloads — needless impedance).
     * Merged into the single-collector update fan-in inside [threadFlow] so the
     * "one writer mutates `live`" invariant still holds.
     */
    private val invalidations = MutableSharedFlow<Pair<Long, Long>>(extraBufferCapacity = 64)

    // Hint-only (see [LiveDeletion]): a burst past the buffer drops the oldest rather than
    // stalling the thread's single mutator.
    private val _liveDeletions = MutableSharedFlow<LiveDeletion>(
        extraBufferCapacity = 16,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )

    /**
     * Comments a live, permanent delete took out of an observed thread, emitted BEFORE the
     * thread re-emits without them, so the comments screen can let them dissolve.
     */
    val liveDeletions: SharedFlow<LiveDeletion> = _liveDeletions

    // Bounded LRU. accessOrder=true bumps an entry to most-recently-used on every
    // get/put; removeEldestEntry caps the size and cancels the dropped stream's
    // sharing job (see [ThreadStream]) so it can be GC'd. Synchronized at the map
    // level because LinkedHashMap is not thread-safe — the hot path inside the
    // synchronized block is a single SharedFlow construction (no IO, no suspend), so
    // contention is irrelevant in practice.
    /**
     * UMC↔UME pairing buffer for comment archive capture: the fallback content for an
     * edit when the recorder's `GetMessageLocally` read fails. A poll-vote in a comment
     * (or any non-edit content mutation) never pairs, so it never lands in the archive
     * as a phantom edit. See [dev.lyo.hortay.data.archive.PendingEditBuffer] and
     * [dev.lyo.hortay.data.archive.ArchiveRecorder].
     */
    private val pendingCommentEdits = dev.lyo.hortay.data.archive.PendingEditBuffer()

    /**
     * One cached thread stream plus the [job] its `shareIn` coroutine runs under. A
     * `WhileSubscribed` share keeps its sharing coroutine alive in [scope] for as long as
     * the scope lives — even after the entry left [streams] — so every evicted or
     * LoadFailed thread used to leak one coroutine for the rest of the process. Each
     * stream now gets its own child [job], cancelled whenever the entry is evicted
     * (LoadFailed paths, LRU overflow, [forgetThread], [clear]); cancelling it also ends a
     * still-running upstream, whose `withOpenChats` closes its chats under NonCancellable.
     * Identity matters for removal: the failure path removes `(key, thisStream)` so it can
     * never drop a NEWER stream created for the same key after a retry.
     */
    private class ThreadStream(val job: Job) {
        lateinit var flow: SharedFlow<ThreadState>

        /**
         * [loadOlder] requests for this stream, consumed by its single mutator. Conflated:
         * taps or scroll triggers landing while a page is in flight fold into one request,
         * and the mutator ignores a request unless the older end is Available or Failed.
         */
        val olderRequests = Channel<Unit>(Channel.CONFLATED)
    }

    private val streams: MutableMap<Pair<Long, Long>, ThreadStream> =
        Collections.synchronizedMap(
            object : LinkedHashMap<Pair<Long, Long>, ThreadStream>(
                /* initialCapacity */ 16,
                /* loadFactor */ 0.75f,
                /* accessOrder */ true,
            ) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<Pair<Long, Long>, ThreadStream>,
                ): Boolean = (size > MAX_CACHED_THREADS).also { evict -> if (evict) eldest.value.job.cancel() }
            },
        )

    /**
     * Background warm-up for posts lingering in the viewport. Resolves the anchor AND
     * primes TDLib's local DB with one batch of thread history, so the eventual tap hits
     * a warm cache and `GetMessageThreadHistory` in [threadFlow] returns from local
     * storage instead of paying a server round-trip. See [ChatPresence] for why we
     * scope the open/close around the fetch.
     */
    suspend fun prefetchThread(chatId: Long, candidateMessageIds: List<Long>) {
        val anchor = ensureAnchor(chatId, candidateMessageIds) ?: return
        val anchorKey = anchor.threadChatId to anchor.rootId
        // Skip if we've already warmed this exact thread in this session.
        // [Set.add] is atomic — only the first caller proceeds; concurrent
        // viewport-stable triggers for the same post are no-ops.
        if (!prefetchedAnchors.add(anchorKey)) return
        ChatPresence.withOpenChat(td, anchor.threadChatId) {
            runCatching {
                td.send(TdApi.GetMessageThreadHistory(anchor.threadChatId, anchor.rootId, 0, 0, BATCH_SIZE))
            }.warnUnlessCancelled(TAG, "prefetchHistory(${anchor.threadChatId})")
                // If we hit a transient failure (rate limit, network blip), drop
                // the dedup mark so a future viewport-stable can try again — the
                // history payload never landed, the user still benefits from a
                // retry. Permanent failures (chat deleted, unauthorised) won't
                // re-succeed either way; we accept the small cost of a single
                // retry-after-error per affected anchor.
                .onFailure { prefetchedAnchors.remove(anchorKey) }
        }
    }

    /**
     * Fire-and-forget pre-warm of a thread ahead of a navigation push
     * (tap-driven, foreground). Returns immediately — does NOT block the
     * caller.
     *
     * Kicks off [prefetchThread] in this repository's own scope: resolves
     * the anchor and primes TDLib's local DB with one batch of thread
     * history. When [CommentsScreen] mounts and [observeThread] runs its
     * bootstrap, the same `GetMessageThreadHistory` call returns from
     * local cache instead of paying a server round-trip — the screen
     * lands Ready in one frame instead of paging in.
     *
     * `prefetchThread` is self-deduping via [prefetchedAnchors] +
     * [inflightAnchors], so a viewport-stable warm-up already in flight
     * (or already completed) makes this a cheap no-op.
     *
     * Architectural contract: the push happens in parallel with this
     * prefetch, not after it. Whether a loading overlay paints on the
     * destination is the destination's own decision — driven by whether
     * thread state is still Loading when its [SCREEN_MOUNT_GRACE_MS]
     * anti-flicker grace elapses.
     */
    fun primeCommentsForOpen(post: TimelinePost) {
        val candidateIds = post.albumMessageIds.ifEmpty { listOf(post.id) }
        if (candidateIds.isEmpty()) return
        scope.launch { prefetchThread(post.chatId, candidateIds) }
    }

    /**
     * Subscribe to the live thread for the given anchor.
     *
     * First call per (chatId, anchor) runs the bootstrap (anchor resolve + history load)
     * on attach and then keeps the data fresh via the shared [TdClient.updates] stream
     * filtered to the thread's chat id. Concurrent subscribers share the same upstream
     * coroutine. Once the last subscriber detaches and the [STOP_TIMEOUT_MS] linger
     * expires, the upstream cancels and live updates stop being processed for this
     * thread — but the entry stays in the LRU with its last [ThreadState.Ready] in the
     * replay buffer, so a re-entry within the LRU window starts from the cached state.
     *
     * [candidateMessageIds] — every id worth probing. For a standalone post that's a
     * single-element list; for an album it's all sibling ids. Telegram pins the
     * discussion thread to a single album member (typically the one with the caption),
     * and [TdApi.GetMessageThread] on any other returns "Message has no thread". The key
     * uses [List.minOrNull] so the same album maps to the same SharedFlow regardless of
     * input ordering.
     */
    fun observeThread(
        chatId: Long,
        candidateMessageIds: List<Long>,
        limit: Int = DEFAULT_LIMIT,
    ): Flow<ThreadState> {
        val anchorKey = candidateMessageIds.minOrNull()
            ?: return flowOf(ThreadState.Error(unavailableMsg))
        val key = chatId to anchorKey
        return synchronized(streams) {
            streams.getOrPut(key) {
                ThreadStream(SupervisorJob(scope.coroutineContext[Job])).also { stream ->
                    stream.flow = threadFlow(chatId, candidateMessageIds, limit, streamKey = key, stream = stream)
                        .shareIn(scope + stream.job, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), replay = 1)
                }
            }.flow
        }
    }

    /**
     * Drops the cached stream and any negative thread lookup for this post, so the next
     * [observeThread] asks Telegram again. Used by the retry action when the post reports
     * comments but the lookup said it has no thread.
     */
    fun forgetThread(chatId: Long, candidateMessageIds: List<Long>) {
        val key = chatId to (candidateMessageIds.minOrNull() ?: return)
        synchronized(streams) { streams.remove(key) }?.job?.cancel()
        resolvedAnchors.remove(key, AnchorResolution.NoThread)
    }

    /**
     * Fetches ONE page of comments older than the oldest the thread holds, for a reader who
     * reached the top of what is loaded. User-driven only: never called in the background
     * and never chained here — each further page needs another call. A no-op while a page is
     * in flight, once the thread's start is loaded ([ThreadState.Ready.older] is None), or
     * when no stream for this post is live. The page goes through [TdSender] like the
     * bootstrap, so FLOOD_WAIT is gated centrally; it lands in the thread through the
     * stream's single mutator.
     */
    fun loadOlder(chatId: Long, candidateMessageIds: List<Long>) {
        val key = chatId to (candidateMessageIds.minOrNull() ?: return)
        synchronized(streams) { streams[key] }?.olderRequests?.trySend(Unit)
    }

    private fun threadFlow(
        chatId: Long,
        candidateMessageIds: List<Long>,
        limit: Int,
        streamKey: Pair<Long, Long>,
        stream: ThreadStream,
    ): Flow<ThreadState> = flow {
        val anchor = ensureAnchor(chatId, candidateMessageIds) ?: run {
            // Only a cached NoThread is an authoritative "this post has no discussion". Any
            // other null is a lookup that could not complete (rate limit, timeout, offline):
            // surfacing that as "comments are disabled" is false, and the shared replay cache
            // would keep it for the stream's lifetime — evict and report LoadFailed instead.
            if (resolvedAnchors[streamKey] is AnchorResolution.NoThread) {
                emit(ThreadState.Error(unavailableMsg))
            } else {
                synchronized(streams) { streams.remove(streamKey, stream) }
                emit(ThreadState.LoadFailed)
                // After the emit, so subscribers already hold LoadFailed in the replay.
                stream.job.cancel()
            }
            return@flow
        }

        // Open BOTH chats for the overlay's lifetime, BEFORE the first history fetch:
        //   • [anchor.threadChatId] — the discussion-thread chat. Opening it first makes
        //     TDLib stream thread updates and prioritise caching, so the cold-path
        //     `GetMessageThreadHistory` doesn't pay full server round-trip latency (the
        //     intermittent "1–3 sec Loading" the user used to see).
        //   • [chatId] — the HOST CHANNEL chat. TDLib emits `updateMessageInteractionInfo`
        //     only for OPEN chats (tdlib/td#2312). In the feed the focus-tracker holds the
        //     channel open, but it's suspended under the overlay — so without this the
        //     pinned anchor post's own reactions / views / reply count would freeze at
        //     their open-time values while the comments below update live. Routing both
        //     through one [ChatPresence.withOpenChats] keeps the multi-chat presence
        //     lifecycle centralised here (the single owner of the overlay's chat presence)
        //     rather than adding an OpenChat in CommentsScreen; both close on flow
        //     termination (back-press, STOP_TIMEOUT_MS linger) via its NonCancellable
        //     cleanup. When chatId == threadChatId the refcount folds them into one.
        ChatPresence.withOpenChats(td, anchor.threadChatId, chatId) {
            // Bootstrap is one shot: collect ALL pages first, emit Ready ONCE at the end.
            // Per-batch progressive emit looked attractive ("surface fast"), but produced
            // an inverted-feeling load order. TDLib paginates GetMessageThreadHistory
            // id-desc (newest first), and `buildTree` sorts siblings by date asc, so each
            // intermediate emit visually PREPENDED an older page above the previously-
            // visible top — read as "newest comments load, then older ones squeeze in
            // above", the opposite of a chronological reveal. The CommentsScreen's
            // `rememberDeferredLoading` 600 ms grace already gates the spinner so
            // prefetched / hot-LRU threads still feel instant; cold threads now show a
            // single Ready transition instead of a cascade of upward shifts.
            //
            // Dedup: TDLib's GetMessageThreadHistory with offset=0 is INCLUSIVE on
            // from_message_id — the first message in page N+1 is the same as the last
            // message in page N. The set tracks ids we've already added (rootId pre-seeded
            // because the channel-post mirror is filtered out everywhere) so the boundary
            // and any other coincidental repeats fold into one entry.
            coroutineScope {
                // Subscribe to TDLib updates BEFORE the bootstrap fetch. `td.updates` is a hot
                // SharedFlow with no replay: a comment / reaction / edit landing while the
                // history pages are in flight used to be dropped, because the collector only
                // attached after the bootstrap emit. `onSubscription` + await guarantees the
                // subscription is registered before the first GetMessageThreadHistory; the
                // UNLIMITED channel holds the window's events (pre-filtered to the thread chat,
                // so it stays small and never backpressures TdClient's drain) until the
                // single mutator below replays them over the bootstrapped `live` list —
                // seenIds dedups any message that also arrived in a history page.
                val subscribed = CompletableDeferred<Unit>()
                val tdlibEvents = Channel<ThreadEvent>(Channel.UNLIMITED)
                val pump = launch {
                    td.updates
                        .onSubscription { subscribed.complete(Unit) }
                        .collect { upd ->
                            if (upd.threadUpdateChatId() == anchor.threadChatId) {
                                tdlibEvents.send(ThreadEvent.Tdlib(upd))
                            }
                        }
                }
                subscribed.await()

                val live = mutableListOf<TdApi.Message>()
                val seenIds = HashSet<Long>().apply { add(anchor.rootId) }
                // mediaAlbumId of the root mirror's album when the channel post itself is an
                // album. TDLib mirrors a channel-post album into the linked discussion
                // supergroup as N messages with the same mediaAlbumId, all sharing
                // topicId=MessageTopicThread(rootId). The single-id seenIds.add(anchor.rootId)
                // above only excludes ONE of those N; the remaining (N-1) used to leak into
                // the thread as phantom "comments" (especially visible on photo-album posts).
                // We capture this album id the first time a batch contains the rootId mirror,
                // then exclude all its siblings from `live` for the rest of the session.
                // Stored in an outer-scope `var` (captured by the `collect` lambda below)
                // so live UpdateNewMessage redelivery during a reconnect is also filtered.
                var rootAlbumId = 0L
                // Paging cursor and the state of the thread's older end. The bootstrap reads
                // the newest [limit] comments; [loadOlder] continues from [fromId] one page
                // per request. Both are touched only by this coroutine (bootstrap, then the
                // single mutator below).
                var fromId = 0L
                var older = OlderComments.Available

                /**
                 * Appends one history page to [live] (album / boundary dedup included) and
                 * returns how many comments it added.
                 */
                fun ingestPage(msgs: Array<out TdApi.Message>): Int {
                    // Capture rootAlbumId lazily — once a batch contains the root mirror
                    // with a non-zero mediaAlbumId, every sibling in this page (and every
                    // sibling re-delivered later) is filtered. Scanning the whole batch
                    // first is required because GetMessageThreadHistory walks id-desc and
                    // the root mirror is the LOWEST member of its own album; siblings
                    // (higher ids) appear earlier in the batch iteration order.
                    if (rootAlbumId == 0L) {
                        msgs.firstOrNull { it.id == anchor.rootId }
                            ?.mediaAlbumId
                            ?.takeIf { it != 0L }
                            ?.let { albumId ->
                                rootAlbumId = albumId
                                // The album can straddle a page boundary: its higher-id
                                // siblings arrived on an EARLIER page, before the root mirror
                                // revealed the album id, and were appended as ordinary
                                // comments. Drop them now (they stay in seenIds, so a later
                                // re-delivery is still a no-op) or they show as phantom
                                // comments.
                                live.removeAll { it.mediaAlbumId == albumId }
                            }
                    }
                    var appended = 0
                    for (m in msgs) {
                        if (rootAlbumId != 0L && m.mediaAlbumId == rootAlbumId) {
                            // Root mirror or one of its album siblings. Track in seenIds so
                            // a later UpdateNewMessage re-deliver during a reconnect stays a
                            // silent no-op.
                            seenIds.add(m.id)
                            continue
                        }
                        if (seenIds.add(m.id)) { live += m; appended++ }
                    }
                    return appended
                }

                /**
                 * Takes one fetched page (null = every attempt failed) into [live], moves the
                 * cursor and returns the new state of the older end. A page with no new
                 * comments (only the inclusive boundary repeat) or one holding the root mirror
                 * — the oldest message of every thread — means the start is loaded.
                 */
                fun takePage(page: TdApi.Messages?): OlderComments {
                    if (page == null) return OlderComments.Failed
                    val msgs = page.messages.orEmpty()
                    if (msgs.isEmpty()) return OlderComments.None
                    val appended = ingestPage(msgs)
                    fromId = msgs.last().id
                    return if (appended == 0 || msgs.any { it.id == anchor.rootId }) {
                        OlderComments.None
                    } else {
                        OlderComments.Available
                    }
                }

                // Rows of the last emission, so a change of [older] alone re-emits the same
                // list instance instead of re-mapping the whole thread.
                var rows: ImmutableList<ThreadRow> = persistentListOf()
                // Mapped comments by id. Mapping one is several lookups, and a rebuild for a
                // single reaction used to repeat them for the whole thread. Whatever changes
                // a message in [live] must drop its entry ([forgetStale]).
                val mapped = HashMap<Long, TimelinePost>()
                // [networkReplies] only for messages new to the thread (a page, a live
                // comment); a rebuild reads quoted parents from the local store alone.
                suspend fun publish(rebuild: Boolean = true, networkReplies: Boolean = false) {
                    if (rebuild) rows = buildTree(live, anchor, mapped, networkReplies).toImmutableList()
                    emit(ThreadState.Ready(rows, anchor.threadChatId, older = older))
                }

                // A request queued by an earlier life of this stream (a reader who scrolled to
                // the top before the upstream stopped) must not fetch a page nobody asked for
                // in this one.
                while (stream.olderRequests.tryReceive().isSuccess) Unit
                while (live.size < limit && older == OlderComments.Available) {
                    val batch = fetchHistoryPage(anchor, fromId)
                    if (batch == null && live.isEmpty()) {
                        // Every attempt failed. With nothing loaded, an empty Ready would read as
                        // "no comments yet" and stick in the shared replay cache for the stream's
                        // lifetime — surface LoadFailed instead and evict the stream so a retry /
                        // re-open bootstraps afresh. With some pages loaded, show what we have
                        // (the older end then reads Failed, so the reader can retry from there).
                        synchronized(streams) { streams.remove(streamKey, stream) }
                        pump.cancel()
                        emit(ThreadState.LoadFailed)
                        // After the emit (subscribers already hold LoadFailed): stop this
                        // stream's sharing coroutine instead of leaking it in [scope].
                        stream.job.cancel()
                        return@coroutineScope
                    }
                    older = takePage(batch)
                }
                // Single Ready after the full bootstrap. Covers both the populated case and
                // the empty-thread case (nothing was added), so the overlay leaves Loading
                // exactly once with the full chronological set.
                publish(networkReplies = true)

                // Single-consumer update fan-in. The previous implementation had four
                // launchIn'd collectors all racing on the shared `live` mutable list — a plain
                // bug that just happened not to trip in practice. With one loop we mutate
                // from one coroutine: no Mutex, no surprises.
                //
                // .buffer() decouples this loop from the global TD update bus. publish
                // calls buildTree → mapper.toThreadComment, which is suspending and may issue
                // GetUser/GetChat for unseen authors. Without buffering, slow mapper calls on
                // a busy thread would backpressure TdClient's drain coroutine and stall every
                // other subscriber (PostsRepository, MediaCache, ChatFoldersRepository). The
                // capacity is generous because realistic comment-update bursts are tiny (a
                // handful of UpdateMessageInteractionInfo per second) and even an off-by-one
                // accidental flood is bounded.
                // Two event streams feed a single mutator coroutine:
                //   • TDLib updates (server-driven new messages, interaction info,
                //     content edits, deletes) — write into `live`.
                //   • Optimistic-override invalidations from [applyOptimisticReaction] —
                //     `live` is unchanged but the override map has a new entry, so we
                //     just need to re-emit so [buildTree] picks the override up.
                // Filtering invalidations by threadChatId scopes each flow to its own
                // thread so a different overlay's tap doesn't ripple here.
                //   • Older-page requests from [loadOlder] and the pages they fetched. The
                //     fetch runs in its own child coroutine so live updates keep flowing while
                //     it waits on the network; its result comes back through [olderPages] and
                //     is merged into `live` here, by the one mutator, like everything else.
                val invalidationEvents: Flow<ThreadEvent> = invalidations
                    .filter { it.first == anchor.threadChatId }
                    .map { ThreadEvent.OptimisticInvalidate }
                val olderRequestEvents: Flow<ThreadEvent> = stream.olderRequests
                    .receiveAsFlow()
                    .map { ThreadEvent.LoadOlder }
                val olderPages = Channel<ThreadEvent>(Channel.UNLIMITED)
                val events: Flow<ThreadEvent> = merge(
                    tdlibEvents.consumeAsFlow(),
                    invalidationEvents,
                    olderRequestEvents,
                    olderPages.consumeAsFlow(),
                )
                val inbox = events.buffer(capacity = UPDATE_BUFFER_CAPACITY).produceIn(this)
                for (first in inbox) {
                    var changed = false
                    var rebuild = false
                    var hasNewMessages = false
                    // Everything already queued goes into one emission: a burst that arrived
                    // while the last one was being mapped costs one rebuild, not one each.
                    var next: ThreadEvent? = first
                    var taken = 0
                    while (next != null) {
                        when (val ev = next) {
                            is ThreadEvent.Tdlib -> {
                                mapped.forgetStale(ev.update, live)
                                if (applyUpdate(ev.update, anchor, rootAlbumId, live, seenIds)) {
                                    changed = true
                                    rebuild = true
                                    if (ev.update is TdApi.UpdateNewMessage) hasNewMessages = true
                                }
                            }
                            ThreadEvent.OptimisticInvalidate -> {
                                changed = true
                                rebuild = true
                            }
                            ThreadEvent.LoadOlder ->
                                // One page in flight at most; nothing to fetch past the start.
                                if (older == OlderComments.Available || older == OlderComments.Failed) {
                                    older = OlderComments.Loading
                                    val cursor = fromId
                                    launch { olderPages.send(ThreadEvent.OlderPage(fetchHistoryPage(anchor, cursor))) }
                                    changed = true
                                }
                            is ThreadEvent.OlderPage -> {
                                older = takePage(ev.page)
                                changed = true
                                ev.page?.let { page ->
                                    rebuild = true
                                    hasNewMessages = true
                                    // Their replies may have been mapped before the parent was
                                    // on the device.
                                    mapped.forgetRepliesTo(page.messages.orEmpty().mapTo(HashSet()) { it.id }, live)
                                }
                            }
                        }
                        taken++
                        next = if (taken < UPDATE_BUFFER_CAPACITY) inbox.tryReceive().getOrNull() else null
                    }
                    if (changed) publish(rebuild, networkReplies = hasNewMessages)
                }
            }
        }
    }

    /**
     * One GetMessageThreadHistory page, retried up to [HISTORY_FETCH_ATTEMPTS] times with a
     * short linear backoff. Returns null only when every attempt failed. FLOOD_WAIT is gated
     * centrally in TdClient, so a retry never hammers a rate-limited server.
     */
    private suspend fun fetchHistoryPage(anchor: ResolvedAnchor, fromId: Long): TdApi.Messages? {
        repeat(HISTORY_FETCH_ATTEMPTS) { attempt ->
            if (attempt > 0) delay(HISTORY_RETRY_BACKOFF_MS * attempt)
            val page = runCatching {
                td.send(TdApi.GetMessageThreadHistory(anchor.threadChatId, anchor.rootId, fromId, 0, BATCH_SIZE))
            }.warnUnlessCancelled(TAG, "threadHistory(${anchor.threadChatId}, attempt=$attempt)").getOrNull()
            if (page != null) return page
        }
        return null
    }

    /**
     * Drops the mapped comments [update] makes stale: the message itself, and for a change of
     * its content the comments quoting it.
     */
    private fun MutableMap<Long, TimelinePost>.forgetStale(update: TdApi.Update, live: List<TdApi.Message>) {
        val ids = when (update) {
            is TdApi.UpdateMessageInteractionInfo -> {
                remove(update.messageId)
                return
            }
            is TdApi.UpdateMessageContent -> setOf(update.messageId)
            is TdApi.UpdateMessageEphemeralContent -> setOf(update.messageId)
            is TdApi.UpdateMessageEdited -> setOf(update.messageId)
            is TdApi.UpdateDeleteMessages -> update.messageIds.toHashSet()
            else -> return
        }
        ids.forEach { remove(it) }
        forgetRepliesTo(ids, live)
    }

    private fun MutableMap<Long, TimelinePost>.forgetRepliesTo(ids: Set<Long>, live: List<TdApi.Message>) {
        for (m in live) {
            val parent = (m.replyTo as? TdApi.MessageReplyToMessage)?.messageId ?: continue
            if (parent in ids) remove(m.id)
        }
    }

    /** Chat id of the update kinds [applyUpdate] consumes; null for every other update. */
    private fun TdApi.Update.threadUpdateChatId(): Long? = when (this) {
        is TdApi.UpdateNewMessage -> message.chatId
        is TdApi.UpdateMessageInteractionInfo -> chatId
        is TdApi.UpdateMessageContent -> chatId
        is TdApi.UpdateMessageEphemeralContent -> chatId
        is TdApi.UpdateMessageEdited -> chatId
        is TdApi.UpdateDeleteMessages -> chatId
        else -> null
    }

    private suspend fun ensureAnchor(
        chatId: Long,
        candidateMessageIds: List<Long>,
    ): ResolvedAnchor? {
        val anchorKey = candidateMessageIds.minOrNull() ?: return null
        val key = chatId to anchorKey

        // Cached result — positive or negative.
        when (val cached = resolvedAnchors[key]) {
            is AnchorResolution.Resolved -> return cached.anchor
            is AnchorResolution.NoThread -> return null
            null -> Unit
        }

        // In-flight dedup. `putIfAbsent` is the atomic "claim or join" primitive: the
        // first caller installs a lazy lookup in [scope] and starts it, a concurrent one
        // finds it and drops its own unstarted copy. Everyone — the starter included —
        // only awaits, so cancelling any caller cancels its wait, never the lookup the
        // others are waiting on (see [inflightAnchors]). The entry leaves the map when the
        // lookup completes; later callers then read the cached [resolvedAnchors] value.
        val shared = inflightAnchors[key] ?: run {
            val fresh = scope.async(start = CoroutineStart.LAZY) {
                suspendRunCatching { resolveAnchor(key, chatId, candidateMessageIds) }
                    .warnUnlessCancelled(TAG, "resolveAnchor($chatId,$anchorKey)")
                    .getOrNull()
            }
            val raced = inflightAnchors.putIfAbsent(key, fresh)
            if (raced != null) {
                fresh.cancel()
                raced
            } else {
                fresh.invokeOnCompletion { inflightAnchors.remove(key, fresh) }
                fresh.start()
                fresh
            }
        }
        val resolution = try {
            shared.await()
        } catch (ignored: CancellationException) {
            // Either we were cancelled (rethrow) or the shared lookup was — by [clear] on
            // logout — while we are still running: that is "no answer", like a transient
            // failure, not a reason to tear down the caller.
            currentCoroutineContext().ensureActive()
            null
        }
        return (resolution as? AnchorResolution.Resolved)?.anchor
    }

    /**
     * One anchor lookup for [ensureAnchor], run once per key in [scope]. Returns the
     * resolution (cached in [resolvedAnchors] when authoritative) or null when the lookup
     * could not complete (transient failure — nothing cached, the next caller asks again).
     */
    private suspend fun resolveAnchor(
        key: Pair<Long, Long>,
        chatId: Long,
        candidateMessageIds: List<Long>,
    ): AnchorResolution? {
        // Standalone post (non-album): GetMessageThread succeeds against the
        // single id directly, so we skip the GetMessageProperties probe — a
        // free saving of one JNI hop per first-time comments open. The probe
        // exists exclusively for album disambiguation: Telegram pins the
        // discussion thread to a single album member (per tdlib/td#2312, the
        // first/oldest one), and calling GetMessageThread on any other
        // sibling returns "Message has no thread".
        val anchorId = if (candidateMessageIds.size == 1) {
            candidateMessageIds.single()
        } else {
            // Album: probe candidates in ascending-id order until we find
            // the thread carrier. PostFilterStrategy already builds
            // albumMessageIds sorted ascending, so the first candidate is
            // the oldest member — which per tdlib/td#2312 is the canonical
            // thread carrier — and this loop normally exits on the first
            // iteration. The fallback walk still exists for the rare case
            // where Telegram pins the thread to a different album member.
            //
            // [allProbesAuthoritative] tracks whether every probe answered
            // definitively (success OR a permanent 400). If a transient
            // failure (network / 429 / 5xx) silenced any probe, we DO NOT
            // cache NoThread — the album might genuinely have a thread we
            // just couldn't reach. Caching here would mask comments for
            // the entire session after a single network blip.
            var allProbesAuthoritative = true
            val carrier = candidateMessageIds.firstOrNull { id ->
                val probeResult = runCatching { td.send(TdApi.GetMessageProperties(chatId, id)) }
                    .warnUnlessCancelled(TAG, "messageProperties($chatId,$id)")
                probeResult.fold(
                    onSuccess = { it.canGetMessageThread == true },
                    onFailure = { err ->
                        val code = (err as? TdClient.TdException)?.code ?: 0
                        if (code != 400) allProbesAuthoritative = false
                        false
                    },
                )
            }
            if (carrier == null) {
                if (!allProbesAuthoritative) {
                    // At least one probe was transient — leave the cache
                    // empty so the next observe gets a fresh chance.
                    return null
                }
                // Every probe answered: the album really has no thread carrier.
                resolvedAnchors[key] = AnchorResolution.NoThread
                return AnchorResolution.NoThread
            }
            carrier
        }

        val result = runCatching { td.send(TdApi.GetMessageThread(chatId, anchorId)) }
            .warnUnlessCancelled(TAG, "messageThread($chatId,$anchorId)")

        return result.fold(
            onSuccess = { info ->
                val resolution = AnchorResolution.Resolved(ResolvedAnchor(info.chatId, info.messageThreadId))
                resolvedAnchors[key] = resolution
                resolution
            },
            onFailure = { err ->
                // Discriminate permanent-NoThread (cache it) from transient
                // failures (must NOT poison the cache). The original code
                // returned null on every failure without caching, which was
                // safe but caused repeat-fires that drove rate limits; my
                // first pass cached every null which was the inverse bug —
                // a single 429 / network blip would mask the thread for the
                // rest of the session.
                //
                // Decision: cache as NoThread only for code 400 (Bad
                // Request). Per Telegram's MTProto error semantics, 400 is
                // the caller-error class — it does not transition to OK on
                // retry. The canonical answer for a channel without a
                // linked discussion group is `[400] Message has no thread`,
                // and adjacent permanent 400s ("MSG_ID_INVALID",
                // "MESSAGE_ID_INVALID", "CHANNEL_PRIVATE") are equally
                // permanent for the message lifetime. Codes 401/403/404
                // are *also* permanent but rare on this RPC; conservatively
                // we cache only 400 — false-positive caching on a rare
                // 401/403 just leaks the same retry budget the old code
                // had. 429 / 500-599 / 0 (network) — never cache.
                val code = (err as? TdClient.TdException)?.code ?: 0
                if (code == 400) {
                    resolvedAnchors[key] = AnchorResolution.NoThread
                    AnchorResolution.NoThread
                } else {
                    // Transient: don't poison the cache. Every waiter gets null
                    // for this call; the next call after this one races a fresh fetch.
                    null
                }
            },
        )
    }

    /**
     * Apply one [TdApi.Update] to the live message list. Returns true iff the list was
     * meaningfully mutated and a fresh snapshot should be emitted.
     *
     * [seenIds] is the same set the bootstrap loop uses for pagination dedup; we add to
     * it on UpdateNewMessage and remove on UpdateDeleteMessages so a re-deliver of the
     * same id (TDLib does occasionally re-emit during reconnects) is a no-op instead of
     * a duplicate row.
     */
    private fun applyUpdate(
        upd: TdApi.Update,
        anchor: ResolvedAnchor,
        rootAlbumId: Long,
        live: MutableList<TdApi.Message>,
        seenIds: HashSet<Long>,
    ): Boolean = when (upd) {
        is TdApi.UpdateNewMessage -> {
            val m = upd.message
            // Discussion supergroup hosts every thread for the channel in a single
            // chat — every channel post's comments fan out as separate threads
            // inside the same `threadChatId`. Filtering only by chatId would
            // splice a comment authored under post B into the live list of the
            // thread the user is currently reading on post A. TDLib disambiguates
            // by `Message.topicId = MessageTopicThread(messageThreadId)`, where
            // `messageThreadId` equals the discussion-side mirror id (== our
            // `anchor.rootId`). Drop everything that isn't authored under our
            // root.
            if (m.chatId != anchor.threadChatId) false
            else if (!belongsToThread(m, anchor)) false
            // Root-mirror album re-deliver during a reconnect — discard. The
            // pagination loop above already filtered the original deliveries
            // and added every member id to seenIds, but TDLib has been observed
            // to re-emit UpdateNewMessage for previously-seen messages after a
            // socket re-handshake; without the explicit mediaAlbumId match a
            // re-delivered sibling that wasn't yet in seenIds (rare race during
            // the very first batch) would still leak through.
            else if (rootAlbumId != 0L && m.mediaAlbumId == rootAlbumId) {
                seenIds.add(m.id); false
            }
            else if (!seenIds.add(m.id)) false
            else { live += m; true }
        }
        is TdApi.UpdateMessageInteractionInfo -> {
            if (upd.chatId != anchor.threadChatId) false
            else {
                val idx = live.indexOfFirst { it.id == upd.messageId }
                if (idx == -1) false
                else {
                    val incoming = upd.interactionInfo
                    // Server truth about the reactions landed — drop any optimistic
                    // override we stamped on it, and the next [buildTree] pass maps the
                    // fresh state. A `reactions = null` heartbeat carries no reaction
                    // truth, so it leaves the override (and the chips) alone.
                    if (incoming == null || incoming.reactions != null) {
                        optimisticOverrides.remove(anchor.threadChatId to upd.messageId)
                    }
                    // Null-preserving merge, not a plain assignment — see
                    // [applyInteractionInfoUpdate] and the [InteractionInfoBuffer] KDoc.
                    live[idx].interactionInfo = applyInteractionInfoUpdate(live[idx].interactionInfo, incoming)
                    true
                }
            }
        }
        is TdApi.UpdateMessageContent -> {
            if (upd.chatId != anchor.threadChatId) false
            else {
                val idx = live.indexOfFirst { it.id == upd.messageId }
                if (idx == -1) false
                else {
                    // Archive: stash new content into pairing buffer (edit fallback).
                    // Capture itself is gated on a paired UpdateMessageEdited(editDate > 0)
                    // — see PendingEditBuffer. Bare UMC (poll vote, paid reveal, live loc)
                    // is dropped on TTL expiry, never archived.
                    if (archiveRecorder?.capturesEditsFor(upd.chatId) == true) {
                        pendingCommentEdits.stash(upd.chatId, upd.messageId, upd.newContent)
                    }
                    live[idx].content = upd.newContent; true
                }
            }
        }
        // A bot showing this reader a private version of a comment, or taking it back
        // (null). Display only: the next [buildTree] pass maps it through
        // [MessageMapper.toThreadComment]. Not an edit — no editDate stamp, nothing for
        // the archive (it reads `Message.content`, which this leaves untouched).
        is TdApi.UpdateMessageEphemeralContent -> {
            if (upd.chatId != anchor.threadChatId) false
            else {
                val idx = live.indexOfFirst { it.id == upd.messageId }
                if (idx == -1) false
                else { live[idx].ephemeralContent = upd.ephemeralContent; true }
            }
        }
        is TdApi.UpdateMessageEdited -> {
            if (upd.chatId != anchor.threadChatId) false
            else {
                val idx = live.indexOfFirst { it.id == upd.messageId }
                if (idx == -1) false
                else {
                    // Stamp editDate on the live message so the comment row's
                    // "edited" affordance refreshes from the next buildTree pass.
                    if (upd.editDate > 0) {
                        live[idx].editDate = upd.editDate
                        // Archive: enqueue into the ordered recorder, which reads the
                        // edited comment locally and falls back to the paired UMC.
                        val recorder = archiveRecorder
                        if (recorder != null) {
                            val buffered = pendingCommentEdits.commitOnEdited(upd.chatId, upd.messageId)
                            recorder.recordEdit(
                                chatId = upd.chatId,
                                messageId = upd.messageId,
                                editDate = upd.editDate,
                                buffered = buffered,
                                albumKey = null,
                                // Discussion-group metadata is the channel anchor's, not the
                                // comment author's; PostsRepository populates the row.
                                channel = null,
                                isComment = true,
                            )
                        }
                        true
                    } else false
                }
            }
        }
        is TdApi.UpdateDeleteMessages -> {
            if (upd.chatId != anchor.threadChatId || !upd.isPermanent) false
            else {
                // Archive: capture comment deletions before mutating live list.
                archiveRecorder?.recordCommentDelete(upd.chatId, upd.messageIds)
                // Delete fan-in is naturally thread-safe: the only mutation is
                // `live.removeAll { it.id in ids }`, so messages from foreign
                // threads (different `messageThreadId`, same discussion chat)
                // can never be in `live` in the first place (UpdateNewMessage
                // gates them out above) and are silent no-ops here.
                val ids = upd.messageIds.toHashSet()
                if (!upd.fromCache) {
                    val removed = live.mapNotNullTo(HashSet()) { m -> m.id.takeIf { it in ids } }
                    if (removed.isNotEmpty()) _liveDeletions.tryEmit(LiveDeletion(upd.chatId, removed))
                }
                val before = live.size
                live.removeAll { it.id in ids }
                if (live.size != before) {
                    seenIds.removeAll(ids)
                    true
                } else false
            }
        }
        else -> false
    }

    /**
     * Whether [message] belongs to the thread we are currently observing.
     *
     * Canonical signal is `Message.topicId = MessageTopicThread(messageThreadId)` where
     * `messageThreadId` equals the discussion-side mirror id of the channel post — i.e.
     * our [ResolvedAnchor.rootId]. Forum supergroups carry `MessageTopicForum` instead,
     * and Telegram does not let a forum supergroup also be a channel's linked discussion
     * group, so anything that isn't a `MessageTopicThread` matching our root is foreign
     * traffic and must be rejected.
     *
     * Defensive fallback for `topicId == null`: walk the reply chain — every comment in
     * a discussion thread either replies to the mirror root directly or to another
     * comment in the same thread. If the immediate `replyTo` points at our root we
     * accept; otherwise we reject. This branch should only fire on extremely old TDLib
     * cache entries — current TDLib (any 1.8.x+) always populates `topicId` for
     * non-forum supergroup messages.
     */
    private fun belongsToThread(message: TdApi.Message, anchor: ResolvedAnchor): Boolean {
        val topic = message.topicId
        if (topic != null) {
            return (topic as? TdApi.MessageTopicThread)?.messageThreadId == anchor.rootId
        }
        val replyTo = message.replyTo as? TdApi.MessageReplyToMessage ?: return false
        return replyTo.messageId == anchor.rootId
    }

    /**
     * Apply an optimistic reaction toggle on a comment row inside this thread. The
     * caller is the UI's tap handler — it has the live [Reactions] snapshot it just
     * rendered, so it passes that as [current] and the policy here computes the
     * post-tap state without re-reading from TdApi. The override is stored
     * (key = `threadChatId, messageId`) and an invalidation nudges the active
     * thread flow to re-emit; if the flow has no current subscribers, the override
     * is picked up next time someone attaches (within the 30 s linger window) or
     * dropped on logout via [clear]. Server reconciliation in [applyUpdate]
     * removes the override the moment TDLib confirms the change.
     */
    fun applyOptimisticReaction(
        threadChatId: Long,
        messageId: Long,
        current: Reactions,
        kind: ReactionKind,
        nowChosen: Boolean,
    ) {
        val next = ReactionTogglePolicy.apply(current, kind, nowChosen)
        val key = threadChatId to messageId
        optimisticOverrides[key] = next
        invalidations.tryEmit(key)
    }

    /**
     * Drop the override for a single comment without dispatching the RPC. Called
     * from the rollback path when [ChannelActionsRepository.toggleReaction] fails;
     * the next emit reverts the chip to its pre-tap state, and any concurrent
     * `UpdateMessageInteractionInfo` the server happened to send for this
     * message in the meantime still wins because [applyUpdate] already cleared
     * the override.
     */
    fun clearOptimisticReaction(threadChatId: Long, messageId: Long) {
        val key = threadChatId to messageId
        if (optimisticOverrides.remove(key) != null) {
            invalidations.tryEmit(key)
        }
    }

    /**
     * One page of who reacted to a comment — `getMessageAddedReactions` for [messageId] in the
     * discussion chat [threadChatId], filtered to [kind] (null = every reaction), starting at
     * [offset] ("" for the first page). One RPC per call: the "who reacted" sheet asks for a page
     * when it opens and when the reader scrolls near the end, never in the background.
     *
     * Goes through [TdSender] like every other call here, so FLOOD_WAIT is handled centrally by
     * [TdClient]. Faces come from [MessageMapper.faceOf] (local `GetUser` / `GetChat`). Failures
     * are logged and returned, not surfaced to the message bus: the sheet shows its own error
     * state with Retry, like the thread's LoadFailed.
     *
     * Only meaningful when the comment's [Reactions.canGetAddedReactions] is true — channel posts
     * (anonymous reactions) never offer it.
     */
    suspend fun reactors(
        threadChatId: Long,
        messageId: Long,
        kind: ReactionKind?,
        offset: String,
    ): Result<ReactorsPage> {
        val type = kind?.let { it.toTdReactionType() ?: return Result.success(ReactorsPage(0, persistentListOf(), "")) }
        return suspendRunCatching {
            td.send(TdApi.GetMessageAddedReactions(threadChatId, messageId, type, offset, REACTORS_PAGE_SIZE))
        }
            .warnUnlessCancelled(TAG, "reactors($threadChatId, $messageId)")
            .map { added ->
                val page = MessageContentMapper.mapAddedReactions(added)
                page.copy(reactors = page.reactors.map { it.copy(face = mapper.faceOf(it.sender)) }.toImmutableList())
            }
    }

    /**
     * Whether comments in the discussion chat [threadChatId] can be reported — the chat's
     * `canBeReported`, the same flag a channel post's Report action reads (see
     * [MessageMapper]). `GetChat` is answered from TDLib's local cache, so this costs no
     * request; asked once per open thread by the comments screen.
     */
    suspend fun canReportThreadChat(threadChatId: Long): Boolean =
        suspendRunCatching { td.send(TdApi.GetChat(threadChatId)).canBeReported }
            .warnUnlessCancelled(TAG, "canReportThreadChat($threadChatId)")
            .getOrDefault(false)

    private sealed interface ThreadEvent {
        data class Tdlib(val update: TdApi.Update) : ThreadEvent
        data object OptimisticInvalidate : ThreadEvent
        /** The reader asked for the page before the oldest loaded comment ([loadOlder]). */
        data object LoadOlder : ThreadEvent
        /** The page a [LoadOlder] fetched; null when every attempt failed. */
        class OlderPage(val page: TdApi.Messages?) : ThreadEvent
    }

    /**
     * Acks comments the reader has seen. The overlay holds the thread chat open
     * ([observeThread]), so this normally goes out with `force_read = false`; only an ack that
     * waited out a FLOOD_WAIT past the overlay's close needs the closed-chat path. Never
     * called for a prefetch, which nobody has looked at.
     */
    suspend fun viewMessages(threadChatId: Long, messageIds: List<Long>) = viewAcks.ack(threadChatId, messageIds)

    private suspend fun buildTree(
        messages: List<TdApi.Message>,
        anchor: ResolvedAnchor,
        mapped: MutableMap<Long, TimelinePost>,
        networkReplies: Boolean,
    ): List<ThreadRow> {
        if (messages.isEmpty()) return emptyList()
        val rootMessageId = anchor.rootId

        // Map every message via the shared mapper FIRST — same caching layer as channel
        // posts, so users that already appeared in the feed don't trigger a fresh GetUser.
        // After mapping, splice in any optimistic reaction override the user just stamped.
        // The override map is consulted (not the message's TdApi reactions) when present so
        // the chip flips instantly on tap and stays flipped until the server's
        // `UpdateMessageInteractionInfo` clears the override.
        // It stays out of [mapped], which holds only what TDLib said.
        val replyBudget = ReplyNetworkBudget(PAGE_REPLY_NETWORK_BUDGET)
        val mappedPosts: List<TimelinePost> = messages.map { msg ->
            val base = mapped.getOrPut(msg.id) { mapper.toThreadComment(msg, networkReplies, replyBudget) }
            val override = optimisticOverrides[anchor.threadChatId to msg.id]
            if (override != null) base.copy(reactions = override) else base
        }

        // Merge album members posted AS COMMENTS via the same helper the feed uses —
        // a user/admin posting an album in the discussion thread produces N
        // TdApi.Messages with the same mediaAlbumId, each mapping to a 1-item
        // PhotoAlbum. Without merging the thread used to render those as N stacked
        // single-photo bubbles, with caption + reactions on only the first member
        // (tdlib/td#2312 — interactionInfo only on the first album id).
        // Standalones (mediaAlbumId == 0) pass through unchanged.
        val merged: List<TimelinePost> = PostFilterStrategy.mergeAlbums(mappedPosts)

        // After merge, the canonical anchor of a multi-member album is the lowest-id
        // member; other member ids no longer appear in `merged`. A reply pointing at
        // a mid-album member id (Telegram-UX reroutes "reply" to the canonical
        // member, but the server-side API accepts any sibling) would fall out of the
        // parent-lookup and collapse to depth 0. Redirect every member id to its
        // canonical merged-anchor id.
        val redirect: Map<Long, Long> = buildMap {
            for (p in merged) {
                if (p.albumMessageIds.isNotEmpty()) {
                    for (memberId in p.albumMessageIds) put(memberId, p.id)
                } else {
                    put(p.id, p.id)
                }
            }
        }

        // Group by parent. The conversation root (the channel-post mirror) becomes the
        // virtual depth-0 parent; ids that no longer exist in the thread (deleted /
        // out-of-window) collapse under it too.
        return buildThreadRows(merged, rootMessageId, MAX_DEPTH, redirect)
    }

    /**
     * Drop the per-account anchor cache + cached SharedFlow streams. Called
     * from [AppGraph] on logout so a thread anchor resolved for account A
     * (which lives forever for the repo's lifetime to skip
     * GetMessageProperties + GetMessageThread on subsequent opens) can't be
     * served to account B's UI.
     *
     * Every cached stream's sharing job is cancelled, so account A's upstreams
     * stop (closing their chats) instead of lingering for [STOP_TIMEOUT_MS] or,
     * once evicted, for the life of the process. Sign-in to a new account starts
     * every thread fresh.
     */
    fun clear() {
        resolvedAnchors.clear()
        // Cancel account A's in-flight anchor lookups (their waiters wake with "no
        // resolution") and drop the entries, so account B never awaits (and caches) a
        // resolution fetched under the previous session. Prefetch dedup keys are per-session
        // too: left in place they silently suppressed account B's warm-up for any matching
        // (chat, message) pair.
        inflightAnchors.values.forEach { it.cancel() }
        inflightAnchors.clear()
        prefetchedAnchors.clear()
        optimisticOverrides.clear()
        pendingCommentEdits.clear()
        synchronized(streams) {
            streams.values.forEach { it.job.cancel() }
            streams.clear()
        }
    }

    private companion object {
        const val TAG = "CommentsRepository"
        const val MAX_DEPTH = 3
        const val BATCH_SIZE = 50
        // Rows per "who reacted" page (TDLib caps getMessageAddedReactions at 100).
        const val REACTORS_PAGE_SIZE = 50
        const val DEFAULT_LIMIT = 200
        const val STOP_TIMEOUT_MS = 30_000L
        // Hand-picked: typical reading session opens 10–20 unique threads. 64 leaves
        // slack so the LRU only kicks in for power-users; smaller and the cache thrashes.
        const val MAX_CACHED_THREADS = 64
        // Per-thread buffer between the global TD update bus and our slow collect-block.
        // 256 absorbs realistic update bursts (interaction-info storms on a viral thread,
        // brief reconnects re-emitting catch-ups) without ever pinging the upstream.
        // SUSPEND on overflow is intentional — comment updates are not droppable, and a
        // legitimate flood that fills 256 slots already means user-visible jank in the
        // tree render, which the buffer can't mask anyway.
        const val UPDATE_BUFFER_CAPACITY = 256
        // Bootstrap history page retries before the thread surfaces LoadFailed.
        const val HISTORY_FETCH_ATTEMPTS = 3
        const val HISTORY_RETRY_BACKOFF_MS = 750L
    }
}
