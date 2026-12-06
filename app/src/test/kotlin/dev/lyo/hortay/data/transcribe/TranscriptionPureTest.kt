package dev.lyo.hortay.data.transcribe

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class TranscriptionPureTest {

    private val installed = AsrPackState.Installed(1L)

    @Test
    fun `the reader's pick wins when installed, else the app language, else any installed pack`() {
        val states = mapOf("en-ru-uk" to installed, "fr-de" to installed)
        assertEquals("fr-de", activePack(states, selectedId = "fr-de", appLanguage = "uk")?.id)
        assertEquals("en-ru-uk", activePack(states, selectedId = null, appLanguage = "uk-UA")?.id)
        assertEquals("fr-de", activePack(states, selectedId = null, appLanguage = "de")?.id)
        // A pick that isn't installed falls back; a language no installed pack covers takes the first installed.
        assertEquals("en-ru-uk", activePack(states, selectedId = "ar", appLanguage = "tr")?.id)
        assertNull(activePack(mapOf("ar" to AsrPackState.Downloading(0.5f, 1, 2)), null, "ar"))
    }

    @Test
    fun `language tags map to packs, Android's legacy codes included`() {
        assertEquals("id-ms", AsrPacks.forLanguage("in")?.id)
        assertEquals("en-ru-uk", AsrPacks.forLanguage("en_US")?.id)
        assertEquals("en-es-it-pt", AsrPacks.forLanguage("pt-BR")?.id)
        assertNull(AsrPacks.forLanguage("ja"))
        assertNull(AsrPacks.forLanguage(null))
    }

    @Test
    fun `Telegram's recognition errors map to what the reader can act on`() {
        assertEquals(
            TranscriptionState.Failed(FailReason.RateLimited, TranscriptSource.Telegram),
            TelegramTranscriber.mapError(429, "Too Many Requests: retry after 10"),
        )
        assertEquals(TranscriptionState.Unavailable(UnavailableReason.TooLong), TelegramTranscriber.mapError(400, "VOICE_TOO_LONG"))
        assertEquals(TranscriptionState.Unavailable(UnavailableReason.PremiumRequired), TelegramTranscriber.mapError(403, "x"))
        assertEquals(
            TranscriptionState.Failed(FailReason.NoSpeech, TranscriptSource.Telegram),
            TelegramTranscriber.mapError(400, "TRANSCRIPTION_EMPTY"),
        )
        assertEquals(TranscriptionState.Failed(FailReason.Other, TranscriptSource.Telegram), TelegramTranscriber.mapError(500, "INTERNAL"))
    }

    private fun resample(input: FloatArray, from: Int, to: Int, chunk: Int = 1000): FloatArray {
        val sink = FloatSink(Long.MAX_VALUE / 2)
        val r = StreamingResampler(from, to)
        var i = 0
        while (i < input.size) {
            val n = minOf(chunk, input.size - i)
            r.push(input.copyOfRange(i, i + n), n, sink)
            i += n
        }
        r.finish(sink)
        return sink.toArray()
    }

    @Test
    fun `resampling 48 kHz to 16 kHz keeps the length and the level`() {
        val second = FloatArray(48_000) { 0.5f }
        val out = resample(second, 48_000, 16_000)
        assertTrue(abs(out.size - 16_000) <= 1, "length ${out.size}")
        // Away from the edges a constant stays constant (the kernel is normalised).
        for (i in 100 until out.size - 100) assertEquals(0.5f, out[i], 1e-3f)
    }

    @Test
    fun `streaming in chunks gives the same samples as one push`() {
        val input = FloatArray(44_100) { kotlin.math.sin(it * 0.01).toFloat() }
        val whole = resample(input, 44_100, 16_000, chunk = input.size)
        val chunked = resample(input, 44_100, 16_000, chunk = 777)
        // The output clock accumulates in floating point, so the last instant may land a hair
        // either side of the end: at most one sample apart.
        assertTrue(abs(whole.size - chunked.size) <= 1)
        for (i in 0 until minOf(whole.size, chunked.size)) assertEquals(whole[i], chunked[i], 1e-5f)
    }

    @Test
    fun `the same rate passes samples through`() {
        val input = floatArrayOf(0.1f, -0.2f, 0.3f)
        assertEquals(input.toList(), resample(input, 16_000, 16_000).toList())
    }
}
