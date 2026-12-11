package dev.lyo.hortay.data

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.test.runTest
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * [ChatPresence.viewMessagesForceIfClosed] decides `force_read` when the request is built —
 * after the FLOOD_WAIT gate — not when the call is made: `OpenChat` / `CloseChat` bypass the
 * gate, so the chat's presence can change while a `ViewMessages` waits there.
 */
class ChatPresenceForceReadTest {

    private val chatId = 77L

    /**
     * Stands in for [TdClient]'s gate: [whileGated] runs inside `sendBuilt` before the request
     * is built, as an `OpenChat` / `CloseChat` that overtook the waiting call would.
     */
    private class GatedSender(val inner: FakeTdSender, private val whileGated: suspend () -> Unit) : TdSender {
        override suspend fun <T : TdApi.Object> send(query: TdApi.Function<T>): T = inner.send(query)

        override suspend fun <T : TdApi.Object> sendBuilt(build: () -> TdApi.Function<T>): T {
            whileGated()
            return inner.send(build())
        }

        override val updates: SharedFlow<TdApi.Update> get() = inner.updates
    }

    private fun FakeTdSender.recordViews(into: MutableList<Boolean>) {
        onAny("OpenChat") { TdApi.Ok() }
        onAny("CloseChat") { TdApi.Ok() }
        onAny("ViewMessages") { req ->
            into += (req as TdApi.ViewMessages).forceRead
            TdApi.Ok()
        }
    }

    @Test
    fun `a chat opened while the call waits is sent without force_read`() = runTest {
        ChatPresence.clear()
        val forced = mutableListOf<Boolean>()
        val inner = FakeTdSender().apply { recordViews(forced) }
        val td = GatedSender(inner) { ChatPresence.openChat(inner, chatId) }

        val ok = ChatPresence.viewMessagesForceIfClosed(td, chatId, listOf(5L), TdApi.MessageSourceChatHistory())

        assertTrue(ok)
        assertEquals(listOf(false), forced)
        ChatPresence.closeChat(inner, chatId)
    }

    @Test
    fun `a chat closed while the call waits is sent with force_read`() = runTest {
        ChatPresence.clear()
        val forced = mutableListOf<Boolean>()
        val inner = FakeTdSender().apply { recordViews(forced) }
        ChatPresence.openChat(inner, chatId)
        val td = GatedSender(inner) { ChatPresence.closeChat(inner, chatId) }

        ChatPresence.viewMessagesForceIfClosed(td, chatId, listOf(5L), TdApi.MessageSourceChatHistory())

        assertEquals(listOf(true), forced)
        ChatPresence.clear()
    }

    @Test
    fun `the newsfeed ack decides at build time too`() = runTest {
        ChatPresence.clear()
        val forced = mutableListOf<Boolean>()
        val inner = FakeTdSender().apply { recordViews(forced) }
        val td = GatedSender(inner) { ChatPresence.openChat(inner, chatId) }

        ChatPresence.viewNewsfeedMessages(td, chatId, longArrayOf(5L))

        assertEquals(listOf(false), forced)
        ChatPresence.closeChat(inner, chatId)
    }
}
