package dev.lyo.hortay.ui.text

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import dev.lyo.hortay.ui.theme.HortayMotion
import dev.lyo.hortay.ui.util.rememberReducedMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Where a clamped post body keeps its "Show more" state and how it talks to the list it sits
 * in. Provided per row through [LocalInlineExpansion] by the feed, the channel screen and the
 * guest channel screen; everywhere else (comments, detail, sheets) it is null and the body
 * keeps a local flag of its own.
 *
 * The flag lives ABOVE the lazy list (the row is disposed when it scrolls away, and with it
 * any `remember`), so an expanded post is still expanded when the reader scrolls back to it.
 * Each row owns its own snapshot state: a toggle invalidates that row only, never every row.
 */
@Stable
internal interface InlineExpansion {
    /** Snapshot-backed: the body reads it in composition. */
    var expanded: Boolean

    /**
     * Called before "Show less" collapses the body: when the row's top edge has scrolled out
     * of view, bring it back, so the reader is not left in the middle of the next posts once
     * the long body shrinks under them. [animate] is false under reduced motion.
     */
    suspend fun revealTop(animate: Boolean) {
        // Default: no list to move.
    }

    /**
     * The body's height changed by [deltaPx] in one animation frame (positive = grew). A list
     * that anchors its rows at the BOTTOM (the chat-style reverse feed) scrolls by the same
     * amount so the card's header stays where it is and the text grows toward the reader.
     */
    fun onAnimatedResize(deltaPx: Int) {
        // Default: nothing anchors this body's bottom edge.
    }
}

/** The row's [InlineExpansion]; null off the lists that hoist it (see the interface KDoc). */
internal val LocalInlineExpansion = compositionLocalOf<InlineExpansion?> { null }

/** Composition-local fallback: plain in-place expansion, forgotten when the body leaves. */
private class LocalOnlyExpansion : InlineExpansion {
    override var expanded by mutableStateOf(false)
}

/**
 * The animated clamp of one post body. The body's displayed height is
 * `lerp(collapsed, full, progress)`: [height] is called from the body's own measure pass with
 * both heights, and the result clips the content. Only a toggle moves [progress] — a post
 * edit, a custom emoji settling or a lazy-slot reuse re-measures to its new height at once,
 * which `animateContentSize` would have animated as well.
 *
 * Expand: the body switches to its full render (still clipped to the collapsed height), waits
 * one frame for that full height to be measured, then springs open. Collapse: the full render
 * stays until the spring reaches the clamp, then the body returns to its clamped render, so
 * the text never disappears under a shrinking blank strip.
 */
@Stable
internal class ClampExpansion(
    private val host: InlineExpansion,
    private val scope: CoroutineScope,
) {
    private val progress = Animatable(if (host.expanded) 1f else 0f).apply {
        // The quiet spring is near-critical, not critical: bounds stop it exactly at the ends
        // instead of dipping below 0 (which would flip [renderFull] for a frame).
        updateBounds(lowerBound = 0f, upperBound = 1f)
    }
    private val opening: State<Boolean> = derivedStateOf { progress.value > 0f }
    private var collapsedPx = 0
    private var fullPx = 0

    /** Gates the collapse scroll-back; refreshed from composition by [rememberClampExpansion]. */
    internal var reducedMotion = false

    /** The target state: true from the tap on "Show more" until the tap on "Show less". */
    val expanded: Boolean get() = host.expanded

    /** The body renders unclamped: expanded, or still springing shut. */
    val renderFull: Boolean get() = host.expanded || opening.value

    /** Displayed height for this measure pass. Reads [progress], so it re-measures per frame. */
    fun height(collapsed: Int, full: Int): Int {
        collapsedPx = collapsed
        fullPx = full
        return interpolate(progress.value)
    }

    fun toggle() {
        scope.launch {
            if (host.expanded) host.revealTop(animate = !reducedMotion)
            host.expanded = !host.expanded
        }
    }

    internal suspend fun settle(target: Boolean, reduced: Boolean) {
        val to = if (target) 1f else 0f
        if (progress.value == to && !progress.isRunning) return
        // One frame for the full render to be measured, so [fullPx] is the real target height
        // before the first step is reported to the list.
        withFrameNanos { }
        var last = interpolate(progress.value)
        if (reduced) {
            progress.snapTo(to)
            host.onAnimatedResize(interpolate(to) - last)
            return
        }
        progress.animateTo(to, HortayMotion.quietSpatial()) {
            val now = interpolate(value)
            host.onAnimatedResize(now - last)
            last = now
        }
    }

    private fun interpolate(p: Float): Int = clampHeight(collapsedPx, fullPx, p)
}

/**
 * Clips only the BOTTOM edge of the content to this node's (animated) height. A full
 * `clipToBounds` would also cut what a text legitimately draws past its top and sides — the
 * padded pressed-link highlight on the first line — on every clamped post at rest.
 */
internal fun Modifier.clipBottomEdge(): Modifier = drawWithContent {
    clipRect(left = -size.width, top = -size.height, right = size.width * 2f, bottom = size.height) {
        this@drawWithContent.drawContent()
    }
}

/** `collapsed → full` at [progress] in `[0, 1]`, rounded to whole pixels. */
internal fun clampHeight(collapsed: Int, full: Int, progress: Float): Int {
    val p = progress.coerceIn(0f, 1f)
    if (full <= collapsed) return full
    return collapsed + ((full - collapsed) * p).roundToInt()
}

/**
 * The [ClampExpansion] of one clamped body. With a row [InlineExpansion] in scope the state is
 * the row's (it survives scrolling); otherwise a local flag keyed on [localKey] (a different
 * text starts collapsed, as before).
 */
@Composable
internal fun rememberClampExpansion(localKey: Any): ClampExpansion =
    rememberClampExpansion(LocalInlineExpansion.current ?: remember(localKey) { LocalOnlyExpansion() })

@Composable
private fun rememberClampExpansion(host: InlineExpansion): ClampExpansion {
    val scope = rememberCoroutineScope()
    val expansion = remember(host) { ClampExpansion(host, scope) }
    val reduced = rememberReducedMotion()
    SideEffect { expansion.reducedMotion = reduced }
    val target = expansion.expanded
    LaunchedEffect(expansion, target) { expansion.settle(target, reduced) }
    return expansion
}
