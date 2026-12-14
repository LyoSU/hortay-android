package dev.lyo.hortay.data.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.net.toUri
import dev.lyo.hortay.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

/**
 * Self-updater for the builds that come from GitHub Releases (the `github` APK and the beta):
 * reads `update.json` ([UpdateManifest]), downloads the APK with progress, checks its SHA-256,
 * package name, version and signing certificate, then installs it through a [PackageInstaller]
 * session — the same shape as Telegram's own APK build.
 *
 * Off ([enabled] = false) in Play, F-Droid and self-built (`source`) builds, which have no
 * manifest URL and no REQUEST_INSTALL_PACKAGES, and whenever a store installed this copy: the
 * store that put it there owns its updates.
 *
 * Network: one small GET to github.com per [UpdatePolicy.AUTO_CHECK_INTERVAL_MS] while the app
 * is in use (never in the background), through the shared web client so it follows the
 * reader's proxy; the reader can turn the automatic check off in About. On an unmetered
 * network a found update is downloaded right away, so the sheet offers a one-tap install; on
 * mobile data nothing is downloaded until the reader taps Update. A broken-off download
 * resumes where it stopped (HTTP Range) instead of starting over.
 *
 * Process death: the verified APK and two marks in [UpdateStore] outlive the process, so a
 * restart — Android restarts the app when "Install unknown apps" is granted — comes back to
 * "ready" and finishes the install the reader asked for.
 */
class AppUpdater(
    context: Context,
    private val store: UpdateStore,
    private val scope: CoroutineScope,
    httpClient: () -> OkHttpClient,
    private val manifestUrl: String = BuildConfig.UPDATE_MANIFEST_URL,
    private val installedVersionCode: Int = BuildConfig.VERSION_CODE,
) {
    private val appContext = context.applicationContext
    /**
     * The shared media client keeps every hop on the public internet
     * ([dev.lyo.hortay.data.web.PublicNetworkPolicy]). A debug build may point the updater at a
     * local manifest (`-PhortayUpdateManifestUrl=`, an emulator host or a LAN machine), which
     * that policy refuses by design, so debug lifts it; release builds only ever reach GitHub
     * hosts ([UpdatePolicy]) and keep it.
     */
    private val http by lazy {
        val client = httpClient()
        if (BuildConfig.DEBUG) dev.lyo.hortay.data.web.PublicNetworkPolicy.lifted(client) else client
    }
    /**
     * Downloaded APKs. Not `cacheDir`: Android purges it under storage pressure (seen on a
     * phone with < 1.5 GB free about once a minute), and the verified APK vanished before the
     * reader tapped Install. `no_backup` keeps it out of backups and device transfer;
     * [pruneDownloads] removes what is no longer on offer. Spelled from `dataDir` so nothing
     * touches the disk at construction.
     */
    private val updatesDir = File(appContext.applicationInfo.dataDir, "no_backup/updates")

    /** Where APKs went before Dec 2026 (`cacheDir/updates`); emptied once on start. */
    private val legacyUpdatesDir = File(appContext.applicationInfo.dataDir, "cache/updates")

    val enabled: Boolean = manifestUrl.isNotEmpty() && !installedByStore(appContext)

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val lock = Mutex()
    private val downloadGuard = Any()
    private var downloadJob: Job? = null

    /**
     * The cancelled download's wind-down and its partial-file delete (guarded by
     * [downloadGuard]). A new download waits for it: a cancel followed at once by another
     * tap on Update otherwise ran the old writer, the delete and the new writer on one
     * `.part` file together, and the delete could remove the new download's bytes.
     */
    private var cleanupJob: Job? = null

    /** The committed install session while the system confirmation may be up; -1 when none. */
    @Volatile private var sessionId = -1

    @Volatile private var awaitingUserAction = false

    /** Hortay went to the background after the confirmation was started, so it did come up. */
    @Volatile private var confirmShown = false

    /** Brings the Install button back if no result follows the confirmation; see [onAppResumed]. */
    private var confirmFallback: Job? = null

    init {
        scope.launch(Dispatchers.IO) { legacyUpdatesDir.deleteRecursively() }
        if (enabled) {
            scope.launch(Dispatchers.IO) { restore() }
        } else {
            // A store-installed copy may still hold APKs from before the switch.
            scope.launch(Dispatchers.IO) { updatesDir.deleteRecursively() }
        }
    }

    /** Back to where the last process left off: the offer, or a verified APK ready to install. */
    private suspend fun restore() {
        val snap = store.current()
        val cached = snap.cachedManifest?.takeIf { UpdatePolicy.isNewer(it.versionCode, installedVersionCode) }
        pruneDownloads(keep = cached?.versionCode)
        if (cached == null) {
            store.setPendingInstall(null)
            return
        }
        val apk = apkFile(cached)
        val ready = apk.isFile && apk.length() == cached.apk.size &&
            sha256(apk).equals(cached.apk.sha256, ignoreCase = true) && verifyArchive(apk, cached) == null
        _state.compareAndSet(UpdateState.Idle, if (ready) UpdateState.Ready(cached) else UpdateState.Available(cached))
        if (!ready) store.setPendingInstall(null)
    }

    /** Quiet check while the app is in use; does nothing until the interval has passed. */
    fun checkIfDue() {
        if (!enabled) return
        scope.launch {
            val snap = store.current()
            val now = System.currentTimeMillis()
            if (UpdatePolicy.isAutoCheckDue(now, snap.lastCheckMs, snap.autoCheck)) {
                if (!UpdatePolicy.isQuietAttemptAllowed(now, lastQuietAttemptMs)) return@launch
                lastQuietAttemptMs = now
                check(userInitiated = false)
            } else {
                // Not due, but a quiet download cut short (app closed, network lost) picks up
                // where it stopped, rather than waiting hours for the next check.
                maybePredownload(userInitiated = false)
            }
        }
    }

    /** "Check for updates" in About. A failure is shown only when the reader asked. */
    fun checkNow() {
        if (!enabled) return
        // "Checking…" shows at once, so the screen never reads the previous result as the answer.
        val before = _state.value
        if (before.isBusy() || !_state.compareAndSet(before, UpdateState.Checking)) return
        scope.launch { check(userInitiated = true, previous = before) }
    }

    /** [previous]: the state before [checkNow] put up "Checking…"; null for a quiet check. */
    private suspend fun check(userInitiated: Boolean, previous: UpdateState? = null) {
        lock.withLock {
            val before = previous ?: _state.value.also { if (it.isBusy()) return }
            val result = runCatching { fetchManifest() }
            // Cancelled mid-check (logout of the scope, process teardown): put back what
            // "Checking…" replaced instead of leaving it up, then honour the cancellation.
            result.exceptionOrNull()?.let { e ->
                if (e is CancellationException) {
                    _state.compareAndSet(UpdateState.Checking, before)
                    throw e
                }
            }
            val now = System.currentTimeMillis()
            result.onSuccess { manifest ->
                // A storage failure here must not leave the screen on "Checking…" for good.
                try {
                    store.recordCheck(now, manifest)
                } catch (e: CancellationException) {
                    _state.compareAndSet(UpdateState.Checking, before)
                    throw e
                } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                    Log.w(TAG, "recording the update check failed: ${e.javaClass.simpleName}")
                }
                _state.value = if (manifest != null && UpdatePolicy.isNewer(manifest.versionCode, installedVersionCode)) {
                    // Same build as the one in hand: keep its progress (ready, waiting on a grant, failed).
                    val prior = before.release
                    if (prior != null && prior.versionCode == manifest.versionCode &&
                        prior.apk.sha256.equals(manifest.apk.sha256, ignoreCase = true) && before !is UpdateState.UpToDate
                    ) {
                        before
                    } else {
                        UpdateState.Available(manifest)
                    }
                } else {
                    UpdateState.UpToDate(now)
                }
            }.onFailure { e ->
                Log.w(TAG, "update check failed: ${e.javaClass.simpleName}")
                _state.value = if (userInitiated) UpdateState.Failed(before.release, UpdateError.Network) else before
            }
        }
        maybePredownload(userInitiated)
    }

    /** On Wi-Fi (or any unmetered network) fetch the APK ahead, so the offer is one tap. */
    private suspend fun maybePredownload(userInitiated: Boolean) {
        val available = _state.value as? UpdateState.Available ?: return
        if (userInitiated) return // The sheet opens; the reader decides.
        if (quietGaveUpOn == available.release.versionCode) return
        val snap = store.current()
        if (!snap.autoCheck || snap.skippedVersionCode == available.release.versionCode) return
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java) ?: return
        if (connectivity.isActiveNetworkMetered) return
        download(background = true)
    }

    /**
     * Null when the release has no usable manifest (none attached yet, or one this build can't
     * use). The shared media client has no call timeout (it streams video), so this call gets its
     * own, and the body is read up to [MAX_MANIFEST_BYTES] only: a hostile or broken server can
     * neither hang the check nor make it buffer an endless body.
     */
    private suspend fun fetchManifest(): UpdateManifest? = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(manifestUrl).header("Accept", "application/json").build()
        val call = http.newCall(request)
        call.timeout().timeout(MANIFEST_CALL_TIMEOUT_S, TimeUnit.SECONDS)
        call.execute().use { response ->
            if (response.code == HTTP_NOT_FOUND) return@withContext null
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val source = response.body.source()
            // request(n) is true only when n bytes arrived; false means EOF came first.
            if (source.request(MAX_MANIFEST_BYTES + 1)) throw IOException("manifest too large")
            val manifest = UpdateManifest.parse(source.buffer.readUtf8())
            manifest.takeIf { UpdatePolicy.isUsable(it, Build.VERSION.SDK_INT, anyHost = BuildConfig.DEBUG) }
        }
    }

    /** When the last quiet check went out this process; see [UpdatePolicy.isQuietAttemptAllowed]. */
    @Volatile private var lastQuietAttemptMs: Long? = null

    /** A version whose quiet download was rejected (not merely cut off); no quiet retry for it. */
    @Volatile private var quietGaveUpOn: Int? = null

    /**
     * Starts the download of the release in hand, or resumes a broken-off one. A second call
     * while one runs does nothing — the state flips to [UpdateState.Downloading] before the
     * work is launched, so a double tap never starts two.
     */
    fun download(background: Boolean = false) {
        synchronized(downloadGuard) {
            val current = _state.value
            val release = current.release ?: return
            if (current is UpdateState.Ready && background) return
            if (downloadJob?.isActive == true || current is UpdateState.Installing) {
                // The reader tapped Update on a quiet download: from now on its end is announced.
                if (!background && current is UpdateState.Downloading && current.background) {
                    _state.compareAndSet(current, current.copy(background = false))
                }
                return
            }
            _state.value = UpdateState.Downloading(release, 0f, 0, background)
            val previousCleanup = cleanupJob
            downloadJob = scope.launch {
                previousCleanup?.join()
                val result = runCatching { downloadAndVerify(release) }
                val error = result.getOrElse { e ->
                    if (e is CancellationException) throw e
                    Log.w(TAG, "update download failed: ${e.javaClass.simpleName}")
                    UpdateError.Network
                }
                // A quiet download nobody asked for fails quietly: the offer stays as it was
                // and the kept .part resumes on the next return to the app. A bad file is not
                // fetched again by itself (that would loop over the whole APK); the reader's
                // own tap still can.
                val quiet = (_state.value as? UpdateState.Downloading)?.background == true
                if (quiet && error != null && error != UpdateError.Network) quietGaveUpOn = release.versionCode
                _state.value = when {
                    error == null -> UpdateState.Ready(release)
                    quiet -> UpdateState.Available(release)
                    else -> UpdateState.Failed(release, error)
                }
            }
        }
    }

    /** The reader's cancel: the partial file goes too, so nothing lingers on disk. */
    fun cancelDownload() {
        synchronized(downloadGuard) {
            val release = (_state.value as? UpdateState.Downloading)?.release ?: return
            val cancelled = downloadJob
            cancelled?.cancel()
            downloadJob = null
            _state.value = UpdateState.Available(release)
            // Delete only once the old writer has stopped, so it can't recreate the file.
            val previousCleanup = cleanupJob
            cleanupJob = scope.launch(Dispatchers.IO) {
                previousCleanup?.join()
                cancelled?.join()
                partFile(release).delete()
            }
        }
    }

    /** Null on success, otherwise why the file was rejected. */
    @OptIn(InternalCoroutinesApi::class)
    private suspend fun downloadAndVerify(release: UpdateManifest): UpdateError? = withContext(Dispatchers.IO) {
        updatesDir.mkdirs()
        val target = apkFile(release)
        val size = release.apk.size
        if (target.isFile && target.length() == size && sha256(target).equals(release.apk.sha256, true)) {
            return@withContext verifyArchive(target, release)
        }
        val part = partFile(release)
        var have = if (part.isFile) part.length() else 0L
        if (have > size) {
            part.delete()
            have = 0
        }
        if (updatesDir.usableSpace < size - have + FREE_SPACE_MARGIN_BYTES) return@withContext UpdateError.Storage
        val background = (_state.value as? UpdateState.Downloading)?.background ?: false
        emitProgress(release, have, background)

        // The URL OkHttp requests is the one the trust check parsed (see UpdatePolicy.repoUrl).
        val url = UpdatePolicy.apkDownloadUrl(release.apk.url, anyHost = BuildConfig.DEBUG)
            ?: return@withContext UpdateError.Integrity
        val digest = MessageDigest.getInstance("SHA-256")
        val request = Request.Builder().url(url)
            // Byte ranges must refer to the file itself, never to a compressed transfer of it.
            .header("Accept-Encoding", "identity")
            .apply { if (have > 0) header("Range", "bytes=$have-") }
            .build()
        val call = http.newCall(request)
        // onCancelling: the reader's cancel must abort the blocking read at once. A plain
        // completion handler runs only once the job has COMPLETED — which a job parked in
        // input.read() never does until the whole APK has streamed in.
        val cancelHook = currentCoroutineContext().job.invokeOnCompletion(onCancelling = true) { call.cancel() }
        try {
            downloadInto(call, part, digest, have, size, release, background)?.let { return@withContext it }
        } finally {
            cancelHook.dispose()
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        if (!hash.equals(release.apk.sha256, ignoreCase = true)) {
            part.delete()
            return@withContext UpdateError.Integrity
        }
        target.delete()
        if (!part.renameTo(target)) return@withContext UpdateError.Storage
        verifyArchive(target, release)
    }

    /** Streams [call]'s body into [part] (resuming after [haveBefore] bytes); null when complete. */
    private suspend fun downloadInto(
        call: okhttp3.Call,
        part: File,
        digest: MessageDigest,
        haveBefore: Long,
        size: Long,
        release: UpdateManifest,
        background: Boolean,
    ): UpdateError? {
        var have = haveBefore
        call.execute().use { response ->
            if (!response.isSuccessful) {
                // A range past the file's end: the .part is stale, start over next time.
                if (response.code == HTTP_RANGE_NOT_SATISFIABLE) part.delete()
                throw IOException("HTTP ${response.code}")
            }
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
                        // A response longer than the manifest says is wrong; stop before it fills the disk.
                        if (read > size) {
                            part.delete()
                            return UpdateError.Integrity
                        }
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        if (read - lastEmit >= PROGRESS_STEP_BYTES || read == size) {
                            lastEmit = read
                            emitProgress(release, read, background)
                        }
                    }
                }
            }
            // EOF before the manifest's size is a cut-off transfer (a dropped connection, a proxy
            // that closed early), not a bad file: the bytes so far stay in the .part for the next
            // resume, and it surfaces as the same network error a thrown read does. Without this
            // the short file went on to the hash check, failed it as Integrity and was deleted.
            if (read != size) throw IOException("download ended early")
        }
        return null
    }

    private fun emitProgress(release: UpdateManifest, read: Long, background: Boolean) {
        val current = _state.value as? UpdateState.Downloading ?: return
        if (current.release.versionCode != release.versionCode) return
        // Keep a promotion to foreground ([download] with background = false) made meanwhile.
        val quiet = background && current.background
        _state.value = UpdateState.Downloading(release, (read.toFloat() / release.apk.size).coerceIn(0f, 1f), read, quiet)
    }

    /** Package name, version and signer of the downloaded APK against this install. */
    private fun verifyArchive(file: File, release: UpdateManifest): UpdateError? {
        val pm = appContext.packageManager
        val archive = archiveInfo(pm, file) ?: return UpdateError.Integrity.also { file.delete() }
        if (archive.packageName != appContext.packageName) return UpdateError.Integrity.also { file.delete() }
        if (versionCodeOf(archive) != release.versionCode.toLong()) return UpdateError.Integrity.also { file.delete() }
        val mine = signerDigests(appContext.installedInfo(pm))
        val theirs = signerDigests(archive)
        // Fail closed: signers that can't be read count as a mismatch. [SIGNER_FLAGS] asks for
        // both certificate flags so every supported API level can read an archive's signers.
        if (!UpdatePolicy.signersMatch(mine, theirs)) {
            file.delete()
            return UpdateError.Signature
        }
        return null
    }

    /**
     * Hands the verified APK to the system installer. Asks for "Install unknown apps" first when
     * Android hasn't granted it; [onAppResumed] carries on once the reader is back, even in the
     * fresh process Android starts after the grant.
     */
    fun install() {
        val state = _state.value
        val release = state.release ?: return
        if (state !is UpdateState.Ready && state !is UpdateState.NeedsPermission && state !is UpdateState.Failed) return
        if (!appContext.packageManager.canRequestPackageInstalls()) {
            _state.value = UpdateState.NeedsPermission(release)
            scope.launch { store.setPendingInstall(release.versionCode) }
            return
        }
        val file = apkFile(release)
        if (!file.isFile) {
            _state.value = UpdateState.Available(release)
            download()
            return
        }
        _state.value = UpdateState.Installing(release)
        scope.launch(Dispatchers.IO) {
            store.setPendingInstall(null)
            // The changelog was on screen in the update sheet; "What's new" won't repeat it.
            store.setWhatsNewSeen(release.versionCode)
            store.setInstallStarted(release.versionCode)
            runCatching { commitSession(file) }.onFailure { e ->
                Log.w(TAG, "install session failed: ${e.javaClass.simpleName}")
                store.setInstallStarted(null)
                _state.value = UpdateState.Failed(release, UpdateError.Install)
            }
        }
    }

    private fun commitSession(file: File) {
        val installer = appContext.packageManager.packageInstaller
        abandonSession(installer)
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(appContext.packageName)
            setSize(file.length())
            setInstallReason(PackageManager.INSTALL_REASON_USER)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Lets Android skip the confirmation once Hortay is this app's installer of record.
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val intent = Intent(appContext, UpdateInstallReceiver::class.java).setPackage(appContext.packageName)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
                val pending = PendingIntent.getBroadcast(appContext, id, intent, flags)
                sessionId = id
                awaitingUserAction = false
                session.commit(pending.intentSender)
            }
        } catch (@Suppress("TooGenericExceptionCaught") e: Throwable) {
            // A session left open counts against the per-app limit until it is abandoned — and
            // that holds for any failure (IllegalStateException, RemoteException rethrown as a
            // RuntimeException, …), not only IO and security ones.
            runCatching { installer.abandonSession(id) }
            sessionId = -1
            throw e
        }
    }

    /** Drops the previous session, if any: a new Install tap supersedes it. */
    private fun abandonSession(installer: PackageInstaller = appContext.packageManager.packageInstaller) {
        val id = sessionId
        if (id == -1) return
        sessionId = -1
        awaitingUserAction = false
        if (installer.getSessionInfo(id) != null) runCatching { installer.abandonSession(id) }
    }

    /** Status from [UpdateInstallReceiver]. On success Android replaces the process, so nothing follows. */
    internal fun onInstallStatus(status: Int, confirm: Intent?) {
        val release = _state.value.release ?: return
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                if (confirm == null) {
                    abandonSession()
                    _state.value = UpdateState.Ready(release)
                    return
                }
                awaitingUserAction = true
                confirmShown = false
                // From the background Android may drop this start silently; [onAppResumed] then
                // brings the button back instead of leaving "Installing…" up for good.
                runCatching { appContext.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure {
                        abandonSession()
                        _state.value = UpdateState.Ready(release)
                    }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> {
                sessionId = -1
                awaitingUserAction = false
                scope.launch { store.setInstallStarted(null) }
                _state.value = when (status) {
                    // The reader closed the system dialog: back to "ready", one tap retries.
                    PackageInstaller.STATUS_FAILURE_ABORTED -> UpdateState.Ready(release)
                    PackageInstaller.STATUS_FAILURE_STORAGE -> UpdateState.Failed(release, UpdateError.Storage)
                    PackageInstaller.STATUS_FAILURE_CONFLICT,
                    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE,
                    -> UpdateState.Failed(release, UpdateError.Signature)
                    else -> UpdateState.Failed(release, UpdateError.Install)
                }
            }
        }
    }

    /** Hortay left the foreground: a confirmation started before this did show (or another app took over). */
    fun onAppPaused() {
        confirmFallback?.cancel()
        if (awaitingUserAction) confirmShown = true
    }

    /** Settings → Install unknown apps, for this package. */
    fun unknownSourcesIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${appContext.packageName}".toUri())

    /**
     * The app is in front again. Installs straight away when the reader just allowed installs
     * (in this process or in the one Android restarted after the grant), and brings the
     * Install button back when the system confirmation never showed or was left behind.
     */
    fun onAppResumed() {
        if (!enabled) return
        val state = _state.value
        if (state is UpdateState.Installing && awaitingUserAction) {
            if (!confirmShown) {
                // Android dropped the confirmation (a background start): nothing will report back.
                abandonSession()
                scope.launch { store.setInstallStarted(null) }
                _state.value = UpdateState.Ready(state.release)
                return
            }
            // The reader answered the confirmation. Android verifies the package after it closes
            // (Play Protect may scan it with a dialog of its own), so the session is still alive
            // here and its result comes through [onInstallStatus]: abandoning it would fail an
            // accepted install. Only if nothing follows while Hortay stays in front does the
            // button come back; the session and installStarted are left for that result.
            confirmFallback?.cancel()
            confirmFallback = scope.launch {
                delay(CONFIRM_SETTLE_MS)
                if (_state.value == state && awaitingUserAction) {
                    awaitingUserAction = false
                    _state.value = UpdateState.Ready(state.release)
                }
            }
            return
        }
        if (!appContext.packageManager.canRequestPackageInstalls()) return
        when (state) {
            is UpdateState.NeedsPermission -> {
                _state.value = UpdateState.Ready(state.release)
                install()
            }
            is UpdateState.Ready -> scope.launch {
                if (store.current().pendingInstallVersionCode == state.release.versionCode &&
                    _state.value == state
                ) {
                    install()
                }
            }
            else -> Unit
        }
    }

    /**
     * The app's UI is up: the "Hortay updated" notice ([UpdateCompletedReceiver]) has done its
     * job, and the install mark it was posted for is spent.
     */
    fun onUiShown() {
        if (!enabled) return
        UpdateNotifier(appContext).cancelUpdated()
        scope.launch {
            val started = store.current().installStartedVersionCode ?: return@launch
            if (started <= installedVersionCode) store.setInstallStarted(null)
        }
    }

    fun skip(release: UpdateManifest) {
        scope.launch { store.setSkipped(release.versionCode) }
    }

    fun markPrompted(release: UpdateManifest) {
        scope.launch { store.setPrompted(release.versionCode, System.currentTimeMillis()) }
    }

    fun setAutoCheck(enabled: Boolean) {
        scope.launch { store.setAutoCheck(enabled) }
    }

    private fun apkFile(release: UpdateManifest) = File(updatesDir, "hortay-${release.versionCode}.apk")

    private fun partFile(release: UpdateManifest) = File(updatesDir, "hortay-${release.versionCode}.apk.part")

    /** Keeps only the files of the release still on offer ([keep]); the rest are installed or superseded. */
    private fun pruneDownloads(keep: Int?) {
        updatesDir.listFiles().orEmpty().forEach { f ->
            val code = f.name.removePrefix("hortay-").substringBefore('.').toIntOrNull()
            if (code == null || code != keep) f.delete()
        }
    }

    private fun UpdateState.isBusy() =
        this is UpdateState.Downloading || this is UpdateState.Installing || this is UpdateState.Checking

    private companion object {
        const val TAG = "AppUpdater"
        const val HTTP_NOT_FOUND = 404
        const val HTTP_PARTIAL_CONTENT = 206
        const val HTTP_RANGE_NOT_SATISFIABLE = 416
        const val BUFFER_BYTES = 64 * 1024
        const val PROGRESS_STEP_BYTES = 256L * 1024
        const val FREE_SPACE_MARGIN_BYTES = 20L * 1024 * 1024
        const val CONFIRM_SETTLE_MS = 3_000L
        const val MANIFEST_CALL_TIMEOUT_S = 30L

        /** `update.json` is a few hundred bytes; anything this big is not one. */
        const val MAX_MANIFEST_BYTES = 256L * 1024

        /**
         * Installers that own their updates. A GitHub APK installed through one of these (Obtainium,
         * an F-Droid client pointed at IzzyOnDroid, Play) leaves updating to it.
         */
        val STORE_INSTALLERS = setOf(
            "com.android.vending",
            "org.fdroid.fdroid",
            "org.fdroid.basic",
            "com.looker.droidify",
            "com.machiav3lli.fdroid",
            "dev.imranr.obtainium",
            "dev.imranr.obtainium.fdroid",
            "app.accrescent.client",
            "in.sunilpaulmathew.izzyondroid",
        )

        fun installedByStore(context: Context): Boolean = runCatching {
            val pm = context.packageManager
            val installer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                pm.getInstallSourceInfo(context.packageName).installingPackageName
            } else {
                @Suppress("DEPRECATION")
                pm.getInstallerPackageName(context.packageName)
            }
            installer in STORE_INSTALLERS
        }.getOrDefault(false)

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

        /**
         * Both certificate flags on API 28+. Android 9's `getPackageArchiveInfo` collects an
         * archive's certificates only when GET_SIGNATURES is set — with GET_SIGNING_CERTIFICATES
         * alone it returns a null `signingInfo`, which the old fail-open check let through.
         * Before API 28 only GET_SIGNATURES exists (it reads the v2 scheme there as well).
         */
        @Suppress("DEPRECATION")
        val SIGNER_FLAGS = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        } else {
            PackageManager.GET_SIGNATURES
        }

        fun archiveInfo(pm: PackageManager, file: File): PackageInfo? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(file.path, PackageManager.PackageInfoFlags.of(SIGNER_FLAGS.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(file.path, SIGNER_FLAGS)
            }

        fun Context.installedInfo(pm: PackageManager): PackageInfo? = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(SIGNER_FLAGS.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, SIGNER_FLAGS)
            }
        }.getOrNull()

        fun versionCodeOf(info: PackageInfo): Long =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }

        /**
         * SHA-256 of each signing certificate, including rotated-away ones on API 28+. Falls back
         * to the legacy `signatures` when `signingInfo` is missing; empty only when neither is
         * readable (which [UpdatePolicy.signersMatch] treats as a mismatch).
         */
        fun signerDigests(info: PackageInfo?): Set<String> {
            info ?: return emptySet()
            @Suppress("DEPRECATION")
            val certs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val signing = info.signingInfo
                when {
                    signing == null -> info.signatures
                    signing.hasMultipleSigners() -> signing.apkContentsSigners
                    else -> signing.signingCertificateHistory
                }
            } else {
                info.signatures
            }
            if (certs.isNullOrEmpty()) return emptySet()
            return certs.mapTo(mutableSetOf()) { sig ->
                MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
            }
        }
    }

    private fun installedInfo(pm: PackageManager): PackageInfo? = appContext.installedInfo(pm)
}
