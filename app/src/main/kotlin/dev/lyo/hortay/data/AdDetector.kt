package dev.lyo.hortay.data

/**
 * Recognises posts the channel itself marked as advertising — the “Hide ads” switch in
 * Settings → Feed. Pure, offline, rules only: no network, no model, no per-channel state.
 *
 * **Precision over recall.** A post hidden by mistake is worse than an ad let through, so
 * only a channel's own advertising mark counts. Each rule alone is enough:
 *
 *  1. **erid** — the Russian ad-registry token, as `erid=` in any link of the post (text
 *     link, plain URL, link preview, button) or as an `erid: …` line. Russian law requires
 *     it on every paid placement, and nothing else uses the parameter.
 *  2. **A label line** — a line that says nothing but the label, in any shipped language
 *     (“Реклама”, “*Партнерський матеріал”, “Sponsored”, “Anzeige”, “Publicidad”,
 *     “Reklam”, “iklan”, “تبلیغات”, “محتوى ممول” …), decorated with emoji or punctuation at most.
 *     Not when the label is a link or the next line with text is only a contact
 *     (`@manager`, a link), blank lines between them or not: that is a channel's recurring “📩 Реклама” footer pointing at
 *     its ad manager, on every post, ads or not.
 *  3. **An ad hashtag** (`#реклама`, `#ad`, `#sponsored`, `#werbung`, `#publi`, …) on a
 *     line of its own — only ad hashtags on it — or opening the post with no topic
 *     hashtag on that line. A hashtag inside a sentence, or next to topic hashtags
 *     (`#реклама #маркетинг`, also as the opening line), is a topic, not a mark.
 *  4. **The Russian legal footer** — a line starting “Реклама.” / “Реклама,” / “Реклама 18+”
 *     that names an advertiser (ИНН, ОГРН, ЄДРПОУ, “ООО «…»”, an age mark); a line starting
 *     “Реклама:” / “Реклама —” (also “;”, “–”, “-”, “|”) only with a strong token — a registry
 *     number with its digits (“ИНН 7701234567”), an erid or a quoted entity (“ООО «…»”,
 *     “ИП «…»”), since such a line opens a headline as often (“Реклама: как бренды…”); or
 *     “Рекламодатель … ИНН 1234567890” anywhere.
 *
 * **Not counted on purpose** — measured on 2 571 posts from 41 public channels in ten
 * languages, these added false hides and no recall over the rules above:
 * the word “реклама” inside a sentence (news about advertising law, “без реклами”),
 * tracking links (`utm_*`, `?ref=`, short links — news sites tag their own links), promo
 * codes and prices (a channel's own shop or subscription), invite links with
 * “subscribe” (channels advertise their own networks and footers). Ambiguous words are
 * left out of the label list: Arabic “إعلان” alone also means “announcement”, Persian
 * “آگهی” also an obituary notice; their unambiguous “sponsored” forms are in.
 * A channel promoting its own other channel or product without an advertising mark is
 * not an ad here.
 *
 * Telegram's own sponsored messages never reach the feed (`PostFilterStrategy` drops
 * them), so there is no flag to read from TDLib.
 */
object AdDetector {

    /** True when [post] carries the channel's own advertising mark (see the class KDoc). */
    fun isAd(post: TimelinePost): Boolean = isAd(post.publishedContent, post.publishedKeyboard)

    fun isAd(content: PostContent, keyboard: InlineKeyboard? = null): Boolean {
        val formatted = content.formattedCaption()
        val text = formatted?.text ?: content.captionPlain
        val linkRanges = formatted?.spans.orEmpty()
            .filter { it.style is FormattedText.Style.TextUrl && it.end > it.start }
            .map { it.start until it.end }
        val urls = sequence {
            formatted?.spans?.forEach { span ->
                val style = span.style
                if (style is FormattedText.Style.TextUrl) yield(style.url)
            }
            (content as? PostContent.Text)?.webPreview?.url?.let { yield(it) }
            keyboard?.rows?.forEach { row ->
                row.forEach { button ->
                    val action = button.action
                    if (action is InlineButtonAction.Url) yield(action.url)
                }
            }
        }
        return isAd(text, urls, linkRanges)
    }

    /**
     * The rules over raw [text] and the post's link targets [urls]. [linkRanges] are the
     * character ranges of [text] that are text links — a label line inside one is a link
     * to the ad manager, not a mark.
     */
    fun isAd(
        text: String,
        urls: Sequence<String> = emptySequence(),
        linkRanges: List<IntRange> = emptyList(),
    ): Boolean {
        if (urls.any { ERID_URL.containsMatchIn(it.lowercase()) }) return true
        if (text.isBlank()) return false
        val lower = text.lowercase().replace(NBSP, ' ')
        if (ERID_URL.containsMatchIn(lower) || ERID_TEXT.containsMatchIn(lower)) return true
        if (ADVERTISER_ID.containsMatchIn(lower)) return true
        // Per line of the ORIGINAL text, so the offsets match [linkRanges]: lower-casing
        // can change a string's length (Turkish “İ”), the line split doesn't.
        val lines = text.split('\n')
        var offset = 0
        var firstLine = true
        for ((index, raw) in lines.withIndex()) {
            val start = offset
            offset += raw.length + 1
            val line = raw.lowercase().replace(NBSP, ' ').trim()
            if (line.isEmpty()) continue
            if (isLabelLine(line) && !isLinkedLabel(raw, start, linkRanges) &&
                !isContactLine(nextTextLine(lines, index))
            ) {
                return true
            }
            if (isTagLine(line) || isLegalLine(line)) return true
            if (firstLine && opensWithAdTag(line)) return true
            firstLine = false
        }
        return false
    }

    /** The label's letters lie inside a text link. */
    private fun isLinkedLabel(raw: String, lineStart: Int, linkRanges: List<IntRange>): Boolean {
        if (linkRanges.isEmpty()) return false
        val first = raw.indexOfFirst { it.isLetterOrDigit() }
        if (first < 0) return false
        val at = lineStart + first
        return linkRanges.any { at in it }
    }

    /** The first line after [index] that isn't blank. */
    private fun nextTextLine(lines: List<String>, index: Int): String? =
        (index + 1 until lines.size).firstOrNull { lines[it].isNotBlank() }?.let { lines[it] }

    /** A line holding only contacts — `@username`s and links — decorated at most. */
    private fun isContactLine(raw: String?): Boolean {
        val line = raw?.lowercase()?.trim().orEmpty()
        if (line.isEmpty()) return false
        val stripped = CONTACT.replace(line, "")
        return stripped.length < line.length && stripped.none { it.isLetterOrDigit() }
    }

    private fun isLabelLine(line: String): Boolean {
        if (line.length > MAX_LABEL_LINE) return false
        val core = line.trim { !it.isLetterOrDigit() }.replace(WHITESPACE, " ")
        return core in LABELS
    }

    private fun isTagLine(line: String): Boolean {
        val tags = HASHTAG.findAll(line).map { it.groupValues[1] }.toList()
        if (tags.isEmpty() || tags.any { it !in TAGS }) return false
        return HASHTAG.replace(line, "").none { it.isLetterOrDigit() }
    }

    private fun opensWithAdTag(line: String): Boolean {
        val match = HASHTAG.find(line) ?: return false
        return match.range.first == line.indexOfFirst { it == '#' } &&
            line.substring(0, match.range.first).none { it.isLetterOrDigit() } &&
            match.groupValues[1] in TAGS &&
            // `#реклама #маркетинг …` opening a post is a topic line, not a mark.
            HASHTAG.findAll(line).all { it.groupValues[1] in TAGS }
    }

    private fun isLegalLine(line: String): Boolean {
        if (line.length > MAX_LEGAL_LINE) return false
        val start = line.indexOfFirst { it.isLetterOrDigit() }
        if (start < 0) return false
        val word = LEGAL_WORDS.firstOrNull { line.startsWith(it, start) } ?: return false
        val rest = line.substring(start + word.length)
        if (rest.firstOrNull()?.isLetterOrDigit() == true) return false
        val afterSpace = rest.trimStart()
        val opener = afterSpace.firstOrNull()
        if (opener != null && opener in HEADLINE_PUNCTUATION) return STRONG_LEGAL_TOKEN.containsMatchIn(rest)
        val opensWithMark = opener?.let { it in LEGAL_PUNCTUATION } == true || AGE_MARK.matchesAt(afterSpace, 0)
        return opensWithMark && LEGAL_TOKEN.containsMatchIn(rest)
    }

    private fun PostContent.formattedCaption(): FormattedText? = when (this) {
        is PostContent.Text -> formatted
        is PostContent.PhotoAlbum -> caption
        is PostContent.Video -> caption
        is PostContent.Animation -> caption
        is PostContent.FileMember -> caption
        is PostContent.PaidMedia -> caption
        else -> null
    }

    private const val MAX_LABEL_LINE = 60
    private const val MAX_LEGAL_LINE = 300
    private const val NBSP = ' '

    private const val L = "\\p{L}\\p{N}_"
    private val ERID_URL = Regex("[?&#;]erid=[a-z0-9]{5,}")
    private val ERID_TEXT = Regex("(?<![$L])erid\\s*[:=]\\s*[a-z0-9]{5,}")
    private val ADVERTISER_ID =
        Regex("(?:рекламодатель|рекламодавець)[^\\n]{0,150}?(?:инн|інн|огрн|єдрпоу|едрпоу)\\s*:?\\s*\\d{8,15}")
    private val HASHTAG = Regex("(?<![$L#])#([$L]+)")
    private val WHITESPACE = Regex("\\s+")
    private val CONTACT = Regex("(?<![$L])@[a-z0-9_]{4,}|(?:https?://|(?<![$L.])t\\.me/)\\S+")
    private val AGE_MARK = Regex("(?:0|6|12|16|18)\\+")
    // The law's own footer form ("Реклама." / "Реклама,"): any advertiser token after it counts.
    private val LEGAL_PUNCTUATION = setOf('.', ',')

    // A colon, a dash or a bar opens a headline as often as a footer ("Реклама: как бренды…",
    // "Реклама — 12+ примеров…"); after one only a STRONG token counts ([STRONG_LEGAL_TOKEN]),
    // so "Реклама: ООО «…», ИНН 7701234567" still hides and news about advertising doesn't.
    private val HEADLINE_PUNCTUATION = setOf(':', ';', '—', '–', '-', '|')
    private val LEGAL_WORDS = listOf("реклама", "реклами")
    private val LEGAL_TOKEN = Regex(
        "(?<![$L])(?:инн|інн|огрн|єдрпоу|едрпоу|рекламодатель|рекламодавець|erid)(?![$L])" +
            "|(?<![$L])(?:ооо|оао|пао|зао|ао|ип|тов|прат|пат|фоп)\\s*[«\"“„]" +
            "|(?<![$L+])(?:0|6|12|16|18)\\+",
    )

    /**
     * An advertiser's registry number (ИНН / ОГРН / ОГРНИП / ЄДРПОУ followed by its digits), an
     * erid, or a quoted legal entity (ООО «…», ИП «…», АО «…») — what a footer names and a
     * headline doesn't. A bare "ИНН", "рекламодатель" or "18+" is not enough here.
     */
    private val STRONG_LEGAL_TOKEN = Regex(
        "(?<![$L])(?:инн|інн|огрнип|огрн|єдрпоу|едрпоу)\\s*:?\\s*\\d{8,15}(?![$L])" +
            "|(?<![$L])erid(?![$L])" +
            "|(?<![$L])(?:ооо|оао|пао|зао|ао|ип|тов|прат|пат|фоп)\\s*[«\"“„]",
    )

    /** A whole line saying only this marks the post as advertising. Lower-case, single spaces. */
    private val LABELS = setOf(
        // uk / ru
        "реклама", "на правах реклами", "на правах рекламы", "рекламний пост", "рекламный пост",
        "рекламна інтеграція", "рекламная интеграция", "партнерський матеріал", "партнерский материал",
        "партнерський пост", "партнерский пост", "матеріал на правах реклами", "материал на правах рекламы",
        "спонсорський матеріал", "спонсорский материал",
        // en
        "advertisement", "sponsored", "sponsored post", "sponsored content", "paid partnership", "paid promotion",
        // de
        "anzeige", "werbung", "gesponsert", "bezahlte partnerschaft",
        // es / pt
        "publicidad", "contenido patrocinado", "patrocinado", "publicidade", "conteúdo patrocinado",
        // it / fr
        "pubblicità", "contenuto sponsorizzato", "publicité", "contenu sponsorisé",
        // pl
        "reklama", "materiał sponsorowany", "artykuł sponsorowany", "post sponsorowany", "współpraca reklamowa",
        // tr / id
        "reklam", "sponsorlu", "sponsorlu içerik", "iklan", "konten bersponsor", "artikel bersponsor",
        // fa / ar
        "تبلیغات", "پیام بازرگانی", "آگهی تبلیغاتی", "إعلان ممول", "إعلان مدفوع", "محتوى ممول", "محتوى مدفوع",
    )

    /** Hashtags (without `#`, lower-case) that mark a post as advertising. */
    private val TAGS = setOf(
        "реклама", "реклами", "на_правах_реклами", "на_правах_рекламы", "партнерський_матеріал", "партнерский_материал",
        "ad", "ads", "advert", "advertisement", "sponsored", "paidpartnership", "paid_partnership",
        "anzeige", "werbung", "gesponsert", "publicidad", "publi", "patrocinado", "publicidade",
        "pubblicità", "pubblicita", "publicité", "publicite", "sponsorisé", "sponsorise",
        "reklama", "współpracareklamowa", "reklam", "sponsorlu", "iklan",
        "تبلیغ", "تبلیغات", "إعلان_ممول", "اعلان_ممول", "محتوى_ممول",
    )
}
