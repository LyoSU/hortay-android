package dev.lyo.hortay.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong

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
 */
class LogoutBarrier {
    private val requested = AtomicLong(0)
    private val completed = MutableStateFlow(0L)

    /** Called with the logout signal; returns the request's number. */
    fun request(): Long = requested.incrementAndGet()

    /** The number of the latest request, read by the wipe before it starts. */
    fun latestRequest(): Long = requested.get()

    /** The wipe that started after request [upTo] finished. */
    fun complete(upTo: Long) {
        completed.update { maxOf(it, upTo) }
    }

    val isIdle: Boolean get() = completed.value >= requested.get()

    /**
     * Suspends until every requested wipe finished, or [timeoutMs] passed (a hook stuck behind
     * a rate limit must not leave the reader on the loading screen for good). True when idle.
     */
    suspend fun awaitIdle(timeoutMs: Long = DEFAULT_TIMEOUT_MS): Boolean {
        if (isIdle) return true
        return withTimeoutOrNull(timeoutMs) { completed.first { it >= requested.get() } } != null
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 15_000L
    }
}
