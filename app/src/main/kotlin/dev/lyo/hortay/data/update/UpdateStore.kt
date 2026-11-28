package dev.lyo.hortay.data.update

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Updater bookkeeping for this install: the auto-check switch, when GitHub was last asked,
 * which version the reader skipped or already saw the sheet for (and when), the last manifest
 * (so the banner survives a restart without a network call), the version whose "What's new"
 * was last shown, and two install marks that outlive the process: the version waiting on the
 * "Install unknown apps" grant (Android restarts the app when it is given) and the version
 * whose install Hortay started (for the "updated" notification after the swap). Device-level, like [dev.lyo.hortay.data.OnboardingStore]: nothing here is
 * account data, so logout leaves it alone.
 */
class UpdateStore(context: Context) {

    private val dataStore = context.applicationContext.updateDataStore

    data class Snapshot(
        val autoCheck: Boolean,
        val lastCheckMs: Long?,
        val skippedVersionCode: Int?,
        val promptedVersionCode: Int?,
        val promptedAtMs: Long?,
        val cachedManifest: UpdateManifest?,
        val whatsNewSeenVersionCode: Int?,
        val pendingInstallVersionCode: Int?,
        val installStartedVersionCode: Int?,
    )

    val snapshot: Flow<Snapshot> = dataStore.data.map { it.toSnapshot() }

    val autoCheck: Flow<Boolean> = dataStore.data.map { it[KEY_AUTO_CHECK] ?: true }

    suspend fun current(): Snapshot = dataStore.data.first().toSnapshot()

    suspend fun setAutoCheck(enabled: Boolean) = dataStore.edit { it[KEY_AUTO_CHECK] = enabled }

    suspend fun recordCheck(nowMs: Long, manifest: UpdateManifest?) = dataStore.edit { prefs ->
        prefs[KEY_LAST_CHECK_MS] = nowMs
        if (manifest != null) {
            prefs[KEY_CACHED_MANIFEST] = UpdateManifest.json.encodeToString(UpdateManifest.serializer(), manifest)
        } else {
            prefs.remove(KEY_CACHED_MANIFEST)
        }
    }

    suspend fun setSkipped(versionCode: Int) = dataStore.edit { it[KEY_SKIPPED] = versionCode }

    suspend fun setPrompted(versionCode: Int, nowMs: Long) = dataStore.edit {
        it[KEY_PROMPTED] = versionCode
        it[KEY_PROMPTED_AT_MS] = nowMs
    }

    /** [versionCode] null clears the mark. */
    suspend fun setPendingInstall(versionCode: Int?) = dataStore.edit {
        if (versionCode == null) it.remove(KEY_PENDING_INSTALL) else it[KEY_PENDING_INSTALL] = versionCode
    }

    /** [versionCode] null clears the mark. */
    suspend fun setInstallStarted(versionCode: Int?) = dataStore.edit {
        if (versionCode == null) it.remove(KEY_INSTALL_STARTED) else it[KEY_INSTALL_STARTED] = versionCode
    }

    suspend fun setWhatsNewSeen(versionCode: Int) = dataStore.edit { it[KEY_WHATS_NEW_SEEN] = versionCode }

    private fun Preferences.toSnapshot() = Snapshot(
        autoCheck = this[KEY_AUTO_CHECK] ?: true,
        lastCheckMs = this[KEY_LAST_CHECK_MS],
        skippedVersionCode = this[KEY_SKIPPED],
        promptedVersionCode = this[KEY_PROMPTED],
        promptedAtMs = this[KEY_PROMPTED_AT_MS],
        cachedManifest = this[KEY_CACHED_MANIFEST]?.let { runCatching { UpdateManifest.parse(it) }.getOrNull() },
        whatsNewSeenVersionCode = this[KEY_WHATS_NEW_SEEN],
        pendingInstallVersionCode = this[KEY_PENDING_INSTALL],
        installStartedVersionCode = this[KEY_INSTALL_STARTED],
    )

    private companion object {
        val KEY_AUTO_CHECK = booleanPreferencesKey("auto_check")
        val KEY_LAST_CHECK_MS = longPreferencesKey("last_check_ms")
        val KEY_SKIPPED = intPreferencesKey("skipped_version_code")
        val KEY_PROMPTED = intPreferencesKey("prompted_version_code")
        val KEY_CACHED_MANIFEST = stringPreferencesKey("cached_manifest")
        val KEY_WHATS_NEW_SEEN = intPreferencesKey("whats_new_seen_version_code")
        val KEY_PROMPTED_AT_MS = longPreferencesKey("prompted_at_ms")
        val KEY_PENDING_INSTALL = intPreferencesKey("pending_install_version_code")
        val KEY_INSTALL_STARTED = intPreferencesKey("install_started_version_code")
    }
}

private val Context.updateDataStore by preferencesDataStore(
    name = "updates",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)
