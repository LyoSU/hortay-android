package dev.lyo.hortay.data.proxy

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first

/**
 * Where [ProxyRepository] keeps what the app's own HTTPS routing must know before TDLib has
 * loaded the proxy pool on the next launch:
 *
 *  - the id of the proxy an automatic switch enabled while holding that HTTPS
 *    ([ProxyRepository.webHoldProxyId]). Persisted because TDLib restores the enabled proxy on
 *    the next launch by itself: an in-memory hold would be gone by then, and the restored
 *    MTProto proxy would send that HTTPS direct after all;
 *  - whether the last loaded pool routed that HTTPS anywhere but direct — through a SOCKS5 /
 *    HTTP-CONNECT proxy, or held ([ProxyRepository.webRouteProxied]). [WebProxyRouting] reads it
 *    when the pool doesn't load in time on a cold start (TDLib starts on a background thread,
 *    and a slow device or a failed `getProxies` can take longer than the gate waits): set, the
 *    HTTPS stays held until the pool loads instead of leaving from the device's IP.
 *
 * Not account state — the proxy pool survives logout, and so do both values.
 */
interface ProxyWebHoldStore {
    suspend fun read(): Int?

    suspend fun write(proxyId: Int?)

    /** Null when never written (a fresh install, or a store from before this flag existed). */
    suspend fun readRouteProxied(): Boolean?

    suspend fun writeRouteProxied(proxied: Boolean)

    /** Process-lifetime only; the default for tests and callers without a [Context]. */
    class InMemory : ProxyWebHoldStore {
        @Volatile private var value: Int? = null

        @Volatile private var routeProxied: Boolean? = null

        override suspend fun read(): Int? = value

        override suspend fun write(proxyId: Int?) {
            value = proxyId
        }

        override suspend fun readRouteProxied(): Boolean? = routeProxied

        override suspend fun writeRouteProxied(proxied: Boolean) {
            routeProxied = proxied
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

    override suspend fun readRouteProxied(): Boolean? = dataStore.data.first()[KEY_ROUTE_PROXIED]

    override suspend fun writeRouteProxied(proxied: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_ROUTE_PROXIED] = proxied }
    }

    private companion object {
        val KEY_HELD_PROXY_ID = intPreferencesKey("held_proxy_id")
        val KEY_ROUTE_PROXIED = booleanPreferencesKey("web_route_proxied")
    }
}

private val Context.proxyWebHoldDataStore by preferencesDataStore(
    name = "proxy_web_hold",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)
