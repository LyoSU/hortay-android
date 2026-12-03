package dev.lyo.hortay.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import dev.lyo.hortay.data.PeerNameColor
import dev.lyo.hortay.data.PeerNamePalette
import dev.lyo.hortay.data.resolvePeerNameColorArgb

/**
 * Telegram's server accent palette for name colours, provided by
 * [dev.lyo.hortay.MainActivity]: around the authenticated UI from `AppGraph.peerNamePalette`,
 * around guest mode as [PeerNamePalette.Empty] (no TDLib session, so built-in colours only —
 * a server id ≥ 7 falls back to `id % 7`). Null on the auth screen and in previews — names
 * then keep their uncoloured style. Letter avatars read it too (server id → built-in id).
 */
val LocalPeerNamePalette = staticCompositionLocalOf<PeerNamePalette?> { null }

/**
 * The colour Telegram paints [nameColor]'s name with in the current app theme (the app's own
 * dark / light decision, [LocalHortayDarkTheme], not the system's), or [Color.Unspecified]
 * when there is nothing to colour: no [nameColor], or no palette in this mode.
 */
@Composable
fun rememberPeerNameColor(nameColor: PeerNameColor?): Color {
    val palette = LocalPeerNamePalette.current
    val dark = LocalHortayDarkTheme.current
    return remember(nameColor, palette, dark) {
        if (nameColor == null || palette == null) {
            Color.Unspecified
        } else {
            Color(resolvePeerNameColorArgb(nameColor, palette, dark))
        }
    }
}
