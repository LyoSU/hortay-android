package dev.lyo.hortay.data.embed

import dev.lyo.hortay.ui.timeline.StoryPost
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SmartPassOrderTest {

    private val hour = 60 * 60 * 1000L
    private val now = 100 * hour

    private class RecordingEmbedder : TextEmbedder {
        override val model = EmbeddingModels.MultilingualE5Small
        override val dimension = 2
        val embedded = ArrayList<String>()
        override suspend fun embed(texts: List<String>): List<FloatArray> {
            embedded += texts
            return texts.map { floatArrayOf(1f, 0f) }
        }
        override suspend fun close() = Unit
    }

    private fun post(n: Int, ageHours: Long) = StoryPost(
        key = "p$n",
        chatId = n.toLong(),
        date = now - ageHours * hour,
        text = "Новина номер $n про засідання уряду щодо бюджету та нових податків цього тижня",
    )

    @Test
    fun `the feed pass embeds newest first and leaves posts older than a day to words`() = runTest {
        val embedder = RecordingEmbedder()
        val clusterer = SmartStoryClusterer(EmbeddingCache(), clock = { now })
        val posts = listOf(post(1, 20), post(2, 1), post(3, 30), post(4, 5))
        clusterer.cluster(posts, embedder)
        assertEquals(listOf("2", "4", "1").map { "номер $it " }, embedder.embedded.map { it.substring(it.indexOf("номер"), it.indexOf("номер") + 8) })
        assertFalse(embedder.embedded.any { "номер 3 " in it })
    }

    @Test
    fun `the feed pass opens the model only when a vector is missing`() = runTest {
        val embedder = RecordingEmbedder()
        val cache = EmbeddingCache()
        val clusterer = SmartStoryClusterer(cache, clock = { now })
        val posts = listOf(post(1, 2), post(2, 1), post(3, 3))
        var opened = 0
        val open: suspend () -> TextEmbedder? = { opened++; embedder }
        clusterer.cluster(posts, embedder.model, open)
        assertEquals(1, opened)
        clusterer.cluster(posts, embedder.model, open)
        assertEquals(1, opened, "every vector cached: the model stays closed")
        clusterer.cluster(posts.take(2), embedder.model, open)
        assertEquals(1, opened, "too few posts for a story: the model stays closed")
    }

    @Test
    fun `a model that can't be opened sends the feed pass to words`() = runTest {
        val clusterer = SmartStoryClusterer(EmbeddingCache(), clock = { now })
        val posts = listOf(post(1, 2), post(2, 1), post(3, 3))
        assertNull(clusterer.cluster(posts, EmbeddingModels.MultilingualE5Small, { null }))
    }

    @Test
    fun `a post another pass embedded meanwhile is reused, not embedded again`() = runTest {
        val embedder = RecordingEmbedder()
        val cache = EmbeddingCache()
        val texts = mapOf("a" to "text a", "b" to "text b")
        cache.put("b", embedder.model.id, 0, "text b", floatArrayOf(0f, 1f))
        val vectors = HashMap<String, FloatArray>()
        var reusedSeen = 0
        embedMissing(listOf("a", "b"), texts, { 0L }, embedder, cache, vectors) { _, reused -> reusedSeen += reused }
        assertEquals(listOf("text a"), embedder.embedded)
        assertEquals(1, reusedSeen)
        assertEquals(setOf("a", "b"), vectors.keys)
    }

    @Test
    fun `a pass with more posts than the cache holds converges instead of re-embedding forever`() = runTest {
        val embedder = RecordingEmbedder()
        val cache = EmbeddingCache(capacity = 40)
        val clusterer = SmartStoryClusterer(cache, clock = { now })
        // 60 posts with text, all within the day: more than the cache holds.
        val posts = (1..60).map { n -> post(n, ageHours = (n % 20).toLong()) }
        clusterer.cluster(posts, embedder)
        assertEquals(cache.passLimit, embedder.embedded.size, "the newest passLimit posts are embedded, the rest go by words")
        embedder.embedded.clear()
        clusterer.cluster(posts, embedder)
        assertEquals(0, embedder.embedded.size, "a second identical pass embeds nothing")
    }

    @Test
    fun `the digest's pass is bounded the same way and converges`() = runTest {
        val embedder = RecordingEmbedder()
        val cache = EmbeddingCache(capacity = 40)
        val posts = (1..60).map { n -> post(n, ageHours = (n % 30).toLong()) }
        embedStoryPosts(posts, embedder, cache, null)
        assertEquals(cache.passLimit, embedder.embedded.size)
        embedder.embedded.clear()
        embedStoryPosts(posts, embedder, cache, null)
        assertEquals(0, embedder.embedded.size)
    }

    @Test
    fun `pinned keys survive eviction while a pass holds them`() = runTest {
        val cache = EmbeddingCache(capacity = 2)
        val model = EmbeddingModels.MultilingualE5Small.id
        cache.put("a", model, 0, "a", floatArrayOf(1f))
        cache.withPinned(listOf("a")) {
            cache.put("b", model, 0, "b", floatArrayOf(1f))
            cache.put("c", model, 0, "c", floatArrayOf(1f))
            assertEquals(floatArrayOf(1f).toList(), cache.get("a", model, 0, "a")?.toList())
        }
        assertEquals(2, cache.size)
    }
}
