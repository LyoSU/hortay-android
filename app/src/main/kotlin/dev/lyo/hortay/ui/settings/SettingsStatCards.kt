@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.settings

import dev.lyo.hortay.ui.components.formatByteSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.data.NetworkUsage
import dev.lyo.hortay.data.StorageUsage
import dev.lyo.hortay.ui.icons.Symbol

@Composable
internal fun TrafficCard(network: NetworkUsage?, onReset: () -> Unit) {
    val res = LocalContext.current.resources
    StatsCard {
        StatHero(
            primary = TwoColumn(
                left = StatHeroValue(
                    symbol = "arrow_downward",
                    label = stringResource(R.string.settings_traffic_downloaded),
                    value = network?.rxBytes?.let { formatByteSize(it, res.getStringArray(R.array.size_units)) } ?: "—",
                ),
                right = StatHeroValue(
                    symbol = "arrow_upward",
                    label = stringResource(R.string.settings_traffic_uploaded),
                    value = network?.txBytes?.let { formatByteSize(it, res.getStringArray(R.array.size_units)) } ?: "—",
                ),
            ),
        )
        Text(
            text = stringResource(R.string.settings_traffic_helper),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        Spacer(Modifier.height(8.dp))
        TextButton(
            onClick = onReset,
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
        ) {
            Symbol(name = "refresh", size = 20.dp)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.settings_traffic_reset), fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
internal fun StorageCard(
    storage: StorageUsage?,
    clearing: Boolean,
    onClearCache: () -> Unit,
) {
    val totalBytes = storage?.totalBytes ?: 0L
    val filesBytes = storage?.totalFilesBytes ?: 0L
    val dbBytes = storage?.databaseSizeBytes ?: 0L
    val modelsBytes = storage?.modelsBytes ?: 0L
    val res = LocalContext.current.resources

    StatsCard {
        Row(verticalAlignment = Alignment.Top) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (storage == null) "—" else formatByteSize(totalBytes, res.getStringArray(R.array.size_units)),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(R.string.settings_storage_used_by),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Symbol(
                name = "storage",
                tint = MaterialTheme.colorScheme.primary,
                size = 28.dp,
            )
        }

        Spacer(Modifier.height(12.dp))
        // Media vs database vs downloaded models. Media is what "Clear cache" frees; the
        // database can't be cleared without a logout and the models are removed in their own
        // settings, but both count in what the app takes, so they show too.
        StorageBar(filesBytes = filesBytes, dbBytes = dbBytes, modelsBytes = modelsBytes)

        Spacer(Modifier.height(10.dp))
        StorageLegend(
            filesBytes = filesBytes,
            dbBytes = dbBytes,
            modelsBytes = modelsBytes,
        )

        Spacer(Modifier.height(12.dp))
        Button(
            onClick = onClearCache,
            shapes = ButtonDefaults.shapes(
                shape = MaterialTheme.shapes.large,
                pressedShape = MaterialTheme.shapes.small,
            ),
            enabled = !clearing && filesBytes > 0L,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
        ) {
            if (clearing) {
                LoadingIndicator(
                    modifier = Modifier.size(20.dp),
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.settings_storage_clearing), fontWeight = FontWeight.SemiBold)
            } else {
                Symbol(name = "delete_sweep", size = 20.dp, tint = MaterialTheme.colorScheme.onPrimary)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.settings_storage_clear), fontWeight = FontWeight.SemiBold)
            }
        }
        Text(
            text = stringResource(R.string.settings_storage_clear_helper),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

@Composable
private fun StatsCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(16.dp),
        content = content,
    )
}

private data class StatHeroValue(val symbol: String, val label: String, val value: String)
private data class TwoColumn(val left: StatHeroValue, val right: StatHeroValue)

@Composable
private fun StatHero(primary: TwoColumn) {
    Row(modifier = Modifier.fillMaxWidth()) {
        StatColumn(primary.left, modifier = Modifier.weight(1f))
        Box(
            modifier = Modifier
                .width(1.dp)
                .height(48.dp)
                .background(MaterialTheme.colorScheme.outlineVariant),
        )
        StatColumn(primary.right, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun StatColumn(value: StatHeroValue, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Symbol(
                name = value.symbol,
                tint = MaterialTheme.colorScheme.primary,
                size = 18.dp,
            )
            Spacer(Modifier.width(4.dp))
            Text(
                value.label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            value.value,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun StorageBar(filesBytes: Long, dbBytes: Long, modelsBytes: Long) {
    val total = (filesBytes + dbBytes + modelsBytes).coerceAtLeast(1L).toFloat()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        StorageSegment(filesBytes / total, MaterialTheme.colorScheme.primary)
        StorageSegment(dbBytes / total, MaterialTheme.colorScheme.tertiary)
        if (modelsBytes > 0L) StorageSegment(modelsBytes / total, MaterialTheme.colorScheme.secondary)
    }
}

@Composable
private fun RowScope.StorageSegment(fraction: Float, color: Color) {
    Box(
        modifier = Modifier
            .fillMaxHeight()
            .weight(fraction.coerceAtLeast(0.001f))
            .background(color),
    )
}

@Composable
private fun StorageLegend(filesBytes: Long, dbBytes: Long, modelsBytes: Long) {
    val res = LocalContext.current.resources
    // Each entry is capped at an equal share of the row (weight without fill), so at large font scale a long
    // label wraps inside its share instead of pushing the other entries off the card. Entries that
    // fit keep their natural width and the SpaceBetween placement.
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        LegendDot(
            color = MaterialTheme.colorScheme.primary,
            label = stringResource(R.string.settings_storage_media),
            value = formatByteSize(filesBytes, res.getStringArray(R.array.size_units)),
            modifier = Modifier.weight(1f, fill = false),
        )
        LegendDot(
            color = MaterialTheme.colorScheme.tertiary,
            label = stringResource(R.string.settings_storage_db),
            value = formatByteSize(dbBytes, res.getStringArray(R.array.size_units)),
            modifier = Modifier.weight(1f, fill = false),
        )
        if (modelsBytes > 0L) {
            LegendDot(
                color = MaterialTheme.colorScheme.secondary,
                label = stringResource(R.string.settings_storage_models),
                value = formatByteSize(modelsBytes, res.getStringArray(R.array.size_units)),
                modifier = Modifier.weight(1f, fill = false),
            )
        }
    }
}

@Composable
private fun LegendDot(color: Color, label: String, value: String, modifier: Modifier = Modifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(color),
        )
        Spacer(Modifier.width(6.dp))
        Column {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

