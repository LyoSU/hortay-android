package dev.lyo.hortay.data.embed

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** [EmbedPacer] on virtual time: full speed for a burst, then half duty; an idle gap resets it. */
class EmbedPacerTest {

    private fun TestScope.pacer(rests: MutableList<Long> = ArrayList()) =
        EmbedPacer(now = { testScheduler.currentTime }, burstMs = 3_000, coolGapMs = 10_000, onRest = { rests += it })

    private suspend fun EmbedPacer.batch(ms: Long) = paced { delay(ms) }

    @Test
    fun `batches within the burst run back to back`() = runTest {
        val p = pacer()
        repeat(3) { p.batch(1_000) }
        assertEquals(3_000, testScheduler.currentTime)
    }

    @Test
    fun `past the burst each batch waits as long as the previous one took`() = runTest {
        val rests = ArrayList<Long>()
        val p = pacer(rests)
        repeat(3) { p.batch(1_000) }
        p.batch(1_000)
        p.batch(2_000)
        p.batch(500)
        // 3 s burst, then rests of 1 s, 1 s and 2 s before the last three batches.
        assertEquals(3_000 + 1_000 + 1_000 + 1_000 + 2_000 + 2_000 + 500, testScheduler.currentTime)
        assertEquals(listOf(3_000L), rests, "pacing announced once per stretch")
    }

    @Test
    fun `an idle gap starts a new stretch at full speed`() = runTest {
        val rests = ArrayList<Long>()
        val p = pacer(rests)
        repeat(4) { p.batch(1_000) }
        delay(10_000)
        val before = testScheduler.currentTime
        repeat(3) { p.batch(1_000) }
        assertEquals(3_000, testScheduler.currentTime - before)
        p.batch(1_000)
        assertEquals(2, rests.size)
    }

    @Test
    fun `two passes share one pace`() = runTest {
        val p = pacer()
        repeat(3) { p.batch(1_000) }
        val a = async { repeat(2) { p.batch(1_000) } }
        val b = async { repeat(2) { p.batch(1_000) } }
        a.await()
        b.await()
        // Four paced batches after the burst: each 1 s of work after 1 s of rest.
        assertEquals(3_000 + 4 * 2_000, testScheduler.currentTime)
    }
}
