package dev.lyo.hortay.data.proxy

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first

/**
 * Where [ProxyRepository] keeps the id of the proxy an automatic switch enabled while holding the
 * app's own HTTPS ([ProxyRepository.webHoldProxyId]). Persisted because TDLib restores the enabled
 * proxy on the next launch by itself: an in-memory hold would be gone by then, and the restored
 * MTProto proxy would send that HTTPS direct after all. Not account state — the proxy pool
 * survives logout, and so does this.
 */
interface ProxyWebHoldStore {
    suspend fun read(): Int?

    suspend fun write(proxyId: Int?)

    /** Process-lifetime only; the default for tests and callers without a [Context]. */
    class InMemory : ProxyWebHoldStore {
        @Volatile private var value: Int? = null

        override suspend fun read(): Int? = value

        override suspend fun write(proxyId: Int?) {
            value = proxyId
        }
    }
}

class DataStoreProxyWebHoldStore(context: Context) : ProxyWebHoldStore {

    private val dataStore = context.applicationContext.proxyWebHoldDataStore

    override suspend fun read(): Int? = dataStore.data.first()[KEY_HELD_PROXY_ID]

    override suspend fun write(proxyId: Int?) {
        dataStore.edit { prefs ->
            if (proxyId == null) prefs.remove(KEY_HELD_PROXY_ID) else prefs[KEY_HELD_PROXY_ID] = proxyId
        }
    }

    private companion object {
        val KEY_HELD_PROXY_ID = intPreferencesKey("held_proxy_id")
    }
}

private val Context.proxyWebHoldDataStore by preferencesDataStore(
    name = "proxy_web_hold",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)
