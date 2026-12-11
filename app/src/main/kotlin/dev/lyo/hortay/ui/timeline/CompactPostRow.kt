package dev.lyo.hortay.ui.timeline

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import dev.lyo.hortay.ui.components.contextMenuAnchor
import dev.lyo.hortay.ui.components.MediaChipScrim
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.media.SpoilerCoverThumb
import dev.lyo.hortay.ui.media.TdMediaImage
import dev.lyo.hortay.ui.theme.HortayMotion
import dev.lyo.hortay.ui.theme.mediaFrame

/**
 * A post in the «List» feed view (the approved ListV5 board): a source line (16 dp avatar,
 * channel, «· 2 год»), a bold headline and up to two lines of snippet, with a 64 dp thumbnail
 * at the end side when the post has a picture ([feedRowMedia]). Folds the row stands for
 * (series, coverage) follow as pills ([FeedRowFolds]); a hairline separates rows.
 *
 * Unread is a soft primary tone across the whole row (5 % primary over the page); read rows go
 * back to the page colour. The headline keeps one weight and colour in both states: a row is
 * dwell-acked half a second after it shows, so a bold → regular switch happened under the
 * reader's eye, and the narrower regular glyphs re-broke the lines and changed the row height
 * mid-read. The colour fades on the quiet effects spring and is read in the draw phase, so the fade never
 * recomposes the row. The fill is opaque on purpose: [FeedRowSwipe] slides the row over its
 * action background, which must not show through.
 *
 * The whole row is one button (tap = open the post as the card's body would, [onOpen];
 * long-press = the card's own menu, lifting this row, [FeedRowMenu]); its
 * text is replaced for screen readers by one description ([feedRowDescription]) plus the unread state
 * and the swipe actions ([FeedRowA11y]). The fold pills stay separate buttons.
 */
@Composable
internal fun CompactPostRow(
    post: TimelinePost,
    unread: Boolean,
    annotation: FeedAnnotation?,
    showChannel: Boolean,
    actions: FeedRowActions,
    a11y: FeedRowA11y,
    menu: FeedRowMenu,
    onOpen: () -> Unit,
    showDivider: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val headline = remember(post.content, post.forwardOrigin) { postHeadline(post) }
    val media = remember(post.content) { feedRowMedia(post.content) }
    val channel = remember(post) { post.rowChannel() }
    val time = formatRelative(post.date)
    val title = headline.displayTitle()
    val page = colors.background
    val tint = remember(page, colors.primary) { colors.primary.copy(alpha = UNREAD_TINT_ALPHA).compositeOver(page) }
    val fill = animateColorAsState(
        targetValue = if (unread) tint else page,
        animationSpec = HortayMotion.quietEffects(),
        label = "compact-row-unread",
    )
    val description = feedRowDescription(channel.takeIf { showChannel }, time, title)
    val unreadState = stringResource(R.string.post_unread_state)
    val openLabel = stringResource(R.string.audio_mini_open_post)
    val menuLabel = stringResource(R.string.post_more_actions)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .drawBehind { drawRect(fill.value) },
    ) {
        Row(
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
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clearAndSetSemantics {},
            ) {
                FeedRowMeta(
                    channel = channel.takeIf { showChannel },
                    time = time,
                    saved = a11y.saved,
                    style = FeedRowMetaStyle(
                        avatarSize = 16.dp,
                        nameStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    ),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = title,
                    style = feedRowTextStyle(MaterialTheme.typography.titleMedium, size = 16, lineHeight = 21),
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface,
                    maxLines = HEADLINE_MAX_LINES,
                    overflow = TextOverflow.Ellipsis,
                )
                val snippet = headline.snippet
                if (!snippet.isNullOrEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = snippet,
                        style = feedRowTextStyle(MaterialTheme.typography.bodyMedium, size = 14, lineHeight = 19),
                        color = colors.onSurfaceVariant,
                        maxLines = SNIPPET_MAX_LINES,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (media != null) {
                Spacer(Modifier.width(12.dp))
                CompactThumb(media = media, modifier = Modifier.clearAndSetSemantics {})
            }
        }
        FeedRowFolds(
            post = post,
            annotation = annotation,
            actions = actions,
            channelName = channel.name,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
        )
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 16.dp),
                thickness = 0.5.dp,
                color = colors.outlineVariant.copy(alpha = DIVIDER_ALPHA),
            )
        }
    }
}

/**
 * The 64 dp end-side picture: the post's first image, with a small ▶ and the duration for a
 * video (the feed's own [DurationChip] and scrim), "GIF" for an animation, and the album's
 * size for an album. Spoiler / self-destructing media shows Telegram's blurred cover, never the image.
 */
@Composable
private fun CompactThumb(media: FeedRowMedia, modifier: Modifier = Modifier) {
    val shape = THUMB_SHAPE
    Box(
        modifier = modifier
            .size(THUMB_SIZE)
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
            showProgress = false,
            modifier = Modifier.fillMaxSize(),
        )
        when (media.kind) {
            FeedRowMediaKind.Video -> {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(MediaChipScrim),
                    contentAlignment = Alignment.Center,
                ) {
                    Symbol(name = "play_arrow", tint = Color.White, size = 18.dp)
                }
                if (media.durationSec > 0) {
                    DurationChip(
                        text = formatDuration(media.durationSec),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(4.dp),
                    )
                }
            }
            FeedRowMediaKind.Animation -> DurationChip(
                text = stringResource(R.string.media_desc_gif),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(4.dp),
            )
            FeedRowMediaKind.Photo -> Unit
        }
        if (media.count > 1) {
            DurationChip(
                text = media.count.toString(),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp),
            )
        }
    }
}

private val THUMB_SIZE = 64.dp
private val THUMB_SHAPE = RoundedCornerShape(12.dp)
private const val HEADLINE_MAX_LINES = 3
private const val SNIPPET_MAX_LINES = 2

/** 5 % primary over the page: ≈ `#1B1B24` on the dark page, a faint lavender on the light one. */
internal const val UNREAD_TINT_ALPHA = 0.05f
private const val DIVIDER_ALPHA = 0.6f
