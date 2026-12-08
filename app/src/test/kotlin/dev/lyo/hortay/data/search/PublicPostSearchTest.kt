package dev.lyo.hortay.data.search

import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PublicPostSearchTest {
    private fun limits(daily: Int, remaining: Int, nextIn: Int, free: Boolean) =
        TdApi.PublicPostSearchLimits(daily, remaining, nextIn, 10L, free)

    @Test
    fun `new query with free queries left is free`() {
        // Measured on a device: a new query reports is_current_query_free = false while 10 of 10 remain.
        assertEquals(PublicSearchQuota.Free(remaining = 10, daily = 10), limits(10, 10, 0, free = false).toQuota())
    }

    @Test
    fun `repeat of a searched query is free with none left`() {
        assertEquals(PublicSearchQuota.Free(remaining = 0, daily = 10), limits(10, 0, 3600, free = true).toQuota())
    }

    @Test
    fun `no free query left is exhausted with the wait`() {
        assertEquals(PublicSearchQuota.Exhausted(5400), limits(10, 0, 5400, free = false).toQuota())
    }

    @Test
    fun `a free query that may not go yet is exhausted`() {
        assertEquals(PublicSearchQuota.Exhausted(30), limits(10, 3, 30, free = false).toQuota())
    }

    @Test
    fun `tag queries`() {
        assertTrue(PublicPostSearch.isTagQuery("#news"))
        assertTrue(PublicPostSearch.isTagQuery("\$TON"))
        assertFalse(PublicPostSearch.isTagQuery("#"))
        assertFalse(PublicPostSearch.isTagQuery("#two words"))
        assertFalse(PublicPostSearch.isTagQuery("news"))
    }
}
