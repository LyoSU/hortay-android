package dev.lyo.hortay.data.posts

import android.util.Log
import dev.lyo.hortay.data.ChatPresence
import dev.lyo.hortay.data.ColdStartBackfillStore
import dev.lyo.hortay.data.ConnectionStatus
import dev.lyo.hortay.data.FeedSource
import dev.lyo.hortay.data.HistoryRequestWindow
import dev.lyo.hortay.data.IgnoredChannelsStore
import dev.lyo.hortay.data.ChatRegistry
import dev.lyo.hortay.data.EphemeralContent
import dev.lyo.hortay.data.MessageContentMapper
import dev.lyo.hortay.data.MessageMapper
import dev.lyo.hortay.data.InlineKeyboardMapper
import dev.lyo.hortay.data.PeerNameColor
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.ReplyNetworkBudget
import dev.lyo.hortay.data.markOpened
import dev.lyo.hortay.data.FormattedText
import dev.lyo.hortay.data.PostFilterStrategy
import dev.lyo.hortay.data.rich.RichPlainText
import dev.lyo.hortay.data.rich.toRichDocument
import dev.lyo.hortay.data.ReactionKind
import dev.lyo.hortay.data.PollVotePolicy
import dev.lyo.hortay.data.ReactionTogglePolicy
import dev.lyo.hortay.data.Reactions
import dev.lyo.hortay.data.StringResolver
import dev.lyo.hortay.data.TdClient
import dev.lyo.hortay.data.TdSender
import dev.lyo.hortay.data.PinnedPreview
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.TimelineSnapshotStore
import dev.lyo.hortay.data.discover.isChannelMember
import dev.lyo.hortay.data.UserMessageBus
import dev.lyo.hortay.data.ViewAckQueue
import dev.lyo.hortay.data.bookmarkKey
import dev.lyo.hortay.data.archive.ArchiveRepository
import dev.lyo.hortay.data.archive.ArchiveRecorder
import dev.lyo.hortay.data.archive.ChatRef
import dev.lyo.hortay.data.archive.PendingEditBuffer
import dev.lyo.hortay.data.archive.TombstoneRecord
import dev.lyo.hortay.data.surfaceTo
import dev.lyo.hortay.data.stories.mergeStoryPool
import dev.lyo.hortay.data.suspendRunCatching
import dev.lyo.hortay.data.warnUnlessCancelled
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.mutate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.drinkless.tdlib.TdApi
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Twitter-style chronological feed merged from every channel chat the user follows.
 *
 * Event-driven ingest (cold-start AND steady-state). [triggerInitialSync], called
 * once per session from [dev.lyo.hortay.AppGraph] when `auth.Ready` first lands,
 * drains [TdApi.LoadChats] for `ChatListMain` + `ChatListArchive`. That drain is a
 * trigger, not a fetch — TDLib responds by emitting `UpdateNewChat`,
 * `UpdateChatLastMessage`, `UpdateChatAddedToList` for every chat in the lists.
 * Our listeners catch those, route messages through [ingest], and populate
 * `_mainChatIds` / `_archivedChatIds` along the way. No `GetChats` round-trip,
 * no per-channel `chat.lastMessage` harvest pass, no 2 s "wait for the chat
 * cache" timeout — the pattern td_api.tl prescribes: `loadChats` "loaded chats and
 * their positions in the chat list will be sent through updates", while `getChats` is
 * "for informational purposes only. Use loadChats and updates processing instead".
 *
 * On-demand paths (untouched by [triggerInitialSync]):
 *   • [loadChannelHistory] — when the user opens a single-channel filter.
 *   • [loadOlder] — when the user scrolls past the head of one channel.
 *   • [loadHistoryAround] — when a deep link lands on an older post.
 *
 * Race-buffer: an `UpdateChatLastMessage` that arrives before its matching
 * `UpdateNewChat` is stashed in [pendingLastMessages] and flushed in
 * [handleNewChat]. The previous shape dropped these and relied on the harvest
 * to recover; with the harvest gone, the buffer closes the window deterministically.
 *
 * Concurrency: [refreshMutex] serialises the batch refresh paths (initial sync,
 * pull-to-refresh, snapshot restore) against [clear]. Live update ingest runs
 * OUTSIDE this mutex via the CAS-loop semantics of [MutableStateFlow.update].
 *
 * Storage: the live feed is held in a [PersistentList]. The hot path
 * (UpdateMessageInteractionInfo) fires dozens of times per second on busy news days, and
 * a plain `List` makes us copy the whole 1000-entry feed on every event. PersistentList's
 * structural sharing turns the per-event mutation into O(log N) — a few KB of allocation
 * instead of ~50KB.
 *
 * File organisation. The class lives here; orthogonal helpers split out to keep this
 * file focused on the mutable-state surface:
 *   • [applyChatTitleToFeed] / [applyChatPhotoToFeed] in `ChannelMetadataSync.kt`
 *     own the per-row decision logic for `UpdateChatTitle` / `UpdateChatPhoto`
 *     (channel-as-sender vs personal-author split).
 *   • [foldRawIntoCurrent] in `SnapshotRestorer.kt` holds the canonical raw →
 *     feed fold (partial-album guard). Unit-tested in isolation.
 *   • [AlbumCoalescer] in `AlbumCoalescer.kt` recovers missing album members (offline
 *     id-stride lookup on cold start, surround `GetChatHistory` on demand).
 *   • [InteractionInfoBuffer] / [applyInteractionInfo] in `InteractionInfoBuffer.kt`
 *     coalesce live view / reaction / comment counters and apply a window in one pass.
 *   • Read-only channel lookups (subscriber count, title, avatar, handle / chat-id
 *     resolution, share links) live in [dev.lyo.hortay.data.ChannelDirectory]; chat /
 *     supergroup metadata in [ChatRegistry].
 */
class PostsRepository(
    private val td: TdSender,
    private val mapper: MessageMapper,
    /** Session entity mirror; this repository is the writer of its chat entries. */
    private val registry: ChatRegistry,
    private val scope: CoroutineScope,
    private val userMessages: UserMessageBus,
    private val connection: kotlinx.coroutines.flow.StateFlow<ConnectionStatus>,
    private val snapshotStore: TimelineSnapshotStore,
    private val foreground: kotlinx.coroutines.flow.StateFlow<Boolean>,
    private val res: StringResolver,
    /**
     * Channels the user has hidden from the merged feed. Optional so tests +
     * historical call sites that don't care about the filter can keep
     * constructing a repository without wiring a DataStore. When null, the
     * filter is a no-op and [subscribedPosts] behaves identically to the
     * pre-feature implementation.
     */
    private val ignoredChannels: IgnoredChannelsStore? = null,
    /** Muted words for the merged feed; same read-side contract as [ignoredChannels]. */
    private val mutedWords: dev.lyo.hortay.data.MutedWordsStore? = null,
    /**
     * Bookmark keys (`BookmarkStore.bookmarks`). A saved post survives the word filter
     * so it stays in the Saved tab — see [mutedSavedKeys]. Null = nothing is saved.
     */
    private val savedKeys: Flow<Set<String>>? = null,
    /**
     * One-shot persisted flag for the first-sign-in history backfill (see
     * [runFirstSignInBackfill]). Optional for the same test-constructor
     * reason as [ignoredChannels]; when null, the backfill becomes a no-op.
     */
    private val coldStartBackfill: ColdStartBackfillStore? = null,
    /**
     * Archive capture sink AND the live archive-enabled gate. Optional so tests +
     * historical call sites that don't wire the archive feature keep constructing a
     * repository without it. When null, capture calls are no-ops and [handleDeleted]
     * falls back to the pre-feature remove-on-delete behaviour; when present and
     * [ArchiveRepository.keepsDeletionsFor] the chat (archive on, Deletions capture on,
     * chat not excluded), [handleDeleted] marks posts as [TimelinePost.isDeleted] instead
     * so a tombstone surfaces in the feed.
     */
    private val archiveRepository: ArchiveRepository? = null,
    /**
     * The single ordered archive writer ([ArchiveRecorder]): baseline / reconcile on
     * ingest, edits, deletes. Handlers only enqueue into it; media copies and TDLib reads
     * for the archive happen inside its consumer. Null = no capture (tests, call sites
     * without the archive feature); [archiveRepository] stays the read side.
     */
    private val archiveRecorder: ArchiveRecorder? = null,
    /**
     * Account-wide count of networked `GetChatHistory` calls ([TdClient.historyWindow] in
     * production, which records every caller). [runFirstSignInBackfill] waits below
     * [BACKFILL_WINDOW_CEILING] on it. The default is a private, never-recorded window, so
     * tests and call sites that don't wire it keep the backfill's unconditional pace.
     */
    private val historyWindow: HistoryRequestWindow = HistoryRequestWindow(),
    /**
     * Public channels the account reads WITHOUT joining
     * ([dev.lyo.hortay.data.subscriptions.FollowedChannelsStore.ids]). [subscribedPosts]
     * admits their posts next to the joined channels'. Defaults keep tests and call sites
     * without the feature unchanged. See ARCHITECTURE.md → "Read without joining".
     */
    private val followedChatIds: StateFlow<Set<Long>> = MutableStateFlow(emptySet()),
    /**
     * The followed channels' LOCAL read cursors
     * ([dev.lyo.hortay.data.subscriptions.FollowedChannelsStore.readCursors]). Telegram has
     * no read state for a chat the account is not in, so these are max-merged into
     * [chatReadCursors] — the one cursor map the UI reads.
     */
    private val followedReadCursors: Flow<Map<Long, Long>> = flowOf(emptyMap()),
    /**
     * Sink for a read position the user reached in a followed channel ([viewMessages],
     * [markChannelsRead]) — persists it in the store. Called with a positive id only.
     */
    private val onFollowedRead: (chatId: Long, messageId: Long) -> Unit = { _, _ -> },
    /**
     * Scope of the signed-in account ([dev.lyo.hortay.data.AccountSession.scope]), read per
     * use because logout replaces it. Read acks are sent from it ([viewMessages]).
     */
    private val sessionScope: () -> CoroutineScope = { scope },
    /** Timebase of the cooldowns and the delete ledger: monotonic, a wall clock can be set back. */
    private val nowMs: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) : FeedSource {
    // ChatHistory: the user is reading the channel feed (merged global view or
    // single-channel filter). Both look like history scrolling to TDLib.
    private val viewAcks = ViewAckQueue(td, sessionScope) { TdApi.MessageSourceChatHistory() }

    /**
     * Serialises the *batch* refresh paths (cold-start fan-out, pull-to-refresh,
     * snapshot restore) against each other and against [clear]. Only the
     * read-side ingest path (live TDLib updates: `UpdateNewMessage`,
     * `UpdateMessageInteractionInfo`, `UpdateMessageContent`, `UpdateDeleteMessages`,
     * `UpdateChatPhoto`, `UpdateChatTitle`, the optimistic-reaction overlay, etc.)
     * runs OUTSIDE this mutex and relies on the CAS-loop semantics of
     * [MutableStateFlow.update] for atomicity.
     *
     * **CAS-loop invariant (load-bearing — do not "fix" with a mutex):**
     * Every lambda passed to `_posts.update { current -> ... }` MUST be a pure
     * function of `current`. No side-effects outside the closure; no reads of
     * unrelated mutable state whose change between retry attempts could shift
     * the computed result. CAS-loop re-runs the lambda on a fresh snapshot when
     * a concurrent writer wins the race — so the second writer naturally sees
     * (and preserves) the first writer's mutation. Wrapping the read-side path
     * in [refreshMutex] would serialise every TDLib update into the refresh
     * critical section, blocking the user-facing feed for ~hundreds of ms during
     * cold-start RPC storms. The non-mutex design is intentional.
     */
    private val refreshMutex = Mutex()

    /** The chat-list drain [runTriggerInitialSync] is awaiting under [refreshMutex], if any. */
    @Volatile
    private var activeChatListDrain: Job? = null

    /**
     * [clear] calls announced but not finished. [runTriggerInitialSync] takes
     * [refreshMutex] and returns without draining while it is non-zero and a clear was
     * announced after the sync was issued ([clearsAnnounced]): the mutex is fair,
     * so a refresh queued before a clear gets the lock first, and the drain it started was
     * one [clear]'s single cancel of [activeChatListDrain] could no longer reach — logout
     * cleanup then waited out the whole FLOOD_WAIT sanction behind it.
     */
    private val pendingClears = java.util.concurrent.atomic.AtomicInteger(0)

    /**
     * Every [clear] ever announced, bumped together with [pendingClears]. A sync captures it
     * before queuing on [refreshMutex] and stands down only when a clear was announced
     * AFTER that capture and is still pending — i.e. the clear is wiping the session the
     * sync was issued for. A sync for the NEXT session (issued after the clear started,
     * e.g. the next account's Ready once `LogoutBarrier`'s cap ran out while the clear still
     * waited for the mutex) captured the bumped value and drains; standing it down too left
     * the new account's feed empty.
     */
    private val clearsAnnounced = AtomicLong(0L)

    /**
     * Chat / supergroup metadata lives in [registry] ([ChatRegistry]). This class writes
     * its chat entries: [handleNewChat] remembers the chat before flushing
     * [pendingLastMessages] — the `UpdateChatLastMessage` race gate below reads
     * "chat known?" from the same map, so the write must happen in this coroutine — and
     * [handleChatTitle] / [handleChatPhoto] evict. Synchronous reads skip the JNI hop that
     * would contend with user-driven RPCs during scroll.
     */

    // Stamped on successful triggerInitialSync completion. refreshIfStale uses it to
    // skip re-running LoadChats when the previous drain is still warm. With the new
    // event-driven shape, "refresh" is just LoadChats — TDLib emits the updates and
    // our listeners stream them in.
    @Volatile
    private var lastRefreshAtMs: Long? = null

    /**
     * Buffers an [TdApi.UpdateChatLastMessage] that arrived BEFORE the matching
     * [TdApi.UpdateNewChat] registered the chat in [registry]. The previous shape dropped these
     * outright (to avoid a [TdApi.GetChat] × N fan-out storm on cold-start);
     * with the harvest gone, a drop here is a permanent miss for that message.
     *
     * Buffer cost: at most ~hundreds of entries (one per subscribed chat) during
     * the first cold-start tick; flushed and emptied as [TdApi.UpdateNewChat]
     * arrivals register the chat. Bounded by the chat list size — no eviction
     * needed.
     */
    private val pendingLastMessages = ConcurrentHashMap<Long, TdApi.Message>()

    /**
     * Freshest known `ChatListMain` order per chat — the ranking [runFirstSignInBackfill]
     * picks its top-K by. The chat POJO cached at UpdateNewChat is NOT a usable source:
     * at first auth its `positions` are usually empty and later moves arrive only as
     * `UpdateChatPosition` / `UpdateChatLastMessage.positions`, which never touch the
     * cached object — so sorting on it gave an arbitrary top-K. Fed from all three
     * updates; an order of 0 means "not in Main" and is stored as such. Session state:
     * wiped in [clear].
     */
    private val mainListOrder = ConcurrentHashMap<Long, Long>()

    /**
     * Newest known last-message date (unix seconds) per chat, from UpdateNewChat and
     * UpdateChatLastMessage. The backfill's fallback rank when [mainListOrder] has no
     * non-zero order for a chat yet. Session state: wiped in [clear].
     */
    private val lastMessageDateSec = ConcurrentHashMap<Long, Int>()

    private fun recordMainOrder(chatId: Long, positions: Array<TdApi.ChatPosition>?) {
        val main = positions?.firstOrNull { it.list is TdApi.ChatListMain } ?: return
        mainListOrder[chatId] = main.order
    }

    private fun recordLastMessageDate(chatId: Long, message: TdApi.Message?) {
        val date = message?.date ?: return
        lastMessageDateSec.merge(chatId, date) { a, b -> maxOf(a, b) }
    }

    /**
     * Backfill rank for [chatId]: the live `ChatListMain` order, else the last-message
     * date shifted into the order's high 32 bits. TDLib derives an unpinned chat's order
     * from its last message date in exactly those bits, so the fallback ranks comparably
     * against chats whose real order is known.
     */
    private fun backfillRank(chatId: Long): Long {
        val order = mainListOrder[chatId] ?: 0L
        if (order != 0L) return order
        return (lastMessageDateSec[chatId] ?: 0).toLong() shl 32
    }

    /**
     * Flips to `true` when [triggerInitialSync]'s [TdApi.LoadChats] drain
     * completes (TDLib emits 404 = "no more chats to load"). At that point
     * [_mainChatIds] / [_archivedChatIds] are populated to "complete enough"
     * — every subscribed chat for which `LoadChats(Main)` and
     * `LoadChats(Archive)` resolved positions emitted an
     * `UpdateChatAddedToList`, which our listener fed into the sets. From
     * this edge on, [ingest] filters strictly; before it, we accept all to
     * avoid dropping live arrivals whose `UpdateChatAddedToList` is still
     * in flight.
     *
     * Reset to `false` on [clear] so a fresh login starts a fresh sync
     * window.
     */
    private val _initialSyncDone = MutableStateFlow(false)

    // Internally `_initialSyncDone` gates ingest's onlyLocal decision; externally it is
    // the cold-start "cursors have landed" signal TimelineScreen's boundary picker waits on.
    override val initialSyncDone: StateFlow<Boolean> = _initialSyncDone.asStateFlow()

    // Album coalescing: TDLib emits one UpdateNewMessage per album member with no
    // "album complete" signal — confirmed upstream by tdlib/td#1482 (closed 2021
    // with "use a timeout"); td_api.tl's `media_album_id` only groups members and
    // carries no member count. The wire-level gap is permanent, so we treat album reassembly
    // as a layered defence with three independent rescue paths, each addressing a
    // different timing window:
    //
    //   1. `albumBuffers` + `albumDebounce` (this pair) — silence-based debounce
    //      on the live `UpdateNewMessage` burst. Members arriving within
    //      [ALBUM_DEBOUNCE_MS] of each other flush as one group. Cheap; first line.
    //   2. [AlbumCoalescer] — sibling recovery on every path that maps raw messages.
    //      OFFLINE (id-stride `GetMessageLocally`) on feed ingest, restores, the
    //      followed refresh and search; the networked surround `GetChatHistory` only on
    //      the user-driven one-chat paths (channel open, paging, deep load) and, BUDGETED
    //      ([SEARCH_ALBUM_NETWORK_BUDGET], [ALBUM_COMPLETION_WINDOW_CEILING]), for the top
    //      in-channel search hits. A networked coalesce on ingest / search sent one
    //      GetChatHistory per album — catch-up bursts and photo-channel queries earned an
    //      account-wide FLOOD_WAIT.
    //   3. [requestAlbumRepair] — Layer-2 visibility repair: a throttled,
    //      network-backed re-fetch of an album card when it becomes focused, for a
    //      single-member card or one [albumMayBeIncomplete] flags (fewer than 10 members
    //      and not proven complete when it entered the pool through a lead — see
    //      [albumVerdicts]). The persisted snapshot is NO LONGER a membership
    //      source — it is a cold-paint fallback only ([mergeSnapshotIntoFeed]);
    //      [preserveDegradedAlbumSiblings] merely keeps a background save from
    //      shrinking that fallback below last-known-good.
    //
    // Removing any one of these reopens a corresponding CHANGELOG bug: "1 photo
    // → 2 photos → ..." flicker (layer 1), partial album on PTR or deep-load
    // (layer 2), "5-photo album restore on relaunch" / "Snapshot preserves saved
    // album siblings" / "Editing an album caption no longer collapses" (layer 3).
    private val albumBuffers = ConcurrentHashMap<Pair<Long, Long>, AlbumBuffer>()
    private val albumDebounce = ConcurrentHashMap<Pair<Long, Long>, Job>()

    /**
     * Members of one album collected by the live debounce. [fromNewMessage] is set once any
     * member arrived as `UpdateNewMessage` (TDLib delivers every new channel message that
     * way, catch-up included, all members within milliseconds); a buffer fed only by
     * `UpdateChatLastMessage` echoes is a lead — a last message that changed without a new
     * message (the newest post deleted, a gap TDLib skipped) — and is judged like one.
     */
    private class AlbumBuffer {
        val members = mutableListOf<TdApi.Message>()
        var fromNewMessage = false
    }

    // Layer-2 album repair queue. Single-consumer Channel reducer (same idiom as
    // MediaCache.fileEvents): one repair dispatched per ALBUM_REPAIR_THROTTLE_MS, so a
    // fast fling over many degraded cards can't storm GetChatHistory. The queued-set
    // dedupes by (chatId, mediaAlbumId) so a card scrolling in/out/in enqueues once.
    // [AlbumRepairRequest] lives at file scope (below the class) per convention.
    private val albumRepairRequests = Channel<AlbumRepairRequest>(Channel.UNLIMITED)
    private val albumRepairQueued = ConcurrentHashMap.newKeySet<Pair<Long, Long>>()

    /**
     * Session verdicts on album completeness, keyed (chatId, mediaAlbumId); drives the
     * widened Layer-2 trigger ([albumMayBeIncomplete]). Absent = no opinion (a live burst,
     * a channel page loaded over the network, a card that never needed one), which keeps
     * the original single-member trigger only.
     *
     * Written when an album enters the pool through a LEAD — the cold-start `lastMessage`,
     * an echo-only `UpdateChatLastMessage`, snapshot restore, the followed restore / refresh,
     * the backfill — from the offline [AlbumCoalescer.coalesceWithProof] verdict, and by the
     * repair. [AlbumVerdict.Verified] is final for the session (a later lead never
     * re-flags it), so a verified album is not re-fetched on every focus.
     *
     * Live `UpdateNewMessage` bursts are deliberately NOT judged: the newest album of a
     * channel can never have a known upper neighbour, so every fresh album would read as
     * possibly partial and cost a GetChatHistory when looked at; TDLib delivers all members
     * of a new album in one burst, and a burst split by the debounce folds in its second
     * flush.
     *
     * Bounded LRU ([ALBUM_VERDICTS_MAX], access order): an evicted flag only drops the
     * widened trigger for that album. Guarded by its own monitor; never read inside a
     * `_posts.update` lambda. Wiped in [clear].
     */
    private val albumVerdicts = object : LinkedHashMap<Pair<Long, Long>, AlbumVerdict>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<Long, Long>, AlbumVerdict>?): Boolean =
            size > ALBUM_VERDICTS_MAX
    }

    /**
     * Newest message id known per chat: set from `UpdateNewChat` / `UpdateChatLastMessage`
     * (the chat's current last message), raised by every `UpdateNewMessage`. An album whose
     * newest member is this id has nothing above it, which lets [AlbumCoalescer] prove a
     * channel's newest album complete without the server. Session state: wiped in [clear].
     */
    private val newestMessageIds = ConcurrentHashMap<Long, Long>()

    // Single-flight + cooldown for deep channel-history loads. Re-entering the same
    // channel filter within DEEP_LOAD_COOLDOWN_MS reuses the previous load (no second
    // GetChatHistory(80) round-trip). Failed loads do NOT mark cooldown, so transient
    // network blips don't lock a channel out for a full minute.
    // Boolean payload: true = at least one post landed, false = success-shaped
    // no-op (empty batch, non-channel chat). The cooldown gate honours that
    // distinction so a transient empty success doesn't strand a channel for
    // DEEP_LOAD_COOLDOWN_MS.
    private val deepLoadJobs = ConcurrentHashMap<Long, Deferred<Result<Boolean>>>()
    private val deepLoadCooldownUntilMs = ConcurrentHashMap<Long, Long>()

    /** Album sibling recovery — see [AlbumCoalescer]. Budgeted completion reads [historyWindow]. */
    private val albums = AlbumCoalescer(td, historyWindow)

    /** `UpdateMessageInteractionInfo` coalescing window — see [InteractionInfoBuffer]. */
    private val interactionInfo = InteractionInfoBuffer()

    /**
     * Pairs `UpdateMessageContent` (UMC) with `UpdateMessageEdited` (UME). Since the
     * archive moved to [ArchiveRecorder] this is only the FALLBACK content source for an
     * edit: the recorder reads the edited message with `GetMessageLocally` first (see
     * its KDoc for the TDLib update-order evidence). Bare UMC events (poll voter ticks,
     * live-location coords, paid-media reveals) are dropped on TTL and never archived.
     * Per-chat delete debouncing for the archive also lives in the recorder now.
     */
    private val pendingArchiveEdits = PendingEditBuffer()

    /**
     * Monotonic session counter, bumped inside [clear] (logout). Suspend-then-write
     * ingest paths capture it on entry and re-check before touching [_posts]: a
     * [logOut]→[clear] can land while an [ingest] is parked on its networked
     * `GetChat` / album coalesce, and without this guard the resumed write would
     * re-inject the previous account's posts into the freshly-wiped feed.
     */
    private val sessionEpoch = AtomicLong(0L)

    /** Per-session once-flag of [seedNewsfeedChannels]; reset by [clear]. */
    private val newsfeedSeeded = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Observable mirror of [sessionEpoch] for [FeedSource.sessionGeneration], written only
     * in [clear] right after the bump. Kept separate so the write paths keep their
     * lock-free `AtomicLong` read.
     */
    private val _sessionGeneration = MutableStateFlow(0L)
    override val sessionGeneration: StateFlow<Long> = _sessionGeneration.asStateFlow()

    /**
     * `_posts.update` for a write that captured [epoch] before suspending (a fetch, a mapper
     * pass). The epoch is read INSIDE the CAS lambda: a plain check before the update left a
     * window in which [clear] wiped the pool and the write then put the previous account's
     * posts back. With [clear] bumping the epoch before it wipes, a lambda that runs against
     * the wiped list sees the new epoch, and one that ran against the old list loses its
     * compare-and-set to the wipe and re-runs. Still a pure function of the snapshot within
     * one session (the epoch only ever moves on). Returns whether [transform] was applied.
     */
    private inline fun updatePostsInSession(
        epoch: Long,
        crossinline transform: (PersistentList<TimelinePost>) -> PersistentList<TimelinePost>,
    ): Boolean {
        var applied = false
        _posts.update { current ->
            if (sessionEpoch.get() != epoch) {
                applied = false
                current
            } else {
                applied = true
                transform(current)
            }
        }
        return applied
    }

    /**
     * Per-message single-flight guard for [ensureFullRichMessage]. A partial
     * [PostContent.RichMessage] (`document.isFull == false`) carries only a truncated block
     * prefix; the full document is fetched lazily via [TdApi.GetFullRichMessage] on explicit
     * reader intent (post-detail / comments-anchor mount). Keyed `chatId to messageId`; a
     * concurrent second request for the same message returns without issuing a duplicate RPC.
     * Cleared on [clear] (logout) so account A's in-flight keys can't suppress account B's fetch.
     */
    private val richFullFetchInFlight = ConcurrentHashMap.newKeySet<Pair<Long, Long>>()

    /**
     * Observable status of the on-demand full-rich-message fetch, keyed `chatId to messageId`.
     * An entry is present only while a fetch is in flight ([RichFullFetchStatus.Fetching]) or after
     * it failed ([RichFullFetchStatus.Failed]); success removes the entry (the upgraded content
     * flows to the UI through [posts]). Drives the post-detail inline skeleton / retry affordance.
     * Cleared on [clear] (logout).
     */
    private val _richFullFetch =
        MutableStateFlow<PersistentMap<Pair<Long, Long>, RichFullFetchStatus>>(persistentMapOf())
    val richFullFetch: StateFlow<PersistentMap<Pair<Long, Long>, RichFullFetchStatus>> =
        _richFullFetch.asStateFlow()

    private val _posts = MutableStateFlow<PersistentList<TimelinePost>>(persistentListOf())
    override val posts: StateFlow<PersistentList<TimelinePost>> = _posts.asStateFlow()

    // Merged-feed surface: posts limited to chats actually in the user's
    // subscription lists (ChatListMain or ChatListArchive). `loadChannelHistory`
    // and `loadHistoryAround` write into `_posts` directly so the single-channel
    // screen has its rows, but those rows must NOT leak into TimelineScreen for
    // channels the user hasn't joined (deep-link drill into a comment-reply
    // channel, public-handle search preview, etc.). Single-channel surfaces
    // (ChannelScreen) keep using [posts] and filter per-chat themselves.
    //
    // Channels read without joining ([followedChatIds]) are admitted next to the joined
    // ones (ARCHITECTURE.md → "Read without joining").
    //
    // Pre-bootstrap we don't filter — the cold-start refresh harvests `Chat.lastMessage`
    // straight into `_posts` and the ChatListMain list arrives concurrently; gating on an
    // empty set would produce a blank feed for the first ~1–2 s. The bypass holds only
    // while the initial sync is NOT done AND both chat lists are still empty
    // ([FeedMembership.bypass]): after the sync an account with no joined channel must not
    // see every drill / preview row forever, and followed ids are deliberately left out of
    // the condition — they arrive from DataStore early and would otherwise end the bypass
    // before the joined channels' membership landed, hiding them at launch.
    // `by lazy` because `_mainChatIds` / `_archivedChatIds` are declared later
    // in this file (forward reference). Lazy defers `combine(...)` evaluation
    // to first access, by which point both fields are initialised. No race:
    // first access is from TimelineViewModel.init through `repo.subscribedPosts`,
    // long after PostsRepository's constructor returns.
    private val _mutedSavedKeys =
        MutableStateFlow<kotlinx.collections.immutable.PersistentSet<String>>(
            kotlinx.collections.immutable.persistentSetOf(),
        )

    /**
     * Bookmark keys of the rows [subscribedPosts] carries only for the Saved tab: saved
     * posts that contain a muted word, saved posts of hidden channels or of channels the
     * account left, and saved posts read back from TDLib's local store ([_savedHydrated]).
     * The Feed route drops them by key (`TimelineScreen.feedExcludedKeys`), the same way
     * guest mode drops `WebFeedSource.savedOnlyKeys`. The name predates the wider set; it is
     * kept because the Feed route reads it under this name.
     */
    val mutedSavedKeys: StateFlow<kotlinx.collections.immutable.PersistentSet<String>> =
        _mutedSavedKeys.asStateFlow()

    override fun currentSavedOnlyKeys(): Set<String> = _mutedSavedKeys.value

    /**
     * Saved posts that are not in the post pool, read back from TDLib's LOCAL store by
     * [hydrateSaved], keyed by bookmark key. Signed-in Saved used to be the in-memory feed
     * filtered by bookmark keys, so after a restart (the snapshot holds ~50 posts) older
     * bookmarks were missing and hiding or leaving a channel took its saved posts out of
     * Saved. These rows reach only the Saved tab: [subscribedPosts] appends them as
     * saved-only rows ([mutedSavedKeys]), never [posts], so no channel screen, read cursor
     * or snapshot sees them. Session state: wiped in [clear].
     */
    private val _savedHydrated =
        MutableStateFlow<PersistentMap<String, TimelinePost>>(persistentMapOf())

    /**
     * Bookmarks whose message the last [hydrateSaved] pass could not find in TDLib's local
     * store (deleted, or never cached on this install). Their keys stay saved — user data is
     * never dropped — they just have no row. For a later "N saved posts are unavailable" UI.
     */
    private val _savedUnavailableCount = MutableStateFlow(0)
    val savedUnavailableCount: StateFlow<Int> = _savedUnavailableCount.asStateFlow()

    /**
     * "Головне"'s side list: posts the digest saw earlier in its 36 h window that the pool
     * no longer holds (after a restart it holds one post per channel), read back from TDLib's
     * LOCAL store by [hydrateStoryPosts] — keyed by [bookmarkKey]. They reach [storyPool]
     * only: never [posts], [subscribedPosts], the snapshot, read cursors, unread counts, the
     * high-water marks or the widget. Session state: wiped in [clear]; a permanent delete
     * drops the row ([handleDeleted]).
     */
    private val _storyHydrated =
        MutableStateFlow<PersistentMap<String, TimelinePost>>(persistentMapOf())

    /**
     * True once TDLib serves local reads for this session (the same edge that opens the Saved
     * hydration); false again after [clear]. Read by `StorySeenPosts`.
     */
    val localReadsReady: StateFlow<Boolean> get() = savedHydrationArmed.asStateFlow()

    /**
     * The "Головне" digest's input: [subscribedPosts] plus the side list
     * ([mergeStoryPool]: only posts of channels in the feed, live copy first, muted words
     * applied). Cold: computed only while the digest is collected.
     */
    val storyPool: Flow<List<TimelinePost>> by lazy {
        combine(
            subscribedPosts,
            _storyHydrated,
            _mutedSavedKeys,
            mutedWords?.rules ?: flowOf(dev.lyo.hortay.data.MuteRules.NONE),
        ) { live, side, excluded, muted ->
            mergeStoryPool(live, side.values, excluded, muted)
        }
    }

    /**
     * Opens the Saved hydration once TDLib can serve local reads for this account: set by
     * [triggerInitialSync] (AppGraph's `auth.Ready` edge) and [restoreFromSnapshot] (the
     * signed-in feed mounting), reset by [clear].
     */
    private val savedHydrationArmed = MutableStateFlow(false)

    /**
     * Contiguous history runs per channel — see [HistoryRanges]. Read by the channel screen
     * through [historyGaps] / [historyRanges]; cleared on logout.
     */
    private val ranges = HistoryRanges()

    /** Every channel's contiguous history runs, newest first ([HistoryRanges.ranges]). */
    val historyRanges: StateFlow<PersistentMap<Long, ImmutableList<HistoryRange>>> = ranges.ranges

    /** Unloaded stretches between [chatId]'s loaded history runs, newest first. */
    fun historyGaps(chatId: Long): List<HistoryGap> = ranges.gaps(chatId)

    /**
     * TDLib's FLOOD_WAIT deadline on the `SystemClock.elapsedRealtime()` timebase
     * ([TdClient.floodWaitUntilMs]); null when [td] is not the real client (tests).
     */
    private val floodWaitUntil: StateFlow<Long>? = (td as? TdClient)?.floodWaitUntilMs

    /**
     * Emits `true` while a networked history load is certain to wait: the account-wide
     * FLOOD_WAIT gate is armed, or there is no connection to send it on
     * ([ConnectionStatus.WaitingForNetwork] / [ConnectionStatus.Connecting]).
     * [ConnectionStatus.Updating] counts as usable — the socket is up and history requests
     * are answered while TDLib catches up. Read-only view for the channel screen's early
     * reveal of cached posts; it never changes what the gate does.
     */
    val historyLoadBlocked: Flow<Boolean> =
        combine(floodWaitUntil ?: MutableStateFlow(0L), connection) { until, status ->
            isHistoryLoadBlocked(until, status)
        }

    private fun isHistoryLoadBlocked(floodUntil: Long, status: ConnectionStatus): Boolean {
        if (status == ConnectionStatus.WaitingForNetwork || status == ConnectionStatus.Connecting) return true
        return isFloodGateArmed(floodUntil)
    }

    /** True while the FLOOD_WAIT deadline [floodUntil] (elapsed-realtime base) lies ahead. */
    private fun isFloodGateArmed(floodUntil: Long): Boolean =
        floodUntil > 0L && floodUntil > android.os.SystemClock.elapsedRealtime()

    override val subscribedPosts: StateFlow<PersistentList<TimelinePost>> by lazy {
        // `ignored` participates in the same `combine` as the chat-list gates so
        // an un-hide propagates in a single coherent emission — no transient
        // frame where the chat is un-hidden but the filter hasn't recomputed.
        // No store wired (legacy callers) → empty set, filter is a no-op.
        val ignoredFlow = ignoredChannels?.ignoredAcrossModes
            ?: kotlinx.coroutines.flow.flowOf(kotlinx.collections.immutable.persistentSetOf())
        // Hidden channels and muted words (with the ad switch) travel as one pair for the same reason as
        // `archiveAuxFlow` below: the typed `combine` stops at five flows.
        val mutedFlow: Flow<dev.lyo.hortay.data.MuteRules> =
            mutedWords?.rules ?: flowOf(dev.lyo.hortay.data.MuteRules.NONE)
        val savedFlow: Flow<Set<String>> = savedKeys ?: flowOf(emptySet())
        val feedFilterFlow = combine(ignoredFlow, mutedFlow, savedFlow) { hidden, muted, saved ->
            Triple(hidden, muted, saved)
        }
        val mutedWordsFilter = dev.lyo.hortay.data.MutedWordsFilter()
        // Tombstones flow — TDLib-only archived DELETED snapshots reconstructed as ghost
        // posts. Merges into the live feed in the same combine so chat-list gates and
        // ignored filtering apply uniformly. Empty when archive feature has no captures
        // OR no repository is wired.
        val tombstonesFlow: Flow<ImmutableList<TombstoneRecord>> =
            archiveRepository?.observeTdlibTombstones()
                ?: flowOf(persistentListOf())
        // Revision-count map from archive.db — seeds the EditedChip counter for posts
        // that were edited in a previous session. Without this, the chip vanishes on
        // every relaunch and only reappears after a fresh edit.
        val revisionCountsFlow: Flow<Map<Pair<Long, Long>, Int>> =
            archiveRepository?.observeTdlibRevisionCounts()
                ?: flowOf(emptyMap())
        // Pair tombstones + revCounts so the downstream `combine` stays within Kotlin's
        // typed 5-arg overload (there is no typed 6-arg form — the vararg variant erases
        // to Array<Any>, which we'd then have to cast at every read).
        val archiveAuxFlow = combine(tombstonesFlow, revisionCountsFlow) { t, r -> t to r }
        // Chat-list membership, followed channels and the sync flag travel as one value for
        // the same five-flow reason.
        val listsFlow = combine(_mainChatIds, _archivedChatIds) { main, archived -> main to archived }
        val membershipFlow = combine(listsFlow, registry.memberChatIds, followedChatIds, _initialSyncDone) {
                (main, archived), members, followed, syncDone ->
            FeedMembership(main, archived, members, followed, syncDone)
        }
        combine(_posts, membershipFlow, feedFilterFlow, archiveAuxFlow, _savedHydrated) {
                all, membership, feedFilter, archiveAux, hydrated ->
            val (ignored, muted, saved) = feedFilter
            val (tombstones, revCounts) = archiveAux
            val subscribed = if (membership.bypass) all else all.filter { membership.admits(it.chatId) }
            val shown = if (ignored.isEmpty()) subscribed
            else subscribed.filter { it.chatId !in ignored }
            val gated = mutedWordsFilter.apply(shown, muted, saved)
            // Saved is a durable collection: a bookmark stays in the Saved tab when its
            // channel is hidden or left, and older bookmarks the pool no longer holds come
            // back from TDLib's local store. Those rows ride along as saved-only keys, which
            // the Feed route drops — exactly like a saved post with a muted word.
            val extras = savedOnlyExtras(all, shown, saved, hydrated)
            _mutedSavedKeys.value = if (extras.isEmpty()) {
                mutedWordsFilter.savedOnly
            } else {
                mutedWordsFilter.savedOnly.addAll(extras.map { it.bookmarkKey() })
            }
            val withSaved = if (extras.isEmpty()) gated else (gated + extras).sortedByDescending { it.date }
            // Seed revisionCount from archive — preserves the EditedChip counter across
            // relaunches. Live-session bumps via handleContentChanged already work; this
            // patches in the values for posts that were edited in earlier sessions and
            // are now being rebuilt from TDLib (which carries no archive metadata).
            // We use maxOf so a fresher in-memory count (e.g. an edit landed AFTER cold
            // start but BEFORE the archive flow re-emits) doesn't get clobbered.
            val filtered = if (revCounts.isEmpty()) withSaved else withSaved.map { p ->
                val seeded = revCounts[p.chatId to p.id] ?: 0
                if (seeded > p.revisionCount) p.copy(revisionCount = seeded) else p
            }
            if (tombstones.isEmpty()) {
                ghostCache.clear()
                return@combine filtered.toPersistentList()
            }
            // Drop cached ghosts for messages that are no longer tombstoned (un-deleted is
            // impossible, but a chat un-subscribe / archive purge can retract one).
            ghostCache.keys.retainAll(tombstones.mapTo(HashSet(tombstones.size)) { it.chatId to it.primaryMessageId })
            // Merge ghosts: skip any tombstone whose primary message id is already
            // present (live post is the source of truth — TDLib hasn't yet propagated
            // the delete OR the chat lacks the message). Apply chat-list gating to
            // ghosts too: archive may hold snapshots from a chat the user later
            // unsubscribed from; we don't surface them.
            // Keyed by (chatId, id): channel message ids are per-channel, so an id-only set
            // hid a tombstone in channel A whenever any live post in channel B shared its id.
            val livePresence = HashSet<Pair<Long, Long>>(filtered.size).apply {
                filtered.forEach { add(it.chatId to it.id) }
            }
            val ghosts = tombstones.asSequence()
                .filter { t ->
                    (t.chatId to t.primaryMessageId) !in livePresence &&
                        (membership.bypass || membership.admits(t.chatId)) &&
                        t.chatId !in ignored
                }
                .map { reuseGhost(it) }
                // A deleted post's text is still text the reader muted.
                .filter { muted.isEmpty || !muted.mutes(it) }
                .toList()
            if (ghosts.isEmpty()) filtered.toPersistentList()
            else (filtered + ghosts).sortedByDescending { it.date }.toPersistentList()
        }
            .stateIn(scope, SharingStarted.Eagerly, persistentListOf())
    }

    /**
     * Reference-stable ghost memo, keyed by `(chatId, primaryMessageId)` — message ids are
     * per-channel, so an id-only key made two channels' tombstones evict each other. The
     * [subscribedPosts] combine re-runs on every `_posts` emission — and `_posts` re-emits
     * roughly once per second during scroll as `updateMessageInteractionInfo` heartbeats
     * land on the open chat. Without memoisation each heartbeat called [buildTombstoneGhost]
     * afresh for every tombstone, which (a) churned GC with a new ByteArray-bearing
     * [TimelinePost] per ghost and (b) — because [TimelinePost]'s data-class `equals` is
     * reference-based on its `avatarThumb` array — handed PostCard a "different" instance
     * every time, defeating its `@Immutable` skip and recomposing every visible ghost on
     * every heartbeat.
     *
     * The `===` check is deliberate: between heartbeats the `tombstones` list is the same
     * instance held by `combine`, so its records are identity-equal and we reuse the cached
     * ghost. Only a genuine archive-db re-emission produces fresh record instances, and that
     * is exactly when the ghost's content may have changed and a rebuild is warranted.
     *
     * Touched only inside the [subscribedPosts] combine, which `stateIn` collects serially,
     * so the plain [HashMap] needs no synchronisation. Pruned to the live tombstone set on
     * each pass and cleared when no tombstones remain.
     */
    private val ghostCache = HashMap<Pair<Long, Long>, Pair<TombstoneRecord, TimelinePost>>()

    private fun reuseGhost(t: TombstoneRecord): TimelinePost {
        val key = t.chatId to t.primaryMessageId
        // The channel photo is not the deleted post's media: resolve it from the live chat so
        // the avatar loads like any other instead of staying on the archived minithumbnail.
        // Part of the reuse check, because the chat may only become known after the ghost
        // was first built.
        val avatarFileId = registry.cachedChat(t.chatId)?.photo?.small?.id
        ghostCache[key]?.let { (rec, ghost) -> if (rec === t && ghost.avatarFileId == avatarFileId) return ghost }
        return buildTombstoneGhost(t, avatarFileId).also { ghostCache[key] = t to it }
    }

    /**
     * Build a minimal "ghost" [TimelinePost] from a [TombstoneRecord]. The feed shows it
     * with [PostCard]'s deleted-mode treatment (alpha 0.55, hidden reactions, "deleted"
     * badge). Tap routes through the existing onTapRevisions handler to open the
     * revision sheet — that's where the rich history lives.
     *
     * Always go through [reuseGhost] from the feed combine — calling this directly on every
     * emission reintroduces the recomposition churn its memo exists to prevent.
     */
    private fun buildTombstoneGhost(t: TombstoneRecord, avatarFileId: Int?): TimelinePost = TimelinePost(
        id = t.primaryMessageId,
        chatId = t.chatId,
        mediaAlbumId = 0L,
        senderName = t.channelTitle,
        senderHandle = t.channelHandle,
        avatarThumb = t.channelPhotoMinithumb,
        avatarFileId = avatarFileId,
        content = PostContent.Text(FormattedText(t.text, emptyList())),
        views = 0,
        date = t.originalSeenAtMs,
        editDate = 0L,
        forwardOrigin = null,
        authorSignature = null,
        reply = null,
        reactions = Reactions(totalCount = 0, items = emptyList()),
        commentCount = null,
        albumMessageIds = emptyList(),
        isDeleted = true,
        revisionCount = 0,
    )

    // Per-chat read cursors mirrored from TDLib's UpdateChatReadInbox stream and seeded
    // from UpdateNewChat. Single source of truth for "has the user read up to message X
    // in chat Y" — drives the UnreadStrip on PostCard and the FeedOrder.OldestUnreadFirst
    // sort. PersistentMap so the StateFlow re-emits a structurally-shared map on
    // per-cursor advances (O(log N) instead of full O(N) copy on every read ack), and
    // Compose treats the type as @Immutable for skippability.
    //
    // Why a separate flow (not a field on TimelinePost): the cursor advances on viewport
    // dwell ~1/sec per visible post AND on every external ack from the official TG
    // client. Folding into TimelinePost would re-emit the whole feed list on every
    // cursor change — every dependent (ViewModel.visiblePosts filter, autodownloader,
    // snapshot persister) re-runs for nothing. A sidecar map lets PostCard recompose
    // only for the chat whose cursor actually moved.
    private val _chatReadCursors = MutableStateFlow<PersistentMap<Long, Long>>(persistentMapOf())
    val chatReadCursors: StateFlow<PersistentMap<Long, Long>> = _chatReadCursors.asStateFlow()

    // TDLib's own per-chat unread message count (`Chat.unreadCount`, then each
    // `UpdateChatReadInbox`), for the Channels tab's numeric badge. The feed slice can only
    // prove a channel HAS unread (newest id > cursor); the count has to come from TDLib.
    private val _chatUnreadCounts = MutableStateFlow<PersistentMap<Long, Int>>(persistentMapOf())
    val chatUnreadCounts: StateFlow<PersistentMap<Long, Int>> = _chatUnreadCounts.asStateFlow()

    // Real-time *new* post stream — emits ONLY for posts that arrived via
    // [TdApi.UpdateNewMessage] (direct + album-debounce flush), i.e. through
    // [ingest]. Refresh / loadOlder / restoreFromSnapshot / loadChannelHistory /
    // search write to [_posts] without going through [ingest], so they do NOT
    // emit here.
    //
    // Why this matters: [posts] is a *state* of the merged feed, so any
    // observer (.onEach) sees the entire feed re-emitted on every fold.
    // Subscribing to [posts] for "what's new" is a category error — it makes
    // every cold-start refresh / pagination / snapshot rehydrate look like
    // 1000 freshly-arrived posts. [MediaAutoDownloader] consumes this delta
    // stream so auto-download policy applies *only* to genuinely new posts
    // (the same shape Telegram-Android uses), not to history that's already
    // visible-but-scrolled-past on the feed.
    //
    // Buffer policy:
    //   - extraBufferCapacity = 64: a single album burst can flush ~10
    //     members into a single ingest; a small handful of channels can post
    //     concurrently. 64 is comfortable headroom.
    //   - BufferOverflow.DROP_OLDEST: under an extreme burst we'd rather
    //     lose a stale prefetch hint than back-pressure ingest (which would
    //     stall the live feed itself). The viewport-driven prefetch in
    //     [TimelineScreen] picks up anything we missed the moment the user
    //     scrolls into it.
    private val _newArrivals = MutableSharedFlow<TimelinePost>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )
    val newArrivals: SharedFlow<TimelinePost> = _newArrivals.asSharedFlow()

    // Declared before `init`, which launches its consumer. Ingest of an UpdateNewChat's
    // lastMessage — and of an UpdateChatLastMessage that lands before the initial sync is
    // done ([handleChatLastMessage]) — runs on its own single consumer, in TDLib order,
    // instead of inline on the update collector: ingest suspends on TDLib reads (chat
    // lookups, the offline album coalesce, reply targets), and inline that would hold every
    // other update type (new posts, deletes, edits, files) behind it. It once mapped a reply
    // through a networked GetMessage, which parked this queue for a whole FLOOD_WAIT or the
    // 60 s send timeout; reply targets are now read locally (see [ingest]).
    //
    // Every item is coalesced OFFLINE-only, like every [ingest]. An earlier shape decided
    // at dequeue time from [_initialSyncDone], which let a consumer that lagged behind the
    // LoadChats drain take the networked surround fetch for every album lead still queued
    // once the flag flipped — back-to-back, unthrottled: the per-channel GetChatHistory
    // fan-out the cold-start contract forbids. A degraded album lead is repaired by the
    // Layer-2 focus repair ([requestAlbumRepair]) instead.
    //
    // Each item is stamped with [sessionEpoch] at ENQUEUE and dropped on mismatch: [ingest]
    // captures the epoch only after dequeue, so without the stamp account A's queued
    // lastMessages would be ingested into account B's pool after a fast re-login. [clear]
    // also drains the channel.
    private val newChatIngests = Channel<NewChatIngest>(Channel.UNLIMITED)

    private class NewChatIngest(val epoch: Long, val chatId: Long, val message: TdApi.Message)

    // Declared before `init`: the update collector launched there writes it.
    /**
     * Chat ids [handleNewChat] saw as channels this session. Main / Archive membership
     * also carries private chats and groups; this narrows [subscribedChatIds] to what
     * the Channels tab lists. Fed only by `UpdateNewChat` (TDLib sends it before any
     * list-membership update for the chat), so it never depends on a post landing.
     */
    private val channelChatIds: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    // Declared before `init`: the update collector launched there emits into it.
    private val _pinnedChanged = MutableSharedFlow<Long>(
        extraBufferCapacity = 8,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )

    /** Chat ids whose pinned set changed (`UpdateMessageIsPinned`); [pinnedMessages] re-reads. */
    val pinnedChanged: SharedFlow<Long> = _pinnedChanged.asSharedFlow()

    // Declared before `init`: the update collector launched there emits into it. Hint-only
    // (see [LiveDeletion]), so a burst past the buffer drops the oldest instead of stalling
    // the update collector.
    private val _liveDeletions = MutableSharedFlow<dev.lyo.hortay.data.LiveDeletion>(
        extraBufferCapacity = 16,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )

    override val liveDeletions: SharedFlow<dev.lyo.hortay.data.LiveDeletion> = _liveDeletions.asSharedFlow()

    init {
        // One collector for every TDLib update this repository handles, dispatched in
        // [onUpdate]. Separate `filterIsInstance` collectors per type woke ~14
        // coroutines for each update in the cold-start burst and let updates of
        // different types run out of order (an UpdateDeleteMessages could be applied
        // before the UpdateNewMessage it follows). A single collector keeps TDLib's
        // order and resumes one coroutine per update.
        td.updates
            .onEach { update ->
                runCatching { onUpdate(update) }.warnUnlessCancelled(TAG, update.javaClass.simpleName)
            }
            .launchIn(scope)

        // Followed (not joined) channels have no TDLib read state, so their local cursors
        // are max-merged in through the same monotonic clamp as the TDLib echo. Without
        // this a followed chat had no entry at all and its posts read as "read" forever.
        followedReadCursors
            .onEach { cursors -> for ((chatId, cursor) in cursors) advanceReadCursor(chatId, cursor) }
            .launchIn(scope)

        // Durable Saved: once local reads work for this session, read back every bookmark
        // the pool does not hold. Re-runs on every bookmark change and every new session;
        // `collectLatest` drops a pass the next change supersedes.
        savedKeys?.let { keysFlow ->
            scope.launch {
                combine(keysFlow, savedHydrationArmed, _sessionGeneration) { keys, armed, _ -> keys.takeIf { armed } }
                    .collectLatest { keys ->
                        if (keys != null) {
                            runCatching { hydrateSaved(keys) }.warnUnlessCancelled(TAG, "hydrateSaved")
                        }
                    }
            }
        }

        // Persist a tiny snapshot of the top of the feed whenever the app goes to the
        // background, so the next cold start can render real content in <100ms while
        // the full refresh runs in parallel. We save on background-transition rather
        // than on every _posts change because the typical session pattern is many
        // edits-per-second (UpdateMessageInteractionInfo) followed by a clean
        // foreground→background flip; the per-edit save would be wasteful disk I/O.
        scope.launch {
            foreground
                .drop(1) // Skip the initial value; only act on real transitions.
                .filter { !it }
                .collect { saveSnapshotNow() }
        }

        scope.launch {
            for (item in newChatIngests) {
                // Queued by a previous session — its chat / message ids belong to the
                // logged-out account. No suspend point between this check and [ingest]'s
                // own epoch capture, so the two agree.
                if (item.epoch != sessionEpoch.get()) continue
                runCatching { ingest(item.chatId, listOf(item.message)) }
                    .warnUnlessCancelled(TAG, "newChatIngest")
            }
        }

        // Layer-2 album repair drain: single consumer, one dispatch per throttle window.
        // The (chatId, mediaAlbumId) dedup key is held until AFTER the throttle delay so
        // the dedup window IS the throttle window — a card re-focused within the window
        // (or a second concurrent request for the same album) coalesces into the one
        // in-flight repair instead of queuing a duplicate. A still-degraded album
        // re-enqueues on the next focus once the key clears.
        scope.launch {
            for (req in albumRepairRequests) {
                runCatching { performAlbumRepair(req) }.warnUnlessCancelled(TAG, "albumRepair")
                delay(ALBUM_REPAIR_THROTTLE_MS)
                albumRepairQueued.remove(req.chatId to req.mediaAlbumId)
            }
        }
    }

    /**
     * Serialises snapshot writes with the logout wipe. A save reads the feed, may suspend on
     * the previous snapshot ([preserveDegradedAlbumSiblings]), then writes: without the lock
     * and the epoch re-check inside it, a save that began before logout could land after
     * [clear] emptied the store and bring account A's ids back for the next cold start.
     */
    private val snapshotMutex = Mutex()

    private suspend fun saveSnapshotNow() {
        val epoch = sessionEpoch.get()
        // Persist the subscribed-feed view, NOT the raw _posts buffer.
        // _posts can carry transient rows from a single-channel drill or a
        // deep-link preview (loadChannelHistory / loadHistoryAround write
        // straight to _posts to keep ChannelScreen rendering, then
        // subscribedPosts filters them back out for the merged feed). Saving
        // _posts.value would persist those transient rows into the snapshot,
        // and on the next cold start — if the live refresh fails before
        // _mainChatIds populates — the fallback restore would inject them
        // straight into the visible main feed.
        // Saved-only rows ([mutedSavedKeys]) are not feed: a hydrated old bookmark or a hidden
        // channel's saved post persisted here would be restored into the pool next launch and
        // surface in the feed.
        val savedOnly = _mutedSavedKeys.value
        val current = subscribedPosts.value.let { all ->
            if (savedOnly.isEmpty()) all else all.filterNot { it.bookmarkKey() in savedOnly }.toPersistentList()
        }
        if (current.isEmpty()) return
        val newEntries = current.take(SNAPSHOT_SIZE).flatMap { post ->
            // Persist every album member id, not just the anchor — the snapshot restore's
            // GetMessage pass needs all ids to fetch every sibling, so that
            // AlbumCoalescer.coalesce can reassemble the full album card on cold paint.
            val ids = post.albumMessageIds.ifEmpty { listOf(post.id) }
            ids.map { post.chatId to it }
        }
        snapshotMutex.withLock {
            val merged = preserveDegradedAlbumSiblings(current, newEntries)
            if (sessionEpoch.get() != epoch) return
            runCatching { snapshotStore.save(merged) }.warnUnlessCancelled(TAG, "saveSnapshot")
        }
    }

    /**
     * Anti-poisoning guard for [saveSnapshotNow]. If [current] contains any
     * degraded album (`mediaAlbumId != 0 && albumMessageIds.size <= 1`), the
     * natural save would shrink that album's member set on disk to a single id
     * — destroying the last-known-good membership the next cold start's
     * [mergeSnapshotIntoFeed] cold-paint fallback relies on.
     *
     * The save typically runs on a foreground→background transition. If the
     * in-memory feed was momentarily degraded at that moment (Layer-1 local
     * rehydration hadn't finished, or Layer-2 visibility repair hadn't fired),
     * overwriting the on-disk snapshot with the shrunken set is irreversible.
     *
     * Mitigation: for any chat that currently holds a degraded album, carry the
     * previous snapshot's entries for that chat that aren't already in
     * [newEntries] forward, so the on-disk member set is never smaller than
     * last-known-good. No `GetMessage` rescue — membership is owned by Layer 1 +
     * Layer 2 at read time; here we only avoid actively destroying the saved
     * fallback.
     *
     * No-op when [current] has no degraded albums — the common path saves
     * exactly the fresh view with zero extra I/O.
     */
    private suspend fun preserveDegradedAlbumSiblings(
        current: PersistentList<TimelinePost>,
        newEntries: List<Pair<Long, Long>>,
    ): List<Pair<Long, Long>> {
        val degradedChats = current
            .asSequence()
            .filter { it.mediaAlbumId != 0L && it.albumMessageIds.size <= 1 }
            .mapTo(HashSet()) { it.chatId }
        if (degradedChats.isEmpty()) return newEntries
        val previous = runCatching { snapshotStore.load() }
            .warnUnlessCancelled(TAG, "loadSnapshotForSave").getOrDefault(emptyList())
        if (previous.isEmpty()) return newEntries
        val newSet = newEntries.toHashSet()
        val carried = previous.filter { it.first in degradedChats && it !in newSet }
        return if (carried.isEmpty()) newEntries else newEntries + carried
    }

    /**
     * Restore the persisted top-of-feed by asking TDLib for each cached message id.
     * `GetMessageLocally` is served from TDLib's local DB without the network — for a
     * 50-post snapshot the whole pass is typically < 100ms.
     *
     * Idempotent + safe to overlap with [triggerInitialSync]: both the live ingest
     * stream and this restore fold into `_posts` through [foldRawIntoCurrent], so the
     * two are order-independent — whichever lands first, the result is the union with
     * the fresher copy winning per-id. See [restoreSnapshotIntoFeed].
     */
    override suspend fun restoreFromSnapshot(): Boolean {
        // The signed-in feed is mounting, so TDLib serves this account's local store: the
        // durable Saved hydration can run (see [hydrateSaved]).
        savedHydrationArmed.value = true
        return restoreSnapshotIntoFeed()
    }

    /**
     * Cold-start history rehydration. The previous session's persisted top-of-feed is
     * folded into `_posts` as the WEAKER side: the live cold-start ingest (one
     * `chat.lastMessage` per channel) wins on every id it covers, and the snapshot only
     * fills the deeper history those stubs lack. Routing through [foldRawIntoCurrent]
     * makes the restore order-independent w.r.t. [triggerInitialSync] — whether the live
     * stub or the snapshot lands first, the union is the same and the deep history
     * survives.
     *
     * This previously bailed whenever `_posts` was already non-empty. The live cold-start
     * ingest writes `_posts` on the first `UpdateNewChat` (immediate), while this restore
     * has to await a message-read batch before its first write, so the stub almost always
     * won that race — the bail then discarded the snapshot and the feed collapsed to one
     * post per channel after every restart (the cold-start contract keeps the stream at one
     * post per channel by design — `UpdateNewChat` carries only `chat.lastMessage` and
     * per-channel history fan-out is off-limits, see the class KDoc; the snapshot is the only thing carrying deep history
     * across warm restarts once the one-shot [runFirstSignInBackfill] is done).
     *
     * Album completeness is still owned by the Layer-1 local rehydration in
     * [AlbumCoalescer.coalesce] plus the Layer-2 visibility repair ([requestAlbumRepair]);
     * the fold's partial-album guard only keeps it from regressing here.
     *
     * Session-guarded like every other suspend-then-write path: the epoch is captured
     * before the snapshot load, and a [clear] (logout) landing during the load / message-read
     * batch / mapping drops the write — otherwise the previous account's snapshot posts
     * were folded back into the freshly wiped feed.
     */
    private suspend fun restoreSnapshotIntoFeed(): Boolean {
        val epoch = sessionEpoch.get()
        val snapshot = runCatching { snapshotStore.load() }
            .warnUnlessCancelled(TAG, "loadSnapshot")
            .getOrDefault(emptyList())
        if (snapshot.isEmpty()) return false
        return mergeSnapshotIntoFeed(snapshot, epoch)
    }

    /** True when snapshot posts were written into `_posts`. */
    private suspend fun mergeSnapshotIntoFeed(snapshot: List<Pair<Long, Long>>, epoch: Long): Boolean {
        if (sessionEpoch.get() != epoch) return false
        val messages = fetchSnapshotMessages(snapshot)
        if (messages.isEmpty()) return false
        val mapped = mapSnapshotMessages(messages, epoch).withoutRecentlyDeleted()
        if (mapped.isEmpty()) return false
        // A logout landed while the GetMessageLocally batch / mapper was suspended. No
        // suspend point between this check and the write below, so the two agree (same
        // shape as [ingest]).
        if (sessionEpoch.get() != epoch) return false

        val mappedFeed = mapped.toPersistentList()
        return updatePostsInSession(epoch) { current ->
            // Snapshot is the weaker side: the live feed (fresher) wins every id it
            // already holds, the snapshot only contributes the history those cold-start
            // stubs are missing. Pure function of `current` — safe in the StateFlow CAS
            // loop (re-applied verbatim on contention).
            foldRawIntoCurrent(current = mappedFeed, raw = current)
        }
    }

    private suspend fun fetchSnapshotMessages(
        snapshot: List<Pair<Long, Long>>,
    ): List<TdApi.Message> {
        // Parallel GetMessageLocally. Bound concurrency so a 200-message snapshot
        // doesn't spawn 200 concurrent JNI calls and overflow TDLib's request
        // queue. The per-message local index works on a cold chat-history cache.
        //
        // Offline on purpose: the networked GetMessage this used to be is flood-gated and
        // falls back to the server for a message missing locally, so offline (60 s send
        // timeout) or under FLOOD_WAIT the cold-paint fallback waited for minutes. Every
        // snapshot id was in the pool last session, so TDLib's message database holds it;
        // one it no longer holds (deleted, cache cleared) is dropped like a deleted one.
        val semaphore = Semaphore(SNAPSHOT_RESTORE_CONCURRENCY)
        return coroutineScope {
            snapshot.map { (chatId, msgId) ->
                async {
                    semaphore.withPermit {
                        runCatching { td.send(TdApi.GetMessageLocally(chatId, msgId)) }.getOrNull()
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    private suspend fun mapSnapshotMessages(
        messages: List<TdApi.Message>,
        epoch: Long,
    ): List<TimelinePost> {
        // Group by chat so each channel is mapped against a single Chat
        // object — saves one GetChat per message in the cold-cache case.
        val byChat = messages.groupBy { it.chatId }
        return byChat.flatMap { (chatId, msgs) ->
            val chat = registry.chat(chatId) ?: return@flatMap emptyList()
            // The registry may answer from a GetChat round-trip before this chat's
            // UpdateNewChat reached [handleNewChat] (the update pipeline lags the direct
            // response). Without a seed, its restored posts would read as read
            // (`ReadCursors.isUnreadIn` is false for an unknown chat) while the
            // OldestUnreadFirst landing settles on the painted snapshot.
            if (sessionEpoch.get() == epoch) seedReadCursorIfUnknown(chat)
            if (!chat.isChannel()) emptyList()
            // Snapshot restore is a cold-start path and already has every member
            // id (fetched via local GetMessage upstream), so coalesce stays
            // offline — no networked GetChatHistory while the feed bootstraps. Reply previews
            // likewise read their target locally (see [MessageMapper.toChannelPost]). A
            // restored album is a lead: its verdict flags it for the Layer-2 repair when the
            // local store can't prove it complete ([albumVerdicts]).
            else {
                val proof = albums.coalesceWithProof(chatId, msgs, newestKnownId = newestKnownId(chatId))
                if (sessionEpoch.get() == epoch) recordAlbumVerdicts(chatId, proof)
                proof.messages.map { mapper.toChannelPost(it, chat, networkReplies = false) }
            }
        }
    }

    /**
     * Pull-to-refresh entry point. With the event-driven shape, "refresh" is just
     * re-running `LoadChats` so TDLib re-emits any stragglers it has held back.
     * The feed itself is kept live by the update-stream listeners; there is no
     * harvest to re-run. Idempotent: TDLib short-circuits a fully-drained list
     * with 404 immediately (~ms), so calling this on a warm feed costs nothing.
     */
    override suspend fun refresh() {
        // Fire-and-forget: the followed-channel refresher re-checks its channels on this
        // signal, but pull-to-refresh's spinner tracks only the chat-list drain below.
        _userRefreshes.tryEmit(Unit)
        runTriggerInitialSync("refresh", surfaceErrors = true)
    }

    private val _userRefreshes = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST,
    )

    /**
     * One emission per user-initiated [refresh] (pull-to-refresh). Consumed by
     * [dev.lyo.hortay.data.subscriptions.FollowedChannelsRefresher], which marks its channels
     * due — the followed channels have no update stream that a `LoadChats` drain could
     * replay, so a pull would otherwise not refresh them at all.
     */
    val userRefreshes: SharedFlow<Unit> = _userRefreshes.asSharedFlow()

    /**
     * Soft refresh: skip if the last successful drain is within [REFRESH_STALE_MS].
     */
    override suspend fun refreshIfStale() {
        lastRefreshAtMs?.let { if (nowMs() - it <= REFRESH_STALE_MS) return }
        runTriggerInitialSync("refreshIfStale", surfaceErrors = true)
    }

    /**
     * One-shot session-start sync. Called once from [dev.lyo.hortay.AppGraph]
     * when `auth.Ready` first lands, before any user-facing screen even has a
     * chance to call `refresh*`. Idempotent against re-entry (serialised by
     * [refreshMutex]).
     *
     * What it does:
     *   1. Drains `LoadChats(ChatListMain)` until TDLib returns 404. This is
     *      the trigger that makes TDLib emit `UpdateNewChat` /
     *      `UpdateChatLastMessage` / `UpdateChatAddedToList` for every chat
     *      in the main list. Our listeners ingest those into the feed.
     *   2. Drains `LoadChats(ChatListArchive)` for the same reason — the
     *      Archive tab needs its `_archivedChatIds` populated, and the only
     *      way TDLib emits those updates is in response to LoadChats on the
     *      archive list.
     *   3. Flips [_initialSyncDone] so [ingest]'s subscription filter
     *      activates and any subsequent `UpdateNewMessage` for a non-
     *      subscribed chat is correctly dropped.
     *
     * What it deliberately doesn't do:
     *   - No `GetChats` call. The set is built incrementally from the
     *     listener stream, which is the canonical TDLib pattern (td_api.tl:
     *     `getChats` is "for informational purposes only. Use loadChats and
     *     updates processing instead to maintain chat lists").
     *   - No 2 s wait for the chat cache to fill. Updates either arrived
     *     synchronously during the LoadChats drain (warm cache) or will
     *     arrive on the wire (first-auth) — in both cases our listeners
     *     handle them.
     *   - No per-channel `chat.lastMessage` harvest pass. Each
     *     UpdateNewChat ingests its `lastMessage` directly in
     *     [handleNewChat]; the buffered-race case is covered by
     *     [pendingLastMessages].
     */
    suspend fun triggerInitialSync() {
        runTriggerInitialSync("triggerInitialSync", surfaceErrors = false)
    }

    private suspend fun runTriggerInitialSync(label: String, surfaceErrors: Boolean) {
        // Reached from the `auth.Ready` edge (or a pull on the signed-in feed): local reads
        // work for this account, so the durable Saved hydration may run.
        savedHydrationArmed.value = true
        val clearsAtCall = clearsAnnounced.get()
        refreshMutex.withLock {
            // A logout's [clear] announced after this call is waiting behind us: draining now
            // would hand the mutex to a drain [clear] already missed with its one-shot cancel
            // (see [pendingClears]). A clear announced before this call belongs to the
            // previous session — this sync is for the next one (see [clearsAnnounced]).
            if (pendingClears.get() > 0 && clearsAnnounced.get() != clearsAtCall) return
            // The drain runs as its own child job so [clear] can abort it without cancelling
            // the CALLER (AppGraph's auth-edge collector, a PTR coroutine): a drain parked in
            // TdClient's FLOOD_WAIT gate held this mutex — and logout's [clear] behind it —
            // for the whole sanction. LAZY + publish before join, so a [clear] racing the
            // start still finds the job to cancel.
            var outcome: Result<Unit> = Result.success(Unit)
            coroutineScope {
                val drain = launch(start = CoroutineStart.LAZY) {
                    outcome = runCatching {
                        drainChatList(TdApi.ChatListMain())
                        drainChatList(TdApi.ChatListArchive())
                    }
                }
                activeChatListDrain = drain
                try {
                    drain.join()
                } finally {
                    activeChatListDrain = null
                }
            }
            // Cancelled by [clear] while the caller is still alive: the session ended under
            // the drain. Not a failure to surface and not a success to stamp.
            if (outcome.exceptionOrNull() is CancellationException) return
            outcome
                .onSuccess {
                    _initialSyncDone.value = true
                    lastRefreshAtMs = nowMs()
                }
                .warnUnlessCancelled(label)
                .onFailure {
                    if (surfaceErrors) {
                        it.surfaceTo(userMessages, res, dev.lyo.hortay.R.string.op_refresh_feed, connection.value)
                    }
                }
        }
    }

    /**
     * First-sign-in history backfill. Cold-start contract emits exactly one post
     * per channel (`chat.lastMessage` from `UpdateNewChat`) — perfect for
     * Telegram's chat-list UX but visibly thin for a feed reader. This method
     * fetches a few extra posts for the user's most-active channels so the feed
     * lands "already full" on a fresh sign-in.
     *
     * **Budget: `GetChatHistory` is capped server-side per 30-second window —
     * 30 requests per Aliaksei Levin (tdlib/td#743), 60 observed in a
     * 2026-11-21 measurement (see the constants' KDoc).** It is a count per
     * window, not a sustained rate; going over earns FLOOD_WAIT (code 420/429)
     * on the whole account for minutes-to-hours. What keeps the backfill safe
     * is its CALL COUNT: [BACKFILL_TOP_K] = 20 calls fit inside one window at
     * any spacing under either figure. We pick top-[BACKFILL_TOP_K] channels by
     * `chat.positions[ChatListMain].order` desc (TDLib's own activity sort
     * signal — same one Telegram uses to rank the chat list), space calls
     * [BACKFILL_THROTTLE_MS] apart (so the burst doesn't monopolise the bucket
     * user-driven history loads share), and fetch [BACKFILL_POSTS_PER_CHAT]
     * messages per channel. Total runtime ~[BACKFILL_TOP_K] ×
     * [BACKFILL_THROTTLE_MS] ≈ 6 s of background work plus the calls themselves.
     *
     * **Shared window.** The call count only keeps the backfill safe on its own; the
     * server's window is shared with every user-driven history load that lands in the
     * same 30 s (each channel open alone can be up to
     * [CHANNEL_HISTORY_FETCH_ATTEMPTS] pages). Before each call the loop therefore waits
     * on [historyWindow] (every networked `GetChatHistory` the app sent, recorded in
     * [TdClient.send]) until fewer than [BACKFILL_WINDOW_CEILING] are in it. With an
     * otherwise quiet account the backfill's own 20 calls never reach the ceiling, so
     * its pace is unchanged; it yields only to user-driven calls that already fill the
     * window. User-driven calls never wait on it.
     *
     * **Circuit-break on FLOOD_WAIT.** If a single call returns 420/429, stop
     * the loop and DO NOT mark the flag done. Reason: the account-global
     * `awaitFloodGate` will already pause every subsequent `td.send` for the
     * server's retry-after window — including user-driven RPCs (open chat,
     * load older). Continuing the backfill would extend the user-visible
     * stall for no UX gain. Next sign-in (or next launch after this one, if
     * we never marked done) retries. A send timeout ([TdClient.SEND_TIMEOUT_CODE])
     * breaks the loop the same way: offline, every remaining channel would
     * otherwise wait out its own 60 s timeout.
     *
     * **Done only on evidence.** The flag is marked only when at least one
     * channel's `GetChatHistory` succeeded, or when top-K is empty after a
     * SUCCESSFUL chat-list drain ([_initialSyncDone]). An offline sign-in (drain
     * failed → empty top-K) or a loop where every channel failed retries on the
     * next Ready edge instead of silently giving up for this account.
     *
     * **Album coalesce stays offline.** Backfill ingest forces the local-only
     * album path so a fragmented album at the window edge can't add unthrottled
     * networked `GetChatHistory` calls on top of the budgeted loop; the Layer-2
     * focus repair completes such albums when the card is read.
     *
     * **One-shot per auth session.** Persisted via [coldStartBackfill]; reset
     * on TDLib `loggedOut` via the standard cleanup fan-out in
     * [dev.lyo.hortay.AppGraph]. Re-runs only on a fresh sign-in (different
     * account, or same account after logout) — which is exactly the
     * cold-start UX we're protecting; warm restarts already have TDLib's
     * `useMessageDatabase` cache.
     *
     * Idempotent if the app is killed mid-loop: [ingest] dedupes messages by
     * id, so on retry we may double-fetch a handful of GetChatHistory calls
     * but the feed converges to the same state.
     *
     * **What this is NOT.** Not a substitute for `loadChannelHistory` (the
     * single-channel deep load on drill). Not a periodic refresh. Not a
     * cure-all for "feed looks empty" — dormant channels in the long tail
     * still show one post each, and that's correct: backfilling 200 channels
     * is exactly the FLOOD_WAIT regression
     * [ARCHITECTURE.md → "PostsRepository cold-start contract"] forbids.
     */
    suspend fun runFirstSignInBackfill() {
        val store = coldStartBackfill ?: return
        if (store.isDone()) return
        // A logout mid-loop resets the store in runLogoutCleanup; marking it done
        // afterwards would disable the backfill for the NEXT account.
        val epoch = sessionEpoch.get()

        // Snapshot top-K under the live state. Not held under refreshMutex —
        // the throttled fetch loop is too long (~6 s plus network) to block pull-to-refresh
        // or [clear] on. A stale snapshot is fine: chat positions can shift
        // mid-backfill (a new UpdateNewMessage moves a channel up), but the
        // version we captured at sync-completion is a reasonable approximation
        // of "the user's top channels" and the live update stream picks up
        // post-snapshot deltas anyway.
        // Ranked by [backfillRank] (live order from UpdateChatPosition & co., with a
        // last-message-date fallback) — NOT the cached POJO's `positions`, which are
        // usually empty at first auth and never updated in place.
        // Each rank is snapshotted once before the sort (see [subscribedChannelsByRank]).
        val topK = _mainChatIds.value.asSequence()
            .mapNotNull { registry.cachedChat(it) }
            .filter { it.isChannel() }
            .map { chat -> chat to backfillRank(chat.id) }
            .sortedByDescending { it.second }
            .take(BACKFILL_TOP_K)
            .map { it.first }
            .toList()
        if (topK.isEmpty()) {
            // No subscribed channels — nothing to backfill but also nothing to
            // retry. Mark done so we don't re-walk the empty list on every
            // foreground transition; logout/login will reset the flag.
            // ONLY when the chat-list drain actually succeeded: an empty top-K
            // after a failed drain (offline sign-in) means "unknown", not "none",
            // and marking done there would lose the backfill for this account.
            if (_initialSyncDone.value && sessionEpoch.get() == epoch) store.markDone()
            return
        }

        // Set once any channel's GetChatHistory succeeds. A loop where every
        // channel failed (offline, transient TDLib errors) must not mark the
        // one-shot flag — it accomplished nothing and the next Ready edge retries.
        var anyFetched = false
        for (chat in topK) {
            // Outside runCatching: a cancellation must propagate, and the wait itself
            // cannot fail otherwise.
            historyWindow.awaitBelow(BACKFILL_WINDOW_CEILING)
            val res = runCatching {
                td.send(
                    TdApi.GetChatHistory(
                        chat.id,
                        /* fromMessageId = */ 0,
                        /* offset = */ 0,
                        /* limit = */ BACKFILL_POSTS_PER_CHAT,
                        /* onlyLocal = */ false,
                    )
                )
            }
            val err = res.exceptionOrNull()
            if (err is CancellationException) throw err
            if (err is TdClient.TdException && TdClient.isFloodWaitCode(err.code)) {
                // runCatching around Log.w to stay unit-testable — android.util.Log's
                // static stubs throw "not mocked" on the JVM. Same pattern as
                // [SnapshotRestorer.foldRawIntoCurrent].
                runCatching {
                    Log.w(
                        TAG,
                        "First-sign-in backfill hit FLOOD_WAIT (code=${err.code}) at chat=${chat.id}; " +
                            "circuit-break, retry next session"
                    )
                }
                return
            }
            if (err is TdClient.TdException && err.code == TdClient.SEND_TIMEOUT_CODE) {
                // A 60 s send timeout means the connection is gone, not this chat: walking
                // on would spend up to a minute on each of the remaining top-K channels.
                // Same exit as the flood case — the flag stays unset and a later Ready edge
                // retries the whole backfill.
                runCatching {
                    Log.w(TAG, "First-sign-in backfill timed out at chat=${chat.id}; stop, retry next session")
                }
                return
            }
            // Other per-chat failures (chat became inaccessible, transient
            // TDLib hiccup) are non-fatal — log and move on. The next channel
            // in the top-K list is independent.
            err?.let { runCatching { Log.w(TAG, "Backfill GetChatHistory failed for chat=${chat.id}: ${it.message}") } }
            if (res.isSuccess) anyFetched = true
            // [ingest] coalesces albums offline: the backfill is safe because of its bounded
            // call count (BACKFILL_TOP_K per window), and a networked album coalesce per
            // fetched chat would multiply that count with unthrottled GetChatHistory calls;
            // fragmented albums at the window edge are repaired by the Layer-2 focus repair.
            res.getOrNull()?.messages?.toList()?.takeIf { it.isNotEmpty() }
                ?.let { messages -> ingest(chat.id, messages) }
            delay(BACKFILL_THROTTLE_MS)
        }
        if (anyFetched && sessionEpoch.get() == epoch) store.markDone()
    }

    /**
     * Newsfeed-only channels seed: ONE `GetNewsfeed(chatFolderId = 0, limit =
     * [NEWSFEED_SEED_LIMIT])` per session, after the chat-list drain. **Narrow exception to
     * the cold-start contract**, in the spirit of [runFirstSignInBackfill].
     *
     * Why it exists: a channel joined "only for the newsfeed" (td_api.tl
     * `supergroup.is_hidden_from_chat_lists`, set by `toggleChatIsHiddenFromChatLists`) is a
     * member channel that sits in NO chat list. `LoadChats(Main / Archive)` never announces
     * it, so the cold-start ingest — one `chat.lastMessage` per `UpdateNewChat` from the
     * drain — leaves it with no post at all until something new arrives. `getNewsfeed`
     * covers "all channels joined by the current user, including the channels hidden from
     * chat lists" in one server call, newest first, which is exactly the missing slice.
     *
     * Budget: one call, never paginated, never retried within the session, no per-channel
     * fetch. Only messages whose chat is NOT already in [_mainChatIds] / [_archivedChatIds]
     * are ingested — listed channels already got their lead from the drain and the live
     * stream. They go through [ingest], whose album coalesce is offline only (a networked
     * surround fetch per album here would be the fan-out this exception must not become).
     * A failure — FLOOD_WAIT included — is logged and skipped: the posts arrive with the
     * channels' next messages anyway, and the flood gate already holds every other request.
     *
     * The caller ([dev.lyo.hortay.data.newsfeed.NewsfeedRepository]) invokes this only when
     * `is_newsfeed_available` (and Premium, when the server demands it) holds — the method
     * itself is gated only on a successful drain ([_initialSyncDone]) and the per-session
     * flag, which [clear] resets. A call before the drain finished is a no-op that leaves
     * the flag unset, so the next trigger can still run it.
     */
    suspend fun seedNewsfeedChannels() {
        if (!_initialSyncDone.value) return
        if (!newsfeedSeeded.compareAndSet(false, true)) return
        val epoch = sessionEpoch.get()
        val messages = suspendRunCatching {
            td.send(
                TdApi.GetNewsfeed(
                    /* chatFolderId = */ 0,
                    /* fromPosition = */ null,
                    /* fromReadPosition = */ false,
                    /* offset = */ 0,
                    /* limit = */ NEWSFEED_SEED_LIMIT,
                ),
            )
        }.onFailure { err ->
            runCatching { Log.w(TAG, "Newsfeed seed failed (${(err as? TdClient.TdException)?.code}); skipped") }
        }.getOrNull()?.messages?.toList().orEmpty()
        if (messages.isEmpty() || sessionEpoch.get() != epoch) return
        val listed = _mainChatIds.value + _archivedChatIds.value
        messages.asSequence()
            .filter { it.chatId !in listed }
            .groupBy { it.chatId }
            .forEach { (chatId, chatMessages) ->
                if (sessionEpoch.get() != epoch) return
                ingest(chatId, chatMessages)
            }
    }

    /**
     * The channel's pinned messages, newest first, for the channel screen's pinned bar.
     * One `SearchChatMessages(filter = Pinned)` per channel open or pin change — an
     * on-demand call like [loadChannelHistory], never a cold-start fan-out. Empty on
     * failure: a missing bar is better than an error for a secondary surface.
     */
    suspend fun pinnedMessages(chatId: Long): ImmutableList<PinnedPreview> {
        // TDLib may return fewer than `limit` per page, so follow next_from_message_id
        // until it runs out (0) or the cap is reached — one page would undercount "N of M".
        val collected = ArrayList<TdApi.Message>()
        var from = 0L
        var more = true
        while (more && collected.size < PINNED_MAX) {
            val page = runCatching {
                td.send(
                    TdApi.SearchChatMessages(
                        chatId, null, "", null, from, 0, PINNED_FETCH_LIMIT, TdApi.SearchMessagesFilterPinned(),
                    ),
                )
            }.warnUnlessCancelled(TAG, "pinnedMessages($chatId)").getOrNull()
            val messages = page?.messages.orEmpty()
            collected += messages
            from = page?.nextFromMessageId ?: 0L
            more = messages.isNotEmpty() && from != 0L
        }
        return collected.distinctBy { it.id }.take(PINNED_MAX).map(mapper::toPinnedPreview).toPersistentList()
    }

    /**
     * Tells TDLib the user is actively focused on [chatId]. The daemon prioritises updates
     * for this chat, prefetches history and treats subsequent [viewMessages] calls as
     * authoritative. Always pair with [closeChat] when focus moves away. Internally a
     * thin proxy to [ChatPresence] so all OpenChat/CloseChat traffic in the app flows
     * through one place.
     *
     * Returns `false` when the OpenChat failed (refcount already rolled back): the caller
     * must then SKIP its paired [closeChat], which would otherwise release a reference
     * another holder owns. See [ChatPresence.openChat].
     */
    suspend fun openChat(chatId: Long): Boolean = ChatPresence.openChat(td, chatId)

    /**
     * Loads up to [limit] additional history entries for [chatId] and folds them into the
     * shared feed. Used when the user filters to a single channel — a global refresh only
     * fetches a few latest posts per channel, so deep browsing one channel needs more.
     *
     * Single-flight: if a deep load is already in flight for [chatId], all callers await
     * the same [Deferred]. Cooldown: a successful load suppresses re-fetches for
     * [DEEP_LOAD_COOLDOWN_MS] — entering and leaving the channel filter back-to-back no
     * longer triggers a fresh GetChatHistory each time. Failed loads skip the cooldown
     * mark so the next entry retries.
     */
    /**
     * True when [loadChannelHistory] for [chatId] completed successfully within
     * the [DEEP_LOAD_COOLDOWN_MS] window — i.e. the in-memory `_posts` slice for
     * this channel is "warm" (the full per-channel head has landed, not just
     * the cold-start harvest artifact).
     *
     * Used by [dev.lyo.hortay.ui.timeline.ChannelViewModel] to seed
     * `_historyLoading` synchronously on construction: warm re-entry means
     * we already have the full head, so the channel screen lands Ready on
     * frame one without gating through `Resolving`. Cold first entry
     * returns false → the screen stays in `Resolving` until the deep load
     * lands.
     *
     * Note: the channel-open push site
     * ([dev.lyo.hortay.ui.main.MainScaffold]'s `pushChannel`) now awaits
     * [loadChannelHistory] with a short timeout BEFORE pushing
     * [dev.lyo.hortay.data.nav.ChannelKey], so in practice cold cases
     * still mount with a warm slice unless the network is genuinely slow.
     *
     * Read-only against the cooldown map; no side effects.
     */
    fun hasWarmChannelHistory(chatId: Long): Boolean {
        val until = deepLoadCooldownUntilMs[chatId] ?: return false
        return nowMs() < until
    }

    /**
     * @param force Skip the [DEEP_LOAD_COOLDOWN_MS] short-circuit — a user pull-to-refresh
     *   on the channel screen explicitly asks for fresh history. Still single-flight, and
     *   every RPC still goes through [TdClient]'s FLOOD_WAIT gate.
     */
    suspend fun loadChannelHistory(chatId: Long, limit: Int = 80, force: Boolean = false): Result<Unit> {
        val now = nowMs()
        if (!force) {
            deepLoadCooldownUntilMs[chatId]?.let { until ->
                if (now < until) return Result.success(Unit)
            }
        }
        val deferred = deepLoadJobs.computeIfAbsent(chatId) {
            scope.async { runCatching { loadChannelHistoryLocked(chatId, limit) } }
        }
        // Compare-remove on completion, not after await(): if every awaiter is
        // cancelled the old post-await `deepLoadJobs.remove` never ran, leaving the
        // finished Deferred cached — the next caller would await() a completed
        // result once (stale). invokeOnCompletion fires regardless of who is (or
        // isn't) still awaiting; the 2-arg remove only drops the entry if it's
        // still this exact Deferred (a fresh computeIfAbsent may already have
        // replaced it). Registered OUTSIDE computeIfAbsent's mapping function: an
        // already-completed Deferred runs the handler synchronously, and doing that
        // inside the mapping function re-enters the same ConcurrentHashMap bin —
        // "Recursive update" IllegalStateException. Duplicate registrations from
        // concurrent awaiters are harmless (compare-remove is idempotent).
        deferred.invokeOnCompletion { deepLoadJobs.remove(chatId, deferred) }
        val result = deferred.await()
        // Mark cooldown only if we actually loaded posts. A "successful empty
        // batch" result (chat became inaccessible mid-load, transient TDLib
        // reject swallowed by getOrNull, GetChatHistory returned empty list)
        // shouldn't pin the channel out of fetches for 60 s — the user might
        // have just joined and is waiting for first content. The
        // [Result<Boolean>] contract: true = at least one mapped post landed,
        // false = success-shaped no-op.
        if (result.getOrNull() == true) {
            deepLoadCooldownUntilMs[chatId] = nowMs() + DEEP_LOAD_COOLDOWN_MS
        }
        return result
            .map { Unit }
            .warnUnlessCancelled(TAG, "loadChannelHistory($chatId)")
            .onFailure { it.surfaceTo(userMessages, res, dev.lyo.hortay.R.string.op_load_channel, connection.value) }
    }

    private suspend fun loadChannelHistoryLocked(chatId: Long, limit: Int): Boolean {
        val epoch = sessionEpoch.get()
        val chat = registry.cachedChat(chatId) ?: td.send(TdApi.GetChat(chatId)).also(registry::rememberChat)
        if (!chat.isChannel()) return false

        // TDLib chooses how many messages a GetChatHistory page returns — on a cold
        // cache the first page is often just the locally-known tail (1-2 messages).
        // Treating that as "loaded" pinned the channel behind DEEP_LOAD_COOLDOWN_MS
        // with a single post. Walk back from the oldest message seen until [limit]
        // distinct messages arrived, a page brings nothing new, or the attempt cap
        // hits. Each page is folded as it lands so the push-side prefetch await
        // (CHANNEL_PUSH_PREFETCH_TIMEOUT_MS) sees the first page without waiting
        // for the whole walk. On-demand single-channel open: one chat at a time,
        // so these networked fetches stay within the FLOOD_WAIT budget.
        //
        // A follow-up page with nothing new (empty, or only the inclusive boundary
        // message) is the same cold-cache under-return [loadOlder] retries via
        // OLDER_ANCHOR_ONLY_FETCH_ATTEMPTS: TDLib serves the locally-known anchor and
        // fetches the server slice for the repeat. Ending the walk on it left a channel
        // the account isn't a member of (whose local history is just `lastMessage`)
        // with ONE post behind the deep-load cooldown. So when the walk holds only that
        // anchor, the first nothing-new page is re-asked once after a short delay; a walk
        // that already landed more posts ends as before, so a burst of user-driven loads
        // never spends the extra call (the shared 30-per-30 s GetChatHistory budget).
        // Still capped by CHANNEL_HISTORY_FETCH_ATTEMPTS calls in total.
        val seenIds = HashSet<Long>()
        var fromMessageId = 0L
        var landed = false
        var pages = 0
        var keepWalking = true
        var retriedNothingNew = false
        while (keepWalking && pages++ < CHANNEL_HISTORY_FETCH_ATTEMPTS) {
            val page = td.send(TdApi.GetChatHistory(chatId, fromMessageId, 0, limit, false))
                .messages.orEmpty()
                .filter { seenIds.add(it.id) }
            if (page.isEmpty()) {
                if (retriedNothingNew || seenIds.size > 1 || pages >= CHANNEL_HISTORY_FETCH_ATTEMPTS) {
                    keepWalking = false
                } else {
                    retriedNothingNew = true
                    delay(OLDER_ANCHOR_ONLY_RETRY_DELAY_MS)
                }
            } else {
                retriedNothingNew = false
                val raw = albums.coalesce(chatId, page, onlyLocal = false)
                val replyBudget = ReplyNetworkBudget(PAGE_REPLY_NETWORK_BUDGET)
                val mappedPage = raw.map { mapper.toChannelPost(it, chat, replyBudget = replyBudget) }
                // Session-epoch guard (see [ingest]): a logout that wiped the feed while
                // the networked fetch above was in flight must not re-inject account A's
                // history.
                if (sessionEpoch.get() != epoch) return false
                val mapped = mappedPage.withoutRecentlyDeleted()
                if (mapped.isNotEmpty()) {
                    // A logout that landed between the check above and the CAS: the page
                    // was not written, and the walk must not record runs for a wiped pool.
                    if (!updatePostsInSession(epoch) { current -> foldRawIntoCurrent(current, mapped) }) return false
                    landed = true
                }
                // The walk starts at the newest message and each page continues from the
                // oldest one seen, so everything it saw is one contiguous head run.
                ranges.recordHead(chatId, seenIds.min(), seenIds.max())
                keepWalking = seenIds.size < limit
                fromMessageId = seenIds.min()
            }
        }
        return landed
    }

    /**
     * Load a window of history centered on [anchorMessageId]. Used when the user follows
     * a deep link to a specific old message — that message lives below the
     * [loadChannelHistory] head load, so we have to ask TDLib for the context around the
     * anchor explicitly.
     *
     * Canonical TDLib pattern (per docs on `GetChatHistory`):
     *   - `fromMessageId = anchorMessageId` — pivot.
     *   - `offset = -limit / 2` — fetch `limit/2` messages newer than the anchor and
     *     `limit/2` older. Negative offset is TDLib's "go forward in time" operator.
     *   - `onlyLocal = false` — allow a server round-trip; the whole point is to load
     *     messages that aren't in our local cache.
     *
     * Returns true if at least one mapped post landed, mirroring [loadChannelHistory]'s
     * contract (so callers can branch on emptiness — chat became inaccessible,
     * permission revoked, etc.).
     */
    suspend fun loadHistoryAround(chatId: Long, anchorMessageId: Long, limit: Int = 80): Boolean {
        val epoch = sessionEpoch.get()
        val chat = registry.chat(chatId) ?: return false
        if (!chat.isChannel()) return false

        // Prime TDLib's local cache for the anchor BEFORE the history fetch. Per
        // Aliaksei Levin on tdlib/td#702: when TDLib has `have_full_history = true`
        // locally but the anchor isn't in the local DB,
        // `GetChatHistory(fromMessageId = anchor)` enters the "Have a gap near
        // message to get chat history from" loop and returns just the read-cursor
        // message — the anchor itself is silently missing from the response, the
        // around-load lands empty, and the deep-link UI falls through to Missing.
        // `GetMessage` forces the daemon to fetch the specific message into local
        // DB (or returns it from cache if already present); the subsequent
        // `GetChatHistory` then has a valid iterator point to walk back from.
        // Cheap when the anchor is already cached (offline lookup), one server
        // round-trip when it isn't.
        runCatching { td.send(TdApi.GetMessage(chatId, anchorMessageId)) }
            .warnUnlessCancelled(TAG, "loadHistoryAround/getMessage($chatId, $anchorMessageId)")

        val history = runCatching {
            td.send(TdApi.GetChatHistory(chatId, anchorMessageId, -(limit / 2), limit, false))
        }
            .warnUnlessCancelled(TAG, "loadHistoryAround($chatId, $anchorMessageId)")
            .getOrNull() ?: return false
        // On-demand deep-link / next-unread jump: networked surround fetch is fine.
        val window = history.messages.orEmpty().toList()
        val raw = albums.coalesce(chatId, window, onlyLocal = false)
        val replyBudget = ReplyNetworkBudget(PAGE_REPLY_NETWORK_BUDGET)
        val mappedAll = raw.map { mapper.toChannelPost(it, chat, replyBudget = replyBudget) }
        if (mappedAll.isEmpty()) return false

        // Session-epoch guard (see [ingest]): don't re-inject a logged-out account's
        // history if a logout landed during the networked fetch above.
        if (sessionEpoch.get() != epoch) return false
        // The window is one contiguous run — usually an island below the head run, which
        // [loadOlder] (anchored in it) and [loadNewerGap] can grow without skipping the
        // stretch between the two.
        if (window.isNotEmpty()) ranges.record(chatId, window.minOf { it.id }, window.maxOf { it.id })
        val mapped = mappedAll.withoutRecentlyDeleted()
        if (mapped.isEmpty()) return false
        return updatePostsInSession(epoch) { current -> foldRawIntoCurrent(current, mapped) }
    }

    suspend fun closeChat(chatId: Long) = ChatPresence.closeChat(td, chatId)

    /**
     * Per-channel end of history: the cursor below which [loadOlder] found no older message
     * (the channel's first post). Sticky for the session, so an over-eager scroll listener
     * stops pinging; a cursor above it (a run higher up with a gap below) still pages.
     */
    private val pageEndedAt = ConcurrentHashMap<Long, Long>()

    /**
     * Permanently deleted `(chatId, messageId)` → expiry (epoch ms). Each update type
     * has its own collector, so an `UpdateDeleteMessages` can be processed BEFORE the
     * ingest of the same message — notably an album parked in the 1 s debounce
     * buffer, or an `UpdateChatLastMessage` ingest suspended on GetChat. Without
     * this ledger the delete found nothing to remove and the late ingest resurrected
     * the post until restart. [ingest] drops any raw message still in the ledger, and
     * every path that publishes fetched / ingested posts (ingest, channel history,
     * [loadOlder], [loadHistoryAround], album repair, snapshot merge) re-filters through
     * [withoutRecentlyDeleted] right before its `_posts.update`.
     */
    private val recentlyDeleted = ConcurrentHashMap<Pair<Long, Long>, Long>()

    private fun rememberDeleted(chatId: Long, messageIds: LongArray) {
        val now = nowMs()
        if (recentlyDeleted.size > RECENTLY_DELETED_MAX) {
            recentlyDeleted.entries.removeIf { it.value < now }
        }
        val expiry = now + RECENTLY_DELETED_TTL_MS
        for (id in messageIds) recentlyDeleted[chatId to id] = expiry
    }

    private fun isRecentlyDeleted(chatId: Long, messageId: Long): Boolean {
        if (recentlyDeleted.isEmpty()) return false
        val expiry = recentlyDeleted[chatId to messageId] ?: return false
        return expiry >= nowMs()
    }

    /**
     * Drop cards whose anchor sits in [recentlyDeleted]. Call it on the mapped list
     * IMMEDIATELY before each `_posts.update` that publishes fetched / ingested posts —
     * after the last suspend point (mapper, album coalesce, GetChatHistory), because an
     * `UpdateDeleteMessages` processed during those suspensions found nothing to remove
     * and the publication would resurrect the post. Computed outside the update lambda:
     * the ledger is mutable shared state, so reading it inside would make the lambda
     * impure.
     */
    private fun List<TimelinePost>.withoutRecentlyDeleted(): List<TimelinePost> =
        if (recentlyDeleted.isEmpty()) this else filterNot { isRecentlyDeleted(it.chatId, it.id) }

    /** Single-flight per (chat, resolved cursor) — see [loadOlder]. */
    private val pageJobs = ConcurrentHashMap<Pair<Long, Long>, Deferred<Result<Int>>>()

    /** Single-flight per (chat, gap edge) — see [loadNewerGap]. */
    private val newerJobs = ConcurrentHashMap<Pair<Long, Long>, Deferred<Result<Int>>>()

    /**
     * Pull older posts for a channel: ONE user-driven `GetChatHistory` page (a few more only
     * when a page yields no card, [OLDER_PAGE_SKIP_ATTEMPTS]) below the history run the
     * reader is in. Used when the user scrolls near the older edge of a single-channel feed,
     * and to fill a [HistoryGap] from above.
     *
     * @param anchorMessageId a post in the run to extend — the run that holds it ([ranges]) is
     *   paged from its oldest RAW message. Null = the oldest post the pool holds for the chat
     *   (the bottom of the list). An anchor no page has covered yet (a cold-start
     *   `lastMessage`, a snapshot post) is paged from itself, and the page then forms a run.
     *
     * Paging from the run, not from the chat's oldest post anywhere in the pool, is what
     * keeps a jump island ([loadHistoryAround]) or an old snapshot post from making the
     * stretch above it unreachable: a gap between two runs stays a [HistoryGap] the screen
     * can fill, instead of being paged past.
     *
     * Returns the number of newly added posts. Single-flight per resolved cursor + sticky
     * end-of-history so an over-eager scroll listener can't fan out duplicate round-trips
     * and won't keep pinging TDLib once the channel has nothing older to give.
     */
    suspend fun loadOlder(chatId: Long, limit: Int = 30, anchorMessageId: Long? = null): Int {
        val cursor = olderCursor(chatId, anchorMessageId) ?: return 0
        pageEndedAt[chatId]?.let { end -> if (cursor <= end) return 0 }
        val key = chatId to cursor
        val deferred = pageJobs.computeIfAbsent(key) {
            scope.async {
                runCatching { loadOlderLocked(chatId, cursor, limit) }
            }
        }
        // Compare-remove on completion, registered OUTSIDE the mapping function —
        // see [loadChannelHistory] for both halves of the rationale (stale completed
        // Deferred on all-awaiters-cancelled; "Recursive update" ISE if the handler
        // fires synchronously inside computeIfAbsent).
        deferred.invokeOnCompletion { pageJobs.remove(key, deferred) }
        val result = deferred.await()
        return result
            .warnUnlessCancelled(TAG, "loadOlder($chatId)")
            .onFailure { it.surfaceTo(userMessages, res, dev.lyo.hortay.R.string.op_load_older, connection.value) }
            .getOrDefault(0)
    }

    /**
     * Where [loadOlder] pages from: the oldest raw message of the run holding the anchor (or,
     * without an anchor, the chat's oldest pooled post), else the anchor itself. Paging from
     * the run's oldest RAW message, not the oldest card: a page made only of album siblings /
     * unsupported / service messages adds zero cards, and re-anchoring on the card id would
     * fetch that same page forever. Null when the chat has no post to anchor on.
     */
    private fun olderCursor(chatId: Long, anchorMessageId: Long?): Long? {
        val anchor = anchorMessageId ?: _posts.value
            .asSequence()
            .filter { it.chatId == chatId }
            .minOfOrNull { it.id }
            ?: return null
        return ranges.containing(chatId, anchor)?.low ?: anchor
    }

    private suspend fun loadOlderLocked(chatId: Long, startCursor: Long, limit: Int): Int {
        val epoch = sessionEpoch.get()
        val chat = registry.cachedChat(chatId) ?: td.send(TdApi.GetChat(chatId)).also(registry::rememberChat)
        if (!chat.isChannel()) return 0

        var cursor = startCursor
        var added = 0
        var pages = 0
        while (pages++ < OLDER_PAGE_SKIP_ATTEMPTS) {
            val pageCursor = cursor
            suspend fun fetchPage() = td.send(
                TdApi.GetChatHistory(
                    chatId,
                    /* fromMessageId */ pageCursor,
                    /* offset */ 0,
                    limit,
                    /* onlyLocal */ false,
                ),
            ).messages.orEmpty()
            var messages = fetchPage()
            // An anchor-only page (the inclusive boundary message and nothing older) is
            // ambiguous: it is what TDLib returns at the channel's first-ever post, but
            // ALSO what a cold history cache serves on the first pass — the locally-known
            // anchor only, the server slice arriving on a repeat (same under-return
            // [performAlbumRepair] retries via ALBUM_REPAIR_FETCH_ATTEMPTS). Declaring
            // the end on the first such page put the chat in [pageEndedAt] for the whole
            // session, so older paging never worked again. Repeat it a bounded number of
            // times; one chat, user-driven, so no fan-out.
            var attempt = 1
            while (
                attempt < OLDER_ANCHOR_ONLY_FETCH_ATTEMPTS &&
                messages.isNotEmpty() && messages.none { it.id < pageCursor }
            ) {
                delay(OLDER_ANCHOR_ONLY_RETRY_DELAY_MS)
                messages = fetchPage()
                attempt++
            }
            // End of history = no message strictly older than the cursor. A plain
            // `isEmpty()` isn't enough: GetChatHistory(fromMessageId, offset=0, …) can
            // be INCLUSIVE on the boundary message, so at the channel's first-ever post
            // TDLib keeps returning that one message in a non-empty page.
            val raw = messages.filter { it.id < pageCursor }
            if (raw.isEmpty()) {
                if (sessionEpoch.get() != epoch) return 0
                // Nothing older, yet a run below: everything between was deleted, so the
                // two runs touch. Otherwise this is the channel's first post.
                val below = ranges.of(chatId).firstOrNull { it.high < pageCursor }
                if (below != null) {
                    ranges.record(chatId, below.low, pageCursor)
                } else {
                    pageEndedAt.merge(chatId, pageCursor) { a, b -> maxOf(a, b) }
                }
                return added
            }
            cursor = raw.minOf { it.id }
            // Pagination scroll-down inside one channel: networked surround fetch is fine.
            val coalesced = albums.coalesce(chatId, raw, onlyLocal = false)
            val replyBudget = ReplyNetworkBudget(PAGE_REPLY_NETWORK_BUDGET)
            val mappedPage = coalesced.map { mapper.toChannelPost(it, chat, replyBudget = replyBudget) }

            // Session-epoch guard (see [ingest]): a logout during the fetch above must not
            // re-inject the previous account's older posts into the wiped feed.
            if (sessionEpoch.get() != epoch) return 0
            // The page runs from its cursor down without a hole: extend (or start) the run.
            ranges.record(chatId, cursor, pageCursor)
            val mapped = mappedPage.withoutRecentlyDeleted()
            var prevChannelSize = 0
            var nextChannelSize = 0
            // Not applied = a logout won the CAS after the check above; the sizes then hold
            // the first attempt's counts against the previous account's pool.
            val applied = updatePostsInSession(epoch) { current ->
                prevChannelSize = current.count { it.chatId == chatId }
                val result = foldRawIntoCurrent(current, mapped)
                nextChannelSize = result.count { it.chatId == chatId }
                result
            }
            if (!applied) return 0
            // chatId-specific cardinality (not whole-feed delta) keeps unrelated ingest
            // racing alongside this update from masking the real count.
            added += (nextChannelSize - prevChannelSize).coerceAtLeast(0)
            // A page of only non-card messages added nothing visible — keep walking
            // (bounded) so the scroll listener gets content instead of a dead end.
            if (added > 0) break
        }
        return added
    }

    /**
     * Fill a [HistoryGap] from below: ONE user-driven `GetChatHistory` page of messages newer
     * than the top of the run holding [anchorMessageId] (a jump island's newest post). The
     * page starts at that message and goes forward in time (negative offset — td_api.tl
     * `getChatHistory`: "a negative offset up to 99 to get additionally some newer
     * messages"), so it extends the run upward; once it reaches the run above, the two merge
     * and the gap is gone. A no-op for the head run (nothing newer to fetch) and for an
     * anchor no page has covered.
     *
     * On-demand only — the channel screen calls it when the reader reaches the gap's edge,
     * never in a loop — and counted in the shared history window like every networked
     * `GetChatHistory` ([TdClient.send]). Returns the number of newly added posts.
     */
    suspend fun loadNewerGap(chatId: Long, anchorMessageId: Long, limit: Int = 30): Int {
        val range = ranges.containing(chatId, anchorMessageId) ?: return 0
        if (range.open) return 0
        val key = chatId to range.high
        val deferred = newerJobs.computeIfAbsent(key) {
            scope.async { runCatching { loadNewerGapLocked(chatId, range.high, limit) } }
        }
        deferred.invokeOnCompletion { newerJobs.remove(key, deferred) }
        return deferred.await()
            .warnUnlessCancelled(TAG, "loadNewerGap($chatId)")
            .onFailure { it.surfaceTo(userMessages, res, dev.lyo.hortay.R.string.op_load_channel, connection.value) }
            .getOrDefault(0)
    }

    private suspend fun loadNewerGapLocked(chatId: Long, fromMessageId: Long, limit: Int): Int {
        val epoch = sessionEpoch.get()
        val chat = registry.cachedChat(chatId) ?: td.send(TdApi.GetChat(chatId)).also(registry::rememberChat)
        if (!chat.isChannel()) return 0
        val pageSize = limit.coerceIn(2, MAX_HISTORY_PAGE)
        val messages = td.send(
            TdApi.GetChatHistory(
                chatId,
                /* fromMessageId */ fromMessageId,
                /* offset */ -(pageSize - 1),
                pageSize,
                /* onlyLocal */ false,
            ),
        ).messages.orEmpty()
        // The page holds the start message and up to pageSize - 1 newer ones; anything older
        // it may carry belongs to the run already loaded.
        val raw = messages.filter { it.id >= fromMessageId }
        if (raw.none { it.id > fromMessageId }) return 0
        val coalesced = albums.coalesce(chatId, raw, onlyLocal = false)
        val replyBudget = ReplyNetworkBudget(PAGE_REPLY_NETWORK_BUDGET)
        val mappedPage = coalesced.map { mapper.toChannelPost(it, chat, replyBudget = replyBudget) }
        if (sessionEpoch.get() != epoch) return 0
        ranges.record(chatId, fromMessageId, raw.maxOf { it.id })
        val mapped = mappedPage.withoutRecentlyDeleted()
        var prevChannelSize = 0
        var nextChannelSize = 0
        // Not applied = a logout won the CAS; the captured sizes are the previous pool's.
        val applied = updatePostsInSession(epoch) { current ->
            prevChannelSize = current.count { it.chatId == chatId }
            val result = foldRawIntoCurrent(current, mapped)
            nextChannelSize = result.count { it.chatId == chatId }
            result
        }
        if (!applied) return 0
        return (nextChannelSize - prevChannelSize).coerceAtLeast(0)
    }

    /**
     * Full-text search inside a single channel. Returns mapped posts ordered newest-first,
     * which is how `SearchChatMessages` itself returns them — TDLib already paginates with
     * the offset/limit we pass, so the search itself is a single round-trip.
     *
     * Coalesces fragments from the same media album from TDLib's local store, so a hit on a
     * caption-bearing photo doesn't appear without its sibling photos when they are cached;
     * the top [SEARCH_ALBUM_NETWORK_BUDGET] album hits still not provably complete are
     * completed over the network, within [ALBUM_COMPLETION_WINDOW_CEILING]. A search hit is
     * not in the feed pool, so no Layer-2 repair would ever complete it later.
     */
    suspend fun searchInChannel(chatId: Long, query: String, limit: Int = 50): Result<ImmutableList<TimelinePost>> {
        if (query.isBlank()) return Result.success(persistentListOf())
        val chat = registry.cachedChat(chatId) ?: runCatching { td.send(TdApi.GetChat(chatId)) }
            .warnUnlessCancelled(TAG, "searchInChannel/getChat")
            .onFailure { it.surfaceTo(userMessages, res, dev.lyo.hortay.R.string.op_search, connection.value) }
            .getOrElse { return Result.failure(it) }
            .also(registry::rememberChat)
        // Search failures used to be silently swallowed → empty list, leaving the
        // user wondering whether the channel really has nothing matching or
        // whether the query failed (FLOOD_WAIT, transient TDLib reject…).
        // The message bus says why it failed; the caller shows a retry instead of "no results".
        val result = runCatching {
            td.send(
                TdApi.SearchChatMessages(
                    chatId,
                    /* topicId */ null,
                    query,
                    /* senderId */ null,
                    /* fromMessageId */ 0,
                    /* offset */ 0,
                    limit,
                    /* filter */ null,
                ),
            )
        }
            .warnUnlessCancelled(TAG, "searchInChannel")
            .onFailure { it.surfaceTo(userMessages, res, dev.lyo.hortay.R.string.op_search, connection.value) }
            .getOrElse { return Result.failure(it) }

        val raw = result.messages.orEmpty().toList()
        // Albums complete from the local DB first; then only the first
        // [SEARCH_ALBUM_NETWORK_BUDGET] hits (newest first — the ones on screen) whose album
        // is still not provably complete get the surround GetChatHistory, each skipped once
        // the shared history window reaches [ALBUM_COMPLETION_WINDOW_CEILING]. The
        // unbudgeted networked coalesce sent one GetChatHistory per album fragment in the
        // hits — 30-50 per keystroke on a photo channel, past the server's 30-per-30 s
        // history budget, so typing a query earned an account-wide FLOOD_WAIT; offline-only
        // left a hit showing one photo of its album with nothing to complete it, since
        // results live outside the feed pool the Layer-2 repair rewrites. A query now costs
        // at most the budget, and the window ceiling bounds a fast typist's run of queries.
        // The caller (ChannelViewModel's flatMapLatest) cancels a superseded query, which
        // cancels its fetches still waiting for a permit.
        val coalesced = albums.coalesceWithProof(
            chatId,
            raw,
            maxNetworked = SEARCH_ALBUM_NETWORK_BUDGET,
            newestKnownId = newestKnownId(chatId),
        ).messages
        // Offline reply previews: a hit list replying to messages missing locally would
        // otherwise send one GetMessage per hit (up to 50) before the list could show; the
        // quote peek still reads the parent on a tap.
        val mapped = coalesced.map { mapper.toChannelPost(it, chat, networkReplies = false) }
        return Result.success(PostFilterStrategy.apply(mapped).toImmutableList())
    }

    /**
     * Telegram's AI summary of a long post (td_api.tl `summarizeMessage`, offered only for
     * messages with a non-empty `summary_language_code`), translated into [languageCode]
     * when it differs from the post's language. Null on failure, which is surfaced to the
     * message bus like other user-initiated operations.
     */
    suspend fun summarize(chatId: Long, messageId: Long, languageCode: String): String? =
        runCatching { td.send(TdApi.SummarizeMessage(chatId, messageId, languageCode, "")) }
            .warnUnlessCancelled(TAG, "summarize")
            .onFailure { it.surfaceTo(userMessages, res, dev.lyo.hortay.R.string.op_summarize, connection.value) }
            .getOrNull()?.text?.takeIf { it.isNotBlank() }

    /**
     * Full-text search across every channel the user follows, newest first — one
     * `searchMessages` call (td_api.tl: "Searches for messages in all chats except secret
     * chats"), narrowed to channels by its chat-type filter so private chats and groups
     * never surface in a channel reader. Albums are completed from the local DB only, so
     * a page of hits costs a single server round-trip.
     */
    suspend fun searchAllChannels(query: String, limit: Int = 50): List<TimelinePost> {
        if (query.isBlank()) return emptyList()
        val result = runCatching {
            td.send(
                TdApi.SearchMessages(
                    /* chatList */ null,
                    query,
                    /* offset */ "",
                    limit,
                    /* filter */ null,
                    TdApi.SearchMessagesChatTypeFilterChannel(),
                    /* minDate */ 0,
                    /* maxDate */ 0,
                ),
            )
        }
            .warnUnlessCancelled(TAG, "searchAllChannels")
            .onFailure { it.surfaceTo(userMessages, res, dev.lyo.hortay.R.string.op_search_all, connection.value) }
            .getOrNull() ?: return emptyList()

        return mapForeignMessages(result.messages.orEmpty().toList(), keepOrder = false)
    }

    /**
     * Maps messages from chats that may lie outside the feed pool — search hits, Telegram's
     * recommended newsfeed — into cards, WITHOUT writing them to [_posts]. Recommended posts
     * come from channels the account never joined; folding them into the pool would put
     * them into the merged feed, the snapshot, read cursors and the widget.
     *
     * Per chat: the cached chat, else ONE offline `GetChat` (remembered in the registry so
     * the mapper's lookups hit), then the album coalesce from the local DB only — a list of
     * up to 50 recommendations or hits from as many channels must never become a networked
     * `GetChatHistory` per album (the FLOOD_WAIT fan-out the cold-start contract forbids).
     * Album members passed as several messages, or completed locally, merge into ONE card
     * ([PostFilterStrategy]); a message listed twice maps once.
     *
     * [keepOrder] = `true` keeps the input order — recommendations are ranked, and the rank is
     * the order: a card sits where its first (lowest-index) message stood. `false` sorts
     * newest first, as search shows its hits. A chat that can't be resolved drops its
     * messages; a logout while this suspends returns an empty list.
     */
    suspend fun mapForeignMessages(
        messages: List<TdApi.Message>,
        keepOrder: Boolean = true,
    ): List<TimelinePost> {
        if (messages.isEmpty()) return emptyList()
        val epoch = sessionEpoch.get()
        val unique = messages.distinctBy { it.chatId to it.id }
        val inputIndex = HashMap<Pair<Long, Long>, Int>(unique.size * 2)
        unique.forEachIndexed { i, m -> inputIndex.putIfAbsent(m.chatId to m.id, i) }
        val out = ArrayList<TimelinePost>(unique.size)
        for ((chatId, chatMessages) in unique.groupBy { it.chatId }) {
            val chat = registry.cachedChat(chatId) ?: runCatching { td.send(TdApi.GetChat(chatId)) }
                .warnUnlessCancelled(TAG, "mapForeignMessages/getChat")
                .getOrNull()?.also(registry::rememberChat) ?: continue
            albums.coalesce(chatId, chatMessages, onlyLocal = true)
                .distinctBy { it.id }
                // Offline reply previews, as for the album coalesce above: a list must not
                // cost a GetMessage per uncached reply target.
                .mapTo(out) { mapper.toChannelPost(it, chat, networkReplies = false) }
        }
        if (sessionEpoch.get() != epoch) return emptyList()
        if (!keepOrder) {
            out.sortWith(compareByDescending<TimelinePost> { it.date }.thenByDescending { it.id })
            return PostFilterStrategy.apply(out)
        }
        val merged = PostFilterStrategy.apply(out)
        // A card's position is the earliest input index among its own id and its album
        // members; a sibling the local coalesce added has no index and doesn't count.
        fun rankOf(post: TimelinePost): Int {
            var best = inputIndex[post.chatId to post.id] ?: Int.MAX_VALUE
            for (id in post.albumMessageIds) {
                val i = inputIndex[post.chatId to id] ?: continue
                if (i < best) best = i
            }
            return best
        }
        return merged.sortedBy(::rankOf)
    }

    /**
     * Registers that the user has seen the given messages in [chatId]. Bumps the
     * server-side view counter AND advances [TdApi.Chat.lastReadInboxMessageId] —
     * i.e. the channel's unread badge in the official Telegram client clears as the
     * user reads here.
     *
     * Maintainer-aligned design (TDLib's `Aliaksei Levin` aka levlam):
     *   - tdlib/td#2695: "Usually, users have at most one chat opened." → we DO NOT
     *     hold OpenChat for every visible chat in the global feed; only the focused
     *     chat in TimelineScreen and the active channel-filter screen open their
     *     single chat (see [openChat]). Multi-open is a fight against the API design
     *     and risks burst FLOOD_WAIT on a 200-channel scroll.
     *   - tdlib/td#46 + tdlib/td#219: when the chat isn't opened, the canonical way to
     *     advance read state is `force_read=true` on `ViewMessages`. That's the
     *     non-focused case in the merged feed.
     *   - tdlib/td#136: `ViewMessages` is filtered server-side to messages TDLib
     *     considers "seen" (since 1.3.0), so calling it for a viewport-stable batch is
     *     safe even if the user only briefly glanced.
     *   - tdlib/td#2312: "Only a few messages can be viewed in a time." Caller must
     *     batch sensibly — TimelineScreen passes the visible viewport (3-7 posts), well
     *     within bounds. Do NOT bulk-ack the whole feed from this function.
     *   - `force_read` flag is decided per-call from [ChatPresence.isOpen] rather than
     *     hardcoded `true`: for an OPEN chat (focus-tracker or ChannelScreen target),
     *     `force_read=true` is API misuse — the documented contract scopes the flag
     *     to closed chats only, and observed TDLib behaviour (per the tdlib/td#2312
     *     thread) is to deprioritise the interaction-info stream when the daemon
     *     treats the call as a background batch-ack. With `force_read=false` on open
     *     chats, reaction / view / reply updates flow live; with `force_read=true` on
     *     closed chats, read state still advances even though we won't see live
     *     reactions for those posts. The branching lives here because it's a TDLib
     *     contract detail, not a UX policy.
     *
     * For album posts: [TimelinePost.id] is the oldest album member's id, which matches
     * tdlib/td#2312's note that "only the first message in an album can receive
     * reactions" — the same id is the canonical one for view/read tracking too.
     *
     * The dwell gate (≥1s viewport-stable before this is called) lives in
     * [TimelineScreen]: that's a UX policy, not a TDLib invariant, so it stays at the
     * call site.
     *
     * **Optimistic local advance.** Before the RPC we advance [_chatReadCursors] to the
     * highest id in [messageIds] (monotonic — see [advanceReadCursor]). The cursor is the
     * single source of truth the UI reads (unread strip, ↓N counter, next-unread jump
     * target), and the only other producer — TDLib's `UpdateChatReadInbox` echo — is
     * monotonic-clamped too, so the echo reconciles as a no-op when it lands. Without this
     * the cursor moved ONLY on the server round-trip; with `force_read=false` on an open
     * (focused) chat TDLib defers that echo, so the read posts stayed lit and the
     * next-unread pill kept re-landing on the same post until something else churned the
     * feed. This mirrors guest mode (`WebRepository.markChannelRead` writes the cursor
     * locally) and the optimistic reaction flips elsewhere in the app.
     */
    /**
     * The user played voice message / round video [messageId] in [chatId]: tell TDLib, which
     * marks it listened (`is_listened` / `is_viewed`) for every client and echoes
     * `UpdateMessageContentOpened`, folded in by [onUpdate]. Called once per message by the
     * audio session on the first Playing of that message — a user action, one call, never a
     * sweep. A failure is logged, never thrown; the session's optimistic mark keeps the dot
     * off for this run either way.
     */
    suspend fun openMessageContent(chatId: Long, messageId: Long) {
        runCatching { td.send(TdApi.OpenMessageContent(chatId, messageId)) }
            .warnUnlessCancelled(TAG, "openMessageContent($chatId, $messageId)")
    }

    suspend fun viewMessages(chatId: Long, messageIds: List<Long>) {
        val ids = withoutHydratedSaved(chatId, messageIds)
        if (ids.isEmpty()) return
        viewMessagesNow(chatId, ids)
    }

    /**
     * Drops the ids of saved posts shown only through [_savedHydrated] — an old bookmark read
     * back from the local store, outside the pool. Reading it in Saved must not move the
     * channel's read cursor (the server's is a max watermark, so it would mark every older
     * unread post read). A pooled copy of the same post is a normal post again.
     */
    private fun withoutHydratedSaved(chatId: Long, messageIds: List<Long>): List<Long> {
        val hydrated = _savedHydrated.value
        if (hydrated.isEmpty()) return messageIds
        val hydratedIds = HashSet<Long>()
        for (p in hydrated.values) {
            if (p.chatId != chatId) continue
            hydratedIds += p.id
            hydratedIds += p.albumMessageIds
        }
        if (hydratedIds.isEmpty()) return messageIds
        val pooled = HashSet<Long>()
        for (p in _posts.value) {
            if (p.chatId != chatId) continue
            pooled += p.id
            pooled += p.albumMessageIds
        }
        return messageIds.filter { it !in hydratedIds || it in pooled }
    }

    private suspend fun viewMessagesNow(chatId: Long, messageIds: List<Long>) {
        messageIds.maxOrNull()?.let { newest ->
            advanceReadCursor(chatId, newest)
            // A followed (not joined) channel has no server read cursor: the store's local
            // one is the only record. ViewMessages below still goes out — it counts views.
            if (newest > 0L && chatId in followedChatIds.value) onFollowedRead(chatId, newest)
        }
        // See KDoc: closed → force_read=true (advances read state via the documented
        // closed-chat path); open → force_read=false (canonical "user is actively
        // reading", which is what gates the interaction-info stream we depend on for live
        // reactions / views / replies). Decided when the request is built, AFTER the
        // FLOOD_WAIT gate: OpenChat / CloseChat bypass the gate, so the chat's presence can
        // flip while this call waits there, and a flag read before the wait sent a chat
        // closed meanwhile with force_read=false — the server never advanced its cursor
        // while the local one above already had.
        //
        // Sent from the session scope: the caller's composition is usually gone before the
        // gate opens, and an ack cancelled with it left the post unread on the server.
        viewAcks.ack(chatId, messageIds)
    }

    /**
     * "Mark all as read": advances the read position of every channel in [chatIds] that
     * still has unread posts to its newest message. Returns how many channels were acked.
     *
     * One `ViewMessages` per channel carrying only that channel's last message id — the
     * server reads everything up to the highest viewed id, so this stays inside the
     * "few messages per call" rule in the [viewMessages] KDoc. `ReadChatList` would be a
     * single call, but it also reads every private chat and group in the list, which a
     * channel reader has no business touching.
     *
     * The newest id comes from `GetChat` (a local read of TDLib's live chat object — the
     * registry's copy can be older than the last `UpdateChatLastMessage`). Calls are
     * spaced by [MARK_READ_SPACING_MS] so a few hundred channels trickle out instead of
     * landing as one burst; the central FLOOD_WAIT gate still applies on top. Suspends
     * until done — launch it in the session scope so logout cancels it.
     *
     * Unlike the dwell ack in [viewMessages], the local cursor moves only AFTER TDLib
     * accepted the call: a channel whose ack failed must keep its unread badge rather
     * than read as done here while Telegram still shows it unread. A failed call is
     * retried once — a FLOOD_WAIT reply arms the central gate, so the retry waits the
     * penalty out instead of walking back into it. A second confirmation while a run is
     * still trickling out is ignored (returns 0) — one channel's own action (a row swipe,
     * the channel card) goes through [markChannelRead] instead, which a bulk run never
     * blocks or drops.
     *
     * Followed (not joined) channels take a local branch: Telegram keeps no unread count or
     * read cursor for them, so [_chatUnreadCounts] would skip them forever. Their local
     * cursor moves to the newest post the feed holds for the chat, persisted through
     * [onFollowedRead]; no server call.
     */
    suspend fun markChannelsRead(chatIds: Collection<Long>): Int {
        if (!markReadMutex.tryLock()) return 0
        try {
            return ackChannelsRead(chatIds)
        } finally {
            markReadMutex.unlock()
        }
    }

    /** [FeedSource.markAllRead]: [markChannelsRead]; Telegram's acks have no undo. */
    override suspend fun markAllRead(chatIds: Collection<Long>): (suspend () -> Unit)? {
        markChannelsRead(chatIds)
        return null
    }

    /**
     * [markChannelsRead] for ONE channel the reader acted on: outside the bulk run's
     * single-flight lock, so a swipe during a "mark all read" run (or behind a slow
     * `ViewMessages`) is not silently dropped. One channel costs one `ViewMessages` (retried once);
     * acking a channel the bulk run also reaches is harmless (the cursor only moves up).
     */
    suspend fun markChannelRead(chatId: Long): Boolean = ackChannelsRead(listOf(chatId)) > 0

    private suspend fun ackChannelsRead(chatIds: Collection<Long>): Int {
        val unread = _chatUnreadCounts.value
        val followed = followedChatIds.value
        var acked = 0
        var sent = false
        for (chatId in chatIds) {
            if (chatId in followed) {
                if (markFollowedRead(chatId)) acked++
                continue
            }
            if ((unread[chatId] ?: 0) <= 0) continue
            val lastId = runCatching { td.send(TdApi.GetChat(chatId)) }
                .warnUnlessCancelled(TAG, "markChannelsRead/getChat")
                .getOrNull()?.lastMessage?.id ?: continue
            if (sent) delay(MARK_READ_SPACING_MS)
            sent = true
            if (ackNewest(chatId, lastId) || ackNewest(chatId, lastId)) {
                advanceReadCursor(chatId, lastId)
                acked++
            }
        }
        return acked
    }

    private val markReadMutex = Mutex()

    /** [markChannelsRead]'s local branch for a followed channel; true when the cursor moved. */
    private fun markFollowedRead(chatId: Long): Boolean {
        val newest = newestKnownMessageId(chatId) ?: return false
        if (newest <= (_chatReadCursors.value[chatId] ?: 0L)) return false
        advanceReadCursor(chatId, newest)
        onFollowedRead(chatId, newest)
        return true
    }

    /** Highest message id (album members included) the post pool holds for [chatId]. */
    private fun newestKnownMessageId(chatId: Long): Long? =
        _posts.value.asSequence()
            .filter { it.chatId == chatId && !it.isDeleted }
            .maxOfOrNull { post -> post.albumMessageIds.maxOrNull() ?: post.id }

    /**
     * Push a followed channel's LOCAL read position to Telegram once the account has joined
     * it: before the join the server held no cursor, so the joined channel would otherwise
     * open with everything unread. Returns whether TDLib accepted it; the caller keeps the
     * followed entry (as a pending hand-off) when it didn't.
     *
     * `force_read` follows the feed's rule ([viewMessagesNow]), decided after the FLOOD_WAIT
     * gate: joining from the channel screen holds an `OpenChat`, and `force_read = true` on
     * an open chat is the misuse [ChatPresence.isOpen] describes; a closed chat needs it to
     * move the server cursor at all. Formerly always `true`.
     *
     * NonCancellable: a cancelled ack would leave the hand-off to a later retry for no
     * reason. Retried once like [markChannelsRead].
     */
    suspend fun pushFollowedReadPosition(chatId: Long, messageId: Long): Boolean {
        if (messageId <= 0L) return true
        return withContext(NonCancellable) {
            ackNewest(chatId, messageId) || ackNewest(chatId, messageId)
        }
    }

    /**
     * Fetch the newest page of a channel the account reads WITHOUT joining and fold it into
     * the feed — the whole refresh for one followed channel
     * ([dev.lyo.hortay.data.subscriptions.FollowedChannelsRefresher] and
     * the seed on follow both call it). See ARCHITECTURE.md → "Read without joining".
     *
     * **Catch-up first.** A from-the-end `GetChatHistory` on a chat whose last message TDLib
     * already knows never reaches the server: `MessagesManager::get_history_impl` returns
     * early ("if the last message is known, there are no reasons to get message history from
     * server from the end"), `OrderedMessages::get_history` clamps every request at or past
     * `last_message_id` to that tail, and a closed non-member channel gets no updates that
     * would move it. The page alone answered every check after the seed from TDLib's memory,
     * so a followed channel whose cards were off screen never learnt of a new post. So when
     * the chat is not already open, [catchUpFollowedChannel] holds a brief `OpenChat` /
     * `CloseChat` pair first — `open_dialog` runs `channels.getDifference`, Telegram's own way
     * to bring a channel preview up to date, and the new posts arrive as ordinary updates —
     * and only then reads the page. [catchUp] = false skips it (the seed on follow: the user
     * is waiting, and a chat TDLib has no tail for is fetched from the server by the page).
     *
     * Exactly ONE page (from the top, [limit] messages); it goes to the server only when
     * TDLib has no tail for the chat (the seed), otherwise it reads what the catch-up
     * brought. Never a multi-page walk: TDLib may serve a short page, but the refresher
     * re-checks on its own schedule and a walk would multiply the call count the shared
     * window budgets for. Nothing is sent while the FLOOD_WAIT gate is armed: the check
     * answers [FollowedRefresh.FloodWait] at once and the sweep stops.
     * Albums are coalesced OFFLINE only ([AlbumCoalescer.coalesceWithProof], no network
     * budget); one the local store can't prove complete is flagged ([albumVerdicts]) and
     * completed by the Layer-2 focus repair when the user reads it.
     *
     * No deletion inference: a message missing from the page (an id gap) is NOT treated as
     * deleted — TDLib pages can under-return, and live deletes for a closed chat simply don't
     * arrive. No snackbar on failure: this runs in the background and reports through the
     * result only.
     *
     * @param sinceMessageId the newest id the caller already knew
     *   ([dev.lyo.hortay.data.subscriptions.FollowedChannel.lastSeenMessageId]);
     *   [FollowedRefresh.NewPosts] means the page carried something newer than it AND than
     *   anything the feed held for the chat — or, when [sinceMessageId] is 0 (never seen),
     *   carries the newest id known for the chat so the caller can seed its cursor from it.
     */
    suspend fun refreshFollowedChannel(
        chatId: Long,
        limit: Int = FOLLOWED_REFRESH_LIMIT,
        sinceMessageId: Long = 0L,
        catchUp: Boolean = true,
    ): FollowedRefresh {
        val epoch = sessionEpoch.get()
        val chat = registry.chat(chatId) ?: return FollowedRefresh.Unavailable
        if (!chat.isChannel()) return FollowedRefresh.Unavailable
        // OpenChat bypasses the gate, and the page would only park on it.
        if (isFloodGateArmed(floodWaitUntil?.value ?: 0L)) return FollowedRefresh.FloodWait
        // Fixed before the catch-up: posts its updates fold into the pool while the chat is
        // held open are new to the caller too, not "already in the feed".
        val knownNewest = maxOf(sinceMessageId, newestPooledMessageId(chatId))
        if (catchUp) catchUpFollowedChannel(chatId)
        if (sessionEpoch.get() != epoch) return FollowedRefresh.Failed
        val result = suspendRunCatching { td.send(TdApi.GetChatHistory(chatId, 0, 0, limit, false)) }
        val err = result.exceptionOrNull()
        if (err != null) {
            runCatching { Log.w(TAG, "refreshFollowedChannel($chatId) failed: ${err.message}") }
            return classifyFollowedError(err)
        }
        val page = result.getOrNull()?.messages.orEmpty().toList()
        if (page.isEmpty()) return FollowedRefresh.NoChange
        // The page's newest message is the chat's newest: outside the catch-up hold a
        // followed chat gets no UpdateChatLastMessage, so this is where its newest id
        // becomes known.
        newestMessageIds.merge(chatId, page.maxOf { it.id }) { a, b -> maxOf(a, b) }
        val proof = albums.coalesceWithProof(chatId, page, newestKnownId = newestKnownId(chatId))
        // Background refresh: reply previews stay offline like the album coalesce.
        val mapped = proof.messages.map { mapper.toChannelPost(it, chat, networkReplies = false) }
        // Session-epoch guard, exactly like [loadChannelHistoryLocked]: a logout during the
        // fetch / mapping must not re-inject the previous account's posts.
        if (sessionEpoch.get() != epoch) return FollowedRefresh.Failed
        recordAlbumVerdicts(chatId, proof)
        val fresh = mapped.withoutRecentlyDeleted()
        val pageNewest = page.maxOf { it.id }
        if (fresh.isNotEmpty() && !updatePostsInSession(epoch) { current -> foldRawIntoCurrent(current, fresh) }) {
            return FollowedRefresh.Failed
        }
        return when {
            pageNewest > knownNewest -> FollowedRefresh.NewPosts(pageNewest)
            // Never seen before (the seed on follow, or a channel whose seed failed), yet the
            // pool already held the head — a deep-link preview, a search hit, an earlier
            // follow. Nothing is new, but the caller has no read cursor / last-seen id to
            // start from; answering NoChange left both at 0, so the first real new posts
            // later seeded the cursor past themselves and entered as read, unseen.
            sinceMessageId <= 0L -> FollowedRefresh.NewPosts(maxOf(pageNewest, knownNewest))
            else -> FollowedRefresh.NoChange
        }
    }

    /** Highest message id (album members and tombstones included) the pool holds for [chatId]; 0 when none. */
    private fun newestPooledMessageId(chatId: Long): Long {
        var newest = 0L
        for (post in _posts.value) {
            if (post.chatId != chatId) continue
            val id = post.albumMessageIds.maxOrNull() ?: post.id
            if (id > newest) newest = id
        }
        return newest
    }

    /**
     * Bring a closed followed channel up to date before [refreshFollowedChannel] reads its
     * page (see that KDoc for why the page alone can't): `OpenChat`, wait until TDLib
     * announces a newer message for the chat or [FOLLOWED_CATCH_UP_HOLD_MS] passes, then
     * `CloseChat`. The arrivals reach the pool through the ordinary live ingest
     * (`UpdateNewMessage`); the page read afterwards sees them too, because TDLib has moved
     * the chat's last message.
     *
     * The pair goes through [ChatPresence] (refcounted, the close under [NonCancellable]), so
     * a cancelled sweep — the app leaving the foreground — never leaves the chat open, and a
     * chat some screen already holds open is not touched at all: its updates stream already.
     * At most one such hold runs at a time (the refresher checks channels in sequence), next
     * to the feed's one focused chat. **Don't** lengthen the hold or keep the chat open
     * between checks: an open chat streams every update of the channel for nothing.
     *
     * The wait listens for `UpdateChatLastMessage` / `UpdateNewMessage` of [chatId],
     * subscribed before `OpenChat` is sent so a fast difference can't be missed. TDLib sends
     * nothing when the channel has nothing new, so a quiet channel costs the full hold.
     */
    private suspend fun catchUpFollowedChannel(chatId: Long) {
        if (ChatPresence.isOpen(chatId)) return
        coroutineScope {
            val arrival = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeoutOrNull(FOLLOWED_CATCH_UP_HOLD_MS) {
                    td.updates.first { update ->
                        (update is TdApi.UpdateChatLastMessage && update.chatId == chatId) ||
                            (update is TdApi.UpdateNewMessage && update.message.chatId == chatId)
                    }
                }
            }
            val opened = ChatPresence.openChat(td, chatId)
            try {
                if (opened) arrival.await() else arrival.cancel()
            } finally {
                if (opened) withContext(NonCancellable) { ChatPresence.closeChat(td, chatId) }
            }
        }
    }

    /**
     * One recovery attempt for a followed channel whose refresh came back
     * [FollowedRefresh.Unavailable]. Some of those are not final: after a cache clear the
     * chat object is missing from TDLib's memory and local database (so [ChatRegistry.chat]
     * is null), or the handle-level access hash went stale and the history call answered
     * 400. `SearchPublicChat([username])` asks the server for the chat again and puts it
     * back into TDLib's store.
     *
     * True only when the handle still resolves to the SAME [chatId] and that chat is still a
     * channel the account is not a member of; the caller then retries its single-page fetch
     * once. A handle now pointing at another channel (renamed, re-registered) is NOT
     * followed over: the entry stays Unavailable, because silently swapping the channel the
     * user chose would be worse than a dead row they can unfollow.
     *
     * `SearchPublicChat` is a server-side `contacts.resolveUsername`, which Telegram
     * throttles hard (about one call per 3 s per account before FLOOD_WAIT); the caller
     * ([dev.lyo.hortay.data.subscriptions.FollowedChannelsRefresher]) spaces consecutive
     * calls at least [dev.lyo.hortay.data.subscriptions.FOLLOWED_REHYDRATE_SPACING_MS] apart.
     *
     * @throws TdClient.TdException a FLOOD_WAIT (420 / 429) from `SearchPublicChat`, so the
     *   caller stops its sweep as the "Read without joining" contract requires. Collapsed to
     *   `false` it read as "handle no longer resolves", and the sweep went on rehydrating the
     *   next unavailable channel into the same sanction.
     */
    suspend fun rehydrateFollowedChannel(chatId: Long, username: String): Boolean {
        val chat = suspendRunCatching { td.send(TdApi.SearchPublicChat(username)) }
            .onFailure { e ->
                if (e is TdClient.TdException && TdClient.isFloodWaitCode(e.code)) throw e
            }
            .warnUnlessCancelled(TAG, "rehydrate($chatId)")
            .getOrNull() ?: return false
        if (chat.id != chatId) return false
        val type = chat.type as? TdApi.ChatTypeSupergroup ?: return false
        if (!type.isChannel) return false
        val group = suspendRunCatching { td.send(TdApi.GetSupergroup(type.supergroupId)) }.getOrNull() ?: return false
        if (!group.isChannel || isChannelMember(group.status)) return false
        registry.rememberChat(chat)
        return true
    }

    /**
     * 400 / 403 are the "this chat is gone for us" family (CHANNEL_PRIVATE, CHANNEL_INVALID,
     * "Chat not found", banned): retrying the same call won't help, though a handle
     * re-resolve sometimes does ([rehydrateFollowedChannel]). Rate limits stop the sweep; anything
     * else (timeouts, 5xx, auth races) is a plain failure the schedule retries later.
     */
    private fun classifyFollowedError(err: Throwable): FollowedRefresh {
        val code = (err as? TdClient.TdException)?.code ?: return FollowedRefresh.Failed
        return when {
            TdClient.isFloodWaitCode(code) -> FollowedRefresh.FloodWait
            code == 400 || code == 403 -> FollowedRefresh.Unavailable
            else -> FollowedRefresh.Failed
        }
    }

    /**
     * Cold-start restore for followed channels, offline only: [lastSeen] maps each followed
     * chat to its [dev.lyo.hortay.data.subscriptions.FollowedChannel.lastSeenMessageId]; that message is read with
     * `GetMessageLocally` and its album completed through the offline coalesce. A followed
     * chat never gets an `UpdateNewChat` lead in the cold-start drain (it is in no chat
     * list), so without this it would show nothing until the refresher reaches it. No
     * network: `GetChat` / `GetMessageLocally` are served from TDLib's local store.
     *
     * Folded as the WEAKER side (like [mergeSnapshotIntoFeed]): anything the live stream or
     * a refresh already delivered for the same ids wins. Session-guarded.
     */
    suspend fun restoreFollowedLocally(lastSeen: Map<Long, Long>) {
        val epoch = sessionEpoch.get()
        val restored = ArrayList<TimelinePost>()
        for ((chatId, messageId) in lastSeen) {
            if (messageId <= 0L) continue
            val chat = registry.chat(chatId) ?: continue
            if (!chat.isChannel()) continue
            val message = suspendRunCatching { td.send(TdApi.GetMessageLocally(chatId, messageId)) }
                .getOrNull() ?: continue
            val proof = albums.coalesceWithProof(chatId, listOf(message), newestKnownId = newestKnownId(chatId))
            if (sessionEpoch.get() == epoch) recordAlbumVerdicts(chatId, proof)
            proof.messages.mapTo(restored) { mapper.toChannelPost(it, chat, networkReplies = false) }
        }
        if (restored.isEmpty() || sessionEpoch.get() != epoch) return
        val fresh = restored.withoutRecentlyDeleted().toPersistentList()
        if (fresh.isEmpty()) return
        updatePostsInSession(epoch) { current -> foldRawIntoCurrent(current = fresh, raw = current) }
    }

    /**
     * Durable Saved: reads every bookmark the post pool does not hold back from TDLib's LOCAL
     * store into [_savedHydrated], so the Saved tab lists all of them after a restart, not
     * just those the ~50-post snapshot and the live stream happen to bring back.
     *
     * Offline only: `GetChat` and `GetMessageLocally` are served from TDLib's database and
     * bypass the FLOOD_WAIT gate, and an album is completed through the same offline id-stride
     * coalesce as cold-start ingest (ARCHITECTURE.md → "Cold-start album rehydration",
     * Layer 1). Sequential, on the repository scope (off the main thread). No network
     * fan-out: a bookmark TDLib does not hold locally is counted in [savedUnavailableCount]
     * and keeps its key — it just has no row.
     *
     * Hydrated rows never enter [posts]: [subscribedPosts] appends them as saved-only rows,
     * so no channel screen, read-cursor seed or snapshot sees them, and [viewMessages] skips
     * their ids. Session-guarded; [clear] wipes them.
     */
    private suspend fun hydrateSaved(keys: Set<String>) {
        val epoch = sessionEpoch.get()
        // Unbookmarked rows leave at once. Pure: reads only the snapshot and the local set.
        _savedHydrated.update { current ->
            if (current.keys.all { it in keys }) current else current.mutate { it.keys.retainAll(keys) }
        }
        val pool = HashSet<Pair<Long, Long>>()
        for (p in _posts.value) {
            pool += p.chatId to p.id
            p.albumMessageIds.forEach { pool += p.chatId to it }
        }
        var unavailable = 0
        // Published in batches: every write re-runs the whole [subscribedPosts] pipeline, and
        // one write per bookmark ran it hundreds of times at cold start.
        val batch = HashMap<String, TimelinePost>(STORY_HYDRATE_BATCH)
        fun publish() {
            if (batch.isEmpty()) return
            val ready = HashMap(batch)
            batch.clear()
            // Re-checked per attempt, like [updatePostsInSession]: [clear] bumps the epoch
            // before it wipes the map, so a write racing the wipe is dropped or wiped.
            _savedHydrated.update { if (sessionEpoch.get() == epoch) it.puttingAll(ready) else it }
        }
        for (key in keys) {
            if (key in _savedHydrated.value) continue
            val (chatId, messageId) = parseBookmarkKey(key) ?: continue
            if ((chatId to messageId) in pool) continue
            val post = suspendRunCatching { readSavedLocally(chatId, messageId) }
                .warnUnlessCancelled(TAG, "readSavedLocally($chatId,$messageId)")
                .getOrNull()
            if (sessionEpoch.get() != epoch) return
            if (post == null) {
                unavailable++
                continue
            }
            batch[key] = post
            if (batch.size >= STORY_HYDRATE_BATCH) publish()
        }
        publish()
        _savedUnavailableCount.value = unavailable
    }

    /**
     * Reads [ids] back from TDLib's LOCAL store into "Головне"'s side list ([storyPool]) —
     * the same offline read as Saved ([readSavedLocally]: `GetMessageLocally`, album completed
     * by the offline id-stride coalesce). No request leaves the device and nothing is written
     * to [posts]. In batches of [STORY_HYDRATE_BATCH], at most [STORY_HYDRATE_PARALLELISM]
     * reads in flight, each batch published as it lands. Also drops side rows past
     * [olderThanMs]. Returns the ids that are gone (not stored locally, deleted, not a
     * channel post, filtered); empty when the session ended meanwhile.
     */
    suspend fun hydrateStoryPosts(ids: List<Pair<Long, Long>>, olderThanMs: Long = Long.MIN_VALUE): Set<Pair<Long, Long>> {
        val epoch = sessionEpoch.get()
        if (olderThanMs != Long.MIN_VALUE) {
            _storyHydrated.update { current ->
                if (current.values.none { it.date < olderThanMs }) current
                else current.mutate { m -> m.values.removeAll { it.date < olderThanMs } }
            }
        }
        val gone = HashSet<Pair<Long, Long>>()
        val permits = Semaphore(STORY_HYDRATE_PARALLELISM)
        for (batch in ids.chunked(STORY_HYDRATE_BATCH)) {
            val read = coroutineScope {
                batch.map { id ->
                    async {
                        permits.withPermit {
                            id to suspendRunCatching { readSavedLocally(id.first, id.second) }
                                .warnUnlessCancelled(TAG, "storyHydrate")
                                .getOrNull()
                        }
                    }
                }.awaitAll()
            }
            if (sessionEpoch.get() != epoch) return emptySet()
            val found = read.mapNotNull { (id, post) -> post ?: run { gone += id; null } }
            if (found.isNotEmpty()) {
                // Same in-lambda epoch check as [hydrateSaved].
                _storyHydrated.update { current ->
                    if (sessionEpoch.get() != epoch) current
                    else current.mutate { m -> found.forEach { m[it.bookmarkKey()] = it } }
                }
            }
        }
        return gone
    }

    /** One bookmarked post from TDLib's local store, album completed offline; null if absent. */
    private suspend fun readSavedLocally(chatId: Long, messageId: Long): TimelinePost? {
        val chat = registry.chat(chatId) ?: return null
        if (!chat.isChannel()) return null
        val message = suspendRunCatching { td.send(TdApi.GetMessageLocally(chatId, messageId)) }.getOrNull()
            ?: return null
        return mapSingleOffline(chat, message, messageId)
    }

    /**
     * The card holding [messageId] built from one already-read [message]: its album completed
     * through the offline id-stride coalesce (ARCHITECTURE.md → "Cold-start album
     * rehydration", Layer 1) and its reply preview read locally. No request leaves the
     * device; null when the filter drops the post.
     */
    private suspend fun mapSingleOffline(chat: TdApi.Chat, message: TdApi.Message, messageId: Long): TimelinePost? {
        val raw = albums.coalesce(chat.id, listOf(message), onlyLocal = true)
        val cards = PostFilterStrategy.apply(raw.map { mapper.toChannelPost(it, chat, networkReplies = false) })
        return cards.firstOrNull { it.id == messageId || messageId in it.albumMessageIds }
    }

    /**
     * Read-only look at one channel post — the parent a reply quote points to, shown in a
     * peek sheet. User-initiated: one tap costs at most ONE networked request, never a
     * fan-out, and nothing is prefetched.
     *
     * In order: the loaded pool (feed posts and hydrated saved rows, album members
     * included), then TDLib's local store (`GetMessageLocally`, offline, outside the
     * FLOOD_WAIT gate, album completed offline), then a single `GetMessage`. The networked
     * read is skipped while the FLOOD_WAIT gate is armed or there is no network, and gives
     * up after [PEEK_NETWORK_TIMEOUT_MS] — a peek must never wait out a sanction.
     *
     * The result is NOT ingested: it never enters [posts], the snapshot, read cursors, the
     * history runs or the high-water marks — a peek must not move the feed. Null when the
     * chat is not a known channel, the post is gone or filtered, the read failed, or the
     * account changed meanwhile.
     */
    suspend fun peekPost(chatId: Long, messageId: Long): TimelinePost? {
        loadedPost(chatId, messageId)?.let { return it }
        val epoch = sessionEpoch.get()
        val chat = registry.chat(chatId) ?: return null
        if (!chat.isChannel()) return null
        val message = suspendRunCatching { td.send(TdApi.GetMessageLocally(chatId, messageId)) }.getOrNull()
            ?: fetchMessageForPeek(chatId, messageId)
            ?: return null
        val post = mapSingleOffline(chat, message, messageId)
        return post.takeIf { sessionEpoch.get() == epoch }
    }

    /** The loaded card holding [messageId] (feed pool, then hydrated saved rows); no request. */
    private fun loadedPost(chatId: Long, messageId: Long): TimelinePost? {
        fun TimelinePost.holds() = this.chatId == chatId && (id == messageId || messageId in albumMessageIds)
        return _posts.value.firstOrNull { it.holds() }
            ?: _savedHydrated.value.values.firstOrNull { it.holds() }
    }

    /** The one networked read behind [peekPost]; null when gated, offline, timed out or failed. */
    private suspend fun fetchMessageForPeek(chatId: Long, messageId: Long): TdApi.Message? {
        if (connection.value == ConnectionStatus.WaitingForNetwork) return null
        if (isFloodGateArmed(floodWaitUntil?.value ?: 0L)) return null
        return withTimeoutOrNull(PEEK_NETWORK_TIMEOUT_MS) {
            suspendRunCatching { td.send(TdApi.GetMessage(chatId, messageId)) }
                .warnUnlessCancelled(TAG, "peekPost($chatId,$messageId)")
                .getOrNull()
        }
    }

    /** One `ViewMessages` for [messageId]; `force_read` decided after the flood gate, as in [viewMessagesNow]. */
    private suspend fun ackNewest(chatId: Long, messageId: Long): Boolean =
        ChatPresence.viewMessagesForceIfClosed(
            td = td,
            chatId = chatId,
            messageIds = listOf(messageId),
            source = TdApi.MessageSourceChatHistory(),
        )

    /**
     * Routes one TDLib update to its handler. Runs on the single update collector in
     * `init`, so updates are handled in the order TDLib emitted them. Deliberately not
     * `suspend`: anything that waited here would hold back every later update until it
     * returned. [ingest] can wait on the network, so [handleNewChat] and the cold-start
     * branch of [handleChatLastMessage] hand their message to the [newChatIngests]
     * queue, and live arrivals launch their own coroutine ([handleNewMessage]).
     */
    private fun onUpdate(update: TdApi.Update) {
        when (update) {
            // Live feed: any new channel post arrives via UpdateNewMessage and is folded in.
            is TdApi.UpdateNewMessage -> handleNewMessage(update.message, fromNewMessage = true)
            // Server-side counter sync: views, reactions, comment counts.
            is TdApi.UpdateMessageInteractionInfo -> handleInteractionInfo(update)
            // Edits surface as a new editDate; we just stamp it onto the post.
            is TdApi.UpdateMessageEdited -> handleEdited(update)
            // Mods can delete posts; drop them from the timeline immediately.
            is TdApi.UpdateDeleteMessages -> handleDeleted(update)
            // Channel admins edit the body of a post — swap the rendered content in place.
            is TdApi.UpdateMessageContent -> handleContentChanged(update)
            // A bot showed this reader a private version of a post, or took it back.
            is TdApi.UpdateMessageEphemeralContent -> handleEphemeralContent(update)
            // Pin / unpin badge changes on a channel post.
            is TdApi.UpdateMessageIsPinned -> handleIsPinnedChanged(update)
            // A voice message / round video was played (here or in another client): clear its
            // unlistened dot. TDLib also flips is_listened in its own database.
            is TdApi.UpdateMessageContentOpened ->
                updateOnePost(update.chatId, update.messageId) { it.copy(content = it.content.markOpened()) }
            is TdApi.UpdateMessageFactCheck -> {
                val note = update.factCheck?.text?.text?.takeIf { it.isNotBlank() }
                updateOnePostByAnyMemberId(update.chatId, update.messageId) { it.copy(factCheck = note) }
            }
            // Channel renamed → all visible posts of that chat update their senderName.
            is TdApi.UpdateChatTitle -> handleChatTitle(update)
            // Channel avatar changed → all visible posts of that chat refresh avatar.
            is TdApi.UpdateChatPhoto -> handleChatPhoto(update)
            // Channel picked a new name colour → its posts' header names repaint.
            is TdApi.UpdateChatAccentColors -> handleChatAccentColors(update)

            // UpdateUser / UpdateSupergroup for author and handle resolution are mirrored by
            // [dev.lyo.hortay.data.ChatRegistry], which the shared MessageMapper reads.

            // Single entry-point for chat metadata. We deliberately DO NOT issue
            // GetChatHistory here:
            //   - On startup TDLib re-emits the entire chat list as UpdateNewChat; auto-
            //     loading each one 429-rate-limits the server.
            //   - Many of those chats are private / archived / DM — every one is a
            //     guaranteed [400] Can't access the chat warning.
            //
            // Three things happen on every UpdateNewChat:
            //   1. Cache the chat POJO and seed the read cursor (when TDLib has a signal).
            //   2. Hydrate `_mainChatIds` / `_archivedChatIds` from `chat.positions`
            //      (TDLib may emit positions as part of UpdateNewChat directly when the
            //      chat is read from `useChatInfoDatabase`; for first-auth they fill in
            //      later via UpdateChatAddedToList, which our listener also handles).
            //   3. Ingest `chat.lastMessage` directly — no harvest, no 2 s wait. If a
            //      racing UpdateChatLastMessage stashed its payload in
            //      `pendingLastMessages` before the chat was registered, prefer it
            //      (freshest known message wins).
            is TdApi.UpdateNewChat -> handleNewChat(update.chat)

            // Canonical read-state stream from TDLib. Fires whenever the user reads in
            // ANY client (official Telegram-Android included), so an UnreadStrip on a
            // card the user has just read in TG-Android animates out within ~1 frame
            // of the server ack landing here. monotonic-only update — TDLib has been
            // observed to emit redundant resets with smaller ids during chat repair
            // flows; clamping to monoMax(...) keeps the cursor from rewinding under us.
            is TdApi.UpdateChatReadInbox -> {
                advanceReadCursor(update.chatId, update.lastReadInboxMessageId)
                _chatUnreadCounts.update { it.putting(update.chatId, update.unreadCount) }
            }

            is TdApi.UpdateChatLastMessage -> handleChatLastMessage(update)

            // Live Main-list order for the first-sign-in backfill ranking (see
            // [mainListOrder]) and list membership ([applyListPosition]).
            is TdApi.UpdateChatPosition -> {
                val pos = update.position
                if (pos != null && pos.list is TdApi.ChatListMain) mainListOrder[update.chatId] = pos.order
                if (pos != null) applyListPosition(update.chatId, pos)
            }

            // Keep [archivedChatIds] live: TDLib fires UpdateChatAddedToList /
            // UpdateChatRemovedFromList whenever the user archives/unarchives a channel in
            // ANY client. Without these the "Усі" tab leaks a freshly-archived channel until
            // the next pull-to-refresh.
            is TdApi.UpdateChatAddedToList -> when (update.chatList) {
                is TdApi.ChatListArchive -> _archivedChatIds.update { it + update.chatId }
                is TdApi.ChatListMain -> _mainChatIds.update { it + update.chatId }
                else -> Unit
            }
            is TdApi.UpdateChatRemovedFromList -> when (update.chatList) {
                is TdApi.ChatListArchive -> _archivedChatIds.update { it - update.chatId }
                is TdApi.ChatListMain -> _mainChatIds.update { it - update.chatId }
                else -> Unit
            }
            else -> Unit
        }
    }

    /**
     * UpdateChatLastMessage fires when TDLib (a) discovers a fresh lastMessage for
     * a previously-known chat (edit, delete cascade, or a new post on a chat we
     * haven't OpenChat'd) and (b) initial sync of late-arriving last-message data
     * for a chat whose UpdateNewChat carried `lastMessage = null`.
     *
     * The gate is [ChatRegistry.isKnownChat], not "is the POJO cached": title / photo
     * updates evict the cached chat ([handleChatTitle]), and UpdateNewChat never fires
     * again for a known chat — gating on the cache parked such a chat's next last-message
     * forever (post missing, entry leaked). A known-but-evicted chat proceeds; [ingest]
     * re-reads it through the offline GetChat in [ChatRegistry.chat].
     *
     * If the chat isn't known yet, BUFFER the payload in [pendingLastMessages]
     * rather than dropping it. The matching UpdateNewChat will arrive shortly
     * and [handleNewChat] flushes the buffer through ingest. This closes the
     * race that previously caused permanent misses on cold-start (the harvest
     * is gone — there's no later catch-up sweep).
     *
     * Why we DON'T fall back to `td.send(GetChat)` here: a cold-start storm
     * can drive UpdateChatLastMessage × N before any UpdateNewChat lands. A
     * per-update GetChat fan-out would re-introduce the FLOOD_WAIT-class
     * regression the lastMessage-harvest rework was specifically built to
     * avoid (ARCHITECTURE.md "Load-bearing" — "Cold-start contract").
     */
    private fun handleChatLastMessage(update: TdApi.UpdateChatLastMessage) {
        recordMainOrder(update.chatId, update.positions)
        update.positions?.forEach { applyListPosition(update.chatId, it) }
        recordLastMessageDate(update.chatId, update.lastMessage)
        // The chat's current last message, deletions included — so set, not raise.
        val last = update.lastMessage
        if (last != null) newestMessageIds[update.chatId] = last.id else newestMessageIds.remove(update.chatId)
        val msg = last ?: return
        if (!registry.isKnownChat(update.chatId)) {
            pendingLastMessages[update.chatId] = msg
            return
        }
        // Live sessions route through [handleNewMessage] so an album member
        // joins the same debounce buffer as its UpdateNewMessage siblings —
        // TDLib echoes the newest member here for every album, and the
        // previous direct ingest fired an immediate networked surround
        // coalesce in parallel with the debounce flush: a duplicate
        // GetChatHistory per album, plus a transient partial card whenever
        // that coalesce was served from a not-yet-complete local history.
        // One flush now handles all members (the buffer dedupes by id).
        //
        // During the cold-start drain bypass the debounce. When ingest still
        // networked its album coalesce after the drain, a debounced flush landing
        // AFTER [_initialSyncDone] flipped took the networked path for every album
        // lastMessage in the storm — the GetChatHistory × N fan-out the cold-start
        // contract forbids. Every ingest is offline now, but the queue still keeps
        // the storm's leads in arrival order with the UpdateNewChat leads it queues
        // behind, each stamped with [sessionEpoch].
        //
        // Not inline on the update collector: [ingest] maps the reply through
        // MessageMapper.mapReply, which can send a networked `GetMessage` that
        // waits on the FLOOD_WAIT gate or the 60 s send timeout. Inline, that
        // stalled the single collector and with it every update type this
        // repository handles — the same reason [handleNewChat] queues its lead.
        // The queue is FIFO and shared with [handleNewChat], so lastMessages are
        // still ingested in the order TDLib emitted them.
        if (_initialSyncDone.value) handleNewMessage(msg, fromNewMessage = false)
        else newChatIngests.trySend(NewChatIngest(sessionEpoch.get(), update.chatId, msg))
    }

    /**
     * Canonical handler for [TdApi.UpdateNewChat]. Three responsibilities, in order:
     *
     *  1. **Cache + read cursor seed.** Mirror the chat POJO and (when TDLib has a
     *     positive signal) seed [_chatReadCursors] from `lastReadInboxMessageId`.
     *     The `0/0` shape is ambiguous and intentionally NOT seeded — see
     *     tdlib/td#1419 for the outgoing-only-channel invariant.
     *
     *  2. **List-membership hydration.** Read [TdApi.Chat.positions] and add the
     *     chat id to [_mainChatIds] / [_archivedChatIds] for each [TdApi.ChatList]
     *     match. Positions may be empty on first-auth (filled in later via
     *     UpdateChatPosition / UpdateChatAddedToList — handled by a separate
     *     listener). When non-empty, this gives the ingest filter early data
     *     so we can flip [_initialSyncDone] sooner.
     *
     *  3. **Lead-message ingest.** Prefer a payload buffered by
     *     UpdateChatLastMessage that raced this update; fall back to
     *     `chat.lastMessage`. When non-null and the chat is a channel, queue it
     *     for [ingest] on [newChatIngests] — no waiting, no harvest, no semaphore.
     *
     * Called from the [TdApi.UpdateNewChat] listener. Not suspending: [ingest] may wait
     * on the network, so it runs on the [newChatIngests] consumer, off the collector.
     */
    private fun handleNewChat(chat: TdApi.Chat) {
        registry.rememberChat(chat)
        if (chat.isChannel()) channelChatIds += chat.id
        seedReadCursor(chat)
        hydrateChatListMembership(chat)
        recordMainOrder(chat.id, chat.positions)
        recordLastMessageDate(chat.id, chat.lastMessage)
        val msg = pendingLastMessages.remove(chat.id) ?: chat.lastMessage
        // Raise only: a live UpdateNewMessage may already have recorded a newer id.
        if (msg != null) newestMessageIds.merge(chat.id, msg.id) { a, b -> maxOf(a, b) }
        if (msg != null && chat.isChannel()) {
            newChatIngests.trySend(NewChatIngest(sessionEpoch.get(), chat.id, msg))
        }
    }


    /**
     * Monotonic advance of the local read cursor for [chatId] to [cursor]. The single
     * clamp site for the two ADVANCE producers — TDLib's `UpdateChatReadInbox` echo and
     * the optimistic on-ack advance in [viewMessages]. A put that would rewind the cursor
     * (id ≤ the stored value) is dropped, so the echo and the optimistic advance can fire
     * in any order without re-lighting already-read posts. TDLib has been observed to emit
     * redundant inbox resets with smaller ids during chat-repair flows; the clamp keeps the
     * cursor from rewinding under us.
     *
     * Distinct from [seedReadCursor], which is the SEED producer: it may create an entry at
     * `cursor == 0` for a freshly-joined channel that has `unreadCount > 0` but no read
     * position yet, so its posts render the unread strip. This advance path requires a
     * positive id (`cursor <= 0` is a no-op) — a zero here would never advance anything.
     */
    private fun advanceReadCursor(chatId: Long, cursor: Long) {
        if (cursor <= 0L) return
        _chatReadCursors.update { current ->
            val existing = current[chatId] ?: 0L
            if (cursor <= existing) current else current.putting(chatId, cursor)
        }
    }

    /**
     * [seedReadCursor] for a chat the update stream hasn't seeded yet — a chat object
     * obtained outside [handleNewChat] (snapshot restore). A chat already seen keeps the
     * stream's values: its unread count may be newer than this object's, and the cursor
     * clamp alone wouldn't protect the count.
     */
    private fun seedReadCursorIfUnknown(chat: TdApi.Chat) {
        if (chat.id in _chatUnreadCounts.value) return
        seedReadCursor(chat)
    }

    private fun seedReadCursor(chat: TdApi.Chat) {
        _chatUnreadCounts.update { it.putting(chat.id, chat.unreadCount) }
        val cursor = chat.lastReadInboxMessageId
        val hasReadState = cursor > 0L || chat.unreadCount > 0
        if (!hasReadState) return
        _chatReadCursors.update { current ->
            val existing = current[chat.id]
            // Monotonic clamp: a stale UpdateNewChat arriving after a fresh
            // UpdateChatReadInbox must NOT roll the cursor backwards, else
            // already-read posts re-appear as unread.
            if (existing != null && cursor <= existing) current
            else current.putting(chat.id, cursor)
        }
    }

    /**
     * Main / Archive membership from one [TdApi.ChatPosition]: a non-zero order puts the chat
     * in that list, order 0 takes it out (td_api.tl `chatPosition.order`: "0 if the chat
     * must be removed from the chat list"). td_api.tl `updateChatPosition`: "An
     * updateChatLastMessage or updateChatDraftMessage update might be sent instead", so the
     * positions those carry count too. Listening to `UpdateChatAddedToList` alone left a
     * channel whose list entry arrived as a position out of both sets — its posts were
     * dropped from the feed and it sat under "Other" in the Channels tab.
     */
    private fun applyListPosition(chatId: Long, position: TdApi.ChatPosition) {
        val target = when (position.list) {
            is TdApi.ChatListMain -> _mainChatIds
            is TdApi.ChatListArchive -> _archivedChatIds
            else -> return
        }
        target.update { if (position.order != 0L) it + chatId else it - chatId }
    }

    private fun hydrateChatListMembership(chat: TdApi.Chat) {
        val positions = chat.positions ?: return
        if (positions.isEmpty()) return
        for (pos in positions) {
            when (pos.list) {
                is TdApi.ChatListMain -> _mainChatIds.update { it + chat.id }
                is TdApi.ChatListArchive -> _archivedChatIds.update { it + chat.id }
                else -> Unit
            }
        }
    }

    /**
     * Live arrival of [message]. [fromNewMessage] is true for `UpdateNewMessage` and false
     * for an `UpdateChatLastMessage` echo or a content-edit re-read — it decides whether a
     * flushed album is a live burst or a lead (see [AlbumBuffer], [albumVerdicts]).
     */
    private fun handleNewMessage(message: TdApi.Message, fromNewMessage: Boolean) {
        if (fromNewMessage) newestMessageIds.merge(message.chatId, message.id) { a, b -> maxOf(a, b) }
        if (message.mediaAlbumId == 0L) {
            // Guarded: a mapper throw on one unexpected payload drops that post, not the
            // process (fire-and-forget launch on the app scope).
            scope.launch {
                suspendRunCatching { ingest(message.chatId, listOf(message), liveBurst = true) }
                    .warnUnlessCancelled(TAG, "ingest(${message.chatId},${message.id})")
            }
            return
        }
        // Album member: stash in the per-album buffer and (re)arm a short debounce.
        // Each subsequent sibling resets the timer; once the burst quietens we flush
        // every accumulated member in a single _posts.update so PostFilterStrategy
        // sees them as one group.
        val key = message.chatId to message.mediaAlbumId
        albumBuffers.compute(key) { _, existing ->
            (existing ?: AlbumBuffer()).also { buf ->
                // Dedup by id: the same member can arrive via UpdateNewMessage AND
                // the UpdateChatLastMessage echo; double-adding would duplicate the
                // album item after the merge. The later copy wins: a caption edited inside
                // the debounce window arrives only here (its post isn't in the pool yet).
                val held = buf.members.indexOfFirst { it.id == message.id }
                when {
                    held < 0 -> buf.members += message
                    message.editDate >= buf.members[held].editDate -> buf.members[held] = message
                }
                if (fromNewMessage) buf.fromNewMessage = true
            }
        }
        albumDebounce[key]?.cancel()
        // Compare-remove idiom (see MediaCache.schedulePostCompletionResync): a stale
        // job that survived cancellation must not `remove(key)` the NEW timer's entry.
        // If it did, a third sibling arriving next would find no timer to cancel and
        // arm a second job → two jobs race to flush the same album, one against a
        // half-drained buffer. The 2-arg remove only clears the entry if it's still
        // this exact job.
        lateinit var jobRef: Job
        jobRef = scope.launch {
            delay(ALBUM_DEBOUNCE_MS)
            albumDebounce.remove(key, jobRef)
            val batch = albumBuffers.remove(key) ?: return@launch
            // The members are ours from here, and nothing else will ever flush them. A
            // sibling that arrived between the delay and the take above may still cancel
            // this job (it read our map entry before the remove); its own job only finds
            // a fresh buffer, so an ingest cancelled at its first suspension point dropped
            // the album from the feed. Shielded instead — the session epoch inside [ingest]
            // already keeps a flush that outlives a logout from writing.
            withContext(NonCancellable) {
                suspendRunCatching { ingest(key.first, batch.members, liveBurst = batch.fromNewMessage) }
                    .warnUnlessCancelled(TAG, "albumFlush(${key.first},${key.second})")
            }
        }
        albumDebounce[key] = jobRef
    }

    /**
     * Folds [messages] of [chatId] into the pool. [liveBurst] marks an album flushed from
     * live `UpdateNewMessage` updates (and single non-album live posts): such albums are
     * coalesced offline without a completeness verdict. Every other caller — the cold-start
     * `lastMessage` lead, an echo-only flush, the backfill, a re-read after an edit or a
     * partial delete — is a LEAD: its albums get the offline proof and a verdict in
     * [albumVerdicts], so one that came up short is picked up by the Layer-2 focus repair.
     */
    private suspend fun ingest(
        chatId: Long,
        messages: List<TdApi.Message>,
        liveBurst: Boolean = false,
    ) {
        // Capture the session epoch before any suspend point. A logout→clear() that
        // lands while we're parked on the GetChat fallback / album coalesce / mapper
        // below bumps this; we re-check before writing so a resumed ingest can't
        // re-populate the wiped feed with the previous account's data.
        val epoch = sessionEpoch.get()
        val chat = registry.chat(chatId) ?: return
        if (!chat.isChannel()) return
        // No subscription filter at ingest. `_posts` is the global post pool —
        // every chat the daemon resolves (subscribed channels, deep-link
        // previews, linked discussion-group parents) contributes through this
        // single path. The merged feed surface ([subscribedPosts]) filters
        // strictly against [_mainChatIds] / [_archivedChatIds] downstream, so
        // a non-subscribed chat's lastMessage landing in `_posts` is invisible
        // to TimelineScreen.
        //
        // The previous shape filtered at ingest time and ran into a race:
        // `UpdateNewChat` typically arrives before `UpdateChatAddedToList`,
        // so a chat whose membership hadn't yet been signaled was filtered
        // out, then the membership-signal arrived too late to retroactively
        // ingest. Trusting the downstream filter sidesteps the race entirely
        // at a memory cost of a few transient rows (typically 0–3 per
        // session for side-resolved chats).

        // If a real-time burst still left an album fragmented (e.g. members spread across
        // >600 ms by upstream), probe the chat for the missing siblings before mapping.
        // Cheap if there are no fragments — early-returns immediately.
        //
        // Always OFFLINE (Layer 1: GetMessageLocally by the id stride). During the
        // cold-start drain ~200 channels stream their lastMessage at once, so a networked
        // surround fetch per album member would be the GetChatHistory x N storm the
        // cold-start contract forbids (FLOOD_WAIT — levlam, tdlib/td#743). After the drain
        // this used to go networked on the theory that a live arrival is one chat at a
        // time — but the coalesce fires for every album under 10 members, so a catch-up
        // burst after a reconnect (getChannelDifference) sent one GetChatHistory per album
        // with no budget, the same storm. Live siblings are already in TDLib's local store
        // when their updates arrive, so the local pass finds them; a card that stays
        // degraded is completed by the Layer-2 focus repair ([requestAlbumRepair]).
        //
        // A lead additionally gets the offline completeness proof (the stride neighbours,
        // usually already inside the probed window) so an album that is still possibly
        // partial is flagged for the repair ([albumVerdicts]); a live burst skips it.
        val proof = if (liveBurst) null else albums.coalesceWithProof(chatId, messages, newestKnownId = newestKnownId(chatId))
        val full = proof?.messages ?: albums.coalesce(chatId, messages, onlyLocal = true)

        val mappedPosts = full
            .filterNot { isRecentlyDeleted(it.chatId, it.id) }
            // Reply previews read their target LOCALLY: this runs on the cold-start ingest
            // consumer and for every live arrival, and a networked GetMessage for a reply
            // target missing from the local DB parked the whole queue for the 60 s send
            // timeout offline, or for the FLOOD_WAIT sanction. A missing target renders
            // the preview from the reply snapshot TDLib attached, or without one.
            .map { mapper.toChannelPost(it, chat, networkReplies = false) }
            .filter { it.content !is PostContent.Unsupported }

        // A logout wiped the feed while we were suspended above (GetChat /
        // AlbumCoalescer.coalesce). Bail before writing so account A's posts don't
        // land in account B's (or the empty AuthScreen's) freshly-cleared feed.
        if (sessionEpoch.get() != epoch) return
        proof?.let { recordAlbumVerdicts(chatId, it) }
        // Re-check the deletion ledger after the suspending mapper: a delete that landed
        // while it ran must not be resurrected by this write.
        val newPosts = mappedPosts.withoutRecentlyDeleted()
        if (newPosts.isEmpty()) return

        // Route the live ingest through the same album-aware merge helper as the
        // on-demand paths (loadChannelHistory / loadOlder / loadHistoryAround /
        // restoreFromSnapshot). The helper:
        //   - rejects partial album batches that would downgrade an existing
        //     complete merged card (the third converging fix for the
        //     "5-photo card becomes 2-photo" class of bugs);
        //   - dedups raw against every albumMessageIds entry, not just the
        //     anchor id, so a late sibling doesn't stack on top of the merged
        //     anchor and produce a duplicated items list;
        //   - re-runs PostFilterStrategy so album members re-merge cleanly and
        //     the feed cap is honoured.
        //
        // Earlier this method had its own bespoke prune-then-PostFilterStrategy
        // logic that lacked the partial-album-downgrade guard — so live arrivals
        // (UpdateNewMessage debounce flush, UpdateChatLastMessage) could replace
        // a complete 5-photo merged card with a partial 2-photo batch. That
        // regression is closed by routing through [foldRawIntoCurrent].
        //
        // newArrivals semantics. We emit only posts whose anchor id is not in
        // the pre-fold snapshot, computed from the (chatId, anchorId) key
        // before the update. The diff is captured inside the `update` lambda
        // so the final successful retry's value wins (earlier retries may
        // overwrite — correct, because we want the addition computed against
        // the state that actually got written).
        //
        // addedMemberIds is the archive's notion of "new to the feed": every message id
        // newly covered, album members expanded. addedForEmit carries only anchors, so
        // keying the baseline on it skipped members 2..n of a new album and the members
        // a degraded card gained here — and the recorder drops unedited non-new messages.
        var addedForEmit: List<TimelinePost> = emptyList()
        var addedMemberIds: Set<Long> = emptySet()
        val applied = updatePostsInSession(epoch) { current ->
            val before = current.mapTo(HashSet()) { it.chatId to it.id }
            val next = foldRawIntoCurrent(current, newPosts)
            addedForEmit = next.filter { (it.chatId to it.id) !in before }
            addedMemberIds = newlyAddedMemberIds(current, next, chat.id)
            next
        }
        // A logout bumped the epoch before the CAS landed: the retry skipped the write, but
        // the captures still hold the first attempt's diff against the previous account's
        // pool — announcing or archiving it would leak that account's posts.
        if (!applied) return
        // Emit AFTER the state write so any listener sees a consistent feed.
        // tryEmit can never block under DROP_OLDEST, so we don't risk back-pressuring
        // the ingest path on a slow downstream collector.
        for (post in addedForEmit) _newArrivals.tryEmit(post)

        // Archive baseline + reconcile, enqueued into the ordered [ArchiveRecorder].
        // Messages new to the feed get a "first-observed" version so every post that
        // reaches the feed has at least one in the archive. Two shapes:
        //   * `editDate == 0` — genuine as-published anchor (origin PUBLISHED).
        //   * `editDate != 0` — post was already edited before we saw it; we
        //     record THIS state with `priorEditedAtMs = msg.editDate` (origin
        //     FIRST_SEEN_EDITED).
        //
        // Pre-fix, the `editDate != 0` branch was skipped entirely. That left
        // any later `UpdateDeleteMessages` for those posts producing an
        // **orphan DELETED row** (schema v1) — no VERSION to JOIN against, so the
        // tombstone-feed rendered an empty card (no title, no text, no
        // media). The reader saw mysterious blank rows at the bottom of the
        // feed. Deletion is now a state on an archived message, so a message
        // the archive never held cannot be marked deleted at all, and this
        // branch keeps posts from reaching the feed without a version.
        //
        // Messages the feed already held are passed too: an edited one whose editDate
        // is newer than the archive's latest version is reconciled into a new version
        // (origin RECONCILED; an edit missed while the app was closed). The recorder drops unedited
        // re-ingests and already-seen states before enqueueing, so this loop stays a
        // map lookup per message.
        // Same epoch guard before the archive fan-out — a logout landing between the
        // _posts write above and here must not enqueue account A's posts into the
        // archive account B is about to reuse.
        val recorder = archiveRecorder
        if (recorder != null && recorder.capturesEditsFor(chat.id) && sessionEpoch.get() == epoch) {
            val channelMeta = newPosts.firstOrNull()?.archiveChannelMeta()
            for (raw in full) {
                recorder.recordIngest(raw, newToFeed = raw.id in addedMemberIds, channel = channelMeta)
            }
        }
    }

    /**
     * Layer-2 visibility repair: request a networked rebuild of an album card that just
     * became focused — a degraded one (one member, `mediaAlbumId != 0`) or one
     * [albumMayBeIncomplete] flags. Deduped per (chatId, mediaAlbumId) and throttled by the
     * single-consumer drain below; a no-op for non-albums and for albums already verified
     * this session ([albumVerdicts]), so a whole album is not re-fetched on every focus.
     * The dedup key is held for the whole throttle window (cleared after the post-dispatch
     * delay), so concurrent requests and a card scrolling in/out/in within the window
     * coalesce into one repair; an album the repair could not settle (busy history window,
     * under-returned window, failure) re-enqueues on the next focus after the key clears.
     */
    fun requestAlbumRepair(chatId: Long, anchorId: Long, mediaAlbumId: Long) {
        if (mediaAlbumId == 0L) return
        val key = chatId to mediaAlbumId
        if (synchronized(albumVerdicts) { albumVerdicts[key] } is AlbumVerdict.Verified) return
        if (albumRepairQueued.add(key)) {
            albumRepairRequests.trySend(AlbumRepairRequest(chatId, anchorId, mediaAlbumId))
        }
    }

    /**
     * Whether the album card (chatId, mediaAlbumId) in the pool may still be missing members:
     * it entered through a lead with fewer than 10 members and was not proven complete
     * ([albumVerdicts]). Cheap and non-suspending — the merged feed's focus tracker calls it
     * to widen the Layer-2 trigger beyond single-member cards. An album bounded below whose
     * newest member has since turned out to be the chat's newest message reads as complete.
     */
    fun albumMayBeIncomplete(chatId: Long, mediaAlbumId: Long): Boolean {
        if (mediaAlbumId == 0L) return false
        val verdict = synchronized(albumVerdicts) { albumVerdicts[chatId to mediaAlbumId] }
        val bounds = (verdict as? AlbumVerdict.PossiblyPartial ?: return false).bounds ?: return true
        return !(bounds.boundedBelow && bounds.maxMemberId == newestMessageIds[chatId])
    }

    private fun newestKnownId(chatId: Long): Long = newestMessageIds[chatId] ?: 0L

    /**
     * Stores [result]'s verdict for every album it carries: settled → [AlbumVerdict.Verified],
     * otherwise possibly partial unless already verified this session. Callers hold the
     * session epoch they captured, so a verdict never lands in the next account's map.
     */
    private fun recordAlbumVerdicts(chatId: Long, result: AlbumCoalesceResult) {
        val albumIds = result.albumIds
        if (albumIds.isEmpty()) return
        synchronized(albumVerdicts) {
            for (albumId in albumIds) {
                val key = chatId to albumId
                val verdict = when {
                    albumId in result.settledAlbumIds -> AlbumVerdict.Verified
                    albumVerdicts[key] is AlbumVerdict.Verified -> AlbumVerdict.Verified
                    else -> AlbumVerdict.PossiblyPartial(result.bounds[albumId])
                }
                albumVerdicts[key] = verdict
            }
        }
    }

    private suspend fun performAlbumRepair(req: AlbumRepairRequest) {
        val epoch = sessionEpoch.get()
        val chat = registry.chat(req.chatId) ?: return
        if (!chat.isChannel()) return
        // The shared GetChatHistory window is busy (user-driven opens / paging, the backfill):
        // spend nothing and leave the album flagged — the next focus after the dedup key
        // clears retries. Never queued behind the window.
        if (albums.historyWindowFull()) return
        // The anchor is the card already in _posts, so this GetMessage is a local cache hit
        // (per-message index); the only call that actually reaches the server is the sibling
        // window below (AlbumCoalescer.coalesceWithProof, budget 1, window-gated).
        val anchor = runCatching { td.send(TdApi.GetMessage(req.chatId, req.anchorId)) }
            .warnUnlessCancelled(TAG, "albumRepairAnchor(${req.chatId},${req.anchorId})").getOrNull() ?: return
        // The members the card already shows; a pure read of the current snapshot.
        val known = _posts.value
            .firstOrNull { it.chatId == req.chatId && (it.id == req.anchorId || req.anchorId in it.albumMessageIds) }
            ?.albumMessageIds.orEmpty().toSet() + anchor.id
        // The surround GetChatHistory may legitimately under-return: TDLib serves
        // the locally-available slice — often exactly the anchor the GetMessage
        // above just cached — without filling the whole window from the server in
        // one pass ("the number of returned messages ... can be smaller than the
        // specified limit"; the documented client pattern is to repeat the call).
        // Retry a bounded number of times while a pass brought nothing new (no new member
        // and no message outside the album): the first call warms TDLib's history around
        // the anchor, the retry reads the warmed cache. Without this, a single under-return
        // left the degraded 1-photo card with no later rescue — re-enqueue only happens on
        // a focus change back to this card.
        var result: AlbumCoalesceResult? = null
        for (attempt in 1..ALBUM_REPAIR_FETCH_ATTEMPTS) {
            val pass = albums.coalesceWithProof(
                req.chatId,
                listOf(anchor),
                maxNetworked = 1,
                newestKnownId = newestKnownId(req.chatId),
            )
            result = pass
            if (!repairPassUnderReturned(pass, req.mediaAlbumId, known)) break
            if (attempt < ALBUM_REPAIR_FETCH_ATTEMPTS) delay(ALBUM_REPAIR_RETRY_DELAY_MS)
        }
        val outcome = result ?: return
        if (sessionEpoch.get() != epoch) return
        recordAlbumVerdicts(req.chatId, outcome)
        val members = outcome.messages.filter { it.mediaAlbumId == req.mediaAlbumId }
        if (members.all { it.id in known }) {
            // A real server slice around the album (not the under-returned cached anchor)
            // that found nothing new is authoritative: the card already shows every member,
            // so it is not fetched again on the next focus.
            if (req.mediaAlbumId in outcome.windowAlbumIds) {
                synchronized(albumVerdicts) { albumVerdicts[req.chatId to req.mediaAlbumId] = AlbumVerdict.Verified }
            }
            return
        }
        val replyBudget = ReplyNetworkBudget(PAGE_REPLY_NETWORK_BUDGET)
        val mappedAll = outcome.messages.map { mapper.toChannelPost(it, chat, replyBudget = replyBudget) }
            .filter { it.content !is PostContent.Unsupported }
        // Logout may have wiped state during the networked coalesce/map suspension —
        // don't re-inject the previous account's posts into a freshly-cleared feed.
        if (sessionEpoch.get() != epoch) return
        val mapped = mappedAll.withoutRecentlyDeleted()
        if (mapped.isEmpty()) return
        updatePostsInSession(epoch) { foldRawIntoCurrent(it, mapped) }
    }

    /**
     * A repair pass that is worth repeating: it neither settled the album nor was deferred
     * by the busy window, its window held nothing beyond the album's own members, and it
     * brought no member beyond [known] — TDLib's under-returned surround window (often just
     * the anchor), or a failed send. A pass that came back with a real slice of history is
     * not repeated, even when it could not settle the album.
     */
    private fun repairPassUnderReturned(pass: AlbumCoalesceResult, albumId: Long, known: Set<Long>): Boolean =
        albumId !in pass.settledAlbumIds &&
            albumId !in pass.windowAlbumIds &&
            !pass.networkDeferred &&
            pass.messages.all { it.mediaAlbumId != albumId || it.id in known }

    /**
     * Buffer the update; the call that opens a window schedules its single flush, which
     * applies everything buffered in one `_posts.update` after
     * [INTERACTION_INFO_COALESCE_MS].
     */
    private fun handleInteractionInfo(update: TdApi.UpdateMessageInteractionInfo) {
        val info = update.interactionInfo ?: return
        if (interactionInfo.offer(update.chatId, update.messageId, info)) {
            scope.launch {
                delay(INTERACTION_INFO_COALESCE_MS)
                val drained = interactionInfo.drain()
                suspendRunCatching { _posts.update { current -> applyInteractionInfo(current, drained) } }
                    .warnUnlessCancelled(TAG, "interactionInfoFlush")
            }
        }
    }

    private fun handleEdited(update: TdApi.UpdateMessageEdited) {
        // For an album the edit (almost always a caption tweak) targets one specific
        // sub-message id, but our merged anchor's id may be a different sibling. Stamp
        // editDate on the anchor whose albumMessageIds contains the touched id so the
        // "edited" badge refreshes regardless of which member the edit landed on.
        //
        // editDate semantics (tdlib/td#2294): UME with editDate == 0 fires for
        // non-edit changes (reactions appearing in big supergroups, fact-check
        // additions, etc.) — it's an internal "something changed" signal, not a
        // human/bot edit. Only editDate > 0 should stamp the badge AND trigger
        // archive capture.
        //
        // The reply markup is applied BEFORE that gate: a bot editing only its inline
        // keyboard (editMessageReplyMarkup) is not a content edit, and the update still
        // carries the new markup.
        applyReplyMarkup(update)
        if (update.editDate <= 0) return

        // editDate stamp + revisionCount bump together — UME(editDate > 0) is the
        // single canonical signal for "this post was edited", so the EditedChip's
        // count comes from the same path as the badge itself. Counting per
        // UpdateMessageContent instead would inflate on poll votes / live-loc /
        // paid-media reveals (any non-edit UMC).
        updateOnePostByAnyMemberId(update.chatId, update.messageId) {
            it.copy(
                editDate = update.editDate.toLong() * 1000L,
                revisionCount = it.revisionCount + 1,
            )
        }

        // Archive: capture VERSION row regardless of `_posts` membership. The
        // `livePost` lookup is best-effort metadata only — it carries
        // `mediaAlbumId` (fallback `album_key` when the local read fails) and the
        // sender info for upsertChannel. **Crucially, a null livePost must NOT
        // skip the archive write**, because cold-start catch-up via
        // `getChannelDifference` emits `UpdateMessageEdited` for posts that
        // never entered `_posts` this session (top-30 backfill + lastMessage
        // ingest doesn't cover older messages). Pre-fix, those edits were
        // silently dropped from the archive.
        //
        // The mapped TimelinePost in _posts is the wrong source for the content
        // itself — it strips entities and would produce a different hash than
        // the canonical TdApi.MessageContent path (see TdlibContentMetaExtractor
        // KDoc on the phantom-edit regression). The recorder reads the message
        // with GetMessageLocally inside its ordered consumer; the
        // [pendingArchiveEdits] content is the fallback (see [ArchiveRecorder]).
        val recorder = archiveRecorder ?: return
        val buffered = pendingArchiveEdits.commitOnEdited(update.chatId, update.messageId)
        // Archive off (the default), chat excluded or edit capture disabled: nothing
        // enqueued, no local read, no media copy.
        if (!recorder.capturesEditsFor(update.chatId)) return
        // Channel posts only. This handler sees every chat's edits — private chats and
        // groups included — and the settings gate above says nothing about chat type, so
        // without this an edit in a private conversation was archived with the archive on.
        // Comment edits are captured by CommentsRepository (isComment = true) while their
        // thread is observed; recording them here too wrote a second, mislabelled copy.
        if (!registry.isKnownChannel(update.chatId)) return
        val livePost = _posts.value.firstOrNull { p ->
            p.chatId == update.chatId &&
                (p.id == update.messageId || update.messageId in p.albumMessageIds)
        }
        recorder.recordEdit(
            chatId = update.chatId,
            messageId = update.messageId,
            editDate = update.editDate,
            buffered = buffered,
            albumKey = livePost?.mediaAlbumId?.takeIf { it != 0L }?.toString(),
            channel = livePost?.archiveChannelMeta(),
            isComment = false,
        )
    }

    /**
     * Swap in the inline keyboard `updateMessageEdited` carries for [update]'s message.
     * Album-aware: the update may name any member. A member that carries no keyboard must
     * not wipe one carried by a sibling, so a null markup only clears a keyboard owned by
     * the same message. Pure function of the snapshot, safe in the CAS loop.
     */
    private fun applyReplyMarkup(update: TdApi.UpdateMessageEdited) {
        val next = InlineKeyboardMapper.map(update.replyMarkup, update.messageId)
        // Fast path: most edits (and every editDate == 0 heartbeat) leave the markup as is —
        // skip the CAS round-trip over the whole feed for them.
        val live = _posts.value.firstOrNull { p ->
            p.chatId == update.chatId && (p.id == update.messageId || update.messageId in p.albumMessageIds)
        } ?: return
        // The channel's own keyboard: while the reader sees a bot's private version, the
        // change lands in the stored original (see [EphemeralContent.withPublishedKeyboard]).
        if (live.publishedKeyboard == next) return
        updateOnePostByAnyMemberId(update.chatId, update.messageId) { post ->
            val current = post.publishedKeyboard
            when {
                current == next -> post
                next == null && current != null && current.messageId != update.messageId -> post
                else -> EphemeralContent.withPublishedKeyboard(post, next)
            }
        }
    }

    private fun TimelinePost.archiveChannelMeta(): ArchiveRecorder.ChannelMeta =
        ArchiveRecorder.ChannelMeta(
            title = senderName,
            handle = senderHandle,
            photoMinithumb = avatarThumb,
            isVerified = verification != null,
        )

    private fun handleDeleted(update: TdApi.UpdateDeleteMessages) {
        if (!update.isPermanent) return
        rememberDeleted(update.chatId, update.messageIds)
        // A hydrated saved post (not in the pool, so the removal below never sees it) leaves
        // Saved with its message; its bookmark key stays, like any unavailable bookmark.
        if (_savedHydrated.value.isNotEmpty()) {
            val deleted = update.messageIds.toHashSet()
            val chatId = update.chatId
            _savedHydrated.update { current ->
                val gone = current.filterValues { p ->
                    p.chatId == chatId && (p.id in deleted || (p.albumMessageIds.isNotEmpty() && p.albumMessageIds.all { it in deleted }))
                }.keys
                if (gone.isEmpty()) current else current.mutate { it.keys.removeAll(gone) }
            }
        }
        if (_storyHydrated.value.isNotEmpty()) {
            val deleted = update.messageIds.toHashSet()
            val chatId = update.chatId
            _storyHydrated.update { current ->
                val gone = current.filterValues { p ->
                    p.chatId == chatId && (p.id in deleted || p.albumMessageIds.any { it in deleted })
                }.keys
                if (gone.isEmpty()) current else current.mutate { it.keys.removeAll(gone) }
            }
        }

        // Single read of each archive gate up front, from the in-memory settings snapshot, so
        // a Settings flip mid-update can't split the branches below:
        //  * [archiveEnabled] — the recorder gets the ids whenever the archive is on; it
        //    applies the Deletions switch and the per-chat exclusion itself (and journals
        //    those decisions), so its semantics are unchanged.
        //  * [keepsTombstones] — the feed keeps a deleted post as a tombstone only when the
        //    archive actually records deletions for THIS chat (on + Deletions capture on +
        //    chat not excluded). Otherwise the update behaves exactly as with the archive
        //    off: rows leave and the dissolve hint fires. Gating the tombstone on the global
        //    switch alone left ghosts in excluded channels that the archive never stored —
        //    gone on the next launch, with no versions to open.
        //  * Chat type — the archive holds channel posts and the comments of observed
        //    threads, and a delete can only mark a row it already holds. Supergroups
        //    (channels, discussion groups) keep their deletes so an archived comment deleted
        //    while its thread is closed is still marked; private chats, basic groups and
        //    secret chats never reach the recorder (nothing of theirs is held, and the
        //    journal line alone would name the conversation).
        val archiveEnabled = archiveRepository?.isEnabled() == true &&
            registry.isKnownSupergroup(update.chatId)
        val keepsTombstones = archiveEnabled &&
            archiveRepository?.keepsDeletionsFor(ChatRef.tdlib(update.chatId)) == true

        // Archive: hand the deleted ids to the recorder, which debounces them per chat
        // (200 ms quiet window) and drains through `captureTdlibDeleteSmart` in its
        // ordered consumer. **Debounce is per chat, not per album.** The previous
        // shape grouped by `_posts.value`'s `mediaAlbumId`, which was unreachable on
        // cold-start catch-up — `getChannelDifference` emits
        // `UpdateDeleteMessages` for posts the user never scrolled to, leaving
        // `mediaAlbumId` unrecoverable from the feed and the entire delete
        // event dropped from the archive. Routing every id through
        // `captureTdlibDeleteSmart` lets the archive recover album grouping
        // from its own VERSION history (`selectAlbumKeyForMessage`) instead;
        // the per-chat debounce still collapses split pulses for live admin
        // deletes. Channel metadata: best-effort sample from the feed.
        if (archiveEnabled) {
            archiveRecorder?.recordDelete(
                chatId = update.chatId,
                messageIds = update.messageIds,
                channel = _posts.value.firstOrNull { it.chatId == update.chatId }?.archiveChannelMeta(),
            )
        }

        val ids = update.messageIds.toHashSet()
        // Live-delete hint for the dissolve effect, emitted BEFORE the rows leave [_posts] so
        // a screen still showing one can capture it first. Only for a real live delete that
        // takes whole rows out: where the archive keeps this chat's deletions they stay as
        // tombstones (nothing leaves), and a delete replayed from TDLib's cache is not
        // something happening now. Evaluated on a snapshot outside the CAS lambda below,
        // which stays pure.
        if (!keepsTombstones && !update.fromCache) {
            val removed = dev.lyo.hortay.data.rowsRemovedWhole(_posts.value, update.chatId, ids)
            if (removed.isNotEmpty()) {
                _liveDeletions.tryEmit(dev.lyo.hortay.data.LiveDeletion(update.chatId, removed))
            }
        }
        // The surviving member ids of each degraded album whose anchor was deleted, one
        // entry per album: one delete can orphan several albums, and each is rebuilt.
        // Emptied at the start of every CAS attempt below: `update` may run its lambda
        // more than once, and only the attempt that won may ask for a re-read — a losing
        // attempt's candidate (the album changed under it) would cost a needless fetch.
        val orphanedAlbums = java.util.concurrent.ConcurrentLinkedQueue<List<Long>>()
        if (keepsTombstones) {
            // Archive mode: tombstone deleted posts with isDeleted=true so a
            // DeletedBadge can surface in the feed instead of the post vanishing silently.
            // Albums whose anchor is fully deleted also get tombstoned; partially-deleted
            // albums are trimmed the same as non-archive mode (individual members have no
            // separate card the user could read, so trimming is lossless from UX perspective).
            _posts.update { current ->
                orphanedAlbums.clear()
                current.mutate { list ->
                    val toRemove = mutableListOf<Int>()
                    for (i in list.indices) {
                        val post = list[i]
                        if (post.chatId != update.chatId) continue
                        val albumIds = post.albumMessageIds
                        if (albumIds.isEmpty()) {
                            if (post.id in ids) list[i] = post.copy(isDeleted = true)
                            continue
                        }
                        // Album: if every member was deleted, tombstone the anchor.
                        val survivedIds = albumIds.filterNot { it in ids }
                        if (survivedIds.size == albumIds.size) continue
                        if (survivedIds.isEmpty()) {
                            list[i] = post.copy(isDeleted = true)
                            continue
                        }
                        // Partial album deletion: trim members that were removed.
                        val keepIdx = albumIds.withIndex()
                            .filter { (_, id) -> id !in ids }
                            .map { (idx, _) -> idx }
                            .toSet()
                        val content = post.content
                        if (content is PostContent.PhotoAlbum) {
                            // Nothing left to draw → same as a fully deleted album.
                            list[i] = post.trimmedPhotoAlbum(content, keepIdx, survivedIds)
                                ?: post.copy(isDeleted = true)
                        } else if (content is PostContent.FileAlbum) {
                            list[i] = post.trimmedFileAlbum(content, survivedIds)
                                ?: post.copy(isDeleted = true)
                        } else if (post.id in survivedIds) {
                            // Degraded album (the card still renders a single member's
                            // content): with the anchor alive only the member list shrinks.
                            list[i] = post.copy(albumMessageIds = survivedIds)
                        } else {
                            // The anchor itself was deleted: this card's content is gone,
                            // but the other members are not — re-read them below.
                            toRemove += i
                            orphanedAlbums.add(survivedIds)
                        }
                    }
                    for (idx in toRemove.asReversed()) list.removeAt(idx)
                }
            }
        } else {
            _posts.update { current ->
                orphanedAlbums.clear()
                current.mutate { list ->
                    val toRemove = mutableListOf<Int>()
                    for (i in list.indices) {
                        val post = list[i]
                        if (post.chatId != update.chatId) continue
                        val albumIds = post.albumMessageIds
                        if (albumIds.isEmpty()) {
                            if (post.id in ids) toRemove += i
                            continue
                        }
                        // Album: trim deleted members from items[] (mergeAlbumMembers builds
                        // items in albumMessageIds order, so they correspond by index). Drop
                        // the whole post if every member was deleted.
                        val survivedIds = albumIds.filterNot { it in ids }
                        if (survivedIds.size == albumIds.size) continue
                        if (survivedIds.isEmpty()) {
                            toRemove += i
                            continue
                        }
                        val keepIdx = albumIds.withIndex()
                            .filter { (_, id) -> id !in ids }
                            .map { (idx, _) -> idx }
                            .toSet()
                        val content = post.content
                        if (content is PostContent.PhotoAlbum) {
                            val trimmed = post.trimmedPhotoAlbum(content, keepIdx, survivedIds)
                            // Nothing left to draw → same as a fully deleted album.
                            if (trimmed == null) toRemove += i else list[i] = trimmed
                        } else if (content is PostContent.FileAlbum) {
                            val trimmed = post.trimmedFileAlbum(content, survivedIds)
                            if (trimmed == null) toRemove += i else list[i] = trimmed
                        } else if (post.id in survivedIds) {
                            // Degraded album (the card still renders a single member's
                            // content): with the anchor alive only the member list shrinks.
                            list[i] = post.copy(albumMessageIds = survivedIds)
                        } else {
                            // The anchor itself was deleted: this card's content is gone,
                            // but the other members are not — re-read them below.
                            toRemove += i
                            orphanedAlbums.add(survivedIds)
                        }
                    }
                    for (idx in toRemove.asReversed()) list.removeAt(idx)
                }
            }
        }
        if (orphanedAlbums.isNotEmpty()) reingestAlbumSurvivors(update.chatId, orphanedAlbums.toList())
    }

    /**
     * A photo album card trimmed to the members that survived a delete, or null when no
     * item is left to draw (the caller then treats the card as fully deleted). Pure — it
     * runs inside [handleDeleted]'s `_posts.update` CAS lambda.
     *
     * When the deleted members include the anchor, the card's id moves to the lowest
     * surviving member. Keeping the deleted id left every action keyed on `post.id` —
     * report, summarize, the bookmark key, the Layer-2 album repair — aimed at a message
     * that no longer exists. The feed row key is `(chatId, mediaAlbumId)` for albums
     * (`feedItemKey`), so the row keeps its identity and does not remount; read state
     * keys on the highest member id, which a trim never raises.
     */
    private fun TimelinePost.trimmedPhotoAlbum(
        content: PostContent.PhotoAlbum,
        keepIdx: Set<Int>,
        survivedIds: List<Long>,
    ): TimelinePost? {
        val newItems = content.items.filterIndexed { idx, _ -> idx in keepIdx }
        if (newItems.isEmpty() || survivedIds.isEmpty()) return null
        return copy(
            id = if (id in survivedIds) id else survivedIds.min(),
            content = content.copy(items = newItems),
            albumMessageIds = survivedIds,
        )
    }

    /**
     * A document / audio album card trimmed to the members that survived a delete, or null
     * when none is left. Items carry their own message ids, so they are kept by id; the
     * card id moves to the lowest survivor when the anchor went, as in [trimmedPhotoAlbum].
     * A keyboard carried by a deleted member goes with it. Pure — runs inside
     * [handleDeleted]'s CAS lambda.
     */
    private fun TimelinePost.trimmedFileAlbum(
        content: PostContent.FileAlbum,
        survivedIds: List<Long>,
    ): TimelinePost? {
        if (survivedIds.isEmpty()) return null
        val alive = survivedIds.toHashSet()
        val newItems = content.items.filter { it.messageId in alive }
        if (newItems.isEmpty()) return null
        return copy(
            id = if (id in alive) id else survivedIds.min(),
            content = content.copy(items = newItems.toImmutableList()),
            albumMessageIds = survivedIds,
            inlineKeyboard = inlineKeyboard?.takeIf { it.messageId in alive },
        )
    }

    /**
     * Rebuild the card of a degraded album (one member's content, e.g. a document album
     * whose siblings never loaded) whose anchor was deleted while other members survive.
     * Such a card carries only its anchor's content (see [PostFilterStrategy]), so the
     * survivors can't be re-rendered from it; they are read
     * back from TDLib's local database — ONE survivor per album with `GetMessageLocally`
     * (offline, never behind the FLOOD_WAIT gate), its siblings via the offline coalesce —
     * and ingested as a fresh album. [survivorsPerAlbum] holds one entry per orphaned
     * album (a single delete can orphan several), each with that album's surviving ids;
     * the next survivor OF THE SAME ALBUM is tried only when one isn't held locally, and
     * every album is rebuilt — stopping after the first ingest left the others missing.
     * Without this the remaining files vanished from the feed until the next refresh of
     * that channel. Formerly one gated `GetMessage` and one full album ingest per survivor.
     */
    private fun reingestAlbumSurvivors(chatId: Long, survivorsPerAlbum: List<List<Long>>) {
        scope.launch {
            for (survivors in survivorsPerAlbum) {
                for (id in survivors.sorted()) {
                    val message = suspendRunCatching { td.send(TdApi.GetMessageLocally(chatId, id)) }
                        .warnUnlessCancelled(TAG, "reingestAlbumSurvivors($chatId,$id)")
                        .getOrNull() ?: continue
                    suspendRunCatching { ingest(chatId, listOf(message)) }
                        .warnUnlessCancelled(TAG, "reingestAlbumSurvivors($chatId,$id)")
                    break
                }
            }
        }
    }

    private fun handleContentChanged(update: TdApi.UpdateMessageContent) {
        // Locate the post the update targets — either by anchor id or by
        // membership in an already-merged album's `albumMessageIds`. We do
        // the lookup BEFORE deciding the strategy because the right branch
        // depends on whether the post is an album at all, not just on
        // whether its anchor id matches the update.
        //
        // The previous shape gated on "anchor.id == update.messageId" via
        // [updateOnePost] and treated that as solo. That misclassified
        // album anchor edits: TDLib emits `UpdateMessageContent(messageId
        // = M1, newContent = MessagePhoto)` whenever an admin edits the
        // caption (Telegram attaches captions to the anchor — per
        // tdlib/td#2312, the first album member is the caption-carrier).
        // The naive `.copy(content = mapper.map(newContent))` replaced
        // the merged `PhotoAlbum(items = [5 photos])` with
        // `PhotoAlbum(items = [1 photo from M1])` while `albumMessageIds`
        // still claimed 5 siblings — inconsistent state, UI rendered
        // `content.items`, the 5-photo card visibly collapsed to 1 photo.
        // The user-visible regression was "card was correct, then a
        // second later it shrank to one image".
        //
        // The right gate is [TimelinePost.mediaAlbumId]: anything with a
        // non-zero album id must re-ingest the whole group, regardless of
        // which member id the update names.
        // Archive: stash the new content as the fallback for the edit capture, which
        // happens in handleEdited when a paired UpdateMessageEdited(editDate > 0)
        // confirms this is a real admin edit (not a poll vote / live loc / etc.).
        // Skipped while the archive is off (the default). See PendingEditBuffer.
        if (archiveRecorder?.capturesEditsFor(update.chatId) == true && registry.isKnownChannel(update.chatId)) {
            pendingArchiveEdits.stash(update.chatId, update.messageId, update.newContent)
        }

        val target = _posts.value.firstOrNull { post ->
            post.chatId == update.chatId &&
                (post.id == update.messageId || update.messageId in post.albumMessageIds)
        } ?: return

        if (target.mediaAlbumId == 0L) {
            // Solo post — fast path, swap content in place. revisionCount is
            // NOT bumped here: UMC fires for any content mutation (poll votes,
            // live-location ticks, paid-media reveals); the chip's counter is
            // bumped from handleEdited(editDate > 0) only.
            // While the reader sees a bot's private version, the published change goes to
            // the stored original and shows when the reader reverts.
            val mapped = MessageContentMapper.map(update.newContent, res)
            updateOnePost(update.chatId, update.messageId) {
                EphemeralContent.withPublishedContent(it, mapped)
            }
            return
        }

        // Album member edit (anchor OR sibling). Re-ingest the whole album
        // so the merged card stays consistent: GetMessageLocally(touched id) →
        // handleNewMessage → debounce → ingest → AlbumCoalescer.coalesce
        // rescues the siblings → foldRawIntoCurrent replaces the merged
        // anchor cleanly with the freshly-coalesced 5-member set carrying
        // the new caption.
        //
        // Note: we deliberately do not bump editDate here — the paired
        // UpdateMessageEdited event arrives separately and is the
        // authoritative source. The re-ingest resyncs the full album
        // content; any intermediate "edited" badge would beat the
        // official update only by a frame and isn't worth the
        // read-modify-write on _posts.
        //
        // Local read: TDLib just announced this message, so it holds it, and live ingest
        // stays offline. The gated `GetMessage` parked here for the whole sanction under
        // FLOOD_WAIT (the card kept its old caption) and could reach the server for a
        // message deleted meanwhile.
        scope.launch {
            val msg = runCatching { td.send(TdApi.GetMessageLocally(update.chatId, update.messageId)) }
                .warnUnlessCancelled(TAG, "getMessageLocally(${update.chatId},${update.messageId})")
                .getOrNull() ?: return@launch
            handleNewMessage(msg, fromNewMessage = false)
            // revisionCount intentionally not bumped here. The paired
            // UpdateMessageEdited(editDate > 0) is the canonical edit signal —
            // handleEdited bumps the count once per real admin edit. Bumping in
            // both places (UMC + UME) double-counted album edits.
        }
    }

    /**
     * `updateMessageEphemeralContent`: a bot replaced a post for this reader alone (usually
     * after a tap on its inline button), or the replacement is gone (null). Display only —
     * see [EphemeralContent] and ARCHITECTURE.md → "Ephemeral content":
     *  - the payload is mapped here, ahead of the CAS loop, and swapped in by a pure
     *    function of the snapshot ([EphemeralContent.apply]); no request of any kind, the
     *    update carries everything and the post keeps its published side for the revert;
     *  - not an edit: `editDate` and `revisionCount` stay, nothing reaches the archive
     *    (it reads `Message.content`, which this update leaves untouched), no
     *    [LiveDeletion] hint;
     *  - pool posts only (the feed, channel screens). Albums are skipped: a bot answers a
     *    callback query from an inline keyboard, and a media group carries none at send
     *    time, so a merged album card swapping one member's content has no real case.
     */
    private fun handleEphemeralContent(update: TdApi.UpdateMessageEphemeralContent) {
        val target = _posts.value.firstOrNull { it.chatId == update.chatId && it.id == update.messageId } ?: return
        if (target.mediaAlbumId != 0L) return
        val ephemeral = update.ephemeralContent
        if (ephemeral == null && !target.isEphemeral) return
        val view = ephemeral?.let { EphemeralContent.viewOf(it, update.messageId, res) }
        updateOnePost(update.chatId, update.messageId) { EphemeralContent.apply(it, view) }
    }

    /**
     * "Show original" on a post a bot replaced for this reader: td_api.tl
     * `deleteMessageEphemeralContent` "removes the ephemeral content of a message and
     * reverts the message state to the original". The swap back arrives as
     * `updateMessageEphemeralContent(null)` ([handleEphemeralContent]); nothing is changed
     * locally before it. Through [td.send], so the FLOOD_WAIT gate applies. Returns
     * whether TDLib accepted it; a failure goes to the message bus.
     */
    suspend fun restoreEphemeral(chatId: Long, messageId: Long): Boolean =
        runCatching { td.send(TdApi.DeleteMessageEphemeralContent(chatId, messageId)) }
            .warnUnlessCancelled(TAG, "restoreEphemeral($chatId,$messageId)")
            .onFailure { it.surfaceTo(userMessages, res, dev.lyo.hortay.R.string.op_restore_original, connection.value) }
            .isSuccess

    /**
     * Optimistic reaction toggle for the feed. The UI applies the obvious local effect
     * (chip flips, count adjusts by one) BEFORE the RPC, then dispatches the real
     * `AddMessageReaction` / `RemoveMessageReaction` via [ChannelActionsRepository].
     * The eventual `UpdateMessageInteractionInfo` overwrites this state with server
     * truth on the same `_posts.update` path the live update stream uses
     * ([applyInteractionInfo]) — so a slightly-off optimistic guess can never
     * stick. On RPC failure, the caller invokes this method again with the inverted
     * [nowChosen] to roll back the visual change.
     *
     * Album-aware: pass any member id and the anchor's reactions are flipped — keeps
     * one card in lockstep with however TDLib happens to address the message.
     */
    fun applyOptimisticReaction(
        chatId: Long,
        messageId: Long,
        kind: ReactionKind,
        nowChosen: Boolean,
    ) {
        updateOnePostByAnyMemberId(chatId, messageId) {
            it.copy(reactions = ReactionTogglePolicy.apply(it.reactions, kind, nowChosen))
        }
    }

    /**
     * Optimistic poll-vote flip. The UI marks selected rows with [PollOption.isBeingChosen]
     * BEFORE the RPC, so the tap feels instant (a Material progress shimmer rides the row).
     * The eventual `UpdateMessageContent` from TDLib overwrites the local guess with server
     * truth via [handleContentChanged] — percentages and counts settle there. On RPC failure
     * the caller invokes [clearPollPending] with `revert=true` to undo the flip.
     *
     * [chosenIndices] is the post-tap selection set keyed off [PollOption.index]:
     *   * `[]` → user is retracting (regular polls only — quiz rejects server-side);
     *   * `[i]` → single-answer poll, or one pick in a multi-answer commit;
     *   * `[i, j, …]` → multi-answer poll commit.
     */
    fun applyOptimisticPollAnswer(
        chatId: Long,
        messageId: Long,
        chosenIndices: IntArray,
    ) {
        val selection: Set<Int> = chosenIndices.toHashSet()
        updateOnePostByAnyMemberId(chatId, messageId) { post ->
            val poll = post.content as? PostContent.Poll ?: return@updateOnePostByAnyMemberId post
            post.copy(content = PollVotePolicy.applyOptimistic(poll, selection))
        }
    }

    /**
     * Drop [PollOption.isBeingChosen] shimmer set by [applyOptimisticPollAnswer]. Called from
     * the action repository's coroutine when the SetPollAnswer RPC settles — on success the
     * eventual `UpdateMessageContent` carries the final percentages so we just drop the
     * shimmer. On failure ([revert]=true) every option the optimistic step flipped is flipped
     * back, restoring the pre-tap selection (retracts and vote changes included) — see
     * [PollVotePolicy].
     */
    fun clearPollPending(chatId: Long, messageId: Long, revert: Boolean) {
        updateOnePostByAnyMemberId(chatId, messageId) { post ->
            val poll = post.content as? PostContent.Poll ?: return@updateOnePostByAnyMemberId post
            val cleared = PollVotePolicy.clearPending(poll, revert) ?: return@updateOnePostByAnyMemberId post
            post.copy(content = cleared)
        }
    }

    private fun handleIsPinnedChanged(update: TdApi.UpdateMessageIsPinned) {
        _pinnedChanged.tryEmit(update.chatId)
        // Pin badge: TDLib pins one specific message; for an album in our timeline that
        // can be any sibling (Telegram typically pins the caption-carrier, but admins
        // can pin any). Match by either anchor id or any album member id and set the
        // anchor's isPinned to the update's value.
        updateOnePostByAnyMemberId(update.chatId, update.messageId) {
            it.copy(isPinned = update.isPinned)
        }
    }

    /**
     * Single-post update helper. PersistentList's `set(idx, value)` returns a new
     * snapshot in O(log N) via structural sharing — none of the unchanged entries are
     * copied. Compare with the old `current.toMutableList().also { it[idx] = ... }`
     * which copied the whole array on every event.
     */
    private inline fun updateOnePost(
        chatId: Long,
        messageId: Long,
        crossinline transform: (TimelinePost) -> TimelinePost,
    ) {
        _posts.update { current ->
            val idx = current.indexOfFirst { it.chatId == chatId && it.id == messageId }
            if (idx == -1) current else current.replacingAt(idx, transform(current[idx]))
        }
    }

    /**
     * Same as [updateOnePost] but matches by anchor id OR any of the post's
     * [TimelinePost.albumMessageIds]. Use this for events whose [messageId] can refer
     * to any member of an already-merged album (UpdateMessageEdited,
     * UpdateMessageIsPinned, UpdateMessageContent on a non-anchor sibling).
     */
    private inline fun updateOnePostByAnyMemberId(
        chatId: Long,
        messageId: Long,
        crossinline transform: (TimelinePost) -> TimelinePost,
    ) {
        _posts.update { current ->
            val idx = current.indexOfFirst { post ->
                post.chatId == chatId &&
                    (post.id == messageId || messageId in post.albumMessageIds)
            }
            if (idx == -1) current else current.replacingAt(idx, transform(current[idx]))
        }
    }

    /**
     * Fetch the full body of a partial rich message and swap it into the feed. TDLib caps the
     * inline `messageRichMessage` at a truncated block prefix (`RichMessage.isFull == false`,
     * tdlib/td 1.8.66); the rest is delivered only on demand via [TdApi.GetFullRichMessage].
     *
     * Contract:
     *  - **Explicit reader intent only.** Called when the post-detail / comments-anchor surface
     *    mounts a partial rich post — NOT during feed scrolling. Prefetching full documents for
     *    the feed would spend the shared cold-start `GetChatHistory`/RPC budget (FLOOD_WAIT
     *    class, see ARCHITECTURE.md "Cold-start contract") on content the clamped card never
     *    shows; the clamped prefix renders fine on its own.
     *  - **Single send path.** Routes through [td.send] like every other RPC, so the central
     *    FLOOD_WAIT gate (420/429) and error routing in [TdClient] apply. No internal retry —
     *    a failure clears the in-flight key so a later mount re-attempts.
     *  - **Single-flight per message.** [richFullFetchInFlight] collapses concurrent callers to
     *    one RPC; an already-full or absent post short-circuits before touching the network.
     *  - **Pure snapshot update.** On success the post is swapped inside [updateOnePost] as a
     *    pure function of the snapshot (find by id, swap content iff it is still the exact
     *    partial captured before the RPC — reference equality), so it is safe in the
     *    [MutableStateFlow.update] CAS loop. A live `updateMessageContent` edit that lands
     *    during the RPC wins — the guard leaves the newer (or non-RichMessage) content untouched.
     */
    suspend fun ensureFullRichMessage(chatId: Long, messageId: Long) {
        val existing = _posts.value
            .firstOrNull { it.chatId == chatId && it.id == messageId }
            ?.content as? PostContent.RichMessage
            ?: return
        if (existing.document.isFull) return

        val key = chatId to messageId
        if (!richFullFetchInFlight.add(key)) return
        val epoch = sessionEpoch.get()
        try {
            // Fetching (overwrites any prior Failed so a retry clears the error affordance).
            _richFullFetch.update { it.putting(key, RichFullFetchStatus.Fetching) }
            val full = runCatching { td.send(TdApi.GetFullRichMessage(chatId, messageId)) }
                .warnUnlessCancelled(TAG, "getFullRichMessage($chatId,$messageId)")
                .getOrNull()
            if (full == null) {
                // Surface the failure so the detail surface can offer a retry; the in-flight key
                // clears in `finally`, so the retry re-attempts.
                _richFullFetch.update { it.putting(key, RichFullFetchStatus.Failed) }
                return
            }
            // A logout may have landed while we were parked on the send — don't re-inject
            // account A's content into the freshly-wiped feed (mirrors the ingest epoch guard).
            if (sessionEpoch.get() != epoch) {
                _richFullFetch.update { it.removing(key) }
                return
            }
            val document = full.toRichDocument()
            val plain = RichPlainText.of(document)
            updateOnePost(chatId, messageId) { post ->
                // Only upgrade if the post still carries the EXACT partial we based this fetch
                // on. A mid-flight `updateMessageContent` edit replaces `content` with a fresh
                // RichMessage instance (handleContentChanged → `copy`), so `post.content` is a
                // DIFFERENT object even though it's still a RichMessage — the earlier `is
                // RichMessage` check passed it through and the stale full body clobbered the
                // newer revision. Reference (not structural) equality is intentional: it is the
                // cheapest possible check and captures exactly "same object I read at capture
                // time", which is the precise race signal. A re-ingest that rebuilds an
                // equal-but-new partial correctly fails this test; the in-flight key is cleared
                // in `finally`, so the next detail mount retries.
                if (post.content === existing) {
                    post.copy(content = PostContent.RichMessage(document, plain))
                } else {
                    post
                }
            }
            // Success: drop the status entry — the upgraded content reaches the UI via `posts`.
            _richFullFetch.update { it.removing(key) }
        } finally {
            // A caller that left mid-fetch must not leave its loading status behind: nobody
            // would clear it, and the next surface would show a spinner with no request.
            if (sessionEpoch.get() == epoch) {
                _richFullFetch.update {
                    if (it[key] == RichFullFetchStatus.Fetching) it.removing(key) else it
                }
            }
            richFullFetchInFlight.remove(key)
        }
    }

    private fun handleChatTitle(update: TdApi.UpdateChatTitle) {
        // Drop the cached TdApi.Chat instead of mutating its `title` in place.
        // Multiple workers read the registry's chat concurrently (handleNewChat,
        // ingest, coalesceAlbum…) and TdApi.Chat is a plain Java POJO without
        // internal synchronisation — a mid-flight reader could otherwise see
        // torn fields (fresh title paired with stale photo). The next reader
        // falls back to `td.send(GetChat(...))`, which is an offline read off
        // TDLib's own local cache and returns a fully-constructed new object.
        registry.forgetChat(update.chatId)
        val newTitle = update.title.orEmpty()
        // Per-row decision logic (channel-as-sender vs personal-author) lives in
        // [applyChatTitleToFeed] in `ChannelMetadataSync.kt`.
        _posts.update { current -> applyChatTitleToFeed(current, update.chatId, newTitle) }
    }

    private fun handleChatPhoto(update: TdApi.UpdateChatPhoto) {
        // See [handleChatTitle] — same rationale for invalidating the entry
        // rather than mutating it in place.
        registry.forgetChat(update.chatId)
        val newThumb = update.photo?.minithumbnail?.data
        val newFileId = update.photo?.small?.id
        // Per-row decision logic in [applyChatPhotoToFeed] (`ChannelMetadataSync.kt`).
        _posts.update { current -> applyChatPhotoToFeed(current, update.chatId, newThumb, newFileId) }
    }

    private fun handleChatAccentColors(update: TdApi.UpdateChatAccentColors) {
        // See [handleChatTitle] — evict so the next mapping reads the new colour.
        registry.forgetChat(update.chatId)
        val color = PeerNameColor.of(update.accentColorId, update.upgradedGiftColors)
        // Per-row decision logic in [applyChatNameColorToFeed] (`ChannelMetadataSync.kt`).
        _posts.update { current -> applyChatNameColorToFeed(current, update.chatId, color) }
    }

    /**
     * Set of chatIds the user has archived in Telegram. Populated by the same
     * dual path as [_mainChatIds]: [handleNewChat] reads `chat.positions`
     * for the warm cache, and UpdateChatAddedToList catches the late-fill
     * first-auth case after [triggerInitialSync]'s `LoadChats(Archive)`
     * drain. Stays a [StateFlow] so the "Архів" tab can show / hide based
     * on whether the user actually has anything archived.
     */
    private val _archivedChatIds = MutableStateFlow<Set<Long>>(emptySet())
    val archivedChatIds: StateFlow<Set<Long>> = _archivedChatIds.asStateFlow()

    // Set of chatIds in the user's main chat list. Populated incrementally by
    // [handleNewChat] (reads `chat.positions` snapshot), the
    // UpdateChatAddedToList listener and the positions carried by
    // UpdateChatPosition / UpdateChatLastMessage ([applyListPosition]) — the
    // late-fill paths for positions that were empty at UpdateNewChat time, the
    // classic cold-start race. A filter source for [subscribedPosts], together
    // with [archivedChatIds] and the supergroup member set.
    private val _mainChatIds = MutableStateFlow<Set<Long>>(emptySet())

    /**
     * Read-only [_mainChatIds] (every chat in `ChatListMain`, channels or not). With
     * [archivedChatIds] it is the "joined" signal the followed-channel join handoff watches:
     * a non-member chat sits in no chat list.
     */
    val mainChatIds: StateFlow<Set<Long>> = _mainChatIds.asStateFlow()

    /** Supergroups / channels the account is a member of — [ChatRegistry.memberChatIds]. */
    val memberChatIds: StateFlow<kotlinx.collections.immutable.PersistentSet<Long>>
        get() = registry.memberChatIds

    /**
     * The app-foreground flag this repository was built with. The followed-channel join
     * hand-off retries a failed push on its foreground edge, so it reads the same source.
     */
    internal val foregroundState: StateFlow<Boolean>
        get() = foreground

    /**
     * Every channel in the merged "All" feed: the joined ones ([subscribedChatIds]) plus the
     * ones read without joining. The scope of the Channels tab's bulk "Hide all / Show all /
     * Mark all read". Export and the recommendation scan stay on [subscribedChatIds] —
     * those are about the account's memberships.
     */
    fun feedChannelIds(): Set<Long> = subscribedChatIds() + followedChatIds.value

    /**
     * Every CHANNEL the account is subscribed to (Main + Archive membership, plus the
     * supergroup member set for a channel whose list entry hasn't landed), whether or
     * not it has a post in [posts] yet — the scope of the Channels tab's "Hide all / Show
     * all in feed" so a channel whose post hasn't landed is not left out. Private chats
     * and groups in the same lists are excluded: they used to land in the hidden-channels
     * list on "Hide all".
     */
    fun subscribedChatIds(): Set<Long> =
        (_mainChatIds.value + _archivedChatIds.value + registry.memberChatIds.value)
            .filterTo(HashSet()) { it in channelChatIds }

    /**
     * [subscribedChatIds] in chat-list order, most relevant first — the same live rank the
     * first-sign-in backfill picks its top-K by (main-list order, last-message date for
     * archived chats). Feeds the "Recommended by your channels" scan, which walks its
     * sources in this order so a partial scan covers the channels the user reads most.
     */
    fun subscribedChannelsByRank(): List<Long> =
        // Each rank is read ONCE before sorting: [backfillRank] reads maps TDLib updates
        // mutate concurrently, and a key whose rank changes mid-sort breaks the comparator's
        // consistency — TimSort may throw "Comparison method violates its general contract".
        subscribedChatIds().map { it to backfillRank(it) }
            .sortedWith(compareByDescending<Pair<Long, Long>> { it.second }.thenBy { it.first })
            .map { it.first }

    /**
     * Wipe every piece of per-account in-memory state held by this repo.
     * Called from [AppGraph]'s logout handler in response to
     * [TdClient.loggedOut] so account A's cached posts / chat metadata /
     * pagination cursors don't leak into account B if the user signs into a
     * different Telegram account in the same process.
     *
     * Cancels in-flight per-channel deep loads + album debounces so they
     * can't land after the wipe and re-pollute the cleaned state.
     * Also drops the snapshot the previous session persisted so a cold
     * restart between sign-out and sign-in doesn't paint stale content.
     */
    suspend fun clear() {
        // Abort a chat-list drain first: it holds [refreshMutex] across networked LoadChats
        // calls that can sit in the FLOOD_WAIT gate for minutes, and logout cleanup must not
        // queue behind them (it would then run against the next account). The drain's
        // owner sees the cancellation as "session ended" and stamps nothing.
        //
        // A sync caller already queued on [refreshMutex] (a pull-to-refresh behind a parked
        // foreground refresh) would take the lock before this clear and start a NEW drain
        // nobody cancels: [pendingClears] tells it to stand down instead. Only a sync issued
        // before this announcement stands down ([clearsAnnounced]).
        pendingClears.incrementAndGet()
        clearsAnnounced.incrementAndGet()
        try {
            activeChatListDrain?.cancel()
            clearLocked()
        } finally {
            pendingClears.decrementAndGet()
        }
        snapshotMutex.withLock {
            runCatching { snapshotStore.clear() }
                .warnUnlessCancelled(TAG, "snapshotStore.clear")
        }
    }

    /** [clear]'s wipe, under [refreshMutex]. */
    private suspend fun clearLocked() {
        refreshMutex.withLock {
            // Bump FIRST: a write that captured the old epoch and runs from here on sees the
            // change inside its CAS ([updatePostsInSession]); bumped after the wipe, an ingest
            // passing its check during the ~35 field wipes below re-added its post.
            val generation = sessionEpoch.incrementAndGet()
            _posts.value = persistentListOf()
            // The registry (chats, supergroups, users) is wiped by AppGraph right AFTER
            // this returns, so a history load racing the logout can't refill it.
            _chatReadCursors.value = persistentMapOf()
            _chatUnreadCounts.value = persistentMapOf()
            interactionInfo.clear()
            albumBuffers.clear()
            albumDebounce.values.forEach { it.cancel() }
            albumDebounce.clear()
            albumRepairQueued.clear()
            synchronized(albumVerdicts) { albumVerdicts.clear() }
            newestMessageIds.clear()
            // Drain any queued repair requests so a logout→login doesn't replay account A's.
            while (albumRepairRequests.tryReceive().isSuccess) { /* discard */ }
            // Same for queued UpdateNewChat lead ingests; the epoch stamp on each item
            // covers one the consumer already dequeued.
            while (newChatIngests.tryReceive().isSuccess) { /* discard */ }
            deepLoadJobs.values.forEach { it.cancel() }
            deepLoadJobs.clear()
            deepLoadCooldownUntilMs.clear()
            pageEndedAt.clear()
            ranges.clear()
            recentlyDeleted.clear()
            pageJobs.values.forEach { it.cancel() }
            pageJobs.clear()
            newerJobs.values.forEach { it.cancel() }
            newerJobs.clear()
            savedHydrationArmed.value = false
            _savedHydrated.value = persistentMapOf()
            _savedUnavailableCount.value = 0
            _storyHydrated.value = persistentMapOf()
            lastRefreshAtMs = null
            _archivedChatIds.value = emptySet()
            _mainChatIds.value = emptySet()
            channelChatIds.clear()
            pendingLastMessages.clear()
            mainListOrder.clear()
            lastMessageDateSec.clear()
            richFullFetchInFlight.clear()
            _richFullFetch.value = persistentMapOf()
            pendingArchiveEdits.clear()
            _initialSyncDone.value = false
            newsfeedSeeded.set(false)
            // The flow mirror is published last, so a consumer reacting to it
            // (TimelineViewModel's session reset) already sees the wiped state.
            _sessionGeneration.value = generation
        }
    }

    /**
     * Repeatedly call [TdApi.LoadChats] until TDLib runs out of pages for [list]. TDLib
     * signals "no more chats to load" with a `404 Not Found` error specifically. Outcomes:
     *   - **404** → the list is fully drained; return normally (success).
     *   - **success** → a page loaded, more may remain; clear the error latch and loop.
     *   - **[CancellationException]** → rethrow immediately. Swallowing it (the old
     *     shape did) detached a cancelled PTR from its parent and let the caller stamp
     *     `lastRefreshAtMs` / flip `_initialSyncDone` as if the drain had succeeded.
     *   - **send timeout** ([TdClient.SEND_TIMEOUT_CODE]) → rethrow at once: the 60 s
     *     ceiling already elapsed, and retrying it under `refreshMutex` held the lock
     *     (and logout cleanup) for up to ten minutes.
     *   - **other error** (network down, auth race) → latch it, pause
     *     [DRAIN_RETRY_DELAY_MS] so an unhealthy TDLib isn't hammered back-to-back, and
     *     retry on the next iteration.
     *
     * If the bounded loop exits WITHOUT ever seeing a 404 AND the last attempt errored,
     * the latched error is rethrown. This is the load-bearing fix for offline
     * pull-to-refresh: previously every iteration's failure was swallowed and the method
     * returned normally, so [runTriggerInitialSync] stamped success — the `.onFailure`
     * surface was dead code, and `refreshIfStale` then skipped retries for 60 s. Throwing
     * here surfaces the error to the user AND leaves `lastRefreshAtMs` / `_initialSyncDone`
     * unstamped (ingest stays on the offline `onlyLocal` album-coalesce path — the safe
     * default).
     *
     * Successful pages and failed attempts are budgeted SEPARATELY. A shared 10-iteration
     * budget stopped large accounts short: td_api.tl says the number of chats a LoadChats
     * call loads "can be smaller than the specified limit", so 10 successful pages could
     * end well before the list does and the tail channels never reached the feed. The
     * 404 is the only completion signal; [MAX_LOAD_CHATS_PAGES] successful pages is just
     * a safety bound against a TDLib bug returning success indefinitely (that case exits
     * normally: the latch is null after the trailing success). [MAX_LOAD_CHATS_FAILURES]
     * keeps the offline case as short as before. One LoadChats per page — never a
     * per-chat request.
     */
    private suspend fun drainChatList(list: TdApi.ChatList) {
        var lastError: Throwable? = null
        var pages = 0
        var failures = 0
        while (pages < MAX_LOAD_CHATS_PAGES && failures < MAX_LOAD_CHATS_FAILURES) {
            val err = runCatching { td.send(TdApi.LoadChats(list, CHAT_LIST_HINT)) }.exceptionOrNull()
            when {
                err == null -> { // a page loaded — progress; keep draining
                    lastError = null
                    pages++
                }
                err is TdClient.TdException && err.code == 404 -> return // fully drained
                // Cancellation always propagates. A send timeout does too: it already
                // burned TdClient's 60 s ceiling, and retrying it up to
                // MAX_LOAD_CHATS_FAILURES times while the caller holds refreshMutex spun
                // pull-to-refresh for ~10 minutes and queued logout's clear() behind it.
                // TDLib is unresponsive — surface it now.
                err is CancellationException ||
                    (err is TdClient.TdException && err.code == TdClient.SEND_TIMEOUT_CODE) -> throw err
                else -> {
                    lastError = err
                    failures++
                    if (failures < MAX_LOAD_CHATS_FAILURES) delay(DRAIN_RETRY_DELAY_MS)
                }
            }
        }
        // Never reached 404 and the tail errored: persistent failure — surface it so the
        // caller doesn't record a false success.
        lastError?.let { throw it }
    }

    private companion object {
        const val TAG = "PostsRepository"
        const val CHAT_LIST_HINT = 200
        // Safety bound on SUCCESSFUL pages per list in [drainChatList]; the 404 is the
        // real terminator. Generous because a page may load far fewer than the hint.
        const val MAX_LOAD_CHATS_PAGES = 100
        // Failed LoadChats attempts per list before [drainChatList] surfaces the error.
        const val MAX_LOAD_CHATS_FAILURES = 10
        // Pause between failed LoadChats retries in [drainChatList]. Short enough that
        // an online-blip recovers within the bounded loop, long enough that an offline
        // drain doesn't spin all 10 failures back-to-back before surfacing the error.
        const val DRAIN_RETRY_DELAY_MS = 300L
        // Mirrors the FeedSource.refreshIfStale window: skip the round-trip
        // when last successful refresh was within the last minute. 60s tracks
        // the WebFeedSource staleness gate so both modes feel equally responsive
        // to foreground re-entry.
        const val REFRESH_STALE_MS = 60_000L

        // TELEGRAM_MAX_ALBUM_SIZE promoted to top-level — see below the class closing brace.

        /**
         * How long [handleNewMessage] waits for the rest of an album's
         * UpdateNewMessage burst before flushing. Each new member resets the
         * timer (silence-based debounce) so a steady stream of sibling
         * messages keeps the album whole.
         *
         * Calibration. Telegram-Android uses ~600 ms — the canonical lower bound,
         * fine on stable Wi-Fi but regress-prone under cellular jitter (see
         * [openclaw#1811](https://github.com/openclaw/openclaw/issues/1811): a
         * 500 ms window dropped images on 4+ image groups; Telethon's Lonami
         * concedes in [#4075](https://github.com/LonamiWebs/Telethon/issues/4075)
         * that 1–2 s is closer to the practical floor). 1000 ms is the
         * industry sweet spot: it absorbs ~99% of mobile-network jitter while
         * keeping perceived album latency tolerable.
         *
         * Trade-off. +400 ms over the old 600 ms means an album posted to a
         * channel takes ~400 ms longer to surface in the feed than before. The
         * cost is invisible against the ALBUM-coalesce TDLib RPC tail anyway
         * (50–200 ms) and dwarfed by the user-facing benefit of never
         * downgrading a complete album to a partial card.
         *
         * Defence-in-depth. Even when this window is too short and a partial
         * flush happens, [AlbumCoalescer.coalesce]' size<MAX criterion still
         * triggers a surround fetch, and [foldRawIntoCurrent] still refuses to
         * replace a complete card with a partial one. So this constant is the
         * cheap first line; the next two layers are the safety net.
         */
        const val ALBUM_DEBOUNCE_MS = 1_000L
        // 60s is long enough that quick back-and-forth between channels reuses the cached
        // history, short enough that a deliberate "refresh by re-entering" still works
        // within a normal browsing session.
        const val DEEP_LOAD_COOLDOWN_MS = 60_000L
        // 200ms balances perceived latency (counters update fast enough to feel live)
        // against burst suppression. Telegram's official Android client coalesces in a
        // similar window.
        const val INTERACTION_INFO_COALESCE_MS = 200L

        /** Pinned messages fetched for the channel screen's pinned bar. */
        const val PINNED_FETCH_LIMIT = 20
        const val PINNED_MAX = 50
        // Snapshot persistence: top-N posts saved on background. 50 covers a typical
        // first-screen view with comfortable scroll headroom; bigger payloads make the
        // DataStore write feel measurable on the way out without UX benefit because
        // refresh fills the rest in parallel.
        const val SNAPSHOT_SIZE = 50
        // GetMessage is local but still costs a JNI round-trip; cap parallelism so the
        // snapshot restore doesn't spike TDLib's worker thread on cold start.
        const val SNAPSHOT_RESTORE_CONCURRENCY = 8

        // Min gap between Layer-2 networked album repairs: 1100 ms. Each repair may spend
        // up to ALBUM_REPAIR_FETCH_ATTEMPTS GetChatHistory calls, and the trigger is human
        // scroll/dwell over the rare degraded card, so the natural rate is already far
        // under the 30-per-30 s window — this gap is the fast-fling backstop.
        const val ALBUM_REPAIR_THROTTLE_MS = 1_100L

        // Surround-window attempts per repair (see performAlbumRepair). 3 × the
        // throttle-gated trigger keeps the worst case (3 GetChatHistory per
        // degraded album, ≥ 1.1 s apart per album) far inside the 30 req / 30 s
        // budget while covering TDLib's "local slice first, server on repeat"
        // under-return.
        const val ALBUM_REPAIR_FETCH_ATTEMPTS = 3

        /** Max GetChatHistory pages per [loadChannelHistory] walk (cold-cache under-return). */
        const val CHANNEL_HISTORY_FETCH_ATTEMPTS = 3

        /** TDLib's `getChatHistory` limit ceiling (td_api.tl: "must be positive and can't be greater than 100"). */
        const val MAX_HISTORY_PAGE = 100

        /** Max pages [loadOlder] walks past pages that produce no visible card. */
        const val OLDER_PAGE_SKIP_ATTEMPTS = 3

        /**
         * GetChatHistory calls [loadOlder] spends on an anchor-only page before declaring
         * end-of-history (cold-cache under-return vs. the channel's first post). Same
         * budget and spacing as the album repair's retry.
         */
        const val OLDER_ANCHOR_ONLY_FETCH_ATTEMPTS = 3
        const val OLDER_ANCHOR_ONLY_RETRY_DELAY_MS = 350L

        /** How long a permanent delete blocks a late ingest of the same message. */
        const val RECENTLY_DELETED_TTL_MS = 5 * 60_000L

        /** Ledger size past which expired entries are swept on the next insert. */
        const val RECENTLY_DELETED_MAX = 2_000
        const val ALBUM_REPAIR_RETRY_DELAY_MS = 350L

        /** Ceiling on [peekPost]'s one networked read: a tap answers fast or falls back. */
        const val PEEK_NETWORK_TIMEOUT_MS = 5_000L
    }
}

internal fun TdApi.Chat.isChannel(): Boolean {
    val type = this.type
    return type is TdApi.ChatTypeSupergroup && type.isChannel
}

/**
 * Synchronous, RPC-free "is [chatId] a channel?" for the update handlers that feed the post
 * archive. The cached chat answers first; otherwise the supergroup mirror, which TDLib fills
 * with `updateSupergroup` before any update names the supergroup's chat. A chat id outside the
 * supergroup range (private chat, basic group, secret chat) is never a channel. Unknown reads
 * as NOT a channel: the archive keeps channel posts only, so a doubt must not let a private
 * conversation in.
 */
internal fun ChatRegistry.isKnownChannel(chatId: Long): Boolean {
    cachedChat(chatId)?.let { return it.isChannel() }
    val supergroupId = supergroupIdOf(chatId) ?: return false
    return cachedSupergroup(supergroupId)?.isChannel == true
}

/**
 * True when [chatId] is a supergroup the mirror knows — a channel or a group, discussion
 * groups included. Used where comment rows may be affected: only an already-held row can
 * change there, never a new one appear.
 */
internal fun ChatRegistry.isKnownSupergroup(chatId: Long): Boolean {
    cachedChat(chatId)?.let { return it.type is TdApi.ChatTypeSupergroup }
    val supergroupId = supergroupIdOf(chatId) ?: return false
    return cachedSupergroup(supergroupId) != null
}

/**
 * TDLib's supergroup chat ids are `-1_000_000_000_000 - supergroupId`, with the supergroup id
 * at most `1_000_000_000_000 - 2^31` (TDLib `ChannelId::MAX_CHANNEL_ID`); secret chats sit
 * around `-2_000_000_000_000 ± 2^31`, below that range. Null outside it.
 */
private fun supergroupIdOf(chatId: Long): Long? {
    if (chatId >= ChatRegistry.SUPERGROUP_CHAT_ID_BASE) return null
    val supergroupId = ChatRegistry.SUPERGROUP_CHAT_ID_BASE - chatId
    return supergroupId.takeIf { it <= MAX_SUPERGROUP_ID }
}

/** "Головне" side-list reads published together ([PostsRepository.hydrateStoryPosts]). */
internal const val STORY_HYDRATE_BATCH = 64

/** Offline reads of one [PostsRepository.hydrateStoryPosts] in flight at once. */
internal const val STORY_HYDRATE_PARALLELISM = 4

private const val MAX_SUPERGROUP_ID = 1_000_000_000_000L - (1L shl 31)

/**
 * Inputs of [PostsRepository.subscribedPosts]' subscription gate. [bypass] — see the comment
 * above that property — admits everything only before the initial sync with both chat lists
 * still empty.
 */
private class FeedMembership(
    val main: Set<Long>,
    val archived: Set<Long>,
    val members: Set<Long>,
    val followed: Set<Long>,
    val syncDone: Boolean,
) {
    val bypass: Boolean get() = !syncDone && main.isEmpty() && archived.isEmpty()

    /**
     * Chat lists, the supergroup member set ([ChatRegistry.memberChatIds], the authoritative
     * "joined" signal — a member channel's list entry can land late) and followed channels.
     */
    fun admits(chatId: Long): Boolean =
        chatId in main || chatId in archived || chatId in members || chatId in followed
}

/**
 * The rows [PostsRepository.subscribedPosts] carries only for the Saved tab, beyond the
 * muted-word ones: saved posts of the pool that the membership / hidden-channel gates took
 * out of [shown], plus [hydrated] saved posts the pool does not hold (by anchor id or any
 * album member — the pool copy is the live one and wins). Only keys in [saved] count, so an
 * unbookmarked hydrated row disappears at once. Pure; cheap when nothing is saved or every
 * pool post is shown and nothing was hydrated.
 */
internal fun savedOnlyExtras(
    all: List<TimelinePost>,
    shown: List<TimelinePost>,
    saved: Set<String>,
    hydrated: Map<String, TimelinePost>,
): List<TimelinePost> {
    if (saved.isEmpty()) return emptyList()
    val gatedOut = shown.size < all.size
    if (!gatedOut && hydrated.isEmpty()) return emptyList()
    val out = ArrayList<TimelinePost>()
    if (gatedOut) {
        val shownIds = HashSet<Pair<Long, Long>>(shown.size)
        shown.forEach { shownIds += it.chatId to it.id }
        for (p in all) {
            if ((p.chatId to p.id) in shownIds || p.isDeleted) continue
            if (p.bookmarkKey() in saved) out += p
        }
    }
    if (hydrated.isNotEmpty()) {
        val poolIds = HashSet<Pair<Long, Long>>(all.size * 2)
        for (p in all) {
            poolIds += p.chatId to p.id
            p.albumMessageIds.forEach { poolIds += p.chatId to it }
        }
        for ((key, p) in hydrated) {
            val pooled = (p.chatId to p.id) in poolIds ||
                p.albumMessageIds.any { (p.chatId to it) in poolIds }
            if (key in saved && !pooled) out += p
        }
    }
    return out
}

/** `"$chatId/$messageId"` ([bookmarkKey]) back to its ids; null for a malformed key. */
internal fun parseBookmarkKey(key: String): Pair<Long, Long>? {
    val slash = key.lastIndexOf('/')
    if (slash <= 0 || slash == key.length - 1) return null
    val chatId = key.substring(0, slash).toLongOrNull() ?: return null
    val messageId = key.substring(slash + 1).toLongOrNull() ?: return null
    return chatId to messageId
}

/** Layer-2 album repair queue item: the focused degraded album to network-rebuild. */
private data class AlbumRepairRequest(val chatId: Long, val anchorId: Long, val mediaAlbumId: Long)

/** One album's entry in `PostsRepository.albumVerdicts`. */
private sealed interface AlbumVerdict {
    /** Settled for the session: provably complete, or confirmed by a networked surround window. */
    data object Verified : AlbumVerdict

    /**
     * Fewer than 10 members and not proven complete. [bounds] (null when unknown) lets
     * `albumMayBeIncomplete` settle it without the server once its newest member turns out
     * to be the chat's newest message.
     */
    class PossiblyPartial(val bounds: AlbumBounds?) : AlbumVerdict
}

/**
 * First-sign-in backfill calibration. See [PostsRepository.runFirstSignInBackfill]
 * for the full rationale; these are at top-level (not in the class's
 * private companion) so unit tests in the same module can reference them
 * without reflection.
 *
 *   - [BACKFILL_TOP_K] = 20. With [BACKFILL_THROTTLE_MS] = 300 ms → ~6 s
 *     background runtime plus the calls themselves. Enough to land a few
 *     historical posts per "favourite" channel a typical user reads. The call
 *     COUNT is what keeps the backfill inside the server's per-window budget
 *     (see [BACKFILL_THROTTLE_MS]): 20 is under both 30 (Levin) and 60
 *     (measured). Don't lift it past ~25 — that brings one burst back to the
 *     edge of Levin's 30-per-window figure, and accounts with a lower budget
 *     than the measured one would hit account-global FLOOD_WAIT.
 *   - [BACKFILL_POSTS_PER_CHAT] = 10. RPC cost is per-call, not per-message
 *     (TDLib caps `GetChatHistory.limit` at 100 — anything ≤ that is free
 *     vs N=1). At TOP_K × POSTS_PER_CHAT = 200 unique posts, the merged
 *     feed has ~25-30 screens of scroll headroom before paginating. Higher N
 *     risks pushing live arrivals out of the [PostsRepository] snapshot
 *     top-N persistent window.
 *   - [BACKFILL_THROTTLE_MS] = 300. Previously 1100: Aliaksei Levin's
 *     "30 requests / 30 seconds" (tdlib/td#743) was read as a sustained
 *     1 RPC/sec, plus 100 ms margin. A 2026-11-21 measurement against the
 *     production server (raw `messages.getHistory`, one non-Premium account)
 *     showed the limit is a count per window, not a rate: two unpaced bursts
 *     each got exactly 60 calls through (in 8.6 s and 8.8 s), the 61st
 *     returned FLOOD_WAIT, and time-to-limit plus the wait summed to ~30 s
 *     both times (second run: hit at 8.8 s, wait 22 s); 45 calls at 1100 ms
 *     spacing and then 90 calls at 500 ms spacing all passed. Observed
 *     budget: 60 requests per 30 s window. The backfill's 20 calls fit in one
 *     window at any spacing under either figure, so spacing no longer keeps
 *     it safe — [BACKFILL_TOP_K] does. The 300 ms that remains keeps the
 *     burst from monopolising the bucket user-driven history loads share
 *     (open channel, load older, album repair) and leaves room in case TDLib
 *     issues more than one server request per `GetChatHistory`.
 *     Caveats: one account, one day, raw MTProto rather than through TDLib;
 *     other accounts may have a lower budget — hence [BACKFILL_TOP_K] stays
 *     at 20.
 */
const val BACKFILL_TOP_K = 20

/**
 * Messages asked for by [PostsRepository.seedNewsfeedChannels]'s single `GetNewsfeed` — the
 * method's own maximum (td_api.tl: "can't be greater than 100"). One page is the whole
 * budget: it covers the recent posts of channels hidden from chat lists among everything
 * else the account follows; there is no second page.
 */
const val NEWSFEED_SEED_LIMIT = 100
const val BACKFILL_POSTS_PER_CHAT = 10
const val BACKFILL_THROTTLE_MS = 300L

/**
 * Most networked `GetChatHistory` calls (all callers, [HistoryRequestWindow]) the account
 * may have in the current window before [PostsRepository.runFirstSignInBackfill] sends its
 * next one. The backfill alone ([BACKFILL_TOP_K] = 20 calls in ≈ 6 s) never reaches it, so
 * it never waits on its own; it waits only when user-driven history calls (opening
 * channels — up to [PostsRepository.CHANNEL_HISTORY_FETCH_ATTEMPTS] pages each — scrolling
 * back, album repair) already fill the window, so the two together stay under Levin's 30.
 * The 5 slots above it are headroom for user-driven calls that land between the check and
 * the send, which never wait.
 */
const val BACKFILL_WINDOW_CEILING = 25

/**
 * Most networked `GetChatHistory` calls (all callers, [HistoryRequestWindow]) the account may
 * have in the current 30 s window for album completion — the budgeted in-channel search
 * completion ([PostsRepository.searchInChannel]) and the Layer-2 focus repair
 * ([PostsRepository.requestAlbumRepair]) — to send one more. At or above it the call is
 * skipped, never queued: the album stays possibly partial and a later focus / query retries.
 *
 * Arithmetic against the server's ~30 per 30 s (Levin, tdlib/td#743; 60 measured once): a
 * completion call goes out only while ≤ 11 calls are in the window; with [AlbumCoalescer]'s
 * 2 in-flight permits passing the check together the worst case is 13, leaving ≥ 17 for
 * user-driven channel opens and paging, which never wait. Well below the first-sign-in
 * backfill's [BACKFILL_WINDOW_CEILING] (25), and just above the followed-channels
 * refresher's `FOLLOWED_WINDOW_CEILING` (10): completion of an album the reader is looking
 * at may still run when the background refresher already waits, but it never pushes the
 * window toward the backfill's level.
 */
const val ALBUM_COMPLETION_WINDOW_CEILING = 12

/** In-channel search hits ([PostsRepository.searchInChannel]) whose albums may be completed over the network. */
const val SEARCH_ALBUM_NETWORK_BUDGET = 6

/**
 * Networked reply-target reads (`GetMessage` for a parent missing from TDLib's local store)
 * one on-demand history page may spend while it is mapped — channel open, paging, a jump,
 * an album repair. The reads are sequential and hold the page's fold; past the budget a
 * missing parent's preview shows without its text, as on every offline path, and the
 * reply peek sheet still reads it on tap.
 */
const val PAGE_REPLY_NETWORK_BUDGET = 4

/** Album completeness verdicts [PostsRepository] keeps per session (LRU beyond this). */
const val ALBUM_VERDICTS_MAX = 512

/**
 * Messages one [PostsRepository.refreshFollowedChannel] page asks for. The call costs the
 * same at 1 or 100 (the budget is per call); 10 covers a busy channel's posts between two
 * checks at the shortest backoff step without pulling deep history into the feed.
 */
const val FOLLOWED_REFRESH_LIMIT = 10

/**
 * Longest a followed channel is held open by [PostsRepository.refreshFollowedChannel]'s
 * catch-up while TDLib asks the server for its difference. One `channels.getDifference`
 * round trip, proxies included, fits well inside it; a channel with news ends the hold at
 * its first update, a quiet one costs all of it. Sequential checks of quiet channels thus
 * run at most ~12 per 30 s, close to what [dev.lyo.hortay.data.subscriptions.FOLLOWED_WINDOW_CEILING]
 * already allowed.
 */
const val FOLLOWED_CATCH_UP_HOLD_MS = 2_500L

/** Outcome of [PostsRepository.refreshFollowedChannel]. */
sealed interface FollowedRefresh {
    /** The page carried posts newer than anything known; [newestId] is the newest of them. */
    data class NewPosts(val newestId: Long) : FollowedRefresh

    /** Fetched fine, nothing newer than what the caller and the feed already had. */
    data object NoChange : FollowedRefresh

    /**
     * Private now, deleted, banned, not a channel, or its chat object is gone from TDLib's
     * store. The refresher first tries [PostsRepository.rehydrateFollowedChannel]; only
     * if that fails is the channel marked unavailable (and then re-checked rarely).
     */
    data object Unavailable : FollowedRefresh

    /** Telegram rate-limited the account (420 / 429): stop the sweep. */
    data object FloodWait : FollowedRefresh

    /** Anything else (timeout, transient error, a logout mid-fetch): retry on schedule. */
    data object Failed : FollowedRefresh
}

/** Gap between the per-channel acks of [PostsRepository.markChannelsRead]. */
private const val MARK_READ_SPACING_MS = 120L

/**
 * Status of an on-demand full-rich-message fetch ([PostsRepository.ensureFullRichMessage]),
 * observed via [PostsRepository.richFullFetch]. Absence of an entry means idle / done.
 */
enum class RichFullFetchStatus { Fetching, Failed }
