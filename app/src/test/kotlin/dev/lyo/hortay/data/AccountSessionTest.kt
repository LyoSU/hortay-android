package dev.lyo.hortay.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AccountSessionTest {

    @Test
    fun `end runs hooks in registration order and survives a failing hook`() = runTest {
        val parent = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val session = AccountSession(parent)
        val ran = mutableListOf<String>()
        session.onEnd("a") { ran += "a" }
        session.onEnd("boom") { error("clear failed") }
        session.onEnd("b") { ran += "b" }

        session.end()

        assertEquals(listOf("a", "b"), ran)
        parent.cancel()
    }

    @Test
    fun `end cancels in-flight session work and hands out a fresh scope`() = runTest {
        val parent = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val session = AccountSession(parent)
        val oldScope = session.scope
        val work = oldScope.launch { awaitCancellation() }

        session.end()

        assertTrue(work.isCancelled, "work launched in the ended session must be cancelled")
        assertFalse(oldScope.isActive)
        assertTrue(session.scope.isActive, "the next session gets a live scope")
        parent.cancel()
    }

    @Test
    fun `bind ends the session on every loggedOut emission`() = runTest {
        val parent = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val session = AccountSession(parent)
        val loggedOut = MutableSharedFlow<Unit>()
        var ends = 0
        session.onEnd("count") { ends++ }
        session.bind(loggedOut)

        loggedOut.emit(Unit)
        loggedOut.emit(Unit)

        assertEquals(2, ends)
        parent.cancel()
    }

    @Test
    fun `the logout barrier stays closed until every hook finished`() = runTest {
        val parent = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val session = AccountSession(parent)
        val loggedOut = MutableSharedFlow<Unit>()
        val barrier = LogoutBarrier()
        val slowWipe = CompletableDeferred<Unit>()
        session.onEnd("slow") { slowWipe.await() }
        session.onEnd("boom") { error("clear failed") }
        session.bind(loggedOut, barrier)

        barrier.request()
        loggedOut.emit(Unit)
        assertFalse(barrier.isIdle, "the next account must not go Ready under a running wipe")

        // A waiter (TdClient's Ready) is released only once the wipe ends, failed hook or not.
        val ready = async { barrier.awaitIdle(timeoutMs = 60_000) }
        assertFalse(ready.isCompleted)
        slowWipe.complete(Unit)
        assertTrue(ready.await())
        assertTrue(barrier.isIdle)
        parent.cancel()
    }

    @Test
    fun `a logout during a running wipe keeps the barrier closed until its own wipe`() = runTest {
        val barrier = LogoutBarrier()
        val first = barrier.request()
        val second = barrier.request()
        barrier.complete(first)
        assertFalse(barrier.isIdle)
        barrier.complete(second)
        assertTrue(barrier.isIdle)
    }

    @Test
    fun `a stuck wipe releases the barrier after the timeout`() = runTest {
        val barrier = LogoutBarrier()
        barrier.request()
        assertFalse(barrier.awaitIdle(timeoutMs = 1_000))
    }
}
