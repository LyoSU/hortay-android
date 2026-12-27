@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.main

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.nav.AppNavKey
import dev.lyo.hortay.data.nav.ChannelKey
import dev.lyo.hortay.data.nav.CommentsKey
import dev.lyo.hortay.data.nav.WebChannelKey
import dev.lyo.hortay.data.web.WebPostAdapter
import dev.lyo.hortay.ui.icons.Symbol

/**
 * How the app's shell is laid out in the current window, by Material's window size classes.
 * Follows the window, not the device: split screen, a folded phone and a resized desktop
 * window all change it live.
 */
enum class WindowLayout {
    /** Phones, and phones in landscape: floating bottom bar, details cover the tabs. */
    Compact,

    /** Medium width: a navigation rail that stays on details, one pane beside it. */
    Rail,

    /** Expanded width: the rail, the tab's list and the open detail side by side. */
    TwoPane,
    ;

    val hasRail: Boolean get() = this != Compact
}

/** A short window (a phone in landscape) stays [WindowLayout.Compact] however wide it is. */
internal fun windowLayoutFor(width: Dp, height: Dp): WindowLayout = when {
    height < MEDIUM_HEIGHT || width < MEDIUM_WIDTH -> WindowLayout.Compact
    width < EXPANDED_WIDTH -> WindowLayout.Rail
    else -> WindowLayout.TwoPane
}

@Composable
internal fun rememberWindowLayout(): WindowLayout {
    val size = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) { windowLayoutFor(size.width.toDp(), size.height.toDp()) }
}

/**
 * The tabs as Material's navigation rail, for windows with [WindowLayout.hasRail]. It sits
 * beside the NavDisplay rather than inside the Home entry, so it stays while a detail is open.
 */
@Composable
internal fun HortayNavRail(
    selected: NavTab,
    onSelect: (NavTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    WideNavigationRail(
        modifier = modifier.fillMaxHeight(),
        windowInsets = NavRailInsets,
        arrangement = Arrangement.Center,
    ) {
        NavTab.entries.forEach { tab ->
            WideNavigationRailItem(
                selected = tab == selected,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                    onSelect(tab)
                },
                icon = { Symbol(name = tab.symbol, contentDescription = null, size = 24.dp, filled = tab == selected) },
                label = {
                    Text(
                        text = stringResource(tab.labelRes),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                },
                railExpanded = false,
            )
        }
    }
}

/** The system bars and the cutout on the rail's side; what is beside the rail doesn't pad for them. */
internal val NavRailInsets: WindowInsets
    @Composable get() = WindowInsets.systemBars.union(WindowInsets.displayCutout)
        .only(WindowInsetsSides.Vertical + WindowInsetsSides.Start)

/** For the content beside the rail: its start edge isn't the window's. */
@Composable
internal fun Modifier.besideNavRail(rail: Boolean): Modifier =
    if (rail) consumeWindowInsets(NavRailInsets.only(WindowInsetsSides.Start)) else this

/** What fills the bottom bar's slot when the tabs are on the rail: the system bar's height. */
@Composable
internal fun NavRailBottomSpace(modifier: Modifier = Modifier) {
    Spacer(modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
}

/**
 * The detail opened from the list beside it, so its row can be marked; null outside a
 * two-pane Home. A [State] read per row, so opening a post recomposes two rows, not the list.
 */
internal val LocalOpenDetail = staticCompositionLocalOf<State<AppNavKey?>?> { null }

internal fun AppNavKey?.isPost(post: TimelinePost): Boolean =
    this is CommentsKey && anchor.chatId == post.chatId && anchor.id == post.id

/** The same screen for a list row: a post counts as itself whatever its counters say now. */
internal fun isSameDetail(open: AppNavKey, key: AppNavKey): Boolean =
    open == key || (key is CommentsKey && open.isPost(key.anchor))

internal fun AppNavKey?.isChannel(chatId: Long): Boolean = when (this) {
    is ChannelKey -> this.chatId == chatId
    is WebChannelKey -> WebPostAdapter.stableChatId(username) == chatId
    else -> false
}

/** Whether the detail pane shows [chatId]'s channel, opened from this list. */
@Composable
internal fun isChannelOpenBeside(chatId: Long): Boolean {
    val detail = LocalOpenDetail.current ?: return false
    val open by remember(detail, chatId) { derivedStateOf { detail.value.isChannel(chatId) } }
    return open
}

/** Tints the feed row whose post is open in the detail pane. Draw phase only. */
@Composable
internal fun Modifier.markWhenOpenBeside(post: TimelinePost): Modifier {
    val detail = LocalOpenDetail.current ?: return this
    val tint = MaterialTheme.colorScheme.primary.copy(alpha = OPEN_ROW_TINT_ALPHA)
    return drawWithContent {
        drawContent()
        if (detail.value.isPost(post)) drawRect(tint)
    }
}

private val MEDIUM_WIDTH = 600.dp
private val EXPANDED_WIDTH = 840.dp
private val MEDIUM_HEIGHT = 480.dp

private const val OPEN_ROW_TINT_ALPHA = 0.08f
