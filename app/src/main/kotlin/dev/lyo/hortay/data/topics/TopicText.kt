package dev.lyo.hortay.data.topics

import java.text.Normalizer
import java.util.Locale

/**
 * Text normalisation and word splitting shared by [TopicLexicon] terms and channel text, so
 * the two always meet in the same form: lower case, accents and other combining marks
 * dropped (é → e, ş → s, й → и, ї → і — applied to both sides, so it never confuses a match),
 * ё → е, ł → l, ß → ss, ı → i, apostrophes and zero-width joiners removed (кар'єра → карєра,
 * Persian half-spaces), Arabic letter variants folded (ي/ى → ی, ك → ک, ة → ه, أ/إ/آ → ا).
 */
internal object TopicText {

    private val links = Regex("""(?i)\b(?:https?://|www\.|t\.me/|telegram\.me/)\S+""")
    private val mentions = Regex("""(?<![\p{L}\p{N}_])@[A-Za-z0-9_]{3,}""")
    private val combining = Regex("""[\p{Mn}\p{Me}\p{Cf}]+""")
    private val apostrophes = Regex("""['’ʼ`´]""")

    fun normalize(text: String): String {
        val folded = text
            .replace('İ', 'i')
            .lowercase(Locale.ROOT)
            .replace(apostrophes, "")
        return Normalizer.normalize(folded, Normalizer.Form.NFD)
            .replace(combining, "")
            .map(::foldChar)
            .joinToString("")
            .replace("ß", "ss")
    }

    private fun foldChar(c: Char): Char = when (c) {
        'ё' -> 'е'
        'ł' -> 'l'
        'ı' -> 'i'
        'ي', 'ى' -> 'ی'
        'ك' -> 'ک'
        'ة' -> 'ه'
        'أ', 'إ', 'آ' -> 'ا'
        else -> c
    }

    /**
     * The words of [text] in normalised form: links and @mentions dropped first, hashtags
     * kept as words. An Arabic-script word with the article "ال" also yields its bare form.
     */
    fun words(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val cleaned = mentions.replace(links.replace(text, " "), " ")
        val out = ArrayList<String>()
        val sb = StringBuilder()
        fun flush() {
            if (sb.length >= MIN_WORD) {
                val w = sb.toString()
                out += w
                if (w.length > ARTICLE_MIN && w.startsWith("ال")) out += w.substring(2)
            }
            sb.setLength(0)
        }
        for (c in normalize(cleaned)) {
            if (c.isLetterOrDigit()) sb.append(c) else flush()
        }
        flush()
        return out
    }

    /** Words of a @username: split on `_`, digits and camelCase ("KyivPost_official" → kyiv, post, official). */
    fun usernameWords(username: String): List<String> =
        username
            .replace(Regex("([a-z])([A-Z])"), "$1 $2")
            .split('_', ' ', '-')
            .flatMap { part -> part.split(Regex("[0-9]+")) }
            .map { normalize(it) }
            .filter { it.length >= MIN_WORD }

    private const val MIN_WORD = 2
    private const val ARTICLE_MIN = 4
}
