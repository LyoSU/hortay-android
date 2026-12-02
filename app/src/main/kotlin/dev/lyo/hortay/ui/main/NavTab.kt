package dev.lyo.hortay.ui.main

import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import dev.lyo.hortay.R
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Bottom-nav tabs. [symbol] is the Material Symbols ligature name (rendered via the
 * [dev.lyo.hortay.ui.icons.Symbol] composable in [FloatingNavBar]). [labelRes] is
 * resolved at draw time with `stringResource` so the tab name follows the active
 * locale.
 */
enum class NavTab(@StringRes val labelRes: Int, val symbol: String) {
    Feed(R.string.nav_feed, "home"),
    Channels(R.string.nav_channels, "campaign"),
    Saved(R.string.nav_saved, "bookmark"),
    Profile(R.string.nav_profile, "person"),
}

/**
 * Re-selection of the tab that is already active in the [FloatingNavBar]. Material guidance:
 * re-selecting a destination scrolls it back to its top. Feed and Saved get this through
 * `TimelineScreen`'s `homeTapTrigger`; a screen that owns its own list state (Channels,
 * Settings) collects [events] for its tab and scrolls its list to the top:
 *
 * ```
 * val reselect = LocalTabReselect.current
 * LaunchedEffect(reselect, listState) {
 *     reselect?.events?.filter { it == NavTab.Channels }?.collect { listState.animateScrollToItem(0) }
 * }
 * ```
 *
 * Hot and lossy by design: a re-tap only means something to the screen on display, which is
 * collecting at that moment.
 */
@Stable
class TabReselectSignal {
    private val _events = MutableSharedFlow<NavTab>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<NavTab> = _events.asSharedFlow()

    fun reselect(tab: NavTab) {
        _events.tryEmit(tab)
    }
}

/** Provided by both scaffolds around the tab content; null outside them. */
val LocalTabReselect = staticCompositionLocalOf<TabReselectSignal?> { null }
