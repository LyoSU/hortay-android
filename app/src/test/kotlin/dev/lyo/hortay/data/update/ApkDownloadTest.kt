package dev.lyo.hortay.data.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Pipe
import okio.buffer
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * [ApkDownload]: what reaches the installer is exactly the manifest's file, a cut-off transfer
 * resumes, and a wrong one leaves nothing behind. Requests never leave the process.
 */
class ApkDownloadTest {

    @TempDir
    lateinit var dir: File

    private val bytes = ByteArray(300_000) { (it * 31 % 251).toByte() }
    private val requests = mutableListOf<Request>()
    private var answer: (Request) -> Pair<Int, ResponseBody> = { 200 to bytes.toResponseBody() }

    private val http = OkHttpClient.Builder()
        .addInterceptor { chain ->
            requests += chain.request()
            val (code, body) = answer(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(code).message("test").body(body).build()
        }
        .build()

    private val target get() = File(dir, "hortay-2.apk")
    private val part get() = File(dir, "hortay-2.apk.part")

    private fun apk(content: ByteArray = bytes, url: String = "https://example.org/hortay.apk") = UpdateManifest.Apk(
        url = url,
        size = content.size.toLong(),
        sha256 = MessageDigest.getInstance("SHA-256").digest(content).joinToString("") { "%02x".format(it) },
    )

    private fun fetch(
        apk: UpdateManifest.Apk = apk(),
        anyHost: Boolean = true,
        usableSpace: Long = Long.MAX_VALUE,
        onProgress: (Long) -> Unit = {},
    ): UpdateError? = runBlocking {
        ApkDownload({ http }, anyHost) { usableSpace }.fetch(apk, target, part, onProgress)
    }

    @Test
    fun `a whole file lands under its final name`() {
        val progress = mutableListOf<Long>()
        assertNull(fetch(onProgress = progress::add))

        assertArrayEquals(bytes, target.readBytes())
        assertFalse(part.exists())
        assertNull(requests.single().header("Range"))
        assertEquals(bytes.size.toLong(), progress.last())
    }

    @Test
    fun `a file already on disk is not downloaded again`() {
        target.writeBytes(bytes)
        assertNull(fetch())
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `a cut-off transfer keeps its bytes and the next one asks for the rest`() {
        answer = { 200 to bytes.copyOf(100_000).toResponseBody() }
        assertThrows<IOException> { fetch() }
        assertEquals(100_000L, part.length())
        assertFalse(target.exists())

        answer = { 206 to bytes.copyOfRange(100_000, bytes.size).toResponseBody() }
        assertNull(fetch())
        assertEquals("bytes=100000-", requests.last().header("Range"))
        assertArrayEquals(bytes, target.readBytes())
    }

    @Test
    fun `a server that ignores the range starts the file over`() {
        part.writeBytes(ByteArray(100_000))
        assertNull(fetch())
        assertArrayEquals(bytes, target.readBytes())
    }

    @Test
    fun `a refused range drops the stale partial file`() {
        part.writeBytes(bytes.copyOf(100_000))
        answer = { 416 to "".toResponseBody() }
        assertThrows<IOException> { fetch() }
        assertFalse(part.exists())
    }

    @Test
    fun `a server error keeps the partial file`() {
        part.writeBytes(bytes.copyOf(100_000))
        answer = { 503 to "".toResponseBody() }
        assertThrows<IOException> { fetch() }
        assertEquals(100_000L, part.length())
    }

    @Test
    fun `a file with other contents is refused and removed`() {
        answer = { 200 to ByteArray(bytes.size).toResponseBody() }
        assertEquals(UpdateError.Integrity, fetch())
        assertFalse(part.exists())
        assertFalse(target.exists())
    }

    @Test
    fun `a file longer than announced is refused and removed`() {
        answer = { 200 to (bytes + 1).toResponseBody() }
        assertEquals(UpdateError.Integrity, fetch())
        assertFalse(part.exists())
        assertFalse(target.exists())
    }

    @Test
    fun `a url outside this repository's releases is never requested`() {
        assertEquals(UpdateError.Integrity, fetch(anyHost = false))
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `no room for the file is a storage error before any request`() {
        assertEquals(UpdateError.Storage, fetch(usableSpace = bytes.size.toLong()))
        assertTrue(requests.isEmpty())
    }

    /** The body never ends: only aborting the read itself lets the cancelled job finish. */
    @Test
    fun `cancelling aborts a read that is waiting for bytes`() = runBlocking {
        val pipe = Pipe(1L shl 20)
        pipe.sink.write(Buffer().write(bytes, 0, 1_000), 1_000)
        val hanging = OkHttpClient.Builder()
            .addInterceptor { chain ->
                chain.call().let { call ->
                    Thread {
                        while (!call.isCanceled()) Thread.sleep(5)
                        pipe.cancel()
                    }.apply { isDaemon = true }.start()
                }
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("test").body(pipe.source.buffer().asResponseBody()).build()
            }
            .build()
        val job = launch(Dispatchers.IO) {
            runCatching { ApkDownload({ hanging }, true).fetch(apk(), target, part) {} }
        }
        withTimeout(5_000) { while (part.length() < 1_000) delay(5) }

        withTimeout(5_000) { job.cancelAndJoin() }
        assertFalse(target.exists())
    }
}
