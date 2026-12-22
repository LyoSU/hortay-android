@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.settings

import android.text.format.DateUtils
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.data.update.UpdateState
import dev.lyo.hortay.data.update.WhatsNew
import dev.lyo.hortay.ui.update.LocalUpdateUi
import java.util.Locale
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.BuildConfig
import dev.lyo.hortay.R
import dev.lyo.hortay.ui.components.HortayTopBar
import dev.lyo.hortay.ui.components.HortayTopBarSize
import dev.lyo.hortay.ui.icons.Symbol

/** About sub-screen: author attribution + source link, licences, version. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AboutScreen(
    contentPadding: PaddingValues,
    onOpenLicenses: () -> Unit,
    onBack: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())

    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            HortayTopBar(
                title = stringResource(R.string.settings_section_about),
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
            SectionLabel(stringResource(R.string.settings_section_author))
            Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                SettingsRow(
                    symbol = "campaign",
                    title = stringResource(R.string.settings_author_channel_title),
                    subtitle = "@$AUTHOR_CHANNEL_HANDLE",
                    chevron = true, index = 0, count = 4,
                    onClick = { uriHandler.openUri("https://t.me/$AUTHOR_CHANNEL_HANDLE") },
                )
                SettingsRow(
                    symbol = "person",
                    title = stringResource(R.string.settings_author_developer_title),
                    subtitle = "@$AUTHOR_DEVELOPER_HANDLE",
                    chevron = true, index = 1, count = 4,
                    onClick = { uriHandler.openUri("https://t.me/$AUTHOR_DEVELOPER_HANDLE") },
                )
                SettingsRow(
                    symbol = "code",
                    title = stringResource(R.string.settings_author_source_title),
                    subtitle = AUTHOR_SOURCE_LABEL,
                    chevron = true, index = 2, count = 4,
                    onClick = { uriHandler.openUri(AUTHOR_SOURCE_URL) },
                )
                SettingsRow(
                    symbol = "description",
                    title = stringResource(R.string.about_licenses),
                    chevron = true, index = 3, count = 4,
                    onClick = onOpenLicenses,
                )
            }
            Spacer(Modifier.height(8.dp))
            SectionLabel(stringResource(R.string.about_section_updates))
            // App language moved to the settings root's Appearance section; the version stays here.
            AboutUpdateRows()
        }
    }
}

// ---- Author attribution ------------------------------------------------------

private const val AUTHOR_CHANNEL_HANDLE = "lyblog"
private const val AUTHOR_DEVELOPER_HANDLE = "lydev"
internal const val AUTHOR_SOURCE_URL = "https://github.com/LyoSU/hortay-android"
private const val AUTHOR_SOURCE_LABEL = "github.com/LyoSU/hortay-android"

/**
 * Version, "What's new" and — in builds that update themselves — "Check for updates" with the
 * automatic-check switch. Store builds say where their updates come from instead.
 */
@Composable
private fun AboutUpdateRows() {
    val ui = LocalUpdateUi.current
    val config = LocalConfiguration.current
    val notes by produceState<WhatsNew.Notes?>(initialValue = null, ui, config) {
        val locales = (0 until config.locales.size()).map { config.locales[it] } + Locale.getDefault()
        value = ui?.whatsNew?.load(locales)
    }
    val selfUpdate = ui?.updater?.enabled == true
    val count = 1 + (if (notes != null) 1 else 0) + (if (selfUpdate) 2 else 1)
    var index = 0
    Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        val channel = distributionLabel(BuildConfig.DISTRIBUTION)
        SettingsRow(
            symbol = "info",
            title = stringResource(R.string.settings_version),
            subtitle = listOfNotNull(
                BuildConfig.VERSION_NAME,
                stringResource(R.string.about_build, BuildConfig.VERSION_CODE),
                channel,
            ).joinToString(stringResource(R.string.meta_separator)),
            index = index++, count = count,
        )
        notes?.let { shown ->
            SettingsRow(
                symbol = "lightbulb",
                title = stringResource(R.string.about_whats_new_title),
                subtitle = stringResource(R.string.about_whats_new_subtitle, BuildConfig.VERSION_NAME.substringBefore('-')),
                chevron = true, index = index++, count = count,
                onClick = { ui?.whatsNewShown = shown },
            )
        }
        if (ui != null && selfUpdate) {
            val state by ui.updater.state.collectAsStateWithLifecycle()
            val snapshot by ui.store.snapshot.collectAsStateWithLifecycle(initialValue = null)
            val release = state.release
            val subtitle = when {
                state is UpdateState.Checking -> stringResource(R.string.about_check_checking)
                release != null && state !is UpdateState.UpToDate ->
                    stringResource(R.string.about_check_available, release.versionName)
                state is UpdateState.Failed -> stringResource(R.string.about_check_failed)
                else -> {
                    val checked = (state as? UpdateState.UpToDate)?.checkedAtMs ?: snapshot?.lastCheckMs
                    checked?.let {
                        stringResource(
                            R.string.about_check_last,
                            DateUtils.getRelativeTimeSpanString(it, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString(),
                        )
                    } ?: stringResource(R.string.about_check_up_to_date)
                }
            }
            // A download or install in hand opens the sheet; otherwise the tap always asks GitHub
            // again (a hotfix may have replaced the version on offer, even a skipped one).
            val inHand = state is UpdateState.Downloading || state is UpdateState.Ready ||
                state is UpdateState.NeedsPermission || state is UpdateState.Installing
            SettingsRow(
                symbol = if (release != null) "download_for_offline" else "refresh",
                title = stringResource(R.string.about_check_title),
                subtitle = subtitle,
                chevron = release != null, index = index++, count = count,
                onClick = {
                    if (inHand) {
                        ui.sheetOpen = true
                    } else {
                        ui.openSheetWhenFound = true
                        ui.updater.checkNow()
                    }
                },
            )
            val autoCheck = snapshot?.autoCheck ?: true
            SegmentedListItem(
                onClick = { ui.updater.setAutoCheck(!autoCheck) },
                shapes = ListItemDefaults.segmentedShapes(index = index++, count = count, defaultShapes = ListItemDefaults.shapes()),
                colors = settingsRowColors(),
                leadingContent = { SettingsIconTile(symbol = "sync", active = autoCheck) },
                supportingContent = {
                    Text(
                        text = stringResource(R.string.about_auto_check_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                trailingContent = { Switch(checked = autoCheck, onCheckedChange = { ui.updater.setAutoCheck(it) }) },
                content = {
                    Text(
                        text = stringResource(R.string.about_auto_check_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
            )
        } else {
            SettingsRow(
                symbol = "sync",
                title = stringResource(R.string.about_section_updates),
                subtitle = stringResource(
                    when (BuildConfig.DISTRIBUTION) {
                        "play" -> R.string.about_updates_via_play
                        "fdroid" -> R.string.about_updates_via_fdroid
                        "github" -> R.string.about_updates_via_store
                        else -> R.string.about_updates_source
                    },
                ),
                index = index++, count = count,
            )
        }
    }
}

/** Proper names, not translated. A self-built copy shows none. */
private fun distributionLabel(distribution: String): String? = when (distribution) {
    "github" -> "GitHub"
    "play" -> "Google Play"
    "fdroid" -> "F-Droid"
    else -> null
}
