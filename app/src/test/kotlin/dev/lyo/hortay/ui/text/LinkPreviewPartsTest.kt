package dev.lyo.hortay.ui.text

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Pins that the masked-link confirmation shows the whole authority it will open: the full
 * host (`www.` kept), a non-default port, userinfo, and punycode for internationalised names.
 */
class LinkPreviewPartsTest {

    private fun hostOf(url: String) = linkPreviewParts(url)?.hostPort

    @Test
    fun `www is kept and host is lowercased only`() {
        assertEquals("www.bank.example", hostOf("https://WWW.Bank.Example/login"))
    }

    @Test
    fun `non-default port is shown, default port is not`() {
        assertEquals("bank.example:8443", hostOf("https://bank.example:8443/x"))
        assertEquals("bank.example", hostOf("https://bank.example:443/x"))
        assertEquals("bank.example", hostOf("http://bank.example:80/"))
        assertEquals("bank.example:443", hostOf("http://bank.example:443/"))
        assertEquals("[::1]:8080", hostOf("http://[::1]:8080/"))
    }

    @Test
    fun `userinfo is shown before the real host`() {
        val parts = linkPreviewParts("https://bank.example@evil.example/login")!!
        assertEquals("bank.example@", parts.userInfo)
        assertEquals("evil.example", parts.hostPort)
    }

    @Test
    fun `long userinfo is shortened from its start, host never`() {
        val parts = linkPreviewParts("https://" + "a".repeat(80) + "-bank.example@evil.example/")!!
        assertEquals("…" + ("a".repeat(80) + "-bank.example").takeLast(24) + "@", parts.userInfo)
        assertEquals("evil.example", parts.hostPort)
    }

    @Test
    fun `internationalised and percent-encoded hosts show their ascii form`() {
        assertEquals("xn--pypal-4ve.com", hostOf("https://pаypal.com/")) // Cyrillic а
        assertEquals("xn--pypal-4ve.com", hostOf("https://xn--pypal-4ve.com/"))
        assertEquals("evil.example", hostOf("https://%65vil.example/"))
    }

    @Test
    fun `backslash ends the authority and control characters are dropped, as in a browser`() {
        assertEquals("evil.example", hostOf("""https://evil.example\@t.me/x"""))
        assertEquals("evil.example", hostOf("https://evil.\texample/"))
    }

    @Test
    fun `only the tail is truncated`() {
        val host = "very-long-subdomain.of-a-very-long-host-name.example.com"
        val parts = linkPreviewParts("https://$host/" + "p".repeat(200))!!
        assertEquals(host, parts.hostPort)
        assertTrue(parts.tail.endsWith("…"))
    }

    @Test
    fun `opaque urls have no authority`() {
        assertNull(linkPreviewParts("mailto:press@example.com"))
        assertNull(linkPreviewParts("tel:+380000000"))
        assertNull(linkPreviewParts("not a url"))
    }
}
