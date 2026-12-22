package dev.lyo.hortay.data.update

import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * Fetches a release's APK into a file and checks its size and SHA-256 against the manifest.
 * A broken-off transfer keeps its partial file, and the next [fetch] resumes it. Knows nothing
 * of the state machine, the package or its signer: those are [AppUpdater]'s.
 */
internal class ApkDownload(
    private val http: () -> OkHttpClient,
    /** Debug builds testing against a local manifest; see [UpdatePolicy.apkDownloadUrl]. */
    private val anyHost: Boolean,
    private val usableSpace: (File) -> Long = File::getUsableSpace,
) {
    /**
     * Null once [target] holds the APK, otherwise why it was refused. [part] collects the bytes
     * until they pass; [onProgress] gets the bytes had so far. Call on an IO dispatcher.
     *
     * @throws IOException when the transfer failed or was cut off; what arrived stays in [part].
     */
    @OptIn(InternalCoroutinesApi::class)
    suspend fun fetch(apk: UpdateManifest.Apk, target: File, part: File, onProgress: (Long) -> Unit): UpdateError? {
        val dir = target.parentFile?.also { it.mkdirs() } ?: return UpdateError.Storage
        val size = apk.size
        if (target.isFile && target.length() == size && sha256(target).equals(apk.sha256, ignoreCase = true)) return null
        var have = if (part.isFile) part.length() else 0L
        if (have > size) {
            part.delete()
            have = 0
        }
        if (usableSpace(dir) < size - have + FREE_SPACE_MARGIN_BYTES) return UpdateError.Storage
        onProgress(have)

        // The URL OkHttp requests is the one the trust check parsed (see UpdatePolicy.repoUrl).
        val url = UpdatePolicy.apkDownloadUrl(apk.url, anyHost) ?: return UpdateError.Integrity
        val digest = MessageDigest.getInstance("SHA-256")
        val request = Request.Builder().url(url)
            // Byte ranges must refer to the file itself, never to a compressed transfer of it.
            .header("Accept-Encoding", "identity")
            .apply { if (have > 0) header("Range", "bytes=$have-") }
            .build()
        val call = http().newCall(request)
        // onCancelling: the reader's cancel must abort the blocking read at once. A plain
        // completion handler runs only once the job has COMPLETED — which a job parked in
        // input.read() never does until the whole APK has streamed in.
        val cancelHook = currentCoroutineContext().job.invokeOnCompletion(onCancelling = true) { call.cancel() }
        try {
            downloadInto(call, part, digest, have, size, onProgress)?.let { return it }
        } finally {
            cancelHook.dispose()
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        if (!hash.equals(apk.sha256, ignoreCase = true)) {
            part.delete()
            return UpdateError.Integrity
        }
        target.delete()
        return if (part.renameTo(target)) null else UpdateError.Storage
    }

    /** Streams [call]'s body into [part] (resuming after [haveBefore] bytes); null when complete. */
    private suspend fun downloadInto(
        call: Call,
        part: File,
        digest: MessageDigest,
        haveBefore: Long,
        size: Long,
        onProgress: (Long) -> Unit,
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
                            onProgress(read)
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

    companion object {
        private const val HTTP_PARTIAL_CONTENT = 206
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416
        private const val BUFFER_BYTES = 64 * 1024
        private const val PROGRESS_STEP_BYTES = 256L * 1024
        internal const val FREE_SPACE_MARGIN_BYTES = 20L * 1024 * 1024

        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            hashInto(digest, file)
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        private fun hashInto(digest: MessageDigest, file: File) {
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
