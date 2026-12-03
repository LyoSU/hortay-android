package dev.lyo.hortay.data

import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PeerAccentColorsTest {

    private fun argb(rgb: Int) = 0xFF000000.toInt() or rgb

    private fun palette(vararg colors: TdApi.AccentColor) = PeerNamePalette.from(arrayOf(*colors))

    private fun accent(id: Int, builtIn: Int, light: IntArray, dark: IntArray) =
        TdApi.AccentColor(id, builtIn, light, dark, 0)

    private val serverPalette = palette(
        accent(id = 7, builtIn = 0, light = intArrayOf(0x111111), dark = intArrayOf(0x222222)),
        accent(id = 8, builtIn = 1, light = intArrayOf(0x333333, 0x444444), dark = intArrayOf(0x555555, 0x666666)),
        accent(
            id = 9,
            builtIn = 2,
            light = intArrayOf(0x777777, 0x888888, 0x999999),
            dark = intArrayOf(0xAAAAAA, 0xBBBBBB, 0xCCCCCC),
        ),
        accent(id = 10, builtIn = 3, light = intArrayOf(0x101010, 0x202020), dark = IntArray(0)),
    )

    @Test
    fun `built-in id is a single colour in light and dark`() {
        assertEquals(
            PeerAccentColors(argb(0xD67722)),
            resolvePeerAccentColors(PeerNameColor(1), PeerNamePalette.Empty, dark = false),
        )
        assertEquals(
            PeerAccentColors(argb(0xE8AB5A)),
            resolvePeerAccentColors(PeerNameColor(1), PeerNamePalette.Empty, dark = true),
        )
    }

    @Test
    fun `server id with one colour is a single colour`() {
        assertEquals(
            PeerAccentColors(argb(0x111111)),
            resolvePeerAccentColors(PeerNameColor(7), serverPalette, dark = false),
        )
        assertEquals(
            PeerAccentColors(argb(0x222222)),
            resolvePeerAccentColors(PeerNameColor(7), serverPalette, dark = true),
        )
    }

    @Test
    fun `server id with two colours adds the second as stripes`() {
        assertEquals(
            PeerAccentColors(argb(0x333333), argb(0x444444)),
            resolvePeerAccentColors(PeerNameColor(8), serverPalette, dark = false),
        )
        assertEquals(
            PeerAccentColors(argb(0x555555), argb(0x666666)),
            resolvePeerAccentColors(PeerNameColor(8), serverPalette, dark = true),
        )
    }

    @Test
    fun `server id with three colours swaps the second and third`() {
        assertEquals(
            PeerAccentColors(argb(0x777777), color2 = argb(0x999999), color3 = argb(0x888888)),
            resolvePeerAccentColors(PeerNameColor(9), serverPalette, dark = false),
        )
        assertEquals(
            PeerAccentColors(argb(0xAAAAAA), color2 = argb(0xCCCCCC), color3 = argb(0xBBBBBB)),
            resolvePeerAccentColors(PeerNameColor(9), serverPalette, dark = true),
        )
    }

    @Test
    fun `empty dark list falls back to the light list`() {
        assertEquals(
            PeerAccentColors(argb(0x101010), argb(0x202020)),
            resolvePeerAccentColors(PeerNameColor(10), serverPalette, dark = true),
        )
    }

    @Test
    fun `unknown server id falls back to a single built-in colour`() {
        // 12 % 7 = 5 (blue).
        assertEquals(
            PeerAccentColors(argb(0x368AD1)),
            resolvePeerAccentColors(PeerNameColor(12), serverPalette, dark = false),
        )
    }

    @Test
    fun `collectible colour is a single colour even on a multi-colour id`() {
        val gift = PeerNameColor(accentColorId = 9, giftLightRgb = 0x0A0B0C, giftDarkRgb = 0x0D0E0F)
        assertEquals(PeerAccentColors(argb(0x0A0B0C)), resolvePeerAccentColors(gift, serverPalette, dark = false))
        assertEquals(PeerAccentColors(argb(0x0D0E0F)), resolvePeerAccentColors(gift, serverPalette, dark = true))
    }

    @Test
    fun `no name colour or no palette resolves to null`() {
        assertNull(resolvePeerAccentColors(null, serverPalette, dark = false))
        assertNull(resolvePeerAccentColors(PeerNameColor(3), null, dark = false))
    }
}
