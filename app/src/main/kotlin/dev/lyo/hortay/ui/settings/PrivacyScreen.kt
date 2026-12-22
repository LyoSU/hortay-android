@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.ListItemDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.BuildConfig
import dev.lyo.hortay.R
import dev.lyo.hortay.data.SettingsStore
import kotlinx.coroutines.launch

/**
 * Privacy & safety sub-screen. "Invisible reading" toggle (TDLib mode only), "Count my
 * views for channels" + "What Telegram sees in this mode" (guest mode only), "Track details on the
 * lock screen" (both modes) + the two CSAE policy links (kept discoverable for Play review).
 * Pushed from the Main page. The proxy lives on the Main page's own "Connection & proxy" row,
 * not here — one entry point, not two. No section label repeats the page title.
 */
@Composable
internal fun PrivacyScreen(
    settings: SettingsStore,
    contentPadding: PaddingValues,
    privacyTogglesAvailable: Boolean,
    countViewsAvailable: Boolean,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current

    SettingsSubPage(
        title = stringResource(R.string.settings_section_privacy),
        contentPadding = contentPadding,
        onBack = onBack,
    ) {
        if (privacyTogglesAvailable) {
            val hideOnline by settings.hideOnlineStatus.collectAsStateWithLifecycle(false)
            SettingsGroup {
                HideOnlineStatusRow(
                    enabled = hideOnline,
                    onToggle = { next -> if (next != hideOnline) scope.launch { settings.setHideOnlineStatus(next) } },
                )
            }
        }
        if (countViewsAvailable) {
            val countViews by settings.countWebViews.collectAsStateWithLifecycle(true)
            SettingsGroup {
                CountWebViewsRow(
                    enabled = countViews,
                    onToggle = { next -> if (next != countViews) scope.launch { settings.setCountWebViews(next) } },
                )
            }
            // The guest-mode disclosure also lives under Data and storage, next to the
            // cache it explains; a reader looking for "what does Telegram learn about me"
            // looks here first, so it is shown on both pages.
            SettingsRow(
                symbol = "shield",
                title = stringResource(R.string.web_settings_privacy_title),
                subtitle = stringResource(R.string.web_settings_privacy_body),
            )
        }
        val lockScreenDetails by settings.lockScreenTrackDetails.collectAsStateWithLifecycle(true)
        Column {
            SectionLabel(stringResource(R.string.settings_section_playback))
            SettingsGroup {
                LockScreenTrackDetailsRow(
                    enabled = lockScreenDetails,
                    onToggle = { next ->
                        if (next != lockScreenDetails) scope.launch { settings.setLockScreenTrackDetails(next) }
                    },
                )
            }
        }
        Column {
            SectionLabel(stringResource(R.string.settings_section_safety))
            Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                SettingsRow(
                    symbol = "child_care",
                    title = stringResource(R.string.settings_safety_child_policy_title),
                    chevron = true,
                    index = 0,
                    count = 2,
                    onClick = { openPolicy(context, uriHandler, BuildConfig.CHILD_SAFETY_POLICY_URL) },
                )
                SettingsRow(
                    symbol = "shield",
                    title = stringResource(R.string.settings_safety_privacy_title),
                    chevron = true,
                    index = 1,
                    count = 2,
                    onClick = { openPolicy(context, uriHandler, BuildConfig.PRIVACY_POLICY_URL) },
                )
            }
        }
    }
}

private fun openPolicy(
    context: android.content.Context,
    uriHandler: androidx.compose.ui.platform.UriHandler,
    url: String,
) {
    try {
        androidx.browser.customtabs.CustomTabsIntent.Builder().build()
            .launchUrl(context, android.net.Uri.parse(url))
    } catch (_: android.content.ActivityNotFoundException) {
        uriHandler.openUri(url)
    }
}
