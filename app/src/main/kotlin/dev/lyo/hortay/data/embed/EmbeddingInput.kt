package dev.lyo.hortay.data.embed

/**
 * What the embedder reads of a post: the text without what tells nothing about the story and
 * only costs tokens — links (`https://…`, `t.me/…`, `www.…`), @mentions, #hashtags and runs of
 * emoji or pictographs — with whitespace collapsed. Channel footers are already gone
 * ([SmartSimilarity.embeddingTexts]); this catches the link and tag tails inside the lead.
 * With a [EmbeddingModel.maxTokens] cap of 128 every token spent on a URL is one less word of
 * the story.
 *
 * The cache still keys on the uncleaned text (its hash), so a change here must bump [VERSION]:
 * it is part of [EmbeddingModel.vectorSignature], and kept vectors from the old cleaning are
 * dropped instead of compared with new ones. Pure.
 */
internal object EmbeddingInput {
    const val VERSION = 1

    private val link = Regex("""(?i)\b(?:https?://|www\.|t\.me/|telegram\.me/)\S+""")
    private val mention = Regex("""(?<![\p{L}\p{N}_])@[A-Za-z0-9_]{3,}""")
    private val hashtag = Regex("""(?<![\p{L}\p{N}_])#[\p{L}\p{N}_]+""")
    private val spaces = Regex("""[ \t ]+""")
    private val blankLines = Regex("""\s*\n\s*""")

    fun clean(text: String): String {
        var s = link.replace(text, " ")
        s = mention.replace(s, " ")
        s = hashtag.replace(s, " ")
        s = stripPictographs(s)
        s = spaces.replace(s, " ")
        s = blankLines.replace(s, "\n")
        return s.trim()
    }

    /** Drops emoji, pictographs, their modifiers and joiners; letters, digits and punctuation stay. */
    private fun stripPictographs(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        var droppedLast = false
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val n = Character.charCount(cp)
            if (isPictograph(cp)) {
                if (!droppedLast) out.append(' ')
                droppedLast = true
            } else {
                out.appendCodePoint(cp)
                droppedLast = false
            }
            i += n
        }
        return out.toString()
    }

    private fun isPictograph(cp: Int): Boolean = when {
        cp in 0x1F000..0x1FAFF -> true // emoji, symbols & pictographs, flags, extended-A
        cp in 0x2600..0x27BF -> true // misc symbols, dingbats
        cp in 0x2B00..0x2BFF -> true // arrows & stars used as bullets
        cp in 0xFE00..0xFE0F -> true // variation selectors
        cp == 0x200D || cp == 0x20E3 -> true // zero-width joiner, keycap
        cp in 0xE0020..0xE007F -> true // tag characters (subdivision flags)
        else -> false
    }
}
