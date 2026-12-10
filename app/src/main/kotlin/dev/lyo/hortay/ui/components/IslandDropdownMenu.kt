package dev.lyo.hortay.ui.components

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.DropdownMenuPopupPositionProvider
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/**
 * A menu anchored to its parent, as Material's `DropdownMenu` is (below the anchor, or above
 * it near the bottom edge; start-aligned, or end-aligned when that does not fit; kept inside
 * the window; dismissed by an outside tap and Back), drawn with the long-press menu's own
 * parts: the same island card ([ContextMenuContainer]) and the same rows ([ContextMenuItem],
 * [ContextMenuDivider]). The stock dropdown's square corners and tall rows read as a
 * different app next to the long-press menu; one container and one row keep both families
 * identical. Positioning, focus and the open / close animation stay Material's
 * ([DropdownMenuPopup], which draws no container of its own).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun IslandDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    val positionProvider = remember(density) { IslandMenuPositionProvider(density) }
    val currentOnDismiss by rememberUpdatedState(onDismissRequest)
    DropdownMenuPopup(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        popupPositionProvider = positionProvider,
    ) {
        // The popup window is only as large as its content; the padding gives the card's
        // shadow room to draw instead of being cut at the window's edge. A tap on that ring
        // is outside the card, so it dismisses like any other outside tap.
        Box(
            Modifier
                .pointerInput(Unit) { detectTapGestures { currentOnDismiss() } }
                .padding(SHADOW_ROOM),
        ) {
            ContextMenuContainer(minWidth = DROPDOWN_MIN_WIDTH, content = content)
        }
    }
}

/**
 * Places the card [ANCHOR_GAP] below the anchor (above it when it does not fit), its start
 * edge on the anchor's start (its end on the anchor's end when that does not fit), inside a
 * [WINDOW_MARGIN] of the window. The popup is the card plus [SHADOW_ROOM] on every side, so
 * every edge is measured on the card, not the popup.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private class IslandMenuPositionProvider(density: Density) : DropdownMenuPopupPositionProvider {
    private val room = with(density) { SHADOW_ROOM.roundToPx() }
    private val gap = with(density) { ANCHOR_GAP.roundToPx() }
    private val margin = with(density) { WINDOW_MARGIN.roundToPx() }

    override var transformOrigin by mutableStateOf(TransformOrigin(0f, 0f))
        private set

    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val cardWidth = popupContentSize.width - 2 * room
        val cardHeight = popupContentSize.height - 2 * room

        val minLeft = margin
        val maxLeft = windowSize.width - margin - cardWidth
        val leftAligned = anchorBounds.left
        val rightAligned = anchorBounds.right - cardWidth
        val candidatesX = if (layoutDirection == LayoutDirection.Ltr) {
            listOf(leftAligned, rightAligned)
        } else {
            listOf(rightAligned, leftAligned)
        }
        val cardLeft = candidatesX.firstOrNull { it in minLeft..maxLeft }
            ?: candidatesX.first().coerceAtMost(maxLeft).coerceAtLeast(minLeft)

        val minTop = margin
        val maxTop = windowSize.height - margin - cardHeight
        val below = anchorBounds.bottom + gap
        val above = anchorBounds.top - gap - cardHeight
        val cardTop = when {
            below <= maxTop -> below
            above >= minTop -> above
            else -> below.coerceAtMost(maxTop).coerceAtLeast(minTop)
        }

        // Grow out of the anchor: from its centre horizontally, from the side facing it.
        val anchorX = anchorBounds.center.x.coerceAtMost(cardLeft + cardWidth.coerceAtLeast(0)).coerceAtLeast(cardLeft)
        val pivotX = (room + anchorX - cardLeft).toFloat() / popupContentSize.width.coerceAtLeast(1)
        val pivotY = if (cardTop >= anchorBounds.top) 0f else 1f
        transformOrigin = TransformOrigin(pivotX, pivotY)

        return IntOffset(cardLeft - room, cardTop - room)
    }
}

private val DROPDOWN_MIN_WIDTH = 200.dp
private val SHADOW_ROOM = 10.dp
private val ANCHOR_GAP = 8.dp
private val WINDOW_MARGIN = 12.dp
