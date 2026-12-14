package dev.lyo.hortay.data

import android.util.Log
import java.io.File
import java.io.FileOutputStream

/**
 * Durable record that a logout's per-account wipe was requested and has not finished yet.
 *
 * [LogoutBarrier] alone is in-memory: TDLib reports `AuthorizationStateLoggingOut`, deletes
 * its own database, and the app's `session.onEnd` hooks (archive purge, followed channels,
 * timeline snapshot, story memory …) run afterwards, asynchronously. A process killed in that
 * window — swiped from Recents, OOM, a crash in an unrelated hook — used to leave the
 * previous account's archive rows and other session state on disk with no record that they
 * were due for deletion; the next process started clean on the phone form and showed them to
 * whoever signed in next (the archive has no account column).
 *
 * The marker is written synchronously when the logout is requested ([set], before the logout
 * signal goes out) and removed only once every requested wipe completed ([clear]). On the next
 * process start [AccountSession.bind] finds it and runs the full session end again before the
 * next account can reach `AuthStage.Ready` (see [LogoutBarrier.recoverPending]).
 *
 * It can only ever cover the account that logged out: the wipe it re-runs happens before the
 * next account's `Ready` (the barrier holds it), so the new account has written nothing yet.
 * The one exception is the barrier's 15 s cap — a wipe still unfinished after it lets the next
 * account start; if the process then dies too, the next start wipes that account's
 * session-scoped state as well. Accepted: over-wiping is recoverable, leaking another
 * account's archive is not.
 */
interface LogoutCleanupMarker {
    fun isSet(): Boolean
    fun set()
    fun clear()
}

/**
 * [LogoutCleanupMarker] as an empty file. [file] is resolved lazily: the first access to
 * `Context.noBackupFilesDir` may create the directory, which must not happen on the main
 * thread during graph construction. `noBackupFilesDir` — never part of a backup or a
 * device-to-device transfer, so a restored copy can't carry a stale obligation to a new phone.
 *
 * Every operation swallows IO errors (logged): a marker that can't be written degrades to the
 * old in-memory-only behaviour instead of breaking logout.
 */
class FileLogoutCleanupMarker(file: () -> File) : LogoutCleanupMarker {
    private val file by lazy(file)

    override fun isSet(): Boolean = runCatching { file.exists() }.getOrDefault(false)

    override fun set() {
        runCatching {
            // fsync so the obligation survives a power loss right after the logout tap, not
            // only a process kill.
            FileOutputStream(file).use { it.fd.sync() }
        }.onFailure { Log.w(TAG, "couldn't write the logout cleanup marker", it) }
    }

    override fun clear() {
        runCatching { if (file.exists() && !file.delete()) Log.w(TAG, "couldn't delete the logout cleanup marker") }
            .onFailure { Log.w(TAG, "couldn't delete the logout cleanup marker", it) }
    }

    companion object {
        const val FILE_NAME = "logout_cleanup_pending"
        private const val TAG = "LogoutCleanupMarker"
    }
}
