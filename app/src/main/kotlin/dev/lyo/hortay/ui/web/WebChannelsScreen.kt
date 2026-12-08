package dev.lyo.hortay.ui.web

import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import dev.lyo.hortay.ui.channels.topicTally
import dev.lyo.hortay.ui.channels.TopicFilterChips
import dev.lyo.hortay.ui.channels.ChannelTopicPicker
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
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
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
import dev.lyo.hortay.ui.channels.ChannelSectionHeader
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
 * [SegmentedListItem] rows with a 48dp [TdAvatar] in the leading slot and a per-channel
 * status indicator folded into the supporting line.
 *
 * Unsubscribe affordance: explicit trailing `close` icon button on each row, plus
 * a confirmation dialog. Long-press alone was discoverability-hostile. *
 * Sections ([partitionGuestChannels]): followed channels, then "Other" — channels left
 * after unsubscribing or only seen through a forward or a link — collapsed by default,
 * each with a single "subscribe again" action.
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

    // Followed channels first; "Other" holds the rest of web.db's channel table (left after
    // unsubscribing, or only seen through a forward or a link), collapsed by default.
    val sections = remember(channels) { partitionGuestChannels(channels) }
    // Topics: opt-in (Settings → Feed), classified offline from web.db while this tab is on
    // screen (ChannelTopicsHolder). Off: no chips and no long-press picker.
    val topicsEnabled by graph.settingsStore.channelTopics.collectAsStateWithLifecycle(initialValue = false)
    LaunchedEffect(graph) { graph.channelTopics.watchGuest() }
    val topicStore = graph.channelTopics.guest
    val storedTopicAssignments by topicStore.assignments.collectAsStateWithLifecycle()
    val topicAssignments = if (topicsEnabled) storedTopicAssignments else emptyMap()
    var topicFilterId by rememberSaveable { mutableStateOf<String?>(null) }
    // Topics sort the followed channels only, so a chip's count is the rows its list shows;
    // the "Other" section (not followed) is hidden while a topic is picked.
    val topicTally = remember(sections, topicAssignments) {
        topicTally(sections.following.map { WebPostAdapter.stableChatId(it.info.username) }, topicAssignments)
    }
    val activeTopic = topicTally.active(topicFilterId?.let(ChannelTopic::fromId))
    var topicPickFor by remember { mutableStateOf<ChannelEntry?>(null) }
    val subscribed = remember(sections, activeTopic, topicAssignments) {
        if (activeTopic == null) {
            sections.following
        } else {
            sections.following.filter {
                topicAssignments[WebPostAdapter.stableChatId(it.info.username)]?.topics?.contains(activeTopic) == true
            }
        }
    }
    val others = if (activeTopic == null) sections.other else emptyList()
    var otherExpanded by rememberSaveable { mutableStateOf(false) }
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
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        if (subscribed.isEmpty() && others.isEmpty()) {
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
            // Headers only when there is an "Other" section to tell apart.
            if (others.isNotEmpty() && subscribed.isNotEmpty()) {
                item(key = "section_following", contentType = "section_header") {
                    ChannelSectionHeader(
                        title = stringResource(R.string.web_channels_section_following),
                        count = subscribed.size,
                        modifier = Modifier.animateItem(),
                    )
                }
            }
            itemsIndexed(subscribed, key = { _, it -> it.info.username }) { index, entry ->
                val chatId = remember(entry.info.username) {
                    WebPostAdapter.stableChatId(entry.info.username)
                }
                ChannelRow(
                    entry = entry,
                    index = index,
                    count = subscribed.size,
                    isHidden = chatId in hiddenChatIds,
                    onClick = { onChannelClick(entry.info.username) },
                    onRetryClick = { graph.webFeedSource.retry(entry.info.username) },
                    onHideToggle = { scope.launch { graph.ignoredChannels.toggle(chatId) } },
                    onUnsubscribeClick = { pendingUnsubscribe = entry },
                    onLongClick = if (topicsEnabled) {
                        { topicPickFor = entry }
                    } else {
                        null
                    },
                )
            }
            if (others.isNotEmpty()) {
                item(key = "section_other", contentType = "section_header") {
                    ChannelSectionHeader(
                        title = stringResource(R.string.channels_section_other),
                        count = others.size,
                        expanded = otherExpanded,
                        onToggle = { otherExpanded = !otherExpanded },
                        modifier = Modifier.animateItem().padding(top = 8.dp),
                    )
                }
                if (otherExpanded) {
                    itemsIndexed(others, key = { _, other -> "other_${other.info.username}" }) { index, entry ->
                        OtherChannelRow(
                            entry = entry,
                            index = index,
                            count = others.size,
                            onClick = { onChannelClick(entry.info.username) },
                            onSubscribeClick = {
                                scope.launch {
                                    graph.webFeedSource.subscribeAndRefresh(entry.info.username, entry.info.title)
                                }
                            },
                            modifier = Modifier.animateItem(),
                        )
                    }
                }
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
 * Friendly empty-state for first-launch / fully-unsubscribed users. Replaces
 * the bare centered string ("Поки немає каналів") with a Material-3-shaped
 * card: a soft tinted icon disc, a title, an explanatory subtitle, and an
 * explicit "Add channel" CTA. The CTA duplicates the [WebModeScaffold] FAB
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
        Spacer(Modifier.size(8.dp))
        Text(
            text = stringResource(R.string.web_empty_channels_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ChannelRow(
    entry: ChannelEntry,
    index: Int,
    count: Int,
    isHidden: Boolean,
    onClick: () -> Unit,
    onRetryClick: () -> Unit,
    onHideToggle: () -> Unit,
    onUnsubscribeClick: () -> Unit,
    /** Long-press: pick the channel's topic; null while channel topics are off. */
    onLongClick: (() -> Unit)? = null,
) {
    val shapes = ListItemDefaults.segmentedShapes(
        index = index,
        count = count,
        defaultShapes = ListItemDefaults.shapes(),
    )
    SegmentedListItem(
        onClick = onClick,
        onLongClick = onLongClick,
        onLongClickLabel = if (onLongClick != null) stringResource(R.string.topic_pick_action) else null,
        shapes = shapes,
        leadingContent = {
            ChannelAvatar(name = entry.info.title, avatarUrl = entry.info.avatarUrl, channelId = entry.channelId)
        },
        supportingContent = { ChannelSubtitle(entry = entry) },
        trailingContent = {
            // Two icon buttons live in a Row inside the trailing slot. Retry
            // sits BEFORE close so the eye lands on "recover" before "remove"
            // for a row that's currently failing. While the fetch is in flight
            // (Loading) we swap the icon for a small spinner — same slot,
            // no layout shift. Tap target stays the full IconButton 48 dp so
            // the user doesn't have to aim at the 20 dp glyph.
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (entry.status.isRetryable()) {
                    IconButton(
                        onClick = onRetryClick,
                        enabled = entry.status != ChannelFetchStatus.Loading,
                    ) {
                        if (entry.status == ChannelFetchStatus.Loading) {
                            LoadingIndicator(modifier = Modifier.size(20.dp))
                        } else {
                            Symbol(
                                name = "refresh",
                                contentDescription = stringResource(
                                    R.string.web_retry_for,
                                    entry.info.title,
                                ),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                size = 20.dp,
                            )
                        }
                    }
                }
                // The label names the action a tap performs; the state rides along as
                // the state description, so a screen reader hears both ("Show X in
                // feed, Hidden from feed") instead of inferring one from the other.
                val visibilityState = stringResource(
                    if (isHidden) R.string.channels_hidden_label else R.string.channels_shown_in_feed,
                )
                IconButton(
                    onClick = onHideToggle,
                    modifier = Modifier.semantics { stateDescription = visibilityState },
                ) {
                    // Hide-from-feed toggle. Tinted primary when active so the
                    // user can scan a long list and see at a glance which
                    // channels they've muted out of the merged feed.
                    Symbol(
                        name = if (isHidden) "visibility_off" else "visibility",
                        contentDescription = stringResource(
                            if (isHidden) R.string.channels_unhide_from_feed_for
                            else R.string.channels_hide_from_feed_for,
                            entry.info.title,
                        ),
                        tint = if (isHidden) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        size = 20.dp,
                    )
                }
                IconButton(onClick = onUnsubscribeClick) {
                    // Channel-aware Talkback label. "Unsubscribe" alone gave a
                    // user with N rows N identical-sounding buttons in row order
                    // — they had to land focus elsewhere first to discover which
                    // channel each one targeted. Now reads "Unsubscribe from <name>".
                    Symbol(
                        name = "close",
                        contentDescription = stringResource(
                            R.string.web_unsubscribe_from,
                            entry.info.title,
                        ),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        size = 20.dp,
                    )
                }
            }
        },
        content = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = entry.info.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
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
                if (isHidden) {
                    // Inline "hidden from feed" marker next to the title, matching the
                    // authed channels list (WS-F2). The trailing eye-off toggle already
                    // colours primary when hidden, but a list scanned top-to-bottom reads
                    // the title row first — the marker there makes the state glanceable
                    // without parsing the action column.
                    Spacer(Modifier.width(6.dp))
                    Symbol(
                        name = "visibility_off",
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        size = 14.dp,
                    )
                }
            }
        },
    )
}

/**
 * A channel in "Other": seen or once followed, not followed now. Plain row with one trailing
 * action — follow it again; no hide toggle (it isn't in the feed) and no unsubscribe.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun OtherChannelRow(
    entry: ChannelEntry,
    index: Int,
    count: Int,
    onClick: () -> Unit,
    onSubscribeClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SegmentedListItem(
        onClick = onClick,
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count, defaultShapes = ListItemDefaults.shapes()),
        modifier = modifier,
        leadingContent = {
            ChannelAvatar(name = entry.info.title, avatarUrl = entry.info.avatarUrl, channelId = entry.channelId)
        },
        supportingContent = {
            Text(
                text = "@${entry.info.username}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailingContent = {
            IconButton(onClick = onSubscribeClick) {
                Symbol(
                    name = "add",
                    contentDescription = stringResource(R.string.web_subscribe_to, entry.info.title),
                    tint = MaterialTheme.colorScheme.primary,
                    size = 22.dp,
                )
            }
        },
        content = {
            Text(
                text = entry.info.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

/**
 * Retryable means "show the refresh affordance on the row". Manual retry now
 * covers every failure state, including [ChannelFetchStatus.NotFound] and
 * [ChannelFetchStatus.Private]: a channel can flip back to public at any time
 * (the original "no amount of client-side retry will change them" assumption
 * stops holding the moment the owner toggles visibility), and the auto-retry
 * skipper still keeps these out of the foreground sweep — only an explicit
 * tap pokes them. One deliberate user tap per channel cannot trigger a
 * FLOOD_WAIT, so the previous "learned helplessness" concern is outweighed by
 * the dead-channel-forever cost.
 *
 * [ChannelFetchStatus.Loading] stays here so the row keeps the same slot for
 * a spinner mid-fetch — flipping the icon between spinner and refresh without
 * removing the trailing IconButton from the layout avoids a width recalc.
 */
private fun ChannelFetchStatus.isRetryable(): Boolean = when (this) {
    ChannelFetchStatus.Error,
    ChannelFetchStatus.RateLimited,
    ChannelFetchStatus.ParseFailure,
    ChannelFetchStatus.NotFound,
    ChannelFetchStatus.Private,
    ChannelFetchStatus.Loading -> true
    ChannelFetchStatus.Idle,
    ChannelFetchStatus.Ok -> false
}

/**
 * Single-line subtitle that folds the live fetch status into the `@handle ·`
 * line instead of stacking a third row beneath it. The previous design painted
 * a separate [StatusBadge] under the subtitle — visually that read as part of
 * the channel's identifier ("@telegramtips connection error" wrapping as one
 * caption) instead of a transient sync state, and ate vertical space on every
 * row regardless of whether the channel was healthy. Folding gives one line
 * with a clear hierarchy: handle first, then status (when present), then
 * subscriber count (when known and no status is interesting).
 *
 * When the channel has a status worth surfacing AND no subscriber count yet
 * (first-fetch failure), the status replaces what would otherwise be a bare
 * `@handle` line. When subscribers are known from a previous successful fetch,
 * the status STILL wins over them — a stale "11.6M subscribers" sitting next
 * to a fresh "не вдалося оновити" reads as contradictory; the freshness of
 * the failure is what the user needs to act on.
 */
@Composable
private fun ChannelSubtitle(entry: ChannelEntry) {
    val statusRes = entry.status.subtitleStringRes()
    val statusLine = statusRes?.let { stringResource(it) }
    val subscriberLine = entry.info.subscribers?.let {
        stringResource(R.string.web_subscribers, it)
    }
    val tail = statusLine ?: subscriberLine
    val isError = statusLine != null && entry.status != ChannelFetchStatus.Loading
    val text = buildString {
        append("@${entry.info.username}")
        if (tail != null) {
            append(" · ")
            append(tail)
        }
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (isError) MaterialTheme.colorScheme.error
        else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

private fun ChannelFetchStatus.subtitleStringRes(): Int? = when (this) {
    ChannelFetchStatus.Idle, ChannelFetchStatus.Ok -> null
    ChannelFetchStatus.Loading -> R.string.web_status_loading
    ChannelFetchStatus.Error -> R.string.web_status_error
    ChannelFetchStatus.RateLimited -> R.string.web_status_rate_limited
    ChannelFetchStatus.NotFound -> R.string.web_status_not_found
    ChannelFetchStatus.Private -> R.string.web_status_private
    ChannelFetchStatus.ParseFailure -> R.string.web_status_parse_failure
}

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

