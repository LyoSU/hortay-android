package dev.lyo.hortay.data

import kotlinx.coroutines.test.runTest
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

/**
 * Reply-preview target lookup in [MessageMapper.toChannelPost]: offline paths
 * (`networkReplies = false` — cold-start / live ingest, snapshot, Saved) read the replied
 * message with `GetMessageLocally` and never the networked, flood-gated `GetMessage`; a
 * target missing locally still yields a preview, just without its text.
 */
class MessageMapperReplyLookupTest {

    private val channelId = -1001L
    private val parentId = 5L shl 20

    private val chat = TdApi.Chat().apply {
        id = channelId
        title = "Channel"
        type = TdApi.ChatTypeSupergroup(1L, true)
    }

    private fun td(parentLocally: Boolean) = FakeTdSender().apply {
        onAny("GetSupergroup") { _ -> TdApi.Supergroup().apply { usernames = null } }
        onAny("GetChat") { req -> TdApi.Chat().apply { id = (req as TdApi.GetChat).chatId; title = "Channel" } }
        onAny("GetMessageLocally") { req ->
            val q = req as TdApi.GetMessageLocally
            if (parentLocally) parent(q.chatId, q.messageId) else TdApi.Error(404, "Not found")
        }
        onAny("GetMessage") { req ->
            val q = req as TdApi.GetMessage
            parent(q.chatId, q.messageId)
        }
    }

    private fun parent(chatId: Long, id: Long) = TdApi.Message().apply {
        this.id = id
        this.chatId = chatId
        senderId = TdApi.MessageSenderChat(chatId)
        content = TdApi.MessageText(TdApi.FormattedText("parent text", emptyArray()), null, null)
    }

    private val reply = TdApi.Message().apply {
        id = 9L shl 20
        chatId = channelId
        senderId = TdApi.MessageSenderChat(channelId)
        content = TdApi.MessageText(TdApi.FormattedText("reply", emptyArray()), null, null)
        replyTo = TdApi.MessageReplyToMessage().apply {
            chatId = channelId
            messageId = parentId
            content = null
        }
    }

    @Test
    fun `offline mapping reads the reply target locally`() = runTest {
        val td = td(parentLocally = true)
        val post = MessageMapper(td, FakeStrings).toChannelPost(reply, chat, networkReplies = false)

        assertEquals("parent text", post.reply?.excerpt)
        assertEquals(1, td.rpcCount("GetMessageLocally"))
        assertEquals(0, td.rpcCount("GetMessage"))
    }

    @Test
    fun `a reply target missing locally degrades to a preview without text`() = runTest {
        val td = td(parentLocally = false)
        val post = MessageMapper(td, FakeStrings).toChannelPost(reply, chat, networkReplies = false)

        assertNotNull(post.reply)
        val preview = post.reply!!
        assertEquals("", preview.excerpt)
        assertEquals(parentId, preview.replyToMessageId)
        assertEquals(0, td.rpcCount("GetMessage"), "no networked fallback")
    }

    @Test
    fun `on-demand mapping keeps the networked lookup`() = runTest {
        val td = td(parentLocally = false)
        val post = MessageMapper(td, FakeStrings).toChannelPost(reply, chat)

        assertEquals("parent text", post.reply?.excerpt)
        assertEquals(1, td.rpcCount("GetMessage"))
    }
}
