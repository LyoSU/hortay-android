package dev.lyo.hortay.ui.web

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ExplicitTelegramReferenceTest {

    @Test
    fun `links and handles are explicit references`() {
        listOf(
            "t.me/durov",
            "https://t.me/durov",
            "http://t.me/s/durov",
            "  HTTPS://T.ME/durov  ",
            "tg://resolve?domain=durov",
            "@durov",
        ).forEach { assertTrue(isExplicitTelegramReference(it), it) }
    }

    @Test
    fun `a bare word is not, whatever its shape`() {
        listOf("durov", "hunter2pass", "John_Smith", "notat.me/durov", "").forEach {
            assertFalse(isExplicitTelegramReference(it), it)
        }
    }
}
