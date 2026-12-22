package dev.lyo.hortay.data.embed

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Keeps at most one [TextEmbedder] open: the reader's selected model, when it is installed.
 * Opened on first use (loading maps a few hundred MB, so never at startup), closed when the
 * selection changes or no feature uses it any more ([releaseWhenUnused]), the model is
 * deleted, or [release] is called (a minute in the background, [releaseInBackground]).
 *
 * A model that fails to open is not retried in this process until it is downloaded again or
 * another model is picked, so a bad file costs one attempt, not one per feed update.
 */
class EmbedderHolder(
    private val store: EmbeddingModelStore,
    /** `noBackupFilesDir/embeddings`: post vectors and the last status, kept across restarts. */
    persistDir: File? = null,
    /** Battery saver / thermal check before each batch ([DeviceEmbedGate] in the app). */
    private val gate: EmbedGate = EmbedGate.Open,
) {

    /** What the model is doing, for Settings; fed by this holder and [SmartStoryClusterer]. */
    val workStatus: SmartWorkStatus = SmartWorkStatus(file = persistDir?.let { File(it, "status") })

    /**
     * Post vectors, shared by every pass that embeds (feed and "Головне"), persisted per model
     * under [persistDir]; wiped on logout ([EmbeddingCache.wipe]).
     */
    val cache: EmbeddingCache = EmbeddingCache(dir = persistDir?.let { File(it, "vectors") })

    private val mutex = Mutex()
    private var open: TextEmbedder? = null
        set(value) {
            field = value
            openModelId.value = value?.model?.id
        }

    /** The id of the [open] model, for [releaseWhenUnused]. */
    private val openModelId = MutableStateFlow<String?>(null)
    @Volatile
    private var failedModelId: String? = null

    /**
     * The embedder for the selected model, or null when none is installed, it won't load, or
     * battery saver is on and it isn't open yet ([EmbedGate.refusesNow]: the pass would only
     * fall back to words after loading it).
     */
    suspend fun current(): TextEmbedder? = mutex.withLock {
        val model = store.selectedModel.first()
        open?.let { if (it.model.id == model.id) return@withLock it }
        closeOpenLocked()
        if (failedModelId == model.id) return@withLock null
        if (gate.refusesNow()) return@withLock null
        val file = store.installedFile(model) ?: return@withLock null
        // Opening and handing the result to [open] is one non-cancellable step: the native
        // load can't be interrupted, and a pass cancelled meanwhile (the feed's flow
        // restarting) made the dispatcher-changing withContext inside `open` throw on return —
        // the loaded model (mapped weights, repacked copies, its thread) then belonged to
        // nobody until the process died, and the next pass loaded a second copy. Same trap
        // as the batch in [embedMissing].
        withContext(NonCancellable) {
            LlamaTextEmbedder.open(model, file, gate)
                .onFailure {
                    Log.w(TAG, "embedding model ${model.id} not loaded: ${it.message}")
                    failedModelId = model.id
                    workStatus.modelFailed(model.id)
                }
                .getOrNull()
                ?.also {
                    open = it
                    workStatus.failureCleared()
                }
        }
    }

    /**
     * Closes [open] and forgets it, as one non-cancellable step: a close cancelled on its way
     * back (the reader returning while [releaseInBackground] closes) used to skip `open = null`,
     * so [current] kept handing out the dead instance and every pass fell back to words.
     * Called under [mutex].
     */
    private suspend fun closeOpenLocked() {
        val embedder = open ?: return
        withContext(NonCancellable) {
            open = null
            embedder.close()
        }
    }

    /**
     * The selected model when it is installed and hasn't failed to open — without opening it.
     * For work that may need no inference at all (vectors already in [cache]).
     */
    suspend fun installedModel(): EmbeddingModel? {
        val model = store.selectedModel.first()
        return model.takeIf { it.id != failedModelId && store.installedFile(it) != null }
    }

    /**
     * Closes the model once the app has been in the background for [RELEASE_AFTER_BACKGROUND_MS]
     * (its passes stop with their collectors well before): the mapped weights and the
     * context's scratch go back to the system instead of making the process a big target for
     * the low-memory killer. The next pass in the foreground reopens it.
     */
    fun releaseInBackground(foreground: Flow<Boolean>, scope: CoroutineScope) {
        scope.launch {
            foreground.collectLatest { fg ->
                if (!fg) {
                    delay(RELEASE_AFTER_BACKGROUND_MS)
                    release()
                }
            }
        }
    }

    /**
     * Closes the model once nothing will ask [current] for it again: the reader switched off the
     * last feature that embeds ([needed] turns false), or picked another model. [current] closes
     * a replaced model too, but only when a pass has something to embed — with every vector
     * cached, or the new pick not installed, no pass would ever call it. Reads the settings only
     * while a model is open.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun releaseWhenUnused(needed: Flow<Boolean>, scope: CoroutineScope) {
        scope.launch {
            openModelId.flatMapLatest { id ->
                if (id == null) emptyFlow<String?>()
                else combine(store.selectedModel, needed) { selected, on -> id.takeIf { !on || selected.id != id } }
            }.filterNotNull().collect { unused ->
                mutex.withLock { if (open?.model?.id == unused) closeOpenLocked() }
            }
        }
    }

    /** Closes the open embedder (if any); the next [current] reopens it. */
    suspend fun release() = mutex.withLock { closeOpenLocked() }

    /** Deletes [model] through the store, closing it first if it is the open one. */
    suspend fun delete(model: EmbeddingModel) {
        mutex.withLock {
            if (open?.model?.id == model.id) closeOpenLocked()
            if (failedModelId == model.id) {
                failedModelId = null
                workStatus.failureCleared()
            }
        }
        cache.forgetModel(model.id)
        store.delete(model)
    }

    /** Forget a failed load (a fresh download of the same model may succeed). */
    suspend fun forgetFailure() = mutex.withLock {
        failedModelId = null
        workStatus.failureCleared()
    }

    private companion object {
        const val TAG = "EmbedderHolder"
        const val RELEASE_AFTER_BACKGROUND_MS = 60_000L
    }
}
