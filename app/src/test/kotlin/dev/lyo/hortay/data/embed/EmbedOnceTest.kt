package dev.lyo.hortay.data.embed

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** [embedMissing] across concurrent passes: every post reaches the engine once. */
@OptIn(ExperimentalCoroutinesApi::class)
class EmbedOnceTest {

    /** Counts the texts it embeds; every call waits for [release] until it is completed. */
    private class GatedEmbedder(private val failFirst: Boolean = false) : TextEmbedder {
        override val model = EmbeddingModels.MultilingualE5Small
        override val dimension = 2
        val embedded = ArrayList<String>()
        val release = CompletableDeferred<Unit>()
        private var calls = 0

        override suspend fun embed(texts: List<String>): List<FloatArray> {
            val call = ++calls
            release.await()
            if (failFirst && call == 1) throw EmbeddingException("boom")
            embedded += texts
            return texts.map { floatArrayOf(it.length.toFloat(), 1f) }
        }

        override suspend fun close() = Unit
    }

    private val keys = (0 until 40).map { "post_$it" }
    private val texts = keys.associateWith { "text of $it" }

    @Test
    fun `two passes wanting the same posts at once embed each post once`() = runTest {
        val cache = EmbeddingCache()
        val embedder = GatedEmbedder()
        val feed = HashMap<String, FloatArray>()
        val digest = HashMap<String, FloatArray>()
        val reused = intArrayOf(0, 0)
        val a = async { embedMissing(keys, texts, { 0L }, embedder, cache, feed) { _, r -> reused[0] += r } }
        val b = async {
            embedMissing(keys, texts, { 0L }, embedder, cache, digest, anyTextOfVersion = true) { _, r -> reused[1] += r }
        }
        yield()
        embedder.release.complete(Unit)
        a.await()
        b.await()

        assertEquals(keys.size, embedder.embedded.size, "each post embedded once")
        assertEquals(keys.toSet(), embedder.embedded.map { it.removePrefix("text of ") }.toSet())
        assertEquals(keys.toSet(), feed.keys)
        assertEquals(keys.toSet(), digest.keys)
        for (k in keys) assertTrue(feed.getValue(k).contentEquals(digest.getValue(k)))
        assertEquals(keys.size, reused[0] + reused[1], "what one pass embedded counts as reused by the other")
    }

    @Test
    fun `a pass reading another text of the post does not take the other's vector`() = runTest {
        val cache = EmbeddingCache()
        val embedder = GatedEmbedder()
        val other = keys.associateWith { "another cut of $it" }
        val a = async { embedMissing(keys, texts, { 0L }, embedder, cache, HashMap()) { _, _ -> } }
        val b = async { embedMissing(keys, other, { 0L }, embedder, cache, HashMap()) { _, _ -> } }
        yield()
        embedder.release.complete(Unit)
        a.await()
        b.await()
        assertEquals(2 * keys.size, embedder.embedded.size)
    }

    @Test
    fun `when the pass embedding a post fails, the one waiting for it embeds it itself`() = runTest {
        val cache = EmbeddingCache()
        val embedder = GatedEmbedder(failFirst = true)
        val first = keys.take(16)
        val a = async { runCatching { embedMissing(first, texts, { 0L }, embedder, cache, HashMap()) { _, _ -> } } }
        val waiting = HashMap<String, FloatArray>()
        val b = async { embedMissing(first, texts, { 0L }, embedder, cache, waiting) { _, _ -> } }
        yield()
        embedder.release.complete(Unit)
        assertThrows<EmbeddingException> { a.await().getOrThrow() }
        b.await()
        assertEquals(first.toSet(), waiting.keys)
        assertEquals(first.size, embedder.embedded.size)
    }

    /** Waits for [cool] before every batch, as the engine does on a hot device; then runs it to its end. */
    private class WaitingEmbedder(private val batchMs: Long = 0) : TextEmbedder {
        override val model = EmbeddingModels.MultilingualE5Small
        override val dimension = 2
        val cool = CompletableDeferred<Unit>()
        var batches = 0

        override suspend fun embed(texts: List<String>): List<FloatArray> {
            cool.await()
            withContext(NonCancellable) { delay(batchMs) }
            batches++
            return texts.map { floatArrayOf(1f, 0f) }
        }

        override suspend fun close() = Unit
    }

    @Test
    fun `a pass cancelled while the engine waits ends at once and lets go of its posts`() = runTest {
        val cache = EmbeddingCache()
        val hot = WaitingEmbedder()
        val first = keys.take(16)
        val a = launch { embedMissing(first, texts, { 0L }, hot, cache, HashMap()) { _, _ -> } }
        runCurrent()
        a.cancel()
        runCurrent()
        assertTrue(a.isCompleted, "the wait is cancellable")
        assertEquals(0, hot.batches)

        val embedder = GatedEmbedder().apply { release.complete(Unit) }
        embedMissing(first, texts, { 0L }, embedder, cache, HashMap()) { _, _ -> }
        assertEquals(first.size, embedder.embedded.size, "the claims were released")
    }

    @Test
    fun `a batch already running when its pass is cancelled still reaches the cache`() = runTest {
        val cache = EmbeddingCache()
        val embedder = WaitingEmbedder(batchMs = 1_000).apply { cool.complete(Unit) }
        val first = keys.take(16)
        val a = launch { embedMissing(first, texts, { 0L }, embedder, cache, HashMap()) { _, _ -> } }
        advanceTimeBy(500)
        a.cancel()
        a.join()
        assertEquals(1, embedder.batches)
        for (k in first) assertNotNull(cache.get(k, embedder.model.id, 0L, texts.getValue(k)))
    }
}
