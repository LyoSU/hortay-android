package dev.lyo.hortay.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * A logout wipe cut off by process death is finished on the next start, and the durable
 * marker ([LogoutCleanupMarker]) lives exactly as long as a requested wipe is unfinished.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LogoutCleanupRecoveryTest {

    private class FakeMarker(var on: Boolean = false) : LogoutCleanupMarker {
        override fun isSet() = on
        override fun set() { on = true }
        override fun clear() { on = false }
    }

    @Test
    fun `the marker is written with the request and cleared only when every wipe finished`() {
        val marker = FakeMarker()
        val barrier = LogoutBarrier(marker)
        assertNull(barrier.recoverPending())

        val first = barrier.request()
        assertTrue(marker.on)
        val second = barrier.request()
        barrier.complete(first)
        assertTrue(marker.on, "the second logout's wipe is still owed")
        barrier.complete(second)
        assertFalse(marker.on)
        assertTrue(barrier.isIdle)
    }

    @Test
    fun `a cut-off wipe opens the barrier but keeps the marker`() {
        val marker = FakeMarker()
        val barrier = LogoutBarrier(marker)
        barrier.recoverPending()
        barrier.complete(barrier.request(), finished = false)
        assertTrue(barrier.isIdle)
        assertTrue(marker.on)
    }

    @Test
    fun `Ready waits for the startup check of the marker`() = runTest {
        val barrier = LogoutBarrier(FakeMarker())
        assertFalse(barrier.isIdle, "before the marker was read, a pending wipe can't be ruled out")
        val ready = async { barrier.awaitIdle(timeoutMs = 60_000) }
        runCurrent()
        assertFalse(ready.isCompleted)
        barrier.recoverPending()
        assertTrue(ready.await())
    }

    @Test
    fun `a marker left by the previous process re-runs the session end before Ready`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val parent = CoroutineScope(SupervisorJob() + dispatcher)
        val marker = FakeMarker(on = true)
        val barrier = LogoutBarrier(marker)
        val session = AccountSession(parent)
        val wipe = CompletableDeferred<Unit>()
        var ends = 0
        session.onEnd("archive") { ends++; wipe.await() }

        session.bind(MutableSharedFlow(), barrier, io = dispatcher)
        assertEquals(1, ends)
        assertFalse(barrier.isIdle, "the next account must not go Ready under the recovered wipe")

        wipe.complete(Unit)
        assertTrue(barrier.awaitIdle(timeoutMs = 60_000))
        assertFalse(marker.on)
        parent.cancel()
    }

    @Test
    fun `no marker, no startup wipe`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val parent = CoroutineScope(SupervisorJob() + dispatcher)
        val barrier = LogoutBarrier(FakeMarker())
        val session = AccountSession(parent)
        var ends = 0
        session.onEnd("count") { ends++ }
        session.bind(MutableSharedFlow(), barrier, io = dispatcher)
        runCurrent()
        assertEquals(0, ends)
        assertTrue(barrier.isIdle)
        parent.cancel()
    }

    @Test
    fun `the recovered wipe and a fresh logout's never overlap`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val parent = CoroutineScope(SupervisorJob() + dispatcher)
        val marker = FakeMarker(on = true)
        val barrier = LogoutBarrier(marker)
        val session = AccountSession(parent)
        val loggedOut = MutableSharedFlow<Unit>()
        val gate = CompletableDeferred<Unit>()
        var running = 0
        var maxRunning = 0
        session.onEnd("slow") {
            running++
            maxRunning = maxOf(maxRunning, running)
            gate.await()
            running--
        }
        session.bind(loggedOut, barrier, io = dispatcher)
        barrier.request()
        loggedOut.emit(Unit)
        gate.complete(Unit)

        assertTrue(barrier.awaitIdle(timeoutMs = 60_000))
        assertEquals(1, maxRunning)
        assertFalse(marker.on)
        parent.cancel()
    }

    @Test
    fun `file marker round-trips`(@TempDir dir: File) {
        val marker = FileLogoutCleanupMarker { File(dir, FileLogoutCleanupMarker.FILE_NAME) }
        assertFalse(marker.isSet())
        marker.set()
        assertTrue(marker.isSet())
        marker.clear()
        assertFalse(marker.isSet())
    }
}
