package dev.lyo.hortay.ui.stories

/**
 * What a later post of a story adds, in its own whole sentences — the story screen's
 * "What other channels added" cards. The old screen showed a two-line snippet cut with "…",
 * which ended exactly where the new detail started; a reader had to open every post to learn
 * what it brought. Here the post's sentences are kept whole and only the ones the earlier
 * posts (the lead post and every post published before it) didn't already say are shown.
 *
 * Pure and offline: plain text in, sentences out. "Said already" is judged on word stems, so
 * the same fact in another inflection ("загинули" / "загиблих") still counts as said; a
 * figure the earlier posts never gave counts as new on its own.
 */

private val SENTENCE_END = Regex("""(?<=[.!?…])\s+""")
private val WORD = Regex("""[\p{L}\p{N}]+(?:[.,]\d+)?""")
private val LINK = Regex("""(?i)\b(?:https?://|www\.|t\.me/)\S+""")

/** A sentence needs this many letters to be worth showing on its own. */
private const val MIN_LETTERS = 12

/** A word shorter than this is a function word in most of the app's languages. */
private const val MIN_WORD_LENGTH = 3

/** Word stems are cut to this many letters: a cheap, language-free stand-in for stemming. */
private const val STEM_LENGTH = 5

/** At least this share of a sentence's stems must be new for it to count as new. */
private const val NOVEL_SHARE = 0.5

/** …and at least this many of them (a new figure alone also does). */
private const val NOVEL_MIN_STEMS = 2

/** Default cap on the sentences one card shows. */
internal const val STORY_NOVEL_MAX_SENTENCES = 3

/**
 * [text]'s sentences in order: split at line breaks and at sentence ends, links dropped,
 * hashtag / @mention lines and fragments with fewer than [MIN_LETTERS] letters left out —
 * unless they carry a figure: "Ще понад $177 тис." has ten letters and is the whole update.
 *
 * A period after a short lower-case word followed by a lower-case word or a digit is an
 * abbreviation, not a sentence end ("5 млн. грн", "тис. доларів"): by shape, no list of
 * abbreviations. Before (Dec 2026) both cut the figure out of a story card's added text.
 */
internal fun storySentences(text: String): List<String> =
    text.lineSequence()
        .map { LINK.replace(it, "").trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("@") }
        .flatMap { line -> splitSentences(line).asSequence() }
        .map { it.trim().trimEnd(':', ';', ',', '—', '-').trim() }
        .filter { s ->
            val letters = s.count { it.isLetter() }
            letters >= MIN_LETTERS || letters >= MIN_WORD_LENGTH && s.any { it.isDigit() }
        }
        .toList()

/** [line] cut at [SENTENCE_END], except after an abbreviation ([isAbbreviationBreak]). */
private fun splitSentences(line: String): List<String> {
    val out = ArrayList<String>()
    var start = 0
    for (m in SENTENCE_END.findAll(line)) {
        if (isAbbreviationBreak(line, m.range.first, m.range.last + 1)) continue
        out += line.substring(start, m.range.first)
        start = m.range.last + 1
    }
    out += line.substring(start)
    return out
}

/**
 * Is the break between [end] (just after the mark) and [next] (the next sentence's start) an
 * abbreviation's period: a `.` closing a lower-case word of at most [ABBREVIATION_MAX_LETTERS]
 * letters, and the text going on in lower case or with a digit?
 */
private fun isAbbreviationBreak(line: String, end: Int, next: Int): Boolean {
    if (end == 0 || line[end - 1] != '.' || next >= line.length) return false
    var i = end - 2
    while (i >= 0 && line[i].isLetter()) i--
    val word = line.substring(i + 1, end - 1)
    if (word.isEmpty() || word.length > ABBREVIATION_MAX_LETTERS || !word.all { it.isLowerCase() }) return false
    val c = line[next]
    return c.isLowerCase() || c.isDigit()
}

/** Longest word read as an abbreviation before a period ([isAbbreviationBreak]): "тис", "млн", "грн". */
private const val ABBREVIATION_MAX_LETTERS = 4

/** The stems of [text] that carry meaning: lower-cased words of 3+ characters cut to 5, and every figure. */
internal fun storyStems(text: String): Set<String> {
    val out = HashSet<String>()
    for (m in WORD.findAll(text)) {
        val word = m.value.lowercase()
        if (word.any { it.isDigit() }) {
            out += word.replace(',', '.')
        } else if (word.length >= MIN_WORD_LENGTH) {
            out += word.take(STEM_LENGTH)
        }
    }
    return out
}

/**
 * The sentences of [text] that say something [earlier] didn't: at least half of a sentence's
 * stems — and two or more of them — unseen in [earlier], or a figure unseen there. At most
 * [maxSentences], in the post's own order. Empty when the post only repeats.
 */
internal fun storyNovelSentences(
    text: String,
    earlier: List<String>,
    maxSentences: Int = STORY_NOVEL_MAX_SENTENCES,
): List<String> {
    val seen = HashSet<String>()
    earlier.forEach { seen += storyStems(it) }
    return storySentences(text)
        .filter { sentence ->
            val stems = storyStems(sentence)
            if (stems.isEmpty()) return@filter false
            val fresh = stems.filterNot { it in seen }
            val newFigure = fresh.any { stem -> stem.any { it.isDigit() } }
            newFigure || fresh.size >= NOVEL_MIN_STEMS && fresh.size >= stems.size * NOVEL_SHARE
        }
        .distinct()
        .take(maxSentences)
}

/** [text]'s first whole sentence worth showing, else its first non-empty line; null for no text. */
internal fun storyFirstSentence(text: String): String? =
    storySentences(text).firstOrNull()
        ?: text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }

/**
 * What a card shows for a post: its new sentences ([storyNovelSentences]) joined with a
 * space, else its first sentence ([storyFirstSentence]); null when the post has no text.
 */
internal fun storyAddedText(text: String, earlier: List<String>): String? =
    storyNovelSentences(text, earlier).takeIf { it.isNotEmpty() }?.joinToString(" ")
        ?: storyFirstSentence(text)
