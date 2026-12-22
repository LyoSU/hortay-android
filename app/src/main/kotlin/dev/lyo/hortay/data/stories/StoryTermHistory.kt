package dev.lyo.hortay.data.stories

import dev.lyo.hortay.ui.timeline.StoryBackground
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * How often the feed used each word on earlier days — the "usual" half of the story
 * clusterer's burst test ([dev.lyo.hortay.ui.timeline.StoryClusterer]): a word is evidence
 * that two posts tell one event only when it is used markedly more now than usual. The pass
 * itself covers the last day and a half; this keeps the days before it, so a cold start or a
 * short pool still knows that "атака", "Gobierno" or "модель" are written every day.
 *
 * Per day (UTC), the number of posts seen and, for the [TOP_TOKENS] most used tokens, the
 * number of posts that used each. Only frequent words can be routine, so the rest is dropped.
 * A day is replaced only by a pass that saw more of its posts, so the many passes over one
 * pool (digest, "Also covered by", smart grouping) never count a post twice. [DAYS] days are
 * kept; [background] leaves out what the pass counts itself.
 *
 * Tokens only (six-letter stems and numbers), no post text or ids. A small JSON file in
 * `noBackupFilesDir/stories/`, written at most once per [SAVE_GAP_MS]; logout wipes it
 * ([wipe], registered on the session in `AppGraph`). Thread-safe; call off the main thread.
 */
internal class StoryTermHistory(private val file: File?) {

    @Serializable
    private data class Day(val posts: Int, val df: Map<String, Int>)

    @Serializable
    private data class Stored(val version: Int, val days: Map<Long, Day>)

    private val days = HashMap<Long, Day>()
    private var loaded = false
    private var dirty = false
    private var lastSaveMs = 0L

    /**
     * Bumped by [wipe]. A pass reads it before it tokenises ([observe]'s `since`): a pass of the
     * previous account still running when logout wipes the history must not write that
     * account's word counts back into the fresh, empty one.
     */
    @Volatile
    var epoch: Long = 0L
        private set

    /**
     * Word use of the stored days that end before [fromMs], the start of the stretch the pass
     * covers by itself. The pass's own posts older than that ([dates] and [tokens] in step, any
     * order) are subtracted from their day, so no post counts both in the pass and here.
     */
    @Synchronized
    fun background(
        fromMs: Long,
        dates: List<Long> = emptyList(),
        tokens: List<Set<String>> = emptyList(),
    ): StoryBackground {
        load()
        val firstDay = Math.floorDiv(fromMs, DAY_MS)
        val own = HashMap<Long, MutableList<Set<String>>>()
        for (i in dates.indices) {
            val day = Math.floorDiv(dates[i], DAY_MS)
            if (day < firstDay && day in days && tokens[i].isNotEmpty()) own.getOrPut(day) { ArrayList() } += tokens[i]
        }
        val df = HashMap<String, Double>()
        var total = 0.0
        for ((day, counts) in days) {
            if (day >= firstDay) continue
            val ownDf = HashMap<String, Int>()
            for (set in own[day].orEmpty()) for (t in set) ownDf[t] = (ownDf[t] ?: 0) + 1
            total += (counts.posts - own[day].orEmpty().size).coerceAtLeast(0)
            for ((t, n) in counts.df) {
                val rest = n - (ownDf[t] ?: 0)
                if (rest > 0) df[t] = (df[t] ?: 0.0) + rest
            }
        }
        return if (total == 0.0) StoryBackground.EMPTY else StoryBackground(df, total)
    }

    /**
     * Records a pass's posts ([dates] and [tokens] in step); see the class KDoc. Nothing when
     * [wipe] ran since [since] (the [epoch] the pass read before building its input).
     */
    @Synchronized
    fun observe(dates: List<Long>, tokens: List<Set<String>>, nowMs: Long = System.currentTimeMillis(), since: Long = epoch) {
        if (since != epoch) return
        load()
        val byDay = HashMap<Long, MutableList<Int>>()
        for (i in dates.indices) {
            if (tokens[i].isNotEmpty()) byDay.getOrPut(Math.floorDiv(dates[i], DAY_MS)) { ArrayList() } += i
        }
        val today = Math.floorDiv(nowMs, DAY_MS)
        val fresher = byDay.filter { (day, members) ->
            day > today - DAYS && day <= today && members.size > (days[day]?.posts ?: 0)
        }
        for ((day, members) in fresher) {
            val df = HashMap<String, Int>()
            for (i in members) for (t in tokens[i]) df[t] = (df[t] ?: 0) + 1
            val top = df.entries
                .filter { it.value >= 2 }
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .take(TOP_TOKENS)
                .associate { it.key to it.value }
            days[day] = Day(members.size, top)
            dirty = true
        }
        if (days.keys.removeAll { it <= today - DAYS || it > today }) dirty = true
        if (dirty && nowMs - lastSaveMs >= SAVE_GAP_MS) save(nowMs)
    }

    /** Forgets every day and deletes the file (logout). */
    @Synchronized
    fun wipe() {
        epoch++
        days.clear()
        loaded = true
        dirty = false
        file?.delete()
    }

    private fun load() {
        if (loaded) return
        loaded = true
        val f = file?.takeIf { it.isFile } ?: return
        @Suppress("TooGenericExceptionCaught") // any parse failure means "start fresh"
        val stored = try {
            json.decodeFromString(Stored.serializer(), f.readText())
        } catch (_: Exception) {
            null
        }
        if (stored == null || stored.version != FORMAT_VERSION) {
            f.delete()
            return
        }
        days.putAll(stored.days)
    }

    private fun save(nowMs: Long) {
        val f = file ?: return
        lastSaveMs = nowMs
        dirty = false
        @Suppress("TooGenericExceptionCaught") // a failed write only costs history on the next cold start
        try {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, "${f.name}.tmp")
            tmp.writeText(json.encodeToString(Stored.serializer(), Stored(FORMAT_VERSION, HashMap(days))))
            if (!tmp.renameTo(f)) {
                f.delete()
                if (!tmp.renameTo(f)) tmp.delete()
            }
        } catch (_: Exception) {
            f.delete()
        }
    }

    companion object {
        /**
         * The history every [dev.lyo.hortay.ui.timeline.StoryClusterer] reads and feeds by
         * default — the digest's, "Also covered by"'s and smart grouping's passes all see the
         * same feed. Set once by `AppGraph`; null (no history) in tests and before.
         */
        @Volatile
        var shared: StoryTermHistory? = null

        private const val FORMAT_VERSION = 1
        private const val DAY_MS = 24L * 60 * 60 * 1000

        /** Days of word use kept. */
        const val DAYS = 7

        /** Tokens kept per day: the most used ones, the only ones that can be routine. */
        const val TOP_TOKENS = 800

        private const val SAVE_GAP_MS = 10L * 60 * 1000
        private val json = Json { ignoreUnknownKeys = true }
    }
}
