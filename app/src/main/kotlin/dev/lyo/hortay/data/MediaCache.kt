package dev.lyo.hortay.data

import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi
import java.util.concurrent.ConcurrentHashMap

/**
 * Semantic priority class for [MediaCache.ensure]. Maps to TDLib's 1..32 download priority.
 * TDLib runs ~4 simultaneous downloads at once and serves higher priority first; reissuing
 * the same fileId with a higher priority promotes the in-flight job, so callers can safely
 * "upgrade" a queued avatar to foreground when the user taps into a fullscreen viewer.
 *
 * The numbers are deliberately spaced so even a burst of one priority can't fully starve the
 * one above: photo thumbs (16) never block the foreground viewer (32); avatar pyramids (2)
 * never block visible photo thumbs.
 */
enum class DownloadPriority(val tdValue: Int) {
    /** Active full-screen viewer / playing video. */
    Foreground(32),
    /**
     * Card whose centre is closest to the viewport centre — i.e. what the user is
     * most likely staring at right now. Sits one tier above plain [VisibleMedia]
     * so on a tight TDLib download pool (mobile/roaming, where fewer files download
     * concurrently) the dominant card always grabs a slot first regardless of the
     * LIFO order TDLib applies to same-priority requests inside lane 16
     * ([tdlib/td#786](https://github.com/tdlib/td/issues/786)). On
     * Wi-Fi the pool is wide enough that the priority gap is invisible — same
     * file lands on both, the gap is just defence in depth.
     */
    VisibleCenter(24),
    /** Photo / video thumb currently visible in the timeline (off-centre). */
    VisibleMedia(16),
    /** Off-screen but next-up — speculative prefetch. */
    Prefetch(8),
    /** Avatar small (160×160). Always loses to media. */
    Avatar(2),
}

/**
 * App-scoped cache for TDLib file downloads.
 *
 * TDLib emits [TdApi.UpdateFile] whenever a file's local state changes (progress, completion,
 * deletion). We mirror those into [StateFlow]s keyed by `fileId` so that arbitrarily many UI
 * nodes can [observe] the same file without each owning its own download lifecycle. Cards
 * that recycle during scroll do not lose progress, and a download triggered from one screen
 * is reused by every other consumer.
 *
 * Robustness over the bare TDLib contract:
 *
 *   • **Stall watchdog.** TDLib's docs say the only signal of completion is a stream of
 *     [TdApi.UpdateFile]. In practice, a network glitch mid-chunk leaves the file with
 *     `is_downloading_active=true` indefinitely — Levin's stance in tdlib/td#2585 (still
 *     open as of TDLib 1.8.63): *"There are no 'stalled' downloads. The download is in
 *     progress and it should eventually succeed"*. From the app's POV the naive
 *     "subscribe and wait" loop hangs forever on poor networks. We periodically check
 *     active downloads and reissue [TdApi.DownloadFile] when no progress has been
 *     observed for [STALL_THRESHOLD_FIRST_BYTE_MS] / [STALL_THRESHOLD_FOREGROUND_MS]
 *     (graduated by visibility and bytes-seen — see [checkStalled]).
 *
 *   • **Debounced cancel.** A LazyColumn item disposed-and-remounted in the same frame races
 *     [cancelDeferred] against the next [ensure]. Both run on the IO dispatcher in
 *     undefined order, so a cancel can land *after* the new DownloadFile and leave the slot
 *     stuck in Downloading(0). Cancels are deferred ([CANCEL_DEBOUNCE_WIFI_MS] /
 *     [CANCEL_DEBOUNCE_METERED_MS]); a re-mount inside
 *     the window aborts the cancel.
 *
 * Thread-safe by design: state is held in [ConcurrentHashMap]s; mutations are confined to a
 * single update collector running on [ioDispatcher].
 */
class MediaCache(
    private val td: TdSender,
    private val scope: CoroutineScope,
    private val connection: StateFlow<ConnectionStatus>,
    private val foreground: StateFlow<Boolean>,
    private val networkType: StateFlow<HortayNetworkType>,
    private val res: StringResolver,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /**
     * Monotonic clock for the watchdog's `changedAt` and the progress throttle — in-memory
     * intervals only, so [SystemClock.elapsedRealtime] (immune to wall-clock jumps from NTP
     * sync or a manual time change, which could otherwise fire or suppress the stall
     * watchdog). Injectable because `android.os.SystemClock` returns 0 under JVM unit tests.
     */
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {

    private val states = ConcurrentHashMap<Int, MutableStateFlow<MediaState>>()
    private val activePriority = ConcurrentHashMap<Int, Int>()

    // Per-file bookkeeping for the watchdog AND the StateFlow throttle. Merged into one
    // record so we don't keep two ConcurrentHashMaps in lockstep:
    //   • `bytes`/`changedAt`/`retries` drive the stall watchdog. `bytes` is the last
    //     observed `local.downloadedSize`; `changedAt` flips whenever it actually moves;
    //     `retries` counts how many DownloadFile reissues we've done since the last move.
    //   • `isActive` mirrors TDLib's `local.isDownloadingActive`. Critical for the
    //     watchdog: a file that's queued in TDLib's per-DC slot pool reads the same
    //     `(bytes=0, changedAt=ensure-time)` as a file actively trying to download but
    //     stalled at zero progress. Without this flag, the watchdog burst-reissues every
    //     queued file the moment it crosses the threshold — see logcat sample with 22
    //     reissues in 5ms during heavy scroll. Reissuing a queued file is a no-op for
    //     TDLib (it's already in the queue) and only churns LIFO order pointlessly.
    //   • `lastEmitMs` throttles Downloading→Downloading recomposition. TDLib reports
    //     progress at 30+ Hz per active file; the UI doesn't need that granularity, and
    //     unconditional emits cause real CPU + GC tax in album fullscreen. Throttle is
    //     bypassed for the 100% emit so the bar doesn't look frozen at 99%.
    private data class Track(
        val bytes: Long,
        val changedAt: Long,
        val retries: Int,
        val lastEmitMs: Long,
        val isActive: Boolean,
    )
    private val tracks = ConcurrentHashMap<Int, Track>()

    // In-flight cancel jobs awaiting their debounce window. ensure() pulls and cancels
    // these so a re-mounted item is not torn down by an earlier dispose.
    private val pendingCancels = ConcurrentHashMap<Int, Job>()

    // Per-fileId post-completion resync jobs. TDLib *sometimes* emits two UpdateFile
    // bursts at the tail of a download — first `isDownloadingCompleted=true, path=""`
    // (just-finished, before its internal rename to `photos/...jpg`), then the same
    // with the path filled in. The first event maps to Downloading(progress=1.0)
    // because [toMediaState] gates Ready on a non-empty path. If the second event is
    // dropped or never sent (rarer, but happens when the file was already in TDLib's
    // local store and the rename was a no-op), the slot would sit at "100% spinner"
    // until the user scrolled away and back — exactly the symptom we kept seeing.
    // We schedule a one-shot GetFile through this map: after a short delay, if the
    // slot is still Downloading at 1.0, we ask TDLib for the authoritative File and
    // route it through the reducer.
    private val postCompletionResync = ConcurrentHashMap<Int, Job>()

    // In-flight GetFile lookups shared between [resync] and the mount-driven [ensure].
    // [dev.lyo.hortay.ui.media.rememberMediaBinding] fires both in the same frame when
    // the scroll gate opens, and on a cold (Idle) slot each issued its own GetFile for the
    // same file — two identical local-DB round trips queued ahead of the DownloadFile that
    // actually fetches the photo, multiplied by every card in the first viewport. A second
    // caller arriving while a lookup is still in flight now awaits that one instead.
    //
    // The lookup runs on [scope], not on the caller's coroutine: a card disposed mid-
    // lookup must not cancel the GetFile another caller is waiting on. Its result still
    // reaches the reducer through [fileEvents] exactly once (dispatched before the
    // deferred completes, so a joiner resumes with the event already queued — same
    // ordering ensureSlow had with its own GetFile). Explicit retry / invalidate never
    // join: their lookup must start after their Reset event, not before it.
    private val inflightLookups = ConcurrentHashMap<Int, CompletableDeferred<TdApi.File>>()

    // Single-coroutine reducer for all File-state mutations. Every producer feeds it
    // through this channel, in strict single-writer discipline — any other write to
    // `states[id].value` is a documented bug and races the reducer's own writes on
    // Dispatchers.IO's worker pool:
    //   1. Inbound TDLib UpdateFile events (the live stream).
    //   2. ensureSlow's GetFile response when seeding a fresh slot.
    //   3. User-initiated [cancelExplicit] / [retry] / [invalidate] resets, modelled as
    //      a synthetic [FileEvent.Reset] — these used to write `states[id].value =
    //      MediaState.Idle` directly, which raced with concurrent UpdateFile drains
    //      (reducer flips slot back to Downloading mid-cancel → user sees a flicker).
    //   4. The stall watchdog's give-up transition ([FileEvent.ResetIfDownloading]) and
    //      ensureSlow's download-failure catch ([FileEvent.ResetUnlessReady]) — both used
    //      to write `slot.value` directly from their own coroutines. Between the read that
    //      justified the write and the write itself, the reducer could have landed the
    //      slot on Ready (the file finished, or eviction-then-redownload completed), and
    //      the direct write would clobber that ready file with Failed. Routing them as
    //      conditional events makes the guard-check + flip one atomic step in the reducer.
    // Capacity is unlimited — we'd rather pay a bit of memory than risk dropping a
    // terminal event under burst pressure.
    private sealed interface FileEvent {
        /**
         * Inbound TdApi.File payload (UpdateFile or GetFile response). [generation] is the
         * [sessionGeneration] when the update arrived or the GetFile was issued: TDLib file
         * ids are reused by the next account's database, so a reply that outlived [clear]
         * must not land in a slot the next account opened for the same id.
         */
        data class FromTdLib(val file: TdApi.File, val generation: Int) : FileEvent
        /**
         * User-initiated reset of a slot to a target state — bypasses [reduce]'s
         * "don't slide back from Ready" guard because the cancel/retry/invalidate
         * intent is explicit and authoritative.
         *
         * [applied] is completed once the reducer has handled the event — same
         * completion-only contract as [ResetIfReady.applied]. [retry] awaits it: its
         * follow-up ensure must read the reset slot, not the pre-reset [MediaState.Paused]
         * that ensure deliberately refuses to leave.
         */
        data class Reset(
            val fileId: Int,
            val to: MediaState,
            val applied: CompletableDeferred<Unit>? = null,
        ) : FileEvent
        /**
         * Conditional Reset: only flip the slot to [to] if it is currently in
         * [MediaState.Ready] (Coil's onError callback semantics — "the file I
         * just tried to render is gone"). Routed through the reducer so the
         * is-Ready check + the state flip happen as one atomic step against
         * the inbound UpdateFile stream; otherwise a concurrent UpdateFile
         * landing between the IO-thread `is Ready` peek and the write would
         * be silently clobbered.
         *
         * [applied] is completed by the reducer once the event has been handled (flipped
         * or not). [invalidate] awaits it before re-running ensure: the channel is
         * UNLIMITED, so `send` never suspends, and an ensure issued right after it would
         * still read the pre-reset Ready and return — leaving the slot on Idle with
         * nobody requesting the file. The ack is a completion signal only; the reducer
         * stays the sole writer of the slot.
         */
        data class ResetIfReady(
            val fileId: Int,
            val to: MediaState,
            val applied: CompletableDeferred<Unit>? = null,
        ) : FileEvent
        /**
         * Conditional Reset: only flip the slot to [to] if it is currently in
         * [MediaState.Downloading]. The stall watchdog's give-up transition uses
         * this — between [checkStalled] deciding a download is dead and the flip to
         * Failed, the reducer may have landed the slot on Ready (the transfer actually
         * finished). Guarding on Downloading inside the reducer keeps the check and the
         * flip atomic against the inbound UpdateFile stream, so a just-completed file is
         * never clobbered with Failed.
         */
        data class ResetIfDownloading(val fileId: Int, val to: MediaState) : FileEvent
        /**
         * Conditional Reset: flip the slot to [to] UNLESS it is currently in
         * [MediaState.Ready]. ensureSlow's download-failure catch uses this — the
         * download RPC threw, so we want Failed, but a concurrent UpdateFile may have
         * finalised the slot to Ready in the meantime (TDLib already had the file), and
         * that ready file must win. Mirrors the old `update { if Ready keep else Failed }`
         * CAS, but serialised through the reducer instead of a direct slot write.
         */
        data class ResetUnlessReady(val fileId: Int, val to: MediaState) : FileEvent
        /**
         * ensureSlow's DownloadFile went out at [priority]: record it in `activePriority`
         * and seed the watchdog tracker — only while the slot is still Idle or
         * Downloading. The bookkeeping used to be written from ensureSlow's own coroutine
         * after the RPC returned; when the UpdateFile that finished the download was
         * reduced first (a priority upgrade of a nearly complete file), the writes landed
         * on a Ready slot and nothing ever removed them — the watchdog stayed on its 2 s
         * cadence for the session, the slot was pinned against eviction, and a later
         * storage-optimiser deletion left a 0 % spinner because [ensure] early-returned
         * on the stale priority. Inside the reducer the state check and the writes are
         * one step against the UpdateFile stream.
         */
        data class DownloadIssued(val fileId: Int, val priority: Int) : FileEvent
        /**
         * [cancelDeferred] is about to stop the download, or has stopped it: drop its
         * `activePriority` and watchdog tracker. Sent on both sides of the cancel RPCs.
         * Before — so an [ensure] landing while they are in flight doesn't early-return on
         * the priority of the download being killed; [applied] lets the job wait for that,
         * and [owner] is that job: once an [ensure] has aborted it, the download goes on and
         * keeps both.
         * After — because the closing GetFile reply re-creates the tracker, and an [ensure]
         * that slipped in ahead of the cancel left its priority on a download that is now
         * dead. [restartAt] is set on the second one: a slot that gained an observer
         * meanwhile gets its download back, at that priority or the newer one if higher.
         */
        data class DownloadCancelled(
            val fileId: Int,
            val generation: Int,
            val owner: Job,
            val restartAt: DownloadPriority? = null,
            val applied: CompletableDeferred<Unit>? = null,
        ) : FileEvent
    }
    private val fileEvents = Channel<FileEvent>(capacity = Channel.UNLIMITED)

    /** Bumped by [clear]; see [FileEvent.FromTdLib]. */
    private val sessionGeneration = java.util.concurrent.atomic.AtomicInteger()

    init {
        // Reducer. Single writer = no data race over `states[id].value`, `tracks[id]`,
        // or `activePriority`'s read-write pairs.
        scope.launch(ioDispatcher) {
            for (event in fileEvents) when (event) {
                is FileEvent.FromTdLib -> if (event.generation == sessionGeneration.get()) reduce(event.file)
                is FileEvent.Reset -> try {
                    reduceReset(event.fileId, event.to)
                } finally {
                    event.applied?.complete(Unit)
                }
                is FileEvent.ResetIfReady -> try {
                    val slot = states[event.fileId]
                    if (slot != null && slot.value is MediaState.Ready) {
                        reduceReset(event.fileId, event.to)
                    }
                } finally {
                    event.applied?.complete(Unit)
                }
                is FileEvent.ResetIfDownloading -> {
                    val slot = states[event.fileId]
                    if (slot != null && slot.value is MediaState.Downloading) {
                        reduceReset(event.fileId, event.to)
                    }
                }
                is FileEvent.ResetUnlessReady -> {
                    val slot = states[event.fileId]
                    if (slot != null && slot.value !is MediaState.Ready) {
                        reduceReset(event.fileId, event.to)
                    }
                }
                is FileEvent.DownloadIssued -> reduceDownloadIssued(event.fileId, event.priority)
                is FileEvent.DownloadCancelled -> try {
                    val aborted = event.restartAt == null && pendingCancels[event.fileId] !== event.owner
                    if (event.generation == sessionGeneration.get() && !aborted) {
                        reduceDownloadCancelled(event.fileId, event.restartAt)
                    }
                } finally {
                    event.applied?.complete(Unit)
                }
            }
        }

        td.updates
            .filterIsInstance<TdApi.UpdateFile>()
            // Updates for files we never observed are dropped at the reducer (see
            // [reduce]) — TDLib emits UpdateFile for everything in its database, not
            // just things this app rendered. Slots are created lazily by [observe]
            // / [ensure].
            .onEach { update -> fileEvents.send(FileEvent.FromTdLib(update.file, sessionGeneration.get())) }
            .launchIn(scope)

        // Connection came back: retry the failed files someone is still looking at. The
        // watchdog gives up after a few stalls (often because the network dropped), and
        // without this those tiles kept their retry button after the link returned.
        connection
            .map { it == ConnectionStatus.Ready }
            .distinctUntilChanged()
            // Skip the current value: only a transition INTO Ready means "came back".
            .drop(1)
            .filter { it }
            .onEach {
                for ((id, flow) in states) {
                    if (flow.value is MediaState.Failed && flow.subscriptionCount.value > 0) {
                        retry(id, DownloadPriority.VisibleMedia)
                    }
                }
            }
            .launchIn(scope)

        // Battery-aware stall watchdog. Three regimes:
        //   • App backgrounded → suspend on `foreground.first { it }` (zero CPU; resumes
        //     when ProcessLifecycleOwner reports ON_START again). We don't need recovery
        //     while no one is looking at the screen, and TDLib resumes downloads itself
        //     when the app foregrounds.
        //   • Foreground but no active downloads → tick every IDLE_TICK_MS (5 s). The
        //     loop still wakes occasionally so a fresh ensure() that started just after
        //     the last empty-check is picked up promptly — at this cadence the wake-up
        //     cost is negligible while still feeling responsive on the very first stall.
        //   • Foreground + active downloads → tick every WATCHDOG_TICK_MS (2 s). At
        //     STALL_THRESHOLD_FIRST_BYTE_MS (4 s) / STALL_THRESHOLD_FOREGROUND_MS (6 s)
        //     of silence the next tick reissues; worst-case recovery is ~8 s on the
        //     first-byte path. Reissue is free for TDLib (treated as "kick the queue",
        //     not "restart"), and real progress resets the timer — so a slow-but-moving
        //     transfer never trips the watchdog.
        scope.launch(ioDispatcher) {
            while (isActive) {
                if (!foreground.value) {
                    foreground.filter { it }.first()
                }
                val cadence = if (tracks.isEmpty()) IDLE_TICK_MS else WATCHDOG_TICK_MS
                delay(cadence)
                evictTerminalSlots()
                if (tracks.isEmpty()) continue
                // Updating means "TDLib is catching up on missed updates" — downloads
                // still progress, so we keep watching. Only WaitingForNetwork is a hard
                // stop: reissuing during it just queues a request that goes nowhere.
                if (connection.value == ConnectionStatus.WaitingForNetwork) continue
                checkStalled()
            }
        }
    }

    /**
     * Drop state slots that are no longer useful: terminal state ([MediaState.Ready],
     * [MediaState.Failed], [MediaState.Idle]) AND zero observers AND no in-flight
     * download/cancel/resync bookkeeping. Each [MutableStateFlow] is small (≈100 bytes)
     * but a long browsing session walks past tens of thousands of unique fileIds, and
     * unevicted slots accumulate to multi-MB heap residency that never shrinks.
     *
     * This is gated on [SLOT_EVICTION_THRESHOLD] so the common case (a few hundred
     * resident slots while the user is in a chat) pays nothing. A re-mount of an evicted
     * slot is cheap: [ensure] re-creates the StateFlow and a single [TdApi.GetFile] re-
     * seeds it from TDLib's local cache, which is sub-millisecond on a hot file.
     */
    private fun evictTerminalSlots() {
        if (states.size <= SLOT_EVICTION_THRESHOLD) return
        // Use [ConcurrentHashMap.compute] (not iterator+remove) so the
        // subscriptionCount check + the entry removal happen under the same
        // bin lock as any concurrent [slot] / [observe]'s [computeIfAbsent].
        // Without that synchronisation, the iterator approach could read
        // subscriptionCount==0, then between the read and `iter.remove()` a
        // brand-new observer could call slot(id) → computeIfAbsent returns
        // the old MutableStateFlow (still in the map) → starts collect().
        // The watchdog then removes that flow, leaving an orphan subscriber
        // whose flow is no longer in `states`: a future UpdateFile for this
        // fileId hits `states[file.id] ?: return` in [reduce] and the
        // observer is silently starved of state.
        //
        // With compute, the entry is locked while we evaluate. A concurrent
        // computeIfAbsent for the same key blocks until our compute returns;
        // if we returned null (evicted), it creates a fresh flow, and the
        // observer collects from the new (in-map) one.
        val keys = states.keys.toList()
        for (id in keys) {
            states.compute(id) { _, flow ->
                if (flow == null) return@compute null
                if (flow.subscriptionCount.value > 0) return@compute flow
                if (tracks.containsKey(id) || pendingCancels.containsKey(id) || postCompletionResync.containsKey(id)) {
                    return@compute flow
                }
                val s = flow.value
                val terminal = s is MediaState.Ready || s is MediaState.Failed || s is MediaState.Idle ||
                    s is MediaState.Paused
                if (!terminal) return@compute flow
                activePriority.remove(id)
                null
            }
        }
    }

    /**
     * Reducer for an existing slot's TDLib [TdApi.File] event. Always invoked from the
     * single [fileEvents] consumer coroutine, so writes to `states[].value`, [tracks],
     * and [activePriority] don't race with each other.
     *
     * Slots are created only by [observe] / [ensure] when a Composable actually mounts
     * — TDLib emits [TdApi.UpdateFile] for every file in its database, including ones
     * the UI never rendered, and creating a [MutableStateFlow] per such id leaks in
     * proportion to TDLib's file table over a long session. The race where an inbound
     * [TdApi.UpdateFile] arrives before the first observe is closed by [ensureSlow]:
     * after creating the slot it dispatches the [TdApi.GetFile] result through the same
     * channel, so the reducer sees the up-to-date file and seeds the slot.
     *
     * Three real-world quirks force the extra logic over a naive `slot.value = next`:
     *
     *   1. **Rename race.** When a download finishes, TDLib briefly emits a stale
     *      `state=Downloading, path='temp/<id>'` event right after the completion event,
     *      during the internal rename to `photos/...jpg`. A naive reducer would flash
     *      the photo and yank it back to a spinner. Once we see Ready, we refuse to
     *      slide back as long as TDLib still reports *some* on-disk presence (path or
     *      bytes).
     *
     *   2. **Cache eviction.** TDLib's storage optimiser deletes previously-completed
     *      files; the maintainer's official guidance (#3178) is that "the local file
     *      path can become invalid in many ways. The app is supposed to call DownloadFile
     *      before using the file." When eviction wipes both `path` and `downloadedSize`,
     *      we accept the demotion so the watchdog (and any re-mount) can reissue
     *      DownloadFile and the UI ends up on a real on-disk file.
     *
     *   3. **Permanent failures with no Failed event.** If `canBeDownloaded=false` and
     *      the file isn't downloading or completed, TDLib won't fire any further
     *      update — it just stops. Without surfacing Failed here the UI sat on a 0%
     *      spinner forever for expired stickers / restricted media. Handled in
     *      [toMediaState].
     */
    private fun reduce(file: TdApi.File) {
        val s = states[file.id] ?: return
        val incoming = file.toMediaState()
        val previous = s.value
        val merged = when {
            // New Ready always wins — TDLib may have rotated the file's on-disk path
            // (cache layout) and we must surface the new one.
            incoming is MediaState.Ready -> incoming
            // Don't slide back from Ready while TDLib still reports the file on disk:
            // the rename-race event still has `path='temp/<id>'` and non-zero bytes.
            // A genuine eviction wipes both — and only then do we let the demotion
            // through so the watchdog can recover the slot.
            previous is MediaState.Ready
                && (file.local.path.orEmpty().isNotEmpty() || file.local.downloadedSize > 0L) -> previous
            // A cancelled file stays Paused until a download is really running again —
            // the UpdateFile TDLib sends for the cancel itself (inactive, incomplete)
            // can land after the reset and would otherwise read as a frozen 0 % spinner.
            previous is MediaState.Paused && incoming is MediaState.Downloading &&
                !file.local.isDownloadingActive -> previous
            else -> incoming
        }

        val now = clock()
        if (merged is MediaState.Downloading) {
            val bytes = file.local.downloadedSize
            val isActive = file.local.isDownloadingActive
            val prev = tracks[file.id]
            // Real progress resets the retry counter — a download that survives one
            // watchdog reissue and then stalls again later still gets the full budget.
            val movedBytes = prev == null || prev.bytes != bytes
            val base = when {
                prev == null -> Track(bytes, now, retries = 0, lastEmitMs = 0L, isActive = isActive)
                movedBytes -> prev.copy(bytes = bytes, changedAt = now, retries = 0, isActive = isActive)
                prev.isActive != isActive -> prev.copy(isActive = isActive)
                else -> prev
            }
            // Throttle Downloading→Downloading recomposition to PROGRESS_MIN_INTERVAL_MS.
            // The 100% emit and any non-Downloading transition are exempt — they're
            // either terminal or the last chance to show "complete, awaiting rename"
            // before Ready arrives.
            // An `active` flip (queued → transferring, or TDLib stopping on its own) is
            // a state change for renderers that key on it, never a progress tick to drop.
            val emitting = previous !is MediaState.Downloading
                || previous.active != merged.active
                || merged.progress >= 1f
                || now - base.lastEmitMs >= PROGRESS_MIN_INTERVAL_MS
            tracks[file.id] = if (emitting) base.copy(lastEmitMs = now) else base
            if (!emitting) return
        } else {
            tracks.remove(file.id)
        }

        s.value = merged

        // Schedule a post-completion resync any time TDLib reports the download as
        // finished but we still don't have a usable path. Two signals fold into this:
        //
        //   (a) `isDownloadingCompleted=true` with `path=""` — TDLib's authoritative
        //       "done, awaiting rename" snapshot. We can't trust progress for this:
        //       `expectedSize` is a heuristic that's often *larger* than the real
        //       final byte count, so `downloadedSize/expectedSize` lands at e.g. 0.94
        //       and we'd otherwise miss this branch entirely.
        //   (b) `progress >= 1f` — the legacy gate, still useful for the symmetric
        //       case where `expectedSize == size` and TDLib announces completion via
        //       progress hitting 1.0 first (rather than the explicit flag).
        //
        // Both routes converge on the same single-shot resync. Without (a), the
        // "100% spinner sticks until I scroll away" symptom that Codex traced was
        // unreachable from the resync path — the user only recovered via the
        // unmount/cancel cycle's GetFile.
        val tdlibCompleted = file.local.isDownloadingCompleted && file.local.path.orEmpty().isEmpty()
        if (merged is MediaState.Downloading && (merged.progress >= 1f || tdlibCompleted)) {
            schedulePostCompletionResync(file.id)
        } else if (merged is MediaState.Ready || merged is MediaState.Failed) {
            postCompletionResync.remove(file.id)?.cancel()
        }

        if (merged is MediaState.Ready || merged is MediaState.Failed) {
            activePriority.remove(file.id)
            tracks.remove(file.id)
        }
    }

    /**
     * Apply a user-initiated slot reset inside the reducer loop. Bypasses the
     * "don't slide back from Ready" guard in [reduce] because the reset intent
     * (cancel / retry / invalidate) is explicit and authoritative — the user
     * either tapped the cancel control, requested a retry, or the renderer
     * detected an evicted on-disk file. Bookkeeping (priority, tracks) follows
     * the same shape as the terminal-transition cleanup in [reduce] so callers
     * that immediately follow with [ensure] start from a clean slate.
     */
    private fun reduceReset(fileId: Int, to: MediaState) {
        val slot = states[fileId] ?: return
        slot.value = to
        // Mirror [reduce]'s terminal cleanup: any non-Downloading target means
        // we no longer hold an in-flight download, so the watchdog tracker and
        // active-priority record become stale and must be cleared in lockstep
        // with the state transition (otherwise the watchdog would think a
        // freshly-Idle slot is mid-stall and reissue DownloadFile).
        if (to !is MediaState.Downloading) {
            activePriority.remove(fileId)
            tracks.remove(fileId)
        }
    }

    /**
     * Reducer side of [FileEvent.DownloadIssued]. A slot that already reached Ready,
     * Failed or Paused (the user cancelled while the RPC was in flight) keeps no
     * download record. The tracker seed gives the watchdog something to compare against
     * even if the very first UpdateFile is dropped (SharedFlow boundary, hot restart, or
     * TDLib silence under bad network — see #2585). isActive=false initially because we
     * have no proof TDLib has started actually transferring yet — the next reducer event
     * flips it from `file.local.isDownloadingActive`.
     */
    private fun reduceDownloadIssued(fileId: Int, priority: Int) {
        val current = states[fileId]?.value ?: return
        if (current !is MediaState.Idle && current !is MediaState.Downloading) return
        activePriority[fileId] = priority
        tracks.putIfAbsent(
            fileId,
            Track(0L, clock(), retries = 0, lastEmitMs = 0L, isActive = false),
        )
    }

    /** Reducer side of [FileEvent.DownloadCancelled]. The slot itself is left to [reduce]. */
    private fun reduceDownloadCancelled(fileId: Int, restartAt: DownloadPriority?) {
        val issued = activePriority.remove(fileId)
        tracks.remove(fileId)
        if (restartAt == null || (states[fileId]?.subscriptionCount?.value ?: 0) == 0) return
        // Its own coroutine: ensure waits on RPCs, and the reducer must not.
        val newer = DownloadPriority.entries.firstOrNull { it.tdValue == issued }
        val priority = if (newer != null && newer.tdValue > restartAt.tdValue) newer else restartAt
        scope.launch(ioDispatcher) { ensure(fileId, priority) }
    }

    /**
     * Per-tick walk of active downloads. TDLib's documented behaviour (#2585) is that
     * a flaky network can leave `is_downloading_active=true` indefinitely — the daemon
     * itself never gives up, so a download stuck without progress past the priority's
     * threshold gets a [TdApi.DownloadFile] reissue at the priority it was running at.
     * TDLib treats reissue as "kick the queue", not "start a new download", which matches
     * what the official Telegram clients do.
     *
     * Threshold is graduated by **how visible the stall is to the user** plus **how
     * confident we are it's a real stall**:
     *
     *   • [STALL_THRESHOLD_FIRST_BYTE_MS] — for visible files where TDLib reports
     *     `is_downloading_active=true` but no byte has landed yet. Almost always a
     *     stuck MTProto request: the bytes-on-the-wire phase normally takes 200-2000 ms
     *     end-to-end on a healthy network, so a 4 s gap is genuinely abnormal. Catches
     *     the "довго грузилось" case the user reports for top-of-feed media.
     *   • [STALL_THRESHOLD_FOREGROUND_MS] — for visible files mid-stream. We can't be
     *     as aggressive here (a chunk-to-chunk gap on a slow-but-progressing connection
     *     is 1-5 s legitimately), so 6 s is the line where it reads as "stuck" rather
     *     than "slow". Once the file gets going, this is the relevant threshold.
     *   • Non-user-facing files (`Prefetch`/`Avatar`) — **no reissue**. Reissue at the
     *     same priority on an already-active job is a TDLib no-op (per Levin's #786
     *     + ResourceManager.cpp), so the previous Prefetch/Avatar reissue path was
     *     pure RPC pollution: 200 channel avatars × 15-s cadence × 3 retries = 600
     *     wasted RPCs/h. The skip is safe because the user can't perceive the stall
     *     (avatar pyramid falls back to letter+minithumb; prefetch is off-screen
     *     by definition), and a viewport-driven priority bump from
     *     [rememberMediaBinding] later is a *real* promotion (different priority
     *     lane → genuine queue jump in TDLib) rather than the same-priority no-op.
     *
     * Skip non-active entries entirely: a file queued in TDLib's per-DC slot pool reads
     * as `is_downloading_active=false` even though it has [MediaState.Downloading] in
     * the slot. Reissuing it is a no-op for TDLib (already in queue) and only churns
     * same-priority LIFO order — see logcat sample with 22 reissues in 5 ms during
     * heavy scroll before this filter was added.
     *
     * After [MAX_STALL_RETRIES] failed reissues we surface Failed so the UI can render
     * a tap-to-retry affordance instead of a perpetual spinner. That give-up transition
     * is dispatched as a [FileEvent.ResetIfDownloading] rather than written to `slot.value`
     * here: this coroutine's Downloading check and the Failed flip must be atomic against
     * the reducer's inbound UpdateFile stream, or a transfer that completes in the gap
     * gets its Ready state clobbered with Failed.
     */
    private suspend fun checkStalled() {
        val now = clock()
        // Snapshot — we mutate the map inside the loop.
        val snapshot = tracks.entries.toList()
        for ((fileId, track) in snapshot) {
            if (!track.isActive) continue
            val priority = activePriority[fileId] ?: DownloadPriority.VisibleMedia.tdValue
            val isUserFacing = priority >= DownloadPriority.VisibleMedia.tdValue
            // Skip the watchdog entirely for non-user-facing files (Prefetch=8,
            // Avatar=2). Three reasons converge here:
            //   1. The user can't perceive the stall — avatars fall back to
            //      letter+minithumb, prefetch is off-screen by definition.
            //   2. Reissuing [TdApi.DownloadFile] at the same priority on an
            //      already-active job is a no-op for TDLib (per Levin's
            //      #786 + ResourceManager.cpp): the file stays in the same slot
            //      with the same priority. We were just polluting the RPC pipe
            //      with same-shaped requests, contributing to the very pool
            //      saturation we're trying to alleviate. A 200-channel feed
            //      walks past 200 avatars; each one ticking the watchdog at
            //      15-s cadence × 3 retries = 600 wasted RPCs/h.
            //   3. The Failed-after-3-retries escalation has no UX value here:
            //      the user never sees the avatar/prefetch slot at all, so
            //      there's nothing to "give up on". When (and if) they scroll
            //      into view, [rememberMediaBinding]'s viewport-driven ensure()
            //      naturally bumps to [DownloadPriority.VisibleMedia], and the
            //      reissue logic at the new priority *does* re-promote the file
            //      in TDLib's queue (different priority lane, real promotion).
            //
            // We keep the entry in `tracks` so the next bytes movement still
            // resets `changedAt` and a future priority bump's reissue path
            // works correctly. We just don't drive the kick from here.
            if (!isUserFacing) continue
            val threshold = if (track.bytes == 0L) STALL_THRESHOLD_FIRST_BYTE_MS else STALL_THRESHOLD_FOREGROUND_MS
            val ageMs = now - track.changedAt
            if (ageMs < threshold) continue
            val slot = states[fileId] ?: run {
                tracks.remove(fileId)
                continue
            }
            if (slot.value !is MediaState.Downloading) {
                tracks.remove(fileId)
                continue
            }
            // Re-read the live tracker. Between the snapshot and now the reducer could
            // have delivered real bytes and reset retries; acting on the stale snapshot
            // would overwrite a healthy state with Failed in that window.
            val live = tracks[fileId] ?: continue
            if (live.bytes != track.bytes || live.changedAt != track.changedAt) continue
            if (track.retries >= MAX_STALL_RETRIES) {
                Log.w(TAG, "stall watchdog: giving up on $fileId after ${track.retries} retries (priority=$priority, bytes=${track.bytes}, age=${ageMs}ms)")
                // Route the give-up through the reducer instead of writing `slot.value`
                // here: this coroutine's `is Downloading` peek (line above) and a direct
                // Failed write are not atomic against the inbound UpdateFile stream — the
                // reducer could land Ready in the gap and we'd clobber a finished file
                // with Failed. [FileEvent.ResetIfDownloading] re-checks Downloading inside
                // the reducer loop and no-ops if the transfer completed. reduceReset does
                // the matching tracks/activePriority cleanup for the Failed (non-Downloading)
                // target; if the slot already went Ready, [reduce] cleaned those on that
                // transition, so nothing to do here beyond moving on.
                fileEvents.send(
                    FileEvent.ResetIfDownloading(fileId, MediaState.Failed(res.getString(dev.lyo.hortay.R.string.media_load_stalled))),
                )
                continue
            }
            try {
                td.send(TdApi.DownloadFile(fileId, priority, 0, 0, /* synchronous */ false))
                tracks.compute(fileId) { _, current ->
                    if (current == null || current.bytes != track.bytes) current
                    else current.copy(changedAt = now, retries = current.retries + 1)
                }
                Log.i(TAG, "stall watchdog: reissued $fileId (priority=$priority, bytes=${track.bytes}, age=${ageMs}ms, retry ${track.retries + 1}/$MAX_STALL_RETRIES)")
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                Log.w(TAG, "stall watchdog: reissue failed for $fileId", t)
            }
        }
    }

    fun observe(fileId: Int): StateFlow<MediaState> = slot(fileId).asStateFlow()

    /**
     * Look-only seed for files the app downloads on an explicit tap only (documents).
     * Asks TDLib what it has locally ([TdApi.GetFile], an offline request) and hands the
     * answer to the reducer ONLY when the file is on disk or a transfer is running.
     *
     * Why not [resync]: for a file nobody asked for, TDLib reports an inactive, incomplete
     * file, which [toMediaState] maps to [MediaState.Downloading] at 0 % (or at whatever a
     * download in a previous process left behind). Routed through the reducer, that seeds a
     * watchdog [Track] that never goes away and pins the slot against [evictTerminalSlots]
     * — one leak per document card scrolled past. Leaving the slot on [MediaState.Idle]
     * keeps it terminal and evictable, and the card on its "download" affordance.
     *
     * No-op for slots no Composable has observed (same contract as [resync]).
     */
    fun probe(fileId: Int) {
        if (states[fileId] == null) return
        val gen = sessionGeneration.get()
        scope.launch(ioDispatcher) {
            runCatching {
                val file = td.send(TdApi.GetFile(fileId))
                if (file.local.isDownloadingCompleted || file.local.isDownloadingActive) {
                    fileEvents.send(FileEvent.FromTdLib(file, gen))
                }
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                Log.w(TAG, "probe($fileId) failed", err)
            }
        }
    }

    /**
     * User-requested download (a tap on a document card). Same path as [ensure], but
     * launched on the app [scope]: the request must survive the card leaving composition
     * in the same frame (a tap followed by a fling), which a composition-scoped coroutine
     * would cancel before `DownloadFile` went out. The download is deliberately NOT tied
     * to the card's lifetime — no [cancelDeferred] on dispose — because the user asked for
     * this file; only [cancelExplicit] stops it. A [MediaState.Failed] slot goes through
     * [retry], whose reset makes a repeated failure a fresh transition observers can see;
     * so does a [MediaState.Paused] one — [ensure] never leaves Paused on its own.
     */
    fun requestDownload(fileId: Int, priority: DownloadPriority = DownloadPriority.Foreground) {
        scope.launch(ioDispatcher) {
            val current = states[fileId]?.value
            if (current is MediaState.Failed || current is MediaState.Paused) {
                retry(fileId, priority)
            } else {
                ensureInternal(fileId, priority, joinInFlightLookup = false)
            }
        }
    }

    /**
     * Idempotent: safe to call from each Composable that mounts.
     *  - Ready → no-op.
     *  - Paused → no-op. The user cancelled this file; only an explicit request
     *    ([retry], [requestDownload]) may start it again. Mount and scroll-settle call
     *    ensure all the time, so without this a cancelled video restarted by itself as
     *    soon as the feed stopped moving.
     *  - Downloading at ≥ requested priority → no-op.
     *  - Downloading at lower priority → reissue DownloadFile to upgrade the priority.
     *  - Failed → retry once.
     *  - Idle → fetch metadata + start download.
     *
     * Also aborts any debounced cancel for the same fileId — a quick scroll past a card
     * and back must not tear the in-flight download down.
     */
    /**
     * The auto-download policy for the current network (null = offline), wired by
     * `AppGraph`. Scroll-ahead prefetch asks [allowsPosterPrefetch] /
     * [allowsPlaybackPrefetch] before speculating on files the user hasn't reached —
     * otherwise "videos off on mobile" only governed live arrivals while scrolling
     * still pulled every upcoming GIF and short clip.
     */
    @Volatile
    var prefetchPolicy: () -> AutoDownloadPolicy? = { null }

    /** Posters / photos of posts just ahead of the viewport. */
    fun allowsPosterPrefetch(): Boolean = prefetchPolicy()?.photos == true

    /** Whole playback files (short videos, GIFs, round videos) of the next post. */
    fun allowsPlaybackPrefetch(): Boolean = prefetchPolicy()?.let { it.videos && it.animations } == true

    suspend fun ensure(fileId: Int, priority: DownloadPriority = DownloadPriority.VisibleMedia) {
        ensureInternal(fileId, priority, joinInFlightLookup = true)
    }

    private suspend fun ensureInternal(fileId: Int, priority: DownloadPriority, joinInFlightLookup: Boolean) {
        // Aborting first means a re-mount that beats the debounce window keeps the
        // in-flight download. Done before the hot-path guards because the cancel job
        // also clears activePriority — racing it would mean we early-return on a stale
        // priority record and miss reissuing DownloadFile.
        pendingCancels.remove(fileId)?.cancel()

        // Hot-path guards run *before* the dispatcher hop. A LazyColumn full of items
        // re-fires LaunchedEffect(fileId, priority) on every recompose, so this method
        // is hit dozens of times per second during a scroll — almost always for files
        // that are already Ready or already enqueued at ≥ this priority. Skipping the
        // withContext switch in that case is a real win.
        val current = slot(fileId).value
        if (current is MediaState.Ready || current is MediaState.Paused) return
        val currentPriority = activePriority[fileId] ?: 0
        if (current is MediaState.Downloading && currentPriority >= priority.tdValue) return

        withContext(ioDispatcher) { ensureSlow(fileId, priority, joinInFlightLookup) }
    }

    private suspend fun ensureSlow(fileId: Int, priority: DownloadPriority, joinInFlightLookup: Boolean) {
        // Re-read state inside the io context — another caller may have raced ahead
        // (including a user cancel that parked the slot on Paused).
        val current = slot(fileId).value
        if (current is MediaState.Ready || current is MediaState.Paused) return
        val currentPriority = activePriority[fileId] ?: 0
        if (current is MediaState.Downloading && currentPriority >= priority.tdValue) return

        try {
            // Trust slot.value's Downloading only when we also still own an
            // activePriority record. The cancel job clears activePriority/tracks
            // before TDLib's post-cancel UpdateFile lands (and TDLib may emit no
            // UpdateFile at all if onlyIfPending=true was a no-op against an active
            // download). Without a fresh GetFile here, we'd skip metadata sync,
            // fire DownloadFile against a stale snapshot, and the user would see
            // the spinner sit at the pre-cancel percentage until the watchdog
            // reissues — that's the "hangs until I restart" symptom.
            val needsResync = current !is MediaState.Downloading || currentPriority == 0
            if (needsResync) {
                // [lookupFile] hands the file to the reducer through the same channel the
                // inbound UpdateFile stream uses — the Ready-stick / eviction / throttle
                // logic lives in one place and runs on a single thread — before it
                // returns, and shares a lookup already in flight from [resync].
                val file = lookupFile(fileId, joinInFlightLookup)
                // Don't peek `slot.value` here: the reducer hasn't necessarily run yet.
                // Inspect the file directly — if TDLib already has it on disk we skip
                // the redundant DownloadFile.
                if (file.local.isDownloadingCompleted && file.local.path.orEmpty().isNotEmpty()) return
            }
            td.send(TdApi.DownloadFile(fileId, priority.tdValue, 0, 0, /* synchronous */ false))
            // Priority record + watchdog seed go through the reducer, see
            // [FileEvent.DownloadIssued].
            fileEvents.send(FileEvent.DownloadIssued(fileId, priority.tdValue))
        } catch (t: Throwable) {
            // A Composable leaving composition cancels its LaunchedEffect — that surfaces
            // here as LeftCompositionCancellationException (a CancellationException). Don't
            // log it as a failure or mark the slot Failed; the user just scrolled past.
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.w(TAG, "ensure($fileId, ${priority.name}) failed", t)
            // Route the Failed transition through the reducer, not a direct slot write.
            // A concurrent UpdateFile that just finalised the slot to Ready (TDLib already
            // had the file) must win over our Failed. [FileEvent.ResetUnlessReady] performs
            // that "keep Ready, else Failed" check inside the single-writer loop — the
            // serialised equivalent of the old CAS `update {}`, but ordered against every
            // other slot mutation. reduceReset clears tracks/activePriority for the Failed
            // (non-Downloading) target; when the slot is already Ready, [reduce] cleared
            // them on that transition.
            fileEvents.send(
                FileEvent.ResetUnlessReady(fileId, MediaState.Failed(t.message ?: "download failed")),
            )
        }
    }

    /**
     * User-initiated cancel — fires immediately (no debounce window) and parks the
     * slot on [MediaState.Paused] so the UI can show "tap to download". [ensure] leaves a
     * Paused slot alone; only [retry] / [requestDownload] start it again. Unlike
     * [cancelDeferred], it bypasses the observer-count and foreground guards (the
     * user explicitly tapped the cancel control, so we honour the intent regardless
     * of who else might be observing).
     */
    fun cancelExplicit(fileId: Int) {
        // Aborting any debounced cancel for the same id is a no-op safety net — the
        // explicit path runs immediately and writes the same state below.
        pendingCancels.remove(fileId)?.cancel()
        postCompletionResync.remove(fileId)?.cancel()
        scope.launch(ioDispatcher) {
            runCatching { td.send(TdApi.CancelDownloadFile(fileId, /* onlyIfPending */ false)) }
            // Route the slot reset through the same single-writer reducer the inbound
            // UpdateFile stream uses. Direct `states[id].value = Idle` from this
            // coroutine raced concurrent reducer drains: a stale UpdateFile that
            // landed mid-cancel could flip the slot back to Downloading right after
            // we wrote Idle, producing a brief flicker of the spinner the user just
            // dismissed. The Reset event executes inside the reducer's loop, so any
            // queued UpdateFile from before the cancel drains first; everything
            // arriving AFTER the reset is a fresh-state event that the user expects
            // to see.
            fileEvents.send(FileEvent.Reset(fileId, MediaState.Paused))
        }
    }

    /**
     * Force a retry on a [MediaState.Failed] slot. Resets the slot to Idle and re-runs
     * the normal [ensure] path — same as a fresh observe, but without the caller having
     * to know the failure happened. Intended for UI "tap to retry" affordances on the
     * failed-state placeholder, and the only way (with [requestDownload]) out of a
     * user-cancelled [MediaState.Paused] slot.
     */
    suspend fun retry(fileId: Int, priority: DownloadPriority = DownloadPriority.VisibleMedia) {
        // Reset through the reducer, not direct write — same race rationale as
        // [cancelExplicit]. ensure() then schedules its own GetFile through the
        // same channel, so the reducer sees: Reset → fresh GetFile → Downloading,
        // in strictly the order ensure() emits.
        postCompletionResync.remove(fileId)?.cancel()
        val applied = CompletableDeferred<Unit>()
        fileEvents.send(FileEvent.Reset(fileId, MediaState.Idle, applied))
        // Wait for the reducer to apply the reset: `send` on the UNLIMITED channel returns
        // before it runs, and ensure() reading the still-Paused slot would return without
        // a DownloadFile (see [ensure]).
        applied.await()
        ensureInternal(fileId, priority, joinInFlightLookup = false)
    }

    /**
     * Invalidate a [MediaState.Ready] slot whose on-disk file has gone missing. TDLib
     * does not emit [TdApi.UpdateFile] when its storage optimiser deletes a previously
     * completed file (the maintainer's official advice in #3178: *"the local file path
     * can become invalid in many ways. The app is supposed to call DownloadFile before
     * using the file."*). Without this hook the slot would stay Ready forever while
     * the renderer loaded a phantom path.
     *
     * Call site: image / video loaders that detect a load failure on a Ready slot
     * (e.g. Coil's onError when the [java.io.File] no longer exists). No-op for slots
     * that aren't currently Ready. Fire-and-forget: runs on the app scope so it isn't
     * cancelled by the very recomposition the state flip triggers.
     */
    fun invalidate(fileId: Int, priority: DownloadPriority = DownloadPriority.VisibleMedia) {
        // Don't peek `slot.value` here — race window: Coil sees a file-not-found
        // error, calls invalidate(), and between this peek and the launched
        // coroutine's send, the reducer drains an UpdateFile that legitimately
        // pushed the slot from Ready to Downloading (TDLib evicted then started
        // re-downloading). The early-return on the peek would still be racy.
        // Route the is-Ready check through the reducer's single-writer loop via
        // [FileEvent.ResetIfReady] so the check + flip happen against the same
        // serial event stream that the reducer uses.
        if (states[fileId] == null) return
        Log.i(TAG, "invalidate: $fileId — Ready file missing on disk; re-downloading")
        scope.launch(ioDispatcher) {
            postCompletionResync.remove(fileId)?.cancel()
            val applied = CompletableDeferred<Unit>()
            fileEvents.send(FileEvent.ResetIfReady(fileId, MediaState.Idle, applied))
            // Wait for the reducer to have handled the reset. `send` on the UNLIMITED
            // channel returns before the reducer runs, so without this ensure() below
            // still read the old Ready, returned, and the reducer then parked the slot
            // on Idle with no DownloadFile issued — the evicted image stayed on its blur
            // until something happened to re-run the binding's effect.
            applied.await()
            // ensure() is a no-op when the slot is already Downloading, so a
            // racing UpdateFile that flipped Ready → Downloading between the
            // ResetIfReady event and here just makes ensure() short-circuit
            // (the existing Downloading state is preserved). Only when
            // ResetIfReady actually flipped to Idle does ensure() restart the
            // download. Fresh lookup, never a join: a GetFile started before the
            // ResetIfReady could reply "completed" ahead of the reset and leave ensureSlow
            // returning without a DownloadFile while the slot sits on Idle.
            ensureInternal(fileId, priority, joinInFlightLookup = false)
        }
    }

    /**
     * Authoritative state refresh for [fileId]. Issues [TdApi.GetFile] and routes
     * the reply through the reducer's [fileEvents] channel — same path as inbound
     * [TdApi.UpdateFile], so reducer sequencing and Ready-stick guarantees are
     * preserved end-to-end.
     *
     * Intended call site: Compose mount of any TDLib renderer (via
     * [dev.lyo.hortay.ui.media.rememberMediaBinding]). The defensive resync exists
     * to lock down a real bug pattern users described as *"показує що не загружено,
     * але якщо проскролити вниз і знову вверх — все вже там"*. Root cause: a slot
     * that has been left in [MediaState.Downloading] with [activePriority] still set
     * (e.g. because we never observed the terminal Ready transition — lost UpdateFile,
     * background-while-completing race, or a debounced cancel that fired right before
     * TDLib's `isDownloadingCompleted=true` tail event). On re-mount,
     * [ensure] short-circuits (`currentPriority >= priority.tdValue`) and the slot
     * stays pinned at the stale value, even though TDLib has the file Ready on disk.
     *
     * `resync` bypasses ensure's optimisation: it unconditionally asks TDLib *"what
     * is this file, really?"* and routes the answer through the reducer. If TDLib
     * has it Ready, the slot transitions to Ready and the UI updates next frame.
     * If TDLib reports a stale Downloading too, no harm done — the reducer's
     * existing logic handles every shape correctly.
     *
     * Aligned with Levin's tdlib/td#3178 *"the local file path can become invalid in
     * many ways. The app is supposed to call downloadFile before using the file"* —
     * this is the read-side equivalent of his guidance for the write side.
     *
     * Deliberately NOT skipped for a slot that is already [MediaState.Ready]: the GetFile
     * reply is how an on-disk file the storage optimiser deleted gets noticed (the reducer
     * accepts the demotion once both path and bytes are gone, and the watchdog re-downloads).
     * Only [TdMediaImage][dev.lyo.hortay.ui.media.TdMediaImage] and audio report load
     * errors through [invalidate]; video, Lottie and WebM renderers rely on this lookup.
     *
     * No-op for slots that no Composable has yet observed (creating one for a
     * resync-only flow would defeat [evictTerminalSlots]'s memory cap). Idempotent
     * and concurrency-safe: identical events from concurrent resyncs collapse
     * cleanly inside the reducer. A resync that lands while the mount's [ensure] is
     * already looking the file up shares that GetFile (see [inflightLookups]).
     */
    fun resync(fileId: Int) {
        if (states[fileId] == null) return
        scope.launch(ioDispatcher) {
            runCatching {
                lookupFile(fileId, joinInFlight = true)
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                Log.w(TAG, "resync($fileId) failed", err)
            }
        }
    }

    /**
     * [TdApi.GetFile] for [fileId], with the reply dispatched to the reducer as a
     * [FileEvent.FromTdLib] before this returns. With [joinInFlight] a lookup already
     * running for the same file is awaited instead of issuing a second one; without
     * it a new lookup always starts (and becomes the one later joiners share).
     *
     * Only the GetFile is shared — reducer, watchdog and priorities are untouched. The
     * lookup runs on [scope] so cancelling one waiter never cancels the RPC another
     * waiter depends on; failures are handed to every waiter through the deferred and
     * never escape to [scope].
     */
    private suspend fun lookupFile(fileId: Int, joinInFlight: Boolean): TdApi.File {
        val fresh = CompletableDeferred<TdApi.File>()
        if (joinInFlight) {
            inflightLookups.putIfAbsent(fileId, fresh)?.let { return it.await() }
        } else {
            inflightLookups[fileId] = fresh
        }
        val gen = sessionGeneration.get()
        scope.launch(ioDispatcher) {
            try {
                val file = td.send(TdApi.GetFile(fileId))
                fileEvents.send(FileEvent.FromTdLib(file, gen))
                fresh.complete(file)
            } catch (t: Throwable) {
                fresh.completeExceptionally(t)
                if (t is kotlinx.coroutines.CancellationException) throw t
            } finally {
                // Compare-and-remove: a non-joining lookup may already have replaced us.
                inflightLookups.remove(fileId, fresh)
            }
        }
        return fresh.await()
    }

    /**
     * Single-shot, atomically-deduped GetFile [POST_COMPLETION_RESYNC_MS] from now.
     * Called whenever the reducer sees Downloading(1.0) — the canonical "tail of
     * download, awaiting TDLib rename" snapshot.
     *
     * Why single-shot: if TDLib's GetFile reply lands and is *still* Downloading(1.0)
     * (file's not yet renamed on TDLib's side, e.g. very large file), a re-arm here
     * would set up a 400ms poll loop until rename happens. We let the reducer's
     * Ready/Failed transition clear the registration instead — this means subsequent
     * Downloading(1.0) emits during the same completion sequence are no-ops, and the
     * watchdog ([STALL_THRESHOLD_FOREGROUND_MS] for the bytes-seen path that completion
     * walks through) is the next escalation if rename never lands.
     *
     * Why lazy start + putIfAbsent: gives us a clean "first writer wins" race without
     * a separate `containsKey` check that would itself be racy. The losers' jobs are
     * built but never started, so they cost almost nothing to discard.
     */
    private fun schedulePostCompletionResync(fileId: Int) {
        lateinit var jobRef: Job
        val newJob = scope.launch(ioDispatcher, start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                delay(POST_COMPLETION_RESYNC_MS)
                // If the reducer already landed on Ready/Failed, our work is moot — bail
                // without an extra TDLib roundtrip. The reducer also proactively removes
                // (and cancels) this job on the terminal transition, so we'd typically
                // be cancelled before reaching here; this check covers the race where
                // the transition happens between delay() and now.
                val current = states[fileId]?.value
                if (current !is MediaState.Downloading) return@launch
                runCatching {
                    val gen = sessionGeneration.get()
                    val freshFile = td.send(TdApi.GetFile(fileId))
                    fileEvents.send(FileEvent.FromTdLib(freshFile, gen))
                }
            } finally {
                // Whether we ran the resync, were cancelled by the reducer's
                // Ready/Failed cleanup, or returned early — drop our entry from
                // the map. Without this, a job that finished naturally (no
                // subsequent terminal-transition cancel) leaves a stale Job
                // reference in [postCompletionResync] forever, and the next
                // schedulePostCompletionResync(fileId) call's putIfAbsent races
                // against that ghost entry. compare-and-remove via the 2-arg
                // overload protects against a fresh schedulePostCompletionResync
                // having already replaced our slot in the meantime.
                postCompletionResync.remove(fileId, jobRef)
            }
        }
        jobRef = newJob
        val existing = postCompletionResync.putIfAbsent(fileId, newJob)
        if (existing == null) newJob.start() else newJob.cancel()
    }

    /**
     * Debounced "scrolled past" cancellation. Frees TDLib's per-DC download slot for the
     * given fileId so currently-visible media isn't blocked behind ghost downloads from
     * posts the user has already scrolled past.
     *
     * Why this matters: TDLib serves only ~4 simultaneous downloads per DC out of its
     * `small_queue_max_active_operations_count`/`large_queue_max_active_operations_count`
     * pool ([core.telegram.org/api/files]) and serves same-priority files in LIFO order
     * (tdlib/td#2179 — by design: "much better to have some files fully downloaded than
     * have all files partly downloaded"). Without an active cancel on dispose, every
     * media item the user scrolls past keeps consuming a slot until it finishes — a fast
     * scroll through a feed easily ends up with 10–20 ghosts ahead of the now-visible
     * post in TDLib's queue, surfacing as "stalls for several seconds at N bytes" on
     * the visible item.
     *
     * Why `onlyIfPending=false`: that flag only cancels not-yet-started requests, which
     * is exactly the opposite of what we need — the slot-blocking ghosts ARE active.
     * `false` actually stops the active download. Partial bytes survive on disk either
     * way (TDLib never deletes the temp file on cancel), so a re-mount past the debounce
     * window simply resumes from the saved offset on the next `DownloadFile`.
     *
     * Why debounce: a LazyColumn dispose-and-remount within the same frame (typical on
     * fast scroll) would otherwise issue cancel + ensure on the IO dispatcher with no
     * ordering, and a cancel landing *after* the fresh DownloadFile would silently kill
     * the slot. [CANCEL_DEBOUNCE_WIFI_MS] / [CANCEL_DEBOUNCE_METERED_MS] give the
     * re-mount a window to abort the cancel before it fires; any previously queued
     * cancel for the same fileId is replaced and cancelled.
     *
     * Why network-adaptive: on Wi-Fi TDLib's per-DC slot pool is large enough that a
     * scroll-past ghost holding a slot for an extra 250 ms is invisible — the debounce
     * is pure savings (fewer CancelDownloadFile RPCs on jittery scroll). On metered
     * connections (Mobile/Roaming) the pool is tight (~4 active slots per DC, see
     * [tdlib/td#786](https://github.com/tdlib/td/issues/786)) and Telegram-Android's
     * recipe is "rip cancel the moment a cell detaches"; the 250 ms window is the
     * difference between a freshly-centered photo grabbing its slot now versus a
     * second from now. We keep a small ~80 ms cushion (5 frames at 60 fps) so that a
     * one-frame LazyColumn dispose-then-mount still aborts the cancel — instant-zero
     * would race the very same-frame remount that this debounce was added to protect.
     * The cost on metered is one extra `CancelDownloadFile` RPC per dispose-without-
     * remount, which compared to the slot-contention savings is a clear net win.
     */
    fun cancelDeferred(fileId: Int) {
        lateinit var jobRef: Job
        val debounceMs = if (networkType.value == HortayNetworkType.Wifi) {
            CANCEL_DEBOUNCE_WIFI_MS
        } else {
            CANCEL_DEBOUNCE_METERED_MS
        }
        val job = scope.launch(ioDispatcher) {
            delay(debounceMs)
            val slot = states[fileId]
            // No-op for slots that aren't actually downloading — common during scroll-
            // gated transient mounts that dispose without ever triggering ensure(),
            // and for slots that finished or failed in the debounce window. Saves the
            // CancelDownloadFile + GetFile roundtrip pair per such transit (~60 calls
            // per scroll-to-top through 30 intermediate posts).
            if (slot == null || slot.value !is MediaState.Downloading) {
                pendingCancels.remove(fileId, jobRef)
                return@launch
            }
            // Same fileId can be observed from several places at once (e.g. one channel
            // avatar painted in multiple visible posts, the same playback file behind a
            // poster + autoplayer). Each consumer's DisposableEffect schedules its own
            // cancelDeferred on dispose; we only want the cancel to fire when the LAST
            // observer goes away. Past the debounce window, the StateFlow's
            // subscriptionCount is settled — anything > 0 means someone is still using
            // the file and an active cancel here would yank it out from under them.
            //
            // The foreground guard handles a subtle lifecycle edge case: collectAsState-
            // WithLifecycle pauses its collection on ProcessLifecycle ON_STOP, which drops
            // subscriptionCount to 0 even though the consuming composables are still in
            // composition and will resume observing on foreground return. Without this
            // guard, a dispose+background race (cancel scheduled in foreground, debounce
            // window crosses ON_STOP) would silently kill a file that other still-mounted
            // composables expect to be downloading. Skipping the cancel in background is
            // safe — TDLib already throttles network traffic in background, and the next
            // explicit user action (mount, scroll, retry) will reissue DownloadFile.
            if (slot.subscriptionCount.value > 0 || !foreground.value) {
                pendingCancels.remove(fileId, jobRef)
                return@launch
            }
            val gen = sessionGeneration.get()
            val priority = DownloadPriority.entries.firstOrNull { it.tdValue == activePriority[fileId] }
                ?: DownloadPriority.VisibleMedia
            // Still cancellable here: an ensure() that aborts us while we wait keeps the
            // download, and nothing was sent yet.
            val released = CompletableDeferred<Unit>()
            fileEvents.send(FileEvent.DownloadCancelled(fileId, gen, jobRef, applied = released))
            released.await()
            // Past the debounce window, do the cancel + resync as one atomic unit.
            // [kotlinx.coroutines.NonCancellable] guards against a stray ensure() that
            // raced past `pendingCancels.remove(fileId)?.cancel()` after we'd already
            // sent CancelDownloadFile — without this, cancel() would tear down the
            // in-flight GetFile mid-resync and leave the slot in a stale Downloading
            // snapshot that no watchdog event would correct.
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                runCatching {
                    td.send(TdApi.CancelDownloadFile(fileId, /* onlyIfPending */ false))
                    // TDLib's UpdateFile after CancelDownloadFile isn't reliably emitted
                    // (sometimes it lands, sometimes it doesn't). A targeted GetFile makes
                    // the reducer see authoritative state — `is_downloading_active=false`
                    // with the partial `downloadedSize` preserved — instead of leaving the
                    // slot on its pre-cancel Downloading snapshot until the next observe.
                    val file = td.send(TdApi.GetFile(fileId))
                    fileEvents.send(FileEvent.FromTdLib(file, gen))
                }
                // An ensure() that arrived after the point of no return may have sent its
                // DownloadFile ahead of our cancel, which then killed it. If somebody is
                // watching the file again, the reducer starts it over.
                fileEvents.send(FileEvent.DownloadCancelled(fileId, gen, jobRef, restartAt = priority))
                // Compare-and-remove: if a fresh cancelDeferred raced ahead of
                // us and put a new job in this slot, leave that one alone.
                pendingCancels.remove(fileId, jobRef)
            }
        }
        jobRef = job
        pendingCancels.put(fileId, job)?.cancel()
    }

    private fun slot(fileId: Int): MutableStateFlow<MediaState> =
        states.computeIfAbsent(fileId) { MutableStateFlow(MediaState.Idle) }

    /**
     * Wipe every file-state slot, in-flight cancel/resync job, and download
     * priority record. Called from [AppGraph] on logout — TDLib's database
     * is being torn down by `LogOut`, so the fileIds we held references to
     * (cached photo/avatar/sticker IDs from account A's chats) are about to
     * become invalid. Without this wipe, surviving observers would see
     * orphan Ready slots whose on-disk paths no longer exist after TDLib
     * recreates its file table for account B.
     *
     * Active observers see their slots flip back to [MediaState.Idle] (via
     * the cleared `states` map's next computeIfAbsent), and their next
     * `ensure()` re-seeds metadata via GetFile against the fresh TDLib
     * database. In practice every observer will already be in the middle
     * of being torn down because the UI is in transition to AuthScreen
     * anyway.
     *
     * **Load-bearing: do NOT close [fileEvents] here.** The reducer-loop in
     * [init] is intentionally process-lifetime — it lives on [scope] which is
     * [AppGraph.appScope] (cancelled only on process death). [MediaCache] is
     * a process-singleton owned by the graph, so the same instance survives
     * logout → login flips and must keep its single-writer reducer alive
     * across them. Closing the channel here would exit the reducer's
     * `for (event in fileEvents)` loop permanently, and the next account's
     * UpdateFile stream would `send()` into a closed channel — every download
     * silently dropped. Resetting state ≠ tearing down the actor.
     */
    fun clear() {
        // First: every file event issued under the ending session is dropped from here on.
        sessionGeneration.incrementAndGet()
        states.clear()
        tracks.clear()
        activePriority.clear()
        pendingCancels.values.forEach { it.cancel() }
        pendingCancels.clear()
        postCompletionResync.values.forEach { it.cancel() }
        postCompletionResync.clear()
        // In-flight lookups still finish (their reply is dropped by the reducer: its
        // generation is stale, even when the next account already opened a slot for the
        // same reused file id); forgetting them keeps the next account's ensure from
        // joining a GetFile issued against the previous account's file table.
        inflightLookups.clear()
    }

    private companion object {
        const val TAG = "MediaCache"
        // Throttle Downloading→Downloading progress emits per fileId. TDLib reports
        // sub-percent progress at 30+ Hz; the UI doesn't need that granularity.
        const val PROGRESS_MIN_INTERVAL_MS = 100L
        // How often the watchdog scans active downloads for stalls. Cheap walk, so
        // a 2s cadence still gives us sub-12s recovery on the worst case.
        const val WATCHDOG_TICK_MS = 2_000L
        // Cadence while no downloads are in flight. We don't need this to be high —
        // a fresh ensure() that landed just after the empty-check shouldn't have to
        // wait 30s for the next sweep. 5s keeps wake-ups cheap (12/min when truly
        // idle) while making first-stall detection feel instant.
        const val IDLE_TICK_MS = 5_000L
        // Threshold for files the user is actively staring at
        // (Foreground/VisibleMedia priorities) once bytes have started flowing. Server-side
        // stalls in the 5-15s window are common per TDLib #2585; without this, a "довго
        // грузилось" feeling persists up to 15s before the watchdog kicks. 6s is below
        // human "is this stuck?" attention threshold (≈8-10s for content the user expects).
        const val STALL_THRESHOLD_FOREGROUND_MS = 6_000L
        // Even tighter window for the "first byte never arrived" case on user-visible
        // media: TDLib has reported `is_downloading_active=true` but `downloadedSize`
        // is still 0. Healthy first-byte latency is 200-2000 ms (DC roundtrip + MTProto
        // request scheduling), so 4 s of zero is almost always a stuck request that a
        // free reissue will dislodge. Three retries of this path = ~12s total before
        // we give up — matches the lower edge of TDLib's own 7-44s session-reconnect
        // window, so we always have a chance to either dislodge the request or hand
        // off to TDLib's reconnect-driven recovery.
        const val STALL_THRESHOLD_FIRST_BYTE_MS = 4_000L
        // After three reissues with no progress we surface Failed. With the current
        // graduated thresholds (4 s first-byte / 6 s mid-stream) plus a 2 s tick cadence,
        // that's ~18-24 s of unmoving bytes before the user sees a tap-to-retry — well
        // inside TDLib's 7-44 s session-reconnect window (#2585 thread), so a single
        // DC-migration hiccup doesn't burn the whole retry budget. Bumping above 3 made
        // failed slots feel "stuck on spinner forever" to the user; below 3 surfaced
        // Failed during legitimate slow-but-recovering DC reconnects.
        const val MAX_STALL_RETRIES = 3
        // Wi-Fi window during which a re-mount can rescue a queued cancel. 250ms
        // covers a LazyColumn dispose-and-remount cycle (one frame at 60fps + slack)
        // and amortises CancelDownloadFile RPCs across jittery scrolls. Pool is wide
        // enough that holding a partially-downloaded ghost for an extra quarter-second
        // is invisible to the user; we trade slot retention for fewer RPCs.
        const val CANCEL_DEBOUNCE_WIFI_MS = 250L
        // Metered window. TDLib's per-DC active-slot pool on [TdApi.NetworkTypeMobile]
        // is much smaller (~4 slots per `ResourceManager.cpp` defaults), and a
        // scroll-past ghost holding a slot is the user's "тупить на 4G" experience —
        // the freshly-centered card has to wait for the ghost to either finish or
        // get cancelled. Telegram-Android cancels on detach with no debounce; we
        // keep ~80 ms (5 frames at 60 fps) which is the smallest window that still
        // lets a one-frame dispose-then-mount abort the cancel. The trade-off is
        // one extra CancelDownloadFile RPC per dispose-without-remount, which on a
        // tight pool is dwarfed by the slot-availability win.
        const val CANCEL_DEBOUNCE_METERED_MS = 80L
        // Delay between seeing Downloading(1.0) and forcing a GetFile resync. Long
        // enough that the happy-path follow-up UpdateFile (which arrives in single-
        // digit ms) has every chance to land first and cancel the resync; short
        // enough that the user perceives the eventual recovery as instant. Below
        // 200ms we'd often race ahead of TDLib's rename and end up with the same
        // empty-path snapshot we're trying to fix.
        const val POST_COMPLETION_RESYNC_MS = 400L
        // Above this many resident state slots, the watchdog tick sweeps unobserved
        // terminal slots out of [states]/[activePriority]. 512 comfortably holds a
        // foreground viewport plus realistic recent scroll history; beyond it we're in
        // long-session territory where the overhead of an O(N) walk per tick is dwarfed
        // by the multi-MB heap savings from dropping zombie StateFlows.
        const val SLOT_EVICTION_THRESHOLD = 512
    }
}

sealed interface MediaState {
    data object Idle : MediaState
    /**
     * @param progress 0..1, what fraction of [totalBytes] has reached disk.
     * @param downloadedBytes mirror of TDLib's `local.downloadedSize` — what the UI shows
     *   on the left of the "5.2 / 12.4 MB" label.
     * @param totalBytes preferred from `size` (server-side total), falling back to
     *   `expectedSize` (heuristic estimate) when the real size is still unknown. 0 when
     *   neither is known — UI should hide the byte label in that case rather than print
     *   "5.2 / 0 MB".
     * @param active mirror of TDLib's `local.isDownloadingActive` (or completed). False for a
     *   partially downloaded file nothing is fetching — a renderer that downloads on tap
     *   only (documents) must not read that as "in progress".
     */
    data class Downloading(
        val progress: Float,
        val downloadedBytes: Long = 0L,
        val totalBytes: Long = 0L,
        val active: Boolean = true,
    ) : MediaState
    data class Ready(val path: String) : MediaState
    data class Failed(val reason: String) : MediaState
    /**
     * The user cancelled the download. Distinct from [Idle] (which renderers treat as
     * "about to load" and paint a spinner for) so the tile offers a download button
     * instead of spinning forever.
     */
    data object Paused : MediaState
}

private fun TdApi.File.toMediaState(): MediaState {
    val localPath = local.path.orEmpty()
    // TDLib occasionally reports completion in two consecutive UpdateFile bursts: first
    // with isDownloadingCompleted=true but path still empty, then with the path filled in.
    // Treat the second one as the canonical Ready; the first one stays Downloading at 100%.
    if (local.isDownloadingCompleted && localPath.isNotEmpty()) {
        return MediaState.Ready(localPath)
    }
    // canBeDownloaded=false + nothing downloaded yet means the file is gone server-side
    // (expired sticker, restricted media, etc). Without this branch the UI sat on a 0%
    // spinner forever — TDLib never sends a "failed" UpdateFile, just stops emitting.
    if (!local.canBeDownloaded && !local.isDownloadingActive && !local.isDownloadingCompleted) {
        return MediaState.Failed("file not available")
    }
    // Prefer the server-confirmed `size` over the heuristic `expectedSize`. Either may
    // arrive on the first UpdateFile or only later — we show 0 totalBytes until one of
    // them lands so the UI knows to skip the byte label rather than print zero-divided
    // garbage.
    val resolvedTotal: Long = when {
        size > 0 -> size
        expectedSize > 0 -> expectedSize
        else -> 0L
    }
    // When TDLib's authoritative completion flag is up but the path hasn't landed
    // yet, force progress to 1.0 instead of trusting downloadedSize/expectedSize.
    // `expectedSize` is a heuristic and is frequently *larger* than the real final
    // byte count, which would otherwise pin a "completed" file at e.g. 94% — both
    // confusing for the user and a missed signal for the reducer's resync trigger.
    val progress = when {
        local.isDownloadingCompleted -> 1f
        resolvedTotal > 0 -> (local.downloadedSize.toFloat() / resolvedTotal.toFloat()).coerceIn(0f, 1f)
        else -> 0f
    }
    return MediaState.Downloading(
        progress = progress,
        downloadedBytes = local.downloadedSize,
        totalBytes = resolvedTotal,
        active = local.isDownloadingActive || local.isDownloadingCompleted,
    )
}
