package dev.lyo.hortay.data.web

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** [WebFeedSource.planSweep]: sweep order and the full-page budget. */
class WebSweepPlanTest {

    private val now = 10_000_000_000L
    private val recent = now - 60_000L // fetched a minute ago
    private val longAgo = now - 24 * 60 * 60 * 1000L

    // In-process stamps are on the monotonic clock, unrelated to the wall clock above.
    private val elapsed = 7_200_000L
    private val fullRecently = elapsed - 60_000L

    private fun names(n: Int) = (0 until n).map { "ch$it" }

    private fun plan(
        targets: List<String>,
        staleMedia: Set<String> = emptySet(),
        lastFull: Map<String, Long> = emptyMap(),
        lastAttempt: Map<String, Long> = emptyMap(),
        lastStored: Map<String, Long?> = targets.associateWith { recent },
        nowMs: Long = now,
        force: Boolean = false,
        budget: Int = 3,
    ) = WebFeedSource.planSweep(
        targets, staleMedia, lastFull, lastAttempt, lastStored, nowMs, elapsed, force, budget,
    )

    @Test
    fun `first sweep after a launch fetches only the budget in full`() {
        // No full fetch in this process yet: every channel wants the full page.
        val items = plan(names(10))
        assertEquals(listOf("ch0", "ch1", "ch2"), items.filter { it.fullPage }.map { it.username })
        assertEquals(10, items.size)
    }

    @Test
    fun `pull to refresh is budgeted too`() {
        val targets = names(10)
        val items = plan(targets, lastFull = targets.associateWith { fullRecently }, force = true)
        assertEquals(3, items.count { it.fullPage })
    }

    @Test
    fun `channels inside the full-fetch interval go after-only on their own`() {
        val targets = names(10)
        val items = plan(targets, lastFull = targets.associateWith { fullRecently })
        // Planned "full allowed": fetchOne takes the ?after= path for them without the budget.
        assertTrue(items.all { it.fullPage })
    }

    @Test
    fun `media-stale channels claim the budget first`() {
        val items = plan(names(10), staleMedia = setOf("ch7", "ch8"))
        val full = items.filter { it.fullPage }.map { it.username }.toSet()
        assertEquals(setOf("ch7", "ch8", "ch0"), full)
        assertTrue(items.single { it.username == "ch7" }.mediaStale)
    }

    @Test
    fun `channels the last sweep did not reach go first`() {
        val targets = names(5)
        // ch0..ch2 were tried a moment ago; ch3 and ch4 never.
        val attempts = mapOf("ch0" to elapsed - 3, "ch1" to elapsed - 2, "ch2" to elapsed - 1)
        val items = plan(targets, lastAttempt = attempts)
        assertEquals(listOf("ch3", "ch4", "ch0", "ch1", "ch2"), items.map { it.username })
        assertEquals(listOf("ch3", "ch4", "ch0"), items.filter { it.fullPage }.map { it.username })
    }

    @Test
    fun `never fetched or long unfetched channels always get the full page`() {
        val targets = names(6)
        val stored = targets.associateWith<String, Long?> { recent } + mapOf("ch4" to null, "ch5" to longAgo)
        val items = plan(targets, lastStored = stored)
        val full = items.filter { it.fullPage }.map { it.username }.toSet()
        assertEquals(setOf("ch0", "ch1", "ch2", "ch4", "ch5"), full)
    }

    @Test
    fun `a small subscription set is fetched exactly as before`() {
        val items = WebFeedSource.planSweep(
            targets = names(5), staleMedia = emptySet(), lastFullFetch = emptyMap(), lastAttempt = emptyMap(),
            lastStored = emptyMap(), nowMs = now, elapsedMs = elapsed, force = true,
        )
        assertTrue(items.all { it.fullPage })
    }

    @Test
    fun `a wall clock set back does not keep a channel from its full page`() {
        val fullAnHourAgo = mapOf("ch0" to elapsed - 60 * 60 * 1000L)
        fun planned(budget: Int) =
            plan(names(1), lastFull = fullAnHourAgo, nowMs = longAgo, budget = budget).single().fullPage

        // With no budget only a channel that doesn't want the full page is planned as full,
        // so false here means it is due although the wall clock reads a day earlier.
        assertFalse(planned(budget = 0))
        assertTrue(planned(budget = 1))
    }
}
