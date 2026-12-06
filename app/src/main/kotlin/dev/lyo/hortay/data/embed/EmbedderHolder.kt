package dev.lyo.hortay.data.embed

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * Keeps at most one [TextEmbedder] open: the reader's selected model, when it is installed.
 * Opened on first use (loading maps a few hundred MB, so never at startup), closed when the
 * selection changes, the model is deleted, or [release] is called (a minute in the
 * background, [releaseInBackground]).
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
    @Volatile
    private var failedModelId: String? = null

    /** The embedder for the selected model, or null when none is installed or it won't load. */
    suspend fun current(): TextEmbedder? = mutex.withLock {
        val model = store.selectedModel.first()
        open?.let { if (it.model.id == model.id) return@withLock it }
        open?.close()
        open = null
        if (failedModelId == model.id) return@withLock null
        val file = store.installedFile(model) ?: return@withLock null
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

    /** Closes the open embedder (if any); the next [current] reopens it. */
    suspend fun release() = mutex.withLock {
        open?.close()
        open = null
    }

    /** Deletes [model] through the store, closing it first if it is the open one. */
    suspend fun delete(model: EmbeddingModel) {
        mutex.withLock {
            if (open?.model?.id == model.id) {
                open?.close()
                open = null
            }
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
