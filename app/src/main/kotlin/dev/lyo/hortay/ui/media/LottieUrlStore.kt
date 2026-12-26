package dev.lyo.hortay.ui.media

import android.util.Log
import com.airbnb.lottie.LottieComposition
import com.airbnb.lottie.LottieCompositionFactory
import android.os.SystemClock
import dev.lyo.hortay.data.web.WebTelegramClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * URL-keyed counterpart of [LottieCompositionStore]. Used by guest (anonymous)
 * mode where TGS Lottie compositions arrive as remote URLs from
 * `https://t.me/i/emoji/<id>.json` rather than as local TDLib files.
 *
 * Pipeline: GET over HTTP → gunzip → JSON parse → cache. Same security envelope
 * as the file-backed store: gzip decompression is bounded by [MAX_DECOMPRESSED_BYTES]
 * to defuse zip-bomb shaped payloads, parse failures land as null and the renderer
 * falls back to the static thumbnail.
 *
 * Why a separate store instead of routing through TDLib's MediaCache: web-mode TGS
 * URLs carry a signed `?token=` that already provides cache-busting on the CDN side;
 * MediaCache is a TDLib-file orchestrator with no concept of opaque URLs. A small
 * dedicated cache keyed on the URL is the cheapest "make this work today" path.
 */
internal object LottieUrlStore {

    private val lru = boundedLruCache<String, LottieComposition>(MAX_ENTRIES, accessOrder = true)

    /** URL → monotonic time before which a failed load isn't tried again. */
    private val retryAtMs = boundedLruCache<String, Long>(MAX_FAILED, accessOrder = true)

    /** One load at a time per URL (striped by hash): copies of one emoji share a single GET. */
    private val stripes = Array(LOCK_STRIPES) { Mutex() }

    suspend fun load(url: String, http: OkHttpClient): LottieComposition? {
        synchronized(lru) { lru[url]?.let { return it } }
        return stripes[url.hashCode().mod(LOCK_STRIPES)].withLock {
            synchronized(lru) {
                lru[url]?.let { return it }
                if ((retryAtMs[url] ?: 0L) > SystemClock.elapsedRealtime()) return null
            }
            val loaded = fetchAndParse(url, http)
            if (loaded == null) {
                synchronized(lru) { retryAtMs[url] = SystemClock.elapsedRealtime() + RETRY_AFTER_MS }
            }
            loaded
        }
    }

    private suspend fun fetchAndParse(url: String, http: OkHttpClient): LottieComposition? =
        withContext(Dispatchers.IO) {
            val bytes = runCatching { fetch(url, http) }.getOrElse {
                if (it is kotlin.coroutines.cancellation.CancellationException) throw it
                Log.w(TAG, "lottie URL fetch failed: ${redact(url)}", it); null
            } ?: return@withContext null
            val json = decompressIfTgs(bytes) ?: return@withContext null
            val result = LottieCompositionFactory.fromJsonStringSync(json, /* cacheKey */ null)
            val composition = result.value ?: run {
                Log.w(TAG, "lottie parse failed for ${redact(url)}: ${result.exception?.message}")
                return@withContext null
            }
            if (!isCompositionRenderable(composition, TAG, redact(url))) return@withContext null
            synchronized(lru) { lru[url] = composition }
            composition
        }

    /**
     * [url] without its query: the CDN signs these URLs with a `?token=`, which must not reach
     * logcat in a release build. The path (`/i/emoji/<id>.json`) is enough to tell entries apart.
     */
    private fun redact(url: String): String = url.substringBefore('?')

    private fun fetch(url: String, http: OkHttpClient): ByteArray? {
        val request = Request.Builder().url(url).header("User-Agent", WebTelegramClient.USER_AGENT).build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                Log.w(TAG, "lottie URL HTTP ${response.code}: ${redact(url)}")
                return null
            }
            val body = response.body
            // Refuse an announced oversize payload before reading a byte, then read with a hard
            // cap anyway: Content-Length may be absent (chunked) or wrong, and `bytes()` would
            // buffer whatever the server sends.
            val declared = body.contentLength()
            if (declared > MAX_DECOMPRESSED_BYTES) {
                Log.w(TAG, "lottie URL Content-Length exceeds cap ($declared > $MAX_DECOMPRESSED_BYTES)")
                return null
            }
            return body.byteStream().use { readCapped(it, MAX_DECOMPRESSED_BYTES) }
                ?: run {
                    Log.w(TAG, "lottie URL body exceeds cap ($MAX_DECOMPRESSED_BYTES bytes)")
                    null
                }
        }
    }

    /** Reads [input] fully, or returns null as soon as more than [maxBytes] arrive (a zip bomb, an endless body). */
    internal fun readCapped(input: InputStream, maxBytes: Long): ByteArray? {
        val out = ByteArrayOutputStream(READ_BUFFER_BYTES)
        val buf = ByteArray(READ_BUFFER_BYTES)
        var total = 0L
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            total += read
            if (total > maxBytes) return null
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    /**
     * The t.me emoji JSON endpoint already returns plain Lottie JSON (no gzip) for
     * the `tgs` type — it pre-decompresses the asset for browsers. Older TDLib /
     * downloader paths keep the .tgs gzip wrapper. Sniff the first two bytes for
     * the gzip magic (1F 8B) and decompress only when needed; otherwise treat the
     * payload as UTF-8 JSON directly. The size cap applies to the decompressed
     * length in either case.
     */
    private fun decompressIfTgs(bytes: ByteArray): String? {
        if (bytes.size > MAX_DECOMPRESSED_BYTES) {
            // Even raw JSON over the cap is suspicious — refuse rather than parse.
            Log.w(TAG, "lottie URL payload exceeds cap (${bytes.size} > $MAX_DECOMPRESSED_BYTES)")
            return null
        }
        val isGzip = bytes.size >= 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()
        if (!isGzip) return String(bytes, Charsets.UTF_8)
        return try {
            val json = GZIPInputStream(bytes.inputStream(), READ_BUFFER_BYTES).use { readCapped(it, MAX_DECOMPRESSED_BYTES) }
            if (json == null) Log.w(TAG, "lottie URL gzip exceeds cap ($MAX_DECOMPRESSED_BYTES)")
            json?.toString(Charsets.UTF_8)
        } catch (t: Throwable) {
            if (t is kotlin.coroutines.cancellation.CancellationException) throw t
            Log.w(TAG, "lottie URL gzip decode failed", t)
            null
        }
    }

    private const val TAG = "LottieUrlStore"
    private const val MAX_ENTRIES = 64
    private const val MAX_FAILED = 128
    private const val LOCK_STRIPES = 16
    private const val RETRY_AFTER_MS = 60_000L
    private const val MAX_DECOMPRESSED_BYTES = 5L * 1024L * 1024L
    private const val READ_BUFFER_BYTES = 16 * 1024
}
