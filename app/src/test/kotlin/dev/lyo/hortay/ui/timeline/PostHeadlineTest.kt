package dev.lyo.hortay.ui.timeline

import dev.lyo.hortay.data.AlbumItem
import dev.lyo.hortay.data.FormattedText
import dev.lyo.hortay.data.ForwardOrigin
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.Reactions
import dev.lyo.hortay.data.ReplyMediaKind
import dev.lyo.hortay.data.TdMedia
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.VideoQualities
import dev.lyo.hortay.data.VideoQuality
import dev.lyo.hortay.data.WebPreview
import dev.lyo.hortay.data.WebPreviewKind
import dev.lyo.hortay.data.rich.RichBlock
import dev.lyo.hortay.data.rich.RichCaption
import dev.lyo.hortay.data.rich.RichDocument
import dev.lyo.hortay.data.rich.RichInline
import dev.lyo.hortay.data.rich.RichPlainText
import kotlinx.collections.immutable.persistentListOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PostHeadlineTest {

    private fun assertHeadline(text: String, title: String, snippet: String?) {
        assertEquals(title to snippet, headlineFromText(text))
    }

    // ---- choosing the title line ----

    @Test fun `news post takes the first line and the next sentence`() = assertHeadline(
        "Уряд ухвалив новий бюджет на 2026 рік\nДефіцит становитиме 18% ВВП. Голосування відбулося ввечері.\n#економіка",
        title = "Уряд ухвалив новий бюджет на 2026 рік",
        snippet = "Дефіцит становитиме 18% ВВП.",
    )

    @Test fun `leading emoji decorations are stripped`() = assertHeadline(
        "🔥⚡️ Зеленський провів телефонну розмову з Макроном\n\nОбговорили посилення ППО.",
        title = "Зеленський провів телефонну розмову з Макроном",
        snippet = "Обговорили посилення ППО.",
    )

    @Test fun `flag and ZWJ emoji sequences are stripped`() = assertHeadline(
        "🇺🇦 👨‍👩‍👧 Родини переселенців отримають допомогу",
        title = "Родини переселенців отримають допомогу",
        snippet = null,
    )

    @Test fun `keycap and letter-based emoji are stripped`() {
        assertHeadline("1️⃣ Перший крок до успіху", title = "Перший крок до успіху", snippet = null)
        assertHeadline("ℹ️ Інформація для пасажирів", title = "Інформація для пасажирів", snippet = null)
    }

    @Test fun `hashtag-only first line is skipped`() = assertHeadline(
        "#новини #Київ\nУ Києві відкрили нову станцію метро\nДеталі — у матеріалі.",
        title = "У Києві відкрили нову станцію метро",
        snippet = "Деталі — у матеріалі.",
    )

    @Test fun `url-only first line is skipped`() = assertHeadline(
        "https://t.me/channel/123\nRead the full story about the launch",
        title = "Read the full story about the launch",
        snippet = null,
    )

    @Test fun `mention-only first line is skipped`() = assertHeadline(
        "@durov\nTelegram отримав оновлення",
        title = "Telegram отримав оновлення",
        snippet = null,
    )

    @Test fun `separators and emoji-only lines are skipped`() = assertHeadline(
        "———\n➖➖➖\n•••\nВажлива новина дня\n———",
        title = "Важлива новина дня",
        snippet = null,
    )

    @Test fun `trailing hashtags are dropped from the title`() = assertHeadline(
        "Курс долара знову зріс #економіка #гривня",
        title = "Курс долара знову зріс",
        snippet = null,
    )

    @Test fun `trailing url is dropped from the title`() = assertHeadline(
        "Нове відео на каналі https://youtu.be/abc",
        title = "Нове відео на каналі",
        snippet = null,
    )

    @Test fun `trailing colon is dropped and the list item becomes the snippet`() = assertHeadline(
        "Що відомо на цю хвилину:\n— вибухи у трьох областях\n— ППО працює",
        title = "Що відомо на цю хвилину",
        snippet = "вибухи у трьох областях",
    )

    @Test fun `trailing pointing emoji is dropped from a list header`() = assertHeadline(
        "Головне за день 👇\n\n1. Перший пункт\n2. Другий пункт",
        title = "Головне за день",
        snippet = "1. Перший пункт",
    )

    @Test fun `guillemet quote stays intact`() = assertHeadline(
        "«Ми готові до переговорів», — заявив міністр\nЦитата з інтерв'ю для BBC.",
        title = "«Ми готові до переговорів», — заявив міністр",
        snippet = "Цитата з інтерв'ю для BBC.",
    )

    @Test fun `short one-liner is used whole`() = assertHeadline("Доброго ранку", title = "Доброго ранку", snippet = null)

    @Test fun `internal whitespace collapses, NBSP and tabs included`() = assertHeadline(
        "Новини    дня\tсьогодні",
        title = "Новини дня сьогодні",
        snippet = null,
    )

    @Test fun `text with nothing meaningful yields an empty title`() {
        assertHeadline("🔥🔥🔥\n👇", title = "", snippet = null)
        assertHeadline("", title = "", snippet = null)
        assertHeadline("  \n \n", title = "", snippet = null)
        assertHeadline("#теги #ще\nhttps://example.com", title = "", snippet = null)
    }

    // ---- cutting long titles ----

    @Test fun `long first line is cut at the last sentence end within the window`() = assertHeadline(
        "Президент підписав закон про мобілізацію, який набуде чинності через місяць після опублікування. " +
            "Документ передбачає низку змін до чинних правил обліку військовозобов'язаних.",
        title = "Президент підписав закон про мобілізацію, який набуде чинності через місяць після опублікування",
        snippet = "Документ передбачає низку змін до чинних правил обліку військовозобов'язаних.",
    )

    @Test fun `rest of a sentence-cut line becomes the snippet`() = assertHeadline(
        "Москва: в центре города перекрыли движение. Подробности позже, следите за обновлениями нашего канала, " +
            "а также за официальными сообщениями властей",
        title = "Москва: в центре города перекрыли движение",
        snippet = "Подробности позже, следите за обновлениями нашего канала, а также за официальными сообщениями властей",
    )

    @Test fun `single long paragraph without punctuation is cut at a word with an ellipsis`() {
        val (title, snippet) = headlineFromText(
            "This is a single very long paragraph without any sentence punctuation at all that keeps going " +
                "and going so that it must be cut somewhere sensible for display",
        )
        assertEquals(
            "This is a single very long paragraph without any sentence punctuation at all that keeps going and going so…",
            title,
        )
        assertTrue(title.length <= 111)
        assertNull(snippet)
    }

    @Test fun `an early short sentence or abbreviation is not taken as the title`() = assertHeadline(
        "Уряд вирішив т. д. щось там не дуже коротке, а потім ще дуже довгий хвіст тексту без жодної крапки до самого кінця рядка ось так",
        title = "Уряд вирішив т. д. щось там не дуже коротке, а потім ще дуже довгий хвіст тексту без жодної крапки до самого…",
        snippet = null,
    )

    @Test fun `decimal point is not a sentence end`() = assertHeadline(
        "Inflation fell to 3.5 percent in November, the lowest level since early 2021, according to official " +
            "figures released by the statistics office on Tuesday",
        title = "Inflation fell to 3.5 percent in November, the lowest level since early 2021, according to official figures…",
        snippet = null,
    )

    @Test fun `three dots inside the window do not stop a later sentence end`() = assertHeadline(
        "Ну що ж... А тепер найцікавіше про те, як компанія збирається завоювати ринок, що вже давно поділений " +
            "між гігантами галузі. Читайте далі",
        title = "Ну що ж... А тепер найцікавіше про те, як компанія збирається завоювати ринок, що вже давно поділений " +
            "між гігантами галузі",
        snippet = "Читайте далі",
    )

    @Test fun `cut never leaves a dangling guillemet when a long prefix remains`() = assertHeadline(
        "Міністр закордонних справ заявив під час пресконференції у Брюсселі, що «переговори з партнерами щодо " +
            "нового пакету допомоги тривають і найближчим часом будуть завершені",
        title = "Міністр закордонних справ заявив під час пресконференції у Брюсселі, що…",
        snippet = null,
    )

    @Test fun `an early unclosed quote is closed after the ellipsis`() = assertHeadline(
        "Він сказав «це абсолютно неприйнятно і ми будемо вимагати пояснень від усіх причетних сторін без жодних " +
            "винятків, бо так не можна» і пішов",
        title = "Він сказав «це абсолютно неприйнятно і ми будемо вимагати пояснень від усіх причетних сторін без жодних…»",
        snippet = null,
    )

    @Test fun `curly-quoted lead does not end at the comma inside the quote`() = assertHeadline(
        "“Breaking: the market crashed today,” said the analyst in a long interview with reporters at the exchange " +
            "floor this morning in New York",
        title = "“Breaking: the market crashed today,” said the analyst in a long interview with reporters at the exchange…",
        snippet = null,
    )

    @Test fun `a single giant word is hard-cut without splitting a surrogate pair`() {
        assertEquals("a".repeat(110) + "…", headlineFromText("a".repeat(200)).first)
        val emojiWord = "Сло" + "ж😀".repeat(60)
        val title = headlineFromText(emojiWord).first
        assertTrue(title.endsWith("…"))
        assertFalse(title.dropLast(1).last().isHighSurrogate())
    }

    @Test fun `very long text is scanned only up to the cap`() {
        val text = "#тег\n".repeat(1000) + "Заголовок далеко внизу"
        assertHeadline(text, title = "", snippet = null)
        assertHeadline("😀".repeat(1500), title = "", snippet = null)
    }

    // ---- snippet rules ----

    @Test fun `snippet is the whole next paragraph when it is short and has no sentence end`() = assertHeadline(
        "Новина дня — подробиці\n\nСлідкуйте за оновленнями",
        title = "Новина дня — подробиці",
        snippet = "Слідкуйте за оновленнями",
    )

    @Test fun `long paragraph without a sentence end gives no snippet`() = assertHeadline(
        "Заголовок новини\nДуже довгий абзац без крапок який продовжується і продовжується і не має жодного " +
            "розділового знаку щоб можна було взяти перше речення взагалі ніде",
        title = "Заголовок новини",
        snippet = null,
    )

    @Test fun `long paragraph gives its first sentence`() = assertHeadline(
        "Заголовок новини\nПерше речення абзацу коротке. А далі йде дуже довгий текст який продовжується і " +
            "продовжується і не має жодного розділового знаку взагалі ніде",
        title = "Заголовок новини",
        snippet = "Перше речення абзацу коротке.",
    )

    @Test fun `snippet skips hashtag-only lines`() = assertHeadline(
        "Заголовок\n#теги #ще\nТекст після тегів.",
        title = "Заголовок",
        snippet = "Текст після тегів.",
    )

    @Test fun `snippet never repeats the title`() = assertHeadline("Привіт світ\nПривіт світ", title = "Привіт світ", snippet = null)

    // ---- right-to-left scripts ----

    @Test fun `arabic question mark ends a line and the next line is the snippet`() = assertHeadline(
        "هل ستنخفض أسعار النفط هذا العام؟\nيتوقع المحللون تراجعا طفيفا.",
        title = "هل ستنخفض أسعار النفط هذا العام؟",
        snippet = "يتوقع المحللون تراجعا طفيفا.",
    )

    @Test fun `long arabic line is cut at the arabic question mark`() = assertHeadline(
        "أعلنت وزارة الصحة اليوم عن إطلاق حملة تطعيم وطنية جديدة تشمل جميع المحافظات؟ وستستمر الحملة لمدة " +
            "أسبوعين كاملين ابتداء من يوم الأحد المقبل",
        title = "أعلنت وزارة الصحة اليوم عن إطلاق حملة تطعيم وطنية جديدة تشمل جميع المحافظات؟",
        snippet = "وستستمر الحملة لمدة أسبوعين كاملين ابتداء من يوم الأحد المقبل",
    )

    @Test fun `persian text keeps its zero-width non-joiners`() = assertHeadline(
        "آیا قیمت دلار کاهش می‌یابد؟\nکارشناسان پیش‌بینی می‌کنند.",
        title = "آیا قیمت دلار کاهش می‌یابد؟",
        snippet = "کارشناسان پیش‌بینی می‌کنند.",
    )

    @Test fun `long persian line is cut at a word`() = assertHeadline(
        "بانک مرکزی امروز اعلام کرد که نرخ بهره را برای سومین بار متوالی ثابت نگه می‌دارد و این تصمیم تا پایان " +
            "سال ادامه خواهد داشت مگر شرایط تغییر کند",
        title = "بانک مرکزی امروز اعلام کرد که نرخ بهره را برای سومین بار متوالی ثابت نگه می‌دارد و این تصمیم تا پایان سال…",
        snippet = null,
    )

    @Test fun `arabic harakat at a word end are not trimmed as decoration`() = assertHeadline(
        "مرحبا بكمْ\nنصٌ",
        title = "مرحبا بكمْ",
        snippet = "نصٌ",
    )

    // ---- post content ----

    private fun photo() = AlbumItem.Photo(TdMedia(fileId = 1, width = 1, height = 1))

    private fun preview(title: String, description: String) = WebPreview(
        url = "https://example.com/a",
        siteName = "Example",
        title = title,
        description = description,
        image = null,
    )

    @Test fun `caption wins over the link preview`() {
        val content = PostContent.Text(
            FormattedText.plain("Наш коментар до статті"),
            webPreview = preview("Article title", "Description."),
        )
        val headline = postHeadline(content)
        assertEquals("Наш коментар до статті", headline.title)
        assertEquals(ReplyMediaKind.None, headline.mediaKind)
        assertFalse(headline.titleIsFallback)
    }

    @Test fun `empty caption falls back to the link preview title and description`() {
        val content = PostContent.Text(
            FormattedText.plain("https://example.com/a"),
            webPreview = preview("Scientists map the ocean floor", "A new survey covers 25% of the seabed. More soon."),
        )
        val headline = postHeadline(content)
        assertEquals("Scientists map the ocean floor", headline.title)
        assertEquals("A new survey covers 25% of the seabed.", headline.snippet)
        assertFalse(headline.titleIsFallback)
    }

    @Test fun `media-only post is a fallback carrying its media kind`() {
        val headline = postHeadline(PostContent.PhotoAlbum(listOf(photo()), FormattedText.Empty))
        assertEquals(
            PostHeadline(
                "",
                null,
                ReplyMediaKind.Photo,
                titleIsFallback = true,
                fallback = HeadlineFallback.Media(ReplyMediaKind.Photo),
            ),
            headline,
        )
    }

    @Test fun `media post with a caption keeps its kind`() {
        val headline = postHeadline(PostContent.PhotoAlbum(listOf(photo()), FormattedText.plain("📸 Світанок над Дніпром")))
        assertEquals("Світанок над Дніпром", headline.title)
        assertEquals(ReplyMediaKind.Photo, headline.mediaKind)
        assertFalse(headline.titleIsFallback)
    }

    @Test fun `voice message without text is a voice fallback`() {
        val headline = postHeadline(PostContent.VoiceNote(fileId = 1, durationSec = 5, waveform = null))
        assertTrue(headline.titleIsFallback)
        assertEquals(ReplyMediaKind.VoiceNote, headline.mediaKind)
        assertEquals(HeadlineFallback.Media(ReplyMediaKind.VoiceNote, durationSec = 5), headline.fallback)
    }

    // ---- posts without text: an informative fallback, never a bare "Post" when more is known ----

    @Test fun `album without caption carries its size and mix`() {
        val photos = postHeadline(PostContent.PhotoAlbum(List(5) { photo() }, FormattedText.Empty))
        assertEquals(HeadlineFallback.Album(5, AlbumMix.Photos), photos.fallback)
        val mixed = postHeadline(PostContent.PhotoAlbum(listOf(photo(), video(12)), FormattedText.Empty))
        assertEquals(HeadlineFallback.Album(2, AlbumMix.Mixed), mixed.fallback)
    }

    @Test fun `single video carries its duration`() {
        val headline = postHeadline(PostContent.PhotoAlbum(listOf(video(42)), FormattedText.Empty))
        assertEquals(HeadlineFallback.Media(ReplyMediaKind.Video, durationSec = 42), headline.fallback)
    }

    @Test fun `file without caption is titled by its name with the file kind`() {
        val headline = postHeadline(
            PostContent.Document(
                fileId = 1,
                fileName = "report.pdf",
                mimeType = "application/pdf",
                sizeBytes = 10,
                thumb = null,
                caption = FormattedText.Empty,
            ),
        )
        assertEquals("report.pdf", headline.title)
        assertFalse(headline.titleIsFallback)
        assertEquals(ReplyMediaKind.Document, headline.titleKind)
    }

    @Test fun `captioned file keeps a plain title`() {
        val headline = postHeadline(
            PostContent.Document(1, "report.pdf", "application/pdf", 10, null, FormattedText.plain("Звіт за рік")),
        )
        assertEquals("Звіт за рік", headline.title)
        assertNull(headline.titleKind)
    }

    @Test fun `location without a name is a location fallback`() {
        val headline = postHeadline(PostContent.Location(50.45, 30.52, title = null, address = null, isLive = true))
        assertEquals(HeadlineFallback.Location(live = true), headline.fallback)
    }

    @Test fun `link-only post without a preview title shows the domain`() {
        val content = PostContent.Text(
            FormattedText.plain("https://www.example.org/news/1"),
            webPreview = preview("", "").copy(siteName = ""),
        )
        val headline = postHeadline(content)
        assertTrue(headline.titleIsFallback)
        assertEquals(HeadlineFallback.Verbatim("example.com"), headline.fallback)
    }

    @Test fun `link-only post without a preview shows the link's domain`() {
        val headline = postHeadline(PostContent.Text(FormattedText.plain("https://www.example.org/news/1")))
        assertEquals(HeadlineFallback.Verbatim("example.org"), headline.fallback)
    }

    @Test fun `hidden link to a picture reads as a photo`() {
        val content = PostContent.Text(
            FormattedText.plain("\u200B"),
            webPreview = preview("", "").copy(kind = WebPreviewKind.Photo),
        )
        assertEquals(HeadlineFallback.Media(ReplyMediaKind.Photo), postHeadline(content).fallback)
    }

    @Test fun `text-less forward of a photo names its source`() {
        val post = timelinePost(PostContent.PhotoAlbum(listOf(photo()), FormattedText.Empty), forwardedFrom = "Живі Новини")
        assertEquals(HeadlineFallback.Forwarded("Живі Новини"), postHeadline(post).fallback)
    }

    @Test fun `forward keeps a media label that says more than the thumbnail`() {
        val post = timelinePost(PostContent.VoiceNote(fileId = 1, durationSec = 42, waveform = null), forwardedFrom = "Канал")
        assertEquals(HeadlineFallback.Media(ReplyMediaKind.VoiceNote, durationSec = 42), postHeadline(post).fallback)
    }

    @Test fun `forward with its own text keeps the text`() {
        val post = timelinePost(PostContent.Text(FormattedText.plain("Своя новина")), forwardedFrom = "Канал")
        assertEquals("Своя новина", postHeadline(post).title)
        assertNull(postHeadline(post).fallback)
    }

    @Test fun `link domain parsing`() {
        assertEquals("t.me", linkDomain("t.me/channel/1"))
        assertEquals("example.com", linkDomain("see https://user@example.com:8080/x?y#z"))
        assertNull(linkDomain("no links here"))
    }

    private fun video(seconds: Int) = AlbumItem.Video(
        media = TdMedia(fileId = 2, width = 1, height = 1),
        durationSec = seconds,
        playbackFileId = 3,
        qualities = VideoQualities(VideoQuality(3, 1, 1, "360p", 0L)),
    )

    private fun timelinePost(content: PostContent, forwardedFrom: String?) = TimelinePost(
        id = 1L,
        chatId = 1L,
        mediaAlbumId = 0L,
        senderName = "Host",
        senderHandle = null,
        avatarThumb = null,
        avatarFileId = null,
        content = content,
        views = 0,
        date = 1L,
        editDate = 0L,
        forwardOrigin = forwardedFrom?.let { ForwardOrigin.HiddenUser(it) },
        authorSignature = null,
        reply = null,
        reactions = Reactions(0, emptyList()),
        commentCount = null,
        albumMessageIds = emptyList(),
    )

    @Test fun `rich message takes its heading over a lead photo caption`() {
        val document = RichDocument(
            blocks = persistentListOf(
                RichBlock.Photo(
                    media = null,
                    fullscreen = null,
                    caption = RichCaption(RichInline.Plain("Фото: агенція"), credit = null),
                    hasSpoiler = false,
                ),
                RichBlock.SectionHeading(RichInline.Plain("Як працює новий закон"), size = 1),
                RichBlock.Paragraph(RichInline.Plain("Пояснюємо головні зміни.")),
            ),
            isRtl = false,
            isFull = true,
        )
        val headline = postHeadline(PostContent.RichMessage(document, RichPlainText.of(document)))
        assertEquals("Як працює новий закон", headline.title)
        assertEquals("Пояснюємо головні зміни.", headline.snippet)
    }

    @Test fun `rich message heading after body text is not the title`() {
        val document = RichDocument(
            blocks = persistentListOf(
                RichBlock.Paragraph(RichInline.Plain("Вступне слово редакції")),
                RichBlock.SectionHeading(RichInline.Plain("Розділ другий"), size = 2),
            ),
            isRtl = false,
            isFull = true,
        )
        val headline = postHeadline(PostContent.RichMessage(document, RichPlainText.of(document)))
        assertEquals("Вступне слово редакції", headline.title)
    }

    // ---- title punctuation and signature snippets ----

    @Test fun `trailing full stop is dropped from a short title`() = assertHeadline(
        "Уряд ухвалив новий бюджет.",
        title = "Уряд ухвалив новий бюджет",
        snippet = null,
    )

    @Test fun `abbreviation dot and question mark stay`() {
        assertEquals("Санкції проти U.S.", headlineFromText("Санкції проти U.S.").first)
        assertEquals("Що далі?", headlineFromText("Що далі?").first)
    }

    @Test fun `channel signature line is not a snippet`() = assertHeadline(
        "Новий реліз Android 17\n@channel | Підписатися",
        title = "Новий реліз Android 17",
        snippet = null,
    )

    @Test fun `hangul filler padding counts as blank`() = assertHeadline(
        "Биткоин опустился ниже 41 000 долларов.\u3164\n\u2800\nПодробности позже.",
        title = "Биткоин опустился ниже 41 000 долларов",
        snippet = "Подробности позже.",
    )

    @Test
    fun `a channel sign-off line is never the snippet`() {
        val (_, snippet) = headlineFromText("Россияне ударили дроном по сервисному центру\n\nINSIDER UA | Прислать контент")
        assertNull(snippet)
    }

    @Test fun `a lead-in ending with a colon joins the next line`() = assertHeadline(
        "Директор ЦРУ Джон Рэтклифф:\nСредняя продолжительность жизни новобранца — 20 минут.\n\nПутин хочет пережить зиму.",
        title = "Директор ЦРУ Джон Рэтклифф: Средняя продолжительность жизни новобранца — 20 минут",
        snippet = "Путин хочет пережить зиму.",
    )

    @Test fun `a colon line with nothing after it stays the title`() = assertHeadline(
        "Розклад відключень:",
        title = "Розклад відключень",
        snippet = null,
    )

    // ---- spoilers ----

    private fun spoilerText(text: String, hidden: String) = text.indexOf(hidden).let { at ->
        PostContent.Text(
            FormattedText(text, listOf(FormattedText.Span(at, at + hidden.length, FormattedText.Style.Spoiler))),
        )
    }

    @Test fun `a spoiler is masked in the title and the snippet`() {
        assertEquals("The killer is ▒▒▒", postHeadline(spoilerText("The killer is Bob", "Bob")).title)
        assertEquals("▒▒▒ is the killer", postHeadline(spoilerText("Bob is the killer", "Bob")).title)
        val second = postHeadline(spoilerText("Season finale recap\nThe killer is Bob.", "Bob"))
        assertEquals("Season finale recap", second.title)
        assertEquals("The killer is ▒▒▒.", second.snippet)
    }

    @Test fun `a fully covered text or link falls back instead of leaking`() {
        assertTrue(postHeadline(spoilerText("Bob did it", "Bob did it")).titleIsFallback)
        val link = postHeadline(spoilerText("https://spoiler.example/x", "https://spoiler.example/x"))
        assertEquals(HeadlineFallback.Post, link.fallback)
    }

    @Test fun `comparing posts can still read the real words`() {
        assertEquals("The killer is Bob", postHeadline(spoilerText("The killer is Bob", "Bob"), maskSpoilers = false).title)
    }
}
