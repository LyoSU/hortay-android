package dev.lyo.hortay.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.theme.DarkStatusColors
import dev.lyo.hortay.ui.theme.LightStatusColors
import dev.lyo.hortay.ui.util.rememberReducedMotion
import kotlinx.coroutines.delay
import kotlin.math.ceil
import kotlin.time.TimeSource

/**
 * Bottom chrome a screen floats over its content that the scaffold-level
 * [HortaySnackbarHost] doesn't know about (e.g. the channel join bar), so toasts lift above it
 * instead of covering its buttons, as Telegram lifts its toasts above bottom bars.
 *
 * The scaffold owns one instance and provides it through [LocalSnackbarBottomObstruction]
 * around both its content and its snackbar host; the host adds [height] (animated with the
 * motion scheme) on top of the clearance its caller already gives it — system bars, the
 * floating tab bar, the audio mini-player. Screens report through [ReportSnackbarObstruction]
 * only the part ABOVE that clearance. Reports are keyed per call site, so two screens composed
 * together during a Navigation 3 transition can't clobber each other (the tallest wins), and a
 * report is dropped when its call site leaves composition — popping the screen resets the lift.
 */
@Stable
class SnackbarBottomObstruction {
    private val heights = mutableStateMapOf<Any, Dp>()

    /** Tallest obstruction currently reported; 0 when none. */
    val height: Dp get() = heights.values.maxOrNull() ?: 0.dp

    internal fun report(owner: Any, height: Dp) {
        if (height > 0.dp) heights[owner] = height else heights.remove(owner)
    }

    internal fun clear(owner: Any) {
        heights.remove(owner)
    }
}

/** Scaffold-scoped [SnackbarBottomObstruction]; null outside a scaffold that hosts toasts. */
val LocalSnackbarBottomObstruction = staticCompositionLocalOf<SnackbarBottomObstruction?> { null }

/**
 * Reports [height] of bottom chrome this call site floats above the scaffold's own clearance,
 * for as long as it stays in composition. Pass 0 while the chrome is hidden.
 */
@Composable
fun ReportSnackbarObstruction(height: Dp) {
    val holder = LocalSnackbarBottomObstruction.current
    val owner = remember { Any() }
    SideEffect { holder?.report(owner, height) }
    DisposableEffect(holder) { onDispose { holder?.clear(owner) } }
}

/**
 * Tone of a [HortaySnackbarVisuals] message; picks the leading icon. Mirrors
 * [dev.lyo.hortay.data.UserMessageBus.Severity] without making `ui/components` depend on
 * the data layer.
 */
enum class HortaySnackbarTone { Info, Warning, Error }

/**
 * [SnackbarVisuals] carrying what the plain Material visuals can't: the [tone] (leading icon)
 * and, for an undo, the countdown window [undoWindowMs].
 *
 * With [undoWindowMs] set the Material duration is [SnackbarDuration.Indefinite] and
 * [HortaySnackbarHost] times the message itself, so the ring and the dismissal run off the
 * same clock. A plain `showSnackbar(String)` still works everywhere and renders as [tone] Info.
 */
@Stable
class HortaySnackbarVisuals(
    override val message: String,
    override val actionLabel: String? = null,
    val tone: HortaySnackbarTone = HortaySnackbarTone.Info,
    val undoWindowMs: Long? = null,
    duration: SnackbarDuration = if (actionLabel == null) SnackbarDuration.Short else SnackbarDuration.Long,
) : SnackbarVisuals {
    override val withDismissAction: Boolean get() = false
    override val duration: SnackbarDuration =
        if (undoWindowMs != null) SnackbarDuration.Indefinite else duration
}

/**
 * The app's one snackbar: every screen's `snackbarHost` goes through here so messages look
 * and behave the same everywhere. Modelled on Telegram's Bulletin / UndoView rather than the
 * stock Material 3 snackbar, which read as dated: a long channel name wrapped to three lines
 * next to an action button that took a third of the width.
 *
 * - **A compact solid card**, `inverseSurface` / `inverseOnSurface` with a soft shadow, like
 *   Telegram's dark toast. The inverse role keeps it legible over any content in both themes
 *   (dark card on a light feed, light card on a dark one). Not the glass material of the nav
 *   bar: a translucent toast loses contrast over photos, and not the earlier tonal
 *   `surfaceContainerHighest`, which blended into sheets and cards in the light theme.
 * - **One line of text when it fits**, so a short toast stays a compact one-line card that
 *   covers as little of the feed as possible. A longer message wraps to two lines (three at
 *   large font scale) and ellipsizes only past that. It used to be clamped to one line
 *   always, on the theory that the long part is a channel name the user already knows — but
 *   next to an action that left ~170 dp, and messages that ARE the information ("Paid
 *   reactions can only b…", 69 characters in German) could not be read at all. When the
 *   message does not fit on one line beside its action, the action moves under the text
 *   ([BulletinLayout]). The full text stays in the semantics tree, so TalkBack reads it whole.
 * - **A leading icon** for the tone — info, a caution-tinted triangle for a warning, an
 *   error-tinted circle for an error — popping in with a short scale and fade, none under
 *   reduced motion.
 * - **A compact trailing text action** (Undo, Retry, Open Telegram…) in `inversePrimary`, the
 *   Material colour for an action on an inverse surface, with tight padding instead of a
 *   wide button container.
 * - **Undo gets a countdown ring** in place of the icon ([HortaySnackbarVisuals.undoWindowMs]):
 *   the ring drains and the number inside counts the seconds left, as in Telegram, so the
 *   user can see how long the change can still be reversed instead of guessing when the
 *   message will vanish. The ring is drawn from frame time in the draw phase (no
 *   recomposition per frame) and the number recomposes once a second. Under reduced motion
 *   the ring steps once a second instead of draining smoothly; the number still counts.
 *   The ring is hidden from accessibility services so TalkBack isn't told every second; the
 *   window itself grows to the user's accessibility timeout, as Material does for its own
 *   durations.
 * - **Swipes away sideways** in either direction; a tap outside does nothing.
 *
 * Material's [SnackbarHost] still owns queueing, the enter / exit fade and the polite live
 * region that announces each message, so screen readers hear it once as it appears.
 */
@Composable
fun HortaySnackbarHost(hostState: SnackbarHostState, modifier: Modifier = Modifier) {
    // Ride above whatever bottom chrome the current screen floats (see
    // [SnackbarBottomObstruction]); the caller's modifier already clears the system bars,
    // the floating tab bar and the mini-player.
    val obstruction = LocalSnackbarBottomObstruction.current?.height ?: 0.dp
    val lift by animateDpAsState(
        targetValue = obstruction,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "snackbarLift",
    )
    // The expressive spatial spring overshoots, so settling back to 0 dips below it;
    // a negative padding throws.
    SnackbarHost(hostState, modifier.padding(bottom = lift.coerceAtLeast(0.dp))) { data ->
        val swipe = rememberSwipeToDismissBoxState()
        LaunchedEffect(swipe.currentValue) {
            if (swipe.currentValue != SwipeToDismissBoxValue.Settled) data.dismiss()
        }
        SwipeToDismissBox(state = swipe, backgroundContent = {}) {
            Bulletin(data)
        }
    }
}

@Composable
private fun Bulletin(data: SnackbarData) {
    val visuals = data.visuals
    val hortay = visuals as? HortaySnackbarVisuals
    val tone = hortay?.tone ?: HortaySnackbarTone.Info
    val reducedMotion = rememberReducedMotion()
    val countdown = hortay?.undoWindowMs?.let { rememberUndoCountdown(data, it, reducedMotion) }
    val colors = MaterialTheme.colorScheme
    val fontScale = LocalDensity.current.fontScale
    val actionLabel = visuals.actionLabel
    Surface(
        modifier = Modifier
            .padding(horizontal = BulletinMargin, vertical = BulletinMargin)
            .widthIn(max = BulletinMaxWidth)
            .fillMaxWidth(),
        shape = BulletinShape,
        color = colors.inverseSurface,
        contentColor = colors.inverseOnSurface,
        shadowElevation = 6.dp,
    ) {
        BulletinLayout(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .padding(start = 12.dp, end = if (actionLabel != null) 4.dp else 16.dp, top = 4.dp, bottom = 4.dp),
            leading = {
                if (countdown != null) {
                    UndoCountdownRing(countdown, reducedMotion, fontScale)
                } else {
                    ToneIcon(tone, reducedMotion)
                }
            },
            message = {
                Text(
                    text = visuals.message,
                    modifier = Modifier.padding(vertical = 6.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = if (fontScale >= LARGE_FONT_SCALE) 3 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            action = actionLabel?.let { label ->
                @Composable {
                    TextButton(
                        onClick = data::performAction,
                        colors = ButtonDefaults.textButtonColors(contentColor = colors.inversePrimary),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            },
        )
    }
}

/**
 * Lays out the bulletin's leading icon, message and optional action.
 *
 * - **Inline** (the compact one-line card): icon, message, action on one row, all centred
 *   vertically. Used whenever there is no action, or the message fits on one line beside it.
 *   Without an action the message may still wrap to its line limit.
 * - **Stacked**: when an action is present and the message would not fit on one line beside
 *   it, the message takes the whole row (wrapping to its line limit) and the action drops
 *   under it, aligned to the trailing edge, as Material's long-action snackbar does. The
 *   earlier layout kept everything on one row and ellipsized the message to whatever the
 *   action left over (~170 dp on a 360 dp phone), so messages like "Paid reactions can only
 *   b…" could not be read at all.
 */
@Composable
private fun BulletinLayout(
    leading: @Composable () -> Unit,
    message: @Composable () -> Unit,
    action: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Layout(
        contents = listOf(leading, message, action ?: NoAction),
        modifier = modifier,
    ) { (leadingMeasurables, messageMeasurables, actionMeasurables), constraints ->
        val gap = LeadingGap.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val leadingPlaceable = leadingMeasurables.firstOrNull()?.measure(loose)
        val leadingWidth = leadingPlaceable?.width ?: 0
        val textStart = leadingWidth + gap
        val messageMeasurable = messageMeasurables.first()
        val width = if (constraints.hasBoundedWidth) {
            constraints.maxWidth
        } else {
            textStart + messageMeasurable.maxIntrinsicWidth(Constraints.Infinity) +
                (actionMeasurables.firstOrNull()?.maxIntrinsicWidth(Constraints.Infinity) ?: 0)
        }
        val actionPlaceable = actionMeasurables.firstOrNull()
            ?.measure(Constraints(maxWidth = (width - textStart).coerceAtLeast(0)))
        val actionWidth = actionPlaceable?.width ?: 0
        val inlineTextWidth = (width - textStart - actionWidth).coerceAtLeast(0)
        if (actionPlaceable == null || messageMeasurable.maxIntrinsicWidth(Constraints.Infinity) <= inlineTextWidth) {
            val messagePlaceable = messageMeasurable.measure(Constraints(maxWidth = inlineTextWidth))
            val height = maxOf(
                constraints.minHeight,
                leadingPlaceable?.height ?: 0,
                messagePlaceable.height,
                actionPlaceable?.height ?: 0,
            )
            layout(width, height) {
                leadingPlaceable?.let { it.placeRelative(0, (height - it.height) / 2) }
                messagePlaceable.placeRelative(textStart, (height - messagePlaceable.height) / 2)
                actionPlaceable?.let { it.placeRelative(width - actionWidth, (height - it.height) / 2) }
            }
        } else {
            val textWidth = (width - textStart - StackedTextEndInset.roundToPx()).coerceAtLeast(0)
            val messagePlaceable = messageMeasurable.measure(Constraints(maxWidth = textWidth))
            val topHeight = maxOf(leadingPlaceable?.height ?: 0, messagePlaceable.height)
            val height = maxOf(constraints.minHeight, topHeight + actionPlaceable.height)
            layout(width, height) {
                leadingPlaceable?.let { it.placeRelative(0, (topHeight - it.height) / 2) }
                messagePlaceable.placeRelative(textStart, (topHeight - messagePlaceable.height) / 2)
                actionPlaceable.placeRelative(width - actionWidth, topHeight)
            }
        }
    }
}

@Composable
private fun ToneIcon(tone: HortaySnackbarTone, reducedMotion: Boolean) {
    val appear = remember { Animatable(if (reducedMotion) 1f else 0f) }
    val spec = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    LaunchedEffect(appear) { if (appear.value < 1f) appear.animateTo(1f, spec) }
    val colors = MaterialTheme.colorScheme
    val modifier = Modifier.graphicsLayer {
        val p = appear.value
        alpha = p.coerceIn(0f, 1f)
        val scale = ICON_START_SCALE + (1f - ICON_START_SCALE) * p
        scaleX = scale
        scaleY = scale
    }
    when (tone) {
        HortaySnackbarTone.Info ->
            Symbol(name = "info", tint = colors.inversePrimary, size = 24.dp, modifier = modifier)
        HortaySnackbarTone.Error ->
            Symbol(name = "error", tint = inverseErrorTint(colors.inverseSurface), size = 24.dp, modifier = modifier)
        // A triangle in the caution tone, so a warning ("rate limited, retrying") no longer
        // reads as the same failure as an error.
        HortaySnackbarTone.Warning ->
            Symbol(name = "warning", tint = inverseCautionTint(colors.inverseSurface), size = 24.dp, modifier = modifier)
    }
}

/**
 * The caution tone readable on [inverseSurface]: the dark-theme status tone on a dark card
 * (light theme), the light-theme one on a light card (dark theme) — the inverse of the
 * regular surface, the same swap [inverseErrorTint] makes.
 */
private fun inverseCautionTint(inverseSurface: Color): Color =
    if (inverseSurface.luminance() < 0.5f) DarkStatusColors.caution else LightStatusColors.caution

/**
 * The error tone readable on [inverseSurface]. The theme's own `error` is tuned for the
 * regular surface, so on the inverse card it is the wrong tone in both themes; Material's
 * baseline error tones 80 (on a dark card) and 40 (on a light card) carry the same hue.
 */
private fun inverseErrorTint(inverseSurface: Color): Color =
    if (inverseSurface.luminance() < 0.5f) Color(0xFFFFB4AB) else Color(0xFFBA1A1A)

/** Time left of an undo window; [remainingMs] is the only state, read in draw and per second. */
@Stable
private class UndoCountdown(val totalMs: Long) {
    var remainingMs by mutableLongStateOf(totalMs)
    val seconds by derivedStateOf { ceil(remainingMs / 1000.0).toInt().coerceAtLeast(0) }
    val fraction: Float get() = (remainingMs.toFloat() / totalMs).coerceIn(0f, 1f)
}

/**
 * Runs the undo window for [data] and dismisses it when the time is up. The window is
 * [windowMs] stretched to the user's accessibility timeout ("Time to take action"), the same
 * adjustment [SnackbarHost] applies to timed messages. Frame-driven for a smooth ring; under
 * reduced motion it wakes once per second only.
 */
@Composable
private fun rememberUndoCountdown(data: SnackbarData, windowMs: Long, reducedMotion: Boolean): UndoCountdown {
    val a11y = LocalAccessibilityManager.current
    val total = remember(windowMs, a11y) {
        a11y?.calculateRecommendedTimeoutMillis(
            windowMs,
            containsIcons = true,
            containsText = true,
            containsControls = true,
        ) ?: windowMs
    }
    val countdown = remember(data, total) { UndoCountdown(total) }
    val stepped by rememberUpdatedState(reducedMotion)
    LaunchedEffect(countdown) {
        val start = TimeSource.Monotonic.markNow()
        while (true) {
            val left = countdown.totalMs - start.elapsedNow().inWholeMilliseconds
            if (left <= 0) break
            if (stepped) {
                countdown.remainingMs = ceil(left / 1000.0).toLong() * 1000
                delay((left % 1000).takeIf { it > 0 } ?: 1000)
            } else {
                countdown.remainingMs = left
                withFrameMillis { }
            }
        }
        countdown.remainingMs = 0
        data.dismiss()
    }
    return countdown
}

@Composable
private fun UndoCountdownRing(countdown: UndoCountdown, reducedMotion: Boolean, fontScale: Float) {
    val ringColor = LocalContentColor.current
    val ringSize: Dp = RingSize * fontScale.coerceIn(1f, RING_MAX_SCALE)
    Box(
        modifier = Modifier
            .size(ringSize)
            .clearAndSetSemantics { }
            .drawBehind {
                val stroke = RingStroke.toPx()
                val inset = stroke / 2
                val arcSize = Size(size.width - stroke, size.height - stroke)
                val topLeft = Offset(inset, inset)
                drawArc(
                    color = ringColor.copy(alpha = RING_TRACK_ALPHA),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(stroke),
                )
                // Read here, in the draw phase: a frame tick only redraws the ring.
                drawArc(
                    color = ringColor,
                    startAngle = -90f,
                    sweepAngle = -360f * countdown.fraction,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(stroke, cap = if (reducedMotion) StrokeCap.Butt else StrokeCap.Round),
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = countdown.seconds.toString(),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

private val NoAction: @Composable () -> Unit = {}
private val LeadingGap = 12.dp

/** Extra end inset for a stacked message, so it keeps the no-action card's 16 dp end margin. */
private val StackedTextEndInset = 12.dp
private val BulletinShape = RoundedCornerShape(16.dp)
private val BulletinMargin = 8.dp
private val BulletinMaxWidth = 600.dp
private val RingSize = 26.dp
private val RingStroke = 2.dp
private const val RING_MAX_SCALE = 1.7f
private const val RING_TRACK_ALPHA = 0.25f
private const val ICON_START_SCALE = 0.6f
private const val LARGE_FONT_SCALE = 1.3f
