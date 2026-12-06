package dev.lyo.hortay.data

import kotlinx.coroutines.test.runTest
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Name colours the mapper stamps from what it already resolved: a comment's author, the peer
 * a reply preview names, and the faces of a post's commenters — no extra request for any.
 */
class MessageMapperNameColorTest {

    private val channelId = -1_000_000_000_001L
    private val groupId = -1_000_000_000_002L
    private val author = 10L
    private val repliedUser = 11L
    private val parentId = 5L shl 20

    private fun text(s: String) = TdApi.MessageText(TdApi.FormattedText(s, emptyArray()), null, null)

    private fun td() = FakeTdSender().apply {
        onAny("GetUser") { req ->
            val id = (req as TdApi.GetUser).userId
            TdApi.User().apply {
                this.id = id
                firstName = "User $id"
                accentColorId = if (id == author) 5 else 3
            }
        }
        onAny("GetChat") { req ->
            val id = (req as TdApi.GetChat).chatId
            TdApi.Chat().apply {
                this.id = id
                title = "Chat $id"
                accentColorId = 6
            }
        }
        onAny("GetSupergroup") { _ -> TdApi.Supergroup().apply { usernames = null } }
        onAny("GetMessage") { req ->
            val q = req as TdApi.GetMessage
            TdApi.Message().apply {
                id = q.messageId
                chatId = q.chatId
                senderId = TdApi.MessageSenderUser(repliedUser)
                content = text("parent")
            }
        }
    }

    @Test
    fun `a comment carries its author's colour and its reply the replied user's`() = runTest {
        val comment = TdApi.Message().apply {
            id = 9L shl 20
            chatId = groupId
            senderId = TdApi.MessageSenderUser(author)
            content = text("comment")
            replyTo = TdApi.MessageReplyToMessage().apply {
                chatId = groupId
                messageId = parentId
            }
        }
        val td = td()
        val post = MessageMapper(td, FakeStrings).toThreadComment(comment)

        assertEquals(PeerNameColor(5), post.nameColor)
        assertEquals("User $repliedUser", post.reply?.authorName)
        assertEquals(PeerNameColor(3), post.reply?.nameColor)
    }

    @Test
    fun `a comment written as a chat carries the chat's colour`() = runTest {
        val comment = TdApi.Message().apply {
            id = 9L shl 20
            chatId = groupId
            senderId = TdApi.MessageSenderChat(channelId)
            content = text("comment")
        }
        val post = MessageMapper(td(), FakeStrings).toThreadComment(comment)

        assertEquals(PeerNameColor(6), post.nameColor)
    }

    @Test
    fun `a channel replying to its own post names the channel in the channel's colour`() = runTest {
        val chat = TdApi.Chat().apply {
            id = channelId
            title = "Channel"
            accentColorId = 6
            type = TdApi.ChatTypeSupergroup(1L, true)
        }
        val reply = TdApi.Message().apply {
            id = 9L shl 20
            chatId = channelId
            senderId = TdApi.MessageSenderChat(channelId)
            content = text("reply")
            replyTo = TdApi.MessageReplyToMessage().apply {
                chatId = channelId
                messageId = parentId
                // TDLib attached the parent's content: no message read, the author is the chat.
                content = text("parent")
            }
        }
        val td = td()
        val post = MessageMapper(td, FakeStrings).toChannelPost(reply, chat, networkReplies = false)

        assertEquals(PeerNameColor(6), post.reply?.nameColor)
        // Only the offline read for the reply's date ([ReplyPreview.date]); the colour needs none.
        assertEquals(0, td.rpcCount("GetMessage"))
    }

    @Test
    fun `commenter faces carry their colour`() = runTest {
        val face = MessageMapper(td(), FakeStrings).faceOf(SenderRef.User(author))
        assertEquals(PeerNameColor(5), face.nameColor)
    }
}
