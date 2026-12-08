package dev.lyo.hortay.ui.timeline

import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.ui.util.rememberReducedMotion
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

/**
 * Drag state of the feed's tab swipe, shared by the content ([FeedTabSwipe]) and the tab
 * strip ([FoldersBar]'s underline follows [fraction] in the draw phase, no recomposition).
 *
 * Visual only: the feed stays ONE list filtered by the selected tab (no pager, no second list
 * mounted). While a finger drags, the live content follows it and the neighbour tab is drawn
 * beside it from the last picture taken of it ([snapshots]), or a skeleton when it was never
 * shown this session. A committed swipe slides the picture in, switches the tab, and swaps the
 * picture for the live list once that list has drawn — off screen, so the swap is invisible.
 */
@Stable
class FeedTabSwipeState internal constructor() {
    /** Horizontal translation of the live content, physical px. */
    internal var offsetPx by mutableFloatStateOf(0f)
    internal var widthPx by mutableFloatStateOf(0f)

    /** +1 when the next tab sits to the right of the screen (LTR), -1 in RTL. */
    internal var nextSide by mutableFloatStateOf(1f)

    /** True from a committed release until the live content replaced the picture. */
    var committing by mutableStateOf(false)
        internal set

    /**
     * Keeps the last drawn frame on screen instead of the live content. Set while a newly
     * selected tab lands on its unread boundary (one or two layout passes), so the switch
     * shows the previous frame for those milliseconds instead of a skeleton flash. Has no
     * effect before anything was drawn (cold start keeps its skeleton).
     */
    var holdFrame by mutableStateOf(false)

    /** True once the content was drawn at least once into [layer]. */
    internal var hasFrame = false

    /** The neighbour drawn while committing; null image = skeleton. */
    internal var pinned by mutableStateOf<Pinned?>(null)

    /** Last picture of each tab, taken when the reader left it or started a swipe from it. */
    internal val snapshots = LinkedHashMap<Any, ImageBitmap>()
    internal var layer: GraphicsLayer? = null

    /**
     * Progress toward a neighbour tab: 0 at rest, toward +1 for the next tab, toward -1 for
     * the previous one.
     */
    val fraction: Float
        get() {
            val w = widthPx
            if (w <= 0f || committing) return 0f
            return (-offsetPx * nextSide / w).coerceIn(-1f, 1f)
        }

    /** Pictures [key]'s tab as it is on screen now (call before leaving it). */
    suspend fun capture(key: Any) {
        val l = layer ?: return
        if (l.size.width <= 0 || l.size.height <= 0) return
        val image = runCatching { l.toImageBitmap() }.getOrNull() ?: return
        snapshots.remove(key)
        snapshots[key] = image
        while (snapshots.size > MAX_SNAPSHOTS) snapshots.remove(snapshots.keys.first())
    }

    /** Drops every picture (background, logout, memory). */
    fun clearSnapshots() = snapshots.clear()

    internal data class Pinned(val image: ImageBitmap?, val towardNext: Boolean)

    private companion object {
        /** Full-screen pictures are a few MB each: the tabs around the current one suffice. */
        const val MAX_SNAPSHOTS = 4
    }
}

@Composable
fun rememberFeedTabSwipeState(): FeedTabSwipeState = remember { FeedTabSwipeState() }

/**
 * Lets a horizontal drag over [content] move to the previous / next feed tab, the screen
 * following the finger like Telegram's folder pages. Children win: a horizontal gesture
 * something inside claims first (an album's pager, a scrolling reaction row, a List row's
 * swipe action) never reaches this; a vertical scroll never turns into a tab swipe.
 *
 * Commits past a third of the width or on a fling toward the neighbour; at the first and
 * last tab the content only stretches a little and springs back. Under reduced motion a
 * committed swipe switches without the slide.
 *
 * [currentKey] / [previousKey] / [nextKey] name the tabs ([FilterScope]s); a null neighbour
 * means there is none on that side. [onSwitch] (true = next) selects the neighbour.
 */
@Composable
fun FeedTabSwipe(
    state: FeedTabSwipeState,
    enabled: Boolean,
    currentKey: Any,
    previousKey: Any?,
    nextKey: Any?,
    onSwitch: (toNext: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val reducedMotion = rememberReducedMotion()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    state.nextSide = if (rtl) -1f else 1f
    val flingPx = with(LocalDensity.current) { FLING_VELOCITY.toPx() }
    val spec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val layer = rememberGraphicsLayer()
    state.layer = layer
    val keys by rememberUpdatedState(Triple(currentKey, previousKey, nextKey))
    val switch by rememberUpdatedState(onSwitch)

    fun settle(towardNext: Boolean?, velocity: Float) {
        scope.launch {
            if (towardNext == null) {
                animate(state.offsetPx, 0f, velocity, spec) { v, _ -> state.offsetPx = v }
                return@launch
            }
            val neighbourKey = if (towardNext) keys.third else keys.second
            state.pinned = FeedTabSwipeState.Pinned(neighbourKey?.let { state.snapshots[it] }, towardNext)
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            val end = -state.nextSide * state.widthPx * (if (towardNext) 1f else -1f)
            if (!reducedMotion) {
                animate(state.offsetPx, end, velocity, spec) { v, _ -> state.offsetPx = v }
            }
            state.offsetPx = end
            state.committing = true
            switch(towardNext)
            // The live content now composes the new tab off screen; two frames later it has
            // drawn, and it takes the picture's place in one frame.
            repeat(2) { withFrameNanos { } }
            state.offsetPx = 0f
            state.pinned = null
            state.committing = false
        }
    }

    Box(
        modifier = modifier
            .onSizeChanged { state.widthPx = it.width.toFloat() }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (state.committing) return@awaitEachGesture
                    var overSlop = 0f
                    val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                        change.consume()
                        overSlop = over
                    } ?: return@awaitEachGesture
                    val start = keys.first
                    scope.launch { state.capture(start) }
                    val tracker = VelocityTracker()
                    tracker.addPointerInputChange(drag)
                    var raw = state.offsetPx + overSlop
                    fun apply() {
                        val towardNext = -raw * state.nextSide > 0f
                        val hasNeighbour = if (towardNext) keys.third != null else keys.second != null
                        state.offsetPx = if (hasNeighbour) {
                            raw.coerceIn(-state.widthPx, state.widthPx)
                        } else {
                            // No tab that way: a short rubber band, a quarter of the drag.
                            (raw * EDGE_RESISTANCE).coerceIn(-state.widthPx * EDGE_MAX, state.widthPx * EDGE_MAX)
                        }
                    }
                    apply()
                    val completed = horizontalDrag(drag.id) { change ->
                        raw += change.positionChange().x
                        tracker.addPointerInputChange(change)
                        change.consume()
                        apply()
                    }
                    val velocity = if (completed) tracker.calculateVelocity().x else 0f
                    val offset = state.offsetPx
                    val towardNext = -offset * state.nextSide > 0f
                    val hasNeighbour = if (towardNext) keys.third != null else keys.second != null
                    val far = abs(offset) > state.widthPx * COMMIT_FRACTION
                    val flung = abs(velocity) > flingPx && sign(velocity) == sign(offset)
                    settle(if (completed && hasNeighbour && (far || flung)) towardNext else null, velocity)
                }
            },
    ) {
        // The neighbour: its picture (or a skeleton) one screen width beside the content.
        val pinned = state.pinned
        val dragging = state.offsetPx != 0f
        if (dragging || pinned != null) {
            val towardNext = pinned?.towardNext ?: (-state.offsetPx * state.nextSide > 0f)
            val image = if (pinned != null) {
                pinned.image
            } else {
                (if (towardNext) nextKey else previousKey)?.let { state.snapshots[it] }
            }
            val hasNeighbour = pinned != null || (if (towardNext) nextKey != null else previousKey != null)
            if (hasNeighbour) {
                val side = if (towardNext) state.nextSide else -state.nextSide
                if (image != null) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .drawBehind {
                                drawImage(image, topLeft = Offset(state.offsetPx + side * size.width, 0f))
                            },
                    )
                } else {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { translationX = state.offsetPx + side * size.width },
                    ) {
                        SkeletonFeed(modifier = Modifier.fillMaxSize())
                    }
                }
            }
        }
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { translationX = state.offsetPx }
                .drawWithContent {
                    if (!(state.holdFrame && state.hasFrame)) {
                        layer.record { this@drawWithContent.drawContent() }
                        state.hasFrame = true
                    }
                    drawLayer(layer)
                },
        ) {
            content()
        }
    }
}

private const val COMMIT_FRACTION = 0.33f
private const val EDGE_RESISTANCE = 0.25f
private const val EDGE_MAX = 0.12f
private val FLING_VELOCITY = 600.dp
