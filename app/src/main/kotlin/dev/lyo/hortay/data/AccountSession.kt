package dev.lyo.hortay.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/**
 * Lifetime of one signed-in TDLib account, between sign-in and `loggedOut`.
 *
 * Two things hang off it:
 *
 *  - **[scope]** — a child of the app scope that is cancelled and replaced when the
 *    session ends. It is the intended home for work that belongs to the account, so a
 *    logout would cancel it structurally. Some account work runs in it (bulk mark-read,
 *    channel recommendations, subscription transfer, the followed-channel watchers and
 *    refresher), but the first-sign-in backfill, history prefetches and the cold-start ingest queue still
 *    run in the app scope / view-model scopes and protect themselves with
 *    `PostsRepository`'s session epoch (re-checked after each suspend point) plus their
 *    own [onEnd] wipes. Moving that work here is a follow-up; until then do not rely on
 *    the cancel below to stop any existing job.
 *  - **[onEnd] hooks** — the per-account caches that must be wiped on logout, run in
 *    registration order. This replaces the hand-maintained list in `AppGraph` plus the
 *    `bindLogoutClear` collectors scattered across holders: every session-scoped state
 *    holder registers here once, next to where it is constructed, so "added a cache,
 *    forgot the logout clear" is visible in review at the construction site.
 *
 * A failing hook is logged and the rest still run — a partial wipe beats an aborted one.
 * Cancellation is propagated (the collecting scope is going away).
 *
 * Deliberately NOT a per-session object graph: repositories stay process singletons
 * reached through `AppGraph`, so the UI keeps its direct references. Moving holders'
 * state onto a per-session object is the follow-up this enables.
 */
class AccountSession(private val parent: CoroutineScope) {
    private val hooks = CopyOnWriteArrayList<Pair<String, suspend () -> Unit>>()
    private val scopeRef = AtomicReference(newScope())

    /** Scope of the current session; replaced (old one cancelled) by [end]. */
    val scope: CoroutineScope get() = scopeRef.get()

    /** Register [hook] to run when the session ends. Hooks run in registration order. */
    fun onEnd(name: String, hook: suspend () -> Unit) {
        hooks += name to hook
    }

    /**
     * End the session on every [loggedOut] emission. Call once at graph build. [barrier] is
     * completed once the hooks finished (see [LogoutBarrier]) — also when one failed, so a
     * broken hook can't hold the next sign-in.
     */
    fun bind(loggedOut: SharedFlow<Unit>, barrier: LogoutBarrier? = null) {
        parent.launch {
            loggedOut.collect {
                val upTo = barrier?.latestRequest() ?: 0L
                try {
                    end()
                } finally {
                    barrier?.complete(upTo)
                }
            }
        }
    }

    /** Cancel in-flight session work, then run every [onEnd] hook. */
    suspend fun end() {
        scopeRef.getAndSet(newScope()).cancel()
        for ((name, hook) in hooks) {
            runCatching { hook() }.warnUnlessCancelled(TAG, "session end: $name")
        }
    }

    private fun newScope(): CoroutineScope =
        CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))

    private companion object {
        const val TAG = "AccountSession"
    }
}
