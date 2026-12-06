@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
)

package dev.lyo.hortay.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.data.FeedOrder
import dev.lyo.hortay.ui.components.OptionCardChoice
import dev.lyo.hortay.ui.components.OptionHint
import dev.lyo.hortay.ui.components.rememberExpandedSheetState
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.theme.HortayAlpha
import dev.lyo.hortay.ui.theme.HortaySpacing
import kotlinx.collections.immutable.persistentListOf

/**
 * One-time first-run question: which direction should the feed read? The default
 * ([FeedOrder.OldestUnreadFirst], "like a chat") is unusual and used to go unexplained.
 *
 * [current] preselects the stored order. [onConfirm] receives the chosen order; [onDismiss]
 * fires for any dismissal without a choice. The host marks the one-shot flag in both cases
 * so the sheet never appears twice.
 *
 * Layout: the two option cards carry only a label and a short, parallel subtitle so they stay
 * the same height; the fuller explanation of the selected option sits in one supporting line
 * under them. Everything outside the cards is start-aligned, like the app's other sheets.
 */
@Composable
fun FeedOrderOnboardingSheet(
    current: FeedOrder,
    onConfirm: (FeedOrder) -> Unit,
    onDismiss: () -> Unit,
) {
    var picked by remember { mutableStateOf<FeedOrder?>(null) }
    val selected = picked ?: current
    val haptics = LocalHapticFeedback.current
    val select: (FeedOrder) -> Unit = { order ->
        if (order != selected) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        picked = order
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberExpandedSheetState(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = HortaySpacing.xl)
                .navigationBarsPadding(),
        ) {
            Text(
                text = stringResource(R.string.onboarding_feed_order_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(HortaySpacing.md))
            FeedOrderOptions(selected = selected, onSelect = select)
            Spacer(Modifier.height(HortaySpacing.md))
            FeedOrderHint(selected = selected)
            Spacer(Modifier.height(ACTIONS_GAP))
            Button(
                onClick = { onConfirm(selected) },
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = BUTTON_MIN_HEIGHT),
            ) {
                Text(stringResource(R.string.onboarding_feed_order_confirm))
            }
            Spacer(Modifier.height(HortaySpacing.md))
            Text(
                text = stringResource(
                    R.string.onboarding_feed_order_footer,
                    stringResource(R.string.nav_profile),
                    stringResource(R.string.settings_section_feed),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(HortaySpacing.xl))
        }
    }
}

/**
 * The two options as [OptionCardChoice] cards: each carries only a label and a short, parallel
 * subtitle so they stay the same height; unselected cards wear the sheet's own surface.
 */
@Composable
private fun FeedOrderOptions(
    selected: FeedOrder,
    onSelect: (FeedOrder) -> Unit,
) {
    OptionCardChoice(
        options = FEED_ORDER_OPTIONS,
        selected = selected,
        onSelect = onSelect,
        label = { order ->
            stringResource(
                if (order == FeedOrder.Newest) R.string.settings_feed_order_newest_title
                else R.string.settings_feed_order_oldest_title,
            )
        },
        description = { order ->
            stringResource(
                if (order == FeedOrder.Newest) R.string.onboarding_feed_order_newest_desc
                else R.string.onboarding_feed_order_oldest_desc,
            )
        },
        sketch = { order -> FeedOrderSchematic(newestOnTop = order == FeedOrder.Newest) },
        unselectedContainerColor = BottomSheetDefaults.ContainerColor,
    )
}

/**
 * Supporting line under the cards with the fuller explanation of the selected option; it keeps
 * the height of the longer text so the button below never jumps (see [OptionHint]).
 */
@Composable
private fun FeedOrderHint(selected: FeedOrder) {
    OptionHint(
        options = FEED_ORDER_OPTIONS,
        selected = selected,
        text = { order ->
            stringResource(
                if (order == FeedOrder.Newest) R.string.onboarding_feed_order_newest_hint
                else R.string.onboarding_feed_order_oldest_hint,
            )
        },
    )
}

/**
 * Decorative schematic on one fixed grid for both options: three start-aligned bars of fixed
 * widths, the newest one (top or bottom) in the primary colour, and an arrow in the same slot
 * pointing to where new posts arrive. The bar column mirrors in RTL with the Row; the arrow is
 * vertical and needs no mirroring.
 */
@Composable
private fun FeedOrderSchematic(newestOnTop: Boolean) {
    val accent = MaterialTheme.colorScheme.primary
    val quiet = LocalContentColor.current.copy(alpha = HortayAlpha.HAIRLINE)
    val highlighted = if (newestOnTop) 0 else SCHEMATIC_BAR_WIDTHS.lastIndex
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(verticalArrangement = Arrangement.spacedBy(SCHEMATIC_BAR_GAP)) {
            SCHEMATIC_BAR_WIDTHS.forEachIndexed { index, width ->
                SchematicBar(width = width, color = if (index == highlighted) accent else quiet)
            }
        }
        Spacer(Modifier.width(HortaySpacing.sm))
        Symbol(
            name = if (newestOnTop) "arrow_upward" else "arrow_downward",
            contentDescription = null,
            tint = accent,
            size = SCHEMATIC_ARROW_SIZE,
        )
    }
}

@Composable
private fun SchematicBar(width: Dp, color: Color) {
    Box(
        Modifier
            .size(width = width, height = SCHEMATIC_BAR_HEIGHT)
            .clip(RoundedCornerShape(SCHEMATIC_BAR_HEIGHT / 2))
            .background(color),
    )
}

private val FEED_ORDER_OPTIONS = persistentListOf(FeedOrder.Newest, FeedOrder.OldestUnreadFirst)

private val BUTTON_MIN_HEIGHT = 48.dp

/** Gap between the content and the action button, as in the archive onboarding sheet. */
private val ACTIONS_GAP = 20.dp

private val SCHEMATIC_BAR_WIDTHS = listOf(44.dp, 32.dp, 40.dp)
private val SCHEMATIC_BAR_HEIGHT = 8.dp
private val SCHEMATIC_BAR_GAP = 8.dp
private val SCHEMATIC_ARROW_SIZE = 24.dp
