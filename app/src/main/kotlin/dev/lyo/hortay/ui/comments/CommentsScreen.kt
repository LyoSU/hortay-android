@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.comments

import androidx.compose.runtime.CompositionLocalProvider
import dev.lyo.hortay.ui.components.rememberExpandedSheetState
import dev.lyo.hortay.data.ForwardOrigin
import dev.lyo.hortay.ui.text.LocalQuoteHighlight
import dev.lyo.hortay.ui.text.QuoteHighlights
import dev.lyo.hortay.ui.text.quoteRange
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentSet
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.ui.theme.HortayAlpha
import dev.lyo.hortay.ui.theme.HortaySpacing
import dev.lyo.hortay.ui.theme.mediaFrame
import dev.lyo.hortay.ui.theme.rememberPeerNameColor
import dev.lyo.hortay.ui.theme.LocalPostAccent
import dev.lyo.hortay.ui.theme.PeerAccent
import dev.lyo.hortay.ui.theme.rememberPeerAccent
import dev.lyo.hortay.ui.components.ACCENT_LINE_WIDTH
import dev.lyo.hortay.ui.components.AccentFrame
import dev.lyo.hortay.ui.components.AccentFrameDefaults
import dev.lyo.hortay.ui.components.rememberFrameAccent
import dev.lyo.hortay.ui.components.PremiumStatusBadge
import dev.lyo.hortay.ui.theme.HortayExpressive
import dev.lyo.hortay.ui.theme.asComposeShape
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import dev.lyo.hortay.R
import dev.lyo.hortay.data.AlbumItem
import dev.lyo.hortay.data.BookmarkStore
import dev.lyo.hortay.data.ChannelDirectory
import dev.lyo.hortay.data.bookmarkKey
import dev.lyo.hortay.ui.actions.PostActions
import dev.lyo.hortay.data.CommentsRepository
import dev.lyo.hortay.ui.media.dissolveOverlay
import dev.lyo.hortay.ui.media.dissolveSource
import dev.lyo.hortay.ui.media.rememberDissolveController
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.posts.PostsRepository
import dev.lyo.hortay.data.posts.RichFullFetchStatus
import dev.lyo.hortay.ui.rich.RichPartialFooter
import dev.lyo.hortay.data.ReactionItem
import dev.lyo.hortay.data.ReactionKind
import dev.lyo.hortay.data.Reactions
import dev.lyo.hortay.data.stableKey
import dev.lyo.hortay.data.ReplyMediaKind
import dev.lyo.hortay.data.ReplyPreview
import dev.lyo.hortay.data.ThreadRow
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.ui.timeline.InlineKeyboardBlock
import kotlinx.coroutines.flow.map
import dev.lyo.hortay.ui.components.HortayTopBar
import dev.lyo.hortay.ui.components.HortayTopBarSize
import dev.lyo.hortay.ui.main.rememberFloatingTopBarBehavior
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.media.LocalMediaViewer
import dev.lyo.hortay.ui.media.TdAvatar
import dev.lyo.hortay.ui.media.TdMediaImage
import dev.lyo.hortay.ui.media.rememberDeferredLoading
import dev.lyo.hortay.ui.media.toAlbumItems
import dev.lyo.hortay.ui.timeline.PostBody
import dev.lyo.hortay.ui.timeline.formatRelative
import dev.lyo.hortay.ui.timeline.PostCard
import dev.lyo.hortay.ui.timeline.PostInteractions
import dev.lyo.hortay.ui.timeline.ReactionChip
import dev.lyo.hortay.ui.timeline.ReactionEffectRequest
import dev.lyo.hortay.ui.components.AnchoredContextMenu
import dev.lyo.hortay.ui.components.ContextMenuAnchor
import dev.lyo.hortay.ui.components.ContextMenuCapsule
import dev.lyo.hortay.ui.components.ContextMenuCard
import dev.lyo.hortay.ui.components.ContextMenuItem
import dev.lyo.hortay.ui.components.contextMenuAnchor
import dev.lyo.hortay.ui.timeline.ReactionPickerStrip
import dev.lyo.hortay.ui.timeline.rememberReactionEffectRequest
import dev.lyo.hortay.ui.timeline.label
import dev.lyo.hortay.ui.timeline.symbolName
import dev.lyo.hortay.ui.timeline.visibleFraction
import dev.lyo.hortay.data.isUnplayableVideo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import androidx.lifecycle.repeatOnLifecycle
import dev.lyo.hortay.data.CommentThreadSource
import dev.lyo.hortay.data.FormattedText
import dev.lyo.hortay.data.OlderComments
import dev.lyo.hortay.data.TranslationsStore
import dev.lyo.hortay.ui.components.ContextMenuDivider
import dev.lyo.hortay.ui.theme.HortayMotion
import androidx.compose.foundation.lazy.LazyListState

/**
 * Disabled-state copy + glyph used when the screen renders without a live thread
 * source — any "comments locked / channel migrated / etc." reason. (Guest mode
 * used to show a "sign in to read" hero here; it now reads comments through
 * `guestThread`.) When non-null, the screen short-circuits
 * `repo.observeThread` and renders [CommentsEmptyState] directly under the
 * pinned anchor post; the rest of the shell (top bar, pinned PostCard) is
 * identical to the live-thread path so the user reads it as the same
 * "post detail" surface.
 */
@androidx.compose.runtime.Immutable
data class CommentsDisabledOverride(
    val symbol: String,
    val title: String,
    val body: String,
    /** Optional CTA below the body — used by guest mode to surface "Sign in". */
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
)

/**
 * Reddit/Twitter-style discussion overlay with live updates. While this screen is on top
 * we tell TDLib that the linked discussion chat is "open" so view counts register and new
 * messages stream in via the shared updates flow.
 *
 * Predictive back (slide + parallax peek) is owned by the host `NavDisplay` — this screen
 * renders plain and the framework animates it as a scene, so no back-progress plumbing
 * crosses the call boundary.
 *
 * [repo] / [feedRepo] are nullable so the same screen renders in guest (web) mode where
 * there's no TDLib session and therefore no [CommentsRepository] / no
 * [PostsRepository.posts] flow to subscribe to. In that mode the caller passes a
 * read-only `guestThread` ([CommentThreadSource]) and the same rows, rails, bubbles
 * and reaction chips render from it; sending, reacting and voting stay with the caller's
 * sign-in nudges.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommentsScreen(
    post: TimelinePost,
    /**
     * Hero-open anchor: the post's ABSOLUTE on-screen Y (positionInWindow) captured in the
     * feed at tap time. On open the list is scrolled so the anchor lands at that same Y, so the
     * post keeps its reading position instead of snapping to the top (see the scroll math in
     * the content body). Can be negative for a long post whose top was above the viewport. The
     * screen is always opaque. `null` = a normal open (deep link) that lands the post at the top.
     */
    heroAnchorY: Int? = null,
    repo: CommentsRepository?,
    /**
     * Live feed source so the pinned anchor PostCard reflects the same reactions,
     * view counts and comment counts the user would see in the feed below. Without
     * this the anchor is rendered from the frozen CommentsKey snapshot
     * (captured at navigation time) — optimistic toggles and incoming
     * `UpdateMessageInteractionInfo` updates go to `PostsRepository._posts` but
     * never flow back to the visible chip on this screen. When the post is no
     * longer in the feed window (deep-link to an evicted post, fresh deep-link
     * before ingest), this falls through and the frozen snapshot stays — the
     * chip just won't animate on tap until the post lands in `_posts`.
     *
     * Null in guest (web) mode: there's no [PostsRepository] there, so live
     * sync simply isn't available — the anchor renders from the frozen
     * snapshot and reaction taps are no-ops via the default `onReactionToggle`.
     */
    feedRepo: PostsRepository?,
    onDismiss: () -> Unit,
    /**
     * When non-null, the screen skips `repo.observeThread` entirely and renders a
     * single [CommentsEmptyState] hero under the pinned anchor post with the
     * supplied copy/glyph. Used by guest mode where the thread source isn't
     * reachable; could be reused for any future "thread isn't available for
     * this post" reason. Passing this with a live [repo] simply suppresses the
     * thread — the override wins.
     */
    disabledOverride: CommentsDisabledOverride? = null,
    onChannelClick: (TimelinePost) -> Unit = {},
    /**
     * Fired when the user taps a non-anonymous author header that resolves to a
     * different chat than the post's host channel (TDLib's foreign
     * [MessageSenderChat] case — admin posting "as one of my other channels", or a
     * comment authored "on behalf of" some chat in the discussion supergroup).
     * Default no-op; MainScaffold wires this to [safelyOpenChannel] so groups /
     * users / private chats surface the kind-keyed snackbar instead of an empty
     * ChannelScreen.
     */
    onAuthorChatClick: (chatId: Long) -> Unit = {},
    /**
     * Fired when the user taps the inline reply quote card on the pinned anchor
     * post. Default no-op preserves the previous behaviour; production wiring in
     * MainScaffold routes this through [safelyOpenChannel] with the replied-to
     * messageId baked into the new ChannelKey so the new screen lands at the target
     * and pulses the highlight there. The feed beneath is never scrolled — same
     * discipline as [TimelineScreen]'s own `onQuotedSourceClick`.
     */
    onQuotedSourceClick: (TimelinePost) -> Unit = {},
    /**
     * Opens the source of a forwarded anchor post (its header, and the "original post"
     * row under it). Null where the source can't be opened in-app (guest mode) — the row
     * is then not offered at all.
     */
    onForwardSourceClick: ((TimelinePost) -> Unit)? = null,
    /**
     * Fired when the user taps a reaction chip — either on the pinned anchor post
     * (chatId = channel chat id, messageId = album anchor id) or on a comment
     * (chatId = linked discussion supergroup, messageId = comment id). The caller
     * receives the [Reactions] snapshot the UI just rendered so it can apply an
     * optimistic local toggle through the right repository without a re-read.
     * Default is a no-op so the screen stays self-contained in previews/tests;
     * production wiring lives in [MainScaffold] and routes to either
     * `PostsRepository.applyOptimisticReaction` (anchor) or
     * `CommentsRepository.applyOptimisticReaction` (comment), then to
     * `ChannelActionsRepository.toggleReaction` with revert-on-failure.
     */
    onReactionToggle: (chatId: Long, messageId: Long, snapshot: Reactions, kind: ReactionKind, isChosen: Boolean) -> Unit = { _, _, _, _, _ -> },
    /**
     * Fetch the reactions available to cast on a message (anchor post or comment) so the
     * long-press picker can offer reactions not yet applied. On-demand per-message read.
     * Default returns empty (guest mode / previews / tests show no picker). Production
     * wiring routes to [ChannelActionsRepository.availableReactions].
     */
    fetchAvailableReactions: suspend (chatId: Long, messageId: Long) -> List<ReactionKind> = { _, _ -> emptyList() },
    /**
     * Fired when the user votes on the pinned anchor post's poll. Default no-op so the
     * screen stays self-contained in previews/tests; production wiring lives in
     * [MainScaffold] and routes to `PostsRepository.applyOptimisticPollAnswer` +
     * `ChannelActionsRepository.setPollAnswer` with revert-on-failure. Empty array =
     * retract (regular polls only).
     */
    onPollVote: (chatId: Long, messageId: Long, chosenIndices: IntArray) -> Unit = { _, _, _ -> },
    /**
     * Bookmark store backing the pinned anchor's long-press "Save" action and its filled
     * icon. Null (previews/tests) leaves Save a no-op, as before.
     */
    bookmarks: BookmarkStore? = null,
    /**
     * Resolves canonical share/open URLs for the anchor's long-press Share / Open actions.
     * Null in guest mode — [PostActions] then falls back to the hand-rolled t.me URL.
     */
    channels: ChannelDirectory? = null,
    /**
     * Post archive. When non-null, the anchor's "edited" chip (and a deleted anchor's tap)
     * opens [dev.lyo.hortay.ui.archive.PostRevisionSheet] — same wiring as the feed and
     * ChannelScreen. Null (guest mode, previews) leaves the chip inert.
     */
    archiveRepository: dev.lyo.hortay.data.archive.ArchiveRepository? = null,
    /** Companion to [archiveRepository]: renders archived media sharp in the revision sheet. */
    archiveMediaResolver: dev.lyo.hortay.data.archive.ArchivedMediaResolver? = null,
    /**
     * Read-only thread source used instead of [repo] — guest mode's public-widget thread
     * ([dev.lyo.hortay.data.web.WebCommentsThread]). Wins over [repo] when both are given.
     * With it the screen pages earlier comments in on demand, polls for new ones while
     * resumed, and its failure states offer Open in Telegram and [onSignIn] instead of
     * claiming the post has no comments.
     */
    guestThread: CommentThreadSource? = null,
    /** "Sign in" on the guest failure states. Null hides the button. */
    onSignIn: (() -> Unit)? = null,
    /**
     * Translation cache behind Translate / Show original on the anchor post and on comments
     * — the same store and the same rule as the feed's post menu (offered when the message
     * has text). Null (guest mode, previews) offers no Translate.
     */
    translations: TranslationsStore? = null,
    /**
     * Opens the report flow for a message: the anchor post (channel chat + post id) when
     * [TimelinePost.canReportChat], or a comment (discussion chat + comment id) when the
     * discussion chat can be reported. Null (guest mode, previews) offers no Report.
     */
    onReport: ((chatId: Long, messageId: Long?) -> Unit)? = null,
) {
    // Live anchor: track the feed entry whose chat+id matches the post we were
    // opened with so reactions / view count / comment count stay fresh while the
    // user is on this screen. `firstOrNull` keys on the anchor id directly —
    // `PostsRepository` stores the album-coalesced anchor under its first
    // member's id, and the CommentsKey snapshot was minted from the same source, so
    // ids match by construction. `distinctUntilChanged` is implicit via
    // [collectAsStateWithLifecycle] keyed on the post identity; re-keying on
    // post.id keeps a fresh subscription per pushComments(...). When the live
    // lookup misses (post evicted from the 1000-entry window, or never ingested
    // because it's a deep-link target) the frozen snapshot stays so the chip
    // is still drawable.
    val anchorChatId = post.chatId
    val anchorId = post.id
    // Skip the live-anchor subscription when there's no PostsRepository to read
    // from (guest mode). The frozen CommentsKey snapshot is the only truth there;
    // reactions / view counts can't move because the underlying flow doesn't
    // exist, and Telegram's t.me/s/ rendering doesn't report interaction info
    // we could refresh from anyway.
    val liveAnchor: TimelinePost? = if (feedRepo != null) {
        val collected by remember(feedRepo, anchorChatId, anchorId) {
            feedRepo.posts.map { list ->
                list.firstOrNull { it.chatId == anchorChatId && it.id == anchorId }
            }
        }.collectAsStateWithLifecycle(initialValue = null)
        collected
    } else {
        null
    }
    val anchor = liveAnchor ?: post

    // Partial rich message: this detail / comments-anchor surface is the explicit reader-intent
    // moment the deferred body fetch is gated on (see PostsRepository.ensureFullRichMessage —
    // feed scrolling deliberately never triggers it). Re-keys on `isFull` so once the full
    // document lands the effect re-runs and no-ops; the repository swaps the content into the
    // live feed, which flows back here through `liveAnchor`. Guest mode (feedRepo == null) has
    // no TDLib session to fetch from, so the clamped prefix is all there is.
    val richContent = anchor.content as? PostContent.RichMessage
    LaunchedEffect(feedRepo, anchor.chatId, anchor.id, richContent?.document?.isFull) {
        if (feedRepo != null && richContent != null && !richContent.document.isFull) {
            feedRepo.ensureFullRichMessage(anchor.chatId, anchor.id)
        }
    }
    // Drive the inline loading / retry affordance at the truncation point (rendered as a footer
    // item below the partial post). Only meaningful while the anchor is a partial rich message and
    // a TDLib session exists to fetch from.
    val richPartialActive = richContent != null && !richContent.document.isFull
    val richFullStatus: RichFullFetchStatus? = if (feedRepo != null && richPartialActive) {
        val map by feedRepo.richFullFetch.collectAsStateWithLifecycle()
        map[anchor.chatId to anchor.id]
    } else {
        null
    }

    // For an album, all sibling ids are candidates — the thread carrier may be any of
    // them. For a standalone post the only candidate is post.id.
    val candidateIds = remember(post.id, post.albumMessageIds) {
        post.albumMessageIds.ifEmpty { listOf(post.id) }
    }
    // Short-circuit the thread subscription when an override is supplied or no
    // repository is available — Loading is the right default in both cases
    // because the `when` arm below picks up the override directly. Keeps the
    // viewport-dwell ack effect dormant for the same reason (no thread to ack
    // against).
    val threadDisabled = disabledOverride != null || (repo == null && guestThread == null)
    // Bumped by the LoadFailed retry button: re-keys the subscription so observeThread
    // hands back a fresh stream (the failed one evicted itself from the repo cache).
    var threadRetryNonce by remember { mutableIntStateOf(0) }
    val threadFlow = remember(post.chatId, candidateIds, threadDisabled, repo, guestThread, threadRetryNonce) {
        when {
            threadDisabled -> kotlinx.coroutines.flow.flowOf(CommentsRepository.ThreadState.Loading)
            guestThread != null -> guestThread.state
            repo != null -> repo.observeThread(post.chatId, candidateIds)
            else -> kotlinx.coroutines.flow.flowOf(CommentsRepository.ThreadState.Loading)
        }
    }
    // Guest thread: first page on open, then the live poll only while the screen is RESUMED —
    // repeatOnLifecycle cancels it in the background and restarts it on return.
    val guestLifecycle = LocalLifecycleOwner.current.lifecycle
    if (guestThread != null && disabledOverride == null) {
        LaunchedEffect(guestThread) { guestThread.start() }
        LaunchedEffect(guestThread, guestLifecycle) {
            guestLifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { guestThread.keepLive() }
        }
    }
    val guestOlder by remember(guestThread) {
        guestThread?.older ?: kotlinx.coroutines.flow.MutableStateFlow(OlderComments.None)
    }.collectAsStateWithLifecycle()
    // Comments deleted live while on screen dissolve (see [DissolveController]).
    val dissolve = rememberDissolveController(if (threadDisabled) null else repo?.liveDeletions)
    // key(threadRetryNonce): collectAsState keeps its last value across a flow swap, so a
    // Retry tap left the failed state on screen until the new stream emitted — a repeated
    // failure read as a dead button. A fresh collector per retry starts from Loading, so
    // the tap shows the skeleton at once. Other key changes (album ids settling) keep the
    // old value on purpose, so they don't flash Loading.
    val state by key(threadRetryNonce) {
        threadFlow.collectAsStateWithLifecycle(initialValue = CommentsRepository.ThreadState.Loading)
    }
    // Connector-rail slices per comment row, derived once per thread emission from the
    // visual (indent-capped) depths — see [threadRails] and [CommentNode]. The list body
    // reads [threadState] (this same snapshot), never `state` directly, so the rails and
    // the rows they index always come from one emission.
    val threadState = state
    val readyRows = (threadState as? CommentsRepository.ThreadState.Ready)?.rows
    // Top-level comments whose long reply branch the reader opened (see [visibleThreadItems]).
    // Saveable in this entry's scope, so popping back from a pushed screen keeps both the
    // open branches and the restored scroll position that was measured against them.
    var expandedBranches by rememberSaveable(stateSaver = ExpandedBranchesSaver) {
        mutableStateOf(persistentSetOf<Long>())
    }
    val threadItems = remember(readyRows, expandedBranches) {
        readyRows?.let { visibleThreadItems(it, expandedBranches, MAX_VISUAL_DEPTH) } ?: persistentListOf()
    }
    val threadRailSegments = remember(threadItems) { threadRails(threadItems.map { it.railDepth }) }

    val viewer = LocalMediaViewer.current
    val context = LocalContext.current
    val actionScope = rememberCoroutineScope()
    // The anchor whose edit history is open, or null. Rendered at the end of this body.
    var revisionsForPost by remember(post.chatId, post.id) { mutableStateOf<TimelinePost?>(null) }
    val onTapRevisions: (TimelinePost) -> Unit = remember(archiveRepository) {
        { p -> if (archiveRepository != null) revisionsForPost = p }
    }
    // The "who reacted" sheet of one comment, or null. Opened from a chip's long-press (filtered
    // to that reaction) or from the comment's menu (all reactions); see [ReactorsSheet].
    var reactorsRequest by remember { mutableStateOf<ReactorsRequest?>(null) }
    val reactorsRepo = repo
    reactorsRequest?.let { request ->
        if (reactorsRepo != null) {
            ReactorsSheet(
                repo = reactorsRepo,
                request = request,
                onOpenChat = onAuthorChatClick,
                onDismiss = { reactorsRequest = null },
            )
        }
    }
    val bookmarkedKeys by remember(bookmarks) {
        bookmarks?.bookmarks ?: kotlinx.coroutines.flow.flowOf(emptySet())
    }.collectAsStateWithLifecycle(initialValue = emptySet())
    val bookmarkedState = rememberUpdatedState(bookmarkedKeys)
    // Translations of the anchor post and of comments, read through one State so a landed
    // translation recomposes only the cards that read it. Album members share one
    // translation, so the lookup scans every member id (as the feed and ChannelScreen do).
    val translationsMap by remember(translations) {
        translations?.translations
            ?: kotlinx.coroutines.flow.MutableStateFlow(emptyMap<TranslationsStore.Key, FormattedText>())
    }.collectAsStateWithLifecycle()
    val translationsState = rememberUpdatedState(translationsMap)
    val translationOf: (chatId: Long, ids: List<Long>) -> FormattedText? = remember(translations) {
        { chatId, ids ->
            translations?.let { t ->
                val lang = t.currentTargetLanguage()
                val map = translationsState.value
                ids.firstNotNullOfOrNull { id -> map[TranslationsStore.Key(chatId, id, lang)] }
            }
        }
    }
    val pinnedPostInteractions = remember(
        viewer,
        context,
        actionScope,
        bookmarks,
        channels,
        onChannelClick,
        onAuthorChatClick,
        onQuotedSourceClick,
        onForwardSourceClick,
        onReactionToggle,
        fetchAvailableReactions,
        onPollVote,
        translations,
        translationOf,
        onReport,
    ) {
        PostInteractions(
            onMediaClick = { p, idx ->
                // Same guard as the feed and ChannelScreen: an unplayable video (guest-mode
                // "Media is too big", no video URL) goes to Telegram instead of a viewer
                // that would spin preparing an empty source.
                val items = (p.content as? PostContent.PhotoAlbum)?.items.orEmpty()
                if (items.getOrNull(idx)?.isUnplayableVideo == true) {
                    actionScope.launch { PostActions.openInTelegram(context, channels, p) }
                } else {
                    viewer.openFor(p.content, idx, protectedContent = p.protectedContent)
                }
            },
            onChannelClick = onChannelClick,
            onAuthorChatClick = onAuthorChatClick,
            // Anchor post (and any tappable inline preview the user gets to via the
            // post-detail screen) — the reply quote card now drills into the original
            // instead of being a dead surface.
            onQuotedSourceClick = onQuotedSourceClick,
            onForwardSourceClick = onForwardSourceClick ?: {},
            // Album anchor: Telegram pins reaction state to the FIRST message of an
            // album (the carrier the rest of the members link back to). Mirrors the
            // wiring in [TimelineScreen] — keep the two surfaces consistent so a
            // reaction toggled in the feed reads as toggled on the post-detail card
            // and vice versa.
            onReactionToggle = { p, item ->
                val target = p.albumMessageIds.firstOrNull() ?: p.id
                onReactionToggle(p.chatId, target, p.reactions, item.kind, item.isChosen)
            },
            availableReactions = { p ->
                val target = p.albumMessageIds.firstOrNull() ?: p.id
                fetchAvailableReactions(p.chatId, target)
            },
            // Poll votes on the pinned post follow the same pattern as the feed — the
            // album-anchor convention applies, but in practice polls never share a
            // media-group (TDLib only groups photo/video into albums) so the .firstOrNull
            // is just defensive.
            onPollVote = { p, indices ->
                val target = p.albumMessageIds.firstOrNull() ?: p.id
                onPollVote(p.chatId, target, indices)
            },
            pollVotingEnabled = true,
            // Long-press Save / Share / Copy / Open — same wiring as the feed.
            onBookmarkClick = { p -> bookmarks?.let { b -> actionScope.launch { b.toggle(p) } } },
            onShareClick = { p -> actionScope.launch { PostActions.share(context, channels, p) } },
            onCopyClick = { p -> PostActions.copyText(context, p) },
            onCopyLinkClick = { p -> actionScope.launch { PostActions.copyLink(context, channels, p) } },
            onOpenClick = { p -> actionScope.launch { PostActions.openInTelegram(context, channels, p) } },
            isBookmarked = { p -> p.bookmarkKey() in bookmarkedState.value },
            // Translate / Show original and Report — the feed's post menu wiring.
            onTranslateClick = { p ->
                translations?.let { t ->
                    actionScope.launch { t.translate(p.chatId, p.albumMessageIds.ifEmpty { listOf(p.id) }.first()) }
                }
            },
            onClearTranslationClick = { p ->
                p.albumMessageIds.ifEmpty { listOf(p.id) }.forEach { translations?.clear(p.chatId, it) }
            },
            isTranslated = { p -> translationOf(p.chatId, listOf(p.id) + p.albumMessageIds) != null },
            translationFor = { p -> translationOf(p.chatId, listOf(p.id) + p.albumMessageIds) },
            translateEnabled = translations != null,
            onReportClick = { p -> onReport?.invoke(p.chatId, p.id.takeIf { it != 0L }) },
            canReport = { p -> onReport != null && p.canReportChat },
        )
    }

    // Open/close of the thread chat is owned by CommentsRepository.threadFlow now —
    // TDLib needs the chat opened *before* the first GetMessageThreadHistory so updates
    // stream in and the daemon prioritises loading. Doing it here meant we only opened
    // *after* the bootstrap finished, paying the cold-cache penalty on the first call.

    // Pinned color-only — height is owned by the floating-bar nested scroll
    // connection below. Mirrors the [TimelineScreen] pattern so both
    // destination-style bars feel identical to the user.
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(rememberTopAppBarState())
    // Scroll state preservation is parent-owned: NavDisplay's
    // rememberSaveableStateHolderNavEntryDecorator (see MainScaffold) gives each
    // CommentsKey entry its own saveable-state scope, so re-entering this entry
    // (a channel/profile pushed on top, then popped) restores the user's scroll
    // position in the thread without any explicit keying here. The
    // rememberLazyListState() participates in that scope automatically via
    // Compose's standard Saver.
    val listState = rememberLazyListState()
    // Restored-scroll guard for the re-entry × thread-reload race. The saver
    // restores (index, offset) into [listState] at construction, but a LazyColumn
    // measured BEFORE the thread is Ready has only the pinned post + chrome rows —
    // the first layout pass clamps the restored index into that 1–2-item range and
    // the position is gone for good, even though the thread then reloads the same
    // rows. Within [CommentsRepository]'s 30 s WhileSubscribed linger the LRU
    // replays Ready before the first measure and nothing clamps — which is why the
    // loss looked intermittent: it hit exactly when the linger had expired and the
    // thread had to re-bootstrap. The flag seeds ONCE from the just-constructed
    // state (before any layout); the gate in the body holds the LazyColumn out of
    // composition while it's set and the thread is still Loading, then clears
    // one-shot so a later Loading re-emission can't yank the live list away.
    var restoredScrollPending by remember(listState) {
        mutableStateOf(listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0)
    }
    val density = androidx.compose.ui.platform.LocalDensity.current
    // One-shot guard so the hero scroll runs only on the first open of this entry — not again
    // after the screen leaves & re-enters composition (e.g. a channel pushed on top then
    // popped), which would stomp the user's restored scroll position. rememberSaveable lives in
    // the per-entry SaveableStateProvider scope, so it's true for the rest of this entry's life.
    var heroScrollApplied by rememberSaveable { mutableStateOf(false) }

    // Twitter / Instagram floating-bar pattern — see [TimelineScreen]'s
    // `topBarOffsetPx` block for the full reasoning. Scroll delta directly
    // drives the bar's vertical offset, [Modifier.layout] shrinks the
    // measured height in lockstep so Scaffold's body padding tracks the same
    // signal — no separate animation timeline, no reflow jolt as the user
    // scrolls between the post header and the comment thread below.
    val floatingBar = rememberFloatingTopBarBehavior()
    val topBarFullHeightPx = floatingBar.fullHeightPx
    val topBarOffsetPx = floatingBar.offsetPx
    val topBarNestedScroll = floatingBar.nestedScroll

    // Read-state ack for visible comments. Mirrors the feed's dwell logic, scoped to
    // the comments overlay's discussion-thread chat. Until this existed, comments were
    // never marked as read — the discussion group's lastReadInboxMessageId stayed put
    // and the user kept seeing an unread badge in the official Telegram client even
    // after they'd scrolled through the whole thread here.
    //
    // The comment list is keyed by `it.message.id` (a Long), and the post header /
    // label / loading items are keyed by stable strings — so filtering visibleItemsInfo
    // to entries whose key is a Long isolates real comment rows from chrome.
    //
    // forceRead is left at the CommentsRepository default (false): the discussion chat
    // is already opened by [CommentsRepository.threadFlow]'s withOpenChat for as long
    // as the SharedFlow has subscribers (i.e. for the lifetime of this overlay plus
    // a 30 s linger), and TDLib advances read state automatically for opened chats.
    val ackedRead = remember { HashSet<Long>() }
    val scope = rememberCoroutineScope()
    // The effect below outlives a Retry: `state` is a delegate over the State that
    // key(threadRetryNonce) minted, so a lambda capturing it would keep reading the
    // failed stream's State forever and never ack the reloaded thread. Read through an
    // updated-state holder instead, which always points at the current emission.
    val currentThreadState = rememberUpdatedState(threadState)
    // Same foreground gate as the feed's [rememberReadAckDwell]: a comment left on
    // screen while the phone is locked or the app is backgrounded must not be acked.
    val lifecycleState = LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    // Skip the dwell-ack effect when there's no live thread to ack against —
    // guest mode + override branches both fall here. The empty-state body has
    // no comment rows whose ids could land in `visibleItemsInfo` anyway, so
    // the only cost saved is the snapshotFlow subscription itself, but the
    // contract is clearer this way.
    if (!threadDisabled && repo != null) {
        val liveRepo = repo
        LaunchedEffect(listState, liveRepo, post.chatId) {
            // Mirrors the feed's dwell contract (ARCHITECTURE.md → "Interaction-stream
            // contract"): a comment counts only while it is mostly visible, the list is
            // idle and the screen is RESUMED. Without the idle gate a slow drag through
            // the thread acked every row it passed.
            snapshotFlow {
                val info = listState.layoutInfo
                val vStart = info.viewportStartOffset + info.beforeContentPadding
                val vEnd = info.viewportEndOffset - info.afterContentPadding
                val ids = info.visibleItemsInfo.mapNotNull { item ->
                    val id = item.key as? Long ?: return@mapNotNull null
                    val fraction = visibleFraction(
                        itemStart = item.offset,
                        itemEnd = item.offset + item.size,
                        vStart = vStart,
                        vEnd = vEnd,
                    )
                    if (fraction >= COMMENT_READ_VISIBLE_FRACTION) id else null
                }
                val resumed = lifecycleState.value.isAtLeast(Lifecycle.State.RESUMED)
                Triple(ids, listState.isScrollInProgress, resumed)
            }
                .distinctUntilChanged()
                .collectLatest { (ids, scrolling, resumed) ->
                    if (ids.isEmpty() || scrolling || !resumed) return@collectLatest
                    delay(COMMENT_READ_DWELL_MS)
                    // The user can lock or background the app during the dwell window.
                    if (!lifecycleState.value.isAtLeast(Lifecycle.State.RESUMED)) return@collectLatest
                    val ready = currentThreadState.value as? CommentsRepository.ThreadState.Ready
                        ?: return@collectLatest
                    val fresh = ids.filter { it !in ackedRead }
                    if (fresh.isEmpty()) return@collectLatest
                    // Populate ackedRead BEFORE dispatching, and detach the suspending ack
                    // into [scope] so a fresh viewport emission cancelling this collector
                    // doesn't take the in-flight call with it. Mirrors TimelineScreen's
                    // read-mark effect — same reasoning applies for the discussion
                    // thread's lastReadInboxMessageId.
                    fresh.forEach { ackedRead.add(it) }
                    scope.launch { liveRepo.viewMessages(ready.threadChatId, fresh) }
                }
        }
    }
    // Guest thread: tell the source which comments are on screen, so its live poll refreshes
    // their edits, reactions and deletions too (see [WebCommentsThread]). Same Long-key filter
    // as the dwell above — only comment rows carry a Long key. Thread order is not id order,
    // so the range is the min and max id of the visible rows.
    if (guestThread != null && disabledOverride == null) {
        LaunchedEffect(listState, guestThread) {
            snapshotFlow {
                var first = Long.MAX_VALUE
                var last = Long.MIN_VALUE
                listState.layoutInfo.visibleItemsInfo.forEach { item ->
                    val id = item.key as? Long ?: return@forEach
                    if (id < first) first = id
                    if (id > last) last = id
                }
                if (first <= last) first to last else null
            }
                .distinctUntilChanged()
                .collect { range -> range?.let { (first, last) -> guestThread.onVisibleRange(first, last) } }
        }
    }

    // The rows the LazyColumn emits above the first comment. The list body gates its
    // items on these same flags, so [leadingItemCount] + an index into [threadItems] is
    // always that comment's list index.
    val forwardedFrom = anchor.forwardOrigin as? ForwardOrigin.Channel
    val showOriginalRow = onForwardSourceClick != null && forwardedFrom?.sourceMessageId != null
    val showRichFooter = feedRepo != null && richPartialActive
    // The thread's older end: the guest source reports it on its own flow, a signed-in thread
    // on each Ready ([CommentsRepository.ThreadState.Ready.older]). Either way the same
    // earlier-comments row sits above the oldest loaded comment and fetches the page before
    // it when it comes into view (see [EarlierCommentsRow]).
    val olderState = when {
        guestThread != null -> guestOlder
        else -> (threadState as? CommentsRepository.ThreadState.Ready)?.older ?: OlderComments.None
    }
    val onLoadOlder: () -> Unit = remember(guestThread, repo, post.chatId, candidateIds) {
        {
            if (guestThread != null) guestThread.loadOlder() else repo?.loadOlder(post.chatId, candidateIds)
        }
    }
    val showOlderRow = olderState != OlderComments.None
    val leadingItemCount = 1 + listOf(showOriginalRow, showRichFooter, showOlderRow).count { it }
    val latestThreadItems = rememberUpdatedState(threadItems)
    val latestLeadingCount = rememberUpdatedState(leadingItemCount)
    KeepReaderInPlaceOnOlderPage(listState, threadItems, leadingItemCount)
    // Report on a comment: asked once per thread chat whether the discussion chat can be
    // reported at all (a local read in the repository), like a post's canReportChat.
    val readyThreadChatId = (threadState as? CommentsRepository.ThreadState.Ready)?.threadChatId
    var canReportComments by remember(readyThreadChatId) { mutableStateOf(false) }
    if (repo != null && onReport != null && readyThreadChatId != null) {
        LaunchedEffect(repo, readyThreadChatId) {
            canReportComments = repo.canReportThreadChat(readyThreadChatId)
        }
    }

    /**
     * Scrolls to comment [commentId] of [rows], opening its collapsed branch first, and lights
     * [excerpt] in it. Waits for the list to lay out the opened branch, so the index it
     * scrolls to is the comment's and not a row that sat there before. False when the
     * comment never shows up (gone from the thread, or the layout didn't settle in time).
     */
    suspend fun revealComment(rows: List<ThreadRow>, commentId: Long, excerpt: String): Boolean {
        val root = branchRootOf(rows, commentId) ?: return false
        if (root !in expandedBranches) expandedBranches = expandedBranches.add(root)
        val listIndex = withTimeoutOrNull(QUOTE_JUMP_SETTLE_MS) {
            snapshotFlow {
                val items = latestThreadItems.value
                val leading = latestLeadingCount.value
                val at = items.indexOfFirst { (it as? ThreadItem.Comment)?.row?.message?.id == commentId }
                if (at >= 0 && listState.layoutInfo.totalItemsCount == leading + items.size) leading + at else -1
            }.first { it >= 0 }
        } ?: return false
        val quoted = rows.first { it.message.id == commentId }.message
        QuoteHighlights.show(quoted.chatId, quoted.id, excerpt)
        listState.animateScrollToItem(listIndex)
        return true
    }

    // A hot LRU hit on a previously-opened thread or a fast cold-path resolve
    // (cached anchor + small / empty thread) lands Ready inside ~50-200 ms,
    // helped along by [CommentsRepository.primeCommentsForOpen] which kicks
    // off in parallel with the push. Without a grace window the
    // LoadingIndicator paints for one frame and then unmounts as the empty-
    // state hero takes over — reads as a flicker. [rememberDeferredLoading]
    // gates it on [SCREEN_MOUNT_GRACE_MS] (120 ms) so fast loads paint zero
    // skeleton; only genuinely slow threads cross the threshold and surface
    // feedback. Keyed on (chatId, anchorKey) so navigating to a different
    // post starts a fresh grace window.
    //
    // Suppress the deferred spinner in the disabled / no-repo path —
    // `state` is pinned at Loading there but we never resolve to Ready,
    // so without this gate the spinner would unconditionally land after
    // the grace and sit on top of the empty-state hero forever.
    val showLoadingOverlay = rememberDeferredLoading(
        pending = !threadDisabled && state is CommentsRepository.ThreadState.Loading,
        key = post.chatId to (candidateIds.minOrNull() ?: post.id),
        graceMs = dev.lyo.hortay.data.SCREEN_MOUNT_GRACE_MS,
    )

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection)
            .nestedScroll(topBarNestedScroll),
        topBar = {
            // Title is the constant "Допис" / "Post" — Twitter/X pattern for a
            // post-detail screen. The previous "Обговорення" framing assumed the
            // user arrived to discuss, but the dominant entry flow is "tapped a
            // card to read the full thing", with replies as a supporting section
            // below. Subtitle surfaces only when there ARE replies (count via
            // pluralStringResource); Loading / empty / Error keep the chrome
            // calm and let the body's empty-state hero communicate the situation.
            // Seed the count from the post's already-known [TimelinePost.commentCount] so the
            // subtitle is present from the first frame. Deriving it only from the loaded thread
            // (rows.size) meant the subtitle popped in when the thread resolved and reflowed the
            // title — the "Допис" header visibly jumped as the count loaded. Once the thread is
            // Ready the live row count takes over (it's the authoritative figure); until then the
            // header sits at its final position with the cached count already shown.
            // A signed-in thread loads only its newest page(s) until the reader pages back, so
            // while its older end is still open the post's own (live) reply count stays the
            // header figure; the loaded row count takes over once the start is loaded.
            val readyState = state as? CommentsRepository.ThreadState.Ready
            val replyCount = readyState?.let { ready ->
                ready.totalCount ?: if (ready.older != OlderComments.None) {
                    maxOf(anchor.commentCount ?: 0, ready.rows.size)
                } else {
                    ready.rows.size
                }
            } ?: (post.commentCount ?: 0)
            val subtitleText = if (replyCount > 0) {
                pluralStringResource(R.plurals.comments_count, replyCount, replyCount)
            } else {
                null
            }
            // Same two-zone pattern as TimelineScreen — see that screen's
            // topBar comment for the reasoning. Persistent zone-1 strip
            // for status-bar height with the app's background colour, then
            // a layout-shrunk zone-2 holding the bar with `windowInsets =
            // WindowInsets(0)` so its content never travels into the system
            // status-bar area.
            Column(modifier = Modifier.background(MaterialTheme.colorScheme.background)) {
                Spacer(modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsTopHeight(WindowInsets.statusBars)
                )
                Box(modifier = Modifier
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        if (topBarFullHeightPx.floatValue == 0f && placeable.height > 0) {
                            topBarFullHeightPx.floatValue = placeable.height.toFloat()
                        }
                        val offset = topBarOffsetPx.floatValue.toInt()
                        val height = (placeable.height + offset).coerceAtLeast(0)
                        layout(placeable.width, height) {
                            placeable.placeRelative(0, offset)
                        }
                    }
                ) {
                    // One compact row: the reply count IS the title ("36 comments"), falling
                    // back to "Post" with no replies. The medium two-line bar spent a fifth of
                    // the screen on chrome above the post being discussed.
                    HortayTopBar(
                        title = subtitleText ?: stringResource(R.string.comments_title),
                        size = HortayTopBarSize.Compact,
                        navigationIcon = {
                            IconButton(onClick = onDismiss) {
                                Symbol(name = "arrow_back", contentDescription = stringResource(R.string.action_back))
                            }
                        },
                        scrollBehavior = scrollBehavior,
                        windowInsets = WindowInsets(0),
                    )
                }
            }
        },
    ) { padding ->
        // Hero-open: land the anchor post where it sat in the feed. [heroAnchorY] is its
        // absolute on-screen Y; the list content starts [topInsetPx] below the screen top
        // (status bar + top app bar), so the scroll needed to bring the anchor's top to
        // heroAnchorY is `topInsetPx - heroAnchorY`. We can only scroll the list DOWN into its
        // content, so a negative target (a short post sitting below the inset) clamps to 0 and
        // the post just opens at the top — no gap, no transparency.
        val heroTarget = if (heroAnchorY != null) {
            (with(density) { padding.calculateTopPadding().roundToPx() } - heroAnchorY).coerceAtLeast(0)
        } else {
            0
        }
        // Apply the scroll while the list is held at alpha 0, then reveal it only after a short
        // motion-scaled grace so the repositioned layout paints in one settled frame instead of
        // strobing the scroll. scrollToItem suspends until applied, but padding / floating-bar
        // measurement and onGloballyPositioned can still settle a frame or two later — revealing
        // the instant the scroll lands let that residual settle read as a "fast scroll" blink.
        // This is the app's "defer the paint a hair" anti-blink pattern — the same
        // [dev.lyo.hortay.data.effectiveSkeletonGrace] / [dev.lyo.hortay.data.SCREEN_MOUNT_GRACE_MS]
        // budget [rememberDeferredLoading] uses for destination skeletons and the media reveal —
        // applied to a reposition rather than a skeleton. Telegram / Apple bind instantly but
        // defer the first paint so the jump is never seen. Reduced-motion (scale 0) collapses the
        // grace to 0 and reveals immediately: with no transition to hide behind, any delay would
        // just stall feedback.
        val heroPending = heroTarget > 0 && !heroScrollApplied
        if (heroPending) {
            LaunchedEffect(Unit) {
                listState.scrollToItem(0, heroTarget)
                delay(dev.lyo.hortay.data.effectiveSkeletonGrace(dev.lyo.hortay.data.SCREEN_MOUNT_GRACE_MS))
                heroScrollApplied = true
            }
        }
        // B3 (comments) — top fade-edge so the first comment / post header doesn't
        // hard-clip against the title bar as it scrolls under. Drawn as a cheap OVERLAY
        // gradient of the bar's scrolled colour (`surfaceContainer` → transparent over
        // [TOP_FADE_DP]) right below the bar — the bar is opaque, so painting its colour
        // over the content top is visually identical to masking the content out, at none
        // of the cost. (A first cut used a `DstIn` alpha mask, which forces
        // `CompositingStrategy.Offscreen` on the WHOLE LazyColumn — a full-screen
        // offscreen buffer on every scroll frame. Don't reintroduce it.) The overlay's
        // alpha rides the same scrolled-state crossfade the bar itself uses, so at rest
        // (bar = `background`, nothing under it) the fade is fully transparent.
        val topInsetPx = with(density) { padding.calculateTopPadding().toPx() }
        val fadePx = with(density) { TOP_FADE_DP.dp.toPx() }
        val commentsScrolled by remember(listState) {
            derivedStateOf {
                listState.firstVisibleItemIndex > 0 ||
                    listState.firstVisibleItemScrollOffset > 0
            }
        }
        val topFadeColor by animateColorAsState(
            targetValue = MaterialTheme.colorScheme.surfaceContainer.copy(
                alpha = if (commentsScrolled) 1f else 0f,
            ),
            animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
            label = "comments-top-fade",
        )
        // Re-entry restore gate (see [restoredScrollPending] at the listState):
        // while the thread is re-bootstrapping, composing the LazyColumn would
        // clamp the restored scroll against the 1–2 chrome rows it has during
        // Loading. Render the deferred loading indicator in a plain Box instead —
        // no lazy measure, no clamp — and let the list mount in one piece when
        // Ready lands, restored position intact. Fresh opens (hero / deep-link)
        // never trip this: their listState constructs at 0/0.
        if (restoredScrollPending && !threadDisabled && state is CommentsRepository.ThreadState.Loading) {
            if (showLoadingOverlay) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = padding.calculateTopPadding()),
                    contentAlignment = Alignment.Center,
                ) {
                    LoadingIndicator()
                }
            }
            return@Scaffold
        }
        // One-shot release: once the thread resolves (or was never live) and the
        // list mounts with the restored position, the gate must stay open for the
        // rest of this mount.
        if (restoredScrollPending) {
            SideEffect { restoredScrollPending = false }
        }
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            modifier = Modifier
                .fillMaxSize()
                .dissolveOverlay(dissolve)
                .graphicsLayer { alpha = if (heroPending) 0f else 1f }
                .drawWithContent {
                    drawContent()
                    if (fadePx > 0f && topFadeColor.alpha > 0f && size.height > topInsetPx) {
                        drawRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(topFadeColor, Color.Transparent),
                                startY = topInsetPx,
                                endY = topInsetPx + fadePx,
                            ),
                            topLeft = Offset(0f, topInsetPx),
                            size = Size(size.width, fadePx),
                        )
                    }
                },
        ) {
            item(key = "post") {
                // Render the live feed entry when available so optimistic toggles
                // and server-driven UpdateMessageInteractionInfo updates flow into
                // this card without remounting the screen. Falls back to the
                // frozen CommentsKey snapshot for posts that aren't in the feed
                // window.
                // clickable = false (tapping the anchor would re-open this very screen),
                // but actionsEnabled = true so long-press still surfaces the reaction
                // picker + share/open sheet.
                PostCard(
                    post = anchor,
                    interactions = pinnedPostInteractions,
                    onTapRevisions = onTapRevisions,
                    clickable = false,
                    actionsEnabled = true,
                    expanded = true,
                )
            }

            // A forward's thread is the FORWARDING channel's discussion — the count on the
            // card is its count, and the original's thread lives in another channel that
            // would need its own fetch. So the comments here stay the forward's, and this
            // row is the visible way to the original post and its own discussion.
            if (showOriginalRow && onForwardSourceClick != null && forwardedFrom != null) {
                item(key = "forward-original") {
                    OriginalPostRow(origin = forwardedFrom, onClick = { onForwardSourceClick(anchor) })
                }
            }

            // Partial rich message: inline loading skeleton / retry directly under the post. The
            // rich body is a single LazyColumn item, so the fetched remainder appends below and the
            // already-read upper part keeps its position; on success the post is no longer partial
            // and this footer drops out.
            if (showRichFooter && feedRepo != null) {
                item(key = "rich-full-load") {
                    RichPartialFooter(
                        status = richFullStatus,
                        onRetry = { scope.launch { feedRepo.ensureFullRichMessage(anchor.chatId, anchor.id) } },
                        key = anchor.id,
                    )
                }
            }

            // The previous inline "X replies" / "no comments yet" label has been
            // hoisted: the count travels into the top-bar subtitle (visible only when
            // there ARE replies), and the empty / error branches render a full M3E
            // empty-state hero so a channel without discussion no longer reads as
            // "missing list, no explanation" — same visual idiom as
            // [TimelineScreen.EmptyState], so the two screens speak one vocabulary.
            //
            // Loading branch is gated on [rememberDeferredLoading] so a cached
            // anchor + cached empty rows (or a hot LRU hit on a previously-opened
            // thread) goes Loading → Ready in microseconds without ever flashing
            // the spinner — the empty-state hero just appears under the post. The
            // grace window matches [LOADING_OVERLAY_GRACE_MS] used by media
            // overlays, so the entire app shares one "what counts as a slow load
            // worth surfacing?" threshold.
            // Override short-circuit: same empty-state hero shape as the live
            // disabled/empty branches, just with caller-supplied copy. Wins over
            // the live thread state so callers without a repository never have
            // to construct a stub flow.
            if (disabledOverride != null) {
                val override = disabledOverride
                item(key = "override") {
                    CommentsEmptyState(
                        symbol = override.symbol,
                        title = override.title,
                        body = override.body,
                        actionLabel = override.actionLabel,
                        onAction = override.onAction,
                    )
                }
                return@LazyColumn
            }
            when (val s = threadState) {
                CommentsRepository.ThreadState.Loading -> if (showLoadingOverlay) {
                    item(key = "loading") {
                        Box(modifier = Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                            LoadingIndicator()
                        }
                    }
                }
                is CommentsRepository.ThreadState.Ready -> if (s.rows.isEmpty()) {
                    item(key = "empty") {
                        CommentsEmptyState(
                            symbol = "chat_bubble",
                            title = stringResource(R.string.comments_empty_title),
                            body = stringResource(R.string.comments_empty_body),
                        )
                    }
                } else {
                    if (showOlderRow) {
                        item(key = "older") {
                            EarlierCommentsRow(
                                state = olderState,
                                onLoad = onLoadOlder,
                                autoPages = if (guestThread != null) AUTO_LOAD_PAGES else 1,
                            )
                        }
                    }
                    itemsIndexed(
                        items = threadItems,
                        key = { _, item -> item.key },
                        contentType = { _, item -> if (item is ThreadItem.Comment) "comment" else "more-replies" },
                    ) { index, item ->
                        val rails = threadRailSegments.getOrNull(index) ?: RailSegments.None
                        if (item is ThreadItem.MoreReplies) {
                            MoreRepliesRow(
                                item = item,
                                rails = rails,
                                onClick = { expandedBranches = expandedBranches.add(item.rootId) },
                                modifier = Modifier.animateItem(
                                    fadeInSpec = HortayMotion.quietEffects<Float>(),
                                    placementSpec = HortayMotion.quietSpatial<IntOffset>(),
                                    fadeOutSpec = HortayMotion.quietEffects<Float>(),
                                ),
                            )
                            return@itemsIndexed
                        }
                        val row = (item as ThreadItem.Comment).row
                        // [s.threadChatId] is the linked discussion supergroup — the
                        // chat reactions live in for every comment. Captured fresh
                        // per `Ready` emission so a re-resolved anchor (rare, but
                        // possible if TDLib migrates the discussion group) routes
                        // subsequent taps to the new chat without a screen rebuild.
                        var pickerOpen by remember(row.message.id) { mutableStateOf(false) }
                        var selectTextOpen by remember(row.message.id) { mutableStateOf(false) }
                        // Picker → chip hand-off for the choose animation (see
                        // [ReactionEffectRequest]); per item, so a recycled row starts clean.
                        val reactionEffect = rememberReactionEffectRequest()
                        val menuAnchor = remember { ContextMenuAnchor() }
                        val commentIds = row.message.albumMessageIds.ifEmpty { listOf(row.message.id) }
                        // Reads [translationsMap] so a landed translation recomposes this row.
                        val translation = if (translationsMap.isEmpty()) null else translationOf(row.message.chatId, commentIds)
                        CommentNode(
                            row = row,
                            translation = translation,
                            effectRequest = reactionEffect,
                            rails = rails,
                            // Inserted / removed / reordered comments fade and glide instead of
                            // teleporting. Comment rows only: the pinned post item stays
                            // unanimated because the hero-open scroll and the restored-scroll
                            // gate position the list against it. (The main feed retired
                            // animateItem for good — see TimelineFeedColumn — but a thread
                            // has no arrivals pill or anchored smart-scroll for placement
                            // springs to fight.) The quiet, non-overshooting tier: a comment row
                            // is a recurring surface, and the expressive spring made every
                            // arrival and re-nest bounce (see [HortayMotion]).
                            modifier = Modifier.animateItem(
                                fadeInSpec = HortayMotion.quietEffects<Float>(),
                                placementSpec = HortayMotion.quietSpatial<IntOffset>(),
                                fadeOutSpec = HortayMotion.quietEffects<Float>(),
                            ).contextMenuAnchor(menuAnchor)
                                .dissolveSource(dissolve, s.threadChatId, row.message.id),
                            onQuoteClick = { reply ->
                                // Jump to the quoted comment, or to the post above the thread
                                // when the quote is from it, and light up the quoted words.
                                // A quoted comment hidden in a collapsed branch opens it first.
                                if (s.rows.any { it.message.id == reply.replyToMessageId }) {
                                    scope.launch { revealComment(s.rows, reply.replyToMessageId, reply.excerpt) }
                                } else if (quotesAnchor(reply, anchor, s.threadChatId)) {
                                    QuoteHighlights.show(anchor.chatId, anchor.id, reply.excerpt)
                                    scope.launch { listState.animateScrollToItem(0) }
                                } else if (guestThread != null) {
                                    // A guest thread holds only part of the comments: fetch the
                                    // window around the quoted one, then jump to it once listed.
                                    scope.launch {
                                        if (guestThread.loadAround(reply.replyToMessageId)) {
                                            val loaded = guestThread.state.value as? CommentsRepository.ThreadState.Ready
                                            if (loaded != null) revealComment(loaded.rows, reply.replyToMessageId, reply.excerpt)
                                        }
                                    }
                                }
                                // Otherwise the quoted comment isn't loaded (older page, deleted):
                                // nothing on screen can match, so stay put rather than jumping
                                // to the post and lighting a highlight that can't land.
                            },
                            onMediaClick = { items, idx ->
                                viewer.open(items, idx, protectedContent = row.message.protectedContent)
                            },
                            onReactionTap = { item ->
                                onReactionToggle(
                                    s.threadChatId,
                                    row.message.id,
                                    row.message.reactions,
                                    item.kind,
                                    item.isChosen,
                                )
                            },
                            // Long-press a comment to react with a reaction it doesn't
                            // already carry — same picker the feed/anchor uses.
                            onLongPress = { pickerOpen = true },
                            onShowReactors = { kind ->
                                reactorsRequest = ReactorsRequest(s.threadChatId, row.message.id, row.message.reactions, kind)
                            },
                            onOpenInTelegram = pinnedPostInteractions.onOpenClick,
                        )
                        if (pickerOpen) {
                            CommentContextMenu(
                                anchor = menuAnchor,
                                currentReactions = row.message.reactions,
                                // A protected chat forbids copying: no text, no Copy row.
                                commentText = if (row.message.protectedContent) "" else row.message.content.captionPlain,
                                fetchAvailableReactions = { fetchAvailableReactions(s.threadChatId, row.message.id) },
                                onPick = { kind, alreadyChosen ->
                                    if (!alreadyChosen) reactionEffect.request(kind)
                                    onReactionToggle(
                                        s.threadChatId,
                                        row.message.id,
                                        row.message.reactions,
                                        kind,
                                        alreadyChosen,
                                    )
                                },
                                onShowReactors = if (row.message.reactions.canListReactors()) {
                                    {
                                        reactorsRequest = ReactorsRequest(
                                            s.threadChatId,
                                            row.message.id,
                                            row.message.reactions,
                                            kind = null,
                                        )
                                    }
                                } else null,
                                onSelectText = { selectTextOpen = true },
                                // Same rule as the post menu: offered whenever there is text
                                // and a translator, protected chats included.
                                translated = if (translations != null && row.message.content.captionPlain.isNotBlank()) {
                                    translation != null
                                } else null,
                                onToggleTranslation = {
                                    if (translation != null) {
                                        commentIds.forEach { translations?.clear(row.message.chatId, it) }
                                    } else if (translations != null) {
                                        actionScope.launch { translations.translate(row.message.chatId, commentIds.first()) }
                                    }
                                },
                                onReport = if (canReportComments && onReport != null) {
                                    { onReport(s.threadChatId, row.message.id) }
                                } else null,
                                onDismiss = { pickerOpen = false },
                            )
                        }
                        if (selectTextOpen && !row.message.protectedContent) {
                            CommentSelectTextSheet(
                                text = row.message.content.captionPlain,
                                onDismiss = { selectTextOpen = false },
                            )
                        }
                    }
                }
                is CommentsRepository.ThreadState.Error -> if (guestThread != null) {
                    // The public widget won't show this post's comments (no linked group,
                    // or the discussion is closed to anonymous readers). Not "comments are
                    // off": the reader may still find them in Telegram.
                    item(key = "guest-unavailable") {
                        CommentsEmptyState(
                            symbol = "chat_bubble",
                            title = stringResource(R.string.web_comments_unavailable_title),
                            body = stringResource(R.string.web_comments_not_shown),
                            actionLabel = stringResource(R.string.post_open_telegram),
                            onAction = { pinnedPostInteractions.onOpenClick(anchor) },
                            secondaryLabel = onSignIn?.let { stringResource(R.string.action_sign_in) },
                            onSecondary = onSignIn,
                        )
                    }
                } else if ((post.commentCount ?: 0) > 0) {
                    // The post itself reports comments, so "the author hasn't linked a
                    // discussion group" would be false — the thread lookup failed. Offer a
                    // retry that discards the cached negative answer.
                    item(key = "load-failed") {
                        CommentsEmptyState(
                            symbol = "cloud_off",
                            title = stringResource(R.string.comments_load_failed_title),
                            body = stringResource(R.string.comments_load_failed_body),
                            actionLabel = stringResource(R.string.comments_retry),
                            onAction = {
                                repo?.forgetThread(post.chatId, candidateIds)
                                threadRetryNonce++
                            },
                        )
                    }
                } else {
                    item(key = "disabled") {
                        CommentsEmptyState(
                            symbol = "chat_bubble",
                            title = stringResource(R.string.comments_disabled_title),
                            body = stringResource(R.string.comments_disabled_body),
                        )
                    }
                }
                CommentsRepository.ThreadState.LoadFailed -> item(key = "load-failed") {
                    if (guestThread != null) {
                        // Network error, or the widget answered with markup we can't read:
                        // retry, or read the thread where it certainly works.
                        CommentsEmptyState(
                            symbol = "cloud_off",
                            title = stringResource(R.string.comments_load_failed_title),
                            body = stringResource(R.string.web_comments_load_failed_body),
                            actionLabel = stringResource(R.string.comments_retry),
                            onAction = {
                                guestThread.retry()
                                threadRetryNonce++
                            },
                            secondaryLabel = stringResource(R.string.post_open_telegram),
                            onSecondary = { pinnedPostInteractions.onOpenClick(anchor) },
                            tertiaryLabel = onSignIn?.let { stringResource(R.string.action_sign_in) },
                            onTertiary = onSignIn,
                        )
                    } else {
                        CommentsEmptyState(
                            symbol = "cloud_off",
                            title = stringResource(R.string.comments_load_failed_title),
                            body = stringResource(R.string.comments_load_failed_body),
                            actionLabel = stringResource(R.string.comments_retry),
                            onAction = { threadRetryNonce++ },
                        )
                    }
                }
            }
        }
    }

    // Revision sheet for the anchor — mirrors ChannelScreen's block, including the
    // remembered Flow: observeRevisions builds a fresh SQLDelight Flow per call and
    // collectAsState keys on the instance, so an un-remembered call would reset the sheet
    // to empty on every recomposition.
    val currentRevisionPost = revisionsForPost
    if (currentRevisionPost != null && archiveRepository != null) {
        val revisionsFlow = remember(currentRevisionPost.chatId, currentRevisionPost.id) {
            archiveRepository.observeRevisions(
                dev.lyo.hortay.data.archive.ChatRef.tdlib(currentRevisionPost.chatId),
                currentRevisionPost.id.toString(),
            )
        }
        val revisions by revisionsFlow.collectAsStateWithLifecycle(
            initialValue = null as kotlinx.collections.immutable.ImmutableList<dev.lyo.hortay.data.archive.PostSnapshot>?,
        )
        dev.lyo.hortay.ui.archive.PostRevisionSheet(
            revisions = revisions,
            onDismiss = { revisionsForPost = null },
            onOpenInTelegram = {
                actionScope.launch { PostActions.openInTelegram(context, channels, currentRevisionPost) }
            },
            mediaResolver = archiveMediaResolver,
        )
    }
}

/**
 * Whether a comment's quote card points at the post above the thread rather than at another
 * comment. Direct hit: the reply names the channel post (or an album sibling). In the
 * discussion group a reply to the post names its discussion-side mirror instead, whose id
 * the UI never sees — so a reply into [threadChatId] counts only when the quoted words are
 * actually in the post's text, which also rules out unloaded older comments.
 */
internal fun quotesAnchor(reply: ReplyPreview, anchor: TimelinePost, threadChatId: Long): Boolean {
    if (reply.replyToChatId == anchor.chatId &&
        (reply.replyToMessageId == anchor.id || reply.replyToMessageId in anchor.albumMessageIds)
    ) {
        return true
    }
    if (reply.replyToChatId != threadChatId) return false
    val excerpt = reply.excerpt.trim()
    return excerpt.isNotEmpty() && quoteRange(anchor.content.captionPlain, excerpt) != null
}

/**
 * Shared empty-state hero for the two terminal branches of [CommentsScreen]:
 * `Ready { rows.isEmpty() }` (discussion is wired but nobody posted yet) and
 * `Error` (channel has no linked discussion group). One composable for both
 * cases — they're the same UX shape, different copy — keeps the visual
 * vocabulary tight: same Flower polygon backdrop as [TimelineScreen.EmptyState]
 * so an empty comments overlay reads as a sibling of an empty feed rather
 * than an unrelated dialog.
 *
 * Sits BELOW the pinned post card in the LazyColumn rather than centring the
 * viewport — the user opened a post first; the post stays the visual anchor
 * and the empty state explains the situation right where comments would have
 * appeared. Generous top/bottom padding makes the hero dominate the empty
 * area below the post without fighting it for attention.
 */
@Composable
private fun CommentsEmptyState(
    symbol: String,
    title: String,
    body: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    /** Quieter follow-up actions under the main one (guest failure states). */
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    tertiaryLabel: String? = null,
    onTertiary: (() -> Unit)? = null,
) {
    val composeShape = HortayExpressive.EmptyStateMask.asComposeShape()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 56.dp, bottom = 64.dp, start = 32.dp, end = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 96 dp polygon-masked tile + 40 dp glyph — single largest expressive
        // form on screen at this moment. Matches [TimelineScreen.ExpressiveEmptyHero]'s
        // recipe; kept inline (rather than extracted to a shared composable) so
        // the two screens evolve independently if comments empty state grows
        // its own affordances (e.g. retry on transient error) later.
        Box(
            modifier = Modifier
                .size(96.dp)
                .background(MaterialTheme.colorScheme.secondaryContainer, composeShape),
            contentAlignment = Alignment.Center,
        ) {
            Symbol(
                name = symbol,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                size = 40.dp,
            )
        }
        Spacer(Modifier.height(20.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(HortaySpacing.sm))
        Text(
            text = body,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(20.dp))
            androidx.compose.material3.Button(onClick = onAction) {
                Text(actionLabel)
            }
        }
        val quiet = listOfNotNull(
            secondaryLabel?.let { label -> onSecondary?.let { label to it } },
            tertiaryLabel?.let { label -> onTertiary?.let { label to it } },
        )
        if (quiet.isNotEmpty()) {
            Spacer(Modifier.height(HortaySpacing.sm))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(HortaySpacing.sm, Alignment.CenterHorizontally)) {
                quiet.forEach { (label, onClick) ->
                    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(label, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

/**
 * Guest threads hold a window of the comments, and a signed-in thread opens with only its
 * newest pages: this row, between the post and the oldest loaded comment, fetches the page
 * before it.
 *
 * It loads on its own each time it comes into view (enters composition) — including a
 * fresh open — and keeps loading page after page while it stays in view, showing only a
 * loading indicator, so an ordinary thread fills in completely and the row never asks for
 * a tap it doesn't need. The chain stops after [autoPages] pages per visit: while the
 * pinned post fills the screen the loaded page lands BELOW the row, so an unbounded chain
 * would walk a thousand-comment thread to its start while the reader sits still (with a
 * comment on screen the page lands above it and the row scrolls away, see
 * [KeepReaderInPlaceOnOlderPage]). Past that cap (more pages, row still in
 * view) and after a failure it is a plain button — never an automatic retry loop.
 */
@Composable
private fun EarlierCommentsRow(
    state: OlderComments,
    onLoad: () -> Unit,
    /**
     * Pages fetched on their own per visit. A signed-in thread passes 1: each of its pages is
     * a `GetMessageThreadHistory` request against Telegram's per-window history cap, so it
     * fetches one page per arrival at the edge and leaves further ones to the button.
     */
    autoPages: Int = AUTO_LOAD_PAGES,
) {
    val latestOnLoad by rememberUpdatedState(onLoad)
    val latestState by rememberUpdatedState(state)
    // Spinner from the first frame until the fired load moves the state on, so the button
    // text never flashes before the automatic load starts.
    // Spinner from the first frame until the automatic chain ends, so the button text never
    // flashes between two chained pages.
    var autoLoading by remember { mutableStateOf(state == OlderComments.Available) }
    LaunchedEffect(Unit) {
        var fired = 0
        while (fired < autoPages && latestState == OlderComments.Available) {
            latestOnLoad()
            fired++
            val settled = withTimeoutOrNull(AUTO_LOAD_SETTLE_MS) {
                snapshotFlow { latestState }.first { it != OlderComments.Available }
                snapshotFlow { latestState }.first { it != OlderComments.Loading }
            }
            if (settled == null) break
        }
        autoLoading = false
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(horizontal = HortaySpacing.lg, vertical = HortaySpacing.xs),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (state == OlderComments.Loading || autoLoading) {
            LoadingIndicator(modifier = Modifier.size(32.dp).align(Alignment.Center))
        } else {
            TextButton(onClick = onLoad, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(
                    text = stringResource(
                        if (state == OlderComments.Failed) R.string.comments_earlier_failed else R.string.comments_show_earlier,
                    ),
                )
            }
        }
    }
}

/**
 * Keeps the comment the reader is looking at in place when a page of older comments lands
 * above it. The list is keyed, so Compose already holds the first visible item still — but
 * near the top of a thread that first item is the pinned post or the earlier-comments row,
 * not a comment, and anchoring on it pushed the comments the reader was on down by a whole
 * page. When an older page was prepended (the previous first comment now sits further down)
 * and the first visible item was such a leading row, this re-anchors on the first visible
 * comment at its previous offset, in the same frame: [SideEffect] runs after the new items
 * are composed and before they are measured, so `requestScrollToItem` applies to that very
 * measure and the reader never sees the jump. A comment as first visible item is left to
 * Compose's key anchoring, and so is a pinned post that still covers most of the screen —
 * there the reader is on the post, and the page opens below it.
 */
@Composable
private fun KeepReaderInPlaceOnOlderPage(
    listState: LazyListState,
    items: List<ThreadItem>,
    leadingCount: Int,
) {
    val tracker = remember(listState) { OlderPageTracker() }
    SideEffect { tracker.onItems(listState, items, leadingCount) }
}

/** Last list contents seen by [KeepReaderInPlaceOnOlderPage]; plain fields, written only in [SideEffect]. */
private class OlderPageTracker {
    private var lastItems: List<ThreadItem> = emptyList()
    private var lastLeading = 0

    fun onItems(listState: LazyListState, items: List<ThreadItem>, leading: Int) {
        val before = lastItems
        val beforeLeading = lastLeading
        lastItems = items
        lastLeading = leading
        if (before === items || before.isEmpty() || items.isEmpty()) return
        val oldFirstKey = before.first().key
        if (items.first().key == oldFirstKey) return
        // Not a prepend (a full replacement, or the old first comment was deleted).
        if (items.none { it.key == oldFirstKey }) return
        // Layout of the frame before these items: what the reader is looking at now.
        val layout = listState.layoutInfo
        val visible = layout.visibleItemsInfo
        val first = visible.firstOrNull() ?: return
        if (first.index >= beforeLeading) return
        // The pinned post still fills most of the screen (a fresh open, a long post): the
        // reader is on the post, which Compose's own anchoring keeps still.
        if (first.index == 0 && (first.offset + first.size) * 2 > layout.viewportEndOffset) return
        val anchor = visible.firstOrNull { it.index >= beforeLeading } ?: return
        val at = items.indexOfFirst { it.key == anchor.key }
        if (at < 0) return
        // A negative scroll offset puts the item that far below the viewport start.
        listState.requestScrollToItem(leading + at, -anchor.offset)
    }
}

/** How long the earlier-comments row waits for one automatically fired page to land. */
private const val AUTO_LOAD_SETTLE_MS = 10_000L

/** Pages the earlier-comments row loads on its own per visit before it turns into a button. */
private const val AUTO_LOAD_PAGES = 3

/** How long a quote jump waits for loaded or opened rows to reach the list. */
private const val QUOTE_JUMP_SETTLE_MS = 2_000L

/** Saves the opened branches of [CommentsScreen] as their top-level comment ids. */
private val ExpandedBranchesSaver = Saver<PersistentSet<Long>, LongArray>(
    save = { it.toLongArray() },
    restore = { it.toList().toPersistentSet() },
)

/**
 * The quiet "Show N more replies" row closing a collapsed reply branch (see
 * [visibleThreadItems]). It sits at reply depth, so the branch's connector rail elbows into
 * the first face exactly as it would into a reply's avatar: the faces start at the depth-1
 * avatar's x and centre on the same line ([BUBBLE_VERTICAL_DP] + half a reply avatar, which
 * is half of the row's 48 dp minimum height). Tapping it opens the branch in place — the
 * hidden replies slot in under it while every row above keeps its key, so the list stays put.
 */
@Composable
private fun MoreRepliesRow(
    item: ThreadItem.MoreReplies,
    rails: RailSegments,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = pluralStringResource(R.plurals.comments_more_replies, item.hiddenCount, item.hiddenCount)
    val ring = MaterialTheme.colorScheme.background
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = MORE_REPLIES_MIN_HEIGHT_DP.dp)
            .drawThreadRails(rails, visualDepth = 1, color = MaterialTheme.colorScheme.outlineVariant)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = (ROW_HORIZONTAL_DP + INDENT_STEP_DP).dp, end = ROW_HORIZONTAL_DP.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (item.faces.isNotEmpty()) {
            // Decorative: the label already says what the row does.
            Row(
                horizontalArrangement = Arrangement.spacedBy((-MORE_REPLIES_FACE_OVERLAP_DP).dp),
                modifier = Modifier.clearAndSetSemantics {},
            ) {
                item.faces.forEach { face ->
                    TdAvatar(
                        name = face.senderName,
                        thumb = face.avatarThumb,
                        fileId = face.avatarFileId,
                        remoteUrl = face.avatarUrl,
                        size = MORE_REPLIES_FACE_DP.dp,
                        textStyle = MaterialTheme.typography.labelSmall,
                        nameColor = face.nameColor,
                        modifier = Modifier.border(1.5.dp, ring, CircleShape),
                    )
                }
            }
            Spacer(Modifier.width(HortaySpacing.sm))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = HortaySpacing.xs),
        )
    }
}

/** Minimum height of the "Show N more replies" row — a full touch target. */
private const val MORE_REPLIES_MIN_HEIGHT_DP = 48
/** Diameter of a commenter face on the "Show N more replies" row. */
private const val MORE_REPLIES_FACE_DP = 20
/** How far each face on that row tucks under the one before it. */
private const val MORE_REPLIES_FACE_OVERLAP_DP = 6

/**
 * E1/E2 — one comment row.
 *
 * **Avatar stepping (E2):** top-level comments (depth 0) render a 36 dp avatar; every
 * reply (depth ≥ 1) renders 28 dp. The smaller reply avatar plus the indent gives instant
 * parent/child parsing.
 *
 * **Depth cap (E1):** visual indent is capped at [MAX_VISUAL_DEPTH] (2). Rows deeper than
 * that render at the depth-2 indent — the data depth is untouched (the explicit reply
 * quote-card on the bubble still carries the precise relation), the layout just stops
 * staircasing off the right edge on a phone.
 *
 * **Connector rails — history.** A curved per-row connector ("parent avatar → child row")
 * was tried and removed: a row only knew its own depth, so the line started at the CHILD
 * row's top edge — visually disconnected from the parent's avatar (a gap the height of
 * the parent's text), and broken between consecutive siblings. On device it read as
 * stray marks, not threading. A real Threads-style rail needs parent-owns-children
 * knowledge — don't reintroduce a per-row approximation that guesses it.
 *
 * **Connector rails — current.** That knowledge now comes from the whole thread:
 * [threadRails] walks the depth-first row list once and hands each row its [rails] — the
 * exact slices of every rail that cross it. The PARENT row draws its own rail from its
 * avatar's bottom centre down to its bottom edge; every row in between draws the full-height
 * slice; the reply draws the elbow from its top edge into its avatar. Rows sit edge to edge
 * in the list (no item spacing), so the slices meet into one unbroken line from the parent
 * avatar to each reply avatar, siblings included. Drawn in the row's own draw pass
 * ([drawWithCache] behind the content) — no extra layout nodes — at [RAIL_STROKE_DP] in
 * `outlineVariant`, and mirrored for RTL.
 */
@Composable
private fun CommentNode(
    row: ThreadRow,
    rails: RailSegments,
    onQuoteClick: (ReplyPreview) -> Unit,
    onMediaClick: (List<AlbumItem>, Int) -> Unit,
    onReactionTap: (ReactionItem) -> Unit,
    onLongPress: () -> Unit,
    onShowReactors: (ReactionKind?) -> Unit,
    onOpenInTelegram: (TimelinePost) -> Unit,
    modifier: Modifier = Modifier,
    effectRequest: ReactionEffectRequest? = null,
    /** The comment's text in the reader's language, shown instead of the original; null = original. */
    translation: FormattedText? = null,
) {
    val visualDepth = row.depth.coerceAtMost(MAX_VISUAL_DEPTH)
    val avatarSize = if (row.depth >= 1) REPLY_AVATAR_DP.dp else TOP_AVATAR_DP.dp
    val indent = (visualDepth * INDENT_STEP_DP).dp
    val haptics = LocalHapticFeedback.current
    val railColor = MaterialTheme.colorScheme.outlineVariant

    // Long-press surface lives on the OUTER full-width row, BEFORE the horizontal
    // padding — the press highlight paints edge-to-edge like a list item instead of
    // a bare rectangle hugging the bubble's text. Inner tap targets (avatar, author
    // name, reaction chips, media) still win over this surface.
    //
    // A comment has no tap action, so this is a long-press detector, not a
    // `combinedClickable(onClick = {})`: that one rippled on every tap and announced every
    // comment as a button that did nothing. The ripple now plays only when the long-press
    // fires, and screen readers get the long-press as a labelled action of the row.
    val interactionSource = remember { MutableInteractionSource() }
    val currentLongPress by rememberUpdatedState(onLongPress)
    val longPressLabel = stringResource(R.string.post_more_actions)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .drawThreadRails(rails, visualDepth, railColor)
            .indication(interactionSource, ripple())
            .pointerInput(interactionSource) {
                detectTapGestures(
                    onLongPress = { offset ->
                        val press = PressInteraction.Press(offset)
                        interactionSource.tryEmit(press)
                        interactionSource.tryEmit(PressInteraction.Release(press))
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        currentLongPress()
                    },
                )
            }
            .semantics {
                onLongClick(label = longPressLabel) {
                    currentLongPress()
                    true
                }
            }
            .padding(horizontal = ROW_HORIZONTAL_DP.dp),
    ) {
        if (indent > 0.dp) {
            Spacer(Modifier.width(indent))
        }
        CommentBubble(
            row = row,
            onQuoteClick = onQuoteClick,
            avatarSize = avatarSize,
            onMediaClick = onMediaClick,
            onReactionTap = onReactionTap,
            onShowReactors = onShowReactors,
            onOpenInTelegram = onOpenInTelegram,
            modifier = Modifier.weight(1f),
            effectRequest = effectRequest,
            translation = translation,
        )
    }
}

/**
 * Threads-style flat comment: avatar in left rail, header (name + time) and body in right
 * column. No surface fill or rounded corners — just whitespace separates entries. The body
 * and reactions are rendered through the same [PostBody] / [ReactionChip] used by the feed
 * so any media type the timeline shows works here too — including new content types the
 * old comment renderer missed (animated emoji, checklists, expired-media placeholders).
 */
@Composable
private fun CommentBubble(
    row: ThreadRow,
    onQuoteClick: (ReplyPreview) -> Unit,
    avatarSize: androidx.compose.ui.unit.Dp,
    onMediaClick: (List<AlbumItem>, Int) -> Unit,
    onReactionTap: (ReactionItem) -> Unit,
    onShowReactors: (ReactionKind?) -> Unit,
    onOpenInTelegram: (TimelinePost) -> Unit,
    modifier: Modifier = Modifier,
    effectRequest: ReactionEffectRequest? = null,
    translation: FormattedText? = null,
) {
    val message = row.message
    // Reads the latest message so the lambda stays stable across reaction / view updates.
    val latestMessage by rememberUpdatedState(message)
    val openMessage = remember(onOpenInTelegram) { { onOpenInTelegram(latestMessage) } }
    val opener = dev.lyo.hortay.ui.users.LocalUserProfileOpener.current
    // Tap surface for the avatar + author name → user-profile sheet. Guarded by
    // senderUserId because comments authored by a chat (channel posting on behalf
    // of the discussion supergroup, rare anonymous-admin case) have no human
    // identity to render — the tap stays inert there instead of opening an empty sheet.
    val userTap: (() -> Unit)? = message.senderUserId?.let { id -> { opener.open(id) } }
    // Telegram's colour for the author's name (Unspecified — the default text colour — when
    // the comment carries none). Resolved once per row; a removed comment stays neutral.
    val authorNameColor = rememberPeerNameColor(message.nameColor.takeUnless { message.isDeleted })
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = BUBBLE_VERTICAL_DP.dp),
    ) {
        // E2 — avatar size is passed down from [CommentNode]: 36 dp for top-level
        // comments, 28 dp for replies. The fallback-initial text style steps with it
        // so the letter stays proportionate inside the smaller disc.
        TdAvatar(
            name = message.senderName,
            thumb = message.avatarThumb,
            fileId = message.avatarFileId,
            remoteUrl = message.avatarUrl,
            size = avatarSize,
            nameColor = message.nameColor,
            textStyle = if (avatarSize >= TOP_AVATAR_DP.dp) {
                MaterialTheme.typography.titleSmall
            } else {
                MaterialTheme.typography.labelLarge
            },
            modifier = if (userTap != null) {
                Modifier
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .clickable(role = Role.Button, onClick = userTap)
            } else Modifier,
        )
        Spacer(Modifier.width(HortaySpacing.md))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = message.senderName,
                    style = MaterialTheme.typography.titleSmall,
                    color = authorNameColor,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .let { mod ->
                            if (userTap != null) {
                                mod.clip(MaterialTheme.shapes.extraSmall).clickable(role = Role.Button, onClick = userTap)
                            } else mod
                        },
                )
                if (message.isSenderPremium || message.senderEmojiStatusId != null) {
                    Spacer(Modifier.width(HortaySpacing.xs))
                    PremiumStatusBadge(
                        isPremium = message.isSenderPremium,
                        emojiStatusId = message.senderEmojiStatusId,
                        size = 14.dp,
                    )
                }
                Spacer(Modifier.width(HortaySpacing.sm))
                if (message.editDate > 0L) {
                    Symbol(
                        name = "edit",
                        contentDescription = stringResource(R.string.post_badge_edited),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        size = 13.dp,
                    )
                    Spacer(Modifier.width(HortaySpacing.xs))
                }
                Text(
                    text = formatRelative(message.date),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Show the quote card ONLY for explicit user-selected quotes. Plain reply
            // relations are structural noise here — every top-level comment is a reply
            // to the host post, and every nested reply already sits visually under its
            // parent comment via the thread indentation. Surfacing a quote card for those
            // would just duplicate context the layout already conveys.
            message.reply?.takeIf { it.isQuote }?.let {
                Spacer(Modifier.height(HortaySpacing.sm))
                // The quoted author's colour (Telegram's reply rule), else the theme accent.
                ReplyBlock(
                    it,
                    accent = rememberPeerAccent(it.nameColor.takeUnless { message.isDeleted }),
                    onClick = { onQuoteClick(it) },
                )
            }

            Spacer(Modifier.height(HortaySpacing.sm))
            // A comment's voice note / round video gets listened marks but no auto-next or
            // jump back (isComment — the thread id isn't known at this level). None in guest
            // mode or for a deleted comment.
            val guestMode = dev.lyo.hortay.ui.media.LocalWebStaleMedia.current != null
            val playbackSource = remember(message.chatId, message.id, message.isDeleted, guestMode) {
                if (guestMode || message.isDeleted) null
                else dev.lyo.hortay.ui.media.AudioPlaybackSession.MessageRef(message.chatId, message.id, isComment = true)
            }
            CompositionLocalProvider(
                LocalQuoteHighlight provides QuoteHighlights.forPost(message.chatId, message.albumMessageIds + message.id),
                // Block quotes and the link preview inside the comment wear its author's colour.
                LocalPostAccent provides rememberPeerAccent(message.nameColor.takeUnless { message.isDeleted }),
                dev.lyo.hortay.ui.media.LocalPlaybackSource provides playbackSource,
            ) {
                PostBody(
                    content = message.content,
                    onMediaClick = { _, idx ->
                        message.content.toAlbumItems()?.let { items -> onMediaClick(items, idx) }
                    },
                    expanded = true,
                    translation = translation,
                    // File rows, open-in-Telegram cards and the unsupported placeholder
                    // open the comment in Telegram, as they do in the feed.
                    onOpenInSource = openMessage,
                    contentProtected = message.protectedContent,
                )
            }

            // A bot's inline keyboard under the comment, as under a feed post; a deleted
            // comment's buttons would act on a message that no longer exists.
            message.inlineKeyboard?.takeIf { !message.isDeleted }?.let { keyboard ->
                Spacer(Modifier.height(HortaySpacing.sm))
                InlineKeyboardBlock(
                    keyboard = keyboard,
                    chatId = message.chatId,
                    onOpenInSource = openMessage,
                )
            }

            if (message.reactions.items.isNotEmpty()) {
                // xxs, not sm: each chip now reserves a taller touch box than it draws
                // (see [ReactionChip]), and that slack already supplies the visible gap.
                Spacer(Modifier.height(HortaySpacing.xxs))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Paid (⭐) reactions are read-only, as in the feed: the tap explains
                    // why instead of dispatching a toggle that TDLib can't accept.
                    val bus = dev.lyo.hortay.ui.main.LocalUserMessageBus.current
                    val paidExplainer = stringResource(R.string.reactions_paid_explainer)
                    val whoReactedLabel = stringResource(R.string.reactions_who_reacted)
                    // TDLib says whether the reactor list can be fetched; paid (⭐) buckets
                    // never filter it. A plain tap still toggles the reaction.
                    val canListReactors = message.reactions.canGetAddedReactions
                    // Key by reaction-bucket identity, not slot — see [ReactionChip] call
                    // site in PostCard for why a positional loop renders the wrong custom
                    // emoji when TDLib re-ranks the buckets mid-read.
                    message.reactions.items.forEachIndexed { idx, item ->
                        key(item.kind.stableKey) {
                            if (idx > 0) Spacer(Modifier.width(HortaySpacing.sm))
                            val isPaid = item.kind is ReactionKind.Paid
                            ReactionChip(
                                item,
                                onClick = if (isPaid) {
                                    {
                                        bus?.post(
                                            text = paidExplainer,
                                            severity = dev.lyo.hortay.data.UserMessageBus.Severity.Info,
                                        )
                                    }
                                } else {
                                    { onReactionTap(item) }
                                },
                                disabled = isPaid,
                                effectRequest = effectRequest,
                                // Group reactions aren't anonymous: a few reactors show as faces.
                                showSenderFaces = true,
                                onLongClick = if (canListReactors && !isPaid) {
                                    { onShowReactors(item.kind) }
                                } else null,
                                onLongClickLabel = whoReactedLabel.takeIf { canListReactors && !isPaid },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Long-press menu of a single comment: the reaction capsule above it and Reactions, Copy
 * text, Select text, Translate and Report below (each only when it applies, by the post
 * menu's rules), anchored to the comment row — the same [AnchoredContextMenu] and
 * [dev.lyo.hortay.ui.timeline.ReactionPickerStrip] the feed's post menu uses, so feed and
 * thread reactions look and behave identically. If the chat exposes no reactions and the
 * comment has no text there is nothing to offer, and the menu dismisses itself.
 */
@Composable
private fun CommentContextMenu(
    anchor: ContextMenuAnchor,
    currentReactions: Reactions,
    commentText: String,
    fetchAvailableReactions: suspend () -> List<ReactionKind>,
    onPick: (kind: ReactionKind, alreadyChosen: Boolean) -> Unit,
    /** Opens the "who reacted" sheet; null when the comment has no listable reactions. */
    onShowReactors: (() -> Unit)?,
    /** Opens [CommentSelectTextSheet]; offered with Copy text, under the same text rule. */
    onSelectText: () -> Unit,
    /**
     * Whether the comment is shown translated; null when Translate isn't offered (no text,
     * or no translator). Drives the Translate / Show original row.
     */
    translated: Boolean?,
    onToggleTranslation: () -> Unit,
    /** Opens the report flow for this comment; null when the discussion chat can't be reported. */
    onReport: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val context = LocalContext.current
    val canCopy = commentText.isNotBlank()
    val hasListActions = canCopy || onShowReactors != null || translated != null
    var available by remember { mutableStateOf<List<ReactionKind>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        available = fetchAvailableReactions()
        loaded = true
    }
    LaunchedEffect(loaded, available) {
        if (loaded && available.isEmpty() && !hasListActions && onReport == null) onDismiss()
    }
    val chosenKeys = remember(currentReactions) {
        currentReactions.items.filter { it.isChosen }.map { it.kind.stableKey }.toSet()
    }
    AnchoredContextMenu(
        anchor = anchor,
        onDismiss = onDismiss,
        header = {
            if (available.isNotEmpty()) {
                ContextMenuCapsule {
                    ReactionPickerStrip(
                        reactions = available,
                        chosenKeys = chosenKeys,
                        onPick = { kind ->
                            val already = kind.stableKey in chosenKeys
                            haptics.performHapticFeedback(
                                if (already) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn,
                            )
                            close { onPick(kind, already) }
                        },
                    )
                }
            }
        },
        actions = {
            if (hasListActions || onReport != null) {
                ContextMenuCard {
                    if (onShowReactors != null) {
                        ContextMenuItem(
                            symbol = "favorite",
                            label = stringResource(R.string.reactions_title),
                            onClick = { close { onShowReactors() } },
                        )
                    }
                    if (canCopy) {
                        ContextMenuItem(
                            symbol = "content_copy",
                            label = stringResource(R.string.post_copy_text),
                            onClick = {
                                close {
                                    val cm = context.getSystemService(ClipboardManager::class.java)
                                    cm?.setPrimaryClip(ClipData.newPlainText("comment", commentText))
                                }
                            },
                        )
                        ContextMenuItem(
                            symbol = "description",
                            label = stringResource(R.string.post_select_text),
                            onClick = { close { onSelectText() } },
                        )
                    }
                    if (translated != null) {
                        ContextMenuItem(
                            symbol = "translate",
                            label = stringResource(if (translated) R.string.post_show_original else R.string.post_translate),
                            onClick = { close { onToggleTranslation() } },
                        )
                    }
                    if (onReport != null) {
                        if (hasListActions) ContextMenuDivider()
                        ContextMenuItem(
                            symbol = "flag",
                            label = stringResource(R.string.report_action),
                            destructive = true,
                            onClick = { close { onReport() } },
                        )
                    }
                }
            }
        },
    )
}

/**
 * "Select text" for a comment — the comment's text in a [SelectionContainer] with no
 * long-press gesture around it, so the system text toolbar works uncontested. The same
 * reconciliation of "long-press = menu" with partial selection as the post menu's sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CommentSelectTextSheet(text: String, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberExpandedSheetState()) {
        Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
            SelectionContainer {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier
                        .padding(horizontal = 24.dp)
                        .padding(bottom = 40.dp),
                )
            }
        }
    }
}

/**
 * Comments-side reply preview, in the app-wide [AccentFrame] PostCard's ReplyBlock, block quotes
 * and link previews share — see PostCard.ReplyBlock KDoc for the colour rationale. [accent] is
 * the quoted author's peer colour (null → the theme accent); the author's name takes it, the
 * excerpt stays `onSurface`.
 *
 * Sized a touch tighter than the feed variant: `labelSmall` author, 36 dp thumb, 12 dp glyph.
 * Comments are physically smaller cards than feed posts, so the reply chip scales with them.
 */
@Composable
private fun ReplyBlock(reply: ReplyPreview, accent: PeerAccent?, onClick: () -> Unit) {
    val frameAccent = rememberFrameAccent(accent)
    val hasThumb = reply.mediaThumb != null
    AccentFrame(
        accent = frameAccent,
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(
            start = ACCENT_LINE_WIDTH + AccentFrameDefaults.LineGap,
            end = if (hasThumb) AccentFrameDefaults.VerticalPadding else 24.dp,
            top = AccentFrameDefaults.VerticalPadding,
            bottom = AccentFrameDefaults.VerticalPadding,
        ),
        onClick = onClick,
        overlay = if (hasThumb) {
            null
        } else {
            {
                Symbol(
                    name = if (reply.isQuote) "format_quote" else "reply",
                    tint = frameAccent.color1.copy(alpha = HortayAlpha.FAINT),
                    size = 12.dp,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 5.dp, end = 6.dp),
                )
            }
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = reply.authorName,
                    style = MaterialTheme.typography.labelSmall,
                    color = frameAccent.color1,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val bodyText = reply.excerpt.ifBlank { reply.mediaKind.label() }
                if (bodyText.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (reply.excerpt.isBlank()) {
                            reply.mediaKind.symbolName()?.let { name ->
                                Symbol(
                                    name = name,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    size = 12.dp,
                                )
                                Spacer(Modifier.width(HortaySpacing.xs))
                            }
                        }
                        // A hand-picked quote is the point of the card: give it room
                        // instead of clipping it after two lines.
                        Text(
                            text = bodyText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = if (reply.isQuote) QUOTE_MAX_LINES else 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            reply.mediaThumb?.let { thumb ->
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(MaterialTheme.shapes.small)
                        // D1 — reply-preview thumbnail is rectangular photographic / video
                        // content; frame it on the same shape it clips to so a pale image
                        // doesn't dissolve into the tinted reply block on the clean canvas.
                        .mediaFrame(MaterialTheme.shapes.small)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                ) {
                    TdMediaImage(
                        media = thumb,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

// Label/symbol mapping + relative timestamps are shared with the feed via
// dev.lyo.hortay.ui.timeline — see ReplyKindResources.kt and TimeFormat.kt.

/** Avatar diameter at a visual depth: 36 dp top-level, 28 dp for any reply (E2). */
private fun avatarDpAt(visualDepth: Int): Int = if (visualDepth >= 1) REPLY_AVATAR_DP else TOP_AVATAR_DP

/** Row-relative x (dp) of the rail at [column]: the centre of that depth's avatar. */
private fun railColumnDp(column: Int): Float =
    ROW_HORIZONTAL_DP + column * INDENT_STEP_DP + avatarDpAt(column) / 2f

/**
 * Paints this comment row's slices of the thread's connector rails (see [CommentNode] and
 * [threadRails]) behind the row's content. Geometry mirrors the row's own layout constants,
 * so a rail sits exactly under the avatar centre of its column. RTL mirrors every x.
 */
private fun Modifier.drawThreadRails(rails: RailSegments, visualDepth: Int, color: Color): Modifier =
    if (rails.isEmpty) {
        this
    } else {
        drawWithCache {
            val rtl = layoutDirection == LayoutDirection.Rtl
            fun x(dpX: Float): Float = dpX.dp.toPx().let { if (rtl) size.width - it else it }
            val stroke = RAIL_STROKE_DP.dp.toPx()
            val avatarTop = BUBBLE_VERTICAL_DP.dp.toPx()
            val avatarPx = avatarDpAt(visualDepth).dp.toPx()
            val centreY = avatarTop + avatarPx / 2f
            val avatarBottom = avatarTop + avatarPx
            val elbow = if (rails.elbowColumn >= 0) {
                val columnDp = railColumnDp(rails.elbowColumn)
                val avatarStartDp = (ROW_HORIZONTAL_DP + visualDepth * INDENT_STEP_DP).toFloat()
                val radiusDp = RAIL_ELBOW_RADIUS_DP.coerceAtMost(avatarStartDp - columnDp).coerceAtLeast(0f)
                Path().apply {
                    moveTo(x(columnDp), 0f)
                    lineTo(x(columnDp), centreY - radiusDp.dp.toPx())
                    quadraticTo(x(columnDp), centreY, x(columnDp + radiusDp), centreY)
                    lineTo(x(avatarStartDp), centreY)
                }
            } else {
                null
            }
            val elbowStyle = Stroke(width = stroke, cap = StrokeCap.Round)
            onDrawBehind {
                for (column in 0 until MAX_VISUAL_DEPTH + 1) {
                    if (rails.passesThrough(column)) {
                        val cx = x(railColumnDp(column))
                        drawLine(color, Offset(cx, 0f), Offset(cx, size.height), stroke)
                    }
                }
                if (elbow != null) {
                    drawPath(elbow, color, style = elbowStyle)
                    if (rails.elbowContinues) {
                        val cx = x(railColumnDp(rails.elbowColumn))
                        drawLine(color, Offset(cx, centreY), Offset(cx, size.height), stroke)
                    }
                }
                if (rails.startsOwnRail) {
                    val cx = x(railColumnDp(visualDepth))
                    drawLine(color, Offset(cx, avatarBottom), Offset(cx, size.height), stroke)
                }
            }
        }
    }

// E1/E2 thread layout geometry — the connector rails above derive their x from these too.
/** Lead/trail padding of every comment row. */
private const val ROW_HORIZONTAL_DP = 16
/** Horizontal indent added per visual depth level (capped at [MAX_VISUAL_DEPTH]). */
private const val INDENT_STEP_DP = 24
/** Visual indent cap: deeper data depth still renders at this indent (E1 depth cap). */
private const val MAX_VISUAL_DEPTH = 2
/** Top-level comment avatar diameter (E2). */
private const val TOP_AVATAR_DP = 36
/** Reply (depth ≥ 1) avatar diameter (E2). */
private const val REPLY_AVATAR_DP = 28
/** Vertical padding on the comment bubble row. */
private const val BUBBLE_VERTICAL_DP = 10
/** Connector-rail line width. */
private const val RAIL_STROKE_DP = 1.5f
/** Corner radius where a rail's elbow turns into the reply avatar. */
private const val RAIL_ELBOW_RADIUS_DP = 6f

/** Height of the B3 top fade-edge mask under the comments header. */
private const val TOP_FADE_DP = 20

/**
 * Viewport-stable dwell before a visible comment is considered "read" and acked via
 * `viewMessages`. Same 500 ms threshold as the feed's read-mark dwell — comments scroll
 * in the same UX shape, so any other value would make the two screens feel
 * inconsistent. With the discussion-thread chat already opened by
 * [CommentsRepository.threadFlow], the ack only needs `force_read=false`; TDLib
 * advances the thread's `lastReadInboxMessageId` automatically once the message is
 * "viewed in an opened chat" (see tdlib/td#46).
 */
private const val COMMENT_READ_DWELL_MS = 500L

/** Share of a comment row that must be on screen before its dwell counts — same as the feed. */
private const val COMMENT_READ_VISIBLE_FRACTION = 0.6f

/** Lines of a hand-picked quote shown in a comment's quote card. */
private const val QUOTE_MAX_LINES = 4

/**
 * "Original post in <Channel>" under a forwarded anchor: one quiet list row — the source's
 * face, the label, a chevron — closed by the same hairline that closes the post above it.
 * It was a tonal pill first; a filled, centred button between the post and its thread read
 * as a call to action bigger than the thread itself, and wrapped on long channel names.
 */
@Composable
private fun OriginalPostRow(origin: ForwardOrigin.Channel, onClick: () -> Unit) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick)
                .heightIn(min = 48.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TdAvatar(
                name = origin.channelName,
                thumb = origin.avatar?.thumb,
                fileId = origin.avatar?.fileId,
                size = 24.dp,
                nameColor = origin.nameColor,
                textStyle = MaterialTheme.typography.labelSmall,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = stringResource(R.string.comments_open_original, origin.channelName),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Symbol(
                name = "chevron_right",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                size = 20.dp,
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
    }
}

/**
 * Whether a comment's menu offers "Reactions": TDLib must allow fetching the list
 * (`can_get_added_reactions`, false wherever reactions are anonymous) and there must be at least
 * one non-paid reaction to list.
 */
private fun Reactions.canListReactors(): Boolean =
    canGetAddedReactions && items.any { it.kind !is ReactionKind.Paid }
