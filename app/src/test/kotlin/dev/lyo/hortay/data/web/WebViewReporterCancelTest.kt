package dev.lyo.hortay.data.web

import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Opting out of view counting while a `t.me/v/` request is already on the wire: [WebViewReporter]
 * must cancel that request (which cancels the HTTP call), never retry it, and keep working for
 * the next generation.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WebViewReporterCancelTest {

    private val enabled = MutableStateFlow(true)

    private fun page(channel: String, seqs: IntRange) = WebChannelPage(
        channel = WebChannelInfo(channel, channel, "", null, null, false),
        posts = persistentListOf(),
        olderCursor = null,
        viewTokens = seqs.associate { "$channel/$it" to "tok$channel$it" }.toPersistentMap(),
    )

    @Test
    fun `opting out cancels the request in flight and sends nothing more`() = runTest {
        val started = mutableListOf<String>()
        val completed = mutableListOf<String>()
        var cancelled = 0
        val never = CompletableDeferred<Unit>()
        val r = WebViewReporter(
            scope = backgroundScope,
            transport = { channel, _ ->
                started += channel
                try {
                    never.await()
                    completed += channel
                } catch (e: CancellationException) {
                    cancelled++
                    throw e
                }
            },
            enabled = enabled,
            nowMs = { testScheduler.currentTime },
        )
        r.bind(MutableStateFlow(true))
        r.recordPage(page("a", 1..1))
        r.recordPage(page("b", 1..1))
        r.onPostsRead(listOf("a/1", "b/1"))
        val flushing = launch { r.flush(force = true) }
        runCurrent()
        assertEquals(1, started.size, "the first request is out")

        enabled.value = false
        runCurrent()
        flushing.join()

        assertEquals(1, cancelled, "the request on the wire is cancelled")
        assertTrue(completed.isEmpty())
        assertEquals(1, started.size, "nothing else goes out, the cancelled one is not retried")
        assertFalse(flushing.isCancelled, "the flusher itself ends normally")

        // Opted back in: a fresh page's tokens are reported again.
        enabled.value = true
        never.complete(Unit)
        r.recordPage(page("c", 1..1))
        r.onPostsRead(listOf("c/1"))
        advanceTimeBy(WebViewReporter.FLUSH_INTERVAL_MS + 1)
        runCurrent()
        assertEquals(listOf("a", "c"), started)
        assertEquals(listOf("c"), completed)
    }

    @Test
    fun `clear cancels the request in flight`() = runTest {
        var cancelled = false
        val never = CompletableDeferred<Unit>()
        val r = WebViewReporter(
            scope = backgroundScope,
            transport = { _, _ ->
                try {
                    never.await()
                } catch (e: CancellationException) {
                    cancelled = true
                    throw e
                }
            },
            enabled = enabled,
            nowMs = { testScheduler.currentTime },
        )
        r.recordPage(page("a", 1..1))
        r.onPostsRead(listOf("a/1"))
        val flushing = launch { r.flush(force = true) }
        runCurrent()
        r.clear()
        runCurrent()
        flushing.join()
        assertTrue(cancelled)
    }
}
