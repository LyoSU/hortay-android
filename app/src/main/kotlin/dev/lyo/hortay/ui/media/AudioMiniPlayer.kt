package dev.lyo.hortay.ui.media

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.blur.hazeBlur
import dev.lyo.hortay.R
import dev.lyo.hortay.data.TdMedia
import dev.lyo.hortay.data.isResumable
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.theme.GLASS_SHADOW_AMBIENT_ALPHA
import dev.lyo.hortay.ui.theme.GLASS_SHADOW_SPOT_ALPHA
import dev.lyo.hortay.ui.theme.GlassPillElevation
import dev.lyo.hortay.ui.theme.HortayAlpha
import dev.lyo.hortay.ui.theme.HortaySpacing
import dev.lyo.hortay.ui.theme.LocalGlassBackdrop
import dev.lyo.hortay.ui.theme.rememberGlassStyle
import dev.lyo.hortay.ui.theme.tabularFigures
import dev.lyo.hortay.ui.timeline.formatDuration
import java.text.NumberFormat

/**
 * Minimum height of the mini-player strip. The strip grows past it when its two text lines
 * need more room (font scale ≥ ~1.5), so it is a floor, not a fixed height.
 */
val AudioMiniPlayerHeight = 52.dp

/** Same cap as the floating nav bar, so the two pills line up on tablets. */
private val MiniPlayerMaxWidth = 480.dp

private val MiniPlayerShape = RoundedCornerShape(percent = 50)

/**
 * Host-side state of the app-level mini-player: whether it is [wanted] (a track is loaded in
 * [AudioPlaybackSession] and none of its inline rows is composed — scrolled away, another
 * tab, another screen) and the vertical [clearance] a host reserves for it (snackbar lift,
 * list padding). The clearance is the strip's MEASURED height plus its gap, floored at the
 * default: a constant used to under-reserve at font scale 2.0, where the two text lines make
 * the strip taller than [AudioMiniPlayerHeight].
 */
@Stable
class AudioMiniPlayerState internal constructor(wantedState: androidx.compose.runtime.State<Boolean>) {
    val wanted: Boolean by wantedState
    internal var measuredHeight: Dp by mutableStateOf(AudioMiniPlayerHeight)
    val clearance: Dp get() = max(measuredHeight, AudioMiniPlayerHeight) + HortaySpacing.sm
}

/** The [AudioMiniPlayerState] of the current host; pass it to its [AudioMiniPlayer]s. */
@Composable
fun rememberAudioMiniPlayerState(): AudioMiniPlayerState {
    val session = LocalAudioPlaybackSession.current
    val wanted = session.showMiniPlayer.collectAsStateWithLifecycle()
    return remember(wanted) { AudioMiniPlayerState(wanted) }
}

/**
 * Compact "now playing" strip for the inline audio / voice / round-video session: play/pause
 * (with the round video's poster or the album cover on the disc), the track line, skip back
 * 10 s / forward 30 s for long audio when the width allows, the speed chip of the track's
 * bucket and a close button that stops playback and clears the session. A thin progress line
 * runs along its bottom edge, mirrored in RTL. Tapping the strip's body or swiping it up opens
 * the full [NowPlayingSheet] (queue, previous / next, repeat, "Open post" — [onOpenSource],
 * channel posts only, `null` in guest mode); screen readers get previous / next as actions on
 * the body. A failed track shows the error on the second line and the disc retries. The whole
 * strip takes its touches (the swipe detector covers it edge to edge), so a tap between its
 * buttons never reaches the list underneath.
 *
 * The sheet's open state lives here, outside the strip's [AnimatedVisibility]: a strip that
 * hides while the sheet is open (the playing track's row scrolled into view behind it) does
 * not take the sheet down with it.
 *
 * Same surface language as the floating nav bar: a frosted-glass pill over
 * [LocalGlassBackdrop] where the host provides one (Home), an opaque
 * `surfaceContainerHigh` pill elsewhere (detail screens). Capped at the nav bar's width and
 * centred. The caller places it (above the nav bar, or above the system bar inset) and
 * decides [visible]; enter / exit ride the MotionScheme specs. [modifier] positions the
 * animated container; [stripModifier] (insets, gutters) applies inside it, so the gaps grow
 * and shrink with the strip instead of popping in. The strip reports its height to [state].
 *
 * Recomposition budget: the session ticks its position every 200 ms. The progress line
 * reads it in the draw phase only; phase / track / elapsed seconds go through
 * [derivedStateOf], so the strip recomposes at most once per second while playing.
 */
@Composable
fun AudioMiniPlayer(
    visible: Boolean,
    state: AudioMiniPlayerState,
    modifier: Modifier = Modifier,
    stripModifier: Modifier = Modifier,
    onOpenSource: ((AudioPlaybackSession.MessageRef) -> Unit)? = null,
) {
    val motion = MaterialTheme.motionScheme
    var sheetOpen by remember { mutableStateOf(false) }
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        // clip = false: the pill's shadow would otherwise be cut along the container edge.
        enter = expandVertically(animationSpec = motion.defaultSpatialSpec<IntSize>(), clip = false) +
            fadeIn(motion.defaultEffectsSpec<Float>()),
        exit = shrinkVertically(animationSpec = motion.fastSpatialSpec<IntSize>(), clip = false) +
            fadeOut(motion.fastEffectsSpec<Float>()),
    ) {
        MiniPlayerStrip(stripModifier, state, onExpand = { sheetOpen = true })
    }
    if (sheetOpen) {
        NowPlayingSheet(onDismiss = { sheetOpen = false }, onOpenSource = onOpenSource)
    }
}

@Composable
private fun MiniPlayerStrip(
    outerModifier: Modifier,
    hostState: AudioMiniPlayerState,
    onExpand: () -> Unit,
) {
    val session = LocalAudioPlaybackSession.current
    val playbackState = session.state.collectAsStateWithLifecycle()
    val phase by remember(playbackState) { derivedStateOf { playbackState.value?.phase } }
    val error by remember(playbackState) { derivedStateOf { playbackState.value?.error } }
    val liveTrack by remember(playbackState) { derivedStateOf { playbackState.value?.track } }
    val elapsedSec by remember(playbackState) {
        derivedStateOf { ((playbackState.value?.positionMs ?: 0L) / 1000L).toInt() }
    }
    val durationMs by remember(playbackState) { derivedStateOf { playbackState.value?.durationMs ?: 0L } }
    // Keep the last track on screen while the strip animates out after close / track end.
    val lastTrack = remember { mutableStateOf<AudioPlaybackSession.TrackInfo?>(null) }
    SideEffect { if (liveTrack != null) lastTrack.value = liveTrack }
    val track = liveTrack ?: lastTrack.value
    val kind = track?.kind ?: AudioPlaybackSession.TrackKind.Audio

    val title = trackTitle(track)
    val totalSec = ((durationMs + 500L) / 1000L).toInt()
    val timeText = stringResource(R.string.audio_time_elapsed_total, formatDuration(elapsedSec), formatDuration(totalSec))
    val performer = if (kind == AudioPlaybackSession.TrackKind.Audio) track?.performer?.takeIf { it.isNotBlank() } else null
    val separator = stringResource(R.string.meta_separator)
    val secondary = when (error) {
        AudioPlaybackSession.PlaybackError.Download -> stringResource(R.string.audio_error_download_short)
        AudioPlaybackSession.PlaybackError.Decode -> stringResource(R.string.audio_error_decode_short)
        null -> if (performer != null) timeText + separator + performer else timeText
    }
    val longAudio = kind == AudioPlaybackSession.TrackKind.Audio && isResumable(durationMs) && error == null

    val backdrop = LocalGlassBackdrop.current
    val glass = rememberGlassStyle()
    val fallback = MaterialTheme.colorScheme.surfaceContainerHigh
    val hairline = MaterialTheme.colorScheme.outlineVariant.copy(alpha = HortayAlpha.HAIRLINE)
    val progressColor = MaterialTheme.colorScheme.primary
    val trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = HortayAlpha.HAIRLINE)
    val density = LocalDensity.current
    val latestExpand by rememberUpdatedState(onExpand)
    val swipeThresholdPx = with(density) { SWIPE_UP_THRESHOLD.toPx() }

    BoxWithConstraints(
        modifier = outerModifier
            .fillMaxWidth()
            .wrapContentWidth(Alignment.CenterHorizontally)
            .widthIn(max = MiniPlayerMaxWidth)
            .fillMaxWidth()
            .onSizeChanged { hostState.measuredHeight = with(density) { it.height.toDp() } }
            // heightIn, not height: a fixed 52 dp clipped the two text lines at font scale 2.0.
            .heightIn(min = AudioMiniPlayerHeight)
            // The glass nav bar's shadow tokens: the strip rides on that bar, and a heavier
            // default-black shadow read as a dark band under it.
            .shadow(
                elevation = GlassPillElevation,
                shape = MiniPlayerShape,
                clip = false,
                ambientColor = Color.Black.copy(alpha = GLASS_SHADOW_AMBIENT_ALPHA),
                spotColor = Color.Black.copy(alpha = GLASS_SHADOW_SPOT_ALPHA),
            )
            .clip(MiniPlayerShape)
            .then(
                if (backdrop != null) Modifier.hazeBlur(input = HazeInput.Sources(backdrop), style = glass)
                else Modifier.background(fallback),
            )
            .border(width = 0.5.dp, color = hairline, shape = MiniPlayerShape)
            // Swipe up opens the sheet. Covering the whole strip, this also makes every touch on
            // it land here rather than on the list beneath (hit testing stops at the topmost
            // pointer-input node).
            .pointerInput(swipeThresholdPx) {
                var dragged = 0f
                detectVerticalDragGestures(
                    onDragStart = { dragged = 0f },
                    onDragEnd = { if (dragged < -swipeThresholdPx) latestExpand() },
                    onVerticalDrag = { change, amount ->
                        change.consume()
                        dragged += amount
                    },
                )
            }
            .drawWithContent {
                drawContent()
                // Draw-phase read: the 200 ms position tick invalidates only this layer.
                val p = playbackState.value
                val fraction = if (p != null && p.durationMs > 0L) {
                    (p.positionMs.toFloat() / p.durationMs).coerceIn(0f, 1f)
                } else {
                    0f
                }
                // Inset by the corner radius so the line stays inside the pill's flat edge;
                // progress runs from the start edge, so it mirrors in RTL.
                val stroke = 2.dp.toPx()
                val inset = size.height / 2f
                val y = size.height - stroke
                val rtl = layoutDirection == LayoutDirection.Rtl
                val start = if (rtl) size.width - inset else inset
                val end = if (rtl) inset else size.width - inset
                if (size.width - 2 * inset > 0f) {
                    drawLine(trackColor, Offset(start, y), Offset(end, y), strokeWidth = stroke)
                    drawLine(
                        progressColor,
                        Offset(start, y),
                        Offset(start + (end - start) * fraction, y),
                        strokeWidth = stroke,
                    )
                }
            },
    ) {
        // Skip buttons only where they leave the title room: ≥ 360 dp of strip at default
        // font scale (two 48 dp buttons on a phone in portrait), never at font scale ≥ 1.5.
        val fontScale = LocalDensity.current.fontScale
        val showSkips = longAudio && maxWidth >= SKIPS_MIN_WIDTH && fontScale < 1.5f
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = AudioMiniPlayerHeight)
                .padding(horizontal = HortaySpacing.xxs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MiniPlayPauseButton(
                phase = phase,
                failed = error != null,
                artwork = track?.artwork,
                onClick = session::togglePlayPause,
            )
            val openLabel = stringResource(R.string.audio_open_player)
            val previousLabel = stringResource(R.string.audio_previous)
            val nextLabel = stringResource(R.string.audio_next)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClickLabel = openLabel, role = Role.Button, onClick = onExpand)
                    .semantics {
                        customActions = listOf(
                            CustomAccessibilityAction(previousLabel) { session.skipToPrevious(); true },
                            CustomAccessibilityAction(nextLabel) { session.skipToNext(); true },
                        )
                    }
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
                    color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (showSkips) {
                SkipButton(forward = false, onClick = { session.seekBy(-SKIP_BACK_MS) })
                SkipButton(forward = true, onClick = { session.seekBy(SKIP_FORWARD_MS) })
            }
            if (error == null) PlaybackSpeedChip(kind = kind)
            val closeCd = stringResource(R.string.audio_mini_close)
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(onClickLabel = closeCd, role = Role.Button, onClick = session::clear)
                    .semantics { contentDescription = closeCd },
                contentAlignment = Alignment.Center,
            ) {
                Symbol(
                    name = "close",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    size = 20.dp,
                )
            }
        }
    }
}

/**
 * Skip back 10 s / forward 30 s: the circular-arrow glyph with the step's number inside, in
 * the locale's digits. The arrow never mirrors in RTL (transport glyphs are time, not
 * reading direction).
 */
@Composable
internal fun SkipButton(forward: Boolean, onClick: () -> Unit) {
    val seconds = ((if (forward) SKIP_FORWARD_MS else SKIP_BACK_MS) / 1000L).toInt()
    val cd = pluralStringResource(
        if (forward) R.plurals.audio_skip_forward else R.plurals.audio_skip_back,
        seconds,
        seconds,
    )
    val locale = LocalConfiguration.current.locales.get(0)
    val number = remember(seconds, locale) { NumberFormat.getIntegerInstance(locale).format(seconds) }
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(onClickLabel = cd, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = cd },
        contentAlignment = Alignment.Center,
    ) {
        Symbol(name = if (forward) "skip_forward" else "skip_back", tint = tint, size = 28.dp)
        BasicText(
            text = number,
            style = MaterialTheme.typography.labelSmall.copy(color = tint, fontWeight = FontWeight.Bold),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 6.sp, maxFontSize = 8.sp, stepSize = 0.5.sp),
            modifier = Modifier
                .clearAndSetSemantics {}
                .padding(top = 3.dp)
                .widthIn(max = 14.dp),
        )
    }
}

/**
 * The strip's play / pause disc. With [artwork] (a round video's poster, an album cover) the
 * picture fills the disc under a dark scrim and the glyph turns white. [failed] shows the
 * error glyph on the error container; a tap retries.
 */
@Composable
private fun MiniPlayPauseButton(
    phase: AudioPlaybackSession.Phase?,
    failed: Boolean,
    artwork: TdMedia?,
    onClick: () -> Unit,
) {
    val cd = when {
        failed -> stringResource(R.string.audio_retry)
        phase == AudioPlaybackSession.Phase.Playing -> stringResource(R.string.rich_audio_pause)
        phase == AudioPlaybackSession.Phase.Loading -> stringResource(R.string.rich_audio_loading)
        else -> stringResource(R.string.rich_audio_play)
    }
    val cs = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(onClickLabel = cd, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = cd },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(if (failed) cs.errorContainer else cs.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            val showArt = artwork != null && !failed
            val tint = when {
                failed -> cs.onErrorContainer
                showArt -> Color.White
                else -> cs.onPrimaryContainer
            }
            if (showArt && artwork != null) {
                TdMediaImage(media = artwork, contentDescription = null, modifier = Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
            }
            when {
                failed -> Symbol(name = "error", tint = tint, size = 20.dp)
                phase == AudioPlaybackSession.Phase.Loading -> CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = tint,
                )
                phase == AudioPlaybackSession.Phase.Playing -> Symbol(
                    name = "pause",
                    tint = tint,
                    size = 20.dp,
                    filled = true,
                )
                else -> Symbol(
                    name = "play_arrow",
                    tint = tint,
                    size = 20.dp,
                    filled = true,
                )
            }
        }
    }
}

private val SKIPS_MIN_WIDTH = 360.dp

/** Upward travel that turns a drag on the strip into "open the sheet". */
private val SWIPE_UP_THRESHOLD = 24.dp

/**
 * The mini-player of a full-screen search overlay. The search bars are dialog windows of their
 * own and cover the scaffold's strip, so each hosts this one at its bottom edge (above the
 * system bar, or above the keyboard: the search body is already IME-padded). Pair it with
 * [searchOverlayMiniPlayerClearance] on the result list.
 */
@Composable
fun SearchOverlayMiniPlayer(
    state: AudioMiniPlayerState,
    onOpenSource: ((AudioPlaybackSession.MessageRef) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    AudioMiniPlayer(
        visible = state.wanted,
        state = state,
        onOpenSource = onOpenSource,
        modifier = modifier,
        stripModifier = Modifier
            .navigationBarsPadding()
            .padding(horizontal = HortaySpacing.lg)
            .padding(bottom = HortaySpacing.sm),
    )
}

/** Bottom list padding that keeps a search overlay's last result clear of its mini-player. */
@Composable
fun searchOverlayMiniPlayerClearance(state: AudioMiniPlayerState): Dp =
    if (state.wanted) {
        state.clearance + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    } else {
        0.dp
    }
