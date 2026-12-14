package dev.lyo.hortay.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Completion barrier between a logout and the next account's sign-in.
 *
 * TDLib emits `AuthorizationStateLoggingOut`, then `Closing` / `Closed`, and [TdClient] spawns a
 * fresh client at once; the per-account wipe ([AccountSession.end] and its `onEnd` hooks — the
 * archive purge, DataStore resets, the timeline snapshot) runs asynchronously on the logout
 * signal and can take seconds. Without a barrier, the next account could reach
 * `AuthorizationStateReady` — which starts every account-bound collector keyed on
 * [AuthStage.Ready] — while a late hook is still wiping, and erase the new account's state or
 * let it read the previous one's.
 *
 * [request] is called synchronously with the logout signal, [complete] after the wipe finished
 * for every request seen when it started, and [TdClient] holds `AuthStage.Ready` in
 * [awaitIdle]. Counters rather than a flag, so a request that lands while an earlier wipe runs
 * keeps the barrier closed until its own wipe ends, and a dropped logout signal can't wedge it
 * forever: the next completed wipe covers every request issued before it began.
 *
 * **Across process death** ([marker]): the counters live in memory, so a wipe cut off by the
 * process dying would be forgotten — and the previous account's archive and session state
 * shown to the next one. [request] therefore also writes a durable [LogoutCleanupMarker], and
 * [complete] removes it only once every request is covered by a FINISHED wipe. The next
 * process calls [recoverPending] (from [AccountSession.bind]) before anything else: a marker
 * left behind becomes an in-memory request again, so the barrier is closed and the session end
 * re-runs. Until [recoverPending] answered, the barrier counts as not idle — TDLib may reach
 * `Ready` before the check ran, and must not slip past it.
 */
class LogoutBarrier(private val marker: LogoutCleanupMarker? = null) {
    private val lock = Any()

    // Guarded by [lock]; [completed] is a flow so [awaitIdle] can suspend on it.
    private var requested = 0L
    private val completed = MutableStateFlow(0L)

    /** Completed by [recoverPending]; already complete without a [marker]. */
    private val startupChecked = CompletableDeferred<Unit>().apply { if (marker == null) complete(Unit) }

    /**
     * Called with the logout signal, BEFORE it is emitted; returns the request's number. Writes
     * the durable marker first, so a process dying right after the signal still owes the wipe.
     */
    fun request(): Long = synchronized(lock) {
        marker?.set()
        ++requested
    }

    /**
     * Once per process, before collecting logout signals: turns a marker the previous process
     * left behind into a pending request, and returns its number (null = nothing pending).
     * Reads a file — call it off the main thread.
     */
    fun recoverPending(): Long? {
        try {
            val pending = marker?.isSet() == true
            return if (pending) synchronized(lock) { ++requested } else null
        } finally {
            startupChecked.complete(Unit)
        }
    }

    /** True when backed by a [LogoutCleanupMarker], i.e. [recoverPending] has something to read. */
    val isDurable: Boolean get() = marker != null

    /** The number of the latest request, read by the wipe before it starts. */
    fun latestRequest(): Long = synchronized(lock) { requested }

    /**
     * The wipe that started after request [upTo] ended. [finished] is false when it was cut
     * off (cancelled) rather than run to the end: the barrier opens anyway — the next sign-in
     * mustn't hang on it — but the durable marker stays, so the next process wipes again.
     */
    fun complete(upTo: Long, finished: Boolean = true) {
        synchronized(lock) {
            val done = maxOf(completed.value, upTo)
            completed.value = done
            if (finished && done >= requested) marker?.clear()
        }
    }

    val isIdle: Boolean
        get() = startupChecked.isCompleted && synchronized(lock) { completed.value >= requested }

    /**
     * Suspends until every requested wipe finished, or [timeoutMs] passed (a hook stuck behind
     * a rate limit must not leave the reader on the loading screen for good). True when idle.
     */
    suspend fun awaitIdle(timeoutMs: Long = DEFAULT_TIMEOUT_MS): Boolean {
        if (isIdle) return true
        return withTimeoutOrNull(timeoutMs) {
            startupChecked.await()
            completed.first { it >= latestRequest() }
        } != null
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 15_000L
    }
}
