package dev.lyo.hortay.ui.timeline

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.data.FeedView
import dev.lyo.hortay.data.TdMedia
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.media.TdAvatar
import dev.lyo.hortay.ui.media.TdMediaImage
import dev.lyo.hortay.ui.stories.SEPARATOR
import dev.lyo.hortay.ui.stories.storyChannelCount
import dev.lyo.hortay.ui.stories.storyClock
import dev.lyo.hortay.ui.theme.HortayMotion
import dev.lyo.hortay.ui.theme.mediaFrame
import kotlinx.collections.immutable.ImmutableList

/** Lazy-list `contentType` of a folded story's row, in every view. */
internal const val STORY_ROW_CONTENT_TYPE = "story"

/**
 * A feed row that stands for a whole "Головне" story ([FeedAnnotation.story], folded by
 * [clusterFeed]): the story's headline, its channels, its photo and the latest post that
 * brought something new, drawn for the active [view]:
 *  - Cards ([StoryCardRow]): a two-line rounded card — header with the time in the end
 *    corner, then the headline and the thumbnail; no unread strip, no tint;
 *  - Big photos ([StoryBigRow]) and List ([StoryListRow]): the headline rows' layout, with the
 *    List / Big photos unread tone.
 *
 * Any tap opens the story ([FeedRowActions.onOpenStory]). In List and Big photos a swipe toward
 * the end marks the whole story read ([FeedRowActions.onMarkStoryRead]); nothing toward the
 * start, and the same action rides the row for screen readers. No long-press menu: the row is
 * no single post.
 *
 * The row's key stays the kept post's ([rowKey]); its read state is [rowUnreadCount] over the
 * kept post and every post folded behind it, so the row stays unread until the whole story is
 * read.
 */
@Composable
internal fun StoryFeedRow(
    post: TimelinePost,
    rowKey: String,
    story: FeedStory,
    annotation: FeedAnnotation,
    view: FeedView,
    actions: FeedRowActions,
    dividerBelow: Boolean,
    modifier: Modifier = Modifier,
) {
    val cursors = LocalReadCursors.current
    val unreadCount = rowUnreadCount(post, annotation) { cursors[it] }
    val unread = unreadCount > 0
    val open = remember(story.id, actions) { { actions.onOpenStory(story.id) } }
    val markRead: (() -> Unit)? = remember(rowKey, actions) {
        actions.onMarkStoryRead?.let { mark -> { mark(rowKey) } }
    }
    val markLabel = stringResource(R.string.story_feed_mark_read)
    val a11y = remember(markRead, unread, markLabel) {
        if (markRead != null && unread) {
            listOf(CustomAccessibilityAction(markLabel) { markRead(); true })
        } else {
            emptyList()
        }
    }
    val texts = StoryRowTexts(
        title = story.headline.displayTitle(),
        label = stringResource(R.string.story_feed_label) + SEPARATOR + storyChannelCount(story.channels.size),
        unreadState = stringResource(R.string.post_unread_state),
        openLabel = stringResource(R.string.stories_open_story),
    )
    when (view) {
        FeedView.Cards -> StoryCardRow(story, texts, unread, a11y, open, modifier)
        FeedView.BigPhotos, FeedView.List -> FeedRowSwipe(
            saved = false,
            onMarkRead = markRead ?: {},
            onToggleSaved = null,
            enabled = markRead != null && unread,
            modifier = modifier,
        ) {
            if (view == FeedView.List) {
                StoryListRow(story, texts, unread, a11y, open, dividerBelow)
            } else {
                StoryBigRow(story, texts, unread, a11y, open)
            }
        }
    }
}

/** The strings every view of a story row needs, resolved once per row. */
private class StoryRowTexts(
    val title: String,
    /** "Story, 3 channels". */
    val label: String,
    val unreadState: String,
    val openLabel: String,
)

/** The row as one button: tap opens the story, the unread state and the mark-read action ride it. */
private fun Modifier.storyRowButton(
    texts: StoryRowTexts,
    unread: Boolean,
    a11y: List<CustomAccessibilityAction>,
    onOpen: () -> Unit,
): Modifier = this
    .clickable(onClickLabel = texts.openLabel, role = Role.Button, onClick = onOpen)
    .semantics {
        if (unread) stateDescription = texts.unreadState
        if (a11y.isNotEmpty()) customActions = a11y
    }

/**
 * Cards: a calm two-line card of its own — the faces with "Story, 3 channels" and the
 * relative time in the top end corner (as a post card's header carries its time), then the
 * headline with the story's photo as a 76 dp thumbnail on the end. No "New at … from …" line:
 * the story's screen shows its developments. No unread tone — the card is its own surface;
 * the state rides the semantics.
 */
@Composable
private fun StoryCardRow(
    story: FeedStory,
    texts: StoryRowTexts,
    unread: Boolean,
    a11y: List<CustomAccessibilityAction>,
    onOpen: () -> Unit,
    modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.background)
            .padding(horizontal = CARD_MARGIN_HORIZONTAL, vertical = CARD_MARGIN_VERTICAL),
    ) {
        StoryCardContent(
            story = story,
            title = texts.title,
            modifier = Modifier
                .clip(CARD_SHAPE)
                .background(colors.surfaceContainerLow)
                .storyRowButton(texts, unread, a11y, onOpen)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        )
    }
}

/**
 * The Cards card's content: one header line that never wraps (faces, "Story" in the accent,
 * "3 channels" quiet and ellipsized, the relative time pinned to the end), then the headline
 * top-aligned with the 76 dp thumbnail.
 */
@Composable
private fun StoryCardContent(
    story: FeedStory,
    title: String,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val storyLabel = stringResource(R.string.story_feed_label)
    val channels = storyChannelCount(story.channels.size)
    val separator = SEPARATOR
    val label = remember(storyLabel, separator, channels, colors.primary) {
        buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = colors.primary)) { append(storyLabel) }
            append(separator)
            append(channels)
        }
    }
    val headerStyle = feedRowTextStyle(MaterialTheme.typography.labelLarge, size = 13, lineHeight = 18)
    Column(modifier = modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StoryFaces(channels = story.channels, size = 20.dp, step = 13.dp, ring = colors.surfaceContainerLow)
            Spacer(Modifier.width(8.dp))
            Text(
                text = label,
                style = headerStyle,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = formatRelative(story.lastDate),
                style = headerStyle,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.Top) {
            Text(
                text = title,
                style = feedRowTextStyle(MaterialTheme.typography.titleMedium, size = 17, lineHeight = 23),
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            story.picture?.let { picture ->
                Spacer(Modifier.width(14.dp))
                StoryPicture(
                    picture,
                    height = CARD_THUMB_SIZE,
                    shape = CARD_THUMB_SHAPE,
                    modifier = Modifier.width(CARD_THUMB_SIZE),
                )
            }
        }
    }
}

/**
 * Big photos: the photo on top, then the faces with "Story, 3 channels, 18:09–21:17", the
 * headline, "New at 19:15: …" and a "Read story ›" line. Without a photo the headline is one
 * step smaller, as in a post's Big photos row.
 */
@Composable
private fun StoryBigRow(
    story: FeedStory,
    texts: StoryRowTexts,
    unread: Boolean,
    a11y: List<CustomAccessibilityAction>,
    onOpen: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val fill = rememberStoryRowFill(unread)
    val span = if (storyClock(story.firstDate) == storyClock(story.lastDate)) {
        storyClock(story.lastDate)
    } else {
        stringResource(R.string.stories_time_span, storyClock(story.firstDate), storyClock(story.lastDate))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind { drawRect(fill.value) }
            .storyRowButton(texts, unread, a11y, onOpen)
            .padding(vertical = 12.dp),
    ) {
        story.picture?.let { picture ->
            StoryPicture(
                picture,
                height = BIG_PHOTO_HEIGHT,
                shape = BIG_PHOTO_SHAPE,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Spacer(Modifier.height(10.dp))
        }
        Row(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StoryFaces(channels = story.channels, size = 20.dp, step = 13.dp, ring = colors.background)
            Spacer(Modifier.width(8.dp))
            Text(
                text = texts.label + SEPARATOR + span,
                style = feedRowTextStyle(MaterialTheme.typography.labelLarge, size = 13, lineHeight = 18),
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = texts.title,
            style = if (story.picture != null) {
                feedRowTextStyle(MaterialTheme.typography.titleLarge, size = 19, lineHeight = 25)
            } else {
                feedRowTextStyle(MaterialTheme.typography.titleMedium, size = 17, lineHeight = 23)
            },
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurface,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        story.details?.let { details ->
            val lead = stringResource(R.string.story_feed_new_at, storyClock(details.date))
            val line = remember(lead, details.excerpt, colors.primary) {
                buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = colors.primary)) { append(lead) }
                    append(' ')
                    append(details.excerpt)
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = line,
                style = feedRowTextStyle(MaterialTheme.typography.bodyMedium, size = 14, lineHeight = 19),
                color = colors.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        Row(
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .heightIn(min = 40.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.story_feed_read),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = colors.primary,
            )
            Symbol(name = "chevron_right", tint = colors.primary, size = 18.dp)
        }
    }
}

/**
 * List: a List row (same paddings, unread tone and hairline) — the faces with
 * "Story, 3 channels, 21:17" in the accent, the headline, "New at 19:15 from Channel", and the
 * story's photo as the 64 dp thumbnail.
 */
@Composable
private fun StoryListRow(
    story: FeedStory,
    texts: StoryRowTexts,
    unread: Boolean,
    a11y: List<CustomAccessibilityAction>,
    onOpen: () -> Unit,
    dividerBelow: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val fill = rememberStoryRowFill(unread)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind { drawRect(fill.value) },
    ) {
        StoryCompactContent(
            story = story,
            texts = texts,
            ring = colors.background,
            modifier = Modifier
                .storyRowButton(texts, unread, a11y, onOpen)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )
        if (dividerBelow) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 16.dp),
                thickness = 0.5.dp,
                color = colors.outlineVariant.copy(alpha = INNER_DIVIDER_ALPHA),
            )
        }
    }
}

/**
 * The List row's compact story layout: the faces with
 * "Story, 3 channels, 21:17" in the accent, the bold headline, "New at 19:15 from Channel",
 * and the story's photo as the 64 dp thumbnail on the end. [ring] is the surface under the
 * faces.
 */
@Composable
private fun StoryCompactContent(
    story: FeedStory,
    texts: StoryRowTexts,
    ring: Color,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StoryFaces(channels = story.channels, size = 16.dp, step = 10.dp, ring = ring)
                Spacer(Modifier.width(6.dp))
                Text(
                    text = texts.label + SEPARATOR + formatRelative(story.lastDate),
                    style = feedRowTextStyle(MaterialTheme.typography.labelMedium, size = 12, lineHeight = 16),
                    fontWeight = FontWeight.Medium,
                    color = colors.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = texts.title,
                style = feedRowTextStyle(MaterialTheme.typography.titleMedium, size = 16, lineHeight = 21),
                fontWeight = FontWeight.Bold,
                color = colors.onSurface,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            story.details?.let { details ->
                Spacer(Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.story_feed_new_from, storyClock(details.date), details.channel.title),
                    style = feedRowTextStyle(MaterialTheme.typography.bodySmall, size = 13, lineHeight = 18),
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        story.picture?.let { picture ->
            Spacer(Modifier.width(12.dp))
            StoryPicture(
                picture,
                height = LIST_THUMB_SIZE,
                shape = LIST_THUMB_SHAPE,
                modifier = Modifier.width(LIST_THUMB_SIZE),
            )
        }
    }
}

/**
 * The List / Big photos unread tone ([UNREAD_TINT_ALPHA] primary over the page), opaque so the
 * swipe's background never shows through, faded on the quiet spring and read in the draw phase.
 */
@Composable
private fun rememberStoryRowFill(unread: Boolean): androidx.compose.runtime.State<Color> {
    val colors = MaterialTheme.colorScheme
    val page = colors.background
    val tint = remember(page, colors.primary) { colors.primary.copy(alpha = UNREAD_TINT_ALPHA).compositeOver(page) }
    return animateColorAsState(
        targetValue = if (unread) tint else page,
        animationSpec = HortayMotion.quietEffects(),
        label = "story-row-unread",
    )
}

/** The story's photo, cropped to [height]; decorative (the headline says what it is). */
@Composable
private fun StoryPicture(
    media: TdMedia,
    height: Dp,
    shape: RoundedCornerShape,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(shape)
            .mediaFrame(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        TdMediaImage(
            media = media,
            contentDescription = null,
            showProgress = false,
            modifier = Modifier.matchParentSize(),
        )
    }
}

/** Up to [STORY_FACES] channel avatars, overlapping, each in a ring of [ring]; silent for screen readers. */
@Composable
internal fun StoryFaces(
    channels: ImmutableList<ChannelBadge>,
    size: Dp,
    step: Dp,
    ring: Color,
    modifier: Modifier = Modifier,
) {
    val shown = minOf(channels.size, STORY_FACES)
    if (shown == 0) return
    val ringWidth = if (size >= 24.dp) 2.dp else 1.dp
    Box(
        modifier = modifier
            .width(size + step * (shown - 1))
            .clearAndSetSemantics {},
    ) {
        repeat(shown) { i ->
            Box(
                modifier = Modifier
                    .padding(start = step * i)
                    .size(size)
                    .clip(CircleShape)
                    .background(ring)
                    .padding(ringWidth),
            ) {
                StoryFace(channels[i], size = size - ringWidth * 2)
            }
        }
    }
}

@Composable
private fun StoryFace(channel: ChannelBadge, size: Dp) {
    TdAvatar(
        name = channel.title,
        thumb = channel.thumb,
        fileId = channel.fileId,
        remoteUrl = channel.avatarUrl,
        size = size,
        textStyle = MaterialTheme.typography.labelSmall,
        peerId = channel.chatId,
        modifier = Modifier.clearAndSetSemantics {},
    )
}

/**
 * The feed header's "Головне" button: opens the list of every story. Tonal, at least 40 dp
 * tall, so it grows with the font scale. The label carries no count; screen readers hear
 * "Top stories, 12 stories".
 */
@Composable
internal fun StoriesHeaderButton(count: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.stories_tab)
    val description = label + ", " + pluralStringResource(R.plurals.stories_count, count, count)
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = 40.dp)
            .semantics { contentDescription = description },
        contentPadding = PaddingValues(start = 12.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
    ) {
        Symbol(name = "newspaper", size = 18.dp)
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

private const val STORY_FACES = 3
private const val INNER_DIVIDER_ALPHA = 0.6f
private val CARD_SHAPE = RoundedCornerShape(20.dp)
private val CARD_MARGIN_HORIZONTAL = 12.dp
private val CARD_MARGIN_VERTICAL = 8.dp
private val BIG_PHOTO_HEIGHT = 206.dp
private val BIG_PHOTO_SHAPE = RoundedCornerShape(16.dp)
private val LIST_THUMB_SIZE = 64.dp
private val LIST_THUMB_SHAPE = RoundedCornerShape(12.dp)
private val CARD_THUMB_SIZE = 76.dp
private val CARD_THUMB_SHAPE = RoundedCornerShape(14.dp)
