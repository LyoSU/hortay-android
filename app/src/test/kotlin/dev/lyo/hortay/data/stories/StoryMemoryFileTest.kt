package dev.lyo.hortay.data.stories

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class StoryMemoryFileTest {

    @TempDir
    lateinit var dir: File

    private val memory = StoryMemory(
        membership = mapOf("post_1_10" to "post_1_10", "post_2_20" to "post_1_10"),
        firstDates = mapOf("post_1_10" to 1_000L),
    )

    @Test
    fun `round trip`() {
        val file = StoryMemoryFile(File(dir, "stories/signed_in.json"))
        file.save(memory, nowMs = 5_000L)
        assertEquals(memory, file.load(nowMs = 6_000L))
    }

    @Test
    fun `stale, corrupt and deleted memory reads as nothing`() {
        val f = File(dir, "m.json")
        val file = StoryMemoryFile(f)
        file.save(memory, nowMs = 0L)
        assertNull(file.load(nowMs = STORY_MEMORY_MAX_AGE_MS + 1))
        assertFalse(f.exists(), "a stale file is deleted")

        f.writeText("{not json")
        assertNull(file.load(nowMs = 0L))
        assertFalse(f.exists())

        file.save(memory, nowMs = 0L)
        file.delete()
        assertNull(file.load(nowMs = 0L))
    }

    @Test
    fun `restored memory keeps story ids across an engine restart`() {
        val engine = StoryEngine()
        engine.restore(memory)
        assertEquals(memory, engine.memory())
        // A memory already filled in this process wins over a late restore.
        engine.restore(StoryMemory(mapOf("x" to "y"), emptyMap()))
        assertEquals(memory, engine.memory())
        engine.clear()
        assertEquals(StoryMemory(emptyMap(), emptyMap()), engine.memory())
    }

    @Test
    fun `restored memory of posts the first passes can't see yet is carried, then dropped`() {
        val engine = StoryEngine()
        engine.restore(memory)
        val now = 10L * 24 * 60 * 60 * 1000
        // After a restart the pool fills in later: an empty first pass keeps the memory.
        engine.compute(emptyList(), emptySet(), StoriesPrefs(), null, now)
        assertEquals(memory, engine.memory())
        engine.compute(emptyList(), emptySet(), StoriesPrefs(), null, now + STORY_RESTORED_HOLD_MS - 1)
        assertEquals(memory, engine.memory())
        // Past the hold, posts still missing are gone.
        engine.compute(emptyList(), emptySet(), StoriesPrefs(), null, now + STORY_RESTORED_HOLD_MS)
        assertEquals(StoryMemory(emptyMap(), emptyMap()), engine.memory())
    }
}
