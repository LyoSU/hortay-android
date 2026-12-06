package dev.lyo.hortay.ui.channels

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.R
import dev.lyo.hortay.data.topics.ChannelTopic
import dev.lyo.hortay.data.topics.ChannelTopicAssignment
import dev.lyo.hortay.data.topics.ChannelTopics
import dev.lyo.hortay.ui.components.rememberExpandedSheetState
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.theme.tabularFigures
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat

/** Short, plain name of a topic, for chips, the picker and the info row. */
@get:StringRes
internal val ChannelTopic.label: Int
    get() = when (this) {
        ChannelTopic.News -> R.string.topic_news
        ChannelTopic.War -> R.string.topic_war
        ChannelTopic.Politics -> R.string.topic_politics
        ChannelTopic.Economy -> R.string.topic_economy
        ChannelTopic.Crypto -> R.string.topic_crypto
        ChannelTopic.Business -> R.string.topic_business
        ChannelTopic.Jobs -> R.string.topic_jobs
        ChannelTopic.Tech -> R.string.topic_tech
        ChannelTopic.Science -> R.string.topic_science
        ChannelTopic.Health -> R.string.topic_health
        ChannelTopic.Sport -> R.string.topic_sport
        ChannelTopic.Games -> R.string.topic_games
        ChannelTopic.Culture -> R.string.topic_culture
        ChannelTopic.Humor -> R.string.topic_humor
        ChannelTopic.Food -> R.string.topic_food
        ChannelTopic.Travel -> R.string.topic_travel
        ChannelTopic.Lifestyle -> R.string.topic_lifestyle
        ChannelTopic.Auto -> R.string.topic_auto
        ChannelTopic.Deals -> R.string.topic_deals
        ChannelTopic.Local -> R.string.topic_local
        ChannelTopic.Other -> R.string.topic_other
    }

/**
 * Channel counts per topic among a screen's channels, and how many of them the store has
 * classified so far. A channel counts under each of its (at most two) topics; an unclassified
 * one counts nowhere.
 */
@Immutable
internal data class TopicTally(val counts: Map<ChannelTopic, Int>, val total: Int, val classified: Int) {
    /**
     * The chips show once nearly every channel has a result ([READY_SHARE]), so a first pass
     * doesn't paint counts that climb while it runs, and only when they split the list in two
     * topics or more (one chip would filter nothing).
     */
    val ready: Boolean
        get() = total > 0 && classified >= total * READY_SHARE && counts.count { it.value > 0 } >= 2

    /** [topic] while the chips are shown and it still has a channel; otherwise no topic filter. */
    fun active(topic: ChannelTopic?): ChannelTopic? = topic?.takeIf { ready && (counts[it] ?: 0) > 0 }

    private companion object {
        const val READY_SHARE = 0.9
    }
}

internal fun topicTally(
    chatIds: Collection<Long>,
    assignments: Map<Long, ChannelTopicAssignment>,
): TopicTally {
    val counts = HashMap<ChannelTopic, Int>()
    var classified = 0
    for (id in chatIds) {
        val topics = assignments[id]?.topics ?: continue
        classified++
        topics.forEach { counts[it] = (counts[it] ?: 0) + 1 }
    }
    return TopicTally(counts, chatIds.size, classified)
}

/**
 * The topic chips under the quick filters: icon, short name and count, one per topic that
 * has a channel, biggest first, Other last. Shown only when [TopicTally.ready]. Tapping the
 * selected chip clears it. Same tonal pills as the quick filters, so the two rows read as one
 * control; while a topic is picked, the screen draws the quick filters' "All" unselected (the
 * list is no longer all channels) and a tap on it clears the topic.
 */
@Composable
internal fun TopicFilterChips(
    tally: TopicTally,
    selected: ChannelTopic?,
    onSelect: (ChannelTopic?) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!tally.ready) return
    val counts = tally.counts
    val topics = counts.filterValues { it > 0 }.keys
        .sortedWith(compareBy<ChannelTopic> { it == ChannelTopic.Other }.thenByDescending { counts[it] ?: 0 })
    val locale = LocalConfiguration.current.locales.get(0)
    val countFormat = remember(locale) { NumberFormat.getIntegerInstance(locale) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        topics.forEach { topic ->
            val isSelected = topic == selected
            FilterChip(
                selected = isSelected,
                onClick = { onSelect(if (isSelected) null else topic) },
                shape = CircleShape,
                border = null,
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    iconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
                leadingIcon = { Symbol(name = topic.symbol, contentDescription = null, size = 18.dp) },
                label = {
                    Text(
                        text = stringResource(
                            R.string.topic_chip_count,
                            stringResource(topic.label),
                            countFormat.format(counts[topic] ?: 0),
                        ),
                        style = MaterialTheme.typography.labelLarge.tabularFigures(),
                    )
                },
            )
        }
    }
}

/**
 * The list's "nothing found" line, for a search or a topic that leaves no row. A live region,
 * so a screen reader hears that the search came up empty.
 */
@Composable
internal fun NoMatchingChannels(modifier: Modifier = Modifier) {
    Text(
        text = stringResource(R.string.discover_no_results),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = 24.dp, vertical = 32.dp),
    )
}

/**
 * Picks a channel's topic: "Automatic" (the classifier's choice, named after its current
 * guess) and every topic with its icon. The current choice is marked. A manual pick wins
 * over the classifier until the reader goes back to Automatic.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChannelTopicPicker(
    channelName: String,
    assignment: ChannelTopicAssignment?,
    onPick: (ChannelTopic?) -> Unit,
    onDismiss: () -> Unit,
) {
    val autoGuess = assignment?.auto?.firstOrNull() ?: ChannelTopic.Other
    val manual = assignment?.manual
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberExpandedSheetState()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(bottom = 12.dp),
        ) {
            Text(
                text = channelName,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            TopicChoiceRow(
                symbol = "sync",
                text = stringResource(R.string.topic_automatic, stringResource(autoGuess.label)),
                selected = manual == null,
                onClick = { onPick(null) },
            )
            ChannelTopic.entries.forEach { topic ->
                TopicChoiceRow(
                    symbol = topic.symbol,
                    text = stringResource(topic.label),
                    selected = manual == topic,
                    onClick = { onPick(topic) },
                )
            }
        }
    }
}

@Composable
private fun TopicChoiceRow(symbol: String, text: String, selected: Boolean, onClick: () -> Unit) {
    val tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { this.selected = selected }
            .clickable(role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(horizontal = 24.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(name = symbol, contentDescription = null, tint = tint, size = 22.dp)
        Spacer(Modifier.width(16.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (selected) Symbol(name = "check_circle", contentDescription = null, tint = tint, size = 20.dp)
    }
}

/**
 * The info card's "Topic: X" row: the channel's topic with its icon; a tap opens
 * [ChannelTopicPicker]. Before the first classification it says Other.
 */
@Composable
internal fun ChannelTopicInfoRow(topics: ChannelTopics, chatId: Long, channelName: String) {
    LaunchedEffect(topics) { topics.load() }
    val assignments by topics.assignments.collectAsStateWithLifecycle()
    val assignment = assignments[chatId]
    val topic = assignment?.primary ?: ChannelTopic.Other
    var pickerOpen by remember(chatId) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    ChannelInfoActionRow(
        symbol = topic.symbol,
        label = stringResource(R.string.topic_row, stringResource(topic.label)),
        onClick = { pickerOpen = true },
    )
    if (pickerOpen) {
        ChannelTopicPicker(
            channelName = channelName,
            assignment = assignment,
            onPick = { picked ->
                pickerOpen = false
                scope.launch { withContext(NonCancellable) { topics.setManual(chatId, picked) } }
            },
            onDismiss = { pickerOpen = false },
        )
    }
}
