package dev.lyo.hortay.ui.search

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExpandedFullScreenSearchBar
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Surface
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.R
import dev.lyo.hortay.data.BookmarkStore
import dev.lyo.hortay.data.ChannelDirectory
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.bookmarkKey
import dev.lyo.hortay.data.newsfeed.NewsfeedRepository
import dev.lyo.hortay.data.posts.PostsRepository
import dev.lyo.hortay.data.search.PublicPostSearch
import dev.lyo.hortay.data.search.PublicSearchQuota
import dev.lyo.hortay.data.search.PublicSearchResult
import dev.lyo.hortay.ui.actions.PostActions
import dev.lyo.hortay.ui.discover.SectionHeader
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.timeline.PostCard
import dev.lyo.hortay.ui.timeline.PostInteractions
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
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
 *
 * Two tabs ([SearchScope]) when [publicSearch] is given: "My channels" (the search above) and
 * "All of Telegram", which runs only while it is the visible tab:
 * - recommended posts (`searchRecommendedNewsfeed`, with Telegram's [newsfeed] available) and
 *   a lone `#tag` / `$tag` (`searchPublicMessagesByTag`) load on the same debounce — free;
 * - the public post search (`searchPublicPosts`) spends one of Telegram's free daily queries,
 *   so it runs only on the reader's request — the card's button or the keyboard's search key —
 *   never on a debounce, and never for Stars ([PublicPostSearch]). The card shows the free
 *   queries left, or when the next one comes.
 * The tab lists Telegram's ranked recommendations first, then the public search's hits (raw,
 * newest first, spam included) under their own header, without duplicates, by the same [postItems].
 * Each tab keeps its own scroll; a tab's query is asked once per opening of the overlay.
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
    /** Telegram's newsfeed; null (or unavailable) leaves recommended posts out of "All of Telegram". */
    newsfeed: NewsfeedRepository? = null,
    /** Search beyond the account's channels; null hides the tabs (own channels only). */
    publicSearch: PublicPostSearch? = null,
) {
    val audioMini = dev.lyo.hortay.ui.media.rememberAudioMiniPlayerState()
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val searchBarState = rememberSearchBarState(initialValue = SearchBarValue.Expanded)
    val textFieldState = state.textFieldState
    val query by remember { derivedStateOf { textFieldState.text.toString().trim() } }

    val results = state.results
    val scopeShown = if (publicSearch != null) state.scope else SearchScope.Mine
    // Queries each tab already asked during this opening of the overlay (the overlay is never
    // kept mounted while hidden, so `remember` lives exactly one opening): switching tabs back
    // and forth doesn't ask again.
    var mineAskedFor by remember { mutableStateOf<String?>(null) }
    var recommendedAskedFor by remember { mutableStateOf<String?>(null) }
    var searching by remember { mutableStateOf(false) }
    LaunchedEffect(query, scopeShown) {
        if (scopeShown != SearchScope.Mine) return@LaunchedEffect
        if (query.length < MIN_QUERY_LENGTH) {
            state.storeResults(query, persistentListOf())
            searching = false
            return@LaunchedEffect
        }
        // Back from a result: the list on screen is the one the reader left, keep it.
        if ((state.resultsReusable || mineAskedFor == query) && state.resultsFor(query) != null) {
            searching = false
            return@LaunchedEffect
        }
        searching = true
        // A server round-trip per query: wait for typing to settle first.
        delay(SEARCH_DEBOUNCE_MS)
        state.storeResults(query, repo.searchAllChannels(query).toImmutableList())
        mineAskedFor = query
        searching = false
    }

    // "All of Telegram": the free sources load on the debounce, only while the tab is shown.
    val newsfeedAvailableFlow = remember(newsfeed) { newsfeed?.available ?: MutableStateFlow(false) }
    val newsfeedAvailable by newsfeedAvailableFlow.collectAsStateWithLifecycle()
    var recommendedLoading by remember { mutableStateOf(false) }
    LaunchedEffect(query, scopeShown, newsfeedAvailable) {
        if (scopeShown != SearchScope.Global) return@LaunchedEffect
        if (newsfeed == null || !newsfeedAvailable || query.length < MIN_QUERY_LENGTH) {
            state.storeRecommended(query, persistentListOf())
            return@LaunchedEffect
        }
        if ((state.resultsReusable || recommendedAskedFor == query) && state.recommendedFor(query) != null) {
            return@LaunchedEffect
        }
        recommendedLoading = true
        try {
            delay(SEARCH_DEBOUNCE_MS)
            state.storeRecommended(query, newsfeed.searchRecommended(query).toImmutableList())
            recommendedAskedFor = query
        } finally {
            recommendedLoading = false
        }
    }
    val isTagQuery = PublicPostSearch.isTagQuery(query)
    var publicLoading by remember { mutableStateOf(false) }
    var publicFailedFor by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(query, scopeShown) {
        if (scopeShown != SearchScope.Global || publicSearch == null) return@LaunchedEffect
        if (query.length < MIN_QUERY_LENGTH || state.publicFor(query) != null) return@LaunchedEffect
        delay(SEARCH_DEBOUNCE_MS)
        if (isTagQuery) {
            // A tag search spends no daily query: it runs like any other.
            publicLoading = true
            try {
                val found = publicSearch.searchTag(query)
                if (found == null) publicFailedFor = query else state.storePublic(query, found.toImmutableList())
            } finally {
                publicLoading = false
            }
        } else if (state.quotaFor(query) == null) {
            state.storeQuota(query, publicSearch.quota(query))
        }
    }
    val runPublicSearch: () -> Unit = {
        val q = query
        if (publicSearch != null && q.length >= MIN_QUERY_LENGTH && !isTagQuery && !publicLoading) {
            publicLoading = true
            publicFailedFor = null
            scope.launch {
                try {
                    when (val r = publicSearch.search(q)) {
                        is PublicSearchResult.Found -> {
                            state.storePublic(q, r.posts.toImmutableList())
                            state.storeQuota(q, r.quota)
                        }
                        is PublicSearchResult.LimitReached -> state.storeQuota(q, r.quota)
                        PublicSearchResult.Failed -> publicFailedFor = q
                    }
                } finally {
                    publicLoading = false
                }
            }
        }
    }
    // Telegram's ranked recommendations first; the raw public search (newest first, spam
    // included) below them, minus what the recommendations already hold.
    val recommendedPosts = remember(query, state.recommended, state.recommendedQuery) {
        state.recommendedFor(query).orEmpty().toImmutableList()
    }
    val publicPosts = remember(query, state.publicPosts, state.publicQuery, recommendedPosts) {
        val shown = recommendedPosts.mapTo(HashSet()) { it.searchKey() }
        state.publicFor(query).orEmpty().filter { shown.add(it.searchKey()) }.toImmutableList()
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
            // A result opens its post, wherever on the card the tap lands: the media viewer and
            // the reaction controls live there.
            onMediaClick = { post, _ -> open(post) },
            onForwardSourceClick = open,
            onQuotedSourceClick = open,
            onReactionToggle = { post, _ -> open(post) },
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
        // The header rests on the canvas like every other header: the input row is two
        // islands ([SearchHeaderInput]) with no band or divider behind them, and results fade
        // out under it ([SearchResultsEdgeFade]) instead of being cut at its edge.
        colors = SearchBarDefaults.colors(
            containerColor = MaterialTheme.colorScheme.background,
            dividerColor = Color.Transparent,
        ),
        inputField = {
            SearchHeaderInput(
                textFieldState = textFieldState,
                searchBarState = searchBarState,
                onSearch = {
                    keyboard?.hide()
                    if (scopeShown == SearchScope.Global) runPublicSearch()
                },
                placeholder = stringResource(
                    if (scopeShown == SearchScope.Global) R.string.search_global_hint else R.string.web_search_hint,
                ),
                onBack = close,
                backContentDescription = stringResource(R.string.web_cancel),
                clearContentDescription = stringResource(R.string.web_search_clear),
            )
        },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .imePadding(),
        ) {
            val bottomPadding = contentPadding.calculateBottomPadding() +
                dev.lyo.hortay.ui.media.searchOverlayMiniPlayerClearance(audioMini)
            val islandClearance = if (publicSearch != null) SCOPE_ISLAND_CLEARANCE else 0.dp
            val listBottom = bottomPadding + islandClearance
            Column(modifier = Modifier.fillMaxSize()) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        query.length < MIN_QUERY_LENGTH -> SearchHint(
                            stringResource(
                                if (scopeShown == SearchScope.Global) R.string.search_global_prompt else R.string.web_search_prompt,
                            ),
                        )
                        scopeShown == SearchScope.Mine -> when {
                            searching && results.isEmpty() -> LoadingIndicator(
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .size(40.dp),
                            )
                            results.isEmpty() -> SearchHint(stringResource(R.string.web_search_no_results, query))
                            else -> {
                                LazyColumn(
                                    state = state.listState,
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(bottom = listBottom),
                                ) {
                                    postItems(results, interactions)
                                }
                                SearchResultsEdgeFade(state.listState)
                            }
                        }
                        else -> {
                            LazyColumn(
                                state = state.globalListState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(bottom = listBottom),
                            ) {
                                val searchedPublic = state.publicFor(query) != null
                                if (!isTagQuery && !searchedPublic) {
                                    item(key = "public_search", contentType = "public_search") {
                                        PublicSearchCard(
                                            quota = state.quotaFor(query),
                                            loading = publicLoading,
                                            failed = publicFailedFor == query,
                                            onSearch = runPublicSearch,
                                        )
                                    }
                                }
                                if (recommendedPosts.isEmpty() && publicPosts.isEmpty()) {
                                    item(key = "global_status", contentType = "global_status") {
                                        when {
                                            publicLoading || recommendedLoading -> Box(
                                                modifier = Modifier.fillMaxWidth().padding(24.dp),
                                                contentAlignment = Alignment.Center,
                                            ) { LoadingIndicator(modifier = Modifier.size(40.dp)) }
                                            isTagQuery && publicFailedFor == query -> StatusLine(stringResource(R.string.search_public_failed))
                                            searchedPublic || isTagQuery -> StatusLine(stringResource(R.string.search_public_nothing))
                                            else -> Unit
                                        }
                                    }
                                }
                                postItems(recommendedPosts, interactions)
                                if (recommendedPosts.isNotEmpty() && publicPosts.isNotEmpty()) {
                                    item(key = "public_header", contentType = "section_header") {
                                        SectionHeader(
                                            title = stringResource(R.string.search_public_section),
                                            modifier = Modifier.padding(horizontal = 16.dp).padding(top = 8.dp),
                                        )
                                    }
                                }
                                postItems(publicPosts, interactions)
                            }
                            SearchResultsEdgeFade(state.globalListState)
                        }
                    }
                }
            }
            if (publicSearch != null) {
                ScopeIsland(
                    selected = scopeShown,
                    onSelect = { state.scope = it },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .then(if (audioMini.wanted) Modifier else Modifier.navigationBarsPadding())
                        .padding(bottom = bottomPadding + 12.dp),
                )
            }
            dev.lyo.hortay.ui.media.SearchOverlayMiniPlayer(
                state = audioMini,
                onOpenSource = onOpenAudioSource,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

/** One result card per post — both tabs alike. */
private fun LazyListScope.postItems(posts: ImmutableList<TimelinePost>, interactions: PostInteractions) {
    items(posts, key = { it.searchKey() }, contentType = { "post" }) { post ->
        PostCard(post = post, interactions = interactions)
    }
}

private fun TimelinePost.searchKey(): String = "$chatId/$id"

/**
 * "My channels · All of Telegram" as a floating island at the bottom, in reach of the thumb
 * and out of the way of the results: a pill floating over the list, the selected half filled.
 */
@Composable
private fun ScopeIsland(selected: SearchScope, onSelect: (SearchScope) -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier.padding(4.dp).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SearchScope.entries.forEach { scope ->
                val isSelected = selected == scope
                val background by animateColorAsState(
                    targetValue = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                    animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                    label = "scopeIsland",
                )
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(background)
                        .selectable(selected = isSelected, role = Role.Tab, onClick = { onSelect(scope) })
                        .heightIn(min = 40.dp)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(
                            when (scope) {
                                SearchScope.Mine -> R.string.search_scope_mine
                                SearchScope.Global -> R.string.search_scope_global
                            },
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * The public post search on request: a button while a free query is left (with how many),
 * the wait for the next free query once they are spent — never an offer to pay.
 */
@Composable
private fun PublicSearchCard(
    quota: PublicSearchQuota?,
    loading: Boolean,
    failed: Boolean,
    onSearch: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when (quota) {
            is PublicSearchQuota.Exhausted -> Text(
                text = if (quota.nextFreeInSeconds > 0) {
                    stringResource(R.string.search_public_exhausted, waitText(quota.nextFreeInSeconds))
                } else {
                    stringResource(R.string.search_public_exhausted_later)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            else -> {
                FilledTonalButton(
                    onClick = onSearch,
                    enabled = !loading,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.search_public_action))
                }
                val caption = when {
                    failed -> stringResource(R.string.search_public_failed)
                    quota is PublicSearchQuota.Free && quota.remaining > 0 ->
                        pluralStringResource(R.plurals.search_public_free_left, quota.remaining, quota.remaining)
                    else -> null
                }
                if (caption != null) {
                    Text(
                        text = caption,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }
    }
}

/** "3 hours" / "25 minutes" until the next free query, rounded up. */
@Composable
private fun waitText(seconds: Int): String =
    if (seconds >= SECONDS_PER_HOUR) {
        val hours = (seconds + SECONDS_PER_HOUR - 1) / SECONDS_PER_HOUR
        pluralStringResource(R.plurals.duration_hours, hours, hours)
    } else {
        val minutes = ((seconds + SECONDS_PER_MINUTE - 1) / SECONDS_PER_MINUTE).coerceAtLeast(1)
        pluralStringResource(R.plurals.duration_minutes, minutes, minutes)
    }

@Composable
private fun StatusLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(24.dp),
    )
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
private const val SECONDS_PER_MINUTE = 60

/** Room the lists leave under their last item for the scope island (pill + its margin). */
private val SCOPE_ISLAND_CLEARANCE = 72.dp
private const val SECONDS_PER_HOUR = 3600

/** Frames to wait after the expand settles before lowering the keyboard the field raised. */
internal const val KEYBOARD_SETTLE_FRAMES = 2
