package dev.lyo.hortay.ui.media

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AnimationClockStepTest {

    @Test
    fun `webm step is the shortest positive frame delay, clamped`() {
        assertEquals(33, webmClockStepMs(intArrayOf(40, 33, 50)))
        assertEquals(WEBM_MIN_STEP_MS, webmClockStepMs(intArrayOf(8, 8, 8)), "120 fps clips tick at 60 Hz")
        assertEquals(WEBM_MAX_STEP_MS, webmClockStepMs(intArrayOf(500, 500)))
        assertEquals(40, webmClockStepMs(intArrayOf(0, 40, 0)), "zero delays are ignored")
    }

    @Test
    fun `a clip with nothing to animate needs no clock`() {
        assertNull(webmClockStepMs(intArrayOf(40)))
        assertNull(webmClockStepMs(intArrayOf()))
        assertNull(webmClockStepMs(intArrayOf(0, 0)))
    }

    @Test
    fun `frame time snaps down to the step`() {
        assertEquals(990L, quantizeFrameTime(1_000L, 33))
        assertEquals(1_023L, quantizeFrameTime(1_023L, 33))
        assertEquals(0L, quantizeFrameTime(15L, 16))
    }

    @Test
    fun `next snapped TGS frame is one quantised step away`() {
        val second = 1_000_000_000L
        val step12 = second / 12
        // 1 s loop at 12 fps → 12 snapped frames, boundaries every 1/12 s.
        assertEquals(second / 12, nanosUntilNextSnappedFrame(0L, second, step12))
        assertEquals(second / 12 - 50_000_000L, nanosUntilNextSnappedFrame(50_000_000L, second, step12))
        // Wraps with the loop.
        assertEquals(second / 12 - 50_000_000L, nanosUntilNextSnappedFrame(second + 50_000_000L, second, step12))
        // Not started yet: wait for the start.
        assertEquals(10L, nanosUntilNextSnappedFrame(-10L, second, step12))
        // Degenerate input asks for the next vsync.
        assertEquals(0L, nanosUntilNextSnappedFrame(5L, 0L, step12))
    }
}
