package dev.lyo.hortay.data.update

import androidx.compose.runtime.Immutable

/** Where the in-app updater stands. One instance at a time, owned by [AppUpdater]. */
@Immutable
sealed interface UpdateState {

    /** No check has finished in this process and nothing is cached. */
    data object Idle : UpdateState

    data object Checking : UpdateState

    data class UpToDate(val checkedAtMs: Long) : UpdateState

    data class Available(override val release: UpdateManifest) : UpdateState

    /**
     * [progress] is 0..1; [downloadedBytes] of `release.apk.size`. [background]: a quiet
     * download on an unmetered network that the reader didn't ask for, so its end is not
     * announced.
     */
    data class Downloading(
        override val release: UpdateManifest,
        val progress: Float,
        val downloadedBytes: Long,
        val background: Boolean = false,
    ) : UpdateState

    /** The APK is on disk and passed the hash and signature checks. */
    data class Ready(override val release: UpdateManifest) : UpdateState

    /** Android needs the reader to allow installs from Hortay first (Settings → Install unknown apps). */
    data class NeedsPermission(override val release: UpdateManifest) : UpdateState

    /** Handed to the system installer; its confirmation dialog is up or the install is running. */
    data class Installing(override val release: UpdateManifest) : UpdateState

    data class Failed(override val release: UpdateManifest?, val error: UpdateError) : UpdateState

    val release: UpdateManifest? get() = null
}

enum class UpdateError {
    /** GitHub unreachable or the download broke off. */
    Network,

    /** The file does not match the manifest's SHA-256 or is not this app. */
    Integrity,

    /** Signed with another key than this install — Android would refuse it anyway. */
    Signature,

    /** Not enough free space for the APK. */
    Storage,

    /** The system installer reported a failure. */
    Install,
}
