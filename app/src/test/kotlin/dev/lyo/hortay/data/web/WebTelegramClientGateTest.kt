package dev.lyo.hortay.data.web

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

/**
 * The connection-error backoff: a failure below HTTP raises a short gate that escalates
 * with each failure in a row, is not a rate limit, and is cleared by the next HTTP answer.
 * The clock is injected — the gate runs on the monotonic clock, never the wall clock.
 * Requests never leave the process: an interceptor fails them or answers 404.
 */
class WebTelegramClientGateTest {

    private var now = 1_000_000L
    private var failing = true

    private val http = OkHttpClient.Builder()
        .addInterceptor { chain ->
            if (failing) throw IOException("unreachable")
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(404)
                .message("Not Found")
                .body("".toResponseBody(null))
                .build()
        }
        .build()

    private val client = WebTelegramClient(http, nowMs = { now })

    @Test
    fun `backoff doubles from one second up to thirty`() {
        assertEquals(0L, WebTelegramClient.networkBackoffMs(0))
        assertEquals(1_000L, WebTelegramClient.networkBackoffMs(1))
        assertEquals(2_000L, WebTelegramClient.networkBackoffMs(2))
        assertEquals(16_000L, WebTelegramClient.networkBackoffMs(5))
        assertEquals(30_000L, WebTelegramClient.networkBackoffMs(6))
        assertEquals(30_000L, WebTelegramClient.networkBackoffMs(500))
    }

    @Test
    fun `a 429 seen by another t_me client holds page fetches back`() {
        client.reportRateLimited(retryAfterSec = 5L)
        assertTrue(client.isGateActive)
        assertTrue(client.isRateLimited)
        now += 5_000L
        assertFalse(client.isGateActive)
        assertFalse(client.isRateLimited)

        client.reportRateLimited(retryAfterSec = null)
        assertTrue(client.isRateLimited, "no Retry-After still backs off")
    }

    @Test
    fun `a connection error gates briefly, escalates, and an answer clears it`() = runBlocking {
        assertInstanceOf(FetchResult.NetworkError::class.java, client.fetchChannelPage("test"))
        assertTrue(client.isGateActive)
        assertFalse(client.isRateLimited)

        now += 1_000L
        assertFalse(client.isGateActive)
        assertInstanceOf(FetchResult.NetworkError::class.java, client.fetchChannelPage("test"))
        now += 1_000L
        assertTrue(client.isGateActive, "the second failure in a row waits two seconds")
        now += 1_000L
        assertFalse(client.isGateActive)

        failing = false
        assertEquals(FetchResult.NotFound, client.fetchChannelPage("test"))
        assertFalse(client.isGateActive)

        failing = true
        client.fetchChannelPage("test")
        now += 1_000L
        assertFalse(client.isGateActive, "an answer resets the escalation")
    }
}
