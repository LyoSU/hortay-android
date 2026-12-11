package dev.lyo.hortay.data.proxy

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import java.net.UnknownHostException
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/**
 * Routes the app's one shared web OkHttp client ([dev.lyo.hortay.AppGraph.webHttpClient] and the
 * clients derived from it with `newBuilder()`) through the proxy TDLib has enabled, so guest mode
 * works where t.me is blocked and the device's IP doesn't leak around a proxy the user set up.
 *
 * **One pool for both modes.** TDLib is created and started in every mode — guest mode just
 * leaves it at `authorizationStateWaitPhoneNumber` — and its proxy methods work before any
 * authorization (tdlib/td#300, see [ProxyRepository]). So [ProxyRepository.state] is live in
 * guest mode too, and this class only ever reads that snapshot: no TDLib call per request, no
 * second proxy list.
 *
 * **Mechanics** (installed once by [install]; all four pieces read the same volatile [Snapshot]):
 *  - HTTP-with-CONNECT → [selector] hands OkHttp the proxy and OkHttp tunnels itself;
 *    [authenticator] answers the 407 (and OkHttp's preemptive CONNECT challenge) with Basic
 *    credentials. Per-client, unlike `java.net.Authenticator`.
 *  - SOCKS5 → the selector says DIRECT, [dns] returns a per-host placeholder address
 *    (240.x.y.z, reserved class E, never routable) carrying the host NAME, and [socketFactory]'s
 *    socket connects to the proxy and runs [Socks5Handshake] with that name — so the proxy does
 *    the DNS, credentials stay inside this client, and nothing global is touched. The JDK's own
 *    SOCKS socket can't do this: OkHttp builds it with `Socket(proxy)` (bypassing the socket
 *    factory) and it reads credentials only from the process-global `java.net.Authenticator`.
 *    The placeholder is distinct per host on purpose: OkHttp coalesces HTTP/2 connections whose
 *    DIRECT routes share an IP, and one shared placeholder would let cdn1/cdn4.telesco.pe (one
 *    wildcard certificate, different servers) share a connection.
 *  - MTProto / HTTP-only / none → plain DIRECT (see [WebProxyRoute]).
 *  - Held by an automatic proxy switch ([WebProxyRoute.Blocked], [heldProxyId]) → [dns] refuses
 *    every name and every socket refuses to connect, so nothing — not even a DNS query — leaves
 *    the device until the hold is released. Chosen over "don't switch" because TDLib should
 *    still get the working MTProto proxy (the signed-in feed keeps loading); chosen over
 *    "go direct" because that would move t.me, the CDN and the updater to the device's IP
 *    without the reader knowing. [ProxyRepository] tells the reader when it happens. The same
 *    route also covers a cold start whose pool loads late (see **Cold start**).
 *
 * **Never a silent direct fallback.** With a usable proxy enabled the selector returns ONLY the
 * proxy (OkHttp tries DIRECT only for an empty list), and every socket checks at connect time
 * that its target fits the route it was created under — a placeholder can't be dialled directly
 * and a DIRECT target can't slip out while an HTTP proxy is enabled. A dead proxy therefore
 * surfaces as an ordinary network error through the existing guest error states.
 *
 * **A change applies at once.** On every route change all sockets opened under the previous
 * route are closed (in-flight requests fail and are retried by their callers) and listeners —
 * [dev.lyo.hortay.AppGraph] evicts the connection pool — run, so no pooled connection keeps
 * using the old route. The shared [okhttp3.Cache] and connection pool are unaffected by the
 * selector itself, which is why this is one selector-driven client rather than a client per route.
 *
 * **Cold start.** TDLib loads the pool asynchronously (`getProxies`, offline, milliseconds once
 * TDLib runs), so the first request waits up to [loadTimeoutMs] for it rather than racing out
 * directly. The wait can run out without TDLib being broken: TDLib starts on a background thread
 * (a ~23 MB native library) and `getProxies` waits for it, so a slow device woken cold for the
 * guest notify worker can miss it, and a failed first `getProxies` leaves the pool unloaded until
 * [ProxyRepository] retries. Going direct then would send t.me from the device's IP exactly when
 * a SOCKS5 proxy is set because t.me is blocked. So the gate opens once, logged, onto the route
 * [lastRouteProxied] remembers: [WebProxyRoute.Blocked] when the last loaded pool routed this
 * traffic through a proxy or held it — and when nothing is known (a store from before the flag,
 * a failed read) — until the pool loads and its real route replaces it through the usual route
 * change; direct only when the last loaded pool itself went direct. That direct case (no proxy,
 * or a reader-chosen MTProto / HTTP-only one, and TDLib not answering) is the one documented
 * direct path.
 */
class WebProxyRouting(
    state: StateFlow<ProxyPoolUiState>,
    scope: CoroutineScope,
    private val loadTimeoutMs: Long = DEFAULT_LOAD_TIMEOUT_MS,
    /** [ProxyRepository.webHoldProxyId]; see [ProxyPoolUiState.webRoute]. */
    heldProxyId: StateFlow<Int?> = MutableStateFlow(null),
    /** [ProxyRepository.webRouteProxied]: the cold-start fallback when the pool loads late. */
    private val lastRouteProxied: StateFlow<Boolean?> = MutableStateFlow(false),
) {
    /** The route plus a generation bumped on every change; sockets remember the one they began in. */
    data class Snapshot(val route: WebProxyRoute, val generation: Int)

    @Volatile
    private var snapshot = Snapshot(WebProxyRoute.Direct, generation = 0)

    private val loaded = CountDownLatch(1)

    @Volatile
    private var gateOpen = false

    /** Serialises route changes between the collector and a caller opening the gate on timeout. */
    private val routeLock = Any()

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    private val openSockets: MutableSet<RoutedSocket> = Collections.newSetFromMap(WeakHashMap())

    init {
        state.value.takeIf { it.loaded }?.let { apply(it.webRoute(heldProxyId.value)) }
        scope.launch {
            combine(state, heldProxyId) { pool, held -> pool to held }
                .filter { (pool, _) -> pool.loaded }
                .map { (pool, held) -> pool.webRoute(held) }
                .distinctUntilChanged()
                .collect { apply(it) }
        }
    }

    /** Current route; the first call(s) wait for TDLib's pool to load (see class KDoc). */
    fun current(): Snapshot {
        if (!gateOpen) awaitLoaded()
        return snapshot
    }

    /** Called after every route change, on the collecting coroutine. */
    fun onRouteChanged(listener: () -> Unit) {
        listeners += listener
    }

    /** Install the selector, authenticator, DNS and socket factory on [builder]. */
    fun install(builder: OkHttpClient.Builder): OkHttpClient.Builder = builder
        .proxySelector(selector)
        .proxyAuthenticator(authenticator)
        .dns(dns)
        .socketFactory(socketFactory)

    private fun awaitLoaded() {
        val ok = runCatching { loaded.await(loadTimeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (ok) {
            gateOpen = true
            return
        }
        // Under the lock so a pool landing right now can't be overwritten by the fallback: the
        // collector counts [loaded] down inside the same lock, after setting the real route.
        val changed = synchronized(routeLock) {
            if (gateOpen || loaded.count == 0L) {
                gateOpen = true
                return
            }
            // The fallback route is published BEFORE the gate opens: [current] reads the snapshot
            // without the lock once the gate is open, so an open gate over the initial Direct
            // snapshot would hand a concurrent first request the direct route.
            val fallback = if (lastRouteProxied.value == false) {
                Log.w(TAG, "Proxy pool not loaded after ${loadTimeoutMs}ms; going direct (no proxy last time)")
                null
            } else {
                Log.w(TAG, "Proxy pool not loaded after ${loadTimeoutMs}ms; holding web traffic until it loads")
                switchTo(WebProxyRoute.Blocked)
            }
            gateOpen = true
            fallback
        }
        changed?.let(::afterChange)
    }

    private fun apply(route: WebProxyRoute) {
        val changed = synchronized(routeLock) {
            switchTo(route).also { loaded.countDown() }
        }
        changed?.let(::afterChange)
    }

    /** Swap the snapshot (caller holds [routeLock]); the new one, or null when nothing changed. */
    private fun switchTo(route: WebProxyRoute): Snapshot? {
        val previous = snapshot
        if (route == previous.route) return null
        return Snapshot(route, previous.generation + 1).also { snapshot = it }
    }

    /** Outside the lock: close sockets opened under an older route, then tell the listeners. */
    private fun afterChange(next: Snapshot) {
        val stale = synchronized(openSockets) { openSockets.filter { it.generation != next.generation } }
        stale.forEach { runCatching { it.close() } }
        listeners.forEach { listener -> runCatching { listener() }.onFailure { Log.w(TAG, "listener failed", it) } }
    }

    internal val selector: ProxySelector = object : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> = when (val route = current().route) {
            is WebProxyRoute.Http ->
                listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(route.host, route.port)))
            // SOCKS5 runs inside our socket (see class KDoc), so OkHttp sees DIRECT. Blocked: the
            // DNS lookup that follows fails first, and the socket would refuse anyway.
            is WebProxyRoute.Socks5, WebProxyRoute.Direct, WebProxyRoute.Blocked -> listOf(Proxy.NO_PROXY)
        }

        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
    }

    internal val authenticator: Authenticator = object : Authenticator {
        override fun authenticate(route: Route?, response: Response): Request? {
            val proxy = current().route as? WebProxyRoute.Http ?: return null
            if (proxy.username.isEmpty()) return null
            // Already sent credentials and still got 407 — they are wrong; give up, don't loop.
            if (response.request.header(PROXY_AUTHORIZATION) != null) return null
            return response.request.newBuilder()
                .header(PROXY_AUTHORIZATION, Credentials.basic(proxy.username, proxy.password))
                .build()
        }
    }

    internal val dns: Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> = when (current().route) {
            is WebProxyRoute.Socks5 -> listOf(placeholderFor(hostname))
            is WebProxyRoute.Http, WebProxyRoute.Direct -> Dns.SYSTEM.lookup(hostname)
            WebProxyRoute.Blocked -> throw UnknownHostException(BLOCKED_MESSAGE)
        }
    }

    internal val socketFactory: SocketFactory = object : SocketFactory() {
        override fun createSocket(): Socket {
            val socket = RoutedSocket(current())
            synchronized(openSockets) { openSockets += socket }
            return socket
        }

        override fun createSocket(host: String, port: Int): Socket =
            createSocket().apply { connect(InetSocketAddress(host, port)) }

        override fun createSocket(host: String, port: Int, localHost: InetAddress?, localPort: Int): Socket =
            createSocket().apply {
                bind(InetSocketAddress(localHost, localPort))
                connect(InetSocketAddress(host, port))
            }

        override fun createSocket(host: InetAddress, port: Int): Socket =
            createSocket().apply { connect(InetSocketAddress(host, port)) }

        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
            createSocket().apply {
                bind(InetSocketAddress(localAddress, localPort))
                connect(InetSocketAddress(address, port))
            }
    }

    /** A socket bound to the route it was created under; see the class KDoc for the checks. */
    private inner class RoutedSocket(private val born: Snapshot) : Socket() {
        val generation: Int get() = born.generation

        override fun connect(endpoint: SocketAddress?, timeout: Int) {
            val target = endpoint as? InetSocketAddress ?: throw IOException("Unsupported address")
            when (val route = born.route) {
                WebProxyRoute.Direct -> {
                    if (isPlaceholder(target)) throw IOException("Proxy changed; retry")
                    super.connect(target, timeout)
                }
                is WebProxyRoute.Http -> {
                    if (!targetsProxy(target, route.host, route.port)) throw IOException("Proxy changed; retry")
                    super.connect(target, timeout)
                }
                is WebProxyRoute.Socks5 -> connectViaSocks(target, route, timeout)
                WebProxyRoute.Blocked -> throw IOException(BLOCKED_MESSAGE)
            }
            if (snapshot.generation != born.generation) {
                close()
                throw IOException("Proxy changed; retry")
            }
        }

        private fun connectViaSocks(target: InetSocketAddress, route: WebProxyRoute.Socks5, timeout: Int) {
            super.connect(InetSocketAddress(route.host, route.port), timeout)
            val previousSoTimeout = soTimeout
            if (timeout > 0) soTimeout = timeout
            try {
                val resolved = target.address?.takeUnless { isPlaceholder(target) }
                Socks5Handshake.connect(
                    input = getInputStream(),
                    output = getOutputStream(),
                    host = target.hostString,
                    address = resolved,
                    port = target.port,
                    username = route.username,
                    password = route.password,
                )
            } catch (e: IOException) {
                close()
                throw e
            }
            soTimeout = previousSoTimeout
        }

        override fun close() {
            synchronized(openSockets) { openSockets -= this }
            super.close()
        }
    }

    internal companion object {
        private const val TAG = "WebProxyRouting"
        private const val PROXY_AUTHORIZATION = "Proxy-Authorization"
        private const val BLOCKED_MESSAGE = "Web traffic held: no proxy route it may take"
        const val DEFAULT_LOAD_TIMEOUT_MS = 5_000L
        private const val PLACEHOLDER_FIRST_OCTET = 240
        private val IPV4_LITERAL = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

        /** Per-host 240.x.y.z placeholder carrying [hostname]; see the class KDoc. */
        fun placeholderFor(hostname: String): InetAddress {
            val h = hostname.lowercase().hashCode()
            val bytes = byteArrayOf(
                PLACEHOLDER_FIRST_OCTET.toByte(),
                (h ushr 16).toByte(),
                (h ushr 8).toByte(),
                h.toByte(),
            )
            return InetAddress.getByAddress(hostname, bytes)
        }

        fun isPlaceholder(target: InetSocketAddress): Boolean {
            val raw = target.address?.address ?: return false
            return raw.size == 4 && (raw[0].toInt() and 0xFF) == PLACEHOLDER_FIRST_OCTET
        }

        /** Whether a DIRECT dial to [target] is the dial to the HTTP proxy itself. */
        fun targetsProxy(target: InetSocketAddress, host: String, port: Int): Boolean {
            if (target.port != port) return false
            if (target.hostString.equals(host, ignoreCase = true)) return true
            // Only an IP literal may be parsed here — getByName on a name would be a DNS query.
            val literal = host.removeSurrounding("[", "]")
            if (!IPV4_LITERAL.matches(literal) && !literal.contains(':')) return false
            val parsed = runCatching { InetAddress.getByName(literal) }.getOrNull() ?: return false
            return parsed == target.address
        }
    }
}
