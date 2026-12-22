package dev.lyo.hortay.data.web

import android.os.SystemClock
import android.util.Log
import dev.lyo.hortay.ui.media.boundedLruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Resolves Telegram custom-emoji ids to renderable assets via the public
 * `https://t.me/i/emoji/<id>.json` endpoint.
 *
 * Discovery: extracted from `https://telegram.org/js/widget-frame.js?66` — the script
 * Telegram serves with every t.me/s/ page calls this endpoint to hydrate the static
 * `<tg-emoji emoji-id="X">` placeholders into animated TGS / WebM / WebP renderings
 * after page load. The JSON shape and field names mirror that script directly.
 *
 * Why this matters for anonymous mode: without this resolver, `<tg-emoji>` placeholders
 * in static HTML carry only the id and we'd be forced to show neutral chips. With it,
 * web mode reaches full feature parity with TDLib mode for emoji rendering — same TGS
 * Lottie player, same WebM ExoPlayer, same WebP image pipeline. Custom-emoji REACTIONS
 * also become real glyphs, not "🎭" placeholders.
 *
 * Rate-limiting: a separate token bucket from [WebTelegramClient]. The two endpoints
 * are independent on Telegram's side (different services behind the t.me edge) and
 * empirically tolerate different traffic patterns. We default to a smaller per-request
 * delay here because emoji lookups happen in clusters (one feed page → 20-50 unique
 * ids) and CDN-side caching is aggressive (the JSON itself is identical across
 * requests for the same id; only the signed `?token=` in the returned CDN URL
 * eventually expires).
 *
 * The spacing is separate, the penalty isn't: a 429 from either side ([isRateLimited] /
 * [onRateLimited], wired to [WebTelegramClient]) stops both, since requests sent during
 * the wait only lengthen it. An id asked for meanwhile reads as unresolved.
 *
 * Caching: two tiers. An in-memory `Map<String, ResolvedEmoji>` (LRU) is the hot
 * path; behind it, [emojiCache] persists resolutions to SQLite so a cold start
 * doesn't re-resolve every visible emoji over the network (see CustomEmoji.sq).
 * The TTL ([EMOJI_CACHE_TTL_MS]) is bounded by the signed `?token=` on the CDN URL,
 * not by the (immutable) emoji asset — a persisted resolution older than the TTL is
 * ignored and re-resolved so we never serve an expired URL from the DB.
 */
class WebCustomEmojiResolver(
    // No default value: instantiating with `WebTelegramClient.defaultHttpClient()`
    // here was actively wrong — it built a SECOND OkHttp client without the shared
    // disk cache, so every emoji resolution skipped the 10 MB ETag cache that
    // [AppGraph.webHttpClient] sets up. AppGraph already passes the shared client;
    // this signature change makes the wiring explicit so future call sites can't
    // silently re-acquire a cache-less twin.
    private val httpClient: OkHttpClient,
    // Persistent tier (SQLite via WebRepository). Nullable so tests can construct a
    // network-only resolver; production always passes it. Reads are TTL-guarded and
    // failures are swallowed — the network path is the source of truth, the DB only
    // saves a round-trip.
    private val emojiCache: WebEmojiCache? = null,
    /** True while a t.me rate limit holds; no request is sent then. */
    private val isRateLimited: () -> Boolean = { false },
    /** Called on a 429 with the response's Retry-After seconds, null when it had none. */
    private val onRateLimited: (Long?) -> Unit = {},
    /** Timebase of the request spacing: monotonic, so a clock set back can't stretch a wait. */
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
) {

    // LinkedHashMap with access-order so we drop least-recently-resolved
    // entries when the in-memory cache grows past CACHE_LIMIT. Earlier this was
    // an unbounded HashMap — long sessions with many channels would let the map
    // grow monotonically (200 channels × ~10 unique custom emojis ≈ 2K entries
    // over a single sweep, more if users scroll a year of history). Each
    // ResolvedEmoji is small (5 strings), so 1024 entries cap memory at ~100 KB
    // worst case while still serving the hot path (recent emoji on screen) from
    // RAM. accessOrder=true makes `removeEldestEntry` evict by recency.
    private val cache = boundedLruCache<String, ResolvedEmoji>(CACHE_LIMIT, accessOrder = true)
    private val cacheMutex = Mutex()

    // Per-request 200 ms spacing between outbound calls (5 req/s ceiling). Mirrors
    // WebTelegramClient's gate pattern but with a tighter bucket because /i/emoji is
    // much cheaper for Telegram (cached aggressively) and resolution clusters benefit
    // from going faster.
    private val gateUntilMs = AtomicLong(0L)

    /**
     * Resolve a single custom-emoji id. Returns null when the endpoint returns an
     * `error`, when the network call fails, or when JSON parsing fails. Errors are
     * logged but never thrown — callers iterate batches and skip unresolvable items.
     */
    suspend fun resolve(emojiId: String): ResolvedEmoji? {
        cacheMutex.withLock { cache[emojiId] }?.let { return it }

        // Persistent tier: a resolution cached to SQLite in a prior session/cold
        // start, still inside the CDN-token TTL. Skips the network round-trip.
        emojiCache?.let { store ->
            val freshAfterMs = System.currentTimeMillis() - EMOJI_CACHE_TTL_MS
            val persisted = runCatching { store.cachedEmoji(emojiId, freshAfterMs) }.getOrNull()
            // Rows written before the URL gate existed may hold an unsafe URL; such a row
            // is skipped and re-resolved over the network.
            val safeUrl = persisted?.url?.let(::safeAssetUrl)
            if (persisted != null && safeUrl != null) {
                typeFromDbValue(persisted.type)?.let { type ->
                    val resolved = ResolvedEmoji(
                        emojiId = emojiId,
                        type = type,
                        url = safeUrl,
                        thumbUrl = persisted.thumbUrl?.let(::safeAssetUrl),
                        sizePx = persisted.sizePx ?: defaultSizeFor(type),
                    )
                    cacheMutex.withLock { cache[emojiId] = resolved }
                    return resolved
                }
            }
        }

        awaitGate()
        if (isRateLimited()) return null
        val request = Request.Builder()
            .url("https://t.me/i/emoji/$emojiId.json")
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            // Same gzip rule as WebTelegramClient: do NOT set Accept-Encoding; OkHttp's
            // BridgeInterceptor handles compression transparently when we leave it
            // alone, but opts out of decompression when we set it manually.
            .build()

        val resolved = runCatching { execute(request) }.fold(
            onSuccess = { response -> response.use { parseResponse(it, emojiId) } },
            onFailure = { error ->
                Log.w(TAG, "resolve($emojiId) network error: ${error.message}")
                null
            },
        )

        if (resolved != null) {
            cacheMutex.withLock { cache[emojiId] = resolved }
            emojiCache?.let { store ->
                runCatching {
                    store.cacheEmoji(
                        emojiId = emojiId,
                        type = resolved.type.dbValue,
                        url = resolved.url,
                        thumbUrl = resolved.thumbUrl,
                        sizePx = resolved.sizePx,
                        resolvedAtMs = System.currentTimeMillis(),
                    )
                }
            }
        }
        return resolved
    }

    /**
     * Resolve all ids in parallel, returning a map of successfully-resolved ones.
     * Failed ids are absent from the result rather than throwing — UI handles "no
     * resolution available" gracefully (renders count + neutral chip).
     *
     * Concurrency: each id gets its own coroutine, but [awaitGate] enforces the rate
     * limit globally so the cluster spreads out automatically. Pre-cached ids return
     * instantly without consuming gate tokens.
     */
    suspend fun resolveAll(emojiIds: Set<String>): Map<String, ResolvedEmoji> = coroutineScope {
        if (emojiIds.isEmpty()) return@coroutineScope emptyMap()
        emojiIds
            .map { id -> id to async { resolve(id) } }
            .mapNotNull { (id, deferred) -> deferred.await()?.let { id to it } }
            .toMap()
    }

    private fun parseResponse(response: Response, emojiId: String): ResolvedEmoji? {
        if (response.code != 200) {
            Log.w(TAG, "resolve($emojiId) HTTP ${response.code}")
            if (response.code == HTTP_TOO_MANY_REQUESTS) onRateLimited(response.header("Retry-After")?.toLongOrNull())
            return null
        }
        // The answer is a few hundred bytes of JSON; anything past the cap is no emoji answer.
        // A body cut off mid-read counts as a failed resolve, like a network error.
        val body = try {
            response.body.stringCapped(MAX_EMOJI_JSON_BYTES)
        } catch (e: IOException) {
            Log.w(TAG, "resolve($emojiId) body read failed: ${e.javaClass.simpleName}")
            return null
        }
        if (body == null) {
            Log.w(TAG, "resolve($emojiId) oversized answer refused")
            return null
        }
        val json = runCatching { JSON.decodeFromString<EmojiJson>(body) }.getOrNull()
        if (json == null) {
            Log.w(TAG, "resolve($emojiId) JSON parse failed (body=${body.take(200)})")
            return null
        }
        if (json.error != null) {
            Log.w(TAG, "resolve($emojiId) endpoint error: ${json.error}")
            return null
        }
        val type = typeFromDbValue(json.type.orEmpty()) ?: run {
            Log.w(TAG, "resolve($emojiId) unknown type ${json.type}")
            return null
        }
        val url = json.emoji ?: run {
            Log.w(TAG, "resolve($emojiId) no emoji url field")
            return null
        }
        // Both URLs reach Coil / OkHttp / ExoPlayer, which honour file://, content://,
        // data: and cleartext http:// — only plain https resources get through.
        val safeUrl = safeAssetUrl(url) ?: run {
            Log.w(TAG, "resolve($emojiId) rejected non-https emoji url")
            return null
        }
        return ResolvedEmoji(
            emojiId = emojiId,
            type = type,
            url = safeUrl,
            thumbUrl = json.thumb?.let(::safeAssetUrl),
            sizePx = json.size ?: defaultSizeFor(type),
        )
    }

    private suspend fun awaitGate() {
        // Reserve a slot by atomically advancing the gate by REQUEST_SPACING_MS. Each
        // caller computes its own deadline from the previous deadline + spacing — this
        // is the classic "next-available-slot" token bucket without a coroutine
        // dispatcher. Threadsafe via updateAndGet.
        val now = nowMs()
        val deadline = gateUntilMs.updateAndGet { existing -> maxOf(existing, now) + REQUEST_SPACING_MS }
        val wait = deadline - now - REQUEST_SPACING_MS
        if (wait > 0) delay(wait)
    }

    private suspend fun execute(request: Request): Response = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { cont ->
            val call = httpClient.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    // Resume with the response, but if the continuation is cancelled
                    // between delivery and the coroutine consuming it, close the body
                    // so the OkHttp connection isn't leaked.
                    cont.resume(response) { _, res, _ -> res.close() }
                }
            })
        }
    }

    /** [raw] as a plain https URL, or null. A protocol-relative `//host/…` (the form
     *  t.me uses in its own HTML) is read as https; anything else goes through
     *  [TmePageParser.isSafeHttpsUrl] unchanged. */
    internal fun safeAssetUrl(raw: String): String? {
        val trimmed = raw.trim()
        val absolute = if (trimmed.startsWith("//")) "https:$trimmed" else trimmed
        return absolute.takeIf(TmePageParser::isSafeHttpsUrl)
    }

    private fun defaultSizeFor(type: ResolvedEmoji.Type): Int =
        if (type == ResolvedEmoji.Type.Tgs) 512 else 100

    private fun typeFromDbValue(value: String): ResolvedEmoji.Type? = when (value) {
        "tgs" -> ResolvedEmoji.Type.Tgs
        "webm" -> ResolvedEmoji.Type.Webm
        "webp" -> ResolvedEmoji.Type.Webp
        else -> null
    }

    /**
     * Clear the in-memory cache. Mostly for testing — production callers don't need
     * this because the cache is process-scoped and emoji-id → URL is stable enough
     * that we'd rather keep stale entries until the CDN token expires than re-fetch
     * on every cold start.
     */
    suspend fun clearCache() {
        cacheMutex.withLock { cache.clear() }
    }

    @Serializable
    private data class EmojiJson(
        val type: String? = null,
        val emoji: String? = null,
        val thumb: String? = null,
        val path: String? = null,
        val size: Int? = null,
        val error: String? = null,
    )

    companion object {
        private const val TAG = "WebCustomEmoji"
        private const val HTTP_TOO_MANY_REQUESTS = 429

        /** Largest `t.me/i/emoji/<id>.json` answer read; a real one is a few hundred bytes. */
        private const val MAX_EMOJI_JSON_BYTES = 256L * 1024

        // 100 ms = 10 req/s. Earlier 200 ms was conservative; t.me/i/emoji is CDN-
        // cached aggressively (immutable per id) and a feed page commonly references
        // 30-50 unique custom emoji ids — at 200 ms that single page took ~6-10 s of
        // wall clock to fully resolve, perceptible to the user as "emojis loading
        // forever". 100 ms cuts that in half without tripping rate limits in
        // practice (verified against bursts of 60+ resolutions).
        private const val REQUEST_SPACING_MS = 100L

        // Persistent-tier freshness window. Bounded by the signed `?token=` on the
        // resolved CDN URL — a cached resolution older than this may point at an
        // expired URL, and custom emoji have no reactive self-heal (they don't flow
        // through TdMediaImage's stale-URL error path), so we err on the side of the
        // documented ~24h Telegram CDN token lifetime rather than the emoji asset's
        // effective immutability. See CustomEmoji.sq.
        private const val EMOJI_CACHE_TTL_MS = 24 * 60 * 60 * 1000L

        // 1024 distinct emoji ids ≈ 100 KB of cached strings. Sized for "scroll
        // a few years of feed across 200 channels"; eviction kicks in well
        // before user-perceptible re-resolutions (LRU keeps the on-screen set
        // hot regardless of total resolved count).
        private const val CACHE_LIMIT = 1024

        private val USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/127.0.0.0 Safari/537.36"

        private val JSON = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }
    }
}

/**
 * Renderable custom-emoji asset resolved from the t.me JSON endpoint. Paired with
 * [WebReaction.emojiId] (or with `<tg-emoji>` ids extracted from post text) by the
 * UI layer so it can display the actual sticker instead of a neutral chip.
 */
data class ResolvedEmoji(
    val emojiId: String,
    val type: Type,
    /**
     * Absolute CDN URL to the rendered asset. Carries a signed `?token=` query —
     * value is treated as opaque and short-lived (re-fetch from [WebCustomEmojiResolver]
     * on stale-cache scenarios in higher layers).
     */
    val url: String,
    /** Optional thumbnail URL (PNG/SVG). Useful as a placeholder while [url] downloads. */
    val thumbUrl: String?,
    /** Asset's nominal pixel size; informs Compose layout. */
    val sizePx: Int,
) {
    enum class Type {
        /** Lottie-compatible TGS sticker. Renders via existing Lottie infrastructure. */
        Tgs,
        /** WebM video (animated). Renders via existing ExoPlayer pool. */
        Webm,
        /** Static WEBP image. Renders via Coil. */
        Webp,
    }
}

/** DB / JSON `type` token for a resolved emoji — the inverse of the parser's mapping. */
private val ResolvedEmoji.Type.dbValue: String
    get() = when (this) {
        ResolvedEmoji.Type.Tgs -> "tgs"
        ResolvedEmoji.Type.Webm -> "webm"
        ResolvedEmoji.Type.Webp -> "webp"
    }

/**
 * Narrow persistence surface for [WebCustomEmojiResolver] — the two custom-emoji
 * cache operations it needs, no more. [WebRepository] implements it. Keeping the
 * resolver coupled to this interface rather than the full repository keeps its
 * dependencies honest and lets tests supply a trivial in-memory fake.
 */
interface WebEmojiCache {
    suspend fun cachedEmoji(emojiId: String, freshAfterMs: Long): CachedEmoji?
    suspend fun cacheEmoji(
        emojiId: String,
        type: String,
        url: String,
        thumbUrl: String?,
        sizePx: Int?,
        resolvedAtMs: Long,
    )
}
