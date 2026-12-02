@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.web

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.R
import dev.lyo.hortay.data.web.MigrationCoordinator
import dev.lyo.hortay.ui.components.rememberExpandedSheetState
import dev.lyo.hortay.ui.icons.Symbol
import kotlinx.coroutines.launch

/**
 * One-time bottom sheet shown after the user signs in if they had any
 * anonymous-mode subscriptions. Each guest-mode channel surfaces with a
 * checkbox; the user picks any subset (or none) and we drive the migration
 * via [coordinator]. The explicit skip button still counts as "shown" — we
 * don't reopen the sheet on subsequent sign-ins. Closing it without an answer
 * (swipe, scrim tap, Back) only hides it until the next launch.
 *
 * The sheet stays mounted while the migration is in flight: a progress
 * indicator on the confirm button shows N/M as channels join one at a time.
 * The sheet auto-dismisses when the coordinator's pending-proposal flips
 * back to null (i.e. on confirm completion or skip).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MigrationProposalSheet(
    coordinator: MigrationCoordinator,
    candidates: List<String>,
    onDismiss: () -> Unit,
) {
    if (candidates.isEmpty()) return
    val scope = rememberCoroutineScope()
    val sheetState = rememberExpandedSheetState()
    val progress by coordinator.progress.collectAsStateWithLifecycle()

    // Default selection: everything checked. Most users who built a guest-mode
    // list have already curated it, so the cheap default is "yes, migrate all"
    // — they uncheck what they don't want rather than building from zero.
    val selected = remember(candidates) {
        mutableStateOf(candidates.toSet())
    }
    // Plain `remember`, NOT `rememberSaveable`: the confirm run lives in this
    // composition's [scope], so an Activity recreation cancels it. A saved `true`
    // would come back with no job behind it and lock every control for good. Reset
    // in `finally` so a cancelled or failed run can never leave it stuck either.
    var inFlight by remember { mutableStateOf(false) }

    val titles by coordinator.titles.collectAsStateWithLifecycle()

    // Only the explicit skip button is a final "no" — persisted through
    // [MigrationCoordinator.dismiss]. A swipe-down, scrim tap or Back is easily a stray
    // gesture, so it goes through [MigrationCoordinator.dismissForSession], which offers
    // the proposal again on the next launch. Both clear `pendingProposal` so the host
    // stops composing this sheet: hiding the sheet alone used to leave the proposal
    // pending and an invisible modal window mounted over the app.
    fun skip() {
        scope.launch {
            coordinator.dismiss()
            onDismiss()
        }
    }

    fun closeForNow() {
        coordinator.dismissForSession()
        onDismiss()
    }

    ModalBottomSheet(
        onDismissRequest = {
            // Block dismiss while migration is running — losing the sheet
            // mid-run hides progress feedback and could orphan the user. The
            // gestures / Back / outside-tap are already disabled below while in
            // flight; if a dismiss still slips through, bring the sheet back
            // rather than leaving a hidden sheet mounted.
            if (!inFlight) closeForNow() else scope.launch { sheetState.show() }
        },
        sheetState = sheetState,
        sheetGesturesEnabled = !inFlight,
        // Both flags track !inFlight: no Back or outside-tap dismiss mid-run.
        properties = ModalBottomSheetProperties(!inFlight, !inFlight),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.migration_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = pluralStringResource(
                    R.plurals.migration_subtitle,
                    candidates.size,
                    candidates.size,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // Trade-off disclaimer. The previous subtitle implied a one-way
            // "import bookmarks" flow. In reality this issues real
            // SearchPublicChat + JoinChat calls, so the user shows up in
            // the channel admin's member list. Surface that explicitly so the
            // confirmation is informed, not surprised-by-default.
            Text(
                text = stringResource(R.string.migration_subtitle_disclaimer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val allSelected = selected.value.size == candidates.size
                TextButton(
                    onClick = {
                        selected.value = if (allSelected) emptySet() else candidates.toSet()
                    },
                    enabled = !inFlight,
                ) {
                    Text(
                        text = stringResource(
                            if (allSelected) R.string.migration_deselect_all
                            else R.string.migration_select_all,
                        ),
                    )
                }
            }
            HorizontalDivider()
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                items(items = candidates, key = { it }) { username ->
                    val checked = username in selected.value
                    // Whole-row toggleable for Talkback users — the entire row
                    // announces as one Checkbox-role target rather than forcing
                    // them to land on the 24dp box. Material guidance for list
                    // rows with leading checkboxes; passing onCheckedChange=null
                    // to the Checkbox itself delegates click handling to the row.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(
                                value = checked,
                                enabled = !inFlight,
                                role = Role.Checkbox,
                                onValueChange = { isChecked ->
                                    selected.value = if (isChecked) selected.value + username
                                    else selected.value - username
                                },
                            )
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Checkbox(
                            checked = checked,
                            enabled = !inFlight,
                            onCheckedChange = null,
                        )
                        Symbol(
                            name = "campaign",
                            contentDescription = null,
                            size = 20.dp,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val title = titles[username]
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = title ?: "@$username",
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (title != null) {
                                Text(
                                    text = "@$username",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
            if (inFlight && progress != null) {
                val p = progress!!
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    // Wavy progress reads as "live, not stuck" — important here because
                    // the throttle is 1 channel/second, so on a 50-channel migration the
                    // bar can sit visually static for ~1s between ticks. The sine
                    // amplitude keeps it feeling animated even between integer ticks.
                    LinearWavyProgressIndicator(
                        progress = {
                            if (p.total == 0) 0f
                            else p.processed.toFloat() / p.total.toFloat()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = stringResource(
                            R.string.migration_progress_label,
                            p.processed,
                            p.total,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            // Stacked buttons rather than a Row: the UA copy "Більше не показувати"
            // (and the EN "Don't show again") is wide enough that paired with
            // "Підписатися (N)" it can't fit two-up on a 360dp sheet, and the
            // primary button collapses its text to two lines under pressure.
            // Material 3 guidance for narrow surfaces is exactly this stack —
            // primary action on top, dismiss below — and using fillMaxWidth on
            // both sides keeps the touch targets honest at any locale length.
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        inFlight = true
                        scope.launch {
                            try {
                                coordinator.confirm(selected.value.toList())
                            } finally {
                                inFlight = false
                            }
                            onDismiss()
                        }
                    },
                    shapes = ButtonDefaults.shapes(),
                    enabled = !inFlight && selected.value.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(
                            R.string.migration_confirm,
                            selected.value.size,
                        ),
                        maxLines = 1,
                    )
                }
                OutlinedButton(
                    onClick = { skip() },
                    shapes = ButtonDefaults.shapes(),
                    enabled = !inFlight,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = stringResource(R.string.migration_skip),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
