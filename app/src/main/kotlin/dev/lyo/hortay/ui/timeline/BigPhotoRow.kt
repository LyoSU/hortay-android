package dev.lyo.hortay.ui.timeline

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.ui.components.MediaPlayBadge
import dev.lyo.hortay.ui.components.contextMenuAnchor
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.media.SpoilerCoverThumb
import dev.lyo.hortay.ui.media.TdMediaImage
import dev.lyo.hortay.ui.theme.HortayMotion
import dev.lyo.hortay.ui.theme.mediaFrame

/**
 * A post in the «Big photos» feed view (concept A). A post with a picture ([feedRowMedia]):
 * the picture full width between 16 dp margins, cropped to [MEDIA_HEIGHT], then a semibold
 * headline of up to three lines and the source line. A post without one: a smaller headline,
 * the snippet, and the source line.
 *
 * Unread is the List row's soft primary tone behind the whole row, fading as the post is
 * marked read. The headline is semibold in both states, so marking a post read never reflows it. The source line ends with the
 * comment count when there are comments.
 *
 * Same interaction contract as [CompactPostRow]: one button (tap = open the post, [onOpen];
 * long-press = the card's menu, [FeedRowMenu]),
 * one screen-reader description with the unread state and the swipe actions, fold pills as
 * separate buttons. The page-coloured fill keeps the row opaque over [FeedRowSwipe]'s
 * action background.
 */
@Composable
internal fun BigPhotoRow(
    post: TimelinePost,
    unread: Boolean,
    annotation: FeedAnnotation?,
    showChannel: Boolean,
    actions: FeedRowActions,
    a11y: FeedRowA11y,
    menu: FeedRowMenu,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val headline = remember(post.content, post.forwardOrigin) { postHeadline(post) }
    val media = remember(post.content) { feedRowMedia(post.content) }
    val channel = remember(post) { post.rowChannel() }
    val time = formatRelative(post.date)
    val title = headline.displayTitle()
    val description = feedRowDescription(channel.takeIf { showChannel }, time, title)
    val unreadState = stringResource(R.string.post_unread_state)
    val openLabel = stringResource(R.string.audio_mini_open_post)
    val menuLabel = stringResource(R.string.post_more_actions)
    // One weight and colour whatever the read state: the row is marked read moments after it
    // shows, and a weight switch re-broke the headline's lines (and the row height) mid-read.
    val titleColor = colors.onSurface
    val titleWeight = FontWeight.SemiBold
    // Same unread tone as a List row ([CompactPostRow]): opaque (the swipe background must
    // not show through), faded on the quiet spring and read in the draw phase.
    val page = colors.background
    val tint = remember(page, colors.primary) { colors.primary.copy(alpha = UNREAD_TINT_ALPHA).compositeOver(page) }
    val fill = animateColorAsState(
        targetValue = if (unread) tint else page,
        animationSpec = HortayMotion.quietEffects(),
        label = "bigphoto-row-unread",
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .drawBehind { drawRect(fill.value) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                // The tappable surface is what the long-press menu lifts ([FeedRowMenu]).
                .contextMenuAnchor(menu.anchor)
                .combinedClickable(
                    interactionSource = menu.press.interactionSource,
                    // No ripple while the menu is up: it would be baked into the lifted copy.
                    indication = if (menu.open) null else LocalIndication.current,
                    role = Role.Button,
                    onClickLabel = openLabel,
                    onClick = onOpen,
                    onLongClickLabel = menuLabel,
                    onLongClick = menu.onLongClick,
                )
                .semantics {
                    contentDescription = description
                    if (unread) stateDescription = unreadState
                    if (a11y.actions.isNotEmpty()) customActions = a11y.actions
                }
                .padding(vertical = 12.dp),
        ) {
            Column(Modifier.clearAndSetSemantics {}) {
                if (media != null) {
                    BigMedia(media = media, modifier = Modifier.padding(horizontal = 16.dp))
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = title,
                        style = feedRowTextStyle(MaterialTheme.typography.titleLarge, size = 19, lineHeight = 25),
                        fontWeight = titleWeight,
                        color = titleColor,
                        maxLines = MEDIA_HEADLINE_MAX_LINES,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                } else {
                    Text(
                        text = title,
                        style = feedRowTextStyle(MaterialTheme.typography.titleMedium, size = 17, lineHeight = 23),
                        fontWeight = titleWeight,
                        color = titleColor,
                        maxLines = MEDIA_HEADLINE_MAX_LINES,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    val snippet = headline.snippet
                    if (!snippet.isNullOrEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = snippet,
                            style = feedRowTextStyle(MaterialTheme.typography.bodyMedium, size = 14, lineHeight = 19),
                            color = colors.onSurfaceVariant,
                            maxLines = SNIPPET_MAX_LINES,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                FeedRowMeta(
                    channel = channel.takeIf { showChannel },
                    time = time,
                    saved = a11y.saved,
                    style = FeedRowMetaStyle(
                        avatarSize = 20.dp,
                        nameStyle = feedRowTextStyle(MaterialTheme.typography.labelLarge, size = 13, lineHeight = 18)
                            .copy(fontWeight = FontWeight.SemiBold),
                    ),
                    commentCount = post.commentCount ?: 0,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                )
            }
        }
        FeedRowFolds(
            post = post,
            annotation = annotation,
            actions = actions,
            channelName = channel.name,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        )
    }
}

/**
 * The full-width picture: cropped to [MEDIA_HEIGHT] on the 16 dp media radius with the
 * hairline frame, the feed's play badge and duration chip for a video, "GIF" for an animation
 * and the album's size for an album. Spoiler / self-destructing media shows Telegram's blurred cover.
 */
@Composable
private fun BigMedia(media: FeedRowMedia, modifier: Modifier = Modifier) {
    val shape = MEDIA_SHAPE
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(MEDIA_HEIGHT)
            .clip(shape)
            .mediaFrame(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        if (media.hidden) {
            SpoilerCoverThumb(minithumb = media.media.minithumbBytes, seed = media.media.fileId ?: 0)
            return@Box
        }
        TdMediaImage(
            media = media.media,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
        )
        when (media.kind) {
            FeedRowMediaKind.Video -> {
                MediaPlayBadge()
                if (media.durationSec > 0) {
                    DurationChip(
                        text = formatDuration(media.durationSec),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(12.dp),
                    )
                }
            }
            FeedRowMediaKind.Animation -> DurationChip(
                text = stringResource(R.string.media_desc_gif),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(12.dp),
            )
            FeedRowMediaKind.Photo -> Unit
        }
        if (media.count > 1) {
            DurationChip(
                text = media.count.toString(),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp),
            )
        }
    }
}

private val MEDIA_HEIGHT = 206.dp
private val MEDIA_SHAPE = RoundedCornerShape(16.dp)
private const val MEDIA_HEADLINE_MAX_LINES = 3
private const val SNIPPET_MAX_LINES = 2
