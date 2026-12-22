package dev.lyo.hortay.data.web

import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.serialization.Serializable

/**
 * Output of [TmePageParser]. Everything reachable from a single t.me/s/<username> page
 * fetch lives here. Web-mode UI binds against this directly until Phase 2 introduces
 * a [dev.lyo.hortay.data.TimelinePost] adapter — at that point `WebPost` becomes a
 * private intermediate.
 *
 * Why a separate model from [dev.lyo.hortay.data.TimelinePost]: t.me/s/ exposes a
 * strict subset of TdApi.Message — no formatted-text entities (only HTML spans), no
 * sender beyond the owning channel, no message thread ids, no album ids (album items
 * are inlined as siblings on the page). Forcing a TDLib-shaped object here would
 * require fake values for missing fields (silent data loss when we map back) or leak
 * nullables across the entire timeline graph.
 *
 * What we deliberately don't model (because t.me/s/ doesn't surface it):
 *   - Discussion-thread comment counts. The preview page never includes them; only
 *     the per-message embed widget (t.me/<u>/<id>?embed=1) does, and fetching that
 *     for every visible post defeats the scaling argument that conditional GET buys
 *     us. The comments themselves are fetched per post, only when it is opened —
 *     see [WebDiscussionClient].
 *   - Custom-emoji renderings inside reactions. Telegram only embeds the emoji-id
 *     in the static HTML and renders the glyph via JS at runtime — we expose the id
 *     so the UI can either display a generic chip or look it up via TDLib once the
 *     user signs in.
 *
 * `@Immutable` end-to-end so a future direct Compose binding (TimelineScreen rendering
 * web posts) keeps skippability.
 */
@Immutable
data class WebChannelPage(
    val channel: WebChannelInfo,
    val posts: ImmutableList<WebPost>,
    /**
     * Cursor for older posts. Pass to [WebTelegramClient.fetchChannelPage] as `before`
     * to paginate backwards. `null` means we reached the channel's first message.
     */
    val olderCursor: String?,
    /**
     * The page's own "load more" link (`data-before`), or null when it has none: nothing
     * older is left. What a search page is paged by — [olderCursor] is set on every page
     * with a post on it, the last one included.
     */
    val moreBefore: Long? = null,
    /**
     * Seq of every post the page LISTS (service rows excluded), whether or not it could
     * be parsed. A page is a contiguous slice of the channel, so a stored post whose seq
     * falls inside this range but is not in the list was deleted, and on the channel's
     * newest page fresh from the server so was one above it — see
     * `WebRepository.ingestPage`. Empty when the caller built the page by hand.
     */
    val listedSeqs: ImmutableList<Long> = persistentListOf(),
    /**
     * The channel's real Telegram id (positive; TDLib chat id is `-100<id>`), read from
     * the page's first `data-view` token. Null when the page carries none. Survives a
     * username change, unlike the handle — stored as `channel.channel_id`.
     */
    val channelId: Long? = null,
    /**
     * Post id (`<channel>/<seq>`, as [WebPost.id]) → that post's `data-view` token, for
     * [WebViewReporter]. Deliberately NOT on [WebPost] and never stored: the token
     * changes on every fetch, so carrying it in the post would defeat the ingest
     * fingerprint guard and rewrite every row on every sweep.
     */
    val viewTokens: ImmutableMap<String, String> = persistentMapOf(),
)

@Immutable
data class WebChannelInfo(
    val username: String,
    val title: String,
    val description: String,
    /** Absolute https:// URL to the channel's avatar. `null` for channels without one. */
    val avatarUrl: String?,
    /**
     * Subscriber count formatted exactly as Telegram itself renders it ("2.5M",
     * "12 345"). We surface the raw string instead of a parsed number because t.me/s/
     * formats it according to the request's Accept-Language and we don't want to
     * re-localize on the client.
     */
    val subscribers: String?,
    val isVerified: Boolean,
    /** The page's media counters (photos, videos, files, links); see [WebChannelCounters]. */
    val counters: WebChannelCounters = WebChannelCounters.None,
)

/**
 * The counters a `t.me/s/` page shows under the channel's subscriber count, each as
 * Telegram formats it ("18.1K", "93") — kept as text for the same reason as
 * [WebChannelInfo.subscribers]. Null = the page showed no such counter: Telegram omits a
 * zero one (no files → no "files" counter), so position never identifies a counter, only
 * its type label does.
 */
@Immutable
@Serializable
data class WebChannelCounters(
    val photos: String? = null,
    val videos: String? = null,
    val files: String? = null,
    val links: String? = null,
) {
    val isEmpty: Boolean get() = photos == null && videos == null && files == null && links == null

    companion object {
        val None = WebChannelCounters()
    }
}

/**
 * One channel post. [id] is unique within a channel; pair with [WebChannelInfo.username]
 * for global uniqueness. We use a string id (not Long) because t.me/s/ post URLs are
 * "<username>/<seq>" — we never see TDLib's chatId/messageId pair.
 */
@Immutable
data class WebPost(
    /** "<username>/<seq>" — same shape as t.me/s/'s `data-post` attribute. */
    val id: String,
    /** Sequence number within the channel. Monotonically increasing per post. */
    val seq: Long,
    /** ISO-8601 timestamp from `<time datetime="...">`. Parser leaves higher-level parsing to UI. */
    val publishedAt: String,
    /**
     * Inner HTML of `.tgme_widget_message_text`. Spans (`<b>`, `<i>`, `<a>`,
     * `<tg-spoiler>`, `<tg-emoji>`) are preserved as inline tags — UI runs them
     * through [dev.lyo.hortay.ui.text.RichText] (Phase 2). Empty for media-only posts.
     */
    val textHtml: String,
    val media: ImmutableList<WebMedia>,
    val webPreview: WebPreview?,
    /**
     * Forwarded-from header. null when post is original. Web preview only exposes the
     * source channel name + link (much sparser than TDLib's full forward chain).
     */
    val forwardedFrom: WebForwardSource?,
    /**
     * View count as rendered by t.me/s/ ("1.5K", "12K"). null for posts younger than
     * Telegram's view-aggregation window (~10 minutes). String, not int — same locale
     * rationale as [WebChannelInfo.subscribers].
     */
    val views: String?,
    /**
     * Reactions in Telegram's display order. Empty when the post has none or the
     * channel disabled them. Tap on any reaction surfaces the sign-in bottom sheet
     * for anon users (UI layer).
     */
    val reactions: ImmutableList<WebReaction>,
    /** Signature, "edited" mark and reply header — see [WebPostExtras]. */
    val extras: WebPostExtras = WebPostExtras(),
)

/**
 * The parts of a post that have no column of their own (stored as one JSON object in
 * `post.extras_json`). All defaults mean "the page said nothing", so an old row with a
 * NULL column decodes to the same value as a plain post.
 */
@Immutable
@Serializable
data class WebPostExtras(
    /** `.tgme_widget_message_from_author` — who of the channel's admins signed the post. */
    val authorSignature: String? = null,
    /** The footer says "edited". The page gives no edit time. */
    val isEdited: Boolean = false,
    val reply: WebReply? = null,
    /**
     * The channel's own name-colour id, when the page marks the post with
     * `user-color-<id>` — only channels that picked a colour get the class; the rest keep
     * Telegram's default, which comes from the channel id instead (see
     * `WebPostAdapter.guestChannelNameColor`).
     */
    val nameColorId: Int? = null,
) {
    val isEmpty: Boolean get() = authorSignature == null && !isEdited && reply == null && nameColorId == null
}

/** The reply header above a post: `<a class="tgme_widget_message_reply" href>`. */
@Immutable
@Serializable
data class WebReply(
    /** `https://t.me/<channel>/<id>` of the post replied to. */
    val link: String,
    val authorName: String,
    /** Plain-text excerpt as the page prints it (already ellipsized by Telegram). */
    val excerpt: String,
    /** Thumbnail of the parent's media, when it has one. Rotating CDN URL. */
    val thumbUrl: String? = null,
)

@Immutable
@Serializable
data class WebMedia(
    val kind: Kind,
    /** CDN URL extracted from the page. Photos use background-image inline style. */
    val url: String,
    /** Aspect ratio (width / height) when the page provided enough info to compute it. */
    val aspectRatio: Float?,
    /** Duration in seconds for [Kind.Video] / [Kind.Voice] / [Kind.RoundVideo]; null otherwise. */
    val durationSec: Int?,
    /** Poster/thumbnail URL for video kinds. null for photos. */
    val thumbnailUrl: String?,
    /** Human-readable name of a [Kind.Document] (file name / track, plus size / performer). */
    val title: String? = null,
) {
    enum class Kind {
        Photo,
        Video,
        /** Round video message ("кружок"). t.me/s/ renders it inline as a circular video. */
        RoundVideo,
        /** Voice note. t.me/s/ shows a waveform but we treat it as opaque audio. */
        Voice,
        /** Generic file/document. */
        Document,
        /** Static sticker thumbnail. The animated TGS/WebM payload isn't on t.me/s/. */
        Sticker,
        /** GIF. t.me/s/ inlines as MP4. */
        Gif,
    }
}

@Immutable
@Serializable
data class WebPreview(
    val url: String,
    val siteName: String?,
    val title: String?,
    val description: String?,
    val imageUrl: String?,
)

@Immutable
@Serializable
data class WebForwardSource(
    val channelName: String,
    /**
     * `https://t.me/<channel>(/<msg>)?` link from the forwarded-from header. Empty when
     * the source is private or hidden — the page then names it without a link, or not
     * at all ([channelName] is empty too).
     */
    val channelLink: String,
    /** Author signature shown in brackets after the source, when the page has one. */
    val author: String? = null,
) {
    /**
     * The list page printed this forward without a source: no name, no link. Often a
     * public channel the `t.me/s/` page simply didn't name — see [WebForwardResolver].
     */
    val isUnnamed: Boolean get() = channelName.isBlank() && channelLink.isBlank()
}

/**
 * One reaction bucket. The static HTML page exposes only what JS needs to bootstrap;
 * the actual rendered glyph is sometimes empty in the static markup (Telegram fetches
 * it client-side from emoji-id). We surface what we have and let the UI decide how to
 * render — see field docs.
 */
@Immutable
@Serializable
data class WebReaction(
    /**
     * The visible glyph if the page embedded one (most often a unicode emoji baked
     * into a `<b>` fallback inside `<tg-emoji>`). Empty when the page only carried
     * the [emojiId] for client-side rendering.
     */
    val glyph: String,
    /**
     * Telegram custom-emoji id when the reaction is a custom emoji. UI can resolve
     * it via TDLib once the user signs in; for anon mode we display [glyph] or fall
     * back to a neutral chip.
     */
    val emojiId: String?,
    /** Localized count string as t.me/s/ rendered it ("44.2K", "12"). */
    val count: String,
    /** True for paid-stars reactions ("⭐") which t.me/s/ marks with `tgme_reaction_paid`. */
    val isPaid: Boolean,
)
