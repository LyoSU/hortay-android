package dev.lyo.hortay.ui.web

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExpandedFullScreenSearchBar
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SearchBarDefaults
import androidx.compose.material3.SearchBarValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSearchBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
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
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.bookmarkKey
import dev.lyo.hortay.data.web.WebRepository
import dev.lyo.hortay.ui.actions.PostActions
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.search.KEYBOARD_SETTLE_FRAMES
import dev.lyo.hortay.ui.search.SearchOverlayState
import dev.lyo.hortay.ui.timeline.PostCard
import dev.lyo.hortay.ui.timeline.PostInteractions
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Cross-channel local search for guest mode. Reads posts straight from `web.db`
 * via [WebRepository.search] (indexed `LIKE` on `text_plain`) — never hits the
 * network. The DB stores everything that has scrolled past the user, so the
 * search corpus matches exactly what they've already seen in the feed.
 *
 * UI uses M3 1.5 Expressive's [ExpandedFullScreenSearchBar] over the older
 * "TopAppBar + BasicTextField" stack the rest of the app had built up. The
 * expressive search bar handles the rounded input pill, leading / trailing icon
 * slots, IME action, and full-screen layout — all of which we used to wire
 * by hand. Internally it mounts a Dialog at full-screen so our `Scaffold` and
 * its IME insets stay out of the way.
 *
 * State pair:
 *   - [SearchOverlayState.textFieldState] is the M3 Compose 1.7+ canonical text input
 *     state holder (hoisted to the scaffold); we drive the search query off `textFieldState.text` via
 *     [snapshotFlow] so the 220 ms debounce + `flatMapLatest` cancellation
 *     pipeline keeps working unchanged.
 *   - [rememberSearchBarState] is initialised to `Expanded` because this
 *     screen is mounted only when the user has already tapped the search
 *     entry (or came back from a result) — no "collapsed → expanded" reveal animation needed. The
 *     `animateToCollapsed` call on dismiss is best-effort: the parent
 *     unmounts WebSearchScreen synchronously once `onDismiss` fires, so
 *     the collapse animation tends to run for only a frame or two; the
 *     IME hide is the user-visible bit.
 *
 * Tap-on-result behaviour: [onOpenPost] — the scaffold closes search and opens the
 * guest post detail (the post with its public comments), and Back from it reopens
 * search with the same query, results and scroll ([SearchOverlayState.armReturn]).
 * With no [onOpenPost] the post opens in Telegram / t.me as before.
 *
 * Query, last results and scroll are hoisted into [state] so they survive that round
 * trip; the debounced DB query starts from the stored list, so a reopen paints the
 * results at once instead of flashing the "no results" state for a debounce window.
 */
@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalMaterial3ExpressiveApi::class,
    FlowPreview::class,
    kotlinx.coroutines.ExperimentalCoroutinesApi::class,
)
@Composable
fun WebSearchScreen(
    state: SearchOverlayState,
    repository: WebRepository,
    bookmarks: BookmarkStore,
    onDismiss: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(),
    onOpenPost: ((TimelinePost) -> Unit)? = null,
) {
    // The search bar is its own dialog window, covering the scaffold's mini-player: host one.
    val audioMini = dev.lyo.hortay.ui.media.rememberAudioMiniPlayerState()
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()

    val textFieldState = state.textFieldState
    val searchBarState = rememberSearchBarState(initialValue = SearchBarValue.Expanded)

    // The trimmed query is what we send to the DB; recomputed only when the
    // TextFieldState's text mutates (snapshot-aware) so unrelated recomposes
    // don't churn the search flow.
    val trimmedQuery by remember {
        derivedStateOf { textFieldState.text.toString().trim() }
    }

    // One-shot dismiss: the collapse observer below and the explicit paths (toolbar
    // back arrow, Activity-level Back) can both fire for one close, and the parent's
    // close of the overlay must happen exactly once.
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

    // [ExpandedFullScreenSearchBar] lives in its own dialog window, and that window
    // handles system Back itself by collapsing [searchBarState] — the Activity-level
    // BackHandler below never sees that press. Without this observer the bar collapsed
    // but the parent's overlay stayed open: search couldn't be reopened and the
    // next Back was swallowed by the invisible overlay. So the bar's own collapse IS
    // the dismiss signal. Gated on having been expanded first, so a collapsed first
    // frame (before any expand animation starts) never closes the overlay it belongs to.
    LaunchedEffect(searchBarState) {
        var seenExpanded = false
        snapshotFlow { searchBarState.progress to searchBarState.isAnimating }
            .collect { (progress, animating) ->
                if (progress > 0f) seenExpanded = true
                if (seenExpanded && progress == 0f && !animating) dismissOnce()
            }
    }

    // Fallback for a Back that reaches the Activity (e.g. the dialog isn't focused).
    // No predictive-back here (unlike CommentsScreen) — this is a modal-style overlay
    // mounted from WebModeScaffold while [SearchOverlayState.isOpen].
    BackHandler {
        scope.launch {
            runCatching { searchBarState.animateToCollapsed() }
            dismissOnce()
        }
    }

    // Debounced query → repository.search flow → list. snapshotFlow on the
    // (recomposition-driven) trimmedQuery debounces local-typing bursts; an
    // under-2-char query is short-circuited so an empty bar doesn't pull
    // every post in the DB. Each emission carries its query so the hoisted
    // [state] stores the list under the right key; the initial value is what
    // [state] already holds for the current query (a reopen after a result).
    val resultsWithQuery by remember {
        snapshotFlow { trimmedQuery }
            .distinctUntilChanged()
            .debounce(220)
            .flatMapLatest { q ->
                if (q.length < MIN_QUERY_LENGTH) {
                    flowOf<Pair<String, ImmutableList<TimelinePost>>>(q to persistentListOf())
                } else {
                    repository.search(q).map<PersistentList<TimelinePost>, Pair<String, ImmutableList<TimelinePost>>> { q to it }
                }
            }
    }.collectAsStateWithLifecycle(
        initialValue = trimmedQuery to (state.resultsFor(trimmedQuery) ?: persistentListOf()),
    )
    LaunchedEffect(resultsWithQuery) {
        state.storeResults(resultsWithQuery.first, resultsWithQuery.second)
    }
    val results = resultsWithQuery.second

    // Reopened by Back from a result: keep the keyboard down so the results stay in view.
    LaunchedEffect(state) {
        if (state.consumeRestoredFromResult()) {
            snapshotFlow { searchBarState.isAnimating }.first { !it }
            repeat(KEYBOARD_SETTLE_FRAMES) { withFrameNanos { } }
            keyboard?.hide()
        }
    }

    val bookmarkedKeys by bookmarks.bookmarks
        .collectAsStateWithLifecycle(initialValue = emptySet())

    val onOpenPostState = rememberUpdatedState(onOpenPost)
    val interactions = remember {
        // A result opens in-app through [onOpenPost] (guest post detail); without it, in the
        // official Telegram client via the t.me deep link. PostActions receives a null
        // PostsRepository here — its share-URL builder skips the TDLib path (`GetMessageLink`
        // wouldn't have a real chat to query against in guest mode) and uses the hand-rolled
        // `t.me/<handle>/<msg>` fallback.
        val open: (TimelinePost) -> Unit = { post ->
            val inApp = onOpenPostState.value
            if (inApp != null) inApp(post)
            else scope.launch { PostActions.openInTelegram(context, null, post) }
        }
        PostInteractions(
            onPostClick = open,
            onShareClick = { post -> scope.launch { PostActions.share(context, null, post) } },
            onCopyClick = { post -> PostActions.copyText(context, post) },
            onCopyLinkClick = { post -> scope.launch { PostActions.copyLink(context, null, post) } },
            onOpenClick = { post -> scope.launch { PostActions.openInTelegram(context, null, post) } },
            onBookmarkClick = { post ->
                scope.launch { bookmarks.toggle(post) }
            },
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
                    IconButton(onClick = {
                        scope.launch {
                            runCatching { searchBarState.animateToCollapsed() }
                            dismissOnce()
                        }
                    }) {
                        Symbol(
                            name = "arrow_back",
                            contentDescription = stringResource(R.string.web_cancel),
                        )
                    }
                },
                trailingIcon = if (textFieldState.text.isNotEmpty()) {
                    {
                        IconButton(onClick = { textFieldState.clearText() }) {
                            Symbol(
                                name = "close",
                                contentDescription = stringResource(R.string.web_search_clear),
                            )
                        }
                    }
                } else null,
            )
        },
    ) {
        WebSearchBody(
            query = trimmedQuery,
            results = results,
            interactions = interactions,
            outerPadding = contentPadding,
            audioMini = audioMini,
            listState = state.listState,
        )
    }
}

@Composable
private fun ColumnScope.WebSearchBody(
    query: String,
    results: ImmutableList<TimelinePost>,
    interactions: PostInteractions,
    outerPadding: PaddingValues,
    audioMini: dev.lyo.hortay.ui.media.AudioMiniPlayerState,
    listState: LazyListState,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            // imePadding so the keyboard doesn't occlude the bottom of the
            // result list. The ExpandedFullScreenSearchBar dialog supplies
            // window-level insets for the input field itself; we add IME
            // padding only to the result body.
            .imePadding(),
    ) {
        when {
            query.length < MIN_QUERY_LENGTH -> SearchEmptyState(
                text = stringResource(R.string.web_search_prompt),
            )
            results.isEmpty() -> SearchEmptyState(
                text = stringResource(R.string.web_search_no_results, query),
            )
            else -> LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    bottom = outerPadding.calculateBottomPadding() +
                        dev.lyo.hortay.ui.media.searchOverlayMiniPlayerClearance(audioMini),
                ),
                verticalArrangement = Arrangement.Top,
            ) {
                items(results, key = { "${it.chatId}/${it.id}" }) { post ->
                    PostCard(post = post, interactions = interactions)
                }
            }
        }
        // Guest tracks have no source post, so the sheet has no "Open post".
        dev.lyo.hortay.ui.media.SearchOverlayMiniPlayer(
            state = audioMini,
            onOpenSource = null,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

@Composable
private fun SearchEmptyState(text: String) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp),
        ) {
            Symbol(
                name = "search",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                size = 32.dp,
            )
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

// 2 chars: shortest meaningful Cyrillic / English query token. 1 char would
// drag the entire DB into a recomposition burst on first keystroke for no
// product value — search hit rate on a single letter is essentially "all posts".
private const val MIN_QUERY_LENGTH = 2
