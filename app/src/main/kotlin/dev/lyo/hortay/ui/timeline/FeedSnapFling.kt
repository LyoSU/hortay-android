package dev.lyo.hortay.ui.timeline

import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.snapping.SnapLayoutInfoProvider
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * Snap-fling tuned for a Twitter-style mixed-height feed.
 *
 * The stock [rememberSnapFlingBehavior] with `SnapPosition.Start` is great for
 * fixed-size cards (Reels, Stories, full-page Pager) but actively user-hostile
 * for a feed where post heights vary — including posts taller than the viewport.
 * Three reported failures all share the well-known anti-pattern of CSS
 * `scroll-snap-type: y mandatory` for variable-height content (MDN, CSS-Tricks):
 *
 *   1. **Tall posts become unreadable on small flings.** Any micro-fling started
 *      from inside a post bigger than the viewport snaps either back to the
 *      post's top or forward to the next post's top — there's no way to settle
 *      the viewport on the middle of a long post to read a paragraph.
 *   2. **"Snap-back" on gentle flings.** With the default approach + nearest-
 *      target snap, a forward fling whose decay undershoots the next item
 *      gets yanked *back* to the current item. The user reads this as "the
 *      scroll resisted me — I had to flick harder".
 *   3. **Multi-item overshoots.** A hard fling can skip several posts in one
 *      gesture. Acceptable for Reels (every item is the same height); jarring
 *      for a chat-style feed where each post is a deliberate stopping point.
 *
 * This helper applies the discrete-swipe / paginator model — the same idiom
 * Instagram applies to its main feed when snap-scroll is on:
 *
 *   • Below [minSnapVelocityDp]: no snap. Treats very gentle drag-releases
 *     as position nudges, not advance-intent. Default decay-fling handles them
 *     so the user can read mid-post or finely position the viewport.
 *   • Otherwise: directional one-step commit through [DirectionalSnapInfoProvider].
 *     On a shorter post, forward velocity advances to the next post's top,
 *     backward retreats one. On a *tall* post (anchor doesn't have a visible
 *     successor in the layout window), forward velocity pages down by most of a
 *     viewport within the post; the next fling commits the next post once it appears
 *     in the layout's visible-items window. No snap-back, no multi-item
 *     overshoots regardless of fling strength.
 *
 * Drag scrolling stays free regardless; only the fling animation is affected.
 *
 * `★ Why a delegating FlingBehavior over a single custom SnapLayoutInfoProvider`
 * The low-velocity gate needs to fall through to a *decay-fling* (no snap
 * animation at all), not a snap-fling with zero offset. A snap fling with
 * calculateSnapOffset = 0 still animates "to current position" (eats the
 * inertia immediately), which feels grabbed. A real decay fling carries the
 * gesture's energy through to a natural settle. Picking the whole fling-
 * behavior at gesture start is one branch, no shared state.
 */
@Composable
fun rememberFeedSnapFlingBehavior(
    lazyListState: LazyListState,
    minSnapVelocityDp: Float = MIN_SNAP_VELOCITY_DP,
): FlingBehavior {
    val provider = remember(lazyListState) { DirectionalSnapInfoProvider(lazyListState) }
    val snapFling = rememberSnapFlingBehavior(snapLayoutInfoProvider = provider)
    val defaultFling = ScrollableDefaults.flingBehavior()
    val minVelocityPx = with(LocalDensity.current) { minSnapVelocityDp.dp.toPx() }

    return remember(snapFling, defaultFling, minVelocityPx) {
        FeedSnapFlingBehavior(
            snapFling = snapFling,
            defaultFling = defaultFling,
            minVelocityPx = minVelocityPx,
        )
    }
}

private class FeedSnapFlingBehavior(
    private val snapFling: FlingBehavior,
    private val defaultFling: FlingBehavior,
    private val minVelocityPx: Float,
) : FlingBehavior {
    override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
        // Velocity gate is the only fallthrough: below intent-level threshold,
        // settle naturally (default decay); above it, commit through snap.
        // Tall-post handling lives inside [DirectionalSnapInfoProvider] — its
        // forward-snap fallback is the page-down idiom: a strong fling inside a
        // tall post advances most of a viewport, not several posts. The earlier tall-post
        // bypass here let strong flings escape to free decay and pole-vault
        // over 4-5 posts on hard flicks, which broke the snap-scroll contract
        // (one swipe = one logical step).
        val behavior = if (abs(initialVelocity) >= minVelocityPx) snapFling else defaultFling
        return with(behavior) { performFling(initialVelocity) }
    }
}

/**
 * Custom snap provider that commits exactly one post per fling in the
 * direction the user flung. Replaces Compose's default
 * `SnapLayoutInfoProvider(state, SnapPosition.Start)`, which picks the
 * *nearest* item to the fling-decayed landing position — that's what
 * produces the "I flung forward but it snapped back to current" feel for
 * undershot flings, and the "I flicked hard and skipped 4 posts" feel for
 * overshot ones. Setting `calculateApproachOffset = 0` collapses the
 * algorithm into a single decisive snap animation from gesture lift to the
 * chosen target — no decay phase to deceive the target picker.
 */
private class DirectionalSnapInfoProvider(
    private val state: LazyListState,
) : SnapLayoutInfoProvider {

    override fun calculateApproachOffset(velocity: Float, decayOffset: Float): Float = 0f

    override fun calculateSnapOffset(velocity: Float): Float {
        val layout = state.layoutInfo
        val visible = layout.visibleItemsInfo
        if (visible.isEmpty() || velocity == 0f) return 0f
        return directionalSnapOffset(
            visible = visible.map(::snapRow),
            viewportTop = layout.viewportStartOffset,
            viewportSize = layout.viewportEndOffset - layout.viewportStartOffset,
            forward = velocity > 0f,
        ).toFloat()
    }
}

/** A laid-out row as [directionalSnapOffset] sees it. */
internal data class SnapRow(val index: Int, val offset: Int, val size: Int)

private fun snapRow(item: LazyListItemInfo) = SnapRow(item.index, item.offset, item.size)

/**
 * How far one fling scrolls: to the next row's top (forward) or back to the top of the row being
 * read, else the previous one's. Never more than [TALL_POST_PAGE] of the viewport, so a post
 * taller than the screen is paged through instead of being skipped past its unread rest.
 */
internal fun directionalSnapOffset(
    visible: List<SnapRow>,
    viewportTop: Int,
    viewportSize: Int,
    forward: Boolean,
): Int {
    // Anchor: the row being read, its top at or above the viewport's and its bottom past it.
    val anchor = visible.firstOrNull { it.offset <= viewportTop && it.offset + it.size > viewportTop }
        ?: visible.firstOrNull()
        ?: return 0
    val page = (viewportSize * TALL_POST_PAGE).toInt()
    return if (forward) {
        val next = visible.firstOrNull { it.index == anchor.index + 1 }
        // Next row on screen: everything of the anchor has been shown, go to it.
        next?.let { it.offset - viewportTop } ?: minOf(anchor.offset + anchor.size - viewportTop, page)
    } else if (anchor.offset < viewportTop) {
        maxOf(anchor.offset - viewportTop, -page)
    } else {
        visible.firstOrNull { it.index == anchor.index - 1 }?.let { it.offset - viewportTop } ?: 0
    }
}

/** Share of the viewport one fling moves inside a tall post; the rest stays as context. */
private const val TALL_POST_PAGE = 0.9f

/**
 * Velocity floor (dp/s) below which a fling is treated as a position nudge,
 * not a swipe-to-advance. Picked just above typical lift-finger residual
 * velocity (~200-400 dp/s) and well below an intentional swipe (~1000+ dp/s).
 * A deliberate one-finger advance comfortably clears 500 dp/s on most
 * hardware, so 400 strikes the right balance between "easy to trigger" and
 * "no phantom snaps on accidental nudges".
 */
private const val MIN_SNAP_VELOCITY_DP = 400f
