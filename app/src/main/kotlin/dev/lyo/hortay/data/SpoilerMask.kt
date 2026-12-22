package dev.lyo.hortay.data

/** Stands for one covered character in a plain-text preview. */
const val SPOILER_MASK = '\u2592'

/**
 * [text] with every character in [ranges] replaced by [SPOILER_MASK]; whitespace stays, so words
 * keep their shape and long covers still wrap. The length never changes, so offsets into [text]
 * hold in the result.
 *
 * For previews that draw plain text and so have no cover to put over a spoiler (headlines, list
 * rows, reply quotes, notifications). Never feed the result to grouping, search or the word filter.
 */
fun maskSpoilers(text: String, ranges: List<IntRange>): String {
    if (ranges.isEmpty()) return text
    val out = StringBuilder(text)
    for (range in ranges) {
        for (i in range.first.coerceAtLeast(0)..range.last.coerceAtMost(text.lastIndex)) {
            if (!text[i].isWhitespace()) out.setCharAt(i, SPOILER_MASK)
        }
    }
    return out.toString()
}

/** The text as a preview may show it: [FormattedText.text] with its spoilers masked. */
val FormattedText.maskedText: String
    get() = maskSpoilers(text, spans.filter { it.style == FormattedText.Style.Spoiler }.map { it.start until it.end })
