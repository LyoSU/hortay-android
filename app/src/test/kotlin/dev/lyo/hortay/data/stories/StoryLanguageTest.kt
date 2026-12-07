package dev.lyo.hortay.data.stories

import dev.lyo.hortay.data.FormattedText
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.Reactions
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.ui.timeline.feedKey
import dev.lyo.hortay.ui.timeline.storyTokens
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class StoryLanguageTest {

    private val hour = 3_600_000L

    private fun post(chatId: Long, text: String, date: Long, editDate: Long = 0L): TimelinePost = TimelinePost(
        id = chatId,
        chatId = chatId,
        mediaAlbumId = 0L,
        senderName = "ch$chatId",
        senderHandle = null,
        avatarThumb = null,
        avatarFileId = null,
        content = PostContent.Text(FormattedText.plain(text)),
        views = 0,
        date = date,
        editDate = editDate,
        forwardOrigin = null,
        authorSignature = null,
        reply = null,
        reactions = Reactions(0, emptyList()),
        commentCount = null,
        albumMessageIds = emptyList(),
    )

    // Three reports of one event: Russian first (the old pick: majority script, earliest),
    // then Ukrainian and English headlines covering nearly as much of the story's core.
    private val ru = post(1, "Eventin Gotland Rostock Baltic: танкер\nЭкипаж танкера эвакуирован спасателями сегодня утром", date = 10 * hour)
    private val uk = post(2, "Eventin Gotland Rostock Baltic: танкер\nЕкіпаж танкера евакуйовано рятувальниками сьогодні вранці", date = 11 * hour)
    private val en = post(3, "Eventin Gotland Rostock Baltic\nThe crew was evacuated", date = 12 * hour)
    private val story = listOf(ru, uk, en)

    private val languageOf = mapOf(ru.feedKey() to "ru", uk.feedKey() to "uk-UA", en.feedKey() to "en")

    /** A fake of the platform's detector: the language each test post is written in. */
    private fun detector(calls: MutableList<String> = ArrayList()) = StoryLanguageDetector { text ->
        calls += text
        story.firstOrNull { it.publishedContent.captionPlain.trim() == text }?.let { languageOf[it.feedKey()] }
    }

    private fun pick(posts: List<TimelinePost>, reader: StoryReaderLanguage?, cache: StoryLanguageCache?): TimelinePost =
        storyRepresentative(
            posts,
            posts.map { storyTokens(it.publishedContent.captionPlain) },
            emptyMap(),
            reader?.let { r -> { p: TimelinePost -> storyReaderMatch(p, r, cache) } },
        )

    private val readerUk = StoryReaderLanguage("uk", Character.UnicodeScript.CYRILLIC)
    private val readerEn = StoryReaderLanguage("en", Character.UnicodeScript.LATIN)

    @Test
    fun `without a reader language the old order stands`() {
        assertEquals(ru, pick(story, null, null))
    }

    @Test
    fun `a Ukrainian reader gets the Ukrainian headline among close ones`() {
        assertEquals(uk, pick(story, readerUk, StoryLanguageCache(detector())))
    }

    @Test
    fun `an English reader gets the English headline when it covers nearly as much`() {
        assertEquals(en, pick(story, readerEn, StoryLanguageCache(detector())))
    }

    @Test
    fun `a clearly better headline in another language keeps the title`() {
        val weakUk = post(2, "Танкер дрейфує біля острова, кажуть очевидці\nДеталі згодом", date = 11 * hour)
        val posts = listOf(ru, weakUk, en)
        val fake = StoryLanguageDetector { text -> if (text == weakUk.publishedContent.captionPlain.trim()) "uk" else languageOf[ru.feedKey()] }
        assertEquals(ru, pick(posts, readerUk, StoryLanguageCache(fake)))
    }

    @Test
    fun `a detector that can't tell falls back to the script, which can't split Cyrillic`() {
        val unknown = StoryLanguageCache({ null })
        assertEquals(ru, pick(story, readerUk, unknown))
        assertEquals(ru, pick(story, readerUk, null), "no detector on this device")
        assertEquals(en, pick(story, readerEn, null), "the reader's script still counts")
    }

    @Test
    fun `an undetected post in the reader's script never displaces a detected other language`() {
        // The detector is sure of Russian and can't tell the Ukrainian post: it stays Russian.
        val fake = StoryLanguageDetector { text -> if (text == ru.publishedContent.captionPlain.trim()) "ru" else null }
        assertEquals(ru, pick(story, readerUk, StoryLanguageCache(fake)))
        assertEquals(StoryReaderMatch.Script, storyReaderMatch(uk, readerUk, StoryLanguageCache(fake)))
        assertEquals(StoryReaderMatch.Foreign, storyReaderMatch(ru, readerUk, StoryLanguageCache(fake)))
    }

    @Test
    fun `each post is detected once per edit`() {
        val calls = ArrayList<String>()
        val cache = StoryLanguageCache(detector(calls))
        repeat(3) { pick(story, readerUk, cache) }
        val once = calls.size
        assertEquals(cache.detectCalls, once)
        assertEquals("uk", cache.languageOf(uk))
        assertEquals(once, calls.size)
        cache.languageOf(post(2, uk.publishedContent.captionPlain, date = uk.date, editDate = 5L))
        assertEquals(once + 1, calls.size)
        cache.clear()
        cache.languageOf(uk)
        assertEquals(once + 2, calls.size)
    }

    @Test
    fun `the cache is bounded`() {
        val cache = StoryLanguageCache({ "uk" }, capacity = 2)
        val a = post(10, "один", 0L)
        val b = post(11, "два", 0L)
        val c = post(12, "три", 0L)
        listOf(a, b, c, a).forEach { cache.languageOf(it) }
        assertEquals(4, cache.detectCalls, "a was evicted by c")
    }

    @Test
    fun `language tags are compared by their language`() {
        assertEquals("pt", storyLanguageCode("pt-BR"))
        assertEquals("id", storyLanguageCode("in"))
        assertEquals("uk", storyLanguageCode("uk_UA"))
        assertNull(storyLanguageCode("und"))
        assertNull(storyLanguageCode(null))
    }
}
