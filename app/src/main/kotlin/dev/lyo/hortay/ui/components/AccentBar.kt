package dev.lyo.hortay.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.ui.theme.PeerAccent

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

/**
 * Telegram's reply / quote line (`ReplyMessageLine`) for a peer [accent], [width] wide down the
 * START edge (mirrored, slant included, in RTL): solid [PeerAccent.color1], plus slanted
 * stripes when the peer's palette entry has more colours —
 *  - two colours: [PeerAccent.color2] stripes [ACCENT_STRIPE] tall every [ACCENT_STRIPE] +
 *    [ACCENT_STRIPE_GAP] (12.66 dp);
 *  - three colours: [PeerAccent.color2] and [PeerAccent.color3] stripes back to back, then the
 *    gap (19 dp period).
 * Each stripe is a parallelogram whose top and bottom edges drop [ACCENT_STRIPE_SLANT] across
 * the bar's width (a diagonal cut, not a horizontal band).
 *
 * The bar is a plain rectangle: the caller's clip shape rounds it with the block, as Telegram
 * clips the line to the block. The stripe paths are built once per size in [drawWithCache],
 * so a draw allocates nothing.
 */
fun Modifier.accentBar(accent: PeerAccent, width: Dp): Modifier = drawWithCache {
    val barWidth = width.toPx()
    val color2 = accent.color2
    val color3 = accent.color3
    val stripe = ACCENT_STRIPE.toPx()
    val slant = ACCENT_STRIPE_SLANT.toPx()
    val period = accentStripePeriod(stripe, ACCENT_STRIPE_GAP.toPx(), threeColors = color3 != null)
    val stripes2 = if (color2 != null) {
        Path().apply { addAccentStripes(barWidth, size.height, offset = 0f, period, stripe, slant) }
    } else {
        null
    }
    val stripes3 = if (color2 != null && color3 != null) {
        Path().apply { addAccentStripes(barWidth, size.height, offset = stripe, period, stripe, slant) }
    } else {
        null
    }
    onDrawBehind {
        val rtl = layoutDirection == LayoutDirection.Rtl
        val x = if (rtl) size.width - barWidth else 0f
        drawRect(color = accent.color1, topLeft = Offset(x, 0f), size = Size(barWidth, size.height))
        if (stripes2 != null && color2 != null) {
            clipRect(left = x, top = 0f, right = x + barWidth, bottom = size.height) {
                scale(scaleX = if (rtl) -1f else 1f, scaleY = 1f, pivot = Offset(x + barWidth / 2f, 0f)) {
                    translate(left = x) {
                        drawPath(stripes2, color2)
                        if (stripes3 != null && color3 != null) drawPath(stripes3, color3)
                    }
                }
            }
        }
    }
}

/**
 * The same line as `Modifier.accentBar(PeerAccent, …)`, drawn into an arbitrary box from a
 * draw lambda that paints several blocks per node (the inline quotes of
 * `dev.lyo.hortay.ui.text.LinkAwareText`). [scratch] is the caller's reusable path — it is
 * rewound here — so a draw allocates nothing. [mirror] flips the stripes' slant for a
 * right-to-left block. The caller clips to the block's rounded silhouette.
 */
internal fun DrawScope.drawAccentLine(
    accent: PeerAccent,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    mirror: Boolean,
    scratch: Path,
) {
    drawRect(color = accent.color1, topLeft = Offset(left, top), size = Size(width, height))
    val color2 = accent.color2 ?: return
    val color3 = accent.color3
    val stripe = ACCENT_STRIPE.toPx()
    val slant = ACCENT_STRIPE_SLANT.toPx()
    val period = accentStripePeriod(stripe, ACCENT_STRIPE_GAP.toPx(), threeColors = color3 != null)
    clipRect(left = left, top = top, right = left + width, bottom = top + height) {
        scale(scaleX = if (mirror) -1f else 1f, scaleY = 1f, pivot = Offset(left + width / 2f, 0f)) {
            translate(left = left, top = top) {
                scratch.rewind()
                scratch.addAccentStripes(width, height, offset = 0f, period, stripe, slant)
                drawPath(scratch, color2)
                if (color3 != null) {
                    scratch.rewind()
                    scratch.addAccentStripes(width, height, offset = stripe, period, stripe, slant)
                    drawPath(scratch, color3)
                }
            }
        }
    }
}

private fun accentStripePeriod(stripe: Float, gap: Float, threeColors: Boolean): Float =
    if (threeColors) stripe * 2f + gap else stripe + gap

/**
 * Adds one slanted stripe per [period] over a `[0, width] × [0, height]` bar, the first one
 * [offset] below the top (and one more above it so the slant leaves no notch at the top edge).
 */
private fun Path.addAccentStripes(
    width: Float,
    height: Float,
    offset: Float,
    period: Float,
    stripe: Float,
    slant: Float,
) {
    var y = offset - period
    while (y < height) {
        moveTo(0f, y + slant)
        lineTo(width, y)
        lineTo(width, y + stripe)
        lineTo(0f, y + stripe + slant)
        close()
        y += period
    }
}

/** Width of the peer accent line — Telegram's 3 dp. */
val ACCENT_LINE_WIDTH = 3.dp

/** Height of one stripe of a multi-colour accent line. */
private val ACCENT_STRIPE = 6.33.dp

/** Colour-1 run between stripe groups: 3 + 3.33 dp, so two colours repeat every 12.66 dp. */
private val ACCENT_STRIPE_GAP = 6.33.dp

/** How far a stripe's top and bottom edges drop across the line's width. */
private val ACCENT_STRIPE_SLANT = 3.dp
