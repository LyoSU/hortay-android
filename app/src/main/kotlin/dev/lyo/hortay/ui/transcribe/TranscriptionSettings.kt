@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.transcribe

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.R
import dev.lyo.hortay.data.transcribe.AsrDownloadError
import dev.lyo.hortay.data.transcribe.AsrPack
import dev.lyo.hortay.data.transcribe.AsrPackState
import dev.lyo.hortay.data.transcribe.AsrPacks
import dev.lyo.hortay.data.transcribe.VoiceTranscription
import dev.lyo.hortay.ui.components.HortayTopBar
import dev.lyo.hortay.ui.components.HortayTopBarSize
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.settings.DownloadStatusLine
import dev.lyo.hortay.ui.settings.DownloadTrailing
import dev.lyo.hortay.ui.settings.DownloadUi
import dev.lyo.hortay.ui.settings.OnDeviceBadge
import dev.lyo.hortay.ui.settings.SectionLabel
import dev.lyo.hortay.ui.settings.SettingsGroup
import dev.lyo.hortay.ui.settings.SettingsIconTile
import dev.lyo.hortay.ui.settings.SettingsRow
import dev.lyo.hortay.ui.settings.settingsGroupedShapes
import dev.lyo.hortay.ui.settings.settingsRowColors
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Entry row for the Settings main page (or Data & storage): opens [TranscriptionSettingsScreen].
 */
@Composable
fun TranscriptionSettingsRow(onClick: () -> Unit, grouped: Boolean = true) {
    SettingsRow(
        symbol = "mic",
        title = stringResource(R.string.transcribe_settings_title),
        subtitle = stringResource(R.string.transcribe_settings_row_subtitle),
        chevron = true,
        grouped = grouped,
        onClick = onClick,
    )
}

/**
 * Settings → Voice transcription: one line and an on-device badge, then speech packs for
 * on-device recognition as a compact choice list (download, progress ring, delete, which one to use), the Wi-Fi-only switch, and Telegram's weekly trial when
 * the account has one. Downloads start only from a tap here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranscriptionSettingsScreen(
    transcription: VoiceTranscription,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
) {
    val models = transcription.models
    val scope = rememberCoroutineScope()
    val states by models.states.collectAsStateWithLifecycle()
    val scanned by models.scanned.collectAsStateWithLifecycle()
    val wifiOnly by models.wifiOnly.collectAsStateWithLifecycle(true)
    // The pack in use (the reader's pick, else the app-language / first installed one), so an
    // installed pack the reader never tapped still shows as chosen.
    val selectedId by models.activePackId.collectAsStateWithLifecycle(null)
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    var confirmDelete by remember { mutableStateOf<AsrPack?>(null) }

    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            HortayTopBar(
                title = { WrappingTitle(stringResource(R.string.transcribe_settings_title)) },
                size = HortayTopBarSize.Large,
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Symbol(
                            name = "arrow_back",
                            contentDescription = stringResource(R.string.action_back),
                            tint = MaterialTheme.colorScheme.onSurface,
                            size = 24.dp,
                        )
                    }
                },
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(
                    start = 16.dp,
                    end = 16.dp,
                    top = padding.calculateTopPadding(),
                    bottom = contentPadding.calculateBottomPadding() + 16.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.transcribe_intro_short),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OnDeviceBadge(description = stringResource(R.string.transcribe_badge_cd))
            }
            if (!transcription.onDeviceSupported) {
                SettingsRow(
                    symbol = "info",
                    title = stringResource(R.string.transcribe_settings_unsupported),
                )
            } else if (scanned) {
                // Waits for the first disk scan (milliseconds, off the main thread) so an
                // installed pack never shows a download button for a frame.
                SectionLabel(stringResource(R.string.transcribe_settings_packs))
                SettingsGroup {
                    for (pack in AsrPacks.ALL) {
                        PackRow(
                            pack = pack,
                            state = states[pack.id] ?: AsrPackState.NotInstalled,
                            selected = pack.id == selectedId,
                            onDownload = { models.download(pack) },
                            onCancel = { models.cancel(pack) },
                            onDelete = { confirmDelete = pack },
                            onSelect = { scope.launch { models.setSelectedPack(pack.id) } },
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                SettingsGroup {
                    WifiOnlyRow(
                        enabled = wifiOnly,
                        onToggle = { next -> scope.launch { models.setWifiOnly(next) } },
                    )
                }
            }
            TelegramTrialSection(transcription)
        }
    }

    confirmDelete?.let { pack ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(stringResource(R.string.transcribe_settings_delete_title, packName(pack))) },
            text = { Text(stringResource(R.string.transcribe_settings_delete_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    scope.launch { models.delete(pack) }
                }) { Text(stringResource(R.string.transcribe_settings_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = null }) {
                    Text(stringResource(R.string.transcribe_settings_cancel))
                }
            },
        )
    }
}

/**
 * One speech pack as a choice row, in the same shape as smart grouping's models: radio (enabled
 * once installed), the languages, the size and ONE icon action ([DownloadTrailing]). A failure
 * or the Wi-Fi wait is a glyph-led two-word line; TalkBack reads the full sentence.
 */
@Composable
private fun PackRow(
    pack: AsrPack,
    state: AsrPackState,
    selected: Boolean,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onSelect: () -> Unit,
) {
    val context = LocalContext.current
    val installed = state is AsrPackState.Installed
    val name = packName(pack)
    // ONE number for the row in every state: the space the pack takes on the phone once
    // installed (unpacked recognizer + VAD). The smaller gzip download is not shown — two sizes
    // on one row read as a contradiction; progress is a per cent, not bytes.
    val size = Formatter.formatShortFileSize(context, if (state is AsrPackState.Installed) state.diskBytes else pack.diskBytes)
    val primaryAction: () -> Unit = when (state) {
        AsrPackState.NotInstalled, is AsrPackState.Failed -> onDownload
        AsrPackState.WaitingForWifi, is AsrPackState.Downloading -> onCancel
        AsrPackState.Installing -> ({})
        is AsrPackState.Installed -> onSelect
    }
    val ui = when (state) {
        AsrPackState.NotInstalled -> DownloadUi.Absent
        AsrPackState.WaitingForWifi -> DownloadUi.Waiting
        is AsrPackState.Downloading -> DownloadUi.Downloading(state.progress)
        AsrPackState.Installing -> DownloadUi.Busy
        is AsrPackState.Installed -> DownloadUi.Installed
        is AsrPackState.Failed -> DownloadUi.Failed(partial = false)
    }
    SegmentedListItem(
        onClick = primaryAction,
        shapes = settingsGroupedShapes(),
        colors = settingsRowColors(),
        modifier = if (installed) {
            Modifier.semantics {
                role = Role.RadioButton
                this.selected = selected
            }
        } else {
            Modifier
        },
        leadingContent = { RadioButton(selected = selected, onClick = null, enabled = installed) },
        supportingContent = when (state) {
            AsrPackState.WaitingForWifi -> {
                {
                    DownloadStatusLine(symbol = "wifi_off", text = stringResource(R.string.transcribe_settings_waiting_wifi))
                }
            }
            is AsrPackState.Failed -> {
                {
                    val (symbol, short, full) = when (state.error) {
                        AsrDownloadError.Network ->
                            Triple("cloud_off", R.string.dl_err_network, R.string.transcribe_settings_failed_network)
                        AsrDownloadError.Integrity ->
                            Triple("error", R.string.dl_err_integrity, R.string.transcribe_settings_failed_integrity)
                        AsrDownloadError.Storage ->
                            Triple("storage", R.string.dl_err_storage, R.string.transcribe_settings_failed_storage)
                    }
                    DownloadStatusLine(
                        symbol = symbol,
                        text = stringResource(short),
                        tint = if (state.error == AsrDownloadError.Network) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                        fullDescription = stringResource(full),
                        announce = true,
                    )
                }
            }
            else -> null
        },
        trailingContent = {
            DownloadTrailing(
                state = ui,
                size = size,
                itemName = name,
                busyLabel = stringResource(R.string.transcribe_settings_installing),
                onDownload = onDownload,
                onCancel = onCancel,
                onDelete = onDelete,
            )
        },
        content = {
            Text(
                text = name,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
        },
    )
}

/**
 * Long titles ("Розшифровка голосових", Arabic) ellipsized in the one-line large bar at big font
 * scales: up to two lines, then the text steps down instead of losing its end.
 */
@Composable
private fun WrappingTitle(text: String) {
    val maxSize = LocalTextStyle.current.fontSize
    Text(
        text = text,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        autoSize = if (maxSize.isSp) {
            TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = maxSize, stepSize = 1.sp)
        } else {
            null
        },
    )
}

@Composable
private fun WifiOnlyRow(enabled: Boolean, onToggle: (Boolean) -> Unit) {
    SegmentedListItem(
        onClick = { onToggle(!enabled) },
        shapes = settingsGroupedShapes(),
        colors = settingsRowColors(),
        leadingContent = { SettingsIconTile(symbol = "wifi", active = enabled) },
        trailingContent = { Switch(checked = enabled, onCheckedChange = onToggle) },
        content = {
            Text(
                text = stringResource(R.string.transcribe_settings_wifi_only),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
        },
    )
}

@Composable
private fun TelegramTrialSection(transcription: VoiceTranscription) {
    val trialFlow = transcription.trial ?: return
    val trial by trialFlow.collectAsState()
    val t = trial ?: return
    Spacer(Modifier.height(4.dp))
    SectionLabel(stringResource(R.string.transcribe_settings_telegram))
    val subtitle = if (t.weeklyCount > 0) {
        val left = pluralStringResource(R.plurals.transcribe_trial_left, t.leftCount, t.leftCount)
        if (t.nextResetDate > 0 && t.leftCount < t.weeklyCount) {
            val date = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(t.nextResetDate * 1000L))
            stringResource(R.string.transcribe_settings_trial_reset, left, date)
        } else {
            left
        }
    } else {
        stringResource(R.string.transcribe_premium_required)
    }
    SettingsRow(
        symbol = "translate",
        title = stringResource(R.string.transcribe_source_telegram),
        subtitle = subtitle,
    )
}

/** "English, Русский, Українська" — each language in its own name (no flags, see memory rules). */
@Composable
private fun packName(pack: AsrPack): String = remember(pack.id) {
    pack.languages.joinToString(", ") { code ->
        val locale = Locale.forLanguageTag(code)
        locale.getDisplayLanguage(locale).replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
    }
}
