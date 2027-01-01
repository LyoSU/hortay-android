package dev.lyo.hortay.data.web

import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

/**
 * Parses HTML from `https://t.me/s/<username>` into a [WebChannelPage].
 *
 * Why pure Jsoup, no Android types: parser is the most fragile part of the web pipeline
 * (Telegram tweaks CSS classes once or twice a year), so it must be cheap to test on the
 * JVM with snapshot HTML and no Robolectric. All Android-aware code lives in
 * [WebTelegramClient] and the UI layer.
 *
 * Defensive contract: a single malformed post must not break the whole page. Each post
 * is parsed inside a `runCatching` so a layout regression on one weird message doesn't
 * bring down the entire feed.
 *
 * Selector evidence: every CSS class used here was confirmed against ≥4 real
 * t.me/s/<channel> snapshots (durov, telegram, nexta_live, disgustingmen, meduzalive,
 * varlamov_news, bbbreaking, tginfouk) committed under app/src/test/resources/tme-samples.
 * If Telegram changes their preview HTML, [TmePageParserTest] fails loudly — that's the
 * whole point of the snapshot suite.
 */
object TmePageParser {

    /**
     * Parse a full t.me/s/<username> HTML page. Returns null when the page is clearly not
     * a channel preview (404 page, /privatechannel redirect, login wall), and when the
     * page carries post markup but no post could be parsed (selector regression).
     *
     * The page is keyed on [username], the handle it was FETCHED for: [WebChannelInfo.username]
     * and the channel part of every own post's id are the lowercased [username], whatever
     * handle the page itself prints. A channel followed through a secondary (collectible)
     * username serves `t.me/s/<alias>` with its primary handle in the header and in every
     * `data-post` — keyed on that, the posts landed under a channel row nobody follows (or
     * were dropped by the repository's foreign-post guard) and the followed channel stayed
     * empty behind an "ok" status. A post counts as the page's own when its `data-post`
     * handle is [username], the header's handle, or the handle most of the page's posts
     * carry ([ownHandles]); any other handle keeps its own id, so the repository still
     * rejects it as a foreign post.
     */
    fun parse(html: String, username: String): WebChannelPage? {
        val doc = Jsoup.parse(html)
        val fetched = username.lowercase()
        val channel = parseChannelInfo(doc, fetched) ?: return null
        val own = ownHandles(doc, fetched)
        val posts = parsePosts(doc, own, fetched)
        // Silent-degradation guard: the page clearly carries post markup (message
        // wrappers, or any element with a `data-post` id) yet not a single post
        // survived parsing. That is a selector regression on Telegram's side, not
        // an empty channel — report it as a parse failure instead of an "ok" fetch
        // with zero posts, which would hide the breakage behind a healthy status.
        //
        // Service rows ("Channel created", "X pinned …") are skipped on purpose, so a
        // page holding nothing else is a real, empty channel and not a regression.
        val expectsPosts = doc.select("[data-post]").any { !it.hasClass("service_message") } ||
            findPostWrappers(doc).any { it.selectFirst(".service_message") == null }
        if (posts.isEmpty() && expectsPosts) return null
        // Cursor is the seq id of the OLDEST post; caller paginates with `?before=<seq>`.
        val olderCursor = posts.minByOrNull { it.seq }?.seq?.toString()
        val viewTokens = parseViewTokens(doc, own, fetched)
        return WebChannelPage(
            channel = channel,
            posts = posts.toPersistentList(),
            olderCursor = olderCursor,
            moreBefore = doc.selectFirst("a.tme_messages_more[data-before]")?.attr("data-before")?.toLongOrNull(),
            // Own posts only: a foreign id's seq would stretch the range the repository
            // prunes "deleted" posts from.
            listedSeqs = doc.select(".tgme_widget_message[data-post]:not(.service_message)")
                .mapNotNull { msg ->
                    val dataPost = msg.attr("data-post")
                    if (dataPost.substringBeforeLast('/').lowercase() !in own) null
                    else dataPost.substringAfterLast('/').toLongOrNull()
                }
                .toPersistentList(),
            channelId = viewTokens.values.firstNotNullOfOrNull(::channelIdFromViewToken),
            viewTokens = viewTokens.toPersistentMap(),
        )
    }

    /**
     * Each listed post carries `data-view="<token>"` — what t.me's own page script hands
     * back to `POST t.me/v/` to count an anonymous view (see [WebViewReporter]). Keyed by
     * the same `<channel>/<seq>` id as [WebPost.id]. Service rows are skipped like in
     * [parsePosts]; a token that isn't plain base64 is dropped, since it ends up joined by
     * `;` into a form field.
     */
    private fun parseViewTokens(doc: Document, own: Set<String>, fetched: String): Map<String, String> =
        doc.select(".tgme_widget_message[data-post][data-view]:not(.service_message)")
            .mapNotNull { msg ->
                val dataPost = msg.attr("data-post")
                val seq = dataPost.substringAfterLast('/').toLongOrNull()
                val token = msg.attr("data-view").trim()
                if (seq == null || !VIEW_TOKEN_REGEX.matches(token)) null
                else postKey(dataPost.substringBeforeLast('/'), seq, own, fetched) to token
            }
            .toMap()

    /**
     * Handles (lowercased) under which a post on this page is the fetched channel's own:
     * [fetched] itself, the handle in the page header, and the `data-post` handle carried
     * by more than half of the page's posts. The last two are what an alias fetch prints
     * (the channel's primary username); a minority handle — another channel's post
     * embedded in the page — is never in the set.
     */
    private fun ownHandles(doc: Document, fetched: String): Set<String> {
        val handles = doc.select(".tgme_widget_message[data-post]:not(.service_message)")
            .mapNotNull { msg ->
                msg.attr("data-post").takeIf { '/' in it }?.substringBeforeLast('/')?.lowercase()?.ifBlank { null }
            }
        val majority = handles.groupingBy { it }.eachCount()
            .entries.firstOrNull { it.value * 2 > handles.size }?.key
        return setOfNotNull(fetched, headerHandle(doc), majority)
    }

    /** `@handle` from the channel header, lowercased, or null when the page shows none. */
    private fun headerHandle(doc: Document): String? =
        doc.selectFirst(".tgme_channel_info_header_username a")
            ?.text()
            ?.trim()
            ?.removePrefix("@")
            ?.ifBlank { null }
            ?.lowercase()

    /** [WebPost.id] for a `data-post` of [handle]/[seq]: the fetched handle for the page's own posts. */
    private fun postKey(handle: String, seq: Long, own: Set<String>, fetched: String): String {
        val lower = handle.lowercase()
        return "${if (lower in own) fetched else lower}/$seq"
    }

    /**
     * The channel's real id, read from a `data-view` token: unpadded base64 of a JSON
     * object like `{"c":-1006503122,"p":574,"t":…,"h":"…"}`, where `c` is the NEGATED
     * channel id (TDLib chat id `-100<id>`). Only `c` is read: `p` is a string for album
     * posts (`"70596g"`), and `t` / `h` change on every fetch. Returns the positive id,
     * or null for anything malformed — the callers treat a missing id as "unknown".
     */
    internal fun channelIdFromViewToken(token: String): Long? = runCatching {
        // URL-safe alphabet folded to the standard one; java.util.Base64's basic decoder
        // accepts a missing `=` padding.
        val normalized = token.replace('-', '+').replace('_', '/')
        val json = String(java.util.Base64.getDecoder().decode(normalized), Charsets.UTF_8)
        val c = ((Json.parseToJsonElement(json) as? JsonObject)?.get("c") as? JsonPrimitive)
            ?.takeUnless { it.isString }
            ?.longOrNull
        c?.takeIf { it < 0 && it != Long.MIN_VALUE }?.let { -it }
    }.getOrNull()

    private fun parseChannelInfo(doc: Document, fetched: String): WebChannelInfo? {
        // Real markup: `<div class="tgme_channel_info_header_title"><span dir="auto">…</span></div>`
        val titleSpan = doc.selectFirst(".tgme_channel_info_header_title span")
            ?: doc.selectFirst(".tgme_channel_info_header_title")
            ?: return null
        // Don't fail the whole parse on an empty title — a freshly-renamed channel
        // briefly serves an empty `<span dir="auto">` until its CDN propagates,
        // and previously that flipped the channel to ParseFailure for hours
        // (sticky status, no posts visible). Fall back to the URL handle which is
        // always present on a valid /s/ page; it reads as "@username" in the UI
        // until the next sweep picks up the real title.
        val title = titleSpan.text().trim().ifEmpty { "@$fetched" }

        val description = doc.selectFirst(".tgme_channel_info_description")?.text().orEmpty()

        // Avatar markup: `<i class="tgme_page_photo_image bgcolor2"><img src="…"></i>`.
        // The `<i>` carries the class (and the bg fallback color when no IMG loads); the
        // actual photo URL is on the nested IMG. Earlier we matched `img.tgme_page_photo_image`
        // which never hits because the class is on the `<i>`, not the `<img>`. Fixed selector
        // descends into the nested IMG.
        val avatarUrl = avatarUrl(doc.selectFirst(".tgme_page_photo_image"))

        // Counters: each `.tgme_channel_info_counter` has a `.counter_value` and
        // `.counter_type`. The subscriber/member count is always the FIRST counter —
        // verified across 8 real snapshots (durov, telegram, nexta_live, disgustingmen,
        // meduzalive, varlamov_news, bbbreaking, tginfouk), with the trailing counters
        // (photos, videos, files, links) following in a stable order regardless of
        // channel locale. Reading by position avoids a brittle locale-keyword list.
        val subscribers = doc.selectFirst(".tgme_channel_info_counter .counter_value")
            ?.text()
            ?.ifBlank { null }
        val counters = parseCounters(doc)

        // Verified mark: `<i class="verified-icon">`. Telegram occasionally adds a
        // separate Premium/Fragment-username variant under different classes — match
        // any `.verified-icon` descendant.
        val isVerified = doc.selectFirst(".tgme_channel_info_header .verified-icon") != null

        // `username` is the handle the page was fetched for, lowercased by [parse] — not
        // the header's. `channel.username` is a case-sensitive PK keyed on the lowercased
        // subscription: a display-cased header ("@Durov") would upsert a second row for the
        // same channel, and an alias fetch's header (the primary username) a row nobody
        // follows — its posts hanging off the wrong one either way.
        return WebChannelInfo(
            username = fetched,
            title = title,
            description = description,
            avatarUrl = avatarUrl,
            subscribers = subscribers,
            isVerified = isVerified,
            counters = counters,
        )
    }

    /**
     * The media counters after the subscriber count. Unlike the subscriber count they can't
     * be read by position: Telegram leaves out a zero counter (a channel without files has no
     * "files" one), so the trailing counters shift. They are matched by their type label,
     * which every snapshot serves in English; a page that ever comes back with localised
     * labels simply yields no counters rather than mislabelled ones.
     */
    private fun parseCounters(doc: Document): WebChannelCounters {
        val byType = doc.select(".tgme_channel_info_counter").mapNotNull { counter ->
            val value = counter.selectFirst(".counter_value")?.text()?.trim()?.ifEmpty { null }
            val type = counter.selectFirst(".counter_type")?.text()?.trim()?.lowercase()
            if (value == null || type == null) null else type.removeSuffix("s") to value
        }.toMap()
        return WebChannelCounters(
            photos = byType["photo"],
            videos = byType["video"],
            files = byType["file"],
            links = byType["link"],
        )
    }

    // The pagination "load more" placeholder is itself wrapped in
    // `.tgme_widget_message_wrap.tgme_widget_message_centered` — exclude it so we
    // don't surface it as a post with no data.
    private fun findPostWrappers(doc: Document) = doc.select(
        ".tgme_widget_message_wrap:not(:has(.tgme_widget_message_centered))"
    )

    private fun parsePosts(doc: Document, own: Set<String>, fetched: String): List<WebPost> {
        val wrappers = findPostWrappers(doc)
        if (wrappers.isEmpty()) return emptyList()
        return wrappers.mapNotNull { wrapper ->
            runCatching { parseSinglePost(wrapper, own, fetched) }.getOrNull()
        }
    }

    private fun parseSinglePost(wrapper: Element, own: Set<String>, fetched: String): WebPost? {
        val msg = wrapper.selectFirst(".tgme_widget_message[data-post]") ?: return null
        // "X pinned «…»" and the like: channel bookkeeping, not a post. The feed has no
        // service-row rendering in guest mode, so it would show as a bare, textless card.
        if (msg.hasClass("service_message")) return null
        val dataPost = msg.attr("data-post").ifBlank { return null }
        val seq = dataPost.substringAfterLast('/').toLongOrNull() ?: return null
        // `data-post` carries the channel's display casing ("Durov/123") — and, on an
        // alias fetch, its primary handle. The id's channel part doubles as the
        // post → channel FK, so the page's own posts take the fetched handle (see [parse]).
        val postId = postKey(dataPost.substringBeforeLast('/'), seq, own, fetched)

        val publishedAt = msg.selectFirst(".tgme_widget_message_date time")
            ?.attr("datetime")
            .orEmpty()

        // Inner HTML preserves <b>/<i>/<a>/<tg-spoiler>/<tg-emoji> spans — UI layer
        // interprets them via RichText. We deliberately don't strip to text(): formatting
        // matters for the user experience.
        //
        // Two markup quirks complicate picking the right text element:
        //   1. t.me/s/ wraps post text in a DOUBLE `.tgme_widget_message_text` —
        //      an outer wrapper plus an inner content div with the same class.
        //      Picking the outer one with `selectFirst` would leak the wrapper's
        //      block semantics into our walker as a phantom newline.
        //   2. The class `tgme_widget_message_text` is ALSO worn by the reply
        //      preview inside `<a class="tgme_widget_message_reply">` (with the
        //      additional `js-message_reply_text` modifier), and that reply block
        //      typically appears BEFORE the actual message body in DOM order. A
        //      naïve "first match" picks the reply, leaving the real post text
        //      ungreated.
        // The fix: select all `.tgme_widget_message_text` that are NOT inside a
        // `.tgme_widget_message_reply` and are NOT outer wrappers, then take the
        // first surviving element. Falls back to the original selectFirst (with
        // the same `:not(.js-message_reply_text)` guard) for older single-wrapper
        // layouts. The earlier raw `.tgme_widget_message_text` fallback was
        // dropped — it would re-introduce the reply-text bug it was supposed to
        // fix, since reply blocks share that exact class.
        val textHtml = messageTextHtml(msg)

        val media = parseMedia(msg)
        val webPreview = parseWebPreview(msg)
        val forwardedFrom = parseForward(msg)
        val views = msg.selectFirst(".tgme_widget_message_views")?.text()?.ifBlank { null }
        val reactions = parseReactions(msg)

        return WebPost(
            id = postId,
            seq = seq,
            publishedAt = publishedAt,
            textHtml = textHtml,
            media = media.toPersistentList(),
            webPreview = webPreview,
            forwardedFrom = forwardedFrom,
            views = views,
            reactions = reactions.toPersistentList(),
            extras = parseExtras(msg),
        )
    }

    /**
     * Inner HTML of a message's own text — the innermost `.tgme_widget_message_text`
     * outside any reply header (see the two markup quirks above). Shared with
     * [WebDiscussionParser]: the discussion widget wraps comments in the same markup family.
     */
    internal fun messageTextHtml(msg: Element): String = (msg
        .select(".tgme_widget_message_text:not(.js-message_reply_text)")
        .filterNot { it.parents().any { p -> p.hasClass("tgme_widget_message_reply") } }
        .firstOrNull { candidate ->
            // Prefer the innermost: a candidate that itself has no nested
            // `.tgme_widget_message_text` descendant.
            candidate.selectFirst(".tgme_widget_message_text") == null
        }
        ?: msg.selectFirst(".tgme_widget_message_text:not(.js-message_reply_text)"))
        ?.html().orEmpty()

    private fun parseExtras(msg: Element): WebPostExtras {
        // Footer: `<span class="tgme_widget_message_meta"><span class="…_from_author">
        // Name</span>,&nbsp;edited &nbsp;<a class="…_date">`. "edited" is a bare text
        // node, in English whatever the Accept-Language — read from the meta's OWN
        // text so a signature that happens to say "edited" doesn't count.
        val meta = msg.selectFirst(".tgme_widget_message_meta")
        val signature = meta?.selectFirst(".tgme_widget_message_from_author")
            ?.text()?.trim()?.ifEmpty { null }
        val edited = meta?.ownText()?.contains("edited", ignoreCase = true) == true
        // Reply header: author in `.tgme_widget_message_author_name`, excerpt in the
        // `.js-message_reply_text` twin of the body's text class, optional media thumb.
        val reply = msg.selectFirst("a.tgme_widget_message_reply[href]")?.let { el ->
            val link = el.attr("href")
            if (!isSafeHttpsUrl(link)) return@let null
            WebReply(
                link = link,
                authorName = el.selectFirst(".tgme_widget_message_author_name")?.text()?.trim().orEmpty(),
                excerpt = el.selectFirst(".tgme_widget_message_text")?.let(WebTextRenderer::previewTextOf)?.trim().orEmpty(),
                thumbUrl = el.selectFirst(".tgme_widget_message_reply_thumb")
                    ?.attr("style")?.let(::extractCssBackgroundUrl),
            )
        }
        return WebPostExtras(
            authorSignature = signature,
            isEdited = edited,
            reply = reply,
            nameColorId = explicitNameColorId(msg),
        )
    }

    /**
     * The colour id a message's peer picked, from the `user-color-<id>` class t.me prints on
     * the `.tgme_widget_message` element (the page's CSS styles the author name by it). A
     * peer without a colour of its own gets no such class. Shared with the discussion
     * widget, which uses the same markup.
     */
    internal fun explicitNameColorId(msg: Element): Int? =
        msg.classNames().firstNotNullOfOrNull { cls ->
            cls.removePrefix(USER_COLOR_CLASS_PREFIX).takeIf { it != cls }?.toIntOrNull()?.takeIf { it >= 0 }
        }

    /**
     * The index (0–6) of the letter tile t.me draws for a message's peer: the
     * `bgcolor<index>` class on `.tgme_widget_message_user_photo`. It is Telegram's default,
     * peer id mod 7 — every channel sample's `bgcolor` equals its real id mod 7.
     */
    internal fun photoColorIndex(msg: Element): Int? =
        msg.selectFirst(".tgme_widget_message_user_photo")?.classNames()?.firstNotNullOfOrNull { cls ->
            cls.removePrefix(BG_COLOR_CLASS_PREFIX).takeIf { it != cls }?.toIntOrNull()?.takeIf { it in 0..6 }
        }

    internal fun parseMedia(msg: Element): List<WebMedia> {
        val out = mutableListOf<WebMedia>()

        // Photos and videos in ONE pass, in DOM order — an album can interleave them
        // (photo, video, photo, …) and collecting each kind separately reordered it.
        //
        // Photo: `<a class="tgme_widget_message_photo_wrap …" style="width:Wpx;
        // background-image:url('…');padding-top:H%">`; album posts hold several inside
        // `.tgme_widget_message_grouped_layer`.
        //
        // Video: `<a class="tgme_widget_message_video_player …">` holding the poster
        // (`<i class="tgme_widget_message_video_thumb">`, a CSS background), the
        // `.tgme_widget_message_video_wrap` with the `<video src>`, and the duration
        // (`<time class="message_video_duration">` — NOT in the `tgme_widget_`
        // namespace). Each is read from inside its own player, so nothing is paired by
        // index. Round videos and GIFs share the wrapper with a marker class on the player.
        val handledWraps = HashSet<Element>()
        msg.select("a.tgme_widget_message_photo_wrap, a.tgme_widget_message_video_player").forEach { el ->
            if (el.hasClass("tgme_widget_message_photo_wrap")) {
                val url = extractCssBackgroundUrl(el.attr("style")) ?: return@forEach
                out += WebMedia(
                    kind = WebMedia.Kind.Photo,
                    url = url,
                    // A standalone photo keeps its `padding-top` on the inner
                    // `.tgme_widget_message_photo` spacer, not on the anchor itself.
                    aspectRatio = parsePaddingAspect(el)
                        ?: parsePaddingAspect(el.selectFirst(".tgme_widget_message_photo"))
                        ?: parseDataRatio(el),
                    durationSec = null,
                    thumbnailUrl = null,
                )
            } else {
                val wrap = el.selectFirst(".tgme_widget_message_video_wrap")
                if (wrap != null) handledWraps.add(wrap)
                parseVideo(player = el, wrap = wrap)?.let { out += it }
            }
        }
        // A video wrap outside any player anchor (older single-video layout).
        msg.select(".tgme_widget_message_video_wrap").forEach { wrap ->
            if (wrap !in handledWraps) parseVideo(player = null, wrap = wrap)?.let { out += it }
        }

        // Round video messages have their own player, outside the `video_player` anchor:
        // `<div class="tgme_widget_message_roundvideo_player">` holding the poster
        // (`<i class="tgme_widget_message_roundvideo_thumb">`, a CSS background), the
        // `<video class="tgme_widget_message_roundvideo" src>` and the duration
        // (`<time class="tgme_widget_message_roundvideo_duration">`). The sibling
        // `.message_media_not_supported_wrap` is only the page's fallback for browsers
        // without video — it does NOT mean the clip is missing. Without this pass every
        // round video fell through to the "view it in Telegram" placeholder.
        msg.select(".tgme_widget_message_roundvideo_player").forEach { player ->
            val src = safeSrc(player.selectFirst("video")) ?: return@forEach
            out += WebMedia(
                kind = WebMedia.Kind.RoundVideo,
                url = src,
                aspectRatio = 1f,
                durationSec = player.selectFirst(".tgme_widget_message_roundvideo_duration")
                    ?.text()
                    ?.let(::parseDurationToSeconds),
                thumbnailUrl = player.selectFirst(".tgme_widget_message_roundvideo_thumb")
                    ?.attr("style")
                    ?.let(::extractCssBackgroundUrl),
            )
        }

        // Voice notes. On a real page `.tgme_widget_message_voice` IS the `<audio>` element, and
        // the duration (`<time class="tgme_widget_message_voice_duration">`) stands next to it
        // inside the surrounding `.tgme_widget_message_voice_player`, so it is looked up there.
        msg.select(".tgme_widget_message_voice").forEach { voice ->
            val src = safeSrc(voice.selectFirst("audio")) ?: safeSrc(voice, "data-src")
                ?: return@forEach
            out += WebMedia(
                kind = WebMedia.Kind.Voice,
                url = src,
                aspectRatio = null,
                durationSec = (voice.closest(".tgme_widget_message_voice_player") ?: voice)
                    .selectFirst(".message_voice_duration, .tgme_widget_message_voice_duration")
                    ?.text()
                    ?.let(::parseDurationToSeconds),
                thumbnailUrl = null,
            )
        }

        // Documents and audio files: `<a class="tgme_widget_message_document_wrap"
        // href="https://t.me/<channel>/<id>">` around an icon and a
        // `.tgme_widget_message_document` block with `_document_title` / `_document_extra`
        // (file name + size, or track title + performer). The link is the post itself —
        // the anonymous client can't download the file — so what is worth keeping is the
        // name, which the feed shows next to the document badge.
        msg.select("a.tgme_widget_message_document_wrap").forEach { doc ->
            val href = doc.attr("href")
            if (href.isBlank()) return@forEach
            val title = doc.selectFirst(".tgme_widget_message_document_title")?.text()?.trim().orEmpty()
            val extra = doc.selectFirst(".tgme_widget_message_document_extra")?.text()?.trim().orEmpty()
            out += WebMedia(
                kind = WebMedia.Kind.Document,
                url = href,
                aspectRatio = null,
                durationSec = null,
                thumbnailUrl = null,
                title = listOf(title, extra).filter { it.isNotEmpty() }.joinToString(" — ").ifEmpty { null },
            )
        }

        // Static sticker thumbnails. t.me/s/ never serves the animated payload
        // (TGS/WebM) for stickers, only a WEBP fallback.
        msg.select(".tgme_widget_message_sticker").forEach { sticker ->
            val src = safeSrc(sticker.selectFirst("img"))
                ?: extractCssBackgroundUrl(sticker.attr("style"))
                ?: return@forEach
            out += WebMedia(
                kind = WebMedia.Kind.Sticker,
                url = src,
                aspectRatio = null,
                durationSec = null,
                thumbnailUrl = null,
            )
        }

        return out
    }

    private fun parseVideo(player: Element?, wrap: Element?): WebMedia? {
        val rawSrc = safeSrc(wrap?.selectFirst("video"))
        val thumb = player?.selectFirst(".tgme_widget_message_video_thumb")
            ?.attr("style")
            ?.let(::extractCssBackgroundUrl)
        val aspect = parsePaddingAspect(wrap) ?: player?.let(::parseDataRatio)
        val duration = player?.selectFirst(".message_video_duration")
            ?.text()
            ?.let(::parseDurationToSeconds)
        if (rawSrc == null) {
            // "Media is too big" posts: t.me/s/ omits the `<video src>` element
            // entirely, leaving only the poster + a "VIEW IN TELEGRAM" link
            // inside `.message_media_not_supported_wrap`. The class
            // `not_supported` on the player anchor is the marker. We still want
            // these posts visible in the feed (otherwise they look empty —
            // "пост лише з реакціями"), but emitting them as Photo would lie
            // about the post's nature: the user gets a play badge / open-in-
            // Telegram cue only if we keep the Video kind. We use an empty
            // `url` as the sentinel for "unplayable" — the adapter / UI layer
            // routes a tap on this directly to the Telegram client instead of
            // opening the in-app gallery (which would spin on the empty URL).
            if (player?.hasClass("not_supported") != true || thumb == null) return null
            return WebMedia(
                kind = WebMedia.Kind.Video,
                url = "", // sentinel for unplayable
                aspectRatio = aspect,
                durationSec = duration,
                thumbnailUrl = thumb,
            )
        }
        val isRound = player?.classNames()?.any { it.contains("round", ignoreCase = true) } == true
        // A GIF (Telegram's silent MP4 animation) carries no marker class on the player:
        // t.me/s/ gives its `<video>` `autoplay loop muted` and leaves out the play button
        // and the duration, where a real video has neither attribute. Checked against the
        // live site (December 2026). The `gif` class is kept for older pages.
        val isGif = wrap?.selectFirst("video")?.hasAttr("loop") == true ||
            player?.classNames()?.any { it.equals("gif", ignoreCase = true) } == true
        return WebMedia(
            kind = when {
                isRound -> WebMedia.Kind.RoundVideo
                isGif -> WebMedia.Kind.Gif
                else -> WebMedia.Kind.Video
            },
            url = rawSrc,
            aspectRatio = aspect,
            durationSec = duration,
            thumbnailUrl = thumb,
        )
    }

    internal fun parseWebPreview(msg: Element): WebPreview? {
        val preview = msg.selectFirst(".tgme_widget_message_link_preview") ?: return null
        // The wrapper itself is sometimes `<a>` (single link) and sometimes `<div>`
        // containing nested links. Try both shapes.
        val url = preview.attr("href").ifBlank {
            preview.selectFirst("a")?.attr("href").orEmpty()
        }
        if (url.isBlank()) return null
        val siteName = preview.selectFirst(".link_preview_site_name")?.text()?.ifBlank { null }
        val title = preview.selectFirst(".link_preview_title")?.text()?.ifBlank { null }
        val description = preview.selectFirst(".link_preview_description")?.text()?.ifBlank { null }
        // t.me serves three preview-image shapes:
        //   • `.link_preview_image`        — full-width hero (most common, e.g. news)
        //   • `.link_preview_video_thumb`  — video thumbnail with play overlay
        //   • `.link_preview_right_image`  — small inline image floated right, for
        //                                    pages whose og:image is too short to
        //                                    fill the card (favicon-shaped sites).
        // Earlier we only matched the first two — `.link_preview_right_image`
        // posts surfaced a card with no image at all. Match all three before
        // falling through to a raw `<img>` lookup (some clients embed images
        // directly without the CSS-background class trick).
        val image = preview.selectFirst(
            ".link_preview_image, .link_preview_video_thumb, .link_preview_right_image",
        )
            ?.attr("style")
            ?.let(::extractCssBackgroundUrl)
            ?: preview.selectFirst("img")?.attr("src")?.ifBlank { null }?.takeIf(::isSafeHttpsUrl)
        return WebPreview(
            url = url,
            siteName = siteName,
            title = title,
            description = description,
            imageUrl = image,
        )
    }

    /**
     * The forward header of the single-post embed page (`t.me/<channel>/<seq>?embed=1`),
     * or null when the page shows no post [seq] or that post is not a forward. Matched on
     * the `data-post` seq alone: the page prints the channel's primary handle, which differs
     * from the fetched one for a channel followed through a secondary username. Used by
     * [WebForwardResolver] for the forwards the `t.me/s/` list prints without a source: the
     * embed page names them.
     */
    fun parseEmbedForward(html: String, seq: Long): WebForwardSource? {
        val doc = Jsoup.parse(html)
        val msg = doc.select(".tgme_widget_message[data-post]")
            .firstOrNull { it.attr("data-post").substringAfterLast('/') == seq.toString() }
            ?: return null
        return parseForward(msg)
    }

    private fun parseForward(msg: Element): WebForwardSource? {
        // `.tgme_widget_message_forwarded_from` holds the source as
        // `.tgme_widget_message_forwarded_from_name`: an `<a href>` for a public
        // channel, or a `<span>` when the source has no public link (a private channel
        // or a hidden user, named in an inner `<span dir="auto">`). An optional
        // `_forwarded_from_author` carries the signature.
        //
        // The inner span is EMPTY on many forwards from public channels too: measured
        // 2026-12 on suspilnenews, spravdi, nexta_live, meduzalive and
        // PravdaGerashchenko, every such list-page forward (8 of 8) named its source
        // with a link on that post's embed page. The list page alone can't tell them
        // apart from a source that has no name, so the empty form is kept as a
        // forward ([WebForwardSource.isUnnamed]) and named later from the embed page
        // ([WebForwardResolver]) — never dropped.
        val nameEl = msg.selectFirst(".tgme_widget_message_forwarded_from_name") ?: return null
        val author = msg.selectFirst(".tgme_widget_message_forwarded_from_author")
            ?.text()?.trim()?.ifEmpty { null }
        return WebForwardSource(
            channelName = nameEl.text().trim(),
            channelLink = if (nameEl.tagName() == "a") nameEl.attr("href") else "",
            author = author,
        )
    }

    /**
     * Parse the reactions row. Real markup falls into three shapes (ranked by
     * prevalence across our 8 fixture channels):
     *
     *   1. Unicode reaction (~75 % of all reactions surveyed):
     *      `<span class="tgme_reaction"><i class="emoji" style="…"><b>🔥</b></i>N</span>`
     *      The glyph lives in the `<b>` text node — that's our primary source.
     *
     *   2. Custom-emoji reaction (~20 %, concentrated on durov-style large channels):
     *      `<span class="tgme_reaction"><tg-emoji emoji-id="X"></tg-emoji>N</span>`
     *      The static page only carries the id; Telegram paints the glyph at runtime
     *      via JS. We expose the id so the UI can resolve it via TDLib once the user
     *      signs in. For anon mode it falls back to a neutral chip.
     *
     *   3. Paid stars (~5 %):
     *      `<span class="tgme_reaction tgme_reaction_paid"><i class="icon-telegram-stars"/>N</span>`
     *      Marked by the `tgme_reaction_paid` class; the glyph is rendered as an icon
     *      we substitute with a "⭐" string.
     *
     * The count is the trailing text node of the `<span>` in all three shapes — no
     * dedicated count element exists.
     */
    internal fun parseReactions(msg: Element): List<WebReaction> {
        val container = msg.selectFirst(".tgme_widget_message_reactions") ?: return emptyList()
        return container.select("span.tgme_reaction").map { span ->
            val isPaid = span.hasClass("tgme_reaction_paid")
            val tgEmoji = span.selectFirst("tg-emoji")
            val emojiId = tgEmoji?.attr("emoji-id")?.ifBlank { null }

            // Glyph resolution: try the unicode `<b>` fallback first (most common),
            // then any plain text inside <tg-emoji> (some legacy layouts), then the
            // paid-star sentinel. Anything that ends up blank means we have only the
            // emoji-id — UI handles that case explicitly.
            val unicodeGlyph = span.selectFirst("i.emoji b")?.text()
                ?: tgEmoji?.selectFirst("b")?.text()
            val glyph = unicodeGlyph?.takeIf { it.isNotBlank() }
                ?: tgEmoji?.ownText()?.takeIf { it.isNotBlank() }
                ?: if (isPaid) PAID_REACTION_GLYPH else ""

            // Count is whatever text remains in the span after the emoji element —
            // a direct text-node join, ignoring text inside child elements (the glyph
            // would otherwise concatenate into the count for unicode reactions).
            val count = span.textNodes()
                .joinToString("") { it.text() }
                .trim()
            WebReaction(
                glyph = glyph,
                emojiId = emojiId,
                count = count,
                isPaid = isPaid,
            )
        }
    }

    internal fun extractCssBackgroundUrl(style: String): String? {
        if (style.isBlank()) return null
        val match = BACKGROUND_URL_REGEX.find(style) ?: return null
        val raw = match.groupValues.drop(1).firstOrNull { it.isNotBlank() } ?: return null
        return raw.takeIf(::isSafeHttpsUrl)
    }

    /**
     * SSRF / loader-abuse hedge for any URL we extract from t.me HTML and hand off
     * to Coil / OkHttp. Today we trust Telegram's rendering — it has only ever
     * emitted `https://` CDN URLs in the wild. But Coil happily honours `file://`,
     * `http://` (cleartext, including LAN), `data:`, `javascript:` etc. at load
     * time, so a single compromised template (or upstream layout regression that
     * leaks an attacker-controlled `style="background-image: url(file:///…)"`)
     * would let our app reach for arbitrary local files or speak cleartext to an
     * attacker's HTTP server. Five lines of protocol-allowlist neutralise that
     * entire class of attack without restricting hosts (web previews legitimately
     * embed og:image from arbitrary HTTPS sites).
     *
     * Internal so the other guest-mode URL sources (e.g. [WebCustomEmojiResolver]'s
     * `t.me/i/emoji` JSON) apply the same gate before a URL reaches a loader.
     *
     * The host must also be a public DNS name: these loads happen without a tap, so a
     * page that named `https://192.168.1.1/…`, `https://[::1]/…`, `https://localhost/…`,
     * `https://printer.local/…` or `https://host:8443/…` would have the reader's phone
     * probe their own network (and leak that it is reading the channel) the moment the
     * post scrolled into view. Real CDN and og:image hosts are dotted names on the
     * default port.
     */
    internal fun isSafeHttpsUrl(url: String): Boolean {
        if (!url.startsWith("https://", ignoreCase = true)) return false
        // Nothing that isn't a URL character: whitespace and control characters are
        // stripped or re-read by WHATWG-style parsers (OkHttp included), and `\` is read
        // as `/`, so either could make the loader see another host than this check does.
        if (url.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return false
        // A real host, with no `user@` part: these URLs are loaded automatically (Coil,
        // ExoPlayer), so anything that isn't a plain https resource is dropped at the
        // door. Deliberately NOT a host allowlist — Telegram's CDN hosts change, and a
        // stale list would silently blank every image.
        val authority = url.substring("https://".length).substringBefore('/')
            .substringBefore('?').substringBefore('#')
        return authority.isNotEmpty() && '@' !in authority && isPublicHostName(authority)
    }

    /**
     * Whether [authority] (no userinfo) is a plain public DNS name on the default port.
     * Rejects, by shape alone (no DNS lookup):
     *  - any `:` — an explicit port, and every IPv6 literal (`[::1]`);
     *  - `%` — OkHttp percent-decodes a host, so `127%2E0%2E0%2E1` would become an IP;
     *  - anything but ASCII letters, digits, `-` and `.` — IDNA maps full-width digits
     *    and dots to ASCII ones, so a non-ASCII host could also land on an IP literal;
     *  - a single-label name (`localhost`, `router`, a bare decimal `2130706433`);
     *  - a last label that is a number — the WHATWG "ends in a number" rule that makes
     *    `127.0.0.1`, `127.1` or `0x7f.1` an IPv4 address; real TLDs are never numeric;
     *  - `*.localhost` and mDNS `*.local` names.
     */
    internal fun isPublicHostName(authority: String): Boolean {
        val host = authority.lowercase().removeSuffix(".")
        if (host.isEmpty() || host.length > MAX_HOST_LENGTH) return false
        if (host.any { !(it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '.') }) return false
        val labels = host.split('.')
        if (labels.size < 2 || labels.any { it.isEmpty() }) return false
        val last = labels.last()
        val numericTld = last.all { it in '0'..'9' } ||
            (last.startsWith("0x") && last.drop(2).all { it in '0'..'9' || it in 'a'..'f' })
        if (numericTld) return false
        return last != "localhost" && last != "local"
    }

    /**
     * The picture in an avatar [holder]: its `<img>`, or for an animated profile photo — which
     * t.me prints as a `<video>` with no `<img>` — the still frame in `poster`.
     */
    internal fun avatarUrl(holder: Element?): String? =
        safeSrc(holder?.selectFirst("img")) ?: safeSrc(holder?.selectFirst("video"), attr = "poster")

    /** `src` of an auto-loaded resource, or null when blank or not a plain https URL. */
    internal fun safeSrc(el: Element?, attr: String = "src"): String? =
        el?.attr(attr)?.trim()?.ifEmpty { null }?.takeIf(::isSafeHttpsUrl)

    /**
     * Telegram preview lays out media with `padding-top:<ratio>%` inside the wrapper
     * to reserve aspect-ratio-correct space before the asset loads. We extract that to
     * size our Compose placeholders identically — without it, posts visibly jump as
     * media materializes.
     */
    private fun parsePaddingAspect(el: Element?): Float? {
        val style = el?.attr("style")?.ifBlank { null } ?: return null
        val match = PADDING_PCT_REGEX.find(style) ?: return null
        val percent = match.groupValues[2].toFloatOrNull() ?: return null
        if (percent <= 0f) return null
        return 100f / percent
    }

    /**
     * Album items also carry `data-ratio` (width/height) on the `_video_player` /
     * `_photo_wrap` element. Used as a fallback when there's no inline padding-top.
     */
    private fun parseDataRatio(el: Element): Float? {
        val raw = el.attr("data-ratio").ifBlank { return null }
        return raw.toFloatOrNull()
    }

    private fun parseDurationToSeconds(text: String): Int? {
        // Format is "M:SS" or "H:MM:SS". Robust to unexpected inputs.
        val parts = text.trim().split(":").mapNotNull { it.toIntOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> null
        }
    }

    /** One group per CSS form: `'…'`, `"…"` (either may hold parentheses) and unquoted. */
    private val BACKGROUND_URL_REGEX =
        Regex("""background-image\s*:\s*url\(\s*(?:'([^']+)'|"([^"]+)"|([^'")]+?))\s*\)""")

    /** A `data-view` token: base64 (either alphabet), no `;` or whitespace. */
    private val VIEW_TOKEN_REGEX = Regex("""[A-Za-z0-9+/_=-]{1,512}""")

    private val PADDING_PCT_REGEX =
        Regex("""padding-(top|bottom)\s*:\s*([\d.]+)%""")

    /** Visible fallback for paid-stars reactions when the static markup omits a glyph. */
    /** Longest DNS name (RFC 1035): 253 characters without the root dot. */
    private const val MAX_HOST_LENGTH = 253

    private const val PAID_REACTION_GLYPH = "⭐"

    /** `user-color-<id>`: the name colour a message's peer picked (see [explicitNameColorId]). */
    private const val USER_COLOR_CLASS_PREFIX = "user-color-"

    /** `bgcolor<index>`: the colour of t.me's letter tile for a peer (see [photoColorIndex]). */
    private const val BG_COLOR_CLASS_PREFIX = "bgcolor"
}
