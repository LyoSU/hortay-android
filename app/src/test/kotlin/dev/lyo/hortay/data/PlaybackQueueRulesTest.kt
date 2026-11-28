package dev.lyo.hortay.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlaybackQueueRulesTest {

    private fun audio(id: Long) = QueuedAudio(chatId = 1L, messageId = id, kind = QueuedKind.Audio, fileId = id.toInt(), durationSec = 60)

    @Test
    fun `next message is the closest newer one`() {
        val window = listOf(audio(40), audio(30), audio(20), audio(10))
        assertEquals(30L, pickNextMessage(window, currentId = 20)?.messageId)
    }

    @Test
    fun `the current message and older ones are never picked`() {
        assertNull(pickNextMessage(listOf(audio(20), audio(10)), currentId = 20))
        assertNull(pickNextMessage(emptyList(), currentId = 20))
    }

    @Test
    fun `window order does not matter`() {
        val window = listOf(audio(25), audio(60), audio(21), audio(5))
        assertEquals(21L, pickNextMessage(window, currentId = 20)?.messageId)
    }

    @Test
    fun `a newer window is oldest first, deduplicated and strictly after the current track`() {
        val window = upcomingWindow(listOf(audio(40), audio(20), audio(30), audio(30), audio(10)), currentId = 20)
        assertEquals(listOf(30L, 40L), window.map { it.messageId })
    }

    @Test
    fun `an older window is oldest first and strictly before the current track`() {
        val window = olderWindow(listOf(audio(20), audio(5), audio(15), audio(25), audio(15)), currentId = 20)
        assertEquals(listOf(5L, 15L), window.map { it.messageId })
        assertEquals(15L, window.lastOrNull()?.messageId)
    }

    @Test
    fun `only tracks of ten minutes or more keep a resume point`() {
        assertFalse(isResumable(9L * 60_000L))
        assertTrue(isResumable(10L * 60_000L))
    }

    @Test
    fun `resume point skips a barely started or nearly finished track`() {
        val hour = 60L * 60_000L
        assertNull(positionToKeep(positionMs = 10_000L, durationMs = hour))
        assertEquals(30_000L, positionToKeep(positionMs = 30_000L, durationMs = hour))
        assertEquals(20L * 60_000L, positionToKeep(positionMs = 20L * 60_000L, durationMs = hour))
        assertNull(positionToKeep(positionMs = hour - 30_000L, durationMs = hour))
        assertNull(positionToKeep(positionMs = 5L * 60_000L, durationMs = 5L * 60_000L + 1))
    }

    @Test
    fun `opening a voice message or round video clears its unlistened mark`() {
        val voice = PostContent.VoiceNote(fileId = 3, durationSec = 4, waveform = byteArrayOf(1, 2), listened = false)
        val opened = voice.markOpened() as PostContent.VoiceNote
        assertTrue(opened.listened)
        assertEquals(voice.waveform?.toList(), opened.waveform?.toList())
        assertNotEquals(voice, opened)
        assertEquals(opened, voice.copy(listened = true, waveform = byteArrayOf(1, 2)))
    }
}

class PlaybackPositionGenerationTest {

    private val hour = 60L * 60_000L

    @Test
    fun `a save issued before the logout wipe is dropped`() = kotlinx.coroutines.runBlocking {
        val store = PlaybackPositionStore(file = null, scope = this)
        val before = store.currentGeneration()
        assertTrue(store.apply(before, 1L, 2L, keep = 120_000L))
        store.clear()
        assertNull(store.get(1L, 2L))
        // The session's own clear persisting the playing track after the wipe:
        assertFalse(store.apply(before, 1L, 2L, keep = 300_000L))
        assertNull(store.get(1L, 2L))
    }

    @Test
    fun `saves after the wipe are kept`() = kotlinx.coroutines.runBlocking {
        val store = PlaybackPositionStore(file = null, scope = this)
        store.clear()
        assertTrue(store.apply(store.currentGeneration(), 1L, 2L, keep = positionToKeep(20L * 60_000L, hour)))
        assertEquals(20L * 60_000L, store.get(1L, 2L))
    }
}
