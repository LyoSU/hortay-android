package dev.lyo.hortay.data.topics

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChannelTopicClassifierTest {

    private fun classify(title: String, username: String? = null, about: String? = null, vararg posts: String) =
        ChannelTopicClassifier.classify(ChannelTopicText(title, username, about, posts.toList()))

    @Test
    fun `ukrainian news channel with war coverage is news first`() {
        val topics = classify(
            "Укрінформ | Новини України", "ukrinform_news", "ukrinform.ua — на передовій новин",
            "Сили оборони відбили 40 атак окупантів на фронті",
            "Уряд ухвалив зміни до бюджету",
            "Зеленський провів переговори з президентом Франції",
            "Ворог атакував Харків дронами, є поранені",
        )
        assertEquals(ChannelTopic.News, topics.first())
    }

    @Test
    fun `crypto exchange announcements are crypto`() {
        val topics = classify(
            "Binance Announcements", "binance_announcements", null,
            "Binance will list new token pairs with USDT",
            "Bitcoin staking campaign: earn rewards on BTC",
            "Notice on the airdrop of tokens to BNB holders",
        )
        assertEquals(listOf(ChannelTopic.Crypto), topics)
    }

    @Test
    fun `russian game news are games, never news as the second topic`() {
        val topics = classify(
            "Игромания", "igromania", "Новости игровой индустрии, обзоры, рецензии",
            "Анонсировали ремейк культовой игры для PlayStation 5 и Xbox",
            "В Steam стартовала распродажа игр",
            "Геймеры нашли секрет в новой части GTA",
        )
        assertEquals(ChannelTopic.Games, topics.first())
        assertFalse(ChannelTopic.News in topics)
    }

    @Test
    fun `spanish recipes are food`() {
        val topics = classify(
            "Recetas fáciles", null, "Las mejores recetas de cocina",
            "Receta de tortilla: ingredientes y preparación",
            "Postre de chocolate en 10 minutos",
        )
        assertEquals(listOf(ChannelTopic.Food), topics)
    }

    @Test
    fun `turkish sports channel is sport`() {
        val topics = classify(
            "Futbol Haberleri", "futbol_tr", null,
            "Galatasaray maçı 2-1 kazandı, iki gol",
            "Süper Lig'de transfer haberleri",
            "Şampiyonlar Ligi kura çekimi yapıldı",
        )
        assertEquals(ChannelTopic.Sport, topics.first())
    }

    @Test
    fun `a city channel is local, a national one named after the capital is not`() {
        assertEquals(
            ChannelTopic.Local,
            classify("КИЇВ ТуТ", "kyiv_tut", "Надіслати новину", "У Києві перекриють рух на Хрещатику").first(),
        )
        assertFalse(
            ChannelTopic.Local in classify(
                "Kyiv Post", "KyivPost_official", "Ukraine's Global Voice",
                "Russian strikes hit energy infrastructure", "Parliament votes on the budget",
            ),
        )
    }

    @Test
    fun `memes without text fall back on the name`() {
        assertEquals(listOf(ChannelTopic.Humor), classify("Найкращі меми", "memargam", "Меми українською", "", ""))
    }

    @Test
    fun `persian and arabic text is understood`() {
        assertEquals(
            ChannelTopic.Sport,
            classify("ورزش", null, null, "فوتبال: بازیکن جدید به تیم پیوست", "ورزش امروز فوتبال").first(),
        )
        assertEquals(
            listOf(ChannelTopic.Food),
            classify("وصفات طبخ وحلويات", null, null, "وصفة الكيك", "طبخ الأرز مع الدجاج").first().let(::listOf),
        )
    }

    @Test
    fun `a personal blog with nothing topical abstains`() {
        assertTrue(classify("Pavel's notes", null, null, "Had a nice walk today.", "Thinking about what to write next.").isEmpty())
    }

    @Test
    fun `about text alone does not decide`() {
        // "Download our app for iOS and Android" in the about text must not make a news
        // channel a tech one.
        assertTrue(classify("Медуза", null, "Приложение для iOS и Android", "Сегодня в Москве прошёл концерт").isEmpty())
    }

    @Test
    fun `a footer repeated under every post votes once, as about text`() {
        val footer = "Скачать приложение: Android | iOS"
        val topics = classify(
            "Путешествуй дешево", "piratesru", null,
            "Дешевые авиабилеты в Стамбул\n$footer",
            "Туры в Турцию, отели все включено\n$footer",
            "Авиабилеты в Рим за 9000\n$footer",
            "Путешествия по Европе зимой\n$footer",
            "Распродажа авиабилетов\n$footer",
        )
        assertEquals(listOf(ChannelTopic.Travel), topics)
    }

    @Test
    fun `stems never swallow unrelated words`() {
        // "автор" must not count as cars, "меморандум" not as memes, "премьер" not as culture.
        val m = TermMatcher(TopicLexicon.terms)
        assertFalse(ChannelTopic.Auto in m.match(TopicText.normalize("автор")))
        assertFalse(ChannelTopic.Humor in m.match(TopicText.normalize("меморандум")))
        assertFalse(ChannelTopic.Culture in m.match(TopicText.normalize("премьер")))
        assertTrue(ChannelTopic.War in m.match(TopicText.normalize("війною")))
    }

    @Test
    fun `normalisation folds accents, apostrophes and letter variants`() {
        assertEquals(TopicText.normalize("Economía"), TopicText.normalize("economia"))
        assertEquals("карєра", TopicText.normalize("Кар'єра"))
        assertEquals(TopicText.normalize("ي"), TopicText.normalize("ی"))
        assertEquals(listOf("kyiv", "post", "official"), TopicText.usernameWords("KyivPost_official"))
    }

    @Test
    fun `front-end development is tech, not war`() {
        val topics = classify(
            "Мысли Пескаря | фронтенд", "peskar_frontend", null,
            "Как я переписал фронтенд на React и что из этого вышло",
            "Разработчикам: новый JavaScript фреймворк и его алгоритмы рендеринга",
            "Фронт работ на неделю: ревью кода, разработка компонентов",
            "Атаки XSS: как защитить фронтенд",
        )
        assertEquals(ChannelTopic.Tech, topics.first())
        assertFalse(ChannelTopic.War in topics)
    }

    @Test
    fun `the front line in context is still war`() {
        val topics = classify(
            "Зведення", null, null,
            "Ситуація на фронті: ворог атакує на Покровському напрямку",
            "ЗСУ відбили штурм, на фронті без змін",
            "Лінія фронту: окупанти втратили 20 одиниць техніки",
        )
        assertEquals(ChannelTopic.War, topics.first())
    }

    @Test
    fun `cybersecurity is tech, not war`() {
        val topics = classify(
            "КІБЕРБЕЗ", null, null,
            "Хакери атакували сервери: як захиститися від фішингу",
            "Нова вразливість в Android дозволяє зламати смартфон",
            "Кібератака на банк: зловмисники використали шкідливе ПЗ",
            "Ворожі хакери розсилають фішингові листи",
        )
        assertEquals(ChannelTopic.Tech, topics.first())
        assertFalse(ChannelTopic.War in topics)
    }

    @Test
    fun `official military channels are war`() {
        assertEquals(ChannelTopic.War, classify("Повітряні Сили ЗС України", "kpszsu").first())
        assertEquals(ChannelTopic.War, classify("Генеральний штаб ЗСУ", "GeneralStaffZSU").first())
        assertEquals(
            ChannelTopic.War,
            classify("Повітряні Сили ЗС України", "kpszsu", null, "Увага! Загроза застосування балістичного озброєння").first(),
        )
    }

    @Test
    fun `specialised news channels take their subject, not news`() {
        // An AI news channel: the acronym in the name and AI posts.
        assertEquals(
            ChannelTopic.Tech,
            classify(
                "ForkLog AI", "forklogAI", null,
                "OpenAI представила новую нейросеть для генерации видео",
                "Google обновил Gemini: что нового",
                "ИИ-стартап привлек инвестиции",
            ).first(),
        )
        // Ukrainian IT news.
        assertEquals(
            ChannelTopic.Tech,
            classify(
                "Межа | IT новини", "mezha_media", null,
                "Apple представила новий iPhone",
                "Samsung оновила смартфони Galaxy",
                "Розробники Google показали нову версію Android",
            ).first(),
        )
        // Telegram news channels named "News".
        for ((title, username) in listOf("Gram News" to "gram_news", "Beta Info" to "tgbetainfo")) {
            val topics = classify(
                title, username, null,
                "Telegram beta: new stickers and a redesigned chat list on Android",
                "Telegram for iOS adds a new feature for channels",
                "Durov announced a Telegram update with Stories for channels",
            )
            assertEquals(ChannelTopic.Tech, topics.first(), title)
            assertFalse(ChannelTopic.News in topics, title)
        }
        assertEquals(
            ChannelTopic.Tech,
            classify(
                "News and Tips", "TelegramTips", null,
                "Telegram tips: how to hide your phone number",
                "New in Telegram: folders for chats on Android and iOS",
            ).first(),
        )
    }

    @Test
    fun `general news with a sports section stays news`() {
        val topics = classify(
            "Новини дня", "news_day", null,
            "Уряд ухвалив бюджет на наступний рік",
            "Парламент проголосував за законопроєкт",
            "Збірна виграла матч 2:0",
            "Президент провів переговори у Брюсселі",
        )
        assertEquals(ChannelTopic.News, topics.first())
    }

    @Test
    fun `a name-only acronym match is exact upper case`() {
        assertTrue(ChannelTopicClassifier.hasTechAcronym("ForkLog AI"))
        assertTrue(ChannelTopicClassifier.hasTechAcronym("forklogAI"))
        assertTrue(ChannelTopicClassifier.hasTechAcronym("Межа | ІТ"))
        assertFalse(ChannelTopicClassifier.hasTechAcronym("Just do it"))
        assertFalse(ChannelTopicClassifier.hasTechAcronym("Aitana"))
    }

    @Test
    fun `a word every channel writes counts only for the channel that is about it`() {
        // A Spanish news channel that points readers to its Telegram now and then...
        val news = ChannelTopicText(
            "Diario del Sur", null, null,
            listOf(
                "El Gobierno aprobó el presupuesto en el Congreso", "Síguenos en Telegram para más noticias",
                "La inflación bajó al 2 % en noviembre", "Elecciones municipales: resultados en directo",
                "Nuestro canal de Telegram tiene ya 10 000 lectores", "El ministro de Economía presenta el plan",
                "Huelga de transportes el lunes", "Lo más leído de la semana, también en Telegram",
                "Temporal de lluvia en el norte", "Nuevo récord de turistas este verano",
            ),
        )
        // ...a channel about Telegram itself...
        val app = ChannelTopicText(
            "Novedades", null, null,
            (1..8).map { "Telegram añade una función nueva: número $it" },
        )
        // ...and channels on other subjects that mention Telegram too.
        val others = (1..10).map { c ->
            ChannelTopicText("Canal $c", null, null, (1..8).map { p -> if (p <= 2) "Únete a Telegram $c-$p" else "Receta $c-$p con tomate" })
        }
        val pool = ChannelTopicClassifier.pool(listOf(news, app) + others)
        assertTrue((ChannelTopicClassifier.scores(news)[ChannelTopic.Tech] ?: 0.0) > 0.0, "without the pool the word counts")
        assertEquals(null, ChannelTopicClassifier.scores(news, pool)[ChannelTopic.Tech])
        assertEquals(listOf(ChannelTopic.Tech), ChannelTopicClassifier.classify(app, pool))
    }
}
