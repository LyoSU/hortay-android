package dev.lyo.hortay.data.subscriptions

import dev.lyo.hortay.data.ChatPresence
import dev.lyo.hortay.testutil.PostsRepositoryTestHarness
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * The join hand-off when pushing the local read position fails: the entry is kept as a
 * pending hand-off (persisted, out of the followed set), retried on the next foreground edge,
 * and dropped once a push lands or the server's own cursor reaches the local one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FollowedHandOffTest {

    private val chatId = -4004L

    /** [ChatPresence] is a process singleton: no open chat may leak into or out of a test. */
    @BeforeEach
    @AfterEach
    fun resetPresence() {
        runBlocking { ChatPresence.clear() }
    }

    private class Rig(scope: TestScope) {
        val disk = FollowedChannelsStoreTest.FakeDisk()
        val store = FollowedChannelsStore(disk, scope.backgroundScope)
        val harness = PostsRepositoryTestHarness(scope, onFollowedRead = store::advanceReadCursor)
        val followed = FollowedChannels(harness.td, store, harness.repo, nowMs = { 123L })
        var serverCursor = 0L
        var viewOk = true
        val acks = mutableListOf<Pair<Long, Boolean>>()

        /** Runs inside the first push, before it answers — the reader reading on meanwhile. */
        var duringFirstPush: (() -> Unit)? = null

        init {
            scope.backgroundScope.launch { store.ids.collect { harness.followedIds.value = it } }
            scope.backgroundScope.launch { store.readCursors.collect { harness.followedCursors.value = it } }
            harness.td.onAny("GetChat") { req ->
                TdApi.Chat().apply {
                    id = (req as TdApi.GetChat).chatId
                    title = "Followed"
                    type = TdApi.ChatTypeSupergroup(4004L, true)
                    positions = emptyArray()
                    permissions = TdApi.ChatPermissions()
                    lastReadInboxMessageId = serverCursor
                }
            }
            harness.td.onAny("ViewMessages") { req ->
                val q = req as TdApi.ViewMessages
                acks += q.messageIds.single() to q.forceRead
                duringFirstPush?.let { duringFirstPush = null; it() }
                if (viewOk) TdApi.Ok() else TdApi.Error(500, "offline")
            }
        }
    }

    /** A followed channel with read cursor 7, then the account joins it. */
    private suspend fun TestScope.followAndJoin(rig: Rig) {
        rig.harness.td.emitUpdate(TdApi.UpdateNewChat(rig.harness.fakeChannel(chatId, title = "Followed", unreadCount = 0)))
        rig.harness.td.onAny("GetSupergroup") {
            TdApi.Supergroup().apply {
                id = 4004L
                isChannel = true
                status = TdApi.ChatMemberStatusLeft()
                usernames = TdApi.Usernames(arrayOf("fchan"), emptyArray(), "fchan", emptyArray(), "")
            }
        }
        rig.harness.td.onAny("GetMessageLocally") { TdApi.Error(404, "not found") }
        rig.harness.td.onAny("GetChatHistory") {
            TdApi.Messages(2, arrayOf(rig.harness.fakeChannelMessage(chatId, 7L), rig.harness.fakeChannelMessage(chatId, 6L)))
        }
        rig.harness.advanceUntilIdle()
        assertEquals(FollowedChannels.FollowResult.Followed, rig.followed.follow(chatId))
        assertEquals(7L, rig.store.channels.value.getValue(chatId).readCursor)
        rig.followed.start(backgroundScope)
        runCurrent()

        rig.harness.td.emitUpdate(TdApi.UpdateChatAddedToList(chatId, TdApi.ChatListMain()))
        runCurrent()
    }

    @Test
    fun `a failed push keeps the entry as a pending hand-off, out of the followed set`() = runTest {
        val rig = Rig(this)
        rig.viewOk = false
        followAndJoin(rig)

        assertEquals(listOf(7L to true, 7L to true), rig.acks, "the push and its one retry")
        assertFalse(chatId in rig.store.ids.value, "no longer in the feed's followed set")
        assertFalse(chatId in rig.store.channels.value, "nor in the list the refresher and the Channels tab read")
        assertFalse(chatId in rig.store.readCursors.value)
        assertEquals(7L, rig.store.pendingHandOffs.value.getValue(chatId).readCursor, "the read position survives")
        val persisted = FollowedChannelsStore.decodeAll(rig.disk.stored)
        assertTrue(persisted.active.isEmpty())
        assertEquals(7L, persisted.pending.getValue(chatId).readCursor, "persisted as pending")

        // No retry loop: nothing else is sent until something new happens.
        runCurrent()
        assertEquals(2, rig.acks.size)
    }

    @Test
    fun `the next foreground edge retries and a landed push drops the entry`() = runTest {
        val rig = Rig(this)
        rig.viewOk = false
        followAndJoin(rig)
        assertTrue(chatId in rig.store.pendingHandOffs.value)

        rig.viewOk = true
        rig.harness.goBackground()
        runCurrent()
        assertEquals(2, rig.acks.size, "going to the background sends nothing")
        rig.harness.goForeground()
        runCurrent()

        assertEquals(7L to true, rig.acks.last())
        assertEquals(3, rig.acks.size)
        assertTrue(rig.store.pendingHandOffs.value.isEmpty())
        assertTrue(FollowedChannelsStore.decodeAll(rig.disk.stored).pending.isEmpty())
    }

    @Test
    fun `a successful push drops the entry at once`() = runTest {
        val rig = Rig(this)
        followAndJoin(rig)

        assertEquals(listOf(7L to true), rig.acks)
        assertTrue(rig.store.channels.value.isEmpty())
        assertTrue(rig.store.pendingHandOffs.value.isEmpty())
    }

    @Test
    fun `a pending entry is dropped when the server cursor catches up`() = runTest {
        val rig = Rig(this)
        rig.viewOk = false
        followAndJoin(rig)

        rig.harness.td.emitUpdate(TdApi.UpdateChatReadInbox(chatId, 6L, 0))
        runCurrent()
        assertTrue(chatId in rig.store.pendingHandOffs.value, "a cursor below the local one keeps it")

        rig.harness.td.emitUpdate(TdApi.UpdateChatReadInbox(chatId, 7L, 0))
        runCurrent()
        assertTrue(rig.store.pendingHandOffs.value.isEmpty())
        assertEquals(2, rig.acks.size, "no push was needed")
    }

    @Test
    fun `a read position that moves during the push is pushed too before the entry goes`() = runTest {
        val rig = Rig(this)
        rig.duringFirstPush = { rig.store.advanceReadCursor(chatId, 9L) }
        followAndJoin(rig)

        assertEquals(listOf(7L to true, 9L to true), rig.acks)
        assertTrue(rig.store.channels.value.isEmpty())
        assertTrue(rig.store.pendingHandOffs.value.isEmpty())
    }

    @Test
    fun `no push when the server cursor is already past the local one`() = runTest {
        val rig = Rig(this)
        rig.serverCursor = 9L
        followAndJoin(rig)

        assertTrue(rig.acks.isEmpty())
        assertTrue(rig.store.channels.value.isEmpty())
        assertTrue(rig.store.pendingHandOffs.value.isEmpty())
    }

    @Test
    fun `joining from an open channel pushes without force_read`() = runTest {
        val rig = Rig(this)
        rig.harness.td.onAny("OpenChat") { TdApi.Ok() }
        ChatPresence.openChat(rig.harness.td, chatId)
        followAndJoin(rig)

        assertEquals(listOf(7L to false), rig.acks)
    }
}
