package dev.lyo.hortay.data

import dev.lyo.hortay.data.posts.PostsRepository
import dev.lyo.hortay.data.posts.parseBookmarkKey
import dev.lyo.hortay.data.posts.savedOnlyExtras
import dev.lyo.hortay.testutil.PostsRepositoryTestHarness
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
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
 * Signed-in Saved as a durable collection: bookmarks the post pool no longer holds come back
 * from TDLib's LOCAL store, a saved post of a channel the account left stays in Saved, those
 * rows never reach the pool / feed / read cursor, and logout wipes them.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PostsRepositorySavedTest {

    private val joined = -1001L
    private val left = -2002L

    /** A repository wired with a bookmark flow (the shared harness does not wire one). */
    private class Rig(test: TestScope, saved: Set<String>) {
        private val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(test.testScheduler))
        val savedKeys = MutableStateFlow(saved)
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
            savedKeys = savedKeys,
        )
    }

    private fun channel(id: Long, lastMessageId: Long, inMain: Boolean) = TdApi.Chat().apply {
        this.id = id
        title = "Channel $id"
        type = TdApi.ChatTypeSupergroup(1L, true)
        lastMessage = message(id, lastMessageId)
        positions = if (inMain) {
            arrayOf(TdApi.ChatPosition().apply { list = TdApi.ChatListMain(); order = 5L })
        } else {
            emptyArray()
        }
        permissions = TdApi.ChatPermissions()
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

    private fun Rig.savedRow(chatId: Long, id: Long) =
        repo.subscribedPosts.value.any { it.chatId == chatId && it.id == id }

    @Test
    fun `an old bookmark the pool lacks is read back locally into Saved only`() = runTest {
        val rig = Rig(this, saved = setOf("$joined/5"))
        rig.serveLocally(joined to 5L)
        rig.td.emitUpdate(TdApi.UpdateNewChat(channel(joined, lastMessageId = 10L, inMain = true)))
        advanceUntilIdle()

        rig.repo.triggerInitialSync()
        advanceUntilIdle()

        assertTrue(rig.savedRow(joined, 5L), "the bookmark is back in the Saved rows")
        assertTrue("$joined/5" in rig.repo.mutedSavedKeys.value, "and marked saved-only so the feed drops it")
        assertFalse(rig.repo.posts.value.any { it.id == 5L }, "never written into the post pool")
        assertEquals(0, rig.td.rpcCount("GetMessage"), "no networked read")
        assertEquals(0, rig.repo.savedUnavailableCount.value)
    }

    @Test
    fun `a bookmark missing locally keeps its key and is counted unavailable`() = runTest {
        val rig = Rig(this, saved = setOf("$joined/7"))
        rig.serveLocally()
        rig.td.emitUpdate(TdApi.UpdateNewChat(channel(joined, lastMessageId = 10L, inMain = true)))
        advanceUntilIdle()

        rig.repo.triggerInitialSync()
        advanceUntilIdle()

        assertFalse(rig.savedRow(joined, 7L))
        assertEquals(1, rig.repo.savedUnavailableCount.value)
        assertEquals(setOf("$joined/7"), rig.savedKeys.value, "user data is never dropped")
    }

    @Test
    fun `a saved post of a channel the account left stays in Saved`() = runTest {
        val rig = Rig(this, saved = setOf("$left/30"))
        rig.serveLocally()
        rig.td.emitUpdate(TdApi.UpdateNewChat(channel(joined, lastMessageId = 10L, inMain = true)))
        rig.td.emitUpdate(TdApi.UpdateNewChat(channel(left, lastMessageId = 30L, inMain = false)))
        advanceUntilIdle()

        rig.repo.triggerInitialSync()
        advanceUntilIdle()

        assertTrue(rig.savedRow(left, 30L), "the left channel's saved post is still a Saved row")
        assertTrue("$left/30" in rig.repo.mutedSavedKeys.value, "and only a Saved row")
    }

    @Test
    fun `reading a hydrated bookmark does not move the read cursor`() = runTest {
        val rig = Rig(this, saved = setOf("$joined/5"))
        rig.serveLocally(joined to 5L)
        rig.td.emitUpdate(TdApi.UpdateNewChat(channel(joined, lastMessageId = 10L, inMain = true)))
        advanceUntilIdle()
        rig.repo.triggerInitialSync()
        advanceUntilIdle()

        rig.repo.viewMessages(joined, listOf(5L))

        assertEquals(0, rig.td.rpcCount("ViewMessages"))
        assertNull(rig.repo.chatReadCursors.value[joined]?.takeIf { it >= 5L })
    }

    @Test
    fun `unbookmarking and logout drop hydrated rows`() = runTest {
        val rig = Rig(this, saved = setOf("$joined/5", "$joined/6"))
        rig.serveLocally(joined to 5L, joined to 6L)
        rig.td.emitUpdate(TdApi.UpdateNewChat(channel(joined, lastMessageId = 10L, inMain = true)))
        advanceUntilIdle()
        rig.repo.triggerInitialSync()
        advanceUntilIdle()
        assertTrue(rig.savedRow(joined, 5L) && rig.savedRow(joined, 6L))

        rig.savedKeys.value = setOf("$joined/6")
        advanceUntilIdle()
        assertFalse(rig.savedRow(joined, 5L))
        assertTrue(rig.savedRow(joined, 6L))

        rig.repo.clear()
        advanceUntilIdle()
        assertFalse(rig.savedRow(joined, 6L))
    }

    @Test
    fun `savedOnlyExtras prefers the pool copy and ignores unsaved rows`() {
        fun post(chatId: Long, id: Long) = TimelinePost(
            id = id, chatId = chatId, mediaAlbumId = 0L, senderName = "c", senderHandle = null,
            avatarThumb = null, avatarFileId = null, content = PostContent.Text(FormattedText("t", emptyList())),
            views = 0, date = id, editDate = 0L, forwardOrigin = null, authorSignature = null, reply = null,
            reactions = Reactions(totalCount = 0, items = emptyList()), commentCount = null,
            albumMessageIds = emptyList(),
        )
        val pooledHidden = post(left, 30L)
        val shown = post(joined, 10L)
        val hydratedDuplicate = post(joined, 10L)
        val hydratedOld = post(joined, 5L)
        val extras = savedOnlyExtras(
            all = persistentListOf(shown, pooledHidden),
            shown = persistentListOf(shown),
            saved = setOf("$left/30", "$joined/10", "$joined/5"),
            hydrated = mapOf("$joined/10" to hydratedDuplicate, "$joined/5" to hydratedOld, "$joined/4" to post(joined, 4L)),
        )
        assertEquals(setOf(left to 30L, joined to 5L), extras.mapTo(HashSet()) { it.chatId to it.id })
    }

    @Test
    fun `bookmark keys parse back to their ids`() {
        assertEquals(-1001L to 42L, parseBookmarkKey("-1001/42"))
        assertNull(parseBookmarkKey("garbage"))
        assertNull(parseBookmarkKey("-1001/"))
    }
}
