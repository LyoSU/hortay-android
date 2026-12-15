package dev.lyo.hortay.ui.web

import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.AppGraph
import dev.lyo.hortay.R
import dev.lyo.hortay.data.PeerNameColor
import dev.lyo.hortay.data.UserMessageBus
import dev.lyo.hortay.data.web.ChannelEntry
import dev.lyo.hortay.data.web.WebChannelCounters
import dev.lyo.hortay.data.web.WebPostAdapter
import dev.lyo.hortay.ui.actions.ShareChooser
import dev.lyo.hortay.ui.channels.ActionTileStrip
import dev.lyo.hortay.ui.channels.CHANNEL_INFO_AVATAR_SIZE
import dev.lyo.hortay.ui.channels.CHANNEL_INFO_CONTENT_INSET
import dev.lyo.hortay.ui.channels.ChannelActionTile
import dev.lyo.hortay.ui.channels.ChannelInfoActionRow
import dev.lyo.hortay.ui.channels.ChannelInfoDescription
import dev.lyo.hortay.ui.channels.ChannelProfileHeader
import dev.lyo.hortay.ui.channels.ChannelTopicInfoRow
import dev.lyo.hortay.ui.channels.channelPublicLink
import dev.lyo.hortay.ui.channels.copyChannelLink
import dev.lyo.hortay.ui.components.rememberExpandedSheetState
import dev.lyo.hortay.ui.main.openUriOutsideHortay
import dev.lyo.hortay.ui.media.TdAvatar
import dev.lyo.hortay.ui.timeline.HideChannelSheet
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.launch

/**
 * The guest-mode channel info card: the signed-in [dev.lyo.hortay.ui.channels.ChannelInfoSheet]
 * built from what the channel's `t.me/s/` page already gave us (web.db's `channel` row, via
 * [entry]) — no request of its own. Same header, description card, tile strip and rows as the
 * signed-in sheet (the composables are shared); only the actions differ:
 *
 *  - tiles: Media (the grid over stored posts, [WebChannelMediaScreen], only while some are
 *    stored), the new-post bell (followed channels only — unsubscribing clears it), Copy link;
 *  - rows: Share and Open in Telegram (the channel's t.me link, handed to an app outside
 *    Hortay — the in-app handler would open this very channel), Mark as read, Hide from feed,
 *    Subscribe / Unsubscribe (with the Channels tab's confirmation), Report.
 *
 * No similar channels, no member count beyond the page's own text: both need TDLib.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WebChannelInfoSheet(
    username: String,
    entry: ChannelEntry?,
    graph: AppGraph,
    onDismiss: () -> Unit,
    /** Opens [WebChannelMediaScreen]; null hides the tile (nothing stored to show). */
    onOpenMedia: (() -> Unit)?,
    /** Marks the channel read up to its newest stored post; null while nothing is unread. */
    onMarkRead: (() -> Unit)?,
    /** Hands the report to Telegram ([dev.lyo.hortay.ui.report.GuestReportDelegator]). */
    onReport: () -> Unit,
) {
    val sheetState = rememberExpandedSheetState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val info = entry?.info
    val title = info?.title?.takeIf { it.isNotBlank() } ?: "@$username"
    val chatId = remember(username) { WebPostAdapter.stableChatId(username) }
    val ignored by graph.webFeedSource.hiddenChatIds.collectAsStateWithLifecycle(initialValue = persistentSetOf())
    val topicsEnabled by graph.settingsStore.channelTopics.collectAsStateWithLifecycle(initialValue = false)
    val isIgnored = chatId in ignored
    val isSubscribed = entry?.isSubscribed == true
    val setNotify = rememberWebNotifyToggle(username, graph)
    var unsubscribeConfirmOpen by remember(username) { mutableStateOf(false) }
    var hideChoiceOpen by remember(username) { mutableStateOf(false) }
    val link = remember(username) { channelPublicLink(username) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
        ) {
            val blockPadding = Modifier.padding(horizontal = CHANNEL_INFO_CONTENT_INSET)
            ChannelProfileHeader(
                title = title,
                handle = "@$username",
                subscribers = info?.subscribers?.let { stringResource(R.string.web_subscribers, it) },
                avatar = {
                    TdAvatar(
                        name = title,
                        thumb = null,
                        fileId = null,
                        size = CHANNEL_INFO_AVATAR_SIZE,
                        textStyle = MaterialTheme.typography.headlineMedium,
                        remoteUrl = info?.avatarUrl,
                        nameColor = entry?.channelId?.let(PeerNameColor::defaultForChannelId),
                    )
                },
                detail = info?.counters?.let { countersLine(it) },
                modifier = blockPadding,
            )
            info?.description?.takeIf { it.isNotBlank() }?.let { desc ->
                Spacer(Modifier.height(20.dp))
                ChannelInfoDescription(text = desc, onNavigate = onDismiss, modifier = blockPadding)
            }
            Spacer(Modifier.height(16.dp))

            val copiedToast = stringResource(R.string.link_copied_toast)
            val mediaLabel = stringResource(R.string.channels_media)
            val notifyOn = entry?.notify == true
            val notifyTileLabel = stringResource(
                if (notifyOn) R.string.guest_channel_tile_mute else R.string.guest_channel_tile_notify,
            )
            val notifyRowLabel = stringResource(
                if (notifyOn) R.string.web_notify_turn_off else R.string.web_notify_turn_on,
            )
            val linkTileLabel = stringResource(R.string.post_action_link_short)
            val copyLabel = stringResource(R.string.link_action_copy)
            val activeTint = MaterialTheme.colorScheme.primary
            val tiles = buildList {
                if (onOpenMedia != null) {
                    add(
                        ChannelActionTile(
                            key = "media",
                            symbol = "image",
                            tileLabel = mediaLabel,
                            rowLabel = mediaLabel,
                            iconTint = activeTint,
                            onClick = {
                                onDismiss()
                                onOpenMedia()
                            },
                        ),
                    )
                }
                // Glyph and labels name the action a tap performs, as the signed-in mute tile.
                if (isSubscribed) {
                    add(
                        ChannelActionTile(
                            key = "notifications",
                            symbol = if (notifyOn) "notifications_off" else "notifications_active",
                            tileLabel = notifyTileLabel,
                            rowLabel = notifyRowLabel,
                            iconTint = activeTint,
                            onClick = { setNotify(!notifyOn) },
                        ),
                    )
                }
                if (link != null) {
                    add(
                        ChannelActionTile(
                            key = "copy_link",
                            symbol = "link",
                            tileLabel = linkTileLabel,
                            rowLabel = copyLabel,
                            iconTint = activeTint,
                            onClick = { copyChannelLink(context, link, copiedToast) },
                        ),
                    )
                }
            }.toImmutableList()
            ActionTileStrip(
                tiles = tiles,
                contentInset = CHANNEL_INFO_CONTENT_INSET,
                row = { tile ->
                    key(tile.key) {
                        ChannelInfoActionRow(symbol = tile.symbol, label = tile.rowLabel, onClick = tile.onClick)
                    }
                },
            )
            Spacer(Modifier.height(8.dp))

            if (isSubscribed && topicsEnabled) ChannelTopicInfoRow(graph.channelTopics.guest, chatId, title)
            if (link != null) {
                ChannelInfoActionRow(
                    symbol = "share",
                    label = stringResource(R.string.link_action_share),
                    onClick = {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, link)
                        }
                        runCatching { ShareChooser.start(context, send, link = link) }
                    },
                )
                val unsupported = stringResource(R.string.link_unsupported_other)
                ChannelInfoActionRow(
                    symbol = "open_in_new",
                    label = stringResource(R.string.content_open_in_telegram),
                    onClick = {
                        // Outside Hortay: the in-app handler would route t.me/<this channel>
                        // straight back to the channel screen under this sheet.
                        val opened = runCatching { openUriOutsideHortay(context, uriHandler, link) }
                            .getOrDefault(false)
                        if (!opened) {
                            graph.userMessages.post(text = unsupported, severity = UserMessageBus.Severity.Info)
                        }
                    },
                )
            }
            if (onMarkRead != null) {
                ChannelInfoActionRow(
                    symbol = "check_circle",
                    label = stringResource(R.string.channels_mark_read),
                    onClick = {
                        onMarkRead()
                        onDismiss()
                    },
                )
            }
            ChannelInfoActionRow(
                symbol = if (isIgnored) "visibility" else "visibility_off",
                label = stringResource(
                    if (isIgnored) R.string.channels_unhide_from_feed else R.string.channels_hide_from_feed,
                ),
                onClick = {
                    if (isIgnored) {
                        scope.launch { graph.ignoredChannels.remove(chatId) }
                    } else {
                        hideChoiceOpen = true
                    }
                },
            )
            if (isSubscribed) {
                ChannelInfoActionRow(
                    symbol = "logout",
                    label = stringResource(R.string.web_unsubscribe_confirm),
                    tint = MaterialTheme.colorScheme.error,
                    onClick = { unsubscribeConfirmOpen = true },
                )
            } else {
                ChannelInfoActionRow(
                    symbol = "add",
                    label = stringResource(R.string.guest_channel_subscribe),
                    tint = MaterialTheme.colorScheme.primary,
                    onClick = {
                        scope.launch { graph.webFeedSource.subscribeAndRefresh(username, title) }
                    },
                )
            }
            ChannelInfoActionRow(
                symbol = "flag",
                label = stringResource(R.string.report_action),
                tint = MaterialTheme.colorScheme.error,
                onClick = {
                    onReport()
                    onDismiss()
                },
            )
        }
    }

    if (unsubscribeConfirmOpen) {
        WebUnsubscribeDialog(
            username = username,
            onDismiss = { unsubscribeConfirmOpen = false },
            onConfirm = {
                unsubscribeConfirmOpen = false
                scope.launch { graph.webFeedSource.unsubscribe(username) }
            },
        )
    }
    if (hideChoiceOpen) {
        HideChannelSheet(
            channelName = title,
            onDismiss = { hideChoiceOpen = false },
            onPick = { duration ->
                hideChoiceOpen = false
                scope.launch {
                    val millis = duration.millis
                    if (millis == null) {
                        graph.ignoredChannels.add(chatId)
                    } else {
                        graph.ignoredChannels.snooze(chatId, System.currentTimeMillis() + millis)
                    }
                }
            },
        )
    }
}

/**
 * Confirms unsubscribing from a guest channel — one dialog for the Channels tab's row button
 * and the channel's info card.
 */
@Composable
internal fun WebUnsubscribeDialog(
    username: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.web_unsubscribe_title)) },
        text = { Text(stringResource(R.string.web_unsubscribe_body, username)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    stringResource(R.string.web_unsubscribe_confirm),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.web_cancel))
            }
        },
    )
}

/** "Photos: 93, Videos: 39, Links: 177" — only the counters the page showed; null if none. */
@Composable
private fun countersLine(counters: WebChannelCounters): String? {
    val parts = listOfNotNull(
        counters.photos?.let { stringResource(R.string.guest_channel_photos, it) },
        counters.videos?.let { stringResource(R.string.guest_channel_videos, it) },
        counters.files?.let { stringResource(R.string.guest_channel_files, it) },
        counters.links?.let { stringResource(R.string.guest_channel_links, it) },
    )
    val separator = stringResource(R.string.meta_separator)
    return parts.takeIf { it.isNotEmpty() }?.joinToString(separator)
}
