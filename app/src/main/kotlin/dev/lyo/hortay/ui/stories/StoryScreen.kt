package dev.lyo.hortay.ui.stories

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import dev.lyo.hortay.R
import dev.lyo.hortay.data.stories.StoriesDigest
import dev.lyo.hortay.data.stories.Story
import dev.lyo.hortay.data.stories.StoryTimelineEntry
import dev.lyo.hortay.ui.components.HortayTopBar
import dev.lyo.hortay.ui.components.HortayTopBarSize
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.media.TdAvatar
import androidx.compose.ui.semantics.clearAndSetSemantics
import dev.lyo.hortay.ui.timeline.ChannelBadge
import dev.lyo.hortay.ui.media.TdMediaImage
import dev.lyo.hortay.ui.media.viewerSource
import dev.lyo.hortay.ui.media.rememberViewerSourceAnchor
import dev.lyo.hortay.ui.media.LocalMediaViewer
import dev.lyo.hortay.data.AlbumItem
import androidx.compose.foundation.lazy.itemsIndexed
import dev.lyo.hortay.ui.theme.GLASS_HAIRLINE_ALPHA
import dev.lyo.hortay.ui.theme.GLASS_SHADOW_AMBIENT_ALPHA
import dev.lyo.hortay.ui.theme.GLASS_SHADOW_SPOT_ALPHA
import dev.lyo.hortay.ui.theme.GlassPillElevation
import dev.lyo.hortay.ui.theme.GlassPillMaxWidth
import dev.lyo.hortay.ui.theme.HortayMotion
import dev.lyo.hortay.ui.theme.HortaySpacing
import dev.lyo.hortay.ui.theme.mediaFrame
import dev.lyo.hortay.ui.theme.rememberGlassStyle
import dev.lyo.hortay.ui.timeline.ChannelFaces
import dev.lyo.hortay.ui.timeline.LocalReadCursors
import dev.lyo.hortay.ui.timeline.displayTitle
import dev.lyo.hortay.ui.timeline.postHeadline

/**
 * One story of the digest: the headline, its channels and time span, a strip of its photos,
 * and "How it developed" — the first report ("First"), then each source in time order with the
 * posts that brought a new figure marked "New", and near-identical copies folded under the
 * post they repeat ("N more channels wrote the same · M of them reprints").
 *
 * One action in a floating glass pill ([StoryActionPill]): mark the whole story read
 * ([onMarkRead]; the caller runs `StoriesRepository.markRead` in the session scope). Tapping a
 * source opens that post ([onOpenPost], the same channel push the feed uses). [contentPadding]'s bottom (navigation bar, audio mini-player) is
 * cleared by the pill, which the list in turn clears by the pill's measured footprint.
 *
 * Reads the live [digest]; a story that drops out of it (the pool moved on, logout) keeps
 * showing its last state, and a story never seen shows a short "no longer here" note.
 */
@Composable
fun StoryScreen(
    storyId: String,
    digest: StoriesDigest?,
    onBack: () -> Unit,
    onOpenPost: (chatId: Long, messageId: Long) -> Unit,
    onMarkRead: (Story) -> Unit,
    contentPadding: PaddingValues = PaddingValues(),
) {
    var lastKnown by remember(storyId) { mutableStateOf<Story?>(null) }
    val live = digest?.story(storyId)
    SideEffect { if (live != null) lastKnown = live }
    val story = live ?: lastKnown

    Scaffold(
        topBar = {
            HortayTopBar(
                title = stringResource(R.string.stories_screen_title),
                size = HortayTopBarSize.Compact,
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
        // The bottom edge belongs to the floating action pill (it pads itself by
        // [contentPadding]); the scaffold only reports the top bar's height.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        if (story == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(R.string.stories_story_gone),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(32.dp),
                )
            }
            return@Scaffold
        }
        val cursors = LocalReadCursors.current
        val unread = story.unreadCount { cursors[it] }
        val bottomInset = contentPadding.calculateBottomPadding()
        // The pill's glass blurs this screen's own content: the tab scaffolds' glass source
        // wraps only the tab content, not detail entries like this one.
        val backdrop = rememberHazeState()
        val density = LocalDensity.current
        // Measured pill footprint (its margins and [bottomInset] included); 0 until the
        // first layout, when the inset alone keeps the list clear of the system bar.
        var pillHeight by remember { mutableStateOf(0.dp) }
        Box(
            Modifier
                .fillMaxSize()
                // Landscape cutouts / side navigation bars: neither the story nor the pill
                // runs under them.
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        ) {
            StoryBody(
                story = story,
                topPadding = padding.calculateTopPadding(),
                bottomPadding = maxOf(pillHeight, bottomInset) + HortaySpacing.sm,
                onOpenPost = onOpenPost,
                // Backdrop of the floating pill (a sibling below, so it never blurs itself).
                modifier = Modifier.fillMaxSize().hazeSource(backdrop),
            )
            // Between the pill and the screen edge (its margin + the gesture / navigation bar)
            // the list used to show through crisp while it scrolls, reading as text "under"
            // the actions. The list's bottom padding already clears the pill at the END of the
            // list; this fade covers the band mid-scroll: transparent behind the pill (whose
            // glass blurs the list itself, not this), the page colour from the pill's lower
            // edge down. Drawn in the draw phase from the measured height — no recomposition.
            val page = MaterialTheme.colorScheme.background
            val solidBand = bottomInset + PILL_OUTER_GAP
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(pillHeight)
                    .drawBehind {
                        if (size.height <= 0f) return@drawBehind
                        val solidFrom = ((size.height - solidBand.toPx()) / size.height).coerceIn(0f, 1f)
                        drawRect(
                            Brush.verticalGradient(
                                0f to page.copy(alpha = 0f),
                                solidFrom to page,
                                1f to page,
                            ),
                        )
                    },
            )
            StoryActionPill(
                unread = unread,
                bottomInset = bottomInset,
                backdrop = backdrop,
                onMarkRead = { onMarkRead(story) },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .onSizeChanged { pillHeight = with(density) { it.height.toDp() } },
            )
        }
    }
}

@Composable
private fun StoryBody(
    story: Story,
    topPadding: Dp,
    bottomPadding: Dp,
    onOpenPost: (Long, Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val headline = remember(story.representative.publishedContent) { postHeadline(story.representative.publishedContent) }
    // Each picture once: copies other channels re-posted are folded by the digest pass.
    val pictures = story.pictures
    val viewer = LocalMediaViewer.current
    // A picture may come from a channel that forbids saving; the viewer then hides Save,
    // Share and Copy for the whole strip rather than guessing which post each copy came from.
    val picturesProtected = remember(story.posts) { story.posts.any { it.protectedContent } }
    val albumItems = remember(pictures) { pictures.map { AlbumItem.Photo(media = it) } }
    // The story's channel badges already carry each channel's photo; the source rows reuse them.
    val badges = remember(story.channels) { story.channels.associateBy { it.chatId } }
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(top = topPadding, bottom = bottomPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item(key = "headline") {
            Column(
                modifier = Modifier.readingWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(HortaySpacing.sm),
            ) {
                Text(
                    text = headline.displayTitle(),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ChannelFaces(channels = story.channels, ringColor = colors.background)
                    Spacer(Modifier.width(HortaySpacing.sm))
                    Text(
                        text = storyChannelCount(story.channels.size) + SEPARATOR +
                            stringResource(R.string.stories_time_span, storyClock(story.firstDate), storyClock(story.lastDate)),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
                StoryChips(story)
            }
        }
        if (pictures.isNotEmpty()) {
            item(key = "photos") {
                LazyRow(
                    modifier = Modifier.readingWidth().padding(vertical = 8.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(HortaySpacing.sm),
                ) {
                    itemsIndexed(pictures, key = { _, media -> media.fileId ?: media.remoteUrl ?: media.hashCode() }) { index, media ->
                        val anchor = rememberViewerSourceAnchor(media, STRIP_SHAPE)
                        TdMediaImage(
                            media = media,
                            contentDescription = stringResource(R.string.stories_photo_description),
                            showProgress = false,
                            modifier = Modifier
                                .size(width = STRIP_WIDTH, height = STRIP_HEIGHT)
                                .viewerSource(anchor)
                                .clip(STRIP_SHAPE)
                                .mediaFrame(STRIP_SHAPE)
                                .clickable(role = Role.Button) {
                                    viewer.open(albumItems, index, protectedContent = picturesProtected)
                                },
                        )
                    }
                }
            }
        }
        item(key = "timeline_label") {
            Text(
                text = stringResource(R.string.stories_chip_who_wrote),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
                modifier = Modifier
                    .readingWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)
                    .semantics { heading() },
            )
        }
        items(story.timeline, key = { "e_" + it.post.chatId + "_" + it.post.id }) { entry ->
            val open = remember(entry.post.chatId, entry.post.id, onOpenPost) {
                { onOpenPost(entry.post.chatId, entry.post.id) }
            }
            TimelineEntryRow(
                entry = entry,
                badge = badges[entry.post.chatId],
                onClick = open,
                modifier = Modifier.readingWidth(),
            )
        }
    }
}

@Composable
private fun TimelineEntryRow(
    entry: StoryTimelineEntry,
    badge: ChannelBadge?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val post = entry.post
    val name = post.channelContext?.name ?: post.senderName
    Row(
        modifier = modifier
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(ENTRY_SHAPE)
            .background(if (entry.newFact) colors.surfaceContainerHigh else colors.background)
            .clickable(onClickLabel = stringResource(R.string.stories_open_post), role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(HortaySpacing.md),
    ) {
        // Decorative: the channel's name is the next thing a screen reader hears.
        TdAvatar(
            name = name,
            thumb = badge?.thumb,
            fileId = badge?.fileId,
            remoteUrl = badge?.avatarUrl,
            size = ENTRY_AVATAR_SIZE,
            peerId = post.chatId,
            modifier = Modifier.clearAndSetSemantics {},
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(HortaySpacing.sm)) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    text = storyClock(post.date),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                )
                if (entry.newFact) EntryTag(stringResource(R.string.stories_chip_tag_new), colors.tertiaryContainer, colors.onTertiaryContainer)
            }
            Text(
                text = post.publishedContent.captionPlain.trim(),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurface,
                maxLines = ENTRY_LINES,
                overflow = TextOverflow.Ellipsis,
            )
            if (entry.repeats.isNotEmpty()) {
                val n = entry.repeats.size
                val m = entry.repeatReprints
                val repeats = pluralStringResource(R.plurals.stories_repeats, n, n)
                Text(
                    text = if (m > 0) repeats + SEPARATOR + pluralStringResource(R.plurals.stories_repeats_reprints, m, m) else repeats,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun EntryTag(text: String, container: androidx.compose.ui.graphics.Color, content: androidx.compose.ui.graphics.Color) {
    Surface(color = container, contentColor = content, shape = TAG_SHAPE) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/**
 * The story's one action in a floating frosted-glass pill: a full-width "Mark 7 posts as read"
 * (primary, filled) with a line under the label saying what it does to the feed ("They won't
 * show as new in your feed"). It carries the `clear` intensity — a plain capsule, no press
 * morph: the story stays the focus. The same family as
 * [dev.lyo.hortay.ui.timeline.ChannelJoinBar], the floating nav bar and the audio mini-player
 * ([rememberGlassStyle], the shared pill width / shadow / hairline constants in
 * `ui/theme/Glass.kt`, 16 / 10 dp margins). The earlier opaque full-width surface carrying a
 * caption above its buttons cut a quarter of a phone screen off the story and read as a
 * different app's bottom sheet; a caption at the end of the story sat half under the pill
 * mid-scroll and read as cut off — the explanation now lives inside the button.
 *
 * "Open in feed" was dropped (Dec 2026): it only opened the headline post in its channel,
 * which a tap on the first source row already does.
 *
 * All read: the button becomes a quiet status — a check and "All read" — instead of a
 * disabled button that looks tappable and does nothing. The swap is a quiet crossfade; the
 * pill keeps the tallest height it has shown ([keptHeight]), so the shorter status doesn't
 * shrink it and nothing under it moves. The status is a polite live region, so a screen reader
 * hears the change after the tap. A tap on the button gives the same `Confirm` haptic as the
 * feed's floating unread / new-posts button.
 *
 * Backdrop: [backdrop] is the story screen's OWN haze source (its list). The tab scaffolds'
 * [dev.lyo.hortay.ui.theme.LocalGlassBackdrop] wraps only the tab content, not Navigation 3
 * detail entries such as this screen, so blurring it would show nothing. With no backdrop the
 * pill falls back to an opaque container; on Android 11 and older Haze draws the tint alone
 * as a translucent scrim, which the glass tint alpha keeps readable in both themes.
 *
 * [bottomInset] is the detail screen's bottom content padding (system navigation bar, plus
 * the audio mini-player while it floats there); the pill sits above it with its own margin,
 * so the measured height of this composable is the pill's full footprint and the caller uses
 * it as the list's bottom padding — the last source row scrolls clear of the pill while the
 * story still passes visibly under the glass.
 *
 * Both lines wrap to two centred lines instead of clipping, which keeps them whole at font
 * scale 2.0 and in the longest locales (de / uk / ru); the button is at least 48 dp tall.
 */
@Composable
private fun StoryActionPill(
    unread: Int,
    bottomInset: Dp,
    backdrop: HazeState?,
    onMarkRead: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val fallback = colors.surfaceContainer
    val glass = rememberGlassStyle()
    // M3's ColorScheme has no shadow role; the platform shadow is black, softened by alpha.
    val shadowTint = Color.Black
    val hairline = colors.outlineVariant.copy(alpha = GLASS_HAIRLINE_ALPHA)
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    // Tallest content height shown so far: the shorter "All read" status keeps it.
    var keptHeight by remember { mutableStateOf(0.dp) }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = PILL_OUTER_GAP, bottom = bottomInset + PILL_OUTER_GAP)
            .wrapContentWidth(Alignment.CenterHorizontally)
            .widthIn(max = GlassPillMaxWidth)
            .fillMaxWidth()
            .shadow(
                elevation = GlassPillElevation,
                shape = PILL_SHAPE,
                clip = false,
                ambientColor = shadowTint.copy(alpha = GLASS_SHADOW_AMBIENT_ALPHA),
                spotColor = shadowTint.copy(alpha = GLASS_SHADOW_SPOT_ALPHA),
            )
            .clip(PILL_SHAPE)
            .then(
                if (backdrop != null) Modifier.hazeBlur(input = HazeInput.Sources(backdrop), style = glass)
                else Modifier.background(fallback),
            )
            .border(width = 0.5.dp, color = hairline, shape = PILL_SHAPE)
            // Equal inset on every side keeps the capsule button concentric with the pill.
            .padding(PILL_INSET),
    ) {
        AnimatedContent(
            targetState = unread,
            contentKey = { it > 0 },
            transitionSpec = {
                fadeIn(HortayMotion.quietEffects()) togetherWith fadeOut(HortayMotion.quietEffects()) using
                    SizeTransform(clip = false) { _, _ -> HortayMotion.quietSpatial() }
            },
            contentAlignment = Alignment.Center,
            label = "storyMarkRead",
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = keptHeight)
                .onSizeChanged { size ->
                    val h = with(density) { size.height.toDp() }
                    if (h > keptHeight) keptHeight = h
                },
        ) { count ->
            if (count > 0) {
                Button(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                        onMarkRead()
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        PillLabel(pluralStringResource(R.plurals.stories_mark_posts_read, count, count))
                        Text(
                            text = stringResource(R.string.stories_mark_read_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = LocalContentColor.current.copy(alpha = PILL_HINT_ALPHA),
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(horizontal = HortaySpacing.sm)
                        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Symbol(name = "check_circle", tint = colors.primary, size = 20.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.stories_all_read),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun PillLabel(text: String) {
    Text(
        text = text,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

private val PILL_SHAPE = RoundedCornerShape(percent = 50)

/** Margin above and below the pill (below: on top of the bottom inset). */
private val PILL_OUTER_GAP = 10.dp

/** Gap between the pill's edge and its button. */
private val PILL_INSET = 6.dp

/** The explanation line under the button's label: the label's colour, a step quieter. */
private const val PILL_HINT_ALPHA = 0.8f

private const val ENTRY_LINES = 3
private val STRIP_WIDTH = 160.dp
private val STRIP_HEIGHT = 112.dp
private val STRIP_SHAPE = RoundedCornerShape(12.dp)
private val ENTRY_SHAPE = RoundedCornerShape(16.dp)
private val TAG_SHAPE = RoundedCornerShape(6.dp)

/** Channel photo at the start of a source row. */
private val ENTRY_AVATAR_SIZE = 36.dp
