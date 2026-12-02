package dev.lyo.hortay.data.proxy

/**
 * Pure rotation policy for [ProxyRepository]'s failover watchdog.
 *
 * Failover is the one piece TDLib can't do for us: it drives exactly one enabled proxy and
 * retries it forever, with no notion of a pool to rotate through (and no error callback when a
 * proxy is dead — see [ProxyRepository] KDoc). So we watch the connection state and, on a stall,
 * ask this function what to switch to next. Keeping the decision pure makes the rotation testable
 * without a live TDLib client or the connection-state machine.
 */
sealed interface FailoverAction {
    /**
     * Enable this proxy next — the first one in rotation order not yet tried this cycle, or, when
     * the app's own HTTPS was riding the proxy pool, the first such one that can still carry it.
     *
     * [holdWebTraffic]: the app's HTTPS was going through a proxy (SOCKS5 / HTTP CONNECT), and the
     * only proxies left can't carry it (MTProto, HTTP-only). TDLib still switches — the signed-in
     * reader keeps Telegram — but the app's own HTTPS must not quietly fall back to the device's
     * IP: the caller holds it (fail closed, see [WebProxyRoute.Blocked]) until the reader picks a
     * proxy or failover reaches a web-capable one again.
     */
    data class SwitchTo(val proxyId: Int, val holdWebTraffic: Boolean = false) : FailoverAction

    /**
     * Every proxy in the pool failed this cycle. Caller should clear the failed set, back off,
     * and retry from the top.
     *
     * We intentionally never fall back to a *direct* connection here: a proxy user is often
     * behind censorship, where a silent direct attempt would both fail to connect and leak the
     * connection it was meant to hide. Going direct stays an explicit user action (the master
     * toggle in the UI), never an automatic consequence of a dead proxy.
     */
    data object RetryCycle : FailoverAction
}

/**
 * @param orderedProxyIds the pool in rotation order (TDLib's `getProxies` order).
 * @param failedIds proxies already tried — and failed — this cycle (the just-stalled one included).
 * @param webCapableIds proxies that can carry the app's own HTTPS ([carriesWebTraffic]). Defaults
 *   to every proxy, which is the plain pool-order rotation.
 * @param webExpected the app's HTTPS was going through the proxy pool when the stall hit: the
 *   stalled proxy carried it, or an earlier automatic switch is already holding it. Web-capable
 *   proxies are then preferred, and a switch to one that can't carry it holds web traffic.
 */
fun decideFailover(
    orderedProxyIds: List<Int>,
    failedIds: Set<Int>,
    webCapableIds: Set<Int> = orderedProxyIds.toSet(),
    webExpected: Boolean = false,
): FailoverAction {
    val remaining = orderedProxyIds.filter { it !in failedIds }
    val first = remaining.firstOrNull() ?: return FailoverAction.RetryCycle
    if (!webExpected) return FailoverAction.SwitchTo(first)
    val webCapable = remaining.firstOrNull { it in webCapableIds }
    return if (webCapable != null) {
        FailoverAction.SwitchTo(webCapable)
    } else {
        FailoverAction.SwitchTo(first, holdWebTraffic = true)
    }
}
