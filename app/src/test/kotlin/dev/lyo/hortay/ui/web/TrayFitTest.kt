package dev.lyo.hortay.ui.web

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TrayFitTest {

    // A 36-wide circle, each next one 24 further: k circles take 36 + 24 (k − 1).
    private fun fit(available: Int, picked: Int, cap: Int = 4) =
        fitTray(available = available, picked = picked, avatar = AVATAR, step = STEP, cap = cap)

    @Test
    fun `plenty of room shows every pick up to the cap`() {
        assertEquals(TrayFit(avatars = 3, more = false), fit(available = 1000, picked = 3))
        assertEquals(TrayFit(avatars = 4, more = false), fit(available = 1000, picked = 4))
    }

    @Test
    fun `more picks than the cap show the cap and a chip`() {
        assertEquals(TrayFit(avatars = 4, more = true), fit(available = 1000, picked = 9))
    }

    @Test
    fun `exactly fitting widths are inclusive`() {
        // 3 circles = 84.
        assertEquals(TrayFit(avatars = 3, more = false), fit(available = 84, picked = 3))
        // One px short of 3 circles: two fit, so one avatar and the chip.
        assertEquals(TrayFit(avatars = 1, more = true), fit(available = 83, picked = 3))
        // A single circle = 36.
        assertEquals(TrayFit(avatars = 1, more = false), fit(available = 36, picked = 1))
    }

    @Test
    fun `the chip takes the last circle when not all picks fit`() {
        // Room for 3 circles, 5 picked: 2 avatars + "+3".
        assertEquals(TrayFit(avatars = 2, more = true), fit(available = 84, picked = 5))
        // Room for 4 circles, 5 picked, cap 4: 3 avatars + "+2".
        assertEquals(TrayFit(avatars = 3, more = true), fit(available = 108, picked = 5))
        // Room for 5 circles, 5 picked, cap 4: the cap holds, 4 avatars + "+1".
        assertEquals(TrayFit(avatars = 4, more = true), fit(available = 132, picked = 5))
    }

    @Test
    fun `room for one circle and several picks shows one avatar without a chip`() {
        assertEquals(TrayFit(avatars = 1, more = false), fit(available = 59, picked = 4))
        assertEquals(1, fit(available = 59, picked = 4).slots)
    }

    @Test
    fun `no room or nothing picked shows no stack`() {
        assertEquals(TrayFit.None, fit(available = 35, picked = 3))
        assertEquals(TrayFit.None, fit(available = 0, picked = 1))
        assertEquals(TrayFit.None, fit(available = -10, picked = 1))
        assertEquals(TrayFit.None, fit(available = 1000, picked = 0))
    }

    @Test
    fun `picks at or under the cap never get a chip when they fit`() {
        assertEquals(TrayFit(avatars = 2, more = false), fit(available = 60, picked = 2, cap = 2))
        assertEquals(TrayFit(avatars = 2, more = true), fit(available = 1000, picked = 3, cap = 2))
    }

    private companion object {
        const val AVATAR = 36
        const val STEP = 24
    }
}
