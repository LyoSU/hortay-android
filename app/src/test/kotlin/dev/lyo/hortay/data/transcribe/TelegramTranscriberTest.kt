package dev.lyo.hortay.data.transcribe

import dev.lyo.hortay.data.FakeTdSender
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.test.runTest
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** [TelegramTranscriber] against the FLOOD_WAIT deadline, which is on a monotonic clock. */
class TelegramTranscriberTest {

    private val request = TranscriptionRequest(
        key = TranscriptKey(chatId = -100L, messageId = 7L),
        kind = TranscriptionRequest.Kind.Voice,
        durationSec = 5,
        fileId = 1,
        remoteUrl = null,
        telegramMessage = true,
    )

    private fun sender() = FakeTdSender().apply {
        onAny("GetMessageLocally") { TdApi.Error(404, "Not Found") }
        onAny("RecognizeSpeech") { TdApi.Error(400, "TRANSCRIPTION_EMPTY") }
    }

    @Test
    fun `an armed rate limit answers at once and sends nothing`() = runTest {
        val td = sender()
        // 60 s after boot, limited until 90 s: far behind any wall-clock time.
        val state = TelegramTranscriber(td, floodWaitUntilMs = { 90_000L }, nowMs = { 60_000L }).transcribe(request).last()
        assertEquals(TranscriptionState.Failed(FailReason.RateLimited, TranscriptSource.Telegram), state)
        assertEquals(0, td.rpcCount("RecognizeSpeech"))
    }

    @Test
    fun `a passed deadline lets the request through`() = runTest {
        val td = sender()
        TelegramTranscriber(td, floodWaitUntilMs = { 90_000L }, nowMs = { 90_000L }).transcribe(request).last()
        assertEquals(1, td.rpcCount("RecognizeSpeech"))
    }
}
