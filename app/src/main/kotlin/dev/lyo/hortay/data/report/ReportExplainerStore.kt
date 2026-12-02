// CSAE-COMPLIANCE: Google Play Child Safety Standards
// Policy: https://support.google.com/googleplay/android-developer/answer/14747720
// Hortay published standards: BuildConfig.CHILD_SAFETY_POLICY_URL
// Architecture: delegation to Telegram moderation via TDLib reportChat dynamic flow

package dev.lyo.hortay.data.report

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Persists whether the one-time reporting explainer has been shown to the user.
 * Default false — shows once, then stays dismissed for this account; [reset] runs on
 * logout (an [dev.lyo.hortay.data.AccountSession] end hook in AppGraph).
 *
 * Mirrors the [dev.lyo.hortay.data.web.GuestModeStore] DataStore pattern.
 */
class ReportExplainerStore(context: Context) {

    private val dataStore = context.applicationContext.reportExplainerDataStore

    /** Emits true once the user has seen and dismissed the explainer. */
    val shown: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_SHOWN] ?: false
    }

    suspend fun markShown() {
        dataStore.edit { prefs -> prefs[KEY_SHOWN] = true }
    }

    /** Forget the flag, so the next account sees the explainer on its first report. */
    suspend fun reset() {
        dataStore.edit { prefs -> prefs.remove(KEY_SHOWN) }
    }

    private companion object {
        val KEY_SHOWN = booleanPreferencesKey("report_explainer_shown")
    }
}

private val Context.reportExplainerDataStore by preferencesDataStore(
    name = "report_explainer",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)
