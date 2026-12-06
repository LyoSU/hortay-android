package dev.lyo.hortay.data

import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/**
 * UI-facing message model — used for both channel feed posts AND discussion-thread comments.
 * The two are technically the same Telegram message kind with a small set of channel-only
 * extras (views, comment counters, channel handle); separating them into two data classes
 * meant duplicating mappers, caches and renderers. One model + a [parentId] flag covers both.
 *
 * Sender naming is deliberately generic ([senderName]/[senderHandle]) so the same field
 * carries either a channel title/`@username` or a discussion-comment author's name/handle.
 *
 * [@Immutable] is a Compose contract: although [avatarThumb] is a [ByteArray] (which Compose
 * normally infers as unstable, defeating skippable composition), the post is logically
 * immutable — every mutation flows through `copy()` and produces a fresh instance. The
 * annotation lets PostCard and downstream composables skip recomposition when their post
 * argument hasn't changed by reference, which matters in feeds that re-emit the list on
 * every UpdateMessageInteractionInfo.
 */
@Immutable
data class TimelinePost(
    val id: Long,
    val chatId: Long,
    /** Telegram media album id; 0 means standalone post (do not merge). */
    val mediaAlbumId: Long,
    /** Channel title for posts; user/chat display name for comments. */
    val senderName: String,
    /** `@handle` for channel posts; `@username` for comment authors who have one; null otherwise. */
    val senderHandle: String?,
    /** Inline JPEG (~40×40) — instant placeholder, no download. */
    val avatarThumb: ByteArray?,
    /** ProfilePhoto.small.id (160×160). Downloaded at [DownloadPriority.Avatar] — never blocks media. */
    val avatarFileId: Int?,
    /**
     * Optional remote URL rendered over the [TdAvatar] initial-letter fallback.
     * TDLib-mode posts leave this null and use [avatarFileId]; web (anonymous)
     * mode populates this with the CDN avatar URL parsed from t.me/s/ so the
     * same PostCard renders both modes identically.
     */
    val avatarUrl: String? = null,
    val content: PostContent,
    /** Channel post views. Always 0 for comments. */
    val views: Int,
    /** Channel post forward count. Always 0 for comments. */
    val forwardCount: Int = 0,
    val date: Long,
    /** Server-side edit timestamp; 0 if never edited. */
    val editDate: Long,
    val forwardOrigin: ForwardOrigin?,
    /** Author signature on a channel post (admin's name). Null for comments. */
    val authorSignature: String?,
    val reply: ReplyPreview?,
    val reactions: Reactions,
    /** Null when the channel has no linked discussion group; 0 when discussion is enabled but empty. Always null for comments. */
    val commentCount: Int?,
    /**
     * Up to three of the latest commenters, newest first, as Telegram reports them with the
     * post (`recent_replier_ids`) — drawn as a small face pile next to the comment count.
     * Resolved when the message is mapped; live count updates keep the faces they had, so
     * the pile can lag the count until the post is mapped again. Empty for comments, for
     * posts without a discussion group and in guest mode.
     */
    val recentRepliers: ImmutableList<ReplierAvatar> = persistentListOf(),
    /**
     * All message ids belonging to this album, in posting order. Empty for standalone
     * posts. Telegram attaches the discussion thread to a SINGLE album member (usually
     * the one with the caption); other members report `Message has no thread` from
     * [getMessageThread]. The comments screen probes [getMessageProperties] across this
     * list to find the carrier without guessing.
     */
    val albumMessageIds: List<Long>,
    /**
     * Parent comment id when this row is a discussion-thread reply. Null for top-level
     * comments AND for channel feed posts. Used by [CommentsRepository] to build the
     * threaded tree.
     */
    val parentId: Long? = null,
    /** Mirrors `TdApi.Message.isPinned` — surfaces a small pin badge on the card. */
    val isPinned: Boolean = false,
    /**
     * Whether the Telegram user can report this post's chat. Populated from
     * [TdApi.MessageProperties.canReportChat] when the message mapper resolves
     * message properties; defaults to false for comment replies and guest-mode posts
     * (guest mode delegates to the [dev.lyo.hortay.ui.report.GuestReportDelegator]
     * try-chain and never calls ReportChat directly).
     */
    val canReportChat: Boolean = false,
    /** Telegram verification mark (blue check / scam / fake). Null when none. */
    val verification: SenderVerification? = null,
    /**
     * Channel attribution surfaced as a secondary "in &lt;Channel&gt;" line under the
     * sender row. Populated only when the post's [senderName]/[avatar] has been swapped
     * to a personal author (admin posting under their own identity in the new TDLib
     * "personal-author" channel mode), so the reader still sees which channel the post
     * actually lives in. Null for the standard "channel-as-sender" path — that case
     * needs no secondary attribution.
     */
    val channelContext: ChannelContext? = null,
    /**
     * Author's TDLib user id when the message was sent by a human (channel posts in
     * "personal-author" mode + every discussion-thread comment). Null when the sender
     * is the channel/chat itself, and null in web mode (t.me/s/ exposes no author id).
     * Drives the avatar/name → [dev.lyo.hortay.ui.users.UserProfileSheet] tap surface.
     */
    val senderUserId: Long? = null,
    /**
     * Foreign chat id when the message was sent on behalf of another chat (TDLib's
     * `MessageSenderChat(chatId != hostChat.id)` — admin posting "as their other
     * channel" in the personal-author mode). The author header shows that foreign
     * chat's name/avatar; tapping it should drill into that channel rather than the
     * host. Null when sender is the host channel itself (case 1) or a human user
     * (case 2 — covered by [senderUserId]), and null in web mode.
     */
    val senderChatId: Long? = null,
    /**
     * Whether the displayed sender is a Telegram Premium user. Surfaced as a
     * small gold star next to the name in comment rows (same affordance as the
     * user-profile sheet). Always false for chat-as-sender posts (channels
     * carry no personal premium flag) and for web-mode rows (t.me/s/ exposes
     * no premium status).
     */
    val isSenderPremium: Boolean = false,
    /**
     * Custom-emoji id the sender chose as their Telegram emoji-status (renders
     * via [dev.lyo.hortay.ui.components.PremiumStatusBadge] in place of the
     * gold star). Pre-resolved through [resolveEmojiStatusId] so expired
     * statuses and unsupported gift-type statuses arrive as null.
     */
    val senderEmojiStatusId: Long? = null,
    /** True when TDLib reported this message as permanently deleted and archive is enabled. */
    val isDeleted: Boolean = false,
    /**
     * Number of content edits Hortay has captured for this post. Incremented on every
     * [TdApi.UpdateMessageContent] that hits a live feed row; used by [EditedChip] to
     * surface how many revisions exist.
     */
    val revisionCount: Int = 0,
    /**
     * Telegram's official fact-check note on this post (`Message.fact_check`), plain text.
     * Rendered as a plate under the body. Null when the post has none, and in web mode.
     */
    val factCheck: String? = null,
    /**
     * Telegram can summarize this post (`Message.summary_language_code` is non-empty) —
     * gates the "Summarize" action. Always false in web mode.
     */
    val canSummarize: Boolean = false,
    /**
     * The chat forbids saving, forwarding and copying this message's content
     * (`!Message.can_be_saved`, which TDLib derives from `Chat.has_protected_content` and
     * self-destruct state). Read from the message itself, so it costs no extra request.
     * Hides Save / Share file / Copy image in the fullscreen viewer and Copy text / Select
     * text in the post and comment menus, and drops the text excerpt from Share; sharing,
     * copying and opening the post's link stay available, as in Telegram's own clients.
     * Always false in guest mode (t.me/s/ exposes no such flag).
     */
    val protectedContent: Boolean = false,
    /**
     * The bot's inline keyboard under this post (`Message.reply_markup`), drawn between the
     * content and the action row. For an album it is whichever member carries it (Bot API
     * media groups take none at send time, but a later edit can add one). Kept current by
     * `updateMessageEdited`, which carries the new markup. Null when there is none, and in
     * guest mode.
     */
    val inlineKeyboard: InlineKeyboard? = null,
    /**
     * Telegram's colour for the name in this post's header: the channel's for a
     * channel-as-sender post, the foreign chat's for a post sent as another chat
     * ([senderChatId]), the author's for a personal-author post ([senderUserId]). Kept current
     * by `UpdateChatAccentColors`. A discussion comment carries its author's colour. In
     * guest mode it is read from the t.me page: the channel's explicit colour when the page
     * shows one, else Telegram's default for the channel's real id; null while that id is
     * unknown (see [PeerNameColor]).
     */
    val nameColor: PeerNameColor? = null,
    /**
     * Set while a bot shows this reader a private version of the post
     * (`Message.ephemeral_content`, usually after a tap on one of its inline buttons): then
     * [content], [inlineKeyboard] and [protectedContent] hold that private version, as
     * td_api.tl asks ("must be shown instead of the regular content"), and this holds what
     * the channel actually published. Null for every ordinary post.
     *
     * The private version is for this reader's eyes only and is not what the channel
     * published, so every consumer that stands for "the channel's post" reads
     * [publishedContent] / [publishedKeyboard] instead: Top stories, feed grouping and
     * "Also covered by", channel topics, the word and ad filters and the home-screen
     * widget. It is never an edit: no edited mark, no [revisionCount] bump, and the post
     * archive reads `TdApi.Message.content`, never this. See ARCHITECTURE.md → "Ephemeral
     * content".
     */
    val ephemeralOriginal: PublishedOriginal? = null,
) {
    /** A bot shows this reader a private version of the post (see [ephemeralOriginal]). */
    val isEphemeral: Boolean get() = ephemeralOriginal != null

    /** What the channel published, whatever this reader is shown (see [ephemeralOriginal]). */
    val publishedContent: PostContent get() = ephemeralOriginal?.content ?: content

    /** The channel's own inline keyboard, whatever this reader is shown. */
    val publishedKeyboard: InlineKeyboard?
        get() = if (ephemeralOriginal != null) ephemeralOriginal.inlineKeyboard else inlineKeyboard
}

/**
 * The published side of a post a bot replaced for this reader alone
 * ([TimelinePost.ephemeralOriginal]): kept on the post so the stories / grouping / filter
 * consumers read it and so reverting to it on `updateMessageEphemeralContent(null)` needs
 * no request.
 */
@Immutable
data class PublishedOriginal(
    val content: PostContent,
    val inlineKeyboard: InlineKeyboard?,
    val protectedContent: Boolean,
)

/**
 * Lightweight channel descriptor used for the "in &lt;Channel&gt;" subtitle when the post's
 * displayed sender is a person rather than the channel itself. We deliberately do NOT
 * reuse [TimelinePost] — the subtitle needs only enough to render an avatar pip + name +
 * tap-to-filter target, and TimelinePost would drag interaction data we have no use for.
 */
@Immutable
data class ChannelContext(
    val name: String,
    val handle: String?,
    val avatarThumb: ByteArray?,
    val avatarFileId: Int?,
)

/** One recent commenter of a post: just enough to draw a face (or an initial). */
@Immutable
data class ReplierAvatar(
    val name: String,
    val thumb: ByteArray?,
    val fileId: Int?,
    /** The person's Telegram colour, for the letter avatar when there is no photo. */
    val nameColor: PeerNameColor? = null,
)
