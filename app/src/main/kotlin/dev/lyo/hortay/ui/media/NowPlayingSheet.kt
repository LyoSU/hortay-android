@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package dev.lyo.hortay.ui.media

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.R
import dev.lyo.hortay.data.TdMedia
import dev.lyo.hortay.data.isResumable
import dev.lyo.hortay.ui.components.rememberExpandedSheetState
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.theme.HortaySpacing
import dev.lyo.hortay.ui.theme.tabularFigures
import dev.lyo.hortay.ui.timeline.AUDIO_TRACK_INSET
import dev.lyo.hortay.ui.timeline.AudioProgressTrack
import dev.lyo.hortay.ui.timeline.formatDuration
import dev.lyo.hortay.ui.util.rememberReducedMotion

/**
 * Full "Now playing" sheet of the playback session, opened from the mini-player (a tap on its
 * body or a swipe up). Top to bottom: the artwork (album cover, round video's poster, or a
 * placeholder tinted from the theme), title, performer and source channel, a scrubber with
 * elapsed / remaining time, the transport row — previous, back 10 s and forward 30 s for long
 * audio, play / pause, next — then speed, repeat one (music only) and "Open post" (channel posts
 * only: [onOpenSource] is `null` in guest mode), and the "Up next" list of the session's queue,
 * where a tap plays that track.
 *
 * Intensity budget: the play / pause button is the screen's one expressive element (a filled
 * primary disc that morphs to a rounded square while playing); everything else is quiet tonal
 * or plain icon buttons, and the list rows carry no containers. Opening the sheet asks the
 * session to fill "Up next" with ONE look-up ([AudioPlaybackSession.loadUpNext]) — the reader
 * asked to see the queue. The sheet closes itself when playback is cleared.
 *
 * Recomposition: the session ticks its position every 200 ms; everything read here goes
 * through [derivedStateOf] or the draw phase, as in the mini-player.
 */
@Composable
internal fun NowPlayingSheet(
    onDismiss: () -> Unit,
    onOpenSource: ((AudioPlaybackSession.MessageRef) -> Unit)?,
) {
    val session = LocalAudioPlaybackSession.current
    val playbackState = session.state.collectAsStateWithLifecycle()
    val key by remember(playbackState) { derivedStateOf { playbackState.value?.key } }
    val liveTrack by remember(playbackState) { derivedStateOf { playbackState.value?.track } }
    val phase by remember(playbackState) { derivedStateOf { playbackState.value?.phase } }
    val error by remember(playbackState) { derivedStateOf { playbackState.value?.error } }
    val durationMs by remember(playbackState) { derivedStateOf { playbackState.value?.durationMs ?: 0L } }
    val upNext by session.upNext.collectAsStateWithLifecycle()
    val queueLoading by session.queueLoading.collectAsStateWithLifecycle()
    val repeatOne by session.repeatOne.collectAsStateWithLifecycle()

    // Keep the last track on screen while the sheet animates away after a clear.
    val lastTrack = remember { mutableStateOf<AudioPlaybackSession.TrackInfo?>(null) }
    SideEffect { if (liveTrack != null) lastTrack.value = liveTrack }
    val track = liveTrack ?: lastTrack.value
    val kind = track?.kind ?: AudioPlaybackSession.TrackKind.Audio

    LaunchedEffect(key == null) { if (key == null) onDismiss() }
    LaunchedEffect(key) { if (key != null) session.loadUpNext() }

    val source = track?.source?.takeIf { !it.isComment }
    val sourceTitle by produceState<String?>(null, source?.chatId) {
        value = source?.let { session.sourceTitle(it) }
    }
    // Recomputed when the loaded track or its queue changes — the only inputs these read.
    val canNext = remember(key, upNext, queueLoading) { session.canSkipToNext }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberExpandedSheetState()) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(
                bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + HortaySpacing.lg,
            ),
        ) {
            item(key = "header", contentType = "header") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = HortaySpacing.xl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(R.string.now_playing_title),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics { heading() },
                    )
                    Spacer(Modifier.height(HortaySpacing.lg))
                    NowPlayingArtwork(artwork = track?.artwork, kind = kind)
                    Spacer(Modifier.height(HortaySpacing.xl))
                    Text(
                        text = trackTitle(track),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val performer = track?.performer?.takeIf { it.isNotBlank() && kind == AudioPlaybackSession.TrackKind.Audio }
                    val secondary = listOfNotNull(performer, sourceTitle).joinToString(" · ")
                    if (secondary.isNotEmpty()) {
                        Text(
                            text = secondary,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = HortaySpacing.xs),
                        )
                    }
                    val errorText = when (error) {
                        AudioPlaybackSession.PlaybackError.Download -> stringResource(R.string.audio_error_download_short)
                        AudioPlaybackSession.PlaybackError.Decode -> stringResource(R.string.audio_error_decode_short)
                        null -> null
                    }
                    if (errorText != null) {
                        Text(
                            text = errorText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = HortaySpacing.xs),
                        )
                    }
                    Spacer(Modifier.height(HortaySpacing.lg))
                    val currentKey = key
                    if (currentKey != null) {
                        NowPlayingScrubber(key = currentKey, durationMs = durationMs, longAudio = isLongAudio(kind, durationMs))
                    }
                    Spacer(Modifier.height(HortaySpacing.sm))
                    TransportRow(
                        phase = phase,
                        failed = error != null,
                        longAudio = isLongAudio(kind, durationMs) && error == null,
                        canNext = canNext,
                    )
                    Spacer(Modifier.height(HortaySpacing.md))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(HortaySpacing.sm, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.Center,
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (error == null) PlaybackSpeedChip(kind = kind)
                        if (kind == AudioPlaybackSession.TrackKind.Audio) {
                            RepeatOneButton(on = repeatOne, onClick = session::toggleRepeatOne)
                        }
                        if (source != null && onOpenSource != null) {
                            OpenPostButton(
                                onClick = {
                                    onDismiss()
                                    onOpenSource(source)
                                },
                            )
                        }
                    }
                }
            }
            if (upNext.isNotEmpty() || queueLoading) {
                item(key = "upNextTitle", contentType = "title") {
                    Text(
                        text = stringResource(R.string.audio_up_next),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = HortaySpacing.xl, end = HortaySpacing.xl, top = HortaySpacing.xl, bottom = HortaySpacing.xs)
                            .semantics { heading() },
                    )
                }
            }
            itemsIndexed(
                items = upNext,
                key = { _, entry -> entry.messageId?.let { "m$it" } ?: "k${entry.key}" },
                contentType = { _, _ -> "upNext" },
            ) { index, entry ->
                UpNextRow(entry = entry, onClick = { session.playUpNext(index) })
            }
            if (queueLoading) {
                item(key = "loading", contentType = "loading") {
                    val loadingCd = stringResource(R.string.rich_audio_loading)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .semantics { contentDescription = loadingCd },
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                }
            }
        }
    }
}

private fun isLongAudio(kind: AudioPlaybackSession.TrackKind, durationMs: Long): Boolean =
    kind == AudioPlaybackSession.TrackKind.Audio && isResumable(durationMs)

/** A track's display title: the audio title, or the kind for voice / round video. */
@Composable
internal fun trackTitle(track: AudioPlaybackSession.TrackInfo?): String = when {
    track?.kind == AudioPlaybackSession.TrackKind.Voice -> stringResource(R.string.voice_message)
    track?.kind == AudioPlaybackSession.TrackKind.VideoNote -> stringResource(R.string.media_desc_video_note)
    track != null && track.title.isNotBlank() -> track.title
    else -> stringResource(R.string.content_audio_fallback)
}

/**
 * The big square (circle for a round video) artwork. Without a picture, a placeholder in the
 * theme's container colours with the kind's glyph — never a grey box.
 */
@Composable
private fun NowPlayingArtwork(artwork: TdMedia?, kind: AudioPlaybackSession.TrackKind) {
    val shape: Shape = if (kind == AudioPlaybackSession.TrackKind.VideoNote) CircleShape else MaterialTheme.shapes.extraLarge
    val cs = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            // 72 % of the sheet, capped on tablets: wrapContentWidth frees the fraction's fixed
            // width so the cap can apply.
            .fillMaxWidth(ARTWORK_WIDTH_FRACTION)
            .wrapContentWidth(Alignment.CenterHorizontally)
            .widthIn(max = ARTWORK_MAX_SIZE)
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(shape)
            .background(Brush.linearGradient(listOf(cs.primaryContainer, cs.tertiaryContainer)))
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Symbol(
            name = when (kind) {
                AudioPlaybackSession.TrackKind.Audio -> "music_note"
                AudioPlaybackSession.TrackKind.Voice -> "mic"
                AudioPlaybackSession.TrackKind.VideoNote -> "video_camera_front"
            },
            tint = cs.onPrimaryContainer.copy(alpha = 0.7f),
            size = 72.dp,
        )
        if (artwork != null) {
            TdMediaImage(
                media = artwork,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                placeholderColor = null,
                showProgress = false,
            )
        }
    }
}

/** Seek track with elapsed time at the start edge and remaining time at the end (mirrors in RTL). */
@Composable
private fun NowPlayingScrubber(key: Int, durationMs: Long, longAudio: Boolean) {
    val session = LocalAudioPlaybackSession.current
    val progress = rememberTrackProgress(key, durationMs)
    val inset = with(LocalDensity.current) { AUDIO_TRACK_INSET.toPx() }
    val onSeek = remember(session, progress) {
        { f: Float -> session.seekTo(progress.key, (f * progress.durationMs).toLong()) }
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        PlaybackScrubArea(
            progress = progress,
            onSeekFraction = onSeek,
            onIdleTap = session::togglePlayPause,
            insetPx = inset,
            skipBackMs = if (longAudio) SKIP_BACK_MS else null,
            skipForwardMs = if (longAudio) SKIP_FORWARD_MS else null,
            onSkip = if (longAudio) session::seekBy else null,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { emphasis ->
            AudioProgressTrack(
                progress = progress::fraction,
                showThumb = { true },
                emphasis = emphasis,
                modifier = Modifier.fillMaxWidth().height(16.dp),
            )
        }
        val totalSec = ((progress.durationMs + 500L) / 1000L).toInt()
        val remaining = playbackTimeLabel(
            style = TimeStyle.Remaining,
            active = true,
            elapsedSec = progress.elapsedSec,
            totalSec = totalSec,
            joiner = { a, _ -> a },
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = AUDIO_TRACK_INSET)
                // The scrubber above already announces "0:12 of 1:30".
                .clearAndSetSemantics {},
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val style = MaterialTheme.typography.labelMedium.tabularFigures()
            val color = MaterialTheme.colorScheme.onSurfaceVariant
            Text(text = formatDuration(progress.elapsedSec), style = style, color = color, maxLines = 1)
            Text(text = remaining, style = style, color = color, maxLines = 1)
        }
    }
}

/** Previous · back 10 s · play / pause · forward 30 s · next. Transport glyphs never mirror. */
@Composable
private fun TransportRow(
    phase: AudioPlaybackSession.Phase?,
    failed: Boolean,
    longAudio: Boolean,
    canNext: Boolean,
) {
    val session = LocalAudioPlaybackSession.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(HortaySpacing.xs, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TransportIconButton(
            symbol = "skip_previous",
            label = stringResource(R.string.audio_previous),
            onClick = session::skipToPrevious,
        )
        if (longAudio) SkipButton(forward = false, onClick = { session.seekBy(-SKIP_BACK_MS) })
        Spacer(Modifier.width(HortaySpacing.xs))
        BigPlayPauseButton(phase = phase, failed = failed, onClick = session::togglePlayPause)
        Spacer(Modifier.width(HortaySpacing.xs))
        if (longAudio) SkipButton(forward = true, onClick = { session.seekBy(SKIP_FORWARD_MS) })
        TransportIconButton(
            symbol = "skip_next",
            label = stringResource(R.string.audio_next),
            enabled = canNext,
            onClick = session::skipToNext,
        )
    }
}

@Composable
private fun TransportIconButton(symbol: String, label: String, onClick: () -> Unit, enabled: Boolean = true) {
    val tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else DISABLED_ALPHA)
    Box(
        modifier = Modifier
            .size(56.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClickLabel = label, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Symbol(name = symbol, tint = tint, size = 32.dp)
    }
}

/**
 * The sheet's one expressive element: a filled primary disc that morphs into a rounded square
 * while playing (instant under reduced motion). Loading shows a spinner, a failure the error
 * glyph on the error container; a tap retries.
 */
@Composable
private fun BigPlayPauseButton(phase: AudioPlaybackSession.Phase?, failed: Boolean, onClick: () -> Unit) {
    val cd = when {
        failed -> stringResource(R.string.audio_retry)
        phase == AudioPlaybackSession.Phase.Playing -> stringResource(R.string.rich_audio_pause)
        phase == AudioPlaybackSession.Phase.Loading -> stringResource(R.string.rich_audio_loading)
        else -> stringResource(R.string.rich_audio_play)
    }
    val reducedMotion = rememberReducedMotion()
    val playing = phase == AudioPlaybackSession.Phase.Playing
    val corner by animateDpAsState(
        targetValue = if (playing) PLAY_BUTTON_SIZE * 0.3f else PLAY_BUTTON_SIZE / 2,
        animationSpec = if (reducedMotion) snap() else MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "playShape",
    )
    val cs = MaterialTheme.colorScheme
    val container = if (failed) cs.errorContainer else cs.primary
    val content = if (failed) cs.onErrorContainer else cs.onPrimary
    Box(
        modifier = Modifier
            .size(PLAY_BUTTON_SIZE)
            .clip(RoundedCornerShape(corner))
            .background(container)
            .clickable(onClickLabel = cd, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = cd },
        contentAlignment = Alignment.Center,
    ) {
        when {
            failed -> Symbol(name = "error", tint = content, size = 36.dp)
            phase == AudioPlaybackSession.Phase.Loading -> CircularProgressIndicator(
                modifier = Modifier.size(32.dp),
                strokeWidth = 3.dp,
                color = content,
            )
            playing -> Symbol(name = "pause", tint = content, size = 40.dp, filled = true)
            else -> Symbol(name = "play_arrow", tint = content, size = 40.dp, filled = true)
        }
    }
}

/** Repeat-one toggle: tonal when on, a plain glyph when off; announced as a switch-like toggle. */
@Composable
private fun RepeatOneButton(on: Boolean, onClick: () -> Unit) {
    val label = stringResource(R.string.audio_repeat_one)
    val cs = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(if (on) cs.secondaryContainer else Color.Transparent)
            .toggleable(value = on, role = Role.Switch, onValueChange = { onClick() })
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Symbol(
            name = "repeat_one",
            tint = if (on) cs.onSecondaryContainer else cs.onSurfaceVariant,
            size = 24.dp,
        )
    }
}

@Composable
private fun OpenPostButton(onClick: () -> Unit) {
    val label = stringResource(R.string.audio_mini_open_post)
    Row(
        modifier = Modifier
            .sizeIn(minHeight = 48.dp)
            .clip(MaterialTheme.shapes.small)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = HortaySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(HortaySpacing.xs),
    ) {
        Symbol(name = "open_in_new", tint = MaterialTheme.colorScheme.primary, size = 20.dp)
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/** One queued track: small artwork (or the kind's glyph), title, performer · duration. */
@Composable
private fun UpNextRow(entry: QueueEntry, onClick: () -> Unit) {
    val track = entry.track
    val title = trackTitle(track)
    val duration = formatDuration(((entry.durationMs + 500L) / 1000L).toInt())
    val performer = track.performer?.takeIf { it.isNotBlank() && track.kind == AudioPlaybackSession.TrackKind.Audio }
    val secondary = listOfNotNull(performer, duration).joinToString(" · ")
    val playLabel = stringResource(R.string.rich_audio_play)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClickLabel = playLabel, role = Role.Button, onClick = onClick)
            .padding(horizontal = HortaySpacing.xl, vertical = HortaySpacing.xs)
            .semantics(mergeDescendants = true) { stateDescription = secondary },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SmallArtwork(artwork = track.artwork, kind = track.kind, size = 40.dp)
        Spacer(Modifier.width(HortaySpacing.md))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = secondary,
                style = MaterialTheme.typography.bodySmall.tabularFigures(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
    }
}

@Composable
private fun SmallArtwork(artwork: TdMedia?, kind: AudioPlaybackSession.TrackKind, size: Dp) {
    val cs = MaterialTheme.colorScheme
    val shape: Shape = if (kind == AudioPlaybackSession.TrackKind.VideoNote) CircleShape else MaterialTheme.shapes.small
    Box(
        modifier = Modifier
            .size(size)
            .clip(shape)
            .background(cs.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Symbol(
            name = when (kind) {
                AudioPlaybackSession.TrackKind.Audio -> "music_note"
                AudioPlaybackSession.TrackKind.Voice -> "mic"
                AudioPlaybackSession.TrackKind.VideoNote -> "video_camera_front"
            },
            tint = cs.onSecondaryContainer,
            size = 20.dp,
        )
        if (artwork != null) {
            TdMediaImage(
                media = artwork,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                placeholderColor = null,
                showProgress = false,
            )
        }
    }
}

private val PLAY_BUTTON_SIZE = 80.dp
private val ARTWORK_MAX_SIZE = 300.dp
private const val ARTWORK_WIDTH_FRACTION = 0.72f
private const val DISABLED_ALPHA = 0.38f
