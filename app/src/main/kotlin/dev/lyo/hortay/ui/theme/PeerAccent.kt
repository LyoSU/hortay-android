package dev.lyo.hortay.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import dev.lyo.hortay.data.PeerNameColor
import dev.lyo.hortay.data.resolvePeerAccentColors

/**
 * A peer's accent, resolved for drawing: [color1] paints the frame's line, its tint and the
 * name / title inside it; [color2] / [color3] are the slanted stripes of a two- or three-colour
 * palette entry, already in Telegram's draw order (see [dev.lyo.hortay.data.PeerAccentColors]).
 */
@Immutable
data class PeerAccent(
    val color1: Color,
    val color2: Color? = null,
    val color3: Color? = null,
)

/**
 * The accent of the message a post card or comment row draws — the peer whose name its header
 * colours (a forward's source when it heads the card, else the sender). Text-level block
 * quotes and the link-preview frame inside that message read it, as Telegram colours them
 * with the message's own sender. Null — the theme accent — outside a message, for an archived
 * deleted post, and wherever no colour is known (guest pages without one, auth, previews).
 */
val LocalPostAccent = staticCompositionLocalOf<PeerAccent?> { null }

/**
 * [nameColor] resolved against the server palette ([LocalPeerNamePalette]) in the app's own
 * light / dark theme ([LocalHortayDarkTheme]); null when there is no [nameColor] or no
 * palette in this mode.
 */
@Composable
fun rememberPeerAccent(nameColor: PeerNameColor?): PeerAccent? {
    val palette = LocalPeerNamePalette.current
    val dark = LocalHortayDarkTheme.current
    return remember(nameColor, palette, dark) {
        resolvePeerAccentColors(nameColor, palette, dark)?.let { c ->
            PeerAccent(
                color1 = Color(c.color1),
                color2 = c.color2?.let { Color(it) },
                color3 = c.color3?.let { Color(it) },
            )
        }
    }
}
