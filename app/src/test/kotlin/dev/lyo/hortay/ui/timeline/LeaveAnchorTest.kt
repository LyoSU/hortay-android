package dev.lyo.hortay.ui.timeline

import androidx.compose.foundation.lazy.LazyListItemInfo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class LeaveAnchorTest {
    private fun row(at: Int, itemKey: Any, top: Int) = object : LazyListItemInfo {
        override val index: Int = at
        override val key: Any = itemKey
        override val offset: Int = top
        override val size: Int = 100
    }

    private val boundary = FeedItem.Boundary(epoch = 3L).key

    @Test
    fun `the first visible post is kept with its offset`() {
        assertEquals(FeedScrollAnchor("a", 40), leaveAnchorOf(listOf(row(5, "a", -40), row(6, "b", 60)), 5))
    }

    @Test
    fun `the unread divider is skipped for the post after it`() {
        assertEquals(FeedScrollAnchor("b", 0), leaveAnchorOf(listOf(row(5, boundary, -10), row(6, "b", 90)), 5))
    }

    @Test
    fun `a row wholly under the top padding is not the anchor`() {
        assertEquals(FeedScrollAnchor("b", 5), leaveAnchorOf(listOf(row(4, "a", -105), row(5, "b", -5)), 5))
    }

    @Test
    fun `no post on screen gives no anchor`() {
        assertNull(leaveAnchorOf(emptyList(), 0))
        assertNull(leaveAnchorOf(listOf(row(0, boundary, 0)), 0))
    }
}
