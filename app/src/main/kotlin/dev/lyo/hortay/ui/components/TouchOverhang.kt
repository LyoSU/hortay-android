package dev.lyo.hortay.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp

/**
 * Lays the content out at full height but reports [overhang] less at the top and at the
 * bottom, centring it on the reported box: content padded by [overhang] vertically keeps its
 * visible position while that padding (invisible touch-target slack) overlaps the spacing
 * above and below. Nothing is clipped — the slack must land on spacing, not a neighbour.
 *
 * Usage: `Modifier.overhangVertical(slop).clip(shape).clickable { … }.padding(vertical = slop)`
 * grows a short text control's touch area by `slop` on each side without changing the layout
 * around it. Needed where the control sits on a clickable surface (a post card): Compose's
 * automatic touch-bounds expansion only catches touches that hit no other target, so on a
 * clickable card a near-miss lands on the card instead.
 */
fun Modifier.overhangVertical(overhang: Dp): Modifier = layout { measurable, constraints ->
    val overhangPx = overhang.roundToPx()
    val widened = if (constraints.hasBoundedHeight) {
        constraints.copy(maxHeight = constraints.maxHeight + overhangPx * 2)
    } else constraints
    val placeable = measurable.measure(widened)
    val trimPx = (overhangPx * 2).coerceAtMost(placeable.height)
    layout(placeable.width, placeable.height - trimPx) {
        placeable.placeRelative(0, -trimPx / 2)
    }
}
