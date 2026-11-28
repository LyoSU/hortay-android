package dev.lyo.hortay.data

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Where a long audio track (a podcast, an audiobook chapter, a lecture) was left, so the next
 * Play continues from there instead of from 0:00 — keyed by the owning message
 * (`"$chatId:$messageId"`), at most [MAX_ENTRIES] entries, least recently used evicted first.
 *
 * Only tracks of [RESUME_MIN_DURATION_MS] (10 min) or longer are remembered, and a position
 * is dropped instead of saved when it is within the first [RESUME_MIN_POSITION_MS] (30 s —
 * restarting costs nothing) or the last [RESUME_END_MARGIN_MS] (60 s — the track is as good
 * as finished, and resuming into its outro reads as a bug). See [positionToKeep]. Voice
 * messages and round videos never resume — they are short, and Telegram restarts them too.
 *
 * Persistence: a small tab-separated file in `filesDir`, read once on first use and
 * rewritten (whole, it is ≤ 200 short lines) after each change; all file and map work runs
 * on [Dispatchers.IO]. The
 * caller ([dev.lyo.hortay.ui.media.AudioPlaybackSession]) throttles its saves, so this does
 * no throttling of its own. A missing or unreadable file reads as empty — losing a resume
 * point is harmless, crashing over one is not.
 *
 * Account data (message ids of the signed-in account): wiped on logout through
 * `AppGraph.session.onEnd("playbackPositions")`; a generation counter makes every save
 * issued before the wipe a no-op, and file writes are serialised so the wipe can't race a
 * rename.
 */
class PlaybackPositionStore(
    private val file: File?,
    private val scope: CoroutineScope,
) {
    private val lock = Mutex()
    // Serialises file writes (and the logout delete): two writers never share the .tmp file.
    private val writeLock = Mutex()
    private val entries = LinkedHashMap<String, Long>(MAX_ENTRIES, 0.75f, /* accessOrder = */ true)
    private var loaded = file == null
    private var writeJob: Job? = null

    // Bumped by [clear]. A save or remove captures it when called and is dropped if a
    // clear happened in between: logout runs the session's own clear (which persists the
    // playing track's position) after this store's wipe, and that late save must not bring
    // the previous account's resume point back.
    private val generation = AtomicInteger(0)

    /** The saved position of [chatId]/[messageId] in ms, or `null` when none is kept. */
    suspend fun get(chatId: Long, messageId: Long): Long? = withContext(Dispatchers.IO) {
        lock.withLock {
            ensureLoaded()
            entries[key(chatId, messageId)]
        }
    }

    /**
     * Remember [positionMs] of a track lasting [durationMs], or forget it when the rules
     * in [positionToKeep] say it isn't worth keeping.
     */
    fun save(chatId: Long, messageId: Long, positionMs: Long, durationMs: Long) {
        val keep = positionToKeep(positionMs, durationMs)
        val gen = generation.get()
        scope.launch(Dispatchers.IO) {
            if (apply(gen, chatId, messageId, keep)) scheduleWrite()
        }
    }

    /** Forget [chatId]/[messageId] (the track ended). */
    fun remove(chatId: Long, messageId: Long) {
        val gen = generation.get()
        scope.launch(Dispatchers.IO) {
            if (apply(gen, chatId, messageId, keep = null)) scheduleWrite()
        }
    }

    /** Logout wipe: drop every entry and the file; saves issued before it are discarded. */
    suspend fun clear() = withContext(Dispatchers.IO) {
        generation.incrementAndGet()
        writeJob?.cancel()
        writeLock.withLock {
            lock.withLock {
                entries.clear()
                loaded = true
                file?.let { f ->
                    runCatching {
                        f.delete()
                        tmpFile(f).delete()
                    }.onFailure { Log.w(TAG, "clear", it) }
                }
            }
        }
        Unit
    }

    /**
     * Set ([keep] non-null) or drop the entry of [chatId]/[messageId] if no [clear] happened
     * since [gen] was read. Returns whether the map changed. Exposed for the unit tests.
     */
    internal suspend fun apply(gen: Int, chatId: Long, messageId: Long, keep: Long?): Boolean = lock.withLock {
        if (gen != generation.get()) return@withLock false
        ensureLoaded()
        val k = key(chatId, messageId)
        if (keep == null) {
            entries.remove(k) != null
        } else {
            entries[k] = keep
            while (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first())
            true
        }
    }

    /** The current generation (see [apply]). Exposed for the unit tests. */
    internal fun currentGeneration(): Int = generation.get()

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val f = file ?: return
        runCatching {
            if (!f.exists()) return
            f.readLines().forEach { line ->
                val parts = line.split('\t')
                if (parts.size == 2) {
                    val pos = parts[1].toLongOrNull()
                    if (pos != null && pos > 0L) entries[parts[0]] = pos
                }
            }
            while (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first())
        }.onFailure { Log.w(TAG, "load", it) }
    }

    private fun scheduleWrite() {
        val f = file ?: return
        writeJob?.cancel()
        writeJob = scope.launch(Dispatchers.IO) {
            writeLock.withLock {
                val gen = generation.get()
                val snapshot = lock.withLock { entries.entries.map { "${it.key}\t${it.value}" } }
                // A clear between scheduling and now already deleted the file; don't recreate it.
                if (gen != generation.get()) return@withLock
                runCatching {
                    val tmp = tmpFile(f)
                    tmp.writeText(snapshot.joinToString("\n"))
                    if (!tmp.renameTo(f)) {
                        f.writeText(snapshot.joinToString("\n"))
                        tmp.delete()
                    }
                }.onFailure { Log.w(TAG, "write", it) }
            }
        }
    }

    private fun tmpFile(f: File) = File(f.parentFile, f.name + ".tmp")

    private fun key(chatId: Long, messageId: Long) = "$chatId:$messageId"

    companion object {
        private const val TAG = "PlaybackPositions"
        const val MAX_ENTRIES = 200
    }
}

/** Tracks shorter than this never resume (10 min). */
const val RESUME_MIN_DURATION_MS = 10L * 60_000L

/** A position this close to the start isn't worth keeping (30 s). */
const val RESUME_MIN_POSITION_MS = 30_000L

/** A position this close to the end counts as finished (60 s). */
const val RESUME_END_MARGIN_MS = 60_000L

/** Whether a track lasting [durationMs] is long enough to remember where it was left. */
fun isResumable(durationMs: Long): Boolean = durationMs >= RESUME_MIN_DURATION_MS

/**
 * The position to remember for a track lasting [durationMs] left at [positionMs], or `null`
 * when nothing should be kept (short track, barely started, or as good as finished).
 */
fun positionToKeep(positionMs: Long, durationMs: Long): Long? = when {
    !isResumable(durationMs) -> null
    positionMs < RESUME_MIN_POSITION_MS -> null
    positionMs > durationMs - RESUME_END_MARGIN_MS -> null
    else -> positionMs
}
