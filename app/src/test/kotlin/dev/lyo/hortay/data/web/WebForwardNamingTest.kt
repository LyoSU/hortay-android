package dev.lyo.hortay.data.web

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.lyo.hortay.data.FakeStrings
import dev.lyo.hortay.data.web.db.WebDatabase
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * A guest forward the list page leaves unnamed gets its name from the post's embed page
 * ([WebForwardResolver]) and keeps it through later list fetches, against real SQL.
 */
class WebForwardNamingTest {

    private fun newRepo(): WebRepository {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        WebDatabase.Schema.create(driver)
        return WebRepository(WebDatabase(driver), FakeStrings, ioDispatcher = Dispatchers.Unconfined)
    }

    private fun post(seq: Long, forward: WebForwardSource?, views: String = "1") = WebPost(
        id = "chan/$seq",
        seq = seq,
        publishedAt = "2026-01-01T00:00:00+00:00",
        textHtml = "post $seq",
        media = persistentListOf(),
        webPreview = null,
        forwardedFrom = forward,
        views = views,
        reactions = persistentListOf(),
    )

    private fun page(vararg posts: WebPost) = WebChannelPage(
        channel = WebChannelInfo(
            username = "chan", title = "chan", description = "",
            avatarUrl = null, subscribers = null, isVerified = false,
        ),
        posts = persistentListOf(*posts),
        olderCursor = null,
    )

    private val unnamed = WebForwardSource("", "")
    private val named = WebForwardSource("Суспільне Суми", "https://t.me/suspilnesumy/49749")

    @Test
    fun `a named source survives the list page blanking it again`() = runTest {
        val repo = newRepo()
        repo.subscribe("chan")
        repo.ingestPage(page(post(1, unnamed)), null, null, fetchedAtMs = 1_000L)
        repo.nameForwardSource("chan", 1, named)
        assertEquals(named, repo.forwardSource("chan", 1))

        // The next sweep prints the same post unnamed again, with new views.
        repo.ingestPage(page(post(1, unnamed, views = "2")), null, null, fetchedAtMs = 2_000L)
        assertEquals(named, repo.forwardSource("chan", 1))
    }

    @Test
    fun `a source the list page names itself wins`() = runTest {
        val repo = newRepo()
        repo.subscribe("chan")
        repo.ingestPage(page(post(1, unnamed)), null, null, fetchedAtMs = 1_000L)
        repo.nameForwardSource("chan", 1, named)
        val other = WebForwardSource("Інший", "https://t.me/other/5")
        repo.ingestPage(page(post(1, other)), null, null, fetchedAtMs = 2_000L)
        assertEquals(other, repo.forwardSource("chan", 1))
        // Naming only fills an unnamed source, never overwrites one.
        repo.nameForwardSource("chan", 1, named)
        assertEquals(other, repo.forwardSource("chan", 1))
    }

    @Test
    fun `the resolver fetches unnamed sources once and skips named ones`() = runTest {
        val repo = newRepo()
        val fetched = mutableListOf<Pair<String, Long>>()
        val embed = """
            <html><body><div class="tgme_widget_message" data-post="chan/1">
            <div class="tgme_widget_message_forwarded_from">Forwarded from&nbsp;<a class="tgme_widget_message_forwarded_from_name" href="https://t.me/suspilnesumy/49749"><span dir="auto">Суспільне Суми</span></a></div>
            </div></body></html>
        """.trimIndent()
        repo.subscribe("chan")
        repo.ingestPage(
            page(post(1, unnamed), post(2, WebForwardSource("Private", ""))),
            null, null, fetchedAtMs = 1_000L,
        )
        // An unconfined child of the test scheduler: the resolver's queue loop starts at once
        // and its spacing delay runs on virtual time.
        val resolverJob = Job()
        val resolverScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler) + resolverJob)
        val resolver = WebForwardResolver(
            repository = repo,
            fetchEmbed = { u, s -> fetched += u to s; embed },
            isGated = { false },
            scope = resolverScope,
        )
        resolver.request("chan", 1)
        resolver.request("chan", 1)
        resolver.request("chan", 2)
        advanceUntilIdle()
        assertEquals(listOf("chan" to 1L), fetched)
        assertEquals(named, repo.forwardSource("chan", 1))
        resolverJob.cancel()
    }

    @Test
    fun `mark all read moves cursors to the newest post and undo restores them`() = runTest {
        val repo = newRepo()
        val id = WebPostAdapter.stableChatId("chan")
        repo.subscribe("chan")
        repo.ingestPage(page(post(1, null), post(2, null), post(3, null)), null, null, fetchedAtMs = 1_000L)
        repo.markChannelRead("chan", 1)

        val changed = repo.markChannelsReadToNewest(listOf("chan", "missing"))
        assertEquals(mapOf("chan" to (1L to 3L)), changed)
        assertEquals(3L, repo.observeReadCursors().first()[id])

        repo.restoreReadCursors(changed)
        assertEquals(1L, repo.observeReadCursors().first()[id])
    }

    @Test
    fun `undo keeps a cursor the reader moved after the bulk mark`() = runTest {
        val repo = newRepo()
        val id = WebPostAdapter.stableChatId("chan")
        repo.subscribe("chan")
        repo.ingestPage(page(post(1, null), post(2, null)), null, null, fetchedAtMs = 1_000L)
        val changed = repo.markChannelsReadToNewest(listOf("chan"))
        repo.ingestPage(page(post(1, null), post(2, null), post(3, null)), null, null, fetchedAtMs = 2_000L)
        repo.markChannelRead("chan", 3)

        repo.restoreReadCursors(changed)
        assertEquals(3L, repo.observeReadCursors().first()[id])
    }
}
