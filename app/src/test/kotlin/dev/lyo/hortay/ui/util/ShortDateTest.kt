package dev.lyo.hortay.ui.util

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Calendar-day bucketing behind [ShortDateFormatter]: dates in the zone, not 24 h spans. */
class ShortDateTest {

    private val kyiv = ZoneId.of("Europe/Kyiv")
    private val now = at(2026, 12, 5, 0, 30)

    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int, zone: ZoneId = kyiv): Long =
        ZonedDateTime.of(y, m, d, h, min, 0, 0, zone).toInstant().toEpochMilli()

    @Test
    fun `earlier today is Today`() {
        assertEquals(DayBucket.Today, dayBucket(at(2026, 12, 5, 0, 1), now, kyiv))
    }

    @Test
    fun `an hour ago across midnight is Yesterday`() {
        assertEquals(DayBucket.Yesterday, dayBucket(at(2026, 12, 4, 23, 30), now, kyiv))
    }

    @Test
    fun `the start of yesterday is Yesterday and the day before is ThisYear`() {
        assertEquals(DayBucket.Yesterday, dayBucket(at(2026, 12, 4, 0, 0), now, kyiv))
        assertEquals(DayBucket.ThisYear, dayBucket(at(2026, 12, 3, 23, 59), now, kyiv))
    }

    @Test
    fun `a previous year is OtherYear even when it was yesterday's date last year`() {
        assertEquals(DayBucket.OtherYear, dayBucket(at(2025, 12, 4, 12, 0), now, kyiv))
    }

    @Test
    fun `yesterday on January 1st is Yesterday, not OtherYear`() {
        val newYear = at(2027, 1, 1, 9, 0)
        assertEquals(DayBucket.Yesterday, dayBucket(at(2026, 12, 31, 22, 0), newYear, kyiv))
    }

    @Test
    fun `a time ahead of now never reads as Today`() {
        assertEquals(DayBucket.ThisYear, dayBucket(at(2026, 12, 6, 10, 0), now, kyiv))
        assertEquals(DayBucket.OtherYear, dayBucket(at(2027, 1, 2, 10, 0), now, kyiv))
    }

    @Test
    fun `buckets follow the zone, not UTC`() {
        // 23:30 UTC on Dec 4 is 01:30 on Dec 5 in Kyiv: today there, yesterday in UTC.
        val instant = at(2026, 12, 4, 23, 30, ZoneId.of("UTC"))
        val nowKyiv = at(2026, 12, 5, 10, 0)
        assertEquals(DayBucket.Today, dayBucket(instant, nowKyiv, kyiv))
        assertEquals(DayBucket.Yesterday, dayBucket(instant, nowKyiv, ZoneId.of("UTC")))
    }
}
