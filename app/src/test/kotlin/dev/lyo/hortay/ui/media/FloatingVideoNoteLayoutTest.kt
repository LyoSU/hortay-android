package dev.lyo.hortay.ui.media

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class FloatingVideoNoteLayoutTest {

    // 1080 × 2000 host, 300 px bubble, 100 px top / 200 px bottom insets, 20 px margin.
    private val area = floatArea(
        width = 1080f,
        height = 2000f,
        size = 300f,
        left = 0f,
        top = 100f,
        right = 0f,
        bottom = 200f,
        margin = 20f,
    )
    private val size = 300f
    private val flingVelocity = 1500f

    private fun release(x: Float, y: Float, vx: Float = 0f, vy: Float = 0f, decayedY: Float = y, rtl: Boolean = false) =
        releaseTarget(x, y, vx, vy, decayedY, area, size, rtl, flingVelocity)

    @Test
    fun `area is inset by the safe area and the margin`() {
        assertEquals(FloatArea(minX = 20f, minY = 120f, maxX = 760f, maxY = 1480f), area)
    }

    @Test
    fun `a host smaller than the bubble collapses the area instead of inverting it`() {
        val tiny = floatArea(width = 200f, height = 200f, size = 300f, left = 0f, top = 0f, right = 0f, bottom = 0f, margin = 10f)
        assertEquals(FloatArea(minX = 10f, minY = 10f, maxX = 10f, maxY = 10f), tiny)
    }

    @Test
    fun `the end side is on the right in LTR and on the left in RTL`() {
        val topEnd = FloatRest(end = true, yFraction = 0f)
        assertEquals(FloatPos(760f, 120f), restPosition(topEnd, area, rtl = false))
        assertEquals(FloatPos(20f, 120f), restPosition(topEnd, area, rtl = true))
        assertEquals(FloatPos(20f, 1480f), restPosition(FloatRest(end = false, yFraction = 1f), area, rtl = false))
        assertEquals(FloatPos(760f, 800f), restPosition(FloatRest(end = false, yFraction = 0.5f), area, rtl = true))
    }

    @Test
    fun `a rest keeps its height as a fraction of the area`() {
        assertEquals(FloatRest(end = true, yFraction = 0.5f), restOf(end = true, y = 800f, area = area))
        assertEquals(FloatRest(end = false, yFraction = 0f), restOf(end = false, y = -50f, area = area))
        assertEquals(FloatRest(end = false, yFraction = 1f), restOf(end = false, y = 9999f, area = area))
        val flat = FloatArea(0f, 10f, 0f, 10f)
        assertEquals(FloatRest(end = true, yFraction = 0f), restOf(end = true, y = 10f, area = flat))
    }

    @Test
    fun `dragging is clamped vertically to the area and horizontally to one bubble past the sides`() {
        assertEquals(FloatPos(-280f, 120f), clampDrag(-1000f, -50f, area, size))
        assertEquals(FloatPos(1060f, 1480f), clampDrag(5000f, 5000f, area, size))
        assertEquals(FloatPos(400f, 700f), clampDrag(400f, 700f, area, size))
    }

    @Test
    fun `a slow release snaps to the nearest side and keeps its height`() {
        assertEquals(FloatRelease.Snap(end = false, y = 700f), release(100f, 700f))
        assertEquals(FloatRelease.Snap(end = true, y = 300f), release(600f, 300f))
    }

    @Test
    fun `in RTL the right side is the end and the left side the start`() {
        assertEquals(FloatRelease.Snap(end = true, y = 700f), release(100f, 700f, rtl = true))
        assertEquals(FloatRelease.Snap(end = false, y = 700f), release(600f, 700f, rtl = true))
    }

    @Test
    fun `a fast horizontal fling picks the side it points to`() {
        // Released right of centre but flung left.
        assertEquals(FloatRelease.Snap(end = false, y = 700f), release(500f, 700f, vx = -2000f))
        // Flinging across the screen from the start side switches sides instead of dismissing.
        assertEquals(FloatRelease.Snap(end = true, y = 1480f), release(20f, 1480f, vx = 4000f))
    }

    @Test
    fun `a vertical fling carries it along its decay and is clamped to the area`() {
        assertEquals(FloatRelease.Snap(end = true, y = 1200f), release(700f, 600f, vy = 3000f, decayedY = 1200f))
        assertEquals(FloatRelease.Snap(end = true, y = 1480f), release(700f, 600f, vy = 9000f, decayedY = 4000f))
        assertEquals(FloatRelease.Snap(end = false, y = 120f), release(100f, 600f, vy = -9000f, decayedY = -900f))
    }

    @Test
    fun `a fast fling toward the side it rests on throws it off`() {
        assertEquals(FloatRelease.Dismiss(toRight = true), release(760f, 700f, vx = 4000f))
        assertEquals(FloatRelease.Dismiss(toRight = false), release(20f, 700f, vx = -4000f))
    }

    @Test
    fun `a mostly vertical fling never dismisses`() {
        assertEquals(
            FloatRelease.Snap(end = true, y = 1480f),
            release(760f, 1000f, vx = 4000f, vy = 6000f, decayedY = 3000f),
        )
    }

    @Test
    fun `released more than half off a side it is dismissed even without velocity`() {
        assertEquals(FloatRelease.Dismiss(toRight = true), release(760f + 151f, 800f))
        assertEquals(FloatRelease.Dismiss(toRight = false), release(20f - 151f, 800f))
        assertEquals(FloatRelease.Snap(end = true, y = 300f), release(760f + 149f, 300f))
    }

    @Test
    fun `dismissed bubbles slide fully past the side`() {
        assertEquals(1380f, dismissX(toRight = true, width = 1080f, size = 300f))
        assertEquals(-600f, dismissX(toRight = false, width = 1080f, size = 300f))
    }

    @Test
    fun `a flight starts covering the bubble and ends at rest`() {
        // 600 px bubble at (100, 200) to a 300 px circle resting at (760, 120).
        assertEquals(FlightFrame(100f, 200f, 2f), flightFrame(100f, 200f, 600f, 760f, 120f, 300f, t = 0f))
        assertEquals(FlightFrame(760f, 120f, 1f), flightFrame(100f, 200f, 600f, 760f, 120f, 300f, t = 1f))
        assertEquals(FlightFrame(430f, 160f, 1.5f), flightFrame(100f, 200f, 600f, 760f, 120f, 300f, t = 0.5f))
    }

    @Test
    fun `a round video off screen gets the floating round, other tracks the mini-player`() {
        val note = AudioPlaybackSession.TrackKind.VideoNote
        val voice = AudioPlaybackSession.TrackKind.Voice
        assertEquals(PlaybackOverlay.FloatingVideoNote, playbackOverlay(7, note, emptySet()))
        assertEquals(PlaybackOverlay.None, playbackOverlay(7, note, setOf(7)))
        assertEquals(PlaybackOverlay.MiniPlayer, playbackOverlay(7, voice, setOf(3)))
        assertEquals(PlaybackOverlay.MiniPlayer, playbackOverlay(7, AudioPlaybackSession.TrackKind.Audio, emptySet()))
        assertEquals(PlaybackOverlay.MiniPlayer, playbackOverlay(7, null, emptySet()))
        assertEquals(PlaybackOverlay.None, playbackOverlay(null, note, emptySet()))
    }

    @Test
    fun `a round video that played to its end hides its floating round but not a voice note's strip`() {
        assertEquals(
            PlaybackOverlay.None,
            playbackOverlay(7, AudioPlaybackSession.TrackKind.VideoNote, emptySet(), ended = true),
        )
        assertEquals(
            PlaybackOverlay.MiniPlayer,
            playbackOverlay(7, AudioPlaybackSession.TrackKind.Voice, emptySet(), ended = true),
        )
    }
}
