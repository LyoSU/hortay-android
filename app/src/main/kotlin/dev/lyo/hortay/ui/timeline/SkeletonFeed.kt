package dev.lyo.hortay.ui.timeline

import androidx.compose.foundation.background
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.ui.theme.HortaySpacing

/**
 * Placeholder rows shown while [TimelineUiState] is Loading or
 * [ChannelUiState] is Resolving. Shape matches PostCard roughly so the
 * transition to the real LazyColumn is visually quiet — same trick
 * Telegram-Android's `messageSkeletons` uses.
 *
 * Intentionally NOT animated: we want users to perceive "loading" without
 * the cost of a shimmer effect that recomposes 60 times per second and
 * fights cold-start RPCs for CPU.
 *
 * Root paints an OPAQUE [background] (matching both host Scaffolds'
 * `containerColor`). This is load-bearing: besides the standalone Loading /
 * Resolving gate, [SkeletonFeed] doubles as the cold-entry COVER painted ON
 * TOP of an already-mounted feed while [rememberBoundaryReveal] performs its
 * bottom-glued → top-aligned reposition (TimelineScreen + ChannelScreen Ready
 * branches). A transparent root let the live, still-misaligned feed bleed
 * through the gaps between placeholder bars — so the "cover" exposed the exact
 * reposition frame it exists to hide, read by users as "skeleton lines on a
 * transparent background" on every scope swap (Archive ↔ All ↔ Folder).
 */
@Stable
@Composable
internal fun SkeletonFeed(rowCount: Int = 6, modifier: Modifier = Modifier) {
    // surfaceContainerHigh, not surfaceVariant: it keeps a similar, quiet contrast against the
    // background in light, dark AND pure black (where surfaceVariant read as a bright slab).
    val placeholderColor = MaterialTheme.colorScheme.surfaceContainerHigh
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        repeat(rowCount) { SkeletonRow(placeholderColor) }
    }
}

// Card geometry comes from PostCard itself ([PostCardGeometry]); only the HortaySpacing.sm gap
// between the header row and the body is restated below. Keep it in step, or the swap from
// skeleton to the loaded card reads as a jump.

// Body text is bodyLarge 16 sp on a 24 sp line: a 16 dp band centred in each 24 dp line, i.e.
// a 4 dp leading above and below every band and an 8 dp gap between consecutive bands.
private val BODY_BAND_HEIGHT = 16.dp
private val BODY_BAND_LEADING = 4.dp

// Header name is titleSmall (14 sp) centred on the 36 dp avatar.
private val NAME_BAND_HEIGHT = 14.dp

@Composable
private fun SkeletonRow(color: Color) {
    // Band metrics mirror the loaded PostCard (doctrine rule 3 — a skeleton that doesn't match
    // the swapped-in layout reads as a jump):
    //   • header: 36 dp avatar circle, 12 dp gap, a name band centred on it;
    //   • body bands at the bodyLarge 24 dp pitch (see [BODY_BAND_HEIGHT]);
    //   • media block = MaterialTheme.shapes.medium so the placeholder clips to the same
    //     corner the real photo/video poster does, 12 dp under the text like a caption gap.
    val textBand = RoundedCornerShape(6.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PostCardGeometry.HorizontalPadding, vertical = PostCardGeometry.VerticalPadding),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.size(PostCardGeometry.AvatarSize).clip(CircleShape).background(color))
            Spacer(Modifier.width(PostCardGeometry.AvatarGap))
            Box(
                modifier = Modifier
                    .height(NAME_BAND_HEIGHT)
                    .fillMaxWidth(0.5f)
                    .clip(textBand)
                    .background(color),
            )
        }
        Spacer(Modifier.height(HortaySpacing.sm + BODY_BAND_LEADING))
        Box(
            modifier = Modifier
                .height(BODY_BAND_HEIGHT)
                .fillMaxWidth()
                .clip(textBand)
                .background(color),
        )
        Spacer(Modifier.height(BODY_BAND_LEADING * 2))
        Box(
            modifier = Modifier
                .height(BODY_BAND_HEIGHT)
                .fillMaxWidth(0.85f)
                .clip(textBand)
                .background(color),
        )
        Spacer(Modifier.height(BODY_BAND_LEADING + 12.dp))
        // Media placeholder — same shapes.medium corner as the loaded poster.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(180.dp)
                .clip(MaterialTheme.shapes.medium)
                .background(color),
        )
    }
}
