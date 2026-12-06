package dev.lyo.hortay.data.transcribe

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.lyo.hortay.data.LocaleStore
import dev.lyo.hortay.data.suspendRunCatching
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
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
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream

/** Lifecycle of one speech pack on this device. */
@Immutable
sealed interface AsrPackState {
    data object NotInstalled : AsrPackState
    /** Asked for on a metered network with "Wi-Fi only" on; starts when an unmetered one appears. */
    data object WaitingForWifi : AsrPackState
    data class Downloading(val progress: Float, val bytes: Long, val totalBytes: Long) : AsrPackState
    /** Verifying and unpacking a finished download. */
    data object Installing : AsrPackState
    /** [diskBytes] = the unpacked recognizer + the shared VAD, as [AsrPack.diskBytes] promises. */
    data class Installed(val diskBytes: Long) : AsrPackState
    data class Failed(val error: AsrDownloadError) : AsrPackState
}

enum class AsrDownloadError { Network, Integrity, Storage }

/**
 * Speech packs for the on-device transcriber: download on explicit request, verify, unpack,
 * delete. Files live in `filesDir/asr/` (`<pack>.tzf` + the shared `silero_vad.onnx`); a partial
 * download stays as `<file>.gz.part` and resumes with an HTTP Range request.
 *
 * Network rules: packs come only from `raw.githubusercontent.com` at the pinned tinyasr commit
 * ([AsrPacks.BASE_URL]) through [httpClient], which must be `AppGraph.webMediaHttpClient` (derived
 * from `webHttpClient`, so it follows the reader's proxy and the web hold — ARCHITECTURE.md
 * "Web proxy routing"). Downloads run only after a tap in Settings; "Wi-Fi only" (default on)
 * parks a request on a metered network until an unmetered one appears while the process lives.
 * No background work, no prefetch. One download at a time ([downloadLock]).
 *
 * Integrity: size + git blob SHA-1 of the `.gz` (+ SHA-256 when [AsrModelFile.sha256] is set)
 * are checked BEFORE unpacking; a mismatch deletes the file. The decompressed size is capped.
 *
 * Not session-scoped: the packs are public model files, not account data, so logout keeps them.
 */
class AsrModelStore(
    context: Context,
    private val httpClient: () -> OkHttpClient,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val appContext = context.applicationContext
    private val dataStore = appContext.asrDataStore
    private val connectivity = appContext.getSystemService(ConnectivityManager::class.java)

    /**
     * Resolved on first use, off the main thread: `Context.filesDir` stats (and may create) the
     * directory, which StrictMode flags when the graph is built on the main thread.
     */
    private val dir: File by lazy { File(appContext.filesDir, "asr") }

    private val _states = MutableStateFlow<PersistentMap<String, AsrPackState>>(persistentMapOf())
    val states: StateFlow<PersistentMap<String, AsrPackState>> = _states.asStateFlow()

    /**
     * False until the first disk scan (on [ioDispatcher]) has filled [states]. Until then a pack
     * missing from [states] is UNKNOWN, not "not installed": the Settings list waits for it so
     * an installed pack never flashes a download button, and [preferredPack] / [download] wait
     * so they don't act on the empty map.
     */
    private val _scanned = MutableStateFlow(false)
    val scanned: StateFlow<Boolean> = _scanned.asStateFlow()

    val wifiOnly: Flow<Boolean> = dataStore.data.map { it[KEY_WIFI_ONLY] ?: true }.distinctUntilChanged()

    /** The pack the reader picked; null = follow the app language ([preferredPack]). */
    val selectedPackId: Flow<String?> = dataStore.data.map { it[KEY_SELECTED] }.distinctUntilChanged()

    /**
     * The pack transcriptions use right now, by the same rule as [preferredPack]; what Settings
     * marks as chosen. Without it an installed pack the reader never tapped showed an empty radio
     * although it was in use (nothing is persisted on download: a download never changes the
     * choice). Null before the first scan and when no pack is installed.
     */
    val activePackId: Flow<String?> =
        combine(_states, _scanned, selectedPackId) { states, scanned, selected ->
            if (scanned) activePack(states, selected, appLanguage())?.id else null
        }.distinctUntilChanged().flowOn(ioDispatcher)

    private val jobs = ConcurrentHashMap<String, Job>()
    private val wifiWaits = ConcurrentHashMap<String, ConnectivityManager.NetworkCallback>()
    private val downloadLock = Mutex()

    init {
        scope.launch(ioDispatcher) { rescan() }
    }

    fun stateOf(pack: AsrPack): AsrPackState = _states.value[pack.id] ?: AsrPackState.NotInstalled

    fun isInstalled(pack: AsrPack): Boolean = stateOf(pack) is AsrPackState.Installed

    /** Decompressed recognizer + VAD paths of an installed pack, or null. */
    fun filesOf(pack: AsrPack): Pair<File, File>? {
        val model = File(dir, pack.model.localName)
        val vad = File(dir, AsrPacks.VAD.localName)
        return if (model.isFile && vad.isFile) model to vad else null
    }

    /**
     * The pack a transcription uses: the reader's pick when installed, else the installed pack
     * covering [appLanguage], else any installed pack; null when none is installed.
     */
    suspend fun preferredPack(appLanguage: String?): AsrPack? {
        scanned.first { it }
        return activePack(_states.value, selectedPackId.first(), appLanguage)
    }

    /** The app language as the transcriber sees it (SmartFeaturesGraph passes the same). */
    private fun appLanguage(): String = LocaleStore.read(appContext) ?: Locale.getDefault().toLanguageTag()

    suspend fun setWifiOnly(value: Boolean) {
        dataStore.edit { it[KEY_WIFI_ONLY] = value }
        if (!value) {
            // Parked requests may go now.
            wifiWaits.keys.toList().forEach { id -> AsrPacks.byId(id)?.let(::download) }
        }
    }

    suspend fun setSelectedPack(id: String?) {
        dataStore.edit { prefs -> if (id == null) prefs.remove(KEY_SELECTED) else prefs[KEY_SELECTED] = id }
    }

    /** Starts (or resumes) downloading [pack]. A second call while it runs is a no-op. */
    fun download(pack: AsrPack) {
        if (isInstalled(pack)) return
        if (jobs[pack.id]?.isActive == true) return
        clearWifiWait(pack.id)
        val job = scope.launch(ioDispatcher) {
            scanned.first { it }
            if (isInstalled(pack)) return@launch
            if (wifiOnly.first() && connectivity?.isActiveNetworkMetered != false) {
                setState(pack.id, AsrPackState.WaitingForWifi)
                awaitUnmetered(pack)
                return@launch
            }
            downloadLock.withLock { runDownload(pack) }
        }
        jobs[pack.id] = job
        job.invokeOnCompletion { jobs.remove(pack.id, job) }
    }

    /** Stops a running or parked download; the partial file is kept for a later resume. */
    fun cancel(pack: AsrPack) {
        clearWifiWait(pack.id)
        jobs.remove(pack.id)?.cancel()
        if (!isInstalled(pack)) setState(pack.id, AsrPackState.NotInstalled)
    }

    /**
     * Removes [pack] (and its partial download); the VAD goes too when no pack is left and no
     * download is running. The VAD is shared: a download of another pack holding
     * [downloadLock] may have decided it already has the VAD, so deleting it then would leave
     * that pack "installed" without one — the VAD is only deleted under the lock, and kept
     * when a download holds it (the next [delete] of the last pack removes it).
     */
    suspend fun delete(pack: AsrPack) {
        val own = jobs[pack.id]
        cancel(pack)
        // Our own cancelled download must let go of the lock before we look at it.
        own?.join()
        withContext(ioDispatcher) {
            File(dir, pack.model.localName).delete()
            File(dir, pack.model.fileName + PART).delete()
            if (downloadLock.tryLock()) {
                try {
                    if (AsrPacks.ALL.none { it != pack && File(dir, it.model.localName).isFile }) {
                        File(dir, AsrPacks.VAD.localName).delete()
                        File(dir, AsrPacks.VAD.fileName + PART).delete()
                    }
                } finally {
                    downloadLock.unlock()
                }
            }
        }
        setState(pack.id, AsrPackState.NotInstalled)
        if (selectedPackId.first() == pack.id) setSelectedPack(null)
    }

    private fun rescan() {
        try {
            dir.mkdirs()
            val vad = File(dir, AsrPacks.VAD.localName)
            val vadOk = vad.isFile
            _states.update { current ->
                var next = current
                for (pack in AsrPacks.ALL) {
                    val model = File(dir, pack.model.localName)
                    if (vadOk && model.isFile) next = next.put(pack.id, AsrPackState.Installed(model.length() + vad.length()))
                }
                next
            }
        } finally {
            _scanned.value = true
        }
    }

    private suspend fun runDownload(pack: AsrPack) {
        dir.mkdirs()
        val needVad = !File(dir, AsrPacks.VAD.localName).isFile
        val files = listOfNotNull(AsrPacks.VAD.takeIf { needVad }, pack.model)
        val total = files.sumOf { it.gzBytes }
        // The .gz and its unpacked copy coexist until the rename; the recognizer unpacks to
        // ~1.3× its gzip size.
        if (dir.usableSpace < total * 3) {
            setStateIfActive(pack.id, AsrPackState.Failed(AsrDownloadError.Storage))
            return
        }
        var done = 0L
        for (file in files) {
            if (!install(pack, file, done, total)) return
            done += file.gzBytes
        }
        // The shared VAD must still be there: fetch it again if it went meanwhile.
        if (!File(dir, AsrPacks.VAD.localName).isFile && !install(pack, AsrPacks.VAD, 0L, AsrPacks.VAD.gzBytes)) return
        setStateIfActive(
            pack.id,
            AsrPackState.Installed(File(dir, pack.model.localName).length() + File(dir, AsrPacks.VAD.localName).length()),
        )
    }

    /**
     * Downloads, verifies and unpacks one [file] of [pack], reporting progress from [base] of
     * [total] bytes; false (with the pack's state set to Failed) when it didn't work.
     * Cancellation propagates: a cancelled download never ends as Failed.
     */
    private suspend fun install(pack: AsrPack, file: AsrModelFile, base: Long, total: Long): Boolean {
        val job = currentCoroutineContext().job
        val error = fetchVerified(file) { got ->
            if (job.isActive) {
                setState(pack.id, AsrPackState.Downloading(((base + got).toFloat() / total).coerceIn(0f, 1f), base + got, total))
            }
        }
        if (error != null) {
            setStateIfActive(pack.id, AsrPackState.Failed(error))
            return false
        }
        setStateIfActive(pack.id, AsrPackState.Installing)
        val unpacked = unpack(file)
        if (unpacked != null) {
            setStateIfActive(pack.id, AsrPackState.Failed(unpacked))
            return false
        }
        return true
    }

    /**
     * [setState] for the running download, after a cancellation check: [cancel] has already
     * put the pack back on NotInstalled, and a late write would overwrite it.
     */
    private suspend fun setStateIfActive(id: String, state: AsrPackState) {
        currentCoroutineContext().ensureActive()
        setState(id, state)
    }

    /** Downloads [file] into `<name>.part`, resuming; null when complete and verified. */
    @OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)
    private suspend fun fetchVerified(file: AsrModelFile, onProgress: (Long) -> Unit): AsrDownloadError? {
        val part = File(dir, file.fileName + PART)
        if (part.length() > file.gzBytes) part.delete()
        if (part.length() == file.gzBytes) return verify(file, part)
        val have = part.length()
        val request = Request.Builder().url(file.url)
            // Byte ranges must refer to the file itself, never to a compressed transfer of it.
            .header("Accept-Encoding", "identity")
            .apply { if (have > 0) header("Range", "bytes=$have-") }
            .build()
        val call = httpClient().newCall(request)
        val cancelHook = currentCoroutineContext().job.invokeOnCompletion(onCancelling = true) { call.cancel() }
        val result = suspendRunCatching {
            call.execute().use { response ->
                if (response.code == HTTP_RANGE_NOT_SATISFIABLE) {
                    part.delete()
                    throw IOException("range not satisfiable")
                }
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                val resumed = have > 0 && response.code == HTTP_PARTIAL_CONTENT
                var read = if (resumed) have else 0L
                response.body.byteStream().use { input ->
                    FileOutputStream(part, resumed).use { output ->
                        val buffer = ByteArray(BUFFER_BYTES)
                        var lastEmit = read
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            read += n
                            if (read > file.gzBytes) {
                                part.delete()
                                return@use
                            }
                            output.write(buffer, 0, n)
                            if (read - lastEmit >= PROGRESS_STEP_BYTES) {
                                lastEmit = read
                                onProgress(read)
                            }
                        }
                    }
                }
                onProgress(read)
            }
        }.also { cancelHook.dispose() }
        result.exceptionOrNull()?.let { e ->
            // Cancelled: OkHttp's call.cancel() surfaces as an IOException, not a cancellation.
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "download ${file.fileName} failed", e)
            return AsrDownloadError.Network
        }
        if (part.length() != file.gzBytes) {
            if (!part.exists()) return AsrDownloadError.Integrity
            return AsrDownloadError.Network
        }
        return verify(file, part)
    }

    private fun verify(file: AsrModelFile, part: File): AsrDownloadError? {
        val sha1 = MessageDigest.getInstance("SHA-1")
        sha1.update("blob ${file.gzBytes}\u0000".toByteArray(Charsets.US_ASCII))
        val sha256 = file.sha256?.let { MessageDigest.getInstance("SHA-256") }
        part.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                sha1.update(buffer, 0, n)
                sha256?.update(buffer, 0, n)
            }
        }
        val okSha1 = sha1.digest().toHex().equals(file.gitBlobSha1, ignoreCase = true)
        val okSha256 = sha256 == null || sha256.digest().toHex().equals(file.sha256, ignoreCase = true)
        if (okSha1 && okSha256) return null
        Log.w(TAG, "integrity mismatch for ${file.fileName}")
        part.delete()
        return AsrDownloadError.Integrity
    }

    /** Gunzips a verified `<name>.part` to `<localName>`; null on success. */
    private fun unpack(file: AsrModelFile): AsrDownloadError? {
        val part = File(dir, file.fileName + PART)
        val tmp = File(dir, file.localName + ".tmp")
        val target = File(dir, file.localName)
        val ok = runCatching {
            GZIPInputStream(part.inputStream().buffered(), BUFFER_BYTES).use { input ->
                FileOutputStream(tmp).use { output ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    var written = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        written += n
                        if (written > MAX_UNPACKED_BYTES) throw IOException("unpacked size over cap")
                        output.write(buffer, 0, n)
                    }
                    output.fd.sync()
                }
            }
            target.delete()
            check(tmp.renameTo(target)) { "rename failed" }
        }
        tmp.delete()
        return if (ok.isSuccess) {
            part.delete()
            null
        } else {
            Log.w(TAG, "unpack ${file.fileName} failed", ok.exceptionOrNull())
            part.delete()
            if (dir.usableSpace < file.gzBytes * 2) AsrDownloadError.Storage else AsrDownloadError.Integrity
        }
    }

    private fun awaitUnmetered(pack: AsrPack) {
        val cm = connectivity ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (wifiWaits.remove(pack.id, this)) {
                    runCatching { cm.unregisterNetworkCallback(this) }
                    scope.launch(ioDispatcher) { downloadLock.withLock { runDownload(pack) } }
                        .also { job -> jobs[pack.id] = job; job.invokeOnCompletion { jobs.remove(pack.id, job) } }
                }
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            .build()
        wifiWaits[pack.id] = callback
        runCatching { cm.registerNetworkCallback(request, callback) }.onFailure {
            wifiWaits.remove(pack.id)
            setState(pack.id, AsrPackState.Failed(AsrDownloadError.Network))
        }
    }

    private fun clearWifiWait(id: String) {
        val callback = wifiWaits.remove(id) ?: return
        runCatching { connectivity?.unregisterNetworkCallback(callback) }
    }

    private fun setState(id: String, state: AsrPackState) {
        _states.update { it.put(id, state) }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private companion object {
        const val TAG = "AsrModelStore"
        const val PART = ".part"
        const val BUFFER_BYTES = 64 * 1024
        const val PROGRESS_STEP_BYTES = 256 * 1024L
        const val HTTP_PARTIAL_CONTENT = 206
        const val HTTP_RANGE_NOT_SATISFIABLE = 416
        /** No pack unpacks anywhere near this; a bigger stream is not a tinyasr model. */
        const val MAX_UNPACKED_BYTES = 256L * 1024 * 1024
        val KEY_WIFI_ONLY = booleanPreferencesKey("wifi_only")
        val KEY_SELECTED = stringPreferencesKey("selected_pack")
    }
}

/**
 * The reader's pick when installed, else the installed pack covering [appLanguage], else any
 * installed pack; null when none is installed.
 */
internal fun activePack(states: Map<String, AsrPackState>, selectedId: String?, appLanguage: String?): AsrPack? {
    val installed = AsrPacks.ALL.filter { states[it.id] is AsrPackState.Installed }
    if (installed.isEmpty()) return null
    return AsrPacks.byId(selectedId)?.takeIf { it in installed }
        ?: AsrPacks.forLanguage(appLanguage)?.takeIf { it in installed }
        ?: installed.first()
}

private val Context.asrDataStore by preferencesDataStore(name = "asr_settings")
