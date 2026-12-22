package dev.lyo.hortay.data.web

import android.os.SystemClock
import android.util.Log
import dev.lyo.hortay.BuildConfig
import dev.lyo.hortay.data.warnRedactedUnlessCancelled
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * HTTP-level access to `https://t.me/s/<channel>` for the anonymous web pipeline.
 *
 * Responsibilities:
 *   - Authenticated-looking GET to a public channel preview page.
 *   - Conditional GET via `If-Modified-Since` and `If-None-Match` to keep 200+ channel
 *     polling within reason. A 304 reply costs ~200 bytes vs ~30 KB for a full body —
 *     this is the single architectural lever that makes web-mode scale.
 *   - Global rate-limit gate: one token bucket guarding all requests, exponential
 *     backoff on 429. Mirrors [dev.lyo.hortay.data.TdClient.floodWaitUntilMs] semantics
 *     but on a per-process basis (not per-API-method) — t.me/s/ has one bucket.
 *   - Defensive parsing via [TmePageParser]; rendering layout regressions surface as
 *     [LookupResult.ParseFailure] rather than crashes.
 *
 * Non-responsibilities (handled elsewhere):
 *   - Scheduling / when to poll → `WebFeedScheduler` (Phase 1.5).
 *   - Subscription persistence → `SubscriptionsStore` (Phase 2).
 *   - HTML → TimelinePost adaptation → `WebFeedSource` (Phase 2).
 *
 * User-Agent rationale: a real-looking mobile browser UA is required. Using OkHttp's
 * default UA ("okhttp/4.x") causes Telegram's edge to occasionally serve a stripped-down
 * fallback page or 4xx outright. We pick a stable Chrome-on-Android string and append a
 * short Hortay tag so anyone analyzing logs can identify the traffic source if needed.
 *
 * [httpClient] has no default on purpose: every production client must be the app
 * graph's proxy-routed `webHttpClient` (ARCHITECTURE.md → "Web proxy routing") — a
 * default-constructed one silently bypassed the reader's proxy.
 *
 * Logging: no channel handle or URL reaches a release log — a logcat capture would
 * otherwise list the channels a guest reads.
 */
class WebTelegramClient(
    private val httpClient: OkHttpClient,
    /**
     * Timebase of the backoff deadlines: [SystemClock.elapsedRealtime], not the wall
     * clock — a clock set back while a gate was up made every fetch sleep for hours.
     * Injectable so JVM tests can drive it.
     */
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
) {

    /**
     * Deadline of t.me's rate-limit / server-error backoff (429, 5xx). Shared with
     * [awaitGate] before each request so concurrent fetches all suspend together rather
     * than each tripping a separate 429.
     */
    private val gateUntilMs = AtomicLong(0L)

    /**
     * Deadline of the connection-error backoff, kept apart from [gateUntilMs] so a
     * lookup stuck behind it reads as a network problem, not as a rate limit. Escalates
     * with [consecutiveNetworkErrors] ([networkBackoffMs]) and is cleared by the first
     * HTTP answer: with t.me unreachable a 200-channel sweep used to fire every connect
     * attempt back to back, six at a time.
     */
    private val networkGateUntilMs = AtomicLong(0L)
    private val consecutiveNetworkErrors = AtomicInteger(0)

    /** End of the latest 429 backoff alone (a 5xx pushes only [gateUntilMs]); see [isRateLimited]. */
    private val rateLimitedUntilMs = AtomicLong(0L)

    /**
     * Fetch one page of a channel preview.
     *
     * Conditional GET (ETag / Last-Modified) is delegated entirely to OkHttp's
     * disk [Cache] (configured by the caller in [defaultHttpClient] / AppGraph).
     * OkHttp persists validators across cold starts, sends If-None-Match /
     * If-Modified-Since automatically on every request, and serves the cached
     * body transparently when the server responds 304. We detect "not modified"
     * by inspecting [Response.networkResponse]: when its code is 304, the wire
     * confirmed our cached body is still valid and the caller can skip parsing.
     *
     * @param username channel handle without leading `@`. Caller is responsible for
     *   sanitizing user input (strip `@`, parse out of `t.me/<u>` links) — see
     *   [parseUsernameFromInput].
     * @param after only posts NEWER than this message id, oldest first, about twenty per
     *   page — the same page shell (channel header included) with just those posts, or
     *   with none when nothing is newer. Checked against the live site: an up-to-date
     *   channel answers in ~19 KB instead of the ~130 KB newest page.
     * @param before paginate older posts: pass [WebChannelPage.olderCursor] from a
     *   previous result. null fetches the latest page.
     * @param useCache when true (default), let OkHttp serve from cache + revalidate.
     *   Pull-to-refresh and channel-lookup set this false to force a fresh body
     *   regardless of validators.
     */
    suspend fun fetchChannelPage(
        username: String,
        before: String? = null,
        useCache: Boolean = true,
        after: String? = null,
    ): FetchResult = fetchPage(buildTmePreviewUrl(username, before, after), username, useCache, reportNotModified = true)

    /**
     * One page of the channel's own post search (`t.me/s/<username>?q=<query>`): up to twenty
     * matches, the newest first page or the ones older than [before] ([WebChannelPage.moreBefore]
     * of the page before). The matches are scattered over the channel's whole history, NOT a
     * contiguous slice of it: such a page must never reach [WebRepository.ingestPage], which
     * deletes the stored posts a page skips.
     */
    suspend fun searchChannelPage(username: String, query: String, before: Long? = null): FetchResult =
        fetchPage(
            buildTmePreviewUrl(username, before?.toString(), after = null, query = query),
            username,
            useCache = false,
            reportNotModified = false,
        )

    /**
     * @param reportNotModified when false, a 304 revalidation still parses the
     *   cached body OkHttp serves instead of short-circuiting to
     *   [FetchResult.NotModified] — for callers that need the page content
     *   itself rather than a "changed since last time?" signal.
     */
    private suspend fun fetchPage(
        previewUrl: String?,
        username: String,
        useCache: Boolean,
        reportNotModified: Boolean,
    ): FetchResult {
        // A handle that isn't a plain username can't name a t.me/s/ page — and must
        // never reach the URL, where `..` or an encoded `/` / `?` would retarget the
        // request. Refused before the gate: there is nothing to rate-limit.
        val url = previewUrl ?: run {
            Log.w(TAG, "fetchChannelPage: refusing malformed handle")
            return FetchResult.NotFound
        }

        awaitGate()

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml")
            // Do NOT set Accept-Encoding here. OkHttp's BridgeInterceptor adds
            // `Accept-Encoding: gzip` automatically AND transparently gunzips the
            // response body — but only when we don't set the header ourselves. Setting
            // it manually opts out of that automatic decompression, leaving us with
            // raw gzipped bytes that look like binary garbage to the parser. Verified
            // on-device: with the header set we got 20 KB of gzip magic; without it,
            // 136 KB of valid HTML.
            // Accept-Language follows the system locale rather than a hardcoded value.
            // A static "en-US,en;q=0.9,uk;q=0.8" sent by every Hortay user would brand
            // a Polish, German, or Spanish device with a Ukrainian fallback — that's a
            // unique fingerprint bit, not a neutral default. `Locale.getDefault()` is
            // what a real browser on the same device would send, so we add zero
            // distinguishing entropy on top of what the user already leaks.
            .header("Accept-Language", ACCEPT_LANGUAGE)
            .apply {
                if (!useCache) {
                    cacheControl(okhttp3.CacheControl.FORCE_NETWORK)
                }
            }
            .build()

        // The call, the body read (30-136 KB), the Jsoup parse and the OkHttp cache
        // write all run inside ONE IO block — off the caller's dispatcher, which is
        // Main for pull-to-refresh and the Add-channel lookups. One block, not a
        // network hop followed by a second `withContext` for the body: `withContext`
        // checks cancellation on entry AND on return, so a caller cancelled between
        // the two hops dropped an already-delivered Response without closing it,
        // leaking its pooled connection. Here the Response is handed straight from
        // [execute] (which closes it itself if cancelled before delivery) to `use`
        // with no suspension point in between.
        return withContext(Dispatchers.IO) {
            val response = runCatching { execute(request) }.getOrElse { error ->
                // Cancellation is not a network error: a cancelled sweep / timed-out
                // lookup must propagate (lookupChannel maps its own timeout).
                if (error is kotlinx.coroutines.CancellationException) throw error
                onNetworkError()
                Log.w(TAG, "fetchChannelPage failed: ${error.javaClass.simpleName}")
                return@withContext FetchResult.NetworkError(error)
            }
            // The body is streamed: a connection dropped after the headers makes
            // `body.string()` throw. That is the same network failure as above, and
            // must not escape into the caller's coroutine (Add channel has no handler).
            try {
                response.use { handleResponse(it, username, reportNotModified) }
            } catch (error: java.io.IOException) {
                onNetworkError()
                Log.w(TAG, "fetchChannelPage body read failed: ${error.javaClass.simpleName}")
                FetchResult.NetworkError(error)
            }
        }
    }

    /**
     * Cheap "does this channel exist?" probe used by the Add channel sheet to validate user
     * input before subscribing. Reuses [fetchChannelPage] but classifies the outcome
     * differently — we care about validity, not freshness.
     *
     * Hard-capped at [LOOKUP_TIMEOUT_MS] so a stuck rate-limit gate (a sweep just
     * collected a 429 and pushed `gateUntilMs` 120 s out, the user then opens
     * Add-channel) doesn't freeze the UI for two minutes with no recourse —
     * the user gets a clear RateLimited result and can retry instead of
     * staring at a "Validating…" spinner that looks like the app died.
     */
    suspend fun lookupChannel(username: String, useCache: Boolean = false): LookupResult {
        val result = try {
            kotlinx.coroutines.withTimeout(LOOKUP_TIMEOUT_MS) {
                // reportNotModified = false: a lookup wants the channel card, so a
                // cache revalidation (useCache = true) must still yield a parsed page.
                fetchPage(buildTmePreviewUrl(username, null, null), username, useCache, reportNotModified = false)
            }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            // The most common cause is the rate-limit gate: surface that
            // explicitly so the UI can show "rate limited, try in N s" using
            // the deadline already on [gateUntilMs]. Falling back to network
            // error would be a worse UX (looks like a connectivity problem). The
            // connection-error gate is NOT a rate limit and falls through to
            // NetworkError — the reader is offline, not throttled.
            val remainingMs = (gateUntilMs.get() - nowMs()).coerceAtLeast(0L)
            return if (remainingMs > 0L) {
                LookupResult.RateLimited(remainingMs)
            } else {
                LookupResult.NetworkError(LookupTimeoutException())
            }
        }
        return when (result) {
            is FetchResult.Page -> {
                if (result.page.posts.isEmpty()) {
                    LookupResult.Empty(result.page.channel)
                } else {
                    LookupResult.Found(result.page.channel)
                }
            }
            FetchResult.NotFound -> LookupResult.NotFound
            FetchResult.PrivateChannel -> LookupResult.Private
            is FetchResult.RateLimited -> LookupResult.RateLimited(result.retryAfterMs)
            is FetchResult.NetworkError -> LookupResult.NetworkError(result.cause)
            FetchResult.NotModified -> {
                // Unreachable: lookups fetch with reportNotModified = false, so a 304
                // revalidation is parsed from the cached body instead. Treat as
                // NotFound for safety.
                LookupResult.NotFound
            }
            is FetchResult.ParseFailure -> LookupResult.ParseFailure
        }
    }

    private suspend fun handleResponse(
        response: Response,
        username: String,
        reportNotModified: Boolean,
    ): FetchResult {
        // OkHttp's Cache transparently serves a cached body on 304 — the visible
        // response.code is 200 even when the wire returned 304. Inspecting
        // networkResponse lets us detect "not modified" so the caller can skip
        // re-parsing 100KB of HTML it already has. Only meaningful when the
        // request was allowed to use cache; FORCE_NETWORK requests will always
        // see networkResponse with the actual wire code.
        // Any HTTP answer proves the route works again: drop the connection-error backoff.
        onHttpAnswer()
        if (reportNotModified && response.networkResponse?.code == 304) {
            return FetchResult.NotModified
        }
        when (response.code) {
            200 -> {
                // A real page is ~20-140 KB. Anything near [MAX_PAGE_BYTES] is not a
                // channel page (a captive portal, a misbehaving proxy): refuse it before
                // it becomes a multi-megabyte String and a jsoup tree on every sweep.
                val body = response.body.stringCapped(MAX_PAGE_BYTES) ?: run {
                    Log.w(TAG, "Oversized page refused")
                    return FetchResult.ParseFailure
                }
                // A page cut short still parses: jsoup closes the open tags, and the
                // last post comes out with its id but half a body and no date — which
                // ingest would then write over the good copy. Every real page ends
                // with the closing tag (followed only by a "page generated in" comment),
                // so its absence means an incomplete delivery.
                if (!body.takeLast(PAGE_TAIL_CHARS).contains("</html>", ignoreCase = true)) {
                    Log.w(TAG, "Incomplete page (body length=${body.length})")
                    return FetchResult.NetworkError(java.io.IOException("incomplete page"))
                }
                // On [PARSE_DISPATCHER], not the IO thread this runs on: a sweep has up to
                // [WebFeedSource.DEFAULT_CONCURRENCY] pages in flight, and parsing them all
                // at once kept that many cores busy next to the UI. The parse is bounded to
                // two cores; the downloads themselves still overlap.
                // A throw from the parser (an unexpected page shape the per-post guard
                // doesn't cover) is this page's failure, never the caller's crash: the
                // background check and the history loaders have no handler of their own.
                val page = runCatching { withContext(PARSE_DISPATCHER) { TmePageParser.parse(body, username) } }
                    .warnRedactedUnlessCancelled(TAG, "page parse")
                    .getOrNull()
                if (page == null) {
                    Log.w(TAG, "Parse failed (body length=${body.length})")
                    if (BuildConfig.DEBUG) {
                        // Diagnostic: when the parser declines a 200 response, the body
                        // is almost always Telegram serving us a different page variant
                        // (e.g. mobile landing, login wall) due to UA / TLS fingerprint
                        // sniffing. The first 400 chars typically contain the <title>
                        // and meta tags that identify which variant — enough to
                        // diagnose without dumping all 100+ KB into logcat.
                        Log.w(TAG, "  head: ${body.take(400).replace('\n', ' ')}")
                        Log.w(TAG, "  ctype: ${response.header("Content-Type")} server: ${response.header("Server")}")
                    }
                    return FetchResult.ParseFailure
                }
                return FetchResult.Page(
                    page = page,
                    etag = response.header("ETag"),
                    lastModified = response.header("Last-Modified"),
                    // A body OkHttp served from its disk cache without asking the wire can
                    // be an older copy of the page; see [FetchResult.Page.fromNetwork].
                    fromNetwork = response.networkResponse != null,
                )
            }
            404 -> return FetchResult.NotFound
            // Telegram's edge sends BOTH shapes for "no /s/ preview available":
            //   • 403 — historic / rare. Still kept as a fallback.
            //   • 301/302 with Location: t.me/<u> (no `/s/`) — the modern path,
            //     fires for private channels AND for handles that resolve to a
            //     user/bot rather than a channel. With followRedirects=false in
            //     [defaultHttpClient] (intentional, so we can detect the shape),
            //     we receive the bare redirect and must classify it ourselves.
            //     A redirect to anywhere else (rare; Telegram's fault) maps to
            //     a generic NetworkError so we don't silently absorb breaking
            //     edge changes as "private". Without this branch, the 302 path
            //     fell through to "else → NetworkError(IOException(\"HTTP 302\"))"
            //     and the user saw "network error, retry" instead of the correct
            //     "private channel" CTA.
            403 -> return FetchResult.PrivateChannel
            301, 302, 307, 308 ->
                return classifyRedirect(response.code, response.header("Location").orEmpty())
            429 -> {
                val retrySec = response.header("Retry-After")?.toLongOrNull() ?: DEFAULT_BACKOFF_SEC
                val capped = retrySec.coerceAtMost(MAX_BACKOFF_SEC)
                pushGate(capped * 1000L, rateLimit = true)
                Log.w(TAG, "429 from t.me/s/ — backing off ${capped}s")
                return FetchResult.RateLimited(capped * 1000L)
            }
            in 500..599 -> {
                pushGate(SERVER_ERROR_BACKOFF_SEC * 1000L)
                return FetchResult.NetworkError(IOException("HTTP ${response.code}"))
            }
            else -> return FetchResult.NetworkError(IOException("HTTP ${response.code}"))
        }
    }

    /** True while a 429 / 5xx / connection-error backoff holds every t.me request back. */
    val isGateActive: Boolean get() = nowMs().let { now -> gateUntilMs.get() > now || networkGateUntilMs.get() > now }

    /** True while a 429's backoff is up — t.me's own rate limit, not a 5xx or a connection error. */
    val isRateLimited: Boolean get() = rateLimitedUntilMs.get() > nowMs()

    /**
     * The single-post embed page `t.me/<username>/<seq>?embed=1&mode=tme` as HTML, or null
     * on any failure. Read only by [WebForwardResolver], one post at a time. Never waits
     * on the gate: while a backoff holds, the caller skips the post instead. A 429 / 5xx
     * pushes the shared gate like a page fetch, so the next sweep backs off too.
     */
    suspend fun fetchPostEmbed(username: String, seq: Long): String? {
        val url = buildTmeEmbedUrl(username, seq) ?: return null
        if (isGateActive) return null
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml")
            .header("Accept-Language", ACCEPT_LANGUAGE)
            .build()
        return withContext(Dispatchers.IO) {
            val response = runCatching { execute(request) }.getOrElse { error ->
                if (error is kotlinx.coroutines.CancellationException) throw error
                onNetworkError()
                Log.w(TAG, "fetchPostEmbed failed: ${error.javaClass.simpleName}")
                return@withContext null
            }
            try {
                response.use {
                    onHttpAnswer()
                    when (it.code) {
                        // An oversized embed is no post page: treated like any other miss.
                        200 -> it.body.stringCapped(MAX_PAGE_BYTES)
                        HTTP_TOO_MANY_REQUESTS -> {
                            val retrySec = it.header("Retry-After")?.toLongOrNull() ?: DEFAULT_BACKOFF_SEC
                            pushGate(retrySec.coerceAtMost(MAX_BACKOFF_SEC) * 1000L, rateLimit = true)
                            null
                        }
                        in 500..599 -> {
                            pushGate(SERVER_ERROR_BACKOFF_SEC * 1000L)
                            null
                        }
                        else -> null
                    }
                }
            } catch (error: IOException) {
                onNetworkError()
                Log.w(TAG, "fetchPostEmbed body read failed: ${error.javaClass.simpleName}")
                null
            }
        }
    }

    /**
     * Report anonymous views the way t.me's own page script does: `POST t.me/v/` with the
     * form field `views=<token>;<token>;…`, the tokens being the `data-view` attributes of
     * the posts read (see [WebViewReporter], which batches one channel per call). Same
     * browser headers as the page fetch, plus the `X-Requested-With` an XHR carries and
     * the channel page as `Referer`, as the browser sends them.
     *
     * Fire and forget: the response body is ignored and always closed, a failure is only
     * logged, nothing is retried. A 429 still pushes the shared gate, so the next page
     * fetch backs off too. Never waits on the gate — the caller skips the send instead.
     */
    suspend fun postViews(username: String, tokens: List<String>) {
        if (tokens.isEmpty()) return
        val referer = buildTmePreviewUrl(username, before = null, after = null) ?: return
        val request = Request.Builder()
            .url(VIEWS_URL)
            .header("User-Agent", USER_AGENT)
            .header("Accept-Language", ACCEPT_LANGUAGE)
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Referer", referer)
            .post(okhttp3.FormBody.Builder().add("views", tokens.joinToString(";")).build())
            .build()
        withContext(Dispatchers.IO) {
            try {
                execute(request).use { response ->
                    if (response.code == HTTP_TOO_MANY_REQUESTS) {
                        val retrySec = response.header("Retry-After")?.toLongOrNull() ?: DEFAULT_BACKOFF_SEC
                        pushGate(retrySec.coerceAtMost(MAX_BACKOFF_SEC) * 1000L, rateLimit = true)
                    }
                    if (!response.isSuccessful) Log.w(TAG, "postViews: HTTP ${response.code}")
                }
            } catch (error: IOException) {
                Log.w(TAG, "postViews failed: ${error.javaClass.simpleName}")
            }
        }
    }

    private suspend fun awaitGate() {
        // Loop, not single-shot: with [fetchSemaphore] permitting up to 6 concurrent
        // fetchChannelPage calls, all six can read [gateUntilMs] before the first
        // one of them hits a 429 and pushes a fresh deadline. Without re-checking,
        // the other five sail past awaitGate and fire requests into the rate-limit
        // window — earning five more 429s and pushing the gate further out for
        // every other in-flight request. Reading after each delay closes the race:
        // any 429 issued during our wait extends the deadline and we keep sleeping
        // until the deadline truly is in the past.
        while (true) {
            val until = maxOf(gateUntilMs.get(), networkGateUntilMs.get())
            val now = nowMs()
            if (until <= now) return
            delay(until - now)
        }
    }

    /**
     * A 429 answered to one of the app's other t.me requests (custom emoji, comments): the
     * limit is per address, so it holds the page fetches back like one of their own.
     * [retryAfterSec] = the response's Retry-After, null when it had none.
     */
    fun reportRateLimited(retryAfterSec: Long?) =
        pushGate((retryAfterSec ?: DEFAULT_BACKOFF_SEC).coerceAtMost(MAX_BACKOFF_SEC) * 1000L, rateLimit = true)

    private fun pushGate(durationMs: Long, rateLimit: Boolean = false) {
        val deadline = nowMs() + durationMs
        gateUntilMs.updateAndGet { existing -> maxOf(existing, deadline) }
        if (rateLimit) rateLimitedUntilMs.updateAndGet { existing -> maxOf(existing, deadline) }
    }

    /** A request failed below HTTP (connect, TLS, timeout, dropped body): back off a little more. */
    private fun onNetworkError() {
        val deadline = nowMs() + networkBackoffMs(consecutiveNetworkErrors.incrementAndGet())
        networkGateUntilMs.updateAndGet { existing -> maxOf(existing, deadline) }
    }

    private fun onHttpAnswer() {
        consecutiveNetworkErrors.set(0)
        networkGateUntilMs.set(0L)
    }

    // Deliberately NOT wrapped in its own withContext: a dispatcher hop on return
    // would re-check cancellation after the Response was delivered and drop it
    // unclosed. Callers already run this on Dispatchers.IO.
    private suspend fun execute(request: Request): Response =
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

    companion object {
        /** How far from the end of a page the closing `</html>` is looked for. */
        private const val PAGE_TAIL_CHARS = 256

        /** Largest t.me HTML page body accepted (channel pages, embeds, the comments
         *  widget); real pages are under 150 KB. */
        internal const val MAX_PAGE_BYTES = 4L * 1024 * 1024

        /**
         * Where channel pages are parsed: at most two at a time, on the CPU pool. See the
         * parse call in [handleResponse].
         */
        private val PARSE_DISPATCHER = Dispatchers.Default.limitedParallelism(2)

        private const val TAG = "WebTelegram"

        /** t.me's anonymous view counter, the endpoint its page script posts to. */
        private const val VIEWS_URL = "https://t.me/v/"
        private const val HTTP_TOO_MANY_REQUESTS = 429

        // Desktop-Chrome UA. Telegram's edge serves THREE different versions of t.me/<u>:
        //   • mobile UA → ~2 KB "Open in app" landing page
        //   • OkHttp default / generic → ~20 KB partial template (no channel history)
        //   • desktop browser UA → ~136 KB full /s/ preview with posts
        // We need the third one. Empirically verified against 8 channels (durov,
        // telegram, nexta_live, …) at the time of authoring; if Telegram changes their
        // UA-sniffing rules, [TmePageParser] will detect the missing
        // .tgme_channel_info_header_title and surface ParseFailure to the caller.
        // No app-identifying suffix: contradicts the "anonymous" promise — a
        // `Hortay/<version>` tail makes every guest-mode request trivially
        // attributable in Telegram's edge logs (and to anyone else on-path).
        // We emit a plain Chrome-on-Linux UA, indistinguishable from a real
        // browser at the HTTP layer.
        internal const val USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"

        // Computed once at class-load — Locale changes are rare enough at runtime
        // (system-settings round trip) that a per-request alloc isn't justified, and
        // a refresh on every fetch would in turn become a fingerprint bit if Locale
        // changed mid-session. Format mirrors what a desktop browser sends:
        // "<tag>,<tag>;q=0.9,en;q=0.8" — primary preference, then English fallback so
        // pages that don't have the user's locale degrade to readable English instead
        // of whatever Telegram's edge picks by IP.
        internal val ACCEPT_LANGUAGE: String = run {
            val tag = Locale.getDefault().toLanguageTag()
            if (tag.equals("en", ignoreCase = true) || tag.startsWith("en-", ignoreCase = true)) {
                "$tag,en;q=0.9"
            } else {
                "$tag,en;q=0.8"
            }
        }

        // Cap on per-429 backoff. Picked to stay below user-visible timeout perception
        // (5 min is already very long) while honoring Telegram's signal. Shorter than
        // TdClient's FLOOD_WAIT_CAP because t.me/s/ recovers faster than MTProto floods.
        private const val MAX_BACKOFF_SEC = 120L
        private const val DEFAULT_BACKOFF_SEC = 30L

        // Cap on [lookupChannel] so the AddChannelSheet can't deadlock the UI
        // for the full ~120 s rate-limit gate. 15 s lets a slow but live
        // 3G connection complete a real lookup; longer than that is almost
        // always a stuck gate or a dropped connection — neither benefits from
        // continued waiting.
        private const val LOOKUP_TIMEOUT_MS = 15_000L
        // Treat 5xx as a transient signal: short backoff, retry on next poll cycle.
        private const val SERVER_ERROR_BACKOFF_SEC = 10L

        private const val NETWORK_BACKOFF_BASE_MS = 1_000L
        private const val NETWORK_BACKOFF_MAX_MS = 30_000L

        /**
         * Connection-error backoff after the [failures]-th failure in a row: 1, 2, 4, 8,
         * 16, then 30 s. Short on purpose — the first answer clears it, and a reader who
         * pulls to refresh right after the network returns waits at most one step.
         * Bounding a sweep against a dead network is the sweep's own job
         * ([WebFeedSource]'s sweep brake); this only spaces what still gets through.
         */
        internal fun networkBackoffMs(failures: Int): Long {
            if (failures <= 0) return 0L
            val shift = (failures - 1).coerceAtMost(5)
            return (NETWORK_BACKOFF_BASE_MS shl shift).coerceAtMost(NETWORK_BACKOFF_MAX_MS)
        }

        /**
         * Build the default HTTP client. Pass a [cacheDir] to enable disk-backed
         * conditional GET (recommended) — typically the app's
         * `Context.cacheDir / "web-http"`. When null, no HTTP cache is used and
         * every fetch is a full body download.
         *
         * Cache size: 10 MB. Enough room for ~150 channel preview pages (each
         * ~30-100 KB compressed). DiskLruCache evicts least-recently-used entries
         * when full so a 200-channel rotation degrades gracefully.
         *
         * [configure] runs last, before `build()` — the app graph installs the proxy routing
         * there ([dev.lyo.hortay.data.proxy.WebProxyRouting.install]).
         */
        fun defaultHttpClient(
            cacheDir: File? = null,
            configure: (OkHttpClient.Builder) -> OkHttpClient.Builder = { it },
        ): OkHttpClient {
            val builder = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .callTimeout(20, TimeUnit.SECONDS)
                // Aggressive connection reuse during a sweep: 200-channel fan-out
                // benefits from a wider pool than OkHttp's default 5. Idle keep-
                // alive shortened from 5 minutes → 60 seconds because tier-2
                // sweeps fire at 5-minute intervals at most: a 5-minute idle
                // window keeps 8 sockets alive across the *entire* gap between
                // sweeps, draining radio "tail" energy for nothing. 60 seconds
                // amortises the connection setup over a single sweep but lets
                // sockets close cleanly between them.
                .connectionPool(okhttp3.ConnectionPool(8, 60, TimeUnit.SECONDS))
                // Disable redirect-following for /s/<u> probes so we can detect the
                // "private channel" redirect (t.me/s/foo → t.me/foo) cleanly. We then
                // surface it as PrivateChannel rather than chasing the destination.
                .followRedirects(false)
                .followSslRedirects(false)
            if (cacheDir != null) {
                if (!cacheDir.exists()) cacheDir.mkdirs()
                builder.cache(Cache(cacheDir, HTTP_CACHE_SIZE_BYTES))
            }
            return configure(builder).build()
        }

        private const val HTTP_CACHE_SIZE_BYTES = 10L * 1024 * 1024
    }
}

/**
 * The body as a string, or null when it is longer than [maxBytes] — checked before the
 * text is decoded, so a captive portal, a misbehaving proxy or a hostile endpoint can't
 * turn one response into a multi-megabyte String (and a jsoup tree or JSON parse) the way
 * a plain [ResponseBody.string] would. At most [maxBytes] + 1 bytes are ever buffered.
 * A connection dropped mid-body still throws [IOException], as [ResponseBody.string] does.
 * Shared by every guest-mode HTTP read (pages, the comments widget, emoji JSON, the
 * suggestions list).
 */
internal fun ResponseBody.stringCapped(maxBytes: Long): String? {
    // `request` is true when more than [maxBytes] bytes are available; false means the
    // source hit its end first, so the whole body is already in the buffer.
    if (source().request(maxBytes + 1)) return null
    return string()
}

/**
 * `https://t.me/s/<username>` with optional `before` / `after` cursors and a post-search
 * [query] (`?q=`), or null when
 * [username] isn't a plain handle. The handle goes in as one encoded path segment AND
 * is checked against [WEB_FETCH_HANDLE_REGEX] first: segment encoding alone escapes `/`
 * and `?`, but OkHttp still resolves a `.` / `..` segment, so only the allowlist
 * guarantees no input can move the request off the channel's preview page. The bound
 * is ASCII letters / digits / underscores, 1-32 chars — looser than
 * [parseUsernameFromInput] so every handle already stored in `web.db` stays fetchable.
 *
 * Top-level + internal for unit tests.
 */
internal fun buildTmePreviewUrl(username: String, before: String?, after: String?, query: String? = null): String? {
    if (!WEB_FETCH_HANDLE_REGEX.matches(username)) return null
    val builder = HttpUrl.Builder()
        .scheme("https")
        .host("t.me")
        .addPathSegment("s")
        .addPathSegment(username)
    if (query != null) builder.addQueryParameter("q", query)
    if (before != null) builder.addQueryParameter("before", before)
    if (after != null) builder.addQueryParameter("after", after)
    return builder.build().toString()
}

/**
 * `https://t.me/<username>/<seq>?embed=1&mode=tme`, the page Telegram's post widget loads.
 * Null for a handle [buildTmePreviewUrl] would refuse, or a non-positive [seq].
 */
internal fun buildTmeEmbedUrl(username: String, seq: Long): String? {
    if (!WEB_FETCH_HANDLE_REGEX.matches(username) || seq <= 0L) return null
    return HttpUrl.Builder()
        .scheme("https")
        .host("t.me")
        .addPathSegment(username)
        .addPathSegment(seq.toString())
        .addQueryParameter("embed", "1")
        .addQueryParameter("mode", "tme")
        .build()
        .toString()
}

private val WEB_FETCH_HANDLE_REGEX = Regex("""[A-Za-z0-9_]{1,32}""")

/**
 * Classify a 30x redirect target from a `t.me/s/<u>` probe. Telegram redirects a
 * private channel (or a handle that resolves to a user / bot) to its bare root
 * `t.me/<username>` with no message path — that's the [FetchResult.PrivateChannel]
 * signal. A redirect carrying a `/<seq>` post permalink is a PUBLIC post link, and
 * any other target is an unexpected edge change; both map to [FetchResult.NetworkError]
 * so we don't silently absorb a breaking change (or a public post) as "private".
 *
 * Top-level + internal so the classification is unit-testable without spinning up
 * an OkHttp stack.
 */
internal fun classifyRedirect(code: Int, location: String): FetchResult =
    if (BARE_TME_ROOT_REGEX.matches(location.trim())) {
        FetchResult.PrivateChannel
    } else {
        FetchResult.NetworkError(IOException("HTTP $code → $location"))
    }

// Bare channel root: `t.me/<username>` — or the same as a relative `Location`
// (`/<username>`), which HTTP allows — with an optional trailing slash and no
// further path. Excludes post permalinks (`t.me/<u>/<seq>`) and the `/s/` preview
// path (`t.me/s/<u>` carries an extra segment, so the anchored match rejects it).
private val BARE_TME_ROOT_REGEX =
    Regex("""^(?:https?://t\.me)?/[A-Za-z][A-Za-z0-9_]{1,31}/?$""")

/** Result of a single fetch. Covers every branch the scheduler needs to handle. */
sealed interface FetchResult {
    /**
     * Successful fetch with a parsed page. [etag] / [lastModified] are surfaced so
     * [dev.lyo.hortay.data.web.WebRepository.ingestPage] can persist them — even
     * though OkHttp's cache also stores validators on disk, having them in the DB
     * lets us debug "did this fetch revalidate?" without an OkHttp Cache dump.
     */
    data class Page(
        val page: WebChannelPage,
        val etag: String?,
        val lastModified: String?,
        /**
         * The body came from the server in this request (a 200, or a 304 that revalidated
         * the cached copy), not from OkHttp's cache alone. Only such a newest page proves
         * what the channel's newest posts are now — the condition for dropping stored posts
         * above it ([dev.lyo.hortay.data.web.WebRepository.ingestPage] `pruneAboveNewest`).
         */
        val fromNetwork: Boolean = true,
    ) : FetchResult
    /** Conditional GET hit — caller's existing data is still valid. */
    data object NotModified : FetchResult
    /** Channel doesn't exist or was deleted. */
    data object NotFound : FetchResult
    /**
     * Channel exists but isn't publicly viewable. t.me/s/<u> 302-redirects to
     * t.me/<u> in this case, which we don't follow.
     */
    data object PrivateChannel : FetchResult
    data class RateLimited(val retryAfterMs: Long) : FetchResult
    data class NetworkError(val cause: Throwable) : FetchResult
    /** HTML returned but parser couldn't make sense of it. Telegram changed something. */
    data object ParseFailure : FetchResult
}

/**
 * Sentinel thrown when [WebTelegramClient.lookupChannel]'s 15 s deadline
 * elapses without a rate-limit-gate hit (so we can't blame the gate). Carries
 * no message: the consumer is expected to look up a localised string
 * (`R.string.web_lookup_timed_out`) when it sees this type, rather than
 * leaking an English literal through `e.message`.
 */
class LookupTimeoutException : IOException()

/** Result of [WebTelegramClient.lookupChannel] — a UX-shaped subset of [FetchResult]. */
sealed interface LookupResult {
    data class Found(val channel: WebChannelInfo) : LookupResult
    /** Channel exists but had no posts visible. Still a valid subscription target. */
    data class Empty(val channel: WebChannelInfo) : LookupResult
    data object NotFound : LookupResult
    data object Private : LookupResult
    data class RateLimited(val retryAfterMs: Long) : LookupResult
    data class NetworkError(val cause: Throwable) : LookupResult
    data object ParseFailure : LookupResult
}

/**
 * Smart-paste helper for the Add channel sheet. Accepts:
 *   - "@durov"
 *   - "durov"
 *   - "https://t.me/durov"
 *   - "t.me/durov"
 *   - "https://t.me/durov/123" (post link — strips message id)
 *   - "tg://resolve?domain=durov"
 *
 * Returns null when the input doesn't match a Telegram public username pattern.
 * Telegram historically required 5-32 chars; Fragment-auctioned and Premium-short
 * usernames now go as short as 2 characters (e.g. `@io`, `@no`). We encode the
 * loosest bound here — must start with a letter, ASCII letters/digits/underscores,
 * length 2-32 — so an obvious typo still fails fast without a network round-trip,
 * but legitimate short handles aren't pre-rejected by us before t.me has a say.
 *
 * Result is lowercased: Telegram treats `@Durov` and `@durov` as the same handle
 * server-side, but our SQLite primary key on `channel.username` is case-sensitive
 * by default. Without normalising at the boundary, "Durov" and "durov" would
 * become two distinct subscriptions pointing at the same channel — both fetching,
 * both visible in the channels list, both showing the same content twice in the
 * feed. Normalising here is the single point that catches every entry path
 * (manual paste, curated tap, deep link, clipboard auto-paste).
 */
fun parseUsernameFromInput(input: String): String? {
    val trimmed = input.trim()
    if (trimmed.isEmpty()) return null

    // tg://resolve?domain=<name>
    Regex("""^tg://resolve\?(?:.*&)?domain=([A-Za-z][A-Za-z0-9_]{1,31})\b""")
        .find(trimmed)
        ?.let { return it.groupValues[1].lowercase() }

    // https://t.me/<name>(/<msg>)? or t.me/<name>
    Regex("""^(?:https?://)?t\.me/(?:s/)?([A-Za-z][A-Za-z0-9_]{1,31})(?:/\d+)?/?$""")
        .find(trimmed)
        ?.let { return it.groupValues[1].lowercase() }

    // @<name> or bare <name>
    val bare = trimmed.removePrefix("@")
    if (bare.matches(Regex("""[A-Za-z][A-Za-z0-9_]{1,31}"""))) return bare.lowercase()

    return null
}
