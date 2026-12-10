package dev.lyo.hortay.ui.channels

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.ui.components.onHasWidth
import dev.lyo.hortay.ui.theme.LocalHortayDarkTheme
import dev.lyo.hortay.ui.theme.islandContainerColor
import dev.lyo.hortay.ui.theme.islandSurface
import dev.lyo.hortay.ui.theme.scrollEdgeFade
import dev.lyo.hortay.ui.timeline.READING_WIDTH_CAP

/**
 * Single-row header of the Channels tab, shared by the signed-in list and the guest list: the
 * title at the start and the list actions at the end of one row, in the same centred,
 * [READING_WIDTH_CAP]-wide column as the list (title and capsule edge 16 dp in, like the
 * search field and rows).
 *
 * The title is plain text that leaves with the content: it follows the list 1:1 for its first
 * [TITLE_TRAVEL] of scroll ([scrollOffset]) while fading out, so it is gone before it could
 * reach the status-bar icons. The actions stay; once the list is under them ([scrolled]) a
 * capsule fades in around them ([islandSurface]) without moving them by a pixel. Only the
 * actions get a container because they keep floating over content, while the title does not
 * need to stay — the nav bar already names the tab, as the Feed tab's brand bar also leaves on
 * scroll. The capsule is opaque, not frosted: the glass backdrop is the tab's content box, and
 * chrome inside a tab cannot blur the content it belongs to.
 *
 * Instead of a full-width band, a canvas-coloured gradient behind the header keeps rows off the
 * status-bar icons: opaque through the status-bar inset, fading out at the header's bottom
 * edge.
 *
 * @param scrollOffset px the list has scrolled from its very top, `Int.MAX_VALUE` once its
 *   first item is gone; read only in the draw phase.
 */
@Composable
internal fun ChannelsHeader(
    title: String,
    scrolled: Boolean,
    scrollOffset: () -> Int,
    actions: @Composable RowScope.() -> Unit,
) {
    val presence = animateFloatAsState(
        targetValue = if (scrolled) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "channels-header-island",
    )
    val canvas = channelsCanvasColor()
    val island = islandContainerColor()
    val outline = MaterialTheme.colorScheme.outlineVariant
    val statusBars = WindowInsets.statusBars
    // Written in layout, read in draw: an action slot with nothing in it gets no island.
    val hasActions = remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .scrollEdgeFade(canvas = canvas) {
                // Inset read in the draw cache, not in composition: the veil rebuilds when it
                // changes.
                statusBars.getTop(this).toFloat()
            }
            .windowInsetsPadding(statusBars),
        contentAlignment = Alignment.TopCenter,
    ) {
        Row(
            modifier = Modifier
                .widthIn(max = READING_WIDTH_CAP)
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .graphicsLayer {
                        val travel = TITLE_TRAVEL.toPx()
                        val offset = scrollOffset().coerceAtLeast(0).toFloat()
                        translationY = -minOf(offset, travel)
                        alpha = (1f - offset / travel).coerceIn(0f, 1f)
                    }
                    .padding(vertical = 8.dp)
                    .semantics { heading() },
            )
            Row(
                modifier = Modifier
                    .islandSurface(
                        container = island,
                        outline = outline,
                        shape = CircleShape,
                        presence = { if (hasActions.value) presence.value else 0f },
                    )
                    // The capsule swallows taps aimed at rows scrolled under it.
                    .pointerInput(Unit) {}
                    .heightIn(min = 48.dp)
                    .onHasWidth { hasActions.value = it },
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
        }
    }
}

/** How far the title follows the list before it is gone; it fades out over the same span. */
private val TITLE_TRAVEL = 32.dp

/**
 * Canvas behind the channel list (both modes). Rows must separate from it in every theme:
 *  - light: `surfaceContainerLow` canvas under `surfaceContainerLowest` (white) rows;
 *  - dark: `background` canvas under `surfaceContainer` rows. The light pairing inverted in
 *    dark would sink the rows below the canvas, and in pure black `surfaceContainerLowest`
 *    IS the canvas (see `withPureBlack`), so rows would vanish into it. Pure black keeps a
 *    #000 canvas with the container-toned rows on top.
 */
@Composable
internal fun channelsCanvasColor(): Color =
    if (LocalHortayDarkTheme.current) MaterialTheme.colorScheme.background
    else MaterialTheme.colorScheme.surfaceContainerLow
