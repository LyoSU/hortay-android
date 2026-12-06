package dev.lyo.hortay.data.embed

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ThreadCountTest {

    @Test
    fun `cores that keep up with the fastest count, LITTLE ones do not`() {
        // Snapdragon 8 Elite: 6 performance + 2 prime cores, no LITTLE cluster.
        assertEquals(8, LlamaTextEmbedder.fastCores(8, listOf(765, 765, 765, 765, 765, 765, 1024, 1024)))
        // 1 + 3 + 4 with a LITTLE cluster.
        assertEquals(4, LlamaTextEmbedder.fastCores(8, listOf(325, 325, 325, 325, 820, 820, 820, 1024)))
        // A kernel without cpu_capacity on some core: unknown.
        assertNull(LlamaTextEmbedder.fastCores(8, listOf(1024, 1024)))
    }
}
