@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.main

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.lyo.hortay.AppGraph
import dev.lyo.hortay.data.FeedOrder
import dev.lyo.hortay.data.ReactionKind
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.UserMessageBus
import dev.lyo.hortay.data.nav.AppNavKey
import dev.lyo.hortay.data.nav.ArchiveKey
import dev.lyo.hortay.data.nav.ArchiveSettingsKey
import dev.lyo.hortay.data.nav.ChannelMediaKey
import dev.lyo.hortay.data.nav.ChannelKey
import dev.lyo.hortay.data.nav.CommentsKey
import dev.lyo.hortay.data.nav.HomeKey
import dev.lyo.hortay.data.nav.StoriesKey
import dev.lyo.hortay.data.nav.TranscriptionSettingsKey
import dev.lyo.hortay.data.nav.StoryKey
import dev.lyo.hortay.data.nav.WebChannelKey
import dev.lyo.hortay.data.nav.WebChannelMediaKey
import dev.lyo.hortay.ui.archive.ArchiveScreen
import dev.lyo.hortay.ui.archive.ArchiveSettingsScreen
import dev.lyo.hortay.ui.archive.ArchiveSettingsViewModel
import dev.lyo.hortay.ui.archive.ArchiveViewModel
import dev.lyo.hortay.ui.archive.openArchiveEntryInTelegram
import dev.lyo.hortay.ui.channels.ChannelMediaScreen
import dev.lyo.hortay.ui.channels.ChannelMediaViewModel
import dev.lyo.hortay.ui.channels.followedChannelsUi
import dev.lyo.hortay.ui.comments.CommentsScreen
import dev.lyo.hortay.ui.timeline.ChannelScreen
import dev.lyo.hortay.ui.timeline.openForwardSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Renders a single Navigation 3 detail entry ([AppNavKey]) to its screen, with the exact
 * dependency/callback wiring the old `NavOverlayRenderer` + `RenderNavEntry` used.
 *
 * Called from `NavDisplay`'s `entryProvider` in [MainScaffold] (one `entry<T>` per detail key).
 * Nav3 owns what the hand-rolled stack used to: the back-stack list, predictive back (so the
 * per-layer graphicsLayer transform is gone), per-entry saveable state and per-entry
 * `ViewModelStore` (via the NavDisplay entry decorators — replacing the custom `NavEntryHost`,
 * which is why drilling the same channel repeatedly no longer leaks a ViewModel).
 *
 * [HomeKey] is rendered inline in [MainScaffold] (the tab scaffold sits beneath the NavDisplay),
 * and [WebChannelKey] is guest-mode only — both are no-ops here.
 */
@Composable
internal fun RenderNavKey(
    key: AppNavKey,
    graph: AppGraph,
    padding: PaddingValues,
    feedOrder: FeedOrder,
    scope: CoroutineScope,
    onPopNav: () -> Unit,
    onPushComments: (TimelinePost) -> Unit,
    onShowFullPost: (TimelinePost, Int) -> Unit,
    onSafelyOpenChannel: (chatId: Long, scrollTo: Long?) -> Unit,
    onOpenReport: (chatId: Long, messageId: Long?) -> Unit,
    onPostReportClick: (TimelinePost) -> Unit,
    canReportPost: (TimelinePost) -> Boolean,
    onLinkNotFound: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    // Channel topics are opt-in (Settings → Feed); off, the info card has no "Topic" row.
    val channelTopicsOn = graph.settingsStore.channelTopics
        .collectAsStateWithLifecycle(initialValue = false).value
    when (key) {
        is ChannelKey -> ChannelScreen(
            chatId = key.chatId,
            repo = graph.postsRepository,
            channels = graph.channelDirectory,
            commentsRepo = graph.commentsRepository,
            settings = graph.settingsStore,
            bookmarks = graph.bookmarkStore,
            translations = graph.translations,
            channelActions = graph.channelActions,
            ignoredChannels = graph.ignoredChannels,
            channelTopics = if (channelTopicsOn) graph.channelTopics.account else null,
            discovery = graph.channelDiscovery,
            contentPadding = padding,
            onBack = onPopNav,
            onChannelOpen = { cid, scrollTo -> onSafelyOpenChannel(cid, scrollTo) },
            onOpenComments = { post -> onPushComments(post) },
            onShowFullPost = onShowFullPost,
            scrollToMessage = key.scrollToMessageId?.let { key.chatId to it },
            onScrollHandled = {},
            onScrollMissed = onLinkNotFound,
            onReportClick = onPostReportClick,
            canReport = canReportPost,
            onReportChannel = { onOpenReport(key.chatId, null) },
            onOpenMedia = {
                // A repeated tap while this channel's grid is already on top is a no-op.
                val stack = graph.backStack
                val mediaKey = ChannelMediaKey(key.chatId)
                if (stack.lastOrNull() != mediaKey) stack.add(mediaKey)
            },
            feedOrder = feedOrder,
            startupPhase = graph.startupCoordinator.phase,
            archiveRepository = graph.archiveRepository,
            archiveMediaResolver = graph.archivedMediaResolver,
            followedUi = remember(graph) { graph.followedChannelsUi() },
        )

        is CommentsKey -> CommentsScreen(
            post = key.anchor,
            heroAnchorY = key.heroAnchorY,
            repo = graph.commentsRepository,
            feedRepo = graph.postsRepository,
            onDismiss = onPopNav,
            onChannelClick = { p -> onSafelyOpenChannel(p.chatId, null) },
            onAuthorChatClick = { id -> onSafelyOpenChannel(id, null) },
            onForwardSourceClick = { post ->
                openForwardSource(post, openChannel = onSafelyOpenChannel, openUri = uriHandler::openUri)
            },
            onQuotedSourceClick = { post ->
                post.reply?.let { r ->
                    onSafelyOpenChannel(r.replyToChatId, r.replyToMessageId)
                }
            },
            onReactionToggle = { chatId, messageId, snapshot, kind, wasChosen ->
                // Paid (⭐) reactions are read-only in Hortay; never flip or dispatch them.
                if (kind is ReactionKind.Paid) return@CommentsScreen
                val isAnchor = chatId == key.anchor.chatId
                val nowChosen = !wasChosen
                if (isAnchor) {
                    graph.postsRepository.applyOptimisticReaction(chatId, messageId, kind, nowChosen)
                } else {
                    graph.commentsRepository.applyOptimisticReaction(chatId, messageId, snapshot, kind, nowChosen)
                }
                scope.launch {
                    val ok = graph.channelActions.toggleReaction(
                        chatId = chatId,
                        messageId = messageId,
                        kind = kind,
                        isChosen = wasChosen,
                    )
                    if (!ok) {
                        if (isAnchor) {
                            graph.postsRepository.applyOptimisticReaction(chatId, messageId, kind, wasChosen)
                        } else {
                            graph.commentsRepository.clearOptimisticReaction(chatId, messageId)
                        }
                    }
                }
            },
            fetchAvailableReactions = { chatId, messageId ->
                graph.channelActions.availableReactions(chatId, messageId)
            },
            onPollVote = { chatId, messageId, indices ->
                graph.postsRepository.applyOptimisticPollAnswer(chatId, messageId, indices)
                scope.launch {
                    val ok = graph.channelActions.setPollAnswer(chatId, messageId, indices)
                    graph.postsRepository.clearPollPending(chatId, messageId, revert = !ok)
                }
            },
            bookmarks = graph.bookmarkStore,
            channels = graph.channelDirectory,
            archiveRepository = graph.archiveRepository,
            archiveMediaResolver = graph.archivedMediaResolver,
            translations = graph.translations,
            onReport = onOpenReport,
        )

        is ArchiveKey -> {
            val vm = viewModel {
                ArchiveViewModel(graph.archiveRepository, graph.archiveSettingsState, graph.channelDirectory::chatAvatar)
            }
            ArchiveScreen(
                viewModel = vm,
                onBack = onPopNav,
                onOpenSettings = {
                    // Opened from the archive settings page: go back to it instead of
                    // stacking a second copy on top.
                    val stack = graph.backStack
                    if (stack.getOrNull(stack.lastIndex - 1) == ArchiveSettingsKey) onPopNav()
                    else stack.add(ArchiveSettingsKey)
                },
                onOpenInTelegram = { entry -> openArchiveEntryInTelegram(context, entry) },
                mediaResolver = graph.archivedMediaResolver,
            )
        }

        is ArchiveSettingsKey -> {
            val vm = viewModel {
                ArchiveSettingsViewModel(
                    store = graph.archiveSettingsStore,
                    repo = graph.archiveRepository,
                    sweep = graph.archiveSweep,
                )
            }
            ArchiveSettingsScreen(
                viewModel = vm,
                onBack = onPopNav,
                onOpenArchive = { graph.backStack.add(ArchiveKey) },
            )
        }

        is ChannelMediaKey -> {
            // Per-entry ViewModelStore (NavDisplay decorator): one VM per pushed grid,
            // cleared on pop.
            val vm = viewModel {
                ChannelMediaViewModel(graph.channelMedia, key.chatId, graph.channelDirectory::chatTitle)
            }
            ChannelMediaScreen(
                viewModel = vm,
                contentPadding = padding,
                onBack = onPopNav,
            )
        }

        // Tab host and the screens MainScaffold renders inline, and guest-mode web channel
        // (handled by the guest scaffold), never reach this provider.
        HomeKey, TranscriptionSettingsKey, is WebChannelKey, is WebChannelMediaKey, StoriesKey, is StoryKey -> Unit
    }
}
