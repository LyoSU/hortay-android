package dev.lyo.hortay.data.proxy

import android.util.Log
import dev.lyo.hortay.R
import dev.lyo.hortay.data.ConnectionStatus
import dev.lyo.hortay.data.StringResolver
import dev.lyo.hortay.data.TdClient
import dev.lyo.hortay.data.TdSender
import dev.lyo.hortay.data.UserMessageBus
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi
import java.util.concurrent.ConcurrentHashMap

/**
 * Proxy support, built as a thin driver over TDLib's native proxy API — by design we add almost
 * no logic of our own and lean on TDLib for everything it already does:
 *
 *  - **The pool and its persistence are TDLib's.** `addProxy` / `editProxy` / `removeProxy` /
 *    `enableProxy` / `disableProxy` / `getProxies` store the proxy list in TDLib's own database
 *    and the *enabled* proxy is restored and reconnected on every launch automatically. We keep
 *    NO DataStore mirror — TDLib is the single source of truth. (Consequence: clearing TDLib's
 *    database clears the pool, which is consistent with the app's privacy-as-feature stance.)
 *  - **Link parsing is TDLib's.** `getInternalLinkType` turns any `tg://proxy`, `tg://socks`,
 *    `https://t.me/proxy`, `https://t.me/socks` link into a ready [TdApi.Proxy] — we never parse
 *    proxy URLs by hand. Manual entry maps straight onto `addProxy`.
 *  - **Validation / latency is TDLib's.** `testProxy` (pre-add) and `pingProxy` (added) talk to a
 *    real Telegram DC and return Ok / latency / error.
 *  - **"Set a proxy during authorization" is TDLib's.** Per Aliaksei Levin (tdlib/td#300):
 *    *"Since TDLib 1.3.0 addProxy can be called to enable proxy any time, even before
 *    setTdlibParameters"* — and proxy methods need no network. So the auth-screen entry point
 *    works with zero extra wiring; nothing has to be applied before [TdApi.SetTdlibParameters].
 *
 * The one thing TDLib does NOT do is **rotate** between proxies — it drives a single enabled
 * proxy and retries it forever, and (again per #300) a dead proxy is never reported back through
 * the `addProxy` / `enableProxy` response; it only shows up as the connection never reaching
 * Ready. So failover is genuinely ours, and it rests on two signals: a proactive [test] /
 * [ping] (which return Ok/Error), and a reactive watchdog over [ConnectionStatus] that switches
 * proxy on a stall. The rotation decision itself is the pure [decideFailover].
 *
 * Session-only health ([ProxyHealth]) lives in [health]; TDLib exposes only `isEnabled` /
 * `lastUsedDate`, never latency, so anything richer is ephemeral by construction.
 *
 * **Web-traffic hold.** The pool also carries the app's own HTTPS ([WebProxyRouting]), but only
 * SOCKS5 and HTTP-CONNECT proxies can. When that HTTPS was riding the pool and failover can only
 * move on to an MTProto / HTTP-only proxy, TDLib switches anyway and [webHoldProxyId] records the
 * proxy it switched to: while that proxy stays enabled, the app's HTTPS is held (fails) rather
 * than going direct, and the reader is told so. Any choice of the reader's — enable, disable,
 * add-and-enable, removing the held proxy — releases it; a reader-chosen MTProto proxy keeps the
 * documented direct route. The hold is persisted ([ProxyWebHoldStore]) because TDLib re-enables
 * the proxy on the next launch by itself.
 *
 * **Cold-start routing memory.** [webRouteProxied] records whether the last loaded pool sent the
 * app's HTTPS anywhere but direct, persisted next to the hold and read before the first load. It
 * is what [WebProxyRouting] falls back on when the pool isn't loaded in time — TDLib starts on a
 * background thread and `getProxies` waits for it, so on a slow device (or when that first call
 * fails) a cold wake for the guest notify worker could otherwise send t.me direct while a SOCKS5
 * proxy is set because t.me is blocked. A failed load is retried on the next connection-state
 * change while the pool is still unloaded — never on a timer.
 */
class ProxyRepository(
    private val sender: TdSender,
    private val connection: StateFlow<ConnectionStatus>,
    private val userMessages: UserMessageBus,
    private val scope: CoroutineScope,
    private val res: StringResolver,
    private val webHoldStore: ProxyWebHoldStore = ProxyWebHoldStore.InMemory(),
) {
    private val _state = MutableStateFlow(ProxyPoolUiState())
    val state: StateFlow<ProxyPoolUiState> = _state.asStateFlow()

    private val _webHoldProxyId = MutableStateFlow<Int?>(null)

    /**
     * The proxy an automatic switch enabled while holding the app's HTTPS (see class KDoc), or
     * null. Read before the pool's first load, so [state] never reports `loaded` without it.
     */
    val webHoldProxyId: StateFlow<Int?> = _webHoldProxyId.asStateFlow()

    private val _webRouteProxied = MutableStateFlow<Boolean?>(null)

    /**
     * Whether the last loaded pool routed the app's HTTPS through a proxy or held it
     * ([ProxyPoolUiState.webRoute] other than [WebProxyRoute.Direct]); null until the persisted
     * value is read, or when nothing was ever recorded. Restored before the pool's first load,
     * then follows every rebuild (and every hold change), so disabling or removing every proxy
     * clears it. See the class KDoc.
     */
    val webRouteProxied: StateFlow<Boolean?> = _webRouteProxied.asStateFlow()

    @Volatile
    private var rawProxies: List<TdApi.AddedProxy> = emptyList()
    private val health = ConcurrentHashMap<Int, ProxyHealth>()

    /**
     * What the failover watchdog is guarding: the enabled proxy id plus a generation bumped on
     * every enable. The watchdog keys on `(connection, watchKey)` rather than on [connection]
     * alone because [ConnectionStatus] is a deduplicating [StateFlow]: a cold start begins in
     * Connecting BEFORE [refresh] has loaded the pool (the watchdog saw no active proxy and
     * never armed), and a switch to a second dead proxy leaves the status at Connecting (no
     * re-emission, so the new proxy was never re-checked). A changed key re-arms the timer.
     */
    private data class WatchKey(val activeId: Int?, val generation: Int)

    private val watchKey = MutableStateFlow(WatchKey(activeId = null, generation = 0))

    /** Proxies tried-and-stalled in the current failover cycle. Reset on a healthy connection. */
    private val failedThisCycle: MutableSet<Int> = java.util.Collections.synchronizedSet(mutableSetOf())

    init {
        scope.launch {
            _webHoldProxyId.value = runCatching { webHoldStore.read() }
                .getOrElse { it.rethrowIfCancellation(); null }
            _webRouteProxied.value = runCatching { webHoldStore.readRouteProxied() }
                .getOrElse { it.rethrowIfCancellation(); null }
            // Started only after the read, so the first loaded pool can't be overwritten by it.
            launch { recordWebRoute() }
            refresh()
            // A failed first load (TDLib still starting, a send timeout) is retried on the next
            // connection-state change — TDLib is up by then. No timer, no loop once loaded.
            connection.collect { if (!_state.value.loaded) refresh() }
        }
        scope.launch { runFailoverWatchdog() }
    }

    // ── Pool reads ──────────────────────────────────────────────────────────────────────────

    /**
     * Reload the pool from TDLib. [rearmWatchdog] (set after an enable) bumps the [WatchKey]
     * generation so the watchdog restarts its stall timer even when the active id is unchanged.
     * The key update is the LAST statement on purpose: when called from inside the watchdog's
     * `collectLatest` block, the key change cancels that block, so nothing may suspend after it.
     */
    suspend fun refresh(rearmWatchdog: Boolean = false, beforeRearm: suspend () -> Unit = {}) {
        val result = runCatching { sender.send(TdApi.GetProxies()) }
            .getOrElse { it.rethrowIfCancellation(); null }
        if (result != null) {
            rawProxies = result.proxies?.toList().orEmpty()
            rebuild()
        }
        beforeRearm()
        val activeId = rawProxies.firstOrNull { it.isEnabled }?.id
        watchKey.update {
            WatchKey(activeId = activeId, generation = if (rearmWatchdog) it.generation + 1 else it.generation)
        }
    }

    /** Keeps [webRouteProxied] and its persisted copy in step with every loaded pool. */
    private suspend fun recordWebRoute() {
        combine(_state, _webHoldProxyId) { pool, held -> pool to held }
            .filter { (pool, _) -> pool.loaded }
            .map { (pool, held) -> pool.webRoute(held) != WebProxyRoute.Direct }
            .distinctUntilChanged()
            .collect { proxied ->
                if (_webRouteProxied.value == proxied) return@collect
                _webRouteProxied.value = proxied
                runCatching { webHoldStore.writeRouteProxied(proxied) }
                    .onFailure {
                        if (it is CancellationException) throw it
                        Log.w(TAG, "persisting the web route failed", it)
                    }
            }
    }

    private fun rebuild() {
        _state.value = ProxyPoolUiState(
            entries = rawProxies
                .map { it.toUi(health[it.id] ?: ProxyHealth.Unknown) }
                .toPersistentList(),
            loaded = true,
        )
    }

    // ── Add ─────────────────────────────────────────────────────────────────────────────────

    /** Add from a pasted Telegram proxy link. Parsing is delegated entirely to TDLib. */
    suspend fun addFromLink(link: String): AddResult {
        val type = runCatching { sender.send(TdApi.GetInternalLinkType(link.trim())) }
            .getOrElse { it.rethrowIfCancellation(); return AddResult.Error(genericError()) }
        val proxy = (type as? TdApi.InternalLinkTypeProxy)?.proxy ?: return AddResult.NotAProxyLink
        return addProxy(proxy, enable = rawProxies.isEmpty())
    }

    /** Add from manually-entered fields. */
    suspend fun addManual(draft: ProxyDraft, enable: Boolean): AddResult =
        addProxy(draft.toTdProxy(), enable)

    private suspend fun addProxy(proxy: TdApi.Proxy, enable: Boolean): AddResult =
        try {
            // TDLib 1.8.66 added a `comment` arg to AddProxy (and returns AddedProxy now,
            // which we discard); null comment preserves the prior behaviour.
            if (enable) setWebHold(null)
            sender.send(TdApi.AddProxy(proxy, enable, null))
            if (enable) failedThisCycle.clear()
            refresh()
            AddResult.Success
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (e !is TdClient.TdException) Log.w(TAG, "addProxy failed", e)
            AddResult.Error(genericError())
        }

    // ── Mutations ───────────────────────────────────────────────────────────────────────────

    /** User-driven activation — resets the failover cycle. */
    suspend fun enable(id: Int) {
        failedThisCycle.clear()
        // Released only once TDLib has switched: until then the held proxy is still the enabled
        // one, and releasing first would route the app's HTTPS direct in between.
        sendEnable(id) { setWebHold(null) }
    }

    /** Master toggle off → direct connection (the only path to "no proxy"; failover never does this). */
    suspend fun disableProxy() {
        failedThisCycle.clear()
        setWebHold(null)
        runCatching { sender.send(TdApi.DisableProxy()) }
            .onFailure { it.rethrowIfCancellation() }
        refresh()
    }

    suspend fun remove(id: Int) {
        if (_webHoldProxyId.value == id) setWebHold(null)
        runCatching { sender.send(TdApi.RemoveProxy(id)) }
            .onFailure { it.rethrowIfCancellation() }
        health.remove(id)
        refresh()
    }

    private suspend fun sendEnable(id: Int, afterEnable: suspend () -> Unit = {}) {
        runCatching { sender.send(TdApi.EnableProxy(id)) }
            .onFailure { it.rethrowIfCancellation() }
        // Re-arm the watchdog even when the id is unchanged (RetryCycle re-enables the pool
        // head, which may be the proxy that just stalled) — see [WatchKey]. [afterEnable] runs
        // on the reloaded pool, before the re-arm, which may cancel the watchdog's own block.
        refresh(rearmWatchdog = true, beforeRearm = afterEnable)
    }

    // ── Reachability probes ─────────────────────────────────────────────────────────────────

    /** Ping an already-added proxy and fold the latency into its [ProxyHealth]. */
    suspend fun ping(id: Int): TestResult {
        val entry = _state.value.entries.firstOrNull { it.id == id }
            ?: return TestResult.Error(genericError())
        setHealth(id, ProxyHealth.Checking)
        return runCatching { sender.send(TdApi.PingProxy(entry.toTdProxy())) }
            .fold(
                onSuccess = { secs ->
                    val ms = (secs.seconds * 1000).toLong().coerceAtLeast(0)
                    setHealth(id, ProxyHealth.Reachable(ms))
                    TestResult.Ok(ms)
                },
                onFailure = {
                    it.rethrowIfCancellation()
                    setHealth(id, ProxyHealth.Unreachable)
                    TestResult.Error(genericError())
                },
            )
    }

    /** Validate a not-yet-added proxy against a Telegram DC. */
    suspend fun test(draft: ProxyDraft): TestResult =
        runCatching { sender.send(TdApi.TestProxy(draft.toTdProxy(), TEST_DC_ID, TEST_TIMEOUT_S)) }
            .fold(
                onSuccess = { TestResult.Ok(0L) },
                onFailure = { it.rethrowIfCancellation(); TestResult.Error(genericError()) },
            )

    /**
     * Set or release the web-traffic hold. Set BEFORE the matching `enableProxy` and released
     * AFTER it, so the pool never shows a non-web proxy enabled without a hold (which would route
     * direct) — see [ProxyPoolUiState.webRoute].
     */
    private suspend fun setWebHold(proxyId: Int?) {
        if (_webHoldProxyId.value == proxyId) return
        _webHoldProxyId.value = proxyId
        runCatching { webHoldStore.write(proxyId) }
            .onFailure {
                if (it is CancellationException) throw it
                Log.w(TAG, "persisting the web-traffic hold failed", it)
            }
    }

    private fun setHealth(id: Int, value: ProxyHealth) {
        health[id] = value
        rebuild()
    }

    // ── Failover watchdog ───────────────────────────────────────────────────────────────────

    /**
     * Reactive half of failover. `collectLatest` cancels the pending stall timer the instant the
     * connection state changes, so a proxy that reaches Ready inside the window is never failed.
     * It also restarts the timer whenever [watchKey] changes — the pool finished loading, or a
     * proxy was (re-)enabled — so every proxy gets its own stall window (see [WatchKey]).
     */
    private suspend fun runFailoverWatchdog() {
        combine(connection, watchKey) { status, key -> status to key }.collectLatest { (status, key) ->
            val activeId = key.activeId ?: return@collectLatest
            when (status) {
                ConnectionStatus.Ready -> {
                    failedThisCycle.clear()
                    scope.launch { runCatching { ping(activeId) }.onFailure { it.rethrowIfCancellation() } }
                }
                ConnectionStatus.Updating -> failedThisCycle.clear()
                ConnectionStatus.WaitingForNetwork -> Unit // offline — not the proxy's fault
                ConnectionStatus.Connecting -> {
                    delay(PROXY_WATCHDOG_MS)
                    onProxyStall(activeId)
                }
            }
        }
    }

    private suspend fun onProxyStall(stalledId: Int) {
        val ordered = rawProxies.map { it.id }
        if (ordered.size <= 1) {
            // Nothing to rotate to — keep retrying (TDLib already does) and just say so.
            userMessages.post(res.getString(R.string.proxy_trouble), UserMessageBus.Severity.Warning)
            return
        }
        failedThisCycle.add(stalledId)
        val webCapable = rawProxies
            .filter { it.proxy?.type?.toKind()?.carriesWebTraffic() == true }
            .mapTo(mutableSetOf()) { it.id }
        // The app's HTTPS was riding the pool: the stalled proxy carried it, or an earlier
        // automatic switch is already holding it.
        val webExpected = stalledId in webCapable || _webHoldProxyId.value != null
        when (val action = decideFailover(ordered, failedThisCycle.toSet(), webCapable, webExpected)) {
            is FailoverAction.SwitchTo -> {
                Log.w(TAG, "Proxy $stalledId stalled; switching to ${action.proxyId} (hold web: ${action.holdWebTraffic})")
                setHealth(stalledId, ProxyHealth.Unreachable)
                switchAutomatically(action)
            }
            FailoverAction.RetryCycle -> {
                Log.w(TAG, "All proxies stalled; backing off then retrying the pool")
                failedThisCycle.clear()
                userMessages.post(res.getString(R.string.proxy_all_unreachable), UserMessageBus.Severity.Warning)
                delay(PROXY_RETRY_BACKOFF_MS)
                // Same preference as a single switch: from the top, web-capable first if needed.
                val restart = decideFailover(ordered, emptySet(), webCapable, webExpected)
                if (restart is FailoverAction.SwitchTo) switchAutomatically(restart, announce = false)
            }
        }
    }

    /**
     * Failover's enable. A new hold is set BEFORE TDLib switches (see [setWebHold]); an existing
     * hold is released only AFTER the reloaded pool shows a web-capable proxy enabled — released
     * first, the held non-web proxy would still be enabled without its hold and the app's HTTPS
     * would go direct, for good if the enable failed.
     */
    private suspend fun switchAutomatically(action: FailoverAction.SwitchTo, announce: Boolean = true) {
        val wasHeld = _webHoldProxyId.value != null
        if (action.holdWebTraffic) setWebHold(action.proxyId)
        when {
            action.holdWebTraffic && !wasHeld ->
                userMessages.post(res.getString(R.string.proxy_web_traffic_held), UserMessageBus.Severity.Warning)
            announce ->
                userMessages.post(res.getString(R.string.proxy_switching), UserMessageBus.Severity.Info)
        }
        sendEnable(action.proxyId) {
            if (!action.holdWebTraffic && wasHeld && _state.value.enabledCarriesWebTraffic()) setWebHold(null)
        }
    }

    private fun ProxyPoolUiState.enabledCarriesWebTraffic(): Boolean =
        entries.firstOrNull { it.isEnabled }?.kind?.carriesWebTraffic() == true

    private fun genericError(): String = res.getString(R.string.proxy_error_generic)

    private fun Throwable.rethrowIfCancellation() {
        if (this is CancellationException) throw this
        if (this !is TdClient.TdException) Log.w(TAG, "proxy op failed", this)
    }

    private companion object {
        const val TAG = "ProxyRepository"

        /** A healthy proxy reaches Ready well inside this; a stall past it triggers failover. */
        const val PROXY_WATCHDOG_MS = 12_000L

        /** Pause after the whole pool failed before retrying from the top (avoids a tight loop). */
        const val PROXY_RETRY_BACKOFF_MS = 8_000L

        /** Telegram has DCs 1–5; 2 is a safe default target for a reachability test. */
        const val TEST_DC_ID = 2
        const val TEST_TIMEOUT_S = 10.0
    }
}
