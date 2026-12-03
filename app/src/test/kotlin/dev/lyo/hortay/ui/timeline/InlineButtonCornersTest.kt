package dev.lyo.hortay.ui.timeline

import dev.lyo.hortay.ui.timeline.InlineButtonCorners.BottomBoth
import dev.lyo.hortay.ui.timeline.InlineButtonCorners.BottomEnd
import dev.lyo.hortay.ui.timeline.InlineButtonCorners.BottomStart
import dev.lyo.hortay.ui.timeline.InlineButtonCorners.None
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class InlineButtonCornersTest {

    /** Corner sets of a whole keyboard, given each row's size. */
    private fun grid(vararg rowSizes: Int): List<List<InlineButtonCorners>> =
        rowSizes.mapIndexed { r, size ->
            List(size) { c -> inlineButtonCorners(r, c, rowSizes.size, size) }
        }

    @Test
    fun singleButtonTakesBothLargeBottomCorners() {
        assertEquals(listOf(listOf(BottomBoth)), grid(1))
    }

    @Test
    fun singleRowRoundsOnlyItsOuterBottomCorners() {
        assertEquals(listOf(listOf(BottomStart, None, BottomEnd)), grid(3))
        assertEquals(listOf(listOf(BottomStart, BottomEnd)), grid(2))
    }

    @Test
    fun firstAndMiddleRowsKeepTheSmallRadiusEverywhere() {
        assertEquals(
            listOf(
                listOf(None, None, None),
                listOf(None, None, None),
                listOf(BottomStart, None, BottomEnd),
            ),
            grid(3, 3, 3),
        )
    }

    @Test
    fun twoByTwoGridRoundsTheLastRowOnly() {
        assertEquals(
            listOf(
                listOf(None, None),
                listOf(BottomStart, BottomEnd),
            ),
            grid(2, 2),
        )
    }

    @Test
    fun loneButtonInTheLastRowTakesBothBottomCorners() {
        assertEquals(
            listOf(
                listOf(None, None, None),
                listOf(BottomBoth),
            ),
            grid(3, 1),
        )
    }

    @Test
    fun singleColumnRoundsOnlyTheLastButton() {
        assertEquals(
            listOf(listOf(None), listOf(None), listOf(BottomBoth)),
            grid(1, 1, 1),
        )
    }
}
