package dev.lyo.hortay.data.discover

import dev.lyo.hortay.data.FakeTdSender
import kotlinx.coroutines.test.runTest
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Request budget of the tap-triggered lookups: the similar strip and the empty feed. */
class ChannelDiscoverySimilarTest {

    /** Chat ids are negative; the supergroup id is the absolute value. */
    private fun FakeTdSender.channels(localCount: Int, similar: LongArray = longArrayOf(-100L, -200L)) {
        onAny("GetChat") { req ->
            val id = (req as TdApi.GetChat).chatId
            TdApi.Chat().apply {
                this.id = id
                title = "Channel $id"
                type = TdApi.ChatTypeSupergroup().apply {
                    supergroupId = -id
                    isChannel = true
                }
            }
        }
        onAny("GetSupergroup") { req ->
            TdApi.Supergroup().apply {
                id = (req as TdApi.GetSupergroup).supergroupId
                isChannel = true
                memberCount = 1_000
                status = if (id == 200L) TdApi.ChatMemberStatusMember() else TdApi.ChatMemberStatusLeft()
            }
        }
        onAny("GetChatSimilarChatCount") { TdApi.Count(localCount) }
        onAny("GetChatSimilarChats") { TdApi.Chats(similar.size, similar) }
        onAny("GetRecommendedChats") { TdApi.Chats(similar.size, similar) }
    }

    @Test
    fun `a locally known zero count skips the network call`() = runTest {
        val td = FakeTdSender().apply { channels(localCount = 0) }
        val result = ChannelDiscoveryRepository(td).similarAfterAction(-1L)
        assertTrue(result.isEmpty())
        assertEquals(1, td.rpcCount("GetChatSimilarChatCount"))
        assertEquals(0, td.rpcCount("GetChatSimilarChats"))
    }

    @Test
    fun `an unknown count asks once, members are dropped, a repeat is served from memory`() = runTest {
        val td = FakeTdSender().apply { channels(localCount = -1) }
        val discovery = ChannelDiscoveryRepository(td)
        assertEquals(listOf(-100L), discovery.similarAfterAction(-1L).map { it.chatId })
        assertEquals(listOf(-100L), discovery.similarAfterAction(-1L).map { it.chatId })
        assertEquals(1, td.rpcCount("GetChatSimilarChats"))
        assertEquals(1, td.rpcCount("GetChatSimilarChatCount"))
        assertEquals(0, td.rpcCount("OpenChatSimilarChat"))
    }

    @Test
    fun `nothing is sent while the flood gate is armed`() = runTest {
        val td = FakeTdSender().apply { channels(localCount = 5) }
        val discovery = ChannelDiscoveryRepository(td, floodGateArmed = { true })
        assertTrue(discovery.similarAfterAction(-1L).isEmpty())
        assertTrue(discovery.recommendedForEmptyAccount().isEmpty())
        assertEquals(emptyMap<String, Int>(), td.rpcCounts)
    }

    @Test
    fun `recommendations for an empty account cost one request per session`() = runTest {
        val td = FakeTdSender().apply { channels(localCount = -1) }
        val discovery = ChannelDiscoveryRepository(td)
        assertEquals(listOf(-100L), discovery.recommendedForEmptyAccount().map { it.chatId })
        assertEquals(listOf(-100L), discovery.recommendedForEmptyAccount().map { it.chatId })
        assertEquals(1, td.rpcCount("GetRecommendedChats"))

        discovery.clear()
        discovery.recommendedForEmptyAccount()
        assertEquals(2, td.rpcCount("GetRecommendedChats"), "a new session may ask again")
    }
}
