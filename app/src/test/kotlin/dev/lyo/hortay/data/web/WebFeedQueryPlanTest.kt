package dev.lyo.hortay.data.web

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.lyo.hortay.data.web.db.WebDatabase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The two web.db queries a guest sweep runs over every stored post keep their
 * post-limited plans (see the comments on `selectFeed` / `selectChannelsWithStaleMedia`
 * in Post.sq). With a plain JOIN the planner started from `channel` and sorted every
 * stored post of every followed channel — 35 000 rows, ~66 MB of text and JSON on 200
 * channels — on each of the several feed re-reads a second a sweep triggers.
 */
class WebFeedQueryPlanTest {

    /** Remembers the SQL of the last query, so the test explains what SQLDelight generated. */
    private class RecordingDriver(private val delegate: SqlDriver) : SqlDriver by delegate {
        var lastSql: String? = null

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            lastSql = sql
            return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
        }
    }

    private val jdbc = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { WebDatabase.Schema.create(it) }
    private val driver = RecordingDriver(jdbc)
    private val db = WebDatabase(driver)

    private fun planOf(sql: String, params: Int): List<String> {
        val lines = mutableListOf<String>()
        jdbc.executeQuery(null, "EXPLAIN QUERY PLAN $sql", { c ->
            while (c.next().value) lines += c.getString(3).orEmpty()
            QueryResult.Unit
        }, params) {
            // Plans don't depend on the bound values; bind something of the right kind.
            for (i in 0 until params) bindLong(i, 1L)
        }
        return lines
    }

    @Test
    fun `merged feed walks posts newest first and never sorts the whole table`() {
        db.postQueries.selectFeed(1000).executeAsList()
        val plan = planOf(driver.lastSql!!, params = 1)
        assertTrue(plan.first().startsWith("SCAN post USING INDEX post_published_idx"), plan.toString())
        assertFalse(plan.any { it == "USE TEMP B-TREE FOR ORDER BY" }, plan.toString())
    }

    @Test
    fun `stale media lookup probes one newest post per channel`() {
        db.postQueries.selectChannelsWithStaleMedia(0L).executeAsList()
        val plan = planOf(driver.lastSql!!, params = 1)
        assertTrue(plan.first().startsWith("SEARCH channel"), plan.toString())
        assertTrue(plan.any { it.startsWith("SEARCH post USING INDEX") && "seq=?" in it }, plan.toString())
    }

    @Test
    fun `retention scans one index once and searches per channel without a sort`() {
        db.postQueries.channelsOverRetention(200L).executeAsList()
        val groupPlan = planOf(driver.lastSql!!, params = 1)
        assertTrue(groupPlan.first().startsWith("SCAN post USING"), groupPlan.toString())
        assertFalse(groupPlan.any { "TEMP B-TREE FOR GROUP BY" in it }, groupPlan.toString())
        assertFalse(groupPlan.any { "CORRELATED" in it }, groupPlan.toString())

        db.postQueries.selectRetentionCutoff("a", 199L).executeAsOneOrNull()
        val cutoffPlan = planOf(driver.lastSql!!, params = 2)
        assertTrue(cutoffPlan.first().startsWith("SEARCH post USING INDEX post_channel_published_idx"), cutoffPlan.toString())
    }

    @Test
    fun `stale media lookup still returns only channels whose newest post is old`() {
        jdbc.execute(
            null,
            "INSERT INTO channel(username, title, is_subscribed) VALUES ('a','a',1),('b','b',1),('c','c',0)",
            0,
        )
        fun post(ch: String, seq: Long, fetchedAt: Long) = jdbc.execute(
            null,
            "INSERT INTO post(channel_username, seq, id, published_at_iso, published_at_ms, fetched_at_ms) " +
                "VALUES ('$ch', $seq, '$ch/$seq', '', $seq, $fetchedAt)",
            0,
        )
        post("a", 1, fetchedAt = 10) // old, but not the newest of a
        post("a", 2, fetchedAt = 500)
        post("b", 1, fetchedAt = 500)
        post("b", 2, fetchedAt = 10) // newest of b is old
        post("c", 1, fetchedAt = 10) // not subscribed
        assertEquals(listOf("b"), db.postQueries.selectChannelsWithStaleMedia(100L).executeAsList())
    }
}
