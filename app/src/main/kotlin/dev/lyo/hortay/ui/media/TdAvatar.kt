package dev.lyo.hortay.ui.media

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.lyo.hortay.data.DownloadPriority
import dev.lyo.hortay.data.LETTER_AVATAR_COLOR_COUNT
import dev.lyo.hortay.data.PeerNameColor
import dev.lyo.hortay.data.TdMedia
import dev.lyo.hortay.data.letterAvatarColorIndex
import dev.lyo.hortay.data.letterAvatarColors
import dev.lyo.hortay.data.letterAvatarInitials
import dev.lyo.hortay.ui.theme.LocalHortayDarkTheme
import dev.lyo.hortay.ui.theme.LocalPeerNamePalette

/**
 * 3-tier avatar pyramid. Each tier paints over the previous so we never show an empty circle:
 *
 *   1. **Letter avatar** (always rendered) — Telegram's: a vertical gradient in the peer's
 *      colour with white initials ([letterAvatarColorIndex], [letterAvatarInitials]).
 *      Synchronous, never blocks.
 *   2. **Minithumb** (~40×40 inline JPEG from TDLib's `Minithumbnail.data`, ships in the same
 *      payload as the post/sender — zero extra requests).
 *   3. **Small file** (160×160) — downloaded with [DownloadPriority.Avatar] so it never
 *      contends with media. Replaces the minithumb once decoded.
 *
 * If both `thumb` and `fileId` are null, only the letter avatar shows — the case for users /
 * chats with no profile photo at all. While a photo loads, the letter avatar sits under it,
 * exactly where the flat fallback used to: a minithumb paints on the first frame, and
 * [MinithumbImage] / [TdMediaImage] fade their bitmaps in over it.
 *
 * The colour comes from [nameColor] when the caller has the peer's colour, else from
 * [peerId], else from a hash of [name] (see [letterAvatarColorIndex]).
 */
@Composable
fun TdAvatar(
    name: String,
    thumb: ByteArray?,
    fileId: Int?,
    size: Dp,
    modifier: Modifier = Modifier,
    /**
     * Base style of the initials (font family, features). Their size (36 % of [size], not
     * scaled with the system font size, like the circle around them), weight and colour are
     * Telegram's and override the style's.
     */
    textStyle: TextStyle = MaterialTheme.typography.titleMedium,
    /**
     * Optional remote URL layered over the letter avatar. Used by web
     * (anonymous) mode where TDLib's [fileId] / [thumb] are unavailable but a
     * CDN avatar URL was parsed from t.me/s/. TDLib-mode callers leave this null.
     */
    remoteUrl: String? = null,
    /** The peer's Telegram colour; picks the letter avatar's gradient. */
    nameColor: PeerNameColor? = null,
    /**
     * The peer's TDLib chat id (a user's id for a user), for Telegram's `peer id % 7` default
     * when [nameColor] is unknown. Ignored when [nameColor] is set.
     */
    peerId: Long? = null,
    /**
     * Dissolve [remoteUrl]'s photo in over the letter avatar once Coil has painted it
     * ([rememberRevealAlpha]), instead of cutting to it. Off by default: on feed rows the
     * photo usually comes from the memory cache, and a fade on every row composed would
     * flicker. The first-run channel picker turns it on, where photos land after the row.
     */
    fadeInRemote: Boolean = false,
) {
    val palette = LocalPeerNamePalette.current
    val dark = LocalHortayDarkTheme.current
    val brush = letterAvatarBrush(letterAvatarColorIndex(nameColor, palette, peerId, name), dark)
    val maxLetters = when {
        size < LETTERLESS_BELOW -> 0
        size < ONE_LETTER_BELOW -> 1
        else -> 2
    }
    val initials = remember(name, maxLetters) { letterAvatarInitials(name, maxLetters) }
    val fontSize = with(LocalDensity.current) { (size * INITIALS_SCALE).toSp() }
    val initialsStyle = remember(textStyle, fontSize) {
        textStyle.merge(
            TextStyle(
                color = Color.White,
                fontSize = fontSize,
                fontWeight = FontWeight.Bold,
                lineHeight = fontSize,
                textAlign = TextAlign.Center,
                // A line box exactly one font size tall, trimmed on both edges, so the
                // letters centre on the glyphs and not on the font's ascent / descent.
                lineHeightStyle = LineHeightStyle(
                    alignment = LineHeightStyle.Alignment.Center,
                    trim = LineHeightStyle.Trim.Both,
                ),
                platformStyle = PlatformTextStyle(includeFontPadding = false),
            ),
        )
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(brush)
            // The name is exposed once on the whole avatar; the letter and image layers are
            // visual only.
            .clearAndSetSemantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        if (initials.isNotEmpty()) {
            Text(
                text = initials,
                style = initialsStyle,
                maxLines = 1,
                softWrap = false,
            )
        }
        if (thumb != null) {
            MinithumbImage(bytes = thumb, contentDescription = null)
        }
        if (fileId != null) {
            TdMediaImage(
                media = TdMedia(fileId = fileId, width = 0, height = 0, minithumbBytes = null),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                placeholderColor = null,
                showProgress = false,
                priority = DownloadPriority.Avatar,
            )
        } else if (remoteUrl != null) {
            if (fadeInRemote) {
                var painted by remember(remoteUrl) { mutableStateOf(false) }
                val alpha = rememberRevealAlpha(painted)
                AsyncImage(
                    model = remoteUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    onSuccess = { painted = true },
                    modifier = Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha },
                )
            } else {
                AsyncImage(
                    model = remoteUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

/** Initials size as a share of the avatar's diameter — Telegram's 18 dp on a 50 dp avatar. */
private const val INITIALS_SCALE = 0.36f

/** Below this diameter (the 16–20 dp badges and face stacks) only the first letter fits. */
private val ONE_LETTER_BELOW = 24.dp

/** Below this diameter no letter is legible; the gradient alone marks the peer. */
private val LETTERLESS_BELOW = 12.dp

/**
 * The 14 letter-avatar gradients (7 colours × light / dark), built once: a brush is
 * immutable and size-independent (`verticalGradient` spans the drawn height), so every
 * avatar of one colour shares an instance.
 */
private val letterAvatarBrushes: Array<Brush> = Array(LETTER_AVATAR_COLOR_COUNT * 2) { i ->
    val colors = letterAvatarColors(index = i % LETTER_AVATAR_COLOR_COUNT, dark = i >= LETTER_AVATAR_COLOR_COUNT)
    Brush.verticalGradient(listOf(Color(colors.topArgb), Color(colors.bottomArgb)))
}

private fun letterAvatarBrush(index: Int, dark: Boolean): Brush =
    letterAvatarBrushes[index + if (dark) LETTER_AVATAR_COLOR_COUNT else 0]
