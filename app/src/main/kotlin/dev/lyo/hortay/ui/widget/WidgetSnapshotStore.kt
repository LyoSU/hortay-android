package dev.lyo.hortay.ui.widget

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * One app-wide snapshot for every placed widget instance.
 *
 * A plain Preferences DataStore rather than Glance's per-instance
 * `PreferencesGlanceStateDefinition`: the data is the same for every instance, so the app
 * writes it once instead of walking `getGlanceIds` and editing N per-widget files, a widget
 * added later reads the same file, and a logout wipe is one `clear()` with no instance to
 * miss. The widget runs in the app process (Glance's receiver and session worker), so the
 * single delegate below is the only DataStore on this file.
 *
 * Holds post headlines; lives in app-private storage like TDLib's own message cache, is
 * excluded from backup with the rest of the app (`allowBackup = false`), and is wiped on
 * logout by [WidgetSync.clear].
 */
class WidgetSnapshotStore(context: Context) {
    private val store: DataStore<Preferences> = context.applicationContext.widgetDataStore

    /** The current snapshot; null when nothing was pushed yet or after a wipe. */
    val snapshots: Flow<WidgetSnapshot?> = store.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[KEY]?.let(::decode) }

    suspend fun read(): WidgetSnapshot? = snapshots.first()

    suspend fun write(snapshot: WidgetSnapshot) {
        val encoded = json.encodeToString(WidgetSnapshot.serializer(), snapshot)
        store.edit { it[KEY] = encoded }
    }

    suspend fun clear() {
        store.edit { it.remove(KEY) }
    }

    private fun decode(raw: String): WidgetSnapshot? =
        try {
            json.decodeFromString(WidgetSnapshot.serializer(), raw)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    private companion object {
        val KEY = stringPreferencesKey("snapshot")
        val json = Json { ignoreUnknownKeys = true }
    }
}

// A corrupt file is replaced by an empty one: the snapshot is re-derived on the next push. Without
// the handler every `edit` kept throwing and the widget silently stopped updating for good.
private val Context.widgetDataStore by preferencesDataStore(
    name = "widget_snapshot",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)
