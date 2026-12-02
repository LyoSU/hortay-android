package dev.lyo.hortay.ui.timeline

import dev.lyo.hortay.ui.components.MediaChipScrim
import android.view.TextureView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import dev.lyo.hortay.ui.util.rememberReducedMotion
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.ui.AspectRatioFrameLayout
import dev.lyo.hortay.R
import dev.lyo.hortay.data.DownloadPriority
import dev.lyo.hortay.data.MediaState
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.media.AudioPlaybackSession
import dev.lyo.hortay.ui.media.FloatingVideoNoteAnchor
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.toSize
import dev.lyo.hortay.ui.media.LocalPlaybackSource
import dev.lyo.hortay.ui.media.PlaybackSpeedChip
import dev.lyo.hortay.ui.media.SKIP_BACK_MS
import dev.lyo.hortay.ui.media.LocalAudioPlaybackSession
import dev.lyo.hortay.ui.media.LocalExoPlayerPool
import dev.lyo.hortay.ui.media.LocalMediaCache
import dev.lyo.hortay.ui.media.LocalWebStaleMedia
import dev.lyo.hortay.ui.media.TdMediaImage
import dev.lyo.hortay.ui.media.rememberMediaBinding
import dev.lyo.hortay.ui.media.LocalGuestTrackId
import dev.lyo.hortay.ui.media.trackKey
import dev.lyo.hortay.ui.media.TimeStyle
import dev.lyo.hortay.ui.media.playbackTimeLabel
import dev.lyo.hortay.ui.theme.mediaFrame
import dev.lyo.hortay.ui.theme.tabularFigures

/**
 * Telegram-parity round video message (`messageVideoNote`; guest mode's t.me/s/ round video).
 *
 * Two regimes, never both at once:
 *
 *   • **Muted loop** — while the note isn't the session's track and [autoplayMuted] allows it
 *     (playback file already on disk, inline autoplay on, not a tombstone; guest mode: the
 *     master autoplay flag), a pooled MUTED player ([MutedLoopRenderer]) loops the clip
 *     silently. Muted pool instances have no audio renderer and request no audio focus, so
 *     the loop never pauses the user's music or the audible session. A small muted-speaker
 *     chip with the total duration says "tap for sound". Without autoplay the poster shows a
 *     play disc instead.
 *   • **With sound** — a tap hands the note to [AudioPlaybackSession] as an ordinary track
 *     ([AudioPlaybackSession.TrackKind.VideoNote]): it plays from 0:00, not looping, as the one
 *     audible source app-wide — a voice note or audio track playing elsewhere stops, and
 *     starting one of those later stops the note. An uncached note downloads in-app first
 *     (progress ring on the rim, tap again to cancel) — it no longer opens Telegram. While the
 *     note is the session's track the muted loop is unmounted (its player goes back to the
 *     pool) and the bubble lends a [TextureView] to the session's player instead
 *     ([SessionVideoSurface]). Further taps pause / resume; the paused frame stays with a
 *     play disc over it. Chrome: a primary progress ring around the circle, a remaining-time
 *     chip, and the shared speed chip ([PlaybackSpeedChip], the speech bucket — the same speed
 *     voice rows show). While it plays with sound the bubble grows slightly (a draw-layer
 *     scale from its start edge, so neighbours never move; off under reduced motion), as in
 *     Telegram. A failed download or decode shows the error disc; a tap retries. The note plays once and, like a voice note, parks
 *     at 0:00 with a play disc at its end; it stays the session's track (no muted loop) until
 *     another track starts or the mini-player's close button clears it.
 *
 * The bubble registers with [AudioPlaybackSession.attachRow] while composed, so scrolling it
 * away (or leaving the screen) hands the note to the app-level floating round
 * ([dev.lyo.hortay.ui.media.FloatingVideoNote]), which lends its own surface and keeps the
 * picture live; scrolling back re-attaches the picture here at the live position. Two
 * bubbles of the same note (feed card + comments anchor) both register; the session shows
 * the picture in the last attached one ([dev.lyo.hortay.ui.media.VideoSurfaceRegistry]).
 *
 * The fullscreen viewer's video hold pauses the note like any session track (and resumes it
 * after); in the background the note goes on as sound through the playback service, without
 * its picture ([AudioPlaybackSession.onAppBackgrounded]); logout clears it. Round notes have
 * no drag scrubber — screen readers get the position and skip-10-s actions instead.
 *
 * An earlier version owned one player per bubble and switched sound on with a 32 dp mute
 * chip that swapped the muted pool instance for an audible one via `key(muted)`. Users never
 * found the chip ("round videos have no sound"), the audible player died on scroll-off, and
 * it ran beside the session as a second audible source. The session now owns all sound.
 *
 * @param fileId TDLib playback file, or `null` in guest mode.
 * @param remoteUrl guest-mode stream URL (used when [fileId] is null).
 */
@Composable
internal fun VideoNoteBubble(
    content: PostContent.VideoNote,
    fileId: Int?,
    remoteUrl: String?,
    autoplayMuted: Boolean,
) {
    val session = LocalAudioPlaybackSession.current
    val onStale = LocalWebStaleMedia.current
    val guestId = LocalGuestTrackId.current
    val key = remember(fileId, guestId, remoteUrl) { trackKey(fileId, guestId, remoteUrl) }
    DisposableEffect(session, key) {
        session.attachRow(key)
        onDispose { session.detachRow(key) }
    }
    val playbackState = session.state.collectAsStateWithLifecycle()
    val phase by remember(playbackState, key) {
        derivedStateOf { playbackState.value?.takeIf { it.key == key }?.phase }
    }
    val error by remember(playbackState, key) {
        derivedStateOf { playbackState.value?.takeIf { it.key == key }?.error }
    }
    // Whole seconds of the live position, for the screen-reader position and skip actions.
    val elapsedSec by remember(playbackState, key) {
        derivedStateOf { ((playbackState.value?.takeIf { it.key == key }?.positionMs ?: 0L) / 1000L).toInt() }
    }

    val title = stringResource(R.string.media_desc_video_note)
    val source = LocalPlaybackSource.current
    val track = remember(title, content.thumb, source) {
        AudioPlaybackSession.TrackInfo(
            title = title,
            performer = null,
            kind = AudioPlaybackSession.TrackKind.VideoNote,
            artwork = content.thumb,
            source = source,
        )
    }
    val durationSec = content.durationSec
    val onTap = remember(session, key, fileId, remoteUrl, onStale, durationSec, track) {
        {
            val source = if (fileId != null) {
                AudioPlaybackSession.MediaSource.TdFile(fileId)
            } else {
                AudioPlaybackSession.MediaSource.Url(remoteUrl.orEmpty(), onStale)
            }
            session.toggle(key = key, media = source, durationSec = durationSec, track = track)
        }
    }
    val clickLabel = when {
        error != null -> stringResource(R.string.audio_retry)
        phase == AudioPlaybackSession.Phase.Playing -> stringResource(R.string.rich_audio_pause)
        phase == AudioPlaybackSession.Phase.Paused -> stringResource(R.string.rich_audio_play)
        phase == AudioPlaybackSession.Phase.Loading -> stringResource(R.string.action_cancel)
        else -> stringResource(R.string.video_note_play_with_sound)
    }
    val loaded = phase == AudioPlaybackSession.Phase.Playing || phase == AudioPlaybackSession.Phase.Paused
    // derivedStateOf: reading the state in composition directly recomposed every bubble on
    // each 200 ms position tick.
    val totalSec by remember(playbackState, key, durationSec) {
        derivedStateOf {
            (playbackState.value?.takeIf { it.key == key }?.durationMs?.div(1000L))?.toInt()
                ?.takeIf { it > 0 } ?: durationSec
        }
    }
    val positionText = stringResource(R.string.audio_time_of, formatDuration(elapsedSec), formatDuration(totalSec))
    val skipBackLabel = pluralStringResource(R.plurals.audio_skip_back, SKIP_SEC, SKIP_SEC)
    val skipForwardLabel = pluralStringResource(R.plurals.audio_skip_forward, SKIP_SEC, SKIP_SEC)

    // Telegram enlarges a note playing with sound. A draw-layer scale from the start edge:
    // it grows into the free space beside the bubble and never moves neighbouring layout.
    // Off under reduced motion.
    val reducedMotion = rememberReducedMotion()
    val enlarged = phase == AudioPlaybackSession.Phase.Playing && !reducedMotion
    val scale by animateFloatAsState(
        targetValue = if (enlarged) PLAYING_SCALE else 1f,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "videoNoteScale",
    )
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    // Unclipped outer box: the speed chip sits on the circle's bottom-end rim, partly
    // outside the circle, where the clip would cut it.
    Box(
        modifier = Modifier
            .size(VIDEO_NOTE_DIAMETER)
            // While this note is the session's track, its bounds are where the floating
            // round flies out of when the bubble leaves, and back into when it returns.
            .onGloballyPositioned { coords ->
                if (phase != null) {
                    FloatingVideoNoteAnchor.report(key, Rect(coords.positionInRoot(), coords.size.toSize()))
                }
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(if (rtl) 1f else 0f, 0.5f)
            },
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .clip(CircleShape)
                // Hairline frame, not a shadow — the bubble sits in the post body and doesn't
                // float over content (ARCHITECTURE.md → "Container budget").
                .mediaFrame(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable(onClickLabel = clickLabel, role = Role.Button, onClick = onTap)
                .semantics(mergeDescendants = true) {
                    contentDescription = title
                    // Round notes have no drag scrubber; screen readers get position + skips.
                    if (loaded && error == null) {
                        stateDescription = positionText
                        customActions = listOf(
                            CustomAccessibilityAction(skipBackLabel) { session.seekBy(-SKIP_BACK_MS); true },
                            CustomAccessibilityAction(skipForwardLabel) { session.seekBy(SKIP_BACK_MS); true },
                        )
                    }
                },
        ) {
            // Poster under the video: a TextureView is transparent until its first frame.
            content.thumb?.let {
                TdMediaImage(
                    media = it,
                    contentDescription = null,
                    showProgress = false,
                    minithumbTint = false,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            when {
                // key(): a reused slot for another note must not keep this note's surface.
                phase != null -> key(key) { SessionVideoSurface(key) }
                autoplayMuted -> key(key) { MutedLoopRenderer(fileId = fileId, remoteUrl = remoteUrl) }
            }
            val current = phase
            if (current != null) {
                SessionChrome(
                    phase = current,
                    failed = error != null,
                    playbackState = playbackState,
                    playbackKey = key,
                    fileId = fileId,
                    fallbackDurationMs = durationSec.coerceAtLeast(0) * 1000L,
                )
            } else {
                IdleChrome(durationSec = durationSec, looping = autoplayMuted)
            }
        }
        if (loaded && error == null) {
            PlaybackSpeedChip(
                kind = AudioPlaybackSession.TrackKind.VideoNote,
                modifier = Modifier.align(Alignment.BottomEnd),
            )
        }
    }
}

/**
 * The bubble's picture while the note is the session's track: a [TextureView] lent to the
 * session's audible player. Attached in the factory, taken back on release — the session
 * only clears the player's surface when this view is the bound one, so a second bubble of
 * the same note keeps (or regains) the picture.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun SessionVideoSurface(playbackKey: Int) {
    val session = LocalAudioPlaybackSession.current
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            val texture = TextureView(ctx).apply { isOpaque = false }
            session.attachVideoSurface(playbackKey, texture)
            videoNoteFrame(ctx, texture)
        },
        onRelease = { frame -> session.detachVideoSurface(frame.getChildAt(0) as TextureView) },
    )
}

/**
 * Silent looping preview on a pooled MUTED player (no audio renderer, no audio focus). The
 * TDLib file is already on disk when this mounts (the caller's cache gate); a guest URL
 * streams through the pool's proxy-routed data source, and a failing one is reported to
 * [LocalWebStaleMedia] so the post gets a fresh CDN link.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun MutedLoopRenderer(fileId: Int?, remoteUrl: String?) {
    val pool = LocalExoPlayerPool.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val onStale = LocalWebStaleMedia.current
    val binding = rememberMediaBinding(
        fileId = fileId,
        priority = DownloadPriority.VisibleMedia,
        isRemote = fileId == null,
    )
    val readyPath = binding.readyPath
    val latestRemoteUrl by rememberUpdatedState(if (fileId == null) remoteUrl else null)

    val exoPlayer = remember {
        pool.acquire(muted = true).apply {
            playWhenReady = true
            repeatMode = Player.REPEAT_MODE_ONE
            volume = 0f
        }
    }

    LaunchedEffect(readyPath, remoteUrl, fileId) {
        val item = when {
            fileId == null && !remoteUrl.isNullOrBlank() -> MediaItem.fromUri(remoteUrl)
            !readyPath.isNullOrEmpty() ->
                MediaItem.fromUri(android.net.Uri.fromFile(java.io.File(readyPath)))
            else -> return@LaunchedEffect
        }
        exoPlayer.setMediaItem(item)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                latestRemoteUrl?.let { url -> onStale?.invoke(url) }
            }
        }
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> exoPlayer.pause()
                Lifecycle.Event.ON_RESUME -> exoPlayer.play()
                else -> Unit
            }
        }
        exoPlayer.addListener(listener)
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        onDispose {
            exoPlayer.removeListener(listener)
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            pool.release(exoPlayer, muted = true)
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            val texture = TextureView(ctx).apply { isOpaque = false }
            exoPlayer.setVideoTextureView(texture)
            videoNoteFrame(ctx, texture)
        },
        onRelease = { frame -> exoPlayer.clearVideoTextureView(frame.getChildAt(0) as TextureView) },
    )
}

/**
 * ZOOM crops the (normally square) source to fill the circle; FIT would leave empty corners
 * if TDLib ever delivered a non-square note. Shared with the floating round
 * ([dev.lyo.hortay.ui.media.FloatingVideoNote]).
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun videoNoteFrame(ctx: android.content.Context, texture: TextureView): AspectRatioFrameLayout =
    AspectRatioFrameLayout(ctx).apply {
        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        setAspectRatio(1f)
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        addView(texture)
    }

/**
 * Chrome of a note that isn't the session's track: the play disc over a still poster, or —
 * over the muted loop — nothing in the middle (the moving picture says "video") and a
 * muted-speaker mark in the duration chip, Telegram's "tap for sound" cue.
 */
@Composable
private fun BoxScope.IdleChrome(durationSec: Int, looping: Boolean) {
    if (!looping) {
        PlayDisc(
            glyph = PlayGlyph.Play,
            overMedia = true,
            modifier = Modifier.align(Alignment.Center),
        )
    }
    if (durationSec > 0 || looping) {
        VideoNoteChip(
            text = if (durationSec > 0) formatDuration(durationSec) else null,
            mutedMark = looping,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
        )
    }
}

/**
 * Chrome while the note is the session's track: the rim ring (download progress while
 * [AudioPlaybackSession.Phase.Loading], playback progress after), the centre disc when not
 * playing, and the remaining-time chip.
 *
 * Recomposition budget: the session ticks every 200 ms. The ring reads the position in the
 * draw phase only; the chip recomposes on whole seconds through [derivedStateOf].
 */
@Composable
private fun BoxScope.SessionChrome(
    phase: AudioPlaybackSession.Phase,
    failed: Boolean,
    playbackState: State<AudioPlaybackSession.Playback?>,
    playbackKey: Int,
    fileId: Int?,
    fallbackDurationMs: Long,
) {
    val ringColor = MaterialTheme.colorScheme.primary
    val ringTrack = Color.Black.copy(alpha = 0.25f)
    if (phase == AudioPlaybackSession.Phase.Loading) {
        // Download progress of the TDLib file; a guest stream has no measurable download.
        val cache = LocalMediaCache.current
        val downloadProgress = if (fileId != null) {
            val st by remember(fileId) { cache.observe(fileId) }.collectAsStateWithLifecycle()
            (st as? MediaState.Downloading)?.progress
        } else {
            null
        }
        val latestProgress by rememberUpdatedState(downloadProgress ?: 0f)
        Box(
            Modifier.fillMaxSize().drawWithContent {
                drawVideoNoteRing(ringTrack, 1f)
                drawVideoNoteRing(ringColor, latestProgress.coerceIn(0f, 1f))
            },
        )
        PlayDisc(
            glyph = PlayGlyph.Loading,
            overMedia = true,
            loadingProgress = downloadProgress?.takeIf { it > 0f },
            modifier = Modifier.align(Alignment.Center),
        )
        return
    }
    if (failed) {
        PlayDisc(glyph = PlayGlyph.Error, overMedia = true, modifier = Modifier.align(Alignment.Center))
        return
    }

    Box(
        Modifier.fillMaxSize().drawWithContent {
            val p = playbackState.value?.takeIf { it.key == playbackKey }
            val total = p?.durationMs?.takeIf { it > 0L } ?: fallbackDurationMs
            if (p != null && total > 0L) {
                drawVideoNoteRing(ringColor, (p.positionMs.toFloat() / total).coerceIn(0f, 1f))
            }
        },
    )
    if (phase == AudioPlaybackSession.Phase.Paused) {
        PlayDisc(glyph = PlayGlyph.Play, overMedia = true, modifier = Modifier.align(Alignment.Center))
    }
    val remainingSec by remember(playbackState, playbackKey, fallbackDurationMs) {
        derivedStateOf {
            val p = playbackState.value?.takeIf { it.key == playbackKey }
            val total = p?.durationMs?.takeIf { it > 0L } ?: fallbackDurationMs
            (((total - (p?.positionMs ?: 0L)).coerceAtLeast(0L) + 500L) / 1000L).toInt()
        }
    }
    if (fallbackDurationMs > 0L || remainingSec > 0) {
        // Remaining time, Telegram's idiom while a clip plays; bottom-centre keeps it off the
        // speaker's face.
        VideoNoteChip(
            // The LTR-isolated "-m:ss" of [playbackTimeLabel], so RTL text never moves the sign.
            text = playbackTimeLabel(TimeStyle.Remaining, active = true, elapsedSec = 0, totalSec = remainingSec) { a, _ -> a },
            mutedMark = false,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
        )
    }
}

/**
 * Rim arc swept clockwise from 12 o'clock, inset so the round cap isn't cut by the clip.
 * Shared with the floating round ([dev.lyo.hortay.ui.media.FloatingVideoNote]).
 */
internal fun DrawScope.drawVideoNoteRing(color: Color, fraction: Float) {
    if (fraction <= 0f) return
    val stroke = RING_STROKE.toPx()
    val inset = RING_INSET.toPx() + stroke / 2f
    drawArc(
        color = color,
        startAngle = -90f,
        sweepAngle = fraction * 360f,
        useCenter = false,
        topLeft = Offset(inset, inset),
        size = Size(size.width - 2 * inset, size.height - 2 * inset),
        style = Stroke(width = stroke, cap = StrokeCap.Round),
    )
}

/**
 * The bubble's time pill (same look as the inline-video [DurationChip]); tabular figures so a
 * ticking countdown keeps its width. Decorative for screen readers — the bubble announces
 * itself and its action.
 */
@Composable
private fun VideoNoteChip(text: String?, mutedMark: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clearAndSetSemantics {}
            .clip(RoundedCornerShape(8.dp))
            .background(MediaChipScrim)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (mutedMark) {
            Symbol(name = "volume_off", tint = Color.White, size = 14.dp)
        }
        if (text != null) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall.tabularFigures(),
                color = Color.White,
                maxLines = 1,
            )
        }
    }
}

internal val VIDEO_NOTE_DIAMETER = 220.dp
private const val PLAYING_SCALE = 1.06f
private const val SKIP_SEC = (SKIP_BACK_MS / 1000L).toInt()
private val RING_STROKE = 4.dp
private val RING_INSET = 2.dp
