package dev.lyo.hortay.data.topics

import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

/** One channel's topics: what the classifier found, and the reader's own pick, which wins. */
@Immutable
data class ChannelTopicAssignment(
    val auto: ImmutableList<ChannelTopic> = persistentListOf(),
    val manual: ChannelTopic? = null,
) {
    /** What the Channels tab files the channel under; never empty ([ChannelTopic.Other] last). */
    val topics: List<ChannelTopic>
        get() = manual?.let(::listOf) ?: auto.ifEmpty { listOf(ChannelTopic.Other) }

    val primary: ChannelTopic get() = topics.first()
}

/** What [ChannelTopics.refresh] needs about one channel; built from data already on the device. */
data class ChannelTopicInput(
    val chatId: Long,
    val text: ChannelTopicText,
    /** Date (ms) of the newest post in [ChannelTopicText.posts]; 0 when there is none. */
    val newestPostDate: Long,
)

/**
 * Topics of the channels of ONE mode (signed-in account or guest), kept in a small JSON file
 * and mirrored in [assignments]. Automatic topics are computed offline by
 * [ChannelTopicClassifier] and recomputed rarely ([needsClassify]); the reader's manual pick
 * is kept as is until they change it. Nothing here reaches the network.
 *
 * The file is read on first use, off the main thread; writes go through a temp file renamed
 * over the old one. [refresh] and [setManual] also run on background dispatchers, so a caller
 * on the main thread never touches the disk.
 */
class ChannelTopics(private val file: File, private val clock: () -> Long = System::currentTimeMillis) {

    @Serializable
    private data class Entry(
        val auto: List<String> = emptyList(),
        val manual: String? = null,
        /** When [auto] was computed (ms); 0 = never. */
        val at: Long = 0L,
        /** Posts the computation saw, and the newest one's date. */
        val posts: Int = 0,
        val newest: Long = 0L,
        val version: Int = 0,
    )

    @Serializable
    private data class Stored(val entries: Map<Long, Entry> = emptyMap())

    private val mutex = Mutex()
    private var entries: Map<Long, Entry>? = null
    private val _assignments = MutableStateFlow<PersistentMap<Long, ChannelTopicAssignment>>(persistentMapOf())

    /**
     * Bumped by every [wipe]. A caller captures it BEFORE building a [refresh]'s inputs, so a
     * pass built from the previous account's pool that reaches the lock after a logout's
     * wipe writes nothing (the mutex orders the two, it doesn't tell their sessions apart).
     */
    @Volatile
    var generation: Long = 0L
        private set

    /** Channel id → its topics; empty until the first [refresh] / [load]. */
    val assignments: StateFlow<PersistentMap<Long, ChannelTopicAssignment>> = _assignments.asStateFlow()

    /** Reads the file once (no-op afterwards), on [Dispatchers.IO] — callers sit on the main thread. */
    suspend fun load() {
        withContext(Dispatchers.IO) { mutex.withLock { loadedLocked() } }
    }

    /**
     * Classifies every channel in [inputs] whose stored result is missing or stale; the rest
     * keep theirs. On [Dispatchers.IO]: the first call may read the file, and the file is written
     * when anything changed. Nothing is written when [wipe] ran since [builtAt] (the
     * [generation] the inputs were built under).
     */
    suspend fun refresh(inputs: List<ChannelTopicInput>, builtAt: Long = generation) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (builtAt != generation) return@withLock
            val current = loadedLocked().toMutableMap()
            val now = clock()
            var changed = false
            // Cue-word rates over every channel of the pass, built once and only when needed.
            val pool by lazy(LazyThreadSafetyMode.NONE) { ChannelTopicClassifier.pool(inputs.map { it.text }) }
            for (input in inputs) {
                val old = current[input.chatId]
                if (!needsClassify(old, input, now)) continue
                val topics = ChannelTopicClassifier.classify(input.text, pool)
                current[input.chatId] = Entry(
                    auto = topics.map { it.id },
                    manual = old?.manual,
                    at = now,
                    posts = input.text.posts.count { it.isNotBlank() },
                    newest = input.newestPostDate,
                    version = ChannelTopicClassifier.VERSION,
                )
                changed = true
            }
            if (changed) commitLocked(current)
        }
    }

    /** The reader's pick for [chatId]; null goes back to the automatic topics. */
    suspend fun setManual(chatId: Long, topic: ChannelTopic?) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = loadedLocked().toMutableMap()
            current[chatId] = (current[chatId] ?: Entry()).copy(manual = topic?.id)
            commitLocked(current)
        }
    }

    /** Forgets every channel and deletes the file (logout). */
    suspend fun wipe() = withContext(Dispatchers.IO) {
        mutex.withLock {
            generation++
            entries = emptyMap()
            _assignments.value = persistentMapOf()
            file.delete()
            tmpFile().delete()
        }
    }

    private fun loadedLocked(): Map<Long, Entry> {
        entries?.let { return it }
        val text = if (file.isFile) runCatching { file.readText() }.getOrNull() else null
        // A file that won't decode costs the automatic topics one recomputation; the reader's
        // picks are read back from it field by field ([salvageManual]) — they can't be
        // recomputed, and the next commit would overwrite the file without them.
        @Suppress("TooGenericExceptionCaught")
        val loaded = if (text == null) {
            emptyMap()
        } else {
            try {
                json.decodeFromString(Stored.serializer(), text).entries
            } catch (_: Exception) {
                salvageManual(text)
            }
        }
        entries = loaded
        _assignments.value = loaded.toAssignments()
        return loaded
    }

    private fun commitLocked(next: Map<Long, Entry>) {
        entries = next
        _assignments.value = next.toAssignments()
        // A failed write (storage full) keeps the previous file: it holds the reader's picks
        // up to the last write that worked, and memory keeps the new state for the next try.
        // Until Dec 2026 the catch deleted the file, which lost every manual pick with it.
        val tmp = tmpFile()
        @Suppress("TooGenericExceptionCaught")
        try {
            file.parentFile?.mkdirs()
            tmp.writeText(json.encodeToString(Stored.serializer(), Stored(next)))
            if (!tmp.renameTo(file)) {
                file.delete()
                if (!tmp.renameTo(file)) tmp.delete()
            }
        } catch (_: Exception) {
            tmp.delete()
        }
    }

    private fun tmpFile() = File(file.parentFile, "${file.name}.tmp")

    private fun Map<Long, Entry>.toAssignments(): PersistentMap<Long, ChannelTopicAssignment> =
        mapValues { (_, e) ->
            ChannelTopicAssignment(
                auto = e.auto.mapNotNull(ChannelTopic::fromId).toImmutableList(),
                manual = e.manual?.let(ChannelTopic::fromId),
            )
        }.toPersistentMap()

    internal companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** A day between recomputations of a channel that keeps posting. */
        const val REFRESH_AFTER_MS = 24L * 60 * 60 * 1000

        /** More posts than the last pass saw by this many: recompute at once (thin cold start). */
        const val MORE_POSTS_STEP = 5

        /** Below this many posts a result is "thin" and [MORE_POSTS_STEP] applies. */
        const val THIN_POSTS = 15

        /**
         * The reader's picks from a file [Stored] won't decode (a field of another shape): every
         * `entries.<id>.manual` string that names a known topic, as an entry with no automatic
         * result, so the next [refresh] recomputes the rest. Empty when it isn't JSON at all.
         */
        internal fun salvageManualPicks(text: String): Map<Long, String> {
            val root = runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return emptyMap()
            val stored = root["entries"] as? JsonObject ?: return emptyMap()
            val out = HashMap<Long, String>()
            for ((key, value) in stored) {
                val id = key.toLongOrNull()
                val manual = ((value as? JsonObject)?.get("manual") as? JsonPrimitive)
                    ?.takeIf { it.isString }?.content
                if (id != null && manual != null && ChannelTopic.fromId(manual) != null) out[id] = manual
            }
            return out
        }

        private fun salvageManual(text: String): Map<Long, Entry> =
            salvageManualPicks(text).mapValues { (_, manual) -> Entry(manual = manual) }

        private fun needsClassify(old: Entry?, input: ChannelTopicInput, now: Long): Boolean {
            if (old == null || old.at == 0L || old.version != ChannelTopicClassifier.VERSION) return true
            val posts = input.text.posts.count { it.isNotBlank() }
            if (old.posts < THIN_POSTS && posts >= old.posts + MORE_POSTS_STEP) return true
            return now - old.at >= REFRESH_AFTER_MS && input.newestPostDate > old.newest
        }
    }
}
