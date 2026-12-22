package dev.lyo.hortay.data

import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import dev.lyo.hortay.R
import org.drinkless.tdlib.TdApi

/**
 * Async layer over [MessageContentMapper] that resolves real channel handles, forward
 * author names, reply preview authors, and discussion-comment sender info.
 *
 * Single mapper per session: PostsRepository (channel feed) and CommentsRepository
 * (discussion threads) share an instance — the resolver methods here drive author /
 * handle / verification badges for both surfaces, so they share the same TDLib path.
 *
 * Users, supergroups and chats come from [registry] — a mirror fed by `updateUser` /
 * `updateSupergroup` (chats by `PostsRepository`), so mapping a post costs no TDLib round-trip once the update
 * stream has announced its author / channel. It is NOT an LRU of RPC answers: an
 * earlier `LinkedHashMap` LRU filled from `GetUser` went stale on every rename /
 * avatar change; the registry is refreshed by the same updates TDLib itself applies.
 * Without a registry (tests, previews) every lookup is the offline `GetUser` /
 * `GetSupergroup` / `GetChat` RPC ("This is an offline method if the current user is not a bot").
 */
class MessageMapper(
    private val td: TdSender,
    private val res: StringResolver,
    private val registry: ChatRegistry? = null,
) {

    private val defaultUserName: String get() = res.getString(R.string.user_default_name)
    private val defaultChannelName: String get() = res.getString(R.string.channel_default_name)

    /**
     * Map a channel feed post.
     *
     * **Sender resolution**: TDLib distinguishes three cases via [TdApi.Message.senderId]:
     *   1. `MessageSenderChat(chatId == chat.id)` — the channel itself posts. Standard path:
     *      sender = channel name + handle + photo, `channelContext = null`.
     *   2. `MessageSenderUser(userId)` — TDLib's "personal-author" channel mode: an admin
     *      explicitly posted under their own identity. Sender = user's display name +
     *      `@username` + avatar. The channel attribution is preserved in [channelContext]
     *      so the reader still sees "in &lt;ChannelName&gt;".
     *   3. `MessageSenderChat(chatId != chat.id)` — rare: an admin posting on behalf of a
     *      different chat (e.g., posting as one of the admin's other channels). Treated the
     *      same as case 2 so the foreign chat's identity is shown, with the host channel
     *      preserved in [channelContext].
     *
     * This is NOT the same as `authorSignature` — that field is a free-text caption set on
     * channel-as-sender posts ("Олег Петренко" appears as "ChannelName · Олег Петренко" in
     * the header). Personal-author mode replaces the WHOLE identity row, including avatar.
     *
     * @param networkReplies whether a reply preview whose target TDLib did not attach may
     *   fetch it with the networked, flood-gated `GetMessage`. `true` only on explicit
     *   on-demand paths (opening a channel, paging, a jump). Cold-start ingest, live
     *   ingest, the snapshot restore, background refreshes, Saved hydration and result
     *   lists (in-channel search, recommended and searched posts) pass `false`:
     *   the target is read with `GetMessageLocally`, which never waits on the network or the
     *   FLOOD_WAIT gate, and a target missing locally renders the preview without it.
     *   Even with `true` the target is read locally first; only a miss goes to `GetMessage`.
     * @param replyBudget caps the networked reads of [networkReplies] across one mapped page
     *   (null = uncapped, one post). A history page of 100 replies otherwise sent up to 100
     *   sequential, gated `GetMessage` calls — each a server round trip for a parent outside
     *   TDLib's store — before the page could be folded. Past the budget a missed target
     *   degrades like the offline path.
     */
    suspend fun toChannelPost(
        message: TdApi.Message,
        chat: TdApi.Chat,
        networkReplies: Boolean = true,
        replyBudget: ReplyNetworkBudget? = null,
    ): TimelinePost {
        val sender = message.senderId
        val isChannelAsSender = sender is TdApi.MessageSenderChat && sender.chatId == chat.id
        val channelHandle = resolveChannelHandle(chat)
        val channelThumb = chat.photo?.minithumbnail?.data
        val channelFileId = chat.photo?.small?.id

        val displayName: String
        val displayHandle: String?
        val displayThumb: ByteArray?
        val displayFileId: Int?
        val displayNameColor: PeerNameColor?
        val channelContext: ChannelContext?

        if (isChannelAsSender) {
            displayName = chat.title.orEmpty()
            displayHandle = channelHandle
            displayThumb = channelThumb
            displayFileId = channelFileId
            displayNameColor = PeerNameColor.of(chat)
            channelContext = null
        } else {
            val resolved = resolveSender(sender)
            displayName = resolved.name
            displayHandle = resolved.handle
            displayThumb = resolved.avatarThumb
            displayFileId = resolved.avatarFileId
            // The header names the author (personal-author post) or the foreign chat it was
            // sent as, so it wears THAT peer's colour, not the host channel's.
            displayNameColor = resolved.nameColor
            channelContext = ChannelContext(
                name = chat.title.orEmpty(),
                handle = channelHandle,
                avatarThumb = channelThumb,
                avatarFileId = channelFileId,
            )
        }

        // A bot's private version for this reader replaces the content, keyboard and save
        // protection; the published side stays on the post (see [EphemeralContent]).
        val visible = EphemeralContent.visibleOf(message, res)
        return TimelinePost(
            id = message.id,
            chatId = message.chatId,
            mediaAlbumId = message.mediaAlbumId,
            senderName = displayName,
            senderHandle = displayHandle,
            avatarThumb = displayThumb,
            avatarFileId = displayFileId,
            content = visible.content,
            views = message.interactionInfo?.viewCount ?: 0,
            forwardCount = message.interactionInfo?.forwardCount ?: 0,
            date = message.date.toLong() * 1000L,
            editDate = message.editDate.toLong() * 1000L,
            forwardOrigin = message.forwardInfo?.origin?.let { mapForwardOrigin(it) },
            // authorSignature is the custom-title channel admins set on channel-as-sender
            // posts ("ChannelName · CustomTitle"). It's noise for personal-author mode —
            // the actual admin's name is already in senderName, and TDLib sometimes echoes
            // the same name into authorSignature, producing "Author · Author" duplicates.
            authorSignature = if (isChannelAsSender) {
                message.authorSignature.takeUnless { it.isNullOrBlank() }
            } else null,
            reply = mapReply(message.replyTo, message.chatId, networkReplies, replyBudget),
            reactions = MessageContentMapper.mapReactions(message.interactionInfo?.reactions),
            commentCount = message.interactionInfo?.replyInfo?.replyCount,
            recentRepliers = mapRecentRepliers(message.interactionInfo?.replyInfo),
            // Filled in by PostFilterStrategy.mergeAlbumMembers — per-message mapping has
            // no idea which siblings exist yet.
            albumMessageIds = emptyList(),
            parentId = null,
            isPinned = message.isPinned,
            verification = resolveChannelVerification(chat),
            channelContext = channelContext,
            // Personal-author posts: surface the human's user id so the avatar/name
            // taps route into the user-profile sheet instead of the channel sheet.
            // Channel-as-sender posts leave this null — the chat header is the right
            // affordance there.
            senderUserId = (sender as? TdApi.MessageSenderUser)?.userId,
            // Foreign-chat-as-sender (case 3): admin posted on behalf of one of their
            // OTHER channels. Header surfaces that foreign chat; tap routes into it
            // through [safelyOpenChannel] (same kind-gate the deep-link dispatcher uses).
            // Skip the trivial case where the chat sender IS the host channel — that's
            // case 1 and the avatar/name already point at the host, no separate target.
            senderChatId = (sender as? TdApi.MessageSenderChat)
                ?.chatId
                ?.takeUnless { it == chat.id },
            // Per-chat report eligibility from TDLib (TdApi.Chat.canBeReported).
            // Cheaper than [TdApi.GetMessageProperties] per post — TDLib already
            // populated this field on the Chat object via chat updates, and
            // for the long-press action sheet's "Report" row gate, chat-level
            // truth is sufficient. Telegram-Android uses the same gate on its
            // own post overflow menu.
            canReportChat = chat.canBeReported,
            factCheck = message.factCheck?.text?.text?.takeIf { it.isNotBlank() },
            canSummarize = !message.summaryLanguageCode.isNullOrEmpty(),
            protectedContent = visible.protectedContent,
            inlineKeyboard = visible.inlineKeyboard,
            nameColor = displayNameColor,
            ephemeralOriginal = visible.original,
        )
    }

    /**
     * Map a discussion-thread comment: sender info comes from [TdApi.Message.senderId]
     * (a user, or a chat posting on behalf of a channel). Channel-specific fields
     * (views, commentCount, authorSignature) are zero/null because they don't apply to
     * conversation messages. [TimelinePost.channelContext] is also intentionally left
     * null — comments already live inside a thread surface, so the "in &lt;Channel&gt;"
     * subtitle would be redundant noise stacked on top of the thread header.
     *
     * Reply previews still flow through [mapReply] — comment replies that quote another
     * comment in the same thread render with author + excerpt, identical to feed posts.
     * [networkReplies] / [replyBudget] bound the reads that leave the device, as in
     * [toChannelPost].
     */
    suspend fun toThreadComment(
        message: TdApi.Message,
        networkReplies: Boolean = true,
        replyBudget: ReplyNetworkBudget? = null,
    ): TimelinePost {
        val sender = resolveSender(message.senderId)
        val parent = (message.replyTo as? TdApi.MessageReplyToMessage)?.messageId
        val visible = EphemeralContent.visibleOf(message, res)
        return TimelinePost(
            id = message.id,
            chatId = message.chatId,
            mediaAlbumId = message.mediaAlbumId,
            senderName = sender.name,
            senderHandle = sender.handle,
            avatarThumb = sender.avatarThumb,
            avatarFileId = sender.avatarFileId,
            content = visible.content,
            views = 0,
            date = message.date.toLong() * 1000L,
            editDate = message.editDate.toLong() * 1000L,
            forwardOrigin = message.forwardInfo?.origin?.let { mapForwardOrigin(it) },
            authorSignature = null,
            reply = mapReply(message.replyTo, message.chatId, networkReplies, replyBudget),
            reactions = withReactionFaces(MessageContentMapper.mapReactions(message.interactionInfo?.reactions)),
            commentCount = null,
            albumMessageIds = emptyList(),
            parentId = parent,
            senderUserId = (message.senderId as? TdApi.MessageSenderUser)?.userId,
            // Comment authored on behalf of a channel (rare anonymous-admin case where
            // the admin replies "as the channel" inside the linked discussion group).
            // The thread's hosting chat IS the discussion supergroup, so there is no
            // host/foreign discriminator here — every chat-sender id is "foreign" to
            // the human reader and worth a tap target. Null for human commenters.
            senderChatId = (message.senderId as? TdApi.MessageSenderChat)?.chatId,
            isSenderPremium = sender.isPremium,
            senderEmojiStatusId = sender.emojiStatusId,
            protectedContent = visible.protectedContent,
            inlineKeyboard = visible.inlineKeyboard,
            // The author's Telegram colour (user, or the chat it wrote as), from the same
            // offline lookup that resolved the name — no extra request.
            nameColor = sender.nameColor,
            ephemeralOriginal = visible.original,
        )
    }

    /**
     * Resolves the faces of a comment's reaction senders, only for buckets that can show them
     * ([showsSenderFaces]: at most [MAX_REACTION_FACES] senders, all listed). Same local lookups
     * as the comment authors and [mapRecentRepliers] — `GetUser` / `GetChat` are answered from
     * TDLib's local cache, which keeps recent senders available — so no network per chip.
     */
    private suspend fun withReactionFaces(reactions: Reactions): Reactions {
        fun eligible(item: ReactionItem) =
            item.count in 1..MAX_REACTION_FACES && item.recentSenders.size == item.count
        if (reactions.items.none(::eligible)) return reactions
        return reactions.copy(
            items = reactions.items.map { item ->
                if (!eligible(item)) {
                    item
                } else {
                    item.copy(
                        recentSenders = item.recentSenders
                            .map { it.copy(face = faceOf(it.ref)) }
                            .toImmutableList(),
                    )
                }
            },
        )
    }

    /** Name + photo of a reaction sender (or a reactor-list row), from the local cache. */
    suspend fun faceOf(ref: SenderRef): ReplierAvatar {
        val resolved = when (ref) {
            is SenderRef.User -> fetchUser(ref.userId)
            is SenderRef.Chat -> fetchChat(ref.chatId)
        }
        return ReplierAvatar(
            name = resolved.name,
            thumb = resolved.avatarThumb,
            fileId = resolved.avatarFileId,
            nameColor = resolved.nameColor,
        )
    }

    suspend fun resolveSender(senderId: TdApi.MessageSender): ResolvedSender = when (senderId) {
        is TdApi.MessageSenderUser -> fetchUser(senderId.userId)
        is TdApi.MessageSenderChat -> fetchChat(senderId.chatId)
        else -> ResolvedSender("—", null, null, null)
    }

    /**
     * No-op kept on the type surface because [AppGraph] still calls it from its
     * logout handler. The mapper holds no session-scoped state of its own — every
     * resolver round-trips to TDLib, which clears its own User / Chat / Supergroup
     * caches on logout. Leaving this here as `{}` is cheaper than threading a
     * conditional through `AppGraph` for a hot path that runs at most once per
     * session.
     */
    fun clear() {
        // Intentionally empty — see KDoc.
    }

    private suspend fun supergroupOf(chat: TdApi.Chat): TdApi.Supergroup? {
        val supergroupId = (chat.type as? TdApi.ChatTypeSupergroup)?.supergroupId ?: return null
        return if (registry != null) {
            registry.supergroup(supergroupId)
        } else {
            suspendRunCatching { td.send(TdApi.GetSupergroup(supergroupId)) }.getOrNull()
        }
    }

    private suspend fun resolveChannelHandle(chat: TdApi.Chat): String? =
        supergroupOf(chat)?.usernames?.activeUsernames?.firstOrNull()?.let { "@$it" }

    private suspend fun resolveChannelVerification(chat: TdApi.Chat): SenderVerification? =
        supergroupOf(chat)?.verificationStatus?.toMark()

    private suspend fun fetchUser(userId: Long): ResolvedSender {
        val u = (
            if (registry != null) registry.user(userId)
            else suspendRunCatching { td.send(TdApi.GetUser(userId)) }.getOrNull()
            ) ?: return ResolvedSender(
                defaultUserName, null, null, null,
                nameColor = PeerNameColor.defaultForUserId(userId),
            )
        val username = u.usernames?.activeUsernames?.firstOrNull()
        val name = listOfNotNull(
            u.firstName?.takeUnless { it.isBlank() },
            u.lastName?.takeUnless { it.isBlank() },
        ).joinToString(" ").ifBlank {
            username?.let { "@$it" } ?: defaultUserName
        }
        return ResolvedSender(
            name = name,
            handle = username?.let { "@$it" },
            avatarThumb = u.profilePhoto?.minithumbnail?.data,
            avatarFileId = u.profilePhoto?.small?.id,
            isPremium = u.isPremium,
            emojiStatusId = resolveEmojiStatusId(u.emojiStatus),
            nameColor = PeerNameColor.of(u),
        )
    }

    private suspend fun fetchChat(chatId: Long): ResolvedSender {
        val c = if (registry != null) {
            registry.chat(chatId)
        } else {
            suspendRunCatching { td.send(TdApi.GetChat(chatId)) }.getOrNull()
        } ?: return ResolvedSender(
            defaultChannelName, null, null, null,
            nameColor = PeerNameColor.defaultForChatId(chatId),
        )
        return ResolvedSender(
            name = c.title.orEmpty().ifBlank { defaultChannelName },
            handle = resolveChannelHandle(c),
            avatarThumb = c.photo?.minithumbnail?.data,
            avatarFileId = c.photo?.small?.id,
            nameColor = PeerNameColor.of(c),
        )
    }

    /**
     * The faces of a post's latest commenters. TDLib ships the ids with the message and
     * keeps name + photo of those users/chats available even when they are otherwise
     * inaccessible (td_api.tl `messageReplyInfo.recent_replier_ids`), so this is local
     * lookups only — no thread fetch per post.
     */
    private suspend fun mapRecentRepliers(info: TdApi.MessageReplyInfo?): ImmutableList<ReplierAvatar> {
        val ids = info?.recentReplierIds
        if (ids.isNullOrEmpty() || info.replyCount <= 0) return persistentListOf()
        return ids.take(MAX_RECENT_REPLIERS).map { id ->
            val resolved = resolveSender(id)
            ReplierAvatar(
                name = resolved.name,
                thumb = resolved.avatarThumb,
                fileId = resolved.avatarFileId,
                nameColor = resolved.nameColor,
            )
        }.toImmutableList()
    }

    private suspend fun mapForwardOrigin(origin: TdApi.MessageOrigin): ForwardOrigin = when (origin) {
        is TdApi.MessageOriginUser -> {
            val resolved = fetchUser(origin.senderUserId)
            ForwardOrigin.User(
                userName = resolved.name,
                userId = origin.senderUserId,
                avatar = ChannelAvatarRef(thumb = resolved.avatarThumb, fileId = resolved.avatarFileId),
                nameColor = resolved.nameColor,
            )
        }
        is TdApi.MessageOriginChat -> {
            val resolved = fetchChat(origin.senderChatId)
            ForwardOrigin.Chat(
                chatName = resolved.name,
                authorSignature = origin.authorSignature?.takeUnless { it.isNullOrBlank() },
                sourceChatId = origin.senderChatId,
                sourceHandle = resolved.handle,
                avatar = ChannelAvatarRef(thumb = resolved.avatarThumb, fileId = resolved.avatarFileId),
                nameColor = resolved.nameColor,
            )
        }
        is TdApi.MessageOriginHiddenUser -> ForwardOrigin.HiddenUser(origin.senderName.orEmpty())
        is TdApi.MessageOriginChannel -> {
            val resolved = fetchChat(origin.chatId)
            ForwardOrigin.Channel(
                channelName = resolved.name,
                authorSignature = origin.authorSignature?.takeUnless { it.isNullOrBlank() },
                sourceChatId = origin.chatId,
                sourceHandle = resolved.handle,
                sourceMessageId = origin.messageId.takeIf { it != 0L },
                avatar = ChannelAvatarRef(thumb = resolved.avatarThumb, fileId = resolved.avatarFileId),
                nameColor = resolved.nameColor,
            )
        }
        else -> ForwardOrigin.HiddenUser("")
    }

    private suspend fun mapReply(
        replyTo: TdApi.MessageReplyTo?,
        chatId: Long,
        network: Boolean,
        budget: ReplyNetworkBudget? = null,
    ): ReplyPreview? {
        val reply = replyTo as? TdApi.MessageReplyToMessage ?: return null
        // Normalise TDLib's "unknown chat" sentinel at the mapping boundary so every
        // downstream consumer (feed grouping, channel/comments quote-tap navigation,
        // album-anchor threading) reads a usable chat id without per-site fallbacks.
        // Per [TdApi.MessageReplyToMessage.chat_id] docstring:
        //   "The identifier of the chat to which the message belongs; may be 0 if
        //    the replied message is in unknown chat."
        // And Aliaksei Levin on tdlib/td#2855: `InputMessageReplyToMessage.chat_id = 0`
        // is the canonical "same chat as the SendMessage target" signal on the
        // INPUT side, and clients that pass it through unchanged surface
        // round-tripped `messageReplyToMessage { chat_id = 0, message_id = 0 }` on
        // the OUTPUT side. The "truly unknown chat" case (TDLib has no record of
        // the replied chat) sets BOTH fields to 0, in which case there's no
        // useful navigation target — we still surface the quote card (author /
        // excerpt / thumb travel via the embedded snapshot) but the
        // `replyToChatId/replyToMessageId` pair stays zero and consumer
        // navigation taps land on a "link not found" snackbar, the right
        // behaviour for that branch.
        // Bias for the ambiguous middle case (`chat_id = 0` with
        // `message_id != 0`): treat it as "same chat as the host post" — that's
        // the dominant client-bug shape per tdlib/td#2855 and matches
        // Telegram-Android's own quote-card behaviour.
        val effectiveReplyChatId = if (reply.chatId != 0L) reply.chatId
        else if (reply.messageId != 0L) chatId
        else 0L

        // Round-trip policy:
        //   • TDLib gave us a non-null content snapshot → we have everything we need
        //     (kind, thumb, caption text); skip GetMessage and resolve the author from
        //     the chat. Fast path; covers most public channel posts.
        //   • Snapshot is null → fall back to a message read to get content + author. This
        //     is the path where TDLib doesn't preload reply content (most channel-side
        //     reply-to-channel-post pathways). Always `GetMessageLocally` first, which
        //     never leaves the device or waits on the FLOOD_WAIT gate; only on a miss, with
        //     [network] and while [budget] allows, `GetMessage`, which goes to the server
        //     through the gate. A failed read (not cached, budget spent, error) degrades to
        //     the snapshot-less preview below: the parent chat's name as the author and the
        //     kind label as the excerpt.
        val needsFetch = reply.content == null && effectiveReplyChatId != 0L && reply.messageId != 0L
        val refMsg = if (needsFetch) {
            suspendRunCatching { td.send(TdApi.GetMessageLocally(effectiveReplyChatId, reply.messageId)) }
                .getOrNull()
                ?: if (network && (budget == null || budget.tryTake())) {
                    suspendRunCatching { td.send(TdApi.GetMessage(effectiveReplyChatId, reply.messageId)) }.getOrNull()
                } else {
                    null
                }
        } else null
        val parentChat = if (effectiveReplyChatId != 0L) fetchChat(effectiveReplyChatId) else null
        val refSender = refMsg?.let { resolveSender(it.senderId) }
        val author = refSender?.name ?: parentChat?.name.orEmpty()
        // The colour of the peer the preview names: the replied message's sender when it was
        // read, else the parent chat (a channel replying to its own post). Both come from the
        // lookups above — the offline registry — never from a request of their own.
        val authorNameColor = refSender?.nameColor ?: parentChat?.nameColor
        val otherChannelAvatar = parentChat
            ?.takeIf { effectiveReplyChatId != chatId }
            ?.let { ChannelAvatarRef(thumb = it.avatarThumb, fileId = it.avatarFileId) }
        val effectiveContent: TdApi.MessageContent? = refMsg?.content ?: reply.content
        val (thumb, kind) = extractReplyMedia(effectiveContent)
        val fallback = extractTextOrCaption(effectiveContent)

        // Excerpt priority:
        //   1. Explicit user-selected quote (Telegram's quote-text feature).
        //   2. The parent's own text or caption (resolved via GetMessage above).
        //   3. Empty — the kind label takes over in the UI.
        val excerpt = reply.quote?.text?.maskedText().orEmpty().ifBlank { fallback }
        val date = replyDate(reply, effectiveReplyChatId, refMsg, readAttempted = needsFetch)

        return ReplyPreview(
            authorName = author,
            excerpt = excerpt,
            // Only a quote the sender picked by hand. TDLib also attaches automatic quotes
            // (`textQuote.is_manual = false`), and treating those as quotes surfaced a quote
            // card on plain replies to the channel post in comments.
            isQuote = reply.quote?.isManual == true,
            replyToChatId = effectiveReplyChatId,
            replyToMessageId = reply.messageId,
            mediaThumb = thumb,
            mediaKind = kind,
            otherChannelAvatar = otherChannelAvatar,
            nameColor = authorNameColor,
            date = date,
        )
    }

    /**
     * Send date (unix seconds) of the replied message for [ReplyPreview.date]; 0 when unknown.
     *
     * Free sources first: a cross-chat reply carries `origin_send_date` (td_api.tl: set when
     * the message came from another chat), and the snapshot-less branch of [mapReply] has
     * already tried to read the message. Only a reply whose content TDLib attached is left —
     * that one is read with `GetMessageLocally`, which never leaves the device and bypasses
     * the FLOOD_WAIT gate. Never a networked read: mapping runs on ingest and must not fan
     * out (ARCHITECTURE.md → cold-start contract).
     */
    private suspend fun replyDate(
        reply: TdApi.MessageReplyToMessage,
        replyChatId: Long,
        alreadyRead: TdApi.Message?,
        readAttempted: Boolean,
    ): Int {
        if (reply.originSendDate > 0) return reply.originSendDate
        if (alreadyRead != null) return alreadyRead.date
        // The read above already failed (not cached, error): a second local read can't do better.
        if (readAttempted || replyChatId == 0L || reply.messageId == 0L) return 0
        return suspendRunCatching { td.send(TdApi.GetMessageLocally(replyChatId, reply.messageId)) }
            .getOrNull()?.date ?: 0
    }

    /** Pinned-bar preview of [message]: its text or caption plus a media thumbnail. */
    fun toPinnedPreview(message: TdApi.Message): PinnedPreview {
        val (thumb, kind) = extractReplyMedia(message.content)
        return PinnedPreview(
            messageId = message.id,
            excerpt = extractTextOrCaption(message.content),
            mediaThumb = thumb,
            mediaKind = kind,
        )
    }

    /**
     * Coarse classification + thumbnail from a parent message's content. Stickers, video
     * notes, animations and documents all expose a `thumbnail` field; photos/videos expose
     * the largest size. Audio / voice / polls don't have stills, so the UI falls back to a
     * kind icon. When [content] is null entirely we degrade to None.
     */
    private fun extractReplyMedia(content: TdApi.MessageContent?): Pair<TdMedia?, ReplyMediaKind> = when (content) {
        // Reply previews paint at ~40 dp — Preview tier (≈`m`, 320 px) is the
        // smallest variant that still survives a 3x density without visible
        // pixelation. Pulling the inline / fullscreen variant would burn
        // 3-4× the bytes for a thumbnail the user reads as "icon".
        is TdApi.MessagePhoto -> content.photo.toMedia(PHOTO_TARGET_PREVIEW_PX) to ReplyMediaKind.Photo
        is TdApi.MessageVideo -> content.video.toThumbMedia() to ReplyMediaKind.Video
        is TdApi.MessageAnimation -> content.animation.toThumbMedia() to ReplyMediaKind.Animation
        is TdApi.MessageDocument -> (content.document.thumbnail?.toMedia()) to ReplyMediaKind.Document
        is TdApi.MessageAudio -> null to ReplyMediaKind.Audio
        is TdApi.MessageVoiceNote -> null to ReplyMediaKind.VoiceNote
        is TdApi.MessageVideoNote -> content.videoNote.thumbnail?.toMedia() to ReplyMediaKind.VideoNote
        is TdApi.MessageSticker -> content.sticker.thumbnail?.toMedia() to ReplyMediaKind.Sticker
        is TdApi.MessagePoll -> null to ReplyMediaKind.Poll
        // Paid-media posts (channel-monetisation feature): pull the first photo / video
        // thumb so the quote card still shows a preview. Kind=Photo is the visually
        // closest fit — quote cards don't have a "paid" affordance and the user knows
        // it's gated content from the original post anyway.
        is TdApi.MessagePaidMedia -> {
            val thumb = content.media.firstNotNullOfOrNull { piece ->
                when (piece) {
                    is TdApi.PaidMediaPhoto -> piece.photo.toMedia(PHOTO_TARGET_PREVIEW_PX)
                    is TdApi.PaidMediaVideo -> piece.video.toThumbMedia()
                    else -> null
                }
            }
            thumb to ReplyMediaKind.Photo
        }
        // Invoices have no thumbnail surface; "Document" is the closest icon we already
        // have. Avoids the empty-author-only-strip render the user complained about.
        is TdApi.MessageInvoice -> null to ReplyMediaKind.Document
        else -> null to ReplyMediaKind.None
    }

    /**
     * First useful line of text from a parent message — the message's own text, or its
     * caption when it's a media post. Used as the quote card's body when the user did NOT
     * pin an explicit quote selection. Whitespace-only text is treated as missing so the
     * UI's `ifBlank` fallback to a kind label kicks in cleanly. Spoilers are masked: the quote
     * card and the pinned bar draw plain text.
     */
    private fun extractTextOrCaption(content: TdApi.MessageContent?): String = when (content) {
        is TdApi.MessageText -> content.text.maskedText()
        is TdApi.MessagePhoto -> content.caption?.maskedText().orEmpty()
        is TdApi.MessageVideo -> content.caption?.maskedText().orEmpty()
        is TdApi.MessageAnimation -> content.caption?.maskedText().orEmpty()
        is TdApi.MessageDocument -> content.caption?.maskedText().orEmpty()
        is TdApi.MessageAudio -> content.caption?.maskedText().orEmpty()
        is TdApi.MessageVoiceNote -> content.caption?.maskedText().orEmpty()
        is TdApi.MessagePaidMedia -> content.caption?.maskedText().orEmpty()
        is TdApi.MessageInvoice -> content.productInfo?.title.orEmpty()
        else -> ""
    }.trim()

    data class ResolvedSender(
        val name: String,
        val handle: String?,
        val avatarThumb: ByteArray?,
        val avatarFileId: Int?,
        /**
         * Mirrors `TdApi.User.isPremium`. False for chat-sender messages and for
         * users we couldn't resolve (`GetUser` failed) — both are non-premium by
         * construction.
         */
        val isPremium: Boolean = false,
        /**
         * Custom-emoji id when the user picked an emoji as their Telegram status
         * (resolved via [dev.lyo.hortay.ui.components.resolveEmojiStatusId] so
         * expired statuses and unsupported gift-type statuses arrive as null).
         * Always null for chat senders — channels carry no per-user status.
         */
        val emojiStatusId: Long? = null,
        /**
         * The peer's Telegram name colour: from the resolved user / chat, or Telegram's
         * `peer id % 7` default when TDLib has no object for it. Null only for an unknown
         * sender kind.
         */
        val nameColor: PeerNameColor? = null,
    )
}

private fun TdApi.VerificationStatus.toMark(): SenderVerification? = when {
    isVerified -> SenderVerification.Verified
    isScam -> SenderVerification.Scam
    isFake -> SenderVerification.Fake
    else -> null
}

/** TDLib reports at most three; the cap also bounds the lookups per mapped post. */
private const val MAX_RECENT_REPLIERS = 3

/**
 * How many networked reply-target reads ([MessageMapper.toChannelPost] `replyBudget`) one
 * mapped page may still spend. Shared by the page's posts; safe to take from concurrently.
 */
class ReplyNetworkBudget(max: Int) {
    private val left = java.util.concurrent.atomic.AtomicInteger(max)

    /** True when a read was granted (and counted). */
    fun tryTake(): Boolean = left.getAndUpdate { if (it > 0) it - 1 else it } > 0
}

/** The text with its spoilers masked (see [maskSpoilers]). */
private fun TdApi.FormattedText.maskedText(): String = maskSpoilers(
    text.orEmpty(),
    entities.orEmpty().filter { it.type is TdApi.TextEntityTypeSpoiler }.map { it.offset until it.offset + it.length },
)
