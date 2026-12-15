package dev.lyo.hortay.ui.timeline

import dev.lyo.hortay.data.transcribe.TranscriptionRequest
import dev.lyo.hortay.ui.transcribe.TranscriptBlock
import dev.lyo.hortay.ui.transcribe.TranscriptHandle
import dev.lyo.hortay.ui.transcribe.TranscribeButton
import dev.lyo.hortay.ui.transcribe.rememberTranscript
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.R
import dev.lyo.hortay.data.MediaState
import dev.lyo.hortay.data.TdMedia
import dev.lyo.hortay.ui.media.AudioPlaybackSession
import dev.lyo.hortay.ui.media.LocalAudioPlaybackSession
import dev.lyo.hortay.ui.media.LocalMediaCache
import dev.lyo.hortay.ui.media.LocalMediaPassive
import dev.lyo.hortay.ui.media.LocalPlaybackSource
import dev.lyo.hortay.ui.media.LocalWebStaleMedia
import dev.lyo.hortay.ui.media.PlaybackScrubArea
import dev.lyo.hortay.ui.media.PlaybackSpeedChip
import dev.lyo.hortay.ui.media.PlaybackTimeText
import dev.lyo.hortay.ui.media.SKIP_BACK_MS
import dev.lyo.hortay.ui.media.SKIP_FORWARD_MS
import dev.lyo.hortay.ui.media.TimeStyle
import dev.lyo.hortay.ui.media.UnlistenedDot
import dev.lyo.hortay.ui.media.downloadFractionWhile
import dev.lyo.hortay.ui.media.rememberTrackProgress
import dev.lyo.hortay.ui.media.LocalGuestTrackId
import dev.lyo.hortay.ui.media.trackKey
import dev.lyo.hortay.data.isResumable

/**
 * App-wide inline audio / voice-note player row, shared by the regular feed's `AudioBlock` /
 * `VoiceNoteBlock` and the rich-message audio / voice blocks. A 48 dp tonal [PlayDisc] folds
 * in the download state (idle → download-then-play, in-flight → a determinate download
 * ring, ready → play/pause, failed → error glyph that retries); audio shows title, a thin
 * [AudioProgressTrack] and "performer · time", a voice note shows a waveform decoded from
 * TDLib's packed samples, its time and — until it is played — the unlistened dot.
 *
 * Playback is owned by the single-active-source [AudioPlaybackSession] (via
 * [LocalAudioPlaybackSession]), so it survives scrolling the row off-screen and starting this
 * track stops whatever else was playing — the same session across regular and rich surfaces.
 * While composed, the row registers with the session ([AudioPlaybackSession.attachRow]) so the
 * app-level mini-player stays hidden as long as the track's own controls are on screen.
 *
 * Layout is stable under the finger: the speed chip ([PlaybackSpeedChip]) lives at the end of
 * the meta line, whose height is reserved at rest, so pressing Play never narrows the
 * waveform or moves its bars (it used to appear beside the waveform and squeeze it). The
 * progress track sits in a [PlaybackScrubArea]: tap / drag seeks the loaded track, a tap on an
 * idle track starts it. Times come from [PlaybackTimeText] (a voice note shows only the
 * elapsed time while loaded, so it never clips at font scale 2.0; audio may wrap).
 *
 * Recomposition budget: the session ticks position every 200 ms. Only derived values that
 * change rarely (active, phase, error, whole seconds) are read in composition; the progress
 * fraction is read in the draw phase of the waveform / track, so a tick redraws one layer.
 *
 * [onOpenInSource] is used only by the informational [NonPlayableFileRow] fallback (no
 * resolvable file, or a tombstone without the file on disk). A playable row has no trailing
 * "open in Telegram" button any more: on the device it read as the row's primary action, and
 * the post's ⋯ / long-press menu already carries "Open in Telegram" for every post.
 *
 * @param isVoice selects the voice-note presentation (waveform track, no title line) vs the
 *  audio presentation (title + performer, linear track).
 * @param cover optional album art painted under the play glyph (the feed's `AudioBlock` passes
 *  the track's album cover; voice notes and rich-message audio pass null).
 * @param remoteUrl guest-mode stream URL, used when [fileId] is null.
 * @param source the owning message ([LocalPlaybackSource]); rich blocks pass null.
 * @param listened false draws the unlistened dot until the session has played it.
 */
@Composable
internal fun InlineAudioPlayerRow(
    fileId: Int?,
    durationSec: Int,
    title: String,
    performer: String?,
    waveform: ByteArray?,
    isVoice: Boolean,
    onOpenInSource: (() -> Unit)?,
    cover: TdMedia? = null,
    remoteUrl: String? = null,
    source: AudioPlaybackSession.MessageRef? = LocalPlaybackSource.current,
    listened: Boolean = true,
) {
    val symbol = if (isVoice) "mic" else "audio_file"
    val fallbackSecondary = if (isVoice) {
        formatDuration(durationSec)
    } else {
        listOfNotNull(performer, formatDuration(durationSec)).joinToString(stringResource(R.string.meta_separator))
    }
    val url = remoteUrl?.takeIf { fileId == null && it.isNotBlank() }
    if (fileId == null && url == null) {
        NonPlayableFileRow(symbol = symbol, primary = title, secondary = fallbackSecondary, onClick = onOpenInSource)
        return
    }
    // Tombstone (deleted post): playback would `ensure` (download) a file TDLib can no longer
    // fetch. Offer the player only when the file is already on disk — that path is local —
    // and otherwise degrade to the informational row. Observe-only: no ensure/resync here.
    if (LocalMediaPassive.current) {
        val cached = if (fileId != null) {
            val cache = LocalMediaCache.current
            val st by remember(fileId) { cache.observe(fileId) }.collectAsStateWithLifecycle()
            st
        } else {
            null
        }
        if (cached !is MediaState.Ready) {
            NonPlayableFileRow(symbol = symbol, primary = title, secondary = fallbackSecondary, onClick = onOpenInSource)
            return
        }
    }

    val session = LocalAudioPlaybackSession.current
    val onStale = LocalWebStaleMedia.current
    val guestId = LocalGuestTrackId.current
    val key = remember(fileId, guestId, url) { trackKey(fileId, guestId, url) }
    DisposableEffect(session, key) {
        session.attachRow(key)
        onDispose { session.detachRow(key) }
    }
    val totalMs = durationSec.coerceAtLeast(0) * 1000L
    val resumeSource = source?.takeIf { !isVoice && isResumable(totalMs) }
    val progress = rememberTrackProgress(key, totalMs, resumeSource)
    val active = progress.active
    val phase = progress.phase
    val error = progress.error
    val kind = if (isVoice) AudioPlaybackSession.TrackKind.Voice else AudioPlaybackSession.TrackKind.Audio
    val opened by session.openedMessages.collectAsStateWithLifecycle()
    val showUnlistened = isVoice && !listened && source != null && source.key !in opened

    val buttonCd = when {
        error != null -> stringResource(R.string.audio_retry)
        phase == AudioPlaybackSession.Phase.Playing -> stringResource(R.string.rich_audio_pause)
        phase == AudioPlaybackSession.Phase.Loading -> stringResource(R.string.rich_audio_loading)
        else -> stringResource(R.string.rich_audio_play)
    }
    val glyph = when {
        error != null -> PlayGlyph.Error
        phase == AudioPlaybackSession.Phase.Playing -> PlayGlyph.Pause
        phase == AudioPlaybackSession.Phase.Loading -> PlayGlyph.Loading
        else -> PlayGlyph.Play
    }
    val track = remember(title, performer, kind, cover, source) {
        AudioPlaybackSession.TrackInfo(
            title = title,
            performer = performer,
            kind = kind,
            artwork = cover,
            source = source,
        )
    }
    val onToggle = remember(session, key, fileId, url, onStale, durationSec, track) {
        {
            val media = if (fileId != null) {
                AudioPlaybackSession.MediaSource.TdFile(fileId)
            } else {
                AudioPlaybackSession.MediaSource.Url(url.orEmpty(), onStale)
            }
            session.toggle(key = key, media = media, durationSec = durationSec, track = track)
        }
    }
    val onSeekFraction = remember(session, progress) {
        { f: Float -> session.seekTo(progress.key, (f * progress.durationMs).toLong()) }
    }
    val unlistenedState = stringResource(R.string.audio_unlistened)
    val errorText = when (error) {
        AudioPlaybackSession.PlaybackError.Download -> stringResource(R.string.audio_error_download_short)
        AudioPlaybackSession.PlaybackError.Decode -> stringResource(R.string.audio_error_decode_short)
        null -> null
    }
    // Long audio gets skip actions on the scrubber for screen readers (the mini-player shows
    // them as buttons).
    val longTrack = !isVoice && isResumable(progress.durationMs)
    val transcript = if (isVoice) rememberTranscript(TranscriptionRequest.Kind.Voice, durationSec, fileId, url) else null

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ContentBlockShape)
            .background(contentBlockColor)
            // 8 dp start: the 48 dp disc is its own touch target, so its visible edge sits
            // where a 40 dp badge would with 12 dp padding — file and audio rows line up.
            .padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayDisc(
                glyph = glyph,
                cover = cover,
                loadingProgress = downloadFractionWhile(fileId, phase == AudioPlaybackSession.Phase.Loading),
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClickLabel = buttonCd, role = Role.Button, onClick = onToggle)
                    .semantics {
                        contentDescription = "$title, ${formatDuration(durationSec)}"
                        if (showUnlistened) stateDescription = unlistenedState
                        if (errorText != null) stateDescription = errorText
                    },
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                if (!isVoice) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                }
                val inset = with(LocalDensity.current) { if (isVoice) 0f else AUDIO_TRACK_INSET.toPx() }
                PlaybackScrubArea(
                    progress = progress,
                    onSeekFraction = onSeekFraction,
                    onIdleTap = onToggle,
                    insetPx = inset,
                    skipBackMs = if (longTrack) SKIP_BACK_MS else null,
                    skipForwardMs = if (longTrack) SKIP_FORWARD_MS else null,
                    onSkip = if (longTrack) session::seekBy else null,
                    modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
                ) { emphasis ->
                    if (isVoice) {
                        val bars = remember(waveform) { waveform?.let(::decodeWaveform) ?: IntArray(0) }
                        AudioWaveform(
                            bars = bars,
                            progress = progress::fraction,
                            emphasis = emphasis,
                            modifier = Modifier.fillMaxWidth().height(24.dp),
                        )
                    } else {
                        AudioProgressTrack(
                            progress = progress::fraction,
                            showThumb = progress::isActive,
                            emphasis = emphasis,
                            modifier = Modifier.fillMaxWidth().height(14.dp),
                        )
                    }
                }
                AudioMetaLine(
                    performer = if (isVoice) null else performer,
                    progress = progress,
                    style = if (isVoice) TimeStyle.Voice else TimeStyle.Audio,
                    unlistened = showUnlistened,
                    errorText = errorText,
                    speedKind = if (active && error == null) kind else null,
                    transcript = transcript,
                )
            }
        }
        transcript?.let { TranscriptBlock(it, Modifier.padding(start = 60.dp, end = 8.dp, bottom = 4.dp)) }
    }
}

/**
 * "Performer · 1:35" for audio, "0:14 •" for an unlistened voice note, the error line after a
 * failure, and the speed chip at the end while the track is loaded. The line's height is
 * reserved at rest ([META_LINE_MIN_HEIGHT], the chip's height) so the chip appearing never
 * pushes the row taller. The performer ellipsizes; the time never truncates.
 */
@Composable
private fun AudioMetaLine(
    performer: String?,
    progress: dev.lyo.hortay.ui.media.TrackProgress,
    style: TimeStyle,
    unlistened: Boolean,
    errorText: String?,
    speedKind: AudioPlaybackSession.TrackKind?,
    transcript: TranscriptHandle? = null,
) {
    val textStyle = MaterialTheme.typography.labelMedium
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = META_LINE_MIN_HEIGHT),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            if (errorText != null) {
                Text(
                    text = errorText,
                    style = textStyle,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                return@Row
            }
            if (!performer.isNullOrBlank()) {
                Text(
                    text = performer,
                    style = textStyle,
                    color = color,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(text = stringResource(R.string.meta_separator), style = textStyle, color = color, maxLines = 1)
            }
            PlaybackTimeText(style = style, progress = progress, color = color, textStyle = textStyle)
            if (unlistened) {
                Spacer(Modifier.width(6.dp))
                UnlistenedDot()
            }
        }
        transcript?.let { TranscribeButton(it) }
        if (speedKind != null) {
            PlaybackSpeedChip(kind = speedKind, layoutMinHeight = META_LINE_MIN_HEIGHT)
        }
    }
}

/**
 * The meta line's reserved height, also the speed chip's layout height there — so the chip
 * appearing never grows the line. Its touch target still extends to 48 dp (see
 * [PlaybackSpeedChip]'s `layoutMinHeight`).
 */
private val META_LINE_MIN_HEIGHT = 32.dp
