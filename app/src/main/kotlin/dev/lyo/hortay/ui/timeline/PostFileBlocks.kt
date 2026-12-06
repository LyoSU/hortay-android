package dev.lyo.hortay.ui.timeline

import androidx.compose.foundation.layout.Column
import dev.lyo.hortay.data.transcribe.TranscriptionRequest
import dev.lyo.hortay.ui.transcribe.TranscriptBlock
import dev.lyo.hortay.ui.transcribe.TranscribeButton
import dev.lyo.hortay.ui.transcribe.rememberTranscript
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.R
import dev.lyo.hortay.data.FormattedText
import dev.lyo.hortay.data.MediaState
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.media.LocalInlineVideoAutoplay
import dev.lyo.hortay.ui.media.LocalMediaCache
import dev.lyo.hortay.ui.media.LocalMediaPassive
import dev.lyo.hortay.ui.media.TdMediaImage
import dev.lyo.hortay.ui.theme.mediaFrame

/**
 * Document card. The leading [FileTypeBadge] carries the file's extension ("PDF", "XLSX")
 * tinted by its family, so the type reads before the name. The name ellipsizes in the
 * MIDDLE — "budget_final_v3…approved.xlsx" keeps both the distinguishing tail and the
 * extension, where an end ellipsis cut exactly the part that tells two versions apart.
 *
 * With a TDLib file the whole row is one stateful action — download, cancel, open — see
 * [DownloadableDocumentRow]. Without one (no resolvable file) or when the chat forbids
 * saving its content ([contentProtected]: opening the file in another app would export
 * it), the row opens the post in Telegram ([onOpenInSource]), as it always did.
 */
@Composable
internal fun DocumentBlock(
    content: PostContent.Document,
    maxLines: Int,
    translation: FormattedText?,
    onOpenInSource: () -> Unit,
    contentProtected: Boolean = false,
) {
    val fileId = content.fileId
    if (fileId == null || contentProtected) {
        DocumentInfoRow(content, onOpenInSource)
    } else {
        DownloadableDocumentRow(content, fileId, onOpenInSource)
    }
    // Documents never carry the caption-above flag (Telegram only exposes that toggle for
    // photo/video/animation/paid-media), so we always render below.
    MediaCaption(translation ?: content.caption, maxLines, above = false, show = true)
}

@Composable
internal fun AudioBlock(content: PostContent.Audio, onOpenInSource: () -> Unit) {
    InlineAudioPlayerRow(
        fileId = content.fileId,
        durationSec = content.durationSec,
        title = content.title.ifBlank { stringResource(R.string.content_audio_fallback) },
        performer = content.performer.takeUnless { it.isBlank() },
        waveform = null,
        isVoice = false,
        onOpenInSource = onOpenInSource,
        cover = content.cover,
    )
}

@Composable
internal fun VoiceNoteBlock(content: PostContent.VoiceNote, onOpenInSource: () -> Unit) {
    InlineAudioPlayerRow(
        fileId = content.fileId,
        durationSec = content.durationSec,
        title = stringResource(R.string.voice_message),
        performer = null,
        waveform = content.waveform,
        isVoice = true,
        onOpenInSource = onOpenInSource,
        remoteUrl = content.remoteUrl,
        listened = content.listened,
    )
}

/**
 * Telegram "round video message" — dispatcher.
 *
 *   • A playable note (TDLib playback file, or a guest-mode stream URL) renders
 *     [VideoNoteBubble]: tap plays it WITH SOUND through the shared audio session, downloading
 *     it in-app first when needed. The muted autoplay loop runs only when the file is already
 *     on disk ([isCachedReady], the same gate inline short videos use — scrolling never
 *     stealth-downloads past the user's auto-download policy) and inline autoplay is on; in
 *     guest mode the master autoplay flag alone decides, as for guest inline video.
 *   • Tombstone (deleted post, [LocalMediaPassive]): never probe / resync / download. Only a
 *     TDLib file already on disk stays playable (on tap, no loop); anything else degrades to
 *     the static bubble.
 *   • No playback file at all (thumbnail-only hydration) → [VideoNoteStaticBubble]: camera
 *     glyph, tap opens the post in Telegram ([onOpenInSource]).
 */
@Composable
internal fun VideoNoteBlock(content: PostContent.VideoNote, onOpenInSource: () -> Unit) {
    val fileId = content.video?.fileId?.takeIf { it != 0 }
    val remoteUrl = content.remoteVideoUrl?.takeIf { it.isNotBlank() }
    if (fileId == null && remoteUrl == null) {
        VideoNoteStaticBubble(content = content, onOpenInSource = onOpenInSource)
        return
    }
    if (LocalMediaPassive.current) {
        // Observe-only: a tombstone's file can't be fetched any more.
        val onDisk = if (fileId != null) {
            val cache = LocalMediaCache.current
            val state by remember(fileId) { cache.observe(fileId) }.collectAsStateWithLifecycle()
            state is MediaState.Ready
        } else {
            false
        }
        if (onDisk) {
            WithRoundTranscript(content, fileId, remoteUrl = null) {
                VideoNoteBubble(content = content, fileId = fileId, remoteUrl = null, autoplayMuted = false)
            }
        } else {
            VideoNoteStaticBubble(content = content, onOpenInSource = onOpenInSource)
        }
        return
    }
    val autoplay = LocalInlineVideoAutoplay.current
    val autoplayMuted = autoplay && isCachedReady(fileId = fileId, remoteUrl = remoteUrl)
    val url = if (fileId == null) remoteUrl else null
    WithRoundTranscript(content, fileId, url) {
        VideoNoteBubble(
            content = content,
            fileId = fileId,
            remoteUrl = url,
            autoplayMuted = autoplayMuted,
        )
    }
}

/** A round video's bubble with the "→A" button and its transcript under it. */
@Composable
private fun WithRoundTranscript(
    content: PostContent.VideoNote,
    fileId: Int?,
    remoteUrl: String?,
    bubble: @Composable () -> Unit,
) {
    Column {
        bubble()
        rememberTranscript(TranscriptionRequest.Kind.RoundVideo, content.durationSec, fileId, remoteUrl)?.let { h ->
            TranscribeButton(h, Modifier.padding(top = 6.dp))
            TranscriptBlock(h)
        }
    }
}

/**
 * Round poster for a note with no playback file (rare hydration path where TDLib delivered
 * only the thumbnail, or a tombstone whose file is gone): the camera glyph on the tonal disc
 * says "video message" without promising playback, and a tap opens the post in Telegram.
 */
@Composable
private fun VideoNoteStaticBubble(
    content: PostContent.VideoNote,
    onOpenInSource: () -> Unit,
) {
    val a11y = stringResource(R.string.media_desc_video_note)
    Box(
        modifier = Modifier
            .size(VIDEO_NOTE_DIAMETER)
            .clip(CircleShape)
            // Hairline frame, not a shadow — the bubble sits in the post body and doesn't
            // float over content (ARCHITECTURE.md → "Container budget").
            .mediaFrame(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(
                onClickLabel = stringResource(R.string.content_open_in_telegram),
                role = Role.Button,
                onClick = onOpenInSource,
            )
            .semantics(mergeDescendants = true) { contentDescription = a11y },
    ) {
        content.thumb?.let {
            TdMediaImage(
                media = it,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
            )
        }
        GlyphDisc(modifier = Modifier.align(Alignment.Center))
        if (content.durationSec > 0) {
            DurationChip(
                text = formatDuration(content.durationSec),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp),
            )
        }
    }
}

/**
 * Shared layout for non-playable cards (audio / voice without a resolvable file, locked paid
 * media, invoice / giveaway / game "open in Telegram" cards, rich-message fallbacks).
 *
 * Hortay doesn't host an in-app download / playback path for these kinds, so the whole row
 * is the affordance and routes the tap to [PostInteractions.onOpenClick], which deep-links
 * into the official Telegram client. A former trailing "open_in_new" square read as the
 * row's primary action and competed with the badge; it was dropped in favour of the
 * row-wide ripple plus an "Open in Telegram" click label for TalkBack.
 *
 * [onClick] is nullable: `null` renders a purely informational card with no ripple — used
 * by the rich-message audio / voice-note blocks, which have no per-block source-post link to
 * route a tap to. [shape] is kept for source compatibility; every caller uses the default
 * [ContentBlockShape].
 */
@Composable
internal fun NonPlayableFileRow(
    symbol: String,
    primary: String,
    secondary: String,
    onClick: (() -> Unit)?,
    shape: Shape = ContentBlockShape,
) {
    ContentRow(
        leading = { GlyphBadge(symbol) },
        primary = primary,
        secondary = secondary,
        onClick = onClick,
        onClickLabel = if (onClick != null) stringResource(R.string.content_open_in_telegram) else null,
        shape = shape,
    )
}

/** Tonal glyph badge; kept as the public name the rich-message blocks import. */
@Composable
internal fun IconBadge(symbol: String) {
    GlyphBadge(symbol)
}

@Composable
private fun GlyphDisc(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(PlayDiscSize)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.92f)),
        contentAlignment = Alignment.Center,
    ) {
        Symbol(
            name = "video_camera_front",
            tint = MaterialTheme.colorScheme.onPrimaryContainer,
            size = 24.dp,
        )
    }
}
