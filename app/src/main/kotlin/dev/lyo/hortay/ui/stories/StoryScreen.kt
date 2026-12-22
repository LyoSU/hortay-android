package dev.lyo.hortay.ui.stories

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lyo.hortay.R
import dev.lyo.hortay.data.AlbumItem
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.TdMedia
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.isUnplayableVideo
import dev.lyo.hortay.data.isUnreadAt
import dev.lyo.hortay.data.stories.StoriesDigest
import dev.lyo.hortay.data.stories.Story
import dev.lyo.hortay.data.stories.storyChannelBadge
import dev.lyo.hortay.data.stories.storyPicturesOf
import dev.lyo.hortay.ui.components.HortayTopBar
import dev.lyo.hortay.ui.components.HortayTopBarSize
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.media.LocalMediaViewer
import dev.lyo.hortay.ui.media.TdAvatar
import dev.lyo.hortay.ui.media.TdMediaImage
import dev.lyo.hortay.ui.media.rememberViewerSourceAnchor
import dev.lyo.hortay.ui.media.viewerSource
import dev.lyo.hortay.ui.theme.HortayMotion
import dev.lyo.hortay.ui.theme.HortaySpacing
import dev.lyo.hortay.ui.theme.rememberPeerNameColor
import dev.lyo.hortay.ui.theme.mediaFrame
import dev.lyo.hortay.ui.timeline.ChannelBadge
import dev.lyo.hortay.ui.timeline.LocalReadCursors
import dev.lyo.hortay.ui.timeline.PostCard
import dev.lyo.hortay.ui.timeline.PostInteractions
import dev.lyo.hortay.ui.timeline.ProvideStandalonePostCard
import dev.lyo.hortay.ui.timeline.feedKey
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList

/**
 * One story of the digest, read top to bottom without opening a post:
 *
 *  1. The top bar names the screen ("Story"), the story's size and start ("3 channels, since
 *     18:09") and carries the one action — mark the whole story read ([onMarkRead]; the caller
 *     runs `StoriesRepository.markRead` in the session scope).
 *  2. The lead post ([Story.representative], the one that sums the story up best) as a real
 *     [PostCard], text in full, media full width, reactions and counts as the feed draws them.
 *     There is no separate headline above it: the old screen's title was this post's first
 *     line, printed twice.
 *  3. The other channels' posts that brought something — the first report, a post with a new
 *     figure, the quoted source, a post saying something the earlier ones didn't — follow the
 *     lead post the way comments follow a post on the comments screen, with no heading: avatar,
 *     name in the channel's colour, time, and that post's NEW sentences in full
 *     ([storyAddedText]), not a snippet cut where the new detail began.
 *  4. Every post that only repeated or reprinted folds into one row ("3 more channels wrote
 *     the same"), styled like the comments screen's "Show N more replies", that expands in
 *     place. A strip of pictures the lead post doesn't carry follows, if any.
 *  5. At the end, a quiet "Mark story as read" with what it does ("2 unread posts will no
 *     longer show as new in your feed"); "All read" in its place once nothing is unread.
 *
 * A former floating glass pill with the mark-read action covered the last post and counted
 * posts in a sentence that read as unclear; the top-bar action and the end-of-list button
 * replace it. The screen is `quiet`: no expressive element, no accent strips.
 *
 * Tapping the lead card or any row below it opens that post ([onOpenPost]).
 * [postInteractions], when the caller passes the feed's, gives the lead card the feed's
 * reactions, long-press menu and comments; without it the card opens the post, its media and
 * its channel only. The screen sends no request of its own: everything comes from the digest
 * and the read cursors, and reading the lead post here marks nothing read by itself.
 *
 * Reads the live [digest]; a story that drops out of it (the pool moved on, logout) keeps
 * showing its last state, and a story never seen shows a short "no longer here" note.
 * [contentPadding]'s bottom (navigation bar, audio mini-player) pads the end of the list.
 */
@Composable
fun StoryScreen(
    storyId: String,
    digest: StoriesDigest?,
    onBack: () -> Unit,
    onOpenPost: (chatId: Long, messageId: Long) -> Unit,
    onMarkRead: (Story) -> Unit,
    contentPadding: PaddingValues = PaddingValues(),
    postInteractions: PostInteractions? = null,
) {
    var lastKnown by remember(storyId) { mutableStateOf<Story?>(null) }
    val live = digest?.story(storyId)
    SideEffect { if (live != null) lastKnown = live }
    val story = live ?: lastKnown

    val cursors = LocalReadCursors.current
    val unread = story?.unreadCount { cursors[it] } ?: 0
    // The cursors catch up a moment after the tap; the screen says "All read" at once. A post
    // joining the story later brings the action back.
    var markedRead by remember(storyId, story?.posts?.size) { mutableStateOf(false) }
    val allRead = unread == 0 || markedRead
    val haptics = LocalHapticFeedback.current
    val markRead: () -> Unit = {
        if (story != null && !allRead) {
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            markedRead = true
            onMarkRead(story)
        }
    }

    Scaffold(
        topBar = {
            HortayTopBar(
                title = stringResource(R.string.storyscreen_title),
                subtitle = story?.let {
                    pluralStringResource(R.plurals.storyscreen_subtitle, it.channels.size, it.channels.size, storyClock(it.firstDate))
                },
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
                actions = {
                    if (story != null) {
                        IconButton(onClick = markRead, enabled = !allRead) {
                            Icon(
                                painter = painterResource(R.drawable.ic_story_done_all),
                                contentDescription = stringResource(R.string.storyscreen_mark_all_read_action),
                                tint = LocalContentColor.current,
                            )
                        }
                    }
                },
            )
        },
        // The list pads its own end by [contentPadding]; the scaffold only reports the top bar.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        if (story == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(R.string.storyscreen_gone),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(32.dp),
                )
            }
            return@Scaffold
        }
        StoryBody(
            story = story,
            topPadding = padding.calculateTopPadding(),
            bottomPadding = contentPadding.calculateBottomPadding() + HortaySpacing.xl,
            unread = unread,
            allRead = allRead,
            onOpenPost = onOpenPost,
            onMarkRead = markRead,
            postInteractions = postInteractions,
            modifier = Modifier
                .fillMaxSize()
                // Landscape cutouts / side navigation bars: the story never runs under them.
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        )
    }
}

/** One post below the lead: the post, the text it shows, whether it came first. */
@Immutable
internal data class StoryAddedItem(val post: TimelinePost, val text: String?, val first: Boolean)

/** What the story screen lays out below the lead post. */
@Immutable
internal data class StoryScreenLayout(
    val lead: TimelinePost,
    val added: ImmutableList<StoryAddedItem>,
    val repeats: ImmutableList<TimelinePost>,
    val morePictures: ImmutableList<TdMedia>,
)

/**
 * Splits [story] for the screen. Every timeline source other than the lead post gets a row
 * when it was the first report, brought a new figure, is the quoted source, or has sentences
 * the lead and the earlier posts didn't say ([storyNovelSentences]); otherwise it folds with
 * the engine's repeats. The lead post never appears twice. Pictures the lead card already
 * draws are left out of the extra strip.
 */
internal fun storyScreenLayout(story: Story): StoryScreenLayout {
    val lead = story.representative
    fun isLead(p: TimelinePost) = p.chatId == lead.chatId && p.id == lead.id
    val leadText = lead.publishedContent.captionPlain
    val quoteKey = story.quote?.key
    val added = ArrayList<StoryAddedItem>()
    val repeats = ArrayList<TimelinePost>()
    for (entry in story.timeline) {
        val p = entry.post
        if (!isLead(p)) {
            val text = p.publishedContent.captionPlain
            val earlier = buildList {
                add(leadText)
                story.posts.forEach { o -> if (o.date < p.date && !isLead(o)) add(o.publishedContent.captionPlain) }
            }
            val novel = storyNovelSentences(text, earlier)
            val brings = entry.first || entry.newFact || (quoteKey != null && p.feedKey() == quoteKey) || novel.isNotEmpty()
            if (brings) {
                // What the post brought is judged on its real words; what is drawn has no spoiler
                // cover, so it comes from the masked text.
                val shown = storyAddedText(p.publishedContent.captionMasked, earlier)
                added += StoryAddedItem(p, shown, entry.first)
            } else {
                repeats += p
            }
        }
        entry.repeats.forEach { r -> if (!isLead(r)) repeats += r }
    }
    val leadPictures = storyPicturesOf(lead).toSet()
    return StoryScreenLayout(
        lead = lead,
        added = added.toImmutableList(),
        repeats = repeats.distinctBy { it.chatId to it.id }.sortedBy { it.date }.toImmutableList(),
        morePictures = story.pictures.filterNot { it in leadPictures }.toImmutableList(),
    )
}

@Composable
private fun StoryBody(
    story: Story,
    topPadding: Dp,
    bottomPadding: Dp,
    unread: Int,
    allRead: Boolean,
    onOpenPost: (Long, Long) -> Unit,
    onMarkRead: () -> Unit,
    postInteractions: PostInteractions?,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val layout = remember(story) { storyScreenLayout(story) }
    val cursors = LocalReadCursors.current
    val viewer = LocalMediaViewer.current
    val openPost by rememberUpdatedState(onOpenPost)
    val fallbackInteractions = remember(viewer) {
        PostInteractions(
            onPostClick = { p -> openPost(p.chatId, p.id) },
            onChannelClick = { p -> openPost(p.chatId, p.id) },
            onMediaClick = { p, index ->
                // Same guard as the feed: an unplayable video (guest "Media is too big") opens
                // the post instead of a viewer that would spin on an empty source.
                val items = (p.content as? PostContent.PhotoAlbum)?.items.orEmpty()
                if (items.getOrNull(index)?.isUnplayableVideo == true) {
                    openPost(p.chatId, p.id)
                } else {
                    viewer.openFor(p.content, index, protectedContent = p.protectedContent)
                }
            },
        )
    }
    val interactions = postInteractions ?: fallbackInteractions
    // The story's channel badges already carry each channel's photo; the rows reuse them.
    val badges = remember(story.channels) { story.channels.associateBy { it.chatId } }
    var repeatsOpen by remember(story.id) { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(top = topPadding, bottom = bottomPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (story.posts.size > 1) {
            item(key = "lead_caption", contentType = "label") {
                Text(
                    text = stringResource(R.string.storyscreen_lead_caption),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier
                        .readingColumn()
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp),
                )
            }
        }
        item(key = "lead", contentType = "lead") {
            Box(Modifier.readingColumn()) {
                ProvideStandalonePostCard {
                    PostCard(
                        post = layout.lead,
                        interactions = interactions,
                        clickable = true,
                        actionsEnabled = postInteractions != null,
                        expanded = true,
                    )
                }
            }
        }
        if (layout.added.isNotEmpty()) {
            // The other channels' posts follow the lead post the way comments follow a post:
            // no heading, one flat row each.
            itemsIndexed(
                layout.added,
                key = { _, item -> "a_" + item.post.chatId + "_" + item.post.id },
                contentType = { _, _ -> "added" },
            ) { index, item ->
                val post = item.post
                val open = remember(post.chatId, post.id) { { openPost(post.chatId, post.id) } }
                StoryThreadRow(
                    post = post,
                    badge = badges[post.chatId],
                    text = item.text,
                    first = item.first,
                    unread = post.isUnreadAt(cursors[post.chatId]),
                    avatarSize = THREAD_AVATAR_SIZE,
                    textMaxLines = Int.MAX_VALUE,
                    onOpen = open,
                    modifier = Modifier
                        .readingColumn()
                        .padding(top = if (index == 0) HortaySpacing.xs else 0.dp),
                )
            }
        }
        if (layout.repeats.isNotEmpty()) {
            item(key = "repeats", contentType = "repeats") {
                RepeatsGroup(
                    posts = layout.repeats,
                    badges = badges,
                    expanded = repeatsOpen,
                    onToggle = { repeatsOpen = !repeatsOpen },
                    onOpenPost = { p -> openPost(p.chatId, p.id) },
                    isUnread = { p -> p.isUnreadAt(cursors[p.chatId]) },
                    modifier = Modifier.readingColumn(),
                )
            }
        }
        if (layout.morePictures.isNotEmpty()) {
            item(key = "more_photos", contentType = "photos") {
                MorePhotos(
                    pictures = layout.morePictures,
                    protected = story.posts.any { it.protectedContent },
                    modifier = Modifier.readingColumn(),
                )
            }
        }
        item(key = "mark_read", contentType = "footer") {
            MarkReadFooter(
                unread = unread,
                allRead = allRead,
                onMarkRead = onMarkRead,
                modifier = Modifier.readingColumn().padding(top = HortaySpacing.xl),
            )
        }
    }
}

@Composable
private fun SectionHeading(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp, lineHeight = 20.sp),
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier
            .padding(start = 16.dp, end = 16.dp, top = HortaySpacing.xl, bottom = HortaySpacing.sm)
            .semantics { heading() },
    )
}

/** "More photos from other channels": pictures of the story the lead card doesn't draw. */
@Composable
private fun MorePhotos(pictures: ImmutableList<TdMedia>, protected: Boolean, modifier: Modifier = Modifier) {
    val viewer = LocalMediaViewer.current
    val albumItems = remember(pictures) { pictures.map { AlbumItem.Photo(media = it) } }
    Column(modifier) {
        SectionHeading(stringResource(R.string.storyscreen_more_photos))
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(HortaySpacing.sm),
        ) {
            itemsIndexed(pictures, key = { i, media -> media.fileId?.let { "f$it" } ?: media.remoteUrl ?: "i$i" }) { index, media ->
                val anchor = rememberViewerSourceAnchor(media, STRIP_SHAPE)
                TdMediaImage(
                    media = media,
                    contentDescription = stringResource(R.string.storyscreen_photo),
                    showProgress = false,
                    modifier = Modifier
                        .size(width = STRIP_WIDTH, height = STRIP_HEIGHT)
                        .viewerSource(anchor)
                        .clip(STRIP_SHAPE)
                        .mediaFrame(STRIP_SHAPE)
                        // A picture may come from a channel that forbids saving: the viewer then
                        // hides Save, Share and Copy for the whole strip.
                        .clickable(role = Role.Button) { viewer.open(albumItems, index, protectedContent = protected) },
                )
            }
        }
    }
}

/**
 * One post of the story under the lead post, drawn like a comment under its post (the
 * comments screen's flat row): the channel's avatar on the start, its name in the channel's
 * Telegram colour with the time and — when unread — a dot, "Reported first" for the first
 * report, then [text] (the post's new sentences, or its first one). The whole row opens the
 * post.
 */
@Composable
private fun StoryThreadRow(
    post: TimelinePost,
    badge: ChannelBadge?,
    text: String?,
    first: Boolean,
    unread: Boolean,
    avatarSize: Dp,
    textMaxLines: Int,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val name = post.channelContext?.name ?: post.senderName
    // The post's own colour belongs to the name its header shows; a personal-author post's
    // colour is the author's, not the channel named here, so that one stays neutral.
    val peerColor = post.nameColor.takeIf { post.channelContext == null }
    val nameColor = rememberPeerNameColor(peerColor).takeOrElse { colors.onSurface }
    val unreadLabel = stringResource(R.string.storyscreen_unread)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.storyscreen_open_post), onClick = onOpen)
            .padding(horizontal = THREAD_ROW_HORIZONTAL, vertical = THREAD_ROW_VERTICAL),
    ) {
        // Decorative: the channel's name is the next thing a screen reader hears.
        TdAvatar(
            name = name,
            thumb = badge?.thumb,
            fileId = badge?.fileId,
            remoteUrl = badge?.avatarUrl,
            size = avatarSize,
            textStyle = if (avatarSize >= THREAD_AVATAR_SIZE) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelLarge,
            nameColor = peerColor,
            peerId = post.chatId,
            modifier = Modifier.clearAndSetSemantics {},
        )
        Spacer(Modifier.width(HortaySpacing.md))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = nameColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(HortaySpacing.sm))
                Text(
                    text = storyClock(post.date),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
                if (unread) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier
                            .size(UNREAD_DOT_SIZE)
                            .clip(CircleShape)
                            .background(colors.primary)
                            .semantics { contentDescription = unreadLabel },
                    )
                }
            }
            if (first) {
                Text(
                    text = stringResource(R.string.storyscreen_first_report),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(top = HortaySpacing.xxs),
                )
            }
            text?.let {
                Spacer(Modifier.height(HortaySpacing.xs))
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 22.sp),
                    color = colors.onSurface,
                    maxLines = textMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * The posts that only repeated or reprinted, folded into one row styled like the comments
 * screen's "Show N more replies": a few small overlapping faces, "3 more channels wrote the
 * same" and a chevron. It opens in place to one thread row per post (tap → the post).
 */
@Composable
private fun RepeatsGroup(
    posts: ImmutableList<TimelinePost>,
    badges: Map<Long, ChannelBadge>,
    expanded: Boolean,
    onToggle: () -> Unit,
    onOpenPost: (TimelinePost) -> Unit,
    isUnread: (TimelinePost) -> Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val faces = remember(posts, badges) {
        posts.distinctBy { it.chatId }.map { badges[it.chatId] ?: storyChannelBadge(it) }.toImmutableList()
    }
    val chevron by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = HortayMotion.quietSpatial(),
        label = "storyRepeatsChevron",
    )
    val ring = colors.background
    Column(modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(
                    role = Role.Button,
                    onClickLabel = stringResource(if (expanded) R.string.storyscreen_repeats_hide else R.string.storyscreen_repeats_show),
                    onClick = onToggle,
                )
                .padding(horizontal = THREAD_ROW_HORIZONTAL),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Decorative: the label already says what the row does.
            Row(
                horizontalArrangement = Arrangement.spacedBy(-REPEAT_FACE_OVERLAP),
                modifier = Modifier.clearAndSetSemantics {},
            ) {
                faces.take(REPEAT_FACES).forEach { face ->
                    TdAvatar(
                        name = face.title,
                        thumb = face.thumb,
                        fileId = face.fileId,
                        remoteUrl = face.avatarUrl,
                        size = REPEAT_FACE_SIZE,
                        textStyle = MaterialTheme.typography.labelSmall,
                        peerId = face.chatId,
                        modifier = Modifier.border(1.5.dp, ring, CircleShape),
                    )
                }
            }
            Spacer(Modifier.width(HortaySpacing.sm))
            Text(
                text = pluralStringResource(R.plurals.storyscreen_repeats, faces.size, faces.size),
                style = MaterialTheme.typography.labelLarge,
                color = colors.onSurfaceVariant,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(vertical = HortaySpacing.xs),
            )
            Spacer(Modifier.width(HortaySpacing.xs))
            Symbol(
                name = "keyboard_arrow_down",
                tint = colors.onSurfaceVariant,
                size = 18.dp,
                modifier = Modifier.graphicsLayer { rotationZ = chevron },
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(HortayMotion.quietSpatial()) + fadeIn(HortayMotion.quietEffects()),
            exit = shrinkVertically(HortayMotion.quietSpatial()) + fadeOut(HortayMotion.quietEffects()),
        ) {
            Column {
                posts.forEach { post ->
                    val excerpt = remember(post.publishedContent) { storyFirstSentence(post.publishedContent.captionMasked) }
                    StoryThreadRow(
                        post = post,
                        badge = badges[post.chatId],
                        text = excerpt,
                        first = false,
                        unread = isUnread(post),
                        avatarSize = REPEAT_AVATAR_SIZE,
                        textMaxLines = REPEAT_TEXT_MAX_LINES,
                        onOpen = { onOpenPost(post) },
                    )
                }
            }
        }
    }
}

/**
 * End of the story: a quiet outlined "Mark story as read" with what it does under it, or —
 * once nothing is unread — "All read" with a check, a polite live region so a screen reader
 * hears the change after the tap. A quiet crossfade between the two.
 */
@Composable
private fun MarkReadFooter(unread: Int, allRead: Boolean, onMarkRead: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    AnimatedContent(
        targetState = allRead,
        transitionSpec = { fadeIn(HortayMotion.quietEffects()) togetherWith fadeOut(HortayMotion.quietEffects()) },
        contentAlignment = Alignment.Center,
        label = "storyMarkRead",
        modifier = modifier.padding(horizontal = 16.dp),
    ) { done ->
        if (!done) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(HortaySpacing.sm),
            ) {
                OutlinedButton(onClick = onMarkRead, modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 200.dp)) {
                    Text(stringResource(R.string.storyscreen_mark_read), textAlign = TextAlign.Center)
                }
                Text(
                    text = pluralStringResource(R.plurals.storyscreen_mark_read_hint, unread, unread),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Symbol(name = "check_circle", tint = colors.primary, size = 20.dp)
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.storyscreen_all_read),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** The story's comfortable reading column on tablets and wide windows. */
private fun Modifier.readingColumn(): Modifier = this.widthIn(max = READING_COLUMN_WIDTH).fillMaxWidth()

private val READING_COLUMN_WIDTH = 640.dp
/** The comments screen's row geometry: 16 dp sides, 10 dp above and below, a 36 dp avatar. */
private val THREAD_ROW_HORIZONTAL = 16.dp
private val THREAD_ROW_VERTICAL = 10.dp
private val THREAD_AVATAR_SIZE = 36.dp
/** A folded repeat reads like a reply: the comments screen's 28 dp reply avatar. */
private val REPEAT_AVATAR_SIZE = 28.dp
private const val REPEAT_TEXT_MAX_LINES = 2
/** Faces on the folded row, as on "Show N more replies". */
private const val REPEAT_FACES = 3
private val REPEAT_FACE_SIZE = 20.dp
private val REPEAT_FACE_OVERLAP = 6.dp
private val UNREAD_DOT_SIZE = 8.dp
private val STRIP_WIDTH = 160.dp
private val STRIP_HEIGHT = 112.dp
private val STRIP_SHAPE = RoundedCornerShape(12.dp)
