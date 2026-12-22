package dev.lyo.hortay.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The profile header's text keeps WCAG AA contrast on any cover colour. */
class ProfileOnCoverColorTest {

    @Test
    fun `every grey and every mid-tone hue keeps AA contrast`() {
        val covers = (0..255 step 5).map { Color(it, it, it) } + listOf(
            Color(0xFFD99892), Color(0xFFE09C5D), Color(0xFFB288E5), Color(0xFF73BF5C),
            Color(0xFF68B7CD), Color(0xFF6CA8DD), Color(0xFFD67FAA),
        )
        covers.forEach { cover ->
            val ratio = contrastRatio(bestOnCoverColor(cover, cover), cover)
            assertTrue(ratio >= 4.5f, "$cover: $ratio")
        }
    }

    @Test
    fun `dark covers get white and light ones black`() {
        assertEquals(Color.White, bestOnCoverColor(Color(0xFF202040), Color(0xFF301030)))
        assertEquals(Color.Black, bestOnCoverColor(Color(0xFFE0E0FF), Color(0xFFFFE0E0)))
    }

    @Test
    fun `the weaker stop of the gradient decides`() {
        // White clears the dark stop but is nearly invisible on the light one.
        assertEquals(Color.Black, bestOnCoverColor(Color(0xFF606060), Color(0xFFF0F0F0)))
    }

    @Test
    fun `black on white is the maximum ratio`() {
        assertEquals(21f, contrastRatio(Color.Black, Color.White), 0.01f)
    }
}
