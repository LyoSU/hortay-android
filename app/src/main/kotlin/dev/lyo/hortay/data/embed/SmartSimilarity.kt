package dev.lyo.hortay.data.embed

import dev.lyo.hortay.ui.timeline.STORY_MIN_CHATS
import dev.lyo.hortay.ui.timeline.StoryClusterer
import dev.lyo.hortay.ui.timeline.STORY_MIN_TOKENS
import dev.lyo.hortay.ui.timeline.STORY_WINDOW_MS
import dev.lyo.hortay.ui.timeline.StoryPeer
import dev.lyo.hortay.ui.timeline.StoryPost
import dev.lyo.hortay.ui.timeline.StoryVectors
import dev.lyo.hortay.ui.timeline.footerLines
import dev.lyo.hortay.ui.timeline.storyLineTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.sqrt

/**
 * "Also covered by" from text embeddings: [StoryClusterer]'s word links plus the links the
 * model proposes and words confirm — the same input ([StoryPost]) and output (post key →
 * other channels' [StoryPeer]s) as the lexical pass, so either can feed the feed annotations,
 * and the same corroboration rule as the "Головне" digest.
 *
 * The model never links two posts on its own. Until Dec 2026 it did — cosine ≥ a per-model
 * story threshold (0.87 for e5), then two hops through those links, one post per chat, the
 * oldest — and on device a post about a death in Kvasyliv was "also covered by" a Kremenchuk
 * strike 23 h earlier, a feature on drone operators, Kyiv strikes and an overnight missile
 * wave, and a Nova Poshta business item by an attack on another district. On the 80-post
 * dump that rule gave e5 115 right peers and 2 191 wrong ones. Embedding cosine can't tell
 * the same event from a lookalike (nyan's `relation.py`: AUC 0.70 over a week of production;
 * on the dump 0.73 for e5, 0.93 for EmbeddingGemma), so now the cosine (≥
 * [EmbeddingModel.storyCandidateThreshold]) only nominates a pair, rare words outside the
 * generic war and tech vocabulary and a 12 h window decide, the links are grouped into
 * events as the digest groups them, so every post of one story names the same channels, and
 * each channel is represented by its post closest to this one
 * ([StoryClusterer.coverage]). A story re-told in other words or another language still
 * links as long as a place, a name or a figure carries across.
 */
internal object SmartSimilarity {

    /** Cosine similarity; 0 for mismatched or zero vectors. Unit vectors make it a dot product ([dot]). */
    fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        return if (na == 0.0 || nb == 0.0) 0f else (dot / (sqrt(na) * sqrt(nb))).toFloat()
    }

    /**
     * Dot product in Float, the cosine of two unit vectors ([unit]); 0 for mismatched sizes.
     * The pair loops call this for every cross-chat pair in a 12 h window: no norms, no Double.
     */
    fun dot(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return 0f
        var sum = 0f
        for (i in a.indices) sum += a[i] * b[i]
        return sum
    }

    /**
     * [v] at unit length: itself when it already is (the engine L2-normalises every vector,
     * [TextEmbedder]) or is all zeros, else a normalised copy — so [dot] is the cosine.
     */
    fun unit(v: FloatArray): FloatArray {
        var n = 0.0
        for (x in v) n += x * x
        if (n == 0.0 || kotlin.math.abs(n - 1.0) <= UNIT_TOLERANCE) return v
        val inv = (1.0 / sqrt(n)).toFloat()
        return FloatArray(v.size) { v[it] * inv }
    }

    /** Squared norm this close to 1 counts as unit already (float32 rounding of a normalised vector). */
    private const val UNIT_TOLERANCE = 1e-4

    /**
     * Story peers of every post in [posts] that belongs to a story of at least
     * [STORY_MIN_CHATS] channels, from word links and from model links nominated at
     * [threshold] over [vectors] (by [StoryPost.key]), plus the model's cross-script links at
     * [crossScriptThreshold] ([StoryVectors.crossScriptLinkThreshold]); posts without a vector
     * link by words only. The result does not depend on input order. [clusterer] only caches tokens: pass
     * one that lives across passes (one caller at a time) to tokenise each post once.
     */
    fun coveragePeers(
        posts: List<StoryPost>,
        vectors: Map<String, FloatArray>,
        threshold: Float,
        clusterer: StoryClusterer = StoryClusterer(),
        crossScriptThreshold: Float? = null,
    ): Map<String, List<StoryPeer>> = clusterer.coverage(posts, StoryVectors(vectors, threshold, crossScriptThreshold))

    /**
     * [texts] (by post key) cut to the [limit] newest posts, newest first by [byKey]'s date
     * then key; all of them when there are no more. The rest of the pass goes by words: the
     * shared [EmbeddingCache] can't hold more than a pass of vectors at once, and a pass bigger
     * than the cache would re-embed what the previous pass evicted, every pass.
     */
    fun newestTexts(texts: Map<String, String>, byKey: Map<String, StoryPost>, limit: Int): Map<String, String> {
        if (texts.size <= limit) return texts
        val keep = texts.keys.sortedWith(newestFirst(byKey)).take(limit)
        val out = LinkedHashMap<String, String>(keep.size)
        for (k in keep) out[k] = texts.getValue(k)
        return out
    }

    /**
     * The text of each post as the embedder should see it: its lines without the channel's
     * footer lines (signature, "subscribe" links — identical in every post of a channel, they
     * would pull the vector toward the channel instead of the story), or null when what is
     * left is too short to take part ([STORY_MIN_TOKENS] tokens). Keyed by [StoryPost.key].
     */
    fun embeddingTexts(posts: List<StoryPost>): Map<String, String> {
        val unique = posts.distinctBy { it.key }
        val lines = unique.map { p -> p.text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.distinct().toList() }
        val footers = footerLines(unique.indices.map { unique[it].chatId to lines[it].toSet() })
        val out = HashMap<String, String>()
        for (i in unique.indices) {
            val footer = footers[unique[i].chatId].orEmpty()
            val kept = lines[i].filter { it !in footer }
            val tokens = HashSet<String>()
            for (line in kept) tokens += storyLineTokens(line)
            if (tokens.size >= STORY_MIN_TOKENS) out[unique[i].key] = kept.joinToString("\n")
        }
        return out
    }
}

/**
 * Posts older than this (from now) are not embedded for "Also covered by": a feed can reach
 * back weeks, and a 500-post pass is many minutes of CPU on a phone. The caller groups those
 * by words ([SmartStoryClusterer.embedCutoff]).
 */
internal const val SMART_EMBED_WINDOW_MS = STORY_WINDOW_MS

/**
 * Feed-level driver: embeds what the [cache] lacks (in batches, newest posts first, on the
 * embedder's own thread), then runs [SmartSimilarity.coveragePeers]. Only posts from the last
 * [SMART_EMBED_WINDOW_MS] take part; the result has no entry for older ones. One instance per
 * account session, like `SessionStoryClusterer`; call [cluster] from one coroutine at a time.
 *
 * Returns null when the pass could not finish (embedder failed or closed) — the caller then
 * falls back to the lexical clusterer for that pass.
 */
internal class SmartStoryClusterer(
    private val cache: EmbeddingCache = EmbeddingCache(),
    private val clock: () -> Long = System::currentTimeMillis,
) {

    // Token cache across passes: tokenising every post again each pass was most of a pass's
    // word work. Used under its own monitor; the burst history it reads
    // (`StoryTermHistory.shared`) is looked up per pass, so reusing it changes no result.
    private val clusterer = StoryClusterer()

    // Set by [clear] (any thread, never waiting on a pass); the next pass empties the token
    // cache under the monitor before it runs.
    @Volatile private var tokensStale = false

    /** Posts dated before this take no part in [cluster]; group them by words instead. */
    fun embedCutoff(): Long = clock() - SMART_EMBED_WINDOW_MS

    /** [cluster] with an embedder that is already open. */
    suspend fun cluster(
        all: List<StoryPost>,
        embedder: TextEmbedder,
        status: SmartWorkStatus? = null,
    ): Map<String, List<StoryPeer>>? = cluster(all, embedder.model, { embedder }, status)

    /**
     * One pass under [model]. [openEmbedder] is called only when a post of the pass has no
     * vector in [cache] yet: a pass whose vectors are all kept (a restart, a return from the
     * background after the model was closed), or one with too few posts to form a story,
     * never opens the model — loading it maps a few hundred MB. Null from [openEmbedder]
     * (the model won't load, or battery saver is on): the pass returns null and the caller
     * groups by words.
     */
    suspend fun cluster(
        all: List<StoryPost>,
        model: EmbeddingModel,
        openEmbedder: suspend () -> TextEmbedder?,
        status: SmartWorkStatus? = null,
    ): Map<String, List<StoryPeer>>? {
        val cutoff = embedCutoff()
        val input = all.filter { it.date >= cutoff }
        val byKey = input.associateBy { it.key }
        val texts = SmartSimilarity.newestTexts(SmartSimilarity.embeddingTexts(input), byKey, cache.passLimit)
        if (texts.size < STORY_MIN_CHATS) {
            status?.let { it.passFinished(it.passStarted(0, model.id), 0) }
            return emptyMap()
        }
        cache.prepare(model)
        val vectors = HashMap<String, FloatArray>(texts.size)
        val missing = ArrayList<String>()
        for ((key, text) in texts) {
            val version = byKey.getValue(key).version
            val hit = cache.get(key, model.id, version, text)
            if (hit != null) vectors[key] = hit else missing += key
        }
        missing.sortWith(newestFirst(byKey))
        val embedder = if (missing.isEmpty()) null else openEmbedder() ?: return null
        // The selection may have changed while the model opened: vectors of another model
        // would be compared with this model's threshold.
        if (embedder != null && embedder.model.id != model.id) return null
        val token = status?.passStarted(missing.size, model.id)
        var finished = false
        try {
            if (embedder != null) {
                cache.withPinned(texts.keys) {
                    embedMissing(missing, texts, { byKey.getValue(it).version }, embedder, cache, vectors) { n, reused ->
                        if (token != null) status?.processed(token, n, reused)
                    }
                }
            }
            val peers = synchronized(clusterer) {
                if (tokensStale) {
                    tokensStale = false
                    clusterer.clear()
                }
                SmartSimilarity.coveragePeers(input, vectors, model.storyCandidateThreshold, clusterer, model.crossScriptLinkThreshold)
            }
            if (token != null) status?.passFinished(token, peers.size)
            finished = true
            return peers
        } catch (e: CancellationException) {
            throw e
        } catch (_: EmbeddingException) {
            return null
        } finally {
            // Cancelled or failed mid-pass: the status goes back to the last finished pass.
            if (token != null && !finished) status?.passAborted(token)
            if (missing.isNotEmpty()) cache.flush()
        }
    }

    /** Drops every cached vector, and the token cache before the next pass (logout). */
    fun clear() {
        tokensStale = true
        cache.clear()
    }

}

/** Newest post first (the stories the reader meets first get their vectors first), then key. */
private fun newestFirst(byKey: Map<String, StoryPost>): Comparator<String> =
    compareByDescending<String> { byKey[it]?.date ?: Long.MIN_VALUE }.thenBy { it }

/** Texts per engine call: small enough that a cancel takes effect within a batch. */
private const val EMBED_BATCH = 16

/**
 * Embeds the [missing] keys' [texts] in batches of [EMBED_BATCH] on the embedder's thread,
 * in the given order, putting each vector into [vectors] and the shared [cache] (dropped
 * there if the cache was cleared since the pass began), and reporting each finished batch to
 * [onBatch] (posts embedded, posts another pass embedded meanwhile).
 *
 * **Each post once.** The feed's pass and the digest's (and a restarted pass whose
 * predecessor is still finishing its batch) often want the same new posts at the same moment.
 * Every post goes through [EmbeddingCache.claim] before its batch: a cached vector is taken, a
 * post another pass is embedding right now is awaited instead of embedded again, and only the
 * rest is embedded here — and announced, so the others wait for this pass in turn. (Before
 * Dec 2026 each pass only re-read the cache before a batch; two passes picked the same 16
 * posts before either finished, and a device log showed every batch embedded twice.) A post
 * whose owner failed is embedded here after all. [anyTextOfVersion]: see [EmbeddingCache.claim].
 *
 * Throws [EmbeddingException] (engine failed or closed) and cancellation, checked between
 * batches.
 */
internal suspend fun embedMissing(
    missing: List<String>,
    texts: Map<String, String>,
    versionOf: (String) -> Long,
    embedder: TextEmbedder,
    cache: EmbeddingCache,
    vectors: MutableMap<String, FloatArray>,
    anyTextOfVersion: Boolean = false,
    onBatch: (embedded: Int, reused: Int) -> Unit,
) {
    val modelId = embedder.model.id
    // A session end (cache cleared) mid-pass must not put this account's vectors back.
    val epoch = cache.epoch
    val queue = ArrayDeque(missing)
    while (queue.isNotEmpty()) {
        currentCoroutineContext().ensureActive()
        val mine = ArrayList<Pair<String, CompletableDeferred<FloatArray>>>(EMBED_BATCH)
        val others = ArrayList<Pair<String, Deferred<FloatArray>>>()
        var reused = 0
        while (queue.isNotEmpty() && mine.size < EMBED_BATCH) {
            val key = queue.removeFirst()
            when (val c = cache.claim(key, modelId, versionOf(key), texts.getValue(key), anyTextOfVersion)) {
                is EmbeddingCache.Claim.Hit -> {
                    vectors[key] = c.vector
                    reused++
                }
                is EmbeddingCache.Claim.Wait -> others += key to c.result
                is EmbeddingCache.Claim.Mine -> mine += key to c.result
            }
        }
        if (mine.isNotEmpty()) {
            try {
                // One non-cancellable step: the native call can't be stopped anyway, and a pass
                // cancelled meanwhile still hands the finished batch to the cache and to the
                // passes awaiting it. (The embedder's own NonCancellable doesn't cover this: its
                // withContext throws on return to a cancelled caller, and the batch was lost.)
                withContext(NonCancellable) {
                    val out = embedder.embed(mine.map { texts.getValue(it.first) })
                    for ((k, claimed) in mine.withIndex()) {
                        val key = claimed.first
                        // The cache's int8 round trip, not the engine's float32: every pass and
                        // the next process then compare the very same vector.
                        val stored = cache.put(key, modelId, versionOf(key), texts.getValue(key), out[k], epoch)
                        vectors[key] = stored
                        claimed.second.complete(stored)
                    }
                }
            } finally {
                // Failed or cancelled: whoever waits for these posts embeds them itself.
                for ((key, result) in mine) {
                    result.completeExceptionally(EmbeddingException("the pass embedding it stopped"))
                    cache.release(key, modelId, versionOf(key), result)
                }
            }
            currentCoroutineContext().ensureActive()
        }
        for ((key, result) in others) {
            val outcome = runCatching { result.await() }
            // This pass was cancelled meanwhile: stop. Otherwise a failure is the other pass's.
            currentCoroutineContext().ensureActive()
            val vector = outcome.getOrNull()
            if (vector != null) {
                vectors[key] = vector
                reused++
            } else {
                queue.addLast(key)
            }
        }
        onBatch(mine.size, reused)
    }
}

/**
 * Vectors for the "Головне" digest ([StoryVectors]) and the [SmartWorkStatus] pass that
 * produced them, if it had anything to embed.
 */
internal class StoryEmbeddingPass(val vectors: StoryVectors, private val status: SmartWorkStatus?, private val token: Long?) {

    /** The digest is published; [storyPosts] posts are in its multi-channel stories. */
    fun finished(storyPosts: Int) {
        if (token != null) status?.passFinished(token, storyPosts)
    }

    /** The digest was dropped (session ended, cancelled, failed): show the last finished pass. */
    fun aborted() {
        if (token != null) status?.passAborted(token)
    }
}

/**
 * Vectors of the digest's [input] for [StoryVectors], read from the shared [cache] first —
 * a post the feed's "Also covered by" pass already embedded is never embedded again (same
 * post version is enough, see [EmbeddingCache.getForVersion]) — and the rest embedded here.
 * Only when something has to be embedded does this report to [status], as a pass of its own
 * (Settings shows the progress, then the posts that landed in a story); a digest served
 * entirely from the cache leaves the status alone.
 *
 * Returns null when the model failed mid-pass: the digest then runs on words alone.
 * Cancellation propagates (the status goes back to its last finished pass).
 */
internal suspend fun embedStoryPosts(
    input: List<StoryPost>,
    embedder: TextEmbedder,
    cache: EmbeddingCache,
    status: SmartWorkStatus?,
): StoryEmbeddingPass? {
    val cached = cachedStoryVectors(input, embedder.model, cache)
    val token = if (cached.missing.isEmpty()) null else status?.passStarted(cached.missing.size, embedder.model.id)
    var embedded = false
    try {
        cache.withPinned(cached.texts.keys) {
            embedMissing(cached.missing, cached.texts, { cached.versionOf(it) }, embedder, cache, cached.vectors, anyTextOfVersion = true) { n, reused ->
                if (token != null) status?.processed(token, n, reused)
            }
        }
        embedded = true
    } catch (e: CancellationException) {
        throw e
    } catch (_: EmbeddingException) {
        return null
    } finally {
        if (token != null && !embedded) status?.passAborted(token)
        if (cached.missing.isNotEmpty()) cache.flush()
    }
    return StoryEmbeddingPass(StoryVectors(cached.vectors, embedder.model.storyCandidateThreshold, embedder.model.crossScriptLinkThreshold), status, token)
}

/**
 * What the shared [cache] already holds for the digest's [input] under [model] (loading the
 * model's vector file first, see [EmbeddingCache.prepare]): the vectors found, and the keys
 * still [missing]. Embeds nothing — "Головне" uses it alone for its first paint after a
 * restart, before the model works through the posts that came in while the app was closed.
 */
internal suspend fun cachedStoryVectors(input: List<StoryPost>, model: EmbeddingModel, cache: EmbeddingCache): CachedStoryVectors {
    cache.prepare(model)
    val byKey = input.associateBy { it.key }
    // The newest [EmbeddingCache.passLimit] only; older posts go by words (see newestTexts).
    val texts = SmartSimilarity.newestTexts(SmartSimilarity.embeddingTexts(input), byKey, cache.passLimit)
    val vectors = HashMap<String, FloatArray>(texts.size)
    val missing = ArrayList<String>()
    for ((key, text) in texts) {
        val version = byKey.getValue(key).version
        val hit = cache.get(key, model.id, version, text) ?: cache.getForVersion(key, model.id, version)
        if (hit != null) vectors[key] = hit else missing += key
    }
    missing.sortWith(newestFirst(byKey))
    return CachedStoryVectors(texts, vectors, missing, byKey)
}

/** [cachedStoryVectors]'s result: the embedding [texts], the [vectors] found, the keys [missing]. */
internal class CachedStoryVectors(
    val texts: Map<String, String>,
    val vectors: HashMap<String, FloatArray>,
    val missing: List<String>,
    private val byKey: Map<String, StoryPost>,
) {
    fun versionOf(key: String): Long = byKey.getValue(key).version
}
