@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.web

import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.data.web.OlderPageResult
import dev.lyo.hortay.ui.theme.HortaySpacing
import dev.lyo.hortay.ui.timeline.shouldLoadOlder
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.rememberCoroutineScope
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.AppGraph
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import dev.lyo.hortay.ui.timeline.rememberGuestReactionNudge
import dev.lyo.hortay.R
import dev.lyo.hortay.data.FeedOrder
import dev.lyo.hortay.data.bookmarkKey
import dev.lyo.hortay.data.isUnreadIn
import dev.lyo.hortay.ui.timeline.alignedScrollOffset
import dev.lyo.hortay.ui.timeline.reverseLayout
import dev.lyo.hortay.data.web.WebPostAdapter
import dev.lyo.hortay.ui.media.LocalMediaViewer
import dev.lyo.hortay.ui.timeline.ChannelHeaderAvatar
import dev.lyo.hortay.ui.timeline.ChannelHeaderBar
import dev.lyo.hortay.ui.timeline.ChannelSearchBar
import dev.lyo.hortay.ui.timeline.ChannelTopBarColumn
import dev.lyo.hortay.ui.timeline.LocalReadCursors
import dev.lyo.hortay.ui.timeline.PostCard
import dev.lyo.hortay.ui.timeline.PostInteractions
import dev.lyo.hortay.ui.timeline.FeedItem
import dev.lyo.hortay.ui.timeline.openForwardSource
import dev.lyo.hortay.ui.timeline.rememberReadAckDwell
import dev.lyo.hortay.ui.timeline.FeedPostItem
import dev.lyo.hortay.ui.timeline.FeedViewOverlays
import dev.lyo.hortay.ui.timeline.feedPinchToSwitch
import dev.lyo.hortay.ui.timeline.rememberFeedRowActions
import dev.lyo.hortay.ui.timeline.rememberFeedRowContext
import dev.lyo.hortay.ui.timeline.rememberFeedViewController
import dev.lyo.hortay.data.FeedViewScope
import dev.lyo.hortay.ui.timeline.rememberFeedExpansion
import dev.lyo.hortay.ui.timeline.ReplyPeekSheet
import dev.lyo.hortay.ui.timeline.ReplyStyle
import dev.lyo.hortay.ui.timeline.openFor
import dev.lyo.hortay.ui.timeline.rememberReplyPeekState
import dev.lyo.hortay.ui.timeline.CHANNEL_HIGHLIGHT_DURATION_MS
import dev.lyo.hortay.ui.timeline.ChannelJumpButton
import dev.lyo.hortay.ui.timeline.JUMP_BUTTON_MIN_INDEX
import dev.lyo.hortay.ui.timeline.ReturnPoint
import dev.lyo.hortay.ui.timeline.feedKey
import dev.lyo.hortay.ui.timeline.rememberPendingScrollToMessage
import dev.lyo.hortay.ui.timeline.quoteMarksLanding
import dev.lyo.hortay.ui.timeline.scrollToTopAligned
import dev.lyo.hortay.data.web.AroundResult
import dev.lyo.hortay.data.UserMessageBus
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.rememberSaveable
import dev.lyo.hortay.ui.actions.PostActions
import dev.lyo.hortay.data.isUnplayableVideo
import dev.lyo.hortay.ui.report.GuestReportDelegator
import dev.lyo.hortay.ui.report.ReportInstructionDialog

/**
 * Guest-mode single-channel view. Mirrors the TDLib-mode
 * [dev.lyo.hortay.ui.timeline.ChannelScreen] architecturally (dedicated screen,
 * not a feed filter) but with a much lighter feature set because the guest data
 * path is intrinsically simpler:
 *
 *   - Older history pages in as the reader nears the older edge, like the TDLib
 *     channel: [dev.lyo.hortay.data.web.WebFeedSource.loadOlder] fetches the t.me/s/
 *     page before the oldest stored post. Sweeps only keep each channel's newest
 *     page, so without it the screen ended at whatever they had stored. See
 *     [OlderHistoryEdge] for the trigger and the edge row.
 *   - Search inside the channel runs on t.me ([WebChannelSearchViewModel]), so it finds posts
 *     the app never loaded; the cross-channel [WebSearchScreen] covers stored posts only.
 *   - A title tap opens the channel's info card ([WebChannelInfoSheet]), as in the
 *     signed-in channel: what the t.me/s/ page told us about the channel, plus its
 *     actions (bell, link, share, hide, unsubscribe, report, the stored-media grid).
 *     The bell also stays in the header ([WebChannelNotifyButton]).
 *
 * Header chrome and avatar rendering are shared with the TDLib mode via
 * [ChannelHeaderBar] + [ChannelHeaderAvatar.WebUrl] — visual identity stays
 * in lockstep across modes so the user sees one consistent vocabulary.
 *
 * Data source: reads posts via [dev.lyo.hortay.data.web.WebRepository.observeFeedByChannel]
 * (per-channel DAO) rather than filtering the global feed StateFlow. The global
 * feed is `LIMIT 1000` across every subscribed channel; for a low-volume channel
 * sitting under several high-volume ones the slice would tail off well before
 * the channel's actual local history ended, and the user would silently see a
 * truncated view of their own subscribed channel. Per-channel queries hit the
 * `(channel_username, published_at_ms DESC)` composite index and return the
 * full per-channel slice up to the same 1000-row cap.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebChannelScreen(
    username: String,
    graph: AppGraph,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    /**
     * Called when the user taps a post body in guest mode. Comments aren't
     * available without a TDLib session (no [dev.lyo.hortay.data.CommentsRepository]),
     * so the host scaffold surfaces a snackbar instead of opening a dead screen.
     */
    onPostClick: (dev.lyo.hortay.data.TimelinePost) -> Unit = {},
    /**
     * Per-user feed ordering, from [dev.lyo.hortay.data.SettingsStore.feedOrder].
     * Mirrors the contract of the TDLib-mode ChannelScreen — OldestUnreadFirst
     * flips the channel into the reverse-feed layout (asc-by-date, read above
     * unread) and the cold-entry effect below lands the user at the read→unread
     * boundary so the channel opens "where you left off".
     */
    feedOrder: FeedOrder = FeedOrder.OldestUnreadFirst,
    /**
     * Post to land on (from [dev.lyo.hortay.data.nav.WebChannelKey.targetMessageId]): the
     * screen opens top-aligned on it with the highlight, loading the one t.me/s/ page that
     * ends at it when it isn't stored, instead of at the read boundary. Null = usual landing.
     */
    targetMessageId: Long? = null,
    /**
     * Opens another channel (forward source, cross-channel reply quote). Same contract as
     * the guest feed's `onChannelOpen`: [WebModeScaffold] drills into a followed channel
     * and falls back to the public t.me page for one the user doesn't follow.
     */
    onChannelOpen: (chatId: Long, messageId: Long?) -> Unit = { _, _ -> },
    /**
     * "Report" from the post menu — [WebModeScaffold] routes it through the same
     * [dev.lyo.hortay.ui.report.GuestReportDelegator] path the guest feed uses.
     */
    onReportClick: (dev.lyo.hortay.data.TimelinePost) -> Unit = {},
    /**
     * Opens the post screen as a hero from the card's on-screen top Y — the same contract
     * as the TDLib ChannelScreen's `onShowFullPost`. Non-null makes a body tap open the post
     * (and lets clamped cards collapse expandable quotes); null keeps [onPostClick]. "Show
     * more" expands the body in place either way.
     */
    onShowFullPost: ((dev.lyo.hortay.data.TimelinePost, Int) -> Unit)? = null,
    /**
     * Opens the channel's media grid ([WebChannelMediaScreen]) from the info card. Null
     * hides the card's Media tile.
     */
    onOpenMedia: (() -> Unit)? = null,
) {
    val bookmarks = graph.bookmarkStore
    val perChannelPosts by remember(username) {
        graph.webRepository.observeFeedByChannel(username)
    }.collectAsStateWithLifecycle(initialValue = persistentListOf())
    val channels by graph.webFeedSource.channels.collectAsStateWithLifecycle()
    val bookmarkedKeys by bookmarks.bookmarks.collectAsStateWithLifecycle(initialValue = emptySet())
    val viewer = LocalMediaViewer.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()

    val chatId = remember(username) { WebPostAdapter.stableChatId(username) }
    val channelEntry = remember(channels, username) {
        channels.firstOrNull { it.info.username.equals(username, ignoreCase = true) }
    }
    val channelInfo = channelEntry?.info
    // The reader has this channel's posts in front of them: its new-post notification goes,
    // and what is stored counts as notified.
    LaunchedEffect(username) { graph.webNotifyCoordinator.onChannelOpened(username) }
    // Already filtered at the SQL layer to channel_username = :username and sorted
    // newest-first; FeedOrder only flips `reverseLayout`.
    val orderedPosts = perChannelPosts

    val listState = rememberLazyListState()

    val search: WebChannelSearchViewModel = viewModel(
        key = "guest-search:$username",
        factory = remember(graph, username) {
            viewModelFactory {
                initializer {
                    WebChannelSearchViewModel(
                        stored = { query -> graph.webRepository.searchChannel(username, query) },
                        remote = { query, before -> graph.webFeedSource.searchChannel(username, query, before) },
                    )
                }
            }
        },
    )
    val searchActive by search.active.collectAsStateWithLifecycle()
    val searchState by search.state.collectAsStateWithLifecycle()
    // One scroll position per query: another search starts at its newest match.
    val searchListState = rememberSaveable(searchState.query, saver = LazyListState.Saver) { LazyListState() }
    BackHandler(enabled = searchActive) { search.setActive(false) }

    // Cold-entry scroll for OldestUnreadFirst (chat-app idiom). Same contract
    // and same descending+reverseLayout model as ChannelScreen: data is newest-
    // first (index 0), the LazyColumn flips to reverseLayout so newest sits at
    // the bottom. Fires once per WebChannelScreen instance, only when the
    // LazyListState is at its default 0/0 (respect any saveable restore from a
    // drill-out/drill-in). Boundary picker: the OLDEST unread per
    // [LocalReadCursors] = the highest-index unread = indexOfLast (the resume
    // boundary); fallback to index 0 (newest, at the bottom under reverseLayout)
    // when caught up. Guest mode has no per-channel async load step, so we wait
    // only for the list to become non-empty.
    val cursorHolder = LocalReadCursors.current
    val orderedPostsState = rememberUpdatedState(orderedPosts)
    LaunchedEffect(chatId, feedOrder) {
        if (feedOrder != FeedOrder.OldestUnreadFirst) return@LaunchedEffect
        // A target post owns the landing (see the jump block below).
        if (targetMessageId != null) return@LaunchedEffect
        if (listState.firstVisibleItemIndex != 0 ||
            listState.firstVisibleItemScrollOffset != 0
        ) {
            return@LaunchedEffect
        }
        snapshotFlow { orderedPostsState.value.size }.first { it > 0 }
        if (listState.isScrollInProgress) return@LaunchedEffect
        if (listState.firstVisibleItemIndex != 0 ||
            listState.firstVisibleItemScrollOffset != 0
        ) {
            return@LaunchedEffect
        }
        val items = orderedPostsState.value
        val cursors = cursorHolder.snapshot()
        val boundary = items.indexOfLast { it.isUnreadIn(cursors) }
        val target = if (boundary >= 0) boundary else 0
        if (target > 0) {
            // Bring the boundary on-screen, then align it. Under reverseLayout a
            // plain scrollToItem leaves the boundary glued to the viewport's
            // BOTTOM edge with the unread queue stranded off-screen below it;
            // re-reading layoutInfo after the first scroll gives the measured
            // height alignedScrollOffset needs to centre it (or top-align a post
            // taller than the viewport).
            listState.scrollToItem(target)
            val info = listState.layoutInfo
            val item = info.visibleItemsInfo.firstOrNull { it.index == target }
            if (item != null) {
                listState.scrollToItem(
                    target,
                    alignedScrollOffset(
                        viewport = info.viewportEndOffset - info.viewportStartOffset,
                        itemSize = item.size,
                        reverseLayout = info.reverseLayout,
                    ),
                )
            }
        }
    }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(rememberTopAppBarState())
    val onPostClickState = rememberUpdatedState(onPostClick)
    val onChannelOpenState = rememberUpdatedState(onChannelOpen)
    val onReportClickState = rememberUpdatedState(onReportClick)
    val onShowFullState = rememberUpdatedState(onShowFullPost)
    val context = LocalContext.current

    // Rows wrapped as [FeedItem.Post] so the shared [rememberReadAckDwell] can match
    // LazyColumn keys against them — the LazyColumn below keys on [FeedItem.key] too.
    // Guest posts never carry a media-album id ([WebPostAdapter] sets 0), so the key
    // is the per-post `post_<chatId>_<id>` form and stays unique.
    val feedItems = remember(orderedPosts) { orderedPosts.map { FeedItem.Post(it) } }

    // Read-ack dwell, shared with the guest feed and the TDLib channel screen: same
    // visibility gates (60 % on screen, list idle, lifecycle RESUMED) and dwell. A
    // guest read is a local cursor bump — [WebRepository.markChannelRead] MAX-clamps
    // the channel's row to the highest seq seen, which clears the unread strip via
    // [LocalReadCursors]. Every post here belongs to [username], so the batch maps to
    // one cursor write. [WebReadAck] also hands the read posts to the view reporter, the
    // same way the guest feed does.
    val markAsRead: suspend (List<dev.lyo.hortay.data.TimelinePost>) -> Unit =
        remember(graph.webReadAck, username) {
            { batch -> graph.webReadAck.onRead(batch, channel = username) }
        }
    val ackedRead = rememberReadAckDwell(
        listState = listState,
        displayedItems = feedItems,
        ackKey = chatId,
        markAsRead = markAsRead,
        scope = scope,
    )
    // Explicit-tap ack (media, open in Telegram, post body) — same as the feed: an
    // action on a post is an unambiguous "I read this", and it suppresses the next
    // dwell pass for that post through the shared dedup set.
    // Not from search results: the cursor covers everything below a post, so opening one match
    // would mark the unread posts the reader never saw.
    val markPostReadState = rememberUpdatedState({ post: dev.lyo.hortay.data.TimelinePost ->
        if (!searchActive && ackedRead.add(post.chatId to post.id)) {
            scope.launch { markAsRead(listOf(post)) }
        }
    })

    val guestReactionNudge = rememberGuestReactionNudge()
    // A reply quote peeks at its parent first ([ReplyPeekSheet]): stored, or read (not stored)
    // from the one t.me/s/ page that ends at it ([dev.lyo.hortay.data.web.WebFeedSource.peekPost]).
    val replyPeek = rememberReplyPeekState(
        loader = { cid, mid -> graph.webFeedSource.peekPost(cid, mid) },
    )

    // In-channel jumps, the guest side of ChannelScreen's: the nav key's target and a
    // same-channel reply's "Go to post" both go through [jumpWithinChannel]. It first makes
    // sure the post is stored — at once when it is, otherwise from the one t.me/s/ page that
    // ends at it ([dev.lyo.hortay.data.web.WebFeedSource.loadAround]) — and learns the ROW
    // that shows it (an album member's row is the album's first id). Only then does
    // [pendingScrollToMessage] hand that row to the shared resolver, which top-aligns and
    // highlights it. A landed reply jump records the post it was tapped on ([returnStack])
    // so the corner button steps back one jump per tap; a target that doesn't resolve
    // leaves no entry and says why.
    var highlightedPostKey by remember(chatId) { mutableStateOf<Pair<Long, Long>?>(null) }
    LaunchedEffect(highlightedPostKey) {
        if (highlightedPostKey == null) return@LaunchedEffect
        kotlinx.coroutines.delay(CHANNEL_HIGHLIGHT_DURATION_MS)
        highlightedPostKey = null
    }
    var pendingScrollToMessage by remember(chatId) { mutableStateOf<Pair<Long, Long>?>(null) }
    // A jump that can't land says why: gone, rate limit or offline.
    val postJumpMiss: (AroundResult) -> Unit = { result ->
        graph.userMessages.post(context.resources.getString(result.missText), UserMessageBus.Severity.Info)
    }
    val returnStack = remember(chatId) { mutableStateListOf<ReturnPoint>() }
    var pendingJumpFrom by remember(chatId) { mutableStateOf<ReturnPoint?>(null) }
    val jumpJob = remember(chatId) { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    val jumpWithinChannel: (messageId: Long, from: ReturnPoint?) -> Unit = { messageId, from ->
        // The post is in the channel's own list, which the search covers.
        search.setActive(false)
        jumpJob[0]?.cancel()
        jumpJob[0] = scope.launch {
            when (val found = graph.webFeedSource.loadAround(username, messageId)) {
                is AroundResult.Found -> {
                    pendingJumpFrom = from
                    pendingScrollToMessage = chatId to found.seq
                }
                else -> postJumpMiss(found)
            }
        }
    }
    // The key's target lands once per screen — not again after a configuration change.
    var targetHandled by rememberSaveable(chatId) { mutableStateOf(false) }
    LaunchedEffect(chatId, targetMessageId) {
        if (targetMessageId != null && !targetHandled) {
            targetHandled = true
            jumpWithinChannel(targetMessageId, null)
        }
    }
    rememberPendingScrollToMessage(
        displayedItems = feedItems,
        pendingTarget = pendingScrollToMessage,
        // [jumpWithinChannel] stored the row already; this only waits for the list to show it.
        loadHistoryAround = { _, _ -> true },
        onLanded = { cid, mid, idx ->
            listState.scrollToTopAligned(idx)
            // After the scroll, so the fade plays on screen.
            if (!quoteMarksLanding(feedItems.getOrNull(idx), cid)) highlightedPostKey = cid to mid
            pendingJumpFrom?.let { returnStack += it }
            pendingJumpFrom = null
            pendingScrollToMessage = null
        },
        onMissed = {
            pendingJumpFrom = null
            pendingScrollToMessage = null
            postJumpMiss(AroundResult.NotFound)
        },
    )
    val interactions = remember(viewer, bookmarks, chatId, uriHandler, guestReactionNudge, context, replyPeek) {
        PostInteractions(
            onReactionToggle = { _, _ -> guestReactionNudge() },
            onMediaClick = { post, idx ->
                markPostReadState.value(post)
                // Unplayable videos ("Media is too big" posts where t.me drops the
                // <video src>) go straight to Telegram, as in the guest feed — the
                // viewer would otherwise open on an empty URL and spin forever.
                val items = (post.content as? dev.lyo.hortay.data.PostContent.PhotoAlbum)?.items.orEmpty()
                if (items.getOrNull(idx)?.isUnplayableVideo == true) {
                    scope.launch { PostActions.openInTelegram(context, null, post) }
                } else {
                    viewer.openFor(post.content, idx)
                }
            },
            // Same-channel header tap inside a post is a no-op — we're already
            // here. Cross-channel jumps in guest mode go through the URI handler
            // (no in-app channel-screen drill for arbitrary handles yet).
            onChannelClick = { post ->
                if (post.chatId != chatId) {
                    val handle = post.senderHandle?.removePrefix("@")
                    if (!handle.isNullOrBlank()) {
                        uriHandler.openUri("https://t.me/${handle}")
                    }
                }
            },
            onForwardSourceClick = { post ->
                openForwardSource(
                    post,
                    openChannel = { id, at -> onChannelOpenState.value(id, at) },
                    openUri = uriHandler::openUri,
                )
            },
            onQuotedSourceClick = { post ->
                post.reply?.let { r ->
                    val jump: () -> Unit = {
                        if (r.replyToChatId == chatId) {
                            // Same channel: land on the replied-to post (stored, or from the
                            // page ending at it) and remember this post as the way back.
                            jumpWithinChannel(
                                r.replyToMessageId,
                                ReturnPoint(key = post.feedKey(), offset = null, messageId = post.id),
                            )
                        } else {
                            onChannelOpenState.value(r.replyToChatId, r.replyToMessageId)
                        }
                    }
                    if (!replyPeek.openFor(post, orderedPostsState.value, jump)) jump()
                }
            },
            onBookmarkClick = { post ->
                scope.launch {
                    if (post.bookmarkKey() in bookmarkedKeys ||
                        graph.storeBeforeSaving(username, post, context.resources)
                    ) {
                        bookmarks.toggle(post)
                    }
                }
            },
            isBookmarked = { post -> post.bookmarkKey() in bookmarkedKeys },
            // Guest mode has no ChannelDirectory: PostActions builds the t.me link by hand.
            onShareClick = { post -> scope.launch { PostActions.share(context, null, post) } },
            onCopyClick = { post -> PostActions.copyText(context, post) },
            onCopyLinkClick = { post -> scope.launch { PostActions.copyLink(context, null, post) } },
            onOpenClick = { post ->
                markPostReadState.value(post)
                scope.launch { PostActions.openInTelegram(context, null, post) }
            },
            onReportClick = { post -> onReportClickState.value(post) },
            // Guest delegation (Telegram app or t.me) is always available.
            canReport = { true },
            // Wire post-body tap through to the scaffold so it can show the
            // "коментарі недоступні" snackbar. Without this, tapping the body
            // is silently dead (the default no-op).
            onPostClick = { post ->
                markPostReadState.value(post)
                onPostClickState.value(post)
            },
            onShowFull = onShowFullPost?.let {
                { post: dev.lyo.hortay.data.TimelinePost, topY: Int ->
                    markPostReadState.value(post)
                    onShowFullState.value?.invoke(post, topY)
                }
            },
            // A row's mark-read swipe reads the whole channel: the local cursor moves to the
            // newest post loaded here (markChannelRead MAX-clamps), as Telegram's chat swipe.
            onMarkRead = { post ->
                markPostReadState.value(orderedPostsState.value.maxByOrNull { it.id } ?: post)
            },
        )
    }

    // The channel screens' shared feed view (same scope as the signed-in channel screen).
    val feedView = rememberFeedViewController(graph.settingsStore, FeedViewScope.CHANNEL, listState)
    val rowActions = rememberFeedRowActions(
        interactions = interactions,
        // The mark-read swipe reads the whole channel; a list of matches is not the place for it.
        swipeEnabled = !searchActive,
        onSwipeUsed = feedView.markSwipeHintSeen,
    )

    val olderHistory = rememberOlderHistory(username = username, graph = graph, listState = listState)

    var infoSheetVisible by remember(username) { mutableStateOf(false) }
    var reportInstructionVisible by remember { mutableStateOf(false) }

    val title = channelInfo?.title?.takeIf { it.isNotBlank() } ?: "@$username"
    val subtitle = channelInfo?.subscribers
        ?.let { stringResource(R.string.web_subscribers, it) }
        ?: "@$username"

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            // Wrap ChannelHeaderBar in [ChannelTopBarColumn] the same way TDLib-mode
            // ChannelScreen does. ChannelHeaderBar itself passes
            // windowInsets = WindowInsets(0,0,0,0) so it can be hosted inside
            // surfaces that own the system-bar inset themselves; the wrapper owns
            // the inset (without it the title row overlaps the status-bar clock)
            // AND the scroll edge under the header (guest parity).
            ChannelTopBarColumn(scrollBehavior = scrollBehavior) {
                Crossfade(
                    targetState = searchActive,
                    animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                    label = "channel-bar-search-swap",
                ) { searching ->
                    if (searching) {
                        val query by search.query.collectAsStateWithLifecycle()
                        ChannelSearchBar(
                            query = query,
                            onQueryChange = search::setQuery,
                            onClose = { search.setActive(false) },
                            scrollBehavior = scrollBehavior,
                        )
                    } else {
                        ChannelHeaderBar(
                            titleText = title,
                            subtitleText = subtitle,
                            avatar = ChannelHeaderAvatar.WebUrl(
                                url = channelInfo?.avatarUrl,
                                name = title,
                            ),
                            onBack = onBack,
                            onTitleTap = { infoSheetVisible = true },
                            scrollBehavior = scrollBehavior,
                            actions = {
                                IconButton(onClick = { search.setActive(true) }) {
                                    Symbol(name = "search", contentDescription = stringResource(R.string.action_search))
                                }
                                // Only for a followed channel: unsubscribing clears the bell.
                                if (channelEntry?.isSubscribed == true) {
                                    WebChannelNotifyButton(
                                        username = username,
                                        notifyOn = channelEntry.notify,
                                        graph = graph,
                                    )
                                }
                            },
                        )
                    }
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        val mergedPadding = PaddingValues(
            top = padding.calculateTopPadding(),
            bottom = padding.calculateBottomPadding() + contentPadding.calculateBottomPadding(),
        )
        // In-place "Show more" state per row, above the lazy rows (see [FeedExpansion]).
        val feedExpansion = rememberFeedExpansion(listState)
        val rowContext = rememberFeedRowContext(
            view = feedView.view,
            actions = rowActions,
            interactions = interactions,
            expansion = feedExpansion,
            centeredItemKey = null,
            showChannel = false,
        )
        if (searchActive) {
            WebChannelSearchResults(
                state = searchState,
                listState = searchListState,
                contentPadding = mergedPadding,
                onLoadOlder = search::loadOlder,
                onRetry = search::retry,
                contentType = rowContext::contentTypeOf,
                modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            ) { rows, index ->
                val item = rows[index]
                FeedPostItem(
                    post = item.post,
                    rowKey = item.key,
                    context = rowContext,
                    dividerBelow = rowContext.dividerBelow(rows, index, reverseLayout = false),
                ) { rowInteractions ->
                    PostCard(post = item.post, interactions = rowInteractions, replyStyle = ReplyStyle.Line)
                }
            }
            return@Scaffold
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .feedPinchToSwitch(feedView.pinchEnabled, feedView.view, feedView.switchTo),
        ) {
            LazyColumn(
                state = listState,
                reverseLayout = feedOrder.reverseLayout,
                contentPadding = mergedPadding,
                // Same horizontal inset as the signed-in ChannelScreen body: the scaffolds above
                // pass zero content insets, so in landscape with 3-button navigation or a
                // short-edge cutout the posts would run under them. windowInsetsPadding skips
                // whatever an ancestor already consumed, so nothing is padded twice.
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            ) {
                // Keyed on [FeedItem.key] so the read-ack dwell above can match visible rows.
                itemsIndexed(
                    items = feedItems,
                    key = { _, item -> item.key },
                    contentType = { _, item -> rowContext.contentTypeOf(item) },
                ) { index, item ->
                    val post = item.post
                    // Same row path as the signed-in feed and channel ([FeedPostItem]): a tap
                    // opens the post as a hero from the card's top, or keeps onPostClick when
                    // there's no hero handler; "Show more" expands in place either way.
                    FeedPostItem(
                        post = post,
                        rowKey = item.key,
                        context = rowContext,
                        highlighted = highlightedPostKey?.let { (cid, mid) -> post.chatId == cid && post.id == mid } == true,
                        dividerBelow = rowContext.dividerBelow(feedItems, index, reverseLayout = false),
                    ) { rowInteractions ->
                        PostCard(post = post, interactions = rowInteractions, replyStyle = ReplyStyle.Line)
                    }
                }
                // Data is newest-first, so the last item is the older edge in both feed orders
                // (reverseLayout draws it at the top). Older pages land above this row's index,
                // away from the first visible item LazyColumn anchors on, so nothing jumps.
                if (olderHistory.state == OlderHistoryState.Loading || olderHistory.state == OlderHistoryState.Failed) {
                    item(key = OLDER_EDGE_KEY, contentType = OLDER_EDGE_KEY) {
                        OlderHistoryEdge(state = olderHistory.state, onRetry = olderHistory::load)
                    }
                }
            }
            FeedViewOverlays(
                controller = feedView,
                swipesEnabled = true,
                topInset = mergedPadding.calculateTopPadding() + 8.dp,
            )
            // Way back after a reply jump, or to the newest posts once a few posts away
            // from them — the signed-in channel's corner button.
            val farFromNewest by remember(listState) {
                derivedStateOf { listState.firstVisibleItemIndex > JUMP_BUTTON_MIN_INDEX }
            }
            val towardOlder by remember(listState, feedItems) {
                derivedStateOf {
                    val top = returnStack.lastOrNull() ?: return@derivedStateOf false
                    feedItems.indexOfFirst { it.key == top.key }.coerceAtLeast(0) > listState.firstVisibleItemIndex
                }
            }
            ChannelJumpButton(
                visible = returnStack.isNotEmpty() || farFromNewest,
                backCount = returnStack.size,
                pointsDown = feedOrder.reverseLayout != towardOlder,
                onClick = {
                    val target = returnStack.removeLastOrNull()
                    scope.launch {
                        val idx = target?.let { t -> feedItems.indexOfFirst { it.key == t.key } } ?: -1
                        when {
                            idx < 0 -> listState.scrollToItem(0)
                            target?.offset != null -> listState.scrollToItem(idx, target.offset)
                            else -> {
                                listState.scrollToTopAligned(idx)
                                target?.messageId?.let { highlightedPostKey = chatId to it }
                            }
                        }
                    }
                },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = mergedPadding.calculateBottomPadding() + 16.dp),
            )
        }
    }
    ReplyPeekSheet(state = replyPeek)

    if (infoSheetVisible) {
        // "Mark as read" only while a stored post sits above the channel's local cursor.
        val hasUnread = remember(orderedPosts) {
            val cursors = cursorHolder.snapshot()
            orderedPosts.any { it.isUnreadIn(cursors) }
        }
        val hasMedia = remember(orderedPosts) { hasGuestMedia(orderedPosts) }
        WebChannelInfoSheet(
            username = username,
            entry = channelEntry,
            graph = graph,
            onDismiss = { infoSheetVisible = false },
            onOpenMedia = onOpenMedia?.takeIf { hasMedia },
            // Same move as a row's mark-read swipe: the cursor goes to the newest stored post.
            onMarkRead = if (hasUnread) {
                { orderedPosts.maxByOrNull { it.id }?.let { markPostReadState.value(it) } }
            } else {
                null
            },
            onReport = {
                val outcome = graph.guestReportDelegator.report(channelUsername = username, postId = null)
                if (outcome == GuestReportDelegator.Outcome.OpenedTelegram ||
                    outcome == GuestReportDelegator.Outcome.OpenedWeb
                ) {
                    reportInstructionVisible = true
                }
            },
        )
    }
    if (reportInstructionVisible) {
        ReportInstructionDialog(onDismiss = { reportInstructionVisible = false })
    }
}

/** Why a post couldn't be reached. */
private val AroundResult.missText: Int
    get() = when (this) {
        AroundResult.RateLimited -> R.string.web_status_rate_limited
        AroundResult.Failed -> R.string.err_no_connection
        is AroundResult.Found, AroundResult.NotFound -> R.string.link_not_found
    }

/**
 * Saved lists the posts `web.db` holds, and a post found by t.me's channel search isn't one
 * yet: store it first (one page at most, no request for a post already stored). When it can't
 * be, the reader is told why and the answer is false.
 */
internal suspend fun AppGraph.storeBeforeSaving(
    username: String,
    post: dev.lyo.hortay.data.TimelinePost,
    resources: android.content.res.Resources,
): Boolean {
    val result = webFeedSource.loadAround(username, post.id)
    if (result is AroundResult.Found) return true
    userMessages.post(resources.getString(result.missText), UserMessageBus.Severity.Info)
    return false
}

/** Older-edge state of a guest channel screen. */
internal enum class OlderHistoryState { Idle, Loading, Failed, End }

/**
 * Drives [dev.lyo.hortay.data.web.WebFeedSource.loadOlder] for one screen. The request
 * itself runs on the feed source's scope, so leaving the screen only drops the wait;
 * [state] lives in composition and starts [OlderHistoryState.Idle] on every open — an
 * already-reached start of history answers End from the database without a request.
 */
@Stable
internal class OlderHistoryController(
    private val username: String,
    private val graph: AppGraph,
    private val scope: kotlinx.coroutines.CoroutineScope,
) {
    var state by mutableStateOf(OlderHistoryState.Idle)
        private set

    /** Starts a page unless one is loading or the start of history was reached. */
    fun load() {
        if (state == OlderHistoryState.Loading || state == OlderHistoryState.End) return
        state = OlderHistoryState.Loading
        scope.launch {
            state = when (graph.webFeedSource.loadOlder(username)) {
                is OlderPageResult.Loaded -> OlderHistoryState.Idle
                OlderPageResult.End -> OlderHistoryState.End
                OlderPageResult.RateLimited, OlderPageResult.Failed -> OlderHistoryState.Failed
            }
        }
    }
}

/**
 * Pages older history in when the reader comes within [OLDER_PAGINATION_THRESHOLD] rows
 * of the older edge — the same `shouldLoadOlder` trigger and threshold as the TDLib
 * ChannelScreen, so both modes start loading at the same point. Only from
 * [OlderHistoryState.Idle]: a failure waits for the edge row's Retry, never an automatic
 * loop, and the trigger re-arms only when the layout changes (a landed page, a scroll).
 */
@Composable
private fun rememberOlderHistory(
    username: String,
    graph: AppGraph,
    listState: LazyListState,
): OlderHistoryController {
    val scope = rememberCoroutineScope()
    val controller = remember(username, graph, scope) { OlderHistoryController(username, graph, scope) }
    LaunchedEffect(listState, controller) {
        snapshotFlow {
            val info = listState.layoutInfo
            Triple(
                info.totalItemsCount,
                info.visibleItemsInfo.firstOrNull()?.index ?: -1,
                info.visibleItemsInfo.lastOrNull()?.index ?: -1,
            )
        }
            .distinctUntilChanged()
            .collect { (total, first, last) ->
                if (first < 0) return@collect
                if (controller.state == OlderHistoryState.Idle &&
                    shouldLoadOlder(last, total, OLDER_PAGINATION_THRESHOLD)
                ) {
                    controller.load()
                }
            }
    }
    return controller
}

/**
 * The older-edge row: a loading indicator while a page is on its way, a Retry button
 * after a failure (rate limit included). Not composed at all when idle or at the start
 * of history, so the edge reads exactly like the TDLib channel's.
 */
@Composable
private fun OlderHistoryEdge(state: OlderHistoryState, onRetry: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(horizontal = HortaySpacing.lg, vertical = HortaySpacing.xs),
        contentAlignment = Alignment.Center,
    ) {
        if (state == OlderHistoryState.Failed) {
            TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(text = stringResource(R.string.web_channel_older_failed), textAlign = TextAlign.Center)
            }
        } else {
            LoadingIndicator(modifier = Modifier.size(32.dp))
        }
    }
}

private const val OLDER_EDGE_KEY = "older_edge"

/** Rows from the older edge that start the next page; matches the TDLib ChannelScreen. */
private const val OLDER_PAGINATION_THRESHOLD = 6
