package dev.lyo.hortay.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.data.FeedView
import dev.lyo.hortay.ui.theme.HortayAlpha

/**
 * Decorative miniature of a [FeedView], for pickers ([OptionCard]) and anywhere else the app
 * names a view. Drawn on a fixed [FEED_VIEW_SKETCH_WIDTH] × [FEED_VIEW_SKETCH_HEIGHT] grid in
 * theme colours: media in `primary`, text as bars in the current content colour, so the sketch
 * follows a card's selected state and the dark theme. Mirrors in RTL (the list thumbnail sits on
 * the end side, like the real row). Carries no semantics — the caller labels the option.
 */
@Composable
internal fun FeedViewSketch(view: FeedView, modifier: Modifier = Modifier) {
    val media = MaterialTheme.colorScheme.primary
    val content = LocalContentColor.current
    val text = content.copy(alpha = HortayAlpha.HAIRLINE)
    val surface = content.copy(alpha = SKETCH_SURFACE_ALPHA)
    Canvas(modifier.size(width = FEED_VIEW_SKETCH_WIDTH, height = FEED_VIEW_SKETCH_HEIGHT)) {
        val ink = SketchInk(media = media, text = text, surface = surface)
        when (view) {
            FeedView.Cards -> drawCardsSketch(ink)
            FeedView.BigPhotos -> drawBigPhotosSketch(ink)
            FeedView.List -> drawListSketch(ink)
        }
    }
}

private class SketchInk(val media: Color, val text: Color, val surface: Color)

/** Two stacked post cards: a header line, a media block and a line of text in each. */
private fun DrawScope.drawCardsSketch(ink: SketchInk) {
    val gap = 4.dp.toPx()
    val cardHeight = (size.height - gap) / 2
    val pad = 4.dp.toPx()
    repeat(2) { i ->
        val top = i * (cardHeight + gap)
        block(0f, top, size.width, cardHeight, ink.surface, radius = 6.dp.toPx())
        val inner = size.width - pad * 2
        val avatar = 5.dp.toPx()
        block(pad, top + pad, avatar, avatar, ink.text, radius = avatar / 2)
        block(pad + avatar + 3.dp.toPx(), top + pad + 1.dp.toPx(), inner * 0.45f, 3.dp.toPx(), ink.text)
        val mediaTop = top + pad + avatar + 3.dp.toPx()
        val mediaHeight = cardHeight - (mediaTop - top) - pad - 6.dp.toPx()
        block(pad, mediaTop, inner, mediaHeight, ink.media, radius = 3.dp.toPx())
        block(pad, mediaTop + mediaHeight + 3.dp.toPx(), inner * 0.7f, 3.dp.toPx(), ink.text)
    }
}

/** A tall full-width image, a thick two-line headline, and the next image peeking in below. */
private fun DrawScope.drawBigPhotosSketch(ink: SketchInk) {
    val imageHeight = size.height * 0.56f
    block(0f, 0f, size.width, imageHeight, ink.media, radius = 6.dp.toPx())
    val headline = 6.dp.toPx()
    val line1 = imageHeight + 5.dp.toPx()
    block(0f, line1, size.width * 0.92f, headline, ink.text)
    val line2 = line1 + headline + 3.dp.toPx()
    block(0f, line2, size.width * 0.6f, headline, ink.text)
    val nextTop = line2 + headline + 6.dp.toPx()
    if (nextTop < size.height) {
        block(0f, nextTop, size.width, size.height - nextTop, ink.media, radius = 6.dp.toPx())
    }
}

/** Compact rows: a headline and a snippet on the start side, a small square thumb on the end side. */
private fun DrawScope.drawListSketch(ink: SketchInk) {
    val rows = 4
    val gap = 4.dp.toPx()
    val rowHeight = (size.height - gap * (rows - 1)) / rows
    val thumb = rowHeight
    val textWidth = size.width - thumb - 5.dp.toPx()
    repeat(rows) { i ->
        val top = i * (rowHeight + gap)
        block(0f, top + rowHeight * 0.18f, textWidth * 0.9f, 4.dp.toPx(), ink.text)
        block(0f, top + rowHeight * 0.6f, textWidth * 0.6f, 3.dp.toPx(), ink.text.copy(alpha = ink.text.alpha * 0.7f))
        block(size.width - thumb, top, thumb, thumb, ink.media, radius = 3.dp.toPx())
    }
}

/**
 * Rounded rectangle laid out in LTR coordinates and mirrored for RTL, so every sketch is written
 * once. [radius] defaults to a pill (half the height) — the text-bar shape.
 */
private fun DrawScope.block(
    x: Float,
    y: Float,
    width: Float,
    height: Float,
    color: Color,
    radius: Float = height / 2,
) {
    val left = if (layoutDirection == LayoutDirection.Rtl) size.width - x - width else x
    drawRoundRect(
        color = color,
        topLeft = Offset(left, y),
        size = Size(width, height),
        cornerRadius = CornerRadius(radius, radius),
    )
}

/** The reader-facing name of a [FeedView] — Settings rows, the picker and the pinch toast. */
@StringRes
internal fun FeedView.labelRes(): Int = when (this) {
    FeedView.Cards -> R.string.feed_view_cards
    FeedView.BigPhotos -> R.string.feed_view_big_photos
    FeedView.List -> R.string.feed_view_list
}

/** Tint of the card body in the Cards sketch, under its media and text. */
private const val SKETCH_SURFACE_ALPHA = 0.12f

internal val FEED_VIEW_SKETCH_WIDTH: Dp = 56.dp
internal val FEED_VIEW_SKETCH_HEIGHT: Dp = 64.dp
