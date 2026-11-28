package dev.lyo.hortay.ui.update

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.data.update.Changelog
import dev.lyo.hortay.ui.theme.HortaySpacing

/**
 * A changelog as a quiet card: an optional lead sentence, then one row per change with a small
 * accent dot, the way Telegram lays out its update notes. Shared by the update and "What's new"
 * sheets.
 */
@Composable
internal fun ChangelogCard(
    changelog: Changelog,
    title: String?,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val itemStyle = MaterialTheme.typography.bodyLarge
    // The dot sits on the first line's centre at any font scale.
    val dotTop = with(LocalDensity.current) { ((itemStyle.lineHeight.toDp() - DOT_SIZE) / 2).coerceAtLeast(0.dp) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(CARD_SHAPE)
            .background(scheme.surfaceContainerHigh)
            .padding(horizontal = HortaySpacing.lg, vertical = HortaySpacing.lg),
        verticalArrangement = Arrangement.spacedBy(HortaySpacing.md),
    ) {
        title?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = scheme.primary,
            )
        }
        changelog.lead?.let { lead ->
            Text(text = lead, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface)
        }
        changelog.items.forEach { item ->
            Row(horizontalArrangement = Arrangement.spacedBy(HortaySpacing.md)) {
                Box(
                    modifier = Modifier
                        .padding(top = dotTop)
                        .size(DOT_SIZE)
                        .background(scheme.primary, CircleShape),
                )
                Text(
                    text = item,
                    style = itemStyle,
                    color = scheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

private val CARD_SHAPE = RoundedCornerShape(24.dp)

private val DOT_SIZE = 6.dp
