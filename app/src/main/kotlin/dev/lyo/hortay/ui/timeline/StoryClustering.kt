package dev.lyo.hortay.ui.timeline

import androidx.compose.runtime.Immutable
import dev.lyo.hortay.data.embed.SmartSimilarity
import dev.lyo.hortay.data.stories.StoryTermHistory
import dev.lyo.hortay.data.stories.groupStoryGraph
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
private val YEAR_REGEX = Regex("""20\d\d""")
private val LATIN_WORD = Regex("""[A-Za-z]+""")
private val MENTION_REGEX = Regex("""@\w+""")

/**
 * Folds Ukrainian and Russian spellings of the same word onto one form, so a name or term
 * written by a Ukrainian channel and by a Russian one can meet after stemming
 * ("Укренерго" / "Укрэнерго", "Сирський" / "Сырский", "Ізраїль" / "Израиль"). Expects
 * lower-cased text: і, ї, ы, й → и; є, э, ё → е; ґ → г; ъ, ь and apostrophes (', ʼ, ’) are
 * dropped. Dropping the apostrophe also keeps "об'єкт" one word instead of two fragments.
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
            else -> out.append(c)
        }
    }
    return out.toString()
}

/**
 * Tokens of one line: lower-cased, spelling-normalised ([normalizeStorySpelling]) words of
 * at least four characters cut to a six-character stem (a cheap fold of Slavic inflection:
 * "обстрілу" / "обстріли" → "обстри"), plus numbers of two or more digits prefixed with `#`
 * so they never collide with a word. Years (20xx) are dropped — every post of the year
 * carries one. URLs are removed first, before the normalisation can touch them.
 *
 * The normalisation runs here and not later, so every consumer of tokens (the token cache,
 * [storyTokens], the IDF and the pair scoring) sees the same form of every word. Footer
 * detection ([footerLines]) compares whole raw lines and needs no normalisation.
 */
internal fun storyLineTokens(line: String): Set<String> {
    val out = HashSet<String>()
    val cleaned = normalizeStorySpelling(URL_REGEX.replace(line.lowercase(), " "))
    for (match in WORD_REGEX.findAll(cleaned)) {
        val w = match.value
        if (w.all { it.isDigit() }) {
            if (w.length >= MIN_NUMBER_CHARS && !YEAR_REGEX.matches(w)) out += "#$w"
        } else if (w.length >= MIN_WORD_CHARS) {
            val stem = w.take(STEM_CHARS)
            if (stem !in STOP_STEMS) out += stem
        }
    }
    return out
}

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

    private class CachedPost(val version: Long, val textHash: Int, val lines: List<Pair<String, Set<String>>>) {
        /**
         * [latinTokens] of the post, computed on first use (the anchors and the model pass ask
         * every pass). With the Float dot product of unit vectors in [modelLinks], this cut a
         * warm [storyGraph] with vectors over the Dec 2026 device dumps (~440 posts) from
         * 980 / 350 / 200 ms to 170 / 60 / 40 ms on the JVM, links and anchors unchanged.
         */
        var latin: Set<String>? = null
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

    private fun linesOf(post: StoryPost): List<Pair<String, Set<String>>> {
        val hash = post.text.hashCode()
        val hit = cache[post.key]
        if (hit != null && hit.version == post.version && hit.textHash == hash) return hit.lines
        tokenisedCount++
        val lines = post.text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !isNameListLine(it) }
            .distinct()
            .map { it to storyLineTokens(it) }
            // A line without tokens can neither match nor, as a footer, remove anything.
            .filter { it.second.isNotEmpty() }
            .toList()
        cache[post.key] = CachedPost(post.version, hash, lines)
        return lines
    }

    /** [latinTokens] of [post], from the token cache when the post is in it. */
    private fun latinOf(post: StoryPost): Set<String> {
        val hit = cache[post.key]
        if (hit == null || hit.version != post.version || hit.textHash != post.text.hashCode()) return latinTokens(post)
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
    ) {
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
        fun isGeneric(token: String, at: Long): Boolean {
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
            return local.toDouble() / localTotal < STORY_BURST_RATIO * away / awayTotal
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
        val posts = input.distinctBy { it.key }.sortedBy { it.key }
        if (posts.size < minPosts) return null
        val lines = posts.map { linesOf(it) }

        // 1. Footers per chat, then each post's token set without them.
        val footers = footerLines(posts.indices.map { i -> posts[i].chatId to lines[i].mapTo(HashSet()) { it.first } })
        val tokens = posts.indices.map { i ->
            val footer = footers[posts[i].chatId].orEmpty()
            val out = HashSet<String>()
            for ((line, lineTokens) in lines[i]) if (line !in footer) out += lineTokens
            out
        }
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
        for (i in posts.indices) {
            if (tokens[i].size < STORY_MIN_TOKENS) continue
            var sum = 0.0
            for (w in tokens[i]) {
                sum += idf[w] ?: 0.0
                val d = df[w] ?: 0
                if (d >= 2 && d <= rareCap) index.getOrPut(w) { ArrayList() } += i
            }
            weight[i] = sum
        }
        val dates = posts.indices.filter { tokens[it].isNotEmpty() }.map { posts[it].date }.toLongArray().also { it.sort() }
        val byToken = HashMap<String, MutableList<Long>>()
        for (i in posts.indices) {
            for (w in tokens[i]) if ((df[w] ?: 0) >= 2) byToken.getOrPut(w) { ArrayList() } += posts[i].date
        }
        val tokenDates = byToken.mapValues { (_, list) -> list.toLongArray().also { it.sort() } }
        val hist = history()
        val background = if (hist == null || dates.isEmpty()) StoryBackground.EMPTY else hist.background(dates.first())
        hist?.observe(posts.map { it.date }, tokens)
        return Prepared(posts, tokens, weight, index, idf, df, rareCap, dates, tokenDates, background)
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
    ) {
        fun evidenceOf(pair: Long): Double = evidence[pair] ?: 0.0
        fun evidenceWordsOf(pair: Long): Int = evidenceWords[pair] ?: 0
    }

    /** A word link's evidence: [STORY_MIN_EVIDENCE_WEIGHT] of shared rare words that are not routine (`isGeneric`). */
    private fun wordEvidence(prep: Prepared, shared: Shared, a: Int, b: Int): Boolean =
        shared.evidenceOf(a.toLong() * prep.posts.size + b) >= STORY_MIN_EVIDENCE_WEIGHT

    /**
     * Strength of the word link between posts [a] < [b] sharing [s] of rare weight, or null
     * when words don't link them. [penalty] divides both ratios: [storyTimePenalty] of the
     * pair's gap — the digest and "Also covered by" judge time alike.
     *
     * Either path needs [STORY_MIN_SHARED_WEIGHT] and [STORY_MIN_EVIDENCE_WEIGHT]:
     *  - **similarity** (weighted Jaccard) ≥ [STORY_SIMILARITY_THRESHOLD] — two re-wordings of
     *    similar length; the link is that similarity;
     *  - **containment** (shared ÷ the smaller post's weight) ≥ [STORY_CONTAINMENT_THRESHOLD]
     *    with [STORY_CONTAINMENT_MIN_SHARED_WEIGHT] and [STORY_CONTAINMENT_MIN_EVIDENCE_WORDS]
     *    — a short report inside a long one, which Jaccard can't see; the link enters at the
     *    threshold strength, so it never outranks a real similarity link in grouping.
     */
    private fun wordLink(prep: Prepared, shared: Shared, a: Int, b: Int, s: Double, penalty: Double): Double? {
        if (s < STORY_MIN_SHARED_WEIGHT || !wordEvidence(prep, shared, a, b)) return null
        val weight = prep.weight
        val similarity = s / (weight[a] + weight[b] - s) / penalty
        if (similarity >= STORY_SIMILARITY_THRESHOLD) return similarity
        val containment = s / min(weight[a], weight[b]) / penalty
        val contained = containment >= STORY_CONTAINMENT_THRESHOLD &&
            s >= STORY_CONTAINMENT_MIN_SHARED_WEIGHT &&
            shared.evidenceWordsOf(a.toLong() * prep.posts.size + b) >= STORY_CONTAINMENT_MIN_EVIDENCE_WORDS
        return if (contained) STORY_SIMILARITY_THRESHOLD else null
    }

    private fun sharedWeights(prep: Prepared, maxGapMs: Long): Shared {
        val posts = prep.posts
        val shared = HashMap<Long, Double>()
        val evidence = HashMap<Long, Double>()
        val evidenceWords = HashMap<Long, Int>()
        for ((w, list) in prep.index) {
            val idfW = prep.idf[w] ?: 0.0
            for (x in 0 until list.size) {
                for (y in x + 1 until list.size) {
                    val a = list[x]
                    val b = list[y]
                    val candidate = posts[a].chatId != posts[b].chatId &&
                        abs(posts[a].date - posts[b].date) <= maxGapMs
                    if (candidate) {
                        val pair = a.toLong() * posts.size + b
                        shared[pair] = (shared[pair] ?: 0.0) + idfW
                        if (!prep.isGeneric(w, midpoint(posts[a].date, posts[b].date))) {
                            evidence[pair] = (evidence[pair] ?: 0.0) + idfW
                            evidenceWords[pair] = (evidenceWords[pair] ?: 0) + 1
                        }
                    }
                }
            }
        }
        return Shared(shared, evidence, evidenceWords)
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
        val unit = vectors?.unit
        fun cosine(i: Int, j: Int): Float {
            val vi = unit?.get(posts[i].key) ?: return -2f
            val vj = unit[posts[j].key] ?: return -2f
            return SmartSimilarity.dot(vi, vj)
        }
        fun wordSimilarity(i: Int, j: Int): Double =
            similarity[minOf(i, j).toLong() * posts.size + maxOf(i, j)] ?: 0.0

        // 4. One event per post (the digest's grouping), then every other chat of the event,
        // each by its post closest to this one.
        val result = HashMap<String, List<StoryPeer>>()
        for (group in groupStoryGraph(posts.size, links, anchors = anchors(prep))) {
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
        return StoryGraph(posts, prep.tokens, links, anchors(prep))
    }

    /**
     * Each post's words that can tie it to a story ([StoryGraph.anchors]): its tokens and the
     * Cyrillic spelling of its Latin words ([latinTokens]), minus words that are routine at
     * the post's time (`isGeneric`) and minus words in more than a quarter of the posts.
     */
    private fun anchors(prep: Prepared): List<Set<String>> {
        val maxDf = max(2.0, prep.tokens.count { it.isNotEmpty() } / 4.0)
        return prep.posts.indices.map { i ->
            val out = HashSet<String>()
            val at = prep.posts[i].date
            for (t in prep.tokens[i]) if ((prep.df[t] ?: 0) <= maxDf && !prep.isGeneric(t, at)) out += t
            for (t in latinOf(prep.posts[i])) if ((prep.df[t] ?: 0) <= maxDf && !prep.isGeneric(t, at)) out += t
            out
        }
    }

    /**
     * Tokens of the post's Latin-script words, spelled in Cyrillic ([transliterateLatin]).
     * Links and @handles are left out: a channel's handle is its signature, not the story.
     */
    private fun latinTokens(post: StoryPost): Set<String> {
        val text = post.text.lineSequence().filterNot { isNameListLine(it.trim()) }.joinToString("\n")
        val plain = MENTION_REGEX.replace(URL_REGEX.replace(text, " "), " ")
        val words = LATIN_WORD.findAll(plain).joinToString(" ") { it.value }
        return transliterateLatin(words)?.let { storyTokens(it) }.orEmpty()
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
     * Shared words count across scripts here (and only here): a Latin-script name is also
     * matched in its Cyrillic spelling ([transliterateLatin]), so "Zelensky … NATO … 155" in
     * an English post meets "Зеленський … НАТО … 155" in a Ukrainian one. Numbers match
     * across languages as they are.
     *
     * The link carries the posts' word similarity, which is below the text threshold, so
     * [dev.lyo.hortay.data.stories.groupStoryGraph] applies model links after every text and
     * picture link, and its density rule still decides whether two groups merge.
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
        val unit = sv.unit
        val order = posts.indices
            .filter { prep.tokens[it].size >= STORY_MIN_TOKENS && unit[posts[it].key] != null }
            .sortedWith(compareBy<Int>({ posts[it].date }, { it }))
        fun latinTokens(i: Int): Set<String> = latinOf(posts[i])
        // Generic words are no evidence in any script ("drone" / "дрон").
        // Weight and number of the words shared only across scripts.
        fun crossScript(a: Int, b: Int): Pair<Double, Int> {
            val at = midpoint(posts[a].date, posts[b].date)
            var sum = 0.0
            var words = 0
            for ((x, y) in listOf(a to b, b to a)) {
                for (t in latinTokens(x)) {
                    if (t in prep.tokens[y] && t !in prep.tokens[x] && (prep.df[t] ?: 0) + 1 <= prep.rareCap &&
                        !prep.isGeneric(t, at)
                    ) {
                        sum += prep.idf[t] ?: 0.0
                        words++
                    }
                }
            }
            return sum to words
        }
        // The model's link for one pair [gap] ms apart, or null: same chat, already linked,
        // below the model's candidate cosine, or not confirmed by words or the picture. The
        // cheap checks come first; the cosine is a Float dot product of unit vectors.
        fun modelLink(i: Int, j: Int, gap: Long, vi: FloatArray): StoryLink? {
            if (posts[i].chatId == posts[j].chatId) return null
            val a = minOf(i, j)
            val b = maxOf(i, j)
            val pair = a.toLong() * posts.size + b
            if (pair in taken) return null
            if (SmartSimilarity.dot(vi, unit.getValue(posts[j].key)) < sv.candidateThreshold) return null
            val penalty = storyTimePenalty(gap)
            val (cross, crossWords) = crossScript(a, b)
            val s = (shared.total[pair] ?: 0.0) + cross
            val evidence = shared.evidenceOf(pair) + cross
            val similarity = if (s > 0.0) s / (prep.weight[a] + prep.weight[b] - s) / penalty else 0.0
            val byWords = evidence >= STORY_MODEL_MIN_SHARED_WEIGHT * penalty && similarity >= STORY_MODEL_MIN_SIMILARITY &&
                shared.evidenceWordsOf(pair) + crossWords >= STORY_MODEL_MIN_EVIDENCE_WORDS
            val byPicture = !byWords && samePicture(pictureHashes[posts[a].key], pictureHashes[posts[b].key])
            return if (byWords || byPicture) StoryLink(a, b, similarity, s, byPicture, byModel = true) else null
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
                modelLink(i, j, gap, vi)?.let { out += it }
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
 * key → unit vector, and the cosine at which the model nominates a pair
 * ([dev.lyo.hortay.data.embed.EmbeddingModel.storyCandidateThreshold]).
 */
internal class StoryVectors(val vectors: Map<String, FloatArray>, val candidateThreshold: Float) {
    /**
     * [vectors] at unit length ([SmartSimilarity.unit]: the engine's own vectors as they are),
     * computed once, so the pair loops compare by a Float dot product.
     */
    val unit: Map<String, FloatArray> by lazy { vectors.mapValues { SmartSimilarity.unit(it.value) } }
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
