package dev.lyo.hortay.ui.timeline

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Pins when a link-preview card shows its host and asks before opening. */
class WebPreviewDestinationTest {

    @Test
    fun `site name that names the host opens directly and still shows the host`() {
        val d = webPreviewDestination("https://www.youtube.com/watch?v=1", "YouTube", "youtube.com/watch?v=1")
        assertEquals("YouTube", d.label)
        assertEquals("www.youtube.com", d.hostLine)
        assertFalse(d.needsConfirm)
        assertFalse(webPreviewDestination("https://news.bbc.co.uk/a", "BBC News", "").needsConfirm)
        assertFalse(webPreviewDestination("https://en.wikipedia.org/wiki/X", "Wikipedia", "").needsConfirm)
    }

    @Test
    fun `site name of another brand asks first`() {
        assertTrue(webPreviewDestination("https://paypal-secure.example/login", "PayPal", "").needsConfirm)
        assertTrue(webPreviewDestination("https://evil.example/", "paypal.com", "").needsConfirm)
    }

    @Test
    fun `a short host label inside a brand name asks first`() {
        assertTrue(webPreviewDestination("https://pay.example/login", "PayPal", "").needsConfirm)
        assertTrue(webPreviewDestination("https://app.example/", "Apple", "").needsConfirm)
        assertTrue(webPreviewDestination("https://goo.example/", "Google", "").needsConfirm)
    }

    @Test
    fun `the host label as a whole name or one of its words matches`() {
        assertTrue(siteNameMatchesHost("The Guardian", "www.theguardian.com"))
        assertTrue(siteNameMatchesHost("BBC News", "news.bbc.co.uk"))
        assertTrue(siteNameMatchesHost("Wikipedia, the free encyclopedia", "en.wikipedia.org"))
        assertFalse(siteNameMatchesHost("PayPal", "pay.example"))
    }

    @Test
    fun `two sites on shared hosting are not the same site`() {
        assertTrue(webPreviewDestination("https://evil.github.io/", "bank.github.io", "").needsConfirm)
        assertFalse(siteNameMatchesHost("https://shop.example.com/x", "blog.example.com"))
    }

    @Test
    fun `domain-shaped site name matches its host, a subdomain or a parent`() {
        assertTrue(siteNameMatchesHost("bank.github.io", "bank.github.io"))
        assertTrue(siteNameMatchesHost("bbc.co.uk", "news.bbc.co.uk"))
        assertTrue(siteNameMatchesHost("www.bbc.co.uk", "news.bbc.co.uk:8443"))
        assertTrue(siteNameMatchesHost("en.wikipedia.org", "wikipedia.org"))
        assertFalse(siteNameMatchesHost("example.com", "notexample.com"))
    }

    @Test
    fun `www differs from the bare domain in name only`() {
        val d = webPreviewDestination("https://www.example.com/x", "example.com", "")
        assertFalse(d.needsConfirm)
        assertNull(d.hostLine)
    }

    @Test
    fun `without a site name the label is the destination host`() {
        val d = webPreviewDestination("https://example.com:8443/x", "", "example.com/x")
        assertEquals("example.com:8443", d.label)
        assertNull(d.hostLine)
        assertFalse(d.needsConfirm)
    }

    @Test
    fun `userinfo or an ambiguous authority always asks`() {
        assertTrue(webPreviewDestination("https://bank.example@evil.example/", "", "").needsConfirm)
        val ambiguous = webPreviewDestination("""https://evil.example\@t.me/x""", "", "")
        assertTrue(ambiguous.needsConfirm)
        assertEquals("evil.example", ambiguous.host)
    }

    @Test
    fun `registrable domain approximation`() {
        assertEquals("bbc.co.uk", registrableDomain("news.bbc.co.uk"))
        assertEquals("pravda.com.ua", registrableDomain("www.pravda.com.ua"))
        assertEquals("wikipedia.org", registrableDomain("en.wikipedia.org"))
        assertEquals("10.0.0.1", registrableDomain("10.0.0.1"))
    }
}
