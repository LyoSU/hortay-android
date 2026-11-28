package dev.lyo.hortay.ui.media

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

class AudioPlaybackHelpersTest {

    @Test
    fun `speed cycles 1x to 1_5x to 2x and wraps back to 1x`() {
        assertEquals(1.5f, nextPlaybackSpeed(1f))
        assertEquals(2f, nextPlaybackSpeed(1.5f))
        assertEquals(1f, nextPlaybackSpeed(2f))
    }

    @Test
    fun `a speed picked off the cycle steps up to the next cycle value`() {
        assertEquals(1.5f, nextPlaybackSpeed(1.25f))
        assertEquals(2f, nextPlaybackSpeed(1.75f))
        assertEquals(1f, nextPlaybackSpeed(0.5f))
        assertEquals(1f, nextPlaybackSpeed(0f))
    }

    @Test
    fun `speech and music keep separate speed buckets`() {
        assertEquals(SpeedBucket.Speech, AudioPlaybackSession.TrackKind.Voice.bucket)
        assertEquals(SpeedBucket.Speech, AudioPlaybackSession.TrackKind.VideoNote.bucket)
        assertEquals(SpeedBucket.Music, AudioPlaybackSession.TrackKind.Audio.bucket)
        val none: AudioPlaybackSession.TrackKind? = null
        assertEquals(SpeedBucket.Music, none.bucket)
    }

    @Test
    fun `speed label keeps two fraction digits for picker speeds`() {
        assertEquals("1.25", formatPlaybackSpeed(1.25f, Locale.US))
        assertEquals("0,5", formatPlaybackSpeed(0.5f, Locale.GERMANY))
    }

    @Test
    fun `a speed off by float noise still advances`() {
        assertEquals(2f, nextPlaybackSpeed(1.5000001f))
    }

    @Test
    fun `speed label drops a zero fraction and follows the locale separator`() {
        assertEquals("1", formatPlaybackSpeed(1f, Locale.US))
        assertEquals("1.5", formatPlaybackSpeed(1.5f, Locale.US))
        assertEquals("2", formatPlaybackSpeed(2f, Locale.US))
        assertEquals("1,5", formatPlaybackSpeed(1.5f, Locale.forLanguageTag("uk")))
        assertEquals("1,5", formatPlaybackSpeed(1.5f, Locale.GERMANY))
    }

    @Test
    fun `mini-player shows only for a loaded track whose rows are all off screen`() {
        assertFalse(isMiniPlayerNeeded(activeKey = null, mountedKeys = emptySet()))
        assertFalse(isMiniPlayerNeeded(activeKey = null, mountedKeys = setOf(7)))
        assertTrue(isMiniPlayerNeeded(activeKey = 7, mountedKeys = emptySet()))
        assertTrue(isMiniPlayerNeeded(activeKey = 7, mountedKeys = setOf(3, 9)))
        assertFalse(isMiniPlayerNeeded(activeKey = 7, mountedKeys = setOf(3, 7)))
    }

    @Test
    fun `tapping another track while one plays starts it - voice to note and back`() {
        val voice = 5
        val note = 9
        // Voice note playing, tap a round note: the note starts (which stops the voice).
        assertEquals(ToggleAction.Start, toggleAction(voice, AudioPlaybackSession.Phase.Playing, note))
        // Round note playing with sound, tap a voice note: the voice starts.
        assertEquals(ToggleAction.Start, toggleAction(note, AudioPlaybackSession.Phase.Playing, voice))
        assertEquals(ToggleAction.Start, toggleAction(note, AudioPlaybackSession.Phase.Loading, voice))
        assertEquals(ToggleAction.Start, toggleAction(null, null, note))
    }

    @Test
    fun `tapping the loaded track pauses, resumes or cancels its load`() {
        assertEquals(ToggleAction.Pause, toggleAction(9, AudioPlaybackSession.Phase.Playing, 9))
        assertEquals(ToggleAction.Resume, toggleAction(9, AudioPlaybackSession.Phase.Paused, 9))
        assertEquals(ToggleAction.CancelLoad, toggleAction(9, AudioPlaybackSession.Phase.Loading, 9))
    }

    @Test
    fun `url track keys are stable and never collide with a TDLib file id`() {
        val url = "https://cdn.example/round.mp4"
        assertEquals(urlPlaybackKey(url), urlPlaybackKey(url))
        assertTrue(urlPlaybackKey(url) < 0)
        assertTrue(urlPlaybackKey("") < 0)
    }

    @Test
    fun `a round note is a speech track with video and a voice note has no video`() {
        val note = AudioPlaybackSession.TrackInfo("Video message", null, AudioPlaybackSession.TrackKind.VideoNote)
        val voice = AudioPlaybackSession.TrackInfo("", null, AudioPlaybackSession.TrackKind.Voice)
        assertTrue(note.hasVideo)
        assertFalse(note.isVoice)
        assertTrue(voice.isVoice)
        assertFalse(voice.hasVideo)
    }

    @Test
    fun `a note scrolled away shows the mini-player and a second bubble of it hides it`() {
        val note = 9
        assertTrue(isMiniPlayerNeeded(activeKey = note, mountedKeys = emptySet()))
        assertFalse(isMiniPlayerNeeded(activeKey = note, mountedKeys = setOf(note)))
    }
}
