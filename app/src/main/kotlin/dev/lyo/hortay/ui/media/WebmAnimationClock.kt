package dev.lyo.hortay.ui.media

import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameMillis
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest

/** Finest clock step (ms): one 60 Hz frame. A 120 Hz panel gains nothing from a WebM clip — the
 *  clips Telegram ships top out at 60 fps — so the clock never invalidates draws faster than this. */
internal const val WEBM_MIN_STEP_MS = 16

/** Coarsest clock step (ms). Bounds the phase error of a slow clip (≤ 10 fps) sharing the clock. */
internal const val WEBM_MAX_STEP_MS = 100

/** Step for an [acquire] that doesn't know its clip's frame rate: 30 fps. */
internal const val WEBM_DEFAULT_STEP_MS = 33

/** Wake this long before the next step boundary, then pick the boundary up on a real frame. */
private const val WAKE_AHEAD_MS = 12L

/** The clock step one clip needs: its shortest positive frame delay, clamped to
 *  [[WEBM_MIN_STEP_MS], [WEBM_MAX_STEP_MS]]. Null for a clip with nothing to animate. */
internal fun webmClockStepMs(delaysMs: IntArray): Int? {
    if (delaysMs.size <= 1) return null
    var min = Int.MAX_VALUE
    for (d in delaysMs) if (d in 1 until min) min = d
    if (min == Int.MAX_VALUE) return null
    return min.coerceIn(WEBM_MIN_STEP_MS, WEBM_MAX_STEP_MS)
}

/** Frame time [frameMs] snapped down to a multiple of [stepMs]. */
internal fun quantizeFrameTime(frameMs: Long, stepMs: Int): Long = frameMs - Math.floorMod(frameMs, stepMs.toLong())

/** One time source shared by every on-screen WebM animation. Composables read [nowMs] in their draw
 *  phase and compute their own frame via DecodedWebm.frameAt; a single frame loop drives them all,
 *  so N inline emoji cost N cheap draws off one clock — not N players. Mount once high in the tree:
 *  `LaunchedEffect(clock) { clock.run() }`. The loop only ticks while at least one animating
 *  composable holds a [acquire]d subscription, so an idle session costs no frame callbacks.
 *
 *  [nowMs] moves in steps of the finest frame duration among the acquired clips (see
 *  [webmClockStepMs]), not every vsync: writing it on every frame redrew every composed WebM at
 *  90/120 Hz while the clips themselves change at 25–60 fps. Between steps the loop sleeps until
 *  just before the next boundary instead of polling frames. Each clip keeps its own origin, so its
 *  frame boundaries need not align with the clock's — a frame change lands at most one step late,
 *  and since the step never exceeds the shortest frame of any acquired clip, no frame is skipped. */
class WebmAnimationClock {
    private val _nowMs = mutableLongStateOf(0L)
    val nowMs: Long get() = _nowMs.longValue

    /** Active subscriptions per requested step. Guarded by itself; acquire/release come from
     *  composition effects but nothing here assumes the main thread. */
    private val stepCounts = HashMap<Int, Int>()

    /** The step the loop runs at — the finest requested — or 0 when nobody animates. */
    private val activeStep = MutableStateFlow(0)

    fun acquire(stepMs: Int = WEBM_DEFAULT_STEP_MS) {
        val step = stepMs.coerceIn(WEBM_MIN_STEP_MS, WEBM_MAX_STEP_MS)
        synchronized(stepCounts) {
            stepCounts[step] = (stepCounts[step] ?: 0) + 1
            activeStep.value = stepCounts.keys.min()
        }
    }

    fun release(stepMs: Int = WEBM_DEFAULT_STEP_MS) {
        val step = stepMs.coerceIn(WEBM_MIN_STEP_MS, WEBM_MAX_STEP_MS)
        synchronized(stepCounts) {
            val left = (stepCounts[step] ?: return) - 1
            if (left <= 0) stepCounts.remove(step) else stepCounts[step] = left
            activeStep.value = stepCounts.keys.minOrNull() ?: 0
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun run() {
        activeStep.collectLatest { step ->
            if (step <= 0) return@collectLatest
            while (true) {
                val frameMs = withFrameMillis { it }
                val q = quantizeFrameTime(frameMs, step)
                if (q != _nowMs.longValue) _nowMs.longValue = q
                val untilNext = q + step - frameMs
                if (untilNext > WAKE_AHEAD_MS) delay(untilNext - WAKE_AHEAD_MS)
            }
        }
    }
}

val LocalWebmClock = staticCompositionLocalOf { WebmAnimationClock() }
