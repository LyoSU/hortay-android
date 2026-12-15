package dev.lyo.hortay.ui.media

import androidx.media3.common.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HandOverWakeHoldTest {

    /** Records every wake call, like the service's non-reference-counted timed lock. */
    private class RecordingHost : AudioPlaybackSession.PlaybackHost {
        val calls = mutableListOf<Boolean>()
        override fun onPlayerChanged(player: Player?) = Unit
        override fun setHandOverAwake(awake: Boolean) {
            calls += awake
        }
    }

    @Test
    fun `every hand-over re-arms the timed lock`() {
        val host = RecordingHost()
        val hold = HandOverWakeHold { host }

        hold.hold()
        hold.hold()

        // The second hand-over must restart the timeout, even though the first never released.
        assertEquals(listOf(true, true), host.calls)
    }

    @Test
    fun `a superseded hand-over does not release its successor's lock`() {
        val host = RecordingHost()
        val hold = HandOverWakeHold { host }

        val first = hold.hold()
        val second = hold.hold()
        hold.release(first)
        assertEquals(listOf(true, true), host.calls)

        hold.release(second)
        assertEquals(listOf(true, true, false), host.calls)

        // Released once: a repeated release asks nothing of the host.
        hold.release(second)
        assertEquals(listOf(true, true, false), host.calls)
    }

    @Test
    fun `no host takes no lock`() {
        var host: RecordingHost? = null
        val hold = HandOverWakeHold { host }

        val token = hold.hold()
        val attached = RecordingHost()
        host = attached
        hold.release(token)

        assertEquals(emptyList<Boolean>(), attached.calls)
    }

    @Test
    fun `a detached host's lock is not released through the next host`() {
        val first = RecordingHost()
        var host: RecordingHost = first
        val hold = HandOverWakeHold { host }

        val token = hold.hold()
        hold.onHostDetached()
        host = RecordingHost()
        hold.release(token)

        assertEquals(listOf(true), first.calls)
        assertEquals(emptyList<Boolean>(), host.calls)
    }
}
