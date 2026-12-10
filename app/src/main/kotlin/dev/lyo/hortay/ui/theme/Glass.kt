package dev.lyo.hortay.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect

/**
 * The backdrop the floating chrome (nav bar) blurs. Provided by the tab scaffold that marks
 * its content as the haze source; null where no source is set up, in which case glass
 * surfaces fall back to an opaque container.
 */
val LocalGlassBackdrop = compositionLocalOf<HazeState?> { null }

/**
 * Frosted-glass material for floating chrome: a 24 dp blur of whatever scrolls underneath,
 * tinted with the surface colour so text on top keeps its contrast in both themes. On
 * Android 11 and older Haze draws the tint alone as a translucent scrim.
 *
 * One style for every glass surface: the audio mini-player sits directly above the nav bar,
 * so two tints would show as two different materials stacked on each other.
 */
@Composable
fun rememberGlassStyle(): HazeBlurStyle {
    val surface = MaterialTheme.colorScheme.surfaceContainer
    return remember(surface) {
        HazeBlurStyle {
            blurRadius(24.dp)
            noiseFactor(0.08f)
            backgroundColor(surface)
            colorEffects(listOf(HazeColorEffect.tint(surface.copy(alpha = GLASS_TINT_ALPHA))))
        }
    }
}

/**
 * Widest a floating glass pill gets (the nav bar, the channel join bar); the audio
 * mini-player shares it visually. Tablets / desktop windows get a centred phone-width pill.
 */
val GlassPillMaxWidth = 480.dp

/** Elevation of a glass pill's shadow — enough to lift it off the feed, not a dark band. */
val GlassPillElevation = 3.dp

/** Softened shadow colours for glass pills (the platform default is opaque black for both). */
const val GLASS_SHADOW_AMBIENT_ALPHA = 0.10f
const val GLASS_SHADOW_SPOT_ALPHA = 0.16f

/** Alpha of the `outlineVariant` hairline border that edges a glass pill. */
const val GLASS_HAIRLINE_ALPHA = 0.35f

/** Width of the hairline border that edges a glass pill or an island. */
private val GlassHairlineWidth = 0.5.dp

/**
 * Opaque floating-island material: the glass pill's softened shadow ([GlassPillElevation]),
 * a [container] fill and a 0.5 dp [outline] hairline at [GLASS_HAIRLINE_ALPHA], all in [shape].
 * For chrome that floats over content but cannot blur it (no haze source behind it); the nav
 * bar keeps its own frosted path.
 *
 * [presence] (0..1) fades the whole material in and out: shadow, fill and hairline scale with
 * it, and at 0 nothing is drawn. It is read only in the layer and draw phases, so animating it
 * redraws without recomposing or relayouting the caller; the size and the content never move.
 * The content is not clipped — add `clip(shape)` after this modifier where content could
 * reach past the curve. Touches are not consumed either; add `pointerInput(Unit) {}` to make
 * the island swallow taps aimed at what lies under it.
 *
 * @param outline the `outlineVariant` colour; the hairline alpha is applied here.
 */
fun Modifier.islandSurface(
    container: Color,
    outline: Color,
    shape: Shape = CircleShape,
    presence: () -> Float = { 1f },
): Modifier = this
    .graphicsLayer {
        val p = presence().coerceIn(0f, 1f)
        // M3's ColorScheme has no shadow role; the platform shadow is black, softened by alpha.
        shadowElevation = GlassPillElevation.toPx() * p
        this.shape = shape
        clip = false
        ambientShadowColor = Color.Black.copy(alpha = GLASS_SHADOW_AMBIENT_ALPHA * p)
        spotShadowColor = Color.Black.copy(alpha = GLASS_SHADOW_SPOT_ALPHA * p)
    }
    .drawWithCache {
        val fill = shape.createOutline(size, layoutDirection, this)
        // Like Modifier.border: the stroke sits wholly inside the shape's edge.
        val strokeWidth = GlassHairlineWidth.toPx()
        val inset = strokeWidth / 2f
        val edge = shape.createOutline(
            Size((size.width - strokeWidth).coerceAtLeast(0f), (size.height - strokeWidth).coerceAtLeast(0f)),
            layoutDirection,
            this,
        )
        val stroke = Stroke(width = strokeWidth)
        val hairline = outline.copy(alpha = GLASS_HAIRLINE_ALPHA)
        onDrawBehind {
            val p = presence().coerceIn(0f, 1f)
            if (p > 0f) {
                drawOutline(fill, container, alpha = p)
                translate(inset, inset) {
                    drawOutline(edge, hairline, alpha = p, style = stroke)
                }
            }
        }
    }

/**
 * Fill of an opaque floating island ([islandSurface]) that sits over a screen's canvas and its
 * content. Light: `surfaceContainer`, the nav bar's material. Dark: one step up,
 * `surfaceContainerHigh`, because cards and rows are `surfaceContainer` there and an island of
 * the same tone would merge with whatever passes under it.
 */
@Composable
fun islandContainerColor(): Color =
    if (LocalHortayDarkTheme.current) MaterialTheme.colorScheme.surfaceContainerHigh
    else MaterialTheme.colorScheme.surfaceContainer

/**
 * Scroll-edge veil for chrome that floats over scrolling content, in place of a tinted band:
 * the screen's own [canvas] colour, solid from this element's top down to [solidHeight] px,
 * then fading to transparent at the element's bottom edge plus [tail] (the tail is drawn past
 * the bottom bound, over whatever lies below). Content leaving under the chrome dissolves
 * into the canvas instead of being cut by a line or a coloured strip, and plain text placed
 * on the solid part stays readable.
 *
 * Drawn behind the element's own content. [presence] (0..1) scales the whole veil and is read
 * in the draw phase only; keep it at 0 while nothing is scrolled under the chrome when the
 * veil could cover content at rest (a [tail] reaching over the first row).
 *
 * @param solidHeight px from the top that stay fully opaque, given the element's size; values
 *   past the element's height are clamped to it.
 */
fun Modifier.scrollEdgeFade(
    canvas: Color,
    tail: Dp = 0.dp,
    presence: () -> Float = { 1f },
    solidHeight: Density.(Size) -> Float,
): Modifier = drawWithCache {
    val end = size.height + tail.toPx()
    val solid = solidHeight(size).coerceIn(0f, size.height)
    val brush = if (end > 0f) {
        Brush.verticalGradient(
            0f to canvas,
            (solid / end).coerceIn(0f, 1f) to canvas,
            1f to canvas.copy(alpha = 0f),
            startY = 0f,
            endY = end,
        )
    } else {
        null
    }
    onDrawBehind {
        val p = presence().coerceIn(0f, 1f)
        if (brush != null && p > 0f) {
            // The scope is grown by the tail instead of passing a larger rect: a brush is
            // resolved against the scope's size, and on an element collapsed to zero height
            // (a header slid away, its tail still showing) an empty scope drops the shader
            // and paints solid black.
            inset(left = 0f, top = 0f, right = 0f, bottom = size.height - end) {
                drawRect(brush = brush, alpha = p)
            }
        }
    }
}

/**
 * Surface tint over the blurred backdrop. Both glass surfaces carry text (nav labels, the
 * mini-player's track line). Worst case is unblurred-looking content of the opposite
 * luminance (a black photo in light theme, a white text block in dark): at 0.86 the mixed
 * backdrop stays above ~0.6 relative luminance in light and below ~0.05 in dark, so
 * `onSurfaceVariant` text keeps >= 5:1 (4.5:1 needs >= ~0.77). The blur only improves this.
 * The earlier 0.72 let a dark photo or a dense paragraph pull nav labels below 4.5:1.
 */
private const val GLASS_TINT_ALPHA = 0.86f
