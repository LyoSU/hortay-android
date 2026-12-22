package dev.lyo.hortay.data.web

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.lyo.hortay.data.FakeStrings
import dev.lyo.hortay.data.FormattedText
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.web.db.WebDatabase
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** [WebChannelSearch] over real `t.me/s/durov?q=` pages, and its request and stored-post query. */
class WebChannelSearchTest {

    private fun page(name: String): WebChannelPage {
        val html = javaClass.classLoader!!.getResourceAsStream("tme-search/$name")!!.bufferedReader().readText()
        return checkNotNull(TmePageParser.parse(html, "durov"))
    }

    private fun search(answer: FetchResult, gated: Boolean = false) =
        WebChannelSearch(FakeStrings, isGated = { gated }, fetch = { _, _, _ -> answer })

    private fun TimelinePost.matches(): List<String> {
        val text = when (val c = content) {
            is PostContent.Text -> c.formatted
            is PostContent.PhotoAlbum -> c.caption
            else -> FormattedText.Empty
        }
        return text.spans.filter { it.style == FormattedText.Style.SearchMatch }.map { text.text.substring(it.start, it.end) }
    }

    @Test
    fun `the last page lists its matches newest first with the words marked`() = runTest {
        val found = search(FetchResult.Page(page("durov-last-page.html"), null, null))
            .search("Durov", "privacy", before = 224) as WebSearchResult.Page

        assertEquals(listOf(213L, 209L), found.posts.map { it.id })
        assertNull(found.nextBefore)
        val marked = found.posts.flatMap { it.matches() }
        assertEquals(3, marked.size)
        assertTrue(marked.all { it.equals("privacy", ignoreCase = true) }, marked.toString())
    }

    @Test
    fun `no match is an empty page, not a failure`() = runTest {
        val found = search(FetchResult.Page(page("durov-no-match.html"), null, null)).search("durov", "zzqqxxwwv")
        assertEquals(WebSearchResult.Page(emptyList<TimelinePost>().toPersistentList(), null), found)
    }

    @Test
    fun `the walk only goes down`() = runTest {
        val repeating = page("durov-last-page.html").copy(moreBefore = 224)
        val search = search(FetchResult.Page(repeating, null, null))
        assertEquals(224L, (search.search("durov", "privacy") as WebSearchResult.Page).nextBefore)
        assertNull((search.search("durov", "privacy", before = 224) as WebSearchResult.Page).nextBefore)
    }

    @Test
    fun `a raised gate answers at once and an error page is a failure`() = runTest {
        assertEquals(WebSearchResult.RateLimited, search(FetchResult.NotFound, gated = true).search("durov", "x1"))
        assertEquals(WebSearchResult.RateLimited, search(FetchResult.RateLimited(1_000L)).search("durov", "x1"))
        assertEquals(WebSearchResult.Failed, search(FetchResult.NotFound).search("durov", "x1"))
    }

    @Test
    fun `the query is encoded into the channel's own page`() {
        assertEquals(
            "https://t.me/s/durov?q=a%26before%3D1%20%23x&before=9",
            buildTmePreviewUrl("durov", before = "9", after = null, query = "a&before=1 #x"),
        )
        assertNull(buildTmePreviewUrl("../x", before = null, after = null, query = "a"))
    }

    @Test
    fun `stored posts are searched in one channel, letter case and wildcards aside`() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        WebDatabase.Schema.create(driver)
        val repo = WebRepository(WebDatabase(driver), FakeStrings, ioDispatcher = Dispatchers.Unconfined)
        val sample = page("durov-last-page.html")
        fun store(channel: String, vararg texts: String) = sample.copy(
            channel = sample.channel.copy(username = channel),
            posts = texts.mapIndexed { i, text ->
                sample.posts.first().copy(id = "$channel/${i + 1}", seq = i + 1L, textHtml = text)
            }.toPersistentList(),
            listedSeqs = texts.indices.map { it + 1L }.toPersistentList(),
        )
        repo.ingestPage(store("one", "Привіт усім", "знижка 100%", "знижка 1000"), null, null, 1L)
        repo.ingestPage(store("two", "привіт"), null, null, 1L)

        assertEquals(listOf(1L), repo.searchChannel("One", "привіт").map { it.id })
        assertEquals(listOf(2L), repo.searchChannel("one", "100%").map { it.id })
    }
}
