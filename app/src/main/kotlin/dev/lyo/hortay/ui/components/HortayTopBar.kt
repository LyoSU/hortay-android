package dev.lyo.hortay.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import dev.lyo.hortay.ui.theme.islandContainerColor
import dev.lyo.hortay.ui.theme.islandSurface
import dev.lyo.hortay.ui.theme.scrollEdgeFade

/**
 * Universal Material 3 Expressive top bar used by every destination and
 * sub-screen in the app. Wraps [LargeFlexibleTopAppBar] / [MediumFlexibleTopAppBar]
 * / [TopAppBar] under one [HortayTopBarSize] dial so callers don't drift
 * into per-screen Material API choices (the situation before this helper:
 * Channels used legacy LargeTopAppBar, Settings overrode the title to
 * displaySmall, Comments / Timeline rolled their own colours inline — three
 * places to keep in sync each time the design language moved).
 *
 * The helper enforces these invariants the screens were each restating:
 *  - **Floating islands, no tinted band.** The bar rests on the screen's canvas
 *    (`background`, or the caller's [containerColor]) in both states. It used to
 *    morph `background → surfaceContainer` on scroll; the app's chrome has since
 *    moved to floating islands, where a tinted band would be the one full-width
 *    strip left. Instead, once content is scrolled under the bar: the navigation
 *    icon sits in a 48 dp circle island and the actions in one capsule island
 *    ([islandSurface]), and a [TopBarEdgeTail] tail fades the canvas out below
 *    the bar's bottom edge ([scrollEdgeFade]) so content dissolves into the canvas
 *    instead of being cut at the edge. The title is plain text on the canvas and
 *    never gets a container. At rest (nothing under the bar) the islands and the
 *    tail are not drawn — the tail would veil the first row. Islands sit 16 dp
 *    from the screen edge in both states, so nothing moves when they appear; an
 *    empty slot gets no island ([onHasWidth]).
 *  - Title typography stays at the Material 3 internal default — no caller
 *    overrides to `displaySmall` / `displayMedium`. Title-typography
 *    consistency was the user-visible inconsistency that motivated this pass.
 *  - `subtitle` is wired the same way everywhere — pass the text as a String
 *    via [HortayTopBar]'s `subtitle` parameter and the helper renders it in
 *    the canonical bodyMedium / onSurfaceVariant style. Passing a Composable
 *    is still supported via [subtitleSlot] when the screen needs richer
 *    content (e.g. comment-thread count that changes shape between Loading
 *    and Ready).
 *
 * "Scrolled" is the Material scroll state's `overlappedFraction`; a screen that
 * drives its bar without one (Comments hides its bar with its own nested-scroll
 * offset) passes `scrolled` instead. A wrapper that owns the scroll edge for a
 * whole chrome block (the channel header column, the comments column) passes
 * `scrollEdge = false` so the two fades don't stack into a double veil.
 *
 * Window-insets are exposed because the scaffolds that own their own status-bar
 * strip (`CommentsScreen`, the channel header column) pass `WindowInsets(0)` or
 * only the horizontal safe-drawing insets here to avoid double-padding; every
 * other call site relies on [TopAppBarDefaults]' default insets. Material pads
 * the slots inside those insets, so the island margins below add to them and
 * stay clear of a landscape navigation bar or cutout.
 */
enum class HortayTopBarSize {
    /** Two-row destination title — default for the Settings / AutoDownload / WebChannels family. */
    Large,
    /** One-and-a-bit-row destination title — Timeline / Comments / Channels. */
    Medium,
    /**
     * Single-row compact bar — tool stages (channel filter, search) that pin in
     * place rather than slide off-screen. Falls back to the non-Flexible
     * [TopAppBar] because the Flexible variants don't support pinned scroll behaviour
     * cleanly when the bar is meant to stay frozen.
     */
    Compact,
}

/**
 * Height of the canvas fade below a top bar (or a chrome block owning the edge) while
 * content is scrolled under it.
 */
val TopBarEdgeTail: Dp = 16.dp

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HortayTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    size: HortayTopBarSize = HortayTopBarSize.Large,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    scrollBehavior: TopAppBarScrollBehavior? = null,
    windowInsets: WindowInsets = TopAppBarDefaults.windowInsets,
    scrolled: Boolean? = null,
    scrollEdge: Boolean = true,
) {
    HortayTopBar(
        title = { HortayTopBarTitle(title) },
        modifier = modifier,
        subtitleSlot = subtitle?.let { text -> { HortayTopBarSubtitle(text) } },
        size = size,
        navigationIcon = navigationIcon,
        actions = actions,
        scrollBehavior = scrollBehavior,
        windowInsets = windowInsets,
        scrolled = scrolled,
        scrollEdge = scrollEdge,
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HortayTopBar(
    title: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    subtitleSlot: (@Composable () -> Unit)? = null,
    size: HortayTopBarSize = HortayTopBarSize.Large,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    scrollBehavior: TopAppBarScrollBehavior? = null,
    windowInsets: WindowInsets = TopAppBarDefaults.windowInsets,
    /**
     * The bar's canvas, in both states. Unspecified keeps `background`; a screen on a tinted
     * canvas (the Profile hub) passes its canvas so the bar doesn't read as a separate strip.
     */
    containerColor: Color = Color.Unspecified,
    /**
     * Overrides "content is scrolled under the bar" for a screen that doesn't move
     * [scrollBehavior]'s state itself. Null reads the scroll state; no scroll state → never.
     */
    scrolled: Boolean? = null,
    /** False when a wrapper draws the scroll edge for the whole chrome block. */
    scrollEdge: Boolean = true,
) {
    val canvas = containerColor.takeOrElse { MaterialTheme.colorScheme.background }
    val colors = TopAppBarDefaults.topAppBarColors(
        containerColor = canvas,
        scrolledContainerColor = canvas,
    )
    val presence = rememberTopBarIslandPresence(scrollBehavior, scrolled)
    val barModifier = if (scrollEdge) {
        // Outermost on the bar: Material clips only its inner slot layout, so the tail draws
        // past the bar's bottom bound, over the body the Scaffold placed before the bar.
        Modifier
            .scrollEdgeFade(
                canvas = canvas,
                tail = TopBarEdgeTail,
                presence = { presence.value },
                solidHeight = { it.height },
            )
            .then(modifier)
    } else {
        modifier
    }
    val islandNavigation: @Composable () -> Unit = {
        TopBarIsland(
            presence = presence,
            canvas = canvas,
            startMargin = ISLAND_EDGE_MARGIN,
            endMargin = NAVIGATION_TITLE_GAP,
            content = navigationIcon,
        )
    }
    val islandActions: @Composable RowScope.() -> Unit = {
        TopBarIsland(
            presence = presence,
            canvas = canvas,
            startMargin = 0.dp,
            endMargin = ISLAND_EDGE_MARGIN,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, content = actions)
        }
    }
    when (size) {
        HortayTopBarSize.Large -> LargeFlexibleTopAppBar(
            title = title,
            subtitle = subtitleSlot ?: {},
            navigationIcon = islandNavigation,
            actions = islandActions,
            colors = colors,
            scrollBehavior = scrollBehavior,
            windowInsets = windowInsets,
            modifier = barModifier,
        )
        HortayTopBarSize.Medium -> MediumFlexibleTopAppBar(
            title = title,
            subtitle = subtitleSlot ?: {},
            navigationIcon = islandNavigation,
            actions = islandActions,
            colors = colors,
            scrollBehavior = scrollBehavior,
            windowInsets = windowInsets,
            modifier = barModifier,
        )
        HortayTopBarSize.Compact -> TopAppBar(
            title = title,
            navigationIcon = islandNavigation,
            actions = islandActions,
            colors = colors,
            scrollBehavior = scrollBehavior,
            windowInsets = windowInsets,
            modifier = barModifier,
        )
    }
}

/**
 * 0..1 presence of a top bar's islands and scroll edge: 1 while content is scrolled under the
 * bar ([scrolled] when given, else [scrollBehavior]'s `overlappedFraction`), animated on the
 * fast effects spring. Read the value only in the layer / draw phase. Shared by chrome that
 * sits next to a [HortayTopBar] and must appear with its islands (the channel header's title
 * pill and its column's fade).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberTopBarIslandPresence(
    scrollBehavior: TopAppBarScrollBehavior?,
    scrolled: Boolean? = null,
): State<Float> {
    val state = scrollBehavior?.state
    // derivedStateOf: the overlap changes on every scroll frame, the boolean rarely.
    val overlapped by remember(state) {
        derivedStateOf { state != null && state.overlappedFraction > OVERLAP_THRESHOLD }
    }
    val target = scrolled ?: overlapped
    return animateFloatAsState(
        targetValue = if (target) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "top-bar-islands",
    )
}

/**
 * One slot's island: a [CircleShape] container hugging [content], at least 48 dp tall, that
 * fades in with [presence]. [startMargin] / [endMargin] wrap it only when the slot has
 * content, so an empty slot still measures 0 and Material's title placement is unchanged.
 */
@Composable
private fun TopBarIsland(
    presence: State<Float>,
    canvas: Color,
    startMargin: Dp,
    endMargin: Dp,
    content: @Composable () -> Unit,
) {
    // A screen on a tinted canvas (the Profile hub rests on `surfaceContainer` in light) would
    // swallow an island of that same tone, so the island steps one tone up there.
    val container = islandContainerColor().let {
        if (it == canvas) MaterialTheme.colorScheme.surfaceContainerHigh else it
    }
    val outline = MaterialTheme.colorScheme.outlineVariant
    // Written in layout, read in draw: an empty slot gets no island.
    val hasContent = remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .marginsUnlessEmpty(startMargin, endMargin)
            .islandSurface(
                container = container,
                outline = outline,
                shape = CircleShape,
                presence = { if (hasContent.value) presence.value else 0f },
            )
            // The island swallows taps aimed at content scrolled under it.
            .pointerInput(Unit) {}
            .heightIn(min = ISLAND_HEIGHT)
            .onHasWidth { hasContent.value = it },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/** Adds [start] / [end] around the content, or measures 0 × 0 when the content is empty. */
private fun Modifier.marginsUnlessEmpty(start: Dp, end: Dp): Modifier =
    layout { measurable, constraints ->
        val startPx = start.roundToPx()
        val endPx = end.roundToPx()
        val placeable = measurable.measure(constraints.offset(horizontal = -(startPx + endPx)))
        if (placeable.width == 0) {
            layout(constraints.constrainWidth(0), constraints.constrainHeight(0)) {}
        } else {
            layout(constraints.constrainWidth(placeable.width + startPx + endPx), placeable.height) {
                placeable.placeRelative(startPx, 0)
            }
        }
    }

@Composable
private fun HortayTopBarTitle(text: String) {
    Text(text = text, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun HortayTopBarSubtitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Overlap past which content counts as under the bar (filters a sub-pixel settle). */
private const val OVERLAP_THRESHOLD = 0.01f

/**
 * Added to Material's 4 dp slot padding so an island's edge sits 16 dp from the screen edge
 * (inside the bar's window insets), in both states.
 */
private val ISLAND_EDGE_MARGIN = 12.dp

/**
 * Between the navigation island and the title. Material starts the title right where the
 * navigation slot ends, which read as glued to the island once it had a container.
 */
private val NAVIGATION_TITLE_GAP = 12.dp

/** Island height: a 48 dp icon button already keeps its glyph 12 dp in. */
private val ISLAND_HEIGHT = 48.dp
