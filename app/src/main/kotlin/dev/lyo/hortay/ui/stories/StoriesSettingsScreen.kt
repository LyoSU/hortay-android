package dev.lyo.hortay.ui.stories

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.R
import dev.lyo.hortay.data.SettingsStore
import dev.lyo.hortay.data.stories.STORY_MIN_SOURCES_CHOICES
import dev.lyo.hortay.data.stories.StoryOrder
import dev.lyo.hortay.ui.components.HortayTopBar
import dev.lyo.hortay.ui.components.HortayTopBarSize
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.settings.SectionLabel
import dev.lyo.hortay.ui.settings.SettingsChoice
import dev.lyo.hortay.ui.settings.SettingsGroup
import dev.lyo.hortay.ui.settings.SettingsSingleChoice
import dev.lyo.hortay.ui.settings.SettingsSwitchRow
import dev.lyo.hortay.ui.theme.HortaySpacing
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.launch

/**
 * Settings → Головне: whether stories fold into the feed and the "While you were away" card shows, how many
 * independent sources make a story (2 / 3 / 4), the order, and the two evidence rules —
 * reprints count as one source, the same photo links two posts. A footnote says where it
 * all comes from: the phone, the posts already in the app.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StoriesSettingsScreen(
    settings: SettingsStore,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val prefs by settings.storiesPrefs.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())

    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            HortayTopBar(
                title = stringResource(R.string.stories_settings_title),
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
                modifier = Modifier.widthIn(max = PAGE_WIDTH_CAP).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(HortaySpacing.sm),
            ) {
                SettingsGroup {
                    SettingsSwitchRow(
                        symbol = "dynamic_feed",
                        title = stringResource(R.string.stories_settings_in_feed_title),
                        subtitle = stringResource(R.string.stories_settings_in_feed_subtitle),
                        checked = prefs.inFeed,
                        onToggle = { next -> scope.launch { settings.setStoriesInFeed(next) } },
                    )
                    SettingsSwitchRow(
                        symbol = "history",
                        title = stringResource(R.string.stories_settings_away_title),
                        subtitle = stringResource(R.string.stories_settings_away_subtitle),
                        checked = prefs.awayCard,
                        onToggle = { next -> scope.launch { settings.setStoriesAwayCard(next) } },
                    )
                }

                SectionLabel(stringResource(R.string.stories_settings_min_sources_title))
                val sourceLabels = STORY_MIN_SOURCES_CHOICES.map { n -> pluralStringResource(R.plurals.stories_channels, n, n) }
                val sourceOptions = remember(sourceLabels) {
                    STORY_MIN_SOURCES_CHOICES.mapIndexed { i, n -> SettingsChoice(n, sourceLabels[i]) }.toImmutableList()
                }
                SettingsSingleChoice(
                    options = sourceOptions,
                    selected = prefs.minSources,
                    // Picking the shown value still records the choice: a chosen value is never
                    // lowered for a thin pool ([storyMinSources]).
                    onSelect = { n ->
                        if (n != prefs.minSources || !prefs.minSourcesChosen) {
                            scope.launch { settings.setStoriesMinSources(n) }
                        }
                    },
                )
                Hint(stringResource(R.string.stories_settings_min_sources_hint))

                SectionLabel(stringResource(R.string.stories_settings_order_title))
                val importance = stringResource(R.string.stories_settings_order_importance)
                val time = stringResource(R.string.stories_settings_order_time)
                val orderOptions = remember(importance, time) {
                    persistentListOf(SettingsChoice(StoryOrder.Importance, importance), SettingsChoice(StoryOrder.Time, time))
                }
                SettingsSingleChoice(
                    options = orderOptions,
                    selected = prefs.order,
                    onSelect = { order -> if (order != prefs.order) scope.launch { settings.setStoriesOrder(order) } },
                )

                SectionLabel(stringResource(R.string.stories_settings_evidence_title))
                SettingsGroup {
                    SettingsSwitchRow(
                        symbol = "forward",
                        title = stringResource(R.string.stories_settings_reprints_title),
                        subtitle = stringResource(R.string.stories_settings_reprints_subtitle),
                        checked = prefs.reprintsOneSource,
                        onToggle = { next -> scope.launch { settings.setStoriesReprintsOneSource(next) } },
                    )
                    SettingsSwitchRow(
                        symbol = "image",
                        title = stringResource(R.string.stories_settings_pictures_title),
                        subtitle = stringResource(R.string.stories_settings_pictures_subtitle),
                        checked = prefs.pictureEvidence,
                        onToggle = { next -> scope.launch { settings.setStoriesPictureEvidence(next) } },
                    )
                }
                Hint(stringResource(R.string.stories_settings_footnote))
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = HortaySpacing.sm, vertical = HortaySpacing.xs),
    )
}

/** Same reading-width cap as the main Settings page. */
private val PAGE_WIDTH_CAP = 640.dp
