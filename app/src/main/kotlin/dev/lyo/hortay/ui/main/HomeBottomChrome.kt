package dev.lyo.hortay.ui.main

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.ui.media.AudioMiniPlayer
import dev.lyo.hortay.ui.media.AudioMiniPlayerState
import dev.lyo.hortay.ui.media.AudioPlaybackSession
import dev.lyo.hortay.ui.theme.HortaySpacing

/**
 * Height in px, from the screen's bottom edge, of the Home bottom chrome that STAYS on screen
 * while the nav bar is collapsed (the audio mini-player resting above the system bar), `0` when
 * nothing stays. Floating content that rides the collapse (the feed's split button, the guest
 * FAB) travels by `bottomPadding - pinned` instead of the whole bottom padding, so it comes to
 * rest above the mini-player rather than behind it. Read it in the draw / layout phase.
 */
val LocalPinnedBottomChrome = staticCompositionLocalOf<FloatState?> { null }

/**
 * The Home tab scaffold's bottom bar, shared by MainScaffold and the guest WebModeScaffold: the
 * audio mini-player stacked above the floating nav bar in ONE slot, so the tab content's bottom
 * padding (and everything sitting on it) clears both while they are shown.
 *
 * When the feed collapses the nav bar on scroll ([navBarCollapse] 0 → 1) the bar slides fully
 * off screen, but the mini-player only slides DOWN into the row the bar vacates, coming to rest
 * [HortaySpacing.sm] above the system navigation inset — the controls of what is playing stay
 * reachable (Telegram). It used to ride the whole slot off screen with the bar. Both are
 * `graphicsLayer` translations: pointer input follows them, and the layout (hence the content
 * padding) never changes with the collapse. [pinned] is written with the height that stays on
 * screen for [LocalPinnedBottomChrome].
 */
@Composable
internal fun HomeBottomChrome(
    navBarCollapse: MutableFloatState,
    miniPlayerVisible: Boolean,
    miniPlayer: AudioMiniPlayerState,
    pinned: MutableFloatState,
    onOpenSource: ((AudioPlaybackSession.MessageRef) -> Unit)?,
    modifier: Modifier = Modifier,
    speechStrip: @Composable (modifier: Modifier, stripModifier: Modifier) -> Unit = { _, _ -> },
    navBar: @Composable (Modifier) -> Unit,
) {
    val density = LocalDensity.current
    var navBarHeightPx by remember { mutableIntStateOf(0) }
    val systemBarPx = WindowInsets.navigationBars.getBottom(density)
    val gapPx = with(density) { HortaySpacing.sm.toPx() }
    // What stays on screen with the bar collapsed: the strip, its top gap, and the room under
    // it down to the screen edge (the system bar inset plus the same gap).
    val pinnedPx = if (miniPlayerVisible) with(density) { miniPlayer.clearance.toPx() } + systemBarPx + gapPx else 0f
    SideEffect { pinned.floatValue = pinnedPx }
    val ridesCollapse = Modifier.graphicsLayer {
        // The bar's height minus what it leaves under the strip once gone.
        val travel = (navBarHeightPx - systemBarPx - gapPx).coerceAtLeast(0f)
        translationY = navBarCollapse.floatValue * travel
    }
    val stripGutters = Modifier
        .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
        .padding(horizontal = HortaySpacing.lg)
        .padding(top = HortaySpacing.sm)
    Column(modifier = modifier) {
        // The read-aloud strip rides with the mini-player, stacked above it.
        speechStrip(ridesCollapse, stripGutters)
        AudioMiniPlayer(
            visible = miniPlayerVisible,
            state = miniPlayer,
            onOpenSource = onOpenSource,
            modifier = ridesCollapse,
            stripModifier = stripGutters,
        )
        navBar(
            Modifier
                .onSizeChanged { navBarHeightPx = it.height }
                .graphicsLayer { translationY = navBarCollapse.floatValue * (size.height + 24.dp.toPx()) },
        )
    }
}
