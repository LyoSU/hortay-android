package dev.lyo.hortay.data.proxy

import dev.lyo.hortay.data.ConnectionStatus
import dev.lyo.hortay.data.FakeStrings
import dev.lyo.hortay.data.FakeTdSender
import dev.lyo.hortay.data.UserMessageBus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Locks the cold-start routing memory [WebProxyRouting] falls back on: the persisted value is
 * restored before the pool loads, every rebuilt pool updates it (a proxy set → true, all proxies
 * off → false), and a failed first load is retried on the next connection-state change.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProxyRepositoryWebRouteTest {

    private val scope = CoroutineScope(UnconfinedTestDispatcher())
    private val connection = MutableStateFlow(ConnectionStatus.WaitingForNetwork)
    private val sender = FakeTdSender()
    private val store = ProxyWebHoldStore.InMemory()

    @AfterEach
    fun tearDown() = scope.cancel()

    private fun repository() = ProxyRepository(
        sender = sender,
        connection = connection,
        userMessages = UserMessageBus(),
        scope = scope,
        res = FakeStrings,
        webHoldStore = store,
    )

    private fun socks(enabled: Boolean) =
        TdApi.AddedProxy(1, 0, enabled, null, TdApi.Proxy("127.0.0.1", 1080, TdApi.ProxyTypeSocks5("", "")))

    private fun mtproto(enabled: Boolean) =
        TdApi.AddedProxy(2, 0, enabled, null, TdApi.Proxy("127.0.0.1", 443, TdApi.ProxyTypeMtproto("ee00")))

    @Test
    fun `the remembered route is restored before the pool loads`() {
        runBlocking { store.writeRouteProxied(true) }
        val pending = CompletableDeferred<TdApi.AddedProxies>()
        sender.onAnySuspending("GetProxies") { pending.await() }

        val repo = repository()

        assertFalse(repo.state.value.loaded)
        assertEquals(true, repo.webRouteProxied.value)
        pending.complete(TdApi.AddedProxies(arrayOf(socks(enabled = false))))
        assertEquals(false, repo.webRouteProxied.value)
    }

    @Test
    fun `every rebuilt pool updates the persisted route`() {
        var proxies = arrayOf(socks(enabled = true))
        sender.onAny("GetProxies") { TdApi.AddedProxies(proxies) }
        sender.onAny("DisableProxy") { TdApi.Ok() }

        val repo = repository()
        assertEquals(true, repo.webRouteProxied.value)
        assertEquals(true, runBlocking { store.readRouteProxied() })

        proxies = arrayOf(socks(enabled = false))
        runBlocking { repo.disableProxy() }
        assertEquals(false, repo.webRouteProxied.value)
        assertEquals(false, runBlocking { store.readRouteProxied() })
    }

    @Test
    fun `a reader-chosen mtproto proxy records the direct route`() {
        sender.onAny("GetProxies") { TdApi.AddedProxies(arrayOf(socks(enabled = false), mtproto(enabled = true))) }

        val repo = repository()

        assertEquals(false, repo.webRouteProxied.value)
        assertEquals(false, runBlocking { store.readRouteProxied() })
    }

    @Test
    fun `a failed first load is retried on the next connection change`() {
        var failing = true
        sender.onAny("GetProxies") {
            if (failing) TdApi.Error(500, "SEND_TIMEOUT") else TdApi.AddedProxies(arrayOf(socks(enabled = true)))
        }

        val repo = repository()
        assertFalse(repo.state.value.loaded)
        assertEquals(null, repo.webRouteProxied.value)
        val callsWhileFailing = sender.rpcCount("GetProxies")

        failing = false
        connection.value = ConnectionStatus.Updating

        assertTrue(repo.state.value.loaded)
        assertEquals(true, repo.webRouteProxied.value)
        assertEquals(callsWhileFailing + 1, sender.rpcCount("GetProxies"))

        // Loaded: further connection changes don't reload.
        connection.value = ConnectionStatus.WaitingForNetwork
        assertEquals(callsWhileFailing + 1, sender.rpcCount("GetProxies"))
    }
}
