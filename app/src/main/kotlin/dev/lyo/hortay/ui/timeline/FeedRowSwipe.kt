package dev.lyo.hortay.ui.timeline

import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.theme.HortayMotion
import dev.lyo.hortay.ui.util.rememberReducedMotion
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sign

/**
 * A compact feed row's two swipes. Swiping toward the END (right in LTR, left in RTL) marks
 * the post read ([onMarkRead]); toward the START saves or unsaves it ([onToggleSaved]). The
 * directions follow the layout direction, as the reading order does — the same convention as
 * Telegram's and mail clients' list swipes in Arabic and Persian.
 *
 * The row never leaves: past [swipeThreshold] a haptic tick says "armed", lifting the finger
 * runs the action, and the row springs back home in either case (quiet spatial spring; snaps
 * under reduced motion). That is the Channels tab's contract (`ChannelsScreen` swipe-to-hide,
 * which vetoes the dismiss), built here on a plain horizontal [draggable] instead of
 * `SwipeToDismissBox`: M3 1.5 deprecated the veto callback, and its replacement animates the
 * row off screen before it could be reset — a visible slide-out and snap-back per action.
 *
 * Horizontal only: the drag claims the pointer after the horizontal touch slop, so a vertical
 * fling keeps scrolling the list. The offset is read in the layer and draw phases only — a drag
 * frame never recomposes the row; the background composes while the row is off home and
 * recomposes once per threshold crossing.
 *
 * Accessibility: the swipe is invisible to screen readers, so callers expose both actions as
 * custom actions on the row's focusable node ([FeedRowA11y]).
 *
 * [onToggleSaved] null = end direction only: the row doesn't move toward the start (the
 * "Головне" story rows, whose one swipe marks the story read). [enabled] false = no swipe at
 * all (nothing left to mark).
 */
@Composable
internal fun FeedRowSwipe(
    saved: Boolean,
    onMarkRead: () -> Unit,
    onToggleSaved: (() -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val reducedMotion = rememberReducedMotion()
    val scope = rememberCoroutineScope()
    val currentMarkRead by rememberUpdatedState(onMarkRead)
    val currentToggleSaved by rememberUpdatedState(onToggleSaved)
    val maxThresholdPx = with(LocalDensity.current) { MAX_SWIPE_THRESHOLD.toPx() }

    // Logical offset: positive = toward the end edge, whatever the layout direction.
    val offset = remember { mutableFloatStateOf(0f) }
    // The finger's own travel, undamped; [offset] is this through [dampedSwipeOffset]. Plain
    // holder, not state: only the gesture reads it.
    val fingerTravel = remember { floatArrayOf(0f) }
    var widthPx by remember { mutableIntStateOf(0) }
    var armed by remember { mutableStateOf(false) }
    var settleJob by remember { mutableStateOf<Job?>(null) }
    val threshold = swipeThreshold(widthPx, maxThresholdPx)
    val revealing by remember { derivedStateOf { offset.floatValue != 0f } }
    val towardEnd by remember { derivedStateOf { offset.floatValue > 0f } }

    val dragState = rememberDraggableState { delta ->
        fingerTravel[0] += if (rtl) -delta else delta
        if (currentToggleSaved == null) fingerTravel[0] = maxOf(0f, fingerTravel[0])
        val next = dampedSwipeOffset(fingerTravel[0], threshold, widthPx * MAX_TRAVEL_FRACTION)
        offset.floatValue = next
        val nowArmed = threshold > 0f && abs(next) >= threshold
        if (nowArmed && !armed) haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
        armed = nowArmed
    }

    Box(modifier = modifier.onSizeChanged { widthPx = it.width }) {
        if (revealing) {
            SwipeBackground(
                towardEnd = towardEnd,
                saved = saved,
                armed = armed,
                modifier = Modifier.matchParentSize(),
            )
        }
        Box(
            modifier = Modifier
                .graphicsLayer {
                    val logical = offset.floatValue
                    translationX = if (rtl) -logical else logical
                }
                .draggable(
                    state = dragState,
                    enabled = enabled,
                    orientation = Orientation.Horizontal,
                    onDragStarted = {
                        settleJob?.cancel()
                        // Picks up an interrupted spring-back where it is. Exact below the
                        // threshold, where the damping is 1:1; past it the row eases in.
                        fingerTravel[0] = offset.floatValue
                    },
                    onDragStopped = {
                        val released = offset.floatValue
                        if (armed) {
                            if (released > 0f) currentMarkRead() else currentToggleSaved?.invoke()
                        }
                        armed = false
                        settleJob = scope.launch {
                            if (reducedMotion) {
                                offset.floatValue = 0f
                            } else {
                                animate(released, 0f, animationSpec = HortayMotion.quietSpatial()) { value, _ ->
                                    offset.floatValue = value
                                }
                            }
                        }
                    },
                ),
        ) {
            content()
        }
    }
}

/**
 * What the row reveals as it moves: toward the end, a "read" mark on the primary container at
 * the start edge; toward the start, a bookmark on the tertiary container at the end edge.
 * Icons only: the reveal is narrower than any label until the threshold, and a clipped
 * «Прочита…» read as a glitch — the snackbar after the action names what happened. Dimmed
 * until the swipe passes the threshold, so "armed" reads without a second cue.
 */
@Composable
private fun SwipeBackground(
    towardEnd: Boolean,
    saved: Boolean,
    armed: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val container = if (towardEnd) colors.primaryContainer else colors.tertiaryContainer
    val onContainer = if (towardEnd) colors.onPrimaryContainer else colors.onTertiaryContainer
    Row(
        modifier = modifier
            .background(container)
            .padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (towardEnd) Arrangement.Start else Arrangement.End,
    ) {
        Row(
            modifier = Modifier.alpha(if (armed) 1f else UNARMED_ALPHA),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol(
                name = if (towardEnd) "check_circle" else "bookmark",
                contentDescription = null,
                // Shows the state the post will be in: a filled mark for "save".
                filled = !towardEnd && !saved,
                tint = onContainer,
                size = 22.dp,
            )
        }
    }
}

/** The swipe distance that arms an action: a quarter of the row, at most [maxPx]. */
internal fun swipeThreshold(widthPx: Int, maxPx: Float): Float =
    if (widthPx <= 0) 0f else min(widthPx * THRESHOLD_FRACTION, maxPx)

/**
 * The row follows the finger 1:1 up to [threshold], then with [OVERSHOOT_RESISTANCE] — the
 * resistance says "that's enough" — and never past [maxTravel]. Sign-preserving.
 */
internal fun dampedSwipeOffset(raw: Float, threshold: Float, maxTravel: Float): Float {
    val magnitude = abs(raw)
    if (threshold <= 0f || magnitude <= threshold) return raw
    val damped = threshold + (magnitude - threshold) * OVERSHOOT_RESISTANCE
    return sign(raw) * min(damped, maxOf(maxTravel, threshold))
}

private const val THRESHOLD_FRACTION = 0.25f
private const val MAX_TRAVEL_FRACTION = 0.5f
private const val OVERSHOOT_RESISTANCE = 0.35f
private const val UNARMED_ALPHA = 0.55f
private val MAX_SWIPE_THRESHOLD = 112.dp
