package dev.lyo.hortay.data.proxy

import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.drinkless.tdlib.TdApi
import java.io.File
import java.io.FileOutputStream

/**
 * Carries the proxy pool across a TDLib logout.
 *
 * TDLib keeps its proxies only in its binlog (`ConnectionCreator`: `proxy<id>`,
 * `proxy_active_id`), and `logOut` destroys that binlog together with the rest of its database
 * (`AuthManager::log_out` → `destroy_auth_keys` → `TdDb::close(destroy_flag = true)`). The
 * client spawned after `AuthorizationStateClosed` therefore starts with NO proxy and dials
 * Telegram straight from the device's IP — for a reader who set a proxy because Telegram is
 * blocked or watched on their network, the opposite of what they configured, while the Proxy
 * screen still listed the old pool as enabled.
 *
 * So the pool is captured before it is lost — [capture] right before the app's own `LogOut`
 * (from a fresh `getProxies`), [captureIfNone] when TDLib reports `LoggingOut` on its own (a
 * session terminated from another device: the last pool [ProxyRepository] loaded, kept by
 * [remember]) — into a durable file, and [restoreRequests] hands it to the next client's
 * `WaitTdlibParameters` handling, which sends the `addProxy` calls BEFORE `setTdlibParameters`.
 * TDLib queues proxy requests sent before initialisation and runs them right after creating
 * its `ConnectionCreator`, before any network activity (`Td::init_options_and_network`), so
 * the new client never makes a direct connection. `addProxy` of a proxy already in the pool
 * returns the existing one (`ConnectionCreator::add_proxy`), so a restore repeated after a
 * process death mid-restore adds nothing twice. [restored] deletes the file once the requests
 * were answered, whatever the answer: a proxy TDLib refused would be refused again.
 *
 * The file is durable so a process killed between the logout and the next client's
 * initialisation still restores the pool on the next start. It holds the same credentials
 * TDLib's own database held, in `noBackupFilesDir`, and exists only for that window.
 */
class ProxyPoolCarryOver(private val store: ProxyCarryOverStore) {

    @Volatile
    private var known: List<CarriedProxy> = emptyList()

    /** The pool [ProxyRepository] last loaded; the fallback for a logout TDLib starts itself. */
    fun remember(pool: List<TdApi.AddedProxy>) {
        known = pool.mapNotNull { it.toCarried() }
    }

    /**
     * Save [pool] (a fresh `getProxies` just before `logOut`), or the [remember]ed pool when it
     * is null, to be re-added to the next client. An empty pool clears any earlier copy.
     */
    fun capture(pool: List<TdApi.AddedProxy>?) {
        val carried = pool?.mapNotNull { it.toCarried() } ?: known
        if (carried.isEmpty()) store.clear() else store.write(carried)
    }

    /** [capture] from the [remember]ed pool, unless a copy is already waiting. */
    fun captureIfNone() {
        if (store.read().isNullOrEmpty()) capture(null)
    }

    /** The `addProxy` calls that put the carried pool back, in pool order; empty when none. */
    fun restoreRequests(): List<TdApi.AddProxy> = carriedRestoreRequests(store.read().orEmpty())

    /** The restore was answered: drop the carried copy. */
    fun restored() {
        store.clear()
    }
}

/**
 * One proxy as carried over a logout: [TdApi.AddedProxy] minus its id and last-used date, which
 * the new client assigns itself. [type] is `socks5`, `http`, `mtproto` or `web`.
 */
@Serializable
data class CarriedProxy(
    val server: String,
    val port: Int,
    val type: String,
    val username: String = "",
    val password: String = "",
    val httpOnly: Boolean = false,
    val secret: String = "",
    val path: String = "",
    val enabled: Boolean = false,
    val comment: String = "",
)

internal fun TdApi.AddedProxy.toCarried(): CarriedProxy? {
    val proxy = proxy ?: return null
    val server = proxy.server?.takeIf { it.isNotBlank() } ?: return null
    val base = CarriedProxy(server = server, port = proxy.port, type = "", enabled = isEnabled, comment = comment.orEmpty())
    return when (val t = proxy.type) {
        is TdApi.ProxyTypeSocks5 ->
            base.copy(type = TYPE_SOCKS5, username = t.username.orEmpty(), password = t.password.orEmpty())
        is TdApi.ProxyTypeHttp -> base.copy(
            type = TYPE_HTTP,
            username = t.username.orEmpty(),
            password = t.password.orEmpty(),
            httpOnly = t.httpOnly,
        )
        is TdApi.ProxyTypeMtproto -> base.copy(type = TYPE_MTPROTO, secret = t.secret.orEmpty())
        is TdApi.ProxyTypeWeb -> base.copy(type = TYPE_WEB, path = t.path.orEmpty(), secret = t.secret.orEmpty())
        else -> null
    }
}

internal fun CarriedProxy.toTdProxy(): TdApi.Proxy? {
    val tdType: TdApi.ProxyType = when (type) {
        TYPE_SOCKS5 -> TdApi.ProxyTypeSocks5(username, password)
        TYPE_HTTP -> TdApi.ProxyTypeHttp(username, password, httpOnly)
        TYPE_MTPROTO -> TdApi.ProxyTypeMtproto(secret)
        TYPE_WEB -> TdApi.ProxyTypeWeb(path, secret)
        else -> return null
    }
    return TdApi.Proxy(server, port, tdType)
}

/**
 * The `addProxy` calls for [pool], in order. Only the first enabled entry is added enabled
 * (TDLib has at most one enabled proxy), so the pool comes back with the same proxy in use.
 */
internal fun carriedRestoreRequests(pool: List<CarriedProxy>): List<TdApi.AddProxy> {
    val enabledIndex = pool.indexOfFirst { it.enabled }
    return pool.mapIndexedNotNull { index, carried ->
        carried.toTdProxy()?.let { TdApi.AddProxy(it, index == enabledIndex, carried.comment) }
    }
}

private const val TYPE_SOCKS5 = "socks5"
private const val TYPE_HTTP = "http"
private const val TYPE_MTPROTO = "mtproto"
private const val TYPE_WEB = "web"

/** Where [ProxyPoolCarryOver] keeps the pool between a logout and the next client. */
interface ProxyCarryOverStore {
    fun read(): List<CarriedProxy>?

    fun write(pool: List<CarriedProxy>)

    fun clear()

    /** Process-lifetime only; for tests. */
    class InMemory : ProxyCarryOverStore {
        @Volatile private var value: List<CarriedProxy>? = null

        override fun read(): List<CarriedProxy>? = value

        override fun write(pool: List<CarriedProxy>) {
            value = pool
        }

        override fun clear() {
            value = null
        }
    }
}

/**
 * [ProxyCarryOverStore] as a JSON file. [file] is resolved lazily (the first access to
 * `noBackupFilesDir` may create the directory). Written to a temporary file, synced and renamed,
 * so a power loss leaves either the old copy or the new one. IO errors are logged and swallowed:
 * a copy that can't be kept degrades to the old behaviour (the pool lost on logout), it never
 * breaks the logout itself. An unreadable file reads as no copy.
 */
class FileProxyCarryOverStore(file: () -> File) : ProxyCarryOverStore {
    private val file by lazy(file)
    private val serializer = ListSerializer(CarriedProxy.serializer())
    private val json = Json { ignoreUnknownKeys = true }

    override fun read(): List<CarriedProxy>? = runCatching {
        if (!file.exists()) null else json.decodeFromString(serializer, file.readText())
    }.onFailure { Log.w(TAG, "couldn't read the carried proxy pool", it) }.getOrNull()

    override fun write(pool: List<CarriedProxy>) {
        runCatching {
            val tmp = File(file.parentFile, "${file.name}.tmp")
            FileOutputStream(tmp).use { out ->
                out.write(json.encodeToString(serializer, pool).toByteArray())
                out.fd.sync()
            }
            if (!tmp.renameTo(file)) error("rename failed")
        }.onFailure { Log.w(TAG, "couldn't keep the proxy pool for after the logout", it) }
    }

    override fun clear() {
        runCatching { if (file.exists() && !file.delete()) Log.w(TAG, "couldn't delete the carried proxy pool") }
            .onFailure { Log.w(TAG, "couldn't delete the carried proxy pool", it) }
    }

    companion object {
        const val FILE_NAME = "proxy_carry_over.json"
        private const val TAG = "ProxyCarryOver"
    }
}

/**
 * Whether the proxy pool of TDLib's current native client can be read ([TdClient] publishes it).
 * After a respawn ([generation] bumped) the pool is in flux until the new client was initialised
 * with the carried-over proxies re-added ([reconciled]); [ProxyRepository] holds the app's HTTPS
 * and publishes no load in between.
 */
data class ProxyPoolEpoch(val generation: Int, val reconciled: Boolean)
