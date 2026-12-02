package dev.lyo.hortay.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.ui.icons.Symbol

/**
 * The ONE scrim behind white text and glyphs laid over photos and videos — duration and "GIF"
 * chips, the album position pill, the "open in Telegram" hint, the play badge. At 0.6 black a
 * 12 sp white label stays above 4.5:1 even over a pure-white photo (0.45 gave ≈ 3.4:1); one
 * value keeps every chip on a tile reading as the same family instead of five greys.
 */
val MediaChipScrim: Color = Color.Black.copy(alpha = 0.6f)

/**
 * The centred 56 dp play badge over a video poster (feed video, link-preview video / GIF).
 * Decorative: the tappable tile around it carries the role and the description.
 */
@Composable
fun MediaPlayBadge(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(56.dp)
            .clip(CircleShape)
            .background(MediaChipScrim),
        contentAlignment = Alignment.Center,
    ) {
        Symbol(name = "play_circle", tint = Color.White, size = 36.dp)
    }
}
