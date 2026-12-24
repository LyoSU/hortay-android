package dev.lyo.hortay.ui.main

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Twitter / Instagram floating-bar pattern, extracted from the two screens
 * (Timeline + Comments) that previously kept identical 30-LOC copies of the
 * same [NestedScrollConnection] body.
 *
 * Behaviour, as documented at the original call site in TimelineScreen:
 * every pixel of upward content scroll moves the bar one pixel further out
 * of view (down to `-topBarFullHeightPx`); every pixel of downward scroll
 * moves it back (enter-always — it reappears the instant you reverse, not only
 * at the top of the list). The bar's measured height is shrunk in
 * lockstep via [Modifier.layout] in the caller — same scroll delta drives
 * both the visual offset AND Scaffold's body padding, so they never desync
 * (which is what made the canonical M3 [exitUntilCollapsedScrollBehavior]
 * jolt during transitions).
 *
 * The `enabled` lambda is read live via [rememberUpdatedState] so a caller
 * that toggles it (Timeline does — the bar stays pinned during channel
 * filter / search-inside-filter tool stages) doesn't have to re-allocate
 * the connection.
 *
 * [consumeScroll] picks between the two ways a caller reclaims the space the
 * bar vacates, and it is load-bearing:
 *  - `true` (default — Comments / Channel): the bar lives in a height-shrinking
 *    layout slot, so the body padding contracts by the SAME scroll delta that
 *    moves the bar. The connection MUST consume that delta, otherwise the body
 *    would travel twice (once from the padding shrink, once from the list
 *    scrolling). The cost is the "enter-always" feel — while the bar collapses,
 *    the list is frozen and ALL motion comes from the shrinking header.
 *  - `false` (main feed): the bar is an OVERLAY over a list whose top
 *    `contentPadding` is a CONSTANT (the bar's full height) that scrolls off
 *    with the content. Nothing in the layout moves when the bar slides, so the
 *    connection consumes NOTHING — the list scrolls 1:1 with the finger and the
 *    bar glides away in parallel, with no "spend effort to close the bar first"
 *    braking. This is why the feed (tall header → long braking zone) needs it
 *    while the short Comments / Channel bars stay on the consuming variant.
 */
class FloatingTopBarBehavior internal constructor(
    val fullHeightPx: MutableFloatState,
    val offsetPx: MutableFloatState,
    val nestedScroll: NestedScrollConnection,
    private val settle: BarSettle,
) {
    /**
     * Slides a hidden bar back in, for a jump the reader didn't scroll to: a programmatic
     * scroll never passes through [nestedScroll], so the bar would stay hidden over the
     * list's top padding and leave an empty strip there. A no-op when the bar is out; a new
     * grab cancels it like the end-of-gesture snap.
     */
    fun reveal() = settle.to(0f)
}

/**
 * The bar's one settle animation, shared by the end-of-gesture snap and
 * [FloatingTopBarBehavior.reveal], so a new one replaces the one in flight and [cancel] stops
 * either. Runs on the composition [scope], not the nested-scroll dispatch, so a new grab can
 * cancel it.
 */
internal class BarSettle(
    private val scope: CoroutineScope,
    private val offsetPx: MutableFloatState,
    private val spec: AnimationSpec<Float>,
) {
    private var job: Job? = null

    fun cancel() {
        job?.cancel()
    }

    fun to(target: Float) {
        job?.cancel()
        val current = offsetPx.floatValue
        if (current == target) return
        job = scope.launch {
            animate(current, target, animationSpec = spec) { value, _ -> offsetPx.floatValue = value }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun rememberFloatingTopBarBehavior(
    enabled: () -> Boolean = { true },
    consumeScroll: Boolean = true,
): FloatingTopBarBehavior {
    val fullHeightPx = remember { mutableFloatStateOf(0f) }
    val offsetPx = remember { mutableFloatStateOf(0f) }
    val enabledState = rememberUpdatedState(enabled)
    // Settle animation: at the end of a gesture the bar snaps to fully open or fully closed so it
    // never rests half-hidden ([BarSettle]); rides MotionScheme so the snap matches the app's
    // motion language.
    val scope = rememberCoroutineScope()
    val settleSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val settle = remember(offsetPx, scope, settleSpec) { BarSettle(scope, offsetPx, settleSpec) }
    val nestedScroll = remember(fullHeightPx, offsetPx, settle, consumeScroll) {
        object : NestedScrollConnection {
            // enter-always hide/reveal driven entirely in onPreScroll, symmetric in both
            // directions: scroll the content up (finger up, `available.y < 0`) and the bar slides
            // out one pixel per pixel; scroll down (finger down, `available.y > 0`) and it slides
            // straight back — so the brand bar reappears the instant you reverse, instead of only
            // at the very top of the list. (The previous split — hide in onPreScroll, reveal only
            // in onPostScroll — meant the bar revealed solely when the list could no longer consume
            // the downward scroll, i.e. at the top edge, so mid-list it stayed hidden and read as
            // "appears at unpredictable times".)
            //
            // `available.y` is a raw screen-space pointer delta — `reverseLayout` does NOT transform
            // it, so the same sign rule holds in both feed orders (an earlier reverse-aware `dir`
            // factor inverted this and was reverted). When [consumeScroll] is true the bar only
            // consumes scroll while it is actually moving (the `next == previous` guard returns Zero
            // once fully open/closed), so it never steals scroll from a list already at rest against
            // the bar. When false it consumes nothing at all — the offset still tracks the gesture so
            // the bar slides, but the list keeps the full delta (overlay model — see the class KDoc).
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (!enabledState.value()) return Offset.Zero
                // The finger always wins over an in-flight snap.
                settle.cancel()
                val limit = -fullHeightPx.floatValue
                if (limit == 0f) return Offset.Zero
                val previous = offsetPx.floatValue
                val next = (previous + available.y).coerceIn(limit, 0f)
                if (next == previous) return Offset.Zero
                offsetPx.floatValue = next
                return if (consumeScroll) Offset(0f, next - previous) else Offset.Zero
            }

            // Gesture end (drag release always flings, even at ~0 velocity): snap the bar to the
            // nearer edge so it never lingers partly hidden. Past the half-way point → close, else
            // → open. A no-op when already settled (target == current), so it costs nothing for the
            // common mid-list fling where the bar is already fully open or fully closed.
            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                val full = fullHeightPx.floatValue
                if (full > 0f) {
                    val current = offsetPx.floatValue
                    settle.to(if (current <= -full / 2f) -full else 0f)
                }
                return Velocity.Zero
            }
        }
    }
    return remember(fullHeightPx, offsetPx, nestedScroll, settle) {
        FloatingTopBarBehavior(fullHeightPx, offsetPx, nestedScroll, settle)
    }
}
