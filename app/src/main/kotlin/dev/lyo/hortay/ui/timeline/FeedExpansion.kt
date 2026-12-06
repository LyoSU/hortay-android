package dev.lyo.hortay.ui.timeline

import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.lyo.hortay.ui.text.InlineExpansion
import dev.lyo.hortay.ui.theme.HortayMotion

/**
 * Screen-level memory of which post rows the reader expanded in place ("Show more"), plus the
 * list wiring the animation needs. One per post list — the merged feed ([TimelineFeedColumn]),
 * the channel screen and the guest channel screen — held with plain `remember` next to the
 * list's [LazyListState]: a lazy row is disposed when it scrolls away, so the flag has to live
 * above it, but like the rest of the navigation state it is not saved across process death
 * (cold launch lands on a collapsed feed by design, see "Hard rules → Compose").
 *
 * Each row gets its own [InlineExpansion] ([row]) with its own snapshot state, so toggling
 * one post recomposes that post only. Bounded by [ExpandedRowMemory]: only expanded keys are
 * kept, at most [EXPANDED_ROWS_CAP], the oldest expansion forgotten first.
 */
@Stable
internal class FeedExpansion(private val listState: LazyListState) {
    private val memory = ExpandedRowMemory()

    /** The [InlineExpansion] of the row keyed [key] (the lazy item key). */
    fun row(key: Any): InlineExpansion = Row(key)

    private inner class Row(private val key: Any) : InlineExpansion {
        private var state by mutableStateOf(key in memory)

        override var expanded: Boolean
            get() = state
            set(value) {
                state = value
                memory.set(key, value)
            }

        /**
         * "Show less" on a post whose top has scrolled away: scroll the list until the card's
         * top edge sits at the visible start (below the top chrome / content padding), THEN let
         * the body collapse. Collapsing first would pull the next posts up under the reader —
         * in the forward feed the list's anchor item would even shrink below its own scroll
         * offset and land the reader somewhere in the posts after it.
         */
        override suspend fun revealTop(animate: Boolean) = listState.revealRowTop(key, animate)

        /**
         * The chat-style feed lays rows out from the BOTTOM ([LazyListState] anchors the
         * bottom-most visible row), so a row that grows keeps its bottom edge and pushes its
         * header UP. Scrolling forward by the same amount moves the content back down: the
         * header stays put and the text grows toward the reader, as in the forward feed, where
         * the row's top is already the fixed edge and nothing is needed.
         */
        override fun onAnimatedResize(deltaPx: Int) = listState.followAnimatedResize(deltaPx)
    }
}

/**
 * Scrolls the row keyed [key] until its top edge sits at the visible start (below the top
 * chrome / content padding). No-op when the row is not laid out or its top is already in view.
 * Used by the in-place "Show more" of a list ([FeedExpansion]).
 */
internal suspend fun LazyListState.revealRowTop(key: Any, animate: Boolean) {
    val info = layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.key == key } ?: return
    val delta = revealTopScrollDelta(
        itemOffset = item.offset,
        itemSize = item.size,
        visibleStart = info.viewportStartOffset + info.beforeContentPadding,
        visibleEnd = info.viewportEndOffset - info.afterContentPadding,
        reverseLayout = info.reverseLayout,
    )
    if (delta == 0) return
    if (animate) {
        animateScrollBy(delta.toFloat(), HortayMotion.quietSpatial())
    } else {
        scrollBy(delta.toFloat())
    }
}

/**
 * Keeps a resizing row's header in place in a bottom-anchored (reverse) list: scrolls forward
 * by the row's growth this frame. A forward list anchors the row's top already: no-op.
 */
internal fun LazyListState.followAnimatedResize(deltaPx: Int) {
    if (deltaPx != 0 && layoutInfo.reverseLayout) dispatchRawDelta(deltaPx.toFloat())
}

/** The [FeedExpansion] of the list driven by [listState]. */
@Composable
internal fun rememberFeedExpansion(listState: LazyListState): FeedExpansion =
    remember(listState) { FeedExpansion(listState) }

/**
 * Bounded set of expanded row keys, oldest expansion first. Collapsing removes the key, so
 * only expanded rows are ever held; past [cap] the oldest one is forgotten (its row, if still
 * composed, stays expanded until it scrolls away).
 */
internal class ExpandedRowMemory(private val cap: Int = EXPANDED_ROWS_CAP) {
    private val keys = LinkedHashSet<Any>()

    val size: Int get() = keys.size

    operator fun contains(key: Any): Boolean = key in keys

    fun set(key: Any, expanded: Boolean) {
        keys.remove(key)
        if (!expanded) return
        keys.add(key)
        val oldest = keys.iterator()
        while (keys.size > cap && oldest.hasNext()) {
            oldest.next()
            oldest.remove()
        }
    }
}

/** How many expanded posts a list remembers. */
internal const val EXPANDED_ROWS_CAP = 64
