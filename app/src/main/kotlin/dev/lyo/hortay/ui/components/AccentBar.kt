package dev.lyo.hortay.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection

/**
 * Paints a full-height accent bar [width] wide down the START edge of this node, behind its
 * content — the left edge in LTR, the right edge in RTL (ar, fa), where a quote or link preview
 * reads from the right. [rounded] gives the bar fully rounded caps; without it the bar is a
 * plain rectangle that the caller's clip shape chamfers at the corners.
 *
 * The side is resolved from the draw scope's [layoutDirection], so it follows the ambient
 * direction of the node with no extra composition read.
 */
fun Modifier.accentBar(color: Color, width: Dp, rounded: Boolean = false): Modifier = drawBehind {
    val barWidth = width.toPx()
    val x = if (layoutDirection == LayoutDirection.Rtl) size.width - barWidth else 0f
    val barSize = Size(barWidth, size.height)
    if (rounded) {
        drawRoundRect(color = color, topLeft = Offset(x, 0f), size = barSize, cornerRadius = CornerRadius(barWidth / 2f))
    } else {
        drawRect(color = color, topLeft = Offset(x, 0f), size = barSize)
    }
}
