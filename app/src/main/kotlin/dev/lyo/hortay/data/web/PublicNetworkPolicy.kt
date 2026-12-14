package dev.lyo.hortay.data.web

import dev.lyo.hortay.data.proxy.WebProxyRoute
import dev.lyo.hortay.data.proxy.WebProxyRouting
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.ProtocolException
import java.net.UnknownHostException

/**
 * Keeps the URL-media client ([dev.lyo.hortay.AppGraph.webMediaHttpClient]: Coil images,
 * ExoPlayer URL streams, link-preview pictures, model / speech-pack / update downloads) on the
 * public internet for the WHOLE request, not only for the URL a page named.
 *
 * [TmePageParser.isSafeHttpsUrl] checks the first URL's host by shape. That alone is not enough
 * for loads that start without a tap: a public host can answer with a redirect to
 * `https://192.168.1.1/`, and a public NAME can resolve to `10.0.0.1` (DNS rebinding, or a hostile
 * authoritative server). Either way the phone would probe the reader's own network — and tell
 * the page's owner what answered — the moment a post scrolled into view. So:
 *
 *  - **Every hop's host is checked before it is dialled.** Redirects are followed by
 *    [RedirectInterceptor] here instead of by OkHttp (`followRedirects(false)`): a network
 *    interceptor would run only AFTER the connection to the hop was made — the TCP connect and
 *    TLS ClientHello to a private address would already have left. A hop must be http(s) on the
 *    scheme's default port with a public DNS name ([TmePageParser.isPublicHostName]: no IP
 *    literals — OkHttp dials those without asking [Dns] at all — no `localhost`, `.local`,
 *    single-label names).
 *  - **Every resolved address is checked** ([PublicOnlyDns], [PublicAddresses]) on the direct
 *    route: loopback, private, link-local, CGNAT, multicast, reserved, ULA, IPv4-mapped /
 *    NAT64 / 6to4 addresses that embed one of those are dropped; a name with no public address
 *    left fails as [UnknownHostException], an ordinary network error for every caller.
 *
 * **Through a proxy** the target is resolved where the proxy is: SOCKS5 gets the host NAME
 * (the routing's per-host 240.x placeholder, passed through unchanged here — [WebProxyRouting]'s
 * socket refuses a placeholder on any other route), and an HTTP-CONNECT proxy is handed the name
 * in its CONNECT line, so OkHttp never resolves it locally. Which addresses the proxy then
 * reaches is the proxy's business (it is the reader's network edge, not the phone); the per-hop
 * host check still applies. The HTTP proxy's own host IS resolved here and is exempt — a proxy
 * on the reader's LAN is a legitimate setup. [WebProxyRoute.Blocked] is untouched: the routing's
 * DNS refuses before this wrapper sees a result.
 */
object PublicNetworkPolicy {

    /** OkHttp's own limit (`RetryAndFollowUpInterceptor.MAX_FOLLOW_UPS`). */
    internal const val MAX_REDIRECTS = 20

    /** Apply the policy to a client built from the routed [webHttpClient][dev.lyo.hortay.AppGraph.webHttpClient]. */
    fun install(builder: OkHttpClient.Builder, routing: WebProxyRouting): OkHttpClient.Builder = builder
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor(RedirectInterceptor())
        .dns(PublicOnlyDns(delegate = routing.dns, route = { routing.current().route }))

    /**
     * [client] without the policy: OkHttp follows redirects again and resolves through the
     * routing's DNS directly. Only for a debug build's local update manifest
     * (`-PhortayUpdateManifestUrl=http://10.0.2.2:…`), which is private by design.
     */
    fun lifted(client: OkHttpClient): OkHttpClient {
        val dns = client.dns
        return client.newBuilder()
            .apply { interceptors().removeAll { it is RedirectInterceptor } }
            .dns(if (dns is PublicOnlyDns) dns.delegate else dns)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /** Whether a request may be sent to [url]: see the class KDoc. */
    fun isAllowedUrl(url: HttpUrl): Boolean {
        val defaultPort = when (url.scheme) {
            "https" -> HTTPS_PORT
            "http" -> HTTP_PORT
            else -> return false
        }
        return url.port == defaultPort && TmePageParser.isPublicHostName(url.host)
    }

    /**
     * Follows redirects itself so each hop is checked BEFORE it is dialled (see the class KDoc).
     * Mirrors OkHttp's follow-up rules for the codes it follows: 303, and 301 / 302 on anything
     * but GET / HEAD, become a bodiless GET; 307 / 308 keep the method and body; the
     * `Authorization` header is dropped when the host changes. Other headers (a `Range`, say)
     * are kept, as OkHttp keeps them.
     */
    internal class RedirectInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            var request = chain.request()
            var redirects = 0
            while (true) {
                if (!isAllowedUrl(request.url)) throw IOException("Refused a non-public address")
                val response = chain.proceed(request)
                val next = followUp(request, response) ?: return response
                response.close()
                if (++redirects > MAX_REDIRECTS) throw ProtocolException("Too many redirects: $redirects")
                request = next
            }
        }

        private fun followUp(request: Request, response: Response): Request? {
            val code = response.code
            if (code !in REDIRECT_CODES) return null
            val location = response.header("Location") ?: return null
            val url = request.url.resolve(location) ?: return null
            val builder = request.newBuilder().url(url)
            val method = request.method
            val toGet = code == HTTP_SEE_OTHER ||
                ((code == HTTP_MOVED_PERM || code == HTTP_MOVED_TEMP) && method != "GET" && method != "HEAD")
            if (toGet) {
                builder.method(if (method == "HEAD") "HEAD" else "GET", null)
                    .removeHeader("Transfer-Encoding")
                    .removeHeader("Content-Length")
                    .removeHeader("Content-Type")
            }
            if (!url.host.equals(request.url.host, ignoreCase = true)) builder.removeHeader("Authorization")
            return builder.build()
        }
    }

    /**
     * Drops every resolved address that isn't public (see [PublicAddresses]). On the SOCKS5 route
     * the routing's placeholder for the very name looked up passes (remote DNS, see the class
     * KDoc); on the HTTP-CONNECT route the proxy's own host is resolved unfiltered. The route is
     * read once per lookup — if it changes right after, the routing's socket refuses a target
     * that doesn't fit the route it was opened under, so a stale answer can't leak either way.
     */
    internal class PublicOnlyDns(
        val delegate: Dns,
        private val route: () -> WebProxyRoute,
    ) : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val current = route()
            if (current is WebProxyRoute.Http && current.host.equals(hostname, ignoreCase = true)) {
                return delegate.lookup(hostname)
            }
            val placeholder = if (current is WebProxyRoute.Socks5) WebProxyRouting.placeholderFor(hostname) else null
            val kept = delegate.lookup(hostname).filter { address ->
                (placeholder != null && address.address.contentEquals(placeholder.address)) ||
                    PublicAddresses.isPublic(address)
            }
            if (kept.isEmpty()) throw UnknownHostException("No public address for this host")
            return kept
        }
    }

    private const val HTTP_PORT = 80
    private const val HTTPS_PORT = 443
    private const val HTTP_MOVED_PERM = 301
    private const val HTTP_MOVED_TEMP = 302
    private const val HTTP_SEE_OTHER = 303
    private val REDIRECT_CODES = setOf(HTTP_MOVED_PERM, HTTP_MOVED_TEMP, HTTP_SEE_OTHER, 307, 308)
}

/**
 * Whether an address is on the public internet — the set a page-driven fetch may reach on the
 * direct route ([PublicNetworkPolicy]). Refuses (IANA special-purpose registries):
 *
 * IPv4: `0/8` (this network, incl. 0.0.0.0), `10/8`, `100.64/10` (CGNAT, carrier-internal),
 * `127/8`, `169.254/16` (link-local, incl. cloud metadata), `172.16/12`, `192.0.0/24`,
 * `192.0.2/24`, `198.51.100/24`, `203.0.113/24` (documentation), `192.88.99/24` (6to4 relay),
 * `192.168/16`, `198.18/15` (benchmarking), `224/4` (multicast), `240/4` (reserved, incl.
 * broadcast).
 *
 * IPv6: `::` and `::1`, IPv4-compatible `::/96`, `100::/64` (discard), `2001:db8::/32`
 * (documentation), `fc00::/7` (ULA), `fe80::/10` (link-local), `fec0::/10` (site-local),
 * `ff00::/8` (multicast), `64:ff9b:1::/48` (local-use NAT64). Addresses that embed an IPv4 one —
 * IPv4-mapped `::ffff:0:0/96`, NAT64 `64:ff9b::/96` (DNS64 on IPv6-only carriers synthesises
 * these for EVERY IPv4 site, so they can't be refused wholesale) and 6to4 `2002::/16` — are
 * judged by the embedded IPv4 address.
 */
object PublicAddresses {

    fun isPublic(address: InetAddress): Boolean = when (address) {
        is Inet4Address -> isPublicV4(address.address)
        is Inet6Address -> isPublicV6(address.address)
        else -> false
    }

    /** [raw] is a 4-byte IPv4 or 16-byte IPv6 address in network order. */
    fun isPublic(raw: ByteArray): Boolean = when (raw.size) {
        IPV4_BYTES -> isPublicV4(raw)
        IPV6_BYTES -> isPublicV6(raw)
        else -> false
    }

    private fun isPublicV4(raw: ByteArray): Boolean {
        val a = raw[0].u()
        val b = raw[1].u()
        val c = raw[2].u()
        return when {
            a == 0 || a == 10 || a == 127 -> false
            a == 100 && b in 64..127 -> false
            a == 169 && b == 254 -> false
            a == 172 && b in 16..31 -> false
            a == 192 && b == 0 && (c == 0 || c == 2) -> false
            a == 192 && b == 88 && c == 99 -> false
            a == 192 && b == 168 -> false
            a == 198 && (b == 18 || b == 19) -> false
            a == 198 && b == 51 && c == 100 -> false
            a == 203 && b == 0 && c == 113 -> false
            a >= 224 -> false
            else -> true
        }
    }

    private fun isPublicV6(raw: ByteArray): Boolean {
        val first = raw[0].u()
        val second = raw[1].u()
        val word0 = (first shl 8) or second
        val word1 = (raw[2].u() shl 8) or raw[3].u()
        val zeroTo = { end: Int -> (0 until end).all { raw[it].toInt() == 0 } }
        return when {
            // ::/96 — unspecified, loopback and the deprecated IPv4-compatible block.
            zeroTo(12) -> false
            // ::ffff:a.b.c.d — IPv4-mapped.
            zeroTo(10) && raw[10].u() == 0xFF && raw[11].u() == 0xFF -> isPublicV4(raw.copyOfRange(12, 16))
            // 64:ff9b::/96 — well-known NAT64 prefix.
            word0 == 0x0064 && word1 == 0xFF9B && (4 until 12).all { raw[it].toInt() == 0 } ->
                isPublicV4(raw.copyOfRange(12, 16))
            // 64:ff9b:1::/48 — local-use NAT64.
            word0 == 0x0064 && word1 == 0xFF9B && raw[4].toInt() == 0 && raw[5].u() == 1 -> false
            // 100::/64 — discard-only.
            word0 == 0x0100 && word1 == 0 && raw[4].toInt() == 0 && raw[5].toInt() == 0 &&
                raw[6].toInt() == 0 && raw[7].toInt() == 0 -> false
            // 2001:db8::/32 — documentation.
            word0 == 0x2001 && word1 == 0x0DB8 -> false
            // 2002::/16 — 6to4, the IPv4 address in bytes 2..5.
            word0 == 0x2002 -> isPublicV4(raw.copyOfRange(2, 6))
            // fc00::/7 — unique local.
            (first and 0xFE) == 0xFC -> false
            // fe80::/10 link-local, fec0::/10 site-local.
            first == 0xFE && (second and 0xC0) in LOCAL_SCOPES -> false
            // ff00::/8 — multicast.
            first == 0xFF -> false
            else -> true
        }
    }

    private fun Byte.u(): Int = toInt() and 0xFF

    private const val IPV4_BYTES = 4
    private const val IPV6_BYTES = 16

    /** Second-byte masks of fe80::/10 (link-local) and fec0::/10 (site-local). */
    private val LOCAL_SCOPES = setOf(0x80, 0xC0)
}
