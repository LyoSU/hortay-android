package dev.lyo.hortay.data

import dev.lyo.hortay.data.posts.ALBUM_COMPLETION_WINDOW_CEILING
import dev.lyo.hortay.data.posts.ALBUM_ID_STRIDE
import dev.lyo.hortay.data.posts.AlbumCoalescer
import dev.lyo.hortay.data.posts.SEARCH_ALBUM_NETWORK_BUDGET
import dev.lyo.hortay.data.posts.TELEGRAM_MAX_ALBUM_SIZE
import dev.lyo.hortay.data.posts.albumProvablyComplete
import dev.lyo.hortay.data.posts.surroundSettlesAlbum
import dev.lyo.hortay.testutil.PostsRepositoryTestHarness
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * Album completion after the rate-limit fixes: offline coalescing everywhere a burst can
 * happen, a BUDGETED networked completion for in-channel search, and a possibly-partial
 * verdict that widens the Layer-2 focus repair to multi-member albums that entered through
 * a lead — without a network call per live album. See ARCHITECTURE.md → "Cold-start album
 * rehydration".
 */
class AlbumCompletionTest {

    private val stride = ALBUM_ID_STRIDE
    private val baseDate = 1_700_000_000

    // --- albumProvablyComplete ------------------------------------------------------

    @Test
    fun `ten members are complete whatever the neighbours`() {
        val ids = (1L..TELEGRAM_MAX_ALBUM_SIZE.toLong()).map { it * stride }
        assertTrue(albumProvablyComplete(ids, lowerNeighbourIsNonMember = false, upperNeighbourIsNonMember = false))
    }

    @Test
    fun `contiguous members bounded on both sides are complete`() {
        val ids = (5L..7L).map { it * stride }
        assertTrue(albumProvablyComplete(ids, lowerNeighbourIsNonMember = true, upperNeighbourIsNonMember = true))
    }

    @Test
    fun `an unknown neighbour proves nothing`() {
        val ids = (5L..7L).map { it * stride }
        assertFalse(albumProvablyComplete(ids, lowerNeighbourIsNonMember = false, upperNeighbourIsNonMember = true))
        assertFalse(albumProvablyComplete(ids, lowerNeighbourIsNonMember = true, upperNeighbourIsNonMember = false))
    }

    @Test
    fun `a hole between the members is not a proof`() {
        val ids = listOf(5L * stride, 7L * stride)
        assertFalse(albumProvablyComplete(ids, lowerNeighbourIsNonMember = true, upperNeighbourIsNonMember = true))
        assertFalse(albumProvablyComplete(emptyList(), lowerNeighbourIsNonMember = true, upperNeighbourIsNonMember = true))
    }

    // --- surroundSettlesAlbum -------------------------------------------------------

    @Test
    fun `a surround window settles an album only when it reaches past both edges`() {
        val members = (5L..7L).map { it * stride }
        assertTrue(surroundSettlesAlbum(members, listOf(4L * stride, 8L * stride), newestKnownId = 0L))
        assertFalse(surroundSettlesAlbum(members, listOf(4L * stride), newestKnownId = 0L), "nothing seen above")
        assertTrue(
            surroundSettlesAlbum(members, listOf(4L * stride), newestKnownId = 7L * stride),
            "the newest member is the chat's newest message: nothing can sit above",
        )
        assertFalse(surroundSettlesAlbum(members, emptyList(), newestKnownId = 7L * stride), "members-only under-return")
    }

    // --- budgeted coalesceWithProof ---------------------------------------------------

    @Test
    fun `budgeted completion networks at most N unproven albums in input order`() = runTest {
        val chatId = -8100L
        val td = FakeTdSender()
        td.onAny("GetMessageLocally") { TdApi.Error(404, "not local") }
        td.onAny("GetChatHistory") { req -> surroundOf(chatId, (req as TdApi.GetChatHistory).fromMessageId) }
        val coalescer = AlbumCoalescer(td, HistoryRequestWindow(nowMs = { 0L }))
        val hits = (0 until 5).map { k -> photo(chatId, albumFirstId(k), albumIdOf(k)) }

        val result = coalescer.coalesceWithProof(chatId, hits, maxNetworked = 2)

        assertEquals(2, td.rpcCount("GetChatHistory"))
        assertEquals(setOf(albumIdOf(0), albumIdOf(1)), result.settledAlbumIds, "the first two albums are completed and settled")
        assertEquals(3, result.messages.count { it.mediaAlbumId == albumIdOf(0) })
        assertEquals(1, result.messages.count { it.mediaAlbumId == albumIdOf(4) }, "beyond the budget: offline only")
        assertFalse(result.networkDeferred)
    }

    @Test
    fun `budgeted completion sends nothing while the history window is at the ceiling`() = runTest {
        val chatId = -8200L
        val td = FakeTdSender()
        td.onAny("GetMessageLocally") { TdApi.Error(404, "not local") }
        td.onAny("GetChatHistory") { error("must not network with a full window") }
        val window = HistoryRequestWindow(nowMs = { 0L })
        repeat(ALBUM_COMPLETION_WINDOW_CEILING) { window.record() }
        val coalescer = AlbumCoalescer(td, window)

        val result = coalescer.coalesceWithProof(
            chatId,
            listOf(photo(chatId, albumFirstId(0), albumIdOf(0))),
            maxNetworked = 3,
        )

        assertEquals(0, td.rpcCount("GetChatHistory"))
        assertTrue(result.networkDeferred, "the skip is reported, not waited out")
        assertTrue(result.settledAlbumIds.isEmpty())
    }

    @Test
    fun `a provably complete local album spends no network budget`() = runTest {
        val chatId = -8300L
        val td = FakeTdSender()
        val albumId = albumIdOf(0)
        val first = albumFirstId(0)
        td.onAny("GetMessageLocally") { req ->
            val id = (req as TdApi.GetMessageLocally).messageId
            when (id) {
                first, first + stride, first + 2 * stride -> photo(chatId, id, albumId)
                first - stride, first + 3 * stride -> photo(chatId, id, 0L) // known non-members
                else -> TdApi.Error(404, "not local")
            }
        }
        td.onAny("GetChatHistory") { error("a proven album must not network") }
        val coalescer = AlbumCoalescer(td, HistoryRequestWindow(nowMs = { 0L }))

        val result = coalescer.coalesceWithProof(chatId, listOf(photo(chatId, first, albumId)), maxNetworked = 1)

        assertEquals(0, td.rpcCount("GetChatHistory"))
        assertEquals(setOf(albumId), result.settledAlbumIds)
        assertEquals(3, result.messages.size)
    }

    // --- in-channel search ---------------------------------------------------------

    @Test
    fun `a search with twenty album hits completes only the budgeted top hits`() = runTest {
        val harness = PostsRepositoryTestHarness(this)
        val chatId = -8400L
        harness.td.onAny("GetMessageLocally") { TdApi.Error(404, "not local") }
        harness.td.onAny("GetChatHistory") { req -> surroundOf(chatId, (req as TdApi.GetChatHistory).fromMessageId) }
        // Newest first, as SearchChatMessages returns them: album 19 is the top hit.
        val hitAlbums = (19 downTo 0).toList()
        harness.td.onAny("SearchChatMessages") {
            TdApi.FoundChatMessages(
                hitAlbums.size,
                hitAlbums.map { k -> photo(chatId, albumFirstId(k), albumIdOf(k)) }.toTypedArray(),
                0L,
            )
        }

        val results = harness.repo.searchInChannel(chatId, "cats").getOrThrow()

        assertEquals(SEARCH_ALBUM_NETWORK_BUDGET, harness.td.rpcCount("GetChatHistory"), "one query costs at most the budget")
        assertEquals(20, results.size, "every hit is still listed")
        for (k in hitAlbums.take(SEARCH_ALBUM_NETWORK_BUDGET)) {
            assertEquals(3, results.single { it.mediaAlbumId == albumIdOf(k) }.albumMessageIds.size, "top hit $k is whole")
        }
        for (k in hitAlbums.drop(SEARCH_ALBUM_NETWORK_BUDGET)) {
            assertTrue(results.single { it.mediaAlbumId == albumIdOf(k) }.albumMessageIds.size <= 1, "hit $k stays offline")
        }
    }

    @Test
    fun `a search under a full history window stays offline`() = runTest {
        val harness = PostsRepositoryTestHarness(this)
        val chatId = -8500L
        repeat(ALBUM_COMPLETION_WINDOW_CEILING) { harness.historyWindow.record() }
        harness.td.onAny("GetMessageLocally") { TdApi.Error(404, "not local") }
        harness.td.onAny("GetChatHistory") { error("must not network with a full window") }
        harness.td.onAny("SearchChatMessages") {
            TdApi.FoundChatMessages(1, arrayOf(photo(chatId, albumFirstId(0), albumIdOf(0))), 0L)
        }

        val results = harness.repo.searchInChannel(chatId, "cats").getOrThrow()

        assertEquals(0, harness.td.rpcCount("GetChatHistory"))
        assertEquals(1, results.size)
    }

    @Test
    fun `a superseded search cancels its pending album fetches`() = runTest {
        val harness = PostsRepositoryTestHarness(this)
        val chatId = -8600L
        val started = AtomicInteger(0)
        val never = CompletableDeferred<TdApi.Object>()
        harness.td.onAny("GetMessageLocally") { TdApi.Error(404, "not local") }
        harness.td.onAnySuspending("GetChatHistory") {
            started.incrementAndGet()
            never.await()
        }
        harness.td.onAny("SearchChatMessages") {
            TdApi.FoundChatMessages(
                6,
                (0 until 6).map { k -> photo(chatId, albumFirstId(k), albumIdOf(k)) }.toTypedArray(),
                0L,
            )
        }

        val search = async { harness.repo.searchInChannel(chatId, "cats").getOrThrow() }
        harness.runCurrent()
        search.cancel()
        harness.advanceUntilIdle()

        assertTrue(search.isCancelled, "the cancelled query does not complete")
        assertTrue(started.get() <= 2, "only the fetches holding a permit ever started: ${started.get()}")
    }

    // --- possibly-partial verdict + widened Layer-2 repair ---------------------------

    @Test
    fun `a short album from a lastMessage lead is flagged, repaired once and not re-fetched`() = runTest {
        val harness = PostsRepositoryTestHarness(this)
        val chatId = -8700L
        val albumId = 7_001L
        val ids = (11L..15L).map { it * stride } // 5 members; the lead is the newest
        // Only members 3..5 are in the local store; 1, 2 and everything around are not.
        harness.td.onAny("GetMessageLocally") { req ->
            val id = (req as TdApi.GetMessageLocally).messageId
            if (id in ids.drop(2)) photo(chatId, id, albumId) else TdApi.Error(404, "not local")
        }
        harness.td.onAny("GetChatHistory") { error("lead ingest must stay offline") }

        harness.td.emitUpdate(TdApi.UpdateNewChat(harness.fakeChannel(id = chatId, lastMessage = photo(chatId, ids.last(), albumId))))
        harness.advanceUntilIdle()

        val card = harness.repo.posts.value.single()
        assertEquals(3, card.albumMessageIds.size, "pre-condition: 3 of 5 recovered offline")
        assertEquals(0, harness.td.rpcCount("GetChatHistory"))
        assertTrue(harness.repo.albumMayBeIncomplete(chatId, albumId), "a 3-member album with an unknown lower edge is flagged")

        harness.td.onAny("GetMessage") { req ->
            val q = req as TdApi.GetMessage
            photo(q.chatId, q.messageId, albumId)
        }
        // A real server slice: every member plus the post below the album (none above:
        // the album is the channel's newest post).
        harness.td.onAny("GetChatHistory") {
            val window = ids.map { photo(chatId, it, albumId) } + photo(chatId, ids.first() - stride, 0L)
            TdApi.Messages(window.size, window.toTypedArray())
        }
        harness.repo.requestAlbumRepair(chatId, card.id, albumId)
        harness.advanceUntilIdle()

        assertEquals(5, harness.repo.posts.value.single().albumMessageIds.size, "the repair completes the album")
        assertEquals(1, harness.td.rpcCount("GetChatHistory"))
        assertFalse(harness.repo.albumMayBeIncomplete(chatId, albumId), "settled → verified for the session")

        // The next focus of the same card spends nothing.
        harness.repo.requestAlbumRepair(chatId, harness.repo.posts.value.single().id, albumId)
        harness.advanceUntilIdle()
        assertEquals(1, harness.td.rpcCount("GetChatHistory"), "a verified album is not re-fetched")
    }

    @Test
    fun `the repair spends nothing while the history window is at the ceiling`() = runTest {
        val harness = PostsRepositoryTestHarness(this)
        val chatId = -8750L
        val albumId = 7_051L
        val ids = (21L..23L).map { it * stride }
        harness.td.onAny("GetMessageLocally") { req ->
            val id = (req as TdApi.GetMessageLocally).messageId
            if (id in ids.drop(1)) photo(chatId, id, albumId) else TdApi.Error(404, "not local")
        }
        harness.td.onAny("GetMessage") { req -> photo(chatId, (req as TdApi.GetMessage).messageId, albumId) }
        harness.td.onAny("GetChatHistory") { error("must not network with a full window") }
        harness.td.emitUpdate(TdApi.UpdateNewChat(harness.fakeChannel(id = chatId, lastMessage = photo(chatId, ids.last(), albumId))))
        harness.advanceUntilIdle()
        assertTrue(harness.repo.albumMayBeIncomplete(chatId, albumId))

        repeat(ALBUM_COMPLETION_WINDOW_CEILING) { harness.historyWindow.record() }
        harness.repo.requestAlbumRepair(chatId, harness.repo.posts.value.single().id, albumId)
        harness.advanceUntilIdle()

        assertEquals(0, harness.td.rpcCount("GetChatHistory"))
        assertTrue(harness.repo.albumMayBeIncomplete(chatId, albumId), "left flagged for a later focus")
    }

    @Test
    fun `a normal live album burst issues no history call and is not flagged`() = runTest {
        val harness = PostsRepositoryTestHarness(this)
        val chatId = -8800L
        val albumId = 7_101L
        harness.td.onAny("LoadChats") { TdApi.Error(404, "no more") }
        harness.td.emitUpdate(TdApi.UpdateNewChat(harness.fakeChannel(id = chatId)))
        harness.repo.refresh()
        harness.advanceUntilIdle()
        assertTrue(harness.repo.initialSyncDone.value, "pre-condition: live mode")

        // Nothing around the album is local, so it can't be proven — and must not need to be.
        harness.td.onAny("GetMessageLocally") { TdApi.Error(404, "not local") }
        harness.td.onAny("GetChatHistory") { error("a live album must not network") }
        val members = (31L..35L).map { photo(chatId, it * stride, albumId) }
        for (m in members) harness.td.emitUpdate(TdApi.UpdateNewMessage(m))
        harness.td.emitUpdate(TdApi.UpdateChatLastMessage(chatId, members.last(), emptyArray()))
        harness.advanceUntilIdle()

        assertEquals(5, harness.repo.posts.value.single().albumMessageIds.size)
        assertEquals(0, harness.td.rpcCount("GetChatHistory"))
        assertFalse(harness.repo.albumMayBeIncomplete(chatId, albumId), "live bursts get no possibly-partial verdict")
    }

    @Test
    fun `an echo-only album flush is judged like a lead`() = runTest {
        val harness = PostsRepositoryTestHarness(this)
        val chatId = -8850L
        val albumId = 7_151L
        harness.td.onAny("LoadChats") { TdApi.Error(404, "no more") }
        harness.td.emitUpdate(TdApi.UpdateNewChat(harness.fakeChannel(id = chatId)))
        harness.repo.refresh()
        harness.advanceUntilIdle()

        harness.td.onAny("GetMessageLocally") { TdApi.Error(404, "not local") }
        // The last message changed without a new message (e.g. the newest post was deleted).
        harness.td.emitUpdate(TdApi.UpdateChatLastMessage(chatId, photo(chatId, 41L * stride, albumId), emptyArray()))
        harness.advanceUntilIdle()

        assertEquals(1, harness.repo.posts.value.size)
        assertTrue(harness.repo.albumMayBeIncomplete(chatId, albumId))
    }

    @Test
    fun `logout clears the possibly-partial flags`() = runTest {
        val harness = PostsRepositoryTestHarness(this)
        val chatId = -8900L
        val albumId = 7_201L
        harness.td.onAny("GetMessageLocally") { TdApi.Error(404, "not local") }
        harness.td.emitUpdate(TdApi.UpdateNewChat(harness.fakeChannel(id = chatId, lastMessage = photo(chatId, 51L * stride, albumId))))
        harness.advanceUntilIdle()
        assertTrue(harness.repo.albumMayBeIncomplete(chatId, albumId), "pre-condition: flagged")

        harness.repo.clear()

        assertFalse(harness.repo.albumMayBeIncomplete(chatId, albumId))
    }

    // --- fixtures ------------------------------------------------------------------

    /** Album k: three members at ids (100 + 10k) .. (102 + 10k) on the stride. */
    private fun albumFirstId(k: Int): Long = (100L + 10L * k) * stride

    private fun albumIdOf(k: Int): Long = 9_000L + k

    /**
     * The server's surround window around [anchorId]: the anchor's whole 3-member album plus
     * one non-member post below and above it.
     */
    private fun surroundOf(chatId: Long, anchorId: Long): TdApi.Messages {
        val k = ((anchorId / stride - 100L) / 10L).toInt()
        val first = albumFirstId(k)
        val window = (0L..2L).map { photo(chatId, first + it * stride, albumIdOf(k)) } +
            photo(chatId, first - stride, 0L) +
            photo(chatId, first + 3 * stride, 0L)
        return TdApi.Messages(window.size, window.toTypedArray())
    }

    // --- one channel page of small albums ---------------------------------------------

    @Test
    fun `a history page of forty two-photo albums fetches only the albums cut by its edges`() = runTest {
        val chatId = -8300L
        val td = FakeTdSender()
        td.onAny("GetChatHistory") { TdApi.Messages(0, emptyArray()) }
        // 80 consecutive messages: albums 1..40, two members each.
        val page = (0 until 80).map { i -> photo(chatId, (1_000L + i) * stride, 500L + i / 2) }

        val result = AlbumCoalescer(td).coalesce(chatId, page, onlyLocal = false)

        assertTrue(td.rpcCount("GetChatHistory") <= 2, "surround fetches: ${td.rpcCount("GetChatHistory")}")
        assertEquals(page.map { it.id }.toSet(), result.map { it.id }.toSet())
    }

    @Test
    fun `only albums with a non-member on both sides inside the page are bounded`() {
        val chatId = -8301L
        val page = listOf(
            photo(chatId, 1 * stride, 7L), // album 7 touches the page's lower edge
            photo(chatId, 2 * stride, 7L),
            photo(chatId, 3 * stride, 0L),
            photo(chatId, 4 * stride, 8L), // album 8: bounded by 3 and 6
            photo(chatId, 5 * stride, 8L),
            photo(chatId, 6 * stride, 0L),
            photo(chatId, 7 * stride, 9L), // album 9 touches the upper edge
        )
        assertEquals(setOf(8L), dev.lyo.hortay.data.posts.albumsBoundedInPage(page))
    }

    private fun photo(chatId: Long, messageId: Long, mediaAlbumId: Long): TdApi.Message = TdApi.Message().apply {
        this.id = messageId
        this.chatId = chatId
        this.date = baseDate
        this.mediaAlbumId = mediaAlbumId
        this.senderId = TdApi.MessageSenderChat(chatId)
        this.content = TdApi.MessagePhoto().apply {
            photo = TdApi.Photo(false, null, emptyArray())
            caption = TdApi.FormattedText("", emptyArray())
        }
    }
}
