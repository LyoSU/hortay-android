package dev.lyo.hortay.data.web

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.lyo.hortay.data.FakeStrings
import dev.lyo.hortay.data.web.db.WebDatabase
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * The media counters under a guest channel's subscriber count: matched by type label (a zero
 * counter is left out, so position lies), stored as one JSON column, wiped with the rest of
 * the cached payload, and added to an existing v8 database by 8.sqm.
 */
class WebChannelCountersTest {

    private fun fixture(name: String): String =
        javaClass.classLoader!!.getResourceAsStream("tme-samples/$name")!!.bufferedReader().use { it.readText() }

    @Test
    fun `every counter of a full page is read by its label`() {
        val page = TmePageParser.parse(fixture("bbbreaking-real.html"), "bbbreaking")!!
        assertEquals("1.96M", page.channel.subscribers)
        assertEquals(WebChannelCounters(photos = "18.1K", videos = "6.15K", files = "122", links = "21.8K"), page.channel.counters)
    }

    @Test
    fun `a missing counter does not shift the others`() {
        // durov has no files: photos, videos, links follow the subscriber count directly.
        val page = TmePageParser.parse(fixture("durov-real.html"), "durov")!!
        assertEquals(WebChannelCounters(photos = "93", videos = "39", files = null, links = "177"), page.channel.counters)
    }

    @Test
    fun `unknown labels yield no counters rather than wrong ones`() {
        val html = """
            <html><body><div class="tgme_channel_info">
            <div class="tgme_channel_info_header"><div class="tgme_channel_info_header_title"><span>Kanal</span></div></div>
            <div class="tgme_channel_info_counters">
            <div class="tgme_channel_info_counter"><span class="counter_value">5K</span> <span class="counter_type">subskrybentów</span></div>
            <div class="tgme_channel_info_counter"><span class="counter_value">12</span> <span class="counter_type">zdjęć</span></div>
            </div></div><section class="tgme_channel_history"></section></body></html>
        """.trimIndent()
        val page = TmePageParser.parse(html, "kanal")!!
        assertEquals("5K", page.channel.subscribers)
        assertTrue(page.channel.counters.isEmpty)
    }

    @Test
    fun `counters round-trip through the channel row and clear with the cache`() = runTest {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        WebDatabase.Schema.create(driver)
        val db = WebDatabase(driver)
        val repo = WebRepository(db, FakeStrings, ioDispatcher = Dispatchers.Unconfined)
        repo.subscribe("news")
        val counters = WebChannelCounters(photos = "1.2K", links = "7")
        repo.ingestPage(
            WebChannelPage(
                channel = WebChannelInfo("news", "News", "", null, "10K", false, counters),
                posts = persistentListOf(),
                olderCursor = null,
            ),
            null,
            null,
            1_000L,
        )
        assertEquals(counters, repo.observeAllChannels().first().single().info.counters)

        db.channelQueries.resetCachedPayload()
        assertEquals(WebChannelCounters.None, repo.observeAllChannels().first().single().info.counters)
        driver.close()
    }

    @Test
    fun `8_sqm adds the column to a v8 database and keeps its rows`(@TempDir dir: File) {
        val file = File(dir, "web.db")
        File("src/main/sqldelight/databases/8.db").copyTo(file)
        val driver = JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}")
        driver.execute(null, "INSERT INTO channel(username, title) VALUES ('old', 'Old')", 0)
        WebDatabase.Schema.migrate(driver, 8, WebDatabase.Schema.version)

        val row = WebDatabase(driver).channelQueries.selectByUsername("old").executeAsOne()
        assertEquals("Old", row.title)
        assertNull(row.counters_json)
        driver.close()
    }
}
