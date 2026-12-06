@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.R
import dev.lyo.hortay.data.FeedView
import dev.lyo.hortay.data.SettingsStore
import dev.lyo.hortay.ui.components.FeedViewSketch
import dev.lyo.hortay.ui.components.labelRes
import dev.lyo.hortay.ui.components.HortayTopBar
import dev.lyo.hortay.ui.components.HortayTopBarSize
import dev.lyo.hortay.ui.components.OptionCardChoice
import dev.lyo.hortay.ui.components.OptionHint
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.theme.HortaySpacing
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.launch

/**
 * Settings → Feed view. Three illustrated cards pick the view of every feed
 * ([SettingsStore.setDefaultFeedView], which also clears per-tab choices), a line under them
 * says what the selected view is for, and two switches govern the pinch gesture: whether a
 * pinch changes only the tab it was made on, and whether it switches views at all.
 * Pushed from Profile → Appearance ([AppearanceScreen]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FeedViewScreen(
    settings: SettingsStore,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val prefs by settings.feedViewPrefs.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())

    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            HortayTopBar(
                title = stringResource(R.string.feed_view_title),
                size = HortayTopBarSize.Large,
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Symbol(
                            name = "arrow_back",
                            contentDescription = stringResource(R.string.action_back),
                            tint = MaterialTheme.colorScheme.onSurface,
                            size = 24.dp,
                        )
                    }
                },
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(
                    start = HortaySpacing.lg,
                    end = HortaySpacing.lg,
                    top = padding.calculateTopPadding(),
                    bottom = contentPadding.calculateBottomPadding() + HortaySpacing.lg,
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = FEED_VIEW_PAGE_WIDTH_CAP)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(HortaySpacing.md),
            ) {
                OptionCardChoice(
                    options = FEED_VIEW_OPTIONS,
                    selected = prefs.defaultView,
                    onSelect = { view ->
                        if (view != prefs.defaultView || prefs.overrides.isNotEmpty()) {
                            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            scope.launch { settings.setDefaultFeedView(view) }
                        }
                    },
                    label = { view -> stringResource(view.labelRes()) },
                    sketch = { view -> FeedViewSketch(view) },
                    unselectedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                    minSideBySideWidth = THREE_CARDS_MIN_WIDTH,
                )
                OptionHint(
                    options = FEED_VIEW_OPTIONS,
                    selected = prefs.defaultView,
                    text = { view -> stringResource(view.descriptionRes()) },
                    modifier = Modifier.padding(horizontal = HortaySpacing.xs),
                )
                Spacer(Modifier.height(HortaySpacing.xs))
                SettingsGroup {
                    SettingsSwitchRow(
                        symbol = "dns",
                        title = stringResource(R.string.feed_view_per_tab_title),
                        subtitle = stringResource(R.string.feed_view_per_tab_subtitle),
                        checked = prefs.perTab,
                        onToggle = { next ->
                            if (next != prefs.perTab) scope.launch { settings.setFeedViewPerTab(next) }
                        },
                    )
                    SettingsSwitchRow(
                        symbol = "swap_horiz",
                        title = stringResource(R.string.feed_view_pinch_title),
                        subtitle = stringResource(R.string.feed_view_pinch_subtitle),
                        checked = prefs.pinch,
                        onToggle = { next ->
                            if (next != prefs.pinch) scope.launch { settings.setFeedViewPinch(next) }
                        },
                    )
                }
            }
        }
    }
}

@StringRes
private fun FeedView.descriptionRes(): Int = when (this) {
    FeedView.Cards -> R.string.feed_view_cards_desc
    FeedView.BigPhotos -> R.string.feed_view_big_photos_desc
    FeedView.List -> R.string.feed_view_list_desc
}

/** Cards first: the shipped view, and the one most readers keep. */
private val FEED_VIEW_OPTIONS = persistentListOf(FeedView.Cards, FeedView.BigPhotos, FeedView.List)

/** Three cards need more room than two before their labels stop fitting one line each. */
private val THREE_CARDS_MIN_WIDTH = 320.dp

/** Same reading-width cap as the main Settings page ([SettingsScreen]). */
private val FEED_VIEW_PAGE_WIDTH_CAP = 640.dp
