package dev.lyo.hortay.ui.timeline

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FeedExpansionTest {

    // ---- ExpandedRowMemory ----

    @Test fun `expanding remembers the key and collapsing forgets it`() {
        val memory = ExpandedRowMemory(cap = 4)
        memory.set("a", expanded = true)
        assertTrue("a" in memory)
        memory.set("a", expanded = false)
        assertFalse("a" in memory)
        assertEquals(0, memory.size)
    }

    @Test fun `collapsing an unknown key is a no-op`() {
        val memory = ExpandedRowMemory(cap = 4)
        memory.set("a", expanded = false)
        assertEquals(0, memory.size)
    }

    @Test fun `past the cap the oldest expansion is forgotten first`() {
        val memory = ExpandedRowMemory(cap = 2)
        memory.set("a", expanded = true)
        memory.set("b", expanded = true)
        memory.set("c", expanded = true)
        assertEquals(2, memory.size)
        assertFalse("a" in memory)
        assertTrue("b" in memory)
        assertTrue("c" in memory)
    }

    @Test fun `expanding again refreshes a key so it outlives newer ones`() {
        val memory = ExpandedRowMemory(cap = 2)
        memory.set("a", expanded = true)
        memory.set("b", expanded = true)
        memory.set("a", expanded = true)
        memory.set("c", expanded = true)
        assertTrue("a" in memory)
        assertFalse("b" in memory)
        assertTrue("c" in memory)
    }

    @Test fun `default cap bounds a long session`() {
        val memory = ExpandedRowMemory()
        repeat(EXPANDED_ROWS_CAP * 3) { memory.set("k$it", expanded = true) }
        assertEquals(EXPANDED_ROWS_CAP, memory.size)
        assertTrue("k${EXPANDED_ROWS_CAP * 3 - 1}" in memory)
        assertFalse("k0" in memory)
    }

    // ---- revealTopScrollDelta ----

    @Test fun `forward - top in view needs no scroll`() {
        assertEquals(0, revealTopScrollDelta(itemOffset = 120, itemSize = 3000, visibleStart = 0, visibleEnd = 1800, reverseLayout = false))
    }

    @Test fun `forward - top exactly at the visible start needs no scroll`() {
        assertEquals(0, revealTopScrollDelta(itemOffset = 0, itemSize = 3000, visibleStart = 0, visibleEnd = 1800, reverseLayout = false))
    }

    @Test fun `forward - top scrolled away scrolls backward by the hidden part`() {
        assertEquals(-900, revealTopScrollDelta(itemOffset = -900, itemSize = 3000, visibleStart = 0, visibleEnd = 1800, reverseLayout = false))
    }

    @Test fun `forward - a top hidden within the slack is left alone`() {
        assertEquals(0, revealTopScrollDelta(itemOffset = -6, itemSize = 3000, visibleStart = 0, visibleEnd = 1800, reverseLayout = false, slackPx = 8))
    }

    @Test fun `reverse - top in view needs no scroll`() {
        // Offsets grow from the bottom: the row spans 200..1500 of an 1800 px viewport.
        assertEquals(0, revealTopScrollDelta(itemOffset = 200, itemSize = 1300, visibleStart = 0, visibleEnd = 1800, reverseLayout = true))
    }

    @Test fun `reverse - top past the visible end scrolls forward by the hidden part`() {
        // The row's top sits 700 px above the viewport's top edge.
        assertEquals(700, revealTopScrollDelta(itemOffset = 500, itemSize = 2000, visibleStart = 0, visibleEnd = 1800, reverseLayout = true))
    }

    @Test fun `reverse - a row partly below the bottom with its top in view needs no scroll`() {
        assertEquals(0, revealTopScrollDelta(itemOffset = -400, itemSize = 1500, visibleStart = 0, visibleEnd = 1800, reverseLayout = true))
    }
}
