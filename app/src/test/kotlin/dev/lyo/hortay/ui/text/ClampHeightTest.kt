package dev.lyo.hortay.ui.text

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ClampHeightTest {

    @Test fun `progress 0 is the clamp and 1 is the full height`() {
        assertEquals(400, clampHeight(collapsed = 400, full = 1400, progress = 0f))
        assertEquals(1400, clampHeight(collapsed = 400, full = 1400, progress = 1f))
    }

    @Test fun `progress interpolates and rounds to whole pixels`() {
        assertEquals(900, clampHeight(collapsed = 400, full = 1400, progress = 0.5f))
        assertEquals(401, clampHeight(collapsed = 400, full = 1401, progress = 0.0006f))
    }

    @Test fun `progress outside the unit range is clamped`() {
        assertEquals(400, clampHeight(collapsed = 400, full = 1400, progress = -0.2f))
        assertEquals(1400, clampHeight(collapsed = 400, full = 1400, progress = 1.3f))
    }

    @Test fun `a body that does not overflow keeps its own height`() {
        assertEquals(300, clampHeight(collapsed = 300, full = 300, progress = 0.4f))
        // A clamp reported taller than the content never grows the box past the content.
        assertEquals(250, clampHeight(collapsed = 300, full = 250, progress = 0f))
    }
}
