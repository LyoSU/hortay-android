package dev.lyo.hortay.data.embed

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Post vectors, LRU-bounded: post key (the feed row key, `post_<chatId>_<id>` /
 * `album_<chatId>_<albumId>`) → the vector of the text it had. An entry is valid only for the
 * same model, text version (edit date) and text hash, so an edited post or a model switch
 * re-embeds instead of serving a stale vector.
 *
 * Vectors are held as [QuantizedVector]s (int8 + one scale, as on disk) and handed out as
 * fresh `FloatArray` copies: 6 000 entries ≈ 4.7 MB for EmbeddingGemma (768 dims), 2.4 MB for
 * e5 (384), instead of 18 / 9 MB of float32. A vector is quantised when it is [put], so a pass
 * reads back what a restart would restore — the cosines don't shift across a restart. (On real
 * EmbeddingGemma vectors int8 keeps the nominated pair set at Jaccard 0.99, see
 * [QuantizedVector].) 6 000 entries are a day and a
 * half of a several-hundred-channel feed, the window [SmartSimilarity] and "Головне" compare
 * within. A pass takes at most [passLimit] posts (the newest; older ones are grouped by words),
 * and the keys of a running pass are [pinned][withPinned]: eviction skips them. Until Dec 2026
 * the cache held 2 000 and a pass took every post of its window — with more text posts than
 * that, each pass re-embedded the posts the previous one had evicted, and evicted others in
 * turn: it never converged.
 *
 * One instance per process ([EmbedderHolder.cache]), shared by the feed's "Also covered by"
 * pass and the "Головне" digest, so a post is embedded once for both — in either mode. Guest
 * and signed-in posts share it: their keys don't meet in practice (a guest chat id is a hash
 * of the @username), and a hit also needs the same version and text hash, so a lookup can
 * only ever return the vector of the very text asked about; nothing enumerates the cache.
 *
 * **Persistence.** With a [dir] (`noBackupFilesDir/embeddings`, outside backup and device
 * transfer) the vectors of the model in use survive a restart or an app update, one
 * [EmbeddingVectorFile] per model. Nothing touches the disk at construction: the first pass
 * that needs vectors calls [prepare] (off the main thread), which loads that model's file —
 * capped like memory, by [capacity] and [maxAgeMs] — and deletes the files of every other
 * model but the last one used before it: switching models and back reads the earlier
 * model's vectors again instead of re-embedding the window, and disk holds at most two
 * models' files. A deleted model takes its vectors with it ([forgetModel]). New vectors
 * collect in memory and go to disk in one append per pass ([flush]); the file is compacted
 * when it holds [EmbeddingVectorFile.COMPACT_FACTOR] × [capacity] records. A float32 file of
 * the previous format ([EmbeddingVectorFile.LEGACY_FORMAT_VERSION]) is read and rewritten in
 * the int8 format on that first [prepare] — not re-embedded. A file from any other format
 * version, model revision or dimension, or a damaged one, is dropped and the posts re-embedded
 * — a read never throws.
 *
 * Session-scoped: post vectors are derived from the account's feed, so logout must [wipe] it
 * (registered with `AppGraph.session.onEnd`); [clear] (callable from any thread, the main one
 * included) empties memory at once and leaves the files to the next disk operation. Each
 * [clear] bumps [epoch]; a pass started before it can't put its vectors back ([put]'s
 * `epoch`). Model deleted in Settings: [forgetModel]. Thread-safe.
 */
class EmbeddingCache(
    private val capacity: Int = DEFAULT_CAPACITY,
    private val dir: File? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
) {

    private class Entry(val modelId: String, val version: Long, val textHash: Int, val vector: QuantizedVector, val writtenAtMs: Long)

    // Access-ordered; trimmed to [capacity] by [trimLocked], which skips pinned keys.
    private val map = LinkedHashMap<String, Entry>(capacity, 0.75f, true)

    // Keys of running passes → how many passes hold them ([withPinned]). Guarded by `this`.
    private val pinned = HashMap<String, Int>()

    /**
     * Most posts one pass embeds: the newest ones, the rest go by words. Below [capacity], so
     * a pass and a concurrent one over (nearly) the same newest posts — the feed's and the
     * digest's — fit together, and a pass's own vectors are never what makes room.
     */
    val passLimit: Int get() = (capacity - capacity / PASS_MARGIN_DIVISOR).coerceAtLeast(1)

    // Guarded by `this`.
    private var persisted: EmbeddingVectorFile? = null
    private var persistedModelId: String? = null
    private val pending = ArrayList<StoredVector>()
    private var wipeFiles = false
    private var currentEpoch = 0L

    // Vectors being computed right now, by "model|key|version" (see [claim]). Guarded by `this`.
    private class Pending(val textHash: Int, val result: CompletableDeferred<FloatArray>)
    private val inFlight = HashMap<String, Pending>()

    // Disk work only; never taken while holding `this` (the reverse order is fine).
    private val fileLock = Any()
    private var recordsInFile = 0

    /** Bumped by every [clear]; a [put] carrying an older value is dropped. */
    @get:Synchronized
    val epoch: Long get() = currentEpoch

    /** The cached vector of [key] when it was computed by [modelId] for this exact text. */
    @Synchronized
    fun get(key: String, modelId: String, version: Long, text: String): FloatArray? {
        val e = map[key] ?: return null
        if (e.modelId != modelId || e.version != version || e.textHash != text.hashCode()) return null
        return e.vector.toFloatArray()
    }

    /**
     * The cached vector of [key] for this post version under [modelId], whatever text it was
     * computed from. For a second pass over the same posts ("Головне") that strips channel
     * footers over a different set of posts and so may cut a post's text slightly
     * differently: the post is the same, and re-embedding it would only evict the feed's
     * entry for the feed to embed again. Never used by the feed pass itself, so an edit that
     * the version doesn't show is still caught there.
     */
    @Synchronized
    fun getForVersion(key: String, modelId: String, version: Long): FloatArray? {
        val e = map[key] ?: return null
        if (e.modelId != modelId || e.version != version) return null
        return e.vector.toFloatArray()
    }

    /** What [claim] found for one post. */
    internal sealed interface Claim {
        /** Already cached. */
        class Hit(val vector: FloatArray) : Claim

        /** Another pass is computing it: await [result] (it fails if that pass did). */
        class Wait(val result: Deferred<FloatArray>) : Claim

        /** The caller computes it and must [complete][CompletableDeferred.complete] or fail [result], then [release] it. */
        class Mine(val result: CompletableDeferred<FloatArray>) : Claim
    }

    /**
     * One step of "embed each post once" across concurrent passes (the feed's "Also covered
     * by" pass, the "Головне" digest, a restarted pass whose predecessor is still finishing a
     * batch): the cached vector of [key], else the vector another pass is computing for it right
     * now, else a claim that makes the caller the one to compute it. [anyTextOfVersion] accepts
     * a vector of this post version computed from a slightly different text, as
     * [getForVersion] does; otherwise the text must match too (an untracked [Claim.Mine] when
     * another pass is computing the same post from another text).
     */
    @Synchronized
    internal fun claim(key: String, modelId: String, version: Long, text: String, anyTextOfVersion: Boolean = false): Claim {
        val hit = if (anyTextOfVersion) getForVersion(key, modelId, version) else get(key, modelId, version, text)
        if (hit != null) return Claim.Hit(hit)
        val id = inFlightId(key, modelId, version)
        val hash = text.hashCode()
        val pending = inFlight[id]
        if (pending != null) {
            return if (anyTextOfVersion || pending.textHash == hash) Claim.Wait(pending.result) else Claim.Mine(CompletableDeferred())
        }
        val mine = CompletableDeferred<FloatArray>()
        inFlight[id] = Pending(hash, mine)
        return Claim.Mine(mine)
    }

    /** Ends a [Claim.Mine] (after completing or failing it): later callers look at the cache again. */
    @Synchronized
    internal fun release(key: String, modelId: String, version: Long, result: CompletableDeferred<FloatArray>) {
        val id = inFlightId(key, modelId, version)
        if (inFlight[id]?.result === result) inFlight.remove(id)
    }

    private fun inFlightId(key: String, modelId: String, version: Long) = "$modelId|$version|$key"

    /**
     * Stores a vector, quantised ([QuantizedVector]); dropped when [epoch] is not the current one
     * (the session ended since). Returns the vector as [get] will hand it out — the pass that
     * computed it should use that one, so every pass (and the next process) compares the same
     * numbers.
     */
    fun put(key: String, modelId: String, version: Long, text: String, vector: FloatArray, epoch: Long = currentEpoch): FloatArray {
        val q = QuantizedVector.of(vector)
        val stored = q.toFloatArray()
        synchronized(this) {
            if (epoch != currentEpoch) return stored
            val now = clock()
            val hash = text.hashCode()
            map[key] = Entry(modelId, version, hash, q, now)
            trimLocked()
            if (modelId == persistedModelId) pending += StoredVector(key, version, hash, now, q)
        }
        return stored
    }

    /**
     * Runs [block] with [keys] pinned: while it runs, eviction never drops them, so a pass's
     * hits are still cached for the next pass however many vectors it adds meanwhile.
     */
    internal suspend fun <T> withPinned(keys: Collection<String>, block: suspend () -> T): T {
        synchronized(this) { for (k in keys) pinned[k] = (pinned[k] ?: 0) + 1 }
        try {
            return block()
        } finally {
            synchronized(this) {
                for (k in keys) {
                    val n = (pinned[k] ?: 1) - 1
                    if (n <= 0) pinned.remove(k) else pinned[k] = n
                }
                trimLocked()
            }
        }
    }

    /** Drops least recently used entries past [capacity], skipping pinned keys. Holding `this`. */
    private fun trimLocked() {
        if (map.size <= capacity) return
        val it = map.entries.iterator()
        while (map.size > capacity && it.hasNext()) {
            if (it.next().key !in pinned) it.remove()
        }
    }

    /** Empties memory and forgets the open file; the files go at the next disk operation or [wipe]. */
    @Synchronized
    fun clear() {
        map.clear()
        pending.clear()
        inFlight.clear()
        persisted = null
        persistedModelId = null
        currentEpoch++
        if (dir != null) wipeFiles = true
    }

    /** [clear] plus deleting every vector file now (logout). */
    suspend fun wipe() {
        clear()
        if (dir == null) return
        withContext(Dispatchers.IO + NonCancellable) {
            synchronized(fileLock) {
                synchronized(this@EmbeddingCache) { wipeFiles = false }
                deleteFilesLocked(keep = null)
            }
        }
    }

    /** [model] was deleted: its vectors go from memory and disk. */
    suspend fun forgetModel(modelId: String) {
        synchronized(this) {
            map.values.removeAll { it.modelId == modelId }
            if (persistedModelId == modelId) {
                persisted = null
                persistedModelId = null
                pending.clear()
            }
        }
        val d = dir ?: return
        withContext(Dispatchers.IO + NonCancellable) {
            synchronized(fileLock) {
                EmbeddingVectorFile(EmbeddingVectorFile.fileFor(d, modelId), modelId, "", 0).delete()
            }
        }
    }

    /** Loads [model]'s vectors from disk once (and drops other models' files but the previous one). Off the main thread. */
    suspend fun prepare(model: EmbeddingModel) {
        if (dir == null) return
        withContext(Dispatchers.IO) { prepareBlocking(model) }
    }

    /** Writes the vectors put since the last flush. Off the main thread; not cancellable. */
    suspend fun flush() {
        if (dir == null) return
        withContext(Dispatchers.IO + NonCancellable) { flushBlocking() }
    }

    internal fun prepareBlocking(model: EmbeddingModel) {
        val d = dir ?: return
        synchronized(fileLock) {
            synchronized(this) {
                if (persistedModelId == model.id && !wipeFiles) return
            }
            val target = EmbeddingVectorFile.fileFor(d, model.id)
            val epochAtStart = takeWipeAndEpoch(keep = target)
            val file = EmbeddingVectorFile(target, model.id, model.vectorSignature, model.dimension)
            val result = try {
                file.read(clock(), maxAgeMs, capacity)
            } catch (_: IOException) {
                file.delete()
                EmbeddingVectorFile.ReadResult(emptyList(), 0, needsRewrite = false)
            }
            var live: List<StoredVector>? = null
            synchronized(this) {
                if (epochAtStart != currentEpoch) return
                val loaded = HashMap<String, StoredVector>(result.vectors.size)
                for (v in result.vectors) {
                    loaded[v.key] = v
                    // An entry of another model (the one switched away from) gives way.
                    if (map[v.key]?.modelId != model.id) map[v.key] = Entry(model.id, v.version, v.textHash, v.vector, v.writtenAtMs)
                }
                trimLocked()
                persisted = file
                persistedModelId = model.id
                pending.clear()
                // Vectors computed before this load (none usually) still have to reach the disk.
                for ((key, e) in map) {
                    val onDisk = loaded[key]
                    val same = onDisk != null && onDisk.version == e.version && onDisk.textHash == e.textHash
                    if (e.modelId == model.id && !same) pending += StoredVector(key, e.version, e.textHash, e.writtenAtMs, e.vector)
                }
                if (result.needsRewrite) {
                    live = liveVectorsLocked(model.id)
                    pending.clear()
                }
            }
            recordsInFile = result.recordsInFile
            live?.let { vectors -> recordsInFile = writeSafely(file) { file.rewrite(vectors) } ?: 0 }
        }
    }

    internal fun flushBlocking() {
        if (dir == null) return
        synchronized(fileLock) {
            takeWipeAndEpoch(keep = null)
            val file: EmbeddingVectorFile
            val batch: List<StoredVector>
            var all: List<StoredVector>? = null
            synchronized(this) {
                file = persisted ?: return
                if (pending.isEmpty()) return
                batch = ArrayList(pending)
                pending.clear()
                if (recordsInFile + batch.size > EmbeddingVectorFile.COMPACT_FACTOR * capacity) {
                    all = liveVectorsLocked(persistedModelId ?: return)
                }
            }
            val compacted = all
            if (compacted != null) {
                recordsInFile = writeSafely(file) { file.rewrite(compacted) } ?: 0
            } else {
                val before = recordsInFile
                recordsInFile = writeSafely(file) { file.append(batch) }?.let { before + it } ?: 0
            }
        }
    }

    @Synchronized
    private fun liveVectorsLocked(modelId: String): List<StoredVector> =
        map.entries.filter { it.value.modelId == modelId }
            .sortedBy { it.value.writtenAtMs }
            .map { (key, e) -> StoredVector(key, e.version, e.textHash, e.writtenAtMs, e.vector) }

    /**
     * Under [fileLock]: honours a pending wipe (every vector file goes), else deletes the files
     * of models other than [keep] (none when [keep] is null). Returns the epoch to install under.
     */
    private fun takeWipeAndEpoch(keep: File?): Long {
        val wipe = synchronized(this) {
            val w = wipeFiles
            wipeFiles = false
            w
        }
        when {
            wipe -> deleteFilesLocked(keep = null)
            keep != null -> deleteFilesLocked(keep = keep)
        }
        return synchronized(this) { currentEpoch }
    }

    /**
     * Under [fileLock]: deletes every vector file in [dir] but [keep] and — when [keep] is set —
     * the most recently written other one: the model switched away from keeps its vectors, so
     * switching back doesn't re-embed the whole window, while disk stays capped at two models'
     * files. (A vector carries its model's signature in the file header; a stale one is never
     * served.) [keep] null deletes them all.
     */
    private fun deleteFilesLocked(keep: File?) {
        val files = dir?.listFiles()?.filter { it.name.endsWith(".vec") || it.name.endsWith(".vec.tmp") }.orEmpty()
        val previous = if (keep == null) {
            null
        } else {
            files.filter { it.name.endsWith(".vec") && it != keep }.maxByOrNull { it.lastModified() }
        }
        for (f in files) {
            if (f != keep && f != previous) f.delete()
        }
        if (keep == null) recordsInFile = 0
    }

    /** Runs a write returning the records it wrote; null (and the file gone) when it failed. */
    private inline fun writeSafely(file: EmbeddingVectorFile, block: () -> Int): Int? {
        return try {
            block()
        } catch (_: IOException) {
            // A half-written file would only be read back up to its last good record, but
            // there's no point keeping it: start over on the next pass.
            file.delete()
            synchronized(this) {
                if (persisted === file) {
                    persisted = null
                    persistedModelId = null
                    pending.clear()
                }
            }
            null
        }
    }

    @get:Synchronized
    val size: Int get() = map.size

    companion object {
        const val DEFAULT_CAPACITY = 6_000

        /** [passLimit] leaves this share (1/4) of [capacity] free. */
        private const val PASS_MARGIN_DIVISOR = 4

        /**
         * Vectors older than this are not read back: "Головне" looks 36 h back at most
         * (`STORY_POOL_HORIZON_MS`), "Also covered by" a few hours, so a two-day-old vector
         * belongs to a post neither will ask about again.
         */
        const val DEFAULT_MAX_AGE_MS = 48L * 60 * 60 * 1000
    }
}
