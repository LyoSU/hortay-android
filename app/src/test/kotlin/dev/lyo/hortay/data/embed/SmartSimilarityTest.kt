package dev.lyo.hortay.data.embed

import dev.lyo.hortay.ui.timeline.STORY_WINDOW_MS
import dev.lyo.hortay.ui.timeline.StoryPost
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.math.sqrt

class SmartSimilarityTest {

    private val hour = 60 * 60 * 1000L

    private fun unit(vararg v: Float): FloatArray {
        val n = sqrt(v.sumOf { (it * it).toDouble() }).toFloat()
        return FloatArray(v.size) { v[it] / n }
    }

    /** A six-letter word unique to [n], so filler posts never share a stem by accident. */
    private fun word(n: Int): String {
        var x = n
        return buildString {
            repeat(6) {
                append('a' + x % 26)
                x /= 26
            }
        }.let { "q$it" }
    }

    /** Unrelated background posts: they give the word statistics a realistic base. */
    private val filler: List<StoryPost> = (0 until 30).map { i ->
        StoryPost("f$i", 100L + i, 0L, (0 until 10).joinToString(" ") { j -> word(1000 + i * 10 + j) })
    }

    private val tanker = "Tanker drifted towards Gotland harbour, the coastguard evacuated 42 sailors overnight"

    /** One channel's report of the tanker story: the shared wording plus words of its own. */
    private fun report(key: String, chat: Long, date: Long) =
        StoryPost(key, chat, date, "$tanker ${word(50_000 + chat.toInt() * 10)} ${word(50_001 + chat.toInt() * 10)}")

    @Test
    fun `cosine of identical, orthogonal and mismatched vectors`() {
        assertEquals(1f, SmartSimilarity.cosine(unit(1f, 2f), unit(1f, 2f)), 1e-6f)
        assertEquals(0f, SmartSimilarity.cosine(unit(1f, 0f), unit(0f, 1f)), 1e-6f)
        assertEquals(0f, SmartSimilarity.cosine(floatArrayOf(1f), floatArrayOf(1f, 0f)))
    }

    // One event re-told by three channels in their own words: each pair shares only the place
    // and the figure (Ukrainian, Russian, Ukrainian).
    private val oilDepot = listOf(
        StoryPost("a", 1, 0, "Уночі дрони атакували нафтобазу у Новоросійську, спалахнули 12 цистерн з пальним"),
        StoryPost("b", 2, hour, "Беспилотники ударили по нефтебазе в Новороссийске, горят 12 резервуаров с топливом"),
        StoryPost("c", 3, 2 * hour, "Масована атака безпілотників на порт Новоросійська: вогонь охопив 12 ємностей"),
    )

    @Test
    fun `a story re-told in other words and languages links through the model`() {
        val v = unit(1f, 0.1f, 0f)
        val vectors = mapOf("a" to v, "b" to unit(1f, 0.12f, 0f), "c" to unit(1f, 0.08f, 0.01f))
        assertTrue(SmartSimilarity.coveragePeers(filler + oilDepot, emptyMap(), threshold = 0.97f).isEmpty(), "words alone miss it")
        val peers = SmartSimilarity.coveragePeers(filler + oilDepot, vectors, threshold = 0.97f)
        assertEquals(setOf("a", "b", "c"), peers.keys)
        assertEquals(listOf("b", "c"), peers.getValue("a").map { it.key })
    }

    @Test
    fun `the model alone never links two posts`() {
        // Cosine 1 between everything, nothing in common but the war vocabulary or nothing at all.
        val posts = listOf(
            StoryPost("x", 1, 0, "Співвласники «Нової пошти» вийшли з капіталу iPost, компанію очолить новий директор"),
            StoryPost("y", 2, hour, "Росіяни атакували ще один район Запоріжжя: загинула людина, пошкоджено будинки"),
            StoryPost("z", 3, 2 * hour, "Котик спить на клавіатурі, понеділок саме такий, яким має бути зранку"),
        )
        val v = unit(1f, 0f)
        assertTrue(SmartSimilarity.coveragePeers(filler + posts, posts.associate { it.key to v }, threshold = 0.5f).isEmpty())
    }

    @Test
    fun `lookalike war reports are not listed under an event, its own reports are`() {
        // The on-device case (e5, Dec 2026): a post about a death in Kvasyliv listed a
        // Kremenchuk strike 23 h earlier, a feature on drone operators, Kyiv strikes and an
        // overnight missile wave as its "coverage".
        val day = 24 * hour
        val kvasyliv = StoryPost("k", 1, day, "У Квасилові на Рівненщині внаслідок атаки дрона загинула людина, ще двоє поранені, пошкоджено будинки")
        val lookalikes = listOf(
            StoryPost("kr", 2, day - 23 * hour, "Росіяни атакували Кременчук ракетами: загинула людина, ще двоє поранені, пошкоджено підприємство"),
            StoryPost("dev", 3, day - hour, "Десантники показали, як дрони змінили війну: оператори знищують техніку ворога за кілька хвилин"),
            StoryPost("kyiv", 4, day - hour, "Вночі росіяни атакували Київ дронами та ракетами, загинула людина, ще двоє поранені, пошкоджено будинки"),
            StoryPost("wave", 5, day - 2 * hour, "Масована атака ракетами та дронами вночі: Повітряні сили збили більшість цілей над областями"),
        )
        // Two days of a real war-news feed: strikes on other places reported in the same words
        // all day long, so "атака, дрон, загинула людина, поранені, будинки" are routine. Two
        // days, not one: "usual" is judged outside the 24 h the burst window spans.
        val routine = (0 until 24).map { i ->
            val text = if (i % 2 == 0) {
                "Внаслідок атаки дрона на громаду ${word(7_000 + i)} загинула людина, ще двоє поранені, пошкоджено будинки"
            } else {
                "Вночі росіяни атакували ракетами та дронами громаду ${word(7_000 + i)}, Повітряні сили збили більшість цілей"
            }
            StoryPost("r$i", 300L + i, day - 46 * hour + i * 2 * hour, text)
        }
        val v = unit(1f, 0f)
        // The rest of the feed posts all day too, not in one instant.
        val spread = filler.mapIndexed { i, p -> p.copy(date = day - 48 * hour + i * 8 * hour / 5) }
        val alone = spread + routine + kvasyliv + lookalikes
        assertTrue(SmartSimilarity.coveragePeers(alone, alone.associate { it.key to v }, threshold = 0.87f).isEmpty())

        val own = listOf(
            StoryPost("k2", 6, day + hour, "Квасилів: дрон влучив у будинок на Рівненщині, загинула людина, двоє поранених, повідомила ОВА"),
            StoryPost("k3", 7, day + 2 * hour, "Наслідки удару по Квасилову на Рівненщині: загинула людина, пошкоджено будинки"),
        )
        val all = alone + own
        val peers = SmartSimilarity.coveragePeers(all, all.associate { it.key to v }, threshold = 0.87f)
        assertEquals(listOf("k2", "k3"), peers.getValue("k").map { it.key })
        assertTrue(lookalikes.none { it.key in peers })
        assertTrue(routine.none { it.key in peers })
    }

    @Test
    fun `a channel is represented by its post closest to this one, not its oldest`() {
        val posts = filler + listOf(report("a", 1, 3 * hour), report("b", 2, 4 * hour), report("c-old", 3, 0), report("c-new", 3, 5 * hour))
        val vectors = mapOf(
            "a" to unit(1f, 0f, 0f),
            "b" to unit(1f, 0.05f, 0f),
            "c-old" to unit(1f, 0f, 0.3f),
            "c-new" to unit(1f, 0.01f, 0f),
        )
        val peers = SmartSimilarity.coveragePeers(posts, vectors, threshold = 0.9f)
        assertEquals(listOf("b", "c-new"), peers.getValue("a").map { it.key })
    }

    @Test
    fun `same chat never counts and two chats are not a story`() {
        val posts = filler + listOf(report("a", 1, 0), report("a2", 1, hour), report("b", 2, 2 * hour))
        val v = unit(1f, 0f)
        assertTrue(SmartSimilarity.coveragePeers(posts, posts.associate { it.key to v }, threshold = 0.9f).isEmpty())
    }

    @Test
    fun `posts outside the window never link`() {
        val posts = filler + listOf(report("a", 1, 0), report("b", 2, hour), report("c", 3, STORY_WINDOW_MS + 2 * hour))
        val v = unit(1f, 0f)
        assertFalse("a" in SmartSimilarity.coveragePeers(posts, posts.associate { it.key to v }, threshold = 0.9f))
    }

    @Test
    fun `channel footers are stripped and one-liners are left out`() {
        val footer = "Підписатися на канал: t.me/example_channel"
        val posts = listOf(
            StoryPost("1", 1, 0, "Сили оборони знищили сорок безпілотників над Київщиною вночі\n$footer"),
            StoryPost("2", 1, hour, "Національний банк підвищив облікову ставку через прискорення інфляції\n$footer"),
            StoryPost("3", 1, 2 * hour, "Збірна перемогла суперника та вийшла до фінальної частини турніру\n$footer"),
            StoryPost("4", 2, hour, "Тривога!"),
        )
        val texts = SmartSimilarity.embeddingTexts(posts)
        assertEquals(setOf("1", "2", "3"), texts.keys)
        assertFalse(texts.values.any { footer in it })
    }

    // --- "Головне": shared cache and status ---

    private class FakeEmbedder(val fail: Boolean = false) : TextEmbedder {
        override val model = EmbeddingModels.MultilingualE5Small
        override val dimension = 2
        val embedded = ArrayList<String>()
        override suspend fun embed(texts: List<String>): List<FloatArray> {
            if (fail) throw EmbeddingException("boom")
            embedded += texts
            return texts.map { floatArrayOf(1f, 0f) }
        }
        override suspend fun close() = Unit
    }

    private val reports = listOf(
        StoryPost("a", 1, 0, "Сили оборони знищили сорок безпілотників над Київщиною вночі", version = 7),
        StoryPost("b", 2, hour, "Національний банк підвищив облікову ставку через прискорення інфляції"),
    )

    @Test
    fun `digest reuses the feed's vectors and reports only what it embeds itself`() = runTest {
        val cache = EmbeddingCache()
        val status = SmartWorkStatus { 42L }
        val embedder = FakeEmbedder()
        // The feed pass embedded "a" from a slightly different text (its footer cut differs).
        cache.put("a", embedder.model.id, 7, "other cut of the same post", unit(0f, 1f))

        val pass = embedStoryPosts(reports, embedder, cache, status)!!
        assertEquals(listOf(reports[1].text), embedder.embedded, "only the post the feed lacks")
        assertEquals(setOf("a", "b"), pass.vectors.vectors.keys)
        assertEquals(EmbeddingModels.MultilingualE5Small.storyCandidateThreshold, pass.vectors.candidateThreshold)
        assertEquals(SmartWorkState.Working(1, 1, 1, embedder.model.id), status.state.value)
        pass.finished(storyPosts = 3)
        assertEquals(SmartWorkState.Idle(42L, 1, 3, embedder.model.id), status.state.value)

        // Everything cached now: no engine call, and the status is left alone.
        val again = embedStoryPosts(reports, embedder, cache, status)!!
        again.finished(storyPosts = 0)
        assertEquals(1, embedder.embedded.size)
        assertEquals(SmartWorkState.Idle(42L, 1, 3, embedder.model.id), status.state.value)
    }

    @Test
    fun `a failing model leaves the digest to words and the status as it was`() = runTest {
        val status = SmartWorkStatus { 0L }
        assertNull(embedStoryPosts(reports, FakeEmbedder(fail = true), EmbeddingCache(), status))
        assertEquals(SmartWorkState.NotStarted, status.state.value)
    }
}
