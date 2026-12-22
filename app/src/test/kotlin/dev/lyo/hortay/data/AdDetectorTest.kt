package dev.lyo.hortay.data

import kotlinx.collections.immutable.persistentListOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AdDetectorTest {

    // ---- Positives: the channel marked the post as advertising --------------------

    @Test
    fun `an erid in a text link marks a Russian ad even when the text says nothing`() {
        val text = "Пятница теперь начинается в среду: банк даёт кэшбэк до 100% на бургеры."
        val content = PostContent.Text(
            FormattedText(
                text,
                listOf(FormattedText.Span(0, 7, FormattedText.Style.TextUrl("https://alfa.me/u9Vs1O?erid=2Vtzqvv3uXD"))),
            ),
        )
        assertTrue(AdDetector.isAd(content))
    }

    @Test
    fun `an erid after other utm parameters, in a button or as a footer line, counts`() {
        assertTrue(
            AdDetector.isAd(
                "Смотрите сериал по подписке.",
                sequenceOf("https://okko.tv/serial?utm_source=TG_smm&amp;utm_term=ru2ch&amp;erid=2W5zFFy2yWi"),
            ),
        )
        val keyboard = InlineKeyboard(
            messageId = 1L,
            rows = persistentListOf(persistentListOf(InlineButton("Open", InlineButtonAction.Url("https://x.ru/?erid=2SDnjdbAihr")))),
        )
        assertTrue(AdDetector.isAd(PostContent.Text(FormattedText.plain("Новинка")), keyboard))
        assertTrue(AdDetector.isAd("Скидки до 50%\n\nerid: 2W5zFJ1cyA2"))
    }

    @Test
    fun `the Russian legal footer counts`() {
        assertTrue(AdDetector.isAd("Интенсив в 19:00.\n\nРеклама. ООО «ФИНАНСЫ.АНАЛИТИКА.НОВОСТИ». ИНН 9710095814"))
        assertTrue(AdDetector.isAd("Экскурсии по офису.\n\nРеклама, 18+ АО «РОСБИЗНЕСКОНСАЛТИНГ»"))
        assertTrue(AdDetector.isAd("Умный контроль бюджета.\n\nРеклама. ПАО «Сбербанк», 6+"))
        // A colon or a dash after the label: the footer names its advertiser in full.
        assertTrue(AdDetector.isAd("Скидки недели.\n\nРеклама: ООО «Ромашка», ИНН 7701234567"))
        assertTrue(AdDetector.isAd("Скидки недели.\n\nРеклама — ИП Иванов И. И., ИНН 771234567890"))
        assertTrue(AdDetector.isAd("Курс по аналитике.\n\nРеклама – АО «Тинькофф Банк», erid 2SDnjdLrLrX"))
        assertTrue(AdDetector.isAd("Курс по аналитике.\n\nРеклама: ОГРНИП 321774600123456"))
        assertTrue(AdDetector.isAd("Квартиры у моря.\nРекламодатель и застройщик ООО «СЗ Ливадия», ИНН: 7730646840."))
    }

    @Test
    fun `a label line in every shipped language counts`() {
        val labels = listOf(
            "#реклама", "Реклама", "*Партнерський матеріал", "На правах рекламы", "Sponsored 👇", "Advertisement",
            "Anzeige", "Werbung", "Publicidad", "Contenido patrocinado", "Publicidade", "Pubblicità", "Publicité",
            "Materiał sponsorowany", "Reklam", "Iklan", "تبلیغات", "محتوى ممول",
        )
        for (label in labels) {
            assertTrue(AdDetector.isAd("Нова колекція вже в магазинах.\n\n$label"), label)
            assertTrue(AdDetector.isAd("$label\n\nNew collection in stores now."), label)
        }
    }

    @Test
    fun `an ad hashtag on its own line or opening the post counts`() {
        assertTrue(AdDetector.isAd("Що додасте до домашнього бару? Знижки до 45%\n\n#реклама"))
        assertTrue(AdDetector.isAd("Try the new phone today\n#ad #sponsored"))
        assertTrue(AdDetector.isAd("#Werbung Die neue Kollektion ist da."))
        assertTrue(AdDetector.isAd("Nova coleção chegou! #publi".replace(" #publi", "\n#publi")))
    }

    // ---- Negatives: no advertising mark ------------------------------------------

    @Test
    fun `news about advertising is not an ad`() {
        assertFalse(AdDetector.isAd("Рада ухвалила закон про рекламу азартних ігор. Реклама казино буде заборонена з 1 січня."))
        assertFalse(AdDetector.isAd("Реклама, як відомо, двигун торгівлі: ринок виріс на 18% за рік."))
        assertFalse(AdDetector.isAd("Реклама АО «Сбер» на ТВ попала под проверку ФАС"))
        assertFalse(AdDetector.isAd("Перегляд без реклами і списання трафіку — тестуємо YouTube Premium Lite."))
        assertFalse(AdDetector.isAd("A версия без цензуры и рекламы уже доступна на Patreon."))
        assertFalse(AdDetector.isAd("The FTC fined the company over a misleading advertisement campaign."))
        // A headline opening with the word, a colon or a dash: news, not the legal footer.
        assertFalse(AdDetector.isAd("Реклама: рекламодатель теперь обязан указывать ИНН в каждом креативе"))
        assertFalse(AdDetector.isAd("Реклама — 12+ примеров удачных кампаний"))
        assertFalse(AdDetector.isAd("Реклама | рекламодатель и агентство отвечают вместе"))
        assertFalse(AdDetector.isAd("Реклама: как бренды тратят бюджеты в 2026 году"))
        assertFalse(AdDetector.isAd("Реклама — двигатель торговли, и рынок вырос на 18%"))
    }

    @Test
    fun `a quoted word or a topic hashtag is not a mark`() {
        assertFalse(AdDetector.isAd("Слово «реклама» походить від латинського reclamare."))
        assertFalse(AdDetector.isAd("Meta тестує рекламу в Threads #реклама"))
        assertFalse(AdDetector.isAd("Огляд ринку\n#реклама #маркетинг"))
        assertFalse(AdDetector.isAd("Meet the new #adidas sneakers\n#ad2026"))
    }

    @Test
    fun `an opening line with an ad tag and topic tags is a topic`() {
        assertFalse(AdDetector.isAd("#реклама #маркетинг Тренди ринку цього року"))
        assertFalse(AdDetector.isAd("#ads #marketing\nHow the market moved this year"))
        // An ad tag opening the post alone, or with other ad tags, still marks it.
        assertTrue(AdDetector.isAd("#ad #sponsored Try the new phone today"))
    }

    @Test
    fun `a recurring footer linking to the ad manager is not a mark`() {
        // "📩 Реклама" as a text link to the channel's ad manager, on every post.
        val text = "Новини дня: курс долара стабільний.\n\n📩 Реклама"
        val start = text.indexOf("Реклама")
        val linked = PostContent.Text(
            FormattedText(
                text,
                listOf(FormattedText.Span(start, start + 7, FormattedText.Style.TextUrl("https://t.me/ads_manager"))),
            ),
        )
        assertFalse(AdDetector.isAd(linked))
        // The same footer as plain text over the manager's contact.
        assertFalse(AdDetector.isAd("Новини дня: курс долара стабільний.\n\n📩 Реклама:\n@ads_manager"))
        assertFalse(AdDetector.isAd("Новини дня.\nРеклама\nhttps://t.me/ads_manager"))
        // A blank line between the label and the contact changes nothing.
        assertFalse(AdDetector.isAd("Новини дня.\n\nРеклама\n\n@ads_manager"))
        assertFalse(AdDetector.isAd("Новини дня.\n\nРеклама\n \u00A0\n\n@ads_manager"))
        assertTrue(AdDetector.isAd("Реклама\n\nЗнижки тижня на все взуття"))
        // A plain label under the ad's own call to action still marks it.
        assertTrue(AdDetector.isAd("Знижки тижня: https://shop.example/sale\n@shop_channel\n\nРеклама"))
    }

    @Test
    fun `self promotion without a mark is not an ad`() {
        // A channel's own subscription with a promo code, its own other channel, its own footer.
        assertFalse(AdDetector.isAd("Скидка 30% на подписку на год по промокоду BLCKFRDAY действует до понедельника."))
        assertFalse(
            AdDetector.isAd(
                "Ситуація у Києві та області – https://t.me/+28R7mOZLC4wyZDNi\n\nПідписуйтесь на AIN: Telegram | FB",
                sequenceOf("https://t.me/+28R7mOZLC4wyZDNi", "https://ain.media/jwAn6?utm_source=tg"),
            ),
        )
        assertFalse(AdDetector.isAd("Telegram has become the sponsor of Codeforces."))
    }

    @Test
    fun `ambiguous Arabic and Persian words alone are not labels`() {
        // إعلان also means "announcement", آگهی also an obituary notice.
        assertFalse(AdDetector.isAd("إعلان\n\nتعلن الوزارة عن تمديد فترة التسجيل"))
        assertFalse(AdDetector.isAd("آگهی\n\nمراسم یادبود روز جمعه برگزار می‌شود"))
    }

    @Test
    fun `the word filter drops ads only while the switch is on, saved ads stay`() {
        val ad = post(1, "Знижки тижня\n\n#реклама")
        val news = post(2, "Новини дня")
        val filter = MutedWordsFilter()
        assertEquals(listOf(1L, 2L), filter.apply(listOf(ad, news), MuteRules(emptySet(), hideAds = false)).map { it.id })
        assertEquals(listOf(2L), filter.apply(listOf(ad, news), MuteRules(emptySet(), hideAds = true)).map { it.id })
        val saved = setOf(ad.bookmarkKey())
        assertEquals(listOf(1L, 2L), filter.apply(listOf(ad, news), MuteRules(emptySet(), hideAds = true), saved).map { it.id })
        assertEquals(saved, filter.savedOnly)
    }

    @Test
    fun `a keyboard edit re-judges a post whose content did not change`() {
        val plain = post(1, "Новинка")
        val filter = MutedWordsFilter()
        val rules = MuteRules(emptySet(), hideAds = true)
        assertEquals(listOf(1L), filter.apply(listOf(plain), rules).map { it.id })
        val keyboard = InlineKeyboard(
            messageId = 1L,
            rows = persistentListOf(persistentListOf(InlineButton("Open", InlineButtonAction.Url("https://x.ru/?erid=2SDnjdbAihr")))),
        )
        val withButton = plain.copy(inlineKeyboard = keyboard)
        assertEquals(emptyList<Long>(), filter.apply(listOf(withButton), rules).map { it.id })
    }

    private fun post(id: Long, text: String): TimelinePost = TimelinePost(
        id = id,
        chatId = -100L,
        mediaAlbumId = 0L,
        senderName = "Channel",
        senderHandle = null,
        avatarThumb = null,
        avatarFileId = null,
        content = PostContent.Text(FormattedText.plain(text)),
        views = 0,
        date = id,
        editDate = 0L,
        forwardOrigin = null,
        authorSignature = null,
        reply = null,
        reactions = Reactions(0, emptyList()),
        commentCount = null,
        albumMessageIds = emptyList(),
        parentId = null,
    )
}
