package dev.lyo.hortay.ui.media

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import dev.lyo.hortay.data.DownloadPriority
import dev.lyo.hortay.data.TdMedia
import dev.lyo.hortay.ui.util.rememberReducedMotion

/**
 * Plays a Telegram WebM (VP9+alpha) sticker. Looped, muted, no controls — the typical
 * "video sticker" UX.
 *
 * Rendered via [WebmAlphaImage]: ffmpeg software decode with the true VP9 alpha plane, so
 * transparent regions blend with any surface. Guest mode never gets here — t.me serves
 * stickers as WEBP pictures only.
 *
 * The static thumbnail underlays the renderer until the FIRST FRAME arrives ([onFirstFrame]);
 * bytes on disk land well before a frame is decoded. Then it crossfades out through
 * [rememberRevealAlpha] / [rememberPlaceholderLinger]: holding it opaque under a moving frame
 * would double the silhouette in transparent regions.
 */
@Composable
fun WebmStickerPlayer(
    fileId: Int?,
    thumb: TdMedia?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    priority: DownloadPriority = DownloadPriority.VisibleMedia,
) {
    val reducedMotion = rememberReducedMotion()
    // Centralised observe / ensure / cancelDeferred — see [rememberMediaBinding].
    val binding = rememberMediaBinding(fileId = fileId, priority = priority)

    // The sticker box is sized to the sticker's aspect ratio, capped at STICKER_MAX_SIDE on
    // its longer axis (see stickerBoxModifier), so it's often non-square. We read both laid-out
    // dimensions from BoxWithConstraints and decode straight to that box — the cache key
    // reflects the real pixel budget and non-square stickers keep their aspect ratio.
    BoxWithConstraints(modifier = modifier) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.roundToPx() }.coerceAtLeast(1)
        val heightPx = with(density) { maxHeight.roundToPx() }.coerceAtLeast(1)
        var firstFrameRendered by remember(fileId) { mutableStateOf(false) }

        // Thumb underlays the canvas and crossfades out once WebmAlphaImage reports its
        // first decoded frame.
        val crossAlpha = rememberRevealAlpha(firstFrameRendered)
        val keepThumb = rememberPlaceholderLinger(firstFrameRendered, key = fileId)
        if (thumb != null && keepThumb) {
            TdMediaImage(
                media = thumb,
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = 1f - crossAlpha },
                contentScale = ContentScale.Fit,
                placeholderColor = null,
                showProgress = false,
                priority = priority,
            )
        }
        WebmAlphaImage(
            key = fileId.toString(),
            path = binding.readyPath,
            widthPx = widthPx,
            heightPx = heightPx,
            modifier = Modifier.fillMaxSize(),
            animate = !reducedMotion,
            onFirstFrame = { firstFrameRendered = true },
        )
    }
}
