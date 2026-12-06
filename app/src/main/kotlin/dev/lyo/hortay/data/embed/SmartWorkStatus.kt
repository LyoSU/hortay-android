package dev.lyo.hortay.data.embed

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException

/**
 * What smart grouping's on-device model is doing, for Settings → Feed. Fed only by the work
 * that already happens — [SmartStoryClusterer.cluster] (the feed's "Also covered by" pass),
 * the "Головне" digest when it has posts to embed that the feed pass hasn't ([embedStoryPosts];
 * its "matched" count is the posts in its stories), and [EmbedderHolder] (opening the model)
 * — never by a pass of its own, a poll or a timer.
 *
 * Counts only (no post keys or text). Working and Idle name the model ([SmartWorkState.Working.modelId]):
 * Settings shows a model's line only under that model, so after a switch the new model's row
 * doesn't wear the old one's numbers ([lastFinished] keeps each model's last finished pass).
 * Those are kept in a small file ([SmartWorkStatus]'s `file`, in `noBackupFilesDir`) so
 * Settings shows "Done at …" after a restart instead of starting from nothing. Wiped on logout through
 * `AppGraph.session.onEnd`, so the next account doesn't see the previous one's numbers.
 */
@Immutable
sealed interface SmartWorkState {

    /** Nothing has run in this process yet (no model, coverage off, or feed not opened). */
    data object NotStarted : SmartWorkState

    /**
     * A pass is turning new or edited posts into vectors: [done] of [total] in this pass.
     * [processedTotal] counts every post processed since the last logout (kept across
     * restarts with the last finished pass).
     */
    data class Working(val done: Int, val total: Int, val processedTotal: Int, val modelId: String? = null) : SmartWorkState

    /**
     * The last pass of [modelId] finished at [finishedAtMs]; [matchedPosts] posts got an "Also
     * covered by" line from it (or, from the digest, landed in a story of several channels).
     */
    data class Idle(val finishedAtMs: Long, val processedTotal: Int, val matchedPosts: Int, val modelId: String? = null) : SmartWorkState

    /** The model [modelId] would not open; grouping uses the word-matching fallback. */
    data class Failed(val modelId: String) : SmartWorkState
}

/**
 * The reducer behind [SmartWorkState]. Thread-safe (every change is a CAS on the flow). Passes
 * from more than one feed may overlap; each [passStarted] returns a token and only the newest
 * pass moves the visible progress, while every pass adds to the running total.
 *
 * Progress never restarts from zero mid-run: a pass that starts before the last one finished
 * (the feed re-emitted, the digest joined in, or a cancelled pass was re-run) continues from
 * the posts already done in this run — `Working(done, done + its own posts)` — instead of
 * `Working(0, …)`. Its posts already embedded meanwhile come back from the cache and count as
 * progress without counting twice in [SmartWorkState.Working.processedTotal]. A finished pass
 * closes the run.
 */
class SmartWorkStatus(
    /** Where the last [SmartWorkState.Idle] is kept across restarts; null = memory only. */
    private val file: File? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private val _state = MutableStateFlow<SmartWorkState>(SmartWorkState.NotStarted)
    val state: StateFlow<SmartWorkState> = _state.asStateFlow()

    private val _lastFinished = MutableStateFlow<Map<String?, SmartWorkState.Idle>>(emptyMap())

    /** Each model's last finished pass (key: model id), for its Settings row. */
    val lastFinished: StateFlow<Map<String?, SmartWorkState.Idle>> = _lastFinished.asStateFlow()

    private var processedTotal = 0
    private var activeModel: String? = null
    private var activePass = 0L
    private var nextPass = 0L

    // Posts done in the current run (since the last finished pass); see the class KDoc.
    private var runDone = 0

    /** A pass of [modelId] starts that has [toProcess] posts without a cached vector. Returns its token. */
    @Synchronized
    fun passStarted(toProcess: Int, modelId: String? = null): Long {
        val token = ++nextPass
        activePass = token
        if (modelId != activeModel) runDone = 0
        activeModel = modelId
        if (toProcess > 0) _state.value = SmartWorkState.Working(runDone, runDone + toProcess, processedTotal, modelId)
        return token
    }

    /**
     * [embedded] more posts of pass [token] got their vectors, and [reused] more were found
     * in the cache meanwhile (another pass embedded them: progress, but not new work).
     */
    @Synchronized
    fun processed(token: Long, embedded: Int, reused: Int = 0) {
        processedTotal += embedded
        if (token != activePass) return
        val count = embedded + reused
        _state.update { s ->
            if (s is SmartWorkState.Working) {
                val done = (s.done + count).coerceAtMost(s.total)
                runDone = done
                s.copy(done = done, processedTotal = processedTotal)
            } else {
                s
            }
        }
    }

    /** Pass [token] finished; [matchedPosts] posts are in a story of several channels. */
    @Synchronized
    fun passFinished(token: Long, matchedPosts: Int) {
        if (token != activePass) return
        runDone = 0
        val idle = SmartWorkState.Idle(clock(), processedTotal, matchedPosts, activeModel)
        _lastFinished.update { it + (activeModel to idle) }
        _state.value = idle
        save(_lastFinished.value.values)
    }

    /**
     * Shows the last finished pass of an earlier process, if one was kept and nothing has run
     * in this one yet. Reads a file: call off the main thread.
     */
    fun restore() {
        val f = file ?: return
        val kept = runCatching { parse(f.readText()) }.getOrNull()
        synchronized(this) {
            if (kept.isNullOrEmpty()) {
                if (f.exists() && _lastFinished.value.isEmpty()) f.delete()
                return
            }
            if (_state.value != SmartWorkState.NotStarted || _lastFinished.value.isNotEmpty()) return
            val newest = kept.maxBy { it.finishedAtMs }
            processedTotal = newest.processedTotal
            activeModel = newest.modelId
            _lastFinished.value = kept.associateBy { it.modelId }
            _state.value = newest
        }
    }

    /** Pass [token] stopped early (cancelled, or the model closed under it): show what was before. */
    @Synchronized
    fun passAborted(token: Long) {
        if (token != activePass) return
        val s = _state.value
        if (s is SmartWorkState.Working) {
            _state.value = _lastFinished.value[activeModel]?.copy(processedTotal = processedTotal) ?: SmartWorkState.NotStarted
        }
    }

    /** The model [modelId] failed to open. */
    @Synchronized
    fun modelFailed(modelId: String) {
        _state.value = SmartWorkState.Failed(modelId)
    }

    /** A failure is forgotten (fresh download, model deleted or another one picked). */
    @Synchronized
    fun failureCleared() {
        if (_state.value is SmartWorkState.Failed) {
            _state.value = _lastFinished.value.values.maxByOrNull { it.finishedAtMs } ?: SmartWorkState.NotStarted
        }
    }

    /** Logout: forget every number, the kept one included. */
    @Synchronized
    fun reset() {
        processedTotal = 0
        runDone = 0
        _lastFinished.value = emptyMap()
        activeModel = null
        activePass = 0L
        _state.value = SmartWorkState.NotStarted
        file?.delete()
    }

    // Under the monitor; a few bytes, written by the pass's own (background) thread.
    // One line per model: version, model id ("-" for none), finished at, processed, matched.
    private fun save(idles: Collection<SmartWorkState.Idle>) {
        val f = file ?: return
        try {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, "${f.name}.tmp")
            tmp.writeText(
                idles.joinToString("\n") {
                    "$FORMAT_VERSION,${it.modelId ?: NO_MODEL},${it.finishedAtMs},${it.processedTotal},${it.matchedPosts}"
                },
            )
            if (!tmp.renameTo(f)) tmp.delete()
        } catch (_: IOException) {
            f.delete()
        }
    }

    /** The kept passes, or null when any line is unreadable (an older format included). */
    private fun parse(text: String): List<SmartWorkState.Idle>? {
        val out = ArrayList<SmartWorkState.Idle>()
        for (line in text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }) out += parseLine(line) ?: return null
        return out
    }

    private fun parseLine(line: String): SmartWorkState.Idle? {
        val parts = line.split(',')
        if (parts.size != 5 || parts[0] != FORMAT_VERSION.toString()) return null
        val model = parts[1].takeIf { it != NO_MODEL && it.isNotEmpty() }
        val finished = parts[2].toLongOrNull() ?: return null
        val processed = parts[3].toIntOrNull()?.takeIf { it >= 0 } ?: return null
        val matched = parts[4].toIntOrNull()?.takeIf { it >= 0 } ?: return null
        return SmartWorkState.Idle(finished, processed, matched, model)
    }

    private companion object {
        const val FORMAT_VERSION = 2
        const val NO_MODEL = "-"
    }
}
