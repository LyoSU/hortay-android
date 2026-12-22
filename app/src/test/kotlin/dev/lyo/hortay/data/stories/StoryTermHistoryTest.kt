package dev.lyo.hortay.data.stories

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class StoryTermHistoryTest {

    private val day = 24L * 60 * 60 * 1000
    private val today = 20 * day

    private fun posts(dayStart: Long, count: Int, withWord: Int): Pair<List<Long>, List<Set<String>>> {
        val dates = (0 until count).map { dayStart + it * 60_000L }
        val tokens = (0 until count).map { i -> if (i < withWord) setOf("атаки", "own$i") else setOf("own$i") }
        return dates to tokens
    }

    @Test
    fun `earlier days count, the pass's own days and rare words do not`() {
        val h = StoryTermHistory(file = null)
        val (d1, t1) = posts(today - 2 * day, 10, withWord = 4)
        h.observe(d1, t1, nowMs = today)
        val (d2, t2) = posts(today, 6, withWord = 3)
        h.observe(d2, t2, nowMs = today)

        val bg = h.background(fromMs = today)
        assertEquals(10.0, bg.total, "today is the pass's own day")
        assertEquals(4.0, bg.df["атаки"])
        assertFalse("own1" in bg.df, "a word of one post is not kept")
        assertEquals(0.0, h.background(fromMs = today - 2 * day).total)
    }

    @Test
    fun `a day is replaced only by a pass that saw more of it, so passes never double count`() {
        val h = StoryTermHistory(file = null)
        val (d, t) = posts(today - day, 10, withWord = 4)
        repeat(3) { h.observe(d, t, nowMs = today) }
        h.observe(d.take(5), t.take(5), nowMs = today)
        assertEquals(10.0, h.background(today).total)
        assertEquals(4.0, h.background(today).df["атаки"])
    }

    @Test
    fun `a pass that began before a wipe writes nothing after it`() {
        val h = StoryTermHistory(file = null)
        val (d, t) = posts(today - day, 10, withWord = 4)
        val began = h.epoch
        h.wipe()
        h.observe(d, t, nowMs = today, since = began)
        assertEquals(0.0, h.background(today).total)
        h.observe(d, t, nowMs = today)
        assertEquals(10.0, h.background(today).total)
    }

    @Test
    fun `days older than a week fall out`() {
        val h = StoryTermHistory(file = null)
        val (d, t) = posts(today - StoryTermHistory.DAYS * day, 10, withWord = 4)
        h.observe(d, t, nowMs = today)
        assertEquals(0.0, h.background(today).total)
    }

    @Test
    fun `history survives a restart and logout wipes it`(@TempDir dir: File) {
        val file = File(dir, "terms.json")
        val (d, t) = posts(today - day, 10, withWord = 4)
        StoryTermHistory(file).observe(d, t, nowMs = today)
        assertTrue(file.isFile)

        val reloaded = StoryTermHistory(file)
        assertEquals(4.0, reloaded.background(today).df["атаки"])
        reloaded.wipe()
        assertFalse(file.exists())
        assertEquals(0.0, StoryTermHistory(file).background(today).total)
    }

    @Test
    fun `the pass's own posts of an older day are subtracted from it, not the whole day`() {
        val h = StoryTermHistory(file = null)
        val (d, t) = posts(today - 3 * day, 10, withWord = 4)
        h.observe(d, t, nowMs = today)
        // A wide feed holds two posts of that day, both using the word, and one of a day nobody stored.
        val dates = listOf(d[0], d[1], today - 100 * day)
        val bg = h.background(fromMs = today - day, dates, listOf(t[0], t[1], setOf("атаки")))
        assertEquals(8.0, bg.total)
        assertEquals(2.0, bg.df["атаки"])
        // A pass holding the whole day leaves nothing of it.
        assertEquals(0.0, h.background(fromMs = today - day, d, t).total)
    }
}
