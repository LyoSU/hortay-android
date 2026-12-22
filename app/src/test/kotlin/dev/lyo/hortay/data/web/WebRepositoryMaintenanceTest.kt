package dev.lyo.hortay.data.web

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.lyo.hortay.data.FakeStrings
import dev.lyo.hortay.data.web.db.WebDatabase
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * web.db behaviour that only shows up against real SQL: the media-TTL sweep
 * selection, ingest vs. subscription state, and search-text case folding.
 */
class WebRepositoryMaintenanceTest {

    private fun newRepo(): Pair<WebRepository, WebDatabase> {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        WebDatabase.Schema.create(driver)
        val db = WebDatabase(driver)
        return WebRepository(db, FakeStrings, ioDispatcher = Dispatchers.Unconfined) to db
    }

    private fun post(
        username: String,
        seq: Long,
        html: String = "post $seq",
        publishedAt: String = "2026-01-01T00:00:00+00:00",
    ) = WebPost(
        id = "$username/$seq",
        seq = seq,
        publishedAt = publishedAt,
        textHtml = html,
        media = persistentListOf(),
        webPreview = null,
        forwardedFrom = null,
        views = "1",
        reactions = persistentListOf(),
    )

    private fun page(username: String, vararg posts: WebPost) = WebChannelPage(
        channel = WebChannelInfo(
            username = username, title = username, description = "",
            avatarUrl = null, subscribers = null, isVerified = false,
        ),
        posts = persistentListOf(*posts),
        olderCursor = null,
    )

    @Test
    fun staleMedia_considersOnlyTheLatestPostPerChannel() = runTest {
        val (repo, _) = newRepo()
        repo.subscribe("fresh")
        repo.subscribe("stale")
        // "fresh": old history fetched long ago, newest page fetched just now.
        repo.ingestPage(page("fresh", post("fresh", 1)), null, null, fetchedAtMs = 1_000L)
        repo.ingestPage(page("fresh", post("fresh", 2)), null, null, fetchedAtMs = 100_000L)
        // "stale": its latest post is older than the TTL cutoff.
        repo.ingestPage(page("stale", post("stale", 1)), null, null, fetchedAtMs = 1_000L)

        assertEquals(listOf("stale"), repo.channelsWithStaleMedia(olderThanMs = 50_000L))
    }

    @Test
    fun ingest_doesNotResurrectAnUnsubscribedChannel() = runTest {
        val (repo, _) = newRepo()
        repo.subscribe("chan")
        // Unsubscribe lands while the fetch is in flight; its page is ingested after.
        repo.unsubscribe("chan")
        repo.ingestPage(page("chan", post("chan", 1)), null, null, fetchedAtMs = 1_000L)

        assertTrue(repo.subscribedUsernames().isEmpty())
    }

    @Test
    fun ingest_keepsAnActiveSubscription() = runTest {
        val (repo, _) = newRepo()
        repo.subscribe("chan")
        repo.ingestPage(page("chan", post("chan", 1)), null, null, fetchedAtMs = 1_000L)

        assertEquals(listOf("chan"), repo.subscribedUsernames())
    }

    @Test
    fun search_matchesNonAsciiTextCaseInsensitively() = runTest {
        val (repo, db) = newRepo()
        repo.subscribe("chan")
        repo.ingestPage(page("chan", post("chan", 1, html = "Привіт, Світе")), null, null, 1_000L)

        val hits = db.postQueries.searchPlain("%привіт%", 10).executeAsList()
        assertEquals(1, hits.size)
    }

    @Test
    fun vacuum_foldsLegacyMixedCaseSearchText() = runTest {
        val (repo, db) = newRepo()
        repo.subscribe("chan")
        repo.ingestPage(page("chan", post("chan", 1, html = "x")), null, null, 1_000L)
        // A row written before ingest lowercased text_plain.
        db.postQueries.updateSearchText("Привіт", "chan/1")
        assertTrue(db.postQueries.searchPlain("%привіт%", 10).executeAsList().isEmpty())

        repo.vacuum()

        assertEquals(1, db.postQueries.searchPlain("%привіт%", 10).executeAsList().size)
    }

    @Test
    fun postMissingFromItsPageRange_isDropped_bookmarkSurvives() = runTest {
        val (repo, db) = newRepo()
        repo.subscribe("chan")
        repo.ingestPage(
            page("chan", post("chan", 1), post("chan", 2), post("chan", 3), post("chan", 4)),
            null, null, fetchedAtMs = 1_000L,
        )
        db.postQueries.setBookmark(true, "chan/3")

        // The channel deleted 2 and 3; the page still spans 1..5.
        val fresh = page("chan", post("chan", 1), post("chan", 4), post("chan", 5))
        repo.ingestPage(
            fresh.copy(listedSeqs = persistentListOf(1L, 4L, 5L)),
            null, null, fetchedAtMs = 2_000L,
        )

        assertNull(db.postQueries.selectFingerprint("chan", 2).executeAsOneOrNull())
        assertNotNull(db.postQueries.selectFingerprint("chan", 3).executeAsOneOrNull())
        assertNotNull(db.postQueries.selectFingerprint("chan", 5).executeAsOneOrNull())
    }

    @Test
    fun reactionChangeAlone_isPersisted() = runTest {
        val (repo, db) = newRepo()
        repo.subscribe("chan")
        repo.ingestPage(page("chan", post("chan", 1)), null, null, fetchedAtMs = 1_000L)

        val reacted = post("chan", 1).copy(
            reactions = persistentListOf(WebReaction(glyph = "👍", emojiId = null, count = "7", isPaid = false)),
        )
        repo.ingestPage(page("chan", reacted), null, null, fetchedAtMs = 2_000L)

        val row = db.postQueries.selectFingerprint("chan", 1).executeAsOne()
        assertTrue(row.reactions_json.contains("👍"))
        assertEquals(2_000L, row.fetched_at_ms)
    }

    @Test
    fun pendingGap_roundTripsAndClears() = runTest {
        val (repo, _) = newRepo()
        repo.subscribe("chan")
        assertNull(repo.pendingGap("chan"))
        repo.saveGap("chan", WebRepository.PendingGap(beforeSeq = 90, untilSeq = 40))
        repo.saveGap("chan", WebRepository.PendingGap(beforeSeq = 70, untilSeq = 40))
        assertEquals(WebRepository.PendingGap(70, 40), repo.pendingGap("chan"))
        repo.clearGap("chan")
        assertNull(repo.pendingGap("chan"))
    }

    @Test
    fun reingestWithBrokenDate_keepsStoredValidTimestamp() = runTest {
        val (repo, db) = newRepo()
        repo.subscribe("chan")
        repo.ingestPage(page("chan", post("chan", 1, html = "a")), null, null, fetchedAtMs = 1_000L)
        val original = db.postQueries.selectFingerprint("chan", 1).executeAsOne()

        // Date selector broke (empty ISO) and the text changed, so the upsert runs.
        repo.ingestPage(
            page("chan", post("chan", 1, html = "b", publishedAt = "")),
            null, null, fetchedAtMs = 9_999_999_999L,
        )

        val after = db.postQueries.selectFingerprint("chan", 1).executeAsOne()
        assertEquals("b", after.text_html)
        assertEquals(original.published_at_ms, after.published_at_ms)
        assertEquals(original.published_at_iso, after.published_at_iso)
    }

    @Test
    fun newPostWithBrokenDate_fallsBackToFetchTime() = runTest {
        val (repo, db) = newRepo()
        repo.subscribe("chan")
        repo.ingestPage(page("chan", post("chan", 1, publishedAt = "")), null, null, fetchedAtMs = 5_000L)

        val row = db.postQueries.selectFingerprint("chan", 1).executeAsOne()
        assertEquals(5_000L, row.published_at_ms)
        assertEquals(5_000L, java.time.OffsetDateTime.parse(row.published_at_iso).toInstant().toEpochMilli())
    }

    @Test
    fun syncBookmarks_flagsRowsAndSurvivesUnsubscribeAndVacuum() = runTest {
        val (repo, db) = newRepo()
        repo.subscribe("chan")
        repo.ingestPage(
            page("chan", post("chan", 1), post("chan", 2), post("chan", 3)),
            null, null, fetchedAtMs = 1_000L,
        )
        val chatId = WebPostAdapter.stableChatId("chan")
        // Includes a key that maps to no guest channel (TDLib-mode bookmark).
        repo.syncBookmarks(setOf("$chatId/1", "-42/7"))

        assertEquals(listOf("chan/1"), db.postQueries.selectBookmarkedIds().executeAsList())

        repo.unsubscribe("chan")
        repo.vacuum(keepPerChannel = 0L)
        val saved = db.postQueries.selectBookmarked { _, seq, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _ -> seq }
            .executeAsList()
        assertEquals(listOf(1L), saved)

        // Un-bookmarking clears the flag again.
        repo.syncBookmarks(emptySet())
        assertTrue(db.postQueries.selectBookmarkedIds().executeAsList().isEmpty())
    }

    @Test
    fun refreshExistingPosts_rewritesKnownRowsOnly() = runTest {
        val (repo, db) = newRepo()
        repo.subscribe("chan")
        repo.ingestPage(page("chan", post("chan", 5)), null, null, fetchedAtMs = 1_000L)

        repo.refreshExistingPosts("chan", listOf(post("chan", 4), post("chan", 5)), fetchedAtMs = 2_000L)

        assertNull(db.postQueries.selectFingerprint("chan", 4).executeAsOneOrNull())
        assertEquals(2_000L, db.postQueries.selectFingerprint("chan", 5).executeAsOne().fetched_at_ms)
    }

    @Test
    fun ingestPage_dropsPostsNamingAnotherChannel() = runTest {
        val (repo, db) = newRepo()
        repo.subscribe("chan")
        repo.subscribe("victim")
        repo.ingestPage(page("chan", post("chan", 1), post("victim", 2)), null, null, 1_000L)

        assertNotNull(db.postQueries.selectFingerprint("chan", 1).executeAsOneOrNull())
        assertNull(db.postQueries.selectFingerprint("victim", 2).executeAsOneOrNull())
    }

    @Test
    fun ingestOlderPosts_dropsPostsNamingAnotherChannel_ignoringCase() = runTest {
        val (repo, db) = newRepo()
        repo.subscribe("chan")
        repo.subscribe("victim")

        repo.ingestOlderPosts("chan", listOf(post("Chan", 3), post("victim", 4)), fetchedAtMs = 1_000L)

        assertNotNull(db.postQueries.selectFingerprint("Chan", 3).executeAsOneOrNull())
        assertNull(db.postQueries.selectFingerprint("victim", 4).executeAsOneOrNull())
    }

    @Test
    fun vacuum_withoutFold_leavesSearchTextUntouched() = runTest {
        val (repo, db) = newRepo()
        repo.subscribe("chan")
        repo.ingestPage(page("chan", post("chan", 1, html = "x")), null, null, 1_000L)
        db.postQueries.updateSearchText("Привіт", "chan/1")

        repo.vacuum(foldSearchText = false)

        assertTrue(db.postQueries.searchPlain("%привіт%", 10).executeAsList().isEmpty())
    }

    /** A real newest page: lists [listed] as the parser does from the DOM. */
    private fun listedPage(username: String, listed: List<Long>) = page(
        username,
        *listed.map { post(username, it) }.toTypedArray(),
    ).copy(listedSeqs = persistentListOf(*listed.toTypedArray()))

    private fun WebDatabase.seqsOf(username: String): List<Long> =
        postQueries.selectRawByChannel(username).executeAsList().map { it.seq }.sorted()

    @Test
    fun ingestPage_freshNewestPage_dropsDeletedNewestPostButKeepsBookmarks() = runTest {
        val (repo, db) = newRepo()
        repo.subscribe("chan")
        repo.ingestPage(listedPage("chan", listOf(1, 2, 3, 4)), null, null, fetchedAtMs = 1_000L)
        repo.syncBookmarks(setOf("${WebPostAdapter.stableChatId("chan")}/4"))

        // #3 and #4 deleted: the page now tops out at #2.
        repo.ingestPage(
            listedPage("chan", listOf(1, 2)), null, null, fetchedAtMs = 2_000L,
            pruneAboveNewest = true,
        )

        assertEquals(listOf(1L, 2L, 4L), db.seqsOf("chan"))
    }

    @Test
    fun ingestPage_withoutPrune_keepsPostsAboveThePage() = runTest {
        val (repo, db) = newRepo()
        repo.subscribe("chan")
        repo.ingestPage(listedPage("chan", listOf(1, 2, 3)), null, null, fetchedAtMs = 1_000L)

        // A cached or otherwise possibly older copy of page 1 must not prune.
        repo.ingestPage(listedPage("chan", listOf(1, 2)), null, null, fetchedAtMs = 2_000L)

        assertEquals(listOf(1L, 2L, 3L), db.seqsOf("chan"))
    }

    @Test
    fun staleMedia_ignoresABookmarkedNewestPostThePageNoLongerLists() = runTest {
        val (repo, _) = newRepo()
        repo.subscribe("chan")
        repo.ingestPage(listedPage("chan", listOf(1, 2, 3)), null, null, fetchedAtMs = 1_000L)
        repo.syncBookmarks(setOf("${WebPostAdapter.stableChatId("chan")}/3"))
        // #3 deleted; it survives as a bookmark and is never re-stamped again. The refetch
        // is the media-TTL sweep's forced one: an unforced ingest leaves unchanged posts'
        // stamps alone (fingerprint guard), so #2 would rightly still be stale.
        repo.ingestPage(
            listedPage("chan", listOf(1, 2)), null, null, fetchedAtMs = 100_000L,
            forceMediaRefresh = true,
            pruneAboveNewest = true,
        )

        assertTrue(repo.channelsWithStaleMedia(olderThanMs = 50_000L).isEmpty())
    }

    @Test
    fun vacuum_keepsTheNewestPerChannelInFeedOrderPlusBookmarks() = runTest {
        val (repo, db) = newRepo()
        repo.subscribe("chan")
        repo.subscribe("small")
        // Same second for #2..#4, so the seq tie-break decides.
        val posts = listOf(
            post("chan", 1, publishedAt = "2026-01-01T00:00:00+00:00"),
            post("chan", 2, publishedAt = "2026-01-01T00:00:05+00:00"),
            post("chan", 3, publishedAt = "2026-01-01T00:00:05+00:00"),
            post("chan", 4, publishedAt = "2026-01-01T00:00:05+00:00"),
            post("chan", 5, publishedAt = "2026-01-01T00:00:09+00:00"),
        )
        repo.ingestPage(page("chan", *posts.toTypedArray()), null, null, fetchedAtMs = 1_000L)
        repo.ingestPage(page("small", post("small", 1)), null, null, fetchedAtMs = 1_000L)
        repo.syncBookmarks(setOf("${WebPostAdapter.stableChatId("chan")}/1"))

        repo.vacuum(keepPerChannel = 3L, nowMs = 2_000L)

        assertEquals(listOf(1L, 3L, 4L, 5L), db.seqsOf("chan"))
        assertEquals(listOf(1L), db.seqsOf("small"))
    }

    @Test
    fun vacuum_dropsAnUnfollowedChannelsPostsOnlyAfterTheGrace() = runTest {
        val (repo, db) = newRepo()
        repo.subscribe("gone")
        repo.subscribe("kept")
        repo.ingestPage(page("gone", post("gone", 1), post("gone", 2)), null, null, fetchedAtMs = 1_000L)
        repo.ingestPage(page("kept", post("kept", 1)), null, null, fetchedAtMs = 1_000L)
        repo.saveGap("gone", WebRepository.PendingGap(beforeSeq = 2, untilSeq = 1))
        repo.syncBookmarks(setOf("${WebPostAdapter.stableChatId("gone")}/2"))
        repo.unsubscribe("gone")

        repo.vacuum(nowMs = 1_000L + WebRepository.RETIRED_CHANNEL_GRACE_MS - 1)
        assertEquals(listOf(1L, 2L), db.seqsOf("gone"), "within the grace an unfollow loses nothing")

        repo.vacuum(nowMs = 1_000L + WebRepository.RETIRED_CHANNEL_GRACE_MS + 1)
        assertEquals(listOf(2L), db.seqsOf("gone"), "the saved post outlives the unfollow")
        assertNull(db.channelGapQueries.selectByUsername("gone").executeAsOneOrNull())
        assertEquals(listOf(1L), db.seqsOf("kept"))
    }

    @Test
    fun vacuum_graceCountsFromTheLastFetchNotFromUnchangedPosts() = runTest {
        val (repo, db) = newRepo()
        repo.subscribe("quiet")
        repo.ingestPage(page("quiet", post("quiet", 1)), null, null, fetchedAtMs = 1_000L)
        // Days of sweeps with nothing new: the posts keep the stamp of the fetch that stored them.
        val lastSweepMs = 1_000L + 5 * WebRepository.RETIRED_CHANNEL_GRACE_MS
        repo.markNotModified("quiet", lastSweepMs)
        repo.unsubscribe("quiet")

        repo.vacuum(nowMs = lastSweepMs + 1)
        assertEquals(listOf(1L), db.seqsOf("quiet"))

        repo.vacuum(nowMs = lastSweepMs + WebRepository.RETIRED_CHANNEL_GRACE_MS + 1)
        assertTrue(db.seqsOf("quiet").isEmpty())
    }

    @Test
    fun maxSeq_ignoresAChannelHoldingOnlyBookmarks() = runTest {
        val (repo, _) = newRepo()
        repo.subscribe("chan")
        repo.ingestPage(page("chan", post("chan", 1), post("chan", 2)), null, null, fetchedAtMs = 1_000L)
        repo.syncBookmarks(setOf("${WebPostAdapter.stableChatId("chan")}/2"))
        assertEquals(2L, repo.maxSeq("chan"), "a saved newest post next to unsaved ones still counts")

        repo.clearAllCache()
        assertNull(repo.maxSeq("chan"))
    }

    @Test
    fun syncBookmarks_again_flagsARowStoredAfterTheFirstPass() = runTest {
        val (repo, db) = newRepo()
        repo.subscribe("chan")
        val keys = setOf("${WebPostAdapter.stableChatId("chan")}/1")
        repo.syncBookmarks(keys)
        repo.ingestPage(page("chan", post("chan", 1), post("chan", 2)), null, null, fetchedAtMs = 1_000L)

        // What WebFeedSource does right before it clears or vacuums.
        repo.syncBookmarks(keys)
        repo.clearAllCache()

        assertEquals(listOf(1L), db.seqsOf("chan"))
    }

    @Test
    fun syncBookmarks_notAuthoritative_neverUnflagsAndReturnsTheFlaggedKeys() = runTest {
        val (repo, db) = newRepo()
        repo.subscribe("chan")
        repo.ingestPage(page("chan", post("chan", 1), post("chan", 2)), null, null, fetchedAtMs = 1_000L)
        val chatId = WebPostAdapter.stableChatId("chan")
        repo.syncBookmarks(setOf("$chatId/1"))

        // The store came back empty (a replaced file): nothing may be un-flagged.
        val kept = repo.syncBookmarks(setOf("$chatId/2"), authoritative = false)

        assertEquals(setOf("$chatId/1"), kept)
        assertEquals(setOf("chan/1", "chan/2"), db.postQueries.selectBookmarkedIds().executeAsList().toSet())
    }
}
