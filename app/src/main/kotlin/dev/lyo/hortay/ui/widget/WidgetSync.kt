package dev.lyo.hortay.ui.widget

import android.content.Context
import android.os.SystemClock
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.updateAll
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.warnUnlessCancelled
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Pushes the feed's unread total and newest headlines to the home-screen widget.
 *
 * The widget does no work of its own — no periodic update, no request, no worker — so this
 * class is its only data source, and it only ever forwards what the app already holds:
 *
 *  - **Foreground:** every distinct snapshot is pushed, at most once per
 *    [PUSH_INTERVAL_MS] (30 s). A burst of feed updates collapses into the newest snapshot
 *    at the end of the window (`collectLatest` drops the intermediate ones).
 *  - **Leaving the foreground** (`ProcessLifecycleOwner` dropping below STARTED, i.e.
 *    ON_STOP): one immediate flush of the latest snapshot, so the home screen the reader
 *    returns to is current.
 *  - **Background:** nothing. Posts TDLib delivers while the app is in the background reach
 *    the widget at the next foreground stay, never through a background write.
 *  - **No widget placed:** nothing is written; the snapshot stays in memory until a widget
 *    exists at the next push opportunity.
 *
 * A cold start's first emissions come from an empty pool; an empty snapshot is not pushed
 * until a non-empty one has been in this run, so the widget keeps the last good rows
 * through startup instead of blanking for a throttle window. [clear] is the explicit wipe.
 *
 * One instance per process (AppGraph). [start] is re-entrant: a new call cancels the
 * previous run, which lets it live in the account session's scope and restart per sign-in.
 * Guest mode starts it too, over the `web.db` feed ([guestUnread], [WidgetLinkStyle.Guest]),
 * for as long as guest mode is active without a signed-in account.
 */
class WidgetSync(context: Context) {
    private val appContext = context.applicationContext
    private val store = WidgetSnapshotStore(appContext)
    private val widget = UnreadWidget()
    private val writeLock = Mutex()

    @Volatile private var job: Job? = null

    /** Last snapshot actually written; guarded by [writeLock]. */
    private var lastWritten: WidgetSnapshot? = null

    /** `elapsedRealtime` of the last write; guarded by [writeLock]. */
    private var lastWriteAt = 0L

    /**
     * Start pushing. [posts] is the merged feed pool (newest first or not — the newest rows
     * are picked here), [unread] the feed's unread total (see [feedUnread]), [style] how row
     * links are spelled for the current mode. Runs until [scope] is cancelled or [start] is
     * called again.
     */
    fun start(
        scope: CoroutineScope,
        posts: Flow<List<TimelinePost>>,
        unread: Flow<Int>,
        style: WidgetLinkStyle = WidgetLinkStyle.TdLib,
    ) {
        job?.cancel()
        job = scope.launch {
            val latest = MutableStateFlow<WidgetSnapshot?>(null)
            var sawRows = false
            launch {
                combine(posts, unread) { p, u -> buildWidgetSnapshot(p, u, style) }
                    .distinctUntilChanged()
                    .flowOn(Dispatchers.Default)
                    .collect { snapshot ->
                        if (snapshot.rows.isNotEmpty()) sawRows = true
                        if (sawRows) latest.value = snapshot
                    }
            }
            val foreground = ProcessLifecycleOwner.get().lifecycle.currentStateFlow
                .map { it.isAtLeast(Lifecycle.State.STARTED) }
                .distinctUntilChanged()
            foreground.collectLatest { inForeground ->
                if (inForeground) {
                    latest.filterNotNull().collectLatest { snapshot ->
                        val wait = PUSH_INTERVAL_MS - (SystemClock.elapsedRealtime() - lastWriteAtSnapshot())
                        if (wait > 0L) delay(wait)
                        push(snapshot)
                    }
                } else {
                    latest.value?.let { push(it) }
                }
            }
        }
    }

    /**
     * Logout wipe: stops the current run, deletes the stored snapshot and redraws every
     * placed widget in its signed-out state ("open Hortay").
     */
    suspend fun clear() {
        job?.cancel()
        job = null
        writeLock.withLock {
            runCatching { store.clear() }.warnUnlessCancelled(TAG, "clear")
            lastWritten = null
            lastWriteAt = 0L
        }
        redraw()
    }

    private suspend fun lastWriteAtSnapshot(): Long = writeLock.withLock { lastWriteAt }

    private suspend fun push(snapshot: WidgetSnapshot) {
        val wrote = writeLock.withLock {
            currentCoroutineContext().ensureActive()
            if (snapshot == lastWritten || !hasWidgets()) return@withLock false
            val ok = runCatching { store.write(snapshot) }.warnUnlessCancelled(TAG, "write").isSuccess
            if (ok) {
                lastWritten = snapshot
                lastWriteAt = SystemClock.elapsedRealtime()
            }
            ok
        }
        if (wrote) redraw()
    }

    private suspend fun hasWidgets(): Boolean =
        runCatching {
            GlanceAppWidgetManager(appContext).getGlanceIds(UnreadWidget::class.java).isNotEmpty()
        }.warnUnlessCancelled(TAG, "getGlanceIds").getOrDefault(false)

    private suspend fun redraw() {
        withContext(Dispatchers.Default) {
            runCatching { widget.updateAll(appContext) }.warnUnlessCancelled(TAG, "updateAll")
        }
    }

    companion object {
        private const val TAG = "WidgetSync"

        /** Minimum spacing between two writes while the app is in the foreground. */
        const val PUSH_INTERVAL_MS: Long = 30_000L

        /**
         * The feed's unread total for [start]'s `unread`, from flows the app already has:
         * the feed pool, TDLib's per-chat unread counts, the read cursors and the ids of
         * channels read without joining. Recomputed off the main thread; equal totals are
         * dropped so cursor advances that don't change the count cost nothing downstream.
         */
        fun feedUnread(
            posts: Flow<List<TimelinePost>>,
            unreadCounts: Flow<Map<Long, Int>>,
            readCursors: Flow<Map<Long, Long>>,
            followedIds: Flow<Set<Long>>,
        ): Flow<Int> =
            combine(posts, unreadCounts, readCursors, followedIds) { p, counts, cursors, followed ->
                feedUnreadTotal(p, counts, cursors, followed)
            }
                .flowOn(Dispatchers.Default)
                .distinctUntilChanged()

        /**
         * Guest mode's unread total for [start]: the guest feed pool against its local read
         * cursors ([guestFeedUnreadTotal]). Same threading and de-duplication as [feedUnread].
         */
        fun guestUnread(
            posts: Flow<List<TimelinePost>>,
            readCursors: Flow<Map<Long, Long>>,
        ): Flow<Int> =
            combine(posts, readCursors) { p, cursors -> guestFeedUnreadTotal(p, cursors) }
                .flowOn(Dispatchers.Default)
                .distinctUntilChanged()
    }
}
