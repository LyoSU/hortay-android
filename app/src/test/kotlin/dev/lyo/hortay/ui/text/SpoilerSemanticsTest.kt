package dev.lyo.hortay.ui.text

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

/** Covered spoilers are never part of what accessibility services read. */
class SpoilerSemanticsTest {

    private fun group(id: Int, vararg ranges: IntRange) = SpoilerGroupInfo(id, 0, ranges.toList())

    @Test
    fun `covered words are replaced and the rest is kept`() {
        val spoken = redactSpoilers(AnnotatedString("The killer is Bob!"), listOf(group(0, 14..16)), "hidden text") {}
        assertEquals("The killer is hidden text!", spoken.text)
    }

    @Test
    fun `one cover split into several ranges is announced once`() {
        val spoken = redactSpoilers(AnnotatedString("a secret b"), listOf(group(0, 2..4, 5..7)), "[x]") {}
        assertEquals("a [x] b", spoken.text)
    }

    @Test
    fun `groups in any order and nested groups leak nothing`() {
        val text = AnnotatedString("one two three four")
        val spoken = redactSpoilers(text, listOf(group(1, 14..17), group(2, 4..12), group(3, 8..12)), "[x]") {}
        assertEquals("one [x] [x]", spoken.text)
    }

    @Test
    fun `a text that is all spoiler leaves only the label`() {
        val spoken = redactSpoilers(AnnotatedString("secret"), listOf(group(0, 0..5)), "[x]") {}
        assertEquals("[x]", spoken.text)
        assertFalse("secret" in spoken.text)
    }

    @Test
    fun `activating the label reveals`() {
        var reveals = 0
        val spoken = redactSpoilers(AnnotatedString("a secret"), listOf(group(0, 2..7)), "[x]") { reveals++ }
        val link = spoken.getLinkAnnotations(0, spoken.length).single()
        assertEquals("[x]", spoken.text.substring(link.start, link.end))
        link.item.linkInteractionListener?.onClick(link.item as LinkAnnotation.Clickable)
        assertEquals(1, reveals)
    }
}
