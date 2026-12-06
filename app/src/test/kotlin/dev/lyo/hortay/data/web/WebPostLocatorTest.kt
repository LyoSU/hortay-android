package dev.lyo.hortay.data.web

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.lyo.hortay.data.FakeStrings
import dev.lyo.hortay.data.web.db.WebDatabase
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * [WebPostLocator] over a real in-memory web.db and a scripted `?before=` fetch: a guest reply
 * jump / peek reads web.db first, makes at most one request, stores only on [loadAround],
 * and records the hole above an island page as the channel's gap.
 */
class WebPostLocatorTest {

    private val channel = "chan"

    private fun newRepo(): WebRepository {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        WebDatabase.Schema.create(driver)
        return WebRepository(WebDatabase(driver), FakeStrings, ioDispatcher = Dispatchers.Unconfined)
    }

    private fun post(seq: Long) = WebPost(
        id = "$channel/$seq",
        seq = seq,
        publishedAt = "2026-01-01T00:00:${(seq % 60).toString().padStart(2, '0')}+00:00",
        textHtml = "post $seq",
        media = persistentListOf(),
        webPreview = null,
        forwardedFrom = null,
        views = "1",
        reactions = persistentListOf(),
    )

    private fun photo() = WebMedia(
        kind = WebMedia.Kind.Photo,
        url = "https://cdn.example/p.jpg",
        aspectRatio = 1f,
        durationSec = null,
        thumbnailUrl = null,
    )

    private fun page(seqs: LongRange) = WebChannelPage(
        channel = WebChannelInfo(
            username = channel, title = "Chan", description = "",
            avatarUrl = null, subscribers = null, isVerified = false,
        ),
        posts = seqs.map(::post).toPersistentList(),
        olderCursor = null,
        listedSeqs = seqs.toList().toPersistentList(),
    )

    private class FakeFetch(var answer: (Long) -> FetchResult) {
        val asked = mutableListOf<Long>()
        suspend fun fetch(@Suppress("UNUSED_PARAMETER") username: String, before: Long): FetchResult {
            asked += before
            return answer(before)
        }
    }

    private fun locator(repo: WebRepository, fetch: FakeFetch, gated: Boolean = false) = WebPostLocator(
        repository = repo,
        isGated = { gated },
        lockFor = { Mutex() },
        fetchBefore = fetch::fetch,
        nowMs = { 1_000L },
    )

    private suspend fun seed(repo: WebRepository, seqs: LongRange) {
        repo.subscribe(channel)
        repo.ingestPage(page(seqs), etag = null, lastModified = null, fetchedAtMs = 1_000L)
    }

    @Test
    fun `a stored post is found without a request`() = runTest {
        val repo = newRepo()
        seed(repo, 100L..119L)
        val fetch = FakeFetch { error("no request expected") }

        assertEquals(AroundResult.Found(105L), locator(repo, fetch).loadAround(channel, 105L))
        assertEquals(105L, locator(repo, fetch).peek(channel, 105L)?.id)
        assertEquals(emptyList<Long>(), fetch.asked)
    }

    @Test
    fun `a post below the stored ones loads its page and records the hole above it`() = runTest {
        val repo = newRepo()
        seed(repo, 100L..119L)
        val fetch = FakeFetch { FetchResult.Page(page(41L..60L), null, null) }

        assertEquals(AroundResult.Found(60L), locator(repo, fetch).loadAround(channel, 60L))
        assertEquals(listOf(61L), fetch.asked)
        assertNotNull(repo.postBySeq(channel, 60L))
        assertEquals(WebRepository.PendingGap(beforeSeq = 100L, untilSeq = 60L), repo.pendingGap(channel))
    }

    @Test
    fun `a page without the post is NotFound and stores nothing`() = runTest {
        val repo = newRepo()
        seed(repo, 100L..119L)
        val fetch = FakeFetch { FetchResult.Page(page(41L..59L), null, null) }

        assertEquals(AroundResult.NotFound, locator(repo, fetch).loadAround(channel, 60L))
        assertNull(repo.postBySeq(channel, 41L))
        assertNull(repo.pendingGap(channel))
    }

    @Test
    fun `the rate-limit gate answers at once`() = runTest {
        val repo = newRepo()
        seed(repo, 100L..119L)
        val fetch = FakeFetch { error("no request expected") }

        assertEquals(AroundResult.RateLimited, locator(repo, fetch, gated = true).loadAround(channel, 60L))
        assertNull(locator(repo, fetch, gated = true).peek(channel, 60L))
    }

    @Test
    fun `a peek reads the fetched page without storing it`() = runTest {
        val repo = newRepo()
        seed(repo, 100L..119L)
        val fetch = FakeFetch { FetchResult.Page(page(41L..60L), null, null) }

        val peeked = locator(repo, fetch).peek(channel, 60L)

        assertEquals(60L, peeked?.id)
        assertEquals("Chan", peeked?.senderName)
        assertNull(repo.postBySeq(channel, 60L))
    }

    @Test
    fun `a reply to a later album member lands on the album's row`() = runTest {
        val repo = newRepo()
        seed(repo, 100L..119L)
        // Page ends at the album 58..60 (shown as one message keyed 58) and lists 61 after it.
        val albumPage = page(41L..58L).let { p ->
            val album = post(58L).copy(media = List(3) { photo() }.toPersistentList())
            p.copy(posts = (p.posts.filter { it.seq != 58L } + album).toPersistentList())
        }
        val fetch = FakeFetch { FetchResult.Page(albumPage, null, null) }

        assertEquals(AroundResult.Found(58L), locator(repo, fetch).loadAround(channel, 60L))
        // Now stored: the next jump to any member resolves offline.
        assertEquals(AroundResult.Found(58L), locator(repo, FakeFetch { error("offline") }).loadAround(channel, 59L))
        assertEquals(listOf(61L), fetch.asked)
    }

    @Test
    fun `album row resolution`() {
        val rows = listOf(AlbumRow(10L, 1), AlbumRow(11L, 3), AlbumRow(14L, 1))
        assertEquals(10L, albumRowFor(10L, rows))
        assertEquals(11L, albumRowFor(12L, rows))
        assertEquals(11L, albumRowFor(13L, rows))
        assertEquals(14L, albumRowFor(14L, rows))
        // Past the album's members, and past a single-media post: not shown by any row.
        assertNull(albumRowFor(15L, rows))
        assertNull(albumRowFor(9L, rows))
        assertNull(albumRowFor(16L, listOf(AlbumRow(14L, 1))))
    }

    @Test
    fun `island gap only when the page doesn't touch the stored posts`() {
        assertEquals(WebRepository.PendingGap(100L, 60L), islandGap(islandTop = 60L, storedCursor = 100L))
        assertNull(islandGap(islandTop = 99L, storedCursor = 100L))
        assertNull(islandGap(islandTop = 120L, storedCursor = 100L))
        assertNull(islandGap(islandTop = 60L, storedCursor = null))
    }
}
