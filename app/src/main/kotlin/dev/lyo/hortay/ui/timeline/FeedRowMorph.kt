package dev.lyo.hortay.ui.timeline

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.withFrameNanos
import dev.lyo.hortay.data.FeedView
import dev.lyo.hortay.ui.theme.HortayMotion
import kotlin.math.roundToInt

/**
 * What one feed row draws: the bare card (Cards view) or one of the two headline rows. One
 * kind per [FeedView]: a row changes kind only on a view switch.
 */
internal enum class FeedRowKind { Card, List, BigPhoto }

internal fun feedRowKind(view: FeedView): FeedRowKind = when (view) {
    FeedView.Cards -> FeedRowKind.Card
    FeedView.List -> FeedRowKind.List
    FeedView.BigPhotos -> FeedRowKind.BigPhoto
}

/**
 * The height and timing of one row's morph on a view switch.
 *
 * The row's displayed height is `lerp(from, to, progress)`: `from` is the height the row had
 * on screen when the morph began (mid-flight included, so an interrupted morph turns around
 * without a jump), `to` the measured height of the new state's content. Read in the row's
 * measure pass ([height]), so an animation frame re-measures, never recomposes — the house
 * in-place expansion ("In-place post expansion" in ARCHITECTURE.md), generalised from a
 * clamped body to a whole row. The crossfade runs on the row's `Transition` alongside.
 *
 * Between the composition that switches the target and the first animation frame, the row
 * holds its old height ([target] differs from the kind the running morph is heading to):
 * without that freeze the new content's height would show for one frame before the spring
 * starts from the old one.
 *
 * The list is never scrolled from here: it anchors a view switch itself ([pinForViewSwitch]).
 */
@Stable
internal class FeedRowMorph(initialKind: FeedRowKind) {
    private val progress = Animatable(1f).apply { updateBounds(lowerBound = 0f, upperBound = 1f) }
    private val running: State<Boolean> = derivedStateOf { progress.value < 1f }

    /** The kind the latest composition asked for; written from composition's apply phase. */
    internal var target: FeedRowKind = initialKind

    /** The kind the morph (running or settled) is heading to. */
    private var heading: FeedRowKind = initialKind
    private var fromPx = 0

    /** Last height the row was laid out at; the start point of the next morph. */
    internal var displayedPx = 0

    /** Natural height of each kind's content, as last measured. Plain: read in measure only. */
    internal val contentPx = IntArray(FeedRowKind.entries.size)

    /** True while a morph is in flight: the row must stay wrapped until it lands. */
    val isMorphing: Boolean get() = running.value

    /**
     * Height for this measure pass, given the content's [natural] height. At rest the row is
     * exactly its content (an edit or a settling emoji resizes it at once).
     */
    fun height(natural: Int): Int {
        val p = progress.value
        val h = when {
            target != heading && displayedPx > 0 -> displayedPx
            p >= 1f -> contentPx[heading.ordinal].takeIf { it > 0 } ?: natural
            else -> current(p)
        }
        displayedPx = h
        return h
    }

    /** `from → to` at [p]; `to` falls back to `from` until the new content is measured. */
    private fun current(p: Float): Int {
        val to = contentPx[heading.ordinal].takeIf { it > 0 } ?: fromPx
        return fromPx + ((to - fromPx) * p.coerceIn(0f, 1f)).roundToInt()
    }

    /** Morph to [kind]; a no-op when the row is already heading there. */
    suspend fun run(kind: FeedRowKind, reduced: Boolean) {
        if (kind == heading) return
        heading = kind
        fromPx = displayedPx
        progress.snapTo(0f)
        // One frame for the new content to be composed and measured, so the spring heads
        // for its real height from the first step.
        withFrameNanos { }
        if (reduced || fromPx == 0) {
            progress.snapTo(1f)
            return
        }
        progress.animateTo(1f, HortayMotion.quietSpatial())
    }
}
