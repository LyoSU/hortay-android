package dev.lyo.hortay.data.posts

import dev.lyo.hortay.testutil.PostsRepositoryTestHarness
import kotlinx.coroutines.test.runTest
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * A list of foreign messages (recommended posts, searched posts) replying to messages missing
 * locally maps with offline reply previews: no networked `GetMessage` per result.
 */
class ForeignMessagesReplyTest {

    @Test
    fun `uncached reply targets cost no networked read`() = runTest {
        val harness = PostsRepositoryTestHarness(this)
        val chatId = -9100L
        harness.td.onAny("GetMessageLocally") { TdApi.Error(404, "not local") }
        harness.td.onAny("GetMessage") { TdApi.Error(500, "must not be asked") }
        harness.td.emitUpdate(TdApi.UpdateNewChat(harness.fakeChannel(id = chatId)))
        harness.advanceUntilIdle()
        val messages = (1L..50L).map { id ->
            harness.fakeChannelMessage(chatId, 1000L + id).apply {
                replyTo = TdApi.MessageReplyToMessage().apply {
                    this.chatId = chatId
                    messageId = id
                }
            }
        }

        val mapped = harness.repo.mapForeignMessages(messages)

        assertEquals(50, mapped.size)
        assertEquals(0, harness.td.rpcCount("GetMessage"))
    }
}
