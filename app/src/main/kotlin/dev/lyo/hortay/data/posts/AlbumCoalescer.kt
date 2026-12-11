package dev.lyo.hortay.data.posts

import dev.lyo.hortay.data.HistoryRequestWindow
import dev.lyo.hortay.data.TdSender
import dev.lyo.hortay.data.warnUnlessCancelled
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.drinkless.tdlib.TdApi

/**
 * Recovers the missing members of partially-received albums. Stateless apart from [td]
 * and the shared [historyWindow]: the feed-side album state (debounce buffers, the
 * Layer-2 repair queue, the possibly-partial verdicts) stays in [PostsRepository], which
 * writes the result into the feed. See ARCHITECTURE.md → "Cold-start album rehydration"
 * for the two layers this serves.
 *
 * [historyWindow] is the account-wide count of networked `GetChatHistory` calls
 * ([dev.lyo.hortay.data.TdClient.historyWindow] in production). Only the budgeted
 * completion ([coalesceWithProof] with `maxNetworked > 0`) reads it; null (tests that
 * build a bare coalescer) means "never full".
 */
internal class AlbumCoalescer(
    private val td: TdSender,
    private val historyWindow: HistoryRequestWindow? = null,
) {

    /**
     * Instance-wide cap on networked surround fetches in flight, across every caller.
     * Each fragment of a batch is one `GetChatHistory`; without a shared cap a single
     * search page or history page with dozens of album fragments fanned them all out at
     * once — the server allows ~30 per 30 s per account (tdlib/td#743), and going over
     * earns an account-global FLOOD_WAIT. The cap bounds the burst; the callers that may
     * network at all (on-demand opens, paging, the budgeted search completion, the
     * throttled Layer-2 repair) bound the count.
     */
    private val networkPermits = Semaphore(NETWORK_FETCH_CONCURRENCY)

    /**
     * Telegram albums (2–10 messages sharing one `mediaAlbumId`) have no completion
     * signal on the wire — TDLib maintainer levlam confirms in
     * [tdlib/td#1482](https://github.com/tdlib/td/issues/1482): *"There is no way
     * to know this. You need to use some timeout."* Any batch we receive may
     * therefore carry 1..N members of an album whose remaining siblings are
     * still pending. Three paths drop us into the partial case:
     *  - **Window edge.** `GetChatHistory(N)` returns the latest N messages; an
     *    album straddling positions N..N+k is split between this response and
     *    the next page.
     *  - **Debounce flush race.** `PostsRepository.handleNewMessage` buffers album members for
     *    `ALBUM_DEBOUNCE_MS`; on slow mobile networks (3G/Roaming) per-member
     *    arrival can exceed the silence window, flushing 2..9 members while
     *    siblings are still in flight. Same failure mode as openclaw#1811 (their
     *    500 ms wasn't enough; their fix bumped to 1000–1500 ms — we use 1000).
     *  - **UpdateNewChat lead-message ingest.** `PostsRepository.handleNewChat` routes the
     *    chat's `lastMessage` (or a buffered `UpdateChatLastMessage` payload)
     *    through this method on every chat appearing in the session; if
     *    `lastMessage` is an album member, the batch is trivially `size=1`.
     *
     * **Coalesce trigger.** Surround-fetch fires for any album group whose
     * member count is `<` [TELEGRAM_MAX_ALBUM_SIZE]. The previous `size == 1`
     * filter only rescued single fragments — a 2..9 partial fell through and
     * the merged card landed with the partial item count. Triggering up to
     * size-1 is correct because Telegram's protocol caps an album at 10 members
     * (see TDLib `sendMessageAlbum`), so a batch of exactly 10 is provably
     * complete and skips the fetch.
     *
     * **Window sizing.** `offset = -(MAX_ALBUM - 1)`, `limit = 2 * MAX_ALBUM - 1`
     * (i.e. -9, 19). TDLib semantics: returns up to 9 newer than the anchor,
     * the anchor itself, and up to 9 older — covering every possible anchor
     * position inside a 10-member album. The previous `-5, 10` reached only
     * 5 newer + 4 older around the anchor, so a 10-member album whose
     * `lastMessage` is the highest-id member (the canonical cold-start case)
     * returned only 5 of 10.
     *
     * Concurrency: each fragment fires parallel requests — [TdApi.GetMessageLocally]
     * on the offline (onlyLocal) path, [TdApi.GetChatHistory] on the networked path,
     * the latter at most [NETWORK_FETCH_CONCURRENCY] at a time across all callers
     * ([networkPermits]) — merged synchronously after [awaitAll] so the seen-set has no
     * race.
     *
     * The networked branch here is for the user-driven paths that load one chat's page at
     * a time (channel open, paging, deep load), and [messages] must then be one contiguous
     * `GetChatHistory` page: an album with a non-member on both sides inside the page holds
     * every message between them, so it is complete and fetches nothing
     * ([albumsBoundedInPage]). Only an album cut by the page's own edges gets a surround
     * fetch — at most two per page, where one per under-sized album turned an 80-message
     * page of two-photo albums into 40 extra `GetChatHistory` calls, past the server's
     * 30-per-30 s window. Every other caller uses [coalesceWithProof], which is offline by
     * default and spends network only within an explicit budget and the shared window
     * ceiling.
     */
    suspend fun coalesce(
        chatId: Long,
        messages: List<TdApi.Message>,
        // `false` allows a server round-trip (on-demand opens / paging: one chat at a
        // time, within the 30 req / 30 s budget). `true` is every path that must stay
        // strictly offline — feed ingest (the cold-start storm, live catch-up bursts),
        // restores, the followed refresh. Rather than
        // GetChatHistory(onlyLocal=true) — which reads the chat's in-memory history
        // list, unbuilt before OpenChat, and so
        // returns just the lastMessage even when siblings are cached — derive the
        // sibling ids from the channel id-stride invariant and pull them through the
        // per-message local index ([GetMessageLocally]). That index works on a cold
        // history cache (same reason snapshot restore uses GetMessage). Members not in
        // the local DB stay degraded until the Layer-2 visibility repair fetches them.
        onlyLocal: Boolean,
    ): List<TdApi.Message> {
        val boundedInPage = if (onlyLocal) emptySet() else albumsBoundedInPage(messages)
        val fragments = messages
            .filter { it.mediaAlbumId != 0L && it.mediaAlbumId !in boundedInPage }
            .groupBy { it.mediaAlbumId }
            .values
            .filter { it.size < TELEGRAM_MAX_ALBUM_SIZE }
            .map { it.first() }
        if (fragments.isEmpty()) return messages

        val seen = messages.mapTo(hashSetOf()) { it.id }
        val extras = coroutineScope {
            fragments.map { fragment ->
                async {
                    if (onlyLocal) fetchAlbumSiblingsLocally(chatId, fragment)
                    else fetchAlbumSiblingsNetworked(chatId, fragment)
                }
            }.awaitAll()
        }

        if (extras.all { it.isEmpty() }) return messages
        val merged = messages.toMutableList()
        for (group in extras) {
            for (m in group) if (seen.add(m.id)) merged += m
        }
        return merged
    }

    /**
     * Offline completion of every album in [messages] plus a verdict per album, then an
     * optional BUDGETED networked completion.
     *
     *  1. **Local pass, every album.** Same id-stride `GetMessageLocally` probe as the
     *     offline [coalesce], plus the two stride neighbours just outside the group
     *     (usually already inside the probed window, so no extra read). The album is
     *     *provably complete* per [albumProvablyComplete]; the upper neighbour also counts
     *     as bounded when the group's newest member is [newestKnownId] (the chat's newest
     *     known message: nothing newer exists yet, so a channel's newest album can be
     *     proven too).
     *  2. **Network, at most [maxNetworked] albums.** The first [maxNetworked] albums that
     *     are still unproven, in the order they first appear in [messages] (callers put
     *     the on-screen ones first), get the surround `GetChatHistory`. Each call first
     *     checks the shared [historyWindow]: at or above [ALBUM_COMPLETION_WINDOW_CEILING]
     *     it is skipped, not delayed ([AlbumCoalesceResult.networkDeferred]) — the caller
     *     keeps the offline result and a later focus / query retries. Calls run under
     *     [networkPermits], so a cancelled caller (a superseded search) cancels the waiting
     *     ones before they send.
     *
     * A networked window settles its album per [surroundSettlesAlbum]. With
     * `maxNetworked = 0` this is a strictly offline call.
     */
    suspend fun coalesceWithProof(
        chatId: Long,
        messages: List<TdApi.Message>,
        maxNetworked: Int = 0,
        newestKnownId: Long = 0L,
    ): AlbumCoalesceResult {
        val groups = messages.filter { it.mediaAlbumId != 0L }.groupBy { it.mediaAlbumId }
        if (groups.isEmpty()) return AlbumCoalesceResult(messages, emptySet(), emptyMap(), emptySet(), networkDeferred = false)

        val local = coroutineScope {
            groups.map { (albumId, members) -> async { proveLocally(chatId, albumId, members, newestKnownId) } }
                .awaitAll()
        }
        val pending = local.filter { !it.complete }.take(maxNetworked.coerceAtLeast(0))
        val surrounds: List<Pair<LocalAlbum, Surround>> = if (pending.isEmpty()) {
            emptyList()
        } else {
            coroutineScope {
                pending.map { album -> async { album to fetchSurround(chatId, album.anchorId, gated = true) } }
                    .awaitAll()
            }
        }

        val seen = messages.mapTo(hashSetOf()) { it.id }
        val merged = messages.toMutableList()
        val settled = HashSet<Long>()
        val fetched = HashSet<Long>()
        val bounds = HashMap<Long, AlbumBounds>()
        for (album in local) {
            for (m in album.members) if (seen.add(m.id)) merged += m
            if (album.complete) settled += album.albumId
            bounds[album.albumId] = album.bounds
        }
        var deferred = false
        for ((album, surround) in surrounds) {
            when (surround) {
                Surround.Deferred -> deferred = true
                Surround.Failed -> Unit
                is Surround.Fetched -> {
                    val window = surround.messages
                    for (m in window) if (m.mediaAlbumId == album.albumId && seen.add(m.id)) merged += m
                    val memberIds = merged.filter { it.mediaAlbumId == album.albumId }.map { it.id }
                    val nonMemberIds = window.filter { it.mediaAlbumId != album.albumId }.map { it.id }
                    if (nonMemberIds.isNotEmpty()) fetched += album.albumId
                    if (surroundSettlesAlbum(memberIds, nonMemberIds, newestKnownId)) settled += album.albumId
                }
            }
        }
        return AlbumCoalesceResult(merged, settled, bounds, fetched, deferred)
    }

    /** Local probe + completeness verdict for one album group (step 1 of [coalesceWithProof]). */
    private suspend fun proveLocally(
        chatId: Long,
        albumId: Long,
        members: List<TdApi.Message>,
        newestKnownId: Long,
    ): LocalAlbum {
        val anchorId = members.first().id
        if (members.size >= TELEGRAM_MAX_ALBUM_SIZE) {
            return LocalAlbum(
                albumId = albumId,
                anchorId = anchorId,
                members = emptyList(),
                complete = true,
                bounds = AlbumBounds(boundedBelow = true, maxMemberId = members.maxOf { it.id }),
            )
        }
        val candidates = albumCandidateIds(anchorId)
        val probed = probeLocally(chatId, candidates)
        val memberIds = members.mapTo(HashSet()) { it.id }
        val found = probed.values.filter { it.mediaAlbumId == albumId && it.id !in memberIds }
        found.forEach { memberIds += it.id }
        val lower = memberIds.min() - ALBUM_ID_STRIDE
        val upper = memberIds.max() + ALBUM_ID_STRIDE
        val candidateSet = candidates.toHashSet()
        val extraProbes = listOf(lower, upper).filter { it > 0L && it !in candidateSet }
        val neighbours = if (extraProbes.isEmpty()) probed else probed + probeLocally(chatId, extraProbes)
        // A non-positive id can't exist: nothing sits below an album that starts at the id floor.
        val lowerIsNonMember = lower <= 0L || neighbours[lower]?.let { it.mediaAlbumId != albumId } == true
        val upperIsNonMember = neighbours[upper]?.let { it.mediaAlbumId != albumId } == true ||
            (newestKnownId > 0L && memberIds.max() == newestKnownId)
        val complete = albumProvablyComplete(memberIds, lowerIsNonMember, upperIsNonMember)
        val bounds = AlbumBounds(
            boundedBelow = lowerIsNonMember && albumIdsContiguous(memberIds),
            maxMemberId = memberIds.max(),
        )
        return LocalAlbum(albumId = albumId, anchorId = anchorId, members = found, complete = complete, bounds = bounds)
    }

    /**
     * Offline sibling recovery for the cold-start path: address each computed
     * candidate id via [TdApi.GetMessageLocally] (404 → not in the local DB). Capped
     * concurrency so a batch of albums doesn't spike TDLib's worker thread during the
     * drain. Keeps only resolved messages that share the fragment's mediaAlbumId,
     * so deletions/gaps and a back-to-back neighbouring album filter out naturally.
     */
    private suspend fun fetchAlbumSiblingsLocally(
        chatId: Long,
        fragment: TdApi.Message,
    ): List<TdApi.Message> =
        probeLocally(chatId, albumCandidateIds(fragment.id)).values
            .filter { it.mediaAlbumId == fragment.mediaAlbumId }

    /** [ids] read through the per-message local index; only the ones TDLib holds, by id. */
    private suspend fun probeLocally(chatId: Long, ids: List<Long>): Map<Long, TdApi.Message> = coroutineScope {
        val semaphore = Semaphore(LOCAL_FETCH_CONCURRENCY)
        ids.map { candidateId ->
            async {
                semaphore.withPermit {
                    runCatching { td.send(TdApi.GetMessageLocally(chatId, candidateId)) }
                        .getOrElse { e -> if (e is kotlin.coroutines.cancellation.CancellationException) throw e else null }
                }
            }
        }.awaitAll().filterNotNull().associateBy { it.id }
    }

    /**
     * Networked sibling recovery (on-demand opens + paging): the surround
     * GetChatHistory window. offset=-(MAX-1), limit=2*MAX-1 spans a full 10-member
     * album from any anchor position. Unbudgeted — see [coalesce].
     */
    private suspend fun fetchAlbumSiblingsNetworked(
        chatId: Long,
        fragment: TdApi.Message,
    ): List<TdApi.Message> {
        val surround = fetchSurround(chatId, fragment.id, gated = false)
        val window = (surround as? Surround.Fetched)?.messages.orEmpty()
        return window.filter { it.mediaAlbumId == fragment.mediaAlbumId }
    }

    /**
     * One surround `GetChatHistory` around [anchorId], under [networkPermits]. With [gated]
     * a slot in the shared [historyWindow] is reserved INSIDE the permit, right before the
     * send, so gated calls never pass the ceiling together.
     */
    private suspend fun fetchSurround(chatId: Long, anchorId: Long, gated: Boolean): Surround =
        networkPermits.withPermit {
            if (gated && historyWindow?.tryReserve(ALBUM_COMPLETION_WINDOW_CEILING) == false) {
                Surround.Deferred
            } else {
                runCatching {
                    td.send(
                        TdApi.GetChatHistory(
                            chatId,
                            /* fromMessageId */ anchorId,
                            /* offset */ -(TELEGRAM_MAX_ALBUM_SIZE - 1),
                            /* limit */ 2 * TELEGRAM_MAX_ALBUM_SIZE - 1,
                            /* onlyLocal */ false,
                        ),
                    )
                }.warnUnlessCancelled(TAG, "coalesceAlbum($chatId,$anchorId)")
                    .fold(
                        onSuccess = { Surround.Fetched(it.messages.orEmpty().toList()) },
                        onFailure = { Surround.Failed },
                    )
            }
        }

    /** True when the shared window holds [ALBUM_COMPLETION_WINDOW_CEILING] calls or more. */
    fun historyWindowFull(): Boolean =
        (historyWindow?.countInWindow() ?: 0) >= ALBUM_COMPLETION_WINDOW_CEILING

    /** Local-pass outcome for one album group. [members] are the recovered siblings only. */
    private class LocalAlbum(
        val albumId: Long,
        val anchorId: Long,
        val members: List<TdApi.Message>,
        val complete: Boolean,
        val bounds: AlbumBounds,
    )

    private sealed interface Surround {
        /** Not sent: the shared history window was at its ceiling. */
        data object Deferred : Surround

        /** Sent and failed (FLOOD_WAIT, offline, timeout). */
        data object Failed : Surround

        class Fetched(val messages: List<TdApi.Message>) : Surround
    }

    private companion object {
        const val TAG = "AlbumCoalescer"

        /** Parallel `GetMessageLocally` cap per fragment during the cold-start drain. */
        const val LOCAL_FETCH_CONCURRENCY = 8

        /** Networked surround fetches in flight at once, shared by every caller. */
        const val NETWORK_FETCH_CONCURRENCY = 2
    }
}

/**
 * Result of [AlbumCoalescer.coalesceWithProof].
 *
 * @property messages the input plus every recovered sibling (input first, as [AlbumCoalescer.coalesce]).
 * @property settledAlbumIds albums whose member set is final: provably complete from the local
 *   store, or confirmed by a networked surround window.
 * @property bounds per album, what the local pass knew about its edges — lets a later check
 *   settle an album once its newest member turns out to be the chat's newest message.
 * @property windowAlbumIds albums whose networked surround window came back with history beyond
 *   the album's own members — a real server slice, not TDLib's under-returned cached anchor.
 * @property networkDeferred a budgeted fetch was skipped because the shared history window
 *   was at [ALBUM_COMPLETION_WINDOW_CEILING].
 */
internal class AlbumCoalesceResult(
    val messages: List<TdApi.Message>,
    val settledAlbumIds: Set<Long>,
    val bounds: Map<Long, AlbumBounds>,
    val windowAlbumIds: Set<Long>,
    val networkDeferred: Boolean,
) {
    /** Every album id present in [messages]. */
    val albumIds: Set<Long> get() = messages.mapNotNullTo(HashSet()) { m -> m.mediaAlbumId.takeIf { it != 0L } }
}

/**
 * What the local pass learnt about an unsettled album's edges.
 *
 * @property boundedBelow the stride neighbour below the oldest member is known locally to be a
 *   non-member and the members are contiguous — only the upper edge is open.
 * @property maxMemberId the newest member id known at that time.
 */
internal class AlbumBounds(val boundedBelow: Boolean, val maxMemberId: Long)

/**
 * Hard cap on members per Telegram album, per the protocol. Drives
 * [AlbumCoalescer.coalesce]: a batch with exactly this many members of one
 * `mediaAlbumId` is provably complete and skips the surround fetch;
 * anything smaller is potentially partial and triggers a rescue query.
 * Source: TDLib `sendMessageAlbum` spec.
 *
 * Declared at top level (not inside [PostsRepository]'s `private companion object`) so
 * unit tests in the same module can reference it without reflection.
 */
internal const val TELEGRAM_MAX_ALBUM_SIZE = 10

/**
 * TDLib client-side message id for a channel/supergroup message is the server
 * message id shifted left 20 bits (`serverId shl 20`). Album members are posted
 * atomically and carry consecutive server ids, so siblings of an album member
 * sit at exactly `anchor.id ± k * ALBUM_ID_STRIDE`. Load-bearing for the
 * cold-start local rehydration in [AlbumCoalescer.coalesce]: it
 * lets us address siblings by computed id through the per-message local index
 * ([TdApi.GetMessageLocally]) instead of [TdApi.GetChatHistory], which needs the
 * chat's in-memory history list — unbuilt before OpenChat on cold start. Every caller
 * maps channel posts only (`isChannel()` is checked upstream), where the invariant holds.
 */
internal const val ALBUM_ID_STRIDE: Long = 1L shl 20

/**
 * Candidate sibling ids for an album member at [anchorId]: up to
 * `2 * (TELEGRAM_MAX_ALBUM_SIZE - 1)` ids straddling the anchor in both
 * directions (the anchor is not guaranteed to be the first or last member),
 * excluding the anchor itself and any non-positive id. Over-generated on
 * purpose — callers fetch each via [TdApi.GetMessageLocally] and keep only the
 * ones that resolve AND share the anchor's `mediaAlbumId`, so deletions, gaps,
 * and a neighbouring album posted back-to-back all filter out naturally.
 */
internal fun albumCandidateIds(anchorId: Long): List<Long> {
    val span = TELEGRAM_MAX_ALBUM_SIZE - 1
    return ((-span)..span)
        .asSequence()
        .filter { it != 0 }
        .map { anchorId + it * ALBUM_ID_STRIDE }
        .filter { it > 0L }
        .toList()
}

/**
 * Whether an album's member set is provably final without a server round-trip.
 *
 * True when it has [TELEGRAM_MAX_ALBUM_SIZE] members (the protocol cap), or when both
 * stride neighbours just outside it are known locally to be non-members (a different
 * `mediaAlbumId`, or 0) AND the members are contiguous on the id stride. Members of one
 * album carry consecutive server ids, so a hole inside the span may be a missing member —
 * or a deleted one; either way not a proof. A neighbour that is merely missing from the
 * local store proves nothing (it may be a missing sibling, a deleted message, or not exist
 * yet), so the callers pass `false` for it. Channel / supergroup ids only (see
 * [ALBUM_ID_STRIDE]).
 */
internal fun albumProvablyComplete(
    memberIds: Collection<Long>,
    lowerNeighbourIsNonMember: Boolean,
    upperNeighbourIsNonMember: Boolean,
): Boolean {
    if (memberIds.size >= TELEGRAM_MAX_ALBUM_SIZE) return true
    if (memberIds.isEmpty() || !lowerNeighbourIsNonMember || !upperNeighbourIsNonMember) return false
    return albumIdsContiguous(memberIds)
}

/** Members sit on consecutive stride ids, with no hole between the oldest and the newest. */
internal fun albumIdsContiguous(memberIds: Collection<Long>): Boolean =
    memberIds.sorted().zipWithNext().all { (a, b) -> b - a == ALBUM_ID_STRIDE }

/**
 * Whether one networked surround window ([AlbumCoalescer]'s `GetChatHistory`, a contiguous
 * slice of the chat's history) settles an album: the window holds a non-member older than
 * the oldest member — so the slice reaches below the album — and either a non-member newer
 * than the newest member or that newest member is the chat's newest known message
 * ([newestKnownId], 0 = unknown). A window of album members only is TDLib's under-return
 * (it served the locally cached slice, often just the anchor) and settles nothing.
 */
internal fun surroundSettlesAlbum(
    memberIds: Collection<Long>,
    windowNonMemberIds: Collection<Long>,
    newestKnownId: Long,
): Boolean {
    if (memberIds.isEmpty()) return false
    if (memberIds.size >= TELEGRAM_MAX_ALBUM_SIZE) return true
    val min = memberIds.min()
    val max = memberIds.max()
    val lowerSeen = windowNonMemberIds.any { it < min }
    val upperSeen = windowNonMemberIds.any { it > max } || (newestKnownId > 0L && max == newestKnownId)
    return lowerSeen && upperSeen
}

/**
 * Albums of one contiguous history [page] that the page itself proves complete: the message
 * just below and the one just above the album's run are in the page and belong to no other
 * part of it, and no non-member sits between its members. A history page holds every message
 * of its id range, so nothing of such an album can be missing. Albums touching either end of
 * the page prove nothing.
 */
internal fun albumsBoundedInPage(page: List<TdApi.Message>): Set<Long> {
    val sorted = page.distinctBy { it.id }.sortedBy { it.id }
    val first = HashMap<Long, Int>()
    val last = HashMap<Long, Int>()
    val count = HashMap<Long, Int>()
    sorted.forEachIndexed { i, m ->
        val album = m.mediaAlbumId
        if (album == 0L) return@forEachIndexed
        first.putIfAbsent(album, i)
        last[album] = i
        count.merge(album, 1, Int::plus)
    }
    return first.keys.filterTo(HashSet()) { album ->
        val lo = first.getValue(album)
        val hi = last.getValue(album)
        lo > 0 && hi < sorted.lastIndex &&
            count.getValue(album) == hi - lo + 1 &&
            sorted[lo - 1].mediaAlbumId != album && sorted[hi + 1].mediaAlbumId != album
    }
}
