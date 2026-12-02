package dev.lyo.hortay.data

import dev.lyo.hortay.data.posts.isKnownChannel
import dev.lyo.hortay.data.posts.isKnownSupergroup
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The chat-type gate the feed's update handlers put in front of the post archive: channel
 * posts only for edits, supergroups (channels and discussion groups) for deletes, never a
 * private chat, basic group or secret chat — and unknown reads as "no".
 */
class ArchiveChatTypeGateTest {

    private val base = ChatRegistry.SUPERGROUP_CHAT_ID_BASE

    private fun supergroup(id: Long, isChannel: Boolean) = TdApi.Supergroup().apply {
        this.id = id
        this.isChannel = isChannel
        status = TdApi.ChatMemberStatusLeft()
    }

    private fun chat(id: Long, type: TdApi.ChatType) = TdApi.Chat().apply {
        this.id = id
        this.type = type
    }

    @Test
    fun `a channel known by its chat or by its supergroup is a channel`() {
        val registry = ChatRegistry(FakeTdSender())
        registry.rememberChat(chat(base - 1L, TdApi.ChatTypeSupergroup(1L, true)))
        registry.onUpdate(TdApi.UpdateSupergroup(supergroup(2L, isChannel = true)))

        assertTrue(registry.isKnownChannel(base - 1L))
        assertTrue(registry.isKnownChannel(base - 2L), "the supergroup mirror answers without the chat")
        assertTrue(registry.isKnownSupergroup(base - 2L))
    }

    @Test
    fun `a discussion group is a supergroup but not a channel`() {
        val registry = ChatRegistry(FakeTdSender())
        registry.onUpdate(TdApi.UpdateSupergroup(supergroup(3L, isChannel = false)))

        assertFalse(registry.isKnownChannel(base - 3L))
        assertTrue(registry.isKnownSupergroup(base - 3L), "comment deletes still reach held rows")
    }

    @Test
    fun `private chats, basic groups, secret chats and unknown ids are never archived`() {
        val registry = ChatRegistry(FakeTdSender())
        registry.rememberChat(chat(42L, TdApi.ChatTypePrivate(42L)))

        listOf(
            42L, // private chat (cached)
            777L, // private chat, unknown
            -123L, // basic group
            -2_000_000_000_000L + 5L, // secret chat
            base - 9L, // a supergroup the mirror has not seen
        ).forEach { id ->
            assertFalse(registry.isKnownChannel(id), "isKnownChannel($id)")
            assertFalse(registry.isKnownSupergroup(id), "isKnownSupergroup($id)")
        }
    }
}
