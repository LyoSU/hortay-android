package dev.lyo.hortay.ui.stories

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.data.stories.StoriesDigest
import dev.lyo.hortay.data.stories.StoriesPrefs
import dev.lyo.hortay.data.stories.Story
import dev.lyo.hortay.ui.theme.HortaySpacing
import dev.lyo.hortay.ui.timeline.ChannelFaces
import dev.lyo.hortay.ui.timeline.displayTitle
import dev.lyo.hortay.ui.timeline.postHeadline
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

/** A break at least this long earns the "While you were away" card on the All feed. */
internal const val AWAY_CARD_MIN_BREAK_MS = 4L * 60 * 60 * 1000

/** Stories the card lists. */
internal const val AWAY_CARD_STORIES = 3

/**
 * The stories the card shows, or empty when it shouldn't show: switched off, no fresh break of
 * [AWAY_CARD_MIN_BREAK_MS], or nothing multi-source to say (trending single posts stay in the
 * tab — the card is about what several channels covered).
 */
fun awayCardStories(digest: StoriesDigest?, prefs: StoriesPrefs): ImmutableList<Story> {
    if (digest == null || !prefs.awayCard) return persistentListOf()
    val brk = digest.storyBreak ?: return persistentListOf()
    if (brk.durationMs < AWAY_CARD_MIN_BREAK_MS) return persistentListOf()
    return digest.stories.asSequence().filter { !it.trending }.take(AWAY_CARD_STORIES).toList().toImmutableList()
}

/**
 * "While you were away" at the top of the All feed after a long break: the top
 * [AWAY_CARD_STORIES] stories (faces, headline, source count), each opening its story, and
 * "All top stories →" switching to the Головне tab. Callers show it only when
 * [awayCardStories] is non-empty.
 */
@Composable
fun WhileAwayCard(
    digest: StoriesDigest,
    stories: ImmutableList<Story>,
    onOpenStory: (String) -> Unit,
    onOpenAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val brk = digest.storyBreak
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .clip(CARD_SHAPE)
            .background(colors.surfaceContainer)
            .padding(top = 14.dp, bottom = 4.dp),
    ) {
        Text(
            text = if (brk != null) {
                stringResource(R.string.stories_header_away, storyDuration(brk.durationMs))
            } else {
                stringResource(R.string.stories_away_card_title)
            },
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurface,
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .semantics { heading() },
        )
        Spacer(Modifier.height(HortaySpacing.xs))
        stories.forEach { story ->
            val open = remember(story.id, onOpenStory) { { onOpenStory(story.id) } }
            AwayRow(story = story, onClick = open)
        }
        TextButton(
            onClick = onOpenAll,
            modifier = Modifier
                .align(Alignment.End)
                .padding(end = 4.dp),
        ) {
            Text(text = stringResource(R.string.stories_away_card_all))
        }
    }
}

@Composable
private fun AwayRow(story: Story, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val headline = remember(story.representative.publishedContent) { postHeadline(story.representative.publishedContent) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClickLabel = stringResource(R.string.stories_open_story), role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChannelFaces(channels = story.channels, ringColor = colors.surfaceContainer)
        Spacer(Modifier.width(HortaySpacing.md))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = headline.displayTitle(),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = pluralStringResource(R.plurals.stories_sources, story.sourceCount, story.sourceCount),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

private val CARD_SHAPE = RoundedCornerShape(20.dp)
