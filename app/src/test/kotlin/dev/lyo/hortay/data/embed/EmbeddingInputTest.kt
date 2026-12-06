package dev.lyo.hortay.data.embed

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class EmbeddingInputTest {

    @Test
    fun `links, mentions, hashtags and emoji go, words stay`() {
        val raw = "🔥🔥 Вибухи у Києві — ППО працює https://t.me/news/123 \n\n" +
            "Деталі: www.example.com/a?b=1 @kyiv_news #новини #Київ 👇👇\n t.me/s/channel"
        assertEquals("Вибухи у Києві — ППО працює\nДеталі:", EmbeddingInput.clean(raw))
    }

    @Test
    fun `email-like and in-word symbols are not mentions or hashtags`() {
        assertEquals("write to a@b.com, item C#1", EmbeddingInput.clean("write to a@b.com, item C#1"))
    }

    @Test
    fun `flags and joined emoji leave no residue`() {
        assertEquals("Ukraine wins", EmbeddingInput.clean("🇺🇦 Ukraine 👨‍👩‍👧 wins ❤️"))
    }

    @Test
    fun `the cleaning version is part of the vector signature`() {
        val sig = EmbeddingModels.MultilingualE5Small.vectorSignature
        assertEquals(true, sig.endsWith("/c${EmbeddingInput.VERSION}"))
        assertNotEquals(sig, EmbeddingModels.MultilingualE5Small.copy(maxTokens = 256).vectorSignature)
    }
}
