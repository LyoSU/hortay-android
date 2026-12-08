package dev.lyo.hortay.data.embed

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Paces the engine's batches so a long catch-up doesn't keep all big cores busy for minutes.
 * The first [burstMs] of compute in a stretch of work run back to back — a fresh pass, and the
 * newest posts of a catch-up, get their vectors at full speed. Past that, each batch waits as
 * long as the previous batch took (half duty), so the phone sheds the heat as it goes. A gap of
 * [coolGapMs] without a batch ends the stretch.
 *
 * Why here and not a per-pass cap: the feed's pass and the digest's both embed, and a new pass
 * starts 1.5 s after any change to the pool — capping each pass left no pause at all, and two
 * passes each pacing themselves would fill each other's rests. One pacer per engine instance
 * runs every batch, rest included, under one lock. (Dec 2026, BGE-M3 on a Galaxy after a night
 * closed: 510 posts, 2.5 min of six cores at full load, skin 40 °C, the batches slowing from
 * 100 to 370 ms a post as the CPU throttled.)
 *
 * [now] is a monotonic clock in milliseconds. [onRest] is told once per stretch when pacing
 * starts, with the compute spent so far (debug log).
 */
internal class EmbedPacer(
    private val now: () -> Long,
    private val burstMs: Long = BURST_MS,
    private val coolGapMs: Long = COOL_GAP_MS,
    private val onRest: (busyMs: Long) -> Unit = {},
) {
    private val lock = Mutex()
    private var busyMs = 0L
    private var lastBatchMs = 0L
    private var lastEndMs: Long? = null
    private var resting = false

    suspend fun <T> paced(batch: suspend () -> T): T = lock.withLock {
        val end = lastEndMs
        if (end == null || now() - end >= coolGapMs) {
            busyMs = 0
            resting = false
        }
        if (busyMs >= burstMs && lastBatchMs > 0) {
            if (!resting) {
                resting = true
                onRest(busyMs)
            }
            delay(lastBatchMs)
        }
        val started = now()
        try {
            batch()
        } finally {
            val finished = now()
            lastBatchMs = finished - started
            busyMs += lastBatchMs
            lastEndMs = finished
        }
    }

    companion object {
        /** Compute at full speed before pacing: ~160 posts at BGE-M3's ~280 ms a post. */
        const val BURST_MS = 45_000L

        /** Idle this long and the next batch starts a new stretch at full speed. */
        const val COOL_GAP_MS = 30_000L
    }
}
