package dev.lyo.hortay.data.web

import dev.lyo.hortay.R
import dev.lyo.hortay.data.AlbumItem
import dev.lyo.hortay.data.FormattedText
import dev.lyo.hortay.data.ForwardOrigin
import dev.lyo.hortay.data.PeerNameColor
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.ReactionItem
import dev.lyo.hortay.data.ReactionKind
import dev.lyo.hortay.data.Reactions
import dev.lyo.hortay.data.ReplyMediaKind
import dev.lyo.hortay.data.ReplyPreview
import dev.lyo.hortay.data.StringResolver
import dev.lyo.hortay.data.TdMedia
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.VideoQualities
import dev.lyo.hortay.data.VideoQuality
import dev.lyo.hortay.data.WebPreview as TdWebPreview
import dev.lyo.hortay.data.WebPreviewKind
import dev.lyo.hortay.ui.media.boundedLruCache
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.time.OffsetDateTime

/**
 * Adapter from the parser-shaped [WebPost] to the UI-shaped [TimelinePost].
 *
 * Why this exists: the user wanted strict 1:1 visual parity between guest and
 * authenticated modes ("саме 1 в 1 все, використати ті самі ux елементи і типи").
 * Building a parallel WebPostCard kept producing visually-similar-but-not-identical
 * cards. The only way to actually share rendering is to share the data type that
 * [dev.lyo.hortay.ui.timeline.PostCard] consumes — [TimelinePost] — so the same
 * Composable, the same Avatar/HeaderRow/PostBody/ActionRow/ReactionChip helpers,
 * the same typography, are exercised in both modes.
 *
 * What we lose by adapting:
 *   - Per-channel TDLib chat ids: synthesised from `username.hashCode().toLong()`.
 *     Stable for the runtime of the process; no semantic meaning beyond "unique
 *     row key". Web-mode interactions never need to round-trip these to TDLib.
 *   - Custom-emoji animation: t.me/s/ exposes the emoji-id as a string, but TDLib
 *     [ReactionKind.CustomEmoji] takes a Long (not all string ids fit). For the
 *     ones that do, we keep the id; the rest become [ReactionKind.Emoji] with the
 *     unicode fallback glyph. The user gets a visible reaction either way.
 *   - View count is rendered as Int on PostCard. We parse strings like "1.5K"
 *     back to ints — lossy but PostCard's `formatViews` rebuilds the same
 *     short form, so visually identical.
 *   - Media: web posts ship CDN URLs, not TDLib file ids. PostCard's media
 *     pipeline ([TdMediaImage]) is fileId-driven. For now we stash media URLs
 *     into a synthetic [TdMedia.fileId = null] and the body text mentions them
 *     via captionPlain — actual image rendering for web mode media is a Phase
 *     2 follow-up that needs PostBody to grow a "url-fallback" path.
 */
object WebPostAdapter {

    /**
     * Build a [TimelinePost] from raw DB row fields. Direct primitive params
     * avoid intermediate data classes — the SQLDelight row mapper plugs straight
     * into this without an adapter object in the middle.
     */
    fun toTimelinePost(
        seq: Long,
        publishedAtIso: String,
        textHtml: String,
        mediaList: List<WebMedia>,
        webPreview: WebPreview?,
        forwarded: WebForwardSource?,
        viewsRaw: String?,
        reactionsList: List<WebReaction>,
        channelUsername: String,
        channelTitle: String,
        channelAvatarUrl: String?,
        strings: StringResolver,
        extras: WebPostExtras = WebPostExtras(),
        /**
         * The channel's real Telegram id — bare and positive, as `channel.channel_id` stores
         * it (read from the page's view tokens) — or null while no fetch has seen it.
         */
        channelPeerId: Long? = null,
    ): TimelinePost {
        val publishedMs = parseIso(publishedAtIso)
        val formatted = htmlToFormatted(textHtml)
        val tdWebPreview = webPreview?.let { tdWebPreviewFrom(it) }
        val content = buildContent(formatted, mediaList, tdWebPreview, strings)
        return TimelinePost(
            id = seq,
            chatId = stableChatId(channelUsername),
            mediaAlbumId = 0L,
            senderName = channelTitle,
            senderHandle = "@$channelUsername",
            avatarThumb = null,
            avatarFileId = null,
            avatarUrl = channelAvatarUrl,
            content = content,
            views = viewsRaw?.let { parseShortNumber(it) } ?: 0,
            // TimelinePost.date is milliseconds (MessageMapper does `message.date * 1000`).
            // Web posts already have a millis-precise epoch from the parsed ISO timestamp.
            date = publishedMs,
            // The page says "edited" but not when. The UI only tests `editDate > 0`
            // (the pencil mark), so the publish time stands in as a non-zero marker.
            editDate = if (extras.isEdited) publishedMs else 0L,
            forwardOrigin = forwarded?.let {
                if (it.channelLink.isBlank()) {
                    // Private or hidden source: no link, possibly no name either. Still
                    // a forward — the chip then shows the signature, or a bare label.
                    ForwardOrigin.HiddenUser(
                        senderName = it.channelName.ifBlank { it.author.orEmpty() },
                    )
                } else {
                    // The header links to the source POST (`https://t.me/<channel>/<id>`),
                    // so the channel is the first path segment — taking the last one
                    // hashed the message id into the chat id. The handle is remembered
                    // ([sourceChatId]) so a tap on a channel the user doesn't follow can
                    // still open the right t.me link.
                    ForwardOrigin.Channel(
                        channelName = it.channelName,
                        authorSignature = it.author,
                        sourceChatId = sourceChatId(forwardSourceHandle(it.channelLink)),
                        sourceHandle = null,
                        sourceMessageId = linkMessageId(it.channelLink),
                    )
                }
            },
            authorSignature = extras.authorSignature,
            reply = extras.reply?.let { r ->
                ReplyPreview(
                    // The page omits the name for a reply inside the same channel only
                    // when it has nothing to print; fall back to this channel's title.
                    authorName = r.authorName.ifBlank { channelTitle },
                    excerpt = r.excerpt,
                    isQuote = false,
                    replyToChatId = sourceChatId(forwardSourceHandle(r.link)),
                    replyToMessageId = linkMessageId(r.link) ?: 0L,
                    mediaThumb = r.thumbUrl?.let { url ->
                        TdMedia(
                            fileId = null,
                            width = REPLY_THUMB_PX,
                            height = REPLY_THUMB_PX,
                            minithumbBytes = null,
                            remoteUrl = url,
                        )
                    },
                    mediaKind = if (r.thumbUrl != null) ReplyMediaKind.Photo else ReplyMediaKind.None,
                )
            },
            reactions = Reactions(
                totalCount = reactionsList.sumOf { parseShortNumber(it.count) },
                items = reactionsList.map { it.toReactionItem() },
            ),
            commentCount = null,
            albumMessageIds = emptyList(),
            parentId = null,
            isPinned = false,
            verification = null,
            channelContext = null,
            nameColor = guestChannelNameColor(extras.nameColorId, channelPeerId),
        )
    }

    /**
     * The colour of a guest post's channel name: the colour the channel picked, when the page
     * printed it (`user-color-<id>` on the post — [WebPostExtras.nameColorId]), else
     * Telegram's default for the channel's real id ([PeerNameColor.defaultForChannelId]);
     * null while neither is known. A collectible (gift) colour isn't on the page, so it
     * shows as the accent id underneath it. Server colour ids (≥ 7) resolve against the
     * built-in colours only — guest mode has no TDLib palette.
     */
    internal fun guestChannelNameColor(nameColorId: Int?, channelPeerId: Long?): PeerNameColor? =
        nameColorId?.let { PeerNameColor(it) } ?: channelPeerId?.let(PeerNameColor::defaultForChannelId)

    /**
     * A discussion-widget comment as the [TimelinePost] the comments screen renders, so a
     * guest thread uses the same bubble, media, reactions and threading as a signed-in one.
     *
     * [threadChatId] stands in for the discussion group's chat id: comments, their reply
     * targets and the screen's highlight / dissolve keys all agree on it, and it never
     * reaches TDLib. [showReplyCard] is set for a reply whose parent isn't loaded: the
     * thread can't indent it under its parent, so the quote card carries the context
     * instead, and tapping it loads the comments around the parent. A reply to a loaded
     * comment stays a plain reply, as in signed-in mode, where indentation conveys it.
     */
    internal fun commentToTimelinePost(
        comment: WebComment,
        threadChatId: Long,
        showReplyCard: Boolean,
        strings: StringResolver,
    ): TimelinePost {
        val publishedMs = parseIso(comment.publishedAt)
        val content = buildContent(
            htmlToFormatted(comment.textHtml),
            comment.media,
            comment.webPreview?.let { tdWebPreviewFrom(it) },
            strings,
        )
        val replyTo = comment.replyToId
        return TimelinePost(
            id = comment.id,
            chatId = threadChatId,
            mediaAlbumId = 0L,
            senderName = comment.authorName,
            senderHandle = null,
            avatarThumb = null,
            avatarFileId = null,
            avatarUrl = comment.avatarUrl,
            content = content,
            views = 0,
            date = publishedMs,
            editDate = if (comment.isEdited) publishedMs else 0L,
            forwardOrigin = null,
            authorSignature = null,
            reply = replyTo?.let { id ->
                ReplyPreview(
                    authorName = comment.replyAuthor,
                    excerpt = comment.replyExcerpt,
                    isQuote = showReplyCard,
                    replyToChatId = threadChatId,
                    replyToMessageId = id,
                    mediaThumb = comment.replyThumbUrl?.let { url ->
                        TdMedia(
                            fileId = null,
                            width = REPLY_THUMB_PX,
                            height = REPLY_THUMB_PX,
                            minithumbBytes = null,
                            remoteUrl = url,
                        )
                    },
                    mediaKind = if (comment.replyThumbUrl != null) ReplyMediaKind.Photo else ReplyMediaKind.None,
                )
            },
            reactions = Reactions(
                totalCount = comment.reactions.sumOf { parseShortNumber(it.count) },
                items = comment.reactions.map { it.toReactionItem() },
            ),
            commentCount = null,
            albumMessageIds = emptyList(),
            parentId = replyTo,
            nameColor = comment.nameColorId?.let { PeerNameColor(it) },
        )
    }

    /**
     * Pick the right [PostContent] subtype for the parsed media set. Single-image
     * posts become [PostContent.Photo] (no — actually PhotoAlbum with one item, since
     * PostContent has no standalone Photo) — we always go through PhotoAlbum even for
     * single items so PostBody's gallery rendering is exercised consistently.
     *
     * Each [WebMedia] becomes a [TdMedia] with `fileId=null` and the t.me/s/ CDN
     * URL in [TdMedia.remoteUrl]; [TdMediaImage] now branches on this and routes
     * straight to Coil, bypassing TDLib's MediaCache that has nothing to do here.
     */
    private fun buildContent(
        text: FormattedText,
        media: List<WebMedia>,
        webPreview: TdWebPreview?,
        strings: StringResolver,
    ): PostContent {
        if (media.isEmpty()) {
            // Nothing t.me/s/ could show: the page carries only its "open Telegram to view
            // this post" stub for content the web preview doesn't render (richly formatted
            // posts, polls, …). Say so instead of drawing a card with an empty body.
            if (text.text.isBlank() && webPreview == null) {
                return PostContent.Unsupported(strings.getString(R.string.web_post_unsupported))
            }
            return PostContent.Text(formatted = text, webPreview = webPreview)
        }
        // A lone round video ("кружок") renders as the round bubble, as in TDLib mode. With
        // a caption (t.me never attaches one, but the page could) the album path keeps it.
        val single = media.singleOrNull()
        if (single != null && single.kind == WebMedia.Kind.RoundVideo && text.text.isBlank() &&
            single.url.isNotBlank()
        ) {
            return PostContent.VideoNote(
                thumb = single.toTdMedia(thumbnailFallback = true),
                video = null,
                durationSec = single.durationSec ?: 0,
                remoteVideoUrl = single.url,
            )
        }
        // A lone voice message plays inline from its CDN stream, as in TDLib mode (it used to
        // be a "[voice message]" badge line). With a caption the badge path keeps the text.
        if (single != null && single.kind == WebMedia.Kind.Voice && text.text.isBlank() &&
            single.url.isNotBlank()
        ) {
            return PostContent.VoiceNote(
                fileId = null,
                durationSec = single.durationSec ?: 0,
                waveform = null,
                remoteUrl = single.url,
            )
        }
        // A lone GIF is the same [PostContent.Animation] TDLib mode maps `messageAnimation`
        // to, so it gets the always-on muted loop, the "GIF" chip and the looping viewer
        // instead of a one-item album with a static poster.
        if (single != null && single.kind == WebMedia.Kind.Gif && single.url.isNotBlank()) {
            return PostContent.Animation(
                media = single.toTdMedia(thumbnailFallback = true),
                playbackFileId = 0,
                caption = text,
                remoteVideoUrl = single.url,
            )
        }
        val photoVideoItems = media.mapNotNull { it.toAlbumItem() }
        if (photoVideoItems.isNotEmpty()) {
            return PostContent.PhotoAlbum(items = photoVideoItems, caption = text)
        }
        // Pure non-photo/video media (sticker / voice / document only). Fall back to
        // the text body with a media-kind badge — better than dropping the post.
        //
        // A document's url is its post link (`https://t.me/<channel>/<id>`): the file
        // itself can't be fetched anonymously, so the badge line links there — a tap
        // offers to open the post in Telegram instead of being dead text.
        val prefix = if (text.text.isBlank()) "" else "${text.text}\n\n"
        val badges = StringBuilder()
        val linkSpans = mutableListOf<FormattedText.Span>()
        media.forEachIndexed { index, item ->
            if (index > 0) badges.append('\n')
            val label = mediaPlaceholder(item.kind, strings)
            val line = if (item.title.isNullOrBlank()) label else "$label ${item.title}"
            val start = prefix.length + badges.length
            badges.append(line)
            if (item.kind == WebMedia.Kind.Document && item.url.startsWith("https://t.me/")) {
                linkSpans += FormattedText.Span(start, start + line.length, FormattedText.Style.TextUrl(item.url))
            }
        }
        return PostContent.Text(
            formatted = FormattedText(prefix + badges, text.spans + linkSpans),
            webPreview = webPreview,
        )
    }

    private fun WebMedia.toAlbumItem(): AlbumItem? = when (kind) {
        WebMedia.Kind.Photo, WebMedia.Kind.Sticker -> AlbumItem.Photo(media = toTdMedia())
        WebMedia.Kind.Video, WebMedia.Kind.RoundVideo -> AlbumItem.Video(
            // media.remoteUrl = poster (thumbnail) for TdMediaImage; the actual
            // video stream lives in remoteVideoUrl below so ExoPlayer doesn't
            // try to play the poster JPEG as video.
            media = toTdMedia(thumbnailFallback = true),
            durationSec = durationSec ?: 0,
            playbackFileId = 0,
            qualities = VideoQualities(
                original = VideoQuality(
                    fileId = 0,
                    width = 0,
                    height = 0,
                    label = "",
                    sizeBytes = 0L,
                ),
            ),
            remoteVideoUrl = url,
        )
        WebMedia.Kind.Gif -> AlbumItem.Animation(
            media = toTdMedia(thumbnailFallback = true),
            playbackFileId = 0,
            remoteVideoUrl = url,
        )
        WebMedia.Kind.Voice, WebMedia.Kind.Document -> null
    }

    /**
     * Build a [TdMedia] for [TdMediaImage]. For video kinds the page only ships a
     * poster URL — fall back to thumbnailUrl when the main url is empty so the
     * gallery placeholder shows the poster, not a broken image.
     */
    private fun WebMedia.toTdMedia(thumbnailFallback: Boolean = false): TdMedia {
        val urlForRender = if (thumbnailFallback) thumbnailUrl ?: url else url
        val w = aspectRatio?.let { (DEFAULT_MEDIA_WIDTH * it).toInt() } ?: DEFAULT_MEDIA_WIDTH
        val h = aspectRatio?.let { DEFAULT_MEDIA_WIDTH } ?: DEFAULT_MEDIA_WIDTH
        return TdMedia(
            fileId = null,
            width = w,
            height = h,
            minithumbBytes = null,
            remoteUrl = urlForRender,
        )
    }

    private const val DEFAULT_MEDIA_WIDTH = 1024
    private const val REPLY_THUMB_PX = 96

    /**
     * Handles behind the synthetic chat ids handed out for forward sources and reply
     * targets. [stableChatId] is a one-way hash, and those channels are usually ones the
     * user does NOT follow, so the subscription list can't map the id back — without
     * this a tap on "Forwarded from X" could only open the Telegram home page.
     * Process-lifetime, filled as posts are mapped; a few hundred short strings at most.
     */
    private val handleByChatId = java.util.concurrent.ConcurrentHashMap<Long, String>()

    private fun sourceChatId(handle: String): Long =
        stableChatId(handle).also { handleByChatId[it] = handle.lowercase() }

    /** The channel handle a guest-mode [chatId] was derived from, when it was seen. */
    fun handleForChatId(chatId: Long): String? = handleByChatId[chatId]

    /** Message id of a `https://t.me/<channel>/<id>` link (also `?single`), or null. */
    internal fun linkMessageId(link: String): Long? =
        link.substringAfter("://").substringBefore('?').split('/')
            .filter { it.isNotEmpty() }
            .drop(1)
            .lastOrNull()
            ?.toLongOrNull()

    /**
     * Channel handle from a forwarded-from link: `https://t.me/<channel>/<id>`, also with
     * the `/s/` preview prefix or without the message id. Falls back to the raw link's
     * last segment for a shape it doesn't know.
     */
    internal fun forwardSourceHandle(link: String): String {
        val segments = link.substringAfter("://").substringBefore('?').split('/')
            .drop(1)
            .filter { it.isNotEmpty() }
        val handle = if (segments.firstOrNull() == "s") segments.getOrNull(1) else segments.firstOrNull()
        return handle ?: link.substringAfterLast('/')
    }

    /**
     * Username → Long chat id: guest mode's synthetic row identity. Hash-based and
     * deterministic (String.hashCode is specified), but NOT the channel's real chat id —
     * it only shares the TDLib supergroup range (`-100<channelId>`) so routing helpers
     * that expect a channel-shaped id accept it. Matching against ids TDLib mode stored
     * goes through [realChatId] once the real id is known (see
     * [dev.lyo.hortay.data.IgnoredChannelsStore]).
     *
     * NB: the bit range `-1_000_000_000_000L - hash` overlaps real TDLib supergroup
     * chat ids (`-1_000_000_000_000 - <internal channelId>`). Do NOT use a chatId
     * threshold like `chatId < -1_000_000_000_000L` to detect guest-mode posts —
     * real channels with mid-to-large internal ids will be false-positives.
     * Guest mode is signalled by the caller's nullable [PostsRepository] argument
     * (null in guest, non-null in TDLib).
     */
    fun stableChatId(username: String): Long {
        val base = username.lowercase().hashCode().toLong() and 0xFFFFFFFFL
        return -1_000_000_000_000L - base
    }

    /**
     * The TDLib chat id (`-100<id>`) of a channel whose bare, positive Telegram id the
     * page's view tokens gave (`channel.channel_id`). Not a guest row id — guest posts
     * keep [stableChatId], which post keys, bookmarks and read cursors depend on; this is
     * only for matching against ids TDLib mode stored, such as a channel hidden while
     * signed in ([dev.lyo.hortay.data.IgnoredChannelsStore]).
     */
    fun realChatId(channelPeerId: Long): Long =
        dev.lyo.hortay.data.subscriptions.supergroupChatId(channelPeerId)

    /**
     * Test-visible hook around [htmlToFormatted]. The walker is private (it owns
     * [trimWithSpans] and a few other helpers); exposing it here keeps the
     * surface narrow but lets [WebPostAdapterFormattingTest] guard the offset
     * contract against future regressions.
     */
    @androidx.annotation.VisibleForTesting
    internal fun htmlToFormattedForTest(html: String): FormattedText = htmlToFormatted(html)

    /** A guest-mode post body as formatted text — the revision sheet renders archived web versions through it. */
    internal fun formattedFromHtml(html: String): FormattedText = htmlToFormatted(html)

    @androidx.annotation.VisibleForTesting
    internal fun parseShortNumberForTest(s: String): Int = parseShortNumber(s)

    // ---- HTML → FormattedText -------------------------------------------------

    /**
     * Two-phase HTML → FormattedText conversion. The phases are deliberately
     * isolated so the contract of each is small enough to test exhaustively:
     *
     *   Phase 1 — [emitVerbatim]: walk the Jsoup tree and emit plain text
     *     plus span markers WITHOUT any whitespace normalisation. Block
     *     elements emit a single `'\n'` marker before AND after their
     *     content; `<br>` emits exactly one `'\n'`; TextNodes emit their
     *     normalized text verbatim. The walker is purely structural — it
     *     never decides what whitespace is "phantom" or "real".
     *
     *   Phase 2 — [normaliseWhitespace]: a single linear pass over the raw
     *     buffer that applies all whitespace rules in one place:
     *       (a) collapse runs of inline whitespace to one ' ',
     *       (b) strip inline whitespace adjacent to '\n',
     *       (c) cap consecutive '\n' at 2 (one blank line max),
     *       (d) drop leading + trailing whitespace.
     *     Every source character maps to a destination position via an
     *     explicit `srcToDst` table; spans are re-anchored through that
     *     table so offsets stay correct under every collapse / drop above.
     *
     * Why this shape: the previous implementation interleaved emission with
     * normalisation (boundary checks in TextNode, `ensureLineBreak` helpers,
     * trailing-whitespace trims inside the walker). Each rule lived in two
     * places, edge cases needed cross-references between them, and a single
     * Telegram-markup quirk could expose the gap. The 2-phase split lets the
     * walker stay dumb and the normaliser stay total — every input string
     * produces a fully-canonicalised output regardless of how the walker
     * arrived at it.
     */
    private fun htmlToFormatted(html: String): FormattedText {
        if (html.isBlank()) return FormattedText.Empty
        // LRU cache keyed on the raw HTML string. Parsing every body via Jsoup on
        // every observeFeed re-emit is the single biggest CPU cost in guest mode:
        // a 200-channel sweep writes the channel/post tables ~3×/channel, each
        // mutation re-runs selectFeed → mapToList → htmlToFormatted across all
        // 1000 rows. With a cache the work amortises to one parse per distinct
        // post body (~5 µs lookup vs. ~100-300 µs Jsoup parse for typical bodies).
        synchronized(formattedCache) { formattedCache[html] }?.let { return it }
        val (rawText, rawSpans) = emitVerbatim(html)
        val result = normaliseWhitespace(rawText, rawSpans)
        synchronized(formattedCache) { formattedCache[html] = result }
        return result
    }

    private val formattedCache = boundedLruCache<String, FormattedText>(1024, accessOrder = true)

    /** Phase 1 output: untrimmed, un-collapsed text + spans referencing it. */
    private data class RawWalk(val text: String, val spans: List<FormattedText.Span>)

    /** Phase 1 — see [htmlToFormatted]. */
    private fun emitVerbatim(html: String): RawWalk {
        val doc = Jsoup.parseBodyFragment(html)
        val text = StringBuilder()
        val spans = mutableListOf<FormattedText.Span>()

        fun walk(node: Node) {
            when (node) {
                is TextNode -> text.append(node.text())
                is Element -> {
                    val name = node.normalName()
                    when (name) {
                        "br" -> text.append('\n')

                        // Block-level wrappers. Emit a paragraph break (2 newlines)
                        // on BOTH sides — visually one blank line above and below,
                        // matching native HTML rendering of `<div>` / `<p>`. The
                        // normaliser caps consecutive newlines at 2, so wrapping
                        // every block this way stays correct regardless of neighbour
                        // shape (TextNode whitespace, another block, `<br><br>`,
                        // etc). `<br>` keeps emitting a single `'\n'` so that
                        // `<br><br>` lands on the same paragraph-break footprint.
                        "div", "p" -> {
                            text.append("\n\n")
                            node.childNodes().forEach { walk(it) }
                            text.append("\n\n")
                        }
                        "blockquote" -> {
                            text.append("\n\n")
                            val start = text.length
                            node.childNodes().forEach { walk(it) }
                            // t.me marks a collapsible quote with a bare `expandable` attribute
                            // (widget-frame.js collapses `blockquote[expandable]`); TDLib's
                            // BlockQuote(expandable) carries the same meaning to RichText.
                            val expandable = node.hasAttr("expandable")
                            spans += FormattedText.Span(start, text.length, FormattedText.Style.BlockQuote(expandable = expandable))
                            text.append("\n\n")
                        }
                        "pre" -> {
                            text.append("\n\n")
                            val start = text.length
                            node.childNodes().forEach { walk(it) }
                            spans += FormattedText.Span(
                                start,
                                text.length,
                                FormattedText.Style.Pre(language = null),
                            )
                            text.append("\n\n")
                        }

                        // Inline styling.
                        "b", "strong" -> {
                            val start = text.length
                            node.childNodes().forEach { walk(it) }
                            spans += FormattedText.Span(start, text.length, FormattedText.Style.Bold)
                        }
                        "i", "em" -> {
                            if (name == "i" && node.hasClass("emoji")) {
                                // <i class="emoji"> is a Telegram-specific unicode
                                // wrapper — emit just the inner glyph, no italic.
                                val glyph = node.selectFirst("b")?.text() ?: node.ownText()
                                if (glyph.isNotEmpty()) text.append(glyph)
                            } else {
                                val start = text.length
                                node.childNodes().forEach { walk(it) }
                                spans += FormattedText.Span(start, text.length, FormattedText.Style.Italic)
                            }
                        }
                        "u" -> {
                            val start = text.length
                            node.childNodes().forEach { walk(it) }
                            spans += FormattedText.Span(start, text.length, FormattedText.Style.Underline)
                        }
                        "s", "del", "strike" -> {
                            val start = text.length
                            node.childNodes().forEach { walk(it) }
                            spans += FormattedText.Span(start, text.length, FormattedText.Style.Strikethrough)
                        }
                        // Words t.me's own channel search matched ([WebChannelSearch]).
                        "mark" -> {
                            val start = text.length
                            node.childNodes().forEach { walk(it) }
                            spans += FormattedText.Span(start, text.length, FormattedText.Style.SearchMatch)
                        }
                        "code" -> {
                            val start = text.length
                            node.childNodes().forEach { walk(it) }
                            spans += FormattedText.Span(start, text.length, FormattedText.Style.Code)
                        }
                        "a" -> {
                            val href = node.attr("href").trim()
                            val start = text.length
                            if (node.childNodeSize() == 0 && href.isNotEmpty()) {
                                text.append(href)
                            } else {
                                node.childNodes().forEach { walk(it) }
                            }
                            if (href.isNotEmpty() && text.length > start) {
                                spans += FormattedText.Span(
                                    start,
                                    text.length,
                                    FormattedText.Style.TextUrl(href),
                                )
                            }
                        }
                        "tg-spoiler" -> {
                            val start = text.length
                            node.childNodes().forEach { walk(it) }
                            spans += FormattedText.Span(start, text.length, FormattedText.Style.Spoiler)
                        }
                        "tg-emoji" -> {
                            // Append the unicode fallback glyph; attach a CustomEmoji
                            // span over its range so the renderer can swap in an
                            // inline content placeholder. The span MUST start at
                            // text.length BEFORE the glyph is appended.
                            val fallback = node.selectFirst("b")?.text()
                                ?: node.selectFirst("i.emoji")?.text()
                                ?: ""
                            val start = text.length
                            if (fallback.isNotEmpty()) text.append(fallback)
                            val emojiIdLong = node.attr("emoji-id").trim().toLongOrNull()
                            if (emojiIdLong != null && text.length > start) {
                                spans += FormattedText.Span(
                                    start,
                                    text.length,
                                    FormattedText.Style.CustomEmoji(emojiIdLong),
                                )
                            }
                        }

                        else -> node.childNodes().forEach { walk(it) }
                    }
                }
                else -> Unit // comments, doctype etc.
            }
        }

        doc.body().childNodes().forEach { walk(it) }
        return RawWalk(text.toString(), spans)
    }

    /**
     * Phase 2 — single linear pass that canonicalises whitespace and
     * re-anchors every span through an explicit src→dst position map.
     *
     * Rules, applied left-to-right with a one-character lookbehind on the
     * destination buffer:
     *   1. `'\n'` (newline) — strip any inline whitespace already emitted
     *      to `out` (so we never produce `" \n"`), then count consecutive
     *      newlines already at the tail of `out`. Append `'\n'` only if
     *      we have fewer than two there yet (cap at one blank line). Drop
     *      newlines entirely while `out` is empty (leading-whitespace trim).
     *   2. inline whitespace — drop while `out` is empty, drops directly
     *      after `'\n'`, drop after a space already in `out` (collapse
     *      runs). Otherwise emit a single `' '`.
     *   3. any other character — emit verbatim.
     * After the pass, strip trailing whitespace from `out`.
     *
     * Each input position records `srcToDst[i] = current_out_length` either
     * before or at the moment we decide whether to emit. Positions inside a
     * collapsed run share the same destination index — span endpoints land
     * cleanly on character boundaries either way.
     *
     * Idempotent: re-running on already-normalised text is a no-op.
     */
    private fun normaliseWhitespace(
        text: String,
        spans: List<FormattedText.Span>,
    ): FormattedText {
        if (text.isEmpty()) return FormattedText.Empty
        val n = text.length
        val out = StringBuilder(n)
        // srcToDst[i] = position in `out` corresponding to source index i.
        // srcToDst[n] is the destination length at end-of-input — used by spans
        // whose `end` is exclusive at the source's last character.
        val srcToDst = IntArray(n + 1)

        for (i in 0 until n) {
            val c = text[i]
            when {
                c == '\n' -> {
                    // Strip dangling inline whitespace before the newline.
                    while (out.isNotEmpty() && out.last() != '\n' && out.last().isWhitespace()) {
                        out.deleteCharAt(out.length - 1)
                    }
                    val trailingNewlines = countTrailingNewlines(out)
                    srcToDst[i] = out.length
                    if (out.isNotEmpty() && trailingNewlines < 2) out.append('\n')
                    // out empty → leading newlines drop; trailingNewlines ≥ 2 → cap.
                }
                c.isWhitespace() -> {
                    val skip = out.isEmpty() || out.last() == '\n' || out.last() == ' '
                    srcToDst[i] = out.length
                    if (!skip) out.append(' ')
                }
                else -> {
                    srcToDst[i] = out.length
                    out.append(c)
                }
            }
        }
        // Trailing whitespace.
        while (out.isNotEmpty() && out.last().isWhitespace()) {
            out.deleteCharAt(out.length - 1)
        }
        srcToDst[n] = out.length

        val finalText = out.toString()
        val finalLen = finalText.length
        val remappedSpans = spans.mapNotNull { sp ->
            val s = sp.start.coerceIn(0, n)
            val e = sp.end.coerceIn(s, n)
            val ns = srcToDst[s].coerceIn(0, finalLen)
            val ne = srcToDst[e].coerceIn(ns, finalLen)
            if (ne == ns) null else FormattedText.Span(ns, ne, sp.style)
        }
        return FormattedText(finalText, remappedSpans)
    }

    private fun countTrailingNewlines(buf: StringBuilder): Int {
        var k = buf.length - 1
        var count = 0
        while (k >= 0 && buf[k] == '\n') { count++; k-- }
        return count
    }

    // ---- Helpers --------------------------------------------------------------

    private fun parseIso(iso: String): Long = runCatching {
        OffsetDateTime.parse(iso).toInstant().toEpochMilli()
    }.getOrElse { 0L }

    private fun tdWebPreviewFrom(p: WebPreview): TdWebPreview = TdWebPreview(
        url = p.url,
        // Guest mode has no separate "display" URL — t.me/s/ ships a single
        // anchor href. Reuse [url] so the UI's small-label fallback path is
        // exercised identically to TDLib mode.
        displayUrl = p.url,
        siteName = p.siteName.orEmpty(),
        title = p.title.orEmpty(),
        description = p.description.orEmpty(),
        author = "",
        // The previous implementation dropped `it` (the parsed URL) and returned
        // a TdMedia with no fileId AND no remoteUrl — Coil had nothing to fetch
        // and `WebPreviewCard` rendered an empty 72dp box where the thumbnail
        // should have been. Pass the URL through so [TdMediaImage]'s remote-URL
        // fast path can serve the image.
        image = p.imageUrl?.let { url ->
            TdMedia(fileId = null, width = 0, height = 0, remoteUrl = url)
        },
        // Guest parser has no kind discriminator on the link — t.me/s/ just
        // ships title + description + optional og:image, so every preview
        // gets the generic Article treatment. UI falls through to the
        // image-or-icon fallback the same way TDLib article cards do.
        kind = WebPreviewKind.Article,
        showLargeMedia = false,
        showMediaAboveDescription = false,
        showAboveText = false,
    )

    private fun WebReaction.toReactionItem(): ReactionItem {
        val kind = when {
            emojiId != null && emojiId.toLongOrNull() != null ->
                ReactionKind.CustomEmoji(emojiId.toLong())
            glyph.isNotBlank() -> ReactionKind.Emoji(glyph)
            else -> ReactionKind.Emoji("·")
        }
        return ReactionItem(kind = kind, count = parseShortNumber(count), isChosen = false)
    }

    /**
     * Parse strings like `12`, `1.5K`, `44.2K`, `2.1M`, `1 234`, `12,345` into
     * an Int. Lossy on suffixed forms but preserves rough magnitude — PostCard's
     * own `formatViews` rebuilds the K/M short form on the way back out, so
     * visually identical. Any unparseable input → 0.
     */
    private fun parseShortNumber(s: String): Int {
        val cleaned = s.trim().replace(" ", " ")
        if (cleaned.isEmpty()) return 0
        val suffix = cleaned.last()
        val multiplier = when (suffix.uppercaseChar()) {
            'K' -> 1_000.0
            'M' -> 1_000_000.0
            'B' -> 1_000_000_000.0
            else -> 1.0
        }
        // Telegram renders "1,5K" in locales with comma decimals (uk, ru, fr).
        // Normalise comma -> dot BEFORE stripping non-digit/dot, otherwise the
        // comma is dropped by the regex and "1,5K" parses as 15 -> 15000
        // instead of 1500.
        val raw = if (multiplier == 1.0) cleaned else cleaned.dropLast(1)
        val numeric = raw.replace(',', '.').replace(Regex("[^0-9.]"), "")
        val value = numeric.toDoubleOrNull() ?: return 0
        return (value * multiplier).toInt()
    }

    private fun mediaPlaceholder(kind: WebMedia.Kind, strings: StringResolver): String = when (kind) {
        WebMedia.Kind.Photo -> strings.getString(R.string.web_media_placeholder_photo)
        WebMedia.Kind.Video -> strings.getString(R.string.web_media_placeholder_video)
        WebMedia.Kind.RoundVideo -> strings.getString(R.string.web_media_placeholder_round_video)
        WebMedia.Kind.Voice -> strings.getString(R.string.web_media_placeholder_voice)
        WebMedia.Kind.Document -> strings.getString(R.string.web_media_placeholder_document)
        WebMedia.Kind.Sticker -> strings.getString(R.string.web_media_placeholder_sticker)
        WebMedia.Kind.Gif -> strings.getString(R.string.web_media_placeholder_gif)
    }
}
