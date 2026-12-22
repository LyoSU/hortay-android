package dev.lyo.hortay.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.AppGraph
import dev.lyo.hortay.R
import dev.lyo.hortay.data.FeedStartTab
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.launch

/**
 * Settings → Feed → "Open on launch" (signed-in only): which feed tab a fresh launch lands on.
 * Offers All, the folders the feed's tab strip can show, and Archive. Hidden while there is
 * nothing to choose from. The change applies from the next launch; the open feed stays put.
 */
@Composable
internal fun FeedStartTabRow(graph: AppGraph) {
    val stored by graph.feedStartTabState.collectAsStateWithLifecycle()
    val folders by graph.chatFoldersRepository.folders.collectAsStateWithLifecycle()
    val rules by graph.chatFoldersRepository.fullFolders.collectAsStateWithLifecycle()
    val membership by graph.chatFoldersRepository.folderChatIds.collectAsStateWithLifecycle()
    val posts by graph.postsRepository.posts.collectAsStateWithLifecycle()
    val archived by graph.postsRepository.archivedChatIds.collectAsStateWithLifecycle()
    val archiveInAll by graph.archiveInAllFeedState.collectAsStateWithLifecycle()
    val allLabel = stringResource(R.string.folder_all)
    val archiveLabel = stringResource(R.string.folder_archive)
    val options = remember(
        stored, folders, rules, membership, posts, archived, archiveInAll, allLabel, archiveLabel,
    ) {
        val channelIds = posts.mapTo(HashSet()) { it.chatId }
        startTabOptions(
            folders = folders.map { it.id to it.name?.text?.text.orEmpty() },
            stored = stored,
            isShown = { id ->
                val rule = rules[id]
                val ids = membership[id]
                rule != null && ids != null &&
                    !graph.chatFoldersRepository.isEquivalentToAll(rule, archiveInAll) &&
                    ids.any { it in channelIds }
            },
            hasArchive = archived.isNotEmpty(),
            allLabel = allLabel,
            archiveLabel = archiveLabel,
        )
    }
    if (options.size < 2) return
    // A folder deleted in Telegram has no option left: the feed opens on All then.
    val selected = options.firstOrNull { it.value == stored } ?: options.first()
    var dialogOpen by remember { mutableStateOf(false) }
    SettingsRow(
        symbol = "home",
        title = stringResource(R.string.settings_start_tab_title),
        subtitle = selected.label,
        chevron = true,
        grouped = true,
        onClick = { dialogOpen = true },
    )
    if (dialogOpen) {
        StartTabDialog(
            options = options,
            selected = selected.value,
            onDismiss = { dialogOpen = false },
            onSelect = { tab ->
                dialogOpen = false
                // The account's scope: a folder id must not be written after its logout wipe.
                if (tab != stored) graph.session.scope.launch { graph.settingsStore.setFeedStartTab(tab) }
            },
        )
    }
}

/** The stored folder stays listed while it exists, even with none of its channels in the feed yet. */
internal fun startTabOptions(
    folders: List<Pair<Int, String>>,
    stored: FeedStartTab,
    isShown: (Int) -> Boolean,
    hasArchive: Boolean,
    allLabel: String,
    archiveLabel: String,
): ImmutableList<SettingsChoice<FeedStartTab>> = buildList {
    add(SettingsChoice<FeedStartTab>(FeedStartTab.All, allLabel))
    folders.forEach { (id, title) ->
        val tab = FeedStartTab.Folder(id)
        if (tab == stored || isShown(id)) add(SettingsChoice<FeedStartTab>(tab, title))
    }
    if (hasArchive || stored == FeedStartTab.Archive) {
        add(SettingsChoice<FeedStartTab>(FeedStartTab.Archive, archiveLabel))
    }
}.toImmutableList()

@Composable
private fun StartTabDialog(
    options: ImmutableList<SettingsChoice<FeedStartTab>>,
    selected: FeedStartTab,
    onDismiss: () -> Unit,
    onSelect: (FeedStartTab) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_logout_cancel)) }
        },
        title = { Text(stringResource(R.string.settings_start_tab_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                options.forEach { option ->
                    SettingsRadioOption(
                        label = option.label,
                        selected = option.value == selected,
                        onClick = { onSelect(option.value) },
                    )
                }
            }
        },
    )
}
