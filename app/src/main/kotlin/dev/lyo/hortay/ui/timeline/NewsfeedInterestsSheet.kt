package dev.lyo.hortay.ui.timeline

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.data.newsfeed.NewsfeedInterests
import dev.lyo.hortay.data.newsfeed.NewsfeedRepository
import dev.lyo.hortay.ui.components.rememberExpandedSheetState
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the topics sheet shows while it reads the server's list. */
@Immutable
private sealed interface InterestsLoad {
    data object Loading : InterestsLoad
    data object Failed : InterestsLoad
    data class Ready(val interests: NewsfeedInterests) : InterestsLoad
}

/**
 * Topics for "For you" (`getNewsfeedInterestCategories` / `setNewsfeedInterestCategories`,
 * both through [NewsfeedRepository]). Reads the offered topics and the reader's picks once per
 * opening, lets the reader toggle any number of them, and saves on Done — the repository then
 * reloads "For you" with a fresh ranking. A failed save keeps the sheet open with the picks
 * intact and says so in place; [onSaved] gets the saved ids, so a caller showing a count can
 * update it without asking the server again.
 *
 * Topics show their plain emoji; a custom-emoji id the server attaches is left out (the
 * plain emoji is always set alongside it).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun NewsfeedInterestsSheet(
    repository: NewsfeedRepository,
    onDismiss: () -> Unit,
    onSaved: (Set<Int>) -> Unit = {},
) {
    val sheetState = rememberExpandedSheetState()
    val scope = rememberCoroutineScope()
    var load by remember { mutableStateOf<InterestsLoad>(InterestsLoad.Loading) }
    var attempt by remember { mutableIntStateOf(0) }
    var picked by remember { mutableStateOf<PersistentSet<Int>>(persistentSetOf()) }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    LaunchedEffect(repository, attempt) {
        load = InterestsLoad.Loading
        val result = repository.interestCategories()
        load = if (result == null) {
            InterestsLoad.Failed
        } else {
            picked = result.selected.toPersistentSet()
            InterestsLoad.Ready(result)
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
        ) {
            Text(
                text = stringResource(R.string.newsfeed_topics_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.newsfeed_topics_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            when (val state = load) {
                InterestsLoad.Loading -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    LoadingIndicator()
                }
                InterestsLoad.Failed -> Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(R.string.error_generic),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(8.dp))
                    TextButton(
                        onClick = { attempt++ },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.newsfeed_retry))
                    }
                }
                is InterestsLoad.Ready -> {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        state.interests.categories.forEach { topic ->
                            val selected = topic.id in picked
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    saveFailed = false
                                    picked = if (selected) picked.removing(topic.id) else picked.adding(topic.id)
                                },
                                label = {
                                    Text(
                                        text = if (topic.emoji.isBlank()) topic.title else "${topic.emoji}  ${topic.title}",
                                    )
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                        }
                    }
                    if (saveFailed) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.newsfeed_topics_error),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(20.dp))
                    Button(
                        onClick = {
                            if (saving) return@Button
                            saving = true
                            saveFailed = false
                            val ids: Set<Int> = picked
                            scope.launch {
                                // The write must finish even when the sheet closes under it.
                                val ok = withContext(NonCancellable) { repository.setInterestCategories(ids) }
                                saving = false
                                if (ok) {
                                    onSaved(ids)
                                    sheetState.hide()
                                    onDismiss()
                                } else {
                                    saveFailed = true
                                }
                            }
                        },
                        enabled = !saving,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.newsfeed_topics_done))
                    }
                }
            }
        }
    }
}
