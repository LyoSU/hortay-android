@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.lyo.hortay.ui.channels

import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.HortayApp
import dev.lyo.hortay.R
import dev.lyo.hortay.data.ChannelActionsRepository
import dev.lyo.hortay.data.ChannelInfo
import dev.lyo.hortay.data.IgnoredChannelsStore
import dev.lyo.hortay.data.discover.ChannelDiscoveryRepository
import dev.lyo.hortay.data.discover.DiscoverChannel
import dev.lyo.hortay.data.subscriptions.FollowedChannels
import dev.lyo.hortay.ui.components.copyPlainText
import dev.lyo.hortay.ui.components.rememberExpandedSheetState
import dev.lyo.hortay.ui.discover.ChannelDiscoverRow
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.media.TdAvatar
import dev.lyo.hortay.ui.text.HashtagUnhandled
import dev.lyo.hortay.ui.text.LocalHashtagTap
import dev.lyo.hortay.ui.text.LocalShowFullPost
import dev.lyo.hortay.ui.text.rememberRenderableText
import dev.lyo.hortay.ui.timeline.ExpandableText
import dev.lyo.hortay.ui.timeline.HideChannelSheet
import dev.lyo.hortay.ui.timeline.formatSubscribers
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.text.NumberFormat

/**
 * Bottom sheet rendered when the user taps a channel header in filtered-feed mode. Pulls
 * fresh metadata (title, handle, description, subscriber count, mute/member state) from
 * [ChannelActionsRepository] on entry; the sheet itself stays visible during the loading
 * window so the trigger feels instant — fields populate inline as TDLib responds.
 *
 * Layout, top to bottom: a centred profile header (avatar, title, `@handle · subscribers`),
 * the description in a tonal card with tappable links, a strip of equal tonal tiles for the
 * primary actions (Media / Notifications / Copy link — see [ActionTileStrip] for when it
 * falls back to rows), then the secondary actions as rows and "Similar channels".
 *
 * The header is centred rather than start-aligned next to the avatar: a stacked header
 * gives the title the full sheet width (a long title wraps to two lines instead of being
 * squeezed beside a 64 dp avatar, which at font scale 2.0 left room for a few characters),
 * and it lines up with the symmetric tile strip right below it. Same shape as the
 * user-profile sheet's hero.
 *
 * Mute / Leave toggles are optimistic: the local state flips first, then the call goes
 * out (Leave only after its confirmation dialog). A failed mute flips back.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChannelInfoSheet(
    chatId: Long,
    actions: ChannelActionsRepository,
    onDismiss: () -> Unit,
    /**
     * Tapping the Report row opens the TDLib reportChat flow at the channel level
     * (no message id) — same flow the per-post action sheet uses with a message id.
     * Null hides the row (guest mode currently passes null; the row is auth-only
     * because the dynamic option flow requires TDLib).
     */
    onReport: (() -> Unit)? = null,
    /**
     * Hidden-channels store. When non-null, the sheet renders a "Hide from feed"
     * toggle that flips the channel's membership in the ignore set. Null hides
     * the row entirely — kept optional so call sites that haven't been wired
     * yet (or test harnesses) still compile.
     */
    ignoredChannels: IgnoredChannelsStore? = null,
    /** Source of "Similar channels"; null hides the section (guest mode). */
    discovery: ChannelDiscoveryRepository? = null,
    /** Opens a similar channel; the sheet dismisses itself first. */
    onOpenChannel: ((Long) -> Unit)? = null,
    /**
     * Opens the channel's shared-media grid; the sheet dismisses itself first. Null hides
     * the row (guest mode, or any host without the grid on its back stack).
     */
    onOpenMedia: (() -> Unit)? = null,
    /**
     * The channel photo for the header avatar — the same small-file id and inline minithumb
     * the channel top bar already holds, so the avatar paints without a request. Both null
     * leaves the initial-letter disc.
     */
    avatarFileId: Int? = null,
    avatarThumb: ByteArray? = null,
    /**
     * "Read without joining" actions (signed-in only). Non-null: a public channel the
     * account isn't in offers "Read without joining" next to Join, and a followed one
     * offers "Stop reading". Null keeps the plain Join row.
     */
    follow: FollowController? = null,
    /** The channel is read without joining right now. */
    isFollowed: Boolean = false,
    /**
     * Channels the account reads without joining: left out of "Similar channels", as the
     * add-channel sheet does — TDLib only drops channels the account is a member of.
     */
    followedIds: ImmutableSet<Long> = persistentSetOf(),
    /** A join from this sheet landed — lets the host re-read membership. */
    onMembershipChanged: () -> Unit = {},
    /**
     * Marks this channel's posts read (the per-channel form of Channels → Mark all as
     * read). Null hides the row — pass it only while the channel has unread posts.
     */
    onMarkRead: (() -> Unit)? = null,
    /** The signed-in channel topics; non-null shows the "Topic: X" row that changes it. */
    topics: dev.lyo.hortay.data.topics.ChannelTopics? = null,
) {
    val sheetState = rememberExpandedSheetState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var info by remember(chatId) { mutableStateOf<ChannelInfo?>(null) }
    // "Leave channel" asks first: it acts on the Telegram account, and a private channel
    // can't be rejoined without a new invite.
    var leaveConfirmOpen by remember(chatId) { mutableStateOf(false) }
    // "Hide from feed" asks for how long, with the post menu's choices.
    var hideChoiceOpen by remember(chatId) { mutableStateOf(false) }

    // Live "is this channel hidden from the feed" state. Reads through to the
    // DataStore Flow so toggling from elsewhere (Settings → Hidden Channels)
    // reflects here within one emit. Null store → flow of empty set so the
    // derived `isIgnored` is false and the row is hidden via `if`-gate below.
    val ignoredFlow: Flow<Set<Long>> = ignoredChannels?.ignored ?: flowOf(persistentSetOf())
    val ignored by ignoredFlow.collectAsStateWithLifecycle(initialValue = persistentSetOf())
    val isIgnored = chatId in ignored

    // First open or chatId switch → fetch fresh.
    var loadAttempt by remember(chatId) { mutableIntStateOf(0) }
    var loadFailed by remember(chatId) { mutableStateOf(false) }
    LaunchedEffect(chatId, loadAttempt) {
        loadFailed = false
        info = actions.channelInfo(chatId)
        loadFailed = info == null
    }
    val similarAll by produceState<ImmutableList<DiscoverChannel>>(persistentListOf(), chatId, discovery) {
        value = discovery?.similar(chatId).orEmpty().toImmutableList()
    }
    val similar = remember(similarAll, followedIds) {
        visibleSimilar(similarAll, followedIds, chatId).take(SIMILAR_MAX).toImmutableList()
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        val current = info
        // Rows carry ListItem's own 16 dp inset, so the column only pads them by
        // [ROW_INSET]; every other block adds [CHANNEL_INFO_CONTENT_INSET] to land on the same 24 dp
        // edge as the rows' leading discs.
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
        ) {
            val blockPadding = Modifier.padding(horizontal = CHANNEL_INFO_CONTENT_INSET)
            if (current == null && loadFailed) {
                Text(
                    stringResource(R.string.err_failed_op, stringResource(R.string.op_load_channel)),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = blockPadding.padding(top = 24.dp),
                )
                TextButton(onClick = { loadAttempt++ }, modifier = blockPadding) {
                    Text(stringResource(R.string.media_retry))
                }
                return@Column
            }
            if (current == null) {
                Text(
                    stringResource(R.string.channels_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = blockPadding.padding(vertical = 24.dp),
                )
                return@Column
            }
            ChannelInfoHeader(
                info = current,
                avatarFileId = avatarFileId,
                avatarThumb = avatarThumb,
                notJoined = isFollowed && !current.isMember,
                modifier = blockPadding,
            )
            current.description?.let { desc ->
                Spacer(Modifier.height(20.dp))
                ChannelInfoDescription(text = desc, onNavigate = onDismiss, modifier = blockPadding)
            }
            Spacer(Modifier.height(16.dp))

            val copiedToast = stringResource(R.string.link_copied_toast)
            val mediaLabel = stringResource(R.string.channels_media)
            val copyLabel = stringResource(R.string.link_action_copy)
            val linkTileLabel = stringResource(R.string.post_action_link_short)
            // Hortay itself sends no notifications when signed in: this is Telegram's own
            // mute, which reaches the Telegram apps on the reader's devices, so the labels
            // say so — the short tile label names Telegram, the row form (also the tile's
            // accessible name) spells it out.
            val muteTileLabel = stringResource(
                if (current.isMuted) R.string.channels_tile_unmute_telegram else R.string.channels_tile_mute_telegram,
            )
            val muteRowLabel = stringResource(
                if (current.isMuted) R.string.channels_unmute_telegram else R.string.channels_mute_telegram,
            )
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
                // Glyph and label both name the action a tap performs, Telegram's convention for
                // this toggle: a muted channel offers the bell + "Unmute", an unmuted one the
                // crossed-out bell + "Mute". Showing the state glyph (crossed bell) next to the
                // action label ("Unmute") read as a contradiction. The state stays implied by
                // the announced action ("Unmute notifications"); no separate state string exists.
                add(
                    ChannelActionTile(
                        key = "notifications",
                        symbol = if (current.isMuted) "notifications_active" else "notifications_off",
                        tileLabel = muteTileLabel,
                        rowLabel = muteRowLabel,
                        iconTint = activeTint,
                        onClick = {
                            val target = !current.isMuted
                            info = current.copy(isMuted = target)
                            scope.launch {
                                if (!actions.setMuted(chatId, target)) info = info?.copy(isMuted = !target)
                            }
                        },
                    ),
                )
                // Public channels only: a private channel has no stable t.me link to hand out.
                channelPublicLink(current.handle)?.let { link ->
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

            if (topics != null) ChannelTopicInfoRow(topics, chatId, current.title)
            // Members only: "Show in chats" moves a channel joined for the newsfeed only back
            // into the chat lists, or the other way round.
            if (current.isMember) NewsfeedChatListSwitchRow(chatId)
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
            // "Hide from feed" row. Mute silences notifications but the
            // channel still scrolls past in the merged timeline; this toggle
            // hides those posts entirely. Two different user intents, two
            // rows. Kept above the destructive "Leave" row so a tap landing
            // here while reaching for Leave is the less-destructive
            // out-of-bounds.
            // Hiding offers the post menu's durations (8 h / a day / a week / until shown
            // again); showing a hidden channel again is one tap, as before.
            if (ignoredChannels != null) {
                ChannelInfoActionRow(
                    symbol = if (isIgnored) "visibility" else "visibility_off",
                    label = stringResource(
                        if (isIgnored) R.string.channels_unhide_from_feed
                        else R.string.channels_hide_from_feed,
                    ),
                    onClick = {
                        if (isIgnored) {
                            scope.launch { ignoredChannels.remove(chatId) }
                        } else {
                            hideChoiceOpen = true
                        }
                    },
                )
            }
            // Tint rule: Leave and Report read in the error role — the same rule as the post
            // menu, where Report is `destructive`. Join is the one positive row (primary).
            if (current.isMember) {
                ChannelInfoActionRow(
                    symbol = "logout",
                    label = stringResource(R.string.channels_leave),
                    tint = MaterialTheme.colorScheme.error,
                    onClick = { leaveConfirmOpen = true },
                )
            } else {
                ChannelInfoActionRow(
                    symbol = "add",
                    label = stringResource(R.string.channels_join),
                    tint = MaterialTheme.colorScheme.primary,
                    onClick = {
                        info = current.copy(isMember = true)
                        scope.launch {
                            if (actions.joinChat(chatId)) onMembershipChanged()
                            else info = info?.copy(isMember = false)
                        }
                    },
                )
                // Read without joining — public channels only (a private one has no handle
                // to read it by). Quiet rows: Join stays the one positive action.
                if (follow != null && isFollowed) {
                    ChannelInfoActionRow(
                        symbol = "close",
                        label = stringResource(R.string.follow_stop_reading),
                        onClick = {
                            follow.stopReading(chatId, current.title)
                            onDismiss()
                        },
                    )
                    Text(
                        text = stringResource(R.string.follow_delay_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = blockPadding.padding(vertical = 8.dp),
                    )
                } else if (follow != null && current.handle != null) {
                    ChannelInfoActionRow(
                        symbol = "rss_feed",
                        label = stringResource(R.string.follow_read_without_joining),
                        onClick = {
                            follow.follow(chatId) { result ->
                                if (result == FollowedChannels.FollowResult.AlreadyMember) onMembershipChanged()
                            }
                            onDismiss()
                        },
                    )
                }
            }
            // Report (CSAE-compliance): channel-level entry point into the same
            // TDLib reportChat dynamic flow the long-press post sheet uses. Hidden
            // in guest mode (caller passes onReport=null) — guest mode has no
            // TDLib bridge for the dynamic option flow.
            if (onReport != null) {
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
            if (leaveConfirmOpen) {
                LeaveChannelDialog(
                    title = current.title,
                    isPrivate = current.handle.isNullOrBlank(),
                    onDismiss = { leaveConfirmOpen = false },
                    onConfirm = {
                        leaveConfirmOpen = false
                        info = current.copy(isMember = false)
                        // Optimistic flip; roll back if TDLib rejects the leave (the
                        // error itself surfaces through UserMessageBus).
                        scope.launch {
                            if (!actions.leaveChat(chatId)) info = info?.copy(isMember = true)
                        }
                    },
                )
            }
            if (hideChoiceOpen && ignoredChannels != null) {
                HideChannelSheet(
                    channelName = current.title,
                    onDismiss = { hideChoiceOpen = false },
                    onPick = { duration ->
                        hideChoiceOpen = false
                        scope.launch {
                            val millis = duration.millis
                            if (millis == null) {
                                ignoredChannels.add(chatId)
                            } else {
                                ignoredChannels.snooze(chatId, System.currentTimeMillis() + millis)
                            }
                        }
                    },
                )
            }
            if (similar.isNotEmpty()) {
                Column(modifier = blockPadding) {
                    SimilarChannels(
                        channels = similar,
                        onSubscribe = { channel -> actions.joinChat(channel.chatId) },
                        onOpen = onOpenChannel?.let { open ->
                            { id: Long ->
                                onDismiss()
                                open(id)
                            }
                        },
                    )
                }
            }
        }
    }
}

/**
 * Centred profile header: 64 dp avatar, the title in the display face (two lines max), and
 * one quiet meta line `@handle · Subscribers: N`. The meta line is a [FlowRow] so at large
 * font scales the subscriber count wraps under the handle instead of being cut off.
 *
 * The avatar is decorative for screen readers — the title right under it already says the
 * channel's name, and reading it twice per header is noise.
 */
@Composable
private fun ChannelInfoHeader(
    info: ChannelInfo,
    avatarFileId: Int?,
    avatarThumb: ByteArray?,
    notJoined: Boolean,
    modifier: Modifier = Modifier,
) {
    ChannelProfileHeader(
        title = info.title,
        handle = info.handle,
        subscribers = info.subscribers?.let {
            stringResource(R.string.channels_subscribers, formatThousands(it))
        },
        avatar = {
            TdAvatar(
                name = info.title.ifBlank { "?" },
                thumb = avatarThumb,
                fileId = avatarFileId,
                size = CHANNEL_INFO_AVATAR_SIZE,
                textStyle = MaterialTheme.typography.headlineMedium,
                peerId = info.chatId,
            )
        },
        // Quiet state line for a channel read without joining — no chip, no colour.
        statusLine = if (notJoined) stringResource(R.string.follow_not_joined) else null,
        modifier = modifier,
    )
}

/**
 * The header's layout, shared by the signed-in sheet and the guest one
 * ([dev.lyo.hortay.ui.web.WebChannelInfoSheet]): [avatar] (decorative for screen readers),
 * the title, one meta line `@handle · [subscribers]`, then optional quiet lines — [detail]
 * (the guest page's media counters) and [statusLine].
 */
@Composable
internal fun ChannelProfileHeader(
    title: String,
    handle: String?,
    subscribers: String?,
    avatar: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
    statusLine: String? = null,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.clearAndSetSemantics {}) { avatar() }
        Spacer(Modifier.height(12.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (handle != null || subscribers != null) {
            val metaStyle = MaterialTheme.typography.bodyMedium
            val metaColor = MaterialTheme.colorScheme.onSurfaceVariant
            FlowRow(
                horizontalArrangement = Arrangement.Center,
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (handle != null) {
                    // Reads like a link, but the action is "copy" — same as the @handle in the
                    // user-profile sheet (Telegram-Android's convention).
                    val context = LocalContext.current
                    Text(
                        text = handle,
                        style = metaStyle,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(MaterialTheme.shapes.small)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = stringResource(R.string.user_profile_copy_handle),
                            ) { copyHandle(context, handle) }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                if (subscribers != null) {
                    // Spacing, not a separator glyph, sets it apart from the handle. A
                    // leading padding rather than a Spacer: in a FlowRow a Spacer is an
                    // item of its own and could wrap alone.
                    Text(
                        text = subscribers,
                        style = metaStyle,
                        color = metaColor,
                        modifier = Modifier.padding(start = if (handle != null) 8.dp else 2.dp, end = 2.dp),
                    )
                }
            }
        }
        for (line in listOfNotNull(detail, statusLine)) {
            Text(
                text = line,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * The description in a tonal card. Plain TDLib text is linkified by [linkifyDescription] and
 * drawn by the same renderer as post bodies, so URLs and `@mentions` go through the app's
 * link handler (t.me opens in-app) and hashtags through the hashtag hook — no separate
 * open-path to keep in sync. A tap that navigates closes the sheet first ([onNavigate]) so
 * the destination isn't hidden under it. Long descriptions collapse to
 * [DESCRIPTION_MAX_LINES] with the post body's "Show more", expanding in place
 * ([LocalShowFullPost] is cleared — there is no post to open from here).
 */
@Composable
internal fun ChannelInfoDescription(
    text: String,
    onNavigate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val formatted = remember(text) { linkifyDescription(text.trim()) }
    val baseUri = LocalUriHandler.current
    val baseHashtag = LocalHashtagTap.current
    val sheetUri = remember(baseUri, onNavigate) {
        object : UriHandler {
            override fun openUri(uri: String) {
                onNavigate()
                baseUri.openUri(uri)
            }
        }
    }
    val sheetHashtag = remember<(String) -> Unit>(baseHashtag, onNavigate) {
        if (baseHashtag === HashtagUnhandled) {
            baseHashtag
        } else {
            { tag ->
                onNavigate()
                baseHashtag(tag)
            }
        }
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        CompositionLocalProvider(
            LocalUriHandler provides sheetUri,
            LocalHashtagTap provides sheetHashtag,
            LocalShowFullPost provides null,
        ) {
            Column {
                ExpandableText(
                    renderable = rememberRenderableText(formatted),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = DESCRIPTION_MAX_LINES,
                )
            }
        }
    }
}

/**
 * Bottom-sheet action row built on Material 3 [ListItem]. Each entry is a
 * standalone action (mute, leave, join, report), not part of a connected
 * segmented group — so plain `ListItem` is the right primitive here rather
 * than [androidx.compose.material3.SegmentedListItem]. The 36 dp tinted disc
 * around the leading glyph is preserved as the leading slot content so the
 * sheet retains its visual identity (matches Telegram's chat-info modal where
 * destructive actions read in red-on-tonal). Container is transparent so it
 * sits flat on the sheet surface, with the standard ListItem padding handling
 * vertical rhythm — no hand-tuned `padding(vertical = 12.dp)` required.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChannelInfoActionRow(
    symbol: String,
    label: String,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    ListItem(
        modifier = Modifier
            .padding(horizontal = ROW_INSET)
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(role = Role.Button, onClick = onClick),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        leadingContent = {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Symbol(name = symbol, tint = tint, size = 20.dp)
            }
        },
        content = {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = tint,
            )
        },
    )
}

/**
 * "Show in chats" for a channel the account is a member of: on = the channel sits in the
 * chat lists, off = joined for Telegram's newsfeed only (`toggleChatIsHiddenFromChatLists`).
 * Rendered only while the newsfeed is available. The switch flips at once; the call runs in
 * the session scope so closing the sheet doesn't drop it, and a refusal flips it back with
 * a snackbar. The pending value yields to the server's once the supergroup update agrees.
 *
 * The sheet is signed-in only, so the graph is read from the application here rather than
 * threaded through every host.
 */
@Composable
private fun NewsfeedChatListSwitchRow(chatId: Long) {
    val context = LocalContext.current
    val graph = remember(context) { (context.applicationContext as? HortayApp)?.graph } ?: return
    val newsfeed = graph.newsfeedRepository
    val available by newsfeed.available.collectAsStateWithLifecycle()
    val hiddenIds by graph.channelDirectory.hiddenFromChatListIds.collectAsStateWithLifecycle()
    if (!available) return
    val shownOnServer = chatId !in hiddenIds
    var pending by remember(chatId) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(shownOnServer) { if (pending == shownOnServer) pending = null }
    val errorText = stringResource(R.string.newsfeed_hidden_toggle_error)
    ChannelInfoSwitchRow(
        symbol = "forum",
        title = stringResource(R.string.newsfeed_show_in_chats),
        summary = stringResource(R.string.newsfeed_show_in_chats_summary),
        checked = pending ?: shownOnServer,
        onCheckedChange = { target ->
            pending = target
            graph.session.scope.launch {
                if (!newsfeed.setHiddenFromChatLists(chatId, hidden = !target)) {
                    pending = null
                    graph.userMessages.post(errorText)
                }
            }
        },
    )
}

/**
 * [ChannelInfoActionRow]'s switch form: the same tinted disc and insets, a title with one
 * summary line and a trailing [Switch]. The whole row is the toggle (`Role.Switch`), so the
 * switch itself takes no clicks of its own and screen readers hear one control.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChannelInfoSwitchRow(
    symbol: String,
    title: String,
    summary: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    ListItem(
        modifier = Modifier
            .padding(horizontal = ROW_INSET)
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(MaterialTheme.shapes.medium)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        leadingContent = {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Symbol(name = symbol, tint = MaterialTheme.colorScheme.onSurface, size = 20.dp)
            }
        },
        supportingContent = {
            Text(
                text = summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = {
            Switch(checked = checked, onCheckedChange = null)
        },
        content = {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
    )
}

/**
 * Confirms "Leave channel", in the style of the Channels tab's bulk confirmations. A private
 * channel ([isPrivate]: no public username) gets the stronger warning — leaving it is only
 * reversible with a new invite link.
 */
@Composable
private fun LeaveChannelDialog(
    title: String,
    isPrivate: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.channels_leave_confirm_title, title)) },
        text = {
            Text(
                stringResource(
                    if (isPrivate) R.string.channels_leave_confirm_private else R.string.channels_leave_confirm_public,
                ),
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = stringResource(R.string.channels_leave_action),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

internal val CHANNEL_INFO_AVATAR_SIZE = 64.dp

/** Horizontal inset of the info sheets' non-row blocks; rows add [ROW_INSET] to ListItem's own 16 dp. */
internal val CHANNEL_INFO_CONTENT_INSET = 24.dp
private val ROW_INSET = 8.dp
private const val DESCRIPTION_MAX_LINES = 6

/**
 * "Similar channels" — Telegram's own recommendations for this channel, one tap to
 * subscribe and a tap on the row to open it. Already-followed channels are filtered
 * out upstream, so every row is something new.
 */
@Composable
private fun SimilarChannels(
    channels: ImmutableList<DiscoverChannel>,
    onSubscribe: suspend (DiscoverChannel) -> Boolean,
    onOpen: ((Long) -> Unit)?,
) {
    val subscribeLabel = stringResource(R.string.discover_subscribe)
    val subscribedLabel = stringResource(R.string.discover_subscribed)
    Spacer(Modifier.height(20.dp))
    Text(
        text = stringResource(R.string.channels_similar_title),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 4.dp),
    )
    channels.forEach { channel ->
        key(channel.chatId) {
            ChannelDiscoverRow(
                name = channel.title,
                handle = channel.username?.let { "@$it" }.orEmpty(),
                subscribers = channel.subscribers?.let { formatSubscribers(it) },
                description = null,
                avatarThumb = channel.avatarThumb,
                avatarFileId = channel.avatarFileId,
                avatarUrl = null,
                actionLabel = subscribeLabel,
                subscribedLabel = subscribedLabel,
                actionEnabled = true,
                onAction = { onSubscribe(channel) },
                onClick = onOpen?.let { open -> { open(channel.chatId) } },
                peerId = channel.chatId,
            )
        }
    }
}

private const val SIMILAR_MAX = 6

/**
 * A similar list as a sheet or strip shows it: without [self], channels the account has
 * joined ([DiscoverChannel.isMember]) and channels it reads without joining ([followed]).
 * Pure so it is unit-tested.
 */
internal fun visibleSimilar(
    channels: List<DiscoverChannel>,
    followed: Set<Long>,
    self: Long,
): List<DiscoverChannel> = channels.filter { it.chatId != self && !it.isMember && it.chatId !in followed }

/**
 * `https://t.me/<username>` for a channel's public handle (`@name` or bare `name`), or null
 * when the channel has none. Pure so it is unit-tested.
 */
internal fun channelPublicLink(handle: String?): String? {
    val name = handle?.trim()?.removePrefix("@")?.takeIf { it.isNotEmpty() } ?: return null
    return "https://t.me/$name"
}

/**
 * Same clip shape as the post menu's "Copy link" (plain text, so apps reading
 * `ClipData.Item.getText()` paste the URL); the toast only below Android 13, where the
 * system doesn't confirm clipboard writes itself.
 */
internal fun copyChannelLink(context: Context, link: String, copiedToast: String) {
    context.copyPlainText("link", link)
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, copiedToast, Toast.LENGTH_SHORT).show()
    }
}

/** Copies the `@handle`; the toast only below Android 13 (see [copyChannelLink]). */
private fun copyHandle(context: Context, handle: String) {
    context.copyPlainText(handle, handle)
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, context.getString(R.string.user_profile_handle_copied), Toast.LENGTH_SHORT).show()
    }
}

// Grouping follows the current UI locale (observable via LocalConfiguration, so a
// per-app language switch re-renders) instead of a hardcoded one.
@Composable
private fun formatThousands(n: Int): String =
    NumberFormat.getNumberInstance(LocalConfiguration.current.locales[0]).format(n)
