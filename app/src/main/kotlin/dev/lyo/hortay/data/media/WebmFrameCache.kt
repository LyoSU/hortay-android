package dev.lyo.hortay.data.media

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Process-wide decoded-loop cache, keyed by (id, widthPx, heightPx). Decodes once off-thread and
 *  shares the result across every visible instance of the same sticker/emoji at the same pixel box.
 *  Byte-bounded LRU so a long sticker-heavy scroll can't grow unbounded. [decodeDispatcher] is
 *  injectable for tests.
 *
 *  Threading: a SINGLE monitor ([lock]) guards [flows], [lru], [inFlight] and [bytes]. [observe]
 *  runs on the composition thread; the decode continuation runs on [decodeDispatcher]. They touch
 *  the same maps, so they must share one lock — an earlier split (synchronized + Mutex) raced on
 *  the access-ordered [lru], whose `get()` structurally relinks nodes. The critical sections never
 *  suspend (the decode itself runs outside the lock), so a plain `synchronized` is correct and
 *  cheaper than a coroutine Mutex.
 *
 *  Eviction trade-off: dropping an entry nulls its flow even if a composable is still observing it,
 *  so a sticker evicted while on-screen goes blank until its observer re-observes (and re-decodes) —
 *  [dev.lyo.hortay.ui.media.WebmAlphaImage] does that when its flow drops back to null.
 *  That's the price of actually releasing the bitmap bytes — keeping the flow would pin the decoded
 *  frames the counter already considers freed. With (w,h) keying and the device-sized budget this
 *  only bites under genuine memory pressure.
 *
 *  Budget: [deviceBudgetBytes], sized once per process by [configureForDevice] from the device's
 *  memory class ([budgetFor]), with [MAX_BUDGET_BYTES] as the ceiling a high-end phone gets.
 *  [trim] drops decoded loops on `onTrimMemory`. */
class WebmFrameCache(
    private val scope: CoroutineScope,
    // A single full-size video sticker can decode to tens of MB of RGBA frames (a ~3 s loop at a
    // ~320 px box is ~30 MB), so the budget has to hold at least a couple of those plus a screenful
    // of small emoji — otherwise one sticker's decode evicts everything around it. Only on-screen
    // loops are ever decoded, and eviction keeps the steady state bounded.
    // Upper bound [MAX_BUDGET_BYTES]; smaller on low-memory devices (see [budgetFor]).
    private val maxBytes: Long = deviceBudgetBytes,
    // Two at a time: a decode holds the frames three times over (native, IntArray, bitmaps),
    // so one per core on a screenful of large stickers could exhaust the heap.
    private val decodeDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(2),
    private val decode: (path: String, widthPx: Int, heightPx: Int) -> DecodedWebm? =
        WebmAlphaDecoder::decode,
) {
    data class Key(val id: String, val widthPx: Int, val heightPx: Int)

    private val lock = Any()
    private val flows = HashMap<Key, MutableStateFlow<DecodedWebm?>>()
    private val lru = LinkedHashMap<Key, DecodedWebm>(16, 0.75f, true)
    private val inFlight = HashSet<Key>()
    private var bytes = 0L

    /** Bumped by [clear] (under [lock]). A decode launched under an older generation discards its
     *  result instead of publishing it, so a decode that straddles a logout can't put the previous
     *  account's frames back into the cache. */
    private var generation = 0L

    /** Observe decoded frames for (id, w, h). First observer triggers an off-thread decode of
     *  [path]; emits null until ready, then the [DecodedWebm]. Safe to call from composition. */
    fun observe(key: Key, path: String): StateFlow<DecodedWebm?> {
        val flow: MutableStateFlow<DecodedWebm?>
        val needDecode: Boolean
        val launchGeneration: Long
        synchronized(lock) {
            flow = flows.getOrPut(key) { MutableStateFlow(lru[key]) }
            // Touch the access-ordered entry: a loop observed again must count as recently
            // used, or eviction followed decode order and dropped the sticker on screen.
            if (flow.value != null) lru[key]
            needDecode = flow.value == null && key !in inFlight
            if (needDecode) inFlight += key
            launchGeneration = generation
        }
        if (needDecode) launchDecode(key, path, launchGeneration)
        return flow
    }

    /**
     * Drop every decoded loop, observer flow and in-flight marker, and reset the byte counter.
     * Registered as a logout hook in `AppGraph`: [Key.id] is a TDLib local file id, which restarts
     * per TDLib database, so after a sign-out another account's sticker could otherwise hit the
     * previous account's decoded frames. Live observers see their flow go null (the same contract
     * as eviction) and re-observe. Decodes still running finish but discard their result.
     */
    fun clear() {
        synchronized(lock) {
            generation++
            for (flow in flows.values) flow.value = null
            flows.clear()
            lru.clear()
            inFlight.clear()
            bytes = 0L
        }
    }

    private fun launchDecode(key: Key, path: String, launchGeneration: Long) {
        scope.launch(decodeDispatcher) {
            val decoded = runCatching { decode(path, key.widthPx, key.heightPx) }
                .onFailure { Log.w(TAG, "decode failed for $path", it) }
                .getOrNull()
            synchronized(lock) {
                // Stale: a clear() ran while this decode was in flight. Its inFlight marker was
                // already dropped (a newer decode of the same key may own it now), so leave the
                // maps alone and let the result go.
                if (launchGeneration != generation) return@synchronized
                inFlight -= key
                if (decoded == null) {
                    Log.w(TAG, "decode returned null for $path (${key.widthPx}x${key.heightPx})")
                    // Drop the empty flow: a failed key left it in [flows] until logout, outside
                    // the byte budget. A later observe() makes a new one and retries.
                    if (flows[key]?.value == null) flows.remove(key)
                    return@synchronized
                }
                lru[key] = decoded
                bytes += sizeOf(decoded)
                // Deliver to observers FIRST so the decoded frames always reach the screen — even
                // when this single entry is larger than the whole budget (a long full-size sticker
                // can be). evictDown then trims OTHERS; it must never strand the entry we just
                // decoded, or the sticker would vanish the moment it finished decoding.
                flows[key]?.value = decoded
                evictTo(maxBytes, keep = key)
            }
        }
    }

    private fun sizeOf(d: DecodedWebm): Long = d.frames.size.toLong() * d.width * d.height * 4

    /**
     * Evict least-recently-used loops until at most [targetBytes] stay decoded. The memory-pressure
     * path (`onTrimMemory`). Same contract as budget eviction: an evicted loop still on screen sees
     * its flow go null and re-observes. In-flight decodes are left alone and publish as usual.
     */
    fun trim(targetBytes: Long = 0L) {
        synchronized(lock) { evictTo(targetBytes.coerceAtLeast(0L), keep = null) }
    }

    /** Caller holds [lock]. [keep] is exempt so a just-decoded entry is never evicted mid-deliver. */
    private fun evictTo(limit: Long, keep: Key?) {
        val it = lru.entries.iterator()
        while (bytes > limit && it.hasNext()) {
            val e = it.next()
            if (e.key == keep) continue
            bytes -= sizeOf(e.value)
            it.remove()
            // Prune the flow entry too (not just null its value) so it doesn't leak across a long
            // session and a later observe() of the same key re-decodes from scratch.
            flows.remove(e.key)?.value = null
        }
    }

    internal fun currentBytes() = synchronized(lock) { bytes }

    internal fun observedKeyCount() = synchronized(lock) { flows.size }

    companion object {
        private const val TAG = "WebmFrameCache"
        private const val MB = 1024L * 1024

        /** Ceiling. A single full-size video sticker decodes to tens of MB, so a roomy device keeps
         *  a couple of those plus a screenful of small emoji. */
        const val MAX_BUDGET_BYTES: Long = 96L * MB

        /** Floor: still holds one full-size sticker loop next to a few small emoji. */
        const val MIN_BUDGET_BYTES: Long = 32L * MB

        /** Default budget for caches built without an explicit `maxBytes`. Set once at process start
         *  by [configureForDevice] (before the graph builds the cache); [MAX_BUDGET_BYTES] until then. */
        @Volatile
        var deviceBudgetBytes: Long = MAX_BUDGET_BYTES
            private set

        /** A quarter of the per-app heap class, clamped to [[MIN_BUDGET_BYTES], [MAX_BUDGET_BYTES]];
         *  the floor on a low-RAM device. Decoded frames live in native bitmap memory, not the Java
         *  heap, but the memory class is the device-tier signal the platform gives us: 256 MB → 64 MB,
         *  384 MB and up → 96 MB. */
        fun budgetFor(memoryClassMb: Int, isLowRamDevice: Boolean): Long {
            if (isLowRamDevice) return MIN_BUDGET_BYTES
            return (memoryClassMb.toLong() * MB / 4).coerceIn(MIN_BUDGET_BYTES, MAX_BUDGET_BYTES)
        }

        fun configureForDevice(context: Context) {
            val am = context.getSystemService(ActivityManager::class.java) ?: return
            deviceBudgetBytes = budgetFor(am.memoryClass, am.isLowRamDevice)
        }
    }
}
