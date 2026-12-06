package dev.lyo.hortay.ui.settings

import androidx.compose.ui.graphics.Color
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

/** The Profile hub's category tile colours ([SettingsHue]) and its channel count. */
class SettingsHueTest {

    private val brandLight = Color(0xFF4F4FA3)
    private val brandDark = Color(0xFFC2C1FF)

    private fun contrast(a: Color, b: Color): Float {
        val la = relativeLuminance(a) + 0.05f
        val lb = relativeLuminance(b) + 0.05f
        return maxOf(la, lb) / minOf(la, lb)
    }

    @Test
    fun `every tile icon clears 4,5 to 1 on its container, light and dark, brand and dynamic primaries`() {
        val primaries = listOf(brandLight, brandDark, Color(0xFF3B6939), Color(0xFF9C4146), Color(0xFF006A6A))
        for (primary in primaries) for (dark in listOf(false, true)) for (hue in SettingsHue.entries) {
            val c = settingsTileColors(hue, primary, dark)
            val ratio = contrast(c.content, c.container)
            assertTrue(ratio >= 4.5f, "$hue dark=$dark primary=$primary: $ratio")
        }
    }

    @Test
    fun `harmonising rotates toward primary by at most the cap`() {
        for (hue in SettingsHue.entries) {
            val out = harmonizedHue(hue.seedHueDegrees, brandLight)
            val moved = shortestArc(hue.seedHueDegrees, out)
            assertTrue(abs(moved) <= MAX_HARMONIZE_DEGREES + 0.01f, "$hue moved $moved")
            val primaryHue = Math.toDegrees(
                kotlin.math.atan2(toOklab(brandLight).third, toOklab(brandLight).second).toDouble(),
            ).toFloat()
            // Never moves away from primary.
            assertTrue(
                abs(shortestArc(out, primaryHue)) <= abs(shortestArc(hue.seedHueDegrees, primaryHue)) + 0.01f,
                "$hue moved away",
            )
        }
    }

    @Test
    fun `a grey primary leaves the seeds alone`() {
        assertEquals(123f, harmonizedHue(123f, Color(0xFF777777)), 0.001f)
    }

    @Test
    fun `tile hues stay distinct after harmonising toward the brand primary`() {
        val hues = SettingsHue.entries.filter { it != SettingsHue.Slate }
            .map { harmonizedHue(it.seedHueDegrees, brandLight) }
        for (i in hues.indices) for (j in i + 1 until hues.size) {
            assertTrue(abs(shortestArc(hues[i], hues[j])) >= 12f, "${hues[i]} vs ${hues[j]}")
        }
    }

    @Test
    fun `channel count is joined channels in the pool plus followed ones, each once`() {
        val count = profileChannelCount(
            postChatIds = listOf(1L, 1L, 2L, 3L, 4L),
            joined = setOf(1L, 2L, 9L),
            followed = setOf(4L, 5L),
        )
        // 1, 2 joined with posts; 3 only met (Other); 4 followed with posts; 5 followed, post-less;
        // 9 joined without a post in the pool isn't a Channels-tab row.
        assertEquals(4, count)
    }
}
