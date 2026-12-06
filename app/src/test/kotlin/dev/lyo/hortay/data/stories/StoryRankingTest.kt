package dev.lyo.hortay.data.stories

import dev.lyo.hortay.data.FormattedText
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.Reactions
import dev.lyo.hortay.data.TimelinePost
import kotlinx.collections.immutable.persistentListOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StoryRankingTest {

    private val minute = 60_000L
    private val hour = 60 * minute
    private val now = 1_000L * 24 * hour

    private fun post(chatId: Long, id: Long, text: String, date: Long, views: Int): TimelinePost = TimelinePost(
        id = id,
        chatId = chatId,
        mediaAlbumId = 0L,
        senderName = "ch$chatId",
        senderHandle = null,
        avatarThumb = null,
        avatarFileId = null,
        content = PostContent.Text(FormattedText.plain(text)),
        views = views,
        date = date,
        editDate = 0L,
        forwardOrigin = null,
        authorSignature = null,
        reply = null,
        reactions = Reactions(0, emptyList()),
        commentCount = null,
        albumMessageIds = emptyList(),
    )

    private fun story(id: String) = post(1, id.hashCode().toLong(), id, now, 0).let { p ->
        Story(
            id = id,
            trending = false,
            posts = persistentListOf(p),
            representative = p,
            photoPost = null,
            channels = persistentListOf(),
            sourceCount = 3,
            firstDate = now,
            lastDate = now,
            update = null,
            quote = null,
            velocityRatio = 0.0,
            timeline = persistentListOf(),
        )
    }

    // --- Score ---

    @Test
    fun `importance grows with sources and velocity and falls with age`() {
        val base = storyImportance(3, 1.0, now - hour, null, now)
        assertTrue(storyImportance(4, 1.0, now - hour, null, now) > base, "more sources")
        assertTrue(storyImportance(3, 3.0, now - hour, null, now) > base, "read faster than usual")
        assertTrue(storyImportance(3, 0.5, now - hour, null, now) < base, "read slower than usual")
        assertTrue(storyImportance(3, 1.0, now - 5 * hour, null, now) < base, "older")
        assertEquals(
            storyImportance(3, 1.0, now - hour - STORY_RANK_HALF_LIFE_MS, null, now),
            base / 2,
            1e-9,
            "halves every half-life",
        )
        // Velocity at most doubles a story's weight: a runaway ratio can't beat far wider coverage.
        assertEquals(2 * base, storyImportance(3, 100.0, now - hour, null, now), 1e-9)
        assertTrue(storyImportance(5, 1.0, now - hour, null, now) > storyImportance(2, 100.0, now - hour, null, now))
    }

    @Test
    fun `unknown views are neutral, and only a fresh update lifts a story`() {
        val base = storyImportance(3, 1.0, now - hour, null, now)
        assertEquals(base, storyImportance(3, 0.0, now - hour, null, now), 1e-12)
        assertTrue(storyImportance(3, 1.0, now - hour, now - hour, now) > base)
        assertEquals(base, storyImportance(3, 1.0, now - hour, now - 5 * hour, now), 1e-12)
    }

    // --- Velocity ---

    @Test
    fun `relative velocity normalises against the channel's own usual`() {
        // A big channel at its usual pace and a small one at three times its usual.
        val big = relativeVelocity(100_000, 2 * hour, List(6) { 100_000 to 2 * hour })
        val small = relativeVelocity(3_000, 2 * hour, List(6) { 1_000 to 2 * hour })
        assertEquals(1.0, big!!, 1e-9)
        assertEquals(3.0, small!!, 1e-9)
        // Fewer or less similar posts than "Popular" needs still give a ranking signal…
        assertEquals(2.0, relativeVelocity(2_000, 2 * hour, List(3) { 1_000 to 2 * hour })!!, 1e-9)
        assertNotNull(relativeVelocity(2_000, 2 * hour, List(3) { 500 to 10 * hour }))
        // …but not from two posts, or from posts of a wholly different age.
        assertNull(relativeVelocity(2_000, 2 * hour, List(2) { 1_000 to 2 * hour }))
        assertNull(relativeVelocity(2_000, 2 * hour, List(6) { 1_000 to 30 * hour }))
    }

    @Test
    fun `story velocity counts a source once and smooths a single outlier`() {
        assertEquals(0.0, storyVelocity(emptyList()))
        // One source's best post.
        assertEquals(2.0, storyVelocity(listOf("a" to 2.0, "a" to 1.0)), 1e-9)
        // One viral post among three sources is smoothed down to the second best.
        assertEquals(2.0, storyVelocity(listOf("a" to 50.0, "b" to 2.0, "c" to 2.0)), 1e-9)
        // Geometric: four times faster and four times slower cancel out.
        assertEquals(1.0, storyVelocity(listOf("a" to 4.0, "b" to 0.25)), 1e-9)
    }

    // --- Ordering ---

    @Test
    fun `close scores keep the previous order, a clear change reorders`() {
        val a = story("a")
        val b = story("b")
        val first = rankStories(listOf(a, b), { if (it.id == "a") 3.0 else 2.9 }, StoryRankState())
        assertEquals(listOf("a", "b"), first.first.map { it.id })

        // b edges past a by a few per cent: the order holds, pass after pass.
        var state = first.second
        repeat(5) { pass ->
            val jitter = if (pass % 2 == 0) 3.1 else 2.95
            val next = rankStories(listOf(b, a), { if (it.id == "a") 3.0 else jitter }, state)
            assertEquals(listOf("a", "b"), next.first.map { it.id })
            state = next.second
        }

        // b doubles: it moves up.
        val moved = rankStories(listOf(a, b), { if (it.id == "a") 3.0 else 6.5 }, state)
        assertEquals(listOf("b", "a"), moved.first.map { it.id })
    }

    @Test
    fun `ordering is deterministic without a previous pass`() {
        val stories = listOf(story("c"), story("a"), story("b"))
        val one = rankStories(stories, { 2.0 }, StoryRankState()).first.map { it.id }
        val two = rankStories(stories.reversed(), { 2.0 }, StoryRankState()).first.map { it.id }
        assertEquals(listOf("a", "b", "c"), one)
        assertEquals(one, two)
    }

    // --- End to end ---

    /** A six-letter word unique to [n], as [StoryEngineTest] builds them. */
    private fun word(n: Int): String {
        var x = n
        return buildString {
            repeat(6) {
                append('a' + x % 26)
                x /= 26
            }
        }.let { "q$it" }
    }

    private fun own(n: Int) = (0 until 4).joinToString(" ") { word(50_000 + n * 10 + it) }

    /** Five unrelated posts of [chatId] at [views] each, two hours old: the channel's usual. */
    private fun usual(chatId: Long, views: Int) = (0 until 5).map { i ->
        val words = (0 until 10).joinToString(" ") { j -> word(10_000 + chatId.toInt() * 100 + i * 10 + j) }
        post(chatId, 9_000L + i, words, now - 2 * hour, views)
    }

    private val tanker = "Tanker drifted towards Gotland harbour, the coastguard evacuated 42 sailors overnight"
    private val bridge = "Railway bridge over Daugava closed after inspectors found cracked girders near Riga"

    @Test
    fun `a story read faster than its channels' usual outranks a big channels' routine one`() {
        // Big channels (100k usual) carry the bridge story at their usual pace; small channels
        // (1k usual) carry the tanker story at four times theirs.
        val bigChats = listOf(11L, 12L, 13L)
        val smallChats = listOf(21L, 22L, 23L)
        val pool = bigChats.flatMap { usual(it, 100_000) } + smallChats.flatMap { usual(it, 1_000) } +
            bigChats.mapIndexed { i, c -> post(c, 1L, "$bridge ${own(i)}", now - 2 * hour, 100_000) } +
            smallChats.mapIndexed { i, c -> post(c, 1L, "$tanker ${own(10 + i)}", now - 2 * hour, 4_000) }

        val digest = StoryEngine(hasher = { _, _ -> null }).compute(pool, emptySet(), StoriesPrefs(), null, now)
        val stories = digest.stories.filterNot { it.trending }
        assertEquals(2, stories.size)
        assertTrue(stories[0].representative.content.captionPlain.startsWith("Tanker"), "small channels' story first")
        assertEquals(4.0, stories[0].velocityRatio, 1e-6)
        assertEquals(1.0, stories[1].velocityRatio, 1e-6)

        // Without view counts (guest posts before a count, say) both are neutral: the order
        // falls back to sources and recency, and stays deterministic.
        val blind = pool.map { it.copy(views = 0) }
        val d2 = StoryEngine(hasher = { _, _ -> null }).compute(blind, emptySet(), StoriesPrefs(), null, now)
        assertTrue(d2.stories.filterNot { it.trending }.all { it.velocityRatio == 0.0 })

        // Time order ignores the score.
        val d3 = StoryEngine(hasher = { _, _ -> null })
            .compute(pool, emptySet(), StoriesPrefs(order = StoryOrder.Time), null, now)
        assertEquals(2, d3.stories.count { !it.trending })
    }
}
