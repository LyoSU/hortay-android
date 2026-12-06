package dev.lyo.hortay.ui.timeline

import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.SuspendingPointerInputModifierNode
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.data.FeedView
import dev.lyo.hortay.ui.components.labelRes
import kotlinx.coroutines.delay

/**
 * Pinch on a feed to switch its [FeedView]: pinching in ([FeedView.denser]) below
 * [DENSER_ZOOM], spreading out ([FeedView.sparser]) above [SPARSER_ZOOM]. One switch per
 * gesture — the gesture ends only when every finger is up, so a long pinch never walks
 * through all three views. At the end of the density order the gesture is answered with a
 * "reject" haptic and nothing changes.
 *
 * Runs on the Initial pass so it sees the fingers before the list does, but reacts ONLY
 * while two or more pointers are down and consumes nothing until its threshold is passed:
 * single-finger scrolling, flings and a row's horizontal swipe never go through it. Once the
 * gesture is decided, the movement of its pointers is consumed for the rest of the gesture,
 * so the list doesn't scroll under the switched rows. Zoom comes from pointer positions
 * ([calculateZoom]), which consumption by the list does not affect.
 *
 * A [Modifier.Node], not `pointerInput(keys)`: restarting a pointer handler mid-gesture on a
 * view change would forget the gesture was already decided and could switch twice.
 */
internal fun Modifier.feedPinchToSwitch(
    enabled: Boolean,
    current: FeedView,
    onSwitch: (FeedView) -> Unit,
): Modifier = this then FeedPinchElement(enabled, current, onSwitch)

private data class FeedPinchElement(
    val enabled: Boolean,
    val current: FeedView,
    val onSwitch: (FeedView) -> Unit,
) : ModifierNodeElement<FeedPinchNode>() {
    override fun create(): FeedPinchNode = FeedPinchNode(enabled, current, onSwitch)

    override fun update(node: FeedPinchNode) {
        node.enabled = enabled
        node.current = current
        node.onSwitch = onSwitch
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "feedPinchToSwitch"
        properties["enabled"] = enabled
        properties["current"] = current
    }
}

private class FeedPinchNode(
    var enabled: Boolean,
    var current: FeedView,
    var onSwitch: (FeedView) -> Unit,
) : DelegatingNode(), CompositionLocalConsumerModifierNode {

    init {
        delegate(SuspendingPointerInputModifierNode { detectPinch() })
    }

    private suspend fun PointerInputScope.detectPinch() {
        awaitPointerEventScope {
            var zoom = 1f
            var decided = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pressed = event.changes.count { it.pressed }
                when {
                    pressed == 0 -> {
                        zoom = 1f
                        decided = false
                    }
                    pressed < 2 || !enabled -> Unit
                    decided -> event.changes.forEach { if (it.positionChange() != Offset.Zero) it.consume() }
                    else -> {
                        zoom *= event.calculateZoom()
                        if (zoom <= DENSER_ZOOM || zoom >= SPARSER_ZOOM) {
                            decided = true
                            switchOnce(event, zoom)
                        }
                    }
                }
            }
        }
    }

    private fun switchOnce(event: PointerEvent, zoom: Float) {
        event.changes.forEach { it.consume() }
        val next = if (zoom <= DENSER_ZOOM) current.denser() else current.sparser()
        val haptics = currentValueOf(LocalHapticFeedback)
        if (next == null) {
            haptics.performHapticFeedback(HapticFeedbackType.Reject)
        } else {
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            onSwitch(next)
        }
    }
}

/** Cumulative zoom of one gesture below which it reads as a pinch in. */
private const val DENSER_ZOOM = 0.8f

/** Cumulative zoom of one gesture above which it reads as a spread. */
private const val SPARSER_ZOOM = 1.25f

/**
 * Which view a switch just went to, for [FeedViewSwitchAnnouncement]. [nonce] moves on every
 * switch so two switches to the same view (there and back) are still announced.
 */
@Stable
internal class FeedViewAnnouncer {
    var view: FeedView? by mutableStateOf(null)
        private set
    var nonce: Int by mutableIntStateOf(0)
        private set

    fun announce(view: FeedView) {
        this.view = view
        nonce++
    }
}

/**
 * Tells screen readers which view the feed switched to («Вигляд: Список») — a pinch is a
 * gesture with no button, and the rows morphing is all a sighted reader needs. Nothing is
 * drawn: an empty node carries a polite live region whose text is set for
 * [ANNOUNCEMENT_HOLD_MS] after each switch and cleared again, so the next switch is a change
 * the accessibility service hears even when it names the same view.
 */
@Composable
internal fun FeedViewSwitchAnnouncement(announcer: FeedViewAnnouncer, modifier: Modifier = Modifier) {
    var spoken by remember { mutableStateOf<FeedView?>(null) }
    val nonce = announcer.nonce
    LaunchedEffect(nonce) {
        if (nonce == 0) return@LaunchedEffect
        spoken = null
        // One frame with the text cleared, so a repeat of the same view is a change too.
        withFrameMillis { }
        spoken = announcer.view
        delay(ANNOUNCEMENT_HOLD_MS)
        spoken = null
    }
    val text = spoken?.let { stringResource(R.string.feed_view_switched_to, stringResource(it.labelRes())) }
    Box(
        modifier = modifier
            .size(1.dp)
            .semantics {
                liveRegion = LiveRegionMode.Polite
                if (text != null) contentDescription = text
            },
    )
}

/** How long the announcement's text stays on its live region. */
private const val ANNOUNCEMENT_HOLD_MS = 1_200L
