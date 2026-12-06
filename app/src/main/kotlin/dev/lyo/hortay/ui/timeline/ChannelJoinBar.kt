package dev.lyo.hortay.ui.timeline

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.hazeBlur
import dev.lyo.hortay.R
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.theme.GLASS_HAIRLINE_ALPHA
import dev.lyo.hortay.ui.theme.GLASS_SHADOW_AMBIENT_ALPHA
import dev.lyo.hortay.ui.theme.GLASS_SHADOW_SPOT_ALPHA
import dev.lyo.hortay.ui.theme.GlassPillElevation
import dev.lyo.hortay.ui.theme.GlassPillMaxWidth
import dev.lyo.hortay.ui.theme.rememberGlassStyle

private val JoinBarShape = RoundedCornerShape(percent = 50)
private val JoinMenuShape = RoundedCornerShape(20.dp)

/**
 * Floating frosted-glass pill at the bottom of a public channel the account has not
 * joined, holding ONE primary action: Join. Tapping it opens a small menu anchored to the
 * button that asks HOW — "Join" (JoinChat: the channel appears in Telegram and in the feed)
 * or "Read without joining" (the local follow, Hortay only; see ARCHITECTURE "Read without
 * joining") — each row with a one-line note saying what it means. An earlier version showed
 * the two choices as side-by-side buttons, which read as two equal calls to action and made
 * the reader parse the difference from two short labels. With [onReadWithoutJoining] null
 * the button joins directly, without the menu. The button keeps the `clear` intensity — a
 * plain capsule, no press morph: the channel's posts stay the focus.
 *
 * Material: the same glass as the floating nav bar ([rememberGlassStyle], the shared
 * pill width / shadow / hairline constants in `ui/theme/Glass.kt`, 16 / 10 dp margins), so
 * a detail screen's floating chrome reads as the same material as the tab scaffold's. The
 * earlier opaque full-width surface with a top divider looked like a different app's bottom
 * sheet.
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
 * The label wraps to two lines instead of clipping at font scale 2.0. [busy] disables the
 * button while a follow is in flight. The button announces that it opens a menu (its click
 * label), and the menu rows are buttons with their note read after the title.
 */
@Composable
internal fun ChannelJoinBar(
    visible: Boolean,
    busy: Boolean,
    bottomInset: Dp,
    backdrop: HazeState?,
    onJoin: () -> Unit,
    onReadWithoutJoining: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val motion = MaterialTheme.motionScheme
    val fallback = MaterialTheme.colorScheme.surfaceContainer
    val glass = rememberGlassStyle()
    // M3's ColorScheme has no shadow role; the platform shadow is black, softened by alpha.
    val shadowTint = Color.Black
    val hairline = MaterialTheme.colorScheme.outlineVariant.copy(alpha = GLASS_HAIRLINE_ALPHA)
    val haptics = LocalHapticFeedback.current
    var menuOpen by remember { mutableStateOf(false) }
    // A bar on its way out (joined, followed, search opened) takes its menu with it.
    if (!visible || busy) menuOpen = false
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(motion.defaultSpatialSpec()) { it } + fadeIn(motion.defaultEffectsSpec()),
        exit = slideOutVertically(motion.fastSpatialSpec()) { it } + fadeOut(motion.fastEffectsSpec()),
        modifier = modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = bottomInset + 10.dp)
                .wrapContentWidth(Alignment.CenterHorizontally)
                .widthIn(max = GlassPillMaxWidth)
                .fillMaxWidth()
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
                // Equal inset on every side keeps the capsule button concentric with the pill.
                .padding(PILL_INSET),
        ) {
            val chooseLabel = stringResource(R.string.join_menu_open)
            val openMenu = {
                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                menuOpen = true
            }
            Button(
                onClick = { if (onReadWithoutJoining == null) onJoin() else openMenu() },
                enabled = !busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .then(
                        if (onReadWithoutJoining != null) {
                            // Same action as the tap; the label tells a screen reader a menu opens.
                            Modifier.semantics {
                                onClick(label = chooseLabel) {
                                    if (!busy) openMenu()
                                    !busy
                                }
                            }
                        } else {
                            Modifier
                        },
                    ),
            ) {
                Text(
                    text = stringResource(R.string.channels_join),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onReadWithoutJoining != null) {
                JoinChoiceMenu(
                    expanded = menuOpen,
                    onDismiss = { menuOpen = false },
                    onJoin = {
                        menuOpen = false
                        onJoin()
                    },
                    onReadWithoutJoining = {
                        menuOpen = false
                        onReadWithoutJoining()
                    },
                )
            }
        }
    }
}

/**
 * The "how to join" menu: two rows, each a leading glyph, a title and a one-line note.
 * Anchored to the join button (a [DropdownMenu] in the button's [Box]); near the bottom
 * edge it opens upwards over the posts. Rows grow with their text, so long locales and
 * font scale 2.0 wrap instead of clipping.
 */
@Composable
private fun JoinChoiceMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onJoin: () -> Unit,
    onReadWithoutJoining: () -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        shape = JoinMenuShape,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.widthIn(min = 240.dp, max = 320.dp),
    ) {
        JoinChoiceItem(
            symbol = "add",
            title = stringResource(R.string.channels_join),
            note = stringResource(R.string.join_menu_join_note),
            iconTint = MaterialTheme.colorScheme.primary,
            onClick = onJoin,
        )
        JoinChoiceItem(
            symbol = "rss_feed",
            title = stringResource(R.string.follow_read_without_joining),
            note = stringResource(R.string.join_menu_follow_note),
            iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
            onClick = onReadWithoutJoining,
        )
    }
}

@Composable
private fun JoinChoiceItem(
    symbol: String,
    title: String,
    note: String,
    iconTint: Color,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = {
            Column(modifier = Modifier.padding(vertical = 10.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        leadingIcon = { Symbol(name = symbol, tint = iconTint, size = 22.dp) },
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 16.dp),
        modifier = Modifier.semantics { role = Role.Button },
    )
}

/** Gap between the pill's edge and its button. */
private val PILL_INSET = 6.dp
