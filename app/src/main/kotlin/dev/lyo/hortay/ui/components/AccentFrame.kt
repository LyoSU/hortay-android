package dev.lyo.hortay.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.ui.theme.LocalHortayDarkTheme
import dev.lyo.hortay.ui.theme.PeerAccent

/**
 * The ONE frame of a reply block, a block quote and a link preview, drawn the way Telegram
 * draws them (`ReplyMessageLine`): a [ACCENT_LINE_WIDTH] line down the start edge in the
 * peer's colours (slanted stripes for a two- or three-colour palette, see
 * `Modifier.accentBar(PeerAccent, …)`), the line's first colour as a faint background tint
 * ([accentFrameTint]), and the frame's name / title text in that same colour (the caller's
 * job — it reads [PeerAccent.color1]). Body text inside stays `onSurface` /
 * `onSurfaceVariant`: Telegram's light accents (orange `#D67722`, green `#40A920`) are fine
 * for a name but not for a paragraph.
 *
 * One shape for all three — [MaterialTheme.shapes.extraSmall] (8 dp), Hortay's small content
 * radius the link preview already used, rather than Telegram's bubble-derived 5 dp — and one
 * inset, [AccentFrameDefaults.ContentPadding]. Quiet surface: no border, no elevation, no
 * motion of its own.
 *
 * [onClick] is applied inside the clip so the ripple follows the rounded silhouette; [overlay]
 * draws over the padded content in the frame's own box (a corner glyph, a chevron).
 */
@Composable
fun AccentFrame(
    accent: PeerAccent,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = AccentFrameDefaults.ContentPadding,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    enabled: Boolean = true,
    overlay: (@Composable BoxScope.() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .clip(MaterialTheme.shapes.extraSmall)
            .background(accentFrameTint(accent.color1))
            .accentBar(accent, ACCENT_LINE_WIDTH)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        enabled = enabled,
                        role = Role.Button,
                        onClickLabel = onClickLabel,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            ),
    ) {
        Box(modifier = Modifier.padding(contentPadding), content = content)
        overlay?.invoke(this)
    }
}

/** Metrics shared by every [AccentFrame] and by the clamp math that snaps onto a quote's text. */
object AccentFrameDefaults {
    /** Vertical inset above and below the frame's content — the same 6 dp the inline quote
     *  decoration of `LinkAwareText` pads its paragraphs with, so both quote paths match. */
    val VerticalPadding = 6.dp

    /** Gap between the accent line's inner edge and the content. */
    val LineGap = 10.dp

    /** Inset at the end edge. */
    val EndPadding = 10.dp

    /** The frame's inset: the start side clears the [ACCENT_LINE_WIDTH] line plus [LineGap]. */
    val ContentPadding = PaddingValues(
        start = ACCENT_LINE_WIDTH + LineGap,
        end = EndPadding,
        top = VerticalPadding,
        bottom = VerticalPadding,
    )
}

/**
 * The frame's background: [color] at Telegram's 10 % in a light theme and 12 % in a dark one —
 * at 10 % a dark accent all but vanishes over the pure-black canvas, so dark (pure black
 * included) takes the stronger alpha Telegram's dark themes use.
 */
@Composable
fun accentFrameTint(color: Color): Color =
    color.copy(alpha = if (LocalHortayDarkTheme.current) TINT_ALPHA_DARK else TINT_ALPHA_LIGHT)

/** [peer], or the theme accent (`primary`, single colour) when the peer has no colour. */
@Composable
fun rememberFrameAccent(peer: PeerAccent?): PeerAccent {
    val primary = MaterialTheme.colorScheme.primary
    val fallback = remember(primary) { PeerAccent(primary) }
    return peer ?: fallback
}

private const val TINT_ALPHA_LIGHT = 0.10f
private const val TINT_ALPHA_DARK = 0.12f
