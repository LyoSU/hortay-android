package dev.lyo.hortay.data

import android.net.Uri
import android.util.LruCache
import org.drinkless.tdlib.TdApi

/**
 * Authoritative parser for "the user just clicked a Telegram link, what should we do?".
 *
 * Two cooperating paths:
 *
 *   1. **TDLib `GetInternalLinkType`** (preferred). Telegram's own canonical parser,
 *      shipped inside the daemon. Knows ~50 typed link variants (public chat, message,
 *      chat invite, bot start, premium features, story, gift, chat folder invite, …)
 *      and updates with every TDLib bump — so adding a new link kind upstream "just
 *      works" without us patching a regex. Marked as `Can be called before
 *      authorization` and `offline method` — safe to call in guest mode, no network /
 *      no FLOOD_WAIT cost.
 *
 *   2. **Local regex fallback**. Covers exactly the three shapes our UI dispatches
 *      natively. Used when TDLib's send fails for any reason (typically the cold-launch
 *      window before [TdClient.start] has finished its JNI handshake — the client is
 *      not "Loading" by then but the native side may still be racing the first request).
 *
 * Results are LRU-cached by raw URL string. `GetInternalLinkType` is cheap (offline JNI
 * + JSON marshal), but the same link is often re-tapped from different surfaces in one
 * session — feed → comments → reply preview → channel filter — and caching saves the
 * cumulative JNI/JSON cost without measurably hurting hit-rate accuracy (Telegram never
 * re-purposes a URL).
 *
 * Result variants:
 *   - [DeepLink.PublicChannel] / [DeepLink.PrivateChannel] / [DeepLink.Message] —
 *     actionable inside Hortay; collected by `MainScaffold` / `WebModeScaffold`.
 *   - [DeepLink.External] — recognised Telegram URL we don't natively support; the
 *     caller forwards it to the OS so the official Telegram client (or browser
 *     fallback) handles it.
 *   - `null` — input wasn't a Telegram URL at all (https://example.com, mailto:, tel:).
 *     Caller treats this as a generic external URL.
 */
class TelegramLinkResolver(private val td: TdSender) {

    private val cache = LruCache<String, DeepLink>(CACHE_CAPACITY)

    /**
     * Drop every cached resolution. The cache holds typed [DeepLink] entries that
     * reference TDLib chat ids; those ids belong to the active session and shift on the
     * next login. Registered as an [AccountSession] end hook in [AppGraph] so the cache
     * is wiped before the new session's chats start arriving — without it, a re-tapped
     * URL would return a [DeepLink.Message] / [DeepLink.PublicChannel] pointing at the
     * previous account's chat, which is both a privacy regression (referrer-style
     * identifier leak across accounts) and a correctness one (silent miss / wrong-chat
     * open).
     */
    fun clear() {
        cache.evictAll()
    }

    suspend fun resolve(uri: Uri): DeepLink? {
        val raw = uri.toString()
        // A URL whose authority carries `@` or `\` is read differently by android.net.Uri
        // (host after the last `@`) and by a browser (`\` is `/`): `https://evil.example\@t.me/x`
        // is t.me here and evil.example in Chromium. Never type such a URL as a Telegram
        // link — neither here nor through TDLib's parser — so no in-app route, and no
        // fallback that hands its original string to the OS, starts from the wrong host.
        if (hasAmbiguousAuthority(raw)) return null
        cache[raw]?.let { return it }

        // No scheme pre-filter. The deliberate TDLib contract for "is this a Telegram
        // link" is: hand it to `GetInternalLinkType` — Telegram returns 404 for anything
        // that isn't internal, and the round-trip is offline JNI (microseconds). Doing
        // our own allow-list ahead of that misses canonical aliases (`telegram.me`,
        // `telegram.dog`, future-domains-the-server-issues-as-config) AND bakes in
        // assumptions about which schemes carry Telegram payloads.
        val result = parseWithTd(uri, raw) ?: parseLocal(uri, raw)
        // Cache only the typed results that translate to a stable in-app destination.
        // [DeepLink.External] means "TDLib didn't recognise this as an internal link
        // right now" — which can also be the cold-launch race ("TDLib not yet wired,
        // SearchPublicChat for a public handle would have worked once the daemon
        // boots"). Caching External would freeze the wrong answer for the rest of the
        // session; re-resolving from scratch costs one microseconds-scale JNI call.
        if (result != null && result !is DeepLink.External) cache.put(raw, result)
        return result
    }

    /**
     * Ask TDLib to typed-parse [rawUrl]. Returns null on any failure (404 from
     * GetInternalLinkType for non-internal links, native send failure during boot, …)
     * — callers fall through to [parseLocal].
     *
     * For [TdApi.InternalLinkTypeMessage] we make a second offline call to
     * `GetMessageLinkInfo` to extract `(chatId, message.id)`; without that, we'd have a
     * URL but no addressable target for our timeline scroll-to-message dispatcher.
     */
    private suspend fun parseWithTd(uri: Uri, rawUrl: String): DeepLink? {
        val type = runCatching {
            td.send(TdApi.GetInternalLinkType(rawUrl))
        }.getOrNull() ?: return null

        return when (type) {
            is TdApi.InternalLinkTypePublicChat ->
                DeepLink.PublicChannel(
                    handle = type.chatUsername,
                    serverPostId = null,
                    originalUrl = rawUrl,
                )
            is TdApi.InternalLinkTypeMessage -> {
                // GetMessageLinkInfo failure / unknown chat (`chat_id == 0`): return null
                // so the local parser types the URL (public handle or `t.me/c/<id>`) and
                // the dispatcher's own resolve reports "link not found" in-app — not an
                // External punt that bounces a dead link out to the OS.
                val info = runCatching {
                    td.send(TdApi.GetMessageLinkInfo(type.url))
                }.getOrNull() ?: return null
                if (info.chatId == 0L) return null
                messageLinkTarget(
                    chatId = info.chatId,
                    messageId = info.message?.id,
                    serverPostId = { localServerPostId(uri, rawUrl) },
                    rawUrl = rawUrl,
                )
            }
            // Global hashtag / cashtag search field. TDLib's `InternalLinkTypeSearch`
            // carries NO fields in current TL (1.8.x and master 2026-05 — verified
            // against td_api.tl directly). TDLib intentionally doesn't expose the
            // query — it tells us "this URL opens search", but the actual tag lives
            // in the URL's `?query=` / `?q=` parameter and is the client's job to
            // extract. We pull it out so the snackbar can show the user what
            // they tapped (`Пошук #foo`) instead of a generic "feature soon" line.
            // The channelHandle is always null on this branch — `tg://search` is
            // a global form (no channel scope is documented in core.telegram.org's
            // link spec); channel-scoped hashtag intent only arrives via the inline
            // text-entity `#tag@channel` form, dispatched through LocalHashtagTap.
            is TdApi.InternalLinkTypeSearch -> {
                val tag = parseHashtagFromRawUrl(rawUrl)
                DeepLink.HashtagSearch(
                    tag = tag ?: "",
                    channelHandle = null,
                    originalUrl = rawUrl,
                )
            }
            // Invite links (`t.me/+abc...`). Scaffold calls CheckChatInviteLink for a
            // title + member-count preview, then offers a Join confirmation for
            // channel-type invites and runs JoinChatByInviteLink on accept.
            is TdApi.InternalLinkTypeChatInvite ->
                DeepLink.ChatInvite(inviteLink = type.inviteLink, originalUrl = rawUrl)
            // Everything else — bot starts, premium features, gifts,
            // story shares, chat folder invites, … — is a Telegram URL we recognise
            // but don't natively handle. Hand the raw string back so the UI delegates
            // to the OS / Telegram client.
            else -> DeepLink.External(rawUrl)
        }
    }

    /** Server post number the URL itself names, via the local parser; null if none. */
    private fun localServerPostId(uri: Uri, rawUrl: String): Long? =
        when (val local = parseLocal(uri, rawUrl)) {
            is DeepLink.PublicChannel -> local.serverPostId
            is DeepLink.PrivateChannel -> local.serverPostId
            else -> null
        }

    /**
     * Pull a normalised `#tag` token out of a raw URL's `?query=` / `?q=` parameter.
     * Used by [parseWithTd] when TDLib classifies a URL as [TdApi.InternalLinkTypeSearch]
     * — TDLib intentionally exposes no fields on that variant, so the actual tag
     * lives in the URL and we extract it here. Returns null if the URL fails to
     * parse OR carries no recognisable hashtag query.
     *
     * Lives on the instance (not in [Companion]) deliberately: it touches
     * [android.net.Uri], which is JNI-bound and stubbed-to-throw in pure-JVM tests.
     * The companion-level [Companion.normaliseHashtagToken] is the pure-string
     * helper tests exercise directly.
     */
    private fun parseHashtagFromRawUrl(rawUrl: String): String? {
        val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return null
        // getQueryParameter throws UnsupportedOperationException on an opaque URI (`tg:search?…`).
        if (uri.isOpaque) return null
        val raw = uri.getQueryParameter("query") ?: uri.getQueryParameter("q") ?: return null
        return normaliseHashtagToken(raw)
    }

    /**
     * Local regex fallback. Mirrors the historical hand-rolled parser, narrowed to the
     * shapes the UI dispatches natively. Triggers when TDLib send is unavailable
     * (typically the first ~100 ms of process boot, before the native side is wired).
     *
     * Thin Uri → primitives adapter; the actual parsing logic lives in
     * [parseLocalFromParts] which takes only JVM types so it's unit-testable on the
     * JVM without Robolectric. The Android [Uri] class is final, JNI-bound, and
     * stubbed-to-throw in pure-JVM tests — keeping the parser primitive-only is the
     * one barrier between "tested in isolation" and "needs Robolectric overhead".
     *
     * Opaque URIs (`mailto:x@y`, `tel:+1…`, `tg:resolve?…` without `//`) return null up
     * front: [Uri.getQueryParameterNames] throws UnsupportedOperationException on them, which
     * escaped [resolve] and left mailto / tel links doing nothing. None of them is a shape
     * this parser types anyway (an opaque URI has no host).
     */
    private fun parseLocal(uri: Uri, rawUrl: String): DeepLink? {
        if (uri.isOpaque) return null
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase()?.removePrefix("www.")
        val pathSegments = uri.pathSegments.orEmpty().filter { it.isNotBlank() }
        // Materialise queryParameters once into a Map — [Uri.getQueryParameter] is a
        // linear scan of the raw query each call, and the parser reads a couple of
        // keys per case anyway.
        val queryParams = uri.queryParameterNames.orEmpty().associateWith {
            uri.getQueryParameter(it).orEmpty()
        }
        return parseLocalFromParts(
            scheme = scheme,
            host = host,
            pathSegments = pathSegments,
            queryParams = queryParams,
            rawUrl = rawUrl,
        )
    }

    companion object {
        private const val CACHE_CAPACITY = 256
        // Path-prefix routes that look like a public handle to a naive parser but in
        // fact mark non-handle features (legacy invite path, sticker pack, proxy
        // settings, theme apply). `t.me/joinchat/<hash>` is the legacy invite shape;
        // newer Telegram emits `t.me/+<hash>` for the same purpose — both gated below.
        private val BLOCKED_PUBLIC_HOSTS = setOf(
            "joinchat", "addstickers", "share", "addtheme", "proxy", "socks",
        )
        // Canonical Telegram link hosts. `telegram.me` / `telegram.dog` are server-side
        // aliases for `t.me`; including them in the fallback parser keeps cold-launch
        // resolution accurate without waiting for TDLib's GetInternalLinkType.
        private val TELEGRAM_DOMAINS = setOf("t.me", "telegram.me", "telegram.dog")

        /** `-100<raw>` channel / supergroup chat ids sit below this TDLib offset. */
        private const val CHANNEL_CHAT_ID_OFFSET = 1_000_000_000_000L

        /** TDLib keeps a server message's id as `serverId shl 20` (low bits zero). */
        private const val SERVER_MESSAGE_ID_SHIFT = 20

        private val INVITE_LINK_REGEX = Regex(
            """(?:https?://)?(?:www\.)?(?:t\.me|telegram\.me|telegram\.dog)/(?:\+|joinchat/)([A-Za-z0-9_-]+)/?""",
            RegexOption.IGNORE_CASE,
        )

        /**
         * Whether [raw]'s authority could be read as two different hosts. android.net.Uri
         * takes the host after the LAST `@` and treats `\` as an ordinary character, while
         * browsers (WHATWG) read `\` as `/` and drop tabs and newlines — so
         * `https://evil.example\@t.me/somegroup` is t.me to the app and evil.example to
         * Chromium. True when the authority (the text after the scheme's slashes up to the
         * next `/`, `?` or `#`, computed on the raw string, never via Uri) contains `@` or
         * `\`, when the slashes after the scheme include a `\`, or when the URL carries a
         * tab or a line break anywhere. Opaque URLs (`mailto:`, `tel:`, `tg:resolve?…`)
         * have no authority and are never ambiguous.
         *
         * Such a URL is never typed as a Telegram link ([resolve]), and a masked link to
         * one always gets the confirmation dialog (`LinkAwareScaffold`).
         */
        internal fun hasAmbiguousAuthority(raw: String): Boolean {
            if (raw.any { it == '\t' || it == '\n' || it == '\r' }) return true
            val colon = raw.indexOf(':')
            if (colon <= 0) return false
            var i = colon + 1
            while (i < raw.length && (raw[i] == '/' || raw[i] == '\\')) i++
            val separator = raw.substring(colon + 1, i)
            if (separator.isEmpty()) return false
            if ('\\' in separator) return true
            val end = raw.indexOfAny(charArrayOf('/', '?', '#'), startIndex = i).let { if (it < 0) raw.length else it }
            val authority = raw.substring(i, end)
            return '@' in authority || '\\' in authority
        }

        /**
         * [raw] the way a browser reads it: tabs and line breaks dropped and, for http(s),
         * every `\` before the query turned into `/`. Applied to an ambiguous URL
         * ([hasAmbiguousAuthority]) before it is shown or opened, so the confirmation
         * dialog names the host the browser will really visit and the OS dispatch matches
         * on that same host. android.net.Uri still takes the host after the last `@`,
         * which browsers do too.
         */
        internal fun browserEquivalentUrl(raw: String): String {
            val cleaned = raw.trim().filterNot { it == '\t' || it == '\n' || it == '\r' }
            val scheme = cleaned.substringBefore(':', missingDelimiterValue = "").lowercase()
            if (scheme != "http" && scheme != "https") return cleaned
            val tailStart = cleaned.indexOfAny(charArrayOf('?', '#')).let { if (it < 0) cleaned.length else it }
            return cleaned.substring(0, tailStart).replace('\\', '/') + cleaned.substring(tailStart)
        }

        /**
         * The URL handed to the OS when a resolved link has no in-app landing (a public
         * group, a bot start, a non-channel invite, …). Never the raw [DeepLink.originalUrl]
         * unchecked: a masked link's original string can name one host to android.net.Uri
         * and another to the browser ([hasAmbiguousAuthority]). Rebuilt from the typed
         * parts where the variant carries them — `https://t.me/<handle>[/<post>]`,
         * `https://t.me/c/<id>[/<post>]`, `https://t.me/+<hash>` — and the original string
         * only when it is provably a plain Telegram URL ([isPlainTelegramUrl]). A
         * [DeepLink.Message] prefers that plain original, because its rebuilt
         * `t.me/c/<id>/<post>` form opens only for members, while a public group's own
         * `t.me/<handle>/<post>` link opens for anyone. Null: nothing safe to open.
         */
        internal fun fallbackOpenUrl(link: DeepLink): String? {
            val plainOriginal = link.originalUrl.takeIf(::isPlainTelegramUrl)
            return when (link) {
                is DeepLink.PublicChannel -> publicHandleOrNull(link.handle)
                    ?.let { "https://t.me/$it${postSuffix(link.serverPostId)}" }
                    ?: plainOriginal
                is DeepLink.PrivateChannel -> privateChannelUrl(link.chatId, link.serverPostId) ?: plainOriginal
                is DeepLink.Message -> plainOriginal
                    ?: privateChannelUrl(link.chatId, serverPostIdOf(link.messageId))
                is DeepLink.ChatInvite -> INVITE_LINK_REGEX.matchEntire(link.inviteLink.trim())
                    ?.let { "https://t.me/+${it.groupValues[1]}" }
                    ?: plainOriginal
                is DeepLink.External, is DeepLink.HashtagSearch -> plainOriginal
            }
        }

        /**
         * A `tg:` URL, or an http(s) URL on a Telegram domain, with nothing a browser and
         * android.net.Uri could read differently: no ambiguous authority, no `\` anywhere,
         * no port or userinfo (the authority is exactly the domain).
         */
        internal fun isPlainTelegramUrl(raw: String): Boolean {
            if ('\\' in raw || hasAmbiguousAuthority(raw)) return false
            val scheme = raw.substringBefore(':', missingDelimiterValue = "").lowercase()
            if (scheme == "tg") return true
            if (scheme != "http" && scheme != "https") return false
            val afterScheme = raw.substring(scheme.length + 1)
            if (!afterScheme.startsWith("//")) return false
            val rest = afterScheme.substring(2)
            val end = rest.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) rest.length else it }
            return rest.substring(0, end).lowercase().removePrefix("www.") in TELEGRAM_DOMAINS
        }

        private fun postSuffix(serverPostId: Long?): String =
            serverPostId?.takeIf { it > 0 }?.let { "/$it" }.orEmpty()

        private fun privateChannelUrl(chatId: Long, serverPostId: Long?): String? {
            val raw = -chatId - CHANNEL_CHAT_ID_OFFSET
            return if (chatId < 0 && raw > 0) "https://t.me/c/$raw${postSuffix(serverPostId)}" else null
        }

        private fun serverPostIdOf(messageId: Long): Long? {
            val lowBits = (1L shl SERVER_MESSAGE_ID_SHIFT) - 1
            return if (messageId > 0 && (messageId and lowBits) == 0L) messageId shr SERVER_MESSAGE_ID_SHIFT else null
        }

        /**
         * Pure parser primitive — given the destructured components of a Telegram URI,
         * returns the typed [DeepLink] our scaffolds dispatch, or null if the input
         * doesn't match a known internal shape. JVM-only types in the signature so
         * unit tests can drive every case without Robolectric.
         *
         * Mirrors what TDLib's `GetInternalLinkType` returns for the same input,
         * narrowed to the four UI surfaces that have a native landing target
         * (PublicChannel, PrivateChannel, ChatInvite, UnsupportedFeature). Anything
         * else returns null so the caller can defer to TDLib or the OS handler.
         *
         * `t.me/+<hash>` and the legacy `t.me/joinchat/<hash>` now produce a typed
         * [DeepLink.ChatInvite] in the fallback path too — previously the fallback
         * returned null for these and the caller punted to OS, while the warm-path
         * (TDLib) produced ChatInvite. The inconsistency made cold-launched invite
         * taps skip the in-app preview dialog. Now both paths agree.
         */
        /**
         * Typed target for a `GetMessageLinkInfo` result whose chat resolved. A found
         * message → [DeepLink.Message]. A missing one (`message` is "may be null" in
         * td_api.tl: deleted, or not visible to this account) → the chat by id with the
         * URL's own post number as the anchor, so the channel opens in-app and its
         * scroll-to-message miss path shows "link not found" — previously the whole
         * link was punted to the OS as [DeepLink.External].
         */
        internal fun messageLinkTarget(
            chatId: Long,
            messageId: Long?,
            serverPostId: () -> Long?,
            rawUrl: String,
        ): DeepLink =
            if (messageId != null) {
                DeepLink.Message(chatId = chatId, messageId = messageId, originalUrl = rawUrl)
            } else {
                DeepLink.PrivateChannel(chatId = chatId, serverPostId = serverPostId(), originalUrl = rawUrl)
            }

        internal fun parseLocalFromParts(
            scheme: String?,
            host: String?,
            pathSegments: List<String>,
            queryParams: Map<String, String>,
            rawUrl: String,
        ): DeepLink? = when (scheme) {
            "tg" -> parseTgScheme(host, queryParams, rawUrl)
            "http", "https" ->
                if (host in TELEGRAM_DOMAINS) parseTMePath(pathSegments, rawUrl) else null
            else -> null
        }

        private fun parseTgScheme(
            host: String?,
            queryParams: Map<String, String>,
            rawUrl: String,
        ): DeepLink? = when (host) {
            "resolve" -> {
                val domain = queryParams["domain"]?.let(::publicHandleOrNull)
                val post = queryParams["post"]?.toLongOrNull()
                domain?.let {
                    DeepLink.PublicChannel(
                        handle = it,
                        serverPostId = post,
                        originalUrl = rawUrl,
                    )
                }
            }
            // `tg://search?query=%23foo` — global hashtag/cashtag search. Cold-launch
            // fallback only; warm path goes through TDLib's `InternalLinkTypeSearch`.
            // Channel scope is null because no documented Telegram URL shape carries
            // a channel scope for hashtag search — `#tag@channel` is the only
            // canonical scope mechanism and it lives in inline text entities.
            "search" -> {
                val tag = queryParams["query"]?.let(::normaliseHashtagToken)
                    ?: queryParams["q"]?.let(::normaliseHashtagToken)
                tag?.let {
                    DeepLink.HashtagSearch(
                        tag = it,
                        channelHandle = null,
                        originalUrl = rawUrl,
                    )
                }
            }
            "privatepost" -> {
                val raw = queryParams["channel"]?.toLongOrNull()
                val post = queryParams["post"]?.toLongOrNull()
                raw?.let {
                    val chatId = "-100$it".toLongOrNull() ?: return@let null
                    DeepLink.PrivateChannel(
                        chatId = chatId,
                        serverPostId = post,
                        originalUrl = rawUrl,
                    )
                }
            }
            // `tg://join?invite=<hash>` — `tg://` flavour of an invite link. Both
            // canonical and legacy Android shares emit this format.
            "join" -> {
                val invite = queryParams["invite"]?.takeIf { it.isNotBlank() }
                invite?.let {
                    DeepLink.ChatInvite(inviteLink = "https://t.me/+$it", originalUrl = rawUrl)
                }
            }
            else -> null
        }

        private fun parseTMePath(
            segments: List<String>,
            rawUrl: String,
        ): DeepLink? = when {
            segments.isEmpty() -> null
            segments[0] == "c" && segments.size >= 2 -> {
                val raw = segments[1].toLongOrNull()
                if (raw == null) null else {
                    val chatId = "-100$raw".toLongOrNull()
                    val msg = segments.getOrNull(2)?.toLongOrNull()
                    chatId?.let {
                        DeepLink.PrivateChannel(
                            chatId = it,
                            serverPostId = msg,
                            originalUrl = rawUrl,
                        )
                    }
                }
            }
            // `t.me/+<hash>` — canonical invite shape. The leading '+' is the invite
            // sentinel; the rest is the opaque token TDLib's CheckChatInviteLink
            // accepts. Bare `t.me/+` carries no token and is rejected (TDLib would
            // 404). We pass the FULL URL through to TDLib (it re-parses server-side).
            segments[0].startsWith("+") ->
                if (segments[0].length > 1)
                    DeepLink.ChatInvite(inviteLink = rawUrl, originalUrl = rawUrl)
                else null
            // `t.me/joinchat/<hash>` — legacy invite shape. TDLib still accepts the
            // canonical form; reconstruct it so the warm path through
            // CheckChatInviteLink doesn't 404.
            segments[0] == "joinchat" ->
                if (segments.size >= 2)
                    DeepLink.ChatInvite(
                        inviteLink = "https://t.me/+${segments[1]}",
                        originalUrl = rawUrl,
                    )
                else null
            // `t.me/s/<handle>[/<post>]` — the web-preview flavour of a public channel
            // link. Without this case the handle parsed as "s".
            segments[0] == "s" ->
                segments.getOrNull(1)?.let(::publicHandleOrNull)?.let { handle ->
                    DeepLink.PublicChannel(
                        handle = handle,
                        serverPostId = segments.getOrNull(2)?.toLongOrNull(),
                        originalUrl = rawUrl,
                    )
                }
            segments[0] in BLOCKED_PUBLIC_HOSTS -> null
            else -> publicHandleOrNull(segments[0])?.let { handle ->
                DeepLink.PublicChannel(
                    handle = handle,
                    serverPostId = segments.getOrNull(1)?.toLongOrNull(),
                    originalUrl = rawUrl,
                )
            }
        }

        /**
         * A Telegram public username (optional leading `@` dropped), or null when [raw]
         * isn't shaped like one. The handle leaves this parser as data that later lands
         * in URLs (`t.me/s/<handle>` in guest mode) and RPCs, so a decoded query value
         * such as `../foo?a=b` must not survive as a "handle" — `isNotBlank()` alone let
         * it through. Same bound as [dev.lyo.hortay.data.web.parseUsernameFromInput]:
         * a letter first, then ASCII letters / digits / underscores, 2-32 chars.
         */
        internal fun publicHandleOrNull(raw: String): String? =
            raw.trim().removePrefix("@").takeIf { PUBLIC_HANDLE_REGEX.matches(it) }

        private val PUBLIC_HANDLE_REGEX = Regex("""[A-Za-z][A-Za-z0-9_]{1,31}""")

        /**
         * Coerce a query-parameter value into a canonical `#tag` token. Returns null
         * if the input isn't a hashtag query (plain text search, empty string, just
         * a `#` with no body). The leading sigil is preserved — `tag` keeps `#` so
         * the UI doesn't need to re-add it when displaying.
         */
        internal fun normaliseHashtagToken(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            // Accept both `#foo` (decoded) and `foo` (when Telegram-Android emits a
            // bare token in the `query` param). Drop any leading `@` because that
            // would be the chat-scope suffix encoded the wrong way round.
            val core = trimmed.removePrefix("#").removePrefix("@")
            if (core.isEmpty() || core.any { it.isWhitespace() }) return null
            return "#$core"
        }
    }
}
