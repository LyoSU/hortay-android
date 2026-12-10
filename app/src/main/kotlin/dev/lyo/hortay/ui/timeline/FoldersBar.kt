package dev.lyo.hortay.ui.timeline

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lyo.hortay.R
import dev.lyo.hortay.ui.main.NAV_CAPSULE_ALPHA
import dev.lyo.hortay.ui.theme.islandContainerColor
import dev.lyo.hortay.ui.theme.islandSurface
import dev.lyo.hortay.ui.util.rememberReducedMotion
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Top-level scope a feed item belongs to. Mirrors how Telegram itself splits chats: the
 * main timeline, any custom folder the user has, plus the dedicated archive list.
 */
@Immutable
sealed interface FilterScope {
    data object All : FilterScope
    data class Folder(val id: Int, val title: String) : FilterScope
    data object Archive : FilterScope

    /**
     * Telegram's recommended posts ("For you"), right after All. Only a tab selection — never
     * a feed scope: the merged feed's own filtering never sees it.
     */
    data object ForYou : FilterScope
}

/**
 * The feed's tab strip (All · For you · folders · Archive) as ONE floating island: a pill that
 * hugs its tabs, start-aligned [PILL_MARGIN] from the screen edges, with ONE capsule behind the
 * selected label that glides to the new tab. It is the top sibling of the bottom nav pill
 * ([dev.lyo.hortay.ui.main.FloatingNavBar]): the same capsule tint ([NAV_CAPSULE_ALPHA] of
 * `primary`) and the same label colours (`onSurface` selected, `onSurfaceVariant` not).
 *
 * History: the strip began as a filled pill per folder, which read as a row of buttons
 * competing with the posts below; it then became plain labels with an accent underline over a
 * full-width hairline (the Threads / Bluesky / X idiom), quiet but tied to a bar the chrome no
 * longer has — the header is now islands over a canvas fade, not a band. So the tabs share
 * ONE container with ONE moving selection, not a pill per folder: one surface keeps the strip
 * as quiet as the plain labels were, and it matches the nav bar instead of adding a row of
 * chips. When the tabs don't fit, they scroll horizontally inside the pill, clipped by its
 * curve.
 *
 * The capsule is ONE indicator drawn by the row, not one per tab: on a scope switch it slides
 * and resizes from the old tab to the new one on the fast spatial spec (snaps on its first
 * placement, under reduced motion, and after a committed swipe that already carried it). The
 * earlier per-tab fade dimmed one indicator out and another in, so the eye lost where the
 * selection went. During the content's tab swipe it follows the finger toward the neighbour
 * tab, read in the draw phase only. Tab spans are recorded in the row's own coordinates
 * (physical px), so the capsule lands behind the right label in RTL too.
 *
 * Telegram folders carry their own emoji inside the name's FormattedText, so we
 * render the plain text without re-decorating — the official client does the same
 * in its compact-chip variant.
 */
@Composable
fun FoldersBar(
    selected: FilterScope,
    folders: List<FolderTab>,
    showArchive: Boolean,
    onSelected: (FilterScope) -> Unit,
    modifier: Modifier = Modifier,
    /** Shows the "For you" tab after All (the server allows Telegram's recommendations). */
    showForYou: Boolean = false,
    /**
     * The content's tab swipe ([FeedTabSwipeState]): the capsule follows the finger toward
     * the neighbour tab, read in the draw phase only.
     */
    swipe: FeedTabSwipeState? = null,
) {
    // Tab order: All · For you · folders · Archive; indices follow it.
    val folderBase = if (showForYou) 2 else 1
    val selectedIndex = when (selected) {
        FilterScope.All -> 0
        FilterScope.ForYou -> if (showForYou) 1 else -1
        is FilterScope.Folder -> folders.indexOfFirst { it.id == selected.id }.let { if (it < 0) -1 else it + folderBase }
        FilterScope.Archive -> if (showArchive) folders.size + folderBase else -1
    }
    val spans = remember { mutableStateMapOf<Int, TabSpan>() }
    val target = spans[selectedIndex]
    val indicatorX = remember { Animatable(0f) }
    val indicatorWidth = remember { Animatable(0f) }
    var indicatorPlaced by remember { mutableStateOf(false) }
    val reducedMotion = rememberReducedMotion()
    val density = LocalDensity.current
    val slideSpec = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    LaunchedEffect(target, reducedMotion) {
        val span = target ?: return@LaunchedEffect
        // A committed swipe already carried the capsule to the new tab.
        if (!indicatorPlaced || reducedMotion || swipe?.committing == true) {
            // First placement (and reduced motion) snaps: the capsule must not sweep in
            // from the row's start edge on the first frame.
            indicatorX.snapTo(span.start)
            indicatorWidth.snapTo(span.width)
            indicatorPlaced = true
        } else {
            launch { indicatorX.animateTo(span.start, slideSpec) }
            indicatorWidth.animateTo(span.width, slideSpec)
        }
    }
    // A tab reached by swiping can sit outside the strip's visible part: bring it in.
    // Spans are physical px from the row's left edge; the scroll value maps onto them only in
    // LTR, so RTL leaves the strip where the reader put it.
    val stripScroll = rememberScrollState()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    LaunchedEffect(target, rtl) {
        val span = target ?: return@LaunchedEffect
        if (rtl) return@LaunchedEffect
        val viewport = stripScroll.viewportSize
        if (viewport <= 0) return@LaunchedEffect
        // Spans cover the whole tab (its padding included); keep the pill's edge inset clear.
        val margin = with(density) { EDGE_INSET.toPx() }
        val left = span.start - margin
        val right = span.start + span.width + margin
        val visibleStart = stripScroll.value.toFloat()
        val dest = when {
            left < visibleStart -> left
            right > visibleStart + viewport -> right - viewport
            else -> return@LaunchedEffect
        }
        stripScroll.animateScrollTo(dest.toInt().coerceAtLeast(0), slideSpec)
    }
    val capsuleColor = MaterialTheme.colorScheme.primary.copy(alpha = NAV_CAPSULE_ALPHA)
    val islandColor = islandContainerColor()
    val outline = MaterialTheme.colorScheme.outlineVariant
    val showIndicator = indicatorPlaced && target != null
    Box(
        modifier = modifier.padding(
            start = PILL_MARGIN,
            end = PILL_MARGIN,
            top = PILL_TOP_GAP,
            bottom = PILL_BOTTOM_GAP,
        ),
        // Start-aligned: a few tabs make a short pill at the reading edge, not a centred one.
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            modifier = Modifier
                // Bounds of the pill itself: it hugs the tabs up to the available width, then
                // the content scrolls inside it.
                .islandSurface(container = islandColor, outline = outline, shape = CircleShape)
                // Tabs scrolled past an end are cut by the pill's curve, not its bounding box.
                .clip(CircleShape)
                .horizontalScroll(stripScroll)
                // Groups the Role.Tab labels so TalkBack announces position and count.
                .selectableGroup()
                // Inside the scroll and with no padding modifier in between, so the chips'
                // positionInParent is exactly this draw scope's coordinate space.
                .drawBehind {
                    if (!showIndicator) return@drawBehind
                    var x = indicatorX.value
                    var w = indicatorWidth.value
                    val f = swipe?.fraction ?: 0f
                    if (f != 0f) {
                        val from = spans[selectedIndex]
                        val to = spans[selectedIndex + if (f > 0f) 1 else -1]
                        if (from != null && to != null) {
                            val t = abs(f)
                            x = from.start + (to.start - from.start) * t
                            w = from.width + (to.width - from.width) * t
                        }
                    }
                    // Inset by the same amount at the pill's ends and top / bottom, so the
                    // capsule sits concentric with the pill's curve on the first and last tab.
                    val inset = CAPSULE_INSET.toPx()
                    val h = (size.height - 2 * inset).coerceAtLeast(0f)
                    drawRoundRect(
                        color = capsuleColor,
                        topLeft = Offset(x, inset),
                        size = Size(w.coerceAtLeast(0f), h),
                        cornerRadius = CornerRadius(h / 2f, h / 2f),
                    )
                },
            horizontalArrangement = Arrangement.spacedBy(TAB_GAP),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Edge inset as spacers rather than padding (see drawBehind above).
            Spacer(Modifier.width(EDGE_INSET - TAB_GAP))
            FolderChip(
                label = stringResource(R.string.folder_all),
                selected = selectedIndex == 0,
                onClick = { onSelected(FilterScope.All) },
                onSpan = { spans.record(0, it) },
            )
            if (showForYou) {
                FolderChip(
                    label = stringResource(R.string.newsfeed_tab_for_you),
                    selected = selectedIndex == 1,
                    onClick = { onSelected(FilterScope.ForYou) },
                    onSpan = { spans.record(1, it) },
                )
            }
            folders.forEachIndexed { i, tab ->
                FolderChip(
                    label = tab.title,
                    selected = selectedIndex == i + folderBase,
                    onClick = { onSelected(FilterScope.Folder(tab.id, tab.title)) },
                    onSpan = { spans.record(i + folderBase, it) },
                )
            }
            if (showArchive) {
                val archiveIndex = folders.size + folderBase
                FolderChip(
                    label = stringResource(R.string.folder_archive),
                    selected = selectedIndex == archiveIndex,
                    onClick = { onSelected(FilterScope.Archive) },
                    onSpan = { spans.record(archiveIndex, it) },
                )
            }
            Spacer(Modifier.width(EDGE_INSET - TAB_GAP))
        }
    }
}

@Immutable
data class FolderTab(val id: Int, val title: String)

/** Same tab in the strip: folders match by id (a rename keeps the tab). */
internal fun FilterScope.sameTabAs(other: FilterScope): Boolean =
    if (this is FilterScope.Folder && other is FilterScope.Folder) id == other.id else this == other

/** Stable identity of a strip tab (a folder by id), e.g. for the swipe's pictures. */
internal fun FilterScope.tabKey(): String = when (this) {
    FilterScope.All -> "all"
    FilterScope.ForYou -> "foryou"
    FilterScope.Archive -> "archive"
    is FilterScope.Folder -> "folder:$id"
}

/** Horizontal extent of a whole tab (the capsule behind it), in the row's physical px. */
@Immutable
private data class TabSpan(val start: Float, val width: Float)

private fun MutableMap<Int, TabSpan>.record(index: Int, span: TabSpan) {
    if (this[index] != span) this[index] = span
}

@Composable
private fun FolderChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    onSpan: (TabSpan) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val content by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onSurface
        else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "folder-fg",
    )
    Box(
        modifier = Modifier
            // Outermost, so the reported bounds are the whole chip: the capsule spans it all.
            .onPlaced { coords ->
                onSpan(TabSpan(start = coords.positionInParent().x, width = coords.size.width.toFloat()))
            }
            .clip(CircleShape)
            .selectable(
                selected = selected,
                role = Role.Tab,
                onClick = {
                    // J2: light selection tick when switching TO a different tab —
                    // re-tapping the active one stays silent (no scope change).
                    if (!selected) haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                    onClick()
                },
            )
            // widthIn too: an emoji-only folder label is narrower than a touch target. A
            // minimum, never a fixed height: at font scale 2.0 the label's line grows and the
            // chip (and the pill) grow with it.
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .padding(horizontal = CHIP_PADDING),
        contentAlignment = Alignment.Center,
    ) {
        // B4: emoji-only folder labels (Telegram folders carry their own emoji in
        // the name) otherwise render taller than text labels — the emoji glyph's
        // intrinsic line-height exceeds the text cap-to-baseline box. A FIXED
        // lineHeight + trimmed line-height edges + no font padding pins every tab to
        // the same content height regardless of whether the label is text or emoji.
        Text(
            label,
            style = MaterialTheme.typography.titleSmall.copy(
                lineHeight = 20.sp,
                lineHeightStyle = LineHeightStyle(
                    alignment = LineHeightStyle.Alignment.Center,
                    trim = LineHeightStyle.Trim.Both,
                ),
                platformStyle = PlatformTextStyle(includeFontPadding = false),
            ),
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = content,
            maxLines = 1,
        )
    }
}

/** The pill's distance from the screen edges, as the nav pill keeps from the sides. */
private val PILL_MARGIN = 16.dp

/** Gap above the pill, to the brand row. */
private val PILL_TOP_GAP = 2.dp

/** Gap below the pill: room for its shadow before the header's bottom edge. */
private val PILL_BOTTOM_GAP = 6.dp

/** Space between the pill's edge and the selection capsule, at the ends and top / bottom. */
private val CAPSULE_INSET = 4.dp

/** Label's distance from its tab's edges; the capsule spans the label plus this. */
private val CHIP_PADDING = 16.dp

private val TAB_GAP = 0.dp

/** Space between the pill's ends and the first / last tab, so the capsule stays concentric. */
private val EDGE_INSET = CAPSULE_INSET
