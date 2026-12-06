package dev.lyo.hortay.data.topics

/**
 * What the classifier reads about one channel — all of it already on the device: its name,
 * @username, "about" text when known (guest mode reads it off the channel page; signed in,
 * TDLib keeps it only after the info card was opened, so it is usually absent) and the text
 * of its recent posts in the feed pool.
 */
data class ChannelTopicText(
    val title: String,
    val username: String? = null,
    val description: String? = null,
    val posts: List<String> = emptyList(),
)

/**
 * Picks 0–2 [ChannelTopic]s for a channel from [TopicLexicon] cue words. Pure and offline; a
 * few milliseconds for a channel with 30 posts.
 *
 * Scoring per topic:
 *  - **Profile** — distinct cue words in the title / @username (× [TITLE_WEIGHT], at most
 *    [PROFILE_CAP] counted; @username also matches glued fragments like "cointelegraph") and
 *    in the about text (× 1, at most [PROFILE_CAP]). What a channel calls itself is the
 *    strongest evidence.
 *  - **Posts** — the share of recent posts that carry the topic's words: a post with two or
 *    more cue words counts 1, with one counts ½; divided by at least [MIN_POST_DENOMINATOR]
 *    posts, so one lucky post can't decide a thin channel. Weighted × [POST_WEIGHT]. Only the
 *    words the channel uses markedly more than the whole pool of channels count
 *    ([distinctiveWords]): a word every channel writes says nothing about any of them.
 *  - **News** gains [NEWS_SPREAD_BONUS] when the posts spread over two or more of war,
 *    politics and economy — a general news channel has no vocabulary of its own.
 *  - **Local** is decided apart: a place in the title or @username, and no national or
 *    international word in the profile ("Kyiv Post — Ukraine's Global Voice" stays News).
 *
 * The top topic is kept when it scores at least [ASSIGN_THRESHOLD]; a second one when it also
 * reaches [SECOND_RATIO] of the top. News is never the second topic of a specialised channel
 * (a games channel posting "news" is a games channel), and it gives way as the TOP topic too
 * when a specialised topic carries real evidence (at least [ASSIGN_THRESHOLD] and
 * [SPECIALIST_RATIO] of News), outscores war, politics and economy, and the posts don't spread
 * over hard news: "Gram News" about Telegram is Tech, "AI
 * News" is Tech — News is for general news. Below the threshold the channel is
 * [ChannelTopic.Other] — the classifier abstains instead of guessing (precision over recall).
 *
 * The name also counts the upper-case acronyms "AI", "IT", "ML" (and Cyrillic "ІТ", "ИТ")
 * for Tech: lower-case "ai" / "it" are ordinary words in listed languages, so they never count
 * in post text.
 */
object ChannelTopicClassifier {

    /** Bump when the lexicon or the rules change: stored automatic topics are recomputed. */
    const val VERSION = 3

    fun classify(text: ChannelTopicText, pool: TopicPool = TopicPool.EMPTY): List<ChannelTopic> {
        val (scores, generalNews) = evaluate(text, pool)
        if (isLocal(text)) {
            val second = scores.entries
                .filter { it.key !in GENERIC && it.value >= ASSIGN_THRESHOLD }
                .maxByOrNull { it.value }?.key
            return listOfNotNull(ChannelTopic.Local, second)
        }
        var ranked = scores.entries.filter { it.value >= ASSIGN_THRESHOLD }.sortedByDescending { it.value }
        val newsScore = scores[ChannelTopic.News] ?: 0.0
        if (!generalNews && ranked.firstOrNull()?.key == ChannelTopic.News) {
            val specialist = scores.entries
                .filter { it.key !in GENERIC && it.value >= ASSIGN_THRESHOLD && it.value >= newsScore * SPECIALIST_RATIO }
                .maxByOrNull { it.value }
                ?.takeIf { s -> HARD_NEWS.none { (scores[it] ?: 0.0) >= s.value } }
            if (specialist != null) {
                ranked = listOf(specialist) + ranked.filter { it.key != ChannelTopic.News && it.key != specialist.key }
            }
        }
        val top = ranked.firstOrNull()
            ?: return if ((scores[ChannelTopic.News] ?: 0.0) >= NEWS_FALLBACK) listOf(ChannelTopic.News) else emptyList()
        val second = ranked.getOrNull(1)?.takeIf { s ->
            s.key != top.key && s.value >= top.value * SECOND_RATIO && !(s.key == ChannelTopic.News && top.key !in GENERIC)
        }
        return listOfNotNull(top.key, second?.key)
    }

    /** Score per topic (topics without evidence left out); see the class KDoc. */
    internal fun scores(text: ChannelTopicText, pool: TopicPool = TopicPool.EMPTY): Map<ChannelTopic, Double> =
        evaluate(text, pool).first

    /**
     * How often the whole pool's posts use each cue word ([TopicPool]): read by [classify] so a
     * cue word counts in a channel's posts only when the channel uses it markedly more than the
     * pool does. Built from every channel's posts (boilerplate stripped), cue words only.
     */
    fun pool(texts: List<ChannelTopicText>): TopicPool {
        val counts = HashMap<String, Int>()
        var total = 0
        for (t in texts) {
            for (post in splitBoilerplate(t.posts).first) {
                total++
                for (w in TopicText.words(post).toSet()) if (Matchers.topics.matches(w)) counts[w] = (counts[w] ?: 0) + 1
            }
        }
        return TopicPool(texts.size, total, counts)
    }

    /** [scores], and whether the posts spread over hard news (a general news channel). */
    private fun evaluate(text: ChannelTopicText, pool: TopicPool): Pair<Map<ChannelTopic, Double>, Boolean> {
        val scores = HashMap<ChannelTopic, Double>()
        val titleWords = TopicText.words(text.title) + text.username?.let(TopicText::usernameWords).orEmpty()
        val titleHits = distinctHits(titleWords)
        for (w in titleWords) {
            for (topic in Matchers.names.match(w)) titleHits.getOrPut(topic) { HashSet() }.add(w)
        }
        if (hasTechAcronym(text.title) || text.username?.let(::hasTechAcronym) == true) {
            titleHits.getOrPut(ChannelTopic.Tech) { HashSet() }.add("#acronym")
        }
        text.username?.lowercase()?.let { u ->
            for ((topic, fragments) in TopicLexicon.usernameFragments) {
                if (fragments.any { it in u }) titleHits.getOrPut(topic) { HashSet() }.add("@$topic")
            }
        }
        val (posts, boilerplate) = splitBoilerplate(text.posts)
        val descHits = distinctHits(TopicText.words(text.description.orEmpty() + "\n" + boilerplate))
        for ((topic, words) in titleHits) {
            scores[topic] = (scores[topic] ?: 0.0) + TITLE_WEIGHT * minOf(PROFILE_CAP, words.size)
        }
        for ((topic, words) in descHits) {
            scores[topic] = (scores[topic] ?: 0.0) + ABOUT_WEIGHT * minOf(PROFILE_CAP, words.size)
        }
        val postWords = posts.map { TopicText.words(it) }
        val distinctive = distinctiveWords(postWords, pool)
        // Every cue word, for the news spread (a general news channel writes the pool's common
        // vocabulary of war, politics and economy), and only the channel's distinctive ones
        // for the topic scores.
        val shares = HashMap<ChannelTopic, Double>()
        val ownShares = HashMap<ChannelTopic, Double>()
        for (words in postWords) {
            val counts = HashMap<ChannelTopic, Int>()
            val own = HashMap<ChannelTopic, Int>()
            for (w in words) {
                for (topic in Matchers.topics.match(w)) {
                    counts[topic] = (counts[topic] ?: 0) + 1
                    if (distinctive == null || w in distinctive) own[topic] = (own[topic] ?: 0) + 1
                }
            }
            for ((topic, n) in counts) shares[topic] = (shares[topic] ?: 0.0) + if (n >= 2) 1.0 else HALF
            for ((topic, n) in own) ownShares[topic] = (ownShares[topic] ?: 0.0) + if (n >= 2) 1.0 else HALF
        }
        val denominator = maxOf(posts.size, MIN_POST_DENOMINATOR).toDouble()
        for ((topic, sum) in ownShares) {
            scores[topic] = (scores[topic] ?: 0.0) + POST_WEIGHT * sum / denominator
        }
        val spread = HARD_NEWS.count { (shares[it] ?: 0.0) / denominator >= NEWS_SPREAD_SHARE }
        if (spread >= 2) scores[ChannelTopic.News] = (scores[ChannelTopic.News] ?: 0.0) + NEWS_SPREAD_BONUS
        return scores to (spread >= 2)
    }

    /**
     * The cue words this channel's posts use at least [DISTINCT_RATIO] times as often as the
     * pool's posts do — channel-level TF against the pool, so a word every channel writes
     * ("telegram" under a news post, "новини", the war vocabulary of a war-news pool in a
     * cooking channel) stops counting for any of them by itself, in every language, while
     * the channels that are about it keep it. Null (every word counts) for a pool under
     * [DISTINCT_MIN_CHANNELS] channels, where the rates say nothing.
     */
    private fun distinctiveWords(postWords: List<List<String>>, pool: TopicPool): Set<String>? {
        if (pool.channels < DISTINCT_MIN_CHANNELS || pool.posts == 0 || postWords.isEmpty()) return null
        val own = HashMap<String, Int>()
        for (words in postWords) for (w in words.toSet()) if (Matchers.topics.matches(w)) own[w] = (own[w] ?: 0) + 1
        val out = HashSet<String>()
        for ((w, n) in own) {
            val poolRate = (pool.wordPosts[w] ?: 0).toDouble() / pool.posts
            if (n.toDouble() / postWords.size >= DISTINCT_RATIO * poolRate) out += w
        }
        return out
    }

    /** An upper-case "AI" / "IT" / "ML" token in a name ("ForkLog AI", "Межа | IT", "forklogAI"). */
    internal fun hasTechAcronym(name: String): Boolean =
        name.replace(CAMEL_ACRONYM, "$1 $2")
            .split(NON_WORD)
            .any { it in TECH_ACRONYMS }

    /**
     * A place in the name (or a "city / region" word in the name and a place in the about
     * text), and nothing national or international in the profile.
     */
    internal fun isLocal(text: ChannelTopicText): Boolean {
        val nameWords = TopicText.words(text.title) + text.username?.let(TopicText::usernameWords).orEmpty()
        val aboutWords = TopicText.words(text.description.orEmpty())
        val named = nameWords.any { Matchers.places.matches(it) } ||
            (nameWords.any { Matchers.localCues.matches(it) } && aboutWords.any { Matchers.places.matches(it) })
        if (!named) return false
        return (nameWords + aboutWords).none { Matchers.wide.matches(it) }
    }

    /**
     * Posts minus the lines a channel repeats under most of them (a signature, "download our
     * app for Android / iOS", a subscribe link), plus those lines once. Repeated lines would
     * otherwise vote in every post; they still say something, so they join the about text.
     */
    internal fun splitBoilerplate(raw: List<String>): Pair<List<String>, String> {
        val posts = raw.filter { it.isNotBlank() }
        if (posts.size < BOILERPLATE_MIN_POSTS) return posts to ""
        val lineCounts = HashMap<String, Int>()
        for (post in posts) {
            post.lineSequence().map { it.trim() }.filter { it.length >= BOILERPLATE_MIN_LINE }.toSet()
                .forEach { lineCounts[it] = (lineCounts[it] ?: 0) + 1 }
        }
        val repeated = lineCounts.filterValues { it >= posts.size * BOILERPLATE_SHARE }.keys
        if (repeated.isEmpty()) return posts to ""
        val stripped = posts.map { post -> post.lineSequence().filter { it.trim() !in repeated }.joinToString("\n") }
        return stripped to repeated.joinToString("\n")
    }

    private fun distinctHits(words: List<String>): HashMap<ChannelTopic, MutableSet<String>> {
        val hits = HashMap<ChannelTopic, MutableSet<String>>()
        for (w in words) {
            for (topic in Matchers.topics.match(w)) hits.getOrPut(topic) { HashSet() }.add(w)
        }
        return hits
    }

    private object Matchers {
        val topics = TermMatcher(TopicLexicon.terms.mapValues { it.value })
        val names = TermMatcher(TopicLexicon.nameTerms)
        val places = TermMatcher(mapOf(ChannelTopic.Local to TopicLexicon.places))
        val wide = TermMatcher(mapOf(ChannelTopic.Other to TopicLexicon.wideScope))
        val localCues = TermMatcher(mapOf(ChannelTopic.Local to TopicLexicon.localCues))
    }

    private val GENERIC = setOf(ChannelTopic.News, ChannelTopic.War, ChannelTopic.Politics, ChannelTopic.Economy, ChannelTopic.Local)
    private val HARD_NEWS = listOf(ChannelTopic.War, ChannelTopic.Politics, ChannelTopic.Economy)

    private const val TITLE_WEIGHT = 2.0
    private const val ABOUT_WEIGHT = 0.75
    private const val NEWS_FALLBACK = 1.0
    private const val BOILERPLATE_MIN_POSTS = 5
    private const val BOILERPLATE_MIN_LINE = 8
    private const val BOILERPLATE_SHARE = 0.4
    private const val PROFILE_CAP = 2
    private const val POST_WEIGHT = 4.0
    private const val HALF = 0.5
    private const val MIN_POST_DENOMINATOR = 4
    private const val NEWS_SPREAD_SHARE = 0.12
    private const val NEWS_SPREAD_BONUS = 1.5
    private const val ASSIGN_THRESHOLD = 1.6
    private const val SECOND_RATIO = 0.6
    private const val SPECIALIST_RATIO = 0.4
    private const val DISTINCT_RATIO = 1.5
    private const val DISTINCT_MIN_CHANNELS = 10

    private val TECH_ACRONYMS = setOf("AI", "IT", "ML", "ІТ", "ИТ")
    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val CAMEL_ACRONYM = Regex("(\\p{Ll})(\\p{Lu}{2})(?!\\p{L})")
}

/**
 * Whole-word and stem (`*`) lookup over a set of term lists: one hash probe per word plus one
 * per stem length, instead of scanning every stem.
 */
internal class TermMatcher(lists: Map<ChannelTopic, String>) {
    private val exact = HashMap<String, MutableSet<ChannelTopic>>()
    private val stems = HashMap<String, MutableSet<ChannelTopic>>()
    private val stemLengths: IntArray

    init {
        for ((topic, list) in lists) {
            for (raw in list.split(' ', '\n', '\t').filter { it.isNotBlank() }) {
                val isStem = raw.endsWith('*')
                val term = TopicText.normalize(raw.trim().removeSuffix("*"))
                if (term.isNotEmpty()) (if (isStem) stems else exact).getOrPut(term) { HashSet() }.add(topic)
            }
        }
        stemLengths = stems.keys.map { it.length }.distinct().sorted().toIntArray()
    }

    fun match(word: String): Set<ChannelTopic> {
        val direct = exact[word]
        var out: MutableSet<ChannelTopic>? = null
        for (len in stemLengths) {
            if (len > word.length) break
            stems[word.substring(0, len)]?.let { hit ->
                val set = out ?: HashSet(direct.orEmpty()).also { out = it }
                set.addAll(hit)
            }
        }
        return out ?: direct.orEmpty()
    }

    fun matches(word: String): Boolean = match(word).isNotEmpty()
}

/**
 * Cue-word use across every channel being classified ([ChannelTopicClassifier.pool]): how
 * many [channels], how many [posts], and per cue word how many posts use it.
 */
class TopicPool(val channels: Int, val posts: Int, val wordPosts: Map<String, Int>) {
    companion object {
        val EMPTY = TopicPool(0, 0, emptyMap())
    }
}
