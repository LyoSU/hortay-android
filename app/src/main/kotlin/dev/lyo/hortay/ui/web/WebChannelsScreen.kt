package dev.lyo.hortay.ui.web

import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import dev.lyo.hortay.data.web.GuestChannelPreview
import dev.lyo.hortay.ui.theme.LocalHortayDarkTheme
import dev.lyo.hortay.ui.theme.tabularFigures
import dev.lyo.hortay.ui.timeline.formatRelative
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.NonCancellable
import dev.lyo.hortay.ui.channels.topicTally
import dev.lyo.hortay.ui.channels.TopicFilterChips
import dev.lyo.hortay.ui.channels.ChannelTopicPicker
import dev.lyo.hortay.ui.channels.label
import dev.lyo.hortay.data.topics.ChannelTopic
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import dev.lyo.hortay.ui.timeline.READING_WIDTH_CAP
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.AppGraph
import dev.lyo.hortay.R
import dev.lyo.hortay.data.PeerNameColor
import dev.lyo.hortay.data.subscriptions.TransferMode
import dev.lyo.hortay.ui.channels.ChannelListTransferMenu
import androidx.compose.runtime.saveable.rememberSaveable
import dev.lyo.hortay.data.web.ChannelEntry
import dev.lyo.hortay.data.web.ChannelFetchStatus
import dev.lyo.hortay.data.web.WebPostAdapter
import dev.lyo.hortay.ui.components.HortayTopBar
import kotlinx.collections.immutable.persistentSetOf
import dev.lyo.hortay.ui.components.HortayTopBarSize
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.media.TdAvatar
import dev.lyo.hortay.ui.main.LocalTabReselect
import dev.lyo.hortay.ui.main.NavTab
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/**
 * Subscribed-channels list for guest mode. Mirrors [dev.lyo.hortay.ui.channels.ChannelsScreen]
 * shape: own [Scaffold] + collapsing [HortayTopBar] (Large), Material 3 Expressive
 * [SegmentedListItem] rows laid out like the signed-in list ([ChannelRow]): name, newest stored
 * post, its time and unread count, a small bell for notifications that are on. Row actions
 * (notifications, hide from feed, try again, topic, unsubscribe) live in the long-press menu
 * and TalkBack custom actions; the channel's info card keeps them too.
 *
 * Only followed channels are listed ([followedGuestChannels]); one the reader left drops out.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun WebChannelsScreen(
    graph: AppGraph,
    contentPadding: PaddingValues,
    onChannelClick: (String) -> Unit,
    onAddChannel: () -> Unit = {},
) {
    val channels by graph.webFeedSource.channels.collectAsStateWithLifecycle()
    // Hidden chatIds for the inline "hide from feed" toggle on each row. Same
    // store as TDLib mode; chatIds for guest channels come from the username
    // hash so a channel hidden in TDLib mode stays hidden if the user falls
    // back to guest, and vice versa.
    val hiddenChatIds by graph.ignoredChannels.ignored.collectAsStateWithLifecycle(
        initialValue = persistentSetOf(),
    )
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(
        rememberTopAppBarState(),
    )

    // Followed channels only: rows web.db keeps after an unsubscribe (or from a forward or a
    // link) are not the reader's channels and aren't listed or counted.
    val followed = remember(channels) { followedGuestChannels(channels) }
    // Topics: opt-in (Settings → Feed), classified offline from web.db while this tab is on
    // screen (ChannelTopicsHolder). Off: no chips and no long-press picker.
    val topicsEnabled by graph.settingsStore.channelTopics.collectAsStateWithLifecycle(initialValue = false)
    LaunchedEffect(graph) { graph.channelTopics.watchGuest() }
    val topicStore = graph.channelTopics.guest
    val storedTopicAssignments by topicStore.assignments.collectAsStateWithLifecycle()
    val topicAssignments = if (topicsEnabled) storedTopicAssignments else emptyMap()
    var topicFilterId by rememberSaveable { mutableStateOf<String?>(null) }
    // A chip's count is the rows its list shows.
    val topicTally = remember(followed, topicAssignments) {
        topicTally(followed.map { WebPostAdapter.stableChatId(it.info.username) }, topicAssignments)
    }
    val activeTopic = topicTally.active(topicFilterId?.let(ChannelTopic::fromId))
    var topicPickFor by remember { mutableStateOf<ChannelEntry?>(null) }
    val subscribed = remember(followed, activeTopic, topicAssignments) {
        if (activeTopic == null) {
            followed
        } else {
            followed.filter {
                topicAssignments[WebPostAdapter.stableChatId(it.info.username)]?.topics?.contains(activeTopic) == true
            }
        }
    }
    val listState = rememberLazyListState()
    // Re-tapping the active Channels tab scrolls back to the top and re-expands the large
    // title (a programmatic scroll never reaches the top bar's nested-scroll connection).
    val reselect = LocalTabReselect.current
    LaunchedEffect(reselect, listState) {
        reselect?.events?.filter { it == NavTab.Channels }?.collect {
            scrollBehavior.state.heightOffset = 0f
            listState.animateScrollToItem(0)
        }
    }
    var pendingUnsubscribe by remember { mutableStateOf<ChannelEntry?>(null) }
    // Newest stored post + unread count per channel, one web.db query for every row; collected
    // only while this tab is on screen.
    val previewsFlow = remember(graph) { graph.webRepository.observeChannelPreviews() }
    val previews by previewsFlow.collectAsStateWithLifecycle(initialValue = persistentMapOf())
    // The row menus share the channel header's toggle (permission request included).
    val setNotify = rememberWebNotifyToggles(graph)

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            HortayTopBar(
                title = stringResource(R.string.web_channels_title),
                size = HortayTopBarSize.Large,
                actions = {
                    ChannelListTransferMenu(
                        transfer = graph.subscriptionTransfer,
                        mode = TransferMode.Guest,
                        hasChannels = subscribed.isNotEmpty(),
                        userMessages = graph.userMessages,
                    )
                },
                scrollBehavior = scrollBehavior,
            )
        },
        containerColor = guestChannelsCanvasColor(),
    ) { padding ->
        if (followed.isEmpty()) {
            // Curated quick-picks now live in the add-channel sheet (grouped, with
            // live avatars + subscriber counts), so the empty state just routes the
            // user there via the CTA.
            EmptyChannelsState(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(
                        top = padding.calculateTopPadding(),
                        bottom = contentPadding.calculateBottomPadding() + 72.dp,
                    ),
                onAddChannel = onAddChannel,
            )
            return@Scaffold
        }

        Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .widthIn(max = READING_WIDTH_CAP)
                .fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = padding.calculateTopPadding() + 8.dp,
                bottom = contentPadding.calculateBottomPadding() + 8.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            if (topicsEnabled && topicTally.ready) {
                item(key = "topics", contentType = "topics") {
                    TopicFilterChips(
                        tally = topicTally,
                        selected = activeTopic,
                        onSelect = { topicFilterId = it?.id },
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
            }
            itemsIndexed(subscribed, key = { _, it -> it.info.username }) { index, entry ->
                val chatId = remember(entry.info.username) {
                    WebPostAdapter.stableChatId(entry.info.username)
                }
                ChannelRow(
                    entry = entry,
                    preview = previews[entry.info.username],
                    index = index,
                    count = subscribed.size,
                    isHidden = chatId in hiddenChatIds,
                    onClick = { onChannelClick(entry.info.username) },
                    onRetryClick = { graph.webFeedSource.retry(entry.info.username) },
                    onHideToggle = { scope.launch { graph.ignoredChannels.toggle(chatId) } },
                    onNotifyToggle = { on -> setNotify(entry.info.username, on) },
                    onUnsubscribeClick = { pendingUnsubscribe = entry },
                    topic = topicAssignments[chatId]?.primary,
                    onTopic = if (topicsEnabled) {
                        { topicPickFor = entry }
                    } else {
                        null
                    },
                )
            }
        }
        }
    }

    topicPickFor?.takeIf { topicsEnabled }?.let { entry ->
        val chatId = WebPostAdapter.stableChatId(entry.info.username)
        ChannelTopicPicker(
            channelName = entry.info.title,
            assignment = topicAssignments[chatId],
            onPick = { picked ->
                topicPickFor = null
                scope.launch { withContext(NonCancellable) { topicStore.setManual(chatId, picked) } }
            },
            onDismiss = { topicPickFor = null },
        )
    }

    pendingUnsubscribe?.let { entry ->
        WebUnsubscribeDialog(
            username = entry.info.username,
            onDismiss = { pendingUnsubscribe = null },
            onConfirm = {
                val u = entry.info.username
                pendingUnsubscribe = null
                scope.launch { graph.webFeedSource.unsubscribe(u) }
            },
        )
    }
}

/**
 * Empty state for first-launch / fully-unsubscribed users: a soft tinted icon disc, a title
 * and an explicit "Add channel" CTA — no explanatory subtitle, the button says it. The CTA duplicates the [WebModeScaffold] FAB
 * — both routes work — but having it in the empty state means a user who
 * landed on the Channels tab via the bottom nav doesn't have to discover
 * the FAB to make progress.
 */
@Composable
private fun EmptyChannelsState(
    modifier: Modifier = Modifier,
    onAddChannel: () -> Unit,
) {
    Column(
        modifier = modifier.padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(96.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Symbol(
                name = "rss_feed",
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                size = 48.dp,
            )
        }
        Spacer(Modifier.size(20.dp))
        Text(
            text = stringResource(R.string.web_empty_channels_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.size(20.dp))
        FilledTonalButton(
            onClick = onAddChannel,
            shapes = ButtonDefaults.shapes(),
        ) {
            Symbol(name = "add", contentDescription = null, size = 18.dp)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.web_add_channel))
        }
    }
}

/**
 * One followed channel, laid out like the signed-in Channels list: avatar, name, the newest
 * stored post's preview below it, its time and the unread count at the end. A small bell after
 * the name marks a channel whose new-post notifications are on; a channel hidden from the feed
 * dims and says so instead of the preview; a failed last fetch shows a short red word there.
 * The row carries no buttons: long-press opens its menu — notifications (the channel header's
 * own toggle, [rememberWebNotifyToggles]), hide from / show in feed, try again after a failed
 * fetch, the topic while topics are on, unsubscribe — every item also offered to screen readers
 * as a custom action. The channel's info card keeps its own copies of them.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ChannelRow(
    entry: ChannelEntry,
    preview: GuestChannelPreview?,
    index: Int,
    count: Int,
    isHidden: Boolean,
    onClick: () -> Unit,
    onRetryClick: () -> Unit,
    onHideToggle: () -> Unit,
    onNotifyToggle: (Boolean) -> Unit,
    onUnsubscribeClick: () -> Unit,
    /** The channel's topic, named in the long-press menu; null before it is classified. */
    topic: ChannelTopic? = null,
    /** Opens the topic picker; null while channel topics are off. */
    onTopic: (() -> Unit)? = null,
) {
    val shapes = ListItemDefaults.segmentedShapes(
        index = index,
        count = count,
        defaultShapes = ListItemDefaults.shapes(),
    )
    val title = entry.info.title
    val notifyOn = entry.notify
    val failed = entry.status.isFailure()
    val unreadCount = preview?.unreadCount ?: 0
    val excerpt = preview?.excerpt.orEmpty()
    var menuOpen by remember { mutableStateOf(false) }
    val menuLabel = stringResource(R.string.follow_row_actions)
    val notifyLabel = stringResource(if (notifyOn) R.string.web_notify_turn_off else R.string.web_notify_turn_on)
    val hideLabel = stringResource(if (isHidden) R.string.channels_unhide_from_feed else R.string.channels_hide_from_feed)
    val retryLabel = stringResource(R.string.web_channels_retry)
    val unsubscribeLabel = stringResource(R.string.web_unsubscribe_from, title)
    val unsubscribeMenuLabel = stringResource(R.string.web_unsubscribe_confirm)
    val topicLabel = stringResource(R.string.topic_row, stringResource((topic ?: ChannelTopic.Other).label))
    val notifyState = stringResource(R.string.web_notify_state_on)
    val hiddenState = stringResource(R.string.channels_hidden_label)
    val rowState = listOfNotNull(notifyState.takeIf { notifyOn }, hiddenState.takeIf { isHidden })
        .joinToString(", ")
    val dim = if (isHidden) 0.5f else 1f
    // At large font scale the title and preview may wrap to a second line instead of
    // truncating after a word or two (the signed-in list's rule).
    val textLines = if (LocalDensity.current.fontScale > LARGE_FONT_SCALE) 2 else 1
    val hasSupportingLine = failed || isHidden || excerpt.isNotBlank()
    Box {
        SegmentedListItem(
            onClick = onClick,
            onLongClick = { menuOpen = true },
            onLongClickLabel = menuLabel,
            shapes = shapes,
            colors = ListItemDefaults.colors(containerColor = guestChannelsRowColor()),
            modifier = Modifier.semantics {
                if (rowState.isNotEmpty()) stateDescription = rowState
                customActions = buildList {
                    add(CustomAccessibilityAction(notifyLabel) { onNotifyToggle(!notifyOn); true })
                    add(CustomAccessibilityAction(hideLabel) { onHideToggle(); true })
                    if (failed) add(CustomAccessibilityAction(retryLabel) { onRetryClick(); true })
                    if (onTopic != null) add(CustomAccessibilityAction(topicLabel) { onTopic(); true })
                    add(CustomAccessibilityAction(unsubscribeLabel) { onUnsubscribeClick(); true })
                }
            },
            leadingContent = {
                Box(Modifier.alpha(dim)) {
                    ChannelAvatar(name = title, avatarUrl = entry.info.avatarUrl, channelId = entry.channelId)
                }
            },
            supportingContent = {
                when {
                    failed -> Text(
                        text = stringResource(R.string.web_status_error),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = textLines,
                        overflow = TextOverflow.Ellipsis,
                    )
                    isHidden -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Symbol(
                            name = "visibility_off",
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            size = 14.dp,
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = hiddenState,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = textLines,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    excerpt.isNotBlank() -> Text(
                        text = excerpt,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = textLines,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            trailingContent = if (preview == null) {
                null
            } else {
                {
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = formatRelative(preview.lastPostMs),
                            style = MaterialTheme.typography.labelSmall.tabularFigures()
                                .capFontScale(METADATA_MAX_FONT_SCALE),
                            maxLines = 1,
                            color = if (unreadCount > 0 && !isHidden) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        when {
                            unreadCount > 0 -> {
                                Spacer(Modifier.height(6.dp))
                                UnreadBadge(count = unreadCount, muted = isHidden)
                            }
                            // Keeps the time level with the title on a two-line row.
                            hasSupportingLine -> Spacer(Modifier.height(26.dp))
                        }
                    }
                }
            },
            content = {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.alpha(dim)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = textLines,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (entry.info.isVerified) {
                        Spacer(Modifier.width(4.dp))
                        Symbol(
                            name = "verified",
                            tint = MaterialTheme.colorScheme.primary,
                            size = 14.dp,
                        )
                    }
                    if (notifyOn) {
                        Spacer(Modifier.width(4.dp))
                        Symbol(
                            name = "notifications_active",
                            filled = true,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            size = 15.dp,
                        )
                    }
                }
            },
        )
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text(notifyLabel) },
                leadingIcon = {
                    Symbol(
                        name = if (notifyOn) "notifications_off" else "notifications_active",
                        contentDescription = null,
                    )
                },
                onClick = { menuOpen = false; onNotifyToggle(!notifyOn) },
            )
            DropdownMenuItem(
                text = { Text(hideLabel) },
                leadingIcon = {
                    Symbol(name = if (isHidden) "visibility" else "visibility_off", contentDescription = null)
                },
                onClick = { menuOpen = false; onHideToggle() },
            )
            if (failed) {
                DropdownMenuItem(
                    text = { Text(retryLabel) },
                    leadingIcon = { Symbol(name = "refresh", contentDescription = null) },
                    onClick = { menuOpen = false; onRetryClick() },
                )
            }
            if (onTopic != null) {
                DropdownMenuItem(
                    text = { Text(topicLabel) },
                    leadingIcon = { Symbol(name = (topic ?: ChannelTopic.Other).symbol, contentDescription = null) },
                    onClick = { menuOpen = false; onTopic() },
                )
            }
            DropdownMenuItem(
                text = { Text(unsubscribeMenuLabel) },
                leadingIcon = { Symbol(name = "logout", contentDescription = null) },
                onClick = { menuOpen = false; onUnsubscribeClick() },
            )
        }
    }
}

/**
 * The last fetch failed, so the row shows a short red word and its menu offers to try again.
 * Every failure counts, [ChannelFetchStatus.NotFound] and [ChannelFetchStatus.Private]
 * included: a channel can turn public again at any time, and one deliberate tap per channel
 * cannot trigger a rate limit (the foreground sweep still skips these on its own).
 */
private fun ChannelFetchStatus.isFailure(): Boolean = when (this) {
    ChannelFetchStatus.Error,
    ChannelFetchStatus.RateLimited,
    ChannelFetchStatus.ParseFailure,
    ChannelFetchStatus.NotFound,
    ChannelFetchStatus.Private -> true
    ChannelFetchStatus.Idle,
    ChannelFetchStatus.Loading,
    ChannelFetchStatus.Ok -> false
}

/**
 * Unread posts stored above the channel's local read cursor, as the signed-in list's pill.
 * Muted for a channel hidden from the feed.
 */
@Composable
private fun UnreadBadge(count: Int, muted: Boolean) {
    val container = if (muted) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.primary
    val content = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onPrimary
    val description = pluralStringResource(R.plurals.channels_unread_count, count, count)
    Box(
        modifier = Modifier
            .heightIn(min = 20.dp)
            .widthIn(min = 20.dp)
            .clip(CircleShape)
            .background(container)
            .padding(horizontal = 6.dp)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (count > MAX_BADGE) "$MAX_BADGE+" else count.toString(),
            style = MaterialTheme.typography.labelSmall.tabularFigures(),
            fontWeight = FontWeight.SemiBold,
            color = content,
        )
    }
}

private const val MAX_BADGE = 999
private const val LARGE_FONT_SCALE = 1.3f

/** The time label stops growing at 1.3× font scale so it can't squeeze the name (signed-in rule). */
private const val METADATA_MAX_FONT_SCALE = 1.3f

/** Shrinks this style's sp size so its rendered size never exceeds [maxScale] × nominal. */
@Composable
private fun TextStyle.capFontScale(maxScale: Float): TextStyle {
    val fontScale = LocalDensity.current.fontScale
    if (fontScale <= maxScale || !fontSize.isSp) return this
    return copy(fontSize = (fontSize.value * maxScale / fontScale).sp)
}

/**
 * Canvas and row tiles of the signed-in Channels list: tiles a step lighter than the canvas in
 * the light theme, a step above it in the dark one.
 */
@Composable
private fun guestChannelsCanvasColor(): Color =
    if (LocalHortayDarkTheme.current) MaterialTheme.colorScheme.background
    else MaterialTheme.colorScheme.surfaceContainerLow

@Composable
private fun guestChannelsRowColor(): Color =
    if (LocalHortayDarkTheme.current) MaterialTheme.colorScheme.surfaceContainer
    else MaterialTheme.colorScheme.surfaceContainerLowest

/**
 * A guest channel's avatar: the t.me CDN photo over Telegram's letter avatar, coloured by
 * Telegram's default for the channel's real id ([channelId], learnt from its page) — a
 * colour the channel picked itself isn't on the channel list's data, so it isn't shown
 * here; without an id yet the colour comes from the name.
 */
@Composable
private fun ChannelAvatar(name: String, avatarUrl: String?, channelId: Long?) {
    val nameColor = remember(channelId) { channelId?.let(PeerNameColor::defaultForChannelId) }
    TdAvatar(
        name = name,
        thumb = null,
        fileId = null,
        size = 48.dp,
        remoteUrl = avatarUrl,
        nameColor = nameColor,
    )
}

