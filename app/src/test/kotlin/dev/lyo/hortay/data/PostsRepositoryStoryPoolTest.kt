package dev.lyo.hortay.data

import dev.lyo.hortay.data.posts.PostsRepository
import dev.lyo.hortay.testutil.PostsRepositoryTestHarness
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * "Головне"'s side list: posts read back OFFLINE for the digest reach [PostsRepository.storyPool]
 * only — never the post pool, the feed, read cursors or unread counts — and logout and a
 * permanent delete drop them.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PostsRepositoryStoryPoolTest {

    private val joined = -1001L
    private val hidden = -3003L

    private class Rig(test: TestScope) {
        private val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(test.testScheduler))
        val td = FakeTdSender().apply {
            onAny("GetSupergroup") { _ -> TdApi.Supergroup().apply { usernames = null; verificationStatus = null } }
            onAny("LoadChats") { TdApi.Error(404, "no more") }
            onAny("ViewMessages") { TdApi.Ok() }
        }
        private val registry = ChatRegistry(td).also { it.bind(scope) }
        val repo = PostsRepository(
            td = td,
            mapper = MessageMapper(td, FakeStrings),
            registry = registry,
            scope = scope,
            userMessages = UserMessageBus(),
            connection = MutableStateFlow(ConnectionStatus.Ready),
            snapshotStore = PostsRepositoryTestHarness.InMemoryTimelineSnapshotStore(),
            foreground = MutableStateFlow(true),
            res = FakeStrings,
        )
    }

    private fun channel(id: Long, lastMessageId: Long) = TdApi.Chat().apply {
        this.id = id
        title = "Channel $id"
        type = TdApi.ChatTypeSupergroup(1L, true)
        lastMessage = message(id, lastMessageId)
        positions = arrayOf(TdApi.ChatPosition().apply { list = TdApi.ChatListMain(); order = 5L })
        permissions = TdApi.ChatPermissions()
        unreadCount = 0
    }

    private fun message(chatId: Long, id: Long) = TdApi.Message().apply {
        this.id = id
        this.chatId = chatId
        date = 1_700_000_000 + id.toInt()
        senderId = TdApi.MessageSenderChat(chatId)
        content = TdApi.MessageText(TdApi.FormattedText("msg $id", emptyArray()), null, null)
    }

    private fun Rig.serveLocally(vararg present: Pair<Long, Long>) {
        val known = present.toSet()
        td.onAny("GetMessageLocally") { req ->
            val q = req as TdApi.GetMessageLocally
            if ((q.chatId to q.messageId) in known) message(q.chatId, q.messageId) else TdApi.Error(404, "not local")
        }
    }

    private suspend fun Rig.ready() {
        td.emitUpdate(TdApi.UpdateNewChat(channel(joined, lastMessageId = 10L)))
        repo.triggerInitialSync()
    }

    @Test
    fun `a post read back for the digest stays out of the feed`() = runTest {
        val rig = Rig(this)
        rig.serveLocally(joined to 5L)
        rig.ready()
        advanceUntilIdle()
        assertTrue(rig.repo.localReadsReady.value)

        val gone = rig.repo.hydrateStoryPosts(listOf(joined to 5L, joined to 6L))
        advanceUntilIdle()

        assertEquals(setOf(joined to 6L), gone, "a post TDLib doesn't hold locally is reported gone")
        val pool = rig.repo.storyPool.first()
        assertTrue(pool.any { it.chatId == joined && it.id == 5L }, "the digest sees it")
        assertTrue(pool.any { it.id == 10L }, "next to the live feed")
        assertFalse(rig.repo.posts.value.any { it.id == 5L }, "never in the post pool")
        assertFalse(rig.repo.subscribedPosts.value.any { it.id == 5L }, "never in the feed or Saved")
        assertNull(rig.repo.chatReadCursors.value[joined]?.takeIf { it == 5L })
        assertEquals(0, rig.td.rpcCount("GetMessage"), "no networked read")
        assertEquals(0, rig.td.rpcCount("GetChatHistory"), "no history request")
    }

    @Test
    fun `a channel not in the feed keeps its side posts out of the digest`() = runTest {
        val rig = Rig(this)
        rig.serveLocally(hidden to 7L)
        rig.td.onAny("GetChat") { req ->
            val q = req as TdApi.GetChat
            if (q.chatId == hidden) channel(hidden, 7L).apply { positions = emptyArray() } else TdApi.Error(404, "no")
        }
        rig.ready()
        advanceUntilIdle()

        rig.repo.hydrateStoryPosts(listOf(hidden to 7L))
        advanceUntilIdle()

        assertFalse(rig.repo.storyPool.first().any { it.chatId == hidden })
    }

    @Test
    fun `logout and a permanent delete drop side posts`() = runTest {
        val rig = Rig(this)
        rig.serveLocally(joined to 5L, joined to 6L)
        rig.ready()
        advanceUntilIdle()
        rig.repo.hydrateStoryPosts(listOf(joined to 5L, joined to 6L))
        advanceUntilIdle()

        rig.td.emitUpdate(TdApi.UpdateDeleteMessages(joined, longArrayOf(5L), true, false))
        advanceUntilIdle()
        val afterDelete = rig.repo.storyPool.first()
        assertFalse(afterDelete.any { it.id == 5L })
        assertTrue(afterDelete.any { it.id == 6L })

        rig.repo.clear()
        advanceUntilIdle()
        assertFalse(rig.repo.storyPool.first().any { it.id == 6L })
        assertFalse(rig.repo.localReadsReady.value)
    }
}
