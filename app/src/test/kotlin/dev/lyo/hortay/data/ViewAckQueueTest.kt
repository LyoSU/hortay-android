package dev.lyo.hortay.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewAckQueueTest {

    private val chatId = 501L
    private val gate = CompletableDeferred<Unit>()
    private val sent = mutableListOf<TdApi.ViewMessages>()

    /** Builds the request only once [gate] opens, as [TdClient] does under FLOOD_WAIT. */
    private val td = object : TdSender {
        private val inner = FakeTdSender().apply {
            onAny("ViewMessages") { req ->
                sent += req as TdApi.ViewMessages
                TdApi.Ok()
            }
        }

        override suspend fun <T : TdApi.Object> send(query: TdApi.Function<T>): T = inner.send(query)
        override suspend fun <T : TdApi.Object> sendBuilt(build: () -> TdApi.Function<T>): T {
            gate.await()
            return inner.send(build())
        }

        override val updates: SharedFlow<TdApi.Update> get() = inner.updates
    }

    private fun TestScope.session() = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))

    @Test
    fun `acks of a screen that left during a rate limit are still sent, one request per chat`() = runTest {
        val session = session()
        val queue = ViewAckQueue(td, { session }) { TdApi.MessageSourceChatHistory() }

        val screen = launch {
            launch { queue.ack(chatId, listOf(1L, 2L)) }
            launch { queue.ack(chatId, listOf(2L, 3L)) }
        }
        runCurrent()
        screen.cancel()
        runCurrent()
        assertTrue(sent.isEmpty())

        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf(listOf(1L, 2L, 3L)), sent.map { it.messageIds.toList() })

        // The merged entry is closed: a later ack is its own request.
        queue.ack(chatId, listOf(4L))
        assertEquals(listOf(4L), sent.last().messageIds.toList())
        session.cancel()
    }

    @Test
    fun `a logout drops waiting acks and the next session starts clean`() = runTest {
        var session = session()
        val queue = ViewAckQueue(td, { session }) { TdApi.MessageSourceChatHistory() }
        val caller = launch { queue.ack(chatId, listOf(1L)) }
        runCurrent()

        session.cancel()
        runCurrent()
        assertTrue(caller.isCompleted, "the caller must not hang on a cancelled ack")

        session = session()
        gate.complete(Unit)
        queue.ack(chatId, listOf(9L))
        assertEquals(listOf(listOf(9L)), sent.map { it.messageIds.toList() })
        session.cancel()
    }
}
