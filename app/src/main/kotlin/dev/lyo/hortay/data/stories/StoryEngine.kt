package dev.lyo.hortay.data.stories

import dev.lyo.hortay.data.ForwardOrigin
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.bookmarkKey
import dev.lyo.hortay.ui.timeline.ChannelBadge
import dev.lyo.hortay.ui.timeline.StoryClusterer
import dev.lyo.hortay.ui.timeline.StoryLink
import dev.lyo.hortay.ui.timeline.StoryPost
import dev.lyo.hortay.ui.timeline.StoryVectors
import dev.lyo.hortay.ui.timeline.feedKey
import dev.lyo.hortay.ui.timeline.feedRowMedia
import dev.lyo.hortay.ui.timeline.normalizeStorySpelling
import dev.lyo.hortay.ui.timeline.postHeadline
import dev.lyo.hortay.ui.timeline.storyTokens
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlin.math.max

/** Posts older than this take no part in the digest at all (the clusterer's hard cap too). */
internal const val STORY_POOL_HORIZON_MS = 36L * 60 * 60 * 1000

/** The shortest "while you were away" window; a shorter break shows the last 6 h instead. */
internal const val STORY_MIN_WINDOW_MS = 6L * 60 * 60 * 1000

/** Window when no break is known (first launch, or the last break ended long ago). */
internal const val STORY_DEFAULT_WINDOW_MS = 24L * 60 * 60 * 1000

/**
 * A break whose end lies further back than this no longer describes the visit: the reader
 * has been in and out of the app (short gaps) for hours since coming back.
 */
internal const val STORY_BREAK_FRESH_MS = 3L * 60 * 60 * 1000

/**
 * Fewest links per pair of posts two groups need between them to merge, as a share of all
 * the pairs across them. A roundup post that mentions two stories links to one post of each:
 * enough to join a lone post to a story, never enough to join two stories through it.
 */
internal const val STORY_MERGE_DENSITY = 0.3

/** Token Jaccard at which a post is a copy of an earlier one (one source, a "reprint"). */
internal const val STORY_REPRINT_JACCARD = 0.8

/**
 * Share of the smaller post's tokens found in the other at which a post is a quote of an
 * earlier one even without the other's extra words: a channel quoting another's whole post
 * in «…» with a line of its own around it.
 */
internal const val STORY_REPRINT_CONTAINMENT = 0.9

/**
 * The same share for a post that names the earlier post's channel as its source
 * ([attributedSources] + [namesChannel], [mentionsChannel]: "…», — Анатолий Макосов", "…, — ПС",
 * "Джерело: …", "via @…", the channel's whole title anywhere): retold from that post rather
 * than reported on its own. Shapes and the channel's own name only, no per-language cue
 * words. Measured on device (Dec 2026): Gram News quoting a TON developer word for word counted as a second source, and a retelling ending "— ПС" (the Air
 * Force, the story's first post) was tagged as bringing new details.
 */
internal const val STORY_ATTRIBUTED_CONTAINMENT = 0.5

/** Token Jaccard at which a post "says the same" and folds under an earlier one on the story screen. */
internal const val STORY_REPEAT_JACCARD = 0.5

/**
 * Bulleted lines ([ROUNDUP_BULLET]) that make a post a roundup — several events in one post,
 * like "Коротко про головне" — which never heads a story while another member can
 * ([storyRepresentative]): its headline would list them all ("У Запоріжжі зросли втрати…; з 15
 * грудня переглянуть бронювання; Росія обійшла санкції…"). On the Dec 2026 device pool
 * (964 posts) the roundup had 11 such lines; single-story posts had at most 6 (a 5-line list
 * heads the Anthropic / OpenAI story, a 6-line one is a report of the "бронювання" story), so 5
 * would have demoted them too.
 */
internal const val STORY_ROUNDUP_MIN_BULLETS = 8

/** A line that starts with a list marker: a bullet, a middle dot, an asterisk or a dash. */
private val ROUNDUP_BULLET = Regex("""^\s*[•▪◦·*\-–—]\s""")

/** A post gathering views this many times faster than its channel's usual is "trending". */
internal const val TRENDING_RATIO = 3.0

/** Posts of similar age a channel needs before its "usual" can be judged. */
internal const val TRENDING_MIN_COMPARABLE = 5

/** Below this, a view count is noise (a ratio of 3 over 10 views says nothing). */
internal const val TRENDING_MIN_VIEWS = 50

/** Velocity divides by at least this age, so a two-minute-old post can't look viral. */
internal const val VELOCITY_MIN_AGE_MS = 15L * 60 * 1000

/** A later post with a new figure is a plain "Update" only this long after the first post. */
internal const val PLAIN_UPDATE_MIN_GAP_MS = 30L * 60 * 1000

internal const val STORY_MAX_STORIES = 40
internal const val STORY_MAX_TRENDING = 8

/** The break that still describes this visit, or null ([STORY_BREAK_FRESH_MS]). */
internal fun freshBreak(nowMs: Long, brk: StoryBreak?): StoryBreak? =
    brk?.takeIf { nowMs - it.endMs <= STORY_BREAK_FRESH_MS && it.durationMs > 0 }

/**
 * Where "while you were away" starts: the break's start, but never further back than
 * [STORY_POOL_HORIZON_MS] and never closer than [STORY_MIN_WINDOW_MS] — a reader back after
 * twenty minutes still gets a useful digest of the last hours.
 */
internal fun storyWindowStart(nowMs: Long, brk: StoryBreak?): Long {
    val start = freshBreak(nowMs, brk)?.startMs ?: (nowMs - STORY_DEFAULT_WINDOW_MS)
    return start.coerceIn(nowMs - STORY_POOL_HORIZON_MS, nowMs - STORY_MIN_WINDOW_MS)
}

/**
 * Groups the digest graph into disjoint stories (node index lists, each sorted, of at least
 * two posts).
 *
 * Average-linkage in spirit, single pass: links are taken strongest first, and two groups
 * merge only when the links between them cover at least [mergeDensity] of all the pairs
 * across them. Plain connected components chain — a roundup post that mentions two stories
 * would join them — and the existing "also covered by" pass avoids that with a two-hop
 * rule that has no notion of disjoint groups. The density rule keeps a story re-worded by
 * each channel together (A and C both close to B: two links of three pairs), while a single
 * bridging post can't merge two established groups.
 *
 * With [anchors] (each post's story-bearing words, [dev.lyo.hortay.ui.timeline.StoryGraph.anchors])
 * two groups also need a word in common: one carried by more than half of each group's
 * members (a lone post: any of its words). Density alone still chained small groups — a post
 * joins a group of three on one link — and on device (Dec 2026) a four-channel Rivne strike
 * took in a Chernihiv strike on a Nova Poshta terminal, Kyiv shelling and a business item on
 * Nova Poshta's owners, each joined by a word it shared with only the last post to join
 * ("загинули", "Нова пошта"). Stricter density (0.5) cost 2 of 21 story posts on the 80-post
 * dump; the anchor rule costs none there. Reprints of one story in Ukrainian and Russian
 * still meet: spellings are folded ([dev.lyo.hortay.ui.timeline.normalizeStorySpelling]),
 * names and figures carry across, and Latin words count in Cyrillic too.
 */
internal fun groupStoryGraph(
    nodeCount: Int,
    links: List<StoryLink>,
    mergeDensity: Double = STORY_MERGE_DENSITY,
    anchors: List<Set<String>> = emptyList(),
): List<List<Int>> {
    if (nodeCount == 0 || links.isEmpty()) return emptyList()
    val adjacency = Array(nodeCount) { HashSet<Int>() }
    for (l in links) {
        adjacency[l.a] += l.b
        adjacency[l.b] += l.a
    }
    val root = IntArray(nodeCount) { it }
    fun find(x: Int): Int {
        var r = x
        while (root[r] != r) r = root[r]
        var c = x
        while (root[c] != r) {
            val next = root[c]
            root[c] = r
            c = next
        }
        return r
    }
    val members = HashMap<Int, MutableList<Int>>()
    fun membersOf(r: Int): MutableList<Int> = members.getOrPut(r) { mutableListOf(r) }
    val ordered = links.sortedWith(
        compareByDescending<StoryLink> { it.similarity }.thenBy { it.a }.thenBy { it.b },
    )
    fun dense(ra: Int, rb: Int): Boolean {
        val ma = membersOf(ra)
        val mb = membersOf(rb)
        val (small, otherRoot) = if (ma.size <= mb.size) ma to rb else mb to ra
        var cross = 0
        for (m in small) for (n in adjacency[m]) if (find(n) == otherRoot) cross++
        return cross.toDouble() / (ma.size.toDouble() * mb.size) >= mergeDensity
    }
    // Words carried by more than half of a group's members.
    fun core(m: List<Int>): Set<String> {
        if (m.size == 1) return anchors.getOrNull(m[0]).orEmpty()
        val counts = HashMap<String, Int>()
        for (i in m) for (t in anchors.getOrNull(i).orEmpty()) counts[t] = (counts[t] ?: 0) + 1
        return counts.filterValues { it * 2 > m.size }.keys
    }
    fun anchored(ra: Int, rb: Int): Boolean {
        if (anchors.isEmpty()) return true
        val ca = core(membersOf(ra))
        return core(membersOf(rb)).any { it in ca }
    }
    for (l in ordered) {
        val ra = find(l.a)
        val rb = find(l.b)
        if (ra != rb && dense(ra, rb) && anchored(ra, rb)) {
            val (keepRoot, dropRoot) = if (membersOf(ra).size >= membersOf(rb).size) ra to rb else rb to ra
            root[dropRoot] = keepRoot
            val kept = membersOf(keepRoot)
            kept += membersOf(dropRoot)
            members.remove(dropRoot)
        }
    }
    return members.values.filter { it.size >= 2 }.map { it.sorted() }.sortedBy { it.first() }
}

/**
 * Keeps each story of the previous pass in one piece ([previous]: post key → story id).
 *
 * Re-grouping from nothing is not stable under new posts: on the production aggregator a
 * re-run over the same day left 47 % of already published stories in more than one piece.
 * Here, as there, posts are MOVED to where most of their previous story already is, rather
 * than the pieces being merged — merging would chain through any group a stray post had
 * joined. Older stories go first ([firstDates]), so the story the reader saw first wins a
 * contested post. A previous story none of whose posts is grouped any more is rebuilt from
 * its posts that are still [present].
 */
internal fun holdStoriesTogether(
    groups: List<List<String>>,
    previous: Map<String, String>,
    firstDates: Map<String, Long>,
    present: Set<String>,
): List<List<String>> {
    val out = groups.map { it.toMutableList() }.toMutableList()
    val groupOf = HashMap<String, Int>()
    out.forEachIndexed { i, g -> g.forEach { groupOf[it] = i } }
    val byStory = HashMap<String, MutableList<String>>()
    for ((key, story) in previous) if (key in present) byStory.getOrPut(story) { ArrayList() } += key
    val stories = byStory.keys.sortedWith(compareBy<String>({ firstDates[it] ?: Long.MAX_VALUE }, { it }))
    for (story in stories) {
        val keys = byStory.getValue(story).sorted()
        val counts = HashMap<Int, Int>()
        for (k in keys) groupOf[k]?.let { counts[it] = (counts[it] ?: 0) + 1 }
        val target = counts.entries.maxWithOrNull(compareBy<Map.Entry<Int, Int>>({ it.value }, { -it.key }))?.key
        if (target == null) {
            if (keys.size >= 2) {
                out += keys.toMutableList()
                keys.forEach { groupOf[it] = out.size - 1 }
            }
            continue
        }
        for (k in keys) {
            val from = groupOf[k]
            if (from == target) continue
            if (from != null) out[from].remove(k)
            out[target] += k
            groupOf[k] = target
        }
    }
    return out.filter { it.size >= 2 }.map { it.sorted() }
}

/**
 * A stable id per group: the oldest previous story among its posts ([previous],
 * [firstDates]) — so a story that grows keeps its id, and of two stories that merge the older
 * one's survives — else the key of the group's earliest post ([dateOf]). Ids are unique.
 */
internal fun assignStoryIds(
    groups: List<List<String>>,
    previous: Map<String, String>,
    firstDates: Map<String, Long>,
    dateOf: (String) -> Long,
): List<String> {
    val taken = HashSet<String>()
    val ids = arrayOfNulls<String>(groups.size)
    // Larger groups claim first, so a split story's id stays with its bigger part.
    val order = groups.indices.sortedWith(compareByDescending<Int> { groups[it].size }.thenBy { groups[it].first() })
    for (i in order) {
        val candidates = groups[i].mapNotNull { previous[it] }.distinct()
            .sortedWith(compareBy<String>({ firstDates[it] ?: Long.MAX_VALUE }, { it }))
        val id = candidates.firstOrNull { it !in taken } ?: run {
            val earliest = groups[i].minWith(compareBy<String>({ dateOf(it) }, { it }))
            var fresh = earliest
            var n = 1
            while (fresh in taken) fresh = "$earliest~${n++}"
            fresh
        }
        taken += id
        ids[i] = id
    }
    return ids.map { it!! }
}

/**
 * Chats that are one newsroom for counting sources: a chat that forwards another's posts at
 * least twice in the pool, or two chats that forward each other. Chat id → its group's
 * representative chat id (chats without such a relation are absent).
 */
internal fun forwardAffiliations(pool: List<TimelinePost>): Map<Long, Long> {
    val counts = HashMap<Pair<Long, Long>, Int>()
    for (p in pool) {
        val source = when (val o = p.forwardOrigin) {
            is ForwardOrigin.Channel -> o.sourceChatId
            is ForwardOrigin.Chat -> o.sourceChatId
            else -> null
        }
        if (source != null && source != p.chatId && source != 0L) {
            val pair = p.chatId to source
            counts[pair] = (counts[pair] ?: 0) + 1
        }
    }
    val parent = HashMap<Long, Long>()
    fun find(x: Long): Long {
        var r = x
        var up = parent[r]
        while (up != null && up != r) {
            r = up
            up = parent[r]
        }
        return r
    }
    for ((pair, c) in counts) {
        val reverse = counts[pair.second to pair.first] ?: 0
        if (c >= 2 || reverse >= 1) {
            val ra = find(pair.first)
            val rb = find(pair.second)
            if (ra != rb) {
                val (keep, drop) = if (ra < rb) ra to rb else rb to ra
                parent[drop] = keep
                parent.putIfAbsent(keep, keep)
            }
        }
    }
    return parent.keys.associateWith { find(it) }
}

/** The source a forward stands for, or null for a post written by its own chat. */
internal fun forwardSourceKey(p: TimelinePost): String? = when (val o = p.forwardOrigin) {
    is ForwardOrigin.Channel -> "c:${o.sourceChatId}"
    is ForwardOrigin.Chat -> "c:${o.sourceChatId}"
    is ForwardOrigin.User -> "u:${o.userId ?: o.userName}"
    is ForwardOrigin.HiddenUser -> "h:${o.senderName}"
    null -> null
}

internal fun jaccard(a: Set<String>, b: Set<String>): Double {
    if (a.isEmpty() || b.isEmpty()) return 0.0
    val (small, large) = if (a.size <= b.size) a to b else b to a
    val inter = small.count { it in large }
    return inter.toDouble() / (a.size + b.size - inter)
}

/** Share of the smaller set found in the other; 0 when either is empty. */
internal fun containment(a: Set<String>, b: Set<String>): Double {
    if (a.isEmpty() || b.isEmpty()) return 0.0
    val (small, large) = if (a.size <= b.size) a to b else b to a
    return small.count { it in large }.toDouble() / small.size
}

/** A line closing a quote or a statement with its source: "…», — Анатолий Макосов", "…, — ПС". */
private val ATTRIBUTION_DASH =
    Regex("""[,.!?…»"”)]\s*[—–]\s*(\p{Lu}[\p{L}\p{Nd}.'’ -]{0,48}?)[\s.…]*$""", RegexOption.MULTILINE)

/**
 * A source line: one label word, a colon and a short capitalised name ending the line —
 * "Джерело: Мінекономіки", "Источник: ТАСС", "Source: Reuters", "Fuente: EFE". Structural, so
 * it reads the same in every language; a name that is not the earlier post's channel
 * ([namesChannel]) changes nothing.
 */
private val ATTRIBUTION_LABEL =
    Regex("""^[ \t]*\p{L}{3,20}[ \t]*:[ \t]*@?(\p{Lu}[\p{L}\p{Nd}_.'’ -]{0,47}?)[ \t.…]*$""", RegexOption.MULTILINE)

/** An @handle anywhere in the text ("via @durov", "Підписатися: @kyivpost"). */
private val ATTRIBUTION_HANDLE = Regex("""(?<![\p{L}\p{Nd}_])@([A-Za-z][A-Za-z0-9_]{3,31})""")

/**
 * The sources [text] names, as written: a closing "— Source", a "Label: Source" line and every
 * @handle. Shapes only, no words of any language: whether a name is the earlier post's
 * channel is [namesChannel]'s question.
 */
internal fun attributedSources(text: String): List<String> =
    (ATTRIBUTION_DASH.findAll(text) + ATTRIBUTION_LABEL.findAll(text) + ATTRIBUTION_HANDLE.findAll(text))
        .map { it.groupValues[1].trim(' ', '.', '-', '’', '\'') }
        .filter { it.isNotEmpty() }
        .toList()

private val NON_NAME = Regex("""[^\p{L}\p{Nd}]+""")

/** Fewest letters a whole channel title needs before [mentionsChannel] looks for it in text. */
private const val TITLE_MENTION_MIN_CHARS = 3

/**
 * Does [text] name the channel of [post] outright, anywhere: its @handle or t.me link, or its
 * whole title as words ("пишет РБК-Україна", "according to Bloomberg", "según El País")? The
 * channel's own name is data, so this reads the same in every language.
 */
internal fun mentionsChannel(text: String, post: TimelinePost): Boolean {
    val handle = post.channelContext?.handle ?: post.senderHandle
    if (handle != null && Regex("""(?i)(?:@|t\.me/)${Regex.escape(handle)}(?![A-Za-z0-9_])""").containsMatchIn(text)) return true
    val title = NON_NAME.replace((post.channelContext?.name ?: post.senderName).lowercase(), " ").trim()
    if (title.length < TITLE_MENTION_MIN_CHARS) return false
    return " ${NON_NAME.replace(text.lowercase(), " ")} ".contains(" $title ")
}

private val NAME_WORD = Regex("""[\p{L}\p{Nd}]+""")

/** Letters a channel name and an attribution are compared by. */
private const val NAME_STEM_CHARS = 5

/**
 * Does the attribution [name] name the channel [post] was posted in: its @handle, a word of
 * its title ("Макосов" → "Анатолий Макосов"), or the initials its title starts with ("ПС" →
 * "Повітряні Сили ЗС України")?
 */
internal fun namesChannel(name: String, post: TimelinePost): Boolean {
    val handle = post.channelContext?.handle ?: post.senderHandle
    if (handle != null && name.removePrefix("@").equals(handle, ignoreCase = true)) return true
    val title = post.channelContext?.name ?: post.senderName
    val titleWords = NAME_WORD.findAll(title).map { it.value }.toList()
    val nameWords = NAME_WORD.findAll(name).map { it.value }.toList()
    if (titleWords.isEmpty() || nameWords.isEmpty()) return false
    fun stem(w: String) = normalizeStorySpelling(w.lowercase()).take(NAME_STEM_CHARS)
    val titleStems = titleWords.filter { it.length >= 3 }.mapTo(HashSet()) { stem(it) }
    if (nameWords.any { it.length >= 3 && stem(it) in titleStems }) return true
    val abbreviation = nameWords.singleOrNull()?.takeIf { w -> w.length in 2..5 && w.all { it.isUpperCase() } }
        ?: return false
    val initials = titleWords.joinToString("") { it.first().uppercase() }
    return initials.startsWith(abbreviation)
}

/**
 * For each post of a story (oldest first), the index of the earlier post of another chat it
 * copies, or -1: a forward of it (or of the same original), a near copy
 * ([STORY_REPRINT_JACCARD]), a quote of it ([STORY_REPRINT_CONTAINMENT]), or a retelling that
 * names that post's channel as its source ([attributedSources] + [namesChannel], or
 * [mentionsChannel]; [STORY_ATTRIBUTED_CONTAINMENT]) — a post naming someone else ("— ОВА" on a death toll that
 * rose) brings its own report. A reprint is never an independent source when reprints count
 * as one ([storySources]), never "new details", and folds under the post it copies on the
 * story screen ([storyTimeline]).
 */
internal fun storyReprints(posts: List<TimelinePost>, tokens: List<Set<String>>): IntArray =
    IntArray(posts.size) { i ->
        val text = posts[i].publishedContent.captionPlain
        val named = attributedSources(text)
        (0 until i).firstOrNull { j ->
            posts[i].chatId != posts[j].chatId && (
                sameOriginal(posts[i], posts[j]) ||
                    jaccard(tokens[i], tokens[j]) >= STORY_REPRINT_JACCARD ||
                    containment(tokens[i], tokens[j]).let { c ->
                        c >= STORY_REPRINT_CONTAINMENT ||
                            c >= STORY_ATTRIBUTED_CONTAINMENT &&
                            (named.any { namesChannel(it, posts[j]) } || mentionsChannel(text, posts[j]))
                    }
                )
        } ?: -1
    }

/**
 * The source each post of a story counts as (same order as [posts], oldest first).
 *
 * With [reprintsOneSource] off every chat is its own source. On: a forward counts as its
 * origin, a chat counts as its newsroom ([affiliations]), and a reprint ([reprints], see
 * [storyReprints]) of an earlier post of another chat counts as that post's source. The
 * digest counts distinct values.
 */
internal fun storySources(
    posts: List<TimelinePost>,
    tokens: List<Set<String>>,
    reprintsOneSource: Boolean,
    affiliations: Map<Long, Long>,
    reprints: IntArray = storyReprints(posts, tokens),
): List<String> {
    fun chatKey(chatId: Long) = "c:${if (reprintsOneSource) affiliations[chatId] ?: chatId else chatId}"
    val base = posts.map { p ->
        if (!reprintsOneSource) return@map chatKey(p.chatId)
        forwardSourceKey(p)?.let { key ->
            if (key.startsWith("c:")) chatKey(key.removePrefix("c:").toLongOrNull() ?: return@let key) else key
        } ?: chatKey(p.chatId)
    }
    if (!reprintsOneSource) return base
    val parent = HashMap<String, String>()
    fun find(x: String): String {
        var r = x
        var up = parent[r]
        while (up != null && up != r) {
            r = up
            up = parent[r]
        }
        return r
    }
    for (i in posts.indices) {
        val j = reprints[i]
        if (j >= 0) {
            val ri = find(base[i])
            val rj = find(base[j])
            if (ri != rj) parent[ri] = rj
        }
    }
    return base.map { find(it) }
}

/** A number in a post together with the word it counts ("5 загиблих"). */
internal data class NumberMention(val stem: String, val value: String, val word: String)

private val NUMBER_WORD = Regex("""(?<![\p{L}\p{Nd}:./,\-‑])(\d{1,6}(?:[.,]\d{1,2})?)(?![\p{Nd}:./,]\p{Nd})\s+(\p{L}{3,})""")

/**
 * Words after which a number is a date or a span of time, not a count: "5 грудня", "3 години
 * тому". Five-letter stems of the spelling-normalised word, like [numberMentions] compares.
 */
private val NUMBER_STOP_STEMS: Set<String> = listOf(
    "годин", "хвили", "секун", "днив", "дни", "доби", "тижни", "тижде", "мисяц", "року", "роки", "рокив",
    "часов", "часа", "минут", "недел", "сутки", "суток", "дня", "дней", "день", "лет", "месяц", "hours",
    "minut", "days", "weeks", "years", "month",
    "сичня", "лютог", "берез", "квитн", "травн", "червн", "липня", "серпн", "верес", "жовтн", "листо", "грудн",
    "январ", "февра", "марта", "апрел", "мая", "июня", "июля", "авгус", "сентя", "октяб", "ноябр", "декаб",
    "janua", "febru", "march", "april", "june", "july", "augus", "septe", "octob", "novem", "decem",
).mapTo(HashSet()) { stemOf(it) }

private fun stemOf(word: String): String = normalizeStorySpelling(word.lowercase()).take(5)

/**
 * The counted numbers of [text], first mention per word stem: a number of up to six digits
 * (a decimal comma or point allowed) followed by a word of at least three letters. Times
 * ("09:40"), dates ("12.03", "5 грудня"), spans ("3 години"), years and designations glued
 * on with a hyphen ("Х-101 сьогодні", "Су-34") are left out.
 */
internal fun numberMentions(text: String): List<NumberMention> {
    val out = LinkedHashMap<String, NumberMention>()
    for (m in NUMBER_WORD.findAll(text)) {
        val mention = numberMentionOf(m)
        if (mention != null) out.putIfAbsent(mention.stem, mention)
    }
    return out.values.toList()
}

/** One regex match as a counted number, or null for a year or a date / time word. */
private fun numberMentionOf(m: MatchResult): NumberMention? {
    val value = m.groupValues[1].replace(',', '.')
    val number = value.toDoubleOrNull() ?: return null
    if (number in 1900.0..2099.0 && !value.contains('.')) return null
    val word = m.groupValues[2]
    val stem = stemOf(word)
    return if (stem in NUMBER_STOP_STEMS) null else NumberMention(stem, value, word)
}

/** One post as [detectUpdates] reads it. */
internal data class UpdateInput(val key: String, val date: Long, val text: String)

/**
 * Walks a story oldest first. A post "brings a new fact" when it counts something the
 * earlier posts didn't count, or gives a count a value none of them gave. The story's update
 * is the LAST before / after pair ("4 → 5 загиблих": same word stem, a value not seen
 * before); without one, a plain update at the last new-fact post at least
 * [PLAIN_UPDATE_MIN_GAP_MS] after the first post.
 *
 * @return the update (or null) and the keys of the new-fact posts (never the first post).
 */
internal fun detectUpdates(posts: List<UpdateInput>): Pair<StoryUpdate?, Set<String>> {
    if (posts.isEmpty()) return null to emptySet()
    val seen = HashMap<String, MutableSet<String>>()
    val latest = HashMap<String, String>()
    var pair: StoryUpdate? = null
    val newFacts = LinkedHashSet<String>()
    posts.forEachIndexed { index, p ->
        val mentions = numberMentions(p.text)
        var isNew = false
        for (m in mentions) {
            val values = seen[m.stem]
            if (values == null) {
                if (index > 0) isNew = true
            } else if (m.value !in values) {
                isNew = true
                pair = StoryUpdate(from = latest[m.stem], to = m.value, word = m.word, date = p.date, key = p.key)
            }
        }
        for (m in mentions) {
            seen.getOrPut(m.stem) { HashSet() } += m.value
            latest[m.stem] = m.value
        }
        if (isNew && index > 0) newFacts += p.key
    }
    val first = posts.first().date
    val update = pair ?: posts.lastOrNull { it.key in newFacts && it.date - first >= PLAIN_UPDATE_MIN_GAP_MS }
        ?.let { StoryUpdate(from = null, to = null, word = null, date = it.date, key = it.key) }
    return update to newFacts
}

private val SENTENCE_BREAK = Regex("""(?<=[.!?…])\s+""")
private const val QUOTE_MIN_CHARS = 30
private const val QUOTE_MAX_CHARS = 220

/**
 * One sentence of [text] fit to quote verbatim: 30–220 characters, no link, not a hashtag or
 * mention line, and not the [headline] itself. The first one containing [prefer] (the
 * update's word) when there is one, else the first.
 */
internal fun quoteSentence(text: String, headline: String, prefer: String? = null): String? {
    val head = headline.trim().lowercase()
    val candidates = text.lineSequence()
        .flatMap { SENTENCE_BREAK.split(it.trim()).asSequence() }
        .map { it.trim() }
        .filter { s ->
            s.length in QUOTE_MIN_CHARS..QUOTE_MAX_CHARS &&
                !s.contains("http") &&
                !s.startsWith("#") && !s.startsWith("@") &&
                s.count { it.isLetter() } >= QUOTE_MIN_CHARS / 2 &&
                s.lowercase() != head &&
                !(head.length >= 20 && s.lowercase().startsWith(head.take(40)))
        }
        .toList()
    if (candidates.isEmpty()) return null
    return prefer?.let { word -> candidates.firstOrNull { it.contains(word, ignoreCase = true) } } ?: candidates.first()
}

/** Views per hour since publication, the age floored at [VELOCITY_MIN_AGE_MS]. */
internal fun viewVelocity(views: Int, ageMs: Long): Double =
    views / (max(ageMs, VELOCITY_MIN_AGE_MS) / 3_600_000.0)

/**
 * How many times faster than its channel's usual a post of [ageMs] with [views] gathers
 * views: its [viewVelocity] over the median velocity of [others] (the channel's OTHER pooled
 * posts, as (views, age) pairs) of similar age — a third to three times as old, since
 * views pile up fast in the first hours and slowly after. Null with fewer than
 * [TRENDING_MIN_COMPARABLE] comparable posts or a zero median.
 */
internal fun velocityRatio(views: Int, ageMs: Long, others: List<Pair<Int, Long>>): Double? {
    val age = max(ageMs, VELOCITY_MIN_AGE_MS)
    val comparable = others.filter { (_, a) -> val oa = max(a, VELOCITY_MIN_AGE_MS); oa >= age / 3 && oa <= age * 3 }
    if (comparable.size < TRENDING_MIN_COMPARABLE) return null
    val velocities = comparable.map { (v, a) -> viewVelocity(v, a) }.sorted()
    val mid = velocities.size / 2
    val median = if (velocities.size % 2 == 1) velocities[mid] else (velocities[mid - 1] + velocities[mid]) / 2
    if (median <= 0.0) return null
    return viewVelocity(views, ageMs) / median
}

/** A channel as the digest draws it: same fields as the feed's "covered by" badges. */
internal fun storyChannelBadge(p: TimelinePost): ChannelBadge = ChannelBadge(
    chatId = p.chatId,
    title = p.channelContext?.name ?: p.senderName,
    thumb = p.channelContext?.avatarThumb ?: p.avatarThumb,
    fileId = p.channelContext?.avatarFileId ?: p.avatarFileId,
    avatarUrl = p.avatarUrl,
    latestPostDate = p.date,
)

/** The post's first picture worth showing (not a spoiler / self-destructing one), if any. */
internal fun storyPictureOf(p: TimelinePost) = feedRowMedia(p.publishedContent)?.takeUnless { it.hidden }

/** Does [later] forward [earlier], or are both forwards of the same original? */
private fun sameOriginal(later: TimelinePost, earlier: TimelinePost): Boolean {
    val lo = later.forwardOrigin as? ForwardOrigin.Channel
    val eo = earlier.forwardOrigin as? ForwardOrigin.Channel
    if (lo != null && lo.sourceChatId == earlier.chatId && lo.sourceMessageId == earlier.id) return true
    return lo != null && eo != null && lo.sourceChatId == eo.sourceChatId &&
        lo.sourceMessageId != null && lo.sourceMessageId == eo.sourceMessageId
}

/** The pool rows the digest reads: channel posts, not deleted, not service, not Saved-only. */
internal fun storyFeed(pool: List<TimelinePost>, excludedBookmarkKeys: Set<String>): List<TimelinePost> =
    pool.filter { p ->
        p.parentId == null && !p.isDeleted && p.publishedContent !is PostContent.Service &&
            (excludedBookmarkKeys.isEmpty() || p.bookmarkKey() !in excludedBookmarkKeys)
    }

/** The posts [storyFeed] holds inside the digest's horizon ([STORY_POOL_HORIZON_MS]). */
internal fun storyRecent(feed: List<TimelinePost>, nowMs: Long): List<TimelinePost> =
    feed.filter { it.date >= nowMs - STORY_POOL_HORIZON_MS && it.date <= nowMs + VELOCITY_MIN_AGE_MS }

/** What the clusterer (and the embedding model) sees of [recent]: posts with text. */
internal fun storyInput(recent: List<TimelinePost>): List<StoryPost> = recent.mapNotNull { p ->
    val text = p.publishedContent.captionPlain
    if (text.isBlank()) null else StoryPost(p.feedKey(), p.chatId, p.date, text, p.editDate)
}

/**
 * The "Головне" digest engine: pool in, ranked stories out. Pure apart from its memory —
 * the token cache ([StoryClusterer]), the picture hashes ([hasher]) and the last pass's
 * story membership ([holdStoriesTogether], [assignStoryIds]). No network, no TDLib: it reads
 * only posts already in the app.
 *
 * With smart grouping's model installed the caller passes post vectors ([StoryVectors],
 * computed outside this class — embedding suspends, this doesn't): the model then proposes
 * extra links that words, picture and time must confirm ([StoryClusterer.storyGraph]).
 * Without them the digest is the word-matching one, unchanged.
 *
 * Cost: one [StoryClusterer.storyGraph] pass (token-indexed, re-tokenises only new or
 * edited posts; with vectors, plus dot products over the pairs within 12 h), a union-find
 * over the links, and linear work per story. Meant for
 * [kotlinx.coroutines.Dispatchers.Default], one pass at a time — NOT thread-safe; the
 * caller serialises ([StoriesRepository]).
 */
internal class StoryEngine(
    private val hasher: PictureHasher = MinithumbPictureHasher(),
    private val clusterer: StoryClusterer = StoryClusterer(),
    /** Pictures known only by URL (guest mode), hashed from an on-disk copy; null = none. */
    private val urlHasher: CachedFilePictureHasher? = null,
) {
    /** The story screen's photo strip, each picture once (cached hashes, offline). */
    private val pictureDeduper = StoryPictureDeduper(hasher, urlHasher)

    /** Post key → story id of the previous pass. */
    private val membership = HashMap<String, String>()

    /** Story id → date of the earliest post the story ever had. */
    private val firstDates = HashMap<String, Long>()

    /** The previous "Importance" ordering ([rankStories]), so close scores don't reshuffle. */
    private var rankState = StoryRankState()

    /** The cross-pass memory, copied, for [StoryMemoryFile]. */
    fun memory(): StoryMemory = StoryMemory(HashMap(membership), HashMap(firstDates))

    /**
     * Seeds the cross-pass memory from an earlier process ([StoryMemoryFile]), before the
     * first pass only: a memory already filled by a pass of this process wins.
     */
    fun restore(memory: StoryMemory) {
        if (membership.isNotEmpty() || firstDates.isNotEmpty()) return
        membership.putAll(memory.membership)
        firstDates.putAll(memory.firstDates)
    }

    /** Forget everything (logout: the next account shares nothing with this one). */
    fun clear() {
        membership.clear()
        firstDates.clear()
        rankState = StoryRankState()
        clusterer.clear()
        (hasher as? MinithumbPictureHasher)?.clear()
        urlHasher?.clear()
    }

    /**
     * One digest of [pool] (the feed: subscribed channels' posts) as of [nowMs].
     * [excludedBookmarkKeys] are rows the pool carries only for the Saved tab.
     */
    fun compute(
        pool: List<TimelinePost>,
        excludedBookmarkKeys: Set<String>,
        prefs: StoriesPrefs,
        storyBreak: StoryBreak?,
        nowMs: Long,
        vectors: StoryVectors? = null,
    ): StoriesDigest {
        val windowStart = storyWindowStart(nowMs, storyBreak)
        val feed = storyFeed(pool, excludedBookmarkKeys)
        val recent = storyRecent(feed, nowMs)
        val byKey = HashMap<String, TimelinePost>(recent.size)
        for (p in recent) byKey[p.feedKey()] = p

        val input = storyInput(recent)
        val hashes = if (prefs.pictureEvidence) pictureHashes(recent) else emptyMap()
        val graph = clusterer.storyGraph(input, hashes, vectors)

        val groups = groupStoryGraph(graph.posts.size, graph.links, anchors = graph.anchors).map { g -> g.map { graph.posts[it].key } }
        val held = holdStoriesTogether(groups, membership, firstDates, byKey.keys)
        val dateOf: (String) -> Long = { byKey[it]?.date ?: Long.MAX_VALUE }
        val ids = assignStoryIds(held, membership, firstDates, dateOf)

        // Remember this pass's membership (every group, under the source bar or not, so a
        // story that is still building keeps its id when it crosses the bar).
        membership.clear()
        val usedIds = HashSet<String>()
        held.forEachIndexed { i, keys ->
            val id = ids[i]
            usedIds += id
            keys.forEach { membership[it] = id }
            val earliest = keys.minOf(dateOf)
            firstDates[id] = minOf(firstDates[id] ?: Long.MAX_VALUE, earliest)
        }
        firstDates.keys.retainAll(usedIds)

        val tokensOf = HashMap<String, Set<String>>(graph.posts.size)
        graph.posts.forEachIndexed { i, sp -> tokensOf[sp.key] = graph.tokens.getOrNull(i).orEmpty() }
        val degree = HashMap<String, Int>()
        for (l in graph.links) {
            val a = graph.posts[l.a].key
            val b = graph.posts[l.b].key
            if (membership[a] != null && membership[a] == membership[b]) {
                degree[a] = (degree[a] ?: 0) + 1
                degree[b] = (degree[b] ?: 0) + 1
            }
        }

        val affiliations = if (prefs.reprintsOneSource) forwardAffiliations(feed) else emptyMap()
        val velocity = ChannelVelocity(feed, nowMs)
        val stories = ArrayList<Story>()
        val inStories = HashSet<String>()
        held.forEachIndexed { i, keys ->
            val posts = keys.mapNotNull { byKey[it] }.sortedWith(compareBy<TimelinePost>({ it.date }, { it.id }))
            if (posts.size < 2 || posts.last().date < windowStart) return@forEachIndexed
            val tokens = posts.map { tokensOf[it.feedKey()].orEmpty() }
            val reprints = storyReprints(posts, tokens)
            val sources = storySources(posts, tokens, prefs.reprintsOneSource, affiliations, reprints)
            val sourceCount = sources.toSet().size
            if (sourceCount < prefs.minSources) return@forEachIndexed
            stories += buildStory(ids[i], posts, tokens, reprints, sources, degree, velocity)
            posts.forEach { inStories += it.feedKey() }
        }

        val trending = feed.asSequence()
            .filter { it.date >= windowStart && it.views >= TRENDING_MIN_VIEWS && it.feedKey() !in inStories }
            .mapNotNull { p -> velocity.ratio(p)?.takeIf { it >= TRENDING_RATIO }?.let { p to it } }
            .sortedByDescending { it.second }
            .take(STORY_MAX_TRENDING)
            .map { (p, ratio) -> trendingStory(p, ratio) }
            .toList()

        val all = (stories + trending).map { it.copy(pictures = pictureDeduper.pictures(it.posts)) }
        val ordered = when (prefs.order) {
            StoryOrder.Importance -> {
                val (ranked, state) = rankStories(
                    all,
                    { storyImportance(it.sourceCount, it.velocityRatio, it.lastDate, it.update?.date, nowMs) },
                    rankState,
                )
                rankState = state
                ranked
            }
            StoryOrder.Time -> all.sortedWith(compareByDescending<Story> { it.lastDate }.thenBy { it.id })
        }
        return StoriesDigest(
            stories = leadFirst(ordered).take(STORY_MAX_STORIES).toImmutableList(),
            windowStartMs = windowStart,
            windowPostCount = feed.count { it.date >= windowStart },
            storyBreak = freshBreak(nowMs, storyBreak),
            computedAtMs = nowMs,
            minSources = prefs.minSources,
        )
    }

    /**
     * The tab draws the first story as its hero card, and a lone popular post there read as
     * "View 1 source": the best-ranked story with several sources moves to the front, the
     * rest keep their order. Only popular posts → unchanged (the tab then shows no hero).
     */
    private fun leadFirst(ordered: List<Story>): List<Story> {
        val i = ordered.indexOfFirst { !it.trending }
        if (i <= 0) return ordered
        return listOf(ordered[i]) + ordered.subList(0, i) + ordered.subList(i + 1, ordered.size)
    }

    private fun pictureHashes(posts: List<TimelinePost>): Map<String, Long> {
        val out = HashMap<String, Long>()
        for (p in posts) {
            val media = storyPictureOf(p)?.media ?: continue
            val key = p.feedKey()
            val bytes = media.minithumbBytes
            val url = media.remoteUrl
            val hash = when {
                bytes != null -> hasher.hash(key, bytes)
                urlHasher != null && !url.isNullOrBlank() -> urlHasher.hash(key, url)
                else -> null
            }
            hash?.let { out[key] = it }
        }
        return out
    }

    private fun buildStory(
        id: String,
        posts: List<TimelinePost>,
        tokens: List<Set<String>>,
        reprints: IntArray,
        sources: List<String>,
        degree: Map<String, Int>,
        velocity: ChannelVelocity,
    ): Story {
        val representative = storyRepresentative(posts, tokens, degree)
        val photoPost = representative.takeIf { storyPictureOf(it) != null }
            ?: posts.firstOrNull { storyPictureOf(it) != null }

        // A reprint repeats what its source said: it brings no new fact and no update.
        val (update, newFacts) = detectUpdates(
            posts.filterIndexed { i, _ -> reprints[i] < 0 }.map { UpdateInput(it.feedKey(), it.date, it.publishedContent.captionPlain) },
        )

        // Quote: a sentence from a second independent source, the update's post preferred.
        val repIndex = posts.indexOf(representative)
        val repSource = sources[repIndex]
        val headline = postHeadline(representative.publishedContent).title
        val quote = posts.indices
            .filter { sources[it] != repSource && posts[it].forwardOrigin == null && reprints[it] < 0 }
            .sortedWith(compareByDescending<Int> { posts[it].feedKey() == update?.key }.thenBy { posts[it].date })
            .firstNotNullOfOrNull { i ->
                quoteSentence(posts[i].publishedContent.captionPlain, headline, update?.word)?.let { text ->
                    StoryQuote(
                        text = text,
                        channelName = posts[i].channelContext?.name ?: posts[i].senderName,
                        chatId = posts[i].chatId,
                        key = posts[i].feedKey(),
                    )
                }
            }

        val ratios = posts.indices.mapNotNull { i -> velocity.relative(posts[i])?.let { sources[i] to it } }
        val channels = posts.distinctBy { it.chatId }.map(::storyChannelBadge)
        return Story(
            id = id,
            trending = false,
            posts = posts.toImmutableList(),
            representative = representative,
            photoPost = photoPost,
            channels = channels.toImmutableList(),
            sourceCount = sources.toSet().size,
            firstDate = posts.first().date,
            lastDate = posts.last().date,
            update = update,
            quote = quote,
            velocityRatio = storyVelocity(ratios),
            timeline = storyTimeline(posts, tokens, newFacts, reprints),
        )
    }

    private fun trendingStory(p: TimelinePost, ratio: Double): Story = Story(
        id = "t:${p.feedKey()}",
        trending = true,
        posts = persistentListOf(p),
        representative = p,
        photoPost = p.takeIf { storyPictureOf(it) != null },
        channels = persistentListOf(storyChannelBadge(p)),
        sourceCount = 1,
        firstDate = p.date,
        lastDate = p.date,
        update = null,
        quote = null,
        velocityRatio = ratio,
        timeline = persistentListOf(StoryTimelineEntry(p, first = true, newFact = false, persistentListOf(), 0)),
    )

    /** Per-channel (views, age) of the pooled posts, for [velocityRatio]. */
    private class ChannelVelocity(feed: List<TimelinePost>, private val nowMs: Long) {
        private val byChat: Map<Long, List<Triple<String, Int, Long>>> = feed
            .filter { it.views > 0 }
            .groupBy({ it.chatId }, { Triple(it.feedKey(), it.views, nowMs - it.date) })

        fun ratio(p: TimelinePost): Double? {
            if (p.views <= 0) return null
            val key = p.feedKey()
            val others = byChat[p.chatId].orEmpty().filter { it.first != key }.map { it.second to it.third }
            return velocityRatio(p.views, nowMs - p.date, others)
        }

        /** [relativeVelocity] for ranking; null under [TRENDING_MIN_VIEWS] (too few to judge). */
        fun relative(p: TimelinePost): Double? {
            if (p.views < TRENDING_MIN_VIEWS) return null
            val key = p.feedKey()
            val others = byChat[p.chatId].orEmpty().filter { it.first != key }.map { it.second to it.third }
            return relativeVelocity(p.views, nowMs - p.date, others)
        }
    }
}

/**
 * The story screen's "how it developed": every post oldest first, except that a reprint
 * ([reprints], see [storyReprints]) folds under the post it copies (or the one that post
 * folded under) and counts as a reprint, and a post saying the same as an earlier shown one
 * ([STORY_REPEAT_JACCARD]) folds under that one — unless it brings a new fact. Folded
 * forwards count as reprints too.
 */
internal fun storyTimeline(
    posts: List<TimelinePost>,
    tokens: List<Set<String>>,
    newFacts: Set<String>,
    reprints: IntArray = IntArray(posts.size) { -1 },
): ImmutableList<StoryTimelineEntry> {
    class Shown(val index: Int, val repeats: MutableList<TimelinePost> = ArrayList(), var reprints: Int = 0)
    val shown = ArrayList<Shown>()
    val hostOf = arrayOfNulls<Shown>(posts.size)
    posts.forEachIndexed { i, p ->
        val copied = reprints.getOrElse(i) { -1 }
        val host = when {
            i == 0 -> null
            copied >= 0 -> hostOf[copied]
            p.feedKey() in newFacts -> null
            else -> shown.firstOrNull { s ->
                sameOriginal(p, posts[s.index]) || jaccard(tokens[i], tokens[s.index]) >= STORY_REPEAT_JACCARD
            }
        }
        if (host == null) {
            shown += Shown(i).also { hostOf[i] = it }
        } else {
            hostOf[i] = host
            host.repeats += p
            if (copied >= 0 || p.forwardOrigin != null || jaccard(tokens[i], tokens[host.index]) >= STORY_REPRINT_JACCARD) {
                host.reprints++
            }
        }
    }
    return shown.map { s ->
        StoryTimelineEntry(
            post = posts[s.index],
            first = s.index == 0,
            newFact = posts[s.index].feedKey() in newFacts,
            repeats = s.repeats.toImmutableList(),
            repeatReprints = s.reprints,
        )
    }.toImmutableList()
}

/**
 * The post that heads a story — its title, its card. In order:
 *  1. not a roundup ([STORY_ROUNDUP_MIN_BULLETS]) while another member is;
 *  2. an own (not forwarded) post with a real headline;
 *  3. among those, the headline that covers most of the story's core words
 *     ([storyCoreWords], [storyHeadlineCoverage]) — the post that best sums the story up;
 *  4. then the most links inside the story, the earliest, the lowest id.
 *
 * Degree alone (until Dec 2026) crowned the best-connected post, which is often the
 * longest, not the clearest: "Захисники й Захисниці України…" over "Сьогодні – День Збройних
 * Сил України", a one-line comment ("Вот это настоящее замедление") over the report about
 * Turkmenistan's internet, an English sub-head ("Feed Controls, SIM Verification and More")
 * over the release note. Replayed on the 964-post device pool and its copy 21 min later (36 h,
 * two sources, 28 stories each): 14 titles changed on each — 9 better, 3 as good, 2 worse
 * ("Зізнавайтеся, що сьогодні знайшли під подушкою…" over "День Святого Миколая відзначаємо
 * сьогодні!", and one CIA story now headed by the claim its reports repeat rather than the
 * speech).
 */
internal fun storyRepresentative(posts: List<TimelinePost>, tokens: List<Set<String>>, degree: Map<String, Int>): TimelinePost {
    val core = storyCoreWords(tokens)
    val roundup = posts.associateWith { storyIsRoundup(it.publishedContent.captionPlain) }
    val titled = posts.associateWith { it.forwardOrigin == null && !postHeadline(it.publishedContent).titleIsFallback }
    return posts
        .sortedWith(
            compareBy<TimelinePost> { roundup.getValue(it) }
                .thenByDescending { titled.getValue(it) }
                .thenByDescending { if (titled.getValue(it)) storyHeadlineCoverage(postHeadline(it.publishedContent).title, core) else 0.0 }
                .thenByDescending { degree[it.feedKey()] ?: 0 }
                .thenBy { it.date }
                .thenBy { it.id },
        )
        .first()
}

/**
 * A story's core words: tokens more than half of its posts carry (forwards count as posts
 * without tokens); when none do, every token at least two posts carry.
 */
internal fun storyCoreWords(tokens: List<Set<String>>): Set<String> {
    val counts = HashMap<String, Int>()
    for (set in tokens) for (w in set) counts[w] = (counts[w] ?: 0) + 1
    val majority = counts.filterValues { tokens.size >= 2 && it * 2 > tokens.size }.keys
    return majority.ifEmpty { counts.filterValues { it >= 2 }.keys }
}

/**
 * How well a [title] sums up a story: the number of its tokens among the story's [core]
 * words, plus the share they make of the title (a tie-break toward the tighter title).
 * -1 for a title without tokens.
 */
internal fun storyHeadlineCoverage(title: String, core: Set<String>): Double {
    val words = storyTokens(title)
    if (words.isEmpty()) return -1.0
    val hits = words.count { it in core }
    return hits + hits.toDouble() / words.size
}

/** A roundup of several events: at least [STORY_ROUNDUP_MIN_BULLETS] bulleted lines. */
internal fun storyIsRoundup(text: String): Boolean =
    text.lineSequence().count { ROUNDUP_BULLET.containsMatchIn(it) } >= STORY_ROUNDUP_MIN_BULLETS
