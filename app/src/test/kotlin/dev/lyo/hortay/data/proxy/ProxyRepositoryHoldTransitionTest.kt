package dev.lyo.hortay.data.proxy

import dev.lyo.hortay.data.ConnectionStatus
import dev.lyo.hortay.data.FakeStrings
import dev.lyo.hortay.data.FakeTdSender
import dev.lyo.hortay.data.UserMessageBus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Locks the web-traffic hold across an automatic failover: while the app's HTTPS is held on an
 * MTProto proxy and the watchdog moves on to a web-capable one, no route along the way may be
 * [WebProxyRoute.Direct] — neither between the hold change and TDLib's switch, nor when the
 * switch fails and the held proxy stays enabled.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProxyRepositoryHoldTransitionTest {

    private val connection = MutableStateFlow(ConnectionStatus.Connecting)
    private val sender = FakeTdSender()
    private val store = ProxyWebHoldStore.InMemory()

    private fun mtproto(enabled: Boolean) =
        TdApi.AddedProxy(MTPROTO_ID, 0, enabled, null, TdApi.Proxy("10.0.0.2", 443, TdApi.ProxyTypeMtproto("ee00")))

    private fun socks(enabled: Boolean) =
        TdApi.AddedProxy(SOCKS_ID, 0, enabled, null, TdApi.Proxy("10.0.0.1", 1080, TdApi.ProxyTypeSocks5("", "")))

    private fun runFailover(enableSucceeds: Boolean) = runTest(UnconfinedTestDispatcher()) {
        store.write(MTPROTO_ID)
        var socksEnabled = false
        sender.onAny("GetProxies") {
            TdApi.AddedProxies(arrayOf(mtproto(enabled = !socksEnabled), socks(enabled = socksEnabled)))
        }
        sender.onAny("EnableProxy") {
            if (enableSucceeds) {
                socksEnabled = true
                TdApi.Ok()
            } else {
                TdApi.Error(400, "PROXY_FAILED")
            }
        }
        sender.onAny("PingProxy") { TdApi.Seconds(0.1) }

        val repo = ProxyRepository(
            sender = sender,
            connection = connection,
            userMessages = UserMessageBus(),
            scope = backgroundScope,
            res = FakeStrings,
            webHoldStore = store,
        )
        val routes = mutableListOf<WebProxyRoute>()
        backgroundScope.launch {
            combine(repo.state, repo.webHoldProxyId) { pool, held -> pool to held }
                .collect { (pool, held) -> if (pool.loaded) routes += pool.webRoute(held) }
        }
        runCurrent()
        assertEquals(WebProxyRoute.Blocked, routes.last())

        advanceTimeBy(13_000)
        runCurrent()

        assertEquals(1, sender.rpcCount("EnableProxy"))
        assertFalse(WebProxyRoute.Direct in routes, "routes: $routes")
        if (enableSucceeds) {
            assertTrue(routes.last() is WebProxyRoute.Socks5, "routes: $routes")
            assertEquals(null, repo.webHoldProxyId.value)
        } else {
            assertEquals(WebProxyRoute.Blocked, routes.last())
            assertEquals(MTPROTO_ID, repo.webHoldProxyId.value)
        }
    }

    @Test
    fun `failover from a held proxy to a web-capable one never routes direct`() = runFailover(enableSucceeds = true)

    @Test
    fun `a failed switch keeps the hold`() = runFailover(enableSucceeds = false)

    private companion object {
        const val MTPROTO_ID = 2
        const val SOCKS_ID = 1
    }
}
