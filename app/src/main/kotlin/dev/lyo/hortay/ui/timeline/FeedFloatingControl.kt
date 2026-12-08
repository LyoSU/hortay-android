@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.timeline

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.theme.CappedFontScale
import dev.lyo.hortay.ui.theme.HortayMotion
import dev.lyo.hortay.ui.theme.tabularFigures

/**
 * The floating feed cluster: the arrivals ALERT (former `NewPostsPill`) and the
 * ambient "next unread" button (former `UnreadCounterPill`) as the two halves of
 * one split button — one container owning both so the two can never collide.
 *
 * Layout contract (settled over several on-device iterations with the owner):
 *  1. A single state-swapping control replaced the unread "↓ N" with the
 *     arrivals stadium whenever new posts landed — the button the user is
 *     actively tapping kept changing identity under the finger. Rejected.
 *  2. A side-by-side row read fine but pulled the arrivals alert out of centre.
 *  3. A constant one-row lift kept the pill overlap-free but left it hovering
 *     too high when no unread button was on screen. Rejected.
 *  4. Arrivals CENTRED at the slot bottom, the unread button in the trailing
 *     corner, the pill lifting one row while the button showed. On device the
 *     wide bright pill plus the button stacked two controls over the text the
 *     user was reading. Replaced.
 *  5. Current: ONE compact split button in the trailing corner. The "↓ N"
 *     segment is the stable trailing half — it never changes meaning under the
 *     finger (the objection to #1); the arrivals segment (2 avatars + "+N")
 *     joins on its leading side while posts are pending. Two tap targets, one
 *     silhouette, one corner. Newest-on-top keeps the arrivals segment alone,
 *     centred under the header.
 *  6. The arrivals segment used to read "↓ N" too, so in "Newest at the bottom" the
 *     two halves were "↓ 24 | ↓ 93" — two identical-looking counts with different
 *     meanings. Arrivals now read "+N" (new on top of what you have), unread keeps
 *     "↓ N" (that many below you). No extra words, so nothing grows at long
 *     locales; the spoken labels are unchanged.
 *  7. The arrivals half carried two 32 dp channel avatars and both halves sat at
 *     44 dp with roomy padding; on device the pair spanned well over half the width
 *     and covered the text and reactions of the post under it. The avatars are gone
 *     (the count is the signal; the channels are one tap away) and the capsule is
 *     [SEGMENT_HEIGHT] tall with tight padding — about a third of a phone's width at
 *     four-digit counts. Touch targets stay 48 dp through
 *     `minimumInteractiveComponentSize`, which pads outside the visible capsule.
 *
 * Elevation is 2 dp on both halves: the control floats right above the frosted nav
 * bar, and the former 6 dp shadow stacked a second dark band onto the bar's own.
 *
 *  - [pendingCount] > 0 → arrivals stadium: "+N". [arrowGlyph]
 *    still decides placement (upward = newest-on-top, centred). Tap = [onArrivalsClick] (the proven arrivals-commit path:
 *    `acceptIds → awaitRowsCommitted → smartScrollTo`).
 *  - [unreadCount] > 0 → circular "↓ N". Tap = [onUnreadClick] (scroll to the
 *    live read→unread boundary); a long press = [onUnreadLongClick] (mark the whole
 *    scope read), offered to screen readers as the long-click action. A plain
 *    stadium with a pressed-scale cue — the
 *    earlier Circle→Burst press morph deformed the silhouette and the owner
 *    read it as a defect, not expressiveness; interactive surfaces stay
 *    regular shapes (circle/stadium), shape-morph stays loading-only.
 *
 * Both prior behaviours survive EXACTLY — the caller still computes
 * `scopedPendingNew` / `unreadRemaining` and supplies the two onClick bodies
 * verbatim; this composable only lays the two affordances out.
 *
 * Large font scales: the cluster renders under [CappedFontScale]. Uncapped, at font scale
 * 2.0 the segments grew tall and wide enough to fully cover the channel name of the post
 * under them. The count stays legible at the chrome cap, and each segment's spoken label
 * (below) carries the full phrase regardless.
 *
 * a11y: each element carries its own merged `contentDescription` (`mergeDescendants`), and
 * the two say what a tap does, not just a count: [R.plurals.feed_arrivals_action] ("Show 24
 * new posts") and [R.plurals.feed_unread_action] ("93 unread posts, go to the next unread").
 * Both used to speak the same "N new posts" phrase, so TalkBack read two identical-sounding
 * buttons with different meanings side by side.
 *
 * Counts: the visible numbers are compact ("1.2K", [formatViews]), never clamped. A former
 * "99+" cap hid progress through a large backlog — reading 40 posts of a 600-post queue
 * changed nothing on screen. Tabular figures keep a ticking count from jittering the
 * segment's width.
 */
@Composable
fun FeedFloatingControl(
    pendingCount: Int,
    unreadCount: Int,
    arrowGlyph: String,
    onArrivalsClick: () -> Unit,
    onUnreadClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** Long press on the "↓ N" half; null leaves it a plain button. */
    onUnreadLongClick: (() -> Unit)? = null,
) {
    val spatialSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val effectsSpec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val widthSpec = MaterialTheme.motionScheme.fastSpatialSpec<IntSize>()
    val showArrivals = pendingCount > 0
    val showUnread = unreadCount > 0
    // The last non-zero counts: a segment leaving (the count dropped to 0, or the caller hid
    // it by passing 0, as switching to Top stories does) keeps its number through the exit
    // animation instead of flashing "↓ 0" / "+0". Plain holders, not state: a count change
    // recomposes this anyway.
    val counts = remember { IntArray(2) }
    if (showArrivals) counts[0] = pendingCount
    if (showUnread) counts[1] = unreadCount
    // Newest-on-top mounts the control under the header with an upward arrow; there it
    // stays centred. Everywhere else it is a compact split button in the trailing corner.
    val atTop = arrowGlyph == "arrow_upward"
    CappedFontScale {
        Box(modifier = modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    // No animateContentSize here: it clips to its bounds and sliced the
                    // segments' shadows flat at the bottom edge. Each segment animates its own
                    // width instead, with clipping off, so the shadows render whole.
                    .align(if (atTop) Alignment.TopCenter else Alignment.BottomEnd),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SEGMENT_GAP),
            ) {
                AnimatedVisibility(
                    visible = showArrivals,
                    enter = expandHorizontally(widthSpec, clip = false) +
                        scaleIn(spatialSpec, initialScale = 0.85f) + fadeIn(effectsSpec),
                    exit = shrinkHorizontally(widthSpec, clip = false) +
                        scaleOut(spatialSpec, targetScale = 0.85f) + fadeOut(effectsSpec),
                ) {
                    ArrivalsSegment(
                        count = counts[0],
                        joinedToUnread = showUnread,
                        onClick = onArrivalsClick,
                    )
                }
                AnimatedVisibility(
                    visible = showUnread,
                    enter = expandHorizontally(widthSpec, clip = false) +
                        scaleIn(spatialSpec, initialScale = 0.85f) + fadeIn(effectsSpec),
                    exit = shrinkHorizontally(widthSpec, clip = false) +
                        scaleOut(spatialSpec, targetScale = 0.85f) + fadeOut(effectsSpec),
                ) {
                    UnreadSegment(
                        count = counts[1],
                        joinedToArrivals = showArrivals,
                        onClick = onUnreadClick,
                        onLongClick = onUnreadLongClick,
                    )
                }
            }
        }
    }
}

/**
 * Split-button halves: full stadium on the outer edge, a tight radius where they meet.
 * The outer corners are 50 % of the height, not `SEGMENT_HEIGHT / 2`, so a segment that
 * grows past its minimum height at a large font scale stays a stadium.
 */
private fun segmentShape(roundStart: Boolean, roundEnd: Boolean): Shape {
    val outer = CornerSize(50)
    val inner = CornerSize(INNER_CORNER)
    return RoundedCornerShape(
        topStart = if (roundStart) outer else inner,
        topEnd = if (roundEnd) outer else inner,
        bottomEnd = if (roundEnd) outer else inner,
        bottomStart = if (roundStart) outer else inner,
    )
}

@Composable
private fun ArrivalsSegment(
    count: Int,
    joinedToUnread: Boolean,
    onClick: () -> Unit,
) {
    val label = LocalContext.current.resources.getQuantityString(R.plurals.feed_arrivals_action, count, count)
    Surface(
        onClick = onClick,
        shape = segmentShape(roundStart = true, roundEnd = !joinedToUnread),
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        shadowElevation = SEGMENT_ELEVATION,
        // Polite live region: this segment only exists while `pendingCount > 0`, so its
        // very appearance IS the "new posts arrived" announcement — TalkBack users get
        // the same signal sighted users get from it sliding into view.
        // heightIn, not height: the count is text and must not clip at font scale 2.0.
        // Both halves share the same single-line label style, so they grow in step.
        modifier = Modifier
            .heightIn(min = SEGMENT_HEIGHT)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                liveRegion = LiveRegionMode.Polite
            },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = SEGMENT_PADDING),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = arrivalsCountText(count),
                style = MaterialTheme.typography.labelLarge.tabularFigures(),
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UnreadSegment(
    count: Int,
    joinedToArrivals: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    // Clean pressed-scale cue on a regular shape — the former Circle→Burst morph read as
    // a rendering defect on device; interactive surfaces keep regular geometry.
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed) 0.94f else 1f,
        // Quiet tier: a press on a control tapped again and again must not bounce. The
        // segments' appear / disappear above stays expressive — the screen's one key moment.
        animationSpec = HortayMotion.quietSpatial(),
        label = "feed-unread-press",
    )
    val label = LocalContext.current.resources.getQuantityString(R.plurals.feed_unread_action, count, count)
    val longClickLabel = stringResource(R.string.channels_mark_all_read)
    // No `onClick` on the Surface: M3's clickable Surface has no long press. The click
    // lives on the content row instead, inside the Surface's shape clip so the ripple
    // keeps the capsule's outline, and `minimumInteractiveComponentSize` restores the
    // 48 dp touch target a clickable Surface would have given.
    Surface(
        shape = segmentShape(roundStart = !joinedToArrivals, roundEnd = true),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shadowElevation = SEGMENT_ELEVATION,
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .heightIn(min = SEGMENT_HEIGHT)
            .scale(pressScale),
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = SEGMENT_HEIGHT)
                .combinedClickable(
                    interactionSource = interactionSource,
                    indication = LocalIndication.current,
                    role = Role.Button,
                    onClick = onClick,
                    onLongClickLabel = if (onLongClick != null) longClickLabel else null,
                    onLongClick = onLongClick,
                )
                .semantics { contentDescription = label }
                .padding(horizontal = SEGMENT_PADDING),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Symbol(name = "arrow_downward", size = ICON_SIZE, contentDescription = null)
            Spacer(Modifier.width(2.dp))
            Text(
                text = countText(count),
                style = MaterialTheme.typography.labelLarge.tabularFigures(),
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/**
 * The unread half's visible count: exact below 1,000, then compact ("1.2K", "15K", "2M") —
 * [formatViews], the form the view counters under a post use, so a count reads the same
 * everywhere.
 */
private fun countText(n: Int): String = formatViews(n)

/**
 * "+N" for the arrivals half. The leading LEFT-TO-RIGHT MARK pins the run's direction:
 * "+24" has no strong character, so in an RTL layout the paragraph would resolve RTL and
 * render it as "24+".
 */
private fun arrivalsCountText(n: Int): String = "\u200E+" + formatViews(n)

private val SEGMENT_HEIGHT = 36.dp
private val SEGMENT_PADDING = 12.dp
private val ICON_SIZE = 16.dp
private val INNER_CORNER = 6.dp
private val SEGMENT_GAP = 2.dp
private val SEGMENT_ELEVATION = 2.dp
