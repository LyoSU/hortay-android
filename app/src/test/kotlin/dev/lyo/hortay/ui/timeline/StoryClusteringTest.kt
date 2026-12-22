package dev.lyo.hortay.ui.timeline

import dev.lyo.hortay.data.ForwardOrigin
import dev.lyo.hortay.data.FormattedText
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.Reactions
import dev.lyo.hortay.data.TimelinePost
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

class StoryClusteringTest {

    private val hour = 60 * 60 * 1000L

    /** A six-letter word unique to [n], so filler posts never share a stem by accident. */
    private fun word(n: Int): String {
        var x = n
        return buildString {
            repeat(6) {
                append('a' + x % 26)
                x /= 26
            }
        }.let { "q$it" }
    }

    /** Unrelated background posts: they give the IDF a realistic base, as a real feed does. */
    private fun filler(count: Int = 30, firstChat: Long = 100): List<StoryPost> = (0 until count).map { i ->
        StoryPost(
            key = "f$i",
            chatId = firstChat + i,
            date = 0L,
            text = (0 until 10).joinToString(" ") { j -> word(1000 + i * 10 + j) },
        )
    }

    private val tankerStory =
        "Tanker drifted towards Gotland harbour, the coastguard evacuated 42 sailors overnight"
    private val bridgeStory =
        "Engineers closed the Darnytskyi bridge after inspectors found cracked girders, repairs 17 weeks"

    /** One channel's version of a story: the shared wording plus two words of its own. */
    private fun story(key: String, chatId: Long, date: Long = 0L, text: String = tankerStory) =
        StoryPost(key, chatId, date, "$text ${word(5_000 + key.hashCode() % 50_000)} ${word(60_000 + key.hashCode() % 50_000)}")

    private fun cluster(posts: List<StoryPost>) = StoryClusterer().cluster(posts)

    @Test
    fun `tokeniser stems words, keeps numbers and years, drops urls and stop words`() {
        val tokens = storyLineTokens("Обстріли Харкова: 42 поранених у 2025 році https://t.me/chan/7 Kyiv")
        // Stems are spelling-normalised: "обстріли" → "обстрили" → "обстри".
        assertTrue("обстри" in tokens)
        assertTrue("харков" in tokens)
        assertTrue("поране" in tokens)
        assertTrue("#42" in tokens)
        assertTrue("kyiv" in tokens)
        assertTrue("#2025" in tokens, "a year is a number like any other; IDF and the burst test weigh it")
        assertFalse("році" in tokens || "роци" in tokens, "stop word, matched after normalisation")
        assertFalse(tokens.any { it.startsWith("http") || it == "chan" || it == "#7" }, "urls are removed")
        assertFalse("у" in tokens, "short words are dropped")
    }

    @Test
    fun `spelling normalisation folds Ukrainian and Russian letters and drops signs`() {
        assertEquals("иииие", normalizeStorySpelling("іїыйе"))
        assertEquals("еее", normalizeStorySpelling("єэё"))
        assertEquals("г", normalizeStorySpelling("ґ"))
        assertEquals("обект", normalizeStorySpelling("об'єкт"))
        assertEquals("обект", normalizeStorySpelling("обʼєкт"))
        assertEquals("обект", normalizeStorySpelling("об’єкт"))
        assertEquals("обект", normalizeStorySpelling("объект"))
        assertEquals("израил", normalizeStorySpelling("ізраїль"))
        assertEquals("израил", normalizeStorySpelling("израиль"))
        assertEquals("kyiv 42", normalizeStorySpelling("kyiv 42"), "Latin and digits pass through")
        // The same name in both languages ends up as one token.
        assertEquals(storyLineTokens("Укренерго, Сирський"), storyLineTokens("Укрэнерго, Сырский"))
        // An apostrophe no longer splits a word into fragments.
        assertEquals(setOf("обекти"), storyLineTokens("об'єкти"))
    }

    @Test
    fun `footer lines repeated across a channel are stripped`() {
        val footer = "Subscribe to Daily Wire"
        val lines = (0 until 5).map { i ->
            1L to (if (i < 4) setOf("story number $i body", footer) else setOf("story number $i body"))
        } + (0 until 5).map { i -> 2L to setOf("other story $i", footer.takeIf { i == 0 } ?: "x$i") }
        val footers = footerLines(lines)
        assertEquals(setOf(footer), footers[1L])
        assertTrue(footers[2L].isNullOrEmpty(), "a line seen once is not a footer")

        val tokens = storyTokens("Tanker drifted near Gotland\n$footer", footers.getValue(1L))
        assertEquals(setOf("tanker", "drifte", "near", "gotlan"), tokens)
    }

    @Test
    fun `a story told by three channels links every post to the other two channels`() {
        val result = cluster(filler() + story("a", 1) + story("b", 2) + story("c", 3))
        assertEquals(setOf("a", "b", "c"), result.keys)
        assertEquals(listOf(2L, 3L), result.getValue("a").map { it.chatId }.sorted())
        assertEquals(listOf(1L, 3L), result.getValue("b").map { it.chatId }.sorted())
    }

    @Test
    fun `every post of one story names the same channels`() {
        // A, B and C tell one story; D shares other words with C only, E with D only. Two hops
        // used to give A, B and C three channels, D four and E two for one story.
        fun words(from: Int) = (0 until 8).joinToString(" ") { word(70_000 + from + it) }
        val core = words(0)
        val cd = words(100)
        val de = words(200)
        val posts = filler() + listOf(
            StoryPost("a", 1, 0L, "$core ${word(80_001)} ${word(80_002)}"),
            StoryPost("b", 2, 0L, "$core ${word(80_003)} ${word(80_004)}"),
            StoryPost("c", 3, 0L, "$core $cd"),
            StoryPost("d", 4, 0L, "$cd $de"),
            StoryPost("e", 5, 0L, "$de ${word(80_005)} ${word(80_006)}"),
        )
        val result = cluster(posts)
        assertTrue(result.isNotEmpty())
        assertEquals(1, result.values.map { peers -> peers.size }.toSet().size, result.toString())
        val chats = result.mapValues { (key, peers) -> (peers.map { it.chatId } + posts.first { it.key == key }.chatId).toSet() }
        assertEquals(1, chats.values.toSet().size, "one channel set per story: $chats")
    }

    @Test
    fun `two channels are not a story`() {
        assertTrue(cluster(filler() + story("a", 1) + story("b", 2)).isEmpty())
    }

    @Test
    fun `repeats from one channel do not count as another channel`() {
        val posts = filler() + story("a1", 1) + story("a2", 1, date = hour) + story("a3", 1, date = 2 * hour) + story("b", 2)
        assertTrue(cluster(posts).isEmpty())
    }

    @Test
    fun `posts more than 24 hours apart do not link`() {
        val late = cluster(filler() + story("a", 1) + story("b", 2, date = hour) + story("c", 3, date = 26 * hour))
        assertTrue(late.isEmpty())
        val inside = cluster(filler() + story("a", 1) + story("b", 2, date = hour) + story("c", 3, date = 23 * hour))
        assertEquals(setOf("a", "b", "c"), inside.keys)
    }

    @Test
    fun `short template posts are ignored`() {
        val alerts = (1L..4L).map { StoryPost("alert$it", it, 0L, "Air raid alert, Kyiv region") }
        assertTrue(cluster(filler() + alerts).isEmpty())
    }

    @Test
    fun `two unrelated stories sharing one word stay apart`() {
        val shared = " Zaporizhzhia"
        val posts = filler() +
            story("a", 1, text = tankerStory + shared) + story("b", 2, text = tankerStory + shared) +
            story("c", 3, text = bridgeStory + shared) + story("d", 4, text = bridgeStory + shared)
        assertTrue(cluster(posts).isEmpty())

        val withThird = posts + story("e", 5, text = bridgeStory + shared)
        val result = cluster(withThird)
        assertEquals(setOf("c", "d", "e"), result.keys)
        assertTrue(result.values.flatten().none { it.chatId == 1L || it.chatId == 2L })
    }

    /**
     * Background of a real Ukrainian news feed: many attack reports from different places
     * share the generic words ("росіяни вдарили", "загинула людина", "поранені"), so those
     * words are common, not rare, and cannot link two different events.
     */
    private fun attackReports(count: Int = 12): List<StoryPost> = (0 until count).map { i ->
        StoryPost(
            key = "n$i",
            chatId = 200L + i,
            date = 0L,
            text = "Росіяни вдарили по громаді ${word(9_000 + i * 3)}, загинула людина, є поранені, " +
                "пошкоджено будинки ${word(9_001 + i * 3)} ${word(9_002 + i * 3)}",
        )
    }

    private val rivneUkrainian =
        "У Рівному росіяни вдарили по сервісному центру Укренерго, загинула людина, ще 3 поранені. " +
            "Енергетики відновлюють живлення, Свириденко доручила перевірити захист підстанцій"
    private val rivneRussian =
        "В Ровно россияне ударили по сервисному центру Укрэнерго, погиб человек, еще 3 раненых. " +
            "Энергетики восстанавливают питание, Свириденко поручила проверить защиту подстанций"
    private val rivneSecondUkrainian =
        "Ракетний удар по Рівному: пошкоджено сервісний центр Укренерго, одна людина загинула, " +
            "3 поранені. Енергетики вже відновлюють живлення підстанцій"

    @Test
    fun `a Ukrainian and a Russian report of one event cluster with a third channel`() {
        val posts = filler() + attackReports() + listOf(
            StoryPost("ua", 1, 0L, rivneUkrainian),
            StoryPost("ru", 2, hour, rivneRussian),
            StoryPost("ua2", 3, 2 * hour, rivneSecondUkrainian),
        )
        val result = cluster(posts)
        assertEquals(setOf("ua", "ru", "ua2"), result.keys)
        assertEquals(listOf(1L, 3L), result.getValue("ru").map { it.chatId }.sorted())
        assertEquals(listOf(2L, 3L), result.getValue("ua").map { it.chatId }.sorted())
    }

    @Test
    fun `two attacks in different cities with the same generic words do not cluster`() {
        val zaporizhzhia =
            "Росіяни вдарили по Запоріжжю керованими авіабомбами, загинули 4 людини, ще 11 поранені. " +
                "Пошкоджено житлові будинки та автомобілі"
        val zaporizhzhiaOther =
            "Ворог атакував Запоріжжя авіабомбами: 4 загиблі, 11 поранених, зруйновано житлові будинки"
        val posts = filler() + attackReports() + listOf(
            StoryPost("z1", 1, 0L, zaporizhzhia),
            StoryPost("z2", 2, hour, zaporizhzhiaOther),
            StoryPost("r", 3, 2 * hour, rivneUkrainian),
        )
        // Two channels on Zaporizhzhia link to each other, but the Rivne post joins neither,
        // so no story reaches three channels.
        assertTrue(cluster(posts).isEmpty())
    }

    @Test
    fun `numbers fold across digit systems and scripts are told by their letters`() {
        assertEquals("234 and 234 and 234", foldStoryNumbers("23.4 and 23,4 and ٢٣٫٤"))
        assertEquals("12 12", foldStoryNumbers("12 ۱۲"))
        assertTrue("#12" in storyLineTokens("بنسبة ١٢ بالمئة"))
        assertEquals(Character.UnicodeScript.ARABIC, dominantStoryScript("أعلن Huang تأجيل رقائق Rubin https://example.com/latin/words"))
        assertEquals(Character.UnicodeScript.HAN, dominantStoryScript("英伟达 推迟 Rubin 芯片"))
        assertEquals(null, dominantStoryScript("2025 — 42"))
    }

    @Test
    fun `the cross-script link script is Latin or Cyrillic, and only for a post written in it`() {
        assertEquals(Character.UnicodeScript.LATIN, storyLinkScript("Rescuers brought the crew of the tanker ashore https://t.me/x"))
        assertEquals(Character.UnicodeScript.CYRILLIC, storyLinkScript("Рятувальники вивели екіпаж танкера Eagle S на берег"))
        assertEquals(null, storyLinkScript("BTC ETH SOL Binance Bybit OKX Coinbase сегодня растут"))
        assertEquals(null, storyLinkScript("جنحت الناقلة إلى الجزيرة ليلا"))
        assertEquals(null, storyLinkScript("2025 — 42"))
    }

    @Test
    fun `an Arabic and an English report meet on the Latin names and the figure they share`() {
        val posts = filler() + listOf(
            StoryPost("en1", 1, 0L, "Nvidia shares fell 12 percent after Huang announced a Rubin delay at the Taipei keynote"),
            StoryPost("en2", 2, hour, "Huang confirms the Rubin chips slip, Nvidia stock down 12 percent in Taipei trading"),
            StoryPost("ar", 3, 2 * hour, "تراجعت أسهم Nvidia بنسبة ١٢ بالمئة بعد أن أعلن Huang تأجيل رقائق Rubin في مؤتمر تايبيه"),
        )
        val result = cluster(posts)
        assertEquals(setOf("en1", "en2", "ar"), result.keys)
        assertEquals(listOf(1L, 2L), result.getValue("ar").map { it.chatId }.sorted())
    }

    @Test
    fun `result does not depend on input order`() {
        val posts = filler() + story("a", 1) + story("b", 2, date = hour) + story("c", 3) +
            story("d", 4, text = bridgeStory) + story("e", 5, text = bridgeStory) + story("f", 6, text = bridgeStory)
        val expected = cluster(posts)
        assertEquals(6, expected.size)
        repeat(5) { seed -> assertEquals(expected, cluster(posts.shuffled(Random(seed)))) }
    }

    @Test
    fun `each post is tokenised once until its text changes`() {
        val clusterer = StoryClusterer()
        val posts = filler() + story("a", 1) + story("b", 2) + story("c", 3)
        clusterer.cluster(posts)
        assertEquals(posts.size, clusterer.tokenisedCount)
        clusterer.cluster(posts)
        assertEquals(posts.size, clusterer.tokenisedCount)
        val edited = posts.map { if (it.key == "a") it.copy(text = "edited", version = 1) else it }
        val result = clusterer.cluster(edited)
        assertEquals(posts.size + 1, clusterer.tokenisedCount)
        assertTrue(result.isEmpty(), "the edited post left the story, leaving two channels")
    }

    @Test
    fun `a pass started before a session reset does not publish, and the next one starts cold`() {
        val inner = StoryClusterer()
        val session = SessionStoryClusterer(inner)
        val posts = filler() + story("a", 1) + story("b", 2) + story("c", 3)
        val before = session.currentGeneration
        assertEquals(3, session.cluster(posts, before)?.size)
        assertEquals(posts.size, inner.tokenisedCount)

        // The feed was read under `before`; the session ends before the pass runs.
        val next = session.reset()
        assertEquals(null, session.cluster(posts, before))
        assertEquals(posts.size, inner.tokenisedCount, "a stale pass does no work")

        // The first pass of the new session clears the previous account's cache first.
        assertEquals(3, session.cluster(posts, next)?.size)
        assertEquals(2 * posts.size, inner.tokenisedCount)
    }

    @Test
    fun `a reset never waits on a running pass, whose generation it retires`() {
        val session = SessionStoryClusterer()
        val posts = filler() + story("a", 1) + story("b", 2) + story("c", 3)
        val generation = session.currentGeneration
        val started = java.util.concurrent.CountDownLatch(1)
        val resetDone = java.util.concurrent.CountDownLatch(1)
        // Hold the monitor the way a long pass does; reset must not wait for it.
        val holder = Thread {
            synchronized(session) {
                started.countDown()
                resetDone.await()
            }
        }.apply { start() }
        started.await()
        session.reset()
        resetDone.countDown()
        holder.join()
        assertEquals(null, session.cluster(posts, generation))
    }

    // withStoryCoverage: merging into the feed annotations.

    private fun post(chatId: Long, id: Long): TimelinePost = TimelinePost(
        id = id,
        chatId = chatId,
        mediaAlbumId = 0L,
        senderName = "ch$chatId",
        senderHandle = null,
        avatarThumb = null,
        avatarFileId = null,
        content = PostContent.Text(FormattedText.plain("body")),
        views = 0,
        date = id,
        editDate = 0L,
        forwardOrigin = null,
        authorSignature = null,
        reply = null,
        reactions = Reactions(0, emptyList()),
        commentCount = null,
        albumMessageIds = emptyList(),
    )

    private fun badge(p: TimelinePost) =
        ChannelBadge(chatId = p.chatId, title = p.senderName, thumb = p.avatarThumb, fileId = null, latestPostDate = p.date)

    private fun scope(vararg posts: TimelinePost) = storyScopeOf(posts.toList(), ::badge)

    @Test
    fun `coverage names the other channels and leaves existing annotations alone`() {
        val a = post(1, 10)
        val b = post(2, 11)
        val c = post(3, 12)
        val peers = mapOf(a.feedKey() to listOf(StoryPeer(b.feedKey(), 2), StoryPeer(c.feedKey(), 3)))
        val series = FeedAnnotation(seriesHidden = 3, seriesKey = a.feedKey())
        val merged = withStoryCoverage(persistentMapOf(a.feedKey() to series), peers, scope(a, b, c))
        val annotation = merged.getValue(a.feedKey())
        assertEquals(listOf(2L, 3L), annotation.coveredBy.map { it.chatId })
        assertEquals(series, annotation.copy(coveredBy = persistentListOf()))
    }

    @Test
    fun `coverage needs three channels inside the current scope`() {
        val a = post(1, 10)
        val b = post(2, 11)
        val peers = mapOf(a.feedKey() to listOf(StoryPeer(b.feedKey(), 2), StoryPeer("gone", 3)))
        val annotations = persistentMapOf<String, FeedAnnotation>()
        assertSame(annotations, withStoryCoverage(annotations, emptyMap(), scope(a, b)))
        assertTrue(withStoryCoverage(annotations, peers, scope(a, b)).isEmpty())
    }

    @Test
    fun `a channel already named as a forwarder is not listed again`() {
        val a = post(1, 10)
        val b = post(2, 11)
        val c = post(3, 12)
        val d = post(4, 13)
        val forwarded = FeedAnnotation(forwardedBy = persistentListOf(badge(b)))
        val peers = mapOf(
            a.feedKey() to listOf(StoryPeer(b.feedKey(), 2), StoryPeer(c.feedKey(), 3), StoryPeer(d.feedKey(), 4)),
        )
        val merged = withStoryCoverage(persistentMapOf(a.feedKey() to forwarded), peers, scope(a, b, c, d))
        assertEquals(listOf(3L, 4L), merged.getValue(a.feedKey()).coveredBy.map { it.chatId })
        assertEquals(listOf(2L), merged.getValue(a.feedKey()).forwardedBy.map { it.chatId })
    }

    @Test
    fun `the three-channel minimum is checked after the forwarders are taken out`() {
        val a = post(1, 10)
        val b = post(2, 11)
        val c = post(3, 12)
        val forwarded = FeedAnnotation(forwardedBy = persistentListOf(badge(b)))
        val peers = mapOf(a.feedKey() to listOf(StoryPeer(b.feedKey(), 2), StoryPeer(c.feedKey(), 3)))
        val annotations = persistentMapOf(a.feedKey() to forwarded)
        val merged = withStoryCoverage(annotations, peers, scope(a, b, c))
        assertEquals(annotations, merged)
        assertTrue(merged.getValue(a.feedKey()).coveredBy.isEmpty())
    }

    @Test
    fun `a views or reactions tick leaves the scope and the coverage equal`() {
        val a = post(1, 10).copy(avatarThumb = byteArrayOf(1, 2, 3))
        val b = post(2, 11).copy(avatarThumb = byteArrayOf(4, 5))
        val c = post(3, 12)
        // The tick re-maps every post: new list, new thumb arrays with the same bytes, new counters.
        val ticked = listOf(a, b, c).map {
            it.copy(views = it.views + 7, forwardCount = 3, avatarThumb = it.avatarThumb?.copyOf())
        }
        val before = storyScopeOf(listOf(a, b, c), ::badge)
        val after = storyScopeOf(ticked, ::badge)
        assertEquals(before, after)
        val peers = mapOf(a.feedKey() to listOf(StoryPeer(b.feedKey(), 2), StoryPeer(c.feedKey(), 3)))
        val annotations = persistentMapOf<String, FeedAnnotation>()
        assertEquals(withStoryCoverage(annotations, peers, before), withStoryCoverage(annotations, peers, after))
        // A real change of what the line draws (a newer post of the channel) does not compare equal.
        assertFalse(before == storyScopeOf(ticked + post(3, 99), ::badge))
    }

    @Test
    fun `forwards of any origin are not clustering input`() {
        val own = post(1, 10).copy(content = PostContent.Text(FormattedText.plain("own words")))
        val origins = listOf(
            ForwardOrigin.Channel("src", null, sourceChatId = 9, sourceHandle = null, sourceMessageId = 5),
            ForwardOrigin.Chat("grp", null, sourceChatId = 8, sourceHandle = null),
            ForwardOrigin.User("user", userId = 7),
            ForwardOrigin.HiddenUser("hidden"),
        )
        val forwards = origins.mapIndexed { i, origin ->
            post(2L + i, 20L + i).copy(
                content = PostContent.Text(FormattedText.plain("forwarded words")),
                forwardOrigin = origin,
            )
        }
        assertEquals(listOf(own.feedKey()), storyInputOf(listOf(own) + forwards).map { it.key })
    }

    @Test
    fun `an original and its forward do not make a three-channel story with one more channel`() {
        fun text(t: String) = PostContent.Text(FormattedText.plain(t))
        val original = post(1, 10).copy(date = 0L, content = text("$tankerStory ${word(70_001)}"))
        val forward = post(2, 11).copy(
            date = hour,
            content = text("$tankerStory ${word(70_001)}"),
            forwardOrigin = ForwardOrigin.Channel("ch1", null, sourceChatId = 1, sourceHandle = null, sourceMessageId = 10),
        )
        val independent = post(3, 12).copy(date = 2 * hour, content = text("$tankerStory ${word(70_002)}"))
        val feed = listOf(original, forward, independent)
        // Control: counted as its own channel, the forward would make this a story.
        val withForward = feed.map { StoryPost(it.feedKey(), it.chatId, it.date, it.content.captionPlain) }
        assertTrue(cluster(withForward + filler()).isNotEmpty())
        // Only two channels wrote their own text: below the minimum, no story at all.
        val input = storyInputOf(feed)
        assertEquals(setOf(1L, 3L), input.map { it.chatId }.toSet())
        assertTrue(cluster(input + filler()).isEmpty())
    }

    @Test
    fun `the clustering input ignores views and reactions`() {
        val a = post(1, 10).copy(content = PostContent.Text(FormattedText.plain("some words here")))
        val ticked = a.copy(views = 500, forwardCount = 4, commentCount = 12)
        assertEquals(storyInputOf(listOf(a)), storyInputOf(listOf(ticked)))
        val edited = a.copy(editDate = 99L, content = PostContent.Text(FormattedText.plain("other words here")))
        assertFalse(storyInputOf(listOf(a)) == storyInputOf(listOf(edited)))
    }

    @Test
    fun `coverage peers drop forwarders and out-of-scope chats and keep clusterer order`() {
        val a = post(1, 10)
        val b = post(2, 11)
        val c = post(3, 12)
        val d = post(4, 13)
        val peers = listOf(
            StoryPeer(d.feedKey(), 4),
            StoryPeer(b.feedKey(), 2),
            StoryPeer("out-of-scope", 9),
            StoryPeer(c.feedKey(), 3),
        )
        val listed = coveragePeersOf(peers, listOf(badge(b)), scope(a, b, c, d))
        assertEquals(listOf(4L, 3L), listed.map { it.first.chatId })
        assertEquals(listOf(4L, 3L), listed.map { it.second.chatId })
        // Below the minimum once the forwarder is out: nothing.
        assertTrue(coveragePeersOf(peers.take(2), listOf(badge(b)), scope(a, b, c, d)).isEmpty())
    }

    @Test
    fun `the coverage sheet lists exactly the channels the line names`() {
        val a = post(1, 10)
        val b = post(2, 11)
        val c = post(3, 12).copy(content = PostContent.Text(FormattedText.plain("  the tanker story  ")))
        val d = post(4, 13)
        val forwarded = FeedAnnotation(forwardedBy = persistentListOf(badge(b)))
        val peers = mapOf(
            a.feedKey() to listOf(StoryPeer(b.feedKey(), 2), StoryPeer(c.feedKey(), 3), StoryPeer(d.feedKey(), 4)),
        )
        val feed = listOf(a, b, c, d)
        val line = withStoryCoverage(persistentMapOf(a.feedKey() to forwarded), peers, scope(a, b, c, d))
        val items = storyCoverageItems(a.feedKey(), peers, forwarded, scope(a, b, c, d), feed)
        assertEquals(line.getValue(a.feedKey()).coveredBy.map { it.chatId }, items.map { it.chatId })
        assertEquals(listOf(12L, 13L), items.map { it.messageId })
        assertEquals("the tanker story", items.first().excerpt)
        assertEquals(c.date, items.first().date)
    }

    @Test
    fun `the coverage sheet skips posts that left the feed and is empty without a line`() {
        val a = post(1, 10)
        val b = post(2, 11)
        val c = post(3, 12)
        val peers = mapOf(a.feedKey() to listOf(StoryPeer(b.feedKey(), 2), StoryPeer(c.feedKey(), 3)))
        val scope = scope(a, b, c)
        // c's post is gone from the feed (deleted) while the scope still names its chat.
        val items = storyCoverageItems(a.feedKey(), peers, null, scope, listOf(a, b))
        assertEquals(listOf(2L), items.map { it.chatId })
        // Unknown row, or a row whose line vanished: nothing to list, no crash.
        assertTrue(storyCoverageItems("missing", peers, null, scope, listOf(a, b, c)).isEmpty())
        assertTrue(storyCoverageItems(a.feedKey(), peers, null, scope(a, b), listOf(a, b, c)).isEmpty())
    }

    @Test
    fun `coverage does not change read state`() {
        val a = post(1, 10)
        val covered = FeedAnnotation(coveredBy = persistentListOf(badge(post(2, 11)), badge(post(3, 12))))
        val cursors = mapOf(1L to 9L, 2L to 100L, 3L to 100L)
        assertEquals(rowHasUnread(a, null) { cursors[it] }, rowHasUnread(a, covered) { cursors[it] })
        assertEquals(1, rowUnreadCount(a, covered) { cursors[it] })
        val read = mapOf(1L to 10L)
        assertFalse(rowHasUnread(a, covered) { read[it] })
    }

    // --- Digest graph (storyGraph) ---

    @Test
    fun `digest time penalty is about one for close posts and saturates below four`() {
        assertEquals(1.0, storyTimePenalty(0L), 0.01)
        assertEquals(2.5, storyTimePenalty(6 * hour), 1e-9)
        assertEquals(2.5, storyTimePenalty(-6 * hour), 1e-9, "symmetric in the gap")
        assertTrue(storyTimePenalty(3 * hour) < storyTimePenalty(8 * hour))
        assertTrue(storyTimePenalty(30 * hour) < STORY_TIME_PENALTY_MAX)
    }

    @Test
    fun `digest graph links a story up to the hard cap and never past it`() {
        val base = filler()
        val near = StoryClusterer().storyGraph(base + story("a", 1, 0L) + story("b", 2, 30 * hour))
        assertTrue(near.links.any { near.posts[it.a].key in setOf("a", "b") && near.posts[it.b].key in setOf("a", "b") })
        val far = StoryClusterer().storyGraph(base + story("a", 1, 0L) + story("b", 2, 37 * hour))
        assertTrue(far.links.none { far.posts[it.a].key in setOf("a", "b") && far.posts[it.b].key in setOf("a", "b") })
    }

    @Test
    fun `a time gap lowers the link similarity`() {
        val base = filler()
        fun similarity(gap: Long): Double {
            val g = StoryClusterer().storyGraph(base + story("a", 1, 0L) + story("b", 2, gap))
            return g.links.single { setOf(g.posts[it.a].key, g.posts[it.b].key) == setOf("a", "b") }.similarity
        }
        assertTrue(similarity(10 * hour) < similarity(hour))
    }

    @Test
    fun `the same picture links two posts whose words alone are too few`() {
        // Two rare words in common (~5.5 of shared weight): under the text bar of 6, over the
        // picture bar of 3.
        val shared = "${word(9001)}\n${word(9002)}"
        val a = StoryPost("a", 1, 0L, "$shared " + (0 until 8).joinToString(" ") { word(9100 + it) })
        val b = StoryPost("b", 2, hour, "$shared " + (0 until 8).joinToString(" ") { word(9200 + it) })
        val input = filler() + a + b
        fun linked(g: StoryGraph) = g.links.any { setOf(g.posts[it.a].key, g.posts[it.b].key) == setOf("a", "b") }
        assertFalse(linked(StoryClusterer().storyGraph(input)))
        val hash = 0x0F0F_3C3C_5A5A_A5A5L
        val withPicture = StoryClusterer().storyGraph(input, mapOf("a" to hash, "b" to (hash xor 0b101L)))
        assertTrue(linked(withPicture))
        assertTrue(withPicture.links.single { setOf(withPicture.posts[it.a].key, withPicture.posts[it.b].key) == setOf("a", "b") }.byPicture)
        // A different picture is no evidence.
        assertFalse(linked(StoryClusterer().storyGraph(input, mapOf("a" to hash, "b" to hash.inv()))))
    }

    @Test
    fun `same picture allows a few bits of difference and needs both hashes`() {
        assertTrue(samePicture(0L, 0b111111L))
        assertFalse(samePicture(0L, 0b1111111L))
        assertFalse(samePicture(null, 0L))
    }

    @Test
    fun `the digest graph leaves the coverage pass untouched`() {
        val posts = filler() + story("a", 1) + story("b", 2) + story("c", 3)
        val peers = cluster(posts)
        assertEquals(setOf("b", "c"), peers.getValue("a").map { it.key }.toSet())
    }

    @Test
    fun `Latin names meet their Cyrillic spelling after transliteration`() {
        fun tokens(latin: String) = storyTokens(transliterateLatin(latin)!!)
        assertTrue("киив" in tokens("Kyiv") && "киив" in storyTokens("Київ"))
        assertEquals(storyTokens("Харків"), tokens("Kharkiv"))
        assertEquals(storyTokens("Запоріжжя"), tokens("Zaporizhzhia"))
        assertTrue(storyTokens("Зеленський").containsAll(tokens("Zelensky")))
        assertEquals(storyTokens("НАТО"), tokens("NATO"))
        assertEquals(null, transliterateLatin("Лише кирилиця 155"))
        assertFalse(tokens("see https://example.com/kyiv").any { it.startsWith("кии") || it.startsWith("гттп") })
    }

    // --- Routine vocabulary by statistics, in any language (no word list) ---

    /** A feed that posts all day: one unrelated post an hour for [hours] hours. */
    private fun allDay(hours: Int, firstChat: Long = 100): List<StoryPost> = (0 until hours).map { i ->
        StoryPost("d$i", firstChat + i, i * hour, (0 until 10).joinToString(" ") { j -> word(20_000 + i * 10 + j) })
    }

    private val spanishRoutine =
        "El Gobierno anunció nuevas medidas, según fuentes oficiales, y la policía investiga lo ocurrido"

    @Test
    fun `Spanish words used all day are no evidence, a burst of a place and a figure is`() {
        // The same official phrasing in reports of seven other events over two days — spread
        // wider than the 24 h the burst window spans, so "usual" has posts to judge by...
        val routine = (0 until 7).map { i ->
            StoryPost("r$i", 400L + i, (2 + i * 6) * hour, "$spanishRoutine ${word(30_000 + i * 3)} ${word(30_001 + i * 3)}")
        }
        // ...and in three reports of three different events within one hour.
        val events = listOf("Zaragoza", "Bilbao", "Sevilla").mapIndexed { i, city ->
            StoryPost("e$i", 1L + i, 44 * hour + i * 10 * 60_000L, "$spanishRoutine en $city ${word(31_000 + i * 3)} ${word(31_001 + i * 3)}")
        }
        val pool = allDay(48) + routine + events
        assertTrue(cluster(pool).isEmpty(), "three events sharing only routine words are no story")

        // One event told by three channels: the place and the figures are new today.
        val flood = listOf(
            StoryPost("v1", 4, 45 * hour, "Inundación en Valencia: caen 120 litros por metro cuadrado y cortan la autovía A-7"),
            StoryPost("v2", 5, 45 * hour + 20 * 60_000L, "Valencia, bajo el agua: 120 litros en dos horas, la autovía A-7 sigue cortada"),
            StoryPost("v3", 6, 46 * hour, "La DANA deja 120 litros en Valencia; tráfico cortado en la autovía A-7 y colegios cerrados"),
        )
        assertEquals(setOf("v1", "v2", "v3"), cluster(pool + flood).keys)
    }

    private val germanRoutine =
        "Die Polizei ermittelt, laut Angaben der Behörden kündigte die Bundesregierung weitere Maßnahmen an"

    @Test
    fun `history of earlier days makes German routine phrasing no evidence on a cold start`() {
        val day = 24 * hour
        val today = 10 * day
        // Three different events reported in the same official phrasing, within an hour and
        // with no earlier posts in the pass: the pass alone can't tell routine words.
        val events = listOf("Hamburg", "Köln", "Dresden").mapIndexed { i, city ->
            StoryPost("e$i", 1L + i, today + 2 * hour + i * 15 * 60_000L, "$germanRoutine, in $city ${word(40_000 + i * 3)} ${word(40_001 + i * 3)}")
        }
        val pool = filler().map { it.copy(date = today + hour) } + events
        assertEquals(setOf("e0", "e1", "e2"), StoryClusterer(history = { null }).cluster(pool).keys)

        // Earlier days: the same phrasing in half of each day's posts.
        // Built per pass: a pass records its posts on the wall clock, which prunes these days.
        fun history() = dev.lyo.hortay.data.stories.StoryTermHistory(file = null).also { history ->
            for (d in 1..3) {
                val posts = (0 until 20).map { i ->
                    val own = "${word(50_000 + d * 100 + i * 3)} ${word(50_001 + d * 100 + i * 3)} ${word(50_002 + d * 100 + i * 3)}"
                    (today - d * day + i * hour) to storyTokens(if (i % 2 == 0) "$germanRoutine $own" else own)
                }
                history.observe(posts.map { it.first }, posts.map { it.second }, nowMs = today)
            }
        }
        val fresh = history()
        assertTrue(StoryClusterer(history = { fresh }).cluster(pool).isEmpty())
        // One stale post of a quiet channel in the feed doesn't switch the history off.
        val withStale = history()
        val stale = StoryPost("stale", 777, today - 9 * day, words(97_000, 8))
        assertTrue(StoryClusterer(history = { withStale }).cluster(pool + stale).isEmpty())
    }

    @Test
    fun `a decomposed letter reads as the composed one`() {
        val composed = "Київський район: Сирський приїхав"
        val decomposed = java.text.Normalizer.normalize(composed, java.text.Normalizer.Form.NFD)
        assertFalse(composed == decomposed)
        assertEquals(storyLineTokens(composed), storyLineTokens(decomposed))
        assertEquals(storyNameTokens(composed), storyNameTokens(decomposed))
    }

    @Test
    fun `an aggregator's list of outlets is not part of the post`() {
        assertTrue(isNameListLine("NV ⚪ · Цензор.НЕТ · Информатор · Апостроф · РБК-Україна · Судово-юридична газета · Главком"))
        assertTrue(isNameListLine("ЗеРада · КАРТУЗ · Львів | Times · Івано-Франківськ | Times 🔍"))
        assertFalse(isNameListLine("Суспільне · LB.ua · NV"))
        assertFalse(isNameListLine("Зеленський · заявив сьогодні на пресконференції у Києві, що переговори тривають · Умєров · Сибіга"))
        assertFalse(isNameListLine("З 15 грудня почнуть масово скасовувати бронювання"))
    }

    /** [count] words unique to [from]: filler-proof vocabulary for one post or one story. */
    // One word per line: words that always stand side by side would read as one name of
    // several words (one evidence unit, STORY_UNIT_COOCCURRENCE).
    private fun words(from: Int, count: Int) = (0 until count).joinToString("\n") { word(from + it) }

    @Test
    fun `coverage drops a moderately similar report from many hours later`() {
        // Every pair shares 8 of its 24 words: weighted Jaccard ~0.2 — a link for posts an hour
        // apart, under 0.08 once divided by the time penalty of an 11 h gap (~×4).
        val core = words(90_000, 8)
        fun post(key: String, chat: Long, date: Long, own: Int) = StoryPost(key, chat, date, "$core ${words(own, 16)}")
        val a = post("a", 1, 0L, 91_000)
        val b = post("b", 2, 0L, 92_000)
        assertEquals(setOf("a", "b", "c"), cluster(filler() + a + b + post("c", 3, hour, 93_000)).keys)
        assertTrue(cluster(filler() + a + b + post("c", 3, 11 * hour, 93_000)).isEmpty())
    }

    @Test
    fun `a short report contained in a long one links by containment`() {
        // Six shared rare words (~16 of weight) are most of the short post, a sliver of the long
        // one: weighted Jaccard ~0.06 stays under 0.08, containment ~0.7 does not.
        val shared = words(94_000, 6)
        val long = StoryPost("long", 1, 0L, "$shared ${words(95_000, 80)}")
        val short = StoryPost("short", 2, hour, "$shared ${words(96_000, 2)}")
        val g = StoryClusterer().storyGraph(filler() + long + short)
        val link = g.links.single { setOf(g.posts[it.a].key, g.posts[it.b].key) == setOf("long", "short") }
        assertEquals(STORY_SIMILARITY_THRESHOLD, link.similarity, 1e-9, "a containment link enters at the threshold")
        assertTrue(link.shared >= STORY_CONTAINMENT_MIN_SHARED_WEIGHT)
    }

    @Test
    fun `containment under the shared-weight floor links only when the long post holds all the short one's evidence`() {
        // Four shared rare words (~11 of weight): over the Jaccard path's floor of 6 and over
        // the containment ratio, under the containment path's own floor of 12. Every evidence
        // unit of the short post is in the long one, so it links; give each post two more
        // units the other lacks (shared with other channels) and it doesn't.
        val shared = words(97_000, 4)
        val long = StoryPost("long", 1, 0L, "$shared\n${words(98_000, 80)}")
        val short = StoryPost("short", 2, hour, "$shared\n${words(99_000, 4)}")
        fun linked(g: StoryGraph) = g.links.any { setOf(g.posts[it.a].key, g.posts[it.b].key) == setOf("long", "short") }
        assertTrue(linked(StoryClusterer().storyGraph(filler() + long + short)))
        val extra = words(99_500, 2)
        val shortMore = short.copy(text = "${short.text}\n$extra")
        val third = StoryPost("third", 3, hour, "$extra\n${words(99_700, 10)}")
        val extraLong = words(99_800, 2)
        val longMore = long.copy(text = "${long.text}\n$extraLong")
        val fourth = StoryPost("fourth", 4, 0L, "$extraLong\n${words(99_900, 10)}")
        assertFalse(linked(StoryClusterer().storyGraph(filler() + longMore + shortMore + third + fourth)))
    }
}
