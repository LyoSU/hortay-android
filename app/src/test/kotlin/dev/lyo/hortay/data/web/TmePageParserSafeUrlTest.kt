package dev.lyo.hortay.data.web

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Guest-mode media URLs are loaded without a tap, so [TmePageParser.isSafeHttpsUrl] must
 * refuse anything that would make the phone reach into its own network: IP literals in
 * every form a loader accepts, local names and explicit ports. Public hosts of any name
 * still pass — the gate is deliberately not an allowlist.
 */
class TmePageParserSafeUrlTest {

    @Test
    fun `public https hosts pass`() {
        listOf(
            "https://cdn4.telesco.pe/file/abc.jpg",
            "https://cdn1.cdn-telegram.org/file/x.jpg?token=1",
            "https://example.com",
            "https://EXAMPLE.com/a#b",
            "https://images.example.co.uk./x.png",
            "https://xn--80ak6aa92e.com/x.png",
        ).forEach { assertTrue(TmePageParser.isSafeHttpsUrl(it), it) }
    }

    @Test
    fun `ip literals are refused`() {
        listOf(
            "https://127.0.0.1/x.jpg",
            "https://192.168.1.1/x.jpg",
            "https://10.0.0.1./x.jpg",
            "https://127.1/x.jpg",
            "https://0x7f.1/x.jpg",
            "https://2130706433/x.jpg",
            "https://[::1]/x.jpg",
            "https://[fe80::1%25wlan0]/x.jpg",
            "https://127%2E0%2E0%2E1/x.jpg",
            "https://１２７.０.０.１/x.jpg",
        ).forEach { assertFalse(TmePageParser.isSafeHttpsUrl(it), it) }
    }

    @Test
    fun `local names and single labels are refused`() {
        listOf(
            "https://localhost/x.jpg",
            "https://LOCALHOST./x.jpg",
            "https://api.localhost/x.jpg",
            "https://printer.local/x.jpg",
            "https://router/x.jpg",
        ).forEach { assertFalse(TmePageParser.isSafeHttpsUrl(it), it) }
    }

    @Test
    fun `explicit ports are refused, even the default one`() {
        listOf(
            "https://example.com:8443/x.jpg",
            "https://example.com:443/x.jpg",
            "https://example.com:/x.jpg",
        ).forEach { assertFalse(TmePageParser.isSafeHttpsUrl(it), it) }
    }

    @Test
    fun `earlier gates still hold`() {
        listOf(
            "http://example.com/x.jpg",
            "file:///sdcard/x.jpg",
            "https://user@example.com/x.jpg",
            """https://example.com\@evil.example/x.jpg""",
            "https://example.com/a b.jpg",
            "https:///x.jpg",
            "https://.example.com/x.jpg",
            "https://example..com/x.jpg",
        ).forEach { assertFalse(TmePageParser.isSafeHttpsUrl(it), it) }
    }
}
