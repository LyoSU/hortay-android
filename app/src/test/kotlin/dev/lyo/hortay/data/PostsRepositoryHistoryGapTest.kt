package dev.lyo.hortay.data

import dev.lyo.hortay.data.posts.HistoryGap
import dev.lyo.hortay.testutil.PostsRepositoryTestHarness
import kotlinx.coroutines.test.runTest
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Channel history with a jump island ([dev.lyo.hortay.data.posts.PostsRepository.loadHistoryAround])
 * below the head load: older paging continues from the run the reader is in, the stretch
 * between the island and the head stays a reported gap instead of being paged past, and it
 * fills from either side.
 */
class PostsRepositoryHistoryGapTest {

    private val chatId = -9600L

    /**
     * Server-side history for the test channel. Head walk: 100..96, then 96..92, then the
     * end of the walk. The jump around 50 lands 52..48. Older pages: below the island from
     * 48, below the head from 92 (limit 30 tells them apart from the head walk's limit 80).
     * The gap page newer than 52 reaches 86.
     */
    private fun PostsRepositoryTestHarness.serveHistory() {
        td.onAny("GetMessage") { req ->
            val q = req as TdApi.GetMessage
            fakeChannelMessage(q.chatId, q.messageId)
        }
        td.onAny("GetChatHistory") { req ->
            val q = req as TdApi.GetChatHistory
            val ids: List<Long> = when {
                q.fromMessageId == 50L && q.offset < 0 -> (52L downTo 48L).toList()
                q.fromMessageId == 52L && q.offset < 0 -> (86L downTo 52L).toList()
                q.fromMessageId == 0L -> (100L downTo 96L).toList()
                q.fromMessageId == 96L -> (96L downTo 92L).toList()
                q.fromMessageId == 92L && q.limit == 30 -> (92L downTo 85L).toList()
                q.fromMessageId == 48L -> (48L downTo 44L).toList()
                else -> emptyList()
            }
            TdApi.Messages(ids.size, ids.map { fakeChannelMessage(chatId, it) }.toTypedArray())
        }
    }

    private fun PostsRepositoryTestHarness.ids(): Set<Long> =
        repo.posts.value.filter { it.chatId == chatId }.mapTo(HashSet()) { it.id }

    @Test
    fun `older paging after a jump pages below the island and keeps the gap fillable`() = runTest {
        val h = PostsRepositoryTestHarness(this)
        h.td.emitUpdate(TdApi.UpdateNewChat(h.fakeChannel(id = chatId)))
        h.advanceUntilIdle()
        h.serveHistory()

        h.repo.loadChannelHistory(chatId, limit = 80)
        assertTrue(h.repo.loadHistoryAround(chatId, anchorMessageId = 50L))
        h.advanceUntilIdle()
        assertEquals(listOf(HistoryGap(newerRangeLow = 92L, olderRangeHigh = 52L)), h.repo.historyGaps(chatId))

        // The bottom of the list is the island: plain older paging continues below it...
        assertEquals(4, h.repo.loadOlder(chatId))
        assertTrue(h.ids().containsAll(listOf(47L, 46L, 45L, 44L)))
        // ...and the stretch above it is still a gap, not paged past.
        assertEquals(listOf(HistoryGap(newerRangeLow = 92L, olderRangeHigh = 52L)), h.repo.historyGaps(chatId))

        // Filling it from above: one page below the head run.
        assertEquals(7, h.repo.loadOlder(chatId, anchorMessageId = 92L))
        assertEquals(listOf(HistoryGap(newerRangeLow = 85L, olderRangeHigh = 52L)), h.repo.historyGaps(chatId))

        // Filling it from below: one page newer than the island's top reaches the head run.
        assertTrue(h.repo.loadNewerGap(chatId, anchorMessageId = 50L) > 0)
        assertEquals(emptyList<HistoryGap>(), h.repo.historyGaps(chatId))
        assertTrue(h.ids().containsAll((44L..100L).toList()), "no hole left: ${h.ids().sorted()}")
    }

    @Test
    fun `the head run answers no newer gap page`() = runTest {
        val h = PostsRepositoryTestHarness(this)
        h.td.emitUpdate(TdApi.UpdateNewChat(h.fakeChannel(id = chatId)))
        h.advanceUntilIdle()
        h.serveHistory()
        h.repo.loadChannelHistory(chatId, limit = 80)
        h.advanceUntilIdle()
        val before = h.td.rpcCount("GetChatHistory")

        assertEquals(0, h.repo.loadNewerGap(chatId, anchorMessageId = 98L))
        assertEquals(before, h.td.rpcCount("GetChatHistory"), "nothing newer than the head to fetch")
    }

    @Test
    fun `logout forgets the loaded runs`() = runTest {
        val h = PostsRepositoryTestHarness(this)
        h.td.emitUpdate(TdApi.UpdateNewChat(h.fakeChannel(id = chatId)))
        h.advanceUntilIdle()
        h.serveHistory()
        h.repo.loadChannelHistory(chatId, limit = 80)
        h.repo.loadHistoryAround(chatId, anchorMessageId = 50L)
        h.advanceUntilIdle()
        assertTrue(h.repo.historyGaps(chatId).isNotEmpty())

        h.repo.clear()

        assertEquals(emptyList<HistoryGap>(), h.repo.historyGaps(chatId))
        assertTrue(h.repo.historyRanges.value.isEmpty())
    }
}
