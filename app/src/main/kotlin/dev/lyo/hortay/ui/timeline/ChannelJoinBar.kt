package dev.lyo.hortay.ui.timeline

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.hazeBlur
import dev.lyo.hortay.R
import dev.lyo.hortay.ui.theme.GLASS_HAIRLINE_ALPHA
import dev.lyo.hortay.ui.theme.GLASS_SHADOW_AMBIENT_ALPHA
import dev.lyo.hortay.ui.theme.GLASS_SHADOW_SPOT_ALPHA
import dev.lyo.hortay.ui.theme.GlassPillElevation
import dev.lyo.hortay.ui.theme.GlassPillMaxWidth
import dev.lyo.hortay.ui.theme.rememberGlassStyle

private val JoinBarShape = RoundedCornerShape(percent = 50)

/**
 * Floating frosted-glass pill at the bottom of a public channel the account has not
 * joined: "Read without joining" (secondary, tonal) and Join (primary, filled). Both carry
 * the `clear` intensity — plain capsules, no press morph: the channel's posts stay the focus.
 *
 * Material: the same glass as the floating nav bar ([rememberGlassStyle], the shared
 * pill width / shadow / hairline constants in `ui/theme/Glass.kt`, 16 / 10 dp margins), so
 * a detail screen's floating chrome reads as the same material as the tab scaffold's. The
 * earlier opaque full-width surface with a top divider looked like a different app's bottom
 * sheet. The secondary action is tonal rather than outlined — an outline stroke reads heavy
 * against the blur.
 *
 * Backdrop: [backdrop] is the channel screen's OWN haze source (its list content). The tab
 * scaffolds' [dev.lyo.hortay.ui.theme.LocalGlassBackdrop] wraps only the tab content, not
 * Navigation 3 detail entries such as this screen, so blurring it would show nothing. With
 * no backdrop the pill falls back to an opaque container; on Android 11 and older Haze draws
 * the tint alone as a translucent scrim.
 *
 * [bottomInset] is the detail screen's bottom content padding (system navigation bar, plus
 * the audio mini-player while it floats there); the pill sits above it with its own margin,
 * so the measured height of this composable is the pill's full footprint and the caller can
 * use it as the list's bottom padding — the last post scrolls clear of the pill while posts
 * still pass visibly under the glass.
 *
 * Each button takes half the width and wraps to two lines instead of clipping, which keeps
 * both labels whole at font scale 2.0 and in the longest locales; the row's intrinsic
 * height gives both the taller one's height. [busy] disables both while a follow is in
 * flight.
 */
@Composable
internal fun ChannelJoinBar(
    visible: Boolean,
    busy: Boolean,
    bottomInset: Dp,
    backdrop: HazeState?,
    onJoin: () -> Unit,
    onReadWithoutJoining: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val motion = MaterialTheme.motionScheme
    val fallback = MaterialTheme.colorScheme.surfaceContainer
    val glass = rememberGlassStyle()
    // M3's ColorScheme has no shadow role; the platform shadow is black, softened by alpha.
    val shadowTint = Color.Black
    val hairline = MaterialTheme.colorScheme.outlineVariant.copy(alpha = GLASS_HAIRLINE_ALPHA)
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(motion.defaultSpatialSpec()) { it } + fadeIn(motion.defaultEffectsSpec()),
        exit = slideOutVertically(motion.fastSpatialSpec()) { it } + fadeOut(motion.fastEffectsSpec()),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = bottomInset + 10.dp)
                .wrapContentWidth(Alignment.CenterHorizontally)
                .widthIn(max = GlassPillMaxWidth)
                .fillMaxWidth()
                // Both buttons take the taller one's height when one label wraps.
                .height(IntrinsicSize.Min)
                .shadow(
                    elevation = GlassPillElevation,
                    shape = JoinBarShape,
                    clip = false,
                    ambientColor = shadowTint.copy(alpha = GLASS_SHADOW_AMBIENT_ALPHA),
                    spotColor = shadowTint.copy(alpha = GLASS_SHADOW_SPOT_ALPHA),
                )
                .clip(JoinBarShape)
                .then(
                    if (backdrop != null) Modifier.hazeBlur(input = HazeInput.Sources(backdrop), style = glass)
                    else Modifier.background(fallback),
                )
                .border(width = 0.5.dp, color = hairline, shape = JoinBarShape)
                // Equal inset on every side keeps the capsule buttons concentric with the pill.
                .padding(PILL_INSET),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalButton(
                onClick = onReadWithoutJoining,
                enabled = !busy,
                modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp),
            ) {
                BarLabel(stringResource(R.string.follow_read_without_joining))
            }
            Button(
                onClick = onJoin,
                enabled = !busy,
                modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp),
            ) {
                BarLabel(stringResource(R.string.channels_join))
            }
        }
    }
}

@Composable
private fun BarLabel(text: String) {
    Text(
        text = text,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Gap between the pill's edge and its buttons. */
private val PILL_INSET = 6.dp
