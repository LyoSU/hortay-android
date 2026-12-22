package dev.lyo.hortay.data

import android.util.Log
import java.io.File
import java.io.FileOutputStream

/**
 * Deletes TDLib's downloaded files after an account signs out.
 *
 * `logOut` destroys TDLib's database but leaves its files directory: every photo, video and
 * document the account opened stayed on the device, out of reach of TDLib's own storage
 * optimiser, which knows files only through the database.
 *
 * Two steps, because TDLib owns the directory while its client is alive:
 *  1. [request], on the account's `AuthorizationStateLoggingOut`, puts a marker file INSIDE the
 *     directory. TDLib never returns from that state to a signed-in one, not across a restart
 *     either, so the mark is final and a process killed mid-logout still owes the deletion.
 *  2. [detach], before the next client's `SetTdlibParameters` — the previous client is closed
 *     and nothing has opened the directory yet — renames a marked directory aside. A rename,
 *     so the sign-in doesn't wait for gigabytes to go; [deleteDetached] deletes them after.
 *
 * The marker leaves with the directory in that one rename. Kept anywhere else it could outlive
 * the purge and condemn the files of the account that signs in next.
 */
internal class TdlibFilesPurge(filesDirectory: () -> File) {
    private val dir by lazy(filesDirectory)
    private val marker get() = File(dir, MARKER_NAME)

    /** The current client's account is signing out. */
    fun request() {
        runCatching {
            // Nothing was ever downloaded: nothing to delete.
            if (!dir.isDirectory) return
            FileOutputStream(marker).use { it.fd.sync() }
        }.onFailure { Log.w(TAG, "couldn't mark the signed-out account's files", it) }
    }

    /** Call off the main thread, before `SetTdlibParameters`. */
    fun detach() {
        runCatching {
            if (!marker.exists()) return
            if (dir.renameTo(freeTrashName())) return
            // Delete in place instead, and drop the mark whatever is left: the next client
            // is about to use this directory.
            if (!dir.deleteRecursively()) Log.w(TAG, "couldn't delete all of the signed-out account's files")
            marker.delete()
        }.onFailure { Log.w(TAG, "couldn't remove the signed-out account's files", it) }
    }

    /** Deletes what [detach] set aside, now or in an earlier process. Slow: gigabytes at worst. */
    fun deleteDetached() {
        runCatching {
            dir.parentFile?.listFiles { f -> f.name.startsWith(dir.name + TRASH_INFIX) }?.forEach { trash ->
                if (!trash.deleteRecursively()) Log.w(TAG, "couldn't delete ${trash.name}")
            }
        }.onFailure { Log.w(TAG, "couldn't delete the signed-out account's files", it) }
    }

    private fun freeTrashName(): File =
        generateSequence(0) { it + 1 }
            .map { File(dir.parentFile, dir.name + TRASH_INFIX + it) }
            .first { !it.exists() }

    private companion object {
        const val MARKER_NAME = ".signed_out"
        const val TRASH_INFIX = "-trash-"
        const val TAG = "TdlibFilesPurge"
    }
}
