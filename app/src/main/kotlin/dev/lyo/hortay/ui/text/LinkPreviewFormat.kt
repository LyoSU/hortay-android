package dev.lyo.hortay.ui.text

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import java.net.IDN
import java.net.URLDecoder

/**
 * Format a URL for human-eye display: scheme + bold authority + plain path/query/fragment,
 * with only the path/query/fragment truncated past [MAX_PRETTY_LEN] so a 2-line ellipsis
 * row never blows up the surrounding chrome on a long query string.
 *
 * Used by both the long-press link action sheet (`LinkActionsSheet`) and the masked-
 * link confirmation dialog (`ExternalLinkConfirmDialog`) so the same anti-phishing
 * affordance applies wherever we surface a URL to the user — the host is the security-
 * relevant part of any URL, bolding it puts the user's attention on what they're
 * actually about to open.
 *
 * **The authority is never dropped or rewritten into something else.** An earlier version
 * rebuilt the preview from `Uri.host` (lowercased, `www.` stripped) and dropped the port and
 * the userinfo, while the dialog then opened the original URL — so `https://bank.example:8443`
 * and `https://www.bank.example` both read as `bank.example`, and the reader confirmed a
 * destination they were not shown. Now (see [linkPreviewParts]):
 *  - the host is shown in full (`www.` kept), lowercased only — host names are
 *    case-insensitive, so this changes nothing about where the link goes;
 *  - a non-default port is shown (`:8443`); `:443` on https / `:80` on http is the same
 *    destination and is left out;
 *  - userinfo (`user:pass@`) is shown before the host, not bold, so `bank.example@evil.example`
 *    reads with `evil.example` emphasised — the host a browser really visits (after the last
 *    `@`). Only an over-long userinfo is shortened, from its start, because its job in a
 *    phishing URL is to push the real host out of a 2-line row;
 *  - an internationalised host is shown in its punycode ASCII form (`xn--…`), so a Cyrillic
 *    `а` posing as Latin `a` can't pass for the real domain. Percent-escapes in the host are
 *    decoded first, as browsers do, so `%65vil.example` shows as `evil.example`.
 *
 * Parsing works on the raw string, not `android.net.Uri`: the two disagree with browsers on
 * `\` and `@` (see `TelegramLinkResolver.hasAmbiguousAuthority`). Tabs and line breaks are
 * dropped first and `\` ends the authority, both as a browser reads the URL. A URL without an
 * authority (`mailto:`, `tel:`) or an unparsable one falls back to the raw string (truncated).
 */
internal fun prettyLinkPreview(raw: String): AnnotatedString {
    val parts = linkPreviewParts(raw) ?: return AnnotatedString(raw.take(MAX_PRETTY_LEN))
    return buildAnnotatedString {
        append(parts.scheme)
        append(parts.userInfo)
        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(parts.hostPort) }
        append(parts.tail)
    }
}

/**
 * The destination host as the reader should see it — punycode for an internationalised name,
 * plus a non-default port (`example.com:8443`) — or null when [raw] has no authority. Used by
 * the link-preview card, which shows where a tap really goes next to the publisher's name.
 */
internal fun linkDestinationHost(raw: String): String? = linkPreviewParts(raw)?.hostPort

/** Pieces of [prettyLinkPreview]; only [tail] is ever truncated. */
internal data class LinkPreviewParts(
    /** `https://`, or empty. */
    val scheme: String,
    /** `user:pass@` (possibly shortened from its start, see [MAX_USERINFO_LEN]), or empty. */
    val userInfo: String,
    /** Host (punycode when internationalised) plus `:port` when the port is non-default. */
    val hostPort: String,
    /** Path + query + fragment, truncated with `…` past the row budget. */
    val tail: String,
)

internal fun linkPreviewParts(raw: String): LinkPreviewParts? {
    // A browser drops tabs and line breaks anywhere in the URL before parsing it.
    val url = raw.trim().filterNot { it == '\t' || it == '\n' || it == '\r' }
    val colon = url.indexOf(':')
    if (colon <= 0) return null
    val schemeName = url.substring(0, colon)
    if (!schemeName.first().isLetter() || !schemeName.all { it.isLetterOrDigit() || it in "+-." }) return null
    var i = colon + 1
    while (i < url.length && (url[i] == '/' || url[i] == '\\')) i++
    // Opaque URLs (`mailto:x@y`, `tel:`) have no authority to emphasise.
    if (i - (colon + 1) < 2) return null
    val authorityEnd = url.indexOfAny(charArrayOf('/', '\\', '?', '#'), startIndex = i)
        .let { if (it < 0) url.length else it }
    val authority = url.substring(i, authorityEnd)
    if (authority.isEmpty()) return null

    // The host is after the LAST `@`, as in browsers and android.net.Uri alike.
    val at = authority.lastIndexOf('@')
    val rawUserInfo = if (at >= 0) authority.substring(0, at) else ""
    val hostAndPort = if (at >= 0) authority.substring(at + 1) else authority
    val (rawHost, port) = splitHostPort(hostAndPort)
    if (rawHost.isEmpty()) return null

    val scheme = schemeName.lowercase()
    val host = displayHost(rawHost)
    val defaultPort = when (scheme) {
        "https", "wss" -> "443"
        "http", "ws" -> "80"
        else -> null
    }
    val shownPort = port?.takeIf { it.isNotEmpty() && it.trimStart('0') != defaultPort }
    val hostPort = if (shownPort != null) "$host:$shownPort" else host
    val userInfo = when {
        at < 0 -> ""
        rawUserInfo.length > MAX_USERINFO_LEN -> "…" + rawUserInfo.takeLast(MAX_USERINFO_LEN) + "@"
        else -> "$rawUserInfo@"
    }

    val schemePrefix = "$scheme://"
    val rest = url.substring(authorityEnd)
    val budget = (MAX_PRETTY_LEN - schemePrefix.length - userInfo.length - hostPort.length).coerceAtLeast(0)
    val tail = if (rest.length > budget) rest.take(budget) + "…" else rest
    return LinkPreviewParts(schemePrefix, userInfo, hostPort, tail)
}

/** `host:port` → (host, port); IPv6 literals keep their brackets. */
private fun splitHostPort(hostAndPort: String): Pair<String, String?> {
    if (hostAndPort.startsWith("[")) {
        val close = hostAndPort.indexOf(']')
        if (close < 0) return hostAndPort to null
        val host = hostAndPort.substring(0, close + 1)
        val after = hostAndPort.substring(close + 1)
        return host to after.removePrefix(":").takeIf { after.startsWith(":") }
    }
    val colon = hostAndPort.lastIndexOf(':')
    return if (colon < 0) hostAndPort to null else hostAndPort.substring(0, colon) to hostAndPort.substring(colon + 1)
}

/**
 * The host a browser would contact, in a form that can't impersonate another one:
 * percent-escapes decoded, then IDNA to ASCII (punycode), lowercased. If the name can't be
 * converted, the raw text stays — still visible, never hidden.
 */
private fun displayHost(rawHost: String): String {
    if (rawHost.startsWith("[")) return rawHost.lowercase()
    val decoded = if ('%' in rawHost) {
        runCatching { URLDecoder.decode(rawHost.replace("+", "%2B"), "UTF-8") }.getOrDefault(rawHost)
    } else {
        rawHost
    }
    val ascii = if (decoded.all { it.code < 0x80 }) {
        decoded
    } else {
        runCatching { IDN.toASCII(decoded, IDN.ALLOW_UNASSIGNED) }.getOrDefault(decoded)
    }
    return ascii.lowercase()
}

private const val MAX_PRETTY_LEN = 96

/** Long enough for an honest `user:token@`, short enough that the host stays in a 2-line row. */
private const val MAX_USERINFO_LEN = 24
