package dev.lyo.hortay.ui.timeline

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.animateBounds
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import dev.lyo.hortay.ui.components.AnchoredContextMenu
import dev.lyo.hortay.ui.components.ContextMenuAnchor
import dev.lyo.hortay.ui.components.ContextMenuCapsule
import dev.lyo.hortay.ui.components.ContextMenuCard
import dev.lyo.hortay.ui.components.ContextMenuDivider
import dev.lyo.hortay.ui.components.ContextMenuItem
import dev.lyo.hortay.ui.components.ContextMenuTile
import dev.lyo.hortay.ui.components.ContextMenuTiles
import dev.lyo.hortay.ui.components.contextMenuAnchor
import dev.lyo.hortay.ui.components.rememberExpandedSheetState
import dev.lyo.hortay.ui.text.LocalQuoteHighlight
import dev.lyo.hortay.ui.text.QuoteHighlights
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.MultiContentMeasurePolicy
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.data.ChannelAvatarRef
import dev.lyo.hortay.data.ChannelContext
import dev.lyo.hortay.data.ForwardOrigin
import dev.lyo.hortay.data.PeerNameColor
import dev.lyo.hortay.data.ReactionItem
import dev.lyo.hortay.data.ReactionKind
import dev.lyo.hortay.data.showsSenderFaces
import dev.lyo.hortay.data.ReplyMediaKind
import dev.lyo.hortay.data.ReplyPreview
import dev.lyo.hortay.data.SenderVerification
import dev.lyo.hortay.data.ReplierAvatar
import dev.lyo.hortay.data.TimelinePost
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import dev.lyo.hortay.data.isUnreadAt
import dev.lyo.hortay.data.stableKey
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.media.CustomEmojiInlineView
import dev.lyo.hortay.ui.media.LocalMediaPassive
import dev.lyo.hortay.ui.media.TdAvatar
import dev.lyo.hortay.ui.media.TdMediaImage
import dev.lyo.hortay.ui.rich.LocalRichBleedInset
import dev.lyo.hortay.ui.rich.RichBleedInset
import dev.lyo.hortay.ui.text.LocalHashtagTap
import dev.lyo.hortay.ui.text.parseHashtagWithScope
import androidx.compose.runtime.CompositionLocalProvider
import dev.lyo.hortay.ui.archive.components.DeletedBadge
import dev.lyo.hortay.ui.archive.components.EditedChip
import dev.lyo.hortay.ui.theme.HortayAlpha
import dev.lyo.hortay.ui.theme.HortayExpressive
import dev.lyo.hortay.ui.theme.HortayMotion
import dev.lyo.hortay.ui.theme.HortaySpacing
import dev.lyo.hortay.ui.theme.InlineChipCorner
import dev.lyo.hortay.ui.theme.LocalHortayStatusColors
import dev.lyo.hortay.ui.theme.MorphShape
import dev.lyo.hortay.ui.theme.asComposeShape
import dev.lyo.hortay.ui.theme.mediaFrame
import dev.lyo.hortay.ui.theme.rememberPeerNameColor
import dev.lyo.hortay.ui.theme.LocalPostAccent
import dev.lyo.hortay.ui.theme.PeerAccent
import dev.lyo.hortay.ui.theme.rememberPeerAccent
import dev.lyo.hortay.ui.theme.ProvideReadingTypography
import dev.lyo.hortay.ui.theme.tabularFigures
import dev.lyo.hortay.ui.util.rememberReducedMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Stable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import dev.lyo.hortay.data.AlbumItem
import dev.lyo.hortay.ui.components.ACCENT_LINE_WIDTH
import dev.lyo.hortay.ui.components.AccentFrame
import dev.lyo.hortay.ui.components.AccentFrameDefaults
import dev.lyo.hortay.ui.components.rememberFrameAccent
import dev.lyo.hortay.ui.components.overhangVertical
import kotlinx.coroutines.coroutineScope

// Card body chrome — the header Row's horizontal padding, the avatar diameter, and the gap between
// avatar and the body column. Named so the reading-mode bleed inset (declared at the PostBody call)
// derives from the SAME values the header lays out with, instead of a copy that silently drifts.
private val CARD_H_PADDING = 16.dp
// 36 dp, not 40: with name and time on one line the header is a single text line tall, and a
// 40 dp avatar towered over it. 36 dp still carries a recognisable channel photo.
private val AVATAR_SIZE = 36.dp
private val AVATAR_GAP = HortaySpacing.md

// Vertical padding of the card body. 16 dp (was 14): with the hairline now spanning the full
// width, a little more air above and below each post keeps the stack from reading as a table.
private val CARD_V_PADDING = HortaySpacing.lg

/**
 * The card geometry [SkeletonFeed] lays its placeholder rows out with, so the swap from skeleton
 * to the loaded card never jumps. An object rather than `internal` top-level values: other files
 * of this package keep private constants with the same short names.
 */
internal object PostCardGeometry {
    val HorizontalPadding: Dp get() = CARD_H_PADDING
    val VerticalPadding: Dp get() = CARD_V_PADDING
    val AvatarSize: Dp get() = AVATAR_SIZE
    val AvatarGap: Dp get() = AVATAR_GAP
}

// Reply-thread connector ([PostChain]): a thin quiet stroke that lives only in the vertical
// padding of the two cards it links, so it never crosses content, stopping short of the
// lower card's header by [CONNECTOR_INSET].
private val CONNECTOR_WIDTH = 2.dp
private val CONNECTOR_INSET = HortaySpacing.xs

/**
 * Draws the [PostChain] connector of one card: up from its top edge when it [joinsAbove]
 * the row above, down to its bottom edge when the row below joins it. The two halves meet
 * across the boundary between the cards. [x] is measured from the start edge (RTL-aware).
 */
private fun DrawScope.drawThreadConnector(
    chain: PostChain,
    x: Dp,
    color: Color,
) {
    val stroke = CONNECTOR_WIDTH.toPx()
    val reach = (CARD_V_PADDING - CONNECTOR_INSET).toPx()
    val xPx = if (layoutDirection == LayoutDirection.Rtl) size.width - x.toPx() else x.toPx()
    if (chain.joinsAbove) {
        drawLine(color, Offset(xPx, 0f), Offset(xPx, reach), strokeWidth = stroke, cap = StrokeCap.Round)
    }
    if (chain.joinsBelow) {
        drawLine(color, Offset(xPx, size.height - reach), Offset(xPx, size.height), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

/**
 * How an archived deleted post (a tombstone) differs from a live one: the whole card loses its
 * colour — photos, avatars, link and accent tints all turn grey — while every tone keeps its
 * lightness, so the text stays exactly as readable as on a live post. The "Deleted" badge in
 * the header carries the state in words.
 *
 * It used to dim the whole card to [HortayAlpha.FAINT] (55 %), which pushed the body text to
 * ≈ 3.8:1 and the already-quiet timestamp to ≈ 2.2:1 — on content the archive exists to let
 * people read. Desaturation still needs ONE offscreen layer (the colour filter applies to the
 * composited card), the same single layer the alpha used to cost; callers install it only for
 * a deleted post, so a live card stays layer-free.
 */
private fun Modifier.tombstoneLook(): Modifier = drawWithCache {
    val paint = Paint().apply { colorFilter = TombstoneColorFilter }
    onDrawWithContent {
        drawIntoCanvas { canvas ->
            canvas.saveLayer(Rect(Offset.Zero, size), paint)
            drawContent()
            canvas.restore()
        }
    }
}

private val TombstoneColorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PostCard(
    post: TimelinePost,
    interactions: PostInteractions = PostInteractions.Noop,
    clickable: Boolean = true,
    /**
     * Whether long-press opens the action sheet (reactions / share / open). Defaults to
     * [clickable] so feed + channel cards are unchanged, but the comments anchor passes
     * `actionsEnabled = true` while `clickable = false`: tapping it would just re-open the
     * screen you're already on, yet the user still needs the reaction picker + share/open.
     */
    actionsEnabled: Boolean = clickable,
    expanded: Boolean = false,
    onTapRevisions: (TimelinePost) -> Unit = {},
    /** What this merged-feed row stands for (forwards / a folded series); see [clusterFeed]. */
    annotation: FeedAnnotation? = null,
    onExpandSeries: () -> Unit = {},
    /**
     * Opens the posts behind this row's "Also covered by" line ([FeedAnnotation.coveredBy]).
     * Null on surfaces without that sheet; the line is then not tappable.
     */
    onOpenCoverage: (() -> Unit)? = null,
    /**
     * Whether a personal-author post names its host channel ("in <Channel>" + avatar badge).
     * The channel screen passes `false`: every post there has the same host, already named
     * in the screen's own header. For the same reason a post the channel published under its
     * own name gets the quiet one-line header there (time and marks, then "⋯") instead of
     * repeating the channel's avatar and name on every card — see [isQuietChannelHeader].
     */
    showHostChannel: Boolean = true,
    /**
     * How this row joins the reply thread of the rows drawn above and below it ([PostChain],
     * set by [withPostChains]): a row that joins the one above drops its reply quote, and a
     * thin connector links the two cards across the gap between them.
     */
    chain: PostChain = PostChain.None,
) {
    var sheetOpen by remember { mutableStateOf(false) }
    // The menu's "Share screenshot" outlives the menu (it closes first, then the image is
    // drawn and encoded off the main thread), so it runs in the card's scope.
    val screenshotScope = rememberCoroutineScope()
    val hostChannel = post.channelContext.takeIf { showHostChannel }
    val menuAnchor = remember { ContextMenuAnchor() }
    // Picker → chip hand-off for the choose animation: the sheet dismisses as it toggles,
    // so the chip in this card's action row plays it (see [ReactionEffectRequest]).
    val reactionEffect = rememberReactionEffectRequest()
    // Hosted at the card level (not inside the action sheet) so it survives the
    // action sheet dismissing when the user taps "Select text".
    var selectTextOpen by remember { mutableStateOf(false) }
    var summaryOpen by remember { mutableStateOf(false) }
    val summarizer = LocalPostSummarizer.current

    // Hand each section ONLY the primitive fields it actually paints. When TDLib emits
    // an UpdateMessageInteractionInfo and the post's `views` change, Compose passes a
    // new TimelinePost instance into PostCard — but the per-section args (avatar fields,
    // header fields, body content reference) remain identical, so Compose's skipping
    // logic prunes their recompositions. Without this split every interaction-info hit
    // re-runs the whole card.
    //
    // The same goes for the sections' callbacks: a lambda that captured `post` was a new
    // instance on every tick and kept its section from skipping. They read [latestPost]
    // instead and are remembered on stable identity (the per-row `interactions`), so they
    // stay the same instance across interaction-info updates and still act on the newest post.
    val latestPost by rememberUpdatedState(post)
    val latestOnTapRevisions by rememberUpdatedState(onTapRevisions)
    val tapRevisions = remember { { latestOnTapRevisions(latestPost) } }

    // Highlight tint when this card is the deep-link / quote-tap scroll target. Fades
    // from primaryContainer to transparent so the user can spot the just-landed post
    // after the auto-scroll, then the card returns to its normal background. Rides
    // M3 Expressive's [MotionScheme.fastEffectsSpec] — the same spring the navbar /
    // tab-swap / button-press chains use, so the highlight pop reads as part of the
    // app's motion vocabulary rather than a one-off tween.
    val isHighlighted = dev.lyo.hortay.ui.media.LocalIsHighlightedItem.current
    // Read only in the draw lambda below, so the fade repaints the card without recomposing
    // it on every frame.
    val highlightAlpha by animateFloatAsState(
        targetValue = if (isHighlighted) 0.35f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "post-highlight",
    )
    val highlightBase = MaterialTheme.colorScheme.primaryContainer

    // Unread accent strip on the left edge. A 3 dp vertical bar in
    // [MaterialTheme.colorScheme.primary] painted via [Modifier.drawBehind] (no
    // extra layout pass) when the post's message id sits above the chat's read
    // cursor. Mirrors Reeder / Gmail's pattern — a glance-level "this is new" cue
    // that takes zero horizontal space. Hidden on expanded surfaces
    // (CommentsScreen anchor — you're reading it now) and on discussion-thread
    // replies (their per-thread read state isn't tracked through this cursor).
    //
    // Animation rides the quiet motion tier ([HortayMotion]): the strip is feed-body chrome
    // repeated on every unread card, so a dwell-driven ack ([ChatPresence.viewMessages]
    // flipping it from full alpha to zero) settles without the expressive overshoot.
    // Per-key cursor read: the holder's `get` registers a Compose snapshot
    // dependency on this post's chatId only, so an UpdateChatReadInbox for
    // a different chat does not invalidate this card.
    val cursorHolder = LocalReadCursors.current
    // A tombstone is terminal, not "yet to be read" — never paint the unread strip on it.
    // A merged-feed row that folds other posts ([annotation], see [clusterFeed]) stays
    // unread while any of them is: a hidden forward copy, or a folded series member the
    // reader has not opened yet. Same per-key reads, one per chat the row stands for.
    val isUnread = !expanded && !post.isDeleted && post.parentId == null && (
        if (annotation == null) post.isUnreadAt(cursorHolder[post.chatId])
        else rowHasUnread(post, annotation) { cursorHolder[it] }
        )
    // Twin animations on the strip transition: alpha fade (effects spec) for the
    // colour disappearing, and a spatial-spring shrink that compresses the strip
    // toward its vertical centre (quiet tier: no overshoot past full height). Together they read as "the read marker just
    // collapsed and vanished" instead of a passive fade-out — informative
    // feedback for the dwell-ack the user might otherwise miss.
    val unreadAlpha by animateFloatAsState(
        targetValue = if (isUnread) 1f else 0f,
        animationSpec = HortayMotion.quietEffects(),
        label = "post-unread-strip-alpha",
    )
    val unreadShrink by animateFloatAsState(
        targetValue = if (isUnread) 1f else 0f,
        animationSpec = HortayMotion.quietSpatial(),
        label = "post-unread-strip-shrink",
    )
    val unreadStripColor = MaterialTheme.colorScheme.primary
    // No dwell-read afterglow: an N6 "marked read" glow on the left edge was tried
    // here and removed — the "next unread" button marks posts read in quick
    // succession, and on device the per-card glow read as the feed flickering at
    // its left edge, not as feedback. The strip's own collapse (alpha + shrink
    // springs above) is the read-ack signal; don't add transient flashes to it.
    // One unread signal only: the 3 dp edge strip. A full-card primary wash was tried
    // as a peripheral companion cue and removed in the visual-polish pass — with the
    // strip, the "Нові пости" divider, the arrivals pill and the unread FAB badge all
    // live on the same screen, a fifth concurrent signal tipped the feed from
    // "informative" into "noisy", and the tonal wash was the main reason interactive
    // fills (chips, pills) stopped reading as interactive. Don't reintroduce without
    // retiring another unread surface first.
    // The unread strip is a colour-only visual cue — invisible to TalkBack. Mirror
    // it into the accessibility tree as a state description so screen-reader users
    // get the same "this post is new" signal sighted users read from the strip.
    val unreadStateDescription = stringResource(R.string.post_unread_state)
    // The quote a chained row drops told a screen reader what the post answers; say instead
    // that it continues the post read just before it.
    val threadStateDescription = stringResource(R.string.post_thread_continues)
    val connectorColor = MaterialTheme.colorScheme.outlineVariant
    // The connector hangs under the avatar where the header has one; the channel screen's
    // quiet header has none, so there it runs along the content edge.
    val connectorX = if (showHostChannel) CARD_H_PADDING + AVATAR_SIZE / 2 else CARD_H_PADDING + CONNECTOR_WIDTH / 2

    // C3 — card press scale. Riding ONE shared interactionSource: the inner Row's
    // combinedClickable feeds it, [collectIsPressedAsState] reads it, and the Column
    // animates 1.0 → 0.985 on press via the quiet-tier spatial spring (a press on every card
    // of the feed is not an expressive moment, so no bounce back past 1.0). The graphicsLayer is gated
    // behind "scale != 1f" ([pressLayer]) with the same `.then(if …)` idiom the deleted-dim uses
    // — a resting card installs NO compositing layer, so the common feed case stays
    // layer-free and skippable. The source is `remember`-stable so it captures no new
    // unstable scope.
    val cardInteractionSource = remember { MutableInteractionSource() }
    val isPressed by cardInteractionSource.collectIsPressedAsState()
    val pressScaleState = animateFloatAsState(
        targetValue = if (isPressed && (clickable || actionsEnabled)) 0.985f else 1f,
        animationSpec = HortayMotion.quietSpatial(),
        label = "post-press-scale",
    )
    // Composition reads only WHETHER the card is off its resting scale, which flips twice per
    // press; the scale itself is read in the layer block. Reading the animated value here
    // recomposed the whole card on every frame of the press spring.
    val pressLayer by remember { derivedStateOf { pressScaleState.value != 1f } }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .contextMenuAnchor(menuAnchor)
            .semantics {
                val states = listOfNotNull(
                    unreadStateDescription.takeIf { isUnread },
                    threadStateDescription.takeIf { chain.joinsAbove },
                )
                if (states.isNotEmpty()) stateDescription = states.joinToString(", ")
            }
            // Only deleted posts change. `.then(...)` instead of an always-on modifier so a
            // live post never installs an offscreen compositing layer it doesn't need — the
            // common case stays layer-free. See [tombstoneLook] for why it greys instead of
            // dimming.
            .then(if (post.isDeleted) Modifier.tombstoneLook() else Modifier)
            // Press-scale layer is installed ONLY while pressed (scale < 1f); a
            // resting card stays compositing-layer-free. It drops at once when the
            // long-press menu opens: the menu lifts a snapshot of this card taken on the
            // next frame, and a card still springing back from 0.985 would be lifted
            // shrunk and leave a seam against the original on the way back.
            .then(
                if (pressLayer && !sheetOpen) {
                    Modifier.graphicsLayer {
                        val scale = pressScaleState.value
                        scaleX = scale
                        scaleY = scale
                    }
                } else Modifier,
            )
            // The highlight, the unread strip and the thread connector are the feed's chrome,
            // not the post: the long-press menu's snapshot frame leaves them out
            // ([ContextMenuAnchor.isCapturing], read here in the draw phase only), so the
            // lifted copy and a shared screenshot show the post alone.
            .drawBehind {
                val alpha = highlightAlpha
                if (alpha > 0f && !menuAnchor.isCapturing) drawRect(highlightBase.copy(alpha = alpha))
            }
            .drawBehind {
                if (unreadAlpha <= 0f || menuAnchor.isCapturing) return@drawBehind
                val stripWidth = 3.dp.toPx()
                val verticalInset = 14.dp.toPx()
                val cornerRadius = 2.dp.toPx()
                val fullHeight = (size.height - verticalInset * 2f).coerceAtLeast(0f)
                if (fullHeight <= 0f) return@drawBehind
                val visibleHeight = fullHeight * unreadShrink
                val verticalOffset = verticalInset + (fullHeight - visibleHeight) / 2f
                drawRoundRect(
                    color = unreadStripColor,
                    topLeft = Offset(
                        if (layoutDirection == LayoutDirection.Rtl) size.width - stripWidth else 0f,
                        verticalOffset,
                    ),
                    size = Size(stripWidth, visibleHeight),
                    cornerRadius = CornerRadius(cornerRadius, cornerRadius),
                    alpha = unreadAlpha,
                )
            }
            .then(
                if (chain != PostChain.None) {
                    Modifier.drawBehind {
                        if (!menuAnchor.isCapturing) drawThreadConnector(chain, connectorX, connectorColor)
                    }
                } else Modifier,
            ),
    ) {
        // Double tap = the reader's quick reaction (Settings → Feed; null = off or guest).
        // It only ever ADDS the reaction: a second double tap on an already-reacted post
        // must not silently take it back, the chip under the post does that.
        val quickReaction = LocalQuickReaction.current.takeIf { actionsEnabled && !post.isDeleted }
        val haptics = LocalHapticFeedback.current
        val onQuickReact: (() -> Unit)? = if (quickReaction != null) {
            {
                val kind = ReactionKind.Emoji(quickReaction)
                val already = post.reactions.items.any { it.isChosen && it.kind == kind }
                if (!already) {
                    haptics.performHapticFeedback(HapticFeedbackType.ToggleOn)
                    reactionEffect.request(kind)
                    interactions.onReactionToggle(post, ReactionItem(kind, count = 0, isChosen = false))
                }
            }
        } else null
        // With a double tap to wait for, the single tap fires only after the double-tap
        // window closes. The platform window (300 ms) made opening a post feel sticky, so
        // the card listens for a shorter one — still comfortable for a deliberate double
        // tap. Without the gesture the configuration is untouched and the tap is instant.
        val baseViewConfiguration = LocalViewConfiguration.current
        val cardViewConfiguration = remember(baseViewConfiguration, quickReaction != null) {
            if (quickReaction == null) baseViewConfiguration
            else object : ViewConfiguration by baseViewConfiguration {
                override val doubleTapTimeoutMillis: Long get() = QUICK_REACTION_WINDOW_MS
            }
        }
        // Full-width layout: avatar + name + time share one header row and the body
        // spans the whole card width below it, so photos, albums and text get the ~18%
        // of the width a left avatar column used to eat. Telegram's own channel layout.
        CompositionLocalProvider(LocalViewConfiguration provides cardViewConfiguration) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    interactionSource = cardInteractionSource,
                    // No ripple while the long-press menu is up: the finger is still down, and
                    // a pressed ripple would be baked into the menu's snapshot of the card.
                    indication = if (sheetOpen) null else LocalIndication.current,
                    enabled = clickable || actionsEnabled,
                    // A tombstone's message no longer exists on Telegram, so its comments
                    // screen would open on nothing; its tap opens the archived revision
                    // history instead (the contract PostsRepository's tombstone KDoc states).
                    onClick = {
                        when {
                            !clickable -> Unit
                            post.isDeleted -> onTapRevisions(post)
                            else -> interactions.onPostClick(post)
                        }
                    },
                    onDoubleClick = onQuickReact,
                    onLongClickLabel = if (actionsEnabled) stringResource(R.string.post_more_actions) else null,
                    onLongClick = if (actionsEnabled) ({ sheetOpen = true }) else null,
                )
                .padding(horizontal = CARD_H_PADDING, vertical = CARD_V_PADDING),
        ) {
            // Header tap routing — three branches, in priority order:
            //   1. [senderUserId] (personal-author mode, admin posting under their own
            //      identity, OR every discussion-thread comment) → user-profile sheet.
            //      The host channel is already surfaced as the "у Channel" subtitle,
            //      so making the header redundantly link there would waste the affordance.
            //   2. [senderChatId] (admin posting "as one of my other channels" —
            //      TDLib's foreign MessageSenderChat case) → drill into THAT chat
            //      through [onAuthorChatClick]. Without this branch the tap would
            //      land on the host channel, which the user can already reach via
            //      the subtitle chip — and the foreign chat would have no in-app
            //      entry surface at all.
            //   3. Channel-as-sender post → open the host channel filter.
            val userOpener = dev.lyo.hortay.ui.users.LocalUserProfileOpener.current
            val onSenderClick: () -> Unit = remember(post.senderUserId, post.senderChatId, userOpener, interactions) {
                val uid = post.senderUserId
                val cid = post.senderChatId
                when {
                    uid != null -> ({ userOpener.open(uid) })
                    cid != null -> ({ interactions.onAuthorChatClick(cid) })
                    else -> ({ interactions.onChannelClick(latestPost) })
                }
            }
            // Scope inline `#tag` taps to the post's channel when this is a channel
            // post with a known handle (matches Telegram-Android: tap `#foo` inside
            // channel X → "search #foo in X"). The `#tag@channel` text-entity form
            // always wins because the entity is self-describing — the wrapper only
            // injects scope when the tap text has no `@suffix` already.
            //
            // Skipped for comments (`parentId != null`) and posts whose senderHandle
            // is null — both fall through to the scaffold default, where
            // `parseHashtagWithScope` still splits explicit `#tag@channel` entities,
            // just without a captured default scope to substitute for unsuffixed
            // bare-`#tag` taps.
            val scopeHandle = if (post.parentId == null) post.senderHandle else null
            HashtagScope(scopeHandle) {
                Column(modifier = Modifier.fillMaxWidth()) {
                // A forward whose source can be drawn is headed by that SOURCE, the way a
                // repost reads everywhere else: the content is the original author's, so
                // their face and name sit next to it, and the channel that forwarded it
                // is a quiet line above. Before, the forwarding channel headed a post it
                // did not write and the real author was a grey line that was easy to miss.
                val origin = post.forwardOrigin
                val source = remember(origin) { origin?.headerSource() }
                // Forwarded from a user we can resolve → user-profile sheet. Legacy
                // forwards without a userId stay inert (no target to open).
                val onSourceClick: (() -> Unit)? = remember(origin, userOpener, interactions) {
                    when (origin) {
                        is ForwardOrigin.User -> origin.userId?.let { uid -> { userOpener.open(uid) } }
                        is ForwardOrigin.Channel,
                        is ForwardOrigin.Chat -> ({ interactions.onForwardSourceClick(latestPost) })
                        is ForwardOrigin.HiddenUser, null -> null
                    }
                }
                val alsoForwardedBy = annotation?.forwardedBy ?: kotlinx.collections.immutable.persistentListOf()
                if (source != null) {
                    // Inside the forwarding channel's own screen "forwarded by <this
                    // channel>" repeats the screen title on every forward — unless a
                    // named author did the forwarding, or other channels did too.
                    val showForwarder = showHostChannel || post.channelContext != null
                    if (showForwarder || alsoForwardedBy.isNotEmpty()) {
                        val forwarders = remember(post, alsoForwardedBy, showForwarder) {
                            buildList {
                                if (showForwarder) add(post.asForwarderBadge())
                                addAll(alsoForwardedBy)
                            }.toImmutableList()
                        }
                        ForwardedByRow(
                            forwarders = forwarders,
                            label = if (forwarders.size == 1) R.string.post_forwarded_by else R.string.feed_forwarded_by_many,
                            onClick = onSenderClick.takeIf { showForwarder },
                        )
                        Spacer(Modifier.height(HortaySpacing.sm))
                    }
                } else if (alsoForwardedBy.isNotEmpty()) {
                    ForwardedByRow(alsoForwardedBy, label = R.string.feed_also_forwarded_by)
                    Spacer(Modifier.height(HortaySpacing.sm))
                }
                // Other channels that wrote about the same story in their own words
                // ([withStoryCoverage] already left out anyone named in the line above).
                val coveredBy = annotation?.coveredBy
                if (!coveredBy.isNullOrEmpty()) {
                    ForwardedByRow(
                        forwarders = coveredBy,
                        label = R.string.feed_also_covered_by,
                        onClick = onOpenCoverage,
                        onClickLabel = R.string.feed_also_covered_show,
                        glyph = "dynamic_feed",
                        touchSlop = INLINE_LINE_TOUCH_SLOP,
                    )
                    Spacer(Modifier.height(HortaySpacing.sm))
                }
                val onHeaderClick = if (source != null) onSourceClick ?: {} else onSenderClick
                if (!showHostChannel && post.isQuietChannelHeader()) {
                    // Time and marks alone, at the line's end. The bottom padding stands in for
                    // the slack the removed 36 dp "⋯" button used to give this one-line header,
                    // so the body does not crowd the time.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = HortaySpacing.xs),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        HeaderMeta(
                            date = post.date,
                            editDate = post.editDate,
                            pinned = post.isPinned,
                            isDeleted = post.isDeleted,
                            revisionCount = post.revisionCount,
                            onTapRevisions = tapRevisions,
                        )
                    }
                } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(
                    name = source?.name ?: post.senderName,
                    thumb = if (source != null) source.avatar.thumb else post.avatarThumb,
                    fileId = if (source != null) source.avatar.fileId else post.avatarFileId,
                    avatarUrl = if (source != null) null else post.avatarUrl,
                    hostChannel = hostChannel.takeIf { source == null },
                    onClick = onHeaderClick,
                    nameColor = if (source != null) source.nameColor else post.nameColor,
                    // A personal-author post: the badge is its host channel, [post.chatId].
                    hostChannelId = post.chatId,
                )
                Spacer(Modifier.width(AVATAR_GAP))
                // Telegram's colour for the named peer (the forward's source when it heads the
                // card). An archived deleted post stays neutral: its card is drawn desaturated.
                val nameColor = rememberPeerNameColor(
                    when {
                        post.isDeleted -> null
                        source != null -> source.nameColor
                        else -> post.nameColor
                    },
                )
                Column(modifier = Modifier.weight(1f)) {
                    HeaderRow(
                    senderName = source?.name ?: post.senderName,
                    nameColor = nameColor,
                    editDate = post.editDate,
                    date = post.date,
                    pinned = post.isPinned,
                    // The badge verifies the forwarding channel, not the source it heads.
                    verification = post.verification.takeIf { source == null },
                    // Visual cue that this tap drills into another channel — the
                    // foreign-chat case (admin posting "as one of my other channels") and
                    // a forward's source channel navigate to a separate destination.
                    // User-profile sheet and host-channel filter stay on the same screen,
                    // so they get no chevron — keeps the affordance honest.
                    showDrillChevron = if (source != null) origin !is ForwardOrigin.User else post.senderChatId != null,
                    onChannelClick = onHeaderClick,
                    isDeleted = post.isDeleted,
                    revisionCount = post.revisionCount,
                    onTapRevisions = tapRevisions,
                    hostChannel = hostChannel.takeIf { source == null },
                    onHostChannelClick = remember(interactions) { { interactions.onChannelClick(latestPost) } },
                )

                // Quiet second line: the author signature of a signed channel post. Kept off
                // the name line so a long channel name + time + marks never has to share
                // the width with a third, equally truncatable string.
                (if (source != null) source.signature else post.authorSignature)?.takeIf { it.isNotBlank() }?.let { signature ->
                    Text(
                        text = signature,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = HortayAlpha.QUIET),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                }
                }
                }

                // The text fallback for a source that cannot head the card (no avatar).
                if (origin != null && source == null) {
                    Spacer(Modifier.height(6.dp))
                    ForwardChip(origin = origin, onClick = onSourceClick)
                }

                // Telegram's accent of the peer the header names (a forward's source when it heads
                // the card, else the sender): the body's block quotes and link preview wear it
                // ([LocalPostAccent] below), and a reply without its own colour falls back to it.
                // An archived deleted post stays neutral, like its header.
                val postAccent = rememberPeerAccent(
                    when {
                        post.isDeleted -> null
                        source != null -> source.nameColor
                        else -> post.nameColor
                    },
                )

                // A row continuing the thread above drops the quote: the post it answers (or a
                // sibling answering the same post, which shows the quote) is right above.
                post.reply?.takeIf { !chain.joinsAbove }?.let { reply ->
                    Spacer(Modifier.height(HortaySpacing.sm))
                    // The replied-to sender's colour; else the post's own (a channel answering its
                    // own post — the common case in a feed), else the theme accent.
                    val replyAccent = rememberPeerAccent(reply.nameColor.takeUnless { post.isDeleted }) ?: postAccent
                    // The excerpt is post content, so it follows the reading size like the body;
                    // the author line is `label*` and keeps the stock scale.
                    ProvideReadingTypography {
                        ReplyBlock(
                            reply,
                            accent = replyAccent,
                            // A reply to the same sender's own earlier post: the header right
                            // above already names them.
                            showAuthor = reply.otherChannelAvatar != null ||
                                reply.replyToChatId != post.chatId ||
                                reply.authorName != post.senderName,
                            onClick = remember(reply, interactions) {
                                {
                                    // A hand-picked quote lights up its fragment where the tap lands.
                                    if (reply.isQuote) QuoteHighlights.show(reply.replyToChatId, reply.replyToMessageId, reply.excerpt)
                                    interactions.onQuotedSourceClick(latestPost)
                                }
                            },
                        )
                    }
                }

                Spacer(Modifier.height(HortaySpacing.sm))
                val translation = interactions.translationFor(post)
                if (translation != null) {
                    TranslationChip(onDismiss = remember(interactions) { { interactions.onClearTranslationClick(latestPost) } })
                    Spacer(Modifier.height(HortaySpacing.sm))
                }
                // Capture (post → onPollVote(post, …)) once so PollBlock keeps its
                // [PollVoting] handler stable across recompositions (Immutable holder, no
                // skippability hit). Null in surfaces that don't wire voting — see
                // [PostInteractions.pollVotingEnabled].
                val pollVoting = remember(post.id, post.chatId, interactions) {
                    if (interactions.pollVotingEnabled) {
                        PollVoting { indices -> interactions.onPollVote(latestPost, indices) }
                    } else null
                }
                val onMediaClick = remember(interactions) {
                    { _: List<AlbumItem>, idx: Int -> interactions.onMediaClick(latestPost, idx) }
                }
                val openInSource = remember(interactions) { { interactions.onOpenClick(latestPost) } }
                // A deleted post keeps its original content (with valid TDLib fileIds) so
                // the card can still show what was there — but the message is gone
                // server-side and its media can't be re-fetched. [LocalMediaPassive] flips
                // every media renderer under this body to observe-only: render the cached
                // file / inline minithumb, but issue no downloads, autoplay or retry. This
                // is the fix for the "scroll hangs near deleted posts" report — see
                // [dev.lyo.hortay.ui.media.LocalMediaPassive]. Scoped to the body only; the
                // channel avatar above stays on the normal (shared, cached) download path.
                val quoteHighlight = QuoteHighlights.forPost(post.chatId, post.albumMessageIds + post.id)
                // The message a voice / audio / round-video row plays from (auto-next,
                // listened marks, resume, the mini-player's jump back). None in guest mode
                // (no TDLib message; LocalWebStaleMedia is wired only there) or for a tombstone.
                val guestMode = dev.lyo.hortay.ui.media.LocalWebStaleMedia.current != null
                val playbackSource = remember(post.chatId, post.id, post.isDeleted, guestMode) {
                    if (guestMode || post.isDeleted) null
                    else dev.lyo.hortay.ui.media.AudioPlaybackSession.MessageRef(post.chatId, post.id)
                }
                val guestTrackId = remember(guestMode, post.chatId, post.id) {
                    if (guestMode) dev.lyo.hortay.ui.media.GuestTrackId(post.chatId, post.id) else null
                }
                CompositionLocalProvider(
                    LocalMediaPassive provides post.isDeleted,
                    LocalQuoteHighlight provides quoteHighlight,
                    LocalPostAccent provides postAccent,
                    dev.lyo.hortay.ui.media.LocalPlaybackSource provides playbackSource,
                    dev.lyo.hortay.ui.media.LocalGuestTrackId provides guestTrackId,
                ) {
                    val body: @Composable () -> Unit = {
                        PostBody(
                            content = post.content,
                            onMediaClick = onMediaClick,
                            expanded = expanded,
                            translation = translation,
                            onOpenInSource = openInSource,
                            pollVoting = pollVoting,
                            // Album strips scroll edge to edge across the card's own padding.
                            albumBleed = CARD_H_PADDING,
                            contentProtected = post.protectedContent,
                        )
                    }
                    if (expanded) {
                        // Reading mode bleeds rich media / tables to the card edge (= the window
                        // edge on a phone). The body is inset by the card's horizontal padding on
                        // both sides, so it DECLARES exactly that distance and the rich layer keeps
                        // no PostCard constant. Feed cards render collapsed and never read it.
                        val bleedInset = RichBleedInset(left = CARD_H_PADDING, right = CARD_H_PADDING)
                        CompositionLocalProvider(LocalRichBleedInset provides bleedInset) { body() }
                    } else {
                        body()
                    }
                }

                post.factCheck?.let { note ->
                    Spacer(Modifier.height(10.dp))
                    // The note is post content and follows the reading size; its `label*` title
                    // keeps the stock scale.
                    ProvideReadingTypography { FactCheckPlate(note) }
                }
                // The bot's inline keyboard, under the content (rich posts included) and above
                // the action row, as in Telegram. A tombstone's buttons would act on a message
                // that no longer exists, so it has none. The open-in-Telegram fallback reads
                // the latest post through [rememberUpdatedState] so the lambda stays stable
                // across interaction-info updates and the keyboard skips recomposition.
                val keyboard = post.inlineKeyboard?.takeIf { !post.isDeleted }
                if (keyboard != null) {
                    Spacer(Modifier.height(10.dp))
                    InlineKeyboardBlock(
                        keyboard = keyboard,
                        chatId = post.chatId,
                        onOpenInSource = openInSource,
                    )
                }
                val seriesHidden = annotation?.seriesHidden ?: 0
                if (seriesHidden > 0) {
                    Spacer(Modifier.height(10.dp))
                    SeriesMoreButton(count = seriesHidden, latest = annotation?.seriesLatest, onClick = onExpandSeries)
                }
                // Save / Share ride the action row whenever the card offers actions at all —
                // the same gate as the "⋯" sheet, which keeps both as well.
                val showPostActions = actionsEnabled && !post.isDeleted
                if (!post.isDeleted && (showPostActions || post.views > 0 || post.forwardCount > 0 || (post.commentCount ?: 0) > 0 || post.reactions.items.isNotEmpty())) {
                    // xxs, not the old 10 dp: the row's 48 dp touch targets (and the reaction
                    // chips' touch boxes) carry their own invisible slack above the glyphs,
                    // which now supplies the visible gap under the body.
                    Spacer(Modifier.height(HortaySpacing.xxs))
                    // Read in composition: the screen's isBookmarked reads its bookmark
                    // snapshot state, so a save/unsave anywhere repaints this icon.
                    val isSaved = showPostActions && interactions.isBookmarked(post)
                    ActionRow(
                        views = post.views,
                        forwardCount = post.forwardCount,
                        commentCount = post.commentCount,
                        recentRepliers = post.recentRepliers,
                        reactions = post.reactions,
                        // The comments anchor (clickable = false) is already the thread, so its
                        // count stays a read-only stat there.
                        onCommentsClick = if (clickable) remember(interactions) { { interactions.onPostClick(latestPost) } } else null,
                        showPostActions = showPostActions,
                        isSaved = isSaved,
                        onSaveClick = remember(interactions) { { interactions.onBookmarkClick(latestPost) } },
                        onShareClick = remember(interactions) { { interactions.onShareClick(latestPost) } },
                        onReactionTap = remember(interactions) { { item: ReactionItem -> interactions.onReactionToggle(latestPost, item) } },
                        effectRequest = reactionEffect,
                        // Paid (⭐) reactions can't be cast from Hortay — the snackbar action
                        // route opens THIS SPECIFIC post in Telegram (not the client root),
                        // reusing [interactions.onOpenClick] which already minted the
                        // canonical share URL via PostActions.openInTelegram. Going through
                        // the snackbar (vs auto-opening on tap) gives the user a beat to
                        // bail in case the tap was a misclick.
                        onPaidReactionOpenPost = openInSource,
                    )
                }
                }
            }
        }
        }

        // Hairline between cards, edge to edge (Threads). It used to be inset to the content
        // margins so it read as a quiet break rather than a table grid; with the full-width
        // body the inset line looked like a stray underline of the action row instead, and
        // the extra vertical padding ([CARD_V_PADDING]) now does the "not a grid" work.
        // Between two cards of one thread the connector, not the hairline, separates them.
        // Transparent rather than dropped, so linking two rows never changes a row's height.
        HorizontalDivider(
            color = if (chain.joinsBelow) Color.Transparent else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f),
        )
    }

    if (sheetOpen) {
        PostContextMenu(
            post = post,
            anchor = menuAnchor,
            interactions = interactions,
            effectRequest = reactionEffect,
            screenshotScope = screenshotScope,
            onSelectText = { selectTextOpen = true },
            onSummarize = if (post.canSummarize && summarizer != null) ({ summaryOpen = true }) else null,
            onDismiss = { sheetOpen = false },
        )
    }
    if (selectTextOpen && !post.protectedContent) {
        SelectTextSheet(post = post, onDismiss = { selectTextOpen = false })
    }
    if (summaryOpen && summarizer != null) {
        PostSummarySheet(post = post, summarizer = summarizer, onDismiss = { summaryOpen = false })
    }
}

/** What heads a forward's card: the original source, when it has an avatar to draw. */
private class ForwardSource(
    val name: String,
    val signature: String?,
    val avatar: ChannelAvatarRef,
    val nameColor: PeerNameColor?,
)

private fun ForwardOrigin.headerSource(): ForwardSource? = when (this) {
    is ForwardOrigin.Channel -> avatar?.let { ForwardSource(channelName, authorSignature, it, nameColor) }
    is ForwardOrigin.Chat -> avatar?.let { ForwardSource(chatName, authorSignature, it, nameColor) }
    is ForwardOrigin.User -> avatar?.takeIf { userId != null }?.let { ForwardSource(userName, null, it, nameColor) }
    is ForwardOrigin.HiddenUser -> null
}

/** The post's own sender (the channel, or its named author) as a forwarder of the row above. */
private fun TimelinePost.asForwarderBadge() = ChannelBadge(
    chatId = chatId,
    title = senderName,
    thumb = avatarThumb,
    fileId = avatarFileId,
    avatarUrl = avatarUrl,
    latestPostDate = date,
)

/**
 * "Forwarded by A" / "Also forwarded by A, B and N more" above a post: who brought this
 * original into the feed. Either the post's own channel when the source heads the card,
 * the channels whose copies [clusterFeed] hid, or both. Up to three overlapping avatars.
 * [onClick] opens the first forwarder (the post's own channel).
 *
 * Also draws "Also covered by A, B and N more" ([FeedAnnotation.coveredBy]) with its own
 * [glyph] — same quiet line, a different subject; there [onClick] opens the sheet listing
 * those posts.
 *
 * [onClickLabel] is what a screen reader announces as the tap action. [touchSlop] grows the
 * tappable area by that much above and below the line without moving anything: the slack is
 * laid out but not reported ([overhangVertical]), so it overlaps the spacing around the line
 * instead of adding to the card height.
 */
@Composable
private fun ForwardedByRow(
    forwarders: kotlinx.collections.immutable.ImmutableList<ChannelBadge>,
    @androidx.annotation.StringRes label: Int,
    onClick: (() -> Unit)? = null,
    @androidx.annotation.StringRes onClickLabel: Int? = null,
    glyph: String = "line_forward",
    touchSlop: Dp = 0.dp,
) {
    val clickLabel = onClickLabel?.let { stringResource(it) }
    val names = when (forwarders.size) {
        0 -> ""
        1 -> forwarders[0].title
        2 -> stringResource(R.string.feed_forwarders_two, forwarders[0].title, forwarders[1].title)
        else -> {
            val more = forwarders.size - 2
            pluralStringResource(
                R.plurals.feed_forwarders_more,
                more,
                forwarders[0].title,
                forwarders[1].title,
                more,
            )
        }
    }
    Row(
        modifier = if (onClick != null) {
            Modifier
                .overhangVertical(touchSlop)
                .clip(InlineChipCorner)
                .clickable(onClickLabel = clickLabel, role = Role.Button, onClick = onClick)
                .padding(vertical = touchSlop)
        } else Modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(name = glyph, tint = MaterialTheme.colorScheme.onSurfaceVariant, size = 16.dp)
        Spacer(Modifier.width(6.dp))
        AvatarStack(
            count = minOf(forwarders.size, 3),
            faceSize = FORWARDER_FACE_SIZE,
            step = FORWARDER_FACE_STEP,
            ringColor = MaterialTheme.colorScheme.background,
        ) { i ->
            val ch = forwarders[i]
            StackedAvatar(
                name = ch.title,
                thumb = ch.thumb,
                fileId = ch.fileId,
                remoteUrl = ch.avatarUrl,
                faceSize = FORWARDER_FACE_SIZE,
                peerId = ch.chatId,
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(
            text = stringResource(label, names),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Face size and leading-edge step of the forwarders' [AvatarStack] on the "Forwarded by" line. */
private val FORWARDER_FACE_SIZE = 20.dp
private val FORWARDER_FACE_STEP = 12.dp

/**
 * Telegram's official fact-check note, as a tinted plate under the post body. Built on the
 * body's content-block vocabulary ([ContentBlockShape], 12 dp padding) like the series button
 * and the file / audio / poll rows, so one card reads as one system; only the fill differs,
 * since the note is informational rather than an action.
 */
@Composable
private fun FactCheckPlate(note: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ContentBlockShape)
            .background(MaterialTheme.colorScheme.tertiaryContainer)
            .padding(ContentBlockPadding),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Symbol(name = "verified", tint = MaterialTheme.colorScheme.onTertiaryContainer, size = 16.dp)
            Spacer(Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.post_fact_check_title),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = note,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
        )
    }
}

/**
 * "N more posts in this series" — expands a burst [clusterFeed] folded under this post. Same
 * container as the body's content rows ([ContentBlockShape], [contentBlockColor], 12 dp
 * padding), so it sits beside a file or a poll as a sibling, not a different design system.
 */
@Composable
private fun SeriesMoreButton(count: Int, latest: String?, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ContentBlockShape)
            .background(contentBlockColor)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(ContentBlockPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(name = "dynamic_feed", tint = MaterialTheme.colorScheme.primary, size = 18.dp)
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = pluralStringResource(R.plurals.feed_series_more, count, count),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!latest.isNullOrBlank()) {
                Text(
                    text = latest,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Symbol(name = "chevron_right", tint = MaterialTheme.colorScheme.onSurfaceVariant, size = 18.dp)
    }
}

/**
 * Override [LocalHashtagTap] for the duration of [content] so unsuffixed `#tag`
 * taps inside the post body carry a default channel [scopeHandle]. Pass-through
 * (no override) when [scopeHandle] is null — e.g. comments, posts without a
 * channel handle. The wrapper composes the scope on top of the scaffold-level
 * default: `#tag@channel` entities still win (the suffix carried by the entity
 * is treated as the user's explicit choice; the captured scope only fills in
 * when the entity has no suffix). Idempotent across [content] recompositions
 * because the lambda is `remember`-keyed on `(default, scopeHandle)`.
 */
@Composable
private fun HashtagScope(scopeHandle: String?, content: @Composable () -> Unit) {
    val default = LocalHashtagTap.current
    if (scopeHandle.isNullOrBlank()) {
        content()
        return
    }
    val scoped = remember(default, scopeHandle) {
        { raw: String ->
            val (tag, suffix) = parseHashtagWithScope(raw)
            val effective = if (suffix != null) raw else "$tag@${scopeHandle.removePrefix("@")}"
            default(effective)
        }
    }
    CompositionLocalProvider(LocalHashtagTap provides scoped) {
        content()
    }
}

@Composable
private fun Avatar(
    name: String,
    thumb: ByteArray?,
    fileId: Int?,
    avatarUrl: String?,
    /**
     * The channel a personal-author post was published in. Its avatar rides the author's as
     * a corner badge, so a feed of several multi-author channels shows at a glance which
     * channel a face belongs to; the name is spelled out on the header line.
     */
    hostChannel: ChannelContext?,
    onClick: () -> Unit,
    /** The named peer's Telegram colour, for the letter avatar when there is no photo. */
    nameColor: PeerNameColor?,
    /** [hostChannel]'s chat id, for its badge's letter-avatar colour. */
    hostChannelId: Long,
) {
    Box {
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onClick),
        ) {
            TdAvatar(
                name = name,
                thumb = thumb,
                fileId = fileId,
                size = AVATAR_SIZE,
                remoteUrl = avatarUrl,
                nameColor = nameColor,
            )
        }
        if (hostChannel != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = HOST_BADGE_OVERHANG, y = HOST_BADGE_OVERHANG)
                    .size(HOST_BADGE_SIZE)
                    .clip(CircleShape)
                    // A ring in the page colour separates the badge from the avatar under it.
                    .background(MaterialTheme.colorScheme.background)
                    .padding(1.5.dp),
            ) {
                TdAvatar(
                    name = hostChannel.name,
                    thumb = hostChannel.avatarThumb,
                    fileId = hostChannel.avatarFileId,
                    size = HOST_BADGE_SIZE - 3.dp,
                    textStyle = MaterialTheme.typography.labelSmall,
                    peerId = hostChannelId,
                )
            }
        }
    }
}

/** The host channel's avatar badge on a personal-author post's avatar. */
private val HOST_BADGE_SIZE = 18.dp

/** How far the badge hangs past the avatar's corner. */
private val HOST_BADGE_OVERHANG = 3.dp

/**
 * The header line next to the avatar: the sender name (+ verification, + drill chevron) at the
 * start, and the quiet metadata — relative time and the deleted / revisions / edited / pinned
 * marks — at the END of the same line, sharing the name's first baseline
 * ("Channel ………… 5 хв"; mirrored in RTL). The author signature, when present, sits on a quiet
 * line below (laid out by the caller).
 *
 * A personal-author post (a channel whose admins post under their own names) names its
 * channel right after the name, on the start side: "Author у Channel ……… 5 хв". It used to be a
 * separate chip with its own avatar on a line under the header, which gave such channels a
 * taller header than every other post and one more container before the text. The channel
 * name is the one piece that may be ellipsised — when it does not fit between the name and the
 * time, it moves to its own quiet line under the name (see [NameAndMetaLayout]); the time stays
 * at the end of the first line.
 *
 * History: the metadata used to be stacked under the name (Threads / Bluesky idiom) so a long
 * channel name never fought the timestamp for one line. [NameAndMetaLayout] keeps that
 * guarantee without the second line: the time and marks are measured first and never
 * ellipsised, the name takes the remaining width and ellipsises, and only when that leftover
 * would squeeze the name below a readable width (font scale 2.0, a long Arabic locale time,
 * several marks) does the time drop under the name — the old stacked layout, as a fallback.
 *
 * History of the actions entry: a visible "⋯" button sat at the end of this line from 0.13.0,
 * because long-press had been the only way into a post's actions and most readers never found
 * it. In December 2026 the owner asked for the time in that corner instead, so the "⋯" was
 * removed and the actions are long-press only again. The card's long-press keeps its
 * `onLongClickLabel` (`post_more_actions`) so screen readers still offer the action.
 *
 * Only the name drills into the sender ([onChannelClick]); the host channel and the revisions
 * chip keep their own affordances and the rest is inert, so the empty gap between a short name
 * and the time never swallows taps meant for the card.
 *
 * Only the name text wears [nameColor] (Telegram's colour for that peer, already resolved for
 * the theme; [Color.Unspecified] → `onSurface`): the badge, the chevron, the host channel and
 * the time keep their own tints, as in Telegram.
 */
@Composable
private fun HeaderRow(
    senderName: String,
    nameColor: Color,
    editDate: Long,
    date: Long,
    pinned: Boolean,
    verification: SenderVerification?,
    showDrillChevron: Boolean,
    onChannelClick: () -> Unit,
    isDeleted: Boolean = false,
    revisionCount: Int = 0,
    onTapRevisions: () -> Unit = {},
    hostChannel: ChannelContext? = null,
    onHostChannelClick: () -> Unit = {},
) {
    NameAndMetaLayout(
        name = {
            Row(
                modifier = Modifier
                    .clip(InlineChipCorner)
                    .clickable(role = Role.Button, onClick = onChannelClick),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = senderName,
                    style = MaterialTheme.typography.titleSmall,
                    color = nameColor.takeOrElse { MaterialTheme.colorScheme.onSurface },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                verification?.let {
                    Spacer(Modifier.width(4.dp))
                    VerificationBadge(it)
                }
                if (showDrillChevron) {
                    Spacer(Modifier.width(2.dp))
                    Symbol(
                        name = "chevron_right",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        size = 14.dp,
                    )
                }
            }
        },
        host = hostChannel?.let { channel ->
            @Composable { HostChannelText(channel = channel, onClick = onHostChannelClick) }
        },
        meta = {
            HeaderMeta(
                date = date,
                editDate = editDate,
                pinned = pinned,
                isDeleted = isDeleted,
                revisionCount = revisionCount,
                onTapRevisions = onTapRevisions,
            )
        },
    )
}

/**
 * "in <Channel>" after a personal-author post's name: the host channel, tappable to its feed.
 * Ellipsised at whatever width [NameAndMetaLayout] gives it — beside the name, or a full line
 * under it.
 */
@Composable
private fun HostChannelText(channel: ChannelContext, onClick: () -> Unit) {
    Text(
        text = stringResource(R.string.post_in_channel, channel.name),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(InlineChipCorner)
            .clickable(role = Role.Button, onClick = onClick),
    )
}

/**
 * Inside a channel's own screen, whether this post's header would only repeat the screen's
 * top bar: a post the channel published under its own name, unsigned, not a comment, with no
 * scam/fake warning. Such a post gets the quiet one-line header — the time and its marks alone,
 * at the line's end — instead of the avatar and the bold channel name the top bar already shows on every card.
 * Anything whose header says something the top bar does not keeps the full header: a named
 * author (personal-author mode, `senderUserId` / `channelContext`), a post sent as another
 * chat (`senderChatId`), a signature, a forward (its header names the source, or its chip
 * does). The merged feed never asks: it always shows the full header.
 */
private fun TimelinePost.isQuietChannelHeader(): Boolean =
    parentId == null &&
        forwardOrigin == null &&
        senderUserId == null &&
        senderChatId == null &&
        channelContext == null &&
        authorSignature.isNullOrBlank() &&
        (verification == null || verification == SenderVerification.Verified)

/**
 * The header's metadata run: the time, then the deleted / edited / pinned marks. Never
 * ellipsised; it sits at the END of the header's first line. Shared by the full header
 * ([HeaderRow]) and the quiet one-line header a channel's own posts get inside its screen, so
 * both stay in lockstep.
 */
@Composable
private fun HeaderMeta(
    date: Long,
    editDate: Long,
    pinned: Boolean,
    isDeleted: Boolean,
    revisionCount: Int,
    onTapRevisions: () -> Unit,
) {
    val metaColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = HortayAlpha.QUIET)
    Row(verticalAlignment = Alignment.CenterVertically) {
        TimestampText(date)
        // Pencil-icon-vs-chip resolution: when archive has captured revisions, the
        // chip subsumes the pencil — tapping opens the revision sheet AND
        // communicates "edited". When archive is off or this post was edited before
        // the feature was enabled (editDate > 0 but no captured versions), we keep
        // the original non-interactive pencil so the indicator never disappears for
        // existing users.
        when {
            isDeleted -> {
                Spacer(Modifier.width(6.dp))
                DeletedBadge()
            }
            revisionCount > 0 -> {
                Spacer(Modifier.width(6.dp))
                EditedChip(count = revisionCount, onClick = onTapRevisions)
            }
            editDate > 0L -> {
                Spacer(Modifier.width(6.dp))
                Symbol(
                    name = "line_edit",
                    contentDescription = stringResource(R.string.post_badge_edited),
                    tint = metaColor,
                    size = HEADER_MARK_SIZE,
                )
            }
        }
        if (pinned) {
            Spacer(Modifier.width(6.dp))
            Symbol(
                name = "line_pin",
                contentDescription = stringResource(R.string.post_badge_pinned),
                tint = MaterialTheme.colorScheme.primary,
                size = HEADER_MARK_SIZE,
            )
        }
    }
}

/** Edited / pinned marks after the header time: the post card's line glyphs at text height. */
private val HEADER_MARK_SIZE = 14.dp

/**
 * Minimum gap on the header's first line: between the name and the "in <Channel>" host, and
 * between whatever ends the start side and the time at the end.
 */
private val NAME_META_GAP = 6.dp

/**
 * Below this share of the line the name would be cut to a stub ("Укр…"); the time then drops
 * under the name instead of squeezing it. Never triggers at the default font scale for a
 * typical "5 хв" — it is the large-font / many-marks fallback.
 */
private const val NAME_MIN_SHARE = 0.4f

/** Empty stand-in for [NameAndMetaLayout]'s host slot on posts without a host channel. */
private val NoHostSlot: @Composable () -> Unit = {}

/**
 * The header's first line: [name] (and the optional [host], "in <Channel>") at the start,
 * [meta] (the time and its marks) at the END, all on one first baseline. [meta] is measured
 * first at its natural width so it is never truncated; [name] takes whatever width it leaves
 * (minus [NAME_META_GAP]) and ellipsises inside it.
 *
 * [host] stays beside the name only when it fits whole in what the name leaves; otherwise it
 * moves to its own line under the name, where it gets the full width and ellipsises — the time
 * keeps the end of the first line.
 *
 * Fallback: when the width beside the time can't hold [NAME_MIN_SHARE] of the line (or the whole
 * name, if shorter) — font scale 2.0, a long locale time, several marks — the name gets the full
 * first line and [meta] moves to the last line, at the START, under the name (and the host, if
 * that is on its own line too). Nothing is ever cut to a stub or clipped.
 *
 * Positions go through `placeRelative`, so "start" and "end" mirror in RTL. The time ends
 * exactly at the content edge — no nudge into the card's padding.
 */
@Composable
private fun NameAndMetaLayout(
    name: @Composable () -> Unit,
    host: (@Composable () -> Unit)?,
    meta: @Composable () -> Unit,
) {
    Layout(contents = listOf(name, host ?: NoHostSlot, meta)) { (nameMeasurables, hostMeasurables, metaMeasurables), constraints ->
        val nameMeasurable = nameMeasurables.first()
        val hostMeasurable = hostMeasurables.firstOrNull()
        val maxWidth = constraints.maxWidth
        val gap = NAME_META_GAP.roundToPx()
        val metaPlaceable = metaMeasurables.first().measure(Constraints(maxWidth = maxWidth))
        val nameNeeded = minOf(
            nameMeasurable.maxIntrinsicWidth(constraints.maxHeight),
            (maxWidth * NAME_MIN_SHARE).toInt(),
        )
        val besideTime = maxWidth - metaPlaceable.width - gap
        val timeOnFirstLine = besideTime >= nameNeeded
        val startWidth = if (timeOnFirstLine) besideTime.coerceAtLeast(0) else maxWidth
        val namePlaceable = nameMeasurable.measure(Constraints(maxWidth = startWidth))
        val hostRoom = startWidth - namePlaceable.width - gap
        val hostInline = hostMeasurable != null &&
            hostMeasurable.maxIntrinsicWidth(constraints.maxHeight) <= hostRoom
        val hostPlaceable = hostMeasurable?.measure(
            Constraints(maxWidth = if (hostInline) hostRoom.coerceAtLeast(0) else maxWidth),
        )
        val inlineHost = hostPlaceable?.takeIf { hostInline }
        val stackedHost = hostPlaceable?.takeIf { !hostInline }
        val firstLine = listOfNotNull(namePlaceable, inlineHost, metaPlaceable.takeIf { timeOnFirstLine })
        // One shared first baseline; centre instead if any piece reports none.
        val baselined = firstLine.all { it[FirstBaseline] != AlignmentLine.Unspecified }
        val lineBaseline = if (baselined) firstLine.maxOf { it[FirstBaseline] } else 0
        val lineTallest = firstLine.maxOf { it.height }
        fun Placeable.firstLineY(): Int =
            if (baselined) lineBaseline - this[FirstBaseline] else (lineTallest - height) / 2
        val firstLineHeight = firstLine.maxOf { it.firstLineY() + it.height }
        val hostY = firstLineHeight
        val metaY = if (timeOnFirstLine) metaPlaceable.firstLineY() else hostY + (stackedHost?.height ?: 0)
        val height = if (timeOnFirstLine) {
            hostY + (stackedHost?.height ?: 0)
        } else {
            metaY + metaPlaceable.height
        }
        layout(maxWidth, height) {
            namePlaceable.placeRelative(0, namePlaceable.firstLineY())
            inlineHost?.let { it.placeRelative(namePlaceable.width + gap, it.firstLineY()) }
            stackedHost?.placeRelative(0, hostY)
            metaPlaceable.placeRelative(if (timeOnFirstLine) maxWidth - metaPlaceable.width else 0, metaY)
        }
    }
}

/**
 * C4 — post-header timestamp. `bodyMedium` (14 sp, Regular) in `onSurfaceVariant @ QUIET`: it
 * sits at the END of the name's line (the top end corner of the card, where a "⋯" button used
 * to be), so it is one step under the 15 sp SemiBold name in both size and weight instead of
 * the old 11 sp `labelSmall` that read as a caption under it. Tabular figures (C2) so a
 * "5 хв" → "12 хв" tick never reflows the marks after it. One composable shared by the
 * deleted / edited / plain header branches keeps the three timestamps in lockstep.
 */
@Composable
private fun TimestampText(date: Long) {
    Text(
        text = formatRelative(date),
        style = MaterialTheme.typography.bodyMedium.tabularFigures(),
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = HortayAlpha.QUIET),
        maxLines = 1,
    )
}

/**
 * Compact "Перекладено · Показати оригінал" chip rendered above the body when an active
 * translation overrides the post text. Telegram-X uses a single line in the same accent
 * colour as forward attribution; we mirror that so the affordance reads as related,
 * not as an alert.
 */
@Composable
private fun TranslationChip(onDismiss: () -> Unit) {
    Row(
        modifier = Modifier
            .overhangVertical(INLINE_LINE_TOUCH_SLOP)
            .clip(InlineChipCorner)
            .clickable(role = Role.Button, onClick = onDismiss)
            .padding(vertical = INLINE_LINE_TOUCH_SLOP),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(
            name = "translate",
            tint = MaterialTheme.colorScheme.tertiary,
            size = 16.dp,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = stringResource(R.string.post_translated_chip),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.tertiary,
        )
    }
}

/**
 * 12dp verification mark next to the channel name. Verified is a Material 3 primary check;
 * scam / fake mirror Telegram's red-pill / yellow-pill chips at miniature size so the eye
 * recognises them at a glance even without colour cues (the label carries the meaning).
 *
 * The pills use status roles, not `tertiary`: tertiary already means "informational" in the
 * card (the translation chip, the fact-check plate), and under dynamic colour it can be any
 * hue — a FAKE warning in the same colour as "Translated" no longer read as a warning. SCAM
 * takes the scheme's error container; FAKE takes the fixed caution (yellow) container from
 * [LocalHortayStatusColors], which survives every wallpaper palette.
 */
@Composable
private fun VerificationBadge(verification: SenderVerification) {
    when (verification) {
        SenderVerification.Verified -> Symbol(
            name = "verified",
            contentDescription = stringResource(R.string.cd_verified_badge),
            tint = MaterialTheme.colorScheme.primary,
            size = 16.dp,
        )
        SenderVerification.Scam -> WarningPill(
            label = stringResource(R.string.post_badge_scam),
            container = MaterialTheme.colorScheme.errorContainer,
            content = MaterialTheme.colorScheme.onErrorContainer,
        )
        SenderVerification.Fake -> {
            val status = LocalHortayStatusColors.current
            WarningPill(
                label = stringResource(R.string.post_badge_fake),
                container = status.cautionContainer,
                content = status.onCautionContainer,
            )
        }
    }
}

/** Opaque container + on-container text, so the label keeps ≥ 4.5:1 on any canvas. */
@Composable
private fun WarningPill(label: String, container: Color, content: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(container)
            .padding(horizontal = 4.dp, vertical = 1.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = content,
        )
    }
}

/**
 * "Forwarded from X" under the header — the fallback for a source that cannot head the
 * card itself (guest pages and hidden senders carry no avatar). One quiet line in the metadata colour — the same
 * voice as the "Also forwarded by" row and the header time — with only the source's name
 * lifted to the text colour when it leads somewhere. It used to be all tertiary, a second
 * accent colour between the header and a reply block that already carries the primary one.
 */
@Composable
private fun ForwardChip(origin: ForwardOrigin, onClick: (() -> Unit)?) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val nameColor = MaterialTheme.colorScheme.onSurface
    // A hidden source can come without any name (guest pages omit it).
    val source = forwardLabel(origin)
    val label = if (source.isBlank()) stringResource(R.string.post_forwarded)
    else stringResource(R.string.post_forwarded_from, source)
    val text = remember(label, source, onClick != null, nameColor) {
        buildAnnotatedString {
            append(label)
            val at = if (source.isBlank() || onClick == null) -1 else label.indexOf(source)
            if (at >= 0) {
                addStyle(SpanStyle(color = nameColor, fontWeight = FontWeight.Medium), at, at + source.length)
            }
        }
    }
    Row(
        modifier = if (onClick != null) {
            Modifier
                .overhangVertical(INLINE_LINE_TOUCH_SLOP)
                .clip(InlineChipCorner)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(vertical = INLINE_LINE_TOUCH_SLOP)
        } else Modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(name = "line_forward", tint = quiet, size = 16.dp)
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = quiet,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun forwardLabel(origin: ForwardOrigin): String = when (origin) {
    is ForwardOrigin.User -> origin.userName
    is ForwardOrigin.Channel -> origin.channelName + (origin.authorSignature?.let { " · $it" } ?: "")
    is ForwardOrigin.HiddenUser -> origin.senderName
    is ForwardOrigin.Chat -> origin.chatName
}

/**
 * Twitter-style quote card surfacing the post being replied to. Visual contract:
 *   • subtle surfaceContainer fill + 12 dp rounded corners
 *   • left accent bar (4 dp) in primary tint — signals "tap to open the original"
 *   • author + (if present) excerpt OR a kind label like "Фото" / "Відео" when the parent
 *     is media-only with no caption — Telegram's own clients do exactly this so the user
 *     immediately knows whether the reply is referring to text, a photo, voice, etc.
 *   • optional 36 dp thumbnail on the right — shown when TDLib gave us a parent media
 *     snapshot (photos, videos, animations, video notes, stickers, document covers).
 *
 * The whole card is clickable (`onClick`) and dispatches to [PostInteractions.onQuotedSourceClick].
 * TimelineScreen wires that to switch the channel filter when the parent is in the loaded feed,
 * or to a `tg://openmessage` deep link otherwise.
 */
/**
 * Telegram's reply block (`ReplyMessageLine`), drawn in the app-wide [AccentFrame] it shares with
 * block quotes and link previews.
 *
 *   • Colour: [accent] — the replied-to sender's peer colour (the caller falls back to the
 *     post's own, then null → the theme accent): the start-edge line (slanted stripes for a two-
 *     or three-colour palette), the 10 % (dark: 12 %) tint and the author's name. The excerpt
 *     stays `onSurface` — Telegram's light accents (orange, green) are fine for a name, not
 *     for body text.
 *   • The trailing-corner reply glyph ("↰" — `sym_reply`, or a chevron for another channel's
 *     post) hovers in the frame's overlay. It is suppressed when a thumbnail is present: the
 *     36 dp media tile already signals "this is a quoted media post", and an icon over the
 *     tile's leading corner would crash visually.
 *   • Compact by default: the block identifies the parent, it does not preview it. A plain
 *     reply shows one line of the parent (a hand-picked quote up to [REPLY_QUOTE_MAX_LINES]),
 *     and the author line is dropped ([showAuthor] = false) when the parent is the same
 *     sender's own earlier post — the card's header already says who that is. Two lines of
 *     parent text plus a name made every reply open with a block as tall as a short post.
 */
@Composable
private fun ReplyBlock(
    reply: ReplyPreview,
    accent: PeerAccent?,
    showAuthor: Boolean = true,
    onClick: () -> Unit = {},
) {
    val frameAccent = rememberFrameAccent(accent)
    val hasThumb = reply.mediaThumb != null
    AccentFrame(
        accent = frameAccent,
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(
            start = ACCENT_LINE_WIDTH + AccentFrameDefaults.LineGap,
            // Reserve trailing room only when the reply glyph will sit there (no thumbnail);
            // a thumbnail sits as far from the end edge as from the top and bottom.
            end = if (hasThumb) AccentFrameDefaults.VerticalPadding else REPLY_GLYPH_GUTTER,
            top = AccentFrameDefaults.VerticalPadding,
            bottom = AccentFrameDefaults.VerticalPadding,
        ),
        onClick = onClick,
        overlay = if (hasThumb) {
            null
        } else {
            {
                // Telegram-style reply glyph in the trailing corner. Auto-mirrored drawable
                // flips the arrow direction in RTL automatically (declared in sym_reply.xml).
                Symbol(
                    // Another channel's post: an "opens elsewhere" chevron instead of the reply arrow.
                    name = if (reply.otherChannelAvatar != null) "chevron_right" else "reply",
                    tint = frameAccent.color1.copy(alpha = HortayAlpha.FAINT),
                    size = 14.dp,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 6.dp, end = 8.dp),
                )
            }
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                if (showAuthor) Row(verticalAlignment = Alignment.CenterVertically) {
                    // A reply to ANOTHER channel's post carries that channel's avatar, so
                    // it reads as a cross-post (tapping it leaves this channel) rather
                    // than as one more message of the same thread.
                    reply.otherChannelAvatar?.let { avatar ->
                        TdAvatar(
                            name = reply.authorName,
                            thumb = avatar.thumb,
                            fileId = avatar.fileId,
                            size = 16.dp,
                            textStyle = MaterialTheme.typography.labelSmall,
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        text = reply.authorName,
                        style = MaterialTheme.typography.labelMedium,
                        color = frameAccent.color1,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                // Resolve a body line. Priority:
                //   1. The actual excerpt (quote text, or first line of the parent's text).
                //   2. A localized kind label ("Фото", "Голосове" …) when the parent is media-only.
                //   3. Skip the second line entirely — should be rare (text post with no text).
                val bodyText = reply.excerpt.ifBlank { reply.mediaKind.label() }
                if (bodyText.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (reply.excerpt.isBlank()) {
                            // Show a tiny kind icon when the text is the kind label itself —
                            // matches Telegram's "[icon] Photo / Video / Voice" layout.
                            reply.mediaKind.symbolName()?.let { name ->
                                Symbol(
                                    name = name,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    size = 14.dp,
                                )
                                Spacer(Modifier.width(6.dp))
                            }
                        }
                        Text(
                            text = bodyText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            // A plain reply only has to identify its parent; a hand-picked
                            // quote is content the author chose, so it gets room.
                            maxLines = if (reply.isQuote) REPLY_QUOTE_MAX_LINES else 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            // Thumbnail (when available) — [REPLY_THUMB_SIZE] square at the trailing edge.
            reply.mediaThumb?.let { thumb ->
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .size(REPLY_THUMB_SIZE)
                        .clip(MaterialTheme.shapes.small)
                        // D1 — nested reply thumbnail is rectangular photographic content,
                        // so it carries the hairline frame on the SAME shape it clips to;
                        // shapes.small (12 dp) is the M3E nested-tile radius (D2).
                        .mediaFrame(MaterialTheme.shapes.small)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                ) {
                    TdMediaImage(
                        media = thumb,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

/** Lines of a hand-picked quote shown in the reply block. */
private const val REPLY_QUOTE_MAX_LINES = 3

/** End inset of a reply block without a thumbnail: room for the trailing reply glyph. */
private val REPLY_GLYPH_GUTTER = 28.dp

/** The parent's media thumbnail in the reply block. */
private val REPLY_THUMB_SIZE = 36.dp

// Label / symbol mappings live in `ReplyKindResources.kt` so PostCard and CommentsScreen
// share one source of truth — keeps icons and wording in lockstep across surfaces.

/**
 * The post's action line: the action items at the start, the reaction chips and then the view
 * count at the END of the same line ([ActionLineMeasurePolicy]). The reactions sit in a
 * horizontally scrolling strip that rests against the views when it fits and scrolls sideways
 * when it doesn't; only when the actions and views leave less than [REACTION_STRIP_MIN_WIDTH]
 * does the strip (with the views) drop to a line of its own. History: reactions used to be a
 * separate [FlowRow] above the action line, wrapping onto
 * as many lines as they needed (a single scrolling line before that had clipped the last chip
 * at the screen edge with no cue, which read as broken). Sharing one line keeps the card one
 * compact line shorter, and a post with twenty reactions is exactly as tall as one with two;
 * the strip marks its start edge with a hairline while chips are scrolled under it, so a
 * half-hidden chip reads as "more this way", and fades its end edge ([STRIP_END_FADE]) while
 * more chips wait there.
 *
 * The action items are ONE evenly spaced run from the leading edge, Threads-style: comments
 * (tappable, opens the thread) · forward (the share control, carrying the forward count) ·
 * Save. Every item is the same [ActionItem] — the same [ACTION_ICON_SIZE] line glyph, the same
 * count style, the same padding — so the eye reads one rhythm, not "stats on the left, buttons
 * on the right". The run is a [FlowRow], so at large font scales it wraps instead of clipping
 * or overlapping.
 *
 * Save shows only once the post IS saved, as its status and the way to undo it. It used to be
 * a permanent glyph on every card (before that it lived only in the "⋯" sheet), but saving is
 * rare next to reading and reacting, and that glyph took the width the reactions now use;
 * saving stays one tap away in the "⋯" and long-press menus.
 *
 * Views close the END group, after the reactions, in a fixed trailing slot OUTSIDE the
 * scrolling strip: the count is always on screen at the end edge, and the reactions take what
 * is left. Until 2026-11 views were the last item INSIDE the strip — "the tail you scroll to
 * behind many" — and on a busy post the count sat clipped at the screen edge or was missing
 * entirely, which read as broken, not as "scroll for more". History: views used to trail the
 * action run; on 2026-11-20 they briefly moved next to the time in the post header, which read
 * poorly there and crashed release builds ("LayoutNode not found in RectList": their
 * AnimatedContent count sat in a header slot that was measured but not always placed).
 *
 * Why Share / Save follow the stats instead of being pushed to the trailing edge (where they
 * sat before, behind a flexible spacer): on a post with no stats the pair floated alone at the
 * far right with an empty line to its left, and on a post with stats the spacer opened a hole
 * in the middle of the line, so the row read as two unrelated clusters. The trailing edge now
 * belongs to the reactions and views.
 *
 * Comments with no count stay hidden, including `commentCount == 0` posts that do have a
 * discussion group: Hortay only reads threads, so a bare comment glyph would invite an action
 * that lands on an empty "no comments yet" thread — and the card tap already opens it. The
 * face pile of recent commenters after the count shows only on a post without reactions: it is
 * decoration, and on a phone-width line it costs a whole reaction chip.
 *
 * Height budget: Share, Save and the comments item each reserve a 48 dp touch target
 * ([minimumInteractiveComponentSize]), which is taller than the old ~28 dp stats line. The
 * slack above the glyphs replaces the spacer that used to sit over this row, and the row
 * reports [ACTION_ROW_BOTTOM_OVERHANG] less height than it lays out so the slack under
 * the glyphs overlaps the card's own bottom padding instead of stacking on it — the card
 * grows by a few dp, not by the full touch-target delta. Horizontally the items' own padding
 * bleeds past the content edge ([bleedHorizontal]) so the first glyph lines up with the text.
 *
 * Glyph size history: the C1 pass shrank the stat glyphs to 14 dp because the weight-500
 * Material glyphs at 18/22 dp outweighed their 12 sp counts and lifted the row to the body's
 * visual level, while icon-only Save / Share needed 20 dp to read as buttons — two glyph
 * sizes on one line. The line now uses the thin `line_*` stroke family (see [Symbol]) at one
 * 20 dp size: a 1.9-stroke outline carries far less ink than a filled weight-500 glyph, so it
 * sits beside a quiet 14 sp count without the C1 problem coming back. Don't put weight-500
 * glyphs back on this line at 20 dp — that is exactly what C1 removed.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActionRow(
    views: Int,
    forwardCount: Int,
    commentCount: Int?,
    reactions: dev.lyo.hortay.data.Reactions,
    /** Faces of the latest commenters, shown only where the count opens the thread. */
    recentRepliers: ImmutableList<ReplierAvatar> = persistentListOf(),
    /** Null renders the comment count as a read-only stat (the comments anchor itself). */
    onCommentsClick: (() -> Unit)?,
    /** Whether Save / Share render at all — the same gate as the "⋯" action sheet. */
    showPostActions: Boolean = false,
    isSaved: Boolean = false,
    onSaveClick: () -> Unit = {},
    onShareClick: () -> Unit = {},
    onReactionTap: (ReactionItem) -> Unit = {},
    /**
     * Invoked when the user taps the snackbar action button for a paid (⭐)
     * reaction. The callsite already knows how to open *this specific* post in
     * Telegram (via [PostInteractions.onOpenClick] → [PostActions.openInTelegram]),
     * so ActionRow stays ignorant of post identity.
     */
    onPaidReactionOpenPost: () -> Unit = {},
    /** Picker → chip hand-off for the choose animation; see [ReactionEffectRequest]. */
    effectRequest: ReactionEffectRequest? = null,
) {
    val haptics = LocalHapticFeedback.current
    // True once this card has been on screen for a frame: a chip composed after that is a
    // reaction that arrived while the reader was looking, and it pops in. Chips present
    // when the card composes (scroll, cold start) are just drawn.
    val settled = remember { booleanArrayOf(false) }
    LaunchedEffect(Unit) { settled[0] = true }
    // `commentCount == null` = channel has no linked discussion group (comments
    // fundamentally disabled). `commentCount == 0` = group exists but no replies
    // yet. Both read as "nothing to see" to the user, so we collapse them into
    // one branch and only surface the item when the count is meaningfully > 0 —
    // mirrors the empty-state contract on CommentsScreen (no "0 replies" subtitle).
    val safeCommentCount = commentCount ?: 0
    val hasComments = safeCommentCount > 0
    if (!hasComments && views <= 0 && forwardCount <= 0 && !showPostActions && reactions.items.isEmpty()) return
    // Paid (⭐) reactions can't be cast from Hortay — sending one needs the
    // star-amount confirmation flow we don't host. Tap surfaces a snackbar
    // explaining the situation, with an action button that opens *this
    // specific* post in Telegram (via the per-post callback, routed
    // through [PostActions.openInTelegram]). The ⭐ glyph marks the chip as paid (see
    // [ReactionChip.disabled]; its count stays at full contrast); the snackbar gate keeps a
    // misclick from bouncing the user out of Hortay before they can change their mind.
    val res = LocalContext.current.resources
    val bus = dev.lyo.hortay.ui.main.LocalUserMessageBus.current
    val openTelegramLabel = res.getString(R.string.action_open_telegram)
    val paidExplainer = res.getString(R.string.reactions_paid_explainer)
    val stripState = rememberScrollState()
    val stripEdgeColor = MaterialTheme.colorScheme.outlineVariant
    // Read in composition only to install the end fade's offscreen layer while the strip
    // actually overflows; a strip that fits (the common case) stays layer-free. `maxValue`
    // is Int.MAX_VALUE until the strip's first measure — that is "unknown", not "overflows",
    // or every card would install the layer for one frame and recompose to drop it.
    val stripOverflows by remember { derivedStateOf { stripState.maxValue in 1 until Int.MAX_VALUE } }
    // One line, three slots: the action items at the start, the reactions and then the view
    // count at the end. The reactions never wrap — past the free width they scroll sideways
    // inside their own strip, so a post with twenty reactions is exactly as tall as a post with
    // two — and the views keep a fixed trailing slot that the strip never pushes off screen.
    // See [ActionLineMeasurePolicy] for how the slots share the width.
    Layout(
        modifier = Modifier
            .bleedHorizontal(ACTION_ITEM_H_PADDING)
            .fillMaxWidth()
            .smoothHeight()
            .trimBottom(ACTION_ROW_BOTTOM_OVERHANG),
        measurePolicy = ActionLineMeasurePolicy,
        contents = listOf<@Composable () -> Unit>(
        {
        FlowRow(itemVerticalAlignment = Alignment.CenterVertically) {
            if (hasComments) {
                ActionItem(
                    symbol = "line_comment",
                    count = safeCommentCount,
                    a11yLabel = pluralStringResource(R.plurals.comments_count, safeCommentCount, safeCommentCount),
                    onClick = onCommentsClick,
                    // On the comments anchor the thread is right below — no need to preview it.
                    // With reactions on the post the faces give way: they are decoration, and the
                    // ~50 dp they take is a whole reaction chip on a phone-width line.
                    trailing = if (onCommentsClick != null && recentRepliers.isNotEmpty() && reactions.items.isEmpty()) {
                        { ReplierFacePile(recentRepliers) }
                    } else null,
                )
            }
            // Forwarding is ONE item: the forward arrow carries the forward count and, where the
            // card offers actions, is the Share button. They used to be two neighbours — a
            // read-only "↗ 3" that looked tappable and was not, and a separate Share glyph —
            // which asked the reader to tell a stat from a button by trial. A count of how many
            // times a post was shared belongs on the control that shares it (Threads, X).
            if (showPostActions || forwardCount > 0) {
                val forwardsLabel = if (forwardCount > 0) {
                    pluralStringResource(R.plurals.post_forwards_count, forwardCount, forwardCount)
                } else null
                val shareLabel = if (showPostActions) stringResource(R.string.post_share) else null
                ActionItem(
                    symbol = "line_forward",
                    count = forwardCount.takeIf { it > 0 },
                    // "Share, Forwarded 3 times" on the button; the bare stat where it is one.
                    a11yLabel = listOfNotNull(shareLabel, forwardsLabel).joinToString(", "),
                    onClick = if (showPostActions) onShareClick else null,
                )
            }
            // Save shows here only once the post IS saved, as its status and the way to undo
            // it. Saving is a rare action next to reading and reacting, and it stays one tap
            // away in the "⋯" and long-press menus; a permanent glyph on every card took the
            // width the reactions now share with this line.
            if (showPostActions && isSaved) {
                val saveTint by animateColorAsState(
                    targetValue = if (isSaved) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                    label = "post-save-tint",
                )
                ActionItem(
                    symbol = "line_bookmark",
                    filled = isSaved,
                    tint = saveTint,
                    contentDescription = stringResource(if (isSaved) R.string.post_unsave else R.string.post_save),
                    onClick = {
                        // Same toggle haptic as the sheet's Save and the reaction chips.
                        haptics.performHapticFeedback(
                            if (isSaved) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn,
                        )
                        onSaveClick()
                    },
                )
            }
        }
        },
        {
        if (reactions.items.isNotEmpty()) {
            Row(
                modifier = Modifier
                    // The end edge fades out while chips wait past it, so the last visible chip
                    // slides under a soft edge just before the views slot instead of being cut
                    // by a hard line. DstIn needs an offscreen layer; it is installed only while
                    // the strip overflows. The fade eases away over the last [STRIP_END_FADE] of
                    // scroll, so the final chip ends crisp.
                    .then(
                        if (stripOverflows) {
                            Modifier
                                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                                .drawWithContent {
                                    drawContent()
                                    val fade = STRIP_END_FADE.toPx().coerceAtMost(size.width)
                                    val remaining = (stripState.maxValue - stripState.value).toFloat()
                                    val strength = (remaining / fade).coerceIn(0f, 1f)
                                    if (fade <= 0f || strength <= 0f) return@drawWithContent
                                    val rtl = layoutDirection == LayoutDirection.Rtl
                                    val solidX = if (rtl) fade else size.width - fade
                                    val edgeX = if (rtl) 0f else size.width
                                    drawRect(
                                        brush = Brush.horizontalGradient(
                                            0f to Color.Black,
                                            1f to Color.Black.copy(alpha = 1f - strength),
                                            startX = solidX,
                                            endX = edgeX,
                                        ),
                                        topLeft = Offset(minOf(solidX, edgeX), 0f),
                                        size = Size(fade, size.height),
                                        blendMode = BlendMode.DstIn,
                                    )
                                }
                        } else Modifier,
                    )
                    // A hairline at the strip's start edge while chips are scrolled under it,
                    // so a half-hidden chip reads as "more this way", not as a clipped glyph
                    // glued to the last action item.
                    .drawWithContent {
                        drawContent()
                        if (stripState.canScrollBackward) {
                            val x = if (layoutDirection == LayoutDirection.Rtl) size.width else 0f
                            val inset = (size.height - STRIP_EDGE_HEIGHT.toPx()).coerceAtLeast(0f) / 2f
                            drawLine(
                                color = stripEdgeColor,
                                start = Offset(x, inset),
                                end = Offset(x, size.height - inset),
                                strokeWidth = 1.dp.toPx(),
                            )
                        }
                    }
                    .horizontalScroll(stripState)
                    // The views slot carries its own padding (the gap before it and the end
                    // bleed); without views the last chip needs this padding to end on the
                    // content edge.
                    .padding(end = if (views > 0) 0.dp else ACTION_ITEM_H_PADDING),
                verticalAlignment = Alignment.CenterVertically,
            ) {
            // TDLib re-ranks the buckets on every update, so chips trade places while the
            // reader watches. Inside this lookahead scope each chip glides to its new slot
            // instead of teleporting. The scope is local to the chips: scrolling the feed
            // moves the scope with them and starts nothing, unlike the retired `animateItem`
            // on whole feed rows (see TimelineFeedColumn). The views slot stays outside it.
            LookaheadScope {
            val chipBounds = this
            Row(verticalAlignment = Alignment.CenterVertically) {
            // Every chip reserves a [REACTION_TOUCH_MIN_HEIGHT] touch box around its drawn
            // pill (see [ReactionChip]).
            //
            // Key each chip by its reaction-bucket identity, NOT by position. TDLib ranks
            // reaction buckets by frequency and re-orders them on every
            // UpdateMessageInteractionInfo; a positional (unkeyed) loop would then reuse a
            // chip slot that was rendering custom emoji A to render custom emoji B, and the
            // underlying Coil AsyncImage keeps painting A's already-decoded bitmap until B
            // decodes — so two different reactions momentarily render the SAME custom emoji.
            // A stable key moves composition state with the bucket instead of reusing by slot.
            reactions.items.forEach { item ->
                key(item.kind.stableKey) {
                    val isPaid = item.kind is ReactionKind.Paid
                    val tapHandler: () -> Unit = if (isPaid) {
                        {
                            bus?.post(
                                text = paidExplainer,
                                severity = dev.lyo.hortay.data.UserMessageBus.Severity.Info,
                                action = dev.lyo.hortay.data.UserMessageBus.Action.Run(
                                    label = openTelegramLabel,
                                    onClick = onPaidReactionOpenPost,
                                ),
                            )
                        }
                    } else {
                        {
                            // Toggle haptic on a real reaction add/remove — ToggleOff when
                            // un-reacting (the chip was already the user's choice), ToggleOn
                            // otherwise. Paid reactions skip this: their tap raises an
                            // explainer snackbar, not a state change.
                            haptics.performHapticFeedback(
                                if (item.isChosen) HapticFeedbackType.ToggleOff
                                else HapticFeedbackType.ToggleOn,
                            )
                            onReactionTap(item)
                        }
                    }
                    ReactionChip(
                        item,
                        modifier = Modifier
                            .padding(start = HortaySpacing.sm)
                            .animateBounds(chipBounds)
                            .popIn(animate = settled[0]),
                        onClick = tapHandler,
                        disabled = isPaid,
                        effectRequest = effectRequest,
                    )
                }
            }
            }
            }
            }
        }
        },
        {
        // Views close the end group in their own slot: read-only metadata, but always on
        // screen — the reactions scroll and fade before it, never over it. Its own
        // [ACTION_ITEM_H_PADDING] is the gap after the last chip and, at the end, the bleed
        // that puts the count on the content edge.
        if (views > 0) {
            ActionItem(
                symbol = "line_views",
                count = views,
                a11yLabel = pluralStringResource(R.plurals.post_views_count, views, views),
            )
        }
        },
        ),
    )
}

/** Width of the soft fade at the reaction strip's end edge while more chips wait past it. */
private val STRIP_END_FADE = 20.dp

/** Height of the hairline that marks the end strip's start edge while it is scrolled. */
private val STRIP_EDGE_HEIGHT = 16.dp

/** Below this free width the reaction strip (with the views) moves to its own line instead of a sliver. */
private val REACTION_STRIP_MIN_WIDTH = 96.dp

/**
 * Lays out the post's action line from three slots: the action items (first content) at the
 * start, the optional reaction strip (second) and the optional view count (third) at the end.
 * Every child is always placed when present — keep it that way: the strip holds lookahead-
 * animated chips and the views an AnimatedContent count, which crash when measured but left
 * unplaced. The actions and the views take the width they need, measured first, so neither
 * is ever clipped; the strip gets the rest, scrolls inside it, and sits right before the views
 * when it is narrower than that, so the groups are separated by free space instead of a
 * divider. When that leaves less than [REACTION_STRIP_MIN_WIDTH] (font scale 2.0, long
 * counts) the strip and the views take a full line of their own under the actions, views still
 * at the end edge. With no action items the strip starts at the content edge.
 */
private val ActionLineMeasurePolicy = MultiContentMeasurePolicy { (actionMeasurables, stripMeasurables, viewMeasurables), constraints ->
    val loose = constraints.copy(minWidth = 0, minHeight = 0)
    val maxWidth = constraints.maxWidth
    val actions = actionMeasurables.firstOrNull()?.measure(loose)
    val views = viewMeasurables.firstOrNull()?.measure(loose)
    val stripMeasurable = stripMeasurables.firstOrNull()
    val actionsWidth = actions?.width ?: 0
    val actionsHeight = actions?.height ?: 0
    val viewsWidth = views?.width ?: 0
    val viewsHeight = views?.height ?: 0
    val free = maxWidth - actionsWidth - viewsWidth
    val sameLine = actionsWidth == 0 ||
        free >= (if (stripMeasurable != null) REACTION_STRIP_MIN_WIDTH.roundToPx() else 0)
    val strip = stripMeasurable?.measure(
        loose.copy(maxWidth = (if (sameLine) free else maxWidth - viewsWidth).coerceAtLeast(0)),
    )
    val stripWidth = strip?.width ?: 0
    val stripHeight = strip?.height ?: 0
    val endLineHeight = maxOf(stripHeight, viewsHeight)
    val height = if (sameLine) maxOf(actionsHeight, endLineHeight) else actionsHeight + endLineHeight
    layout(maxWidth, height) {
        val viewsX = maxWidth - viewsWidth
        if (sameLine) {
            actions?.placeRelative(0, (height - actionsHeight) / 2)
            val stripX = if (actionsWidth == 0) 0 else viewsX - stripWidth
            strip?.placeRelative(stripX, (height - stripHeight) / 2)
            views?.placeRelative(viewsX, (height - viewsHeight) / 2)
        } else {
            actions?.placeRelative(0, 0)
            strip?.placeRelative(0, actionsHeight + (endLineHeight - stripHeight) / 2)
            views?.placeRelative(viewsX, actionsHeight + (endLineHeight - viewsHeight) / 2)
        }
    }
}

/**
 * Widens the content by [bleed] on both sides and centres it back, so children whose padding
 * is invisible touch slack line their visible glyphs up with the surrounding content edge
 * (the action line), or a scrolling strip clips at the host's edge instead of the content
 * inset (the album row, see [AlbumRow]). Reports the original width; `placeRelative` keeps
 * the bleed symmetric in RTL. Nothing is clipped here — the bled area must be the parent's own
 * padding, not a neighbour.
 */
internal fun Modifier.bleedHorizontal(bleed: Dp): Modifier = layout { measurable, constraints ->
    val bleedPx = bleed.roundToPx()
    val widened = if (constraints.hasBoundedWidth) {
        constraints.copy(
            minWidth = constraints.minWidth + bleedPx * 2,
            maxWidth = constraints.maxWidth + bleedPx * 2,
        )
    } else constraints
    val placeable = measurable.measure(widened)
    val width = (placeable.width - bleedPx * 2).coerceIn(constraints.minWidth, constraints.maxWidth)
    layout(width, placeable.height) {
        placeable.placeRelative(-bleedPx, 0)
    }
}

/**
 * Lays the content out at full height but reports [trim] less, so the bottom [trim] of it
 * (invisible touch-target slack) overlaps whatever padding follows instead of adding to the
 * card height. Placement is unchanged; nothing is clipped.
 */
private fun Modifier.trimBottom(trim: Dp): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val trimPx = trim.roundToPx().coerceIn(0, placeable.height)
    layout(placeable.width, placeable.height - trimPx) {
        placeable.placeRelative(0, 0)
    }
}

/**
 * Touch slack above and below the card's one-line inline affordances — the "Also covered by"
 * line, the translation chip and the "Forwarded from" fallback chip. A 16–20 dp line grows to a
 * 28–32 dp target through [overhangVertical], so nothing moves: the slack lands on the spacing
 * around the line (the card's top padding, the 6 dp gap under the header, the 8 dp spacers),
 * never on a neighbour's own target. Don't raise it past the smallest of those gaps (6 dp).
 */
private val INLINE_LINE_TOUCH_SLOP = 6.dp

/**
 * One item of the post's action line: a [ACTION_ICON_SIZE] line glyph with an optional count
 * after it.
 *
 * [a11yLabel] is the item's whole spoken name ("4 comments", "Share, Forwarded 3 times",
 * "2534 views"): the glyph and the compact count ("2.5K") are hidden from screen readers under
 * it, since on their own TalkBack announced a bare "4, button" or "2.5K". The label sits on the
 * item's merged node, so a tappable item keeps its Button role and click action. Without a
 * label the glyph's [contentDescription] and the count are read as before. Tappable items (comments, Save, Share) get a 48 dp touch target and a pill ripple;
 * read-only stats (views at the end of the line, the comment count on the comments anchor, the
 * forward count on a card without actions) are the same shape without a click, so the whole line
 * shares one rhythm. Every item carries [ACTION_ITEM_H_PADDING] on both sides — that padding
 * IS the spacing between items (no extra arrangement gap), which keeps the visible gap between
 * neighbouring glyph groups even whether an item is tappable or not.
 */
@Composable
private fun ActionItem(
    symbol: String,
    /** Raw count; formatted here so the roll knows which way the number moved. */
    count: Int? = null,
    onClick: (() -> Unit)? = null,
    contentDescription: String? = null,
    a11yLabel: String? = null,
    filled: Boolean = false,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    /** Optional content after the count (the commenters' face pile). */
    trailing: (@Composable () -> Unit)? = null,
) {
    val shape = HortayExpressive.Pill.asComposeShape()
    val label = a11yLabel?.takeIf { it.isNotEmpty() }
    // `this.contentDescription` below: the plain name would resolve to this function's own
    // `contentDescription` parameter, not the semantics property.
    Row(
        modifier = if (onClick != null) {
            // The M3 IconButton recipe: minimum touch size first, then shape + clickable.
            Modifier
                .minimumInteractiveComponentSize()
                .then(if (label != null) Modifier.semantics { this.contentDescription = label } else Modifier)
                .clip(shape)
                .clickable(role = Role.Button, onClick = onClick)
        } else if (label != null) {
            Modifier.semantics(mergeDescendants = true) { this.contentDescription = label }
        } else Modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .then(if (label != null) Modifier.clearAndSetSemantics {} else Modifier)
                .padding(horizontal = ACTION_ITEM_H_PADDING, vertical = HortaySpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol(
                name = symbol,
                contentDescription = contentDescription,
                tint = tint,
                size = ACTION_ICON_SIZE,
                filled = filled,
            )
            if (count != null) {
                Spacer(Modifier.width(HortaySpacing.xs))
                // C2 — tabular figures so a view-count tick never reflows the item width
                // and shifts its neighbours; the new value rolls in (see [RollingCount]).
                RollingCount(
                    value = count,
                    text = formatViews(count),
                    style = MaterialTheme.typography.bodyMedium.tabularFigures(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (trailing != null) {
                Spacer(Modifier.width(HortaySpacing.sm))
                trailing()
            }
        }
    }
}

/**
 * Overlapping faces of a post's latest commenters, after the comment count: a thread with
 * people in it reads as a conversation, not as a number. Decorative — the count next to it
 * is what a screen reader announces. Each face sits on a ring in the page colour so the
 * overlap stays legible on any avatar.
 */
@Composable
internal fun ReplierFacePile(
    repliers: ImmutableList<ReplierAvatar>,
    modifier: Modifier = Modifier,
    faceSize: Dp = REPLIER_FACE_SIZE,
    step: Dp = REPLIER_FACE_STEP,
    /** Ring around each face; pass the colour of the surface the pile sits on. */
    ringColor: Color = MaterialTheme.colorScheme.background,
) {
    AvatarStack(count = repliers.size, faceSize = faceSize, step = step, ringColor = ringColor, modifier = modifier) { i ->
        val replier = repliers[i]
        StackedAvatar(
            name = replier.name,
            thumb = replier.thumb,
            fileId = replier.fileId,
            remoteUrl = null,
            faceSize = faceSize,
            nameColor = replier.nameColor,
        )
    }
}

/**
 * The one overlapping-avatar stack of the post card — the commenters' faces after the comment
 * count, the reactors' faces in a group reaction chip, and the channels on the "Forwarded by" /
 * "Also covered by" line all draw through it, so they share the ring, the overlap and the
 * initial-letter fallback. [count] faces, [step] apart at their leading edges (the rest
 * overlaps), each on an [AVATAR_STACK_RING] ring of [ringColor] that keeps the overlap legible
 * on any photo. [face] draws face `i`, normally a [StackedAvatar] of the same [faceSize].
 */
@Composable
private fun AvatarStack(
    count: Int,
    faceSize: Dp,
    step: Dp,
    ringColor: Color,
    modifier: Modifier = Modifier,
    face: @Composable (index: Int) -> Unit,
) {
    Box(modifier) {
        repeat(count) { i ->
            Box(
                modifier = Modifier
                    .padding(start = step * i)
                    .size(faceSize)
                    .clip(CircleShape)
                    .background(ringColor)
                    .padding(AVATAR_STACK_RING),
            ) {
                face(i)
            }
        }
    }
}

/**
 * A face inside an [AvatarStack] of [faceSize]: the avatar fills the ring's inside, and its
 * initial-letter fallback uses `labelSmall` — a 20 dp face cannot hold the 16 sp default.
 */
@Composable
private fun StackedAvatar(
    name: String,
    thumb: ByteArray?,
    fileId: Int?,
    remoteUrl: String?,
    faceSize: Dp,
    nameColor: PeerNameColor? = null,
    peerId: Long? = null,
) {
    TdAvatar(
        name = name,
        thumb = thumb,
        fileId = fileId,
        remoteUrl = remoteUrl,
        size = faceSize - AVATAR_STACK_RING * 2,
        textStyle = MaterialTheme.typography.labelSmall,
        nameColor = nameColor,
        peerId = peerId,
    )
}

/** Width of the page-coloured ring around each face of an [AvatarStack]. */
private val AVATAR_STACK_RING = 1.5.dp

private val REPLIER_FACE_SIZE = 22.dp

/** Distance between neighbouring faces' leading edges — the rest overlaps. */
private val REPLIER_FACE_STEP = 15.dp

/** Glyph size of every item on the action line (line family, see [ActionRow]). */
private val ACTION_ICON_SIZE = 20.dp

/**
 * Horizontal padding of each action-line item: half the visible gap between neighbouring
 * glyph groups (12 + 12 = 24 dp, the Threads spacing), bled past the content edge at the ends.
 */
private val ACTION_ITEM_H_PADDING = HortaySpacing.md

/**
 * Touch-target slack under the action line's glyphs that overlaps the card's bottom
 * padding instead of growing the card (see [ActionRow] and [trimBottom]).
 */
private val ACTION_ROW_BOTTOM_OVERHANG = 6.dp

/**
 * Drawn size of a reaction chip's glyph — Telegram artwork, system emoji, custom emoji and the
 * paid ⭐ alike. Equal to [ACTION_ICON_SIZE]: the chips share the action line with the line
 * glyphs, and at the old ~17 dp they read a size smaller than their neighbours. A fixed dp
 * like the action glyphs, not sp; the count beside it still follows the font scale.
 */
private val REACTION_GLYPH_SIZE = ACTION_ICON_SIZE

/** The paid reaction's glyph in a chip (Telegram's star). */
private const val PAID_REACTION_GLYPH = "⭐"

/** Reactor faces inside a group reaction chip, sized to the glyph beside them. */
private val REACTION_FACE_SIZE = REACTION_GLYPH_SIZE

/**
 * Leading-edge distance between neighbouring faces in a reaction chip — the rest overlaps.
 * Two thirds of a face, so the overlap keeps its proportion whatever the face size.
 */
private val REACTION_FACE_STEP = REACTION_FACE_SIZE * 2 / 3

/** Minimum touch height of a reaction chip; the drawn pill stays its own (smaller) size. */
private val REACTION_TOUCH_MIN_HEIGHT = 40.dp

/**
 * Reaction chip — industry-canonical "pill stadium with emoji + count" structure.
 * Telegram, Discord, Slack, Reddit, iMessage all use the same primitive: a single
 * rounded container with the emoji glyph followed by its count. M3 Expressive's
 * contribution is the **three-state corner-radius morph** that gives the chip
 * tactile feedback without breaking the familiar layout:
 *
 *   - **Rest**: 14 dp corners — soft rounded rectangle.
 *   - **Pressed**: 6 dp corners — squishes inward when the user holds, the
 *     compressed-under-thumb tactile cue documented in M3 Expressive's
 *     interaction-states spec.
 *   - **Selected (own reaction)**: 24 dp corners — fully pill-rounded, the
 *     persistent "this one is yours" affordance. Container also crossfades to
 *     `primaryContainer` with a `primary` hairline.
 *
 * The morph rides the quiet motion tier (see [ReactionChipMorph]): the chip repeats on every
 * card, so it settles without the expressive bounce.
 *
 * Fill discipline (visual-polish pass): the resting chip is a faint ghost — a translucent
 * `surfaceContainerHigh` wash with no outline — NOT an opaque `surfaceContainer` fill. A solid
 * grey pill under every reaction of every post was the single largest contributor to the
 * feed's "tonal soup" — with ~3 chips per card nothing else could read as interactive. Faint
 * wash at rest / tonal fill plus hairline when chosen restores the figure-ground split:
 * `primaryContainer` now means exactly one thing in the feed — "yours". The long-press
 * picker marks a reaction the reader already cast with the same `primaryContainer` (see
 * [ReactionPickerTarget]), so "yours" is one colour on both surfaces.
 *
 * Cookie/Burst/Heart polygons were considered but Google's Expressive guidance
 * reserves them for 1:1 elements (FAB, IconButton, avatar, hero badge).
 * Non-uniformly scaling them to a wide chip deforms the character ridges into
 * elongated ovals — corner-radius morph on a stadium stays canonical at any
 * aspect, including 3-digit counts.
 */
@Composable
internal fun ReactionChip(
    item: ReactionItem,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    /**
     * Render the chip as informational rather than active. Currently used for
     * paid (⭐) reactions, which Hortay can't dispatch — the chip remains tappable
     * (the tap raises an explainer snackbar with "Open Telegram"). Its content is NOT
     * dimmed: it used to be drawn at [HortayAlpha.FAINT], which put the star total under
     * 3:1 on a control that still answers a tap; the ⭐ glyph itself marks it as paid.
     */
    disabled: Boolean = false,
    /**
     * Picker → chip hand-off: when it names this chip's reaction and the reaction reads as
     * chosen, the chip plays the choose animation once (see [ReactionEffectRequest]).
     */
    effectRequest: ReactionEffectRequest? = null,
    /**
     * Group reactions (comments): draw the senders' faces instead of the count when
     * [showsSenderFaces] says every sender is known. Off on channel posts, whose reactions are
     * anonymous, so feed chips never change. The swap is a plain composition `if` inside the
     * pill — both branches are always placed — and the pill eases its width between them.
     */
    showSenderFaces: Boolean = false,
    /** Long-press on the chip ("who reacted"); null keeps the chip tap-only. */
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
) {
    // Choose animation (Telegram's centre + around one-shot, see [ReactionEmojiGlyph]).
    // Incremented ONLY by the user's own action — a tap that turns this reaction chosen,
    // or a picker request for it — never by an incoming reaction update, which can flip
    // `isChosen` (another device) but goes through neither path. Lives in `remember`, so
    // a chip entering composition (scroll-back, recycled item, new bucket) starts at 0
    // and plays nothing.
    var chooseEffectTrigger by remember { mutableIntStateOf(0) }
    val isUnicode = item.kind is ReactionKind.Emoji
    if (effectRequest != null && isUnicode) {
        val itemKey = item.kind.stableKey
        val requested by remember(effectRequest, itemKey) {
            derivedStateOf { effectRequest.key == itemKey }
        }
        // Composed only while a request names this chip, so a resting chip runs no effect.
        if (requested) {
            LaunchedEffect(item.isChosen) {
                if (item.isChosen) {
                    chooseEffectTrigger++
                    effectRequest.consume()
                }
            }
        }
    }
    val chipClick: (() -> Unit)? = onClick?.let { click ->
        {
            if (isUnicode && !disabled && !item.isChosen) chooseEffectTrigger++
            click()
        }
    }
    val interactionSource = remember { MutableInteractionSource() }
    // One holder for the chip's two animated values (corner radius, chosen-colour progress),
    // driven by ONE effect and read in the draw phase — see [ReactionChipMorph].
    val morph = remember { ReactionChipMorph(chosen = item.isChosen) }
    val chosenNow by rememberUpdatedState(item.isChosen)
    val cornerSpec = HortayMotion.quietSpatial<Dp>()
    val colourSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    LaunchedEffect(morph, interactionSource) {
        morph.drive(interactionSource, chosen = { chosenNow }, cornerSpec = cornerSpec, colourSpec = colourSpec)
    }
    val restContainer = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = HortayAlpha.FAINT)
    val chosenContainer = MaterialTheme.colorScheme.primaryContainer
    val chosenBorder = MaterialTheme.colorScheme.primary.copy(alpha = HortayAlpha.QUIET)
    val restCount = MaterialTheme.colorScheme.onSurfaceVariant
    val chosenCount = MaterialTheme.colorScheme.onPrimaryContainer
    val countColor = remember(morph, restCount, chosenCount) {
        ColorProducer { lerp(restCount, chosenCount, morph.progress) }
    }
    // The N5 micro-burst (a generic particle spray on choose) was tried here and removed:
    // the particles flew outside the chip bounds by design and read as a rendering glitch
    // ("a stray piece of the digit above the button"), not celebration. What plays now is
    // Telegram's own reaction artwork (centre + around animation, see [ReactionEmojiGlyph]),
    // owner-requested to match the Telegram app: only on the user's own choose, only with
    // the Telegram emoji style, never under reduced motion, centred on the glyph. That is
    // why the pill no longer clips its content — the shape clip moved to the ripple layer,
    // so the burst can draw past the pill. Don't add other unclipped overlays here.
    //
    // Touch box vs drawn pill: the pill draws 30 dp tall (5 + the 20 dp glyph + 5), too small a target in a tight
    // row of neighbours (the scrolling strip on the action line, the comment rows). The clickable sits on an outer box at least
    // [REACTION_TOUCH_MIN_HEIGHT] tall with the pill centred inside; the press ripple is
    // re-attached to the pill itself via [indication] on the SAME interactionSource, so the
    // ripple and the corner morph still trace the pill, not the invisible touch box.
    val pillIndication = LocalIndication.current
    Box(
        modifier = if (chipClick != null) {
            modifier
                .heightIn(min = REACTION_TOUCH_MIN_HEIGHT)
                .semantics { selected = item.isChosen }
                .combinedClickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    onLongClickLabel = onLongClickLabel,
                    onLongClick = onLongClick,
                    onClick = chipClick,
                )
        } else modifier,
        contentAlignment = Alignment.Center,
    ) {
        // The pill: shape-aware background + border, NO content clip (see the burst note
        // above). The ripple keeps the pill shape through its own clipped layer, drawn
        // after the content exactly as the old `clip + indication` chain drew it.
        Box(
            modifier = Modifier.drawWithContent {
                // What `.background(container, shape).border(1.dp, borderColor, shape)` drew —
                // the fill under the content, the hairline over it — with the animated corner
                // and colours read here, so a press or a chosen flip repaints the pill without
                // recomposing the chip on every frame.
                val p = morph.progress
                val radius = morph.cornerPx(this)
                drawRoundRect(color = lerp(restContainer, chosenContainer, p), cornerRadius = CornerRadius(radius))
                drawContent()
                if (p > 0f) {
                    val stroke = 1.dp.toPx()
                    val half = stroke / 2f
                    drawRoundRect(
                        color = lerp(Color.Transparent, chosenBorder, p),
                        topLeft = Offset(half, half),
                        size = Size(size.width - stroke, size.height - stroke),
                        cornerRadius = CornerRadius((radius - half).coerceAtLeast(0f)),
                        style = Stroke(stroke),
                    )
                }
            },
        ) {
            Row(
                modifier = Modifier
                    .padding(horizontal = 8.dp, vertical = 5.dp)
                    .then(
                        if (showSenderFaces) {
                            Modifier.animateContentSize(HortayMotion.quietSpatial())
                        } else Modifier,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Every kind draws in one [REACTION_GLYPH_SIZE] box. For an emoji the box is
                // also what the choose animation scales from (centre 2×, burst 3×, centred on
                // it), so the effect grows with the glyph and stays centred.
                // Text glyphs (the emoji fallback under the artwork, the paid ⭐) are drawn
                // fitted to the box ([fittedEmoji]): vendor emoji fonts differ too much in ink
                // size for any font size to land on [REACTION_GLYPH_SIZE] everywhere.
                when (val k = item.kind) {
                    is ReactionKind.Emoji -> ReactionEmojiGlyph(
                        emoji = k.text,
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.size(REACTION_GLYPH_SIZE),
                        chooseEffectTrigger = chooseEffectTrigger,
                        fitTextToBox = true,
                    )
                    // A custom emoji has no text to speak; without a name TalkBack read the
                    // chip as a bare count ("5, button").
                    is ReactionKind.CustomEmoji -> CustomEmojiInlineView(
                        customEmojiId = k.customEmojiId,
                        modifier = Modifier.size(REACTION_GLYPH_SIZE),
                        // Read in composition (the view takes a plain colour), so only a custom
                        // emoji chip recomposes while its chosen crossfade runs.
                        tintColor = lerp(MaterialTheme.colorScheme.onSurface, chosenCount, morph.progress),
                        contentDescription = stringResource(R.string.post_reaction_custom),
                    )
                    // Paid star reaction — Telegram renders a small ⭐ pill, no count
                    // separator needed because the count is already the star total.
                    is ReactionKind.Paid -> Spacer(
                        Modifier
                            .size(REACTION_GLYPH_SIZE)
                            .semantics { contentDescription = PAID_REACTION_GLYPH }
                            .fittedEmoji(PAID_REACTION_GLYPH),
                    )
                }
                Spacer(Modifier.width(5.dp))
                val faces = if (showSenderFaces && item.showsSenderFaces()) {
                    remember(item.recentSenders) {
                        item.recentSenders.mapNotNull { it.face }.toImmutableList()
                    }
                } else null
                if (faces != null) {
                    // Telegram's group chip: a few reactors' faces stand in for "1"–"3". The count
                    // stays the spoken value; the faces are decoration with no click of their own.
                    val countText = formatViews(item.count)
                    ReplierFacePile(
                        repliers = faces,
                        faceSize = REACTION_FACE_SIZE,
                        step = REACTION_FACE_STEP,
                        ringColor = if (item.isChosen) lerp(restContainer, chosenContainer, morph.progress)
                        else MaterialTheme.colorScheme.background,
                        modifier = Modifier.clearAndSetSemantics { contentDescription = countText },
                    )
                } else {
                    // The count rolls to its new value; see [RollingCount].
                    RollingCount(
                        value = item.count,
                        text = formatViews(item.count),
                        style = MaterialTheme.typography.labelMedium.tabularFigures(),
                        color = restCount,
                        colorProducer = countColor,
                    )
                }
            }
            if (chipClick != null) {
                Box(
                    Modifier
                        .matchParentSize()
                        // `clip(shape)` with the animated corner read in the layer block.
                        .graphicsLayer {
                            shape = RoundedCornerShape(morph.corner.value)
                            clip = true
                        }
                        .indication(interactionSource, pillIndication),
                )
            }
        }
    }
}

/**
 * The reaction chip's animated state: the corner radius (rest / pressed / chosen, quiet spatial
 * spring) and the chosen-colour progress (0 = resting ghost, 1 = chosen; effects spring) that the
 * fill, the hairline, the count and a custom emoji's tint are interpolated from.
 *
 * It replaces `rememberPressedSelectedCornerRadius` plus four `animateColorAsState`: six
 * animation effects and as many state reads in composition per chip, on every chip of every
 * card, so a press or a chosen flip recomposed the chip on each frame. Here ONE effect drives
 * both values ([drive]) and the chip reads them in its draw and layer blocks. The targets and
 * specs are the ones those helpers used (press wins over chosen, as in M3E SplitButton), and
 * the colours are interpolated the way `animateColorAsState` does (`lerp` runs in Oklab, the
 * colour converter's space), so the motion on screen is unchanged.
 */
@Stable
private class ReactionChipMorph(chosen: Boolean) {
    val corner = Animatable(cornerTarget(pressed = false, chosen = chosen), Dp.VectorConverter)
    private val chosenProgress = Animatable(if (chosen) 1f else 0f)

    /** Chosen-colour progress, clamped for colour interpolation. Read it in draw / layer blocks. */
    val progress: Float get() = chosenProgress.value.coerceIn(0f, 1f)

    /** The corner radius in px, clamped the way [RoundedCornerShape] clamps it. */
    fun cornerPx(scope: DrawScope): Float = with(scope) {
        corner.value.toPx().coerceIn(0f, size.minDimension / 2f)
    }

    suspend fun drive(
        interactions: InteractionSource,
        chosen: () -> Boolean,
        cornerSpec: FiniteAnimationSpec<Dp>,
        colourSpec: FiniteAnimationSpec<Float>,
    ) = coroutineScope {
        // Own record of the last targets: an animation launched but not started yet has not
        // updated the animatable's targetValue, so comparing against that could skip a retarget.
        var cornerGoal = corner.value
        var colourGoal = chosenProgress.value
        var pressed = false
        fun retargetCorner() {
            val goal = cornerTarget(pressed, chosen())
            if (goal == cornerGoal) return
            cornerGoal = goal
            launch { corner.animateTo(goal, cornerSpec) }
        }
        launch {
            // collectIsPressedAsState's bookkeeping.
            val presses = ArrayList<PressInteraction.Press>()
            interactions.interactions.collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> presses.add(interaction)
                    is PressInteraction.Release -> presses.remove(interaction.press)
                    is PressInteraction.Cancel -> presses.remove(interaction.press)
                }
                val now = presses.isNotEmpty()
                if (now != pressed) {
                    pressed = now
                    retargetCorner()
                }
            }
        }
        snapshotFlow { chosen() }.collect { isChosen ->
            retargetCorner()
            val goal = if (isChosen) 1f else 0f
            if (goal != colourGoal) {
                colourGoal = goal
                launch { chosenProgress.animateTo(goal, colourSpec) }
            }
        }
    }

    private companion object {
        val REST = 14.dp
        val PRESSED = 6.dp
        val CHOSEN = 24.dp

        fun cornerTarget(pressed: Boolean, chosen: Boolean): Dp = when {
            pressed -> PRESSED
            chosen -> CHOSEN
            else -> REST
        }
    }
}

/**
 * The post's long-press / "⋯" menu: the reaction capsule above the post and a compact
 * card of actions below it, both anchored to the card (see [AnchoredContextMenu]).
 *
 * Deliberately no Comments action and no filled button group: tapping the card already
 * opens the thread, and two filled buttons on top of the list outweighed everything else in
 * the menu. Save, Share and Copy link lead instead as one row of quiet tonal tiles
 * ([ContextMenuTiles]) — the most-used actions, in a third of the height three rows took.
 * "Share screenshot" follows them as the first row: it shares the menu's own snapshot of the
 * card — the post alone, with no menu, blur or unread strip — as a PNG, and is hidden where
 * the channel forbids saving its content, like Copy and Select text.
 * The destructive Report keeps a divider of its own at the bottom.
 */
@Composable
private fun PostContextMenu(
    post: TimelinePost,
    anchor: ContextMenuAnchor,
    interactions: PostInteractions,
    effectRequest: ReactionEffectRequest,
    screenshotScope: CoroutineScope,
    onSelectText: () -> Unit,
    onSummarize: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val context = LocalContext.current
    // The shared picture sits on the colour the feed does, a little padding around the post.
    val backing = MaterialTheme.colorScheme.background.toArgb()
    val screenshotPadding = with(LocalDensity.current) { SCREENSHOT_PADDING.roundToPx() }
    val isBookmarked = interactions.isBookmarked(post)
    // Available reactions are fetched once when the menu opens (a single on-demand RPC;
    // empty in guest mode → no capsule).
    var available by remember(post.id) { mutableStateOf<List<ReactionKind>>(emptyList()) }
    LaunchedEffect(post.id) { available = interactions.availableReactions(post) }
    val chosenKeys = remember(post.reactions) {
        post.reactions.items.filter { it.isChosen }.map { it.kind.stableKey }.toSet()
    }

    AnchoredContextMenu(
        anchor = anchor,
        onDismiss = onDismiss,
        header = {
            if (available.isNotEmpty()) {
                ContextMenuCapsule {
                    ReactionPickerStrip(
                        reactions = available,
                        chosenKeys = chosenKeys,
                        onPick = { kind ->
                            val already = kind.stableKey in chosenKeys
                            haptics.performHapticFeedback(
                                if (already) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn,
                            )
                            // Choosing (not retracting) plays the choose animation on the
                            // card's chip once the optimistic flip shows it as chosen.
                            if (!already) effectRequest.request(kind)
                            close {
                                interactions.onReactionToggle(post, ReactionItem(kind, count = 0, isChosen = already))
                            }
                        },
                    )
                }
            }
        },
        actions = {
            ContextMenuCard {
                // Save · Share · Copy link — the three actions readers reach for most — lead
                // as one row of tiles; the tile row turns back into rows on its own when only
                // one is wired or the labels don't fit (see [ContextMenuTiles]).
                val saveShort = stringResource(if (isBookmarked) R.string.post_action_saved_short else R.string.post_action_save_short)
                val saveLong = stringResource(if (isBookmarked) R.string.post_unsave else R.string.post_save)
                val shareLabel = stringResource(R.string.post_share)
                val linkShort = stringResource(R.string.post_action_link_short)
                val linkLong = stringResource(R.string.link_action_copy)
                val onCopyLink = interactions.onCopyLinkClick
                val tiles = buildList {
                    add(
                        ContextMenuTile(
                            symbol = "bookmark",
                            label = saveShort,
                            longLabel = saveLong,
                            selected = isBookmarked,
                            onClick = {
                                haptics.performHapticFeedback(
                                    if (isBookmarked) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn,
                                )
                                close { interactions.onBookmarkClick(post) }
                            },
                        ),
                    )
                    add(
                        ContextMenuTile(
                            symbol = "share",
                            label = shareLabel,
                            longLabel = shareLabel,
                            onClick = { close { interactions.onShareClick(post) } },
                        ),
                    )
                    if (onCopyLink != null) {
                        add(
                            ContextMenuTile(
                                symbol = "link",
                                label = linkShort,
                                longLabel = linkLong,
                                onClick = { close { onCopyLink(post) } },
                            ),
                        )
                    }
                }
                ContextMenuTiles(tiles)
                val screenshot = anchorSnapshot
                if (screenshot != null && !post.protectedContent) {
                    ContextMenuItem(
                        symbol = "image",
                        label = stringResource(R.string.post_share_screenshot),
                        onClick = {
                            close {
                                screenshotScope.launch {
                                    sharePostScreenshot(context, screenshot, backing, screenshotPadding)
                                }
                            }
                        },
                    )
                }
                ContextMenuItem(
                    symbol = "open_in_new",
                    label = stringResource(R.string.post_open_telegram),
                    onClick = { close { interactions.onOpenClick(post) } },
                )
                val hasText = post.content.captionPlain.isNotBlank()
                if (hasText || onSummarize != null) ContextMenuDivider()
                if (hasText) {
                    // A protected chat forbids copying the text: hide both ways to copy it.
                    if (!post.protectedContent) {
                        ContextMenuItem(
                            symbol = "content_copy",
                            label = stringResource(R.string.post_copy_text),
                            onClick = { close { interactions.onCopyClick(post) } },
                        )
                        ContextMenuItem(
                            symbol = "description",
                            label = stringResource(R.string.post_select_text),
                            onClick = { close { onSelectText() } },
                        )
                    }
                    if (interactions.translateEnabled) {
                        val translated = interactions.isTranslated(post)
                        ContextMenuItem(
                            symbol = "translate",
                            label = stringResource(if (translated) R.string.post_show_original else R.string.post_translate),
                            onClick = {
                                close {
                                    if (translated) interactions.onClearTranslationClick(post)
                                    else interactions.onTranslateClick(post)
                                }
                            },
                        )
                    }
                }
                if (onSummarize != null) {
                    ContextMenuItem(
                        symbol = "lightbulb",
                        label = stringResource(R.string.post_summarize),
                        onClick = { close { onSummarize() } },
                    )
                }
                val onHideChannel = interactions.onHideChannelClick
                val canReport = interactions.canReport(post)
                if (onHideChannel != null || canReport) ContextMenuDivider()
                if (onHideChannel != null) {
                    ContextMenuItem(
                        symbol = "visibility_off",
                        label = stringResource(R.string.post_hide_channel),
                        onClick = { close { onHideChannel(post) } },
                    )
                }
                if (canReport) {
                    ContextMenuItem(
                        symbol = "flag",
                        label = stringResource(R.string.report_action),
                        destructive = true,
                        onClick = { close { interactions.onReportClick(post) } },
                    )
                }
            }
        },
    )
}

/**
 * "Select text" sheet — renders the post's caption inside a [SelectionContainer] with no
 * surrounding long-press gesture, so the system text toolbar (Copy / Select all / Share)
 * works uncontested. Opened from the action sheet's "Select text" item; this is how the
 * feed reconciles "long-press = action menu" with "let me select part of the text".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectTextSheet(post: TimelinePost, onDismiss: () -> Unit) {
    val sheetState = rememberExpandedSheetState()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
            SelectionContainer {
                Text(
                    text = post.content.captionPlain,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier
                        .padding(horizontal = 24.dp)
                        .padding(bottom = 40.dp),
                )
            }
        }
    }
}

/**
 * Telegram-style reaction picker. Collapsed it is one row: the leading reactions (TDLib's
 * top ones come first in [reactions]) and, when there are more than fit, an expand button
 * in the last slot. Expanded it is a grid of every available reaction on the same column
 * rhythm, scrolling inside a capped height — no sideways scrolling to hunt through.
 *
 * Reactions the user already cast read as "selected" (a primaryContainer disc — the same
 * "yours" colour as a chosen [ReactionChip]); the rest are bare emoji on the menu capsule the
 * strip is hosted in. Tapping casts (or retracts) via the same optimistic
 * [PostInteractions.onReactionToggle] path the inline chips use. The emoji glyph itself
 * is the screen-reader label for unicode reactions; custom-emoji targets are named
 * "Custom reaction", as the chips are, and a cast one carries the selected state.
 */
@Composable
internal fun ReactionPickerStrip(
    reactions: List<ReactionKind>,
    chosenKeys: Set<String>,
    onPick: (ReactionKind) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 4.dp)
            .animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()),
    ) {
        val perRow = ((maxWidth + REACTION_SLOT_GAP) / (REACTION_SLOT + REACTION_SLOT_GAP))
            .toInt()
            .coerceAtLeast(2)
        val overflows = reactions.size > perRow
        if (expanded) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(perRow),
                modifier = Modifier.fillMaxWidth().heightIn(max = REACTION_SLOT * REACTION_GRID_MAX_ROWS),
                horizontalArrangement = Arrangement.spacedBy(REACTION_SLOT_GAP),
                verticalArrangement = Arrangement.spacedBy(REACTION_SLOT_GAP),
            ) {
                items(reactions, key = { it.stableKey }) { kind ->
                    Box(contentAlignment = Alignment.Center) {
                        ReactionPickerTarget(
                            kind = kind,
                            chosen = kind.stableKey in chosenKeys,
                            appearOrder = NO_APPEAR,
                            onPick = onPick,
                        )
                    }
                }
            }
        } else {
            val shown = if (overflows) reactions.take(perRow - 1) else reactions
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(REACTION_SLOT_GAP),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                shown.forEachIndexed { index, kind ->
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        ReactionPickerTarget(
                            kind = kind,
                            chosen = kind.stableKey in chosenKeys,
                            // Pops in as the strip opens, staggered left to right.
                            appearOrder = index,
                            onPick = onPick,
                        )
                    }
                }
                if (overflows) {
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Box(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(REACTION_DISC)
                                .clip(CircleShape)
                                .clickable(role = Role.Button) { expanded = true },
                            contentAlignment = Alignment.Center,
                        ) {
                            Symbol(
                                name = "keyboard_arrow_down",
                                contentDescription = stringResource(R.string.reaction_picker_more),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    // Keep a short list on the same column rhythm instead of stretching it.
                    repeat(perRow - shown.size) { Spacer(modifier = Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun ReactionPickerTarget(
    kind: ReactionKind,
    chosen: Boolean,
    appearOrder: Int,
    onPick: (ReactionKind) -> Unit,
) {
    // The strip sits in a floating capsule, so only a reaction the user already cast
    // carries a disc; the rest are bare emoji on the capsule's own surface.
    val background = if (chosen) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .size(REACTION_DISC)
            .clip(CircleShape)
            .background(background)
            .semantics { selected = chosen }
            .clickable(role = Role.Button) { onPick(kind) },
        contentAlignment = Alignment.Center,
    ) {
        when (kind) {
            is ReactionKind.Emoji -> ReactionEmojiGlyph(
                emoji = kind.text,
                style = MaterialTheme.typography.headlineSmall,
                appearOrder = appearOrder,
            )
            is ReactionKind.CustomEmoji -> CustomEmojiInlineView(
                customEmojiId = kind.customEmojiId,
                modifier = Modifier.size(28.dp),
                contentDescription = stringResource(R.string.post_reaction_custom),
            )
            // Paid reactions are filtered out upstream (can't be cast from Hortay).
            is ReactionKind.Paid -> Unit
        }
    }
}

private val REACTION_DISC = 44.dp
private val REACTION_SLOT = 48.dp
private val REACTION_SLOT_GAP = 4.dp

/** Rows of the expanded reaction grid visible at once; the half row hints at scrolling. */
private const val REACTION_GRID_MAX_ROWS = 5.5f

internal fun formatViews(count: Int): String {
    fun compact(value: Double, suffix: String): String {
        val text = String.format(java.util.Locale.ROOT, "%.1f", value)
        return (if (text.endsWith(".0")) text.dropLast(2) else text) + suffix
    }
    return when {
        count < 1_000 -> count.toString()
        // Not `< 1_000_000`: from 999,950 the one-decimal K value rounds up to "1000.0",
        // which printed "1000K" — those counts roll over to the next unit instead.
        count < K_ROLLOVER -> compact(count / 1_000.0, "K")
        else -> compact(count / 1_000_000.0, "M")
    }
}

/** The first count whose one-decimal thousands value rounds to 1000.0 ("1000K" → "1M"). */
private const val K_ROLLOVER = 999_950


/**
 * Telegram sends some reactions without the emoji variation selector — "❤" is a bare
 * U+2764, and "❤‍🔥" is U+2764 + ZWJ + 🔥 with no U+FE0F in between. Text fonts carry a
 * monochrome glyph for such a text-default code point, so the heart drew black, and the
 * ZWJ sequence — which is only defined with the selector — fell apart into two emoji.
 * Adding the selector after a lone code point, and after a BMP symbol that leads into a
 * ZWJ, asks for the colour emoji and lets the sequence ligate. Display only: the
 * reaction key sent back to Telegram stays as received.
 */
internal fun String.withEmojiPresentation(): String {
    if (codePointCount(0, length) == 1) {
        return if (endsWith(EMOJI_VARIATION_SELECTOR)) this else this + EMOJI_VARIATION_SELECTOR
    }
    if (ZERO_WIDTH_JOINER !in this) return this
    val out = StringBuilder(length + 2)
    for (i in indices) {
        val c = this[i]
        out.append(c)
        val next = getOrNull(i + 1)
        if (next == ZERO_WIDTH_JOINER && !c.isSurrogate() && c != EMOJI_VARIATION_SELECTOR[0]) {
            out.append(EMOJI_VARIATION_SELECTOR)
        }
    }
    return out.toString()
}

private const val EMOJI_VARIATION_SELECTOR = "\uFE0F"
private const val ZERO_WIDTH_JOINER = '\u200D'

/**
 * How long a post card waits for the second tap of a double tap. Every single tap on a card
 * with the quick reaction on is delayed by this much, so it is kept well under the platform
 * default (300 ms); much shorter and a relaxed double tap starts opening the post instead.
 */
private const val QUICK_REACTION_WINDOW_MS = 220L

private val SCREENSHOT_PADDING = 16.dp
