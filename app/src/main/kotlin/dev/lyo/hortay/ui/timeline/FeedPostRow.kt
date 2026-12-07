package dev.lyo.hortay.ui.timeline

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lyo.hortay.R
import dev.lyo.hortay.data.AlbumItem
import dev.lyo.hortay.data.FeedView
import dev.lyo.hortay.data.PeerNameColor
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.TdMedia
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.hasSpoiler
import dev.lyo.hortay.data.isSecret
import dev.lyo.hortay.ui.components.ContextMenuAnchor
import dev.lyo.hortay.ui.components.ContextMenuPress
import dev.lyo.hortay.ui.components.overhangVertical
import dev.lyo.hortay.ui.components.rememberContextMenuPress
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.media.TdAvatar
import dev.lyo.hortay.ui.text.clipBottomEdge
import dev.lyo.hortay.ui.util.rememberReducedMotion

/**
 * The row actions of the compact feed views, built once per list and remembered by the caller
 * (a new instance re-renders every row). Swipe toward the END of the row (right in LTR) =
 * [onMarkRead]; toward the START = [onToggleSaved] — see [FeedRowSwipe] for the RTL rule.
 * [swipeEnabled] gates both the gesture and the matching screen-reader actions (off where the
 * surface has no read cursor or no Saved tab).
 */
@Stable
internal class FeedRowActions(
    val onMarkRead: (TimelinePost) -> Unit,
    val onToggleSaved: (TimelinePost) -> Unit,
    val isSaved: (TimelinePost) -> Boolean,
    val onExpandSeries: (FeedAnnotation) -> Unit,
    val onOpenCoverage: (TimelinePost) -> Unit,
    val swipeEnabled: Boolean,
    /** Opens a folded story's screen ([FeedStory.id]); a no-op where no story folds. */
    val onOpenStory: (String) -> Unit = {},
    /** Marks the story behind a row (row key) read; null where the surface can't. */
    val onMarkStoryRead: ((String) -> Unit)? = null,
)

/**
 * Lazy-list `contentType` of a feed row in [view]. Compact rows share one type per view, so
 * they recycle into each other; a Cards row keeps the card's own [cardContentType].
 */
internal fun feedRowContentType(view: FeedView, cardContentType: Any): Any = when (view) {
    FeedView.Cards -> cardContentType
    FeedView.List -> COMPACT_CONTENT_TYPE
    FeedView.BigPhotos -> BIG_PHOTO_CONTENT_TYPE
}

private const val COMPACT_CONTENT_TYPE = "compact"
private const val BIG_PHOTO_CONTENT_TYPE = "bigphoto"

/**
 * One row of the merged feed or a channel in any [FeedView].
 *
 * - [FeedView.Cards]: exactly [card] — today's feed, untouched.
 * - [FeedView.List] / [FeedView.BigPhotos]: a headline row ([CompactPostRow] / [BigPhotoRow]).
 *   A tap runs [onOpen] — exactly what a tap on the card's body does on this surface (open
 *   the post with its comments, or a deleted post's archived versions); the row never
 *   expands in place. Rows swipe ([FeedRowSwipe]) when [FeedRowActions.swipeEnabled]. A
 *   long-press opens the card's own menu ([PostMenuHost]) with [interactions], lifting the row.
 *
 * Switching the view MORPHS the row ([FeedRowKind] is what it draws): the row is wrapped in
 * an `AnimatedContent` and the old and new renders crossfade — no shared elements, see
 * [MorphingRowContent] for why. The row's height springs from the old height to
 * the new one in its measure pass ([FeedRowMorph]) — no `animateContentSize`, no
 * `animateItem` — and the bottom edge is clipped to it. The morph is scoped to the row: a
 * row at rest, in any view, is drawn bare, with no transition machinery (and no lookahead
 * pass) around it; it is wrapped only for the length of a view switch. The card and both
 * headline rows are movable content, so wrapping and unwrapping keeps their state (players,
 * pagers, a revealed spoiler, a loaded picture). Under reduced motion every change snaps. A view switch is anchored by the list
 * ([pinForViewSwitch]).
 *
 * [card] is the caller's fully wired PostCard; it receives the modifier to apply.
 */
@Composable
internal fun FeedPostRow(
    post: TimelinePost,
    view: FeedView,
    rowKey: Any,
    actions: FeedRowActions,
    /** The row's interactions, the same the card gets: a collapsed row's long-press menu acts through them. */
    interactions: PostInteractions,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    annotation: FeedAnnotation? = null,
    showChannel: Boolean = true,
    /** List view only: the hairline under the row ([FeedRowContext.dividerBelow]). */
    dividerBelow: Boolean = true,
    card: @Composable (Modifier) -> Unit,
) {
    val kind = feedRowKind(view)
    val morph = remember(rowKey) { FeedRowMorph(kind) }
    val reduced = rememberReducedMotion()
    SideEffect { morph.target = kind }
    LaunchedEffect(morph, kind) { morph.run(kind, reduced) }
    val transition = updateTransition(kind, label = "feed-row")
    val latestCard = rememberUpdatedState(card)
    val movableCard = remember { movableContentOf { m: Modifier -> latestCard.value(m) } }
    // The headline rows are movable for the same reason as the card: a row is wrapped in the
    // morph machinery only while it morphs, and moving in and out of the wrapper must keep its
    // state (avatar and picture already loaded, swipe offset, menu). One per kind, so a List ↔
    // Big photos switch composes both at once without the two sharing one slot.
    val latestCollapsed = rememberUpdatedState<@Composable (FeedRowKind, Modifier) -> Unit> { shown, m ->
        Box(m) {
            CollapsedRow(
                post = post,
                kind = shown,
                annotation = annotation,
                showChannel = showChannel,
                actions = actions,
                interactions = interactions,
                onOpen = onOpen,
                dividerBelow = dividerBelow,
            )
        }
    }
    val movableList = remember { movableContentOf { m: Modifier -> latestCollapsed.value(FeedRowKind.List, m) } }
    val movableBigPhoto = remember { movableContentOf { m: Modifier -> latestCollapsed.value(FeedRowKind.BigPhoto, m) } }
    val rowContent: @Composable (FeedRowKind, Modifier) -> Unit = { shown, m ->
        when (shown) {
            FeedRowKind.Card -> movableCard(m)
            FeedRowKind.List -> movableList(m)
            FeedRowKind.BigPhoto -> movableBigPhoto(m)
        }
    }

    // At rest EVERY kind is drawn bare, with no transition machinery around it; a row is
    // wrapped only until its morph lands, and a row the prefetcher composes is created in the
    // new view, at rest. The morph itself carries no lookahead ([MorphingRowContent]).
    val atRest = transition.currentState == transition.targetState && !morph.isMorphing
    if (atRest) {
        rowContent(kind, modifier.onSizeChanged { morph.displayedPx = it.height })
        return
    }

    Layout(
        modifier = modifier.clipBottomEdge(),
        content = {
            MorphingRowContent(transition, morph, reduced) { shown -> rowContent(shown, Modifier) }
        },
    ) { measurables, constraints ->
        val placeable = measurables.single().measure(
            constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity),
        )
        val height = morph.height(placeable.height)
        layout(placeable.width, height) { placeable.placeRelative(0, 0) }
    }
}

/**
 * The crossfade between a row's states. Each state's content reports its natural height to
 * [morph]. Plain `AnimatedContent`, no shared elements: a `SharedTransitionLayout` here is a
 * lookahead root, and lookahead inside a lazy item crashed twice over — the prefetcher's
 * premeasure placing deactivated nodes, and content moved out of the scope keeping a stale
 * lookahead delegate (NPE in `LookaheadDelegate.getAlignmentLinesOwner`). Under [reduced]
 * motion the fades drop.
 */
@Composable
private fun MorphingRowContent(
    transition: Transition<FeedRowKind>,
    morph: FeedRowMorph,
    reduced: Boolean,
    content: @Composable (FeedRowKind) -> Unit,
) {
    val effects = MaterialTheme.motionScheme
    transition.AnimatedContent(
        transitionSpec = {
            if (reduced) {
                EnterTransition.None togetherWith ExitTransition.None using null
            } else {
                fadeIn(effects.fastEffectsSpec()) togetherWith fadeOut(effects.fastEffectsSpec()) using null
            }
        },
        contentAlignment = Alignment.TopStart,
    ) { shown ->
        Box(Modifier.onSizeChanged { morph.contentPx[shown.ordinal] = it.height }) {
            content(shown)
        }
    }
}

/** A collapsed List / Big photos row, with its swipes when the surface has them. */
@Composable
private fun CollapsedRow(
    post: TimelinePost,
    kind: FeedRowKind,
    annotation: FeedAnnotation?,
    showChannel: Boolean,
    actions: FeedRowActions,
    interactions: PostInteractions,
    onOpen: () -> Unit,
    dividerBelow: Boolean,
) {
    val unread = postRowUnread(post, annotation)
    val a11y = rememberFeedRowA11y(post, actions)
    val menuPress = rememberContextMenuPress()
    val menu = remember(menuPress) { FeedRowMenu(menuPress) }
    // The menu's reaction picker hands its choose animation to a chip; a collapsed row has
    // none, so the request simply expires (see [ReactionEffectRequest]).
    val reactionEffect = rememberReactionEffectRequest()
    val row: @Composable (Modifier) -> Unit = { rowModifier ->
        if (kind == FeedRowKind.List) {
            CompactPostRow(
                post = post,
                unread = unread,
                annotation = annotation,
                showChannel = showChannel,
                actions = actions,
                a11y = a11y,
                menu = menu,
                onOpen = onOpen,
                showDivider = dividerBelow,
                modifier = rowModifier,
            )
        } else {
            BigPhotoRow(
                post = post,
                unread = unread,
                annotation = annotation,
                showChannel = showChannel,
                actions = actions,
                a11y = a11y,
                menu = menu,
                onOpen = onOpen,
                modifier = rowModifier,
            )
        }
    }
    if (actions.swipeEnabled) {
        FeedRowSwipe(
            saved = a11y.saved,
            onMarkRead = a11y.markRead,
            onToggleSaved = a11y.toggleSaved,
        ) { row(Modifier) }
    } else {
        row(Modifier)
    }
    // The same menu as the card's, lifting the row: lifting the full card instead would mean
    // composing a second, heavy card off screen just to snapshot it. "Share screenshot" is
    // left out — the snapshot is the headline row, not the post.
    PostMenuHost(
        post = post,
        anchor = menu.anchor,
        interactions = interactions,
        open = menu.open,
        onDismiss = menu.onDismiss,
        effectRequest = reactionEffect,
        shareScreenshot = false,
    )
}

/**
 * A collapsed row's long-press menu. The row's tappable surface is the menu's [anchor] (what
 * lifts) and feeds [press]; [onLongClick] ends that press and opens the menu, and the row
 * reads [open] to drop its ripple while the menu is up (see [ContextMenuPress]).
 */
@Stable
internal class FeedRowMenu(val press: ContextMenuPress) {
    val anchor = ContextMenuAnchor()
    var open by mutableStateOf(false)
        private set
    val onLongClick: () -> Unit = {
        press.endPress()
        open = true
    }
    val onDismiss: () -> Unit = { open = false }
}

/**
 * The swipe actions of one row, ready for the gesture and for screen readers. Swipes are
 * invisible to TalkBack, so the same two actions ride the row's focusable node as custom
 * actions ([actions] is empty when [FeedRowActions.swipeEnabled] is off).
 */
@Immutable
internal class FeedRowA11y(
    val saved: Boolean,
    val markRead: () -> Unit,
    val toggleSaved: () -> Unit,
    val actions: List<CustomAccessibilityAction>,
)

@Composable
private fun rememberFeedRowA11y(post: TimelinePost, actions: FeedRowActions): FeedRowA11y {
    val saved = actions.isSaved(post)
    val markReadLabel = stringResource(R.string.feed_row_action_mark_read)
    val saveLabel = stringResource(if (saved) R.string.feed_row_swipe_unsave else R.string.feed_row_swipe_save)
    return remember(post, actions, saved, markReadLabel, saveLabel) {
        val markRead = { actions.onMarkRead(post) }
        val toggleSaved = { actions.onToggleSaved(post) }
        FeedRowA11y(
            saved = saved,
            markRead = markRead,
            toggleSaved = toggleSaved,
            actions = if (actions.swipeEnabled) {
                listOf(
                    CustomAccessibilityAction(markReadLabel) { markRead(); true },
                    CustomAccessibilityAction(saveLabel) { toggleSaved(); true },
                )
            } else emptyList(),
        )
    }
}

/** Who a compact row names: the post's host channel, else its sender. */
@Immutable
internal class FeedRowChannel(
    val name: String,
    val thumb: ByteArray?,
    val fileId: Int?,
    val avatarUrl: String?,
    val nameColor: PeerNameColor?,
    val peerId: Long,
)

/**
 * A personal-author post names its channel (the row is about where it was published, the
 * card itself still shows the author); any other post names its sender — the channel, or the
 * forwarding channel for a forward, which is who brought it into the feed.
 */
internal fun TimelinePost.rowChannel(): FeedRowChannel {
    val host = channelContext
    return if (host != null) {
        FeedRowChannel(host.name, host.avatarThumb, host.avatarFileId, null, null, chatId)
    } else {
        FeedRowChannel(senderName, avatarThumb, avatarFileId, avatarUrl, nameColor, chatId)
    }
}

/**
 * The text a row's headline shows: [PostHeadline.title] (prefixed with its kind when it is an
 * item's name — "Poll: …", "File: report.pdf"), or a specific label for a post without text
 * ([PostHeadline.fallback]). The generic "Post" is the last resort.
 */
@Composable
internal fun PostHeadline.displayTitle(): String {
    if (!titleIsFallback) {
        val kind = titleKind?.label()?.takeIf { it.isNotEmpty() } ?: return title
        return stringResource(R.string.headline_labelled, kind, title)
    }
    val generic = mediaKind.label().ifEmpty { stringResource(R.string.feed_row_post_fallback) }
    return when (val f = fallback) {
        is HeadlineFallback.Media -> {
            val label = f.kind.label().ifEmpty { generic }
            if (f.durationSec > 0) stringResource(R.string.headline_detail, label, formatDuration(f.durationSec)) else label
        }
        is HeadlineFallback.Album -> pluralStringResource(
            when (f.mix) {
                AlbumMix.Photos -> R.plurals.headline_album_photos
                AlbumMix.Videos -> R.plurals.headline_album_videos
                AlbumMix.Mixed -> R.plurals.headline_album_items
            },
            f.count,
            f.count,
        )
        is HeadlineFallback.Forwarded -> stringResource(R.string.post_forwarded_from, f.from)
        is HeadlineFallback.Verbatim -> f.text
        is HeadlineFallback.Location ->
            stringResource(if (f.live) R.string.content_live_location else R.string.content_location)
        HeadlineFallback.Post, null -> generic
    }
}

/** The row's screen-reader description: channel (when shown), time, headline. */
@Composable
internal fun feedRowDescription(channel: FeedRowChannel?, time: String, headline: String): String =
    if (channel != null) {
        stringResource(R.string.feed_row_a11y, channel.name, time, headline)
    } else {
        stringResource(R.string.feed_row_a11y_no_channel, time, headline)
    }

/** Look of a [FeedRowMeta] line: the List row's is smaller and quieter than Big photos'. */
@Immutable
internal class FeedRowMetaStyle(
    val avatarSize: Dp,
    val nameStyle: TextStyle,
)

/**
 * "(•) [avatar] Channel · 2 год ……… 💬 12": the row's source line. The channel name takes
 * the width that is left and ellipsises; the time never does. [commentCount] is
 * Big photos' extra. Unread shows as the headline's weight (and List's row tint), never a dot.
 */
@Composable
internal fun FeedRowMeta(
    channel: FeedRowChannel?,
    time: String,
    style: FeedRowMetaStyle,
    modifier: Modifier = Modifier,
    commentCount: Int = 0,
    saved: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        // The source group takes every pixel the comment count leaves, so the name only
        // ellipsises when it really doesn't fit (two weighted children used to split the row).
        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            if (channel != null) {
                TdAvatar(
                    name = channel.name,
                    thumb = channel.thumb,
                    fileId = channel.fileId,
                    size = style.avatarSize,
                    remoteUrl = channel.avatarUrl,
                    nameColor = channel.nameColor,
                    peerId = channel.peerId,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = channel.name,
                    style = style.nameStyle,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f, fill = false),
                )
                Spacer(Modifier.width(4.dp))
            }
            Text(
                text = if (channel != null) stringResource(R.string.feed_row_meta_separator, time) else time,
                style = style.nameStyle.copy(fontWeight = FontWeight.Normal),
                color = colors.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
            )
            if (saved) {
                // A saved post must show it without being opened: the swipe that saved it springs
                // back, and the bookmark button lives only on the full card.
                Spacer(Modifier.width(6.dp))
                Symbol(name = "bookmark", filled = true, tint = colors.primary, size = 14.dp)
            }
        }
        if (commentCount > 0) {
            Spacer(Modifier.width(8.dp))
            Symbol(name = "line_comment", tint = colors.onSurfaceVariant, size = 16.dp)
            Spacer(Modifier.width(4.dp))
            Text(
                text = formatViews(commentCount),
                style = style.nameStyle.copy(fontWeight = FontWeight.Normal),
                color = colors.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * What a collapsed row folds: «N more from <channel>» (a series, [FeedAnnotation.seriesHidden])
 * and «N channels write about this · Show» ([FeedAnnotation.coveredBy]). Small tonal pills;
 * each keeps a 48 dp touch height through [overhangVertical] without growing the row.
 */
@Composable
internal fun FeedRowFolds(
    post: TimelinePost,
    annotation: FeedAnnotation?,
    actions: FeedRowActions,
    channelName: String,
    modifier: Modifier = Modifier,
) {
    val seriesHidden = annotation?.seriesHidden ?: 0
    val covered = annotation?.coveredBy?.size ?: 0
    if (annotation == null || (seriesHidden <= 0 && covered <= 0)) return
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (seriesHidden > 0) {
            FoldPill(
                text = pluralStringResource(R.plurals.feed_row_series_more, seriesHidden, seriesHidden, channelName),
                onClick = remember(actions, annotation) { { actions.onExpandSeries(annotation) } },
            )
        }
        if (covered > 0) {
            FoldPill(
                text = pluralStringResource(R.plurals.feed_row_covered_by, covered, covered),
                onClick = remember(actions, post) { { actions.onOpenCoverage(post) } },
                onClickLabel = stringResource(R.string.feed_also_covered_show),
                leading = {
                    ChannelFaces(
                        channels = annotation.coveredBy,
                        ringColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.padding(end = 6.dp),
                    )
                },
            )
        }
    }
}

@Composable
private fun FoldPill(
    text: String,
    onClick: () -> Unit,
    onClickLabel: String? = null,
    leading: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .overhangVertical(FOLD_TOUCH_SLOP)
            .clip(FOLD_SHAPE)
            .clickable(onClickLabel = onClickLabel, role = Role.Button, onClick = onClick)
            .padding(vertical = FOLD_TOUCH_SLOP)
            .heightIn(min = 28.dp)
            .background(colors.surfaceContainerHigh, FOLD_SHAPE)
            .padding(start = if (leading != null) 4.dp else 10.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading?.invoke()
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

private val FOLD_SHAPE = RoundedCornerShape(12.dp)

/** 28 dp pill + 2 × 10 dp invisible slack = a 48 dp touch target. */
private val FOLD_TOUCH_SLOP = 10.dp

/**
 * The one-time banner that teaches the compact rows' swipes. Stateless: the caller decides
 * when it shows and persists [onDismiss].
 */
@Composable
internal fun FeedSwipeHint(onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(colors.secondaryContainer)
            .heightIn(min = 48.dp)
            .padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(name = "swap_horiz", tint = colors.onSecondaryContainer, size = 20.dp)
        Spacer(Modifier.width(12.dp))
        Text(
            text = stringResource(R.string.feed_row_swipe_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSecondaryContainer,
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 10.dp),
        )
        IconButton(onClick = onDismiss) {
            Symbol(
                name = "close",
                contentDescription = stringResource(R.string.feed_row_swipe_hint_close),
                tint = colors.onSecondaryContainer,
                size = 20.dp,
            )
        }
    }
}

/**
 * The picture a compact row shows for its post: the first item of a photo / video album, a
 * video's or GIF's poster, a round video's frame, or a link preview's image. Documents, audio
 * covers and stickers are not "photos" in the reader's sense and give none; paid media stays
 * locked. [hidden] marks spoiler / self-destructing media — its preview is never drawn.
 */
@Immutable
internal class FeedRowMedia(
    val media: TdMedia,
    val kind: FeedRowMediaKind,
    val durationSec: Int,
    val count: Int,
    val hidden: Boolean,
)

internal enum class FeedRowMediaKind { Photo, Video, Animation }

internal fun feedRowMedia(content: PostContent): FeedRowMedia? = when (content) {
    is PostContent.PhotoAlbum -> content.items.firstOrNull()?.let { first ->
        FeedRowMedia(
            media = first.media,
            kind = when (first) {
                is AlbumItem.Photo -> FeedRowMediaKind.Photo
                is AlbumItem.Video -> FeedRowMediaKind.Video
                is AlbumItem.Animation -> FeedRowMediaKind.Animation
            },
            durationSec = (first as? AlbumItem.Video)?.durationSec ?: 0,
            count = content.items.size,
            hidden = first.hasSpoiler || first.isSecret,
        )
    }
    is PostContent.Video -> FeedRowMedia(
        media = content.media,
        kind = FeedRowMediaKind.Video,
        durationSec = content.durationSec,
        count = 1,
        hidden = content.hasSpoiler || content.isSecret,
    )
    is PostContent.Animation -> FeedRowMedia(
        media = content.media,
        kind = FeedRowMediaKind.Animation,
        durationSec = 0,
        count = 1,
        hidden = content.hasSpoiler || content.isSecret,
    )
    is PostContent.VideoNote -> content.thumb?.let {
        FeedRowMedia(it, FeedRowMediaKind.Video, content.durationSec, count = 1, hidden = false)
    }
    is PostContent.Text -> content.webPreview?.image?.let {
        FeedRowMedia(it, FeedRowMediaKind.Photo, durationSec = 0, count = 1, hidden = false)
    }
    else -> null
}

/** Headline typography shared by the rows: explicit sizes, as the approved boards specify. */
internal fun feedRowTextStyle(base: TextStyle, size: Int, lineHeight: Int): TextStyle =
    base.copy(fontSize = size.sp, lineHeight = lineHeight.sp)
