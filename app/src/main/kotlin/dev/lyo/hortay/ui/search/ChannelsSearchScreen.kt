package dev.lyo.hortay.ui.search

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.ExpandedFullScreenSearchBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SearchBarValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSearchBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.R
import dev.lyo.hortay.data.BookmarkStore
import dev.lyo.hortay.data.ChannelDirectory
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.bookmarkKey
import dev.lyo.hortay.data.posts.PostsRepository
import dev.lyo.hortay.ui.actions.PostActions
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.timeline.PostCard
import dev.lyo.hortay.ui.timeline.PostInteractions
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Search across every channel the user follows (signed-in counterpart of the guest
 * `WebSearchScreen`, same full-screen M3 search bar). Results come from Telegram's
 * server-side `searchMessages`, so they reach posts that never scrolled through the
 * feed — not just the locally cached ones.
 *
 * Query, results and scroll live in the scaffold-hoisted [state] ([SearchOverlayState]).
 * A result tap ([onOpenPost]) closes search and opens its channel AT the post: the search
 * bar is a full-screen dialog, so a pushed screen would otherwise sit under it. Back from
 * that channel reopens search with the same results ([SearchOverlayState.armReturn]); they
 * are reused as they were, without asking the server again.
 *
 * Being its own window, the dialog also covers the scaffold's audio mini-player; it hosts one
 * of its own ([SearchOverlayMiniPlayer]) so playback stays controllable while searching, and
 * [onOpenAudioSource] (its "Open post") closes search first, like a result tap.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ChannelsSearchScreen(
    state: SearchOverlayState,
    repo: PostsRepository,
    channels: ChannelDirectory,
    bookmarks: BookmarkStore,
    onOpenPost: (chatId: Long, messageId: Long) -> Unit,
    onDismiss: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(),
    onOpenAudioSource: ((dev.lyo.hortay.ui.media.AudioPlaybackSession.MessageRef) -> Unit)? = null,
) {
    val audioMini = dev.lyo.hortay.ui.media.rememberAudioMiniPlayerState()
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val searchBarState = rememberSearchBarState(initialValue = SearchBarValue.Expanded)
    val textFieldState = state.textFieldState
    val query by remember { derivedStateOf { textFieldState.text.toString().trim() } }

    val results = state.results
    var searching by remember { mutableStateOf(false) }
    LaunchedEffect(query) {
        if (query.length < MIN_QUERY_LENGTH) {
            state.storeResults(query, persistentListOf())
            searching = false
            return@LaunchedEffect
        }
        // Back from a result: the list on screen is the one the reader left, keep it.
        if (state.resultsReusable && state.resultsFor(query) != null) {
            searching = false
            return@LaunchedEffect
        }
        searching = true
        // A server round-trip per query: wait for typing to settle first.
        delay(SEARCH_DEBOUNCE_MS)
        state.storeResults(query, repo.searchAllChannels(query).toImmutableList())
        searching = false
    }

    // Reopened by Back from a result: the field takes focus again as the bar expands, and the
    // keyboard it raises would cover the results the reader came back to.
    LaunchedEffect(state) {
        if (state.consumeRestoredFromResult()) {
            snapshotFlow { searchBarState.isAnimating }.first { !it }
            repeat(KEYBOARD_SETTLE_FRAMES) { withFrameNanos { } }
            keyboard?.hide()
        }
    }

    // One-shot dismiss: the collapse observer below and the explicit paths (toolbar back
    // arrow, Activity-level Back) can both fire for one close, and the parent's close must
    // happen exactly once.
    val onDismissState = rememberUpdatedState(onDismiss)
    val dismissed = remember { booleanArrayOf(false) }
    val dismissOnce: () -> Unit = remember {
        {
            if (!dismissed[0]) {
                dismissed[0] = true
                onDismissState.value()
            }
        }
    }
    // The search bar's dialog window handles system Back itself by collapsing
    // [searchBarState]; the Activity-level BackHandler never sees that press. The bar's own
    // collapse is therefore the dismiss signal (same fix as the guest WebSearchScreen), gated
    // on having been expanded first so a collapsed first frame never closes the overlay.
    LaunchedEffect(searchBarState) {
        var seenExpanded = false
        snapshotFlow { searchBarState.progress to searchBarState.isAnimating }
            .collect { (progress, animating) ->
                if (progress > 0f) seenExpanded = true
                if (seenExpanded && progress == 0f && !animating) dismissOnce()
            }
    }

    val close: () -> Unit = {
        scope.launch {
            runCatching { searchBarState.animateToCollapsed() }
            dismissOnce()
        }
    }
    BackHandler(onBack = close)

    val bookmarkedKeys by bookmarks.bookmarks.collectAsStateWithLifecycle(initialValue = emptySet())
    val interactions = remember(bookmarkedKeys) {
        val open: (TimelinePost) -> Unit = { post -> onOpenPost(post.chatId, post.id) }
        PostInteractions(
            onPostClick = open,
            onChannelClick = open,
            onShareClick = { post -> scope.launch { PostActions.share(context, channels, post) } },
            onCopyClick = { post -> PostActions.copyText(context, post) },
            onCopyLinkClick = { post -> scope.launch { PostActions.copyLink(context, channels, post) } },
            onOpenClick = { post -> scope.launch { PostActions.openInTelegram(context, channels, post) } },
            onBookmarkClick = { post -> scope.launch { bookmarks.toggle(post) } },
            isBookmarked = { post -> post.bookmarkKey() in bookmarkedKeys },
        )
    }

    ExpandedFullScreenSearchBar(
        state = searchBarState,
        // No divider under the input: the header's own tone already separates it, and
        // the default outline-coloured line read as a stray stripe across the screen.
        colors = SearchBarDefaults.colors(dividerColor = Color.Transparent),
        inputField = {
            SearchBarDefaults.InputField(
                textFieldState = textFieldState,
                searchBarState = searchBarState,
                onSearch = { keyboard?.hide() },
                placeholder = {
                    Text(
                        text = stringResource(R.string.web_search_hint),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                leadingIcon = {
                    IconButton(onClick = close) {
                        Symbol(name = "arrow_back", contentDescription = stringResource(R.string.web_cancel))
                    }
                },
                trailingIcon = if (textFieldState.text.isNotEmpty()) {
                    {
                        IconButton(onClick = { textFieldState.clearText() }) {
                            Symbol(name = "close", contentDescription = stringResource(R.string.web_search_clear))
                        }
                    }
                } else {
                    null
                },
            )
        },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .imePadding(),
        ) {
            when {
                query.length < MIN_QUERY_LENGTH -> SearchHint(stringResource(R.string.web_search_prompt))
                searching && results.isEmpty() -> LoadingIndicator(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(40.dp),
                )
                results.isEmpty() -> SearchHint(stringResource(R.string.web_search_no_results, query))
                else -> LazyColumn(
                    state = state.listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        bottom = contentPadding.calculateBottomPadding() +
                            dev.lyo.hortay.ui.media.searchOverlayMiniPlayerClearance(audioMini),
                    ),
                ) {
                    items(results, key = { "${it.chatId}/${it.id}" }, contentType = { "post" }) { post ->
                        PostCard(post = post, interactions = interactions)
                    }
                }
            }
            dev.lyo.hortay.ui.media.SearchOverlayMiniPlayer(
                state = audioMini,
                onOpenSource = onOpenAudioSource,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

@Composable
private fun SearchHint(text: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
            Symbol(name = "search", tint = MaterialTheme.colorScheme.onSurfaceVariant, size = 32.dp)
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
    }
}

private const val MIN_QUERY_LENGTH = 2
private const val SEARCH_DEBOUNCE_MS = 400L

/** Frames to wait after the expand settles before lowering the keyboard the field raised. */
internal const val KEYBOARD_SETTLE_FRAMES = 2
