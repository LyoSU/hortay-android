package dev.lyo.hortay.ui.speech

import androidx.compose.ui.platform.LocalLocale
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.blur.hazeBlur
import dev.lyo.hortay.R
import dev.lyo.hortay.data.speech.PostSpeaker
import dev.lyo.hortay.data.speech.SpeechState
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.theme.GLASS_HAIRLINE_ALPHA
import dev.lyo.hortay.ui.theme.GLASS_SHADOW_AMBIENT_ALPHA
import dev.lyo.hortay.ui.theme.GLASS_SHADOW_SPOT_ALPHA
import dev.lyo.hortay.ui.theme.GlassPillElevation
import dev.lyo.hortay.ui.theme.GlassPillMaxWidth
import dev.lyo.hortay.ui.theme.HortayMotion
import dev.lyo.hortay.ui.theme.HortaySpacing
import dev.lyo.hortay.ui.theme.LocalGlassBackdrop
import dev.lyo.hortay.ui.theme.rememberGlassStyle
import dev.lyo.hortay.ui.theme.tabularFigures
import java.util.Locale

/** Minimum height of the strip; a floor, so two text lines at font scale 2.0 still fit. */
private val SpeakingStripHeight = 52.dp

private val SpeakingStripShape = RoundedCornerShape(percent = 50)

/**
 * The floating "reading aloud" strip of [PostSpeaker]: who is being read, "Part i of n", a
 * thin progress line along the bottom edge (part-of-n, mirrored in RTL) and a stop button.
 * A failure (no engine, audio busy, engine error) shows on the second line until the speaker
 * clears it. Shown whenever [PostSpeaker.state] is not idle; the host places it (next to the
 * audio mini-player) — [modifier] positions the animated container, [stripModifier] (insets,
 * gutters) applies inside it so gaps animate with the strip.
 *
 * The same glass pill as the audio mini-player ([LocalGlassBackdrop] where the host provides
 * one, an opaque `surfaceContainerHigh` pill elsewhere), so the two read as one family when
 * stacked. No CompositionLocal of its own: the host passes the speaker in.
 */
@Composable
fun SpeakingStrip(
    speaker: PostSpeaker,
    modifier: Modifier = Modifier,
    stripModifier: Modifier = Modifier,
) {
    val state by speaker.state.collectAsStateWithLifecycle()
    // Keep the last non-idle state on screen while the strip animates out.
    val last = remember { mutableStateOf<SpeechState?>(null) }
    SideEffect { if (state !is SpeechState.Idle) last.value = state }
    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(
        visible = state !is SpeechState.Idle,
        modifier = modifier,
        enter = expandVertically(animationSpec = motion.defaultSpatialSpec<IntSize>(), clip = false) +
            fadeIn(motion.defaultEffectsSpec<Float>()),
        exit = shrinkVertically(animationSpec = motion.fastSpatialSpec<IntSize>(), clip = false) +
            fadeOut(motion.fastEffectsSpec<Float>()),
    ) {
        val shown = state.takeIf { it !is SpeechState.Idle } ?: last.value
        if (shown != null) StripBody(stripModifier, shown, onStop = speaker::stop)
    }
}

@Composable
private fun StripBody(outerModifier: Modifier, state: SpeechState, onStop: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val title = when (state) {
        is SpeechState.Preparing -> state.title
        is SpeechState.Speaking -> state.title
        is SpeechState.Failed -> state.title
        SpeechState.Idle -> ""
    }
    val secondary = secondaryLine(state)
    val failed = state is SpeechState.Failed
    val target = if (state is SpeechState.Speaking && state.count > 0) (state.index + 1f) / state.count else 0f
    val fraction by animateFloatAsState(target, HortayMotion.quietSpatial(), label = "speechProgress")

    val backdrop = LocalGlassBackdrop.current
    val glass = rememberGlassStyle()
    val fallback = cs.surfaceContainerHigh
    val hairline = cs.outlineVariant.copy(alpha = GLASS_HAIRLINE_ALPHA)
    val progressColor = cs.primary
    val trackColor = cs.outlineVariant.copy(alpha = GLASS_HAIRLINE_ALPHA)

    Box(
        modifier = outerModifier
            .fillMaxWidth()
            .wrapContentWidth(Alignment.CenterHorizontally)
            .widthIn(max = GlassPillMaxWidth)
            .fillMaxWidth()
            .heightIn(min = SpeakingStripHeight)
            .shadow(
                elevation = GlassPillElevation,
                shape = SpeakingStripShape,
                clip = false,
                ambientColor = Color.Black.copy(alpha = GLASS_SHADOW_AMBIENT_ALPHA),
                spotColor = Color.Black.copy(alpha = GLASS_SHADOW_SPOT_ALPHA),
            )
            .clip(SpeakingStripShape)
            .then(
                if (backdrop != null) Modifier.hazeBlur(input = HazeInput.Sources(backdrop), style = glass)
                else Modifier.background(fallback),
            )
            .border(width = 0.5.dp, color = hairline, shape = SpeakingStripShape)
            .drawWithContent {
                drawContent()
                if (state !is SpeechState.Speaking) return@drawWithContent
                val stroke = 2.dp.toPx()
                val inset = size.height / 2f
                val y = size.height - stroke
                val rtl = layoutDirection == LayoutDirection.Rtl
                val start = if (rtl) size.width - inset else inset
                val end = if (rtl) inset else size.width - inset
                if (size.width - 2 * inset > 0f) {
                    drawLine(trackColor, Offset(start, y), Offset(end, y), strokeWidth = stroke)
                    drawLine(progressColor, Offset(start, y), Offset(start + (end - start) * fraction, y), strokeWidth = stroke)
                }
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = SpeakingStripHeight)
                .padding(horizontal = HortaySpacing.xxs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(if (failed) cs.errorContainer else cs.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    val tint = if (failed) cs.onErrorContainer else cs.onPrimaryContainer
                    when (state) {
                        is SpeechState.Preparing -> CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = tint,
                        )
                        is SpeechState.Failed -> Symbol(name = "error", tint = tint, size = 20.dp)
                        else -> Symbol(name = "volume_up", tint = tint, size = 20.dp, filled = true)
                    }
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = HortaySpacing.xs, vertical = HortaySpacing.xxs),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = secondary,
                    style = MaterialTheme.typography.labelSmall.tabularFigures(),
                    color = if (failed) cs.error else cs.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            val stopLabel = stringResource(if (failed) R.string.speech_dismiss else R.string.speech_stop_reading)
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(onClickLabel = stopLabel, role = Role.Button, onClick = onStop)
                    .semantics { contentDescription = stopLabel },
                contentAlignment = Alignment.Center,
            ) {
                Symbol(name = "close", tint = cs.onSurfaceVariant, size = 20.dp)
            }
        }
    }
}

@Composable
private fun secondaryLine(state: SpeechState): String = when (state) {
    SpeechState.Idle -> ""
    is SpeechState.Preparing -> stringResource(R.string.speech_preparing)
    is SpeechState.Speaking -> {
        val missing = state.missingVoiceLanguage
        val uiLocale = LocalLocale.current.platformLocale
        when {
            missing != null -> {
                val name = remember(missing, uiLocale) {
                    Locale.forLanguageTag(missing).getDisplayLanguage(uiLocale)
                        .replaceFirstChar { if (it.isLowerCase()) it.titlecase(uiLocale) else it.toString() }
                }
                stringResource(R.string.speech_no_voice, name)
            }
            state.count > 1 -> stringResource(R.string.speech_part, state.index + 1, state.count)
            else -> stringResource(R.string.speech_reading_aloud)
        }
    }
    is SpeechState.Failed -> stringResource(
        when (state.reason) {
            SpeechState.Reason.EngineMissing -> R.string.speech_engine_missing
            SpeechState.Reason.AudioBusy -> R.string.speech_audio_busy
            SpeechState.Reason.EngineError -> R.string.speech_engine_error
        },
    )
}
