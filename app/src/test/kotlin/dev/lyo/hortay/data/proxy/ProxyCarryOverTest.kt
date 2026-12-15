package dev.lyo.hortay.data.proxy

import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Locks that the proxy pool a logout destroys comes back to the next client: every proxy type
 * with its credentials, in order, with the same one enabled, and that a copy is dropped once
 * restored.
 */
class ProxyCarryOverTest {

    private fun added(id: Int, enabled: Boolean, type: TdApi.ProxyType, server: String = "10.0.0.$id") =
        TdApi.AddedProxy(id, 0, enabled, "c$id", TdApi.Proxy(server, 1000 + id, type))

    private val pool = listOf(
        added(1, enabled = false, TdApi.ProxyTypeSocks5("user", "pass")),
        added(2, enabled = true, TdApi.ProxyTypeMtproto("ee00ff")),
        added(3, enabled = false, TdApi.ProxyTypeHttp("u", "p", true)),
        added(4, enabled = false, TdApi.ProxyTypeWeb("relay", "dd11")),
    )

    @Test
    fun `a captured pool is restored in order with the same proxy enabled`() {
        val carryOver = ProxyPoolCarryOver(ProxyCarryOverStore.InMemory())
        carryOver.capture(pool)

        val requests = carryOver.restoreRequests()

        assertEquals(listOf("10.0.0.1", "10.0.0.2", "10.0.0.3", "10.0.0.4"), requests.map { it.proxy.server })
        assertEquals(listOf(false, true, false, false), requests.map { it.enable })
        assertEquals(listOf("c1", "c2", "c3", "c4"), requests.map { it.comment })
        val socks = requests[0].proxy.type as TdApi.ProxyTypeSocks5
        assertEquals("user" to "pass", socks.username to socks.password)
        assertEquals("ee00ff", (requests[1].proxy.type as TdApi.ProxyTypeMtproto).secret)
        assertTrue((requests[2].proxy.type as TdApi.ProxyTypeHttp).httpOnly)
        val web = requests[3].proxy.type as TdApi.ProxyTypeWeb
        assertEquals("relay" to "dd11", web.path to web.secret)
        assertEquals(1002, requests[1].proxy.port)
    }

    @Test
    fun `restored drops the copy`() {
        val carryOver = ProxyPoolCarryOver(ProxyCarryOverStore.InMemory())
        carryOver.capture(pool)
        carryOver.restored()
        assertTrue(carryOver.restoreRequests().isEmpty())
    }

    @Test
    fun `a logout TDLib starts itself falls back to the remembered pool`() {
        val carryOver = ProxyPoolCarryOver(ProxyCarryOverStore.InMemory())
        carryOver.remember(pool.take(1))
        carryOver.captureIfNone()
        assertEquals(listOf("10.0.0.1"), carryOver.restoreRequests().map { it.proxy.server })
    }

    @Test
    fun `captureIfNone keeps a fresher copy already taken`() {
        val carryOver = ProxyPoolCarryOver(ProxyCarryOverStore.InMemory())
        carryOver.remember(pool.take(1))
        carryOver.capture(pool)
        carryOver.captureIfNone()
        assertEquals(4, carryOver.restoreRequests().size)
    }

    @Test
    fun `an empty pool leaves nothing to restore`() {
        val carryOver = ProxyPoolCarryOver(ProxyCarryOverStore.InMemory())
        carryOver.capture(pool)
        carryOver.capture(emptyList())
        assertTrue(carryOver.restoreRequests().isEmpty())
    }

    @Test
    fun `only the first enabled entry is added enabled`() {
        val carried = listOf(
            CarriedProxy("a", 1, "socks5", enabled = true),
            CarriedProxy("b", 2, "socks5", enabled = true),
        )
        assertEquals(listOf(true, false), carriedRestoreRequests(carried).map { it.enable })
    }

    @Test
    fun `an unknown type is skipped`() {
        assertNull(CarriedProxy("a", 1, "future").toTdProxy())
        assertTrue(carriedRestoreRequests(listOf(CarriedProxy("a", 1, "future"))).isEmpty())
    }

    @Test
    fun `the file store survives a new instance and is deleted on clear`(@TempDir dir: File) {
        val file = File(dir, FileProxyCarryOverStore.FILE_NAME)
        ProxyPoolCarryOver(FileProxyCarryOverStore { file }).capture(pool)
        assertTrue(file.exists())

        val next = ProxyPoolCarryOver(FileProxyCarryOverStore { file })
        assertEquals(4, next.restoreRequests().size)
        next.restored()
        assertFalse(file.exists())
    }
}
