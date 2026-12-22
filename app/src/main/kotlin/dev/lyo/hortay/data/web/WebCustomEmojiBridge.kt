package dev.lyo.hortay.data.web

import android.os.SystemClock
import android.util.Log
import dev.lyo.hortay.data.CustomEmojiRepository
import dev.lyo.hortay.data.CustomEmojiSticker
import dev.lyo.hortay.data.FormattedText
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.ReactionKind
import dev.lyo.hortay.data.StickerFormat
import dev.lyo.hortay.data.TdMedia
import dev.lyo.hortay.data.TimelinePost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Bridge from [WebCustomEmojiResolver] (which talks to t.me/i/emoji/<id>.json)
 * into [CustomEmojiRepository] (which the shared
 * [dev.lyo.hortay.ui.media.CustomEmojiInlineView] reads from). Lets guest mode
 * render TGS / WebM / WebP custom emoji through the same Composable that TDLib
 * mode uses — the resolver writes to the repo, the inline view reads from the
 * repo, neither knows or cares about the other side.
 *
 * Design:
 *   - Subscribes to [feed] (the merged post stream) and scans every emitted
 *     post for custom-emoji ids in two places: the formatted-text spans
 *     ([FormattedText.Style.CustomEmoji]) and reaction buckets
 *     ([ReactionKind.CustomEmoji]).
 *   - Deduplicates against an in-memory "already requested" set so a feed
 *     re-emit (interaction-info coalescing, post upsert) doesn't issue a
 *     second `t.me/i/emoji/<id>.json` for an id we already resolved.
 *   - Resolves through [WebCustomEmojiResolver] (which has its own 200ms-spaced
 *     rate gate + in-memory cache).
 *   - Builds a [CustomEmojiSticker] with `media = TdMedia(remoteUrl = …)` so
 *     [TdMediaImage]'s remote-URL fast path renders the asset without going
 *     through TDLib's MediaCache. The resolver's discovered type is published
 *     faithfully as [StickerFormat]:
 *       • [StickerFormat.Tgs] — animated. [LottieUrlStore] pulls the .tgs
 *         payload from the t.me CDN, sniffs the gzip header (handles both
 *         pre-decompressed JSON and raw .tgs blobs), parses through
 *         LottieCompositionFactory, and feeds the same Lottie-Compose
 *         pipeline TDLib mode uses. Real animation, not a static thumb.
 *       • [StickerFormat.Webm] — falls back to the static WEBP thumb at
 *         inline size (same as TDLib mode). The t.me/i/emoji endpoint
 *         serves WebMs pre-rendered as yuv420p baked against srgb(0,0,0);
 *         the original alpha lives in a Matroska BlockAdditional sidecar
 *         VP9 stream that standard Android MediaCodec doesn't decode. A
 *         luma-key shader can't distinguish "background black" from
 *         "intentionally black glyph parts" — the only artefact-free
 *         animated path is media3-decoder-vp9 (~10 MB libvpx × 2 archs)
 *         which is disproportionate for inline-emoji size. Full rationale
 *         in CHANGELOG.md under "Animated TGS custom emojis in guest mode".
 *       • [StickerFormat.Webp] — TdMediaImage's Coil remote-URL fast path.
 *
 * Guest mode only: [active] is the guest gate (guest mode on, no signed-in
 * account). The guest feed source keeps its stored posts while signed in, so
 * without the gate every emission would still fetch `t.me/i/emoji/<id>.json`
 * in TDLib mode — breaking the "no t.me in TDLib mode" boundary (and, behind
 * an MTProto proxy, from the device's own IP). While [active] is false nothing
 * is harvested, and a resolve pass already running stops before its next id
 * (the ids it didn't reach are released, so guest mode picks them up again).
 *
 * Lifecycle: bind() once at AppGraph startup; the Flow collector lives for
 * the entire process. Idempotent.
 */
class WebCustomEmojiBridge(
    private val resolver: WebCustomEmojiResolver,
    private val customEmojiRepo: CustomEmojiRepository,
    private val feed: StateFlow<*>, // covariant: actually StateFlow<List<TimelinePost>>
    private val scope: CoroutineScope,
    private val active: Flow<Boolean> = flowOf(true),
    /** Timebase of [failedAtMs]: monotonic, so a clock set back can't hold failed ids for hours. */
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
) {

    /** Last value of [active]; read by a running resolve pass between ids. */
    @Volatile private var gateOpen = false

    // Ids currently in-flight or already resolved this session — skip re-resolving.
    private val requested = HashSet<Long>()
    // Ids whose last resolve failed, with the failure timestamp. A failed id is
    // removed from [requested] so a later feed emission can retry it, but not before
    // [RETRY_BACKOFF_MS] elapses — otherwise a transient t.me 429 burst would have
    // every subsequent feed re-emit hammer the same dead ids in a tight loop.
    private val failedAtMs = HashMap<Long, Long>()
    private val mutex = Mutex()
    private var bound = false

    // Referential-equality guard: distinctUntilChanged() upstream filters by deep
    // equals, but we'd still walk all 1000 posts even when the StateFlow conflates
    // to the same instance. Tracking the last seen ref makes harvest a single
    // pointer compare on the no-op path.
    @Volatile private var lastPostsRef: List<TimelinePost>? = null

    /**
     * Start listening to the feed. Idempotent — second call is a no-op.
     * The feed parameter is typed loosely (`StateFlow<*>`) because tying the
     * bridge to a specific generic shape (`StateFlow<PersistentList<TimelinePost>>`)
     * adds compile coupling without runtime benefit. We unsafe-cast on collect.
     */
    fun bind(): Job? {
        if (bound) return null
        bound = true
        @Suppress("UNCHECKED_CAST")
        val typed = feed as StateFlow<List<TimelinePost>>
        return combine(active.distinctUntilChanged(), typed) { on, posts -> on to posts }
            .onEach { (on, posts) ->
                gateOpen = on
                if (on) {
                    harvest(posts)
                } else {
                    // Re-harvest the same list once the gate opens again.
                    lastPostsRef = null
                }
            }
            .launchIn(scope)
    }

    private suspend fun harvest(posts: List<TimelinePost>) {
        if (posts === lastPostsRef) return
        lastPostsRef = posts
        val ids = collectIds(posts)
        if (ids.isEmpty()) return

        val toResolve: List<Long> = mutex.withLock {
            val now = nowMs()
            ids.filter { id ->
                if (id in requested) return@filter false
                val failedAt = failedAtMs[id]
                if (failedAt != null && now - failedAt < RETRY_BACKOFF_MS) return@filter false
                requested.add(id)
                true
            }
        }
        if (toResolve.isEmpty()) return

        scope.launch {
            val resolved = HashMap<Long, CustomEmojiSticker>(toResolve.size)
            val failed = ArrayList<Long>()
            val skipped = ArrayList<Long>()
            for (id in toResolve) {
                if (!gateOpen) {
                    skipped += id
                    continue
                }
                val asset = runCatching { resolver.resolve(id.toString()) }.getOrNull()
                if (asset == null) failed += id else resolved[id] = asset.toCustomEmojiSticker(id)
            }
            if (resolved.isNotEmpty() || failed.isNotEmpty() || skipped.isNotEmpty()) {
                val now = nowMs()
                mutex.withLock {
                    // Not attempted (the gate closed mid-pass): free for the next harvest, no backoff.
                    for (id in skipped) requested.remove(id)
                    // Release failed ids for a backoff-gated retry on a later emission.
                    for (id in failed) {
                        requested.remove(id)
                        failedAtMs[id] = now
                    }
                    // Clear any stale failure memo for ids that resolved this pass.
                    for (id in resolved.keys) failedAtMs.remove(id)
                }
            }
            if (resolved.isNotEmpty()) {
                customEmojiRepo.populate(resolved)
                Log.i(TAG, "populated ${resolved.size} custom emoji stickers from web resolver")
            }
        }
    }

    /**
     * Drop every cached / requested / failed emoji so the next feed emission
     * re-resolves from scratch. Called from the guest-mode "Clear cache" path
     * ([dev.lyo.hortay.ui.web.WebModeScaffold]) — clearing the DB and the resolver
     * LRU alone would leave [requested] blocking re-resolution (so posts would keep
     * their now-evicted, possibly-expired emoji URLs until process restart). Wipes
     * all three caches this bridge fans into: the resolver's in-memory LRU, the
     * shared [CustomEmojiRepository] stickers, and this bridge's dedup state.
     */
    suspend fun reset() {
        mutex.withLock {
            requested.clear()
            failedAtMs.clear()
        }
        lastPostsRef = null
        resolver.clearCache()
        customEmojiRepo.clear()
    }

    private fun collectIds(posts: List<TimelinePost>): Set<Long> {
        val ids = HashSet<Long>()
        for (post in posts) {
            // Reactions on the post.
            for (item in post.reactions.items) {
                val kind = item.kind
                if (kind is ReactionKind.CustomEmoji) ids += kind.customEmojiId
            }
            // Text spans (Style.CustomEmoji) inside any caption-bearing PostContent.
            val captionSpans = when (val c = post.content) {
                is PostContent.Text -> c.formatted.spans
                is PostContent.PhotoAlbum -> c.caption.spans
                is PostContent.Video -> c.caption.spans
                is PostContent.Animation -> c.caption.spans
                is PostContent.Document -> c.caption.spans
                is PostContent.PaidMedia -> c.caption.spans
                else -> emptyList()
            }
            for (span in captionSpans) {
                val style = span.style
                if (style is FormattedText.Style.CustomEmoji) ids += style.emojiId
            }
        }
        return ids
    }

    private fun ResolvedEmoji.toCustomEmojiSticker(id: Long): CustomEmojiSticker {
        // Map the resolver's discovered asset type onto the same [StickerFormat]
        // surface that TDLib mode uses. CustomEmojiInlineView now branches on the
        // (fileId, remoteUrl) pair inside each format and does the right thing:
        //   • Tgs: LottieUrlStore fetches .tgs bytes, parses to LottieComposition
        //   • Webm: ExoPlayer streams the URL directly
        //   • Webp: TdMediaImage's Coil remote-URL fallback
        // i.e. animated guest-mode emojis are now real animations, not just thumbs.
        val format = when (type) {
            ResolvedEmoji.Type.Tgs -> StickerFormat.Tgs
            ResolvedEmoji.Type.Webm -> StickerFormat.Webm
            ResolvedEmoji.Type.Webp -> StickerFormat.Webp
        }
        // For Tgs the `url` field is the Lottie JSON / .tgs payload; the thumb is
        // a small WEBP/PNG. For Webm `url` is the .webm; thumb is the WEBP poster.
        // For Webp the same URL serves as both — we keep `thumb=null` so we don't
        // double-fetch the same image.
        val mainMedia = TdMedia(
            fileId = null,
            width = sizePx,
            height = sizePx,
            minithumbBytes = null,
            remoteUrl = url,
        )
        val thumbMedia = thumbUrl
            ?.takeIf { type != ResolvedEmoji.Type.Webp }
            ?.let {
                TdMedia(
                    fileId = null,
                    width = sizePx,
                    height = sizePx,
                    minithumbBytes = null,
                    remoteUrl = it,
                )
            }
        return CustomEmojiSticker(
            customEmojiId = id,
            media = mainMedia,
            thumb = thumbMedia,
            format = format,
            // The t.me JSON endpoint doesn't surface needsRepainting. Defaulting to
            // false matches the visible behaviour in the official web client — the
            // server-recoloured monochrome emoji are a Premium-only ship-on-demand
            // feature that the static page doesn't expose anyway.
            needsRepainting = false,
        )
    }

    private companion object {
        const val TAG = "WebCustomEmojiBridge"

        // Minimum gap before a failed emoji id is retried. Long enough that a t.me
        // 429 burst on /i/emoji doesn't turn every feed re-emit into a re-hammer,
        // short enough that a genuinely transient failure heals within a session.
        const val RETRY_BACKOFF_MS = 2 * 60 * 1000L
    }
}
