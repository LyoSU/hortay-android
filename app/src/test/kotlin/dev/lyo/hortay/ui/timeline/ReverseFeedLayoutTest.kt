package dev.lyo.hortay.ui.timeline

import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import dev.lyo.hortay.data.FeedOrder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ReverseFeedLayoutTest {

    // reverseLayout

    @Test
    fun `OldestUnreadFirst reverseLayout is true`() {
        assertEquals(true, FeedOrder.OldestUnreadFirst.reverseLayout)
    }

    @Test
    fun `Newest reverseLayout is false`() {
        assertEquals(false, FeedOrder.Newest.reverseLayout)
    }

    // shouldLoadOlder — fires near the older (high-index) edge

    @Test
    fun `shouldLoadOlder true when lastVisible is within threshold of total`() {
        assertEquals(true, shouldLoadOlder(lastVisible = 99, total = 100, threshold = 5))
    }

    @Test
    fun `shouldLoadOlder true when lastVisible equals total minus threshold exactly`() {
        assertEquals(true, shouldLoadOlder(lastVisible = 95, total = 100, threshold = 5))
    }

    @Test
    fun `shouldLoadOlder false when lastVisible is far from the older edge`() {
        assertEquals(false, shouldLoadOlder(lastVisible = 10, total = 100, threshold = 5))
    }

    // guards

    @Test
    fun `shouldLoadOlder false when total is zero`() {
        assertEquals(false, shouldLoadOlder(lastVisible = 0, total = 0, threshold = 5))
    }

    @Test
    fun `shouldLoadOlder false when lastVisible is negative`() {
        assertEquals(false, shouldLoadOlder(lastVisible = -1, total = 100, threshold = 5))
    }

    // showsHeaderPadding — a 100 px header over a 1000 px viewport, 60 px of bottom padding

    private fun layout(reversed: Boolean, vararg rows: Pair<Int, Int>) = object : LazyListLayoutInfo {
        override val visibleItemsInfo = rows.mapIndexed { at, (top, height) ->
            object : LazyListItemInfo {
                override val index = at
                override val key: Any = at
                override val offset = top
                override val size = height
            }
        }
        override val viewportStartOffset = if (reversed) -60 else -100
        override val viewportEndOffset = if (reversed) 940 else 900
        override val totalItemsCount = rows.size
        override val reverseLayout = reversed
    }

    @Test
    fun `a list at its top shows the header's padding`() {
        assertEquals(true, layout(reversed = false, 0 to 700, 700 to 700).showsHeaderPadding(100f))
        assertEquals(true, layout(reversed = true, 0 to 500, 500 to 340).showsHeaderPadding(100f))
    }

    @Test
    fun `a list left just under its top still shows most of the padding`() {
        assertEquals(true, layout(reversed = false, -30 to 700, 670 to 700).showsHeaderPadding(100f))
    }

    @Test
    fun `past half the header the padding counts as scrolled away`() {
        assertEquals(false, layout(reversed = false, -60 to 700, 640 to 700).showsHeaderPadding(100f))
        assertEquals(false, layout(reversed = true, 0 to 500, 500 to 400).showsHeaderPadding(100f))
    }

    @Test
    fun `a list further down shows none of it`() {
        assertEquals(false, layout(reversed = false, -400 to 700, 300 to 700).showsHeaderPadding(100f))
        assertEquals(false, layout(reversed = true, -200 to 700, 500 to 700).showsHeaderPadding(100f))
    }

    @Test
    fun `a short reversed list sits at the bottom, far from the header`() {
        assertEquals(true, layout(reversed = true, 0 to 200).showsHeaderPadding(100f))
    }

    @Test
    fun `with no row laid out the padding is on screen`() {
        assertEquals(true, layout(reversed = false).showsHeaderPadding(100f))
    }
}
