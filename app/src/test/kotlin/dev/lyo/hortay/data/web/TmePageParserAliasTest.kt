package dev.lyo.hortay.data.web

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.lyo.hortay.data.FakeStrings
import dev.lyo.hortay.data.web.db.WebDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * A channel followed through a secondary (collectible) username: `t.me/s/<alias>` prints
 * the primary handle in its header and in every `data-post`. The page must still land
 * under the followed handle, while a post of another channel embedded in it stays foreign
 * and is dropped by the repository's guard.
 */
class TmePageParserAliasTest {

    private fun post(dataPost: String) = """
        <div class="tgme_widget_message_wrap">
          <div class="tgme_widget_message" data-post="$dataPost">
            <div class="tgme_widget_message_text">post $dataPost</div>
            <a class="tgme_widget_message_date" href=""><time datetime="2026-01-01T00:00:00+00:00"></time></a>
          </div>
        </div>"""

    private fun page(headerHandle: String?, vararg posts: String) = """
        <html><body>
          <div class="tgme_channel_info">
            <div class="tgme_channel_info_header">
              <div class="tgme_channel_info_header_title"><span>Primary</span></div>
              ${headerHandle?.let { "<div class=\"tgme_channel_info_header_username\"><a href=\"\">@$it</a></div>" }.orEmpty()}
            </div>
          </div>
          <section class="tgme_channel_history">${posts.joinToString("") { post(it) }}</section>
        </body></html>
    """.trimIndent()

    @Test
    fun `an alias page is keyed on the fetched handle and keeps a foreign post foreign`() {
        val parsed = TmePageParser.parse(
            page("Primary", "Primary/10", "Other/5", "Primary/11"),
            "alias",
        )!!

        assertEquals("alias", parsed.channel.username)
        assertEquals(listOf("alias/10", "other/5", "alias/11"), parsed.posts.map { it.id })
        // The foreign post's seq must not widen the range the repository prunes from.
        assertEquals(listOf(10L, 11L), parsed.listedSeqs)
    }

    @Test
    fun `without a header handle the majority data-post handle is the page's own`() {
        val parsed = TmePageParser.parse(
            page(null, "Primary/10", "Primary/11", "Other/5"),
            "alias",
        )!!

        assertEquals(listOf("alias/10", "alias/11", "other/5"), parsed.posts.map { it.id })
    }

    @Test
    fun `a page fetched under its own handle is unchanged`() {
        val parsed = TmePageParser.parse(page("Primary", "Primary/10", "Other/5"), "primary")!!

        assertEquals("primary", parsed.channel.username)
        assertEquals(listOf("primary/10", "other/5"), parsed.posts.map { it.id })
    }

    @Test
    fun `an alias page ingests under the followed handle`() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        WebDatabase.Schema.create(driver)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        val repo = WebRepository(WebDatabase(driver), FakeStrings, ioDispatcher = Dispatchers.Unconfined)
        repo.subscribe("alias")

        val parsed = TmePageParser.parse(
            page("Primary", "Primary/10", "Other/5", "Primary/11"),
            "alias",
        )!!
        repo.ingestPage(parsed, etag = null, lastModified = null, fetchedAtMs = 1_000L)

        assertEquals(11L, repo.maxSeq("alias"))
        assertNull(repo.maxSeq("primary"))
        assertNull(repo.maxSeq("other"))
    }
}
