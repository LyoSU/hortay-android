package dev.lyo.hortay.data.web

import dev.lyo.hortay.data.proxy.WebProxyRoute
import dev.lyo.hortay.data.proxy.WebProxyRouting
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * Locks the public-network policy of the URL-media client: which resolved addresses count as
 * public (including the IPv6 forms that embed an IPv4 address), which hop URLs may be dialled,
 * and how the DNS wrapper treats the proxy routes (SOCKS5 placeholders and the HTTP proxy's own
 * host pass; everything else is filtered).
 */
class PublicNetworkPolicyTest {

    private fun ip(literal: String): InetAddress = InetAddress.getByName(literal)

    @Test
    fun `private, loopback, link-local and reserved IPv4 are refused`() {
        listOf(
            "0.0.0.0", "0.1.2.3", "10.0.0.1", "10.255.255.255", "100.64.0.1", "100.127.255.254",
            "127.0.0.1", "127.8.8.8", "169.254.169.254", "172.16.0.1", "172.31.255.255",
            "192.0.0.8", "192.0.2.1", "192.88.99.1", "192.168.1.1", "198.18.0.1", "198.19.255.1",
            "198.51.100.7", "203.0.113.9", "224.0.0.1", "239.255.255.250", "240.0.0.1",
            "255.255.255.255",
        ).forEach { assertFalse(PublicAddresses.isPublic(ip(it)), it) }
    }

    @Test
    fun `public IPv4 passes, including neighbours of the refused ranges`() {
        listOf(
            "1.1.1.1", "8.8.8.8", "149.154.167.99", "100.63.255.255", "100.128.0.1",
            "172.15.255.255", "172.32.0.1", "192.167.1.1", "192.169.0.1", "198.17.255.255",
            "198.20.0.1", "223.255.255.255",
        ).forEach { assertTrue(PublicAddresses.isPublic(ip(it)), it) }
    }

    @Test
    fun `private and special IPv6 are refused`() {
        listOf(
            "::", "::1", "::127.0.0.1", "::ffff:192.168.1.1", "::ffff:127.0.0.1",
            "64:ff9b::10.0.0.1", "64:ff9b:1::1", "100::1", "2001:db8::1", "2002:c0a8:0101::1",
            "fc00::1", "fd12:3456::1", "fe80::1", "febf::1", "fec0::1", "ff02::1",
        ).forEach { assertFalse(PublicAddresses.isPublic(ip(it)), it) }
    }

    @Test
    fun `public IPv6 passes, and embedded public IPv4 is judged by itself`() {
        listOf(
            "2001:4860:4860::8888", "2a00:1450:4001::200e", "2001:67c:4e8:f004::9",
            "64:ff9b::149.154.167.99", "::ffff:8.8.8.8", "2002:0808:0808::1", "2001::1",
        ).forEach { assertTrue(PublicAddresses.isPublic(ip(it)), it) }
    }

    @Test
    fun `hop URLs must be public names on the default port`() {
        listOf(
            "https://cdn4.telesco.pe/file/x.jpg",
            "https://t.me/i/emoji/1.json",
            "http://example.com/a",
            "https://objects.githubusercontent.com/x",
        ).forEach { assertTrue(PublicNetworkPolicy.isAllowedUrl(it.toHttpUrl()), it) }
        listOf(
            "https://192.168.1.1/",
            "https://[::1]/",
            "https://[fe80::1]/",
            "https://localhost/",
            "https://printer.local/",
            "https://router/",
            "https://example.com:8443/",
            "http://example.com:443/",
            "https://127.1/",
        ).forEach { assertFalse(PublicNetworkPolicy.isAllowedUrl(it.toHttpUrl()), it) }
    }

    private fun dns(vararg answers: String) = Dns { _ -> answers.map(::ip) }

    @Test
    fun `direct route drops non-public answers and fails when none is left`() {
        val wrapped = PublicNetworkPolicy.PublicOnlyDns(dns("10.0.0.1", "8.8.8.8"), route = { WebProxyRoute.Direct })
        assertEquals(listOf(ip("8.8.8.8")), wrapped.lookup("example.com"))

        val rebinding = PublicNetworkPolicy.PublicOnlyDns(dns("192.168.1.1", "::1"), route = { WebProxyRoute.Direct })
        assertThrows<UnknownHostException> { rebinding.lookup("example.com") }
    }

    @Test
    fun `socks5 placeholder for the looked-up name passes, others do not`() {
        val socks = WebProxyRoute.Socks5("proxy.example", 1080, "", "")
        val placeholder = WebProxyRouting.placeholderFor("cdn4.telesco.pe")
        val wrapped = PublicNetworkPolicy.PublicOnlyDns(Dns { listOf(placeholder) }, route = { socks })
        assertEquals(listOf(placeholder), wrapped.lookup("cdn4.telesco.pe"))

        // The same 240.x answer on the direct route is just a reserved address.
        val direct = PublicNetworkPolicy.PublicOnlyDns(Dns { listOf(placeholder) }, route = { WebProxyRoute.Direct })
        assertThrows<UnknownHostException> { direct.lookup("cdn4.telesco.pe") }
    }

    @Test
    fun `an HTTP proxy on the reader's LAN is still reachable`() {
        val http = WebProxyRoute.Http("192.168.1.5", 3128, "", "")
        val wrapped = PublicNetworkPolicy.PublicOnlyDns(dns("192.168.1.5"), route = { http })
        assertEquals(listOf(ip("192.168.1.5")), wrapped.lookup("192.168.1.5"))
        assertThrows<UnknownHostException> {
            PublicNetworkPolicy.PublicOnlyDns(dns("192.168.1.5"), route = { http }).lookup("lan.example.com")
        }
    }
}
