package dev.lyo.hortay.data

import kotlinx.coroutines.test.runTest
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class ChatRegistryTest {

    private fun user(id: Long, firstName: String) = TdApi.User().apply {
        this.id = id
        this.firstName = firstName
    }

    @Test
    fun `update-fed user is served without an RPC`() = runTest {
        val td = FakeTdSender()
        val registry = ChatRegistry(td)
        registry.onUpdate(TdApi.UpdateUser(user(1L, "Olha")))

        assertEquals("Olha", registry.user(1L)?.firstName)
        assertEquals(0, td.rpcCount("GetUser"))
    }

    @Test
    fun `a later update replaces the entry so renames are never stale`() = runTest {
        val td = FakeTdSender()
        val registry = ChatRegistry(td)
        registry.onUpdate(TdApi.UpdateUser(user(1L, "Old")))
        registry.onUpdate(TdApi.UpdateUser(user(1L, "New")))

        assertEquals("New", registry.user(1L)?.firstName)
    }

    @Test
    fun `a miss falls back to GetUser once and caches the answer`() = runTest {
        val td = FakeTdSender()
        td.onAny("GetUser") { req -> user((req as TdApi.GetUser).userId, "Fetched") }
        val registry = ChatRegistry(td)

        assertEquals("Fetched", registry.user(7L)?.firstName)
        assertEquals("Fetched", registry.user(7L)?.firstName)
        assertEquals(1, td.rpcCount("GetUser"))
    }

    @Test
    fun `supergroup updates are mirrored and clear drops everything`() = runTest {
        val td = FakeTdSender()
        td.onAny("GetSupergroup") { TdApi.Error(404, "gone") }
        val registry = ChatRegistry(td)
        registry.onUpdate(TdApi.UpdateSupergroup(TdApi.Supergroup().apply { id = 5L; memberCount = 42 }))

        assertEquals(42, registry.supergroup(5L)?.memberCount)
        assertEquals(0, td.rpcCount("GetSupergroup"))

        registry.clear()
        assertNull(registry.supergroup(5L), "after clear the slot misses and the failing RPC yields null")
        assertEquals(1, td.rpcCount("GetSupergroup"))
    }

    @Test
    fun `chats are written explicitly, read without an RPC, and evicted on forget`() = runTest {
        val td = FakeTdSender()
        td.onAny("GetChat") { req -> TdApi.Chat().apply { id = (req as TdApi.GetChat).chatId; title = "Fetched" } }
        val registry = ChatRegistry(td)
        val chat = TdApi.Chat().apply { id = -100L; title = "Known" }

        registry.rememberChat(chat)
        assertSame(chat, registry.cachedChat(-100L))
        assertSame(chat, registry.chat(-100L))
        assertEquals(0, td.rpcCount("GetChat"))

        registry.forgetChat(-100L)
        assertNull(registry.cachedChat(-100L))
        assertEquals("Fetched", registry.chat(-100L)?.title, "a miss re-reads TDLib's local store")
        assertEquals("Fetched", registry.cachedChat(-100L)?.title, "and stores the fresh object")
        assertEquals(1, td.rpcCount("GetChat"))
    }

    @Test
    fun `the user mirror is bounded and an evicted user re-reads TDLib's local store`() = runTest {
        val td = FakeTdSender()
        td.onAny("GetUser") { req -> user((req as TdApi.GetUser).userId, "Fetched") }
        val registry = ChatRegistry(td, maxUsers = 2)
        registry.onUpdate(TdApi.UpdateUser(user(1L, "One")))
        registry.onUpdate(TdApi.UpdateUser(user(2L, "Two")))
        registry.onUpdate(TdApi.UpdateUser(user(3L, "Three")))

        assertEquals("Three", registry.user(3L)?.firstName)
        assertEquals("Two", registry.user(2L)?.firstName)
        assertEquals(0, td.rpcCount("GetUser"))
        assertEquals("Fetched", registry.user(1L)?.firstName, "the eldest entry was evicted")
        assertEquals(1, td.rpcCount("GetUser"))
    }

    @Test
    fun `UpdateNewChat alone does not register a chat`() = runTest {
        // PostsRepository owns chat writes (its UpdateChatLastMessage race gate needs the
        // write in its own coroutine); a collector here would reopen that race.
        val registry = ChatRegistry(FakeTdSender())
        registry.onUpdate(TdApi.UpdateNewChat(TdApi.Chat().apply { id = -100L }))

        assertNull(registry.cachedChat(-100L))
    }

    private fun supergroup(id: Long, status: TdApi.ChatMemberStatus) = TdApi.Supergroup().apply {
        this.id = id
        this.status = status
        isChannel = true
    }

    @Test
    fun `member chat ids follow the supergroup status and clear wipes them`() = runTest {
        val registry = ChatRegistry(FakeTdSender())
        registry.onUpdate(TdApi.UpdateSupergroup(supergroup(5L, TdApi.ChatMemberStatusMember())))
        registry.onUpdate(TdApi.UpdateSupergroup(supergroup(6L, TdApi.ChatMemberStatusLeft())))

        assertEquals(setOf(-1_000_000_000_005L), registry.memberChatIds.value)

        // Leaving in any client re-sends the supergroup with the new status.
        registry.onUpdate(TdApi.UpdateSupergroup(supergroup(5L, TdApi.ChatMemberStatusLeft())))
        registry.onUpdate(TdApi.UpdateSupergroup(supergroup(6L, TdApi.ChatMemberStatusAdministrator())))
        assertEquals(setOf(-1_000_000_000_006L), registry.memberChatIds.value)

        registry.clear()
        assertEquals(emptySet<Long>(), registry.memberChatIds.value)
    }

    @Test
    fun `resolveMemberships reads only unseen supergroups from the local store`() = runTest {
        val td = FakeTdSender()
        td.onAny("GetSupergroup") { req ->
            supergroup((req as TdApi.GetSupergroup).supergroupId, TdApi.ChatMemberStatusMember())
        }
        val registry = ChatRegistry(td)
        registry.onUpdate(TdApi.UpdateSupergroup(supergroup(5L, TdApi.ChatMemberStatusLeft())))

        // 5 is mirrored (no RPC), 7 is unseen (one offline read), 42 is not a supergroup chat.
        registry.resolveMemberships(listOf(-1_000_000_000_005L, -1_000_000_000_007L, 42L))

        assertEquals(1, td.rpcCount("GetSupergroup"))
        assertEquals(setOf(-1_000_000_000_007L), registry.memberChatIds.value)
    }


    @Test
    fun `a supergroup TDLib does not hold is asked for once`() = runTest {
        val td = FakeTdSender().apply {
            onAny("GetSupergroup") { TdApi.Error(400, "Supergroup not found") }
        }
        val registry = ChatRegistry(td)

        assertNull(registry.supergroup(7L))
        assertNull(registry.supergroup(7L))
        assertEquals(1, td.rpcCount("GetSupergroup"))
    }

    @Test
    fun `an UpdateSupergroup clears the miss`() = runTest {
        val td = FakeTdSender().apply {
            onAny("GetSupergroup") { TdApi.Error(400, "Supergroup not found") }
        }
        val registry = ChatRegistry(td)
        assertNull(registry.supergroup(7L))

        registry.onUpdate(TdApi.UpdateSupergroup(TdApi.Supergroup().apply { id = 7L; status = TdApi.ChatMemberStatusLeft() }))

        assertNotNull(registry.supergroup(7L))
    }

    @Test
    fun `other errors are asked again`() = runTest {
        val td = FakeTdSender().apply {
            onAny("GetSupergroup") { TdApi.Error(500, "Internal") }
        }
        val registry = ChatRegistry(td)

        assertNull(registry.supergroup(7L))
        assertNull(registry.supergroup(7L))
        assertEquals(2, td.rpcCount("GetSupergroup"))
    }
}
