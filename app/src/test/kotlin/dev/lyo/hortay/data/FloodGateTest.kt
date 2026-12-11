package dev.lyo.hortay.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * Covers [FloodGate]: waiters sleep exactly until the deadline, re-read it so a flood error
 * landing mid-wait extends the sleep, wake at once on a reset, and registration only ever
 * pushes the deadline out. The clock is the test scheduler's virtual time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FloodGateTest {

    private fun TestScope.gate() = FloodGate(nowMs = { testScheduler.currentTime })

    @Test
    fun `a waiter proceeds at once when no deadline is set`() = runTest {
        val gate = gate()
        val before = testScheduler.currentTime

        gate.await()

        assertEquals(before, testScheduler.currentTime)
        assertTrue(gate.isOpen())
    }

    @Test
    fun `a waiter sleeps until the deadline`() = runTest {
        val gate = gate()
        gate.register("FLOOD_WAIT_10")
        assertFalse(gate.isOpen())
        var released = false
        launch {
            gate.await()
            released = true
        }

        advanceTimeBy(9_999)
        runCurrent()
        assertFalse(released, "one ms before the deadline the waiter still sleeps")

        advanceTimeBy(1)
        runCurrent()
        assertTrue(released)
        assertEquals(10_000, testScheduler.currentTime)
        assertTrue(gate.isOpen())
    }

    @Test
    fun `a reset wakes every waiter at once`() = runTest {
        val gate = gate()
        gate.register("FLOOD_WAIT_300")
        var released = 0
        repeat(3) {
            launch {
                gate.await()
                released++
            }
        }
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(0, released)

        gate.reset()
        runCurrent()

        assertEquals(3, released)
        assertEquals(1_000, testScheduler.currentTime)
        assertEquals(0L, gate.untilMs.value)
    }

    @Test
    fun `a flood error registered while waiting extends the wait`() = runTest {
        val gate = gate()
        gate.register("FLOOD_WAIT_10")
        var releasedAt = -1L
        launch {
            gate.await()
            releasedAt = testScheduler.currentTime
        }
        advanceTimeBy(5_000)
        gate.register("FLOOD_WAIT_20") // deadline 25 s

        advanceTimeBy(6_000)
        runCurrent()
        assertEquals(-1L, releasedAt, "past the first deadline the waiter honours the extension")

        advanceUntilIdle()
        assertEquals(25_000L, releasedAt)
    }

    @Test
    fun `registration keeps the later deadline`() = runTest {
        val gate = gate()
        gate.register("FLOOD_WAIT_30")
        gate.register("FLOOD_WAIT_5")

        assertEquals(30_000L, gate.untilMs.value, "a shorter later sanction never shortens the gate")

        gate.register("FLOOD_WAIT_30")
        assertEquals(30_000L, gate.untilMs.value, "re-registering the same error is a no-op")
    }

    @Test
    fun `a 429 retry-after message arms the gate`() = runTest {
        val gate = gate()
        gate.register("Too Many Requests: retry after 7")

        assertEquals(7_000L, gate.untilMs.value)
        assertEquals(7, TdClient.parseFloodWaitSeconds(TdApi.Error(429, "Too Many Requests: retry after 7")))
        assertEquals(42, TdClient.parseFloodWaitSeconds(TdApi.Error(420, "FLOOD_WAIT_42")))
        assertNull(TdClient.parseFloodWaitSeconds(TdApi.Error(400, "FLOOD_WAIT_42")))
        assertTrue(TdClient.isFloodWaitCode(420))
        assertTrue(TdClient.isFloodWaitCode(429))
        assertFalse(TdClient.isFloodWaitCode(400))
    }

    @Test
    fun `messages without a positive second count are ignored`() = runTest {
        val gate = gate()
        listOf(
            "",
            "PEER_ID_INVALID",
            "CHANNEL_PRIVATE 42",
            "Too Many Requests",
            "FLOOD_WAIT_0",
            "FLOOD_WAIT_",
            "retry after soon",
        ).forEach { gate.register(it) }

        assertEquals(0L, gate.untilMs.value)
        assertTrue(gate.isOpen())
    }

    @Test
    fun `an absurd deadline is capped`() = runTest {
        val gate = gate()
        gate.register("FLOOD_WAIT_86400")

        assertEquals(FloodGate.FLOOD_WAIT_CAP_SECONDS * 1_000L, gate.untilMs.value)
    }

    @Test
    fun `a cancelled waiter leaves the gate untouched and dispatches nothing`() = runTest {
        val gate = gate()
        gate.register("FLOOD_WAIT_10")
        var dispatched = false
        val waiter = launch {
            gate.await()
            dispatched = true
        }
        advanceTimeBy(2_000)
        waiter.cancel()
        advanceUntilIdle()

        assertFalse(dispatched)
        assertTrue(waiter.isCancelled)
        assertEquals(10_000L, gate.untilMs.value)

        // The next waiter still waits for the original deadline.
        var nextAt = -1L
        launch {
            gate.await()
            nextAt = testScheduler.currentTime
        }
        advanceTimeBy(5_000)
        assertEquals(-1L, nextAt)
        advanceUntilIdle()
        assertTrue(nextAt >= 10_000L)
    }

    @Test
    fun `a late flood error after the caller gave up still gates the next send`() = runTest {
        val gate = gate()
        // The first send went out with the gate open and its caller timed out; the 420
        // arrives afterwards on the callback thread and is registered there.
        gate.await()
        advanceTimeBy(60_000)
        gate.register("FLOOD_WAIT_15")

        val start = testScheduler.currentTime
        gate.await()

        assertEquals(start + 15_000L, testScheduler.currentTime)
    }

    @Test
    fun `awaitThenBuild builds only once the gate is open`() = runTest {
        val gate = gate()
        gate.register("FLOOD_WAIT_10")
        var builds = 0
        val result = async {
            gate.awaitThenBuild {
                builds++
                testScheduler.currentTime
            }
        }

        advanceTimeBy(9_999)
        runCurrent()
        assertEquals(0, builds, "nothing is built while the gate is armed")

        advanceUntilIdle()
        assertEquals(1, builds)
        assertEquals(10_000L, result.await(), "built at the moment the gate opened")
    }

    @Test
    fun `awaitThenBuild rebuilds when the gate re-arms during the build`() = runTest {
        val gate = gate()
        var builds = 0
        val result = async {
            gate.awaitThenBuild {
                builds++
                if (builds == 1) gate.register("FLOOD_WAIT_5")
                testScheduler.currentTime
            }
        }

        advanceUntilIdle()

        assertEquals(2, builds)
        assertEquals(5_000L, result.await(), "the first build is dropped, the second follows the new deadline")
    }

    @Test
    fun `awaitThenBuild propagates an abort from the build`() = runTest {
        val gate = gate()
        var builds = 0

        assertThrows<IllegalStateException> {
            gate.awaitThenBuild {
                builds++
                error("client closed")
            }
        }
        assertEquals(1, builds)
    }
}
