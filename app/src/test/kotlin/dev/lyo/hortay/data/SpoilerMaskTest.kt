package dev.lyo.hortay.data

import dev.lyo.hortay.data.rich.RichBlock
import dev.lyo.hortay.data.rich.RichDocument
import dev.lyo.hortay.data.rich.RichInline
import dev.lyo.hortay.data.rich.RichPlainText
import dev.lyo.hortay.data.web.WebTextRenderer
import kotlinx.collections.immutable.persistentListOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SpoilerMaskTest {

    private fun spoiler(text: String, hidden: String): FormattedText {
        val start = text.indexOf(hidden)
        return FormattedText(text, listOf(FormattedText.Span(start, start + hidden.length, FormattedText.Style.Spoiler)))
    }

    @Test fun `covered letters are masked, spaces and the rest stay`() {
        assertEquals("The killer is ▒▒▒ ▒▒▒▒▒!", spoiler("The killer is Bob Smith!", "Bob Smith").maskedText)
    }

    @Test fun `other styles are not masked`() {
        val bold = FormattedText("Bold", listOf(FormattedText.Span(0, 4, FormattedText.Style.Bold)))
        assertEquals("Bold", bold.maskedText)
    }

    @Test fun `out-of-range and overlapping ranges are safe and keep the length`() {
        assertEquals("a▒▒▒", maskSpoilers("abcd", listOf(1 until 3, 2 until 99)))
        assertEquals("", maskSpoilers("", listOf(0 until 5)))
        assertEquals("ab", maskSpoilers("ab", listOf(5 until 9)))
    }

    @Test fun `captionPlain keeps the words that captionMasked hides`() {
        val post = PostContent.Text(spoiler("It was Bob", "Bob"))
        assertEquals("It was Bob", post.captionPlain)
        assertEquals("It was ▒▒▒", post.captionMasked)
    }

    @Test fun `rich message spoilers are masked and a document without any reports none`() {
        val hidden = RichInline.Sequence(
            persistentListOf(RichInline.Plain("It was "), RichInline.Spoiler(RichInline.Bold(RichInline.Plain("Bob")))),
        )
        assertEquals("It was ▒▒▒", RichPlainText.masked(hidden))
        assertEquals("It was Bob", RichPlainText.of(hidden))
        val plain = RichDocument(persistentListOf(RichBlock.Paragraph(RichInline.Plain("Open"))), isRtl = false, isFull = true)
        assertNull(RichPlainText.maskedOrNull(plain))
    }

    @Test fun `guest markup is masked for previews only`() {
        val html = "It was <tg-spoiler><b>Bob</b> Smith</tg-spoiler><br>End"
        assertEquals("It was ▒▒▒ ▒▒▒▒▒ End", WebTextRenderer.toPreviewText(html))
        assertEquals("It was Bob Smith End", WebTextRenderer.toPlainText(html))
    }
}
