package dev.lyo.hortay.data

import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LetterAvatarTest {

    private fun argb(rgb: Int) = 0xFF000000.toInt() or rgb

    private val lightPairs = listOf(
        0xFF845E to 0xD45246, // red
        0xFEBB5B to 0xF68136, // orange
        0xB694F9 to 0x6C61DF, // violet
        0x9AD164 to 0x46BA43, // green
        0x5BCBE3 to 0x359AD4, // cyan
        0x5CAFFA to 0x408ACF, // blue
        0xFF8AAC to 0xD95574, // pink
    )

    private val darkPairs = lightPairs.toMutableList().apply {
        this[0] = 0xE86C6A to 0xE14747
        this[1] = 0xF2BC64 to 0xE58943
    }

    @Test
    fun `light gradients are Telegram's seven pairs, top to bottom`() {
        for (i in 0..6) {
            val (top, bottom) = lightPairs[i]
            assertEquals(LetterAvatarColors(argb(top), argb(bottom)), letterAvatarColors(i, dark = false), "index $i")
        }
    }

    @Test
    fun `dark theme overrides red and orange only`() {
        for (i in 0..6) {
            val (top, bottom) = darkPairs[i]
            assertEquals(LetterAvatarColors(argb(top), argb(bottom)), letterAvatarColors(i, dark = true), "index $i")
        }
        for (i in 2..6) {
            assertEquals(letterAvatarColors(i, dark = false), letterAvatarColors(i, dark = true), "index $i")
        }
    }

    @Test
    fun `built-in accent ids are the index`() {
        for (id in 0..6) {
            assertEquals(id, letterAvatarColorIndex(PeerNameColor(id), PeerNamePalette.Empty, peerId = 12345L, name = "X"))
        }
    }

    @Test
    fun `server accent id takes the palette entry's built-in id`() {
        val palette = PeerNamePalette.from(
            arrayOf(TdApi.AccentColor(9, 4, intArrayOf(0x111111), intArrayOf(0x222222), 0)),
        )
        assertEquals(4, letterAvatarColorIndex(PeerNameColor(9), palette, peerId = null, name = "X"))
    }

    @Test
    fun `server accent id missing from the palette falls back to id mod 7`() {
        assertEquals(12 % 7, letterAvatarColorIndex(PeerNameColor(12), PeerNamePalette.Empty, peerId = null, name = "X"))
        assertEquals(20 % 7, letterAvatarColorIndex(PeerNameColor(20), palette = null, peerId = null, name = "X"))
    }

    @Test
    fun `a collectible colour does not change the avatar`() {
        val gift = PeerNameColor(accentColorId = 3, giftLightRgb = 0x123456, giftDarkRgb = 0x654321)
        assertEquals(3, letterAvatarColorIndex(gift, PeerNamePalette.Empty, peerId = null, name = "X"))
    }

    @Test
    fun `without a colour the bare peer id mod 7 decides`() {
        // User id: as is.
        assertEquals(Math.floorMod(777_000L, 7L).toInt(), letterAvatarColorIndex(null, null, peerId = 777_000L, name = "X"))
        // Channel chat id -100<id>: the bare channel id.
        val bare = 1_006_503_122L
        assertEquals((bare % 7).toInt(), letterAvatarColorIndex(null, null, peerId = -1_000_000_000_000L - bare, name = "X"))
        // Basic group chat id -<id>.
        assertEquals((4_000_001L % 7).toInt(), letterAvatarColorIndex(null, null, peerId = -4_000_001L, name = "X"))
    }

    @Test
    fun `a colour wins over the peer id`() {
        assertEquals(6, letterAvatarColorIndex(PeerNameColor(6), null, peerId = 7L, name = "X"))
    }

    @Test
    fun `without colour or id the name picks a stable index`() {
        val a = letterAvatarColorIndex(null, null, peerId = null, name = "Hortay")
        assertEquals(a, letterAvatarColorIndex(null, null, peerId = null, name = "Hortay"))
        assertEquals(Math.floorMod("Hortay".hashCode(), 7), a)
    }

    @Test
    fun `channel id default is the bare id mod 7`() {
        assertEquals(PeerNameColor((1_006_503_122L % 7).toInt()), PeerNameColor.defaultForChannelId(1_006_503_122L))
        assertEquals(
            PeerNameColor.defaultForChatId(-1_000_000_000_000L - 1_124_038_902L),
            PeerNameColor.defaultForChannelId(1_124_038_902L),
        )
    }

    @Test
    fun `single word gives one letter`() {
        assertEquals("T", letterAvatarInitials("telegram"))
    }

    @Test
    fun `several words give the first and the last word's letters`() {
        assertEquals("PD", letterAvatarInitials("pavel durov"))
        assertEquals("HN", letterAvatarInitials("  Hortay App   news "))
        assertEquals("ТН", letterAvatarInitials("Телеграм новини"))
    }

    @Test
    fun `max letters caps the count`() {
        assertEquals("P", letterAvatarInitials("Pavel Durov", maxLetters = 1))
        assertEquals("", letterAvatarInitials("Pavel Durov", maxLetters = 0))
    }

    @Test
    fun `a leading emoji stays whole`() {
        val emoji = "😀" // 😀, a surrogate pair
        assertEquals(emoji + "S", letterAvatarInitials("$emoji Smile"))
        assertEquals(emoji, letterAvatarInitials("${emoji}news"))
    }

    @Test
    fun `a combining mark stays with its letter`() {
        assertEquals("É", letterAvatarInitials("école"))
    }

    @Test
    fun `blank names give no letters`() {
        assertEquals("", letterAvatarInitials(""))
        assertEquals("", letterAvatarInitials("   "))
    }
}
