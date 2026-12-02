package dev.lyo.hortay.data

import dev.lyo.hortay.data.archive.ArchiveSweep
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs [TdClient.maybeOptimizeStorage] only after the post-auth storm window has settled
 * (`StartupCoordinator.Phase.Active`) AND the user is foregrounded, and [ArchiveSweep.run]
 * on every foreground entry once that window settled or [ARCHIVE_SWEEP_FALLBACK_MS] passed.
 *
 * Why this is its own component, not a few lines in [TdLifecycleBridge]:
 *   - `maybeOptimizeStorage` is non-interactive housekeeping. Running it
 *     during `goOnline()` (the previous shape) put a `GetStorageStatisticsFast`
 *     JNI hop + a potential file-table walk on TDLib's RPC queue alongside
 *     the cold-start `LoadChats(ChatListMain)` burst. The probe is cheap,
 *     but it still competes with the very work the user is waiting on.
 *   - `StartupCoordinator` already owns the "first storm has drained" signal.
 *     This wire-up is what that signal is for: speculative work gated behind
 *     [StartupCoordinator.Phase.Active].
 *
 * Trigger semantics: edge-triggered when (active && foreground) flips to true.
 * The optimiser itself is idempotent (skips when within the 24h timer AND
 * under the 80%-of-cap threshold), so re-firing on every transition is fine.
 *
 * The archive sweep is NOT gated on `Active` alone: `Active` follows `AuthStage.Ready`, which
 * guest mode never reaches, yet guest mode captures into the archive too — gated on `Active`,
 * a guest reader's retention period and record cap were never applied. It still waits for
 * `Active` when that comes (TDLib mode, off the cold-start critical path), and otherwise
 * runs [ARCHIVE_SWEEP_FALLBACK_MS] into the foreground stay. Leaving the foreground cancels
 * the wait.
 *
 * [archiveSweep] is nullable so existing test constructors that omit it
 * continue to compile without changes.
 */
class StorageOptimizer(
    private val td: TdClient,
    startupPhase: StateFlow<StartupCoordinator.Phase>,
    foreground: StateFlow<Boolean>,
    scope: CoroutineScope,
    private val archiveSweep: ArchiveSweep? = null,
) {
    init {
        combine(startupPhase, foreground) { phase, fg ->
            phase == StartupCoordinator.Phase.Active && fg
        }
            .distinctUntilChanged()
            .filter { it }
            .onEach { td.maybeOptimizeStorage() }
            .launchIn(scope)

        val sweep = archiveSweep
        if (sweep != null) {
            scope.launch {
                foreground.collectLatest { fg ->
                    if (!fg) return@collectLatest
                    withTimeoutOrNull(ARCHIVE_SWEEP_FALLBACK_MS) {
                        startupPhase.first { it == StartupCoordinator.Phase.Active }
                    }
                    suspendRunCatching { sweep.run() }.warnUnlessCancelled(TAG, "archiveSweep")
                }
            }
        }
    }

    private companion object {
        const val TAG = "StorageOptimizer"

        /** Foreground time after which the archive sweep runs without waiting for `Active`. */
        const val ARCHIVE_SWEEP_FALLBACK_MS = 60_000L
    }
}
