@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.ui.theme.HortayAlpha
import dev.lyo.hortay.ui.theme.HortaySpacing
import dev.lyo.hortay.ui.util.rememberReducedMotion
import kotlinx.collections.immutable.ImmutableList

/**
 * A single-choice picker drawn as illustrated option cards: side by side as equal-height cards,
 * or stacked as full-width rows once the font scale or the available width would squeeze the
 * labels (font scale ≥ [OPTION_STACK_FONT_SCALE], or narrower than [minSideBySideWidth]). The
 * container is a `selectableGroup` and every card a radio button, so TalkBack reads "1 of 3,
 * selected" like any radio list.
 *
 * Shared by the first-run feed-order sheet and Settings → Feed view, so both pickers look and
 * behave the same; callers supply only the sketch and the texts per option.
 *
 * [unselectedContainerColor] is the colour of a card that isn't picked — the surface it sits on
 * (a sheet's container, a settings tile), so an unselected card reads as part of the page.
 */
@Composable
fun <T> OptionCardChoice(
    options: ImmutableList<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: @Composable (T) -> String,
    sketch: @Composable (T) -> Unit,
    modifier: Modifier = Modifier,
    description: (@Composable (T) -> String)? = null,
    unselectedContainerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    minSideBySideWidth: Dp = OPTION_MIN_SIDE_BY_SIDE_WIDTH,
) {
    val largeFont = LocalDensity.current.fontScale >= OPTION_STACK_FONT_SCALE
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val stacked = largeFont || maxWidth < minSideBySideWidth
        if (stacked) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(HortaySpacing.md),
            ) {
                options.forEach { option ->
                    key(option) {
                        OptionCard(
                            selected = option == selected,
                            label = label(option),
                            description = description?.invoke(option),
                            stacked = true,
                            onClick = { onSelect(option) },
                            unselectedContainerColor = unselectedContainerColor,
                            modifier = Modifier.fillMaxWidth(),
                        ) { sketch(option) }
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Max)
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(HortaySpacing.md),
            ) {
                options.forEach { option ->
                    key(option) {
                        OptionCard(
                            selected = option == selected,
                            label = label(option),
                            description = description?.invoke(option),
                            stacked = false,
                            onClick = { onSelect(option) },
                            unselectedContainerColor = unselectedContainerColor,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        ) { sketch(option) }
                    }
                }
            }
        }
    }
}

/**
 * One illustrated option. Selected: secondary-container fill, a 2 dp primary outline and a check
 * badge in the top end corner (end of the row when [stacked]). Unselected:
 * [unselectedContainerColor] with a 1 dp outlineVariant hairline. Colours crossfade on the
 * motion scheme's effects spec, and snap under reduced motion.
 *
 * [stacked] lays the [sketch] at the start of a full-width row with the texts beside it;
 * otherwise the sketch sits above centred texts. The card carries `Role.RadioButton` selectable
 * semantics — place it in a container with `Modifier.selectableGroup()` (as [OptionCardChoice]
 * does).
 */
@Composable
fun OptionCard(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String? = null,
    stacked: Boolean = false,
    unselectedContainerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    sketch: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val colorSpec: AnimationSpec<Color> =
        if (rememberReducedMotion()) snap() else MaterialTheme.motionScheme.defaultEffectsSpec()
    val container by animateColorAsState(
        targetValue = if (selected) cs.secondaryContainer else unselectedContainerColor,
        animationSpec = colorSpec,
        label = "optionCardContainer",
    )
    val content by animateColorAsState(
        targetValue = if (selected) cs.onSecondaryContainer else cs.onSurface,
        animationSpec = colorSpec,
        label = "optionCardContent",
    )
    val outline by animateColorAsState(
        targetValue = if (selected) cs.primary else cs.outlineVariant,
        animationSpec = colorSpec,
        label = "optionCardOutline",
    )
    val shape = RoundedCornerShape(OPTION_CARD_CORNER)
    Surface(
        shape = shape,
        color = container,
        contentColor = content,
        border = BorderStroke(if (selected) 2.dp else 1.dp, outline),
        modifier = modifier
            .heightIn(min = OPTION_CARD_MIN_HEIGHT)
            .clip(shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
    ) {
        if (stacked) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(HortaySpacing.lg),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                sketch()
                Spacer(Modifier.width(HortaySpacing.lg))
                Column(Modifier.weight(1f)) {
                    Text(text = label, style = MaterialTheme.typography.titleSmall)
                    if (description != null) {
                        Spacer(Modifier.height(HortaySpacing.xxs))
                        Text(
                            text = description,
                            style = MaterialTheme.typography.bodySmall,
                            color = content.copy(alpha = HortayAlpha.QUIET),
                        )
                    }
                }
                Spacer(Modifier.width(HortaySpacing.sm))
                OptionSelectedBadge(visible = selected)
            }
        } else {
            Box(Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(HortaySpacing.lg),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    sketch()
                    Spacer(Modifier.height(HortaySpacing.md))
                    Text(
                        text = label,
                        style = MaterialTheme.typography.titleSmall,
                        textAlign = TextAlign.Center,
                    )
                    if (description != null) {
                        Spacer(Modifier.height(HortaySpacing.xxs))
                        Text(
                            text = description,
                            style = MaterialTheme.typography.bodySmall,
                            color = content.copy(alpha = HortayAlpha.QUIET),
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                OptionSelectedBadge(
                    visible = selected,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(HortaySpacing.sm),
                )
            }
        }
    }
}

/**
 * Supporting line under an [OptionCardChoice] with the fuller explanation of the selected option.
 * Every option's text is laid out on top of the others and they crossfade, so the line keeps the
 * height of the longest one and whatever sits below never jumps when the selection changes.
 * Only the shown text is exposed to accessibility.
 */
@Composable
fun <T> OptionHint(
    options: ImmutableList<T>,
    selected: T,
    text: @Composable (T) -> String,
    modifier: Modifier = Modifier,
) {
    val alphaSpec: AnimationSpec<Float> =
        if (rememberReducedMotion()) snap() else MaterialTheme.motionScheme.defaultEffectsSpec()
    Box(modifier.fillMaxWidth()) {
        options.forEach { option ->
            key(option) {
                val shown = option == selected
                val alpha by animateFloatAsState(
                    targetValue = if (shown) 1f else 0f,
                    animationSpec = alphaSpec,
                    label = "optionHintAlpha",
                )
                Text(
                    text = text(option),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer { this.alpha = alpha }
                        .then(if (shown) Modifier else Modifier.clearAndSetSemantics {}),
                )
            }
        }
    }
}

/**
 * Small filled check in the primary colour. Always occupies its slot so the card content never
 * shifts; only its alpha and scale animate. Decorative: the card's own `selected` semantics
 * already carry the state.
 */
@Composable
private fun OptionSelectedBadge(visible: Boolean, modifier: Modifier = Modifier) {
    val progressSpec: AnimationSpec<Float> =
        if (rememberReducedMotion()) snap() else MaterialTheme.motionScheme.defaultEffectsSpec()
    val progress by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = progressSpec,
        label = "optionCardBadge",
    )
    val fill = MaterialTheme.colorScheme.primary
    val mark = MaterialTheme.colorScheme.onPrimary
    Canvas(
        modifier
            .size(OPTION_BADGE_SIZE)
            .graphicsLayer {
                alpha = progress
                val scale = OPTION_BADGE_MIN_SCALE + (1f - OPTION_BADGE_MIN_SCALE) * progress
                scaleX = scale
                scaleY = scale
            },
    ) {
        drawCircle(color = fill)
        val w = size.width
        val check = Path().apply {
            moveTo(w * 0.29f, w * 0.52f)
            lineTo(w * 0.44f, w * 0.66f)
            lineTo(w * 0.72f, w * 0.37f)
        }
        drawPath(
            path = check,
            color = mark,
            style = Stroke(width = w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/** Font scale from which side-by-side cards would squeeze their labels. */
private const val OPTION_STACK_FONT_SCALE = 1.5f

/** Below this content width two cards no longer fit their labels on one line each. */
private val OPTION_MIN_SIDE_BY_SIDE_WIDTH = 280.dp

private val OPTION_CARD_CORNER = 20.dp
private val OPTION_CARD_MIN_HEIGHT = 48.dp
private val OPTION_BADGE_SIZE = 20.dp
private const val OPTION_BADGE_MIN_SCALE = 0.6f
