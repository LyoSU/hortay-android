package dev.lyo.hortay.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.theme.HortaySpacing
import java.text.NumberFormat

/**
 * Trailing slot of a downloadable choice row: the size (or the progress in per cent) next to ONE
 * icon action — download, cancel ring, delete — so the state reads from the glyph, not a sentence.
 * Every icon is a 48 dp [IconButton] whose label names [itemName]; [busyLabel] is announced for
 * [DownloadUi.Busy].
 */
@Composable
internal fun DownloadTrailing(
    state: DownloadUi,
    size: String,
    itemName: String,
    busyLabel: String,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically) {
        when (state) {
            DownloadUi.Absent -> {
                MetaText(size, muted)
                IconButton(onClick = onDownload) {
                    Symbol(name = "download", contentDescription = stringResource(R.string.dl_cd_download, itemName))
                }
            }
            is DownloadUi.Downloading -> {
                MetaText(percent(state.fraction), muted)
                IconButton(onClick = onCancel) {
                    Box(contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(progress = { state.fraction }, modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
                        Symbol(name = "close", size = 16.dp, contentDescription = stringResource(R.string.dl_cd_cancel, itemName))
                    }
                }
            }
            DownloadUi.Busy -> Box(
                modifier = Modifier.size(48.dp).clearAndSetSemantics { contentDescription = busyLabel },
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp)
            }
            DownloadUi.Waiting -> IconButton(onClick = onCancel) {
                Symbol(name = "close", contentDescription = stringResource(R.string.dl_cd_cancel, itemName))
            }
            DownloadUi.Installed -> {
                val downloaded = stringResource(R.string.dl_cd_downloaded)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(HortaySpacing.xxs),
                    modifier = Modifier.clearAndSetSemantics { contentDescription = "$downloaded, $size" },
                ) {
                    Symbol(name = "check_circle", size = 16.dp, tint = MaterialTheme.colorScheme.primary)
                    MetaText(size, muted)
                }
                IconButton(onClick = onDelete) {
                    Symbol(name = "delete", contentDescription = stringResource(R.string.dl_cd_delete, itemName))
                }
            }
            is DownloadUi.Failed -> if (state.partial) {
                MetaText(percent(state.fraction), muted)
                IconButton(onClick = onDownload) {
                    Symbol(name = "download", contentDescription = stringResource(R.string.dl_cd_resume, itemName))
                }
                IconButton(onClick = onDelete) {
                    Symbol(name = "delete", contentDescription = stringResource(R.string.dl_cd_delete, itemName))
                }
            } else {
                MetaText(size, muted)
                IconButton(onClick = onDownload) {
                    Symbol(name = "refresh", contentDescription = stringResource(R.string.dl_cd_retry, itemName))
                }
            }
        }
    }
}

@Composable
private fun MetaText(text: String, color: Color) {
    Text(text = text, style = MaterialTheme.typography.labelLarge, color = color, maxLines = 1)
}

@Composable
private fun percent(fraction: Float): String {
    val locale = LocalConfiguration.current.locales[0]
    val format = remember(locale) { NumberFormat.getPercentInstance(locale) }
    return format.format(fraction.coerceIn(0f, 1f).toDouble())
}

/**
 * One short line with a 16 dp glyph — a row's state (error, paused, waiting, the model's work).
 * [fullDescription] replaces the visible words for screen readers, so the terse text keeps the
 * whole meaning for TalkBack; [announce] makes it a polite live region (failures only — a line
 * that changes every few posts must not interrupt).
 */
@Composable
internal fun DownloadStatusLine(
    symbol: String,
    text: String,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    fullDescription: String? = null,
    announce: Boolean = false,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(HortaySpacing.xs),
        modifier = Modifier.clearAndSetSemantics {
            contentDescription = fullDescription ?: text
            if (announce) liveRegion = LiveRegionMode.Polite
        },
    ) {
        Symbol(name = symbol, size = 16.dp, tint = tint)
        Text(text = text, style = MaterialTheme.typography.bodyMedium, color = tint)
    }
}

/** "On-device only" as a glyph and two words; [description] is the full privacy sentence for TalkBack. */
@Composable
internal fun OnDeviceBadge(description: String) {
    DownloadStatusLine(
        symbol = "smartphone",
        text = stringResource(R.string.ondevice_badge),
        tint = MaterialTheme.colorScheme.primary,
        fullDescription = description,
    )
}
