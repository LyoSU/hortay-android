@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.web

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.data.SCREEN_MOUNT_GRACE_MS
import dev.lyo.hortay.ui.media.rememberDeferredLoading
import dev.lyo.hortay.ui.theme.HortayExpressive
import dev.lyo.hortay.ui.theme.HortaySpacing
import dev.lyo.hortay.ui.timeline.ExpressiveEmptyHero
import dev.lyo.hortay.ui.timeline.FeedItem
import dev.lyo.hortay.ui.timeline.shouldLoadOlder
import dev.lyo.hortay.ui.web.WebChannelSearchState.Phase
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Body of the search inside a guest channel, in place of the channel's posts. Newest match
 * first in both feed orders, like the signed-in search. [row] draws one result with the
 * channel screen's own row, so a result looks and behaves like the post it is.
 */
@Composable
internal fun WebChannelSearchResults(
    state: WebChannelSearchState,
    listState: LazyListState,
    contentPadding: PaddingValues,
    onLoadOlder: () -> Unit,
    onRetry: () -> Unit,
    contentType: (FeedItem.Post) -> Any?,
    modifier: Modifier = Modifier,
    row: @Composable (rows: List<FeedItem.Post>, index: Int) -> Unit,
) {
    val rows = remember(state.posts) { state.posts.map { FeedItem.Post(it) } }
    LoadOlderAtEnd(state, listState, onLoadOlder)
    // t.me's matches land above the stored ones shown first. A lazy list holds on to the row it
    // showed, which would leave the newest matches hidden above the top edge.
    SideEffect {
        if (!listState.isScrollInProgress &&
            listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
        ) {
            listState.requestScrollToItem(0)
        }
    }
    Box(modifier.fillMaxSize().imePadding()) {
        when {
            state.query.isEmpty() -> SearchMessage(contentPadding, "search", R.string.web_channel_search_prompt)
            rows.isNotEmpty() -> LazyColumn(
                state = listState,
                contentPadding = contentPadding,
                modifier = Modifier.fillMaxSize(),
            ) {
                // Above the matches: under them it would sit past the end of a long list.
                if (state.phase == Phase.Offline || state.phase == Phase.RateLimited) {
                    item(key = NOTICE_KEY, contentType = NOTICE_KEY) {
                        SearchRetryRow(R.string.web_channel_search_stored_only, onRetry)
                    }
                }
                itemsIndexed(
                    items = rows,
                    key = { _, item -> item.key },
                    contentType = { _, item -> contentType(item) },
                ) { index, _ -> row(rows, index) }
                when (state.phase) {
                    Phase.Loading, Phase.LoadingOlder -> item(key = EDGE_KEY, contentType = EDGE_KEY) {
                        Box(
                            Modifier.fillMaxWidth().padding(vertical = HortaySpacing.sm),
                            contentAlignment = Alignment.Center,
                        ) { LoadingIndicator(Modifier.size(32.dp)) }
                    }
                    Phase.OlderFailed -> item(key = EDGE_KEY, contentType = EDGE_KEY) {
                        SearchRetryRow(R.string.web_channel_older_failed, onRetry)
                    }
                    else -> Unit
                }
            }
            state.phase == Phase.Loading -> SearchLoading(state.query, contentPadding)
            state.phase == Phase.Offline ->
                SearchMessage(contentPadding, "search_off", R.string.err_no_connection, onRetry)
            state.phase == Phase.RateLimited ->
                SearchMessage(contentPadding, "search_off", R.string.web_status_rate_limited, onRetry)
            else -> SearchMessage(contentPadding, "search_off", R.string.timeline_search_empty)
        }
    }
}

/** Asks for older matches when the reader nears the last one; a failure waits for the Retry row. */
@Composable
private fun LoadOlderAtEnd(state: WebChannelSearchState, listState: LazyListState, onLoadOlder: () -> Unit) {
    val current by rememberUpdatedState(state)
    val load by rememberUpdatedState(onLoadOlder)
    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            val nearEnd = shouldLoadOlder(info.visibleItemsInfo.lastOrNull()?.index ?: -1, info.totalItemsCount, LOAD_OLDER_ROWS)
            // The cursor is part of the key: a page that added no row must still ask for the next one.
            current.nextBefore.takeIf { nearEnd && current.phase == Phase.Idle && info.totalItemsCount >= current.posts.size }
        }
            .distinctUntilChanged()
            .collect { if (it != null) load() }
    }
}

@Composable
private fun SearchLoading(query: String, contentPadding: PaddingValues) {
    if (rememberDeferredLoading(pending = true, key = query, graceMs = SCREEN_MOUNT_GRACE_MS)) {
        Box(Modifier.fillMaxSize().padding(contentPadding), contentAlignment = Alignment.Center) {
            LoadingIndicator()
        }
    }
}

@Composable
private fun SearchRetryRow(@StringRes text: Int, onRetry: () -> Unit) {
    TextButton(
        onClick = onRetry,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(horizontal = HortaySpacing.lg, vertical = HortaySpacing.xs),
    ) {
        Text(stringResource(text), textAlign = TextAlign.Center)
    }
}

/** Centred hero and one line; scrolls, so the button stays reachable over the keyboard at a large font. */
@Composable
private fun SearchMessage(
    contentPadding: PaddingValues,
    symbol: String,
    @StringRes text: Int,
    onRetry: (() -> Unit)? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding)
            .padding(HortaySpacing.xl),
        verticalArrangement = Arrangement.spacedBy(HortaySpacing.lg, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ExpressiveEmptyHero(symbol = symbol, shape = HortayExpressive.EmptySearchMask)
        Text(
            text = stringResource(text),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (onRetry != null) {
            TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.media_retry))
            }
        }
    }
}

private const val NOTICE_KEY = "search_notice"
private const val EDGE_KEY = "search_edge"

/** Rows from the last match that start the next page; the channel's own older edge uses the same. */
private const val LOAD_OLDER_ROWS = 6
