package dev.lyo.hortay.data.posts

import dev.lyo.hortay.data.ChannelContext
import dev.lyo.hortay.data.ForwardOrigin
import dev.lyo.hortay.data.PeerNameColor
import dev.lyo.hortay.testutil.testPost
import kotlinx.collections.immutable.persistentListOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class ChatNameColorSyncTest {

    private val host = -1_001L
    private val other = -1_002L
    private val newColor = PeerNameColor(9)

    @Test
    fun `channel-as-sender rows of the chat take the new colour`() {
        val post = testPost(id = 1, chatId = host).copy(nameColor = PeerNameColor(1))
        val out = applyChatNameColorToFeed(persistentListOf(post), host, newColor)
        assertEquals(newColor, out[0].nameColor)
    }

    @Test
    fun `personal-author rows of the chat keep their author's colour`() {
        val author = PeerNameColor(4)
        val post = testPost(id = 1, chatId = host).copy(
            nameColor = author,
            senderUserId = 42L,
            channelContext = ChannelContext(name = "Host", handle = null, avatarThumb = null, avatarFileId = null),
        )
        val out = applyChatNameColorToFeed(persistentListOf(post), host, newColor)
        assertEquals(author, out[0].nameColor)
    }

    @Test
    fun `rows sent as the chat elsewhere take the new colour`() {
        val post = testPost(id = 1, chatId = other).copy(
            senderChatId = host,
            channelContext = ChannelContext(name = "Other", handle = null, avatarThumb = null, avatarFileId = null),
        )
        val out = applyChatNameColorToFeed(persistentListOf(post), host, newColor)
        assertEquals(newColor, out[0].nameColor)
    }

    @Test
    fun `forwards headed by the chat take the new colour, the forwarder keeps its own`() {
        val forwarder = PeerNameColor(2)
        val post = testPost(id = 1, chatId = other).copy(
            nameColor = forwarder,
            forwardOrigin = ForwardOrigin.Channel(
                channelName = "Src",
                authorSignature = null,
                sourceChatId = host,
                sourceHandle = null,
                sourceMessageId = 5L,
                nameColor = PeerNameColor(3),
            ),
        )
        val out = applyChatNameColorToFeed(persistentListOf(post), host, newColor)
        assertEquals(forwarder, out[0].nameColor)
        assertEquals(newColor, (out[0].forwardOrigin as ForwardOrigin.Channel).nameColor)
    }

    @Test
    fun `unrelated rows are untouched`() {
        val post = testPost(id = 1, chatId = other)
        val out = applyChatNameColorToFeed(persistentListOf(post), host, newColor)
        assertSame(post, out[0])
        assertNull(out[0].nameColor)
    }
}
