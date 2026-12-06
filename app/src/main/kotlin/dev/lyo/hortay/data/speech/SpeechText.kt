package dev.lyo.hortay.data.speech

import androidx.compose.runtime.Immutable

/** Identity of a post for speech and language look-ups: the chat and the message id. */
@Immutable
data class SpeechKey(val chatId: Long, val messageId: Long)

/**
 * Turns a post's plain text into what a text-to-speech engine should read, and cuts it into
 * utterances. Pure functions, no Android types — unit-testable on the JVM.
 *
 * What goes: links (an engine spells a URL out character by character), emoji and pictographs
 * (engines read their names — "fire, fire, fire"), arrows and geometric bullets, and lines
 * left without a single letter or digit (separators like `— — —` or `• • •`). Keycap emoji
 * keep their digit (`1️⃣` → `1`). Line breaks stay: engines pause on them.
 */
object SpeechText {

    /** Utterance size aimed at: short enough for a meaningful "part i of n", long enough to flow. */
    const val TARGET_UTTERANCE_CHARS = 400

    private val LINK = Regex("""(?i)\b(?:https?://|www\.|t\.me/)\S+""")
    private val SPACES = Regex("""[ \t  -​  　]+""")
    private val SENTENCE_END = Regex("""(?<=[.!?…;:])["'»”)\]]*\s+""")

    /** The speakable text of [raw]; blank when nothing is left to read. */
    fun clean(raw: String): String {
        if (raw.isBlank()) return ""
        val noLinks = LINK.replace(raw, " ")
        val stripped = StringBuilder(noLinks.length)
        var i = 0
        while (i < noLinks.length) {
            val cp = noLinks.codePointAt(i)
            if (isEmojiNoise(cp)) stripped.append(' ') else stripped.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return stripped.lineSequence()
            .map { it.replace(SPACES, " ").trim() }
            .filter { line -> line.any { it.isLetterOrDigit() } }
            .joinToString("\n")
    }

    /** Whether [raw] has anything left to read once cleaned. */
    fun hasSpeakableText(raw: String): Boolean = clean(raw).isNotEmpty()

    /**
     * Cut already-[clean]ed [text] into utterances of about [target] characters, never more
     * than [hardMax] (the engine's `getMaxSpeechInputLength`). Paragraphs and sentences are
     * kept whole where they fit; a run longer than [hardMax] breaks at the last space before
     * it, or mid-word as a last resort.
     */
    fun chunks(text: String, target: Int = TARGET_UTTERANCE_CHARS, hardMax: Int): List<String> {
        val max = hardMax.coerceAtLeast(1)
        val aim = target.coerceIn(1, max)
        val pieces = ArrayList<String>()
        text.lineSequence().filter { it.isNotBlank() }.forEach { paragraph ->
            if (paragraph.length <= aim) {
                pieces += paragraph
            } else {
                paragraph.split(SENTENCE_END).filter { it.isNotBlank() }.forEach { sentence ->
                    pieces += splitHard(sentence.trim(), max)
                }
            }
        }
        val out = ArrayList<String>()
        val current = StringBuilder()
        for (piece in pieces) {
            if (current.isNotEmpty() && current.length + 1 + piece.length > aim) {
                out += current.toString()
                current.setLength(0)
            }
            if (current.isNotEmpty()) current.append('\n')
            current.append(piece)
        }
        if (current.isNotEmpty()) out += current.toString()
        // A piece over [aim] but within [max] is kept whole; packing never makes one larger
        // than [max], since two pieces only join while the sum stays within [aim].
        return out
    }

    private fun splitHard(sentence: String, max: Int): List<String> {
        if (sentence.length <= max) return listOf(sentence)
        val out = ArrayList<String>()
        var rest = sentence
        while (rest.length > max) {
            val cut = rest.lastIndexOf(' ', startIndex = max).takeIf { it > 0 } ?: max
            out += rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out += rest
        return out
    }

    private fun isEmojiNoise(cp: Int): Boolean =
        cp in 0x1F000..0x1FAFF || // pictographs, emoticons, transport, flags, skin tones
            cp in 0x2600..0x27BF || // misc symbols, dingbats
            cp in 0x2B00..0x2BFF || // stars, arrows
            cp in 0x2190..0x21FF || // arrows
            cp in 0x2300..0x23FF || // misc technical (⌚ ⏰ ⏩)
            cp in 0x25A0..0x25FF || // geometric shapes (▪ ▶ ◀)
            cp in 0xE0000..0xE007F || // tag characters (subdivision flags)
            cp == 0xFE0F || cp == 0xFE0E || // variation selectors
            cp == 0x200D || // zero-width joiner
            cp == 0x20E3 || // combining keycap
            cp == 0x3030 || cp == 0x303D || cp == 0x3297 || cp == 0x3299
}
