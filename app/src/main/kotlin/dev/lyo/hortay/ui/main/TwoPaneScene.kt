@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.main

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SceneStrategy
import androidx.navigation3.scene.SceneStrategyScope
import androidx.navigation3.scene.SinglePaneSceneStrategy
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.theme.HortaySpacing

/**
 * Scene strategies for a NavDisplay whose stack root is a list and whose other keys are details
 * opened from it: with [twoPane] the root and the top detail share the window
 * ([TwoPaneScene]), otherwise every entry is full screen, as on a phone. [placeholder] fills the
 * detail pane while nothing is open.
 *
 * Hand-written instead of Material's `ListDetailSceneStrategy` (adaptive-navigation3): that one
 * by default pops a whole chain of details on one Back and swaps them without a transition.
 */
@Composable
internal fun <T : Any> rememberPaneStrategies(
    twoPane: Boolean,
    placeholder: @Composable () -> Unit,
): List<SceneStrategy<T>> = remember(twoPane) {
    if (twoPane) listOf(TwoPaneStrategy(placeholder), SinglePaneSceneStrategy()) else listOf(SinglePaneSceneStrategy())
}

private class TwoPaneStrategy<T : Any>(private val placeholder: @Composable () -> Unit) : SceneStrategy<T> {
    override fun SceneStrategyScope<T>.calculateScene(entries: List<NavEntry<T>>): Scene<T> =
        TwoPaneScene(entries, placeholder, onBack)
}

/**
 * The root entry at the start, the top one at the end. The key is constant, so pushing, popping
 * and replacing details stay inside one scene: the list never moves, and only the detail pane
 * animates ([paneMove]).
 */
private class TwoPaneScene<T : Any>(
    private val stack: List<NavEntry<T>>,
    private val placeholder: @Composable () -> Unit,
    private val onBack: () -> Unit,
) : Scene<T> {
    private val list = stack.first()
    private val detail = stack.last().takeIf { stack.size > 1 }

    override val key: Any = "two-pane"
    override val entries: List<NavEntry<T>> = listOfNotNull(list, detail)
    override val previousEntries: List<NavEntry<T>> = stack.dropLast(1)

    override val content: @Composable () -> Unit = {
        // Takes Back before NavDisplay does: its predictive seek runs between scenes, and here
        // both ends are the same scene, so the gesture would swap the detail on its first pixel.
        // Registered before the panes, so a screen's own handler (search, a menu) still wins.
        BackHandler(enabled = detail != null) { onBack() }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val listWidth = listPaneWidth(maxWidth)
            Row(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .width(listWidth)
                        .fillMaxHeight()
                        // The other pane is on that side, not the window's edge.
                        .consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.End)),
                ) { list.Content() }
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                DetailPane(
                    Modifier
                        .weight(1f)
                        .consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Start)),
                )
            }
        }
    }

    @Composable
    private fun DetailPane(modifier: Modifier = Modifier) {
        val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
        val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
        AnimatedContent(
            targetState = PaneState(detail, stack.map { it.contentKey }),
            contentKey = { it.entry?.contentKey },
            transitionSpec = {
                when (paneMove(initialState.path, targetState.path)) {
                    PaneMove.Forward ->
                        slideInHorizontally(spatial) { it } togetherWith slideOutHorizontally(spatial) { -it / 3 }
                    PaneMove.Back ->
                        (slideInHorizontally(spatial) { -it / 3 } togetherWith slideOutHorizontally(spatial) { it })
                            .apply { targetContentZIndex = -1f }
                    PaneMove.Replace -> fadeIn(effects) togetherWith fadeOut(effects)
                }
            },
            label = "detail-pane",
            modifier = modifier.fillMaxHeight().clipToBounds(),
        ) { state ->
            if (state.entry != null) state.entry.Content() else placeholder()
        }
    }

    // NavDisplay re-targets its transition whenever the scene is unequal to the last one.
    override fun equals(other: Any?): Boolean = other is TwoPaneScene<*> && stack == other.stack

    override fun hashCode(): Int = stack.hashCode()
}

@Immutable
private data class PaneState<T : Any>(val entry: NavEntry<T>?, val path: List<Any>)

internal enum class PaneMove { Forward, Back, Replace }

/**
 * How the detail pane gets from the stack [from] to [to] (content keys, root first): a push on
 * the open detail slides forward, a pop slides back. Anything else — another row picked in the
 * list, the first detail, the last one closed — is a crossfade.
 */
internal fun paneMove(from: List<Any>, to: List<Any>): PaneMove = when {
    from.size < 2 || to.size < 2 -> PaneMove.Replace
    to.size > from.size && to.subList(0, from.size) == from -> PaneMove.Forward
    to.size < from.size && from.subList(0, to.size) == to -> PaneMove.Back
    else -> PaneMove.Replace
}

/** The list keeps a phone's width; the detail pane gets the rest. */
internal fun listPaneWidth(available: Dp): Dp = (available * LIST_PANE_FRACTION).coerceIn(LIST_PANE_MIN, LIST_PANE_MAX)

/**
 * Opens [key] over the stack's root. [replace] is for a row picked in the list beside the detail
 * pane: it takes the place of whatever was open, instead of piling up behind Back. A row that is
 * open already ([isSame]) only closes what was opened from it.
 */
internal fun <T : Any> MutableList<T>.openDetail(
    key: T,
    replace: Boolean,
    isSame: (T, T) -> Boolean = { a, b -> a == b },
) {
    if (!replace || size <= 1) {
        add(key)
        return
    }
    if (isSame(this[1], key)) {
        while (size > 2) removeAt(lastIndex)
        return
    }
    // One change for observers: the pane must not see the empty stack in between.
    Snapshot.withMutableSnapshot {
        popToRoot()
        add(key)
    }
}

/** Closes every detail; the root stays. */
internal fun <T : Any> MutableList<T>.popToRoot() {
    while (size > 1) removeAt(lastIndex)
}

/**
 * Horizontal shared axis for a pushed detail: it slides in from the side while the screen below
 * moves a third of the width.
 *
 * The slides carry no `animationSpec`, Navigation 3's canonical setup, because
 * [detailPop] also drives the predictive back gesture: a fast spring scrubbed by raw finger
 * progress has a non-linear response near 0, and the drag jerked at its start. Do NOT add a spec
 * here to "settle faster".
 *
 * Switching between one and two panes (the window was resized, a tab without a detail pane was
 * picked) is a change of layout, not a navigation, and doesn't animate.
 */
internal fun <T : Any> AnimatedContentTransitionScope<Scene<T>>.detailPush(): ContentTransform =
    if (panesChanged()) noTransition() else slideInHorizontally { it } togetherWith slideOutHorizontally { -it / 3 }

/** [detailPush] reversed; also the predictive-back preview. */
internal fun <T : Any> AnimatedContentTransitionScope<Scene<T>>.detailPop(): ContentTransform =
    if (panesChanged()) noTransition() else slideInHorizontally { -it / 3 } togetherWith slideOutHorizontally { it }

private fun <T : Any> AnimatedContentTransitionScope<Scene<T>>.panesChanged(): Boolean =
    (initialState is TwoPaneScene<*>) != (targetState is TwoPaneScene<*>)

private fun noTransition(): ContentTransform = EnterTransition.None togetherWith ExitTransition.None

/** The detail pane with nothing open. */
@Composable
internal fun DetailPlaceholder(symbol: String, text: String?, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
            .padding(HortaySpacing.xl),
        verticalArrangement = Arrangement.spacedBy(HortaySpacing.md, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Symbol(
            name = symbol,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.outline,
            size = 48.dp,
        )
        if (text != null) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

private const val LIST_PANE_FRACTION = 0.42f
private val LIST_PANE_MIN = 340.dp
private val LIST_PANE_MAX = 480.dp
