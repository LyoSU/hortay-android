package dev.lyo.hortay.data.stories

import android.util.Log
import dev.lyo.hortay.data.MuteRules
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.bookmarkKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/** Most posts [StorySeenPosts] remembers; the newest are kept. */
internal const val STORY_SEEN_CAP = 3_000

/** [StorySeenPosts] looks at the pool at most this often. */
internal const val STORY_SEEN_SPACING_MS = 5_000L

/** The record is written at most this often (a kill loses at most this much). */
internal const val STORY_SEEN_SAVE_SPACING_MS = 30_000L

/** One post the digest's input held: enough to read it back from TDLib's local store. */
internal data class SeenPost(val chatId: Long, val messageId: Long, val dateMs: Long) {
    val id: Pair<Long, Long> get() = chatId to messageId
}

/**
 * [previous] plus the posts of [recent] (the digest's horizon), minus those older than the
 * horizon ([STORY_POOL_HORIZON_MS], by post date), capped to the newest [cap]. Pure.
 */
internal fun mergeSeen(
    previous: Collection<SeenPost>,
    recent: List<TimelinePost>,
    nowMs: Long,
    cap: Int = STORY_SEEN_CAP,
): List<SeenPost> {
    val byId = LinkedHashMap<Pair<Long, Long>, SeenPost>(previous.size + recent.size)
    for (s in previous) byId[s.id] = s
    for (p in recent) byId[p.chatId to p.id] = SeenPost(p.chatId, p.id, p.date)
    val floor = nowMs - STORY_POOL_HORIZON_MS
    return byId.values.asSequence()
        .filter { it.dateMs >= floor }
        .sortedByDescending { it.dateMs }
        .take(cap)
        .toList()
}

/**
 * The digest's pool: the feed ([live]) plus the posts read back for "Головне" only ([side]).
 * A side post joins only when its channel is in the feed right now (so a channel hidden or
 * left since takes its posts along), the feed does not already hold it (the live copy wins,
 * album members included) and no muted word or the ad switch drops it. [excludedKeys] are the
 * feed's Saved-only rows, which don't make a channel part of the feed. Pure; [live] is
 * returned as is when nothing joins.
 */
internal fun mergeStoryPool(
    live: List<TimelinePost>,
    side: Collection<TimelinePost>,
    excludedKeys: Set<String>,
    muted: MuteRules,
): List<TimelinePost> {
    if (side.isEmpty()) return live
    val held = HashSet<Pair<Long, Long>>(live.size * 2)
    val feedChats = HashSet<Long>()
    for (p in live) {
        held += p.chatId to p.id
        p.albumMessageIds.forEach { held += p.chatId to it }
        if (!p.isDeleted && (excludedKeys.isEmpty() || p.bookmarkKey() !in excludedKeys)) feedChats += p.chatId
    }
    val extras = side.filter { p ->
        p.chatId in feedChats &&
            (p.chatId to p.id) !in held &&
            p.albumMessageIds.none { (p.chatId to it) in held } &&
            (muted.isEmpty || !muted.mutes(p))
    }
    return if (extras.isEmpty()) live else live + extras
}

/**
 * The record on disk: one `chatId,messageId,dateMs` line per post, ids only (the posts come
 * back from TDLib's local store). [load] never throws and drops what is past the horizon;
 * [save] writes a temp file and renames it over. Pure JVM; call off the main thread.
 */
internal class StorySeenFile(private val file: File) {

    fun load(nowMs: Long): List<SeenPost> {
        if (!file.isFile) return emptyList()
        val lines = try {
            file.readLines()
        } catch (_: IOException) {
            file.delete()
            return emptyList()
        }
        if (lines.firstOrNull() != HEADER) {
            file.delete()
            return emptyList()
        }
        val floor = nowMs - STORY_POOL_HORIZON_MS
        return lines.asSequence().drop(1).mapNotNull { line ->
            val parts = line.split(',')
            if (parts.size != 3) return@mapNotNull null
            val chat = parts[0].toLongOrNull() ?: return@mapNotNull null
            val id = parts[1].toLongOrNull() ?: return@mapNotNull null
            val date = parts[2].toLongOrNull() ?: return@mapNotNull null
            SeenPost(chat, id, date).takeIf { date >= floor }
        }.take(STORY_SEEN_CAP).toList()
    }

    fun save(posts: List<SeenPost>) {
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.bufferedWriter().use { w ->
                w.write(HEADER)
                w.write("\n")
                for (s in posts) {
                    w.write("${s.chatId},${s.messageId},${s.dateMs}\n")
                }
            }
            if (!tmp.renameTo(file)) {
                file.delete()
                if (!tmp.renameTo(file)) tmp.delete()
            }
        } catch (e: IOException) {
            Log.w(TAG, "save failed", e)
            file.delete()
        }
    }

    fun delete() {
        file.delete()
        File(file.parentFile, "${file.name}.tmp").delete()
    }

    private companion object {
        const val TAG = "StorySeenFile"
        const val HEADER = "hortay-story-seen-1"
    }
}

/**
 * Remembers which posts "Головне" has had in its input over the last 36 h
 * ([STORY_POOL_HORIZON_MS]) and asks for the ones the pool no longer holds to be read back
 * OFFLINE ([hydrate]: TDLib's local store, `PostsRepository.hydrateStoryPosts`).
 *
 * Why: after a process start the feed pool holds one post per channel (its
 * `chat.lastMessage`) plus live arrivals, so a story needs three channels whose LATEST posts
 * match, and a story vanished as soon as one of its channels posted again. With the record, a
 * post the digest once saw keeps counting for the rest of its window. Posts published while
 * the app was closed are not fetched — that would be a per-channel history fan-out.
 *
 * Signed-in only (the guest pool is `web.db`, which already holds each channel's recent
 * posts). Watches the feed ([live], minus Saved-only rows [excluded]) at most every
 * [STORY_SEEN_SPACING_MS], keeps up to [STORY_SEEN_CAP] ids in [file] (written at most every
 * [STORY_SEEN_SAVE_SPACING_MS]), and asks for each missing id once per session — a post
 * [hydrate] reports gone (deleted, not stored locally, channel unknown) leaves the record.
 * Reads start only once [ready] (TDLib serves local reads for this account). Nothing runs —
 * no pool sampling, no file write, no read-back — while [enabled] is false (Top stories off:
 * neither in the feed nor as the away card); the record already on disk is kept for when it
 * is switched back on. [reset] (logout) forgets everything and deletes the file.
 */
class StorySeenPosts internal constructor(
    private val live: Flow<List<TimelinePost>>,
    private val excluded: Flow<Set<String>>,
    private val ready: Flow<Boolean>,
    /** Reads the ids back offline; returns the ids that are gone. */
    private val hydrate: suspend (List<Pair<Long, Long>>) -> Set<Pair<Long, Long>>,
    private val file: StorySeenFile?,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Top stories is switched on (in the feed or as the away card). */
    private val enabled: Flow<Boolean> = flowOf(true),
) {
    constructor(
        live: Flow<List<TimelinePost>>,
        excluded: Flow<Set<String>>,
        ready: Flow<Boolean>,
        hydrate: suspend (List<Pair<Long, Long>>) -> Set<Pair<Long, Long>>,
        file: File?,
        enabled: Flow<Boolean>,
    ) : this(live, excluded, ready, hydrate, file?.let { StorySeenFile(it) }, enabled = enabled)

    private val generation = AtomicLong(0L)

    // Guarded by [lock]: the record, what was asked for this session, the file.
    private val lock = Any()
    private var seen: Map<Pair<Long, Long>, SeenPost> = emptyMap()
    private val asked = HashSet<Pair<Long, Long>>()
    private var loaded = false
    private var dirty = false
    private var lastSavedAtMs = Long.MIN_VALUE

    /** The ids currently remembered (tests, debug). */
    internal fun snapshot(): List<SeenPost> = synchronized(lock) { seen.values.toList() }

    /** Starts watching; one loop for the process (the session is handled by [reset]). */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun start(scope: CoroutineScope) {
        scope.launch(Dispatchers.Default) {
            // The feed is collected only while local reads work: before that edge there is
            // nothing to record (signed out, or the pool not restored yet). And only while Top
            // stories is on: switched off, the feature does no work at all.
            combine(ready, enabled) { isReady, on -> isReady && on }
                .distinctUntilChanged()
                .flatMapLatest { isReady -> if (isReady) combine(live, excluded, ::Pair) else emptyFlow() }
                .conflate()
                .collect { (posts, ex) ->
                    step(posts, ex, isReady = true)
                    delay(STORY_SEEN_SPACING_MS)
                }
        }
    }

    /** One look at the pool: record, read back what is missing, save. */
    internal suspend fun step(posts: List<TimelinePost>, ex: Set<String>, isReady: Boolean) {
        val gen = generation.get()
        val now = clock()
        ensureLoaded(gen, now)
        val recent = storyRecent(storyFeed(posts, ex), now)
        val missing = synchronized(lock) {
            if (gen != generation.get()) return
            val merged = mergeSeen(seen.values, recent, now)
            if (merged.size != seen.size || merged.any { seen[it.id] != it }) {
                seen = merged.associateBy { it.id }
                asked.retainAll(seen.keys)
                dirty = true
            }
            if (!isReady) return@synchronized emptyList()
            val held = HashSet<Pair<Long, Long>>(posts.size * 2)
            for (p in posts) {
                held += p.chatId to p.id
                p.albumMessageIds.forEach { held += p.chatId to it }
            }
            seen.values.asSequence()
                .map { it.id }
                .filter { it !in held && it !in asked }
                .toList()
                .also { asked += it }
        }
        if (missing.isNotEmpty()) {
            val gone = hydrate(missing)
            synchronized(lock) {
                if (gen != generation.get()) return
                if (gone.isNotEmpty()) {
                    seen = seen.filterKeys { it !in gone }
                    dirty = true
                }
            }
        }
        save(gen, now)
    }

    private suspend fun ensureLoaded(gen: Long, now: Long) {
        if (synchronized(lock) { loaded }) return
        val stored = file?.let { f -> withContext(Dispatchers.IO) { f.load(now) } }.orEmpty()
        synchronized(lock) {
            if (loaded || gen != generation.get()) return
            seen = stored.associateBy { it.id }
            loaded = true
        }
    }

    private suspend fun save(gen: Long, now: Long) {
        val f = file ?: return
        val toWrite = synchronized(lock) {
            if (!dirty || gen != generation.get()) return
            if (lastSavedAtMs != Long.MIN_VALUE && now - lastSavedAtMs < STORY_SEEN_SAVE_SPACING_MS) return
            dirty = false
            lastSavedAtMs = now
            seen.values.toList()
        }
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                if (gen == generation.get()) f.save(toWrite)
            }
        }
    }

    /**
     * Session end: forget the record and what was asked, delete the file. The next account
     * starts empty (nothing is loaded back: the file is gone). Any thread but main.
     */
    fun reset() {
        synchronized(lock) {
            generation.incrementAndGet()
            seen = emptyMap()
            asked.clear()
            loaded = true
            dirty = false
            lastSavedAtMs = Long.MIN_VALUE
            file?.delete()
        }
    }
}
