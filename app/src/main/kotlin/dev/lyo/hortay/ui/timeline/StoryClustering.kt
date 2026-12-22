package dev.lyo.hortay.ui.timeline

import androidx.compose.runtime.Immutable
import dev.lyo.hortay.data.embed.QuantizedVector
import dev.lyo.hortay.data.embed.SmartSimilarity
import dev.lyo.hortay.data.stories.STORY_POOL_HORIZON_MS
import dev.lyo.hortay.data.stories.STORY_ROUNDUP_ITEM_MIN_WORDS
import dev.lyo.hortay.data.stories.STORY_ROUNDUP_MIN_ITEMS
import dev.lyo.hortay.data.stories.StoryTermHistory
import dev.lyo.hortay.data.stories.attachToStories
import dev.lyo.hortay.data.stories.groupStoryGraph
import dev.lyo.hortay.data.stories.storyIsRoundup
import java.text.Normalizer
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * One post as [StoryClusterer] sees it: identity, channel, time and plain text. No TDLib or
 * Compose types, so the clustering is unit-testable on its own.
 *
 * @property key the feed row key ([feedKey]); the output is keyed by it.
 * @property version changes whenever [text] may have changed (the edit date), so the token
 *   cache re-tokenises an edited post instead of serving its old words.
 */
internal data class StoryPost(
    val key: String,
    val chatId: Long,
    val date: Long,
    val text: String,
    val version: Long = 0L,
)

/** Another channel's post about the same story. */
@Immutable
data class StoryPeer(val key: String, val chatId: Long)

/** Posts further apart than this never link, and a post never lists a peer outside it. */
internal const val STORY_WINDOW_MS = 24L * 60 * 60 * 1000

/**
 * Weighted-Jaccard similarity two posts need to link.
 *
 * Was 0.18, the measured reference value. Re-measured in Dec 2026 on a real dump of 80 posts
 * from Ukrainian and Russian news channels, 33 of them hand-labelled into 6 stories: 0.18 /
 * 12.0 (with [normalizeStorySpelling]) found 6 of the 33 with no wrong link; 0.08 / 6.0 found
 * 21 of 33, still with no wrong link. Embedding models (EmbeddingGemma, e5) added nothing on
 * top of that on this sample. 0.08 sits near a cliff: 0.06 produced 17 wrong links on the
 * same sample, so don't lower it further. Re-wordings by different channels share a small
 * part of their total weight, which is why the ratio has to be low; what keeps a low ratio
 * safe is the absolute floor [STORY_MIN_SHARED_WEIGHT], not this value.
 */
internal const val STORY_SIMILARITY_THRESHOLD = 0.08

/**
 * Minimum summed IDF weight of the rare tokens two posts share. Keeps two short posts that
 * happen to share a couple of rare words (a place name and a number) from linking on a high
 * ratio over a tiny vocabulary.
 *
 * Was 12.0, the reference value; 6.0 since the Dec 2026 measurement (see
 * [STORY_SIMILARITY_THRESHOLD]: 6 → 21 of 33 story posts found, 0 wrong links). With the
 * similarity ratio as low as 0.08 this floor is the guard that matters: two or three
 * genuinely rare shared words, not one place name riding on a long post.
 */
internal const val STORY_MIN_SHARED_WEIGHT = 6.0

/**
 * Part of [STORY_MIN_SHARED_WEIGHT] that must come from EVIDENCE words — shared rare words
 * that are not routine vocabulary of the pool ([StoryClusterer] `isGeneric`): about one rare
 * place, name or figure. Two reports of different strikes written from the same template
 * ("внаслідок атаки загинула людина, ще одна поранена, пошкоджено будинки") clear the plain
 * weight floor on those words alone. Measured on the 80-post dump: 2.0 keeps all 21 story
 * posts words alone found; 2.5 lost one.
 */
internal const val STORY_MIN_EVIDENCE_WEIGHT = 2.0

/**
 * Containment a pair needs to link when [STORY_SIMILARITY_THRESHOLD] fails: the shared rare
 * weight over the SMALLER post's weight (divided by the digest's time penalty, like the
 * similarity), i.e. how much of the short post the long one repeats.
 *
 * Weighted Jaccard divides by both posts' weight, so a short report against a long one that
 * contains it cannot reach 0.08: on the Dec 2026 device pool (964 posts) the "бронювання з 15
 * грудня" reports weighed 41 against 371–419, shared 13.4–13.8, and scored 0.031–0.033; the
 * story stayed split into two 2-channel halves. With this path (and [STORY_BURST_WINDOW_MS] at
 * 12 h) it is one 4-channel story on both replayed pools. Words only — the model still only
 * proposes ([StoryClusterer] `modelLinks`).
 */
internal const val STORY_CONTAINMENT_THRESHOLD = 0.30

/**
 * Shared rare weight a containment link needs ([STORY_CONTAINMENT_THRESHOLD]) — twice the
 * Jaccard path's [STORY_MIN_SHARED_WEIGHT]. Measured on the same pool: every wrong pair the
 * containment ratio let through shared at most 9.6 (an unrelated meme and a store post 8.8,
 * two air-alert posts 8.0, two St Nicholas greetings 9.5), every right one at least 13.4.
 */
internal const val STORY_CONTAINMENT_MIN_SHARED_WEIGHT = 12.0

/**
 * Distinct evidence words (not routine, `isGeneric`) a containment link needs on top of
 * [STORY_MIN_EVIDENCE_WEIGHT]: a long post contains many words, so one rare word it happens to
 * repeat from a short post is no proof of one event.
 */
internal const val STORY_CONTAINMENT_MIN_EVIDENCE_WORDS = 2

/**
 * Distinct evidence units ([STORY_UNIT_COOCCURRENCE]: a name of several words is one) a word
 * link must share, on top of [STORY_MIN_EVIDENCE_WEIGHT]. One rare name is no proof of one
 * event: on the dec07 device dump (Dec 2026) a stream of "The Legend of Zelda: Ocarina of
 * Time" joined the Game Awards vote, Marathon concept art the Marathon trailer, and a tennis
 * match of the British prime minister the Storm Shadow delivery he announced, each on one name.
 */
internal const val STORY_MIN_EVIDENCE_UNITS = 2

/**
 * Share of the posts carrying the rarer of two tokens that must carry them side by side for
 * the two to be one evidence unit ([StoryClusterer] `evidenceUnitsOf`): "near always together"
 * — a name, not two words that happen to meet. Judged on the pass, so it needs no list of
 * names. 0.8, not 0.9: one post in five may spell the name short ("Ocarina of Time").
 */
internal const val STORY_UNIT_COOCCURRENCE = 0.8

/**
 * Most times as common as the rarer token the other token of a unit may be
 * ([STORY_UNIT_COOCCURRENCE]): "Game" (32 posts) with "Awards" (22) is one name, "пройдёт" with
 * "BlizzCon" (5) is a verb that happened to follow it.
 */
internal const val STORY_UNIT_DF_RATIO = 2.0

/**
 * Fewest posts in which two words must stand side by side before they count as one name
 * ([STORY_UNIT_COOCCURRENCE]). Two posts are not enough: a rewrite or a reprint of one report
 * keeps whole phrases ("Зеленський і генсек НАТО … 155 систем"), and folding them made the
 * phrase one unit, so the third channel's report sharing "NATO", "Zelensky" and "155" counted
 * as one piece of evidence.
 */
internal const val STORY_UNIT_MIN_POSTS = 3

/**
 * Weighted Jaccard (after the time penalty) at which two posts that share only ONE evidence
 * unit still link ([STORY_MIN_EVIDENCE_UNITS]): both in the same script, both with at least
 * [STORY_MIN_TOKENS] tokens — two re-wordings of one short report around one name
 * ("Нова пошта" going to China, "BlizzCon … 2028", the end of "критичність").
 *
 * Measured on the dec07 dump: of the same-script pairs with one shared unit, every pair at
 * or above 0.18 (24) was one event; the first wrong one, a Zelda stream against The Game
 * Awards' finalists, scored 0.171. Cross-script pairs are left out — their similarity counts
 * only the words the other post could share (`Prepared.comparableWeight`), and with one shared
 * name an English post against a Russian one scored up to 0.99.
 */
internal const val STORY_ONE_UNIT_SIMILARITY = 0.18

/**
 * Most tokens one evidence unit may hold. A longer run of words always seen together is a
 * passage several channels copied (each a reprint of one post) — folding it into one unit
 * would leave the copies without the two units a link needs. Titles of games, films and
 * offices run to five or six words.
 */
internal const val STORY_UNIT_MAX_TOKENS = 6

/**
 * Fewest tokens a post's lead ([StoryClusterer] `LineTokens.lead`) reads before it stops at a
 * sentence end: a three-word lead-in ("Кєк.", "Ого! Нарешті") is not what the post is about.
 */
internal const val STORY_LEAD_MIN_TOKENS = 3

private val LEAD_SENTENCE = Regex("""(?<=[.!?…])\s+""")

/**
 * Posts with fewer distinct tokens than this (after footer stripping) take no part at all.
 * "Air raid alert in Kyiv region" style one-liners are recurring templates: they share all
 * of their few words with every other alert, and would glue unrelated stories together
 * through the single-link pass. Six tokens is roughly one full sentence of news text.
 */
internal const val STORY_MIN_TOKENS = 6

/**
 * Fewest distinct channels (the post's own included) that make a story, each with text of
 * its own: forwards never reach the clusterer ([storyInputOf]).
 */
internal const val STORY_MIN_CHATS = 3

/** Bound on [StoryClusterer]'s per-post token cache. */
internal const val STORY_TOKEN_CACHE_SIZE = 4096

/**
 * A token is "rare" (an indexing key) when it occurs in at most this share of posts, or
 * [STORY_RARE_MIN_DF] posts, whichever is larger.
 */
private const val STORY_RARE_SHARE = 0.02

/**
 * Floor of the rare-token document-frequency cap. The reference used 3, which on a small
 * feed (100 posts → cap 3) drops every word of a story four channels covered. 8 keeps such
 * stories indexable; their IDF weight is already low, so the weighted similarity still
 * decides.
 */
private const val STORY_RARE_MIN_DF = 8

/** A line repeated in at least this share of one channel's posts is that channel's footer. */
private const val FOOTER_SHARE = 0.3

/** ...and in at least this many of them. */
private const val FOOTER_MIN_POSTS = 3

/** Lines this short are never treated as a footer (they carry no tokens anyway). */
private const val FOOTER_MIN_LINE_CHARS = 4

private const val STEM_CHARS = 6
private const val MIN_WORD_CHARS = 4
private const val MIN_NUMBER_CHARS = 2

/** Shortest word in capitals kept as a token below [MIN_WORD_CHARS] ("LG", "АНБ"). */
private const val MIN_CAPS_CHARS = 2

/** Longest magnitude or unit read with a figure ("7 млн", "330M", "5тыс"). */
private const val MAX_MAGNITUDE_CHARS = 4

/**
 * Words dropped before stemming: the reference's measured list (stems of very common
 * Ukrainian news words and channel boilerplate). IDF already discounts common words, so this
 * only removes words common enough to skew the rare-token index on small feeds.
 *
 * Written in ordinary Ukrainian spelling and passed through [normalizeStorySpelling] once,
 * because tokens are compared after that normalisation ("році" is matched as "роци").
 */
private val STOP_STEMS: Set<String> = listOf(
    "україн", "росій", "заявив", "повідом", "також", "через", "після", "може", "будуть",
    "можна", "якщо", "тому", "вони", "його", "цього", "коли", "який", "яка", "яке", "були",
    "було", "буде", "цьому", "щодо", "більше", "років", "році", "серед", "підпис", "підпиш",
    "канал", "новин", "telegr", "джерел", "читай", "дивіт",
).mapTo(HashSet()) { normalizeStorySpelling(it) }

/**
 * Half-width of the window a shared word's use is compared in ([StoryClusterer] `isGeneric`):
 * posts within this of the pair's midpoint are "now", the rest of the pass and the
 * [StoryBackground] history are "usual". A story's reports land within it, a day's routine
 * vocabulary spreads far beyond it.
 *
 * Was 6 h (the digest's time-penalty midpoint). 12 h since Dec 2026: with 6 h the name of a
 * person in the news all day (the prime minister, "корецк", 6 of 289 posts near the pair vs 3
 * of 276 elsewhere, ratio 1.91) counted as routine, so a new decision he announced had no
 * evidence beyond the date. Measured together with [STORY_CONTAINMENT_THRESHOLD] on the 964-post
 * device pool: no wrong link added.
 */
internal const val STORY_BURST_WINDOW_MS = 12L * 60 * 60 * 1000

/**
 * Half-width of the second, short window of the burst test ([StoryClusterer] `isGeneric`): a
 * word routine over [STORY_BURST_WINDOW_MS] is still evidence when it bursts within this of the
 * pair — used [STORY_SHORT_BURST_MIN_POSTS] times, by at most half the posts of that hour, and
 * [STORY_BURST_RATIO] times its usual rate. Only for a word in BOTH posts' leads (`Prepared.lead`):
 * three channels naming one game in their first sentence within minutes, on a day the game is
 * mentioned now and then. Dec 2026 dumps: dec07 152 → 155 pairs, dec07v (with the model) 157 →
 * 165, no wrong pair; applied to every shared word it let a Zelda stream back into The Game
 * Awards' story through "time" (four wrong pairs).
 */
internal const val STORY_SHORT_BURST_WINDOW_MS = 60L * 60 * 1000

/** Fewest posts using a word within [STORY_SHORT_BURST_WINDOW_MS] for the short burst to count. */
internal const val STORY_SHORT_BURST_MIN_POSTS = 3


/**
 * A shared word is evidence only when it is used at least this many times more often now
 * than usual (a burst); below it, it is the pool's routine vocabulary — "загинула людина",
 * "атака", "ключі", "модель", "Gobierno", "Polizei" — whatever the language or the topic.
 */
internal const val STORY_BURST_RATIO = 3.0

/**
 * Fewest posts outside the window (plus history) that must use a word before it can be
 * routine: a word seen once or twice elsewhere is rare, not routine.
 */
internal const val STORY_GENERIC_MIN_BACKGROUND = 3.0

private val URL_REGEX = Regex("""https?://\S+""")
private val WORD_REGEX = Regex("""[\p{L}\p{Nd}]+""")
private val LATIN_WORD = Regex("""[A-Za-z]+""")
private val MENTION_REGEX = Regex("""@\w+""")

/**
 * Folds Ukrainian and Russian spellings of the same word onto one form, so a name or term
 * written by a Ukrainian channel and by a Russian one can meet after stemming
 * ("Укренерго" / "Укрэнерго", "Сирський" / "Сырский", "Ізраїль" / "Израиль"): і, ї, ы, й → и;
 * є, э, ё → е; ґ → г; ъ, ь and apostrophes (', ʼ, ’) are dropped — capitals alike, so
 * [storyLineTokenList] can keep a line's case for the capitals test and lower it char by char. Dropping the apostrophe also keeps "об'єкт" one word instead of two fragments.
 *
 * Deliberately lossy: it only has to make two spellings equal, not stay readable. Measured
 * in Dec 2026 together with the lower thresholds (see [STORY_SIMILARITY_THRESHOLD]); without
 * it, a Ukrainian and a Russian report of one event share too few stems to link.
 */
internal fun normalizeStorySpelling(text: String): String {
    val out = StringBuilder(text.length)
    for (c in text) {
        when (c) {
            '\u0456', '\u0457', '\u044B', '\u0439' -> out.append('\u0438') // і ї ы й → и
            '\u0454', '\u044D', '\u0451' -> out.append('\u0435') // є э ё → е
            '\u0491' -> out.append('\u0433') // ґ → г
            '\u044A', '\u044C', '\'', '\u02BC', '\u2019' -> Unit // ъ ь ' ʼ ’ dropped
            // The same letters in capitals, for a caller that keeps the case.
            '\u0406', '\u0407', '\u042B', '\u0419' -> out.append('\u0418') // І Ї Ы Й → И
            '\u0404', '\u042D', '\u0401' -> out.append('\u0415') // Є Э Ё → Е
            '\u0490' -> out.append('\u0413') // Ґ → Г
            '\u042A', '\u042C' -> Unit // Ъ Ь dropped
            else -> out.append(c)
        }
    }
    return out.toString()
}

/**
 * Tokens of one line: lower-cased, spelling-normalised ([normalizeStorySpelling]) words of
 * at least four characters cut to a six-character stem (a cheap fold of Slavic inflection:
 * "обстрілу" / "обстріли" → "обстри"), plus numbers of two or more digits prefixed with `#`
 * so they never collide with a word — years too: the current year is in so many posts that
 * IDF and the burst test discount it, while a year that is news ("BlizzCon … 2028") is
 * evidence like any figure. Before (dec07 dump) years were dropped by a pattern, and four
 * channels' "Следующий BlizzCon пройдёт в ноябре 2028 года" shared one unit of evidence.
 * URLs are removed first, before the normalisation can touch them.
 *
 * The normalisation runs here and not later, so every consumer of tokens (the token cache,
 * [storyTokens], the IDF and the pair scoring) sees the same form of every word. Footer
 * detection ([footerLines]) compares whole raw lines and needs no normalisation.
 */
internal fun storyLineTokens(line: String): Set<String> = storyLineTokenList(line).toHashSet()

/**
 * [storyLineTokens] in the order they stand in the line, repeats kept: what
 * [StoryClusterer] reads word adjacency from (one name written as several words, see
 * [STORY_UNIT_COOCCURRENCE]).
 *
 * @handles go with the links: a handle is whose post it is, not what happened ("Meet @just"
 * met Watcher Guru's every "JUST IN" on the dec07 dump).
 *
 * Numbers are folded first ([foldStoryNumbers]): any script's decimal digits read as ASCII and
 * a point or comma between two digits goes, so "23.4", "23,4" and "٢٣٫٤" are one token — a
 * figure is the one word every language writes alike. A figure glued to a magnitude or unit of
 * at most [MAX_MAGNITUDE_CHARS] letters is the figure ("$330M" = "$330 млн" = "#330"), and a
 * one-digit figure counts only with such a short word after it ("7 млн"). A word of two or
 * three letters in capitals is kept whole ("LG", "BND", "АНБ") unless the line is mostly
 * capitals. Dec 2026 dumps, by shape only: dec07v (with the model) 165 → 176 pairs, a new
 * Nvidia story and the NSA's crypto item in its story; dec07 155 → 154, no wrong pair.
 */
internal fun storyLineTokenList(line: String): List<String> {
    val out = ArrayList<String>()
    val plain = MENTION_REGEX.replace(URL_REGEX.replace(composed(line), " "), " ")
    val cleaned = foldStoryNumbers(normalizeStorySpelling(plain))
    // Lower-cased char by char, so a word's range is the same in both strings.
    val lower = String(CharArray(cleaned.length) { cleaned[it].lowercaseChar() })
    val shouted = isShouted(plain)
    var match = WORD_REGEX.find(cleaned)
    while (match != null) {
        val next = match.next()
        val raw = match.value
        val w = lower.substring(match.range)
        val digits = w.takeWhile { it in '0'..'9' }
        when {
            digits.length == w.length -> {
                // A one-digit figure counts only with a short word after it ("7 млн", "5 bn"):
                // alone it is a count ("2 people") every post has.
                val short = next != null && next.range.first - match.range.last <= 2 &&
                    next.value.length <= MAX_MAGNITUDE_CHARS && next.value.none { it.isDigit() }
                if (w.length >= MIN_NUMBER_CHARS || short) out += "#$w"
            }
            // A figure glued to its magnitude or unit ("330M", "5тыс", "10k") is the figure.
            digits.isNotEmpty() && w.length - digits.length <= MAX_MAGNITUDE_CHARS &&
                w.drop(digits.length).all { it.isLetter() } -> out += "#$digits"
            w.length >= MIN_WORD_CHARS -> {
                val stem = w.take(STEM_CHARS)
                if (stem !in STOP_STEMS) out += stem
            }
            // A short word in capitals is a name or an acronym ("LG", "BND", "АНБ", "VK"),
            // not a function word — unless the whole line is in capitals ("JUST IN: …").
            !shouted && w.length >= MIN_CAPS_CHARS && raw.all { it.isUpperCase() } -> out += w
        }
        match = next
    }
    return out
}

/**
 * [line] in NFC: a letter typed as base + combining mark ("и" + U+0306, common in text pasted
 * from macOS) is one letter, not a word break. Text already in NFC is returned untouched.
 */
private fun composed(line: String): String =
    if (Normalizer.isNormalized(line, Normalizer.Form.NFC)) line else Normalizer.normalize(line, Normalizer.Form.NFC)

/** Are most of [line]'s cased letters capitals? Then capitals mark nothing in it. */
private fun isShouted(line: String): Boolean {
    var upper = 0
    var cased = 0
    for (c in line) {
        if (c.isUpperCase()) { upper++; cased++ } else if (c.isLowerCase()) cased++
    }
    return cased > 0 && upper * 2 > cased
}

/**
 * The tokens ([storyLineTokenList]) of [line]'s words written as names, by shape alone: a
 * capitalised word that doesn't open a sentence ("…передасть Україні партію Storm Shadow"), a
 * word opening a quoted title («Оружейный барон 2»), a word in capitals ("NATO", "БНД"), or a
 * Latin-script word in a line mostly written in another script. No list of names: case,
 * position and script are the same signal in every alphabet that has case, and a caseless
 * script (Arabic, Persian, Han) simply has none.
 */
internal fun storyNameTokens(line: String): Set<String> {
    val plain = MENTION_REGEX.replace(URL_REGEX.replace(composed(line), " "), " ")
    val script = dominantStoryScript(plain)
    val out = HashSet<String>()
    for (m in NAME_WORD.findAll(plain)) {
        val w = m.value
        val first = w[0]
        if (!first.isLetter()) continue
        val latinInOther = script != null && script != Character.UnicodeScript.LATIN &&
            Character.UnicodeScript.of(first.code) == Character.UnicodeScript.LATIN
        val caps = w.length >= 2 && w.all { !it.isLetter() || it.isUpperCase() }
        val name = latinInOther || caps || first.isUpperCase() && !opensSentence(plain, m.range.first)
        if (name) storyLineTokenList(w).singleOrNull()?.let { out += it }
    }
    return out
}

private val NAME_WORD = Regex("""[\p{L}\p{Nd}]+""")

/**
 * Does the word at [at] open a sentence: nothing but spaces, marks and emoji before it on the
 * line, or a sentence end (`.`, `!`, `?`, `…`, `:`) as the last mark before it? An opening quote
 * right before the word makes it a title instead ([storyNameTokens]).
 */
internal fun opensSentence(text: String, at: Int): Boolean {
    var i = at - 1
    while (i >= 0) {
        val c = text[i]
        when {
            c == '«' || c == '"' || c == '“' || c == '„' -> return false
            c.isLetterOrDigit() -> return false
            c == '.' || c == '!' || c == '?' || c == '…' || c == ':' -> return true
        }
        i--
    }
    return true
}

/**
 * [text] with every decimal digit (Arabic-Indic, Persian, Devanagari … included) as its ASCII
 * digit, and a `.`, `,` or Arabic decimal separator between two digits dropped: "23.4",
 * "23,4" and "٢٣٫٤" all become "234".
 */
internal fun foldStoryNumbers(text: String): String {
    if (text.none { it.isDigit() }) return text
    val out = StringBuilder(text.length)
    for (i in text.indices) {
        val c = text[i]
        val between = i > 0 && i + 1 < text.length && text[i - 1].isDigit() && text[i + 1].isDigit()
        when {
            c.isDigit() -> out.append('0' + Character.digit(c, 10).coerceAtLeast(0))
            between && (c == '.' || c == ',' || c == '\u066B' || c == '\u066C') -> Unit
            else -> out.append(c)
        }
    }
    return out.toString()
}

/**
 * The Unicode script a token is written in ([Character.UnicodeScript] of its first letter), or
 * null for a number token — a number belongs to every script.
 */
internal fun storyTokenScript(token: String): Character.UnicodeScript? =
    if (token.startsWith('#')) null else Character.UnicodeScript.of(token.codePointAt(0))

/**
 * The script most of [text]'s letters are written in — any Unicode script, Arabic or Han as
 * much as Latin or Cyrillic — or null when it has no letters. Links and @handles don't vote:
 * they are Latin whatever the post's language.
 */
internal fun dominantStoryScript(text: String): Character.UnicodeScript? {
    val plain = MENTION_REGEX.replace(URL_REGEX.replace(text, " "), " ")
    val counts = HashMap<Character.UnicodeScript, Int>()
    var i = 0
    while (i < plain.length) {
        val cp = plain.codePointAt(i)
        if (Character.isLetter(cp)) {
            val script = Character.UnicodeScript.of(cp)
            if (script != Character.UnicodeScript.COMMON && script != Character.UnicodeScript.INHERITED) {
                counts[script] = (counts[script] ?: 0) + 1
            }
        }
        i += Character.charCount(cp)
    }
    return counts.maxWithOrNull(compareBy<Map.Entry<Character.UnicodeScript, Int>>({ it.value }, { -it.key.ordinal }))?.key
}

/**
 * The script of [text] for the cross-script model link ([StoryVectors.crossScriptLinkThreshold]):
 * Latin or Cyrillic when that script holds at least [STORY_CROSS_SCRIPT_MIN_SHARE] of the
 * text's letters, else null. Only that pair was measured (an English and a Ukrainian or
 * Russian post), and only a post written in one of them: a Russian crypto post made mostly of
 * tickers and exchange names ("BTC", "ETH", "Binance") is still Russian — its dominant script
 * alone would call it Latin, and two same-template posts of one language would link on the
 * cosine, the lookalike case the rule must stay away from.
 * Links and @handles don't vote.
 */
internal fun storyLinkScript(text: String): Character.UnicodeScript? {
    val plain = MENTION_REGEX.replace(URL_REGEX.replace(text, " "), " ")
    var latin = 0
    var cyrillic = 0
    var letters = 0
    var i = 0
    while (i < plain.length) {
        val cp = plain.codePointAt(i)
        if (Character.isLetter(cp)) {
            when (Character.UnicodeScript.of(cp)) {
                Character.UnicodeScript.LATIN -> { latin++; letters++ }
                Character.UnicodeScript.CYRILLIC -> { cyrillic++; letters++ }
                Character.UnicodeScript.COMMON, Character.UnicodeScript.INHERITED -> Unit
                else -> letters++
            }
        }
        i += Character.charCount(cp)
    }
    if (letters == 0) return null
    return when {
        latin >= STORY_CROSS_SCRIPT_MIN_SHARE * letters -> Character.UnicodeScript.LATIN
        cyrillic >= STORY_CROSS_SCRIPT_MIN_SHARE * letters -> Character.UnicodeScript.CYRILLIC
        else -> null
    }
}

/**
 * Share of a post's letters its script must hold for [storyLinkScript]. A Ukrainian news post
 * naming a few Latin brands or places stays well above it; a post that is half tickers or an
 * English quote falls below and gets no cross-script link.
 */
internal const val STORY_CROSS_SCRIPT_MIN_SHARE = 0.8

/**
 * True for a line that only lists names: at least [NAME_LIST_MIN_ITEMS] items split by a
 * middle dot or a bullet ("NV · Цензор.НЕТ · РБК-Україна · Главком · …"), none longer than
 * [NAME_LIST_MAX_ITEM_WORDS] words. Aggregator channels close each post with such a list of
 * the outlets they read; it varies from post to post, so [footerLines] can't catch it, and on
 * the Dec 6 2026 device dump it was most of each post's ~140 words — the event's own words
 * then weighed too little to link anything, and a story four channels covered within 25
 * minutes lost its third source. Prose never looks like this; the list says who reported, not
 * what happened.
 */
internal fun isNameListLine(line: String): Boolean {
    val items = line.split(NAME_LIST_SEPARATOR)
    if (items.size < NAME_LIST_MIN_ITEMS) return false
    return items.all { item -> item.trim().split(' ').count { it.isNotBlank() } <= NAME_LIST_MAX_ITEM_WORDS }
}

private val NAME_LIST_SEPARATOR = Regex("""\s[·•]\s""")

/** Fewest items a [isNameListLine] list has: three names can still be a sentence's subject. */
internal const val NAME_LIST_MIN_ITEMS = 4

/** Longest item of a [isNameListLine] list, in words ("Судово-юридична газета", "Івано-Франківськ | Times 🔍"). */
internal const val NAME_LIST_MAX_ITEM_WORDS = 5

/**
 * Per channel, the lines repeated across many of its posts — the signature, the "subscribe"
 * link, the donation footer. They are identical in every post of that channel and would
 * otherwise make all of its posts look alike. [postsLines] is each post's set of trimmed
 * lines; a line counts once per post.
 */
internal fun footerLines(postsLines: List<Pair<Long, Set<String>>>): Map<Long, Set<String>> {
    val counts = HashMap<Long, HashMap<String, Int>>()
    val postCount = HashMap<Long, Int>()
    for ((chatId, lines) in postsLines) {
        postCount[chatId] = (postCount[chatId] ?: 0) + 1
        val perChat = counts.getOrPut(chatId) { HashMap() }
        for (line in lines) {
            if (line.length >= FOOTER_MIN_LINE_CHARS) perChat[line] = (perChat[line] ?: 0) + 1
        }
    }
    val result = HashMap<Long, Set<String>>()
    for ((chatId, perChat) in counts) {
        val need = max(FOOTER_MIN_POSTS.toDouble(), (postCount[chatId] ?: 0) * FOOTER_SHARE)
        val footer = perChat.filterValues { it >= need }.keys
        if (footer.isNotEmpty()) result[chatId] = footer
    }
    return result
}

/**
 * Tokens of a whole post with [footer] lines removed — the uncached composition of
 * [storyLineTokens] and [footerLines], for tests and one-off callers.
 */
internal fun storyTokens(text: String, footer: Set<String> = emptySet()): Set<String> {
    val out = HashSet<String>()
    for (raw in text.lineSequence()) {
        val line = raw.trim()
        if (line.isEmpty() || line in footer) continue
        out += storyLineTokens(line)
    }
    return out
}

/**
 * "Also covered by N of your channels": finds posts of DIFFERENT channels that report the
 * same story, by text alone. Measured on 748 real posts from 19 news channels over 24 h:
 * shared links and shared forwards find almost nothing, rare-token text similarity found 9
 * clusters of 3+ channels, all correct.
 *
 * Method (a port of the measured reference):
 *  1. Each post is cut into lines; a channel's footer lines ([footerLines]) are dropped and
 *     the rest tokenised ([storyLineTokens], with Ukrainian / Russian spellings folded
 *     together by [normalizeStorySpelling]). Posts with fewer than [STORY_MIN_TOKENS]
 *     tokens never link (they still count toward IDF).
 *  2. IDF is computed over the current post set. Only RARE tokens (document frequency 2 up
 *     to max([STORY_RARE_MIN_DF], 2 % of posts)) index posts; common words cannot pull two
 *     posts together, but still count in each post's total weight.
 *  3. Pairs sharing a rare token are scored with weighted Jaccard:
 *     `shared / (weight(A) + weight(B) - shared)`, where weights are summed IDF. A pair links
 *     when it scores at least [STORY_SIMILARITY_THRESHOLD], shares at least
 *     [STORY_MIN_SHARED_WEIGHT] (of it at least [STORY_MIN_EVIDENCE_WEIGHT] outside the
 *     pool's routine vocabulary — words not used in a burst around the pair, see
 *     `Prepared.isGeneric`), comes from two different chats and
 *     is at most [STORY_WINDOW_MS] apart.
 *  4. The links are grouped into disjoint events the way the "Головне" digest groups them
 *     ([dev.lyo.hortay.data.stories.groupStoryGraph]: density and a shared anchor word), and
 *     a post's peers are the other chats of its event inside the post's own window, one post
 *     per chat — the one closest to this post ([coverage]). It is annotated only when those
 *     peers span at least `STORY_MIN_CHATS - 1` other chats.
 *
 * Why events and not the links around each post: single-link clustering chains — A~B on one
 * story, B~C on another (a roundup post mentioning both), and C ends up listed under A — and
 * the earlier two-hop rule, which stopped the chain, gave each post of one story its own
 * count: on device (Dec 2026, 444 channels) the posts of a six-channel story said "also
 * covered by" 2, 3 and 4 channels. One event per post makes every member name the same
 * channels, and the digest's density and anchor rules keep a chain from becoming one event.
 * On the 80-post dump: words 64 → 62 right peers, e5 66 → 70, EmbeddingGemma 83 → 88 (the
 * 6 "wrong" ones are the same-event post the hand labels missed), every story one count.
 *
 * Posts of the same chat never link and never count toward [STORY_MIN_CHATS]: five posts
 * from two channels are not a story covered by three.
 *
 * Tokenisation is cached per post (key + [StoryPost.version] + text hash, LRU-bounded by
 * [STORY_TOKEN_CACHE_SIZE]), so a live update re-tokenises only the posts that changed. The
 * pass itself (footers, IDF, pairs) re-runs over the whole set, because one new post shifts
 * the IDF of every word it contains.
 *
 * Not thread-safe: call [cluster] from one coroutine at a time (the cache is mutable).
 */
internal class StoryClusterer(
    private val cacheSize: Int = STORY_TOKEN_CACHE_SIZE,
    /**
     * Earlier days' word use, read for the burst test and fed with every pass; null = judge
     * by the pass alone.
     */
    private val history: () -> StoryTermHistory? = { StoryTermHistory.shared },
) {

    /** One line of a post: the trimmed text, its tokens, and the same tokens in text order. */
    private class LineTokens(val line: String, val tokens: Set<String>, val order: List<String>) {
        /**
         * Neighbouring token pairs of [order], each as (first, second, key) with the two in
         * sorted order — built once per cached post, not once per pass ([evidenceUnitsOf]).
         */
        val adjacent: List<Triple<String, String, String>> by lazy(LazyThreadSafetyMode.NONE) {
            (1 until order.size).mapNotNull { k ->
                val x = minOf(order[k - 1], order[k])
                val y = maxOf(order[k - 1], order[k])
                if (x == y) null else Triple(x, y, "$x\u0001$y")
            }
        }

        /**
         * Tokens of the line's lead: its first sentence, extended by the next ones until it holds
         * [STORY_LEAD_MIN_TOKENS] tokens ("Кєк. Під час матчу…" reads on to the fact). What a
         * post's subject ([StoryClusterer] `Prepared.subject`) is chosen from.
         */
        val lead: Set<String> by lazy(LazyThreadSafetyMode.NONE) { leadAndNames.first }

        /** The [lead] tokens written as names ([storyNameTokens]). */
        val leadNames: Set<String> by lazy(LazyThreadSafetyMode.NONE) { leadAndNames.second }

        private val leadAndNames: Pair<Set<String>, Set<String>> by lazy(LazyThreadSafetyMode.NONE) {
            val out = HashSet<String>()
            val names = HashSet<String>()
            for (sentence in LEAD_SENTENCE.split(line)) {
                out += storyLineTokenList(sentence)
                names += storyNameTokens(sentence)
                if (out.size >= STORY_LEAD_MIN_TOKENS) break
            }
            out to names
        }
    }

    private class CachedPost(
        val version: Long,
        val textHash: Int,
        val lines: List<LineTokens>,
        /** [dominantStoryScript] of the post's text. */
        val script: Character.UnicodeScript?,
        /** [storyIsRoundup] of the post's text. */
        val roundup: Boolean,
        /** [storyLinkScript] of the post's text. */
        val linkScript: Character.UnicodeScript?,
    ) {
        /**
         * [latinTokens] of the post, computed on first use (the anchors and the model pass ask
         * every pass). With the dot product of unit vectors in [modelLinks], this cut a
         * warm [storyGraph] with vectors over the Dec 2026 device dumps (~440 posts) from
         * 980 / 350 / 200 ms to 170 / 60 / 40 ms on the JVM, links and anchors unchanged.
         */
        var latin: Map<String, String>? = null
    }

    private val cache = object : LinkedHashMap<String, CachedPost>(cacheSize, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedPost>?): Boolean =
            size > cacheSize
    }

    /** Drops every cached post (logout: the next account shares nothing with this one). */
    fun clear() {
        cache.clear()
    }

    /** Number of posts tokenised (cache misses) so far; for tests. */
    internal var tokenisedCount: Int = 0
        private set

    private fun cached(post: StoryPost): CachedPost {
        val hash = post.text.hashCode()
        val hit = cache[post.key]
        if (hit != null && hit.version == post.version && hit.textHash == hash) return hit
        tokenisedCount++
        val lines = post.text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !isNameListLine(it) }
            .distinct()
            .map { line -> storyLineTokenList(line).let { LineTokens(line, it.toHashSet(), it) } }
            // A line without tokens can neither match nor, as a footer, remove anything.
            .filter { it.tokens.isNotEmpty() }
            .toList()
        return CachedPost(post.version, hash, lines, dominantStoryScript(post.text), storyIsRoundup(post.text), storyLinkScript(post.text))
            .also { cache[post.key] = it }
    }

    /** [latinTokens] of [post], from the token cache when the post is in it. */
    private fun latinOf(post: StoryPost): Map<String, String> {
        val hit = cached(post)
        return hit.latin ?: latinTokens(post).also { hit.latin = it }
    }

    /**
     * What every pass shares: posts in key order, their token sets without footers, summed
     * IDF weights, and the rare-token index. Null when fewer than [minPosts] posts have at
     * least [STORY_MIN_TOKENS] tokens.
     */
    private class Prepared(
        val posts: List<StoryPost>,
        val tokens: List<Set<String>>,
        val weight: DoubleArray,
        val index: Map<String, List<Int>>,
        val idf: Map<String, Double>,
        val df: Map<String, Int>,
        val rareCap: Double,
        /** Dates of every post with tokens, sorted. */
        val dates: LongArray,
        /** Per token used by more than one post, the dates of its posts, sorted. */
        val tokenDates: Map<String, LongArray>,
        val background: StoryBackground,
        /** Token → its evidence unit ([STORY_UNIT_COOCCURRENCE]); tokens of no unit are absent. */
        val unitOf: Map<String, String>,
        /** Per post, [dominantStoryScript]. */
        val script: List<Character.UnicodeScript?>,
        /** Per post, the scripts its own words are written in. */
        val scripts: List<Set<Character.UnicodeScript>>,
        /** Per post, [storyIsRoundup]. */
        val roundup: BooleanArray,
        /** Per post, the Cyrillic spelling of its Latin words that are not already its tokens. */
        val latin: List<Set<String>>,
        /** Rare token (df ≤ [rareCap]) → the long enough posts carrying it, df 1 included. */
        val posting: Map<String, List<Int>>,
        /** A Latin token → its Cyrillic spelling ([transliterateLatin]), as some post of the pass wrote it. */
        val alias: Map<String, String> = emptyMap(),
        /** Per post, the tokens of its lead ([LineTokens.lead] of its first line without footers). */
        val lead: List<Set<String>> = emptyList(),
        /** Per post, the [lead] tokens written as names ([LineTokens.leadNames]). */
        val leadNames: List<Set<String>> = emptyList(),
        /** Per post, [storyLinkScript]; empty = none (no cross-script model link). */
        val linkScript: List<Character.UnicodeScript?> = emptyList(),
    ) {
        private val subjects = arrayOfNulls<String>(posts.size)
        private val subjectKnown = BooleanArray(posts.size)

        /**
         * The post's subject: the name its lead ([lead], its first sentence) is built around,
         * read from the pass alone. Candidates are the lead's name-shaped words ([leadNames]:
         * capitalised inside a sentence, quoted, all caps, Latin in another script) that other
         * posts also carry, rare ([rareCap]) and not routine at the post's time ([isGeneric]);
         * the most widely shared one wins (then the smallest unit), so an incidental name in the
         * same sentence ("…скинов, вдохновлённый «Ханом Соло»") doesn't outrank the topic ("Star
         * Wars: Galactic Racer"). Picking the rarest name instead lost two stories over the Dec
         * 2026 dumps to such incidental names. Null when the lead has no such word.
         *
         * Used only where a post joins a formed story in the second pass (`attachToStories`):
         * the story's core must hold the subject — "«Оружейный барон 2» выйдет в кинотеатрах…"
         * no longer joins the Simpsons film story over the cinemas and the date. Tried also:
         * refusing pair links on it (a short post whose subject the long one lacks), and the
         * same rule when `groupStoryGraph` adds a single post to a group. The first cost recall
         * (dec07 155 → 154 pairs); the second lost cross-script pairs (15 → 13) and a lithium
         * field story, both with nothing fixed the second-pass rule didn't.
         */
        fun subject(i: Int): String? {
            if (subjectKnown[i]) return subjects[i]
            var best: String? = null
            var bestDf = 0
            val at = posts[i].date
            for (t in leadNames.getOrNull(i).orEmpty()) {
                val d = df[t] ?: 0
                if (d < 2 || d > rareCap || d < bestDf || isGeneric(t, at, inLeads = true)) continue
                val u = unit(t)
                if (d > bestDf || best == null || u < best) {
                    best = u
                    bestDf = d
                }
            }
            subjects[i] = best
            subjectKnown[i] = true
            return best
        }


        /** The evidence unit [token] counts as: its multi-word name, or the token itself. */
        fun unit(token: String): String = unitOrNull(token) ?: token

        /**
         * The evidence unit of [token] when it is not simply the token: a name of several words
         * (`unitOf`), or the Cyrillic spelling a Latin token shares with its transliteration — so
         * "FFmpeg" and "ФФмпег" in one pair, or in one post's anchors, are one unit, not two.
         * Before (dec07) "ffmpeg" + "ффмпег" made a two-unit core that pulled a bot's
         * "Convert error … ffmpeg timeout" log into the FFmpeg vulnerability story.
         */
        fun unitOrNull(token: String): String? {
            val cyr = alias[token]
            if (cyr != null) unitOf[cyr]?.let { return it }
            unitOf[token]?.let { return canonicalUnit(it) }
            origin[token]?.let { lat -> unitOf[lat]?.let { return canonicalUnit(it) } }
            return cyr
        }

        /** A unit named by a Latin token, named as its Cyrillic spelling's unit when there is one. */
        private fun canonicalUnit(rep: String): String = alias[rep]?.let { unitOf[it] ?: it } ?: rep

        /** Cyrillic spelling → the Latin token it spells (the inverse of [alias]). */
        private val origin: Map<String, String> by lazy {
            HashMap<String, String>().also { m -> for ((lat, cyr) in alias) m.putIfAbsent(cyr, lat) }
        }

        /** Is the pair written in two different scripts (an English and a Ukrainian post)? */
        fun crossScript(a: Int, b: Int): Boolean = script[a] != null && script[b] != null && script[a] != script[b]

        /**
         * May the pair take the model's cross-script link: one post written in Latin, the other
         * in Cyrillic, each by [storyLinkScript] — the only pair the rule was measured on.
         * [crossScript] stays generic for the word weights ([comparableWeight]).
         */
        fun crossScriptLinkable(a: Int, b: Int): Boolean {
            val sa = linkScript.getOrNull(a) ?: return false
            val sb = linkScript.getOrNull(b) ?: return false
            return sa != sb
        }

        /**
         * Summed IDF of the words of post [x] that post [y] could share at all: numbers and words in
         * a script [y] writes in. Over two languages the rest are words the other post can't
         * contain, and they would only swell a similarity denominator ([wordLink]).
         */
        fun comparableWeight(x: Int, y: Int): Double = comparable.getOrPut(x to scripts[y]) {
            var sum = 0.0
            for (t in tokens[x]) {
                val sc = storyTokenScript(t)
                if (sc == null || sc in scripts[y]) sum += idf[t] ?: 0.0
            }
            sum
        }

        // comparableWeight per post and the other post's scripts: a pass asks it per pair.
        private val comparable = HashMap<Pair<Int, Set<Character.UnicodeScript>>, Double>()

        /**
         * Distinct evidence units of post [i] alone: rare ([rareCap]) tokens other posts also
         * carry, not routine at its time ([isGeneric]), one per [unit].
         */
        fun evidenceUnits(i: Int): Int {
            val out = HashSet<String>()
            for (t in tokens[i]) {
                val d = df[t] ?: 0
                if (d >= 2 && d <= rareCap && !isGeneric(t, posts[i].date, inLeads = t in lead.getOrNull(i).orEmpty())) out += unit(t)
            }
            return out.size
        }

        /**
         * Is [token] routine vocabulary around [at] rather than evidence of one event? It is
         * when it is not used markedly more often within [STORY_BURST_WINDOW_MS] of [at] than
         * usually — in the rest of the pass and in the [background] history — by
         * [STORY_BURST_RATIO], and it is used often enough elsewhere to judge
         * ([STORY_GENERIC_MIN_BACKGROUND]).
         *
         * Classic bursty-term event detection, with no word list: the words every strike, every
         * crypto item or every match report is written in appear all day, every day; the place,
         * the name and the figure of one event appear in a burst. A pass with no "elsewhere"
         * (a short pool, no history yet) calls nothing routine, and IDF alone decides.
         */
        fun isGeneric(token: String, at: Long, inLeads: Boolean = false): Boolean {
            val hist = background.df[token] ?: 0.0
            val own = tokenDates[token]
            if (own == null && hist < STORY_GENERIC_MIN_BACKGROUND) return false
            val from = at - STORY_BURST_WINDOW_MS
            val to = at + STORY_BURST_WINDOW_MS
            val local = own?.let { countIn(it, from, to) } ?: 0
            val localTotal = countIn(dates, from, to)
            val away = (own?.size ?: 0) - local + hist
            val awayTotal = dates.size - localTotal + background.total
            if (away < STORY_GENERIC_MIN_BACKGROUND || awayTotal <= 0.0 || localTotal == 0) return false
            val routine = local.toDouble() / localTotal < STORY_BURST_RATIO * away / awayTotal
            if (!routine || own == null || !inLeads) return routine
            // A word routine over the day may still burst within the hour of one event: three
            // channels naming one game within minutes on a day it is mentioned now and then.
            val nearFrom = at - STORY_SHORT_BURST_WINDOW_MS
            val nearTo = at + STORY_SHORT_BURST_WINDOW_MS
            val near = countIn(own, nearFrom, nearTo)
            if (near < STORY_SHORT_BURST_MIN_POSTS) return true
            val nearTotal = countIn(dates, nearFrom, nearTo)
            // In a quiet hour the few posts there are make any shared phrase a "burst".
            if (nearTotal < 2 * near) return true
            val farAway = own.size - near + hist
            val farTotal = dates.size - nearTotal + background.total
            return near.toDouble() / nearTotal < STORY_BURST_RATIO * farAway / farTotal
        }

        private fun countIn(sorted: LongArray, from: Long, to: Long): Int = lowerBound(sorted, to + 1) - lowerBound(sorted, from)

        private fun lowerBound(sorted: LongArray, value: Long): Int {
            var lo = 0
            var hi = sorted.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (sorted[mid] < value) lo = mid + 1 else hi = mid
            }
            return lo
        }
    }

    private fun prepare(input: List<StoryPost>, minPosts: Int): Prepared? {
        val hist = history()
        // Read before the work: a logout wiping the history meanwhile drops this pass's counts.
        val historyEpoch = hist?.epoch ?: 0L
        val posts = input.distinctBy { it.key }.sortedBy { it.key }
        if (posts.size < minPosts) return null
        val cachedPosts = posts.map { cached(it) }
        val lines = cachedPosts.map { it.lines }

        // 1. Footers per chat, then each post's token set without them.
        val footers = footerLines(posts.indices.map { i -> posts[i].chatId to lines[i].mapTo(HashSet()) { it.line } })
        val kept = posts.indices.map { i ->
            val footer = footers[posts[i].chatId].orEmpty()
            lines[i].filter { it.line !in footer }
        }
        val tokens = kept.map { k -> HashSet<String>().also { out -> k.forEach { out += it.tokens } } }
        if (posts.indices.count { tokens[it].size >= STORY_MIN_TOKENS } < minPosts) return null

        // 2. IDF over EVERY post (short ones included: they are part of what makes a word
        // common, and dropping them would shrink every weight and starve the absolute
        // [STORY_MIN_SHARED_WEIGHT] floor). Only long enough posts are indexed.
        val n = tokens.count { it.isNotEmpty() }
        val df = HashMap<String, Int>()
        for (set in tokens) for (w in set) df[w] = (df[w] ?: 0) + 1
        val idf = HashMap<String, Double>(df.size)
        for ((w, d) in df) idf[w] = ln(n.toDouble() / d)
        val rareCap = max(STORY_RARE_MIN_DF.toDouble(), n * STORY_RARE_SHARE)
        val weight = DoubleArray(posts.size)
        val index = HashMap<String, MutableList<Int>>()
        val posting = HashMap<String, MutableList<Int>>()
        for (i in posts.indices) {
            if (tokens[i].size < STORY_MIN_TOKENS) continue
            var sum = 0.0
            for (w in tokens[i]) {
                sum += idf[w] ?: 0.0
                val d = df[w] ?: 0
                if (d <= rareCap) {
                    posting.getOrPut(w) { ArrayList() } += i
                    if (d >= 2) index.getOrPut(w) { ArrayList() } += i
                }
            }
            weight[i] = sum
        }
        val dates = posts.indices.filter { tokens[it].isNotEmpty() }.map { posts[it].date }.toLongArray().also { it.sort() }
        val byToken = HashMap<String, MutableList<Long>>()
        for (i in posts.indices) {
            for (w in tokens[i]) if ((df[w] ?: 0) >= 2) byToken.getOrPut(w) { ArrayList() } += posts[i].date
        }
        val tokenDates = byToken.mapValues { (_, list) -> list.toLongArray().also { it.sort() } }
        val postDates = posts.map { it.date }
        // The pass counts its own last day and a half (all of it, for the digest). The whole
        // feed reaches much further back — a quiet channel's last post may be months old — and
        // for those few old posts the history still has to supply the days around them.
        val background = if (hist == null || dates.isEmpty()) {
            StoryBackground.EMPTY
        } else {
            hist.background(max(dates.first(), dates.last() - STORY_POOL_HORIZON_MS), postDates, tokens)
        }
        hist?.observe(postDates, tokens, since = historyEpoch)
        val scripts = tokens.map { set -> set.mapNotNullTo(HashSet()) { storyTokenScript(it) } }
        val alias = HashMap<String, String>()
        val latin = posts.indices.map { i ->
            val pairs = latinOf(posts[i])
            for ((cyr, lat) in pairs) alias.putIfAbsent(lat, cyr)
            pairs.keys.filterTo(HashSet()) { it !in tokens[i] }
        }
        return Prepared(
            posts, tokens, weight, index, idf, df, rareCap, dates, tokenDates, background,
            unitOf = evidenceUnitsOf(kept, df),
            script = cachedPosts.map { it.script },
            scripts = scripts,
            roundup = digests(kept, BooleanArray(posts.size) { cachedPosts[it].roundup }, df, rareCap),
            latin = latin,
            posting = posting,
            alias = alias,
            lead = kept.map { k -> k.firstOrNull()?.lead.orEmpty() },
            leadNames = kept.map { k -> k.firstOrNull()?.leadNames.orEmpty() },
            linkScript = cachedPosts.map { it.linkScript },
        )
    }

    /**
     * Which of the posts shaped as a roundup ([storyIsRoundup], [shape]) are digests of several
     * events, read from their CONTENT: the post is cut into segments — each line of at least
     * [STORY_ROUNDUP_ITEM_MIN_WORDS] words is an item, every shorter line (a heading, "• 2 new
     * heroes") joins the context with the first line — and two segments are about one thing
     * when they share a rare token (df 2…rareCap). A digest keeps at least
     * [STORY_ROUNDUP_MIN_ITEMS] such separate subjects; a post whose list all hangs on one
     * subject is a single report.
     *
     * Tried also: joining two segments when another non-roundup post carries rare tokens of
     * both. Common rare words ("биткоин") then joined a real digest's items, ForkLog's "Биткоин
     * отскочил на 17%…" digest stopped being one and entered a Tesla / SpaceX story (dec07v
     * 177 → 172 pairs).
     *
     * Before (Dec 2026 dumps) the shape alone decided, and a list of one event's details lost
     * its post from the story as a "digest": a game's patch notes ("Для Star Wars: Galactic
     * Racer выпустили первое обновление…" + bullets), a language list of one game, four
     * possible "Mortal Kombat" sequels.
     */
    private fun digests(
        kept: List<List<LineTokens>>,
        shape: BooleanArray,
        df: Map<String, Int>,
        rareCap: Double,
    ): BooleanArray {
        val out = shape.copyOf()
        val candidates = shape.indices.filter { shape[it] }
        if (candidates.isEmpty()) return out
        fun rare(t: String): Boolean = (df[t] ?: 0).let { it >= 2 && it <= rareCap }
        for (p in candidates) {
            val segments = ArrayList<HashSet<String>>()
            segments.add(HashSet())
            // Lines under a heading that names something ("Характеристики iQOO 16:") are that
            // heading's details, one segment with it.
            var heading: HashSet<String>? = null
            for (line in kept[p]) {
                val first = line === kept[p].first()
                val text = line.line
                val long = WORD_REGEX.findAll(text).count() >= STORY_ROUNDUP_ITEM_MIN_WORDS
                val opens = !first && text.endsWith(':')
                if (opens) heading = null
                val target = when {
                    opens && !long && storyNameTokens(text).any { rare(it) } ->
                        HashSet<String>().also { segments.add(it); heading = it }
                    heading != null -> heading!!
                    !first && long -> HashSet<String>().also { segments.add(it) }
                    else -> segments[0]
                }
                for (t in line.tokens) if (rare(t)) target += t
            }
            val parent = IntArray(segments.size) { it }
            fun find(x: Int): Int {
                var r = x
                while (parent[r] != r) r = parent[r]
                return r
            }
            fun join(a: Int, b: Int) { parent[find(a)] = find(b) }
            val firstOf = HashMap<String, Int>()
            for ((si, seg) in segments.withIndex()) {
                for (t in seg) {
                    firstOf.putIfAbsent(t, si)?.let { join(it, si) }
                }
            }
            val subjects = segments.indices.filter { segments[it].isNotEmpty() }.mapTo(HashSet()) { find(it) }
            out[p] = subjects.size >= STORY_ROUNDUP_MIN_ITEMS
        }
        return out
    }

    /**
     * Tokens that are one name written in several words ("The Legend of Zelda: Ocarina of
     * Time", "Storm Shadow", "The Game Awards") folded into one evidence unit: token → the
     * unit's smallest token. Two tokens join when the rarer of them stands next to the other
     * ([storyLineTokenList] order, footers removed) in at least [STORY_UNIT_COOCCURRENCE] of the
     * posts carrying it, and the other is at most [STORY_UNIT_DF_RATIO] times as common —
     * counted over this pass only, so it holds for a name in any language and any topic. A
     * group of more than [STORY_UNIT_MAX_TOKENS] tokens is a passage several channels copied,
     * not a name, and stays apart.
     *
     * Tried first: both ways at 0.9 (each token next to the other in 90 % of the posts carrying
     * EITHER). On the dec07 dump that left the Zelda title in three units — "legend" also stands
     * in "Apex Legends" (df 8 against 5), "Time" in English text (13 against 6), and one post
     * writes "ремейк Ocarina of Time" without "Zelda" (4 of 5) — so the stream still linked on
     * the name alone. The ratio cap stops a common word from joining every rare word a copied
     * passage puts next to it ("пройдёт" after "BlizzCon"), which would chain units across the
     * pool.
     *
     * Before (Dec 2026, the dec07 device dump) every word of a name counted as its own
     * evidence: a stream announcement "О 21:00 продовжуємо The Legend of Zelda: Ocarina of
     * Time" linked to The Game Awards' "Players Voice" finalists on the game's name alone (four
     * rare words) and became the story's title.
     */
    private fun evidenceUnitsOf(kept: List<List<LineTokens>>, df: Map<String, Int>): Map<String, String> {
        val adjacent = HashMap<String, Int>()
        for (lines in kept) {
            val seen = HashSet<String>()
            for (l in lines) {
                for ((x, y, key) in l.adjacent) {
                    if ((df[x] ?: 0) >= 2 && (df[y] ?: 0) >= 2 && seen.add(key)) adjacent[key] = (adjacent[key] ?: 0) + 1
                }
            }
        }
        val parent = HashMap<String, String>()
        fun find(x: String): String {
            var r = x
            while (true) {
                val up = parent[r] ?: return r
                if (up == r) return r
                r = up
            }
        }
        for ((key, together) in adjacent) {
            if (together < STORY_UNIT_MIN_POSTS) continue
            val x = key.substringBefore('\u0001')
            val y = key.substringAfter('\u0001')
            val rarer = min(df[x] ?: 0, df[y] ?: 0)
            val commoner = max(df[x] ?: 0, df[y] ?: 0)
            if (together >= STORY_UNIT_COOCCURRENCE * rarer && commoner <= STORY_UNIT_DF_RATIO * rarer) {
                val rx = find(x)
                val ry = find(y)
                if (rx != ry) if (rx < ry) parent[ry] = rx else parent[rx] = ry
            }
        }
        val groups = parent.keys.groupBy { find(it) }
        val out = HashMap<String, String>()
        for ((root, members) in groups) {
            val all = (members + root).toSet()
            if (all.size in 2..STORY_UNIT_MAX_TOKENS) for (m in all) out[m] = root
        }
        return out
    }

    /**
     * Shared rare weight per cross-chat pair at most [maxGapMs] apart ([Shared.total]), and the
     * part of it in words that are not routine around the pair ([Shared.evidence], `isGeneric`), keyed
     * `a * posts.size + b` with `a < b` (the index lists are built in post order).
     */
    private class Shared(
        val total: HashMap<Long, Double>,
        val evidence: HashMap<Long, Double>,
        val evidenceWords: HashMap<Long, Int>,
        prep: Prepared,
    ) {
        private val postUnits = IntArray(prep.posts.size) { -1 }

        fun evidenceOf(pair: Long): Double = evidence[pair] ?: 0.0
        fun evidenceWordsOf(pair: Long): Int = evidenceWords[pair] ?: 0

        /** `Prepared.evidenceUnits` of post [i], computed once per pass. */
        fun unitsOf(i: Int, prep: Prepared): Int {
            if (postUnits[i] < 0) postUnits[i] = prep.evidenceUnits(i)
            return postUnits[i]
        }
    }

    /**
     * A word link's evidence: [STORY_MIN_EVIDENCE_WEIGHT] of shared rare words that are not
     * routine (`isGeneric`), in at least [STORY_MIN_EVIDENCE_UNITS] distinct units.
     */
    private fun wordEvidence(prep: Prepared, shared: Shared, a: Int, b: Int): Boolean {
        val pair = a.toLong() * prep.posts.size + b
        return shared.evidenceOf(pair) >= STORY_MIN_EVIDENCE_WEIGHT && shared.evidenceWordsOf(pair) >= 1
    }

    /**
     * Strength of the word link between posts [a] < [b] sharing [s] of rare weight, or null
     * when words don't link them. [penalty] divides both ratios: [storyTimePenalty] of the
     * pair's gap — the digest and "Also covered by" judge time alike.
     *
     * Every path needs [STORY_MIN_SHARED_WEIGHT] and [STORY_MIN_EVIDENCE_WEIGHT] in at least
     * [STORY_MIN_EVIDENCE_UNITS] distinct evidence units:
     *  - **similarity** (weighted Jaccard) ≥ [STORY_SIMILARITY_THRESHOLD] — two re-wordings of
     *    similar length; the link is that similarity. For two posts in different scripts
     *    (`Prepared.crossScript`) each post's weight counts only the words the other could share
     *    (`Prepared.comparableWeight`: numbers, words in a script the other post writes in).
     *    Before (Dec 2026, dec07 dump) an English "Tesla, SpaceX call off merger" and a
     *    Ukrainian "Tesla і SpaceX припинили переговори про злиття" shared "Tesla", "SpaceX"
     *    and nothing else they could share, but the Ukrainian words filled the denominator:
     *    two stories of one event;
     *  - **containment** (shared ÷ the smaller post's weight) ≥ [STORY_CONTAINMENT_THRESHOLD]
     *    with [STORY_CONTAINMENT_MIN_SHARED_WEIGHT] and [STORY_CONTAINMENT_MIN_EVIDENCE_WORDS]
     *    — a short report inside a long one, which Jaccard can't see;
     *  - **all of a short post's evidence**: every evidence unit of the post with fewer of them
     *    (`Prepared.evidenceUnits`, at least [STORY_MIN_EVIDENCE_UNITS]) is shared — a one-line
     *    report whose few names and figures the long one all repeats — still under the time
     *    penalty: containment ≥ [STORY_CONTAINMENT_THRESHOLD], without its weight floors;
     *  - **one unit**: a same-script pair sharing a single unit links only on similarity
     *    ([STORY_ONE_UNIT_SIMILARITY]).
     * The containment paths enter at the threshold strength, so they never outrank a real similarity
     * link in grouping.
     */
    private fun wordLink(prep: Prepared, shared: Shared, a: Int, b: Int, s: Double, penalty: Double): Double? {
        if (s < STORY_MIN_SHARED_WEIGHT || !wordEvidence(prep, shared, a, b)) return null
        val pair = a.toLong() * prep.posts.size + b
        val (wa, wb) = if (prep.crossScript(a, b)) {
            prep.comparableWeight(a, b) to prep.comparableWeight(b, a)
        } else {
            prep.weight[a] to prep.weight[b]
        }
        val union = wa + wb - s
        val similarity = (if (union > 0.0) min(1.0, s / union) else 1.0) / penalty
        if (shared.evidenceWordsOf(pair) < STORY_MIN_EVIDENCE_UNITS) {
            val oneUnit = !prep.crossScript(a, b) &&
                min(prep.tokens[a].size, prep.tokens[b].size) >= STORY_MIN_TOKENS &&
                similarity >= STORY_ONE_UNIT_SIMILARITY
            return if (oneUnit) similarity else null
        }
        if (similarity >= STORY_SIMILARITY_THRESHOLD) return similarity
        val smaller = min(wa, wb)
        val containment = (if (smaller > 0.0) min(1.0, s / smaller) else 1.0) / penalty
        val units = shared.evidenceWordsOf(pair)
        val contained = containment >= STORY_CONTAINMENT_THRESHOLD &&
            s >= STORY_CONTAINMENT_MIN_SHARED_WEIGHT &&
            units >= STORY_CONTAINMENT_MIN_EVIDENCE_WORDS
        if (contained) return STORY_SIMILARITY_THRESHOLD
        val fewest = min(shared.unitsOf(a, prep), shared.unitsOf(b, prep))
        val whole = fewest >= STORY_MIN_EVIDENCE_UNITS && units >= fewest && containment >= STORY_CONTAINMENT_THRESHOLD
        return if (whole) STORY_SIMILARITY_THRESHOLD else null
    }

    /**
     * Shared rare weight per cross-chat pair at most [maxGapMs] apart ([Shared.total]), and the
     * part of it in words that are not routine around the pair ([Shared.evidence], `isGeneric`),
     * keyed `a * posts.size + b` with `a < b` (the index lists are built in post order).
     *
     * Evidence is counted per unit (`Prepared.unit`): a name of several words counts once, at
     * its rarest word's weight. Latin words also meet their Cyrillic spelling
     * ([transliterateLatin], `Prepared.latin`) — "Tesla" in one post, "Тесла" in another.
     */
    private fun sharedWeights(prep: Prepared, maxGapMs: Long): Shared {
        val posts = prep.posts
        val shared = HashMap<Long, Double>()
        val evidence = HashMap<Long, Double>()
        val evidenceWords = HashMap<Long, Int>()
        // Per pair, the units and the words (a Latin word and its Cyrillic spelling as one)
        // already counted — kept only once a pair meets a unit of several words or a
        // transliterated word. The weight sums every word; the count is of units.
        val seenUnits = HashMap<Long, HashSet<String>>()
        val seenWords = HashMap<Long, HashSet<String>>()
        fun add(a: Int, b: Int, w: String) {
            val pair = a.toLong() * posts.size + b
            val idfW = prep.idf[w] ?: 0.0
            shared[pair] = (shared[pair] ?: 0.0) + idfW
            val inLeads = w in prep.lead[a] && w in prep.lead[b]
            if (prep.isGeneric(w, midpoint(posts[a].date, posts[b].date), inLeads)) return
            val unit = prep.unitOrNull(w)
            if (unit == null && !seenUnits.containsKey(pair)) {
                evidence[pair] = (evidence[pair] ?: 0.0) + idfW
                evidenceWords[pair] = (evidenceWords[pair] ?: 0) + 1
                return
            }
            val units = seenUnits.getOrPut(pair) { HashSet() }
            val words = seenWords.getOrPut(pair) { HashSet() }
            if (words.add(prep.alias[w] ?: w)) evidence[pair] = (evidence[pair] ?: 0.0) + idfW
            if (units.add(unit ?: w)) evidenceWords[pair] = (evidenceWords[pair] ?: 0) + 1
        }
        fun candidate(a: Int, b: Int): Boolean =
            posts[a].chatId != posts[b].chatId && abs(posts[a].date - posts[b].date) <= maxGapMs
        for ((w, list) in prep.index) {
            for (x in 0 until list.size) {
                for (y in x + 1 until list.size) {
                    if (candidate(list[x], list[y])) add(list[x], list[y], w)
                }
            }
        }
        // A Latin word of one post spelled in Cyrillic, against the posts that write it so.
        for (i in posts.indices) {
            if (prep.tokens[i].size < STORY_MIN_TOKENS) continue
            for (t in prep.latin[i]) {
                val list = prep.posting[t] ?: continue
                for (j in list) if (j != i && t !in prep.tokens[i] && candidate(i, j)) add(minOf(i, j), maxOf(i, j), t)
            }
        }
        return Shared(shared, evidence, evidenceWords, prep)
    }

    /**
     * Story peers of every post in [input] that belongs to a story of at least
     * [STORY_MIN_CHATS] channels: post key → the other channels' posts, one per chat (the one
     * closest to this post, see [coverage]), oldest first. Posts without a story are absent.
     * The result does not depend on input order. Words only: [coverage] without vectors.
     */
    fun cluster(input: List<StoryPost>): Map<String, List<StoryPeer>> = coverage(input, null)

    /**
     * "Also covered by": [cluster]'s word links, plus — with [vectors] (smart grouping's model)
     * — the links the model proposes and words confirm, the same rule as the digest's
     * ([modelLinks]). The links are grouped into events
     * ([dev.lyo.hortay.data.stories.groupStoryGraph]), and a post's peers are the other chats
     * of its event inside the post's own [STORY_WINDOW_MS], one per chat: the post CLOSEST to
     * this one — directly linked first, then by cosine (with vectors), then by word
     * similarity — not the channel's oldest, which on device was often an older, unrelated
     * post. Every post of one event names the same channels. The list is ordered oldest first.
     *
     * Before (Dec 2026) the model path linked on cosine alone (≥ 0.87 for e5) and took two
     * hops through those links: on the 80-post dump e5 listed 2 191 wrong peers against 115
     * right ones. With model links corroborated by words: e5 (≥ 0.97) 66 right / 0 wrong,
     * EmbeddingGemma (≥ 0.86) 83 / 1, words alone 64 / 0; grouped into events, 70 / 0, 88 / 6
     * and 62 / 0 (the "wrong" ones are a same-event post the hand labels missed).
     *
     * Word links are judged under the digest's [storyTimePenalty] ([wordLink]), inside the
     * [STORY_WINDOW_MS] cut. Without it (until Dec 2026) two trailers 11 h apart sharing only
     * "trailer", "March" and "video" (0.109 raw, 0.027 penalised) put DTF's «Дом у дороги 2»
     * into the «Пацаны» prequel's "Also covered by". The cost, measured on the 964-post device
     * pool: same-story peers more than ~10 h apart (a 13 h-apart second report) are no longer
     * listed.
     */
    fun coverage(input: List<StoryPost>, vectors: StoryVectors?): Map<String, List<StoryPeer>> {
        val prep = prepare(input, STORY_MIN_CHATS) ?: return emptyMap()
        val posts = prep.posts
        val weight = prep.weight

        // 3. Shared rare weight per cross-chat pair inside the window, then the word links.
        val shared = sharedWeights(prep, STORY_WINDOW_MS)
        val links = ArrayList<StoryLink>()
        val direct = HashMap<Int, MutableSet<Int>>()
        val similarity = HashMap<Long, Double>()
        for ((pair, s) in shared.total) {
            val a = (pair / posts.size).toInt()
            val b = (pair % posts.size).toInt()
            similarity[pair] = s / (weight[a] + weight[b] - s)
            val strength = wordLink(prep, shared, a, b, s, storyTimePenalty(posts[a].date - posts[b].date))
            if (strength != null) links += StoryLink(a, b, strength, s, byPicture = false)
        }
        if (vectors != null && vectors.vectors.isNotEmpty()) {
            val taken = HashSet<Long>()
            for (l in links) taken += l.a.toLong() * posts.size + l.b
            for (l in modelLinks(prep, shared, emptyMap(), vectors, taken)) {
                if (abs(posts[l.a].date - posts[l.b].date) <= STORY_WINDOW_MS) links += l
            }
        }
        for (l in links) {
            direct.getOrPut(l.a) { HashSet() } += l.b
            direct.getOrPut(l.b) { HashSet() } += l.a
        }
        val unit = vectors?.quantized
        fun cosine(i: Int, j: Int): Float {
            val vi = unit?.get(posts[i].key) ?: return -2f
            val vj = unit[posts[j].key] ?: return -2f
            return vi.dot(vj)
        }
        fun wordSimilarity(i: Int, j: Int): Double =
            similarity[minOf(i, j).toLong() * posts.size + maxOf(i, j)] ?: 0.0

        // 4. One event per post (the digest's grouping), then every other chat of the event,
        // each by its post closest to this one.
        val result = HashMap<String, List<StoryPeer>>()
        val graph = StoryGraph(posts, prep.tokens, links, anchors(prep), prep.roundup.toList(), subjects(prep))
        val groups = attachToStories(groupStoryGraph(posts.size, links, anchors = graph.anchors, roundups = graph.roundups), graph)
        for (group in groups) {
            for (i in group) {
                val self = posts[i]
                val near = direct[i].orEmpty()
                val peers = group
                    .filter { posts[it].chatId != self.chatId && abs(posts[it].date - self.date) <= STORY_WINDOW_MS }
                    .sortedWith(
                        compareByDescending<Int> { it in near }
                            .thenByDescending { cosine(i, it) }
                            .thenByDescending { wordSimilarity(i, it) }
                            .thenBy { posts[it].date }
                            .thenBy { posts[it].key },
                    )
                    .distinctBy { posts[it].chatId }
                if (peers.size >= STORY_MIN_CHATS - 1) {
                    result[self.key] = peers
                        .sortedWith(compareBy<Int>({ posts[it].date }, { posts[it].key }))
                        .map { StoryPeer(posts[it].key, posts[it].chatId) }
                }
            }
        }
        return result
    }

    /**
     * The link graph the "Головне" digest groups into stories (see
     * `dev.lyo.hortay.data.stories.StoryEngine`). Same tokens, IDF, rare-token index,
     * thresholds and word links ([wordLink]) as [cluster], with three differences, all taken
     * from the production aggregator the clusterer was measured against:
     *  - **Soft time penalty** with a longer reach than the 24 h cut: the similarity is divided
     *    by [storyTimePenalty] (×1 for posts close together, up to ×[STORY_TIME_PENALTY_MAX]
     *    after ~8 h), and only pairs further apart than [STORY_DIGEST_HARD_CAP_MS] never link.
     *    A story that develops over a morning keeps its later reports; two unrelated stories
     *    a day apart that happen to share a place name need four times the similarity.
     *  - **Same-picture evidence**: two posts of different chats whose first pictures hash
     *    within [STORY_PICTURE_MAX_HAMMING] bits ([pictureHashes], a 64-bit dHash per post
     *    key) link even under the text threshold, as long as they still share
     *    [STORY_PICTURE_MIN_SHARED_WEIGHT] of rare weight — a reposted photograph with a
     *    one-line caption is the commonest way a story reaches a second channel, and the
     *    weight floor keeps a stock picture from gluing two stories together.
     *  - The result is the pair graph, not peers: grouping into disjoint stories, with
     *    stable ids across passes, is the digest's job.
     *
     * With [vectors] (smart grouping's on-device model is installed) the model may PROPOSE
     * more links, never decide them alone — see [modelLinks]. Without vectors, or with none
     * of the posts embedded, the graph is exactly the word-matching one.
     *
     * Not thread-safe, like [cluster].
     */
    fun storyGraph(
        input: List<StoryPost>,
        pictureHashes: Map<String, Long> = emptyMap(),
        vectors: StoryVectors? = null,
    ): StoryGraph {
        val prep = prepare(input, minPosts = 2)
            ?: return StoryGraph(input.distinctBy { it.key }.sortedBy { it.key }, emptyList(), emptyList())
        val posts = prep.posts
        val weight = prep.weight
        val shared = sharedWeights(prep, STORY_DIGEST_HARD_CAP_MS)
        val links = ArrayList<StoryLink>()
        for ((pair, s) in shared.total) {
            val a = (pair / posts.size).toInt()
            val b = (pair % posts.size).toInt()
            val penalty = storyTimePenalty(posts[a].date - posts[b].date)
            val similarity = s / (weight[a] + weight[b] - s) / penalty
            val evidence = shared.evidenceOf(pair)
            val textLink = wordLink(prep, shared, a, b, s, penalty)
            val byText = textLink != null
            val byPicture = !byText && evidence >= STORY_PICTURE_MIN_SHARED_WEIGHT && samePicture(
                pictureHashes[posts[a].key],
                pictureHashes[posts[b].key],
            )
            if (byText || byPicture) {
                links += StoryLink(a, b, textLink ?: max(similarity, STORY_SIMILARITY_THRESHOLD), s, byPicture)
            }
        }
        if (vectors != null && vectors.vectors.isNotEmpty()) {
            val taken = HashSet<Long>(links.size * 2)
            for (l in links) taken += l.a.toLong() * posts.size + l.b
            links += modelLinks(prep, shared, pictureHashes, vectors, taken)
        }
        links.sortWith(compareBy<StoryLink>({ it.a }, { it.b }))
        return StoryGraph(posts, prep.tokens, links, anchors(prep), prep.roundup.toList(), subjects(prep))
    }

    /** Each post's subject (`Prepared.subject`), for [StoryGraph.subjects]. */
    private fun subjects(prep: Prepared): List<String?> = prep.posts.indices.map { prep.subject(it) }

    /**
     * Each post's words that can tie it to a story ([StoryGraph.anchors]): its tokens and the
     * Cyrillic spelling of its Latin words ([latinTokens]), minus words that are routine at
     * the post's time (`isGeneric`) and minus words in more than a quarter of the posts — each
     * as its evidence unit (`Prepared.unit`), so a name of several words is one anchor.
     */
    private fun anchors(prep: Prepared): List<Set<String>> {
        val maxDf = max(2.0, prep.tokens.count { it.isNotEmpty() } / 4.0)
        return prep.posts.indices.map { i ->
            val out = HashSet<String>()
            val at = prep.posts[i].date
            val lead = prep.lead[i]
            for (t in prep.tokens[i]) if ((prep.df[t] ?: 0) <= maxDf && !prep.isGeneric(t, at, t in lead)) out += prep.unit(t)
            for (t in prep.latin[i]) if ((prep.df[t] ?: 0) <= maxDf && !prep.isGeneric(t, at)) out += prep.unit(t)
            out
        }
    }

    /**
     * Tokens of the post's Latin-script words spelled in Cyrillic ([transliterateLatin]), each → the Latin token it spells.
     * Links and @handles are left out: a channel's handle is its signature, not the story.
     */
    private fun latinTokens(post: StoryPost): Map<String, String> {
        val text = post.text.lineSequence().filterNot { isNameListLine(it.trim()) }.joinToString("\n")
        val plain = MENTION_REGEX.replace(URL_REGEX.replace(text, " "), " ")
        val out = HashMap<String, String>()
        for (m in LATIN_WORD.findAll(plain)) {
            val lat = storyLineTokenList(m.value).singleOrNull()
            val cyr = transliterateLatin(m.value)?.let { storyLineTokenList(it).singleOrNull() }
            if (lat != null && cyr != null) out.putIfAbsent(cyr, lat)
        }
        return out
    }

    /**
     * Links the embedding model proposes and the post's own words, picture and time confirm.
     *
     * Embedding cosine alone cannot tell the same event from a lookalike: on a week of the
     * production aggregator's posts (nyan, `relation.py`) same-event pairs and pairs that
     * merely share a template overlapped almost entirely (AUC 0.70), and the most similar
     * pair of the week, at 0.984, was two different nights of explosions over Kyiv. So the
     * cosine only nominates a pair ([StoryVectors.candidateThreshold], set per model for
     * recall), and the pair links only when, on top of that:
     *  - the posts are of different chats (as every link) and at most
     *    [STORY_MODEL_WINDOW_MS] apart — "explosions over Kyiv" is written the same way every
     *    night;
     *  - and either their words corroborate it — shared rare weight in words that are NOT
     *    routine around the pair (`isGeneric`: no burst) of at least
     *    [STORY_MODEL_MIN_SHARED_WEIGHT] × [storyTimePenalty] from at least
     *    [STORY_MODEL_MIN_EVIDENCE_WORDS] distinct words (two genuinely rare words: a place, a
     *    name, a figure; the bar rises with the gap, as nyan's sigmoid time
     *    penalty) and a time-penalised weighted Jaccard of at least
     *    [STORY_MODEL_MIN_SIMILARITY] — or the same picture does ([samePicture]).
     *
     * Shared words count across scripts here as in the word links ([sharedWeights]): a
     * Latin-script name is also matched in its Cyrillic spelling ([transliterateLatin]), so
     * "Zelensky … NATO … 155" in an English post meets "Зеленський … НАТО … 155" in a Ukrainian
     * one. Numbers match across languages as they are.
     *
     * The link carries the posts' word similarity, which is below the text threshold, so
     * [dev.lyo.hortay.data.stories.groupStoryGraph] applies model links after every text and
     * picture link, and its density rule still decides whether two groups merge.
     *
     * **One exception, per model** ([StoryVectors.crossScriptLinkThreshold], set only for
     * BGE-M3): a pair written in two different scripts (`Prepared.crossScriptLinkable`: one
     * post in Latin and one in Cyrillic, each holding [STORY_CROSS_SCRIPT_MIN_SHARE] of its
     * letters — never Ukrainian and Russian, one script, where the same-template lookalikes
     * live, never a script the measurement didn't cover, never a one-language post made
     * mostly of Latin tickers or names) links on its cosine alone at or above that threshold, marked
     * [StoryLink.crossScript]; groupStoryGraph lets such a link merge past its density and
     * anchor checks. Two languages share only names and figures, so the word bars above and
     * the group checks kept these pairs apart however close their vectors. Measured (Dec 07
     * dump, 1 492 posts, 274 labelled same-event pairs, 36 cross-language) through the whole
     * engine: BGE-M3 at 0.64 alone 184 pairs together, 18 cross-language; with the rule at
     * 0.72, 190 and 20, no wrong merge either way. A hand review of all 57 cross-script pairs
     * at ≥ 0.70 found none wrong at ≥ 0.72; below it, two different daily crypto price
     * roundups.
     *
     * Measured (Dec 2026, the 80-post dump of the word-matching measurement, 33 posts
     * hand-labelled into 6 stories, grouped as the digest groups): words alone put 21 of
     * the 33 into a story of 3+ channels with no wrong post; with EmbeddingGemma at 0.86 and
     * these bars, 24 with none wrong. A floor of 3.0 instead of 4.0 let e5 at 0.95 put 19
     * wrong posts into stories (MiG-31 strikes with a car crash, two Hegseth posts with an
     * unrelated aid package) — rare-word corroboration is what keeps a high cosine honest.
     */
    private fun modelLinks(
        prep: Prepared,
        shared: Shared,
        pictureHashes: Map<String, Long>,
        sv: StoryVectors,
        taken: Set<Long>,
    ): List<StoryLink> {
        val posts = prep.posts
        val unit = sv.quantized
        val order = posts.indices
            .filter { prep.tokens[it].size >= STORY_MIN_TOKENS && unit[posts[it].key] != null }
            .sortedWith(compareBy<Int>({ posts[it].date }, { it }))
        // The model's link for one pair [gap] ms apart, or null: same chat, already linked,
        // below the model's candidate cosine, or not confirmed by words or the picture. The
        // cheap checks come first; the cosine is an int8 dot product of unit vectors (StoryVectors.quantized).
        fun modelLink(i: Int, j: Int, gap: Long, cosine: Float, bar: Float): StoryLink? {
            if (cosine < bar) return null
            val a = minOf(i, j)
            val b = maxOf(i, j)
            val pair = a.toLong() * posts.size + b
            if (pair in taken) return null
            val penalty = storyTimePenalty(gap)
            val s = shared.total[pair] ?: 0.0
            val evidence = shared.evidenceOf(pair)
            val (wa, wb) = if (prep.crossScript(a, b)) {
                prep.comparableWeight(a, b) to prep.comparableWeight(b, a)
            } else {
                prep.weight[a] to prep.weight[b]
            }
            val union = wa + wb - s
            val similarity = if (s > 0.0) min(1.0, if (union > 0.0) s / union else 1.0) / penalty else 0.0
            val byWords = evidence >= STORY_MODEL_MIN_SHARED_WEIGHT * penalty && similarity >= STORY_MODEL_MIN_SIMILARITY &&
                shared.evidenceWordsOf(pair) >= STORY_MODEL_MIN_EVIDENCE_WORDS
            val byPicture = !byWords && samePicture(pictureHashes[posts[a].key], pictureHashes[posts[b].key])
            if (byWords || byPicture) return StoryLink(a, b, similarity, s, byPicture, byModel = true)
            val crossBar = sv.crossScriptLinkThreshold
            val byScript = crossBar != null && cosine >= crossBar && prep.crossScriptLinkable(a, b)
            return if (byScript) StoryLink(a, b, similarity, s, byPicture = false, byModel = true, crossScript = true) else null
        }
        val out = ArrayList<StoryLink>()
        for (x in order.indices) {
            val i = order[x]
            val vi = unit.getValue(posts[i].key)
            for (y in x + 1 until order.size) {
                val j = order[y]
                // Sorted by date: once j is past i's window, so is everything after it.
                val gap = posts[j].date - posts[i].date
                if (gap > STORY_MODEL_WINDOW_MS) break
                if (posts[i].chatId != posts[j].chatId) {
                    val cosine = vi.dot(unit.getValue(posts[j].key))
                    modelLink(i, j, gap, cosine, sv.candidateThreshold)?.let { out += it }
                }
            }
        }
        return out
    }
}

/** Halfway between two dates, without overflow. */
private fun midpoint(a: Long, b: Long): Long = a / 2 + b / 2 + (a % 2 + b % 2) / 2

/**
 * How often words were used before the current pass ([StoryTermHistory]): per token, the
 * number of posts that used it, and the number of posts seen. Read by [StoryClusterer]'s
 * burst test as part of "usual".
 */
internal class StoryBackground(val df: Map<String, Double>, val total: Double) {
    companion object {
        val EMPTY = StoryBackground(emptyMap(), 0.0)
    }
}

/**
 * Post vectors from smart grouping's on-device model for [StoryClusterer.storyGraph]: post
 * key → unit vector, the cosine at which the model nominates a pair
 * ([dev.lyo.hortay.data.embed.EmbeddingModel.storyCandidateThreshold]), and the model's
 * cross-script rule, if it has one.
 */
internal class StoryVectors(
    val vectors: Map<String, FloatArray>,
    val candidateThreshold: Float,
    /**
     * Cosine at which a pair in two different scripts links without word or picture
     * confirmation ([dev.lyo.hortay.data.embed.EmbeddingModel.crossScriptLinkThreshold]), or
     * null: every model link must be confirmed (`StoryClusterer.modelLinks`).
     */
    val crossScriptLinkThreshold: Float? = null,
) {
    /**
     * [vectors] at unit length ([SmartSimilarity.unit]: the engine's own vectors as they are),
     * computed once, so the pair loops compare by a Float dot product.
     */
    val unit: Map<String, FloatArray> by lazy { vectors.mapValues { SmartSimilarity.unit(it.value) } }

    /**
     * [unit] at 8 bits a component ([QuantizedVector], as the embedding cache keeps them): the
     * pair loop of [StoryClusterer] `modelLinks` compares by an integer dot product. On the JVM
     * it is 2.3× faster than the Float one, and the nominated pairs are the float32 ones at
     * Jaccard 0.99 (measured on 1 492 EmbeddingGemma vectors, see [QuantizedVector]).
     */
    val quantized: Map<String, QuantizedVector> by lazy { unit.mapValues { QuantizedVector.of(it.value) } }
}

/** Posts further apart than this never get a model-proposed link ([StoryClusterer.storyGraph]). */
internal const val STORY_MODEL_WINDOW_MS = 12L * 60 * 60 * 1000

/**
 * Rare weight a model-proposed pair must share, before the time penalty — counted without the
 * routine vocabulary (`isGeneric`): "загинула людина, ще одна поранена" is how
 * every strike is reported, so it corroborates nothing.
 */
internal const val STORY_MODEL_MIN_SHARED_WEIGHT = 4.0

/**
 * Distinct rare, non-routine words a model-proposed pair must share, on top
 * of [STORY_MODEL_MIN_SHARED_WEIGHT]. The weight floor meant "two or so rare words", but IDF
 * grows with the pool: over a 444-channel feed (Dec 2026) one word weighs 6–7, and a TON
 * wallet story took in an unrelated post on AI models breaking encryption on the model's
 * cosine and a single shared word. Free on the 80-post dump (words / Gemma / e5 unchanged).
 */
internal const val STORY_MODEL_MIN_EVIDENCE_WORDS = 2

/** Time-penalised weighted Jaccard a model-proposed pair must still reach. */
internal const val STORY_MODEL_MIN_SIMILARITY = 0.03

private val LATIN_DIGRAPHS: List<Pair<String, String>> = listOf(
    "shch" to "щ", "zh" to "ж", "kh" to "х", "ts" to "ц", "ch" to "ч", "sh" to "ш", "th" to "т",
    "ph" to "ф", "yu" to "ю", "iu" to "ю", "ya" to "я", "ia" to "я", "ye" to "е",
)

/** Cyrillic for a..z, one entry per letter. */
private val LATIN_LETTERS: List<String> = listOf(
    "а", "б", "к", "д", "е", "ф", "г", "г", "и", "й", "к", "л", "м",
    "н", "о", "п", "к", "р", "с", "т", "у", "в", "в", "кс", "и", "з",
)

/**
 * [text] with its Latin letters spelled in Cyrillic, close to the official Ukrainian
 * romanisation read backwards ("Kyiv" → "киив", "Kharkiv" → "харкив", "Zelensky" →
 * "зеленски"), or null when it has no Latin letter. URLs are removed first. Only good for
 * matching after [normalizeStorySpelling] and stemming, which fold the rest; inflected
 * forms ("у Харкові") and names spelled by sound in English ("Trump" / "Трамп") stay apart.
 */
internal fun transliterateLatin(text: String): String? {
    if (text.none { it in 'a'..'z' || it in 'A'..'Z' }) return null
    val s = URL_REGEX.replace(text.lowercase(), " ")
    val out = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c !in 'a'..'z') {
            out.append(c)
            i++
            continue
        }
        val digraph = LATIN_DIGRAPHS.firstOrNull { s.startsWith(it.first, i) }
        if (digraph != null) {
            out.append(digraph.second)
            i += digraph.first.length
        } else {
            out.append(LATIN_LETTERS[c - 'a'])
            i++
        }
    }
    return out.toString()
}

/** One link of a [StoryGraph]: posts [a] < [b] (indices into [StoryGraph.posts]). */
internal class StoryLink(
    val a: Int,
    val b: Int,
    /** Time-penalised weighted Jaccard; a picture link is raised to the text threshold. */
    val similarity: Double,
    /** Summed IDF of the rare tokens the two posts share. */
    val shared: Double,
    /** Linked by the same picture, not by the text alone. */
    val byPicture: Boolean,
    /** Proposed by the embedding model and confirmed by words or picture ([StoryClusterer.storyGraph]). */
    val byModel: Boolean = false,
    /**
     * Linked by the model's cosine alone across two scripts ([StoryVectors.crossScriptLinkThreshold]):
     * neither words nor picture confirmed it, [similarity] may be 0. Merges groups past the
     * density and anchor checks ([dev.lyo.hortay.data.stories.groupStoryGraph]).
     */
    val crossScript: Boolean = false,
)

/**
 * The digest's view of the pool: posts in key order, each one's token set (footers removed,
 * empty for posts too short to take part), and the links between them.
 */
internal class StoryGraph(
    val posts: List<StoryPost>,
    val tokens: List<Set<String>>,
    val links: List<StoryLink>,
    /**
     * Per post, the words that can tie it to a story: nothing routine at its time, nothing in
     * more than a quarter of the posts, Latin words also in Cyrillic.
     * [dev.lyo.hortay.data.stories.groupStoryGraph] merges two groups only around one of them.
     */
    val anchors: List<Set<String>> = emptyList(),
    /**
     * Per post, a digest of several events: [storyIsRoundup] by shape, confirmed by its
     * content (`StoryClusterer.digests`). Such a post may join a story as a leaf, never bridge
     * two ([dev.lyo.hortay.data.stories.groupStoryGraph]) nor join one in the second pass
     * ([dev.lyo.hortay.data.stories.attachToStories]), never counts as a source and never heads
     * a story.
     */
    val roundups: List<Boolean> = emptyList(),
    /**
     * Per post, its subject ([StoryClusterer] `Prepared.subject`): the most widely shared name
     * of its lead, or null. A post joins a formed story in the second pass only when the
     * story's core carries it.
     */
    val subjects: List<String?> = emptyList(),
)

/** Posts further apart than this never link in the digest ([StoryClusterer.storyGraph]). */
internal const val STORY_DIGEST_HARD_CAP_MS = 36L * 60 * 60 * 1000

/** Hours of gap at which the digest's time penalty is halfway to its maximum. */
internal const val STORY_TIME_SHIFT_HOURS = 6.0

/** Largest divisor the time penalty applies to a pair's similarity. */
internal const val STORY_TIME_PENALTY_MAX = 4.0

/** Two dHashes this close (in bits) are the same picture, re-encoded. */
internal const val STORY_PICTURE_MAX_HAMMING = 6

/** Rare weight in non-routine words a same-picture pair must still share to link. */
internal const val STORY_PICTURE_MIN_SHARED_WEIGHT = 3.0

/**
 * The digest's soft time penalty: `1 + sigmoid(Δh − 6) × 3`. About ×1 for posts within a few
 * hours, ×2.5 at 6 h, ×3.6 at 8 h, approaching ×[STORY_TIME_PENALTY_MAX].
 */
internal fun storyTimePenalty(deltaMs: Long): Double {
    val hours = abs(deltaMs) / 3_600_000.0
    val sigmoid = 1.0 / (1.0 + exp(-(hours - STORY_TIME_SHIFT_HOURS)))
    return 1.0 + sigmoid * (STORY_TIME_PENALTY_MAX - 1.0)
}

/** True when both hashes exist and differ in at most [STORY_PICTURE_MAX_HAMMING] bits. */
internal fun samePicture(a: Long?, b: Long?): Boolean =
    a != null && b != null && java.lang.Long.bitCount(a xor b) <= STORY_PICTURE_MAX_HAMMING

/**
 * A [StoryClusterer] whose cache belongs to one account session, resettable from the main
 * thread without ever waiting on a running pass.
 *
 * A pass over a big feed is long and not cancellable, and it holds this object's monitor
 * for its whole length (the monitor keeps the clusterer's cache single-threaded). Taking
 * that monitor from the main thread to clear the cache at logout could freeze the UI for
 * the rest of the pass. Instead [reset] only bumps an atomic generation: the next pass of
 * the new generation clears the cache under the monitor before it runs, and a pass captured
 * under an older generation returns null — before it starts or after it finishes —
 * so the previous account's peers are never published.
 */
internal class SessionStoryClusterer(private val clusterer: StoryClusterer = StoryClusterer()) {

    private val generation = AtomicLong(0L)

    // Generation the cache was filled under; guarded by this object's monitor.
    private var cacheGeneration = 0L

    /** The current session generation; capture it together with the feed a pass will read. */
    val currentGeneration: Long get() = generation.get()

    /** Start a new session generation and return it. Never blocks; callable from any thread. */
    fun reset(): Long = generation.incrementAndGet()

    /**
     * Story peers of [input] (see [StoryClusterer.cluster]), or null when [passGeneration] is
     * no longer current — the result belongs to a session that has ended and must be dropped.
     */
    fun cluster(input: List<StoryPost>, passGeneration: Long): Map<String, List<StoryPeer>>? =
        synchronized(this) {
            if (passGeneration != generation.get()) return@synchronized null
            if (cacheGeneration != passGeneration) {
                clusterer.clear()
                cacheGeneration = passGeneration
            }
            val peers = clusterer.cluster(input)
            peers.takeIf { passGeneration == generation.get() }
        }
}
