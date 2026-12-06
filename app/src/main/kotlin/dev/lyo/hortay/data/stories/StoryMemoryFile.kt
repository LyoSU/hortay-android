package dev.lyo.hortay.data.stories

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * What the "Головне" engine remembers between passes ([StoryEngine.memory]): which story each
 * post was in, and the earliest date each story ever had. Keys and ids only — the posts
 * themselves come back from the feed pool (TDLib's local database, or `web.db` in guest mode),
 * exactly as [dev.lyo.hortay.data.TimelineSnapshotStore] keeps ids for the feed.
 */
internal data class StoryMemory(
    val membership: Map<String, String>,
    val firstDates: Map<String, Long>,
)

/**
 * The engine's [StoryMemory] on disk, so a restart or an app update keeps story ids (and the
 * screen open on one), the "since" dates and update detection's baseline, and the first pass
 * after the restart can paint the stories the reader last saw from the pool at once
 * ([StoriesRepository]). One small JSON file per [StoriesRepository] instance in
 * `noBackupFilesDir/stories/` (signed-in and guest apart); a few KB for a day's stories.
 *
 * [load] returns null — and deletes the file — for a missing, unreadable, foreign-version or
 * stale (older than [maxAgeMs], or dated in the future by more than an hour) file; it never
 * throws. [save] writes a temp file and renames it over, so a kill mid-write leaves the old
 * file. Pure JVM; call off the main thread.
 */
internal class StoryMemoryFile(
    private val file: File,
    private val maxAgeMs: Long = STORY_MEMORY_MAX_AGE_MS,
) {
    @Serializable
    private data class Stored(
        val version: Int,
        val savedAtMs: Long,
        val membership: Map<String, String>,
        val firstDates: Map<String, Long>,
    )

    fun load(nowMs: Long): StoryMemory? {
        if (!file.isFile) return null
        @Suppress("TooGenericExceptionCaught") // any parse failure means "start fresh"
        val stored = try {
            json.decodeFromString(Stored.serializer(), file.readText())
        } catch (_: Exception) {
            null
        }
        val usable = stored != null &&
            stored.version == FORMAT_VERSION &&
            stored.savedAtMs >= nowMs - maxAgeMs &&
            stored.savedAtMs <= nowMs + FUTURE_SLACK_MS
        if (!usable) {
            file.delete()
            return null
        }
        return StoryMemory(stored!!.membership, stored.firstDates)
    }

    fun save(memory: StoryMemory, nowMs: Long) {
        @Suppress("TooGenericExceptionCaught") // a failed write only costs the next cold paint
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(Stored.serializer(), Stored(FORMAT_VERSION, nowMs, memory.membership, memory.firstDates)))
            if (!tmp.renameTo(file)) {
                file.delete()
                if (!tmp.renameTo(file)) tmp.delete()
            }
        } catch (_: Exception) {
            file.delete()
        }
    }

    fun delete() {
        file.delete()
        File(file.parentFile, "${file.name}.tmp").delete()
    }

    private companion object {
        const val FORMAT_VERSION = 1
        const val FUTURE_SLACK_MS = 60L * 60 * 1000
        val json = Json { ignoreUnknownKeys = true }
    }
}

/** A kept [StoryMemory] older than this describes stories that have left the window ("a day"). */
internal const val STORY_MEMORY_MAX_AGE_MS = 24L * 60 * 60 * 1000
