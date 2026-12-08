package dev.lyo.hortay.ui.channels

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.ui.theme.LocalHortayDarkTheme
import dev.lyo.hortay.ui.timeline.READING_WIDTH_CAP

/**
 * Single-row header of the Channels tab, shared by the signed-in list and the guest list so
 * both modes wear the same compact bar: title and the list actions share one row, so the list
 * starts right under it instead of below an action strip plus a two-row title. The row sits in
 * the same centred, [READING_WIDTH_CAP]-wide column as the list, so on a wide (landscape)
 * window the title lines up with the search field and rows instead of hugging the screen edge.
 * The background (status-bar band included) tints as one surface once the list scrolls under it.
 */
@Composable
internal fun ChannelsHeader(
    title: String,
    scrolled: Boolean,
    actions: @Composable RowScope.() -> Unit,
) {
    val background by animateColorAsState(
        targetValue = if (scrolled) MaterialTheme.colorScheme.surfaceContainer
        else channelsCanvasColor(),
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "channels-header-tint",
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(background)
            .windowInsetsPadding(WindowInsets.statusBars),
        contentAlignment = Alignment.TopCenter,
    ) {
        Row(
            modifier = Modifier
                .widthIn(max = READING_WIDTH_CAP)
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                // Start matches the list's 16 dp content padding; the end is tighter
                // because the 48 dp icon button carries its own inner padding.
                .padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp)
                    .semantics { heading() },
            )
            actions()
        }
    }
}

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
