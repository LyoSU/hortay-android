package dev.lyo.hortay.data.stories

import dev.lyo.hortay.data.ForwardOrigin
import dev.lyo.hortay.data.FormattedText
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.Reactions
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.bookmarkKey
import dev.lyo.hortay.ui.timeline.StoryClusterer
import dev.lyo.hortay.ui.timeline.StoryLink
import dev.lyo.hortay.ui.timeline.StoryPost
import dev.lyo.hortay.ui.timeline.StoryVectors
import dev.lyo.hortay.ui.timeline.feedKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StoryEngineTest {

    private val minute = 60_000L
    private val hour = 60 * minute
    private val now = 1_000L * 24 * hour

    private fun post(
        chatId: Long,
        id: Long,
        text: String = "body",
        date: Long = now - hour,
        views: Int = 0,
        forwardFrom: Long? = null,
    ): TimelinePost = TimelinePost(
        id = id,
        chatId = chatId,
        mediaAlbumId = 0L,
        senderName = "ch$chatId",
        senderHandle = null,
        avatarThumb = null,
        avatarFileId = null,
        content = PostContent.Text(FormattedText.plain(text)),
        views = views,
        date = date,
        editDate = 0L,
        forwardOrigin = forwardFrom?.let {
            ForwardOrigin.Channel(
                channelName = "src$it",
                authorSignature = null,
                sourceChatId = it,
                sourceHandle = null,
                sourceMessageId = null,
            )
        },
        authorSignature = null,
        reply = null,
        reactions = Reactions(0, emptyList()),
        commentCount = null,
        albumMessageIds = emptyList(),
    )

    private fun link(a: Int, b: Int, s: Double = 0.5) = StoryLink(a, b, s, 10.0, false)

    // --- Window ---

    @Test
    fun `window starts at a fresh break, clamped between six and thirty-six hours back`() {
        val nine = StoryBreak(now - 9 * hour - 10 * minute, now - 10 * minute)
        assertEquals(nine.startMs, storyWindowStart(now, nine))
        assertEquals(now - STORY_MIN_WINDOW_MS, storyWindowStart(now, StoryBreak(now - hour, now - minute)))
        assertEquals(now - STORY_POOL_HORIZON_MS, storyWindowStart(now, StoryBreak(now - 3 * 24 * hour, now - minute)))
        // A break that ended long ago no longer describes this visit.
        val stale = StoryBreak(now - 20 * hour, now - 4 * hour)
        assertNull(freshBreak(now, stale))
        assertEquals(now - STORY_DEFAULT_WINDOW_MS, storyWindowStart(now, stale))
    }

    @Test
    fun `a long gap starts a break, a short one keeps the stored break`() {
        assertNull(resolveStoryBreak(now, lastSeenMs = 0L, storedStart = 0L, storedEnd = 0L))
        assertEquals(StoryBreak(now - 9 * hour, now), resolveStoryBreak(now, now - 9 * hour, 0L, 0L))
        val stored = StoryBreak(now - 10 * hour, now - hour)
        assertEquals(stored, resolveStoryBreak(now, now - 5 * minute, stored.startMs, stored.endMs))
        // A clock set back is a short gap, not a break.
        assertEquals(stored, resolveStoryBreak(now, now + hour, stored.startMs, stored.endMs))
    }

    // --- Grouping ---

    @Test
    fun `density merge keeps a re-worded triangle together but a bridge cannot join two stories`() {
        // 0-1-2 is a story (two of three pairs linked); 3-4-5 another; 2-3 is one bridging link.
        val links = listOf(link(0, 1, 0.9), link(1, 2, 0.8), link(3, 4, 0.9), link(4, 5, 0.8), link(2, 3, 0.3))
        assertEquals(listOf(listOf(0, 1, 2), listOf(3, 4, 5)), groupStoryGraph(6, links))
        // Plain chaining would have merged them.
        assertEquals(1, groupStoryGraph(6, links, mergeDensity = 0.0).size)
    }

    @Test
    fun `held stories keep their posts when a stray post re-groups them`() {
        val previous = mapOf("a" to "s1", "b" to "s1", "c" to "s1")
        // This pass grouped c with someone else's posts.
        val groups = listOf(listOf("a", "b"), listOf("c", "x", "y"))
        val held = holdStoriesTogether(groups, previous, mapOf("s1" to 0L), setOf("a", "b", "c", "x", "y"))
        assertEquals(listOf(listOf("a", "b", "c"), listOf("x", "y")), held)
    }

    @Test
    fun `a story that grows or merges keeps the older id`() {
        val previous = mapOf("a" to "old", "b" to "old", "c" to "young", "d" to "young")
        val firstDates = mapOf("old" to 1L, "young" to 5L)
        val ids = assignStoryIds(listOf(listOf("a", "b", "c", "d", "e"), listOf("f", "g")), previous, firstDates) { 0L }
        assertEquals("old", ids[0])
        assertEquals("f", ids[1], "a new story is named after its earliest post")
        assertEquals(ids.size, ids.toSet().size)
    }

    // --- Independent sources ---

    @Test
    fun `forwards and mutual forwarders count as one source`() {
        val pool = listOf(
            post(2, 1, forwardFrom = 1),
            post(2, 2, forwardFrom = 1),
            post(3, 3, forwardFrom = 4),
            post(4, 4, forwardFrom = 3),
            post(5, 5, forwardFrom = 6),
        )
        val aff = forwardAffiliations(pool)
        assertEquals(aff[1], aff[2])
        assertEquals(aff[3], aff[4])
        assertNull(aff[5], "a single forward is not an affiliation")

        val story = listOf(post(1, 10), post(2, 11), post(7, 12, forwardFrom = 1), post(8, 13))
        val tokens = listOf(setOf("a", "b"), setOf("c", "d"), setOf("e"), setOf("f"))
        assertEquals(2, storySources(story, tokens, reprintsOneSource = true, affiliations = aff).toSet().size)
        assertEquals(4, storySources(story, tokens, reprintsOneSource = false, affiliations = aff).toSet().size)
    }

    @Test
    fun `an aggregator forwarding several channels does not make them one source`() {
        val pool = listOf(
            post(9, 1, forwardFrom = 1),
            post(9, 2, forwardFrom = 1),
            post(9, 3, forwardFrom = 2),
            post(9, 4, forwardFrom = 2),
            // Chats 9 and 3 forward each other: one newsroom whatever else 9 forwards.
            post(9, 5, forwardFrom = 3),
            post(3, 6, forwardFrom = 9),
        )
        val aff = forwardAffiliations(pool)
        assertNull(aff[1])
        assertNull(aff[2])
        assertEquals(3L, aff[9])
        assertEquals(3L, aff[3])
    }

    @Test
    fun `a one-word channel title counts only where the text writes it as a name`() {
        val news = post(9, 9).copy(senderName = "⚡️ Новини")
        assertFalse(mentionsChannel("Головні новини дня: рада ухвалила бюджет", news))
        assertFalse(mentionsChannel("Рада ухвалила бюджет. Новини економіки", news))
        assertTrue(mentionsChannel("Рада ухвалила бюджет, пише Новини", news))
        val bloomberg = post(9, 9).copy(senderName = "Bloomberg")
        assertTrue(mentionsChannel("Oil prices fell, according to Bloomberg", bloomberg))
        assertTrue(mentionsChannel("Bloomberg: ціни на нафту впали", bloomberg))
    }

    @Test
    fun `a near-verbatim copy from another chat counts as its original`() {
        val tokens = listOf(setOf("a", "b", "c", "d", "e"), setOf("a", "b", "c", "d", "e"), setOf("x", "y"))
        val posts = listOf(post(1, 1), post(2, 2), post(3, 3))
        assertEquals(2, storySources(posts, tokens, true, emptyMap()).toSet().size)
    }

    // --- Updates ---

    @Test
    fun `counted numbers skip times, dates, spans and years`() {
        val mentions = numberMentions("О 09:40 загинули 5 людей, ще 12 поранених. 3 години тому, 5 грудня 2025 року")
        assertEquals(listOf("5", "12"), mentions.map { it.value })
        assertTrue(numberMentions("2024 року").isEmpty())
    }

    @Test
    fun `the last changed count is the update and marks its post a new fact`() {
        val (update, newFacts) = detectUpdates(
            listOf(
                UpdateInput("a", 0L, "Внаслідок удару 4 загиблих у місті"),
                UpdateInput("b", 10 * minute, "Внаслідок удару 4 загиблих у місті, кажуть рятувальники"),
                UpdateInput("c", 2 * hour, "Кількість зросла: 5 загиблих у місті"),
            ),
        )
        assertNotNull(update)
        assertEquals("4", update!!.from)
        assertEquals("5", update.to)
        assertEquals("c", update.key)
        assertEquals(setOf("c"), newFacts)
    }

    @Test
    fun `a new figure without a before value is a plain update only after a while`() {
        val early = detectUpdates(listOf(UpdateInput("a", 0L, "Пожежа на складі"), UpdateInput("b", 5 * minute, "Гасять 30 рятувальників")))
        assertNull(early.first)
        assertEquals(setOf("b"), early.second)
        val late = detectUpdates(listOf(UpdateInput("a", 0L, "Пожежа на складі"), UpdateInput("b", hour, "Гасять 30 рятувальників")))
        assertEquals("b", late.first?.key)
        assertNull(late.first?.from)
    }

    // --- Quote ---

    @Test
    fun `quote is one plain sentence that is not the headline and prefers the update word`() {
        val text = "Міст закрили на ремонт.\nІнженери знайшли тріщини в балках після планової перевірки. " +
            "Рух перекрито до ранку, повідомили 5 рятувальників на місці події. https://t.me/x/1"
        assertEquals(
            "Інженери знайшли тріщини в балках після планової перевірки.",
            quoteSentence(text, headline = "Міст закрили на ремонт."),
        )
        assertEquals(
            "Рух перекрито до ранку, повідомили 5 рятувальників на місці події.",
            quoteSentence(text, headline = "Міст закрили на ремонт.", prefer = "рятувальників"),
        )
        assertNull(quoteSentence("Коротко.", headline = ""))
    }

    // --- Trending ---

    @Test
    fun `velocity ratio compares against the channel median of similar age`() {
        val others = List(6) { 1_000 to 2 * hour }
        val ratio = velocityRatio(views = 3_000, ageMs = 2 * hour, others = others)
        assertEquals(3.0, ratio!!, 1e-9)
        assertNull(velocityRatio(3_000, 2 * hour, others.take(4)), "too few comparable posts")
        // Posts of a very different age are not comparable.
        assertNull(velocityRatio(3_000, 2 * hour, List(6) { 1_000 to 30 * hour }))
    }

    // --- Picture hash ---

    @Test
    fun `dHash is stable under brightness shifts and null for a flat frame`() {
        val grid = IntArray(DHASH_WIDTH * DHASH_HEIGHT) { i -> ((i * 37) xor (i * 11)) and 0xFF }
        val hash = dHash(grid)
        assertNotNull(hash)
        assertEquals(hash, dHash(IntArray(grid.size) { grid[it] + 20 }), "a brighter copy hashes the same")
        assertNull(dHash(IntArray(DHASH_WIDTH * DHASH_HEIGHT) { 128 }))
        assertNull(dHash(IntArray(10)))
    }

    // --- End to end ---

    private val tanker = "Tanker drifted towards Gotland harbour, the coastguard evacuated 42 sailors overnight"

    /** A six-letter word unique to [n] (letters only, like the clustering tests use). */
    private fun word(n: Int): String {
        var x = n
        return buildString {
            repeat(6) {
                append('a' + x % 26)
                x /= 26
            }
        }.let { "q$it" }
    }

    /** Four words of a channel's own around the shared report, so copies stay under the reprint bar. */
    private fun own(n: Int) = (0 until 4).joinToString(" ") { word(50_000 + n * 10 + it) }

    private fun fillerPool(): List<TimelinePost> = (0 until 30).map { i ->
        post(100L + i, 1_000L + i, (0 until 10).joinToString(" ") { j -> word(1000 + i * 10 + j) }, date = now - 2 * hour)
    }

    private fun engine() = StoryEngine(hasher = { _, _ -> null })

    @Test
    fun `three independent channels make a story, two or a forward do not`() {
        val story = listOf(
            post(1, 1, "$tanker ${own(1)}", date = now - 3 * hour),
            post(2, 2, "$tanker ${own(2)}", date = now - 2 * hour),
            post(3, 3, "$tanker ${own(3)}", date = now - hour),
        )
        val digest = engine().compute(fillerPool() + story, emptySet(), StoriesPrefs(), null, now)
        val s = digest.stories.single { !it.trending }
        assertEquals(3, s.sourceCount)
        assertEquals(now - 3 * hour, s.firstDate)

        val withForward = listOf(story[0], story[1], post(3, 3, "$tanker ${own(3)}", date = now - hour, forwardFrom = 1))
        val d2 = engine().compute(fillerPool() + withForward, emptySet(), StoriesPrefs(), null, now)
        assertTrue(d2.stories.none { !it.trending })
        val d3 = engine().compute(fillerPool() + withForward, emptySet(), StoriesPrefs(minSources = 2), null, now)
        assertEquals(2, d3.stories.single { !it.trending }.sourceCount)
    }

    @Test
    fun `a story keeps its id when a new channel joins`() {
        val e = engine()
        val first = listOf(
            post(1, 1, "$tanker ${own(1)}", date = now - 3 * hour),
            post(2, 2, "$tanker ${own(2)}", date = now - 2 * hour),
            post(3, 3, "$tanker ${own(3)}", date = now - hour),
        )
        val id = e.compute(fillerPool() + first, emptySet(), StoriesPrefs(), null, now).stories.single().id
        val grown = first + post(4, 4, "$tanker ${own(4)}", date = now - 10 * minute)
        val next = e.compute(fillerPool() + grown, emptySet(), StoriesPrefs(), null, now).stories.single()
        assertEquals(id, next.id)
        assertEquals(4, next.sourceCount)
        assertEquals(first[0].feedKey(), id, "named after its earliest post")
        assertNotEquals("", id)
    }

    @Test
    fun `bookmark-only rows and old stories stay out`() {
        val story = listOf(
            post(1, 1, "$tanker ${own(1)}", date = now - 3 * hour),
            post(2, 2, "$tanker ${own(2)}", date = now - 2 * hour),
            post(3, 3, "$tanker ${own(3)}", date = now - hour),
        )
        val excluded = setOf(story[2].bookmarkKey())
        assertTrue(engine().compute(fillerPool() + story, excluded, StoriesPrefs(), null, now).stories.isEmpty())
        val old = story.map { it.copy(date = it.date - 30 * hour) }
        assertFalse(engine().compute(fillerPool() + old, emptySet(), StoriesPrefs(), null, now).stories.any { !it.trending })
    }

    // --- Same-chat copies ---

    @Test
    fun `a post one channel published twice shows once but stays a member`() {
        val first = post(1, 1, "$tanker ${own(1)}", date = now - 3 * hour)
        val twin = post(1, 10, "  ${"$tanker ${own(1)}".uppercase()}\n", date = now - 3 * hour)
        val story = listOf(
            first,
            twin,
            post(2, 2, "$tanker ${own(2)}", date = now - 2 * hour),
            post(3, 3, "$tanker ${own(3)}", date = now - hour),
        )
        val s = engine().compute(fillerPool() + story, emptySet(), StoriesPrefs(), null, now).stories.single { !it.trending }
        assertEquals(3, s.posts.size)
        assertEquals(1, s.posts.count { it.chatId == 1L })
        assertEquals(first.feedKey(), s.posts.first().feedKey(), "the earliest copy is the one shown")
        assertEquals(listOf(twin.feedKey()), s.copies.map { it.feedKey() })
        assertEquals(story.map { it.feedKey() }.toSet(), s.members.map { it.feedKey() }.toSet())
        assertEquals(3, s.sourceCount)
        assertEquals(3, s.timeline.size + s.timeline.sumOf { it.repeats.size })
        assertTrue(s.timeline.none { e -> e.post.feedKey() == twin.feedKey() || e.repeats.any { it.feedKey() == twin.feedKey() } })
        assertEquals(10L, s.readMarks()[1L], "marking the story read covers the copy")
        assertEquals(4, s.unreadCount { 0L })
    }

    @Test
    fun `same-chat copies need the same text and picture, other chats never count`() {
        val a = post(1, 1, "Tesla, SpaceX call off merger")
        val sameChat = post(1, 2, "tesla,  spacex call off merger")
        val otherChat = post(2, 3, "Tesla, SpaceX call off merger")
        val otherText = post(1, 4, "Tesla, SpaceX call off merger, again")
        val (shown, copies) = storySameChatCopies(listOf(a, sameChat, otherChat, otherText)) { _, _ -> true }
        assertEquals(listOf(a, otherChat, otherText), shown)
        assertEquals(listOf(sameChat), copies)

        val (shownNoPic, copiesNoPic) = storySameChatCopies(listOf(a, sameChat)) { _, _ -> false }
        assertEquals(listOf(a, sameChat), shownNoPic, "a different picture keeps both")
        assertTrue(copiesNoPic.isEmpty())

        val empty = listOf(post(1, 5, ""), post(1, 6, ""))
        assertEquals(empty, storySameChatCopies(empty) { _, _ -> true }.first, "nothing to compare")
    }

    // --- Smart grouping: the model proposes, words / picture / time confirm ---

    /** Every listed post gets the same unit vector: cosine 1 between them, the strongest proposal. */
    private fun sameVector(vararg posts: List<TimelinePost>): StoryVectors {
        val out = HashMap<String, FloatArray>()
        posts.forEachIndexed { g, group ->
            for (p in group) out[p.feedKey()] = FloatArray(posts.size) { if (it == g) 1f else 0f }
        }
        return StoryVectors(out, candidateThreshold = 0.9f)
    }

    private fun sources(d: StoriesDigest) = d.stories.filterNot { it.trending }.map { it.sourceCount }

    // One event, three wordings: a pair shares only the place and the figure (two rare
    // words), under the word-matching bar of six but over the model's corroboration bar.
    private val oilDepot = listOf(
        post(1, 1, "Уночі дрони атакували нафтобазу у Новоросійську, спалахнули 12 цистерн з пальним", date = now - 3 * hour),
        post(2, 2, "Беспилотники ударили по нефтебазе в Новороссийске, горят 12 резервуаров с топливом", date = now - 2 * hour),
        post(3, 3, "Масована атака безпілотників на порт Новоросійська: вогонь охопив 12 ємностей", date = now - hour),
    )

    @Test
    fun `same event worded differently joins only with the model`() {
        assertTrue(sources(engine().compute(fillerPool() + oilDepot, emptySet(), StoriesPrefs(), null, now)).isEmpty())
        val withModel = engine().compute(fillerPool() + oilDepot, emptySet(), StoriesPrefs(), null, now, sameVector(oilDepot))
        assertEquals(listOf(3), sources(withModel))
    }

    @Test
    fun `high cosine without corroboration, or too far apart, never joins`() {
        // Different places, objects and counts in the same hour: one generic word in common.
        val explosions = listOf(
            post(1, 1, "Вибухи у Києві: уламки впали на Оболоні, пошкоджено три будинки", date = now - 3 * hour),
            post(2, 2, "Вибухи у Харкові: влучання по Салтівці, горить склад техніки", date = now - 2 * hour),
            post(3, 3, "Вибухи в Одесі: атакована портова інфраструктура, знеструмлено район", date = now - hour),
        )
        val close = engine().compute(fillerPool() + explosions, emptySet(), StoriesPrefs(), null, now, sameVector(explosions))
        assertTrue(sources(close).isEmpty())
        // The oil-depot wordings, but on three different nights 14 h apart.
        val nights = oilDepot.mapIndexed { i, p -> p.copy(date = now - hour - (2 - i) * 14 * hour) }
        val far = engine().compute(fillerPool() + nights, emptySet(), StoriesPrefs(minSources = 2), null, now, sameVector(nights))
        assertTrue(sources(far).isEmpty())
    }

    @Test
    fun `an English report of the same event joins a Ukrainian story through shared names and a figure`() {
        val uk = post(1, 1, "Зеленський і генсек НАТО обговорили у Львові постачання 155 систем протиповітряної оборони", date = now - 3 * hour)
        val ru = post(2, 2, "Зеленский и генсек НАТО обсудили поставки 155 систем ПВО", date = now - 2 * hour)
        val en = post(3, 3, "Zelensky and the NATO chief discussed deliveries of 155 air defence systems", date = now - hour)
        val pool = fillerPool() + listOf(uk, ru, en)
        // Words alone join all three: "Zelensky" and "NATO" meet their Cyrillic spelling, the
        // figure is the same, and the pair's similarity counts only the words an English post
        // could share with a Cyrillic one (script-invariant anchors).
        val words = engine().compute(pool, emptySet(), StoriesPrefs(), null, now)
        assertEquals(listOf(3), sources(words))
        val withModel = engine().compute(pool, emptySet(), StoriesPrefs(), null, now, sameVector(listOf(uk, ru, en)))
        assertEquals(listOf(3), sources(withModel))
        assertEquals(setOf(uk, ru, en).map { it.feedKey() }.toSet(), withModel.stories.single().posts.map { it.feedKey() }.toSet())
    }

    @Test
    fun `memes and hobby posts the model finds alike never make a story`() {
        val cats = listOf(
            post(1, 1, "Котик спить на клавіатурі, понеділок саме такий, яким має бути", date = now - 3 * hour),
            post(2, 2, "Мій кіт знову зайняв ноутбук замість мене, робота почекає до вечора", date = now - 2 * hour),
            post(3, 3, "Коли пухнастий начальник вирішив, що сьогодні вихідний для всіх", date = now - hour),
            post(4, 4, "Субботнее настроение: кот, плед и никаких планов на выходные дни", date = now - hour),
        )
        val d = engine().compute(fillerPool() + cats, emptySet(), StoriesPrefs(minSources = 2), null, now, sameVector(cats))
        assertTrue(sources(d).isEmpty())
    }

    @Test
    fun `without the model the digest is exactly the word-matching one`() {
        val tankerStory = listOf(
            post(1, 1, "$tanker ${own(1)}", date = now - 3 * hour),
            post(2, 2, "$tanker ${own(2)}", date = now - 2 * hour),
            post(3, 3, "$tanker ${own(3)}", date = now - hour),
        )
        val pool = fillerPool() + tankerStory + oilDepot.map { it.copy(chatId = it.chatId + 10) }
        val baseline = engine().compute(pool, emptySet(), StoriesPrefs(minSources = 2), null, now)
        assertEquals(baseline, engine().compute(pool, emptySet(), StoriesPrefs(minSources = 2), null, now, null))
        assertEquals(
            baseline,
            engine().compute(pool, emptySet(), StoriesPrefs(minSources = 2), null, now, StoryVectors(emptyMap(), 0.9f)),
        )
        // Every post embedded, but every pair under the candidate bar: nothing is proposed.
        val apart = StoryVectors(pool.mapIndexed { i, p -> p.feedKey() to FloatArray(pool.size) { if (it == i) 1f else 0f } }.toMap(), 0.9f)
        assertEquals(baseline, engine().compute(pool, emptySet(), StoriesPrefs(minSources = 2), null, now, apart))
    }

    // --- Cross-script rule (BGE-M3 only): two scripts, cosine alone ---

    /** A four-channel English story the words group on their own. */
    private fun tankerFour() = (1..4).map { c -> post(c.toLong(), c.toLong(), "$tanker ${own(c)}", date = now - 3 * hour + c * 10 * minute) }

    // The same event in Ukrainian, without a name, figure or word the English reports share.
    private val tankerUk = post(5, 5, "Судно віднесло до острова, рятувальники вночі вивели весь екіпаж на берег", date = now - 2 * hour)

    /** Vectors: [tankerUk] at cosine [cosine] to the story's first post; nobody else embedded. */
    private fun crossVectors(story: List<TimelinePost>, cosine: Float, threshold: Float?) = StoryVectors(
        mapOf(
            story.first().feedKey() to floatArrayOf(1f, 0f),
            tankerUk.feedKey() to floatArrayOf(cosine, kotlin.math.sqrt(1f - cosine * cosine)),
        ),
        candidateThreshold = 0.64f,
        crossScriptLinkThreshold = threshold,
    )

    private fun storyKeys(d: StoriesDigest) = d.stories.filterNot { it.trending }.map { s -> s.posts.map { it.feedKey() }.toSet() }

    @Test
    fun `a report in another script joins a formed story on the cosine alone, past density and anchors`() {
        val story = tankerFour()
        val pool = fillerPool() + story + tankerUk
        val d = engine().compute(pool, emptySet(), StoriesPrefs(), null, now, crossVectors(story, 0.8f, threshold = 0.72f))
        // One link to one of four members (density 1/4) and no word in the story's core.
        assertEquals(listOf((story + tankerUk).map { it.feedKey() }.toSet()), storyKeys(d))
    }

    @Test
    fun `under the cross-script threshold, or for a model without the rule, the report stays out`() {
        val story = tankerFour()
        val pool = fillerPool() + story + tankerUk
        val englishOnly = listOf(story.map { it.feedKey() }.toSet())
        val below = engine().compute(pool, emptySet(), StoriesPrefs(), null, now, crossVectors(story, 0.68f, threshold = 0.72f))
        assertEquals(englishOnly, storyKeys(below))
        val noRule = engine().compute(pool, emptySet(), StoriesPrefs(), null, now, crossVectors(story, 0.8f, threshold = null))
        assertEquals(englishOnly, storyKeys(noRule))
        assertEquals(storyKeys(engine().compute(pool, emptySet(), StoriesPrefs(), null, now)), storyKeys(noRule))
    }

    @Test
    fun `two Cyrillic posts never link on the cosine alone`() {
        // Ukrainian and Russian are one script: the same-template lookalikes live there.
        val uk = StoryPost("uk", 1, now - 2 * hour, "Уночі над столицею лунали вибухи, працювала протиповітряна оборона, мешканців просять лишатися в укриттях")
        val ru = StoryPost("ru", 2, now - hour, "Ночью в городе гремели взрывы, сработала система ПВО, жителей призывают оставаться в убежищах")
        val filler = fillerPool().map { StoryPost(it.feedKey(), it.chatId, it.date, it.content.captionPlain) }
        val same = floatArrayOf(1f, 0f)
        val vectors = StoryVectors(mapOf("uk" to same, "ru" to same), candidateThreshold = 0.64f, crossScriptLinkThreshold = 0.72f)
        val graph = StoryClusterer().storyGraph(filler + uk + ru, vectors = vectors)
        assertTrue(graph.links.none { it.crossScript }, "no cross-script link inside one script")
        assertTrue(graph.links.none { graph.posts[it.a].key in setOf("uk", "ru") && graph.posts[it.b].key in setOf("uk", "ru") })
    }

    @Test
    fun `only a Latin and a Cyrillic post, each written in its script, link on the cosine alone`() {
        val en = StoryPost("en", 1, now - 2 * hour, "The tanker drifted onto the island overnight and rescuers brought the whole crew ashore")
        val ar = StoryPost("ar", 2, now - hour, "جنحت الناقلة إلى الجزيرة ليلا وأنقذ رجال الإنقاذ الطاقم بأكمله ونقلوه إلى الشاطئ")
        // Russian, but mostly Latin letters: one language, not a cross-script pair.
        val ruTickers = StoryPost("ru", 3, now - hour, "BTC ETH SOL Binance Bybit OKX Coinbase сегодня растут")
        val filler = fillerPool().map { StoryPost(it.feedKey(), it.chatId, it.date, it.content.captionPlain) }
        val same = floatArrayOf(1f, 0f)
        val vectors = StoryVectors(mapOf("en" to same, "ar" to same, "ru" to same), candidateThreshold = 0.64f, crossScriptLinkThreshold = 0.72f)
        val graph = StoryClusterer().storyGraph(filler + en + ar + ruTickers, vectors = vectors)
        assertTrue(graph.links.none { it.crossScript }, "Arabic was never measured; a ticker-heavy Russian post is not Latin")
    }

    @Test
    fun `a cross-script link merges groups past density and anchors, never through a roundup`() {
        val anchors = listOf(setOf("x", "y"), setOf("x", "y"), setOf("x", "y"), setOf("x", "y"), setOf("z"))
        val words = listOf(link(0, 1), link(0, 2), link(0, 3), link(1, 2), link(1, 3), link(2, 3))
        val plain = StoryLink(0, 4, 0.0, 0.0, byPicture = false, byModel = true)
        val cross = StoryLink(0, 4, 0.0, 0.0, byPicture = false, byModel = true, crossScript = true)
        assertEquals(listOf(listOf(0, 1, 2, 3)), groupStoryGraph(5, words + plain, anchors = anchors))
        assertEquals(listOf(listOf(0, 1, 2, 3, 4)), groupStoryGraph(5, words + cross, anchors = anchors))
        // A roundup already in a group bridges nothing, cross-script or not.
        val roundups = listOf(true, false, false, false, false)
        assertEquals(listOf(listOf(0, 1, 2, 3)), groupStoryGraph(5, words + cross, anchors = anchors, roundups = roundups))
    }

    // --- On-device regressions (Dec 2026, guest mode, 53 channels) ---

    // A service centre hit in Rivne, told by four channels (one in Russian).
    private val rivneServiceCentre = listOf(
        post(1, 1, "У Рівному внаслідок атаки на сервісний центр загинула людина, ще одна поранена, повідомив голова ОВА Олександр Коваль", date = now - 4 * hour),
        post(2, 2, "Росіяни вдарили по сервісному центру у Рівному: є загиблий, на парковці горять автомобілі", date = now - 4 * hour + 10 * minute),
        post(3, 3, "Коваль: у Рівному під удар потрапив сервісний центр, загинула людина", date = now - 4 * hour + 20 * minute),
        post(4, 4, "Россияне ударили дроном по сервисному центру в Ровно, погиб человек, горят автомобили на парковке", date = now - 4 * hour + 30 * minute),
    )

    // Different events the model put next to it: they share the war vocabulary ("внаслідок
    // атаки загинула людина, ще одна поранена") and, two of them, the name "Нова пошта".
    private val lookalikes = listOf(
        post(5, 5, "У Чернігові внаслідок атаки дронів загинула людина, ще одна поранена: уражено термінал «Нової пошти»", date = now - 3 * hour),
        post(6, 6, "Шевченківський район Києва: внаслідок атаки загинула людина, ще одна поранена, пошкоджено багатоповерхівку", date = now - 3 * hour),
        post(7, 7, "Співвласники «Нової пошти» вийшли з капіталу iPost, компанію очолить новий директор", date = now - 2 * hour),
        post(8, 8, "У Квасилові внаслідок атаки дрона загинула людина, ще одна поранена, пошкоджено приватний будинок", date = now - 2 * hour),
    )

    // A day and a half of a war-news feed: strikes elsewhere reported in the same words every
    // couple of hours, so that vocabulary is routine, not evidence.
    private fun routineStrikes(): List<TimelinePost> = (0 until 14).map { i ->
        post(
            300L + i, 3_000L + i,
            "Внаслідок атаки дронів на громаду ${word(7_000 + i)} загинула людина, ще одна поранена, пошкоджено будинки",
            date = now - 34 * hour + i * 2 * hour,
        )
    }

    @Test
    fun `a story does not chain through war vocabulary or a shared company name`() {
        val all = rivneServiceCentre + lookalikes
        val d = engine().compute(fillerPool() + routineStrikes() + all, emptySet(), StoriesPrefs(), null, now, sameVector(all))
        val stories = d.stories.filterNot { it.trending }
        assertEquals(1, stories.size, stories.map { s -> s.posts.map { it.chatId } }.toString())
        assertEquals(rivneServiceCentre.map { it.feedKey() }.toSet(), stories.single().posts.map { it.feedKey() }.toSet())
    }

    @Test
    fun `generic war words alone never corroborate a model proposal`() {
        // Same hour, same template, different places: only the vocabulary is shared.
        val strikes = listOf(
            post(1, 1, "Внаслідок атаки дронів на Кременчук загинула людина, ще одна поранена, пошкоджено будинки", date = now - 3 * hour),
            post(2, 2, "Внаслідок атаки дронів на Миколаїв загинула людина, ще одна поранена, пошкоджено будинки", date = now - 2 * hour),
            post(3, 3, "Внаслідок атаки дронів на Херсон загинула людина, ще одна поранена, пошкоджено будинки", date = now - hour),
        )
        val d = engine().compute(fillerPool() + strikes, emptySet(), StoriesPrefs(minSources = 2), null, now, sameVector(strikes))
        assertTrue(sources(d).isEmpty())
    }

    @Test
    fun `groups merge only around a token both of them carry`() {
        // 0-1 share "rivne", 2-3 share "chernihiv"; 1-2 is a strong link through another word.
        val anchors = listOf(setOf("rivne", "a"), setOf("rivne", "post"), setOf("chernihiv", "post"), setOf("chernihiv", "b"))
        val links = listOf(link(0, 1, 0.9), link(2, 3, 0.9), link(1, 2, 0.8), link(0, 3, 0.7))
        assertEquals(listOf(listOf(0, 1), listOf(2, 3)), groupStoryGraph(4, links, anchors = anchors))
        assertEquals(1, groupStoryGraph(4, links).size, "density alone lets them merge")
    }

    @Test
    fun `two groups meet on words half of each carries, a lone post only on what both carry`() {
        // A Ukrainian pair (0, 1) and a Ukrainian–Russian pair (2, 3) of one strike: the second
        // pair has only "parking" in common, but half of it also carries the city and the place.
        val anchors = listOf(
            setOf("rivne", "servis", "koval"),
            setOf("rivne", "servis", "centre"),
            setOf("rivne", "servis", "parking"),
            setOf("rovno", "parking", "cars"),
        )
        val links = listOf(link(0, 1, 0.3), link(2, 3, 0.29), link(1, 2, 0.1), link(0, 2, 0.09))
        assertEquals(listOf(listOf(0, 1, 2, 3)), groupStoryGraph(4, links, anchors = anchors))

        // A trailer post joining a concept-art pair of the same game: the pair agrees on the
        // game and the artist, the trailer carries the game and one word of one of them.
        val art = listOf(setOf("marathon", "artist", "queen"), setOf("marathon", "artist", "mullins"), setOf("marathon", "queen", "trailer"))
        assertEquals(listOf(listOf(0, 1)), groupStoryGraph(3, listOf(link(0, 1, 0.3), link(0, 2, 0.2), link(1, 2, 0.15)), anchors = art))
    }

    private fun graphOf(posts: List<TimelinePost>, anchors: List<Set<String>>) = dev.lyo.hortay.ui.timeline.StoryGraph(
        posts.map { dev.lyo.hortay.ui.timeline.StoryPost(it.feedKey(), it.chatId, it.date, it.publishedContent.captionPlain) },
        posts.map { (0 until 8).map { i -> "t$i" }.toSet() },
        emptyList(),
        anchors,
    )

    @Test
    fun `a late report joins the story whose core it repeats, a digest mentioning it does not`() {
        val story = (1L..3L).map { post(it, it, "report $it", date = now - 6 * hour + it * minute) }
        val core = setOf("rivne", "servis", "koval", "#3")
        val late = post(4, 4, "late report", date = now - 5 * hour)
        val digest = post(5, 5, "weekly digest", date = now - 5 * hour)
        val anchors = List(3) { core + "own$it" } +
            listOf(core + "late", setOf("rivne", "servis", "koval") + (0 until 70).map { "other$it" })
        val joined = attachToStories(listOf(listOf(0, 1, 2)), graphOf(story + late + digest, anchors))
        // The digest carries three of the four core units, but they are 4 % of its anchors.
        assertEquals(listOf(listOf(0, 1, 2, 3)), joined)
    }

    @Test
    fun `a late report whose subject the story's core lacks does not join it`() {
        val story = (1L..3L).map { post(it, it, "report $it", date = now - 6 * hour + it * minute) }
        val core = setOf("simpso", "kino", "trailer", "#2027")
        val other = post(4, 4, "another film's release date", date = now - 5 * hour)
        val anchors = List(3) { core + "own$it" } + listOf(core + "baron")
        fun graph(subject: String?) = dev.lyo.hortay.ui.timeline.StoryGraph(
            (story + other).map { dev.lyo.hortay.ui.timeline.StoryPost(it.feedKey(), it.chatId, it.date, it.publishedContent.captionPlain) },
            List(4) { (0 until 8).map { i -> "t$i" }.toSet() },
            emptyList(),
            anchors,
            subjects = listOf(null, null, null, subject),
        )
        assertEquals(listOf(listOf(0, 1, 2, 3)), attachToStories(listOf(listOf(0, 1, 2)), graph("simpso")))
        assertEquals(listOf(listOf(0, 1, 2)), attachToStories(listOf(listOf(0, 1, 2)), graph("baron")))
    }

    @Test
    fun `a one-line post joins as a leaf when it carries the core and stands in the story's time`() {
        val story = (1L..3L).map { post(it, it, "report $it", date = now - 6 * hour + it * minute) }
        val core = setOf("letter", "nyt", "#330")
        fun graph(date: Long) = dev.lyo.hortay.ui.timeline.StoryGraph(
            (story + post(4, 4, "one line", date = date)).map {
                dev.lyo.hortay.ui.timeline.StoryPost(it.feedKey(), it.chatId, it.date, it.publishedContent.captionPlain)
            },
            List(3) { (0 until 8).map { i -> "t$i" }.toSet() } + listOf(setOf("letter", "nyt", "#330", "source")),
            emptyList(),
            List(3) { core + "own$it" } + listOf(setOf("letter", "#330", "source")),
        )
        assertEquals(listOf(listOf(0, 1, 2, 3)), attachToStories(listOf(listOf(0, 1, 2)), graph(now - 5 * hour)))
        // Two hours after the last report: past the margin.
        assertEquals(listOf(listOf(0, 1, 2)), attachToStories(listOf(listOf(0, 1, 2)), graph(now - 6 * hour + 3 * minute + 2 * hour)))
    }

    @Test
    fun `link-only lines and an outlet list never make a post a roundup`() {
        val links = (1..STORY_ROUNDUP_MIN_BULLETS).joinToString("\n") { "• https://example.com/news/$it" }
        assertFalse(storyIsRoundup("Танкер дрейфує біля Готланда, евакуйовано 42 моряків\n$links"))
        val outlets = "• NV · Цензор.НЕТ · Информатор · Апостроф · РБК-Україна · Главком"
        val one = "Танкер дрейфує біля Готланда, евакуйовано 42 моряків\n" + List(STORY_ROUNDUP_MIN_BULLETS) { outlets }.joinToString("\n")
        assertFalse(storyIsRoundup(one))
    }

    // --- On-device regressions (Dec 2026, signed in, 444 channels, EmbeddingGemma) ---

    // A TON developer's announcement, and a channel quoting it word for word.
    private val tonAnnouncement = post(
        1, 1,
        "В течение двух недель популярные кошельки TON получат поддержку создания постквантовых ключей. " +
            "Переход на постквантовую криптографию защитит средства пользователей от квантовых компьютеров будущего",
        date = now - 4 * hour,
    ).copy(senderName = "Анатолий Макосов")
    private val tonQuote = post(
        2, 2,
        "💎 «В течение двух недель популярные кошельки TON получат поддержку создания постквантовых ключей», — Анатолий Макосов",
        date = now - 4 * hour + 9 * minute,
    )

    // AI companies on weaknesses in encryption: another story told in the same vocabulary.
    private val aiStatement = listOf(
        post(4, 4, "Anthropic и OpenAI выпустили совместное заявление: их модели нашли уязвимости в шифровании, на котором держится безопасность интернета", date = now - 2 * hour),
        post(5, 5, "Модели Anthropic и OpenAI угрожают всему интернету: компании выпустили совместное заявление об уязвимостях в криптографии", date = now - 2 * hour + 10 * minute),
        post(6, 6, "OpenAI и Anthropic обнаружили уязвимости в системах шифрования, на которых держится безопасность мирового интернета", date = now - 2 * hour + 20 * minute),
    )
    private val kodRu = post(
        3, 3,
        "Криптографию спасают всем миром\n\nПосле предупреждения властей США ИИ-компании Anthropic и OpenAI признали, " +
            "что модели находят уязвимости в постквантовой криптографии и ключах шифрования, на которых держится безопасность",
        date = now - hour,
    )

    @Test
    fun `a post sharing only crypto vocabulary never joins a wallet story`() {
        val all = listOf(tonAnnouncement, tonQuote, kodRu) + aiStatement
        for (vectors in listOf(null, sameVector(all))) {
            val d = engine().compute(fillerPool() + all, emptySet(), StoriesPrefs(minSources = 2), null, now, vectors)
            val withKod = d.stories.filterNot { it.trending }.filter { s -> s.posts.any { it.chatId == 3L } }
            for (s in withKod) {
                assertFalse(s.posts.any { it.chatId == 1L || it.chatId == 2L }, s.posts.map { it.chatId }.toString())
            }
        }
    }

    @Test
    fun `a quote naming its source is a reprint, not a second source`() {
        assertEquals(listOf("Анатолий Макосов"), attributedSources(tonQuote.content.captionPlain))
        assertEquals(listOf("ПС"), attributedSources("Знищення двох ракет Х-101 сьогодні зранку, — ПС"))
        assertEquals(listOf("Мінекономіки"), attributedSources("Ціни на пальне зросли на 3 гривні.\nДжерело: Мінекономіки"))
        assertEquals(listOf("Reuters"), attributedSources("Oil prices rose by 4 %.\nSource: Reuters"))
        assertEquals(listOf("EFE"), attributedSources("El Gobierno aprobó el decreto.\nFuente: EFE"))
        assertEquals(listOf("durov"), attributedSources("New widgets are live, via @durov"))
        // A colon inside a sentence is no source line.
        assertTrue(attributedSources("Коваль: у Рівному під удар потрапив сервісний центр").isEmpty())
        // The whole channel title anywhere in the text names it, in any wording or language.
        val rbc = post(9, 9).copy(senderName = "РБК-Україна")
        assertTrue(mentionsChannel("Курс долара оновив максимум, пише РБК-Україна", rbc))
        assertTrue(mentionsChannel("El dólar marcó un máximo, según RBK: t.me/rbc_ua", rbc.copy(senderHandle = "rbc_ua")))
        assertFalse(mentionsChannel("Курс долара оновив максимум, пише РБК", rbc))
        assertTrue(attributedSources("Главная новость дня — снег в Одессе и пробки на въезде в город").isEmpty())
        assertTrue(attributedSources(aiStatement[0].content.captionPlain).isEmpty())
        assertTrue(namesChannel("Анатолий Макосов", tonAnnouncement))
        assertTrue(namesChannel("ПС", post(9, 9).copy(senderName = "Повітряні Сили ЗС України")))
        assertFalse(namesChannel("ОВА", post(9, 9).copy(senderName = "Новини Запоріжжя")))

        val d = engine().compute(fillerPool() + listOf(tonAnnouncement, tonQuote), emptySet(), StoriesPrefs(minSources = 2), null, now)
        assertTrue(sources(d).isEmpty(), "the quote is the announcement's source again")
        val off = engine().compute(
            fillerPool() + listOf(tonAnnouncement, tonQuote),
            emptySet(),
            StoriesPrefs(minSources = 2, reprintsOneSource = false),
            null,
            now,
        )
        val s = off.stories.single { !it.trending }
        // Counted apart when the reader asks for it, but still folded as a reprint, never "new".
        assertEquals(1, s.timeline.size)
        assertEquals(1, s.timeline.single().repeatReprints)
        assertTrue(s.timeline.none { it.newFact })
    }

    @Test
    fun `a retelling ending with its source is folded under it and brings no new details`() {
        val airForce = post(
            1, 1,
            "Бойова робота за 5 грудня розрахунку зенітного ракетного комплексу Iris-T по знищенню 2 крилатих ракет Х-101 в зоні відповідальності",
            date = now - 3 * hour,
        ).copy(senderName = "Повітряні Сили ЗС України")
        val retold = post(2, 2, "Знищення двох ракет Х-101 сьогодні зранку за допомогою зенітного ракетного комплексу IRIS-T, — ПС", date = now - 2 * hour)
        val own = post(3, 3, "Зенітний ракетний комплекс IRIS-T збив 2 крилаті ракети Х-101, ще 4 цілі знищили мобільні групи", date = now - hour)
        val posts = listOf(airForce, retold, own)
        val tokens = posts.map { dev.lyo.hortay.ui.timeline.storyTokens(it.content.captionPlain) }
        assertEquals(listOf(-1, 0, -1), storyReprints(posts, tokens).toList())
        val (_, newFacts) = detectUpdates(
            posts.filterIndexed { i, _ -> i != 1 }.map { UpdateInput(it.feedKey(), it.date, it.content.captionPlain) },
        )
        val timeline = storyTimeline(posts, tokens, newFacts, storyReprints(posts, tokens))
        assertEquals(listOf(airForce.feedKey(), own.feedKey()), timeline.map { it.post.feedKey() })
        assertEquals(1, timeline.first().repeatReprints)
        assertFalse(timeline.first().newFact)
        // A designation glued on with a hyphen is not a count of "сьогодні".
        assertTrue(numberMentions(retold.content.captionPlain).isEmpty())
    }

    @Test
    fun `a report naming another source than the earlier post is its own`() {
        val first = post(1, 1, "Російський удар по майдану Митців у Запоріжжі: загинули 3 людини, поранено 20", date = now - 3 * hour)
            .copy(senderName = "Новини Запоріжжя")
        val toll = post(2, 2, "Удар по майдану Митців у Запоріжжі: кількість загиблих зросла до 4 людини, поранено 20, — ОВА", date = now - hour)
        val posts = listOf(first, toll)
        val tokens = posts.map { dev.lyo.hortay.ui.timeline.storyTokens(it.content.captionPlain) }
        assertTrue(containment(tokens[1], tokens[0]) >= STORY_ATTRIBUTED_CONTAINMENT)
        assertEquals(listOf(-1, -1), storyReprints(posts, tokens).toList())
    }

    // --- Representative: the post that best sums the story up ---

    private fun tokensOf(vararg posts: TimelinePost) = posts.map { dev.lyo.hortay.ui.timeline.storyTokens(it.publishedContent.captionPlain) }

    @Test
    fun `the headline covering the story's shared words beats a better-connected weak one`() {
        val clear = post(1, 1, "Сьогодні День Збройних Сил України\nДякуємо захисникам", date = now - 3 * hour)
        val hub = post(2, 2, "Ті, ким ми пишаємося\nДень Збройних Сил України, дякуємо захисникам", date = now - 4 * hour)
        val third = post(3, 3, "Свято сьогодні\nДень Збройних Сил України, дякуємо захисникам", date = now - 2 * hour)
        val posts = listOf(hub, clear, third)
        val degree = mapOf(hub.feedKey() to 4, clear.feedKey() to 1, third.feedKey() to 1)
        assertEquals(clear, storyRepresentative(posts, tokensOf(*posts.toTypedArray()), degree))
    }

    @Test
    fun `a roundup of several events never heads a story another post can head`() {
        val bullets = (1..STORY_ROUNDUP_MIN_BULLETS).joinToString("\n") { "• Танкер дрейфує біля Готланда, подія $it" }
        val roundup = post(1, 1, "Танкер дрейфує біля Готланда\n$bullets", date = now - 3 * hour)
        val report = post(2, 2, "Інші новини дня\nТанкер дрейфує біля Готланда, евакуйовано моряків", date = now - 2 * hour)
        val posts = listOf(roundup, report)
        val degree = mapOf(roundup.feedKey() to 5, report.feedKey() to 1)
        assertTrue(storyIsRoundup(roundup.publishedContent.captionPlain))
        assertFalse(storyIsRoundup(report.publishedContent.captionPlain))
        assertEquals(report, storyRepresentative(posts, tokensOf(*posts.toTypedArray()), degree))
        assertEquals(roundup, storyRepresentative(listOf(roundup), tokensOf(roundup), degree), "the only member still heads it")
    }
}

