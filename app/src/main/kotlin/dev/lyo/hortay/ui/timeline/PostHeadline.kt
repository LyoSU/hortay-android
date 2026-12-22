package dev.lyo.hortay.ui.timeline

import androidx.compose.runtime.Immutable
import dev.lyo.hortay.data.AlbumItem
import dev.lyo.hortay.data.ExpiredKind
import dev.lyo.hortay.data.ForwardOrigin
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.ReplyMediaKind
import dev.lyo.hortay.data.SPOILER_MASK
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.WebPreviewKind
import dev.lyo.hortay.data.maskedText
import dev.lyo.hortay.data.rich.RichBlock
import dev.lyo.hortay.data.rich.RichPlainText

/**
 * A post reduced to a headline for the compact «List» and «Big photos» feed views.
 *
 * Telegram posts have no title field, so [postHeadline] derives one from the text the post
 * already carries. When nothing usable exists, [title] is empty, [titleIsFallback] is true and
 * [fallback] says what the post IS, which the UI turns into a localised, specific label
 * (`displayTitle` in `FeedPostRow.kt`: "Album · 5 photos", "Voice message · 0:42",
 * "Forwarded from …", a link's domain) — never a bare generic "Post" when anything better is
 * known. No string is produced here, so this stays a pure JVM function.
 *
 * [mediaKind] reuses [ReplyMediaKind] (the reply quote's media classification) so the
 * compact views and quote cards share one set of icons and labels; [ReplyMediaKind.None]
 * means a text-only post or a kind without a label (location, contact, dice, …).
 */
@Immutable
data class PostHeadline(
    val title: String,
    val snippet: String?,
    val mediaKind: ReplyMediaKind,
    val titleIsFallback: Boolean,
    /** What a title-less post is; null when [title] is used. */
    val fallback: HeadlineFallback? = null,
    /**
     * Set when [title] names the item rather than saying something — a poll's question, a
     * file's name or a track's title with no caption — so the UI prefixes its kind ("Poll: …").
     */
    val titleKind: ReplyMediaKind? = null,
)

/** Description of a post that has no text to headline, rendered by `displayTitle`. */
@Immutable
sealed interface HeadlineFallback {
    /** One media item; [durationSec] > 0 for a voice message, video message or audio track. */
    data class Media(val kind: ReplyMediaKind, val durationSec: Int = 0) : HeadlineFallback

    /** A media group of [count] items. */
    data class Album(val count: Int, val mix: AlbumMix) : HeadlineFallback

    data class Forwarded(val from: String) : HeadlineFallback

    /** Shown as is: a link's domain, a dice or an animated emoji. */
    data class Verbatim(val text: String) : HeadlineFallback

    data class Location(val live: Boolean) : HeadlineFallback

    /** Nothing more specific is known. */
    data object Post : HeadlineFallback
}

enum class AlbumMix { Photos, Videos, Mixed }

/**
 * [postHeadline] of the post's content, plus its forward: a forward with no text of its own
 * reads "Forwarded from <source>" unless its media says more than the row's thumbnail already
 * shows (a voice message's length, an album's size, a file, a poll, a place).
 */
internal fun postHeadline(post: TimelinePost): PostHeadline {
    val headline = postHeadline(post.content)
    val from = post.forwardOrigin?.sourceName()?.takeIf { it.isNotBlank() } ?: return headline
    if (!headline.titleIsFallback || headline.fallback?.saysMoreThanForward() == true) return headline
    return headline.copy(fallback = HeadlineFallback.Forwarded(from))
}

private fun ForwardOrigin.sourceName(): String = when (this) {
    is ForwardOrigin.User -> userName
    is ForwardOrigin.Channel -> channelName
    is ForwardOrigin.HiddenUser -> senderName
    is ForwardOrigin.Chat -> chatName
}

/** Single photos, videos, GIFs and stickers are already on the row's thumbnail. */
private fun HeadlineFallback.saysMoreThanForward(): Boolean = when (this) {
    is HeadlineFallback.Media -> kind !in VISUAL_KINDS
    is HeadlineFallback.Album, is HeadlineFallback.Location, is HeadlineFallback.Verbatim -> true
    is HeadlineFallback.Forwarded, HeadlineFallback.Post -> false
}

private val VISUAL_KINDS = setOf(
    ReplyMediaKind.None,
    ReplyMediaKind.Photo,
    ReplyMediaKind.Video,
    ReplyMediaKind.Animation,
    ReplyMediaKind.Sticker,
)

/**
 * Source order: a rich message's section heading → the first meaningful caption line → the
 * link preview's title (then its description) → no text ([PostHeadline.titleIsFallback], with
 * [PostHeadline.fallback] describing the post).
 *
 * A headline is drawn as plain text with nothing to cover a spoiler, so spoilers are masked.
 * [maskSpoilers] = false is only for comparing posts by their real words, never for display.
 */
internal fun postHeadline(content: PostContent, maskSpoilers: Boolean = true): PostHeadline {
    val kind = content.headlineMediaKind()
    val fromText = headlineFromText(content.headlineSourceText(maskSpoilers))
    val (title, snippet) = when {
        fromText.first.isNotEmpty() -> fromText
        content is PostContent.Text && content.webPreview != null ->
            headlineFromText(content.webPreview.title + "\n" + content.webPreview.description)
        else -> fromText
    }
    if (title.isEmpty()) {
        return PostHeadline(
            title = "",
            snippet = null,
            mediaKind = kind,
            titleIsFallback = true,
            fallback = content.headlineFallback(kind),
        )
    }
    return PostHeadline(
        title = title,
        snippet = snippet,
        mediaKind = kind,
        titleIsFallback = false,
        titleKind = content.namingKind(),
    )
}

/** The kind to prefix when the title came from an item's name, not from words the poster wrote. */
private fun PostContent.namingKind(): ReplyMediaKind? = when (this) {
    is PostContent.Poll -> ReplyMediaKind.Poll
    is PostContent.Document -> ReplyMediaKind.Document.takeIf { caption.text.isBlank() }
    is PostContent.Audio -> ReplyMediaKind.Audio.takeIf { caption.text.isBlank() }
    is PostContent.FileAlbum -> when {
        items.any { it.file.caption.text.isNotBlank() } -> null
        items.firstOrNull()?.file is PostContent.Audio -> ReplyMediaKind.Audio
        else -> ReplyMediaKind.Document
    }
    else -> null
}

private fun PostContent.headlineFallback(kind: ReplyMediaKind): HeadlineFallback = when (this) {
    is PostContent.PhotoAlbum -> albumFallback(items, kind)
    is PostContent.PaidMedia -> albumFallback(items, kind)
    is PostContent.Video -> HeadlineFallback.Media(kind, durationSec)
    is PostContent.VoiceNote -> HeadlineFallback.Media(kind, durationSec)
    is PostContent.VideoNote -> HeadlineFallback.Media(kind, durationSec)
    is PostContent.Audio -> HeadlineFallback.Media(kind, durationSec)
    is PostContent.Location -> HeadlineFallback.Location(isLive)
    is PostContent.Dice -> HeadlineFallback.Verbatim(emoji)
    is PostContent.AnimatedEmoji -> HeadlineFallback.Verbatim(emoji)
    is PostContent.Text -> webPreview?.let(::previewFallback)
        ?: linkDomain(formatted.maskedText)?.let(HeadlineFallback::Verbatim)
        ?: HeadlineFallback.Post
    else -> if (kind != ReplyMediaKind.None) HeadlineFallback.Media(kind) else HeadlineFallback.Post
}

private fun albumFallback(items: List<AlbumItem>, kind: ReplyMediaKind): HeadlineFallback {
    if (items.size < 2) return HeadlineFallback.Media(kind, (items.firstOrNull() as? AlbumItem.Video)?.durationSec ?: 0)
    val mix = when {
        items.all { it is AlbumItem.Photo } -> AlbumMix.Photos
        items.all { it is AlbumItem.Video } -> AlbumMix.Videos
        else -> AlbumMix.Mixed
    }
    return HeadlineFallback.Album(items.size, mix)
}

/** A link post with no words: the preview's media kind (a hidden link to a picture), else its site. */
private fun previewFallback(preview: dev.lyo.hortay.data.WebPreview): HeadlineFallback {
    val kind = when (preview.kind) {
        WebPreviewKind.Photo -> ReplyMediaKind.Photo
        WebPreviewKind.Video -> ReplyMediaKind.Video
        WebPreviewKind.Animation -> ReplyMediaKind.Animation
        WebPreviewKind.Audio -> ReplyMediaKind.Audio
        WebPreviewKind.Document -> ReplyMediaKind.Document
        WebPreviewKind.Album -> ReplyMediaKind.Photo
        else -> ReplyMediaKind.None
    }
    if (kind != ReplyMediaKind.None) return HeadlineFallback.Media(kind)
    val site = preview.siteName.takeIf { it.isNotBlank() }
        ?: linkDomain(preview.displayUrl)
        ?: linkDomain(preview.url)
    return site?.let(HeadlineFallback::Verbatim) ?: HeadlineFallback.Post
}

/** `https://www.example.com/a?b` → `example.com`; null when [text] holds no link. */
internal fun linkDomain(text: String): String? {
    val token = text.split(' ', '\n', '\t').firstOrNull(::isUrl) ?: return null
    val host = token.substringAfter("://")
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
        .substringAfterLast('@')
        .substringBefore(':')
        .removePrefix("www.")
        .removePrefix("WWW.")
        .trimEnd('.', ',', ')')
    return host.takeIf { it.contains('.') }
}

/**
 * Derives `(title, snippet)` from free text. Title is `""` when the text has no meaningful
 * line; snippet is null when nothing short and complete follows the title.
 *
 * Linear in the input and capped at [HEADLINE_SCAN_CAP] characters: a 4096-char caption or a
 * long rich document never costs more than the first couple of kilobytes, which is far past
 * anything a headline or snippet can use.
 */
internal fun headlineFromText(text: String): Pair<String, String?> {
    if (text.isBlank()) return "" to null
    val lines = capAtCodePoint(text, HEADLINE_SCAN_CAP).lines()
    val titleIndex = lines.indexOfFirst { isMeaningful(cleanLine(it)) }
    if (titleIndex < 0) return "" to null
    var titleLine = cleanLine(lines[titleIndex])
    var lastTitleIndex = titleIndex
    // A lead-in that ends with a colon ("Директор ЦРУ Джон Рэтклифф:") only announces what
    // follows: as a headline it says nothing, so the next line joins it. Not when a list
    // follows ("Що відомо:" / "— вибухи …"): the header stays the title, the first item the snippet.
    if (lines[titleIndex].trimEnd().endsWith(':')) {
        val next = (titleIndex + 1 until lines.size).firstOrNull { isMeaningful(cleanLine(lines[it])) }
        if (next != null && !LIST_ITEM_START.containsMatchIn(lines[next])) {
            titleLine = titleLine.trimEnd(':', ' ') + ": " + cleanLine(lines[next])
            lastTitleIndex = next
        }
    }
    val cut = cutTitle(titleLine)
    val snippetSource = cut.rest?.let(::cleanLine)?.takeIf(::isMeaningful)
        ?: lines.asSequence().drop(lastTitleIndex + 1).map(::cleanLine).firstOrNull(::isMeaningful)
    val snippet = snippetSource
        ?.takeUnless { it.startsWith('@') || isSignatureLine(it) }
        ?.let(::snippetFrom)
        ?.takeUnless { duplicates(it, cut.title) }
    return dropFinalPeriod(cut.title) to snippet
}

/**
 * Headlines read as titles, and titles carry no full stop: a single trailing `.` goes, while
 * `!`, `?` and `…` stay because they change the meaning. An abbreviation-like ending (`т.д.`,
 * `U.S.`) keeps its dot — it is part of the word, not the sentence end.
 */
private fun dropFinalPeriod(title: String): String {
    if (!title.endsWith('.') || title.endsWith("..")) return title
    val lastWord = title.substringAfterLast(' ')
    return if (lastWord.dropLast(1).contains('.')) title else title.dropLast(1)
}

/** A line opening with a dash, bullet or "1." / "1)" is a list item. */
private val LIST_ITEM_START = Regex("""^\s*([-–—•▪◦·*]|\d{1,2}[.)])\s""")

/** Titles up to this many chars are used whole; longer ones are cut. */
private const val TITLE_MAX = 110

/** A long first line may still end at a sentence boundary up to this far in. */
private const val TITLE_SENTENCE_WINDOW = 140

/**
 * A sentence ending earlier than this is not a headline (`Увага!`, `Terminovo.`, an
 * abbreviation dot): the cut moves on to a later boundary or to a word boundary.
 */
private const val MIN_SENTENCE_TITLE = 24

/**
 * When a word-boundary cut leaves an unclosed `«` / `(` / `"`, the title is cut again before
 * the opener — unless that would leave less than this, in which case the opener is closed
 * after the ellipsis instead (`«переговори…»`).
 */
private const val MIN_TITLE_BEFORE_OPENER = 40

private const val SNIPPET_MAX = 120

/** A shorter "first sentence" is usually an abbreviation (`т. д.`, `St.`), not a sentence. */
private const val MIN_SNIPPET_SENTENCE = 16

internal const val HEADLINE_SCAN_CAP = 2048

private const val ELLIPSIS = '…'
private val VARIATION_SELECTORS = 0xFE00..0xFE0F
private const val COMBINING_KEYCAP = 0x20E3

private const val SENTENCE_ENDS = ".!?…؟۔。！？"

/** Closing quotes/brackets that may follow sentence punctuation and still belong to it. */
private const val SENTENCE_CLOSERS = "»”“\"')]›’"

/** Bullet-ish characters that are not Unicode symbols but decorate a line's edges. */
private const val EDGE_DECOR = "•·*>|~=_"

private const val TRAILING_PUNCT_BEFORE_ELLIPSIS = ",;:.—–-·…"

private class TitleCut(val title: String, val rest: String?)

/**
 * The text the post itself carries, in source priority. A rich message prefers a top-level
 * section heading that comes before any paragraph (the document title): a lead photo's
 * caption above it would otherwise win the first-line race. A heading after body text is a
 * section heading, not the title, so the body's first line wins then.
 */
private fun PostContent.headlineSourceText(maskSpoilers: Boolean): String = when (this) {
    is PostContent.RichMessage -> {
        val text = if (maskSpoilers) captionMasked else plainText
        val at = documentTitle(maskSpoilers)?.let { text.indexOf(it) } ?: -1
        if (at > 0) text.substring(at) else text
    }
    is PostContent.Location -> listOfNotNull(title, address).joinToString("\n")
    is PostContent.Contact -> name
    else -> if (maskSpoilers) captionMasked else captionPlain
}

private fun PostContent.RichMessage.documentTitle(maskSpoilers: Boolean): String? {
    for (block in document.blocks) {
        when (block) {
            is RichBlock.SectionHeading -> {
                val title = if (maskSpoilers) RichPlainText.masked(block.text) else RichPlainText.of(block.text)
                if (title.isNotBlank()) return title
            }
            is RichBlock.Paragraph -> return null
            else -> Unit
        }
    }
    return null
}

internal fun PostContent.headlineMediaKind(): ReplyMediaKind = when (this) {
    is PostContent.PhotoAlbum -> items.firstOrNull().albumKind()
    is PostContent.PaidMedia -> items.firstOrNull().albumKind()
    is PostContent.Video -> ReplyMediaKind.Video
    is PostContent.Animation -> ReplyMediaKind.Animation
    is PostContent.Document -> ReplyMediaKind.Document
    is PostContent.Audio -> ReplyMediaKind.Audio
    is PostContent.FileAlbum -> when (items.firstOrNull()?.file) {
        is PostContent.Audio -> ReplyMediaKind.Audio
        else -> ReplyMediaKind.Document
    }
    is PostContent.VoiceNote -> ReplyMediaKind.VoiceNote
    is PostContent.VideoNote -> ReplyMediaKind.VideoNote
    is PostContent.Sticker, is PostContent.AnimatedEmoji -> ReplyMediaKind.Sticker
    is PostContent.Poll -> ReplyMediaKind.Poll
    is PostContent.ExpiredMedia -> when (kind) {
        ExpiredKind.Photo -> ReplyMediaKind.Photo
        ExpiredKind.Video -> ReplyMediaKind.Video
        ExpiredKind.VideoNote -> ReplyMediaKind.VideoNote
        ExpiredKind.VoiceNote -> ReplyMediaKind.VoiceNote
    }
    else -> ReplyMediaKind.None
}

private fun AlbumItem?.albumKind(): ReplyMediaKind = when (this) {
    is AlbumItem.Video -> ReplyMediaKind.Video
    is AlbumItem.Animation -> ReplyMediaKind.Animation
    else -> ReplyMediaKind.Photo
}

/**
 * Normalises one line: whitespace runs (NBSP and thin spaces included) collapse to one space,
 * leading emoji / bullets / dashes go, and trailing emoji, hashtags, URLs and a `:` go —
 * "🔥 Головне за день 👇:" reads "Головне за день".
 */
private fun cleanLine(line: String): String {
    val s = stripLeadingDecor(collapseWhitespace(line))
    var end = s.length
    while (true) {
        val next = trailingTagsEnd(s, trailingDecorEnd(s, end))
        if (next == end) return s.substring(0, end)
        end = next
    }
}

private fun collapseWhitespace(line: String): String {
    val sb = StringBuilder(line.length)
    var pendingSpace = false
    for (c in line) {
        if (c.isWhitespace() || Character.isSpaceChar(c) || c in BLANK_LOOKALIKES) {
            pendingSpace = sb.isNotEmpty()
        } else {
            if (pendingSpace) sb.append(' ')
            pendingSpace = false
            sb.append(c)
        }
    }
    return sb.toString()
}

/**
 * Letters Unicode doesn't call spaces but channels paste as invisible padding or blank lines —
 * Hangul fillers and the blank Braille cell. Seen in the wild after a headline's full stop
 * ("…долларов.\u3164"), where it hid the stop from the title rules.
 */
private const val BLANK_LOOKALIKES = "\u3164\u115F\u1160\uFFA0\u2800"

private fun isDecor(cp: Int): Boolean = when (if (cp == SPOILER_MASK.code) -1 else Character.getType(cp)) {
    Character.OTHER_SYMBOL.toInt(),
    Character.MODIFIER_SYMBOL.toInt(),
    Character.ENCLOSING_MARK.toInt(),
    Character.FORMAT.toInt(),
    Character.PRIVATE_USE.toInt(),
    Character.DASH_PUNCTUATION.toInt(),
    -> true
    else -> cp < Char.MAX_VALUE.code && cp.toChar() in EDGE_DECOR
}

/**
 * Variation selectors and the keycap mark. Other non-spacing marks are deliberately NOT
 * decoration: Arabic and Persian words end in harakat (U+064B…U+0652), which must survive
 * edge trimming.
 */
private fun isEmojiTail(cp: Int): Boolean = cp in VARIATION_SELECTORS || cp == COMBINING_KEYCAP

private fun stripLeadingDecor(s: String): String {
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        val next = i + Character.charCount(cp)
        // A letter or digit with an emoji tail (`ℹ️`, keycap `1️⃣`) is an emoji, not text.
        val emojiBase = next < s.length && isEmojiTail(s.codePointAt(next))
        if (cp == ' '.code || isDecor(cp) || isEmojiTail(cp) || emojiBase) i = next else break
    }
    return s.substring(i)
}

/** End index after dropping trailing spaces, emoji, bullets and colons before [from]. */
private fun trailingDecorEnd(s: String, from: Int): Int {
    var end = from
    var dropBase = false
    while (end > 0) {
        val cp = s.codePointBefore(end)
        val tail = isEmojiTail(cp)
        val strip = dropBase || tail || cp == ' '.code || cp == ':'.code || cp == '：'.code || isDecor(cp)
        if (!strip) break
        // Dropping an emoji tail drops its base too, so a keycap leaves no bare digit.
        dropBase = tail && !dropBase
        end -= Character.charCount(cp)
    }
    return end
}

/**
 * End index after dropping trailing hashtag and URL tokens before [from]:
 * "Текст новини #політика https://t.me/x" → "Текст новини".
 */
private fun trailingTagsEnd(s: String, from: Int): Int {
    var end = from
    while (end > 0) {
        val start = s.lastIndexOf(' ', end - 1) + 1
        val token = s.substring(start, end)
        if (!isHashtag(token) && !isUrl(token)) break
        end = (start - 1).coerceAtLeast(0)
    }
    return end
}

private fun isHashtag(token: String): Boolean = token.length > 1 && token[0] == '#'

private fun isMention(token: String): Boolean = token.length > 1 && token[0] == '@'

private fun isUrl(token: String): Boolean {
    val t = token.trimEnd('.', ',', ')')
    return t.contains("://") ||
        t.startsWith("www.", ignoreCase = true) ||
        t.startsWith("t.me/", ignoreCase = true)
}

private fun hasLetter(s: String): Boolean {
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        if (Character.isLetter(cp)) return true
        i += Character.charCount(cp)
    }
    return false
}

/**
 * A line worth reading as a headline: it has at least one word that is not a hashtag, a
 * mention or a link. Lines of emoji, punctuation or separators (`———`, `•••`, `➖➖`) have no
 * letters at all.
 */
private fun isMeaningful(cleaned: String): Boolean =
    cleaned.isNotEmpty() && cleaned.split(' ').any { token ->
        !isHashtag(token) && !isMention(token) && !isUrl(token) && hasLetter(token)
    }

/**
 * Tracks open quotes and brackets so a cut never strands an opener. `„` closes with `“` or
 * `”` (Ukrainian/German), `“` with `”`, and a straight `"` toggles.
 */
private class QuoteStack {
    private val openers = ArrayList<Int>()
    private val closers = StringBuilder()

    val isEmpty: Boolean get() = openers.isEmpty()
    val firstOpenerIndex: Int get() = openers.first()
    val pendingClosers: String get() = closers.reversed().toString()

    fun feed(c: Char, index: Int) {
        val top = closers.lastOrNull()
        when {
            top != null && (c == top || (top == '“' && c == '”')) -> pop()
            c == '"' -> push(index, '"')
            else -> OPEN_TO_CLOSE[c]?.let { push(index, it) }
        }
    }

    private fun push(index: Int, closer: Char) {
        openers += index
        closers.append(closer)
    }

    private fun pop() {
        openers.removeAt(openers.lastIndex)
        closers.setLength(closers.length - 1)
    }

    private companion object {
        val OPEN_TO_CLOSE = mapOf('«' to '»', '„' to '“', '“' to '”', '(' to ')', '[' to ']', '‹' to '›')
    }
}

/**
 * End index (exclusive) of a sentence starting at 0 in [s]: sentence punctuation, any closing
 * quotes after it, then a space or the end — with every quote opened before it closed.
 * [pickLast] picks the last such end within [limit], otherwise the first one.
 */
private fun sentenceEnd(s: String, limit: Int, minEnd: Int, pickLast: Boolean): Int {
    val stack = QuoteStack()
    var found = -1
    var i = 0
    val bound = minOf(s.length, limit)
    while (i < bound) {
        val c = s[i]
        stack.feed(c, i)
        if (c in SENTENCE_ENDS) {
            var end = i + 1
            while (end < s.length && s[end] in SENTENCE_CLOSERS) {
                stack.feed(s[end], end)
                end++
            }
            i = end - 1
            val boundary = end == s.length || s[end] == ' '
            if (boundary && end <= bound && end >= minEnd && stack.isEmpty) {
                found = end
                if (!pickLast) return found
            }
        }
        i++
    }
    return found
}

private fun cutTitle(line: String): TitleCut {
    if (line.length <= TITLE_MAX) return TitleCut(line, null)
    val sentence = sentenceEnd(line, TITLE_SENTENCE_WINDOW, MIN_SENTENCE_TITLE, pickLast = true)
    if (sentence > 0) return TitleCut(line.substring(0, sentence), line.substring(sentence).trim())
    return TitleCut(cutAtWord(line), null)
}

private fun cutAtWord(line: String): String {
    val space = line.lastIndexOf(' ', TITLE_MAX)
    var head = if (space > 0) line.substring(0, space) else line.substring(0, safeCut(line, TITLE_MAX))
    val stack = QuoteStack()
    head.forEachIndexed { index, c -> stack.feed(c, index) }
    var closers = ""
    if (!stack.isEmpty) {
        val beforeOpener = head.lastIndexOf(' ', stack.firstOpenerIndex)
        if (beforeOpener >= MIN_TITLE_BEFORE_OPENER) {
            head = head.substring(0, beforeOpener)
        } else {
            closers = stack.pendingClosers
        }
    }
    return head.trimEnd { it == ' ' || it in TRAILING_PUNCT_BEFORE_ELLIPSIS } + ELLIPSIS + closers
}

/** Backs [index] off a surrogate pair, a combining mark or an emoji tail. */
private fun safeCut(s: String, index: Int): Int {
    var i = minOf(index, s.length)
    while (i > 0 && i < s.length) {
        val c = s[i]
        val type = Character.getType(s.codePointAt(i))
        val joined = c.isLowSurrogate() ||
            type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt() ||
            type == Character.FORMAT.toInt()
        if (!joined) break
        i--
    }
    return i
}

private fun capAtCodePoint(text: String, cap: Int): String =
    if (text.length <= cap) text else text.substring(0, safeCut(text, cap))

/**
 * The first complete sentence of [paragraph] when it fits, else the whole paragraph when it
 * fits, else nothing: a snippet is never cut mid-sentence, so it never needs an ellipsis.
 */
private fun snippetFrom(paragraph: String): String? {
    val end = sentenceEnd(paragraph, SNIPPET_MAX, MIN_SNIPPET_SENTENCE, pickLast = false)
    return when {
        end > 0 -> paragraph.substring(0, end)
        paragraph.length <= SNIPPET_MAX -> paragraph
        else -> null
    }
}

/**
 * A channel's sign-off line, not post text: "INSIDER UA | Прислать контент",
 * "Україна Online | Підписатись". Pipe-separated and with no sentence end — a sentence that
 * happens to hold a pipe still ends with its full stop.
 */
private fun isSignatureLine(line: String): Boolean =
    '|' in line && line.trimEnd().lastOrNull() !in SENTENCE_END_CHARS

private val SENTENCE_END_CHARS = setOf('.', '!', '?', '…')

private fun duplicates(snippet: String, title: String): Boolean {
    val bareTitle = title.trimEnd(ELLIPSIS)
    return snippet.equals(title, ignoreCase = true) ||
        (bareTitle.isNotEmpty() && snippet.startsWith(bareTitle, ignoreCase = true))
}
