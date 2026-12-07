package dev.lyo.hortay.ui.stories

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.stories.DEFAULT_STORY_MIN_SOURCES
import dev.lyo.hortay.data.stories.StoriesDigest
import dev.lyo.hortay.data.stories.Story
import dev.lyo.hortay.ui.components.HortayTopBar
import dev.lyo.hortay.ui.components.HortayTopBarSize
import dev.lyo.hortay.ui.icons.Symbol

/**
 * Every story of the "Головне" digest on a screen of its own (`StoriesKey`), opened from the
 * feed header's "Головне · N" button and from the "While you were away" card. The top bar is
 * the title alone — no summary line, the list speaks for itself; the body is [StoriesTab]'s
 * list without its summary strip — the lead card,
 * the rows, swipe-to-mark-read, the empty states. A story opens its own screen ([onOpenStory]);
 * a lone popular post opens the post ([onOpenPost]).
 *
 * [contentPadding]'s bottom (navigation bar, audio mini-player) pads the list.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StoriesListScreen(
    digest: StoriesDigest?,
    updating: Boolean,
    onBack: () -> Unit,
    onOpenStory: (String) -> Unit,
    onMarkRead: (Story) -> Unit,
    onOpenPost: (TimelinePost) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    minSources: Int = DEFAULT_STORY_MIN_SOURCES,
    modelProgress: Float? = null,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val listState = rememberLazyListState()
    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            HortayTopBar(
                title = {
                    Text(
                        text = stringResource(R.string.stories_tab),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                size = HortayTopBarSize.Medium,
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Symbol(
                            name = "arrow_back",
                            contentDescription = stringResource(R.string.action_back),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                },
            )
        },
        // The bottom edge is the list's: it pads itself by [contentPadding].
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        StoriesTab(
            digest = digest,
            onOpenStory = onOpenStory,
            onMarkRead = onMarkRead,
            onOpenPost = onOpenPost,
            updating = updating,
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + LIST_TOP_GAP,
                bottom = contentPadding.calculateBottomPadding(),
            ),
            listState = listState,
            minSources = minSources,
            modelProgress = modelProgress,
            showSummary = false,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

private val LIST_TOP_GAP = 8.dp
