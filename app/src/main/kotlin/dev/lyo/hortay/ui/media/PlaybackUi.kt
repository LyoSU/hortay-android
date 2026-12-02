package dev.lyo.hortay.ui.media

import dev.lyo.hortay.ui.theme.HortayMotion
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.R
import dev.lyo.hortay.data.MediaState
import dev.lyo.hortay.ui.theme.HortaySpacing
import dev.lyo.hortay.ui.theme.tabularFigures
import dev.lyo.hortay.ui.timeline.formatDuration
import dev.lyo.hortay.ui.util.rememberReducedMotion

/*
 * Shared building blocks of the playback UI — the voice row, the audio row, the round video
 * bubble and the mini-player all draw progress, time, speed and the scrubber through these,
 * so the three message kinds read as one family and behave alike:
 *
 *  |                | Voice            | Audio              | Round video      |
 *  |----------------|------------------|--------------------|------------------|
 *  | progress       | waveform         | linear track+thumb | rim ring         |
 *  | scrub          | tap / drag       | tap / drag         | a11y actions     |
 *  | speed bucket   | speech           | music              | speech           |
 *  | time           | elapsed / total  | elapsed / total    | remaining        |
 *  | listened dot   | yes              | -                  | -                |
 *  | resume         | -                | ≥ 10 min           | -                |
 */

/**
 * The message a playback row belongs to, provided by the post card / comment row around its
 * body (and per member inside a file album). `null` in guest mode, for deleted posts, in
 * previews and the archive — there is no TDLib message to mark listened or queue from.
 */
val LocalPlaybackSource = staticCompositionLocalOf<AudioPlaybackSession.MessageRef?> { null }

/**
 * Guest mode's identity of the post a URL track belongs to (its channel's stable id and the
 * post number), `null` elsewhere. Guest tracks are keyed by it ([guestPlaybackKey]) rather
 * than by their URL: t.me's CDN rotates the link of the same post, and a URL key made the
 * playing track's row stop recognising itself after a refresh.
 */
@Immutable
data class GuestTrackId(val chatId: Long, val messageId: Long)

/** See [GuestTrackId]. Provided by the post card in guest mode. */
val LocalGuestTrackId = staticCompositionLocalOf<GuestTrackId?> { null }

/** The session key of a track: its TDLib file, else its guest post, else its URL. */
internal fun trackKey(fileId: Int?, guestId: GuestTrackId?, url: String?): Int = when {
    fileId != null -> fileId
    guestId != null -> guestPlaybackKey(guestId.chatId, guestId.messageId)
    else -> urlPlaybackKey(url.orEmpty())
}

/**
 * One track's view of the session's [AudioPlaybackSession.state], shared by every control
 * that renders it. Composition reads go through [derivedStateOf] so a row recomposes on
 * phase / error / whole-second changes only; [fraction] is for the draw phase, where the
 * 200 ms position tick redraws a single layer.
 *
 * [dragFraction] overrides the live position while the finger scrubs (the time text follows
 * it, the player seeks once on release); [idleFraction] is a long track's saved resume
 * point, drawn while the track isn't loaded.
 */
@Stable
class TrackProgress internal constructor(
    private val state: State<AudioPlaybackSession.Playback?>,
    val key: Int,
    private val fallbackDurationMs: Long,
) {
    var dragFraction: Float? by mutableStateOf(null)
    var idleFraction: Float by mutableFloatStateOf(0f)

    private val mine: AudioPlaybackSession.Playback? get() = state.value?.takeIf { it.key == key }

    val active: Boolean by derivedStateOf { mine != null }
    val phase: AudioPlaybackSession.Phase? by derivedStateOf { mine?.phase }
    val error: AudioPlaybackSession.PlaybackError? by derivedStateOf { mine?.error }

    /** The player's real duration once READY; the caller's estimate until then. */
    val durationMs: Long by derivedStateOf { mine?.durationMs?.takeIf { it > 0L } ?: fallbackDurationMs }

    /** Whole elapsed seconds — of the finger's position while scrubbing. */
    val elapsedSec: Int by derivedStateOf {
        val drag = dragFraction
        val ms = if (drag != null) (drag * durationMs).toLong() else mine?.positionMs ?: 0L
        (ms / 1000L).toInt()
    }

    /** Draw-phase read: never call from composition. */
    fun fraction(): Float {
        dragFraction?.let { return it }
        val p = mine ?: return idleFraction
        val total = p.durationMs.takeIf { it > 0L } ?: fallbackDurationMs
        return if (total > 0L) (p.positionMs.toFloat() / total).coerceIn(0f, 1f) else 0f
    }

    /** Draw-phase read: whether this track is the loaded one. */
    fun isActive(): Boolean = state.value?.key == key
}

/**
 * [TrackProgress] for track [key] ([fallbackDurationMs] until the player knows better). With a
 * [resumeSource] of a long audio track, the saved resume point is loaded into
 * [TrackProgress.idleFraction].
 */
@Composable
fun rememberTrackProgress(
    key: Int,
    fallbackDurationMs: Long,
    resumeSource: AudioPlaybackSession.MessageRef? = null,
): TrackProgress {
    val session = LocalAudioPlaybackSession.current
    val state = session.state.collectAsStateWithLifecycle()
    val progress = remember(state, key, fallbackDurationMs) { TrackProgress(state, key, fallbackDurationMs) }
    if (resumeSource != null && fallbackDurationMs > 0L) {
        // Re-read when the track stops being the loaded one: its saved point just moved.
        LaunchedEffect(progress, resumeSource, progress.active) {
            if (!progress.active) {
                val saved = session.savedPositionMs(resumeSource, fallbackDurationMs)
                progress.idleFraction = if (saved != null) (saved.toFloat() / fallbackDurationMs).coerceIn(0f, 1f) else 0f
            }
        }
    }
    return progress
}

/**
 * Fraction of a scrub track at pointer [x] in a track [width] px wide, [inset] px of dead
 * space at each end (the thumb radius), mirrored in RTL where progress runs right to left.
 */
internal fun scrubFraction(x: Float, width: Float, inset: Float, rtl: Boolean): Float {
    val usable = width - 2f * inset
    if (usable <= 0f) return 0f
    val f = ((x - inset) / usable).coerceIn(0f, 1f)
    return if (rtl) 1f - f else f
}

/**
 * The tap-and-drag area around a progress track (waveform or linear track). On the loaded
 * track a tap seeks there and a horizontal drag scrubs — the finger's position previews in
 * [TrackProgress.dragFraction] and the player seeks once on release; a haptic tick marks the
 * drag's start. On an idle track a tap starts playback ([onIdleTap]) and drags pass through.
 * Both gestures consume their events, so the post card's own click / long-press never fires
 * under a scrub.
 *
 * Accessibility: a progress bar with the position as "0:12 of 1:30", adjustable through
 * `setProgress`, plus [skipBackMs] / [skipForwardMs] custom actions when given.
 *
 * The hit box is at least 32 dp tall whatever the drawn track's height; [content] receives
 * the scrub emphasis (0 at rest → 1 while dragging, on the MotionScheme's fast spatial spring,
 * instant under reduced motion) to thicken the track under the finger.
 */
@Composable
fun PlaybackScrubArea(
    progress: TrackProgress,
    onSeekFraction: (Float) -> Unit,
    onIdleTap: () -> Unit,
    modifier: Modifier = Modifier,
    insetPx: Float = 0f,
    skipBackMs: Long? = null,
    skipForwardMs: Long? = null,
    onSkip: ((Long) -> Unit)? = null,
    content: @Composable BoxScope.(emphasis: () -> Float) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val enabled = progress.active && progress.phase != AudioPlaybackSession.Phase.Loading
    val latestEnabled by rememberUpdatedState(enabled)
    val latestSeek by rememberUpdatedState(onSeekFraction)
    val latestIdleTap by rememberUpdatedState(onIdleTap)
    val reducedMotion = rememberReducedMotion()
    val dragging = progress.dragFraction != null
    val emphasis by animateFloatAsState(
        targetValue = if (dragging) 1f else 0f,
        animationSpec = if (reducedMotion) androidx.compose.animation.core.snap() else HortayMotion.quietSpatial(),
        label = "scrubEmphasis",
    )

    val label = stringResource(R.string.audio_progress_cd)
    val totalSec = (progress.durationMs / 1000L).toInt()
    val position = stringResource(
        R.string.audio_time_of,
        formatDuration(progress.elapsedSec),
        formatDuration(totalSec),
    )
    val backLabel = skipBackMs?.let { pluralStringResource(R.plurals.audio_skip_back, (it / 1000).toInt(), (it / 1000).toInt()) }
    val forwardLabel = skipForwardMs?.let {
        pluralStringResource(R.plurals.audio_skip_forward, (it / 1000).toInt(), (it / 1000).toInt())
    }
    val fractionNow = if (progress.durationMs > 0L) {
        (progress.elapsedSec * 1000f / progress.durationMs).coerceIn(0f, 1f)
    } else {
        0f
    }

    Box(
        modifier = modifier
            .heightIn(min = SCRUB_MIN_HEIGHT)
            .pointerInput(rtl, insetPx) {
                detectTapGestures { offset ->
                    val f = scrubFraction(offset.x, size.width.toFloat(), insetPx, rtl)
                    if (latestEnabled) latestSeek(f) else latestIdleTap()
                }
            }
            // Keyed on [progress] too: a row recycled onto another track gets a new holder,
            // and a gesture coroutine still writing the old one would scrub the wrong track.
            .pointerInput(rtl, insetPx, progress) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        if (latestEnabled) {
                            haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                            progress.dragFraction = scrubFraction(offset.x, size.width.toFloat(), insetPx, rtl)
                        }
                    },
                    onDragEnd = {
                        progress.dragFraction?.let { latestSeek(it) }
                        progress.dragFraction = null
                    },
                    onDragCancel = { progress.dragFraction = null },
                    onHorizontalDrag = { change, _ ->
                        if (progress.dragFraction != null) {
                            change.consume()
                            progress.dragFraction = scrubFraction(change.position.x, size.width.toFloat(), insetPx, rtl)
                        }
                    },
                )
            }
            .semantics {
                contentDescription = label
                if (enabled) {
                    progressBarRangeInfo = ProgressBarRangeInfo(fractionNow, 0f..1f)
                    stateDescription = position
                    setProgress { target ->
                        latestSeek(target.coerceIn(0f, 1f))
                        true
                    }
                    if (onSkip != null) {
                        customActions = listOfNotNull(
                            if (skipBackMs != null && backLabel != null) {
                                CustomAccessibilityAction(backLabel) { onSkip(-skipBackMs); true }
                            } else null,
                            if (skipForwardMs != null && forwardLabel != null) {
                                CustomAccessibilityAction(forwardLabel) { onSkip(skipForwardMs); true }
                            } else null,
                        )
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        content { emphasis }
    }
}

/**
 * The playback-speed chip of a [kind]'s bucket (speech for voice / round video, music for
 * audio), shared by the rows, the round bubble and the mini-player, which therefore always
 * agree. Tap steps 1× → 1.5× → 2× → 1×; long-press opens the full strip
 * ([PLAYBACK_PICKER_SPEEDS], 0.5× … 2×) — the fullscreen video's picker, reused. 48 dp touch
 * target around a compact tonal label; screen readers hear "Playback speed 1.5×" with the
 * long-press action named.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PlaybackSpeedChip(
    kind: AudioPlaybackSession.TrackKind,
    modifier: Modifier = Modifier,
    layoutMinHeight: Dp = 48.dp,
) {
    val session = LocalAudioPlaybackSession.current
    val speeds by session.speeds.collectAsStateWithLifecycle()
    val speed = speeds.of(kind.bucket)
    val locale = LocalConfiguration.current.locales.get(0)
    val label = stringResource(R.string.audio_speed_value, formatPlaybackSpeed(speed, locale))
    val cd = stringResource(R.string.audio_speed_cd, label)
    val pickLabel = stringResource(R.string.audio_speed_pick)
    var pickerOpen by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            // [layoutMinHeight] below 48 dp (a dense meta line) shrinks the LAYOUT only: Compose
            // still extends a clickable's touch area to the 48 dp minimum touch target
            // (ViewConfiguration.minimumTouchTargetSize) around it, without taking that space.
            // A max-height clamp from outside used to cut the hit target itself.
            .sizeIn(minWidth = 48.dp, minHeight = layoutMinHeight)
            .clip(MaterialTheme.shapes.small)
            .combinedClickable(
                onClickLabel = cd,
                role = Role.Button,
                onLongClickLabel = pickLabel,
                onLongClick = { pickerOpen = true },
                onClick = { session.cycleSpeed(kind) },
            )
            .semantics { contentDescription = cd },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.tabularFigures(),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            maxLines = 1,
            modifier = Modifier
                .clearAndSetSemantics {}
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.secondaryContainer)
                .padding(horizontal = HortaySpacing.sm, vertical = HortaySpacing.xxs),
        )
        if (pickerOpen) {
            SpeedPickerPopup(
                current = speed,
                locale = locale,
                speeds = PLAYBACK_PICKER_SPEEDS,
                segmentMinWidth = PICKER_SEGMENT_MIN_WIDTH,
                onPick = { picked ->
                    session.setSpeed(kind, picked)
                    pickerOpen = false
                },
                onDismiss = { pickerOpen = false },
            )
        }
    }
}

/** How a [PlaybackTimeText] reads for a kind (see the table at the top of this file). */
internal enum class TimeStyle { Voice, Audio, Remaining }

/**
 * The time readout of a track: a voice note shows its total at rest and only the elapsed time
 * while loaded (the readout stays short, so it never clips at font scale 2.0); audio shows
 * "elapsed / total" while loaded; a round video counts down the remaining time. [joiner]
 * builds "elapsed / total" from the localized pattern. Pure, for the unit tests.
 */
internal fun playbackTimeLabel(
    style: TimeStyle,
    active: Boolean,
    elapsedSec: Int,
    totalSec: Int,
    joiner: (String, String) -> String,
): String {
    if (!active) return formatDuration(totalSec)
    return when (style) {
        TimeStyle.Voice -> formatDuration(elapsedSec)
        TimeStyle.Audio -> joiner(formatDuration(elapsedSec), formatDuration(totalSec))
        TimeStyle.Remaining -> LTR_ISOLATE + "-" + formatDuration((totalSec - elapsedSec).coerceAtLeast(0)) + POP_ISOLATE
    }
}

/** [playbackTimeLabel] as text: tabular figures, so a ticking second never shifts neighbours. */
@Composable
internal fun PlaybackTimeText(
    style: TimeStyle,
    progress: TrackProgress,
    color: Color,
    modifier: Modifier = Modifier,
    textStyle: TextStyle = MaterialTheme.typography.labelMedium,
) {
    val pattern = stringResource(R.string.audio_time_elapsed_total)
    val totalSec = ((progress.durationMs + 500L) / 1000L).toInt()
    val text = playbackTimeLabel(style, progress.active, progress.elapsedSec, totalSec) { a, b ->
        String.format(pattern, a, b)
    }
    Text(
        text = text,
        style = textStyle.tabularFigures(),
        color = color,
        maxLines = if (style == TimeStyle.Audio) 2 else 1,
        softWrap = style == TimeStyle.Audio,
        overflow = TextOverflow.Clip,
        modifier = modifier,
    )
}

/** The unlistened mark of a voice message: a 6 dp primary dot after the time. Decorative. */
@Composable
internal fun UnlistenedDot(modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(6.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary),
    )
}

/**
 * Download progress (0..1) of TDLib file [fileId] while [loading], for the play disc's
 * determinate ring; `null` when unknown (guest stream, nothing in flight yet).
 */
@Composable
internal fun downloadFractionWhile(fileId: Int?, loading: Boolean): Float? {
    if (!loading || fileId == null || fileId <= 0) return null
    val cache = LocalMediaCache.current
    val st by remember(fileId) { cache.observe(fileId) }.collectAsStateWithLifecycle()
    return (st as? MediaState.Downloading)?.progress?.takeIf { it > 0f }
}

/** Skip steps of long audio (mini-player buttons, scrubber a11y actions). */
// Unicode LEFT-TO-RIGHT ISOLATE / POP DIRECTIONAL ISOLATE: keep "-1:23" reading as one
// left-to-right run inside RTL text. Built from code points, not literals in the source.
private val LTR_ISOLATE = Char(0x2066).toString()
private val POP_ISOLATE = Char(0x2069).toString()

const val SKIP_BACK_MS = 10_000L
const val SKIP_FORWARD_MS = 30_000L

private val SCRUB_MIN_HEIGHT = 32.dp
private val PICKER_SEGMENT_MIN_WIDTH = 48.dp
