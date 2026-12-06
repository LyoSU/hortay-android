package dev.lyo.hortay.data.embed

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SmartWorkStatusTest {

    private var now = 1_000L
    private val status = SmartWorkStatus(clock = { now })

    @Test
    fun `a pass reports progress, then finishes idle with totals`() {
        val t = status.passStarted(40)
        assertEquals(SmartWorkState.Working(0, 40, 0), status.state.value)
        status.processed(t, 16)
        assertEquals(SmartWorkState.Working(16, 40, 16), status.state.value)
        status.processed(t, 24)
        now = 5_000L
        status.passFinished(t, 7)
        assertEquals(SmartWorkState.Idle(5_000L, 40, 7), status.state.value)
    }

    @Test
    fun `a pass with nothing new goes straight to idle`() {
        val t = status.passStarted(0)
        assertEquals(SmartWorkState.NotStarted, status.state.value)
        status.passFinished(t, 3)
        assertEquals(SmartWorkState.Idle(1_000L, 0, 3), status.state.value)
    }

    @Test
    fun `an aborted pass falls back to the last finished one and keeps the running total`() {
        val first = status.passStarted(2)
        status.processed(first, 2)
        status.passFinished(first, 1)
        val second = status.passStarted(10)
        status.processed(second, 5)
        status.passAborted(second)
        assertEquals(SmartWorkState.Idle(1_000L, 7, 1), status.state.value)
    }

    @Test
    fun `an older overlapping pass adds to the total but does not move the visible progress`() {
        val old = status.passStarted(10)
        val new = status.passStarted(4)
        status.processed(old, 8)
        assertEquals(SmartWorkState.Working(0, 4, 0), status.state.value)
        status.passFinished(old, 9)
        status.processed(new, 4)
        status.passFinished(new, 2)
        assertEquals(SmartWorkState.Idle(1_000L, 12, 2), status.state.value)
    }

    @Test
    fun `failure is shown until cleared, and reset forgets everything`() {
        val t = status.passStarted(1)
        status.processed(t, 1)
        status.passFinished(t, 0)
        status.modelFailed("e5")
        assertEquals(SmartWorkState.Failed("e5"), status.state.value)
        status.failureCleared()
        assertEquals(SmartWorkState.Idle(1_000L, 1, 0), status.state.value)
        status.reset()
        assertEquals(SmartWorkState.NotStarted, status.state.value)
    }

    @Test
    fun `each model keeps its own last pass, so a switch never shows the other model's numbers`() {
        val gemma = status.passStarted(10, "gemma")
        status.processed(gemma, 10)
        status.passFinished(gemma, 13)
        val gemmaIdle = SmartWorkState.Idle(1_000L, 10, 13, "gemma")
        assertEquals(gemmaIdle, status.state.value)

        now = 2_000L
        val e5 = status.passStarted(4, "e5")
        assertEquals(SmartWorkState.Working(0, 4, 10, "e5"), status.state.value, "a new model's run starts at zero")
        status.passAborted(e5)
        assertEquals(SmartWorkState.NotStarted, status.state.value, "e5 has no finished pass to fall back to")
        assertEquals(mapOf<String?, SmartWorkState.Idle>("gemma" to gemmaIdle), status.lastFinished.value)

        val again = status.passStarted(4, "e5")
        status.processed(again, 4)
        status.passFinished(again, 2)
        assertEquals(gemmaIdle, status.lastFinished.value["gemma"])
        assertEquals(SmartWorkState.Idle(2_000L, 14, 2, "e5"), status.lastFinished.value["e5"])
    }

    @Test
    fun `each model's last pass survives a restart`(@org.junit.jupiter.api.io.TempDir dir: java.io.File) {
        val file = java.io.File(dir, "status")
        val first = SmartWorkStatus(file = file, clock = { now })
        first.passFinished(first.passStarted(0, "gemma"), 13)
        now = 3_000L
        first.passFinished(first.passStarted(0, "e5"), 2)

        val restored = SmartWorkStatus(file = file).apply { restore() }
        assertEquals(SmartWorkState.Idle(3_000L, 0, 2, "e5"), restored.state.value, "the newest pass shows")
        assertEquals(SmartWorkState.Idle(1_000L, 0, 13, "gemma"), restored.lastFinished.value["gemma"])

        file.writeText("1,1000,5,3") // the single-line format before models were told apart
        val old = SmartWorkStatus(file = file).apply { restore() }
        assertEquals(SmartWorkState.NotStarted, old.state.value)
    }
}
