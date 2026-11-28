package dev.lyo.hortay.ui.media

import androidx.compose.runtime.Immutable
import kotlin.math.abs

/**
 * Pure geometry of the floating round ([FloatingVideoNote]): where it may sit, which corner a
 * release snaps it to, and when a release throws it off the screen. Every coordinate is the
 * bubble's top-left in PHYSICAL pixels of the host (x grows to the right in every layout
 * direction); [FloatRest] is logical (start / end side), so a remembered rest keeps its
 * meaning when the layout direction flips.
 */

/**
 * Where the floating round rests: against the [end] or start side, at [yFraction] of the
 * resting area's height (0 = top). Logical, so it keeps its meaning across a layout-direction
 * flip and a rotation.
 */
@Immutable
internal data class FloatRest(val end: Boolean, val yFraction: Float)

/** A bubble position (top-left, physical px). */
@Immutable
internal data class FloatPos(val x: Float, val y: Float)

/**
 * The resting rectangle of the bubble's top-left corner: [minX]..[maxX] × [minY]..[maxY],
 * already inset by the safe area and the margin. Never inverted (see [floatArea]).
 */
@Immutable
internal data class FloatArea(val minX: Float, val minY: Float, val maxX: Float, val maxY: Float) {
    val centerX: Float get() = (minX + maxX) / 2f
    val centerY: Float get() = (minY + maxY) / 2f
}

/** What a released drag does. */
internal sealed interface FloatRelease {
    /** Settle against the [end] (or start) side at top-left [y]. */
    data class Snap(val end: Boolean, val y: Float) : FloatRelease

    /** Leave the screen on the right ([toRight]) or left edge — stops playback. */
    data class Dismiss(val toRight: Boolean) : FloatRelease
}

/**
 * The resting area for a bubble of [size] px in a [width] × [height] px host, with the
 * physical safe-area insets [left] / [top] / [right] / [bottom] (status / navigation bars,
 * IME, the app bar, the bottom tab bar) and a [margin] on every side. A host too small for
 * the bubble collapses the area to its minimum edge instead of inverting it.
 */
internal fun floatArea(
    width: Float,
    height: Float,
    size: Float,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    margin: Float,
): FloatArea {
    val minX = left + margin
    val minY = top + margin
    val maxX = (width - right - margin - size).coerceAtLeast(minX)
    val maxY = (height - bottom - margin - size).coerceAtLeast(minY)
    return FloatArea(minX, minY, maxX, maxY)
}

/** Top-left of the bubble resting at [rest]; "end" is the right side in LTR, the left in RTL. */
internal fun restPosition(rest: FloatRest, area: FloatArea, rtl: Boolean): FloatPos = FloatPos(
    x = if (rest.end != rtl) area.maxX else area.minX,
    y = area.minY + (area.maxY - area.minY) * rest.yFraction.coerceIn(0f, 1f),
)

/** The [FloatRest] of a bubble settled against the [end] side at top-left [y]. */
internal fun restOf(end: Boolean, y: Float, area: FloatArea): FloatRest {
    val span = area.maxY - area.minY
    val fraction = if (span > 0f) ((y - area.minY) / span).coerceIn(0f, 1f) else 0f
    return FloatRest(end, fraction)
}

/**
 * A finger position clamped for dragging: vertically inside [area], horizontally up to one
 * bubble [size] past either edge, so the bubble can be pulled half-way off to dismiss it.
 */
internal fun clampDrag(x: Float, y: Float, area: FloatArea, size: Float): FloatPos = FloatPos(
    x = x.coerceIn(area.minX - size, area.maxX + size),
    y = y.coerceIn(area.minY, area.maxY),
)

/**
 * Where a drag released at ([x], [y]) with velocity ([velocityX], [velocityY]) px/s goes —
 * Telegram's round-video PiP: it settles against the nearest SIDE, keeping its height.
 *
 *  - Dismissed when it already sits more than half off a side, or when a mostly-horizontal
 *    fling faster than [flingVelocity] would carry it ([FLING_PROJECTION_S] ahead) a whole
 *    bubble past that side.
 *  - Otherwise a fast horizontal fling picks the side it points to (flinging across the
 *    screen switches sides); a slow release picks the side nearest the point projected along
 *    the velocity.
 *  - Vertically it goes to [decayedY] — where the vertical fling's decay would stop it —
 *    clamped to the area.
 */
internal fun releaseTarget(
    x: Float,
    y: Float,
    velocityX: Float,
    velocityY: Float,
    decayedY: Float,
    area: FloatArea,
    size: Float,
    rtl: Boolean,
    flingVelocity: Float,
): FloatRelease {
    val half = size * DISMISS_OVERHANG
    if (x < area.minX - half) return FloatRelease.Dismiss(toRight = false)
    if (x > area.maxX + half) return FloatRelease.Dismiss(toRight = true)
    val projectedX = x + velocityX * FLING_PROJECTION_S
    val horizontalFling = abs(velocityX) > flingVelocity && abs(velocityX) > abs(velocityY)
    val right = if (horizontalFling) {
        if (projectedX < area.minX - size) return FloatRelease.Dismiss(toRight = false)
        if (projectedX > area.maxX + size) return FloatRelease.Dismiss(toRight = true)
        velocityX > 0f
    } else {
        projectedX >= area.centerX
    }
    val settledY = if (decayedY.isNaN()) y else decayedY
    return FloatRelease.Snap(end = right != rtl, y = settledY.coerceIn(area.minY, area.maxY))
}

/** Off-screen x the bubble slides to when dismissed toward [toRight] in a [width] px host. */
internal fun dismissX(toRight: Boolean, width: Float, size: Float): Float =
    if (toRight) width + size else -2f * size

/** How far ahead (s) a release's horizontal velocity is projected. */
internal const val FLING_PROJECTION_S = 0.2f

/** A bubble dragged more than this fraction of its size past a side is dismissed on release. */
internal const val DISMISS_OVERHANG = 0.5f

/** The circle's top-left and scale (from its top-left corner) at one point of a flight. */
@Immutable
internal data class FlightFrame(val x: Float, val y: Float, val scale: Float)

/**
 * The circle [t] of the way between the feed bubble and its rest: at `t = 0` it covers the
 * bubble exactly (top-left [bubbleX], [bubbleY], diameter [bubbleSize]), at `t = 1` it rests at
 * [restX], [restY] at its own [size]. Scale is applied from the top-left corner.
 */
internal fun flightFrame(
    bubbleX: Float,
    bubbleY: Float,
    bubbleSize: Float,
    restX: Float,
    restY: Float,
    size: Float,
    t: Float,
): FlightFrame {
    val startScale = if (size > 0f) bubbleSize / size else 1f
    return FlightFrame(
        x = bubbleX + (restX - bubbleX) * t,
        y = bubbleY + (restY - bubbleY) * t,
        scale = startScale + (1f - startScale) * t,
    )
}
