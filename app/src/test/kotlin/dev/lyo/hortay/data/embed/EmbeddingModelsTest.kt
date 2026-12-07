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
            listOf(EmbeddingModels.EmbeddingGemma2, EmbeddingModels.MultilingualE5Small, EmbeddingModels.BgeM3),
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
            listOf(EmbeddingModels.EmbeddingGemma2, EmbeddingModels.MultilingualE5Small, EmbeddingModels.BgeM3),
            EmbeddingModels.offered("fdroid"),
        )
        assertTrue(EmbeddingModels.retired("fdroid").isEmpty())
        assertEquals(listOf(EmbeddingModels.EmbeddingGemma300m), EmbeddingModels.retired("play"))
    }

    @Test
    fun `BGE-M3 is pinned and is the only model with the cross-script rule`() {
        val m = EmbeddingModels.BgeM3
        assertSame(m, EmbeddingModels.byId("bge-m3-q8_0"))
        assertEquals("ggml-org/bge-m3-Q8_0-GGUF", m.repo)
        assertEquals("9eba04c5d75ba5a1595e45de734d36bef4e5cb98", m.revision)
        assertEquals("bge-m3-q8_0.gguf", m.fileName)
        assertEquals(634_553_760L, m.sizeBytes)
        assertEquals("aa473d51f451a22f0fcf39ba3330c14bed38a385712b1113440f69df4047a173", m.sha256)
        assertEquals(ModelLicense.Mit, m.license)
        assertEquals(1024, m.dimension)
        assertEquals("", m.queryPrefix)
        assertEquals(0.64f, m.storyCandidateThreshold)
        assertEquals(0.72f, m.crossScriptLinkThreshold)
        assertTrue(m.crossScriptLinkThreshold!! > m.storyCandidateThreshold, "the rule only acts on nominated pairs")
        assertTrue(EmbeddingModels.known.filter { it !== m }.all { it.crossScriptLinkThreshold == null })
    }

    @Test
    fun `every known model has a distinct id and file`() {
        val known = EmbeddingModels.known
        assertEquals(known.size, known.map { it.id }.toSet().size)
        assertEquals(known.size, known.map { it.fileName }.toSet().size)
        assertTrue(known.all { EmbeddingModels.byId(it.id) === it })
    }
}
