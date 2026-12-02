package dev.lyo.hortay.ui.timeline

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import dev.lyo.hortay.ui.theme.HortayMotion
import dev.lyo.hortay.ui.util.rememberReducedMotion
import kotlinx.coroutines.launch

/**
 * A live counter (reaction count, views, comments, forwards) that rolls to its new value:
 * the new text slides in vertically — up when the number grew, down when it shrank — while
 * the old one slides out and fades, Telegram's counter idiom.
 *
 * Keyed on the formatted [text], not on [value]: "34.3K" stays put through the hundred
 * ticks that do not change what the reader sees. [value] only picks the direction. The
 * first composition never animates, so a card scrolling into view shows its counts at rest.
 *
 * The caller passes tabular figures in [style] so a roll never changes the width and
 * shifts neighbours. `clipToBounds` confines the sliding text to the counter's own box —
 * with the expressive spatial spring it used to ride, the overshoot let the outgoing digits
 * peek past the edge for a frame. Counters are the quiet tier now ([HortayMotion]): they tick
 * on every card of the feed, and a bounce on each tick made the action line wobble. The clip
 * stays, since a slide always passes the box edge. Under reduced motion the roll is a plain
 * crossfade.
 *
 * Armed lazily: until [text] first changes while the counter is composed, it is a plain
 * [Text] — no transition, no clip layer. Every card of the feed carries several counters and
 * almost none of them tick while on screen, so a permanently mounted `AnimatedContent` made
 * each freshly composed card pay for a transition it never ran. The first change swaps in an
 * `AnimatedContent` whose transition starts FROM the previous text, so that very first tick
 * already rolls; the result on screen is the same as a counter that was animated all along.
 *
 * [colorProducer], when given, replaces [color] and is read in the draw phase, so a colour
 * crossfade driven by the caller (the reaction chip turning chosen) repaints the digits
 * without recomposing the counter on every frame.
 */
@Composable
internal fun RollingCount(
    value: Int,
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    colorProducer: ColorProducer? = null,
) {
    // Direction of the roll in flight. Plain holder, not state: it is written right before
    // the text changes and read by the transition that change starts.
    val direction = remember { RollDirection(value) }
    direction.update(value)
    // The text the counter was first composed with, and — once it changed — the text the
    // first roll starts from. Plain holder: a text change always arrives as a new parameter,
    // i.e. with a recomposition of this function, so nothing needs to observe it.
    val arming = remember { RollArming(text) }
    arming.observe(text)
    val from = arming.from
    if (from == null) {
        CountText(text = text, style = style, color = color, colorProducer = colorProducer, modifier = modifier)
        return
    }
    val reducedMotion = rememberReducedMotion()
    // Specs are resolved once here and captured by the transitionSpec lambda.
    val fadeSpec = HortayMotion.quietEffects<Float>()
    val spatialSpec = HortayMotion.quietSpatial<IntOffset>()
    val transitionState = remember(from) { MutableTransitionState(from) }
    transitionState.targetState = text
    val transition = rememberTransition(transitionState, label = "rolling-count")
    transition.AnimatedContent(
        modifier = modifier.clipToBounds(),
        transitionSpec = {
            if (reducedMotion) {
                fadeIn(fadeSpec) togetherWith fadeOut(fadeSpec)
            } else {
                val up = direction.up
                (slideInVertically(spatialSpec) { h -> if (up) h else -h } + fadeIn(fadeSpec))
                    .togetherWith(slideOutVertically(spatialSpec) { h -> if (up) -h else h } + fadeOut(fadeSpec))
            }
        },
    ) { shown ->
        CountText(text = shown, style = style, color = color, colorProducer = colorProducer)
    }
}

@Composable
private fun CountText(
    text: String,
    style: TextStyle,
    color: Color,
    colorProducer: ColorProducer?,
    modifier: Modifier = Modifier,
) {
    if (colorProducer != null) {
        BasicText(text = text, modifier = modifier, style = style, maxLines = 1, color = colorProducer)
    } else {
        Text(text = text, modifier = modifier, style = style, color = color, maxLines = 1)
    }
}

/** See [RollingCount]: [from] is null until the counter's text first changes. */
private class RollArming(private val initial: String) {
    var from: String? = null
        private set

    fun observe(text: String) {
        if (from == null && text != initial) from = initial
    }
}

private class RollDirection(private var last: Int) {
    var up: Boolean = true
        private set

    fun update(value: Int) {
        if (value == last) return
        up = value > last
        last = value
    }
}

/**
 * Follows the content's height with a short animation instead of jumping to it, WITHOUT
 * clipping — which is why this is not `animateContentSize`: that modifier clips to the
 * animated bounds, and the reaction row draws its choose effect past its own box.
 *
 * Used for the reaction rows of a post: when the first reaction lands on a post, or a new
 * one wraps onto a second line, the text the reader is on glides by one row instead of
 * teleporting. The first measure is taken as is, so a card entering the viewport never
 * animates in. Quiet motion tier: the row settles at its new height without overshooting it,
 * which would bounce the text below. Snaps under reduced motion.
 */
@Composable
internal fun Modifier.smoothHeight(): Modifier {
    if (rememberReducedMotion()) return this
    val scope = rememberCoroutineScope()
    val spec = HortayMotion.quietSpatial<Int>()
    val holder = remember { arrayOfNulls<Animatable<Int, *>>(1) }
    return layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val current = holder[0]
        val height = if (current == null) {
            holder[0] = Animatable(placeable.height, Int.VectorConverter)
            placeable.height
        } else {
            if (current.targetValue != placeable.height) {
                scope.launch { current.animateTo(placeable.height, spec) }
            }
            current.value.coerceAtLeast(0)
        }
        layout(placeable.width, height) { placeable.placeRelative(0, 0) }
    }
}

/**
 * Scales and fades the content in once, when [animate] is true at its first composition.
 * For a reaction chip that appears on a post already on screen; chips that are there when
 * the card composes pass false and are simply drawn. Quiet motion tier: reactions stream in on
 * any visible post, so the chip grows to size without the expressive bounce past it.
 */
@Composable
internal fun Modifier.popIn(animate: Boolean): Modifier {
    val enabled = remember { animate }
    if (!enabled || rememberReducedMotion()) return this
    val progress = remember { Animatable(0f) }
    val spec = HortayMotion.quietSpatial<Float>()
    LaunchedEffect(Unit) { progress.animateTo(1f, spec) }
    return graphicsLayer {
        val p = progress.value
        alpha = p.coerceIn(0f, 1f)
        val scale = POP_IN_START_SCALE + (1f - POP_IN_START_SCALE) * p
        scaleX = scale
        scaleY = scale
    }
}

private const val POP_IN_START_SCALE = 0.6f
