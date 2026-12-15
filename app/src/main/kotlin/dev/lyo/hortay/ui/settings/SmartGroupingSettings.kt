@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.settings

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.R
import dev.lyo.hortay.data.embed.EmbedderHolder
import dev.lyo.hortay.data.embed.EmbeddingModel
import dev.lyo.hortay.data.embed.EmbeddingModelStore
import dev.lyo.hortay.data.embed.EmbeddingModels
import dev.lyo.hortay.data.embed.ModelDownloadError
import dev.lyo.hortay.data.embed.ModelFileState
import dev.lyo.hortay.data.embed.SmartWorkState
import dev.lyo.hortay.embed.embedEngineSupported
import dev.lyo.hortay.ui.stories.SEPARATOR
import dev.lyo.hortay.ui.stories.storyClock
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.theme.HortaySpacing
import kotlinx.coroutines.launch

/**
 * Settings → "Smart grouping (on-device model)": one line on what the optional model does, and
 * the curated models as a compact choice list (size, terms link, one icon action: download /
 * cancel ring / delete — see [DownloadTrailing]). State is told by glyphs; the long sentences
 * live on as TalkBack labels. Picking a model selects it; nothing downloads until the reader
 * taps Download ([EmbeddingModelStore] contract: huggingface.co is contacted only then), on
 * any network — the size next to the button is what the reader weighs mobile data against. Not shown at all on devices without the native engine (32-bit ABIs), decided without
 * loading the library on the main thread ([embedEngineSupported]).
 */
@Composable
internal fun SmartGroupingSettings(
    store: EmbeddingModelStore,
    holder: EmbedderHolder,
    coverageOn: Boolean = true,
) {
    if (!embedEngineSupported()) return
    val work by holder.workStatus.state.collectAsStateWithLifecycle()
    val finished by holder.workStatus.lastFinished.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val states by store.states.collectAsStateWithLifecycle()
    val selected by store.selectedModel.collectAsStateWithLifecycle(initialValue = EmbeddingModels.default)
    var confirmDelete by remember { mutableStateOf<EmbeddingModel?>(null) }

    Spacer(Modifier.height(HortaySpacing.xs))
    SectionLabel(stringResource(R.string.smart_section_title))
    SettingsGroup {
        IntroRow()
        // A retired model shows only while its file is installed or it is the pick, so its
        // reader can keep using or delete it; it is never offered as a new download.
        val shown = EmbeddingModels.all + EmbeddingModels.legacy.filter {
            states[it.id] == ModelFileState.Installed || selected.id == it.id
        }
        for (model in shown) {
            ModelRow(
                model = model,
                state = states[model.id] ?: ModelFileState.NotDownloaded,
                selected = selected.id == model.id,
                work = work.forModel(model.id, finished),
                coverageOn = coverageOn,
                onSelect = { scope.launch { store.select(model) } },
                onDownload = {
                    scope.launch {
                        holder.forgetFailure()
                        store.selectIfNoneInstalled(model)
                    }
                    store.download(model)
                },
                onCancel = { store.cancel(model) },
                onDelete = { confirmDelete = model },
            )
        }
    }

    confirmDelete?.let { model ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    scope.launch { holder.delete(model) }
                }) {
                    Text(stringResource(R.string.smart_action_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
            title = { Text(stringResource(R.string.smart_delete_confirm_title, model.displayName)) },
            text = { Text(stringResource(R.string.smart_delete_confirm_body)) },
        )
    }
}

/** What the feature does, in one line. */
@Composable
private fun IntroRow() {
    SegmentedListItem(
        onClick = {},
        shapes = settingsGroupedShapes(),
        colors = settingsRowColors(),
        leadingContent = { SettingsIconTile(symbol = "lightbulb") },
        supportingContent = {
            Text(
                text = stringResource(R.string.smart_intro_short),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        content = {
            Text(
                text = stringResource(R.string.smart_intro_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
        },
    )
}

/**
 * One model as a plain choice: "More accurate" / "Faster", the technical name only inside the
 * name and size on one quiet line that opens its terms, and ONE icon action at the end (download, cancel ring, delete). Being in
 * use is the radio itself. Under the selected, installed model: one line on what it is doing.
 */
@Composable
private fun ModelRow(
    model: EmbeddingModel,
    state: ModelFileState,
    selected: Boolean,
    work: SmartWorkState,
    coverageOn: Boolean,
    onSelect: () -> Unit,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val size = Formatter.formatShortFileSize(context, model.sizeBytes)
    val choice = stringResource(
        when (model) {
            EmbeddingModels.MultilingualE5Small -> R.string.smart_choice_fast
            EmbeddingModels.BgeM3 -> R.string.smart_choice_languages
            in EmbeddingModels.legacy -> R.string.smart_choice_previous
            else -> R.string.smart_choice_accurate
        },
    )
    SegmentedListItem(
        onClick = onSelect,
        shapes = settingsGroupedShapes(),
        colors = settingsRowColors(),
        modifier = Modifier.semantics {
            role = Role.RadioButton
            this.selected = selected
        },
        leadingContent = {
            // The row's click selects and carries the radio semantics; the radio is the marker.
            RadioButton(selected = selected, onClick = null)
        },
        trailingContent = {
            DownloadTrailing(
                state = state.toDownloadUi(model.sizeBytes),
                size = size,
                itemName = model.displayName,
                busyLabel = stringResource(R.string.smart_state_verifying),
                onDownload = onDownload,
                onCancel = onCancel,
                onDelete = onDelete,
                showSize = false,
            )
        },
        supportingContent = {
            Column {
                // Name and size on one quiet line; a tap opens the model's terms (the arrow says so).
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(HortaySpacing.xxs),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Button, onClickLabel = stringResource(R.string.smart_cd_license)) {
                            uriHandler.openUri(model.license.url)
                        },
                ) {
                    // The name gives way first; the size always stays readable.
                    Text(
                        text = model.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(HortaySpacing.xxs))
                    Text(
                        text = size,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )
                    Symbol(name = "open_in_new", size = 14.dp, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                FileStatusLine(state = state, total = model.sizeBytes)
                if (selected && state == ModelFileState.Installed) {
                    WorkStatusLine(work = work, modelId = model.id, coverageOn = coverageOn)
                }
            }
        },
        content = {
            Text(
                text = choice,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

private fun ModelFileState.toDownloadUi(total: Long): DownloadUi = when (this) {
    ModelFileState.NotDownloaded -> DownloadUi.Absent
    is ModelFileState.Downloading -> DownloadUi.Downloading(fraction)
    ModelFileState.Verifying -> DownloadUi.Busy
    ModelFileState.Installed -> DownloadUi.Installed
    is ModelFileState.Failed -> DownloadUi.Failed(
        partial = downloadedBytes > 0,
        fraction = if (total > 0) downloadedBytes.toFloat() / total else 0f,
    )
}

/** A failed or paused download, in two words and a glyph; TalkBack gets the full sentence. */
@Composable
private fun FileStatusLine(state: ModelFileState, total: Long) {
    if (state !is ModelFileState.Failed) return
    val context = LocalContext.current
    val error = MaterialTheme.colorScheme.error
    when (state.reason) {
        ModelDownloadError.Network -> if (state.downloadedBytes > 0) {
            DownloadStatusLine(
                symbol = "pause",
                text = stringResource(R.string.dl_paused),
                fullDescription = stringResource(
                    R.string.smart_state_paused,
                    Formatter.formatShortFileSize(context, state.downloadedBytes),
                    Formatter.formatShortFileSize(context, total),
                ),
                announce = true,
            )
        } else {
            DownloadStatusLine(
                symbol = "cloud_off",
                text = stringResource(R.string.dl_err_network),
                fullDescription = stringResource(R.string.smart_error_network),
                announce = true,
            )
        }
        ModelDownloadError.Storage -> DownloadStatusLine(
            symbol = "storage",
            text = stringResource(R.string.dl_err_storage),
            tint = error,
            fullDescription = stringResource(R.string.smart_error_storage),
            announce = true,
        )
        ModelDownloadError.Integrity -> DownloadStatusLine(
            symbol = "error",
            text = stringResource(R.string.dl_err_integrity),
            tint = error,
            fullDescription = stringResource(R.string.smart_error_integrity),
            announce = true,
        )
    }
}

/**
 * [this] as seen from [modelId]'s row: work of another model (the one just switched away
 * from) shows as this model's own last finished pass, or as not started yet.
 */
private fun SmartWorkState.forModel(modelId: String, finished: Map<String?, SmartWorkState.Idle>): SmartWorkState {
    val owner = when (this) {
        is SmartWorkState.Working -> this.modelId
        is SmartWorkState.Idle -> this.modelId
        else -> return this
    }
    return if (owner == null || owner == modelId) this else finished[modelId] ?: SmartWorkState.NotStarted
}

/**
 * What the in-use model is doing, as one glyph-led line: a thin bar with "120 / 240" while it
 * works, "✓ Done, 18:22 · 12 posts also in other channels" when done, a short note when it
 * waits, is switched off or would not start. The count is the posts the last pass found told
 * by other channels too ([SmartWorkState.Idle.matchedPosts]); the running total of posts the
 * model read means nothing to a reader and isn't shown. The visible words are terse; the
 * TalkBack label is the full sentence. Only the failure is announced — the progress changes
 * every few posts.
 */
@Composable
private fun WorkStatusLine(work: SmartWorkState, modelId: String, coverageOn: Boolean) {
    val failed = work is SmartWorkState.Failed && work.modelId == modelId
    when {
        failed -> DownloadStatusLine(
            symbol = "error",
            text = stringResource(R.string.smart_work_failed),
            tint = MaterialTheme.colorScheme.error,
            fullDescription = stringResource(R.string.smart_status_failed),
            announce = true,
        )
        !coverageOn -> DownloadStatusLine(
            symbol = "visibility_off",
            text = stringResource(R.string.smart_work_coverage_off),
            fullDescription = stringResource(R.string.smart_status_coverage_off),
        )
        work is SmartWorkState.Working -> {
            val description = if (work.total > 0) {
                stringResource(R.string.smart_status_working_progress, work.done, work.total)
            } else {
                stringResource(R.string.smart_status_working)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(HortaySpacing.sm),
                modifier = Modifier
                    .heightIn(min = 24.dp)
                    .clearAndSetSemantics { contentDescription = description },
            ) {
                if (work.total > 0) {
                    val fraction = work.done.toFloat() / work.total
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.weight(1f))
                    Text(
                        text = stringResource(R.string.smart_work_progress, work.done, work.total),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.weight(1f))
                }
            }
        }
        work is SmartWorkState.Idle -> {
            val done = stringResource(R.string.smart_status_done_at, storyClock(work.finishedAtMs))
            val visible = buildList {
                add(done)
                if (work.matchedPosts > 0) {
                    add(pluralStringResource(R.plurals.smart_work_matches, work.matchedPosts, work.matchedPosts))
                }
            }.joinToString(SEPARATOR)
            val full = buildList {
                add(done)
                add(
                    if (work.matchedPosts > 0) {
                        pluralStringResource(R.plurals.smart_status_matches, work.matchedPosts, work.matchedPosts)
                    } else {
                        stringResource(R.string.smart_status_no_matches)
                    },
                )
            }.joinToString(SEPARATOR)
            DownloadStatusLine(symbol = "check_circle", text = visible, fullDescription = full)
        }
        else -> DownloadStatusLine(
            symbol = "hourglass_empty",
            text = stringResource(R.string.smart_work_waiting),
            fullDescription = stringResource(R.string.smart_status_not_started),
        )
    }
}
