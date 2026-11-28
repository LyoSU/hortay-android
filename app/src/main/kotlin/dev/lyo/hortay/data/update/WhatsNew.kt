package dev.lyo.hortay.data.update

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * The changelog bundled into this APK (`assets/whatsnew/`, generated from the fastlane
 * changelogs by `WhatsNewAssetsTask` in app/build.gradle.kts), and when to show it on its own:
 * once after an update, never on a fresh install. Present in every build, F-Droid and Play too.
 */
class WhatsNew(context: Context, private val store: UpdateStore) {

    private val appContext = context.applicationContext

    @Immutable
    data class Notes(val notesVersionCode: Int, val localeTag: String, val text: String) {
        val changelog: Changelog get() = UpdatePolicy.parseNotes(text)
    }

    /** The bundled notes in the reader's language, or null when this build carries none. */
    suspend fun load(preferred: List<Locale>): Notes? = withContext(Dispatchers.IO) {
        runCatching {
            val assets = appContext.assets
            val version = assets.open("$DIR/version.txt").bufferedReader().use { it.readText().trim().toInt() }
            val locales = assets.list(DIR).orEmpty()
                .filter { it.endsWith(".txt") && it != "version.txt" }
                .map { it.removeSuffix(".txt") }
            val locale = UpdatePolicy.pickLocale(locales, preferred) ?: return@runCatching null
            val text = assets.open("$DIR/$locale.txt").bufferedReader().use { it.readText() }.trim()
            Notes(version, locale, text).takeIf { text.isNotEmpty() }
        }.getOrNull()
    }

    /**
     * True when [notes] should open by themselves now. A fresh install records them as seen
     * without showing — there is nothing "new" to someone who just arrived.
     */
    suspend fun shouldAutoShow(notes: Notes, debug: Boolean): Boolean {
        val seen = store.current().whatsNewSeenVersionCode
        val show = UpdatePolicy.shouldAutoShowWhatsNew(
            notesVersionCode = notes.notesVersionCode,
            seenVersionCode = seen,
            upgradedInstall = seen == null && isUpgradedInstall(),
            debug = debug,
        )
        if (!show && seen != notes.notesVersionCode && !debug) store.setWhatsNewSeen(notes.notesVersionCode)
        return show
    }

    suspend fun markSeen(notes: Notes) = store.setWhatsNewSeen(notes.notesVersionCode)

    private fun isUpgradedInstall(): Boolean = runCatching {
        val pm = appContext.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(appContext.packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(appContext.packageName, 0)
        }
        info.lastUpdateTime > info.firstInstallTime
    }.getOrDefault(false)

    private companion object {
        const val DIR = "whatsnew"
    }
}
