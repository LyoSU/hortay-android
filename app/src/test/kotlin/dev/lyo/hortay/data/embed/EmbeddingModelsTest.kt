package dev.lyo.hortay.data.embed

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EmbeddingModelsTest {

    @Test
    fun `EmbeddingGemma 2 is offered first and is the default`() {
        assertSame(EmbeddingModels.EmbeddingGemma2, EmbeddingModels.default)
        assertEquals(
            listOf(EmbeddingModels.EmbeddingGemma2, EmbeddingModels.MultilingualE5Small),
            EmbeddingModels.offered("github"),
        )
    }

    @Test
    fun `EmbeddingGemma 300M is no longer offered but still resolves by id`() {
        assertFalse(EmbeddingModels.EmbeddingGemma300m in EmbeddingModels.all)
        assertSame(EmbeddingModels.EmbeddingGemma300m, EmbeddingModels.byId("embeddinggemma-300m-q8_0"))
        assertTrue(EmbeddingModels.EmbeddingGemma300m in EmbeddingModels.legacy)
    }

    @Test
    fun `the F-Droid build lists only OSI-licensed models`() {
        assertEquals(
            listOf(EmbeddingModels.EmbeddingGemma2, EmbeddingModels.MultilingualE5Small),
            EmbeddingModels.offered("fdroid"),
        )
        assertTrue(EmbeddingModels.retired("fdroid").isEmpty())
        assertEquals(listOf(EmbeddingModels.EmbeddingGemma300m), EmbeddingModels.retired("play"))
    }

    @Test
    fun `every known model has a distinct id and file`() {
        val known = EmbeddingModels.known
        assertEquals(known.size, known.map { it.id }.toSet().size)
        assertEquals(known.size, known.map { it.fileName }.toSet().size)
        assertTrue(known.all { EmbeddingModels.byId(it.id) === it })
    }
}
