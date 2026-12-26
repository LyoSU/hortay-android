package dev.lyo.hortay.ui.timeline

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class FeedSnapOffsetTest {
    private fun forward(vararg rows: SnapRow) = directionalSnapOffset(rows.toList(), 0, 1000, forward = true)
    private fun back(vararg rows: SnapRow) = directionalSnapOffset(rows.toList(), 0, 1000, forward = false)

    @Test
    fun `a fling lands on the next post`() =
        assertEquals(400, forward(SnapRow(3, -100, 500), SnapRow(4, 400, 800)))

    @Test
    fun `a post taller than the screen is paged, not skipped`() =
        assertEquals(900, forward(SnapRow(3, 0, 5000)))

    @Test
    fun `the last page of a tall post stops at its end`() =
        assertEquals(700, forward(SnapRow(3, -4300, 5000)))

    @Test
    fun `backward returns to the top of a post, a page at most`() {
        assertEquals(-300, back(SnapRow(3, -300, 800), SnapRow(4, 500, 800)))
        assertEquals(-900, back(SnapRow(3, -3000, 5000)))
    }

    @Test
    fun `backward from the top of a post goes to the previous one when it is laid out`() {
        assertEquals(-600, back(SnapRow(2, -600, 600), SnapRow(3, 0, 800)))
        assertEquals(0, back(SnapRow(0, 0, 800)))
    }
}
