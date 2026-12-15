package dev.lyo.hortay.data.topics

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ChannelTopicsStoreTest {

    @TempDir
    lateinit var dir: File

    private var now = 1_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    private fun store() = ChannelTopics(File(dir, "account.json")) { now }

    private fun input(chatId: Long, title: String, posts: List<String>, newest: Long) =
        ChannelTopicInput(chatId, ChannelTopicText(title, posts = posts), newest)

    private val sportPosts = listOf("Футбол: матч закінчився 2:1", "Збірна вийшла в чемпіонат", "Тренер збірної про турнір")

    @Test
    fun `classifies, persists and reloads`() = runBlocking {
        val s = store()
        s.refresh(listOf(input(1L, "Спорт UA", sportPosts, now)))
        assertEquals(ChannelTopic.Sport, s.assignments.value[1L]?.primary)
        val reloaded = store()
        reloaded.load()
        assertEquals(ChannelTopic.Sport, reloaded.assignments.value[1L]?.primary)
    }

    @Test
    fun `manual pick wins and survives recomputation`() = runBlocking {
        val s = store()
        s.refresh(listOf(input(1L, "Спорт UA", sportPosts, now)))
        s.setManual(1L, ChannelTopic.Games)
        now += 2 * day
        s.refresh(listOf(input(1L, "Спорт UA", sportPosts, now)))
        assertEquals(listOf(ChannelTopic.Games), s.assignments.value[1L]?.topics)
        assertEquals(ChannelTopic.Sport, s.assignments.value[1L]?.auto?.first())
        s.setManual(1L, null)
        assertEquals(ChannelTopic.Sport, s.assignments.value[1L]?.primary)
    }

    @Test
    fun `fresh results are not recomputed within a day`() = runBlocking {
        val s = store()
        s.refresh(listOf(input(1L, "Notes", listOf("hello"), now)))
        assertTrue(s.assignments.value[1L]?.auto.isNullOrEmpty())
        // Same post count, a newer post, but less than a day later: kept.
        now += day / 2
        s.refresh(listOf(input(1L, "Спорт UA", sportPosts.take(1), now)))
        assertTrue(s.assignments.value[1L]?.auto.isNullOrEmpty())
        // A day later with a newer post: recomputed.
        now += day
        s.refresh(listOf(input(1L, "Спорт UA", sportPosts, now)))
        assertEquals(ChannelTopic.Sport, s.assignments.value[1L]?.primary)
    }

    @Test
    fun `a thin result is recomputed as soon as more posts arrive`() = runBlocking {
        val s = store()
        s.refresh(listOf(input(1L, "Канал", listOf("Привіт"), now)))
        assertEquals(ChannelTopic.Other, s.assignments.value[1L]?.primary)
        val more = sportPosts + sportPosts
        s.refresh(listOf(input(1L, "Канал", more, now)))
        assertEquals(ChannelTopic.Sport, s.assignments.value[1L]?.primary)
    }

    @Test
    fun `wipe forgets everything and deletes the file`() = runBlocking {
        val s = store()
        s.refresh(listOf(input(1L, "Спорт UA", sportPosts, now)))
        s.setManual(2L, ChannelTopic.Food)
        s.wipe()
        assertTrue(s.assignments.value.isEmpty())
        assertFalse(File(dir, "account.json").exists())
        val reloaded = store()
        reloaded.load()
        assertNull(reloaded.assignments.value[2L])
    }

    @Test
    fun `a pass built before a wipe writes nothing after it`() = runBlocking {
        val s = store()
        val builtAt = s.generation
        s.wipe()
        s.refresh(listOf(input(1L, "Спорт UA", sportPosts, now)), builtAt)
        assertTrue(s.assignments.value.isEmpty())
        assertFalse(File(dir, "account.json").exists())
        s.refresh(listOf(input(1L, "Спорт UA", sportPosts, now)))
        assertFalse(s.assignments.value.isEmpty())
    }

    @Test
    fun `a file that won't decode keeps the reader's picks`() = runBlocking {
        val file = File(dir, "account.json")
        // `at` of another shape breaks the decode; the picks are read back field by field.
        file.writeText("""{"entries":{"1":{"auto":["sport"],"manual":"games","at":"broken"},"2":{"manual":"nope"},"3":{"auto":["news"]}}}""")
        val s = store()
        s.load()
        assertEquals(listOf(ChannelTopic.Games), s.assignments.value[1L]?.topics)
        assertNull(s.assignments.value[2L]?.manual)
        assertNull(s.assignments.value[3L])
        // The next refresh recomputes the automatic topics and keeps the pick.
        s.refresh(listOf(input(1L, "Спорт UA", sportPosts, now)))
        assertEquals(ChannelTopic.Games, s.assignments.value[1L]?.primary)
        assertEquals(ChannelTopic.Sport, s.assignments.value[1L]?.auto?.first())
    }

    @Test
    fun `a failed write keeps the previous file`() = runBlocking {
        val s = store()
        s.setManual(1L, ChannelTopic.Games)
        val file = File(dir, "account.json")
        val saved = file.readText()
        // The temp file's place is taken by a directory: the next write fails.
        File(dir, "account.json.tmp").mkdirs()
        s.setManual(2L, ChannelTopic.Food)
        assertEquals(ChannelTopic.Food, s.assignments.value[2L]?.manual, "memory keeps the new pick")
        assertTrue(file.isFile)
        assertEquals(saved, file.readText())
        val reloaded = store()
        reloaded.load()
        assertEquals(ChannelTopic.Games, reloaded.assignments.value[1L]?.manual)
    }
}
