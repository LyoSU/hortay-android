package dev.lyo.hortay.data.embed

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class EmbeddingCachePersistenceTest {

    @TempDir
    lateinit var dir: File

    private var now = 1_000_000L
    private val model = EmbeddingModels.MultilingualE5Small
    private val other = EmbeddingModels.EmbeddingGemma300m
    private val hour = 60 * 60 * 1000L

    private fun vec(seed: Float) = FloatArray(model.dimension) { seed + it * 0.001f }

    private fun cache(capacity: Int = 100) = EmbeddingCache(capacity, dir, clock = { now }, maxAgeMs = 48 * hour)

    private fun vecFile(m: EmbeddingModel = model) = EmbeddingVectorFile.fileFor(dir, m.id)

    @Test
    fun `vectors survive a restart`() = runTest {
        val first = cache()
        first.prepare(model)
        first.put("post_1_1", model.id, 3, "text one", vec(1f))
        first.put("post_2_1", model.id, 0, "text two", vec(2f))
        first.flush()

        val second = cache()
        assertNull(second.get("post_1_1", model.id, 3, "text one"), "nothing read before prepare")
        second.prepare(model)
        assertArrayEquals(vec(1f), second.get("post_1_1", model.id, 3, "text one"))
        assertArrayEquals(vec(2f), second.get("post_2_1", model.id, 0, "text two"))
        assertNull(second.get("post_1_1", model.id, 4, "text one"), "an edited post re-embeds")
    }

    @Test
    fun `last record per key wins and appends accumulate`() = runTest {
        val c = cache()
        c.prepare(model)
        c.put("k", model.id, 1, "a", vec(1f))
        c.flush()
        c.put("k", model.id, 2, "b", vec(2f))
        c.flush()
        val again = cache().apply { prepare(model) }
        assertNull(again.get("k", model.id, 1, "a"))
        assertArrayEquals(vec(2f), again.get("k", model.id, 2, "b"))
    }

    @Test
    fun `a damaged tail keeps the good records and a garbage file is dropped`() = runTest {
        val c = cache()
        c.prepare(model)
        c.put("good", model.id, 0, "g", vec(1f))
        c.flush()
        c.put("torn", model.id, 0, "t", vec(2f))
        c.flush()
        val f = vecFile()
        f.writeBytes(f.readBytes().copyOf(f.length().toInt() - 7))

        val reread = cache().apply { prepare(model) }
        assertArrayEquals(vec(1f), reread.get("good", model.id, 0, "g"))
        assertNull(reread.get("torn", model.id, 0, "t"))

        f.writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9))
        val garbage = cache().apply { prepare(model) }
        assertEquals(0, garbage.size)
        assertFalse(f.exists(), "an unreadable file is deleted")
    }

    @Test
    fun `another revision, token cap or dimension is not read`() = runTest {
        val c = cache()
        c.prepare(model)
        c.put("k", model.id, 0, "a", vec(1f))
        c.flush()
        val bumped = model.copy(maxTokens = model.maxTokens + 1)
        val reread = cache().apply { prepare(bumped) }
        assertNull(reread.get("k", model.id, 0, "a"))
        assertFalse(vecFile().exists())
    }

    @Test
    fun `capacity and age cap what is read back`() = runTest {
        val c = cache(capacity = 3)
        c.prepare(model)
        for (i in 1..5) {
            now += 1
            c.put("k$i", model.id, 0, "t$i", vec(i.toFloat()))
        }
        c.flush()
        val capped = cache(capacity = 3).apply { prepare(model) }
        assertEquals(3, capped.size)
        assertArrayEquals(vec(5f), capped.get("k5", model.id, 0, "t5"))
        assertNull(capped.get("k1", model.id, 0, "t1"))

        now += 49 * hour
        val aged = cache(capacity = 3).apply { prepare(model) }
        assertEquals(0, aged.size)
    }

    @Test
    fun `compaction keeps the file bounded`() = runTest {
        val c = cache(capacity = 2)
        c.prepare(model)
        repeat(10) { i ->
            now += 1
            c.put("k${i % 2}", model.id, i.toLong(), "t", vec(i.toFloat()))
            c.flush()
        }
        val reread = EmbeddingVectorFile(vecFile(), model.id, model.vectorSignature, model.dimension).read(now, Long.MAX_VALUE, 100)
        assertTrue(reread.recordsInFile <= EmbeddingVectorFile.COMPACT_FACTOR * 2 + 1, "records: ${reread.recordsInFile}")
    }

    @Test
    fun `wipe, model switch and model delete remove the files`() = runTest {
        val c = cache()
        c.prepare(model)
        c.put("k", model.id, 0, "a", vec(1f))
        c.flush()
        assertTrue(vecFile().exists())

        c.prepare(other) // the model switched away from keeps its file
        assertTrue(vecFile().exists())

        c.put("g", other.id, 0, "a", FloatArray(other.dimension))
        c.flush()
        assertTrue(vecFile(other).exists())
        c.forgetModel(other.id)
        assertFalse(vecFile(other).exists())
        assertNull(c.get("g", other.id, 0, "a"))

        c.prepare(model)
        c.put("k", model.id, 0, "a", vec(1f))
        c.flush()
        c.wipe()
        assertFalse(vecFile().exists())
        assertEquals(0, c.size)
    }

    @Test
    fun `switching back reads the previous model's vectors, and disk keeps at most two models`() = runTest {
        val third = model.copy(id = "third-model")
        val c = cache()
        c.prepare(model)
        c.put("k", model.id, 0, "a", vec(1f))
        c.flush()
        vecFile().setLastModified(1_000L)

        c.prepare(other)
        c.put("k", other.id, 0, "a", FloatArray(other.dimension))
        c.flush()
        vecFile(other).setLastModified(2_000L)

        // Back to the first model in a new process: its vectors are read, not re-embedded.
        val restarted = cache()
        restarted.prepare(model)
        assertArrayEquals(vec(1f), restarted.get("k", model.id, 0, "a"))
        // ... also over the other model's entry for the same key in this process's memory.
        c.prepare(model)
        assertArrayEquals(vec(1f), c.get("k", model.id, 0, "a"))

        // A third model: the current one's file and the most recent other one stay.
        vecFile().setLastModified(3_000L)
        c.prepare(third)
        assertTrue(vecFile().exists())
        assertFalse(vecFile(other).exists())
    }

    @Test
    fun `a clear from the main thread deletes the files at the next disk operation and blocks stale puts`() = runTest {
        val c = cache()
        c.prepare(model)
        val epoch = c.epoch
        c.put("k", model.id, 0, "a", vec(1f))
        c.flush()
        c.clear()
        c.put("late", model.id, 0, "b", vec(2f), epoch)
        assertNull(c.get("late", model.id, 0, "b"), "a pass from before the clear can't put back")
        c.prepare(model)
        assertNull(c.get("k", model.id, 0, "a"))
        assertFalse(vecFile().exists())
    }

    @Test
    fun `work status keeps its last finished pass and forgets it on reset`() {
        val file = File(dir, "status")
        val status = SmartWorkStatus(clock = { 42L }, file = file)
        val t = status.passStarted(5)
        status.processed(t, 5)
        status.passFinished(t, 3)

        val restored = SmartWorkStatus(clock = { 0L }, file = file)
        restored.restore()
        assertEquals(SmartWorkState.Idle(42L, 5, 3), restored.state.value)
        restored.reset()
        assertFalse(file.exists())

        file.writeText("garbage")
        val bad = SmartWorkStatus(file = file).apply { restore() }
        assertEquals(SmartWorkState.NotStarted, bad.state.value)
    }

    @Test
    fun `a pass started mid-run continues the progress instead of restarting at zero`() {
        val status = SmartWorkStatus()
        val first = status.passStarted(100)
        status.processed(first, 5)
        val second = status.passStarted(95) // the feed re-emitted; 5 posts are cached now
        assertEquals(SmartWorkState.Working(5, 100, 5), status.state.value)
        status.processed(second, 10, reused = 2)
        assertEquals(SmartWorkState.Working(17, 100, 15), status.state.value)
        status.passFinished(second, 0)
        val next = status.passStarted(4)
        assertEquals(SmartWorkState.Working(0, 4, 15), status.state.value, "a finished pass closes the run")
        status.passAborted(next)
    }
}
