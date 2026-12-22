package dev.lyo.hortay.ui.timeline

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.data.TelegramLinkResolver
import dev.lyo.hortay.data.WebPreview
import dev.lyo.hortay.data.WebPreviewKind
import dev.lyo.hortay.ui.components.MediaPlayBadge
import dev.lyo.hortay.ui.components.AccentFrame
import dev.lyo.hortay.ui.components.rememberFrameAccent
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.media.TdMediaImage
import dev.lyo.hortay.ui.text.LocalLinkConfirm
import dev.lyo.hortay.ui.text.Unhandled
import dev.lyo.hortay.ui.text.linkPreviewParts
import dev.lyo.hortay.ui.theme.LocalPostAccent
import dev.lyo.hortay.ui.theme.mediaFrame

/**
 * Web link preview card — Twitter / Telegram-X style.
 *
 * Three render modes, picked from the [preview] payload:
 *
 *   1. Compact + image — leading 72.dp thumbnail, metadata column on the right.
 *      Used for plain article links and any preview with `showLargeMedia=false`.
 *   2. Compact + no image — a 48.dp icon tile keyed off [WebPreviewKind] takes
 *      the thumbnail slot, so chat / sticker / gift / story / etc. previews
 *      still read as more than "untitled link" with an empty box.
 *   3. Large media — image rendered full-width above or below the metadata
 *      (`showMediaAboveDescription` flips the order). Aspect ratio comes from
 *      the image payload, clamped to a readable range so extreme verticals
 *      don't take over the feed.
 *
 * Tap anywhere on the card opens [WebPreview.url]. No separate media-open path — link
 * previews are link affordances, not media affordances, even when they ship a video
 * thumbnail. The user's expectation is "tap → leave the app to the source", same as
 * Telegram-Android's own link-preview behaviour.
 *
 * **Destination host.** The publisher's site name comes from the linked page itself
 * (`og:site_name`, or the t.me page in guest mode), so a page on `evil.example` can call
 * itself "PayPal". The card therefore always shows the host the tap really opens
 * ([webPreviewDestination]), and when the visible name doesn't match that host's
 * registrable domain — or the URL carries userinfo or an authority browsers and
 * android.net.Uri read differently — the tap goes through the masked-link confirmation
 * ([LocalLinkConfirm]), the same path as `[text](url)` links in a post body. Telegram links
 * resolve in-app through that path without a dialog, so only real external mismatches ask.
 * Signed-in (TDLib) and guest previews share this card, so the rule holds in both modes.
 */
@Composable
internal fun WebPreviewCard(preview: WebPreview) {
    val uriHandler = LocalUriHandler.current
    val confirmMaskedLink = LocalLinkConfirm.current
    val destination = remember(preview.url, preview.siteName, preview.displayUrl) {
        webPreviewDestination(preview.url, preview.siteName, preview.displayUrl)
    }
    val onClick = remember(preview.url, destination, uriHandler, confirmMaskedLink) {
        {
            if (preview.url.isNotBlank()) {
                if (destination.needsConfirm && confirmMaskedLink !== Unhandled) {
                    confirmMaskedLink(preview.url)
                } else {
                    runCatching { uriHandler.openUri(preview.url) }
                }
            }
            Unit
        }
    }
    val showLarge = preview.image != null && preview.showLargeMedia
    if (showLarge) {
        LargeWebPreview(preview, destination, onClick = onClick)
    } else {
        CompactWebPreview(preview, destination, onClick = onClick)
    }
}

@Composable
private fun CompactWebPreview(preview: WebPreview, destination: WebPreviewDestination, onClick: () -> Unit) {
    WebPreviewQuoteFrame(enabled = preview.url.isNotBlank(), onClick = onClick) {
        Row(verticalAlignment = Alignment.Top) {
            WebPreviewLeading(preview)
            Spacer(Modifier.width(12.dp))
            WebPreviewMetadata(preview, destination, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun LargeWebPreview(preview: WebPreview, destination: WebPreviewDestination, onClick: () -> Unit) {
    WebPreviewQuoteFrame(enabled = preview.url.isNotBlank(), onClick = onClick) {
        Column {
            val media = @Composable { LargeWebPreviewMedia(preview) }
            val meta = @Composable { WebPreviewMetadata(preview, destination, modifier = Modifier.fillMaxWidth()) }
            if (preview.showMediaAboveDescription) {
                media()
                Spacer(Modifier.height(10.dp))
                meta()
            } else {
                meta()
                Spacer(Modifier.height(10.dp))
                media()
            }
        }
    }
}

/**
 * Web-preview cards are the app-wide [AccentFrame] — the same frame as a block quote and a reply
 * block, so a pulled-in link reads as the same kind of reference. As in Telegram, the frame wears
 * the colour of the message's own sender ([LocalPostAccent], multi-colour line included), the
 * theme accent where there is none. The line is drawn behind the content (full node height,
 * clipped to the rounded silhouette) rather than as a `fillMaxHeight` child under
 * [IntrinsicSize.Min]: the large layout nests a `fillMaxWidth().aspectRatio()` image, and
 * intrinsic-height measurement of that combination is fragile — drawing the line sidesteps it and
 * always matches the real content height in both the compact and large layouts.
 */
@Composable
private fun WebPreviewQuoteFrame(
    enabled: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    AccentFrame(
        accent = rememberFrameAccent(LocalPostAccent.current),
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
        enabled = enabled,
    ) {
        content()
    }
}

@Composable
private fun LargeWebPreviewMedia(preview: WebPreview) {
    val image = preview.image
    if (image == null) {
        // Defensive: showLargeMedia=true but no image — fall back to icon
        // tile sized like the large slot so layout doesn't collapse.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            WebPreviewIcon(preview.kind, size = 48.dp, onContainer = true)
        }
        return
    }
    val ratio = webPreviewLargeAspect(image.width, image.height)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(ratio)
            .clip(MaterialTheme.shapes.small)
            // D1 — large web-preview image is rectangular photographic content nested
            // inside the quote-frame card, so it carries the hairline frame on its
            // nested-tile shape (shapes.small).
            .mediaFrame(MaterialTheme.shapes.small),
    ) {
        TdMediaImage(
            media = image,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
        )
        // Kind-specific badge (play badge for video / animation) so the user
        // knows what tap will open.
        WebPreviewKindBadge(preview.kind)
    }
}

@Composable
private fun WebPreviewLeading(preview: WebPreview) {
    val image = preview.image
    if (image != null) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(MaterialTheme.shapes.small)
                // D1 — compact-preview leading thumbnail (rectangular photographic).
                .mediaFrame(MaterialTheme.shapes.small),
        ) {
            TdMediaImage(
                media = image,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
            )
        }
    } else {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            WebPreviewIcon(preview.kind, size = 22.dp, onContainer = true)
        }
    }
}

@Composable
private fun WebPreviewMetadata(
    preview: WebPreview,
    destination: WebPreviewDestination,
    modifier: Modifier = Modifier,
) {
    val label = destination.label
    Column(modifier = modifier) {
        if (label.isNotBlank()) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                // The site name is the frame's "name" line: the frame's own colour.
                color = rememberFrameAccent(LocalPostAccent.current).color1,
                maxLines = 1,
                // When the label IS the host, keep its end (the registrable domain) visible.
                overflow = if (destination.hostLine == null && label == destination.host) {
                    TextOverflow.StartEllipsis
                } else {
                    TextOverflow.Ellipsis
                },
            )
        }
        // Where the tap really goes, quiet, under the publisher's own name. Start-ellipsis
        // so an over-long `bank.example.login.evil.example` still ends on its real domain.
        destination.hostLine?.let { host ->
            Text(
                text = host,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.StartEllipsis,
            )
        }
        if (preview.title.isNotBlank()) {
            Text(
                text = preview.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (preview.description.isNotBlank()) {
            Text(
                text = preview.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // Author rendered as a tertiary label only when it carries new info
        // (i.e., distinct from siteName) — Telegram occasionally ships
        // `author == siteName` for blog posts and rendering both would
        // visually duplicate the host line.
        if (preview.author.isNotBlank() && !preview.author.equals(preview.siteName, ignoreCase = true)) {
            Text(
                text = preview.author,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun WebPreviewIcon(kind: WebPreviewKind, size: Dp = 22.dp, onContainer: Boolean = false) {
    Symbol(
        name = webPreviewSymbol(kind),
        tint = if (onContainer) MaterialTheme.colorScheme.onPrimaryContainer
        else MaterialTheme.colorScheme.onSurfaceVariant,
        size = size,
    )
}

@Composable
private fun BoxScope.WebPreviewKindBadge(kind: WebPreviewKind) {
    when (kind) {
        WebPreviewKind.Video, WebPreviewKind.Animation -> MediaPlayBadge(Modifier.align(Alignment.Center))
        else -> Unit
    }
}

/**
 * Map a [WebPreviewKind] to a [Symbol] name that already exists in the icon
 * registry. Falls back to `info` for unsupported kinds — `info` is mapped in
 * [Symbol], so we avoid the silent `sym_help` fallback that would otherwise
 * mark every unknown preview with a question mark.
 */
private fun webPreviewSymbol(kind: WebPreviewKind): String = when (kind) {
    WebPreviewKind.Article -> "open_in_new"
    WebPreviewKind.Photo -> "image"
    WebPreviewKind.Video -> "play_circle"
    WebPreviewKind.Animation -> "gif_box"
    WebPreviewKind.Audio -> "audio_file"
    WebPreviewKind.Document -> "description"
    WebPreviewKind.Album -> "image"
    WebPreviewKind.App -> "open_in_new"
    WebPreviewKind.Chat -> "forum"
    WebPreviewKind.User -> "person"
    WebPreviewKind.Sticker, WebPreviewKind.StickerSet -> "image"
    WebPreviewKind.Story -> "visibility"
    WebPreviewKind.WebApp -> "open_in_new"
    WebPreviewKind.Gift -> "card_giftcard"
    WebPreviewKind.Invoice -> "description"
    WebPreviewKind.Theme -> "image"
    WebPreviewKind.External -> "open_in_new"
    WebPreviewKind.Unsupported -> "info"
}

/**
 * Clamp the large-media aspect ratio. Below `4/3` and above `21/9` the card
 * starts to dominate the feed (extreme verticals push the next post out of
 * sight, extreme horizontals leave the metadata orphaned in a thin strip).
 * Default `16/10` when TDLib didn't ship dimensions.
 */
private fun webPreviewLargeAspect(width: Int, height: Int): Float {
    if (width <= 0 || height <= 0) return 16f / 10f
    val raw = width.toFloat() / height.toFloat()
    return raw.coerceIn(4f / 3f, 21f / 9f)
}

/**
 * What a link-preview card shows about where its tap goes, and whether that tap must be
 * confirmed first. See [WebPreviewCard].
 */
@Immutable
internal data class WebPreviewDestination(
    /** Destination host as [linkPreviewParts] renders it (punycode, non-default port), or null. */
    val host: String?,
    /** The card's name line: the publisher's site name, else the destination host. */
    val label: String,
    /** The host as a second, quiet line — null when the label already is the host. */
    val hostLine: String?,
    /** True when the tap must go through the masked-link confirmation. */
    val needsConfirm: Boolean,
)

internal fun webPreviewDestination(url: String, siteName: String, displayUrl: String): WebPreviewDestination {
    // Judge the URL the way the browser will read it — the same normalisation the
    // masked-link path applies before its dialog (`LinkAwareScaffold`).
    val ambiguous = TelegramLinkResolver.hasAmbiguousAuthority(url)
    val effective = if (ambiguous) TelegramLinkResolver.browserEquivalentUrl(url) else url
    val parts = linkPreviewParts(effective)
    val host = parts?.hostPort
    val name = siteName.trim()
    val label = name.ifBlank { host ?: displayUrl.ifBlank { url } }
    // A site name that is the host itself (`example.com`) needs no second line.
    val nameDomain = if (name.isNotBlank()) labelDomain(name) else null
    val nameIsHost = host != null && nameDomain != null &&
        (nameDomain == host || nameDomain == "www.$host" || host == "www.$nameDomain")
    val hostLine = if (name.isNotBlank() && host != null && !nameIsHost) host else null
    val needsConfirm = ambiguous ||
        parts == null ||
        parts.userInfo.isNotEmpty() ||
        (name.isNotBlank() && !siteNameMatchesHost(name, parts.hostPort))
    return WebPreviewDestination(host = host, label = label, hostLine = hostLine, needsConfirm = needsConfirm)
}

/**
 * Whether a publisher's [siteName] plausibly names [hostPort]. A domain-shaped name
 * (`bbc.co.uk`, `https://example.com/x`) must be the host itself, or one of the two must be a
 * subdomain of the other, `www.` aside; a plain
 * name (`YouTube`, `BBC News`, `The Guardian`) must equal the registrable domain's own label
 * (`youtube`, `bbc`, `theguardian`), letters and digits only, as a whole or as one of its
 * words. Never a part of a word, either way: "PayPal" does not pass for `paypal-secure.example`
 * nor for `pay.example`, "Apple" not for `app.example` — a short generic label is contained in
 * many brand names, so the former substring rule let those open without asking.
 *
 * Two sites under one registrable domain are not taken for each other: the app ships no
 * public-suffix list, so on shared hosting (`bank.github.io`, `evil.github.io`) that comparison
 * would open a stranger's page silently. For the same reason a plain name that is the hosting's
 * own (`GitHub`) still matches every site on it; [registrableDomain] is only an approximation.
 * Other misses cost a confirmation tap. A site name
 * in another script than the host (`Українська правда` on `pravda.com.ua`) can't be judged
 * and asks too; the card shows the host either way.
 */
internal fun siteNameMatchesHost(siteName: String, hostPort: String): Boolean {
    val host = hostPort.hostWithoutPort()
    labelDomain(siteName)?.let { return sameSiteOrSubdomain(it.hostWithoutPort(), host) }
    val owner = registrableDomain(host).substringBefore('.').filter { it.isLetterOrDigit() }
    if (owner.isEmpty()) return false
    val name = siteName.lowercase()
    if (name.filter { it.isLetterOrDigit() } == owner) return true
    return name.wordsBy { !it.isLetterOrDigit() }.any { it == owner }
}

/** Equal hosts, or one a subdomain of the other; a leading `www.` is ignored on both. */
private fun sameSiteOrSubdomain(a: String, b: String): Boolean {
    val first = a.trimEnd('.').removePrefix("www.")
    val second = b.trimEnd('.').removePrefix("www.")
    return first == second || first.endsWith(".$second") || second.endsWith(".$first")
}

/** Splits at every character matching [isSeparator], dropping empty parts. */
private inline fun String.wordsBy(isSeparator: (Char) -> Boolean): List<String> {
    val parts = mutableListOf<String>()
    val current = StringBuilder()
    for (c in this) {
        if (isSeparator(c)) {
            if (current.isNotEmpty()) parts += current.toString()
            current.clear()
        } else {
            current.append(c)
        }
    }
    if (current.isNotEmpty()) parts += current.toString()
    return parts
}

/** The host of a domain-shaped label (`example.com`, `https://example.com/x`), or null for a plain name. */
private fun labelDomain(label: String): String? {
    val trimmed = label.trim()
    if (trimmed.any { it.isWhitespace() } || '.' !in trimmed) return null
    val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
    return linkPreviewParts(withScheme)?.hostPort?.takeIf { '.' in it }
}

private fun String.hostWithoutPort(): String =
    if (startsWith("[")) substringBefore(']') + "]" else substringBefore(':')

/**
 * `news.bbc.co.uk` → `bbc.co.uk`, `en.wikipedia.org` → `wikipedia.org`: the last two labels,
 * or three under a two-letter country code whose second level is a common public one
 * (`co.uk`, `com.ua`, `org.pl`). IP literals and single labels stay as they are.
 */
internal fun registrableDomain(host: String): String {
    val labels = host.trimEnd('.').split('.').filter { it.isNotEmpty() }
    if (labels.size <= 2 || host.startsWith("[") || labels.all { label -> label.all { it.isDigit() } }) return host
    val tld = labels.last()
    val second = labels[labels.size - 2]
    val keep = if (tld.length == 2 && second in COMMON_SECOND_LEVELS) 3 else 2
    return labels.takeLast(keep).joinToString(".")
}

private val COMMON_SECOND_LEVELS = setOf(
    "co", "com", "net", "org", "gov", "edu", "ac", "or", "ne", "go", "gob", "gouv", "mil", "nic", "ltd", "plc", "biz", "info",
)
