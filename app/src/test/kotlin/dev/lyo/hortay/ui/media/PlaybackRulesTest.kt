package dev.lyo.hortay.ui.media

import androidx.media3.common.PlaybackException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlaybackRulesTest {

    @Test
    fun `scrub fraction maps the usable width and clamps the insets`() {
        assertEquals(0f, scrubFraction(x = 5f, width = 110f, inset = 5f, rtl = false))
        assertEquals(0.5f, scrubFraction(x = 55f, width = 110f, inset = 5f, rtl = false))
        assertEquals(1f, scrubFraction(x = 105f, width = 110f, inset = 5f, rtl = false))
        assertEquals(0f, scrubFraction(x = -20f, width = 110f, inset = 5f, rtl = false))
        assertEquals(1f, scrubFraction(x = 500f, width = 110f, inset = 5f, rtl = false))
    }

    @Test
    fun `scrub fraction runs from the right edge in RTL`() {
        assertEquals(1f, scrubFraction(x = 5f, width = 110f, inset = 5f, rtl = true))
        assertEquals(0.25f, scrubFraction(x = 80f, width = 110f, inset = 5f, rtl = true), 1e-4f)
        assertEquals(0f, scrubFraction(x = 105f, width = 110f, inset = 5f, rtl = true))
    }

    @Test
    fun `scrub fraction of a track narrower than its insets is zero`() {
        assertEquals(0f, scrubFraction(x = 3f, width = 8f, inset = 5f, rtl = false))
    }

    @Test
    fun `auto-advance needs a channel source, a queue, no video hold and a way to stop it`() {
        assertTrue(shouldAutoAdvance(true, false, true, false, foreground = true, serviceRunning = false))
        assertTrue(shouldAutoAdvance(true, false, true, false, foreground = false, serviceRunning = true))
        assertFalse(shouldAutoAdvance(false, false, true, false, foreground = true, serviceRunning = true))
        assertFalse(shouldAutoAdvance(true, true, true, false, foreground = true, serviceRunning = true))
        assertFalse(shouldAutoAdvance(true, false, false, false, foreground = true, serviceRunning = true))
        assertFalse(shouldAutoAdvance(true, false, true, true, foreground = true, serviceRunning = true))
        assertFalse(shouldAutoAdvance(true, false, true, false, foreground = false, serviceRunning = false))
    }

    @Test
    fun `a vanished cached file is downloaded again once, then reported`() {
        val gone = PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
        assertEquals(FailureAction.Redownload, failureAction(isUrl = false, errorCode = gone, redownloadTried = false))
        assertEquals(
            FailureAction.Show(AudioPlaybackSession.PlaybackError.Download),
            failureAction(isUrl = false, errorCode = gone, redownloadTried = true),
        )
    }

    @Test
    fun `network errors read as download failures and decoder errors as unplayable`() {
        assertEquals(
            FailureAction.Show(AudioPlaybackSession.PlaybackError.Download),
            failureAction(false, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, false),
        )
        assertEquals(
            FailureAction.Show(AudioPlaybackSession.PlaybackError.Decode),
            failureAction(false, PlaybackException.ERROR_CODE_DECODING_FAILED, false),
        )
        assertEquals(
            FailureAction.Show(AudioPlaybackSession.PlaybackError.Decode),
            failureAction(false, PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED, false),
        )
    }

    @Test
    fun `a url track is never redownloaded, only reported`() {
        assertEquals(
            FailureAction.Show(AudioPlaybackSession.PlaybackError.Download),
            failureAction(true, PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, false),
        )
        assertEquals(
            FailureAction.Show(AudioPlaybackSession.PlaybackError.Decode),
            failureAction(true, PlaybackException.ERROR_CODE_DECODING_FAILED, false),
        )
    }

    @Test
    fun `time label shows the total when idle and the style's readout when active`() {
        val join = { a: String, b: String -> "$a / $b" }
        assertEquals("1:05", playbackTimeLabel(TimeStyle.Voice, active = false, elapsedSec = 10, totalSec = 65, joiner = join))
        assertEquals("0:10", playbackTimeLabel(TimeStyle.Voice, active = true, elapsedSec = 10, totalSec = 65, joiner = join))
        assertEquals("0:10 / 1:05", playbackTimeLabel(TimeStyle.Audio, active = true, elapsedSec = 10, totalSec = 65, joiner = join))
        assertEquals("1:05", playbackTimeLabel(TimeStyle.Audio, active = false, elapsedSec = 10, totalSec = 65, joiner = join))
    }

    @Test
    fun `remaining time never goes negative and stays left-to-right`() {
        val join = { a: String, b: String -> "$a / $b" }
        assertEquals("\u2066-0:55\u2069", playbackTimeLabel(TimeStyle.Remaining, true, 10, 65, join))
        assertEquals("\u2066-0:00\u2069", playbackTimeLabel(TimeStyle.Remaining, true, 90, 65, join))
    }
}

class NextTrackRecheckTest {

    private fun check(
        nowKey: Int? = 7,
        phase: AudioPlaybackSession.Phase? = AudioPlaybackSession.Phase.Paused,
        positionMs: Long = 0L,
        requireIdleAtEnd: Boolean = true,
        videoHeld: Boolean = false,
        foreground: Boolean = true,
        serviceRunning: Boolean = false,
    ) = shouldStartNext(7, nowKey, phase, positionMs, requireIdleAtEnd, videoHeld, foreground, serviceRunning)

    @Test
    fun `the next track starts when nothing changed during the lookup`() {
        assertTrue(check())
        assertTrue(check(foreground = false, serviceRunning = true))
    }

    @Test
    fun `a switched, cleared or replayed track cancels the hand-over`() {
        assertFalse(check(nowKey = 8))
        assertFalse(check(nowKey = null))
        assertFalse(check(phase = AudioPlaybackSession.Phase.Playing))
        assertFalse(check(positionMs = 1_500L))
    }

    @Test
    fun `a manual next ignores where the current track stands`() {
        assertTrue(check(phase = AudioPlaybackSession.Phase.Playing, positionMs = 90_000L, requireIdleAtEnd = false))
    }

    @Test
    fun `a video that took over or a background without service cancels it`() {
        assertFalse(check(videoHeld = true))
        assertFalse(check(foreground = false, serviceRunning = false))
        assertFalse(check(requireIdleAtEnd = false, foreground = false, serviceRunning = false))
    }

    @Test
    fun `guest tracks are keyed by their post, not their rotating url`() {
        val id = GuestTrackId(chatId = -42L, messageId = 1001L)
        val a = trackKey(fileId = null, guestId = id, url = "https://cdn1.example/a.ogg?t=1")
        val b = trackKey(fileId = null, guestId = id, url = "https://cdn4.example/a.ogg?t=2")
        assertEquals(a, b)
        assertTrue(a < 0)
        assertTrue(trackKey(null, GuestTrackId(-42L, 1002L), "x") != a)
        assertEquals(17, trackKey(17, id, "x"))
        assertEquals(urlPlaybackKey("u"), trackKey(null, null, "u"))
    }

    @Test
    fun `leaving the app keeps a load only when the service carries it`() {
        assertTrue(loadSurvivesBackground(serviceRunning = true, itemHeld = true))
        assertFalse(loadSurvivesBackground(serviceRunning = true, itemHeld = false))
        assertFalse(loadSurvivesBackground(serviceRunning = false, itemHeld = true))
    }

    @Test
    fun `a video whose file vanished is downloaded again once per file, then offers retry`() {
        val gone = PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
        assertEquals(VideoFailureAction.Redownload, videoFailureAction(false, gone, redownloadUsed = false, prepareRetryUsed = true))
        assertEquals(VideoFailureAction.ShowRetry, videoFailureAction(false, gone, redownloadUsed = true, prepareRetryUsed = false))
    }

    @Test
    fun `other video errors and every remote error re-prepare once, then offer retry`() {
        val gone = PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
        val decoder = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
        for ((remote, code) in listOf(false to decoder, true to decoder, true to gone)) {
            assertEquals(VideoFailureAction.Prepare, videoFailureAction(remote, code, redownloadUsed = false, prepareRetryUsed = false))
            assertEquals(VideoFailureAction.ShowRetry, videoFailureAction(remote, code, redownloadUsed = false, prepareRetryUsed = true))
        }
    }
}
