package dev.lyo.hortay.ui.channels

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.Calendar
import java.util.TimeZone

class HiddenUntilSpanTest {

    private val zone = TimeZone.getTimeZone("UTC")

    private fun at(day: Int, hour: Int, minute: Int = 0): Long =
        Calendar.getInstance(zone).apply {
            clear()
            set(2026, Calendar.DECEMBER, day, hour, minute)
        }.timeInMillis

    @Test
    fun `an end later today names the time`() {
        assertEquals(HiddenUntilSpan.Today, hiddenUntilSpan(at(2, 23, 59), at(2, 10), zone))
    }

    @Test
    fun `an end within the next six days names the weekday`() {
        assertEquals(HiddenUntilSpan.ThisWeek, hiddenUntilSpan(at(3, 0), at(2, 10), zone))
        assertEquals(HiddenUntilSpan.ThisWeek, hiddenUntilSpan(at(8, 23), at(2, 10), zone))
    }

    @Test
    fun `an end a week or more away names the date`() {
        assertEquals(HiddenUntilSpan.Later, hiddenUntilSpan(at(9, 0), at(2, 10), zone))
    }
}
