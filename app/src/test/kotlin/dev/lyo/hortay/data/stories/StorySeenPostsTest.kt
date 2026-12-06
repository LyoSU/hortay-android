package dev.lyo.hortay.data.stories

import dev.lyo.hortay.data.FormattedText
import dev.lyo.hortay.data.MuteRules
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.Reactions
import dev.lyo.hortay.data.TimelinePost
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class StorySeenPostsTest {

    @TempDir
    lateinit var dir: File

    private val hour = 3_600_000L
    private val now = 1_000L * 24 * hour

    private fun post(chatId: Long, id: Long, date: Long = now - hour, text: String = "body $id", album: List<Long> = emptyList()) =
        TimelinePost(
            id = id, chatId = chatId, mediaAlbumId = if (album.isEmpty()) 0L else 7L, senderName = "ch$chatId",
            senderHandle = null, avatarThumb = null, avatarFileId = null,
            content = PostContent.Text(FormattedText.plain(text)), views = 0, date = date, editDate = 0L,
            forwardOrigin = null, authorSignature = null, reply = null, reactions = Reactions(0, emptyList()),
            commentCount = null, albumMessageIds = album,
        )

    @Test
    fun `the record keeps the window and the newest up to the cap`() {
        val old = SeenPost(1, 1, now - 37 * hour)
        val kept = SeenPost(1, 2, now - 30 * hour)
        val merged = mergeSeen(listOf(old, kept), listOf(post(2, 5, now - hour), post(3, 6, now - 2 * hour)), now)
        assertEquals(listOf(2L to 5L, 3L to 6L, 1L to 2L), merged.map { it.id })

        val capped = mergeSeen(emptyList(), (1L..10L).map { post(1, it, now - it * hour) }, now, cap = 3)
        assertEquals(listOf(1L, 2L, 3L), capped.map { it.messageId }, "newest first, the rest pruned")
    }

    @Test
    fun `side posts join only for channels in the feed, after the live copy, minus muted ones`() {
        val live = listOf(post(1, 10), post(2, 20, album = listOf(20, 21)), post(3, 30))
        val side = listOf(
            post(1, 5),                 // joins
            post(2, 21),                // album member the feed holds: live wins
            post(1, 10),                // same post: live wins
            post(9, 90),                // channel not in the feed (hidden / left)
            post(3, 25, text = "spam"), // muted
            post(4, 40),                // channel only present as a Saved-only row
        )
        val withSaved = live + post(4, 41)
        val merged = mergeStoryPool(withSaved, side, excludedKeys = setOf("4/41"), muted = MuteRules(setOf("spam"), false))
        assertEquals(withSaved + post(1, 5), merged)

        assertSame(live, mergeStoryPool(live, emptyList(), emptySet(), MuteRules.NONE))
    }

    @Test
    fun `file round trip drops what left the window`() {
        val f = StorySeenFile(File(dir, "stories/seen.txt"))
        f.save(listOf(SeenPost(-100, 5, now - hour), SeenPost(-100, 4, now - 40 * hour)))
        assertEquals(listOf(SeenPost(-100, 5, now - hour)), f.load(now))
        File(dir, "stories/seen.txt").writeText("garbage")
        assertEquals(emptyList<SeenPost>(), f.load(now))
        assertFalse(File(dir, "stories/seen.txt").exists(), "an unreadable file is deleted")
    }

    @Test
    fun `missing posts are read back once, gone ones leave the record, reset wipes everything`() = runTest {
        val asked = mutableListOf<List<Pair<Long, Long>>>()
        var gone = emptySet<Pair<Long, Long>>()
        val file = File(dir, "stories/seen.txt")
        fun keeper() = StorySeenPosts(
            live = kotlinx.coroutines.flow.emptyFlow(),
            excluded = kotlinx.coroutines.flow.emptyFlow(),
            ready = kotlinx.coroutines.flow.emptyFlow(),
            hydrate = { ids -> asked += ids; gone },
            file = StorySeenFile(file),
            clock = { now },
        )
        val first = keeper()
        first.step(listOf(post(1, 10), post(2, 20)), emptySet(), isReady = true)
        assertTrue(asked.isEmpty(), "everything seen is in the pool")
        assertTrue(file.isFile, "the first record is written at once")

        // A restart: the pool holds only channel 1's newer post.
        val second = keeper()
        gone = setOf(2L to 20L)
        second.step(listOf(post(1, 11)), emptySet(), isReady = true)
        assertEquals(listOf(listOf(1L to 10L, 2L to 20L)), asked.map { ids -> ids.sortedBy { it.second } })
        assertEquals(setOf(1L to 10L, 1L to 11L), second.snapshot().map { it.id }.toSet(), "the gone post left the record")

        second.step(listOf(post(1, 11)), emptySet(), isReady = true)
        assertEquals(1, asked.size, "a post is asked for once per session")

        second.reset()
        assertFalse(file.exists(), "logout deletes the record")
        assertTrue(second.snapshot().isEmpty())
        second.step(emptyList(), emptySet(), isReady = true)
        assertTrue(keeper().also { it.step(emptyList(), emptySet(), isReady = true) }.snapshot().isEmpty())
    }

    @Test
    fun `nothing is read back before local reads work`() = runTest {
        var calls = 0
        val keeper = StorySeenPosts(
            live = kotlinx.coroutines.flow.emptyFlow(),
            excluded = kotlinx.coroutines.flow.emptyFlow(),
            ready = kotlinx.coroutines.flow.emptyFlow(),
            hydrate = { calls++; emptySet() },
            file = null,
            clock = { now },
        )
        keeper.step(listOf(post(1, 10)), emptySet(), isReady = true)
        keeper.step(listOf(post(1, 11)), emptySet(), isReady = false)
        assertEquals(0, calls)
        keeper.step(listOf(post(1, 11)), emptySet(), isReady = true)
        assertEquals(1, calls)
    }

    @Test
    fun `a thin pool lowers the default to two, a chosen value stays`() {
        val thin = (1L..10L).map { post(it, 1) } + post(1, 2) // 11 posts, 10 channels
        val rich = (1L..10L).flatMap { c -> (1L..2L).map { post(c, it) } } // 2 per channel
        assertTrue(storyPoolThin(thin))
        assertFalse(storyPoolThin(rich))
        assertFalse(storyPoolThin(emptyList()))

        assertEquals(2, storyMinSources(StoriesPrefs(), thin))
        assertEquals(3, storyMinSources(StoriesPrefs(), rich))
        assertEquals(3, storyMinSources(StoriesPrefs(minSources = 3, minSourcesChosen = true), thin))
        assertEquals(4, storyMinSources(StoriesPrefs(minSources = 4, minSourcesChosen = true), thin))
        assertEquals(2, storyMinSources(StoriesPrefs(minSources = 2, minSourcesChosen = true), rich))
    }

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

    @Test
    fun `a thin pool makes two-channel stories, still folding a forward into one source`() {
        val tanker = "Tanker drifted towards Gotland harbour, the coastguard evacuated 42 sailors overnight"
        // Thin: every filler channel holds one post.
        val filler = (0 until 30).map { i ->
            post(100L + i, 1_000L + i, now - 2 * hour, (0 until 10).joinToString(" ") { j -> word(1000 + i * 10 + j) })
        }
        val pair = listOf(post(1, 1, now - 2 * hour, "$tanker ${own(1)}"), post(2, 2, now - hour, "$tanker ${own(2)}"))
        fun digest(pool: List<TimelinePost>): StoriesDigest {
            val recent = storyRecent(storyFeed(pool, emptySet()), now)
            val prefs = StoriesPrefs().copy(minSources = storyMinSources(StoriesPrefs(), recent))
            return StoryEngine(hasher = { _, _ -> null }).compute(pool, emptySet(), prefs, null, now)
        }
        val d = digest(filler + pair)
        assertEquals(2, d.minSources)
        assertEquals(2, d.stories.single { !it.trending }.sourceCount)

        val forwarded = listOf(
            pair[0],
            post(2, 2, now - hour, "$tanker ${own(2)}").copy(
                forwardOrigin = dev.lyo.hortay.data.ForwardOrigin.Channel("ch1", null, 1L, null, null),
            ),
        )
        assertTrue(digest(filler + forwarded).stories.none { !it.trending }, "a forward and its original are one source")

        // The same pair in a pool with two posts per channel needs the default three.
        val rich = filler + filler.map { f ->
            post(f.chatId, f.id + 1, now - 2 * hour, (0 until 10).joinToString(" ") { j -> word(9000 + f.id.toInt() * 10 + j) })
        } + post(1, 50, now - 5 * hour, own(7)) + post(2, 60, now - 5 * hour, own(8))
        val dr = digest(rich + pair)
        assertEquals(3, dr.minSources)
        assertTrue(dr.stories.none { !it.trending })
    }
}
