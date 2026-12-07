package dev.lyo.hortay.ui.stories

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.lyo.hortay.data.letterAvatarColors
import dev.lyo.hortay.ui.theme.LocalHortayDarkTheme
import dev.lyo.hortay.ui.util.rememberReducedMotion
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The wordless "several channels → one story" picture of the empty Top stories list: four
 * letter-avatar circles (Telegram's gradient pairs) float apart, each with a small post bar,
 * then glide together onto the top edge of one story card — the faces row of a real story —
 * hold, and relax back. Decorative: no semantics.
 *
 * Motion is a draw-phase loop: one frame-clock phase is written each frame and read only in
 * the draw lambda, so nothing recomposes while it plays. The loop runs only while the
 * illustration is composed AND the lifecycle is RESUMED; under reduced motion it shows the
 * final still frame (gathered story, or half-gathered sketch). RTL mirrors the picture.
 */
@Composable
internal fun StoriesEmptyArt(mode: StoriesArtMode, height: Dp, modifier: Modifier = Modifier) {
    val reduced = rememberReducedMotion()
    val period = if (mode == StoriesArtMode.Story) STORY_PERIOD_MS else GATHER_PERIOD_MS
    val phase = rememberLoopPhase(period, enabled = !reduced)

    val dark = LocalHortayDarkTheme.current
    val scheme = MaterialTheme.colorScheme
    val ring = scheme.surface
    val cardColor = scheme.surfaceContainerHigh
    val lineColor = scheme.onSurfaceVariant
    val imageColor = scheme.primaryContainer
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    Spacer(
        modifier
            .size(width = height * ASPECT, height = height)
            .drawWithCache {
                val r = size.height * AVATAR_RADIUS
                val brushes = AVATAR_COLORS.map { index ->
                    val c = letterAvatarColors(index, dark)
                    Brush.verticalGradient(listOf(Color(c.topArgb), Color(c.bottomArgb)), startY = -r, endY = r)
                }
                onDrawBehind {
                    val p = phase.value
                    val g = when {
                        reduced && mode == StoriesArtMode.Story -> 1f
                        reduced -> GATHER_MAX * 0.8f
                        mode == StoriesArtMode.Story -> storyProgress(p)
                        else -> GATHER_MAX * (0.5f - 0.5f * cos(2f * PI.toFloat() * p))
                    }
                    val drift = if (reduced) 0f else p
                    if (rtl) {
                        scale(scaleX = -1f, scaleY = 1f) {
                            drawArt(mode, g, drift, r, brushes, ring, cardColor, lineColor, imageColor)
                        }
                    } else {
                        drawArt(mode, g, drift, r, brushes, ring, cardColor, lineColor, imageColor)
                    }
                }
            },
    )
}

@Suppress("LongParameterList")
private fun DrawScope.drawArt(
    mode: StoriesArtMode,
    g: Float,
    p: Float,
    r: Float,
    brushes: List<Brush>,
    ring: Color,
    cardColor: Color,
    lineColor: Color,
    imageColor: Color,
) {
    val w = size.width
    val h = size.height
    val cardW = w * CARD_WIDTH
    val cardH = h * CARD_HEIGHT
    val cardLeft = (w - cardW) / 2f
    val cardTop = h * CARD_TOP
    val corner = CornerRadius(cardH * 0.2f)

    // The story card: a sketch while gathering, a real card once the channels meet.
    val cardAlpha = if (mode == StoriesArtMode.Story) ((g - 0.35f) / 0.65f).coerceIn(0f, 1f) else 0.35f + 0.6f * g
    val cardScale = 0.9f + 0.1f * cardAlpha
    if (cardAlpha > 0f) {
        scale(cardScale, pivot = Offset(cardLeft + cardW / 2f, cardTop + cardH / 2f)) {
            drawRoundRect(cardColor, Offset(cardLeft, cardTop), Size(cardW, cardH), corner, alpha = cardAlpha)
            val pad = cardH * 0.2f
            val line = cardH * 0.11f
            val lineCorner = CornerRadius(line / 2f)
            val contentAlpha = if (mode == StoriesArtMode.Story) cardAlpha else 0f
            if (contentAlpha > 0f) {
                drawRoundRect(
                    lineColor, Offset(cardLeft + pad, cardTop + cardH * 0.42f), Size(cardW * 0.48f, line),
                    lineCorner, alpha = 0.4f * contentAlpha,
                )
                drawRoundRect(
                    lineColor, Offset(cardLeft + pad, cardTop + cardH * 0.66f), Size(cardW * 0.32f, line),
                    lineCorner, alpha = 0.25f * contentAlpha,
                )
                val img = cardH - pad * 1.6f
                drawRoundRect(
                    imageColor, Offset(cardLeft + cardW - pad * 0.8f - img, cardTop + pad * 0.8f), Size(img, img),
                    CornerRadius(img * 0.18f), alpha = contentAlpha,
                )
            }
        }
    }

    // The channels: each floats, carrying a small post bar that fades as it joins the card.
    for (i in SCATTER.indices) {
        val (fx, fy) = SCATTER[i]
        val sx = fx * w
        val sy = fy * h
        val gx = cardLeft + r * 1.3f + i * r * 1.3f
        val gy = cardTop
        val bob = sin(2f * PI.toFloat() * (p * 2f + i * 0.27f)) * r * 0.2f * (1f - 0.75f * g)
        val cx = sx + (gx - sx) * g
        val cy = sy + (gy - sy) * g + bob

        val barAlpha = (1f - g * 1.6f).coerceIn(0f, 1f) * 0.3f
        if (barAlpha > 0f) {
            val dir = if (sx < w / 2f) 1f else -1f
            val barLen = w * 0.11f
            val barH = r * 0.5f
            val start = cx + dir * r * 1.35f
            drawRoundRect(
                lineColor,
                Offset(if (dir > 0) start else start - barLen, cy - barH / 2f),
                Size(barLen, barH),
                CornerRadius(barH / 2f),
                alpha = barAlpha,
            )
        }
        translate(cx, cy) {
            drawCircle(ring, radius = r + r * 0.14f, center = Offset.Zero)
            drawCircle(brushes[i], radius = r, center = Offset.Zero)
        }
    }
    // A soft ring around the gathered row marks the moment the story forms.
    if (mode == StoriesArtMode.Story && g > 0.9f) {
        val a = (g - 0.9f) / 0.1f
        drawRoundRect(
            lineColor, Offset(cardLeft, cardTop), Size(cardW, cardH), corner,
            alpha = 0.08f * a, style = Stroke(width = r * 0.08f),
        )
    }
}

/** Story loop: rest apart → glide together → hold as one story → relax apart. */
private fun storyProgress(p: Float): Float = when {
    p < 0.12f -> 0f
    p < 0.42f -> FastOutSlowInEasing.transform((p - 0.12f) / 0.30f)
    p < 0.78f -> 1f
    else -> 1f - FastOutSlowInEasing.transform((p - 0.78f) / 0.22f)
}

/**
 * A 0..1 loop phase advanced on the frame clock only while [enabled] and the lifecycle is
 * RESUMED; it resumes from where it paused. Written per frame, meant to be read in a draw
 * lambda only.
 */
@Composable
private fun rememberLoopPhase(periodMs: Long, enabled: Boolean): State<Float> {
    val phase = remember { mutableFloatStateOf(0f) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(enabled, periodMs, lifecycle) {
        if (!enabled) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val base = phase.floatValue
            val start = withFrameNanos { it }
            while (true) {
                withFrameNanos { t ->
                    phase.floatValue = (base + (t - start) / NANOS_PER_MS / periodMs) % 1f
                }
            }
        }
    }
    return phase
}

private const val STORY_PERIOD_MS = 7_000L
private const val GATHER_PERIOD_MS = 3_200L
private const val NANOS_PER_MS = 1_000_000f
private const val GATHER_MAX = 0.55f
private const val ASPECT = 1.7f
private const val AVATAR_RADIUS = 0.11f
private const val CARD_WIDTH = 0.58f
private const val CARD_HEIGHT = 0.44f
private const val CARD_TOP = 0.38f

/** Letter-avatar gradient indexes: blue, green, orange, pink. */
private val AVATAR_COLORS = intArrayOf(5, 3, 1, 6).toList()

/** Resting spots, as fractions of the canvas: one channel per corner. */
private val SCATTER = listOf(0.10f to 0.20f, 0.90f to 0.16f, 0.13f to 0.80f, 0.88f to 0.74f)
