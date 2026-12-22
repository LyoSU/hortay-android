package dev.lyo.hortay.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionStartSyncTest {

    private val done = MutableStateFlow(false)
    private val connection = MutableStateFlow(ConnectionStatus.WaitingForNetwork)
    private var attempts = 0

    @Test
    fun `an offline start syncs again when the connection comes back, and only then`() = runTest {
        val job = launch {
            syncUntilDone(done, connection) {
                attempts++
                if (connection.value == ConnectionStatus.Ready) done.value = true
            }
        }
        advanceUntilIdle()
        connection.value = ConnectionStatus.Connecting
        advanceUntilIdle()
        assertEquals(1, attempts)
        assertFalse(job.isCompleted)

        connection.value = ConnectionStatus.Ready
        advanceUntilIdle()
        assertEquals(2, attempts)
        assertTrue(job.isCompleted)
    }

    @Test
    fun `a connection that returns during a failing attempt earns the next one`() = runTest {
        syncUntilDone(done, connection) {
            attempts++
            if (attempts == 1) {
                connection.value = ConnectionStatus.Ready
                testScheduler.runCurrent()
            } else {
                done.value = true
            }
        }
        assertEquals(2, attempts)
    }

    @Test
    fun `a refresh by the reader ends the wait`() = runTest {
        val job = launch { syncUntilDone(done, connection) { attempts++ } }
        advanceUntilIdle()
        done.value = true
        advanceUntilIdle()
        assertTrue(job.isCompleted)
        assertEquals(1, attempts)
    }
}
