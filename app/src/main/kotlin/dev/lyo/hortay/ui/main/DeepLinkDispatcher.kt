@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.main

import android.content.res.Resources
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import dev.lyo.hortay.R
import dev.lyo.hortay.data.ChatInvitePreview
import dev.lyo.hortay.data.DeepLink
import dev.lyo.hortay.data.DeepLinkRouter
import dev.lyo.hortay.data.InviteLinkKind
import dev.lyo.hortay.data.LinkDialogState
import dev.lyo.hortay.data.PublicHandleKind
import dev.lyo.hortay.data.PublicHandleResult
import dev.lyo.hortay.data.TelegramLinkResolver
import dev.lyo.hortay.data.UserMessageBus

/**
 * TDLib encodes message ids as `serverPostId shl 20` internally (MTProto convention; see
 * tdlib/td#946). Deep-link variants carrying a server-side post number need this shift
 * before being handed to TimelineScreen's scroll-to-message dispatcher. [DeepLink.Message]
 * skips the shift because TDLib's own `GetMessageLinkInfo` returns the id already in
 * internal form.
 */
private const val SERVER_TO_TD_SHIFT = 20

/**
 * Hands a link Hortay can't land in-app (a public group, a bot start, a non-channel invite,
 * …) to [handler], opening [TelegramLinkResolver.fallbackOpenUrl] — a URL rebuilt from the
 * link's typed parts — never [DeepLink.originalUrl] as tapped. The original string of a
 * masked link can read as t.me to android.net.Uri and as another host to the browser
 * (`https://evil.example\@t.me/somegroup`), and these fallbacks open with no confirmation.
 *
 * @return false when there was nothing safe to open.
 */
private fun openFallback(handler: UriHandler, link: DeepLink): Boolean {
    val url = TelegramLinkResolver.fallbackOpenUrl(link) ?: return false
    runCatching { handler.openUri(url) }
    return true
}

internal fun unsupportedHandleMessageId(kind: PublicHandleKind): Int = when (kind) {
    PublicHandleKind.Group -> R.string.link_unsupported_group
    PublicHandleKind.Unknown -> R.string.link_unsupported_other
}

/**
 * Deep-link dispatcher. Resolved Telegram links arrive here typed; each maps to
 * (chatId, optional TDLib-shaped messageId) and a channel push. [DeepLink.Message]
 * already carries the TDLib-internal `messageId` (resolved server-side via
 * `GetMessageLinkInfo`); the public/private channel variants still carry a server-
 * side post number which we shift here before handing to TimelineScreen.
 *
 * Failure isolation: every link is dispatched inside a `runCatching` so one bad
 * input (TDLib throw on a malformed handle, transient FLOOD_WAIT inside
 * resolvePublicHandle, etc.) cannot kill the entire collector — without this
 * wrapper a single uncaught throw inside `collect { }` permanently silences every
 * future deep-link tap until the process restarts. `CancellationException` is
 * re-thrown so the LaunchedEffect can be cancelled cleanly when the scaffold
 * leaves composition.
 */
@Composable
internal fun DeepLinkDispatcher(
    router: DeepLinkRouter,
    userMessages: UserMessageBus,
    linkDialogs: LinkDialogState,
    resolvePublicHandle: suspend (String) -> PublicHandleResult,
    resolveChatKind: suspend (Long) -> PublicHandleResult,
    previewChatInvite: suspend (String) -> ChatInvitePreview?,
    onPushChannel: (chatId: Long, scrollTo: Long?) -> Unit,
    /** Open the in-app user-profile sheet for an `@handle` that resolves to a 1:1
     *  user / bot. Same surface as in-text `TextEntityTypeMentionName` taps — an
     *  `@username` mention shouldn't bounce out to the official Telegram client. */
    onOpenUser: (userId: Long) -> Unit,
    /** Open the cross-channel search prefilled with a tapped hashtag ([DeepLink.HashtagSearch.tag],
     *  leading `#` included). [channelHandle] is the scope the tap carried, if any. */
    onHashtagSearch: (tag: String, channelHandle: String?) -> Unit,
) {
    val platformUriHandler: UriHandler = LocalUriHandler.current
    val context = LocalContext.current
    val res: Resources = context.resources
    // Telegram URLs we can't open natively must not round-trip into Hortay's own tg:// /
    // t.me filters; see [openUriOutsideHortay]. With no foreign handler, say so.
    val systemUriHandler: UriHandler = remember(context, platformUriHandler, userMessages) {
        object : UriHandler {
            override fun openUri(uri: String) {
                if (!openUriOutsideHortay(context, platformUriHandler, uri)) {
                    userMessages.post(
                        context.resources.getString(R.string.link_unsupported_other),
                        UserMessageBus.Severity.Info,
                    )
                }
            }
        }
    }
    LaunchedEffect(router) {
        router.events.collect { link ->
            try {
                val targetChat: Long
                val tdMessageId: Long?
                when (link) {
                    is DeepLink.PublicChannel -> {
                        when (val resolved = resolvePublicHandle(link.handle)) {
                            is PublicHandleResult.Channel -> {
                                targetChat = resolved.chatId
                                tdMessageId = link.serverPostId?.let { it shl SERVER_TO_TD_SHIFT }
                            }
                            is PublicHandleResult.User -> {
                                // `@handle` resolves to a 1:1 user / bot — open the
                                // in-app profile sheet instead of punting to Telegram.
                                // Matches the `TextEntityTypeMentionName` flow so both
                                // mention shapes land on the same surface.
                                onOpenUser(resolved.userId)
                                return@collect
                            }
                            is PublicHandleResult.Unsupported -> {
                                userMessages.post(
                                    res.getString(unsupportedHandleMessageId(resolved.kind)),
                                    UserMessageBus.Severity.Info,
                                )
                                openFallback(systemUriHandler, link)
                                return@collect
                            }
                            is PublicHandleResult.NotFound -> {
                                userMessages.post(res.getString(R.string.link_not_found))
                                return@collect
                            }
                        }
                    }
                    is DeepLink.PrivateChannel -> {
                        // Same kind-gate as Message — `t.me/c/<rawId>/...` *should* point
                        // at a channel but TDLib can have the chat cached as a private
                        // supergroup-chat (the user is in the group but it's not a
                        // broadcast channel). Without the gate we would push a chatId
                        // onto the nav stack that loadChannelHistory short-circuits on,
                        // leaving an empty skeleton with no error path.
                        when (val resolved = resolveChatKind(link.chatId)) {
                            is PublicHandleResult.Channel -> {
                                targetChat = resolved.chatId
                                tdMessageId = link.serverPostId?.let { it shl SERVER_TO_TD_SHIFT }
                            }
                            is PublicHandleResult.User -> {
                                // `t.me/c/<userId>/...` never legitimately addresses a
                                // 1:1 chat, but if TDLib reclassifies the cached chat
                                // we still route to the user sheet rather than crash.
                                onOpenUser(resolved.userId)
                                return@collect
                            }
                            is PublicHandleResult.Unsupported -> {
                                userMessages.post(
                                    res.getString(unsupportedHandleMessageId(resolved.kind)),
                                    UserMessageBus.Severity.Info,
                                )
                                openFallback(systemUriHandler, link)
                                return@collect
                            }
                            is PublicHandleResult.NotFound -> {
                                userMessages.post(res.getString(R.string.link_not_found))
                                return@collect
                            }
                        }
                    }
                    is DeepLink.Message -> {
                        // Same kind-gate. `GetMessageLinkInfo` happily returned a
                        // (chatId, message) pair, but the chat could be a basic group
                        // or 1:1 DM the user is in — neither has a feed surface in
                        // Hortay. Without the gate, the nav stack would land on a chat
                        // whose loadChannelHistory returns false, freezing the user.
                        when (val resolved = resolveChatKind(link.chatId)) {
                            is PublicHandleResult.Channel -> {
                                targetChat = resolved.chatId
                                tdMessageId = link.messageId
                            }
                            is PublicHandleResult.User -> {
                                // Per-message DM link — drop the message anchor and
                                // open the user sheet; Hortay has no DM surface.
                                onOpenUser(resolved.userId)
                                return@collect
                            }
                            is PublicHandleResult.Unsupported -> {
                                userMessages.post(
                                    res.getString(unsupportedHandleMessageId(resolved.kind)),
                                    UserMessageBus.Severity.Info,
                                )
                                openFallback(systemUriHandler, link)
                                return@collect
                            }
                            is PublicHandleResult.NotFound -> {
                                userMessages.post(res.getString(R.string.link_not_found))
                                return@collect
                            }
                        }
                    }
                    is DeepLink.External -> {
                        if (!openFallback(systemUriHandler, link)) {
                            userMessages.post(
                                res.getString(R.string.link_unsupported_other),
                                UserMessageBus.Severity.Info,
                            )
                        }
                        return@collect
                    }
                    is DeepLink.HashtagSearch -> {
                        // Opens the all-channels search prefilled with the tag. A channel
                        // scope (a `#tag@channel` entity, or PostBody's scoped LocalHashtagTap)
                        // is handed along; Telegram's cross-channel search already ranks that
                        // channel's posts in, so the global search is the landing either way.
                        onHashtagSearch(link.tag, link.channelHandle)
                        return@collect
                    }
                    is DeepLink.ChatInvite -> {
                        val preview = previewChatInvite(link.inviteLink)
                        when {
                            preview == null -> {
                                userMessages.post(res.getString(R.string.link_not_found))
                            }
                            preview.chatId != null && preview.kind == InviteLinkKind.Channel -> {
                                // Already a member — drill into the channel via the back-stack
                                // so Back returns the user to where they came from rather than
                                // clearing the filter to all-feed. Gated on the kind: a group the
                                // account is in has no feed surface here (an empty channel screen),
                                // so it falls through to the "open in Telegram" branch below.
                                onPushChannel(preview.chatId, null)
                            }
                            preview.kind == InviteLinkKind.Channel -> {
                                linkDialogs.showInvitePreview(preview)
                            }
                            else -> {
                                userMessages.post(
                                    res.getString(R.string.link_unsupported_group),
                                    UserMessageBus.Severity.Info,
                                )
                                openFallback(systemUriHandler, link)
                            }
                        }
                        return@collect
                    }
                }
                // Deep-link to a specific channel: push a Channel entry — Back
                // returns the user to whichever tab they were on, not a forced
                // reset. The optional message anchor rides
                // [ChannelKey.scrollToMessageId] so the channel screen
                // lands on the linked post on first frame.
                onPushChannel(targetChat, tdMessageId)
            } catch (t: Throwable) {
                if (t is kotlin.coroutines.cancellation.CancellationException) throw t
                // Link type only: the link itself can carry a private invite hash.
                Log.w("MainScaffold", "deep-link dispatch failed for ${link::class.simpleName}", t)
            }
        }
    }
}
