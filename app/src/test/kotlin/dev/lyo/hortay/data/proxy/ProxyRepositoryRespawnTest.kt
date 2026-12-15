package dev.lyo.hortay.data.proxy

import dev.lyo.hortay.data.ConnectionStatus
import dev.lyo.hortay.data.FakeStrings
import dev.lyo.hortay.data.FakeTdSender
import dev.lyo.hortay.data.UserMessageBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Locks the respawn after a logout: until TDLib's new client has the carried pool back, the
 * app's HTTPS is held and no empty answer is published as the pool; once reconciled the pool is
 * re-read and the route follows it again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProxyRepositoryRespawnTest {

    private val scope = CoroutineScope(UnconfinedTestDispatcher())
    private val connection = MutableStateFlow(ConnectionStatus.Ready)
    private val sender = FakeTdSender()
    private val epoch = MutableStateFlow(ProxyPoolEpoch(generation = 1, reconciled = true))
    private val carryOver = ProxyPoolCarryOver(ProxyCarryOverStore.InMemory())

    @AfterEach
    fun tearDown() = scope.cancel()

    private fun socks(id: Int) =
        TdApi.AddedProxy(id, 0, true, null, TdApi.Proxy("proxy.example", 1080, TdApi.ProxyTypeSocks5("", "")))

    private fun repository() = ProxyRepository(
        sender = sender,
        connection = connection,
        userMessages = UserMessageBus(),
        scope = scope,
        res = FakeStrings,
        poolEpoch = epoch,
        carryOver = carryOver,
    )

    @Test
    fun `web traffic is held from the respawn until the new client is reconciled`() {
        var proxies = arrayOf(socks(1))
        sender.onAny("GetProxies") { TdApi.AddedProxies(proxies) }
        sender.onAny("PingProxy") { TdApi.Seconds(0.1) }
        val repo = repository()
        assertTrue(repo.state.value.webRoute() is WebProxyRoute.Socks5)

        // Logout: the old client is gone, the new one answers with an empty pool for now.
        proxies = emptyArray()
        epoch.value = ProxyPoolEpoch(generation = 2, reconciled = false)
        assertEquals(WebProxyRoute.Blocked, repo.state.value.webRoute())

        // A reload in between (a connection change) must not publish that empty pool.
        connection.value = ConnectionStatus.Connecting
        assertEquals(WebProxyRoute.Blocked, repo.state.value.webRoute())

        // The carried pool is back under a new id; reconciliation re-reads it.
        proxies = arrayOf(socks(7))
        epoch.value = ProxyPoolEpoch(generation = 2, reconciled = true)
        assertFalse(repo.state.value.stale)
        assertEquals(7, repo.state.value.entries.single().id)
        assertTrue(repo.state.value.webRoute() is WebProxyRoute.Socks5, "${repo.state.value}")
    }

    @Test
    fun `every loaded pool is remembered for a logout TDLib starts itself`() {
        sender.onAny("GetProxies") { TdApi.AddedProxies(arrayOf(socks(1))) }
        sender.onAny("PingProxy") { TdApi.Seconds(0.1) }
        repository()

        carryOver.captureIfNone()
        assertEquals(listOf("proxy.example"), carryOver.restoreRequests().map { it.proxy.server })
    }

    @Test
    fun `a failed re-read after the respawn keeps the web hold`() {
        val store = ProxyWebHoldStore.InMemory()
        kotlinx.coroutines.runBlocking { store.write(HELD_ID) }
        // Cold start with TDLib not answering yet: the reconciled client's re-read fails, so
        // the pool is still empty and must not be read as "no proxy enabled, release the hold".
        sender.onAny("GetProxies") { TdApi.Error(500, "Request aborted") }
        val repo = ProxyRepository(
            sender = sender,
            connection = connection,
            userMessages = UserMessageBus(),
            scope = scope,
            res = FakeStrings,
            webHoldStore = store,
            poolEpoch = epoch,
            carryOver = carryOver,
        )

        assertEquals(HELD_ID, repo.webHoldProxyId.value)
        assertEquals(HELD_ID, kotlinx.coroutines.runBlocking { store.read() })
    }

    @Test
    fun `a respawn without proxies keeps the direct route`() {
        sender.onAny("GetProxies") { TdApi.AddedProxies(emptyArray()) }
        val repo = repository()
        epoch.value = ProxyPoolEpoch(generation = 2, reconciled = false)
        assertEquals(WebProxyRoute.Direct, repo.state.value.webRoute())
    }

    private companion object {
        const val HELD_ID = 3
    }
}
