package dev.lyo.hortay.data

import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class PeerNameColorTest {

    private val lightTable = intArrayOf(0xCC5049, 0xD67722, 0x955CDB, 0x40A920, 0x309EBA, 0x368AD1, 0xC7508B)
    private val darkTable = intArrayOf(0xE88878, 0xE8AB5A, 0x8C8DEA, 0x7DD071, 0x53CCC6, 0x5CADEA, 0xE8749A)

    private fun argb(rgb: Int) = 0xFF000000.toInt() or rgb

    private fun palette(vararg colors: TdApi.AccentColor) = PeerNamePalette.from(arrayOf(*colors))

    private fun accent(id: Int, builtIn: Int, light: IntArray, dark: IntArray) =
        TdApi.AccentColor(id, builtIn, light, dark, 0)

    private fun resolve(color: PeerNameColor, dark: Boolean, palette: PeerNamePalette = PeerNamePalette.Empty) =
        resolvePeerNameColorArgb(color, palette, dark)

    @Test
    fun `built-in ids use Telegram's light name colours`() {
        for (id in 0..6) {
            assertEquals(argb(lightTable[id]), resolve(PeerNameColor(id), dark = false), "id $id")
        }
    }

    @Test
    fun `built-in ids use Telegram's dark name colours`() {
        for (id in 0..6) {
            assertEquals(argb(darkTable[id]), resolve(PeerNameColor(id), dark = true), "id $id")
        }
    }

    @Test
    fun `built-in ids ignore a palette entry with the same id`() {
        val p = palette(accent(id = 2, builtIn = 2, light = intArrayOf(0x123456), dark = intArrayOf(0x654321)))
        assertEquals(argb(lightTable[2]), resolve(PeerNameColor(2), dark = false, palette = p))
    }

    @Test
    fun `server id takes the first colour of its theme list`() {
        val p = palette(
            accent(id = 7, builtIn = 0, light = intArrayOf(0x111111), dark = intArrayOf(0x222222)),
            accent(id = 8, builtIn = 1, light = intArrayOf(0x333333, 0x444444), dark = intArrayOf(0x555555, 0x666666)),
            accent(
                id = 9,
                builtIn = 2,
                light = intArrayOf(0x777777, 0x888888, 0x999999),
                dark = intArrayOf(0xAAAAAA, 0xBBBBBB, 0xCCCCCC),
            ),
        )
        assertEquals(argb(0x111111), resolve(PeerNameColor(7), dark = false, palette = p))
        assertEquals(argb(0x222222), resolve(PeerNameColor(7), dark = true, palette = p))
        assertEquals(argb(0x333333), resolve(PeerNameColor(8), dark = false, palette = p))
        assertEquals(argb(0x555555), resolve(PeerNameColor(8), dark = true, palette = p))
        assertEquals(argb(0x777777), resolve(PeerNameColor(9), dark = false, palette = p))
        assertEquals(argb(0xAAAAAA), resolve(PeerNameColor(9), dark = true, palette = p))
    }

    @Test
    fun `dark theme falls back to the light list when the dark one is empty`() {
        val p = palette(accent(id = 10, builtIn = 3, light = intArrayOf(0x0A0B0C, 0x010203), dark = IntArray(0)))
        assertEquals(argb(0x0A0B0C), resolve(PeerNameColor(10), dark = true, palette = p))
    }

    @Test
    fun `server entry without colours falls back to its built-in id`() {
        val p = palette(accent(id = 11, builtIn = 5, light = IntArray(0), dark = IntArray(0)))
        assertEquals(argb(lightTable[5]), resolve(PeerNameColor(11), dark = false, palette = p))
        assertEquals(argb(darkTable[5]), resolve(PeerNameColor(11), dark = true, palette = p))
    }

    @Test
    fun `server id missing from the palette falls back to id mod 7`() {
        assertEquals(argb(lightTable[12 % 7]), resolve(PeerNameColor(12), dark = false))
        assertEquals(argb(darkTable[20 % 7]), resolve(PeerNameColor(20), dark = true))
    }

    @Test
    fun `colour channels are forced opaque`() {
        val p = palette(accent(id = 13, builtIn = 0, light = intArrayOf(0x7F123456), dark = intArrayOf(0x123456)))
        assertEquals(argb(0x123456), resolve(PeerNameColor(13), dark = false, palette = p))
    }

    @Test
    fun `collectible colour overrides the accent id`() {
        val gift = TdApi.UpgradedGiftColors(1L, 0L, 0L, 0xABCDEF, intArrayOf(), 0xFEDCBA, intArrayOf())
        val color = PeerNameColor.of(accentColorId = 3, gift = gift)
        assertEquals(argb(0xABCDEF), resolve(color, dark = false))
        assertEquals(argb(0xFEDCBA), resolve(color, dark = true))
    }

    @Test
    fun `no collectible colour keeps the accent id`() {
        assertEquals(PeerNameColor(4), PeerNameColor.of(accentColorId = 4, gift = null))
    }

    @Test
    fun `default for a channel chat uses the bare channel id`() {
        // Bare id 1234567890 → chat id -1001234567890.
        assertEquals(PeerNameColor((1_234_567_890L % 7).toInt()), PeerNameColor.defaultForChatId(-1_001_234_567_890L))
        assertEquals(PeerNameColor(0), PeerNameColor.defaultForChatId(-1_000_000_000_007L))
    }

    @Test
    fun `default for a basic group uses the negated chat id`() {
        assertEquals(PeerNameColor((4_321L % 7).toInt()), PeerNameColor.defaultForChatId(-4_321L))
    }

    @Test
    fun `default for a user is the user id mod 7`() {
        assertEquals(PeerNameColor((777_000_123L % 7).toInt()), PeerNameColor.defaultForUserId(777_000_123L))
        assertEquals(PeerNameColor((9_876_543_210L % 7).toInt()), PeerNameColor.defaultForUserId(9_876_543_210L))
    }

    @Test
    fun `defaults never go negative`() {
        assertEquals(PeerNameColor(Math.floorMod(-3L, 7L).toInt()), PeerNameColor.defaultForUserId(-3L))
        // A positive chat id is a private chat with that user: same rule as the user.
        assertEquals(PeerNameColor(5), PeerNameColor.defaultForChatId(5L))
    }

    @Test
    fun `negative and huge ids resolve through mod 7`() {
        assertEquals(argb(lightTable[Math.floorMod(-1, 7)]), resolve(PeerNameColor(-1), dark = false))
        assertEquals(argb(darkTable[Math.floorMod(Int.MAX_VALUE, 7)]), resolve(PeerNameColor(Int.MAX_VALUE), dark = true))
    }

    @Test
    fun `registry ingests the palette and clears it`() {
        val registry = PeerNamePaletteRegistry()
        registry.ingest(arrayOf(accent(id = 14, builtIn = 0, light = intArrayOf(0x010101), dark = intArrayOf(0x020202))))
        assertEquals(argb(0x010101), resolve(PeerNameColor(14), dark = false, palette = registry.palette.value))
        registry.clear()
        assertSame(PeerNamePalette.Empty, registry.palette.value)
    }
}
