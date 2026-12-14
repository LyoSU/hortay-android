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
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Locks that proxy mutations belong to the repository: cancelling the caller (the Proxy screen
 * leaving composition) after TDLib applied `enableProxy` still republishes the pool, and a pool
 * that can't be re-read after a mutation holds the app's HTTPS until a later load succeeds.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProxyRepositoryMutationTest {

    private val repoScope = CoroutineScope(UnconfinedTestDispatcher())
    private val callerScope = CoroutineScope(UnconfinedTestDispatcher())
    private val connection = MutableStateFlow(ConnectionStatus.WaitingForNetwork)
    private val sender = FakeTdSender()

    @AfterEach
    fun tearDown() {
        callerScope.cancel()
        repoScope.cancel()
    }

    private fun repository() = ProxyRepository(
        sender = sender,
        connection = connection,
        userMessages = UserMessageBus(),
        scope = repoScope,
        res = FakeStrings,
    )

    private fun socks(enabled: Boolean) =
        TdApi.AddedProxy(1, 0, enabled, null, TdApi.Proxy("proxy.example", 1080, TdApi.ProxyTypeSocks5("", "")))

    @Test
    fun `cancelling the caller mid-enable still republishes the pool`() {
        var socksEnabled = false
        sender.onAny("GetProxies") { TdApi.AddedProxies(arrayOf(socks(socksEnabled))) }
        val enableReached = CompletableDeferred<Unit>()
        val enableAnswer = CompletableDeferred<Unit>()
        sender.onAnySuspending("EnableProxy") {
            socksEnabled = true // TDLib applied it; the answer is still on its way.
            enableReached.complete(Unit)
            enableAnswer.await()
            TdApi.Ok()
        }
        val repo = repository()
        assertEquals(WebProxyRoute.Direct, repo.state.value.webRoute())

        val caller = callerScope.launch { repo.enable(1) }
        assertTrue(enableReached.isCompleted)
        caller.cancel()
        enableAnswer.complete(Unit)

        assertTrue(repo.state.value.webRoute() is WebProxyRoute.Socks5, "${repo.state.value}")
    }

    @Test
    fun `a failed reload after a mutation holds web traffic until a load succeeds`() {
        var socksEnabled = false
        var reloadFails = false
        sender.onAny("GetProxies") {
            if (reloadFails) TdApi.Error(500, "TIMEOUT") else TdApi.AddedProxies(arrayOf(socks(socksEnabled)))
        }
        sender.onAny("EnableProxy") {
            socksEnabled = true
            reloadFails = true
            TdApi.Ok()
        }
        val repo = repository()
        assertEquals(WebProxyRoute.Direct, repo.state.value.webRoute())

        callerScope.launch { repo.enable(1) }
        assertTrue(repo.state.value.stale)
        assertEquals(WebProxyRoute.Blocked, repo.state.value.webRoute())

        reloadFails = false
        connection.value = ConnectionStatus.Connecting
        assertFalse(repo.state.value.stale)
        assertTrue(repo.state.value.webRoute() is WebProxyRoute.Socks5, "${repo.state.value}")
    }
}
