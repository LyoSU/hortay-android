package dev.lyo.hortay.data.embed

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Where one curated model stands on this device. */
@Immutable
sealed interface ModelFileState {
    data object NotDownloaded : ModelFileState

    /** [downloadedBytes] of [totalBytes]; resumable after a cancel or a dropped connection. */
    data class Downloading(val downloadedBytes: Long, val totalBytes: Long) : ModelFileState {
        val fraction: Float get() = if (totalBytes > 0) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f
    }

    /** Checking the SHA-256 of a complete download (a few seconds for 330 MB). */
    data object Verifying : ModelFileState

    data object Installed : ModelFileState

    /** The last attempt stopped; a partial file may be kept for the next attempt to resume. */
    data class Failed(val reason: ModelDownloadError, val downloadedBytes: Long) : ModelFileState
}

enum class ModelDownloadError {
    /** Connection dropped or the server answered with an error; the partial file is kept. */
    Network,

    /** Not enough free space for the rest of the file. */
    Storage,

    /** Wrong size or SHA-256: the file was deleted. */
    Integrity,
}

/**
 * The optional on-device embedding model: which of [EmbeddingModels.known] the reader picked,
 * its file under `filesDir/models/`, and the download that puts it there.
 *
 * Network contract (see README → Privacy): huggingface.co (and the CDN it redirects to) is
 * contacted ONLY when the reader taps Download for a model — never automatically, never in
 * the background, never to check for updates. The request carries no user data. It goes
 * through [httpClient], which must be `AppGraph.webMediaHttpClient`: it follows the reader's proxy and
 * checks each redirect hop (ARCHITECTURE.md → "Web proxy routing").
 *
 * Integrity: the URL pins a Hugging Face revision commit, and the file is installed only when
 * its size and SHA-256 match [EmbeddingModel]; a mismatch deletes it. A download resumes
 * where it stopped (HTTP Range) from `<file>.part`; the hash is computed over the whole file
 * either way. The native engine validates the GGUF header again before loading.
 *
 * Foreground only ([bindForeground]): a download pauses when the app leaves the foreground,
 * keeping its partial file, and shows as paused (`Failed(Network)` with its bytes — the
 * Settings row says "Paused" and offers Resume). The reader's tap is the request; it holds
 * across the break, so the transfer resumes on its own when the app returns to the
 * foreground, from where it stopped. Running in the app scope alone kept a 600 MB transfer
 * going with the app closed, against the promise above. A download that is past the
 * transfer (verifying the hash) is left to finish: no network is involved, and cancelling a
 * hash halfway would only make the next attempt hash the whole file again.
 *
 * Device-level, like the updater's store: a model is not account data, so logout keeps it.
 */
class EmbeddingModelStore(
    context: Context,
    private val scope: CoroutineScope,
    httpClient: () -> OkHttpClient,
) {
    private val appContext = context.applicationContext
    private val dataStore = appContext.embedDataStore
    // Lazy: `Context.filesDir` checks the directory on disk, and the store is built on the main thread.
    private val modelsDir by lazy { File(appContext.filesDir, MODELS_DIR) }

    // Read lazily: AppGraph may define its HTTP clients after this store.
    private val http by lazy {
        httpClient().newBuilder()
            .cache(null)
            .callTimeout(0, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_S, TimeUnit.SECONDS)
            .build()
    }

    private val _states = MutableStateFlow<Map<String, ModelFileState>>(emptyMap())

    /**
     * Per model id, its file state. Empty for the first moment of the process: the files are
     * looked at on [Dispatchers.IO] (the store is built on the main thread, in `AppGraph`), and
     * a state a download set meanwhile wins over that first look.
     */
    val states: StateFlow<Map<String, ModelFileState>> = _states.asStateFlow()

    init {
        scope.launch(Dispatchers.IO) {
            // [EmbeddingModels.known]: a retired model's installed file must show as Installed.
            val initial = EmbeddingModels.known.associate { it.id to initialState(it) }
            _states.update { current -> initial + current }
        }
    }

    /** The model the reader picked, installed or not. */
    val selectedModel: Flow<EmbeddingModel> =
        dataStore.data.map { EmbeddingModels.byId(it[KEY_SELECTED]) ?: EmbeddingModels.default }

    private var downloadJob: Job? = null
    private var downloadingId: String? = null

    /**
     * Held by the one download that may touch a `.part` file. A cancelled job lets go only once
     * its blocking read and its stream are done, so a download started right after a cancel
     * (Resume, or another model) can't write next to it.
     */
    private val transferLock = Mutex()

    // A download the app's going to the background paused, to resume on return; and the
    // job it stopped, which must be gone before the resumed one writes the same `.part`.
    // Guarded by `this`.
    private var resumeOnForeground: EmbeddingModel? = null
    private var pausedJob: Job? = null

    /**
     * Pause the running download whenever [foreground] turns false and resume it when it turns
     * true again (see the class KDoc). Call once.
     */
    fun bindForeground(foreground: Flow<Boolean>) {
        scope.launch {
            foreground.distinctUntilChanged().collect { fg ->
                if (fg) resumeAfterBackground() else pauseForBackground()
            }
        }
    }

    private fun pauseForBackground() {
        val (model, job) = synchronized(this) {
            val id = downloadingId ?: return
            // Past the transfer: no network left, let the hash finish.
            if (_states.value[id] == ModelFileState.Verifying) return
            val model = EmbeddingModels.byId(id) ?: return
            val job = downloadJob
            downloadJob = null
            downloadingId = null
            resumeOnForeground = model
            pausedJob = job
            model to job
        }
        job?.cancel()
        settleWhenStopped(model, job)
    }

    private fun resumeAfterBackground() {
        val (model, job) = synchronized(this) {
            val model = resumeOnForeground ?: return
            resumeOnForeground = null
            model to pausedJob.also { pausedJob = null }
        }
        scope.launch {
            job?.join()
            // Unless the reader started, cancelled or deleted something in the meantime.
            val stillPaused = synchronized(this@EmbeddingModelStore) { downloadingId == null }
            if (stillPaused && _states.value[model.id] != ModelFileState.Installed) download(model)
        }
    }

    /** Forget a pending resume of [model] (the reader cancelled, deleted or restarted it). */
    private fun dropResumeLocked(model: EmbeddingModel? = null) {
        if (model == null || resumeOnForeground?.id == model.id) resumeOnForeground = null
    }

    suspend fun select(model: EmbeddingModel) = dataStore.edit { it[KEY_SELECTED] = model.id }

    /**
     * For a download the reader started: picks [model] only when the current pick has no
     * installed file (nothing usable yet). Downloading a second model never replaces the one
     * in use — the reader picks it with the row's own selection.
     */
    suspend fun selectIfNoneInstalled(model: EmbeddingModel) {
        val current = selectedModel.first()
        val usable = withContext(Dispatchers.IO) { installedFile(current) != null }
        if (!usable) select(model)
    }

    /**
     * The installed file of [model], or null. Size-checked (the hash was checked at install).
     * Touches the disk: not on the main thread.
     */
    fun installedFile(model: EmbeddingModel): File? =
        modelFile(model).takeIf { it.isFile && it.length() == model.sizeBytes }

    /**
     * Starts (or resumes) downloading [model]. One download at a time: starting another
     * cancels the running one, which keeps its partial file. Main-thread safe; returns at once.
     */
    fun download(model: EmbeddingModel) {
        synchronized(this) {
            dropResumeLocked()
            val replacedJob = downloadJob
            val replaced = downloadingId?.takeIf { it != model.id }?.let(EmbeddingModels::byId)
            replacedJob?.cancel()
            downloadingId = model.id
            downloadJob = scope.launch { transferLock.withLock { runDownload(model) } }
            if (replaced != null) settleWhenStopped(replaced, replacedJob)
        }
    }

    /**
     * Stops the running download of [model]; the partial file stays for a later resume.
     * Main-thread safe: the kept size is read on [Dispatchers.IO].
     */
    fun cancel(model: EmbeddingModel) {
        val job = synchronized(this) {
            dropResumeLocked(model)
            if (downloadingId != model.id) return
            downloadJob.also { downloadJob = null; downloadingId = null }
        }
        job?.cancel()
        settleWhenStopped(model, job)
    }

    /** Shows [model] as paused (see [settleCancelled]) once its cancelled [job] is gone. */
    private fun settleWhenStopped(model: EmbeddingModel, job: Job?) {
        scope.launch(Dispatchers.IO) {
            job?.join()
            settleCancelled(model)
        }
    }

    /** After a cancel: paused with its kept bytes, unless a new download of it started since. */
    private fun settleCancelled(model: EmbeddingModel) {
        // The stopped job may have installed the file just before it saw the cancel.
        val installed = installedFile(model) != null
        val kept = partBytes(model)
        synchronized(this) {
            if (downloadingId == model.id) return
            setState(
                model,
                when {
                    installed -> ModelFileState.Installed
                    kept > 0 -> paused(kept)
                    else -> ModelFileState.NotDownloaded
                },
            )
        }
    }

    /** Deletes [model]'s file and any partial download. The caller closes a loaded embedder first. */
    suspend fun delete(model: EmbeddingModel) {
        val job = synchronized(this) {
            dropResumeLocked(model)
            if (downloadingId != model.id) {
                null
            } else {
                downloadJob.also { downloadJob = null; downloadingId = null }
            }
        }
        job?.cancel()
        job?.join()
        withContext(Dispatchers.IO) {
            modelFile(model).delete()
            partFile(model).delete()
        }
        setState(model, ModelFileState.NotDownloaded)
    }

    private suspend fun runDownload(model: EmbeddingModel) {
        try {
            val error = downloadAndVerify(model)
            setState(model, if (error == null) ModelFileState.Installed else ModelFileState.Failed(error, partBytes(model)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            // A cancel aborts the call, which surfaces here as an IOException: not a failure.
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "model download stopped: ${e.javaClass.simpleName}")
            setState(model, ModelFileState.Failed(ModelDownloadError.Network, partBytes(model)))
        } finally {
            val selfJob = currentCoroutineContext().job
            synchronized(this) {
                if (downloadingId == model.id && downloadJob == selfJob) {
                    downloadJob = null
                    downloadingId = null
                }
            }
        }
    }

    @OptIn(InternalCoroutinesApi::class)
    private suspend fun downloadAndVerify(model: EmbeddingModel): ModelDownloadError? = withContext(Dispatchers.IO) {
        modelsDir.mkdirs()
        val target = modelFile(model)
        if (target.isFile && target.length() == model.sizeBytes) {
            setState(model, ModelFileState.Verifying)
            if (sha256(target).equals(model.sha256, ignoreCase = true)) return@withContext null
            target.delete()
        }
        val part = partFile(model)
        var have = if (part.isFile) part.length() else 0L
        if (have > model.sizeBytes) {
            part.delete()
            have = 0
        }
        // Cut off after the last byte arrived (app closed between the read and the rename): a
        // Range request from the end would get 416 and throw the whole file away. Check it as
        // it is; a bad one starts over.
        if (have == model.sizeBytes) {
            setState(model, ModelFileState.Verifying)
            if (sha256(part).equals(model.sha256, ignoreCase = true)) {
                target.delete()
                if (part.renameTo(target)) return@withContext null
                part.delete()
                return@withContext ModelDownloadError.Storage
            }
            part.delete()
            have = 0
        }
        if (modelsDir.usableSpace < model.sizeBytes - have + FREE_SPACE_MARGIN_BYTES) {
            return@withContext ModelDownloadError.Storage
        }
        setState(model, ModelFileState.Downloading(have, model.sizeBytes))

        val request = Request.Builder().url(model.downloadUrl)
            // Byte ranges must refer to the file itself, never to a compressed transfer of it.
            .header("Accept-Encoding", "identity")
            .apply { if (have > 0) header("Range", "bytes=$have-") }
            .build()
        val call = http.newCall(request)
        // onCancelling: a cancel must abort the blocking read at once, not after the next chunk.
        val cancelHook = currentCoroutineContext().job.invokeOnCompletion(onCancelling = true) { call.cancel() }
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            call.execute().use { response ->
                if (response.code == HTTP_RANGE_NOT_SATISFIABLE) {
                    part.delete()
                    throw IOException("range not satisfiable")
                }
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                val resumed = have > 0 && response.code == HTTP_PARTIAL_CONTENT
                if (resumed) {
                    hashInto(digest, part)
                } else {
                    have = 0
                }
                var read = have
                var lastEmit = read
                response.body.byteStream().use { input ->
                    FileOutputStream(part, resumed).use { output ->
                        val buffer = ByteArray(BUFFER_BYTES)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            read += n
                            // Longer than the pinned size is wrong; stop before it fills the disk.
                            if (read > model.sizeBytes) {
                                output.close()
                                part.delete()
                                return@withContext ModelDownloadError.Integrity
                            }
                            output.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                            if (read - lastEmit >= PROGRESS_STEP_BYTES) {
                                lastEmit = read
                                setState(model, ModelFileState.Downloading(read, model.sizeBytes))
                            }
                        }
                    }
                }
                if (read != model.sizeBytes) throw IOException("short read")
            }
        } finally {
            cancelHook.dispose()
        }
        setState(model, ModelFileState.Verifying)
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        if (!hash.equals(model.sha256, ignoreCase = true)) {
            part.delete()
            return@withContext ModelDownloadError.Integrity
        }
        target.delete()
        if (!part.renameTo(target)) {
            part.delete()
            return@withContext ModelDownloadError.Storage
        }
        null
    }

    private fun initialState(model: EmbeddingModel): ModelFileState = when {
        installedFile(model) != null -> ModelFileState.Installed
        partBytes(model) > 0 -> paused(partBytes(model))
        else -> ModelFileState.NotDownloaded
    }

    // A paused or interrupted download is Failed(Network) with its bytes: the UI offers "Resume".
    private fun paused(bytes: Long): ModelFileState = ModelFileState.Failed(ModelDownloadError.Network, bytes)

    private fun partBytes(model: EmbeddingModel): Long = partFile(model).takeIf { it.isFile }?.length() ?: 0L

    private fun setState(model: EmbeddingModel, state: ModelFileState) {
        _states.update { it + (model.id to state) }
    }

    private fun modelFile(model: EmbeddingModel) = File(modelsDir, model.fileName)

    private fun partFile(model: EmbeddingModel) = File(modelsDir, "${model.fileName}.part")

    private companion object {
        const val TAG = "EmbeddingModelStore"
        const val MODELS_DIR = "models"
        const val HTTP_PARTIAL_CONTENT = 206
        const val HTTP_RANGE_NOT_SATISFIABLE = 416
        const val BUFFER_BYTES = 64 * 1024
        const val PROGRESS_STEP_BYTES = 512L * 1024
        const val FREE_SPACE_MARGIN_BYTES = 64L * 1024 * 1024
        const val READ_TIMEOUT_S = 60L

        val KEY_SELECTED = stringPreferencesKey("selected_model")

        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            hashInto(digest, file)
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        fun hashInto(digest: MessageDigest, file: File) {
            file.inputStream().use { input ->
                val buffer = ByteArray(BUFFER_BYTES)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
        }
    }
}

private val Context.embedDataStore by preferencesDataStore(
    name = "smart_grouping",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)
