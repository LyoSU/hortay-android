package dev.lyo.hortay.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Pins the raw-string authority checks and the fallback URL builder that keep a masked
 * link from reading as t.me to android.net.Uri while the browser opens another host
 * (`https://evil.example\@t.me/somegroup`).
 */
class TelegramLinkAuthorityTest {

    @Test
    fun `backslash or at-sign in the authority is ambiguous`() {
        listOf(
            """https://evil.example\@t.me/somegroup""",
            "https://evil.example@t.me/somegroup",
            "https://t.me@evil.example/",
            """https://evil.example\t.me/x""",
            """https:\\evil.example/x""",
            """https:/\evil.example/x""",
            "https://evil.example\t@t.me/x",
            "https://t.me/x\n",
        ).forEach { assertTrue(TelegramLinkResolver.hasAmbiguousAuthority(it), it) }
    }

    @Test
    fun `plain urls and opaque schemes are not ambiguous`() {
        listOf(
            "https://t.me/durov",
            "https://t.me/durov/12?single#x",
            "https://example.com/a@b",
            "https://example.com/path?q=a@b",
            "https://example.com/#frag@x",
            """https://example.com/a\b""",
            "mailto:press@example.com",
            "tel:+380000000",
            "tg:resolve?domain=durov",
            "tg://resolve?domain=durov",
            "not a url",
        ).forEach { assertFalse(TelegramLinkResolver.hasAmbiguousAuthority(it), it) }
    }

    @Test
    fun `browser equivalent turns backslashes before the query into slashes`() {
        assertEquals(
            "https://evil.example/@t.me/somegroup",
            TelegramLinkResolver.browserEquivalentUrl("""https://evil.example\@t.me/somegroup"""),
        )
        assertEquals(
            """https://evil.example/x?q=a\b""",
            TelegramLinkResolver.browserEquivalentUrl("""https:\\evil.example\x?q=a\b"""),
        )
        assertEquals("https://evil.example/", TelegramLinkResolver.browserEquivalentUrl("https://evil.\texample/"))
        assertFalse(
            TelegramLinkResolver.hasAmbiguousAuthority(
                TelegramLinkResolver.browserEquivalentUrl("""https://evil.example\@t.me/somegroup"""),
            ),
        )
    }

    @Test
    fun `public channel fallback is rebuilt from the handle, not the tapped string`() {
        val link = DeepLink.PublicChannel("somegroup", 42, """https://evil.example\@t.me/somegroup/42""")
        assertEquals("https://t.me/somegroup/42", TelegramLinkResolver.fallbackOpenUrl(link))
        val noPost = DeepLink.PublicChannel("somegroup", null, "https://evil.example@t.me/somegroup")
        assertEquals("https://t.me/somegroup", TelegramLinkResolver.fallbackOpenUrl(noPost))
    }

    @Test
    fun `private channel and message fallbacks use the t_me c form`() {
        val channel = DeepLink.PrivateChannel(-1001234567890L, 7, """https://evil.example\@t.me/c/1234567890/7""")
        assertEquals("https://t.me/c/1234567890/7", TelegramLinkResolver.fallbackOpenUrl(channel))
        val message = DeepLink.Message(-1001234567890L, 7L shl 20, """https://evil.example\@t.me/somegroup/7""")
        assertEquals("https://t.me/c/1234567890/7", TelegramLinkResolver.fallbackOpenUrl(message))
    }

    @Test
    fun `a message link keeps its plain telegram original`() {
        val message = DeepLink.Message(-1001234567890L, 7L shl 20, "https://t.me/somegroup/7")
        assertEquals("https://t.me/somegroup/7", TelegramLinkResolver.fallbackOpenUrl(message))
    }

    @Test
    fun `basic group message with a masked original has nothing safe to open`() {
        val message = DeepLink.Message(-4242L, 7L shl 20, """https://evil.example\@t.me/somegroup/7""")
        assertNull(TelegramLinkResolver.fallbackOpenUrl(message))
    }

    @Test
    fun `invite fallback is rebuilt from the hash`() {
        val invite = DeepLink.ChatInvite("https://t.me/+AbC_d-1", """https://evil.example\@t.me/+AbC_d-1""")
        assertEquals("https://t.me/+AbC_d-1", TelegramLinkResolver.fallbackOpenUrl(invite))
        val legacy = DeepLink.ChatInvite("https://telegram.me/joinchat/XyZ", "https://telegram.me/joinchat/XyZ")
        assertEquals("https://t.me/+XyZ", TelegramLinkResolver.fallbackOpenUrl(legacy))
    }

    @Test
    fun `external links open only when the original is a plain telegram url`() {
        assertEquals(
            "https://t.me/somebot?start=x",
            TelegramLinkResolver.fallbackOpenUrl(DeepLink.External("https://t.me/somebot?start=x")),
        )
        assertEquals(
            "tg://resolve?domain=somebot&start=x",
            TelegramLinkResolver.fallbackOpenUrl(DeepLink.External("tg://resolve?domain=somebot&start=x")),
        )
        listOf(
            """https://evil.example\@t.me/somebot""",
            "https://evil.example/somebot",
            "https://t.me:8443/somebot",
            "https://user@t.me/somebot",
            "javascript:alert(1)",
        ).forEach { assertNull(TelegramLinkResolver.fallbackOpenUrl(DeepLink.External(it)), it) }
    }

    @Test
    fun `plain telegram url accepts the canonical domains only`() {
        assertTrue(TelegramLinkResolver.isPlainTelegramUrl("https://www.t.me/x"))
        assertTrue(TelegramLinkResolver.isPlainTelegramUrl("http://telegram.dog/x"))
        assertFalse(TelegramLinkResolver.isPlainTelegramUrl("https://t.me.evil.example/x"))
        assertFalse(TelegramLinkResolver.isPlainTelegramUrl("""https://t.me/x\..\y"""))
    }
}
