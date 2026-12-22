@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.lyo.hortay.R
import dev.lyo.hortay.data.about.LicensedComponent
import dev.lyo.hortay.data.about.OpenSourceLicenses
import dev.lyo.hortay.ui.theme.HortaySpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** About → Open-source licences: one row per bundled component, each opening its licence text. */
@Composable
internal fun LicensesScreen(
    contentPadding: PaddingValues,
    onOpen: (LicensedComponent) -> Unit,
    onBack: () -> Unit,
) {
    SettingsSubPage(stringResource(R.string.about_licenses), contentPadding, onBack) {
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            val components = OpenSourceLicenses.ALL
            components.forEachIndexed { index, component ->
                SettingsRow(
                    symbol = "description",
                    title = component.name,
                    subtitle = component.license,
                    chevron = true, index = index, count = components.size,
                    onClick = { onOpen(component) },
                )
            }
        }
    }
}

@Composable
internal fun LicenseTextScreen(
    component: LicensedComponent,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
) {
    val assets = LocalContext.current.assets
    val paragraphs by produceState(emptyList<String>(), component) {
        value = withContext(Dispatchers.IO) {
            assets.open("${OpenSourceLicenses.ASSET_DIR}/${component.asset}")
                .bufferedReader().use { it.readText() }
                .split(PARAGRAPH_BREAK)
        }
    }
    SettingsSubPage(component.name, contentPadding, onBack) {
        SelectionContainer {
            // One Text per paragraph: a whole GPL in a single layout is far past a frame's budget.
            Column(verticalArrangement = Arrangement.spacedBy(HortaySpacing.sm)) {
                paragraphs.forEach { paragraph ->
                    Text(
                        text = paragraph.trimEnd(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private val PARAGRAPH_BREAK = Regex("\\n\\s*\\n")
