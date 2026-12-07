package dev.lyo.hortay.ui.stories

import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.style.TextAlign
import dev.lyo.hortay.data.stories.DEFAULT_STORY_MIN_SOURCES
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.stories.StoriesDigest
import dev.lyo.hortay.data.stories.Story
import dev.lyo.hortay.data.stories.storyPictureOf
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.media.TdMediaImage
import dev.lyo.hortay.ui.theme.HortayMotion
import dev.lyo.hortay.ui.theme.HortaySpacing
import dev.lyo.hortay.ui.theme.mediaFrame
import dev.lyo.hortay.ui.timeline.LocalReadCursors
import dev.lyo.hortay.ui.timeline.displayTitle
import dev.lyo.hortay.ui.timeline.postHeadline
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.sp
import dev.lyo.hortay.data.stories.StoryUpdate
import dev.lyo.hortay.data.stories.TRENDING_RATIO
import dev.lyo.hortay.ui.media.TdAvatar
import dev.lyo.hortay.ui.theme.LocalHortayDarkTheme
import dev.lyo.hortay.ui.theme.LocalHortayStatusColors
import dev.lyo.hortay.ui.timeline.ChannelBadge
import dev.lyo.hortay.ui.timeline.FeedRowSwipe
import dev.lyo.hortay.ui.timeline.formatRelative
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.delay

/**
 * The "Головне" list, hosted by [StoriesListScreen] (opened from the feed header's
 * "Головне · N" button): a tonal strip saying what the list covers ("While you were away **9 hours**:
 * 14 stories from 236 posts"), the lead story as the tab's one hero card ([LeadStoryCard]), the
 * rest as single-column rows with a 64 dp thumbnail ([StoryRow]). A story whose posts are all
 * read is dimmed, not removed — the list doesn't reshuffle under the reader as they read.
 *
 * Swiping a story (the lead card included) toward the END edge marks all of it read through
 * [onMarkRead] — the story screen's "Mark N posts as read", with the feed rows' swipe
 * ([dev.lyo.hortay.ui.timeline.FeedRowSwipe], end direction only); a lone popular post marks
 * that post. Off while nothing is unread; the same action is a custom accessibility action.
 *
 * [digest] null = the first pass hasn't landed yet; the list stays empty for that moment
 * (a pass over a full pool takes tens of milliseconds after the debounce). [showSummary] false
 * leaves the strip out (the pushed list screen shows the title alone).
 */
@Composable
fun StoriesTab(
    digest: StoriesDigest?,
    onOpenStory: (String) -> Unit,
    modifier: Modifier = Modifier,
    onMarkRead: ((Story) -> Unit)? = null,
    onOpenPost: ((TimelinePost) -> Unit)? = null,
    updating: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(),
    listState: LazyListState = rememberLazyListState(),
    minSources: Int = DEFAULT_STORY_MIN_SOURCES,
    modelProgress: Float? = null,
    showSummary: Boolean = true,
) {
    val now by rememberStoryNow()
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        // The empty state centres itself in what's left between the header overlay and the
        // floating nav bar; a min height (not a fixed one) so font scale 2.0 still scrolls.
        val emptyMinHeight = (
            maxHeight - contentPadding.calculateTopPadding() - contentPadding.calculateBottomPadding()
        ).coerceAtLeast(0.dp)
        val emptyState = storiesEmptyState(digest, updating)
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (digest == null || emptyState != null) {
                // No counts header here: "0 stories from 0 posts" says nothing the picture doesn't.
                item(key = "stories_empty", contentType = "empty") {
                    StoriesEmpty(
                        state = emptyState ?: StoriesEmptyState.Gathering,
                        minSources = minSources,
                        modelProgress = modelProgress,
                        modifier = Modifier.readingWidth().heightIn(min = emptyMinHeight),
                    )
                }
                return@LazyColumn
            }
            if (showSummary) {
                item(key = "stories_header", contentType = "header") {
                    StoriesAwayStrip(digest, now, updating, Modifier.readingWidth())
                }
            }
            // Only a story several channels wrote earns the hero card: a lone popular post
            // there read as "View 1 source". With none, the list starts straight away.
            val lead = digest.stories.first().takeIf { !it.trending }
            if (lead != null) {
                item(key = lead.id, contentType = "story_lead") {
                    val open = remember(lead.id, onOpenStory) { { onOpenStory(lead.id) } }
                    val markRead = remember(lead, onMarkRead) { onMarkRead?.let { mark -> { mark(lead) } } }
                    LeadStoryCard(story = lead, onClick = open, onMarkRead = markRead, modifier = Modifier.readingWidth())
                }
            }
            val rows = if (lead != null) digest.stories.subList(1, digest.stories.size) else digest.stories
            itemsIndexed(
                items = rows,
                key = { _, story -> story.id },
                contentType = { _, _ -> "story" },
            ) { index, story ->
                // A popular single post has nothing a story screen adds: open the post itself.
                val open = remember(story.id, story.trending, onOpenStory, onOpenPost) {
                    if (story.trending && onOpenPost != null) {
                        { onOpenPost(story.representative) }
                    } else {
                        { onOpenStory(story.id) }
                    }
                }
                val markRead = remember(story, onMarkRead) { onMarkRead?.let { mark -> { mark(story) } } }
                StoryRow(
                    story = story,
                    first = index == 0,
                    last = index == rows.size - 1,
                    onClick = open,
                    onMarkRead = markRead,
                    modifier = Modifier.readingWidth(),
                )
            }
        }
    }
}

/** Which empty picture the tab shows; null = there are stories to list. */
private enum class StoriesEmptyState { Gathering, Quiet, NoPosts }

private fun storiesEmptyState(digest: StoriesDigest?, updating: Boolean): StoriesEmptyState? = when {
    digest == null -> StoriesEmptyState.Gathering
    digest.stories.isNotEmpty() -> null
    // A pass over an empty pool while one is running = the feed is still arriving.
    digest.windowPostCount == 0 && updating -> StoriesEmptyState.Gathering
    digest.windowPostCount == 0 -> StoriesEmptyState.NoPosts
    else -> StoriesEmptyState.Quiet
}

/**
 * The tonal strip on top of the list: "While you were away **9 hours**: 14 stories from
 * 236 posts" (or "In the last **6 hours**: …"), the length in bold so it reads first. A pass
 * that runs past [UPDATING_SHOW_DELAY_MS] fades a small mark in at the end, in a slot that is
 * always reserved so the line never reflows.
 */
@Composable
private fun StoriesAwayStrip(digest: StoriesDigest, nowMs: Long, updating: Boolean, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val text = storiesSummaryText(digest, nowMs)
    // A pass that ends quickly shows nothing; only one that runs past the delay gets the mark.
    val showUpdating by produceState(initialValue = false, updating) {
        if (updating) {
            delay(UPDATING_SHOW_DELAY_MS)
            value = true
        } else {
            value = false
        }
    }
    val markAlpha by animateFloatAsState(
        targetValue = if (showUpdating) 1f else 0f,
        animationSpec = HortayMotion.quietEffects(),
        label = "storiesUpdating",
    )
    Row(
        modifier = modifier
            .padding(horizontal = LIST_EDGE, vertical = 4.dp)
            .clip(STRIP_SHAPE)
            .background(colors.secondaryContainer)
            .heightIn(min = 40.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSecondaryContainer,
            modifier = Modifier.weight(1f),
        )
        // Fixed slot, always reserved: the mark fades in and out without reflowing the line.
        // Silent for screen readers — a pass every few seconds must not be announced.
        Box(
            modifier = Modifier
                .padding(start = HortaySpacing.sm)
                .size(UPDATING_MARK_SIZE)
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            if (showUpdating || markAlpha > 0f) {
                CircularProgressIndicator(
                    modifier = Modifier.fillMaxSize().graphicsLayer { alpha = markAlpha },
                    color = colors.onSecondaryContainer,
                    strokeWidth = 1.5.dp,
                )
            }
        }
    }
}

/**
 * "You were away **9 hours**: 14 stories from 236 posts" (or "In the last **6 hours**: …"), the
 * length in bold so it reads first. The strip on top of the list and the list screen's top bar
 * both say it.
 */
@Composable
internal fun storiesSummaryText(digest: StoriesDigest, nowMs: Long): AnnotatedString {
    val brk = digest.storyBreak
    val awayMs = brk?.takeIf { digest.windowStartMs == it.startMs }?.durationMs
    val away = awayMs != null
    val duration = storyDuration(awayMs ?: (nowMs - digest.windowStartMs))
    val count = digest.stories.size
    val counts = stringResource(
        R.string.stories_header_counts,
        pluralStringResource(R.plurals.stories_count, count, count),
        pluralStringResource(R.plurals.stories_from_posts, digest.windowPostCount, digest.windowPostCount),
    )
    val line = stringResource(if (away) R.string.stories_strip_away else R.string.stories_strip_recent, duration, counts)
    return remember(line, duration) {
        buildAnnotatedString {
            append(line)
            val at = line.indexOf(duration)
            if (at >= 0) addStyle(SpanStyle(fontWeight = FontWeight.Bold), at, at + duration.length)
        }
    }
}

private const val UPDATING_SHOW_DELAY_MS = 400L
private val UPDATING_MARK_SIZE = 12.dp

/**
 * The empty tab: [StoriesEmptyArt] acting out "several channels → one story", a short title
 * and at most one line. Centred in the area it is given — this is the tab's one expressive
 * moment, so the words stay few and the picture does the explaining.
 */
@Composable
private fun StoriesEmpty(
    state: StoriesEmptyState,
    minSources: Int,
    modelProgress: Float?,
    modifier: Modifier = Modifier,
) {
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    val artHeight = (screenHeight * ART_HEIGHT_FRACTION).coerceIn(ART_MIN_HEIGHT, ART_MAX_HEIGHT)
    Column(
        modifier = modifier.padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        StoriesEmptyArt(
            mode = if (state == StoriesEmptyState.Gathering) StoriesArtMode.Gathering else StoriesArtMode.Story,
            height = artHeight,
        )
        Spacer(Modifier.height(HortaySpacing.lg))
        val title = when (state) {
            StoriesEmptyState.Gathering -> stringResource(R.string.stories_empty_gathering)
            StoriesEmptyState.Quiet, StoriesEmptyState.NoPosts -> stringResource(R.string.stories_empty_quiet_title)
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        if (state == StoriesEmptyState.Gathering && modelProgress != null) {
            GatheringProgress(modelProgress)
        }
        val line = when (state) {
            StoriesEmptyState.Gathering -> null
            StoriesEmptyState.Quiet -> pluralStringResource(R.plurals.stories_empty_quiet_hint, minSources, minSources)
            StoriesEmptyState.NoPosts -> stringResource(R.string.stories_empty_no_posts)
        }
        if (line != null) {
            Spacer(Modifier.height(HortaySpacing.sm))
            Text(
                text = line,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * How far the on-device model got through the posts it reads before the first stories can
 * form — a bar and a plain percentage ("45 %"), the one figure everyone reads the same way.
 * Shown only while the model works on a known number of posts; without a model the pass takes
 * a blink and needs no bar.
 */
@Composable
private fun GatheringProgress(progress: Float) {
    val shown by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = HortayMotion.quietEffects(),
        label = "stories-gathering-progress",
    )
    val percent = remember(progress) {
        java.text.NumberFormat.getPercentInstance().format(progress.coerceIn(0f, 1f).toDouble())
    }
    Spacer(Modifier.height(HortaySpacing.md))
    LinearProgressIndicator(
        progress = { shown },
        modifier = Modifier.width(160.dp).clearAndSetSemantics {},
    )
    Spacer(Modifier.height(HortaySpacing.xs))
    Text(
        text = percent,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

private const val ART_HEIGHT_FRACTION = 0.2f
private val ART_MIN_HEIGHT = 88.dp
private val ART_MAX_HEIGHT = 150.dp

/**
 * The lead story — the tab's one expressive moment: a deep tonal card ([leadContainerColors])
 * with the photo inset on top, "Top story · since 06:40", the headline in the display face, a
 * quote from a second source, what changed in plain words, and a full-width button with the
 * channels' faces that opens the story with its sources. Unlike the rows it never fades when
 * read — only the headline weight drops.
 */
@Composable
private fun LeadStoryCard(
    story: Story,
    onClick: () -> Unit,
    onMarkRead: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val (container, content) = leadContainerColors()
    // Never faded as a whole: alpha over the deep container turned it greyish lavender and
    // left white text on it unreadable (seen on device). A read lead keeps the card at full
    // strength; only the headline drops from Bold to SemiBold.
    val unreadCount = rememberStoryUnreadCount(story)
    val unread = unreadCount > 0
    val headline = remember(story.representative.publishedContent) { postHeadline(story.representative.publishedContent) }
    val picture = remember(story.photoPost) { story.photoPost?.let { storyPictureOf(it) } }
    val readState = stringResource(if (unread) R.string.stories_state_unread else R.string.stories_state_read)
    val markReadActions = storyMarkReadActions(unreadCount, onMarkRead)
    StorySwipe(
        unread = unread,
        onMarkRead = onMarkRead,
        modifier = modifier
            .padding(horizontal = LIST_EDGE, vertical = 4.dp)
            .clip(LEAD_SHAPE),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(container)
                .clickable(onClickLabel = stringResource(R.string.stories_open_story), role = Role.Button, onClick = onClick)
                .semantics {
                    stateDescription = readState
                    if (markReadActions != null) customActions = markReadActions
                }
                .padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 14.dp),
        ) {
            if (picture != null) {
                TdMediaImage(
                    media = picture.media,
                    contentDescription = stringResource(R.string.stories_photo_description),
                    showProgress = false,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(LEAD_PHOTO_ASPECT)
                        .clip(LEAD_PHOTO_SHAPE),
                )
            }
            Column(
                modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = if (picture != null) 12.dp else 8.dp),
                verticalArrangement = Arrangement.spacedBy(HortaySpacing.sm),
            ) {
                TrendingMetaText(
                    text = stringResource(R.string.stories_lead_label) + SEPARATOR +
                        stringResource(R.string.stories_since, storyClock(story.firstDate)),
                    trending = storyReadFasterThanUsual(story),
                    iconTint = content.copy(alpha = LEAD_SECONDARY_ALPHA),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = content.copy(alpha = LEAD_SECONDARY_ALPHA),
                )
                Text(
                    text = headline.displayTitle(),
                    style = MaterialTheme.typography.headlineMedium.copy(lineHeight = 30.sp),
                    fontWeight = if (unread) FontWeight.Bold else FontWeight.SemiBold,
                    color = content,
                )
                story.quote?.let { quote ->
                    Text(
                        text = stringResource(R.string.stories_quote, quote.text, quote.channelName),
                        style = MaterialTheme.typography.bodyMedium,
                        color = content.copy(alpha = LEAD_QUOTE_ALPHA),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                story.update?.let { update -> LeadUpdateChip(update) }
                Spacer(Modifier.height(HortaySpacing.xs))
                LeadSourcesButton(story = story, container = container, content = content, onClick = onClick)
            }
        }
    }
}

/**
 * Light: the theme's `primary` with `onPrimary` text. Dark: `primaryContainer` — `primary` is a
 * pale tone there and a whole card of it would glare. Both follow dynamic colour.
 */
@Composable
private fun leadContainerColors(): Pair<Color, Color> {
    val colors = MaterialTheme.colorScheme
    return if (LocalHortayDarkTheme.current) {
        colors.primaryContainer to colors.onPrimaryContainer
    } else {
        colors.primary to colors.onPrimary
    }
}

/** What changed, in words ("New figure: 5 regions (earlier 3)"), on the amber status tone. */
@Composable
private fun LeadUpdateChip(update: StoryUpdate) {
    val status = LocalHortayStatusColors.current
    val description = storyUpdateLabel(update)
    Text(
        text = storyUpdateChipText(update),
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Bold,
        color = status.onCautionContainer,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(LEAD_CHIP_SHAPE)
            .background(status.cautionContainer)
            .heightIn(min = 28.dp)
            .padding(horizontal = 12.dp, vertical = 5.dp)
            .semantics { contentDescription = description },
    )
}

/** "View 7 sources ›" with the first channels' faces; opens the story with its sources. */
@Composable
private fun LeadSourcesButton(story: Story, container: Color, content: Color, onClick: () -> Unit) {
    val count = story.channels.size
    val label = stringResource(
        R.string.stories_view_sources,
        pluralStringResource(R.plurals.stories_sources, count, count),
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(LEAD_BUTTON_SHAPE)
            .background(content.copy(alpha = LEAD_BUTTON_ALPHA))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 8.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SourceFaces(channels = story.channels, ringColor = container)
        Spacer(Modifier.width(HortaySpacing.md))
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = content,
            modifier = Modifier.weight(1f),
        )
        Symbol(name = "chevron_right", tint = content, size = 20.dp)
    }
}

/** Up to [LEAD_FACES] channel avatars, overlapping, each in a ring of the card's colour. */
@Composable
private fun SourceFaces(channels: ImmutableList<ChannelBadge>, ringColor: Color) {
    val shown = minOf(channels.size, LEAD_FACES)
    if (shown == 0) return
    Box(
        modifier = Modifier
            .width(LEAD_FACE_SIZE + LEAD_FACE_STEP * (shown - 1))
            .clearAndSetSemantics {},
    ) {
        repeat(shown) { i ->
            val ch = channels[i]
            Box(
                modifier = Modifier
                    .padding(start = LEAD_FACE_STEP * i)
                    .size(LEAD_FACE_SIZE)
                    .clip(CircleShape)
                    .background(ringColor)
                    .padding(LEAD_FACE_RING),
            ) {
                TdAvatar(
                    name = ch.title,
                    thumb = ch.thumb,
                    fileId = ch.fileId,
                    remoteUrl = ch.avatarUrl,
                    size = LEAD_FACE_SIZE - LEAD_FACE_RING * 2,
                    textStyle = MaterialTheme.typography.labelSmall,
                    peerId = ch.chatId,
                )
            }
        }
    }
}

/**
 * Every other story: a single-column row on a card tile — an optional "Read more than usual"
 * label, the headline (up to three lines), "4 channels · 2 h", and a square thumbnail at the
 * end when the story has a picture. Rows sit 2 dp apart; the group's outer corners are round,
 * the inner ones tight, so the list reads as one block under the lead.
 */
@Composable
private fun StoryRow(
    story: Story,
    first: Boolean,
    last: Boolean,
    onClick: () -> Unit,
    onMarkRead: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val unreadCount = rememberStoryUnreadCount(story)
    val unread = unreadCount > 0
    val markReadActions = storyMarkReadActions(unreadCount, onMarkRead)
    val alpha by animateFloatAsState(
        targetValue = if (unread) 1f else READ_ALPHA,
        animationSpec = HortayMotion.quietEffects(),
        label = "story-read",
    )
    val headline = remember(story.representative.publishedContent) { postHeadline(story.representative.publishedContent) }
    val picture = remember(story.photoPost) { story.photoPost?.let { storyPictureOf(it) } }
    val readState = stringResource(if (unread) R.string.stories_state_unread else R.string.stories_state_read)
    val shape = remember(first, last) {
        RoundedCornerShape(
            topStart = if (first) ROW_OUTER_CORNER else ROW_INNER_CORNER,
            topEnd = if (first) ROW_OUTER_CORNER else ROW_INNER_CORNER,
            bottomStart = if (last) ROW_OUTER_CORNER else ROW_INNER_CORNER,
            bottomEnd = if (last) ROW_OUTER_CORNER else ROW_INNER_CORNER,
        )
    }
    val meta = if (story.trending) {
        story.channels.firstOrNull()?.title.orEmpty() + SEPARATOR + formatRelative(story.firstDate)
    } else {
        storyChannelCount(story.channels.size) + SEPARATOR + formatRelative(story.lastDate)
    }
    StorySwipe(
        unread = unread,
        onMarkRead = onMarkRead,
        modifier = modifier
            .padding(start = LIST_EDGE, end = LIST_EDGE, top = if (first) 4.dp else ROW_GAP)
            .graphicsLayer { this.alpha = alpha }
            .clip(shape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(storyRowColor())
                .clickable(
                    onClickLabel = stringResource(if (story.trending) R.string.stories_open_post else R.string.stories_open_story),
                    role = Role.Button,
                    onClick = onClick,
                )
                .semantics {
                    stateDescription = readState
                    if (markReadActions != null) customActions = markReadActions
                }
                .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = headline.displayTitle(),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = if (unread) FontWeight.Bold else FontWeight.Medium,
                    color = colors.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                TrendingMetaText(
                    text = meta,
                    trending = storyReadFasterThanUsual(story),
                    iconTint = colors.primary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                )
            }
            if (picture != null) {
                Spacer(Modifier.width(HortaySpacing.md))
                TdMediaImage(
                    media = picture.media,
                    contentDescription = null,
                    showProgress = false,
                    modifier = Modifier
                        .size(THUMB_SIZE)
                        .clip(THUMB_SHAPE)
                        .mediaFrame(THUMB_SHAPE),
                )
            }
        }
    }
}

/**
 * Row tile colour: `surfaceContainerLowest` (white) in light; `surfaceContainer` in dark, where
 * the lowest tone would sink below the page — and in pure black IS the page.
 */
@Composable
private fun storyRowColor(): Color =
    if (LocalHortayDarkTheme.current) MaterialTheme.colorScheme.surfaceContainer
    else MaterialTheme.colorScheme.surfaceContainerLowest

/** A single post read far faster than its channel's usual, or a story whose sources are. */
private fun storyReadFasterThanUsual(story: Story): Boolean =
    story.trending || story.velocityRatio >= TRENDING_RATIO

/**
 * A meta line ("Channel · 54 min") that, for a post or story read far faster than usual,
 * starts with a small trending-up glyph drawn inside the text (an inline placeholder sized
 * in `em`, so it follows the font scale, wraps with the words and mirrors in RTL). The glyph
 * replaced a "Read far more than usual" label above the title, which wrapped to two lines
 * on a phone; the sentence now goes to screen readers only, ahead of the meta text — set as
 * the line's semantic TEXT, not a content description, which in the row's merged node would
 * hide the title.
 */
@Composable
private fun TrendingMetaText(
    text: String,
    trending: Boolean,
    iconTint: Color,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight? = null,
    maxLines: Int = Int.MAX_VALUE,
) {
    val spoken = stringResource(R.string.stories_chip_trending)
    val annotated = remember(text, trending) {
        buildAnnotatedString {
            if (trending) {
                appendInlineContent(TRENDING_INLINE_ID, "↗")
                append(' ')
            }
            append(text)
        }
    }
    val inline = remember(trending, iconTint) {
        if (!trending) {
            emptyMap()
        } else {
            mapOf(
                TRENDING_INLINE_ID to InlineTextContent(
                    Placeholder(width = 1.1.em, height = 1.em, placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter),
                ) {
                    Icon(imageVector = TrendingUpIcon, contentDescription = null, tint = iconTint, modifier = Modifier.fillMaxSize())
                },
            )
        }
    }
    Text(
        text = annotated,
        inlineContent = inline,
        style = style,
        fontWeight = fontWeight,
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = if (trending) {
            modifier.clearAndSetSemantics { this.text = AnnotatedString("$spoken. $text") }
        } else {
            modifier
        },
    )
}

private const val TRENDING_INLINE_ID = "trending"

@Composable
private fun rememberStoryUnreadCount(story: Story): Int {
    val cursors = LocalReadCursors.current
    return story.unreadCount { cursors[it] }
}

/**
 * A story tile's swipe: toward the END edge marks the story read ([onMarkRead]), nothing toward
 * the start. Off while nothing is unread or no action is wired. The caller's [modifier] carries
 * the tile's margins and clip, so the revealed "read" side takes the tile's shape.
 */
@Composable
private fun StorySwipe(
    unread: Boolean,
    onMarkRead: (() -> Unit)?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    FeedRowSwipe(
        saved = false,
        onMarkRead = onMarkRead ?: {},
        onToggleSaved = null,
        enabled = unread && onMarkRead != null,
        modifier = modifier,
        content = content,
    )
}

/** The swipe's twin for screen readers: "Mark 7 posts as read"; null when there is nothing to do. */
@Composable
private fun storyMarkReadActions(unreadCount: Int, onMarkRead: (() -> Unit)?): List<CustomAccessibilityAction>? {
    if (onMarkRead == null || unreadCount <= 0) return null
    val label = pluralStringResource(R.plurals.stories_mark_posts_read, unreadCount, unreadCount)
    return remember(label, onMarkRead) {
        listOf(CustomAccessibilityAction(label) { onMarkRead(); true })
    }
}

/** Material's trending_up, drawn here — the bundled symbol set has no such glyph. Mirrors in RTL. */
private val TrendingUpIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "TrendingUp",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
        autoMirror = true,
    ).addPath(
        pathData = addPathNodes("M16,6l2.29,2.29 -4.88,4.88 -4,-4L2,16.59 3.41,18l6,-6 4,4 6.3,-6.29L22,12V6z"),
        fill = SolidColor(Color.Black),
    ).build()
}

/**
 * A small tonal label under a story card. Short on purpose — an icon and two or three words
 * the eye takes in at once ([storyUpdateChipText], [storyTrendingChipText]); the full sentence
 * goes to screen readers through [description]. Not a button.
 */
@Composable
internal fun StoryChip(
    symbol: String?,
    text: String,
    description: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .heightIn(min = 24.dp)
            .clip(CHIP_SHAPE)
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 8.dp, vertical = 3.dp)
            .clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (symbol != null) {
            Symbol(name = symbol, tint = MaterialTheme.colorScheme.onSecondaryContainer, size = 14.dp)
            Spacer(Modifier.width(4.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The update and trending chips of a story, side by side; nothing when it has neither. */
@Composable
internal fun StoryChips(story: Story) {
    val update = story.update
    if (update == null && !story.trending) return
    Row(horizontalArrangement = Arrangement.spacedBy(HortaySpacing.sm)) {
        if (update != null) {
            StoryChip(
                symbol = if (update.from != null) null else "history",
                text = storyUpdateChipText(update),
                description = storyUpdateLabel(update),
            )
        }
        if (story.trending) {
            StoryChip(
                symbol = "local_fire_department",
                text = storyTrendingChipText(),
                description = storyTrendingLabel(story.velocityRatio),
            )
        }
    }
}

/** Wall-clock time for "updated 15 min ago", refreshed once a minute while on screen. */
@Composable
internal fun rememberStoryNow() = produceState(System.currentTimeMillis()) {
    while (true) {
        delay(NOW_TICK_MS)
        value = System.currentTimeMillis()
    }
}

/** Same reading-width cap as the feed on tablets and wide windows. */
internal fun Modifier.readingWidth(): Modifier = this.widthIn(max = READING_WIDTH).fillMaxWidth()

private const val READ_ALPHA = 0.55f
private const val NOW_TICK_MS = 60_000L
private val READING_WIDTH = 640.dp
private val LIST_EDGE = 8.dp
private val STRIP_SHAPE = RoundedCornerShape(16.dp)
private val THUMB_SIZE = 64.dp
private val THUMB_SHAPE = RoundedCornerShape(12.dp)
private val CHIP_SHAPE = RoundedCornerShape(8.dp)
private val ROW_GAP = 2.dp
private val ROW_OUTER_CORNER = 24.dp
private val ROW_INNER_CORNER = 6.dp

private const val LEAD_PHOTO_ASPECT = 2f
private const val LEAD_SECONDARY_ALPHA = 0.82f
private const val LEAD_QUOTE_ALPHA = 0.9f
private const val LEAD_BUTTON_ALPHA = 0.14f
private const val LEAD_FACES = 4
private val LEAD_SHAPE = RoundedCornerShape(28.dp)
private val LEAD_PHOTO_SHAPE = RoundedCornerShape(22.dp)
private val LEAD_CHIP_SHAPE = RoundedCornerShape(14.dp)
private val LEAD_BUTTON_SHAPE = RoundedCornerShape(24.dp)
private val LEAD_FACE_SIZE = 30.dp
private val LEAD_FACE_STEP = 20.dp
private val LEAD_FACE_RING = 2.dp
