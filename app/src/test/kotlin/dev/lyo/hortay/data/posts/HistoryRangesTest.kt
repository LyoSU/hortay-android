package dev.lyo.hortay.data.posts

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * [HistoryRanges]: contiguous history runs merge only when they overlap, a new head run
 * closes the previous one unless it reaches it, and the gaps between runs are reported
 * newest first.
 */
class HistoryRangesTest {

    private val chat = -100L

    @Test
    fun `disjoint runs stay apart and report the gap between them`() {
        val ranges = HistoryRanges()
        ranges.recordHead(chat, low = 90, high = 100)
        ranges.record(chat, low = 40, high = 50)

        assertEquals(listOf(HistoryRange(90, 100, open = true), HistoryRange(40, 50)), ranges.of(chat))
        assertEquals(listOf(HistoryGap(newerRangeLow = 90, olderRangeHigh = 50)), ranges.gaps(chat))
    }

    @Test
    fun `an overlapping page merges runs and closes the gap`() {
        val ranges = HistoryRanges()
        ranges.recordHead(chat, low = 90, high = 100)
        ranges.record(chat, low = 40, high = 50)

        ranges.record(chat, low = 50, high = 90)

        assertEquals(listOf(HistoryRange(40, 100, open = true)), ranges.of(chat))
        assertEquals(emptyList<HistoryGap>(), ranges.gaps(chat))
    }

    @Test
    fun `ids that are merely adjacent do not merge`() {
        // Channel ids skip deleted messages: 89 missing next to 90 proves nothing.
        val ranges = HistoryRanges()
        ranges.recordHead(chat, low = 90, high = 100)
        ranges.record(chat, low = 80, high = 89)

        assertEquals(2, ranges.of(chat).size)
    }

    @Test
    fun `a new head that misses the old one closes it at its last known newest id`() {
        val ranges = HistoryRanges()
        ranges.recordHead(chat, low = 90, high = 100)

        ranges.recordHead(chat, low = 150, high = 200)

        assertEquals(listOf(HistoryRange(150, 200, open = true), HistoryRange(90, 100, open = false)), ranges.of(chat))
        assertEquals(listOf(HistoryGap(newerRangeLow = 150, olderRangeHigh = 100)), ranges.gaps(chat))
    }

    @Test
    fun `a new head that reaches the old one stays one open run`() {
        val ranges = HistoryRanges()
        ranges.recordHead(chat, low = 90, high = 100)

        ranges.recordHead(chat, low = 95, high = 130)

        assertEquals(listOf(HistoryRange(90, 130, open = true)), ranges.of(chat))
    }

    @Test
    fun `a wide page swallows several runs at once`() {
        val ranges = HistoryRanges()
        ranges.record(chat, low = 10, high = 20)
        ranges.record(chat, low = 30, high = 40)
        ranges.record(chat, low = 50, high = 60)

        ranges.record(chat, low = 15, high = 55)

        assertEquals(listOf(HistoryRange(10, 60)), ranges.of(chat))
    }

    @Test
    fun `containing finds the run of an id and clear wipes every chat`() {
        val ranges = HistoryRanges()
        ranges.record(chat, low = 40, high = 50)
        ranges.record(-200L, low = 1, high = 2)

        assertEquals(HistoryRange(40, 50), ranges.containing(chat, 45))
        assertNull(ranges.containing(chat, 51))

        ranges.clear()
        assertEquals(emptyList<HistoryRange>(), ranges.of(chat))
        assertEquals(emptyList<HistoryRange>(), ranges.of(-200L))
    }
}
