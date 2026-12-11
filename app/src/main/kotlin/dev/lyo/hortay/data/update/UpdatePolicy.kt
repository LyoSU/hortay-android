package dev.lyo.hortay.data.update

import androidx.compose.runtime.Immutable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

/**
 * Pure decisions behind the in-app updater, kept apart from Android so each gate is
 * unit-tested ([UpdatePolicyTest]).
 */
object UpdatePolicy {

    /** Background check cadence while the app is in use. Telegram's own APK build checks about as often. */
    const val AUTO_CHECK_INTERVAL_MS: Long = 6L * 60 * 60 * 1000

    /**
     * Repository whose releases an APK and release page may come from. Downloads redirect to
     * GitHub's CDN, but only after OkHttp has left this URL, so the manifest itself must name it.
     */
    const val REPO_PATH = "/LyoSU/hortay-android/"

    /** A version already offered once comes back by itself after this long, once. */
    const val REPROMPT_AFTER_MS: Long = 7L * 24 * 60 * 60 * 1000

    /** Locale every changelog is written in first; the fallback when the reader's language is missing. */
    const val FALLBACK_LOCALE = "en-US"

    fun isNewer(remoteVersionCode: Int, installedVersionCode: Int): Boolean = remoteVersionCode > installedVersionCode

    /**
     * Whether a quiet background check is due. A clock set back before the last check counts
     * as due, so a wrong clock never silences the updater for good.
     */
    /** Spacing between quiet checks that did not succeed; only success moves `lastCheckMs`. */
    const val QUIET_RETRY_MS: Long = 60L * 60 * 1000

    /**
     * Whether a quiet check may go out now, given the last quiet ATTEMPT (null: none this
     * process). A failed check stores nothing, so without this every return to the app
     * while GitHub or the proxy was down sent another request.
     */
    fun isQuietAttemptAllowed(nowMs: Long, lastAttemptMs: Long?): Boolean {
        if (lastAttemptMs == null) return true
        return nowMs - lastAttemptMs >= QUIET_RETRY_MS || nowMs < lastAttemptMs
    }

    fun isAutoCheckDue(nowMs: Long, lastCheckMs: Long?, enabled: Boolean): Boolean {
        if (!enabled) return false
        if (lastCheckMs == null) return true
        return nowMs - lastCheckMs >= AUTO_CHECK_INTERVAL_MS || nowMs < lastCheckMs
    }

    /**
     * The update sheet opens on its own once per version, and once more a week later if the
     * reader still hasn't updated ("Later" means later, not never); never for a skipped version.
     */
    fun shouldAutoPrompt(
        remoteVersionCode: Int,
        installedVersionCode: Int,
        skipped: Int?,
        prompted: Int?,
        promptedAtMs: Long? = null,
        nowMs: Long = 0,
    ): Boolean {
        if (!isNewer(remoteVersionCode, installedVersionCode) || remoteVersionCode == skipped) return false
        if (remoteVersionCode != prompted) return true
        // promptedAtMs is reset on the re-prompt, so this fires once per week at most.
        return promptedAtMs != null && nowMs - promptedAtMs >= REPROMPT_AFTER_MS
    }

    /** The persistent "Update" banner stays until the update is installed or this version is skipped. */
    fun shouldShowBanner(remoteVersionCode: Int, installedVersionCode: Int, skipped: Int?): Boolean =
        isNewer(remoteVersionCode, installedVersionCode) && remoteVersionCode != skipped

    /**
     * "What's new" opens by itself once per changelog, after an update. [seenVersionCode] is
     * the changelog last shown (null: never recorded); [upgradedInstall] tells an existing
     * install that predates this feature from a fresh one. Debug builds never auto-show.
     */
    fun shouldAutoShowWhatsNew(notesVersionCode: Int, seenVersionCode: Int?, upgradedInstall: Boolean, debug: Boolean): Boolean {
        if (debug) return false
        if (seenVersionCode == null) return upgradedInstall
        return notesVersionCode > seenVersionCode
    }

    /** Rejects a manifest this build cannot use: newer schema, higher minSdk, or an APK from elsewhere. */
    fun isUsable(manifest: UpdateManifest, sdkInt: Int, anyHost: Boolean = false): Boolean {
        if (manifest.schema > UpdateManifest.SUPPORTED_SCHEMA) return false
        if (manifest.minSdk > sdkInt) return false
        if (manifest.apk.size <= 0 || !SHA256_HEX.matches(manifest.apk.sha256)) return false
        // [anyHost]: debug builds testing against a local manifest (see app/build.gradle.kts).
        return anyHost || isTrustedApkUrl(manifest.apk.url)
    }

    /** An APK attached to one of this repository's releases, over https. */
    fun isTrustedApkUrl(url: String): Boolean = trustedApkUrl(url) != null

    /**
     * [url] parsed by OkHttp — the parser that issues the download — when it is an APK of this
     * repository's releases; null otherwise. The download fetches exactly this [HttpUrl], so the
     * address that was checked is the address that is requested.
     */
    fun trustedApkUrl(url: String): HttpUrl? = repoUrl(url, "releases/download/")

    /**
     * The URL the APK download requests: [trustedApkUrl], or with [anyHost] (debug builds against
     * a local manifest) any http(s) URL OkHttp can parse.
     */
    fun apkDownloadUrl(url: String, anyHost: Boolean): HttpUrl? =
        if (anyHost) url.toHttpUrlOrNull() else trustedApkUrl(url)

    /** The release page the sheet links to: this repository on github.com, over https. */
    fun isTrustedPageUrl(url: String): Boolean = repoUrl(url, "") != null

    /**
     * Checked with OkHttp's [HttpUrl], not `java.net.URI`: `URI.normalize()` leaves
     * percent-encoded dot segments (`%2e%2e`) alone, while OkHttp (and browsers) resolve them,
     * so `…/hortay-android/releases/download/%2e%2e/%2e%2e/%2e%2e/other/repo/…` passed the
     * prefix check here and fetched another repository's file. On top of OkHttp's resolution,
     * any encoded dot, slash or backslash and any raw backslash is refused outright: GitHub or
     * a browser opening the page may decode them differently than this check did.
     */
    private fun repoUrl(url: String, under: String): HttpUrl? {
        if (url.contains('\\') || ENCODED_PATH_TRICKS.containsMatchIn(url)) return null
        val parsed = url.toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "https" || parsed.host != "github.com" || parsed.port != HTTPS_PORT) return null
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
        if (parsed.pathSegments.any { it == "." || it == ".." }) return null
        return parsed.takeIf { it.encodedPath.startsWith(REPO_PATH + under, ignoreCase = true) }
    }

    /**
     * Pre-install signer check of a downloaded APK against this install. Fails closed: when
     * either side's signing certificates can't be read the archive is refused (Android would
     * enforce the match at install too, but by then the reader has already been asked to
     * confirm an APK nobody verified).
     */
    fun signersMatch(installed: Set<String>, archive: Set<String>): Boolean =
        installed.isNotEmpty() && archive.isNotEmpty() && installed.any { it in archive }

    /**
     * Picks the changelog locale for a reader whose languages are [preferred] (most wanted
     * first) out of the fastlane directory names in [available]. Exact tag first (`pt-BR`),
     * then the bare language (`uk` for `uk-UA`, `de-DE` for `de`), then [FALLBACK_LOCALE].
     */
    fun pickLocale(available: Collection<String>, preferred: List<Locale>): String? {
        if (available.isEmpty()) return null
        for (locale in preferred) {
            val tag = locale.toLanguageTag()
            available.firstOrNull { it.equals(tag, ignoreCase = true) }?.let { return it }
            val language = normalizeLanguage(locale.language)
            available.firstOrNull { normalizeLanguage(it.substringBefore('-')) == language }?.let { return it }
        }
        return available.firstOrNull { it == FALLBACK_LOCALE } ?: available.sorted().first()
    }

    /** Java keeps legacy ISO codes on some API levels (`in` for Indonesian, `iw` for Hebrew). */
    private fun normalizeLanguage(code: String): String = when (val c = code.lowercase()) {
        "in" -> "id"
        "iw" -> "he"
        "ji" -> "yi"
        else -> c
    }

    /**
     * Splits a plain-text changelog into an optional lead sentence and bullet items. Bullets
     * start with `•`, `-`, `*` or `–`; any other non-blank line before the first bullet is the
     * lead, and a non-bullet line after one continues the previous item.
     */
    fun parseNotes(text: String): Changelog {
        val lead = StringBuilder()
        val items = mutableListOf<StringBuilder>()
        text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
            val bullet = BULLETS.firstOrNull { line.startsWith(it) }
            when {
                bullet != null -> items += StringBuilder(line.removePrefix(bullet).trim())
                items.isNotEmpty() -> items.last().append(' ').append(line)
                else -> lead.append(if (lead.isEmpty()) line else " $line")
            }
        }
        return Changelog(
            lead = lead.toString().ifEmpty { null },
            items = items.map { it.toString() }.filter { it.isNotEmpty() },
        )
    }

    private const val HTTPS_PORT = 443
    private val ENCODED_PATH_TRICKS = Regex("%(2e|2f|5c)", RegexOption.IGNORE_CASE)
    private val BULLETS = listOf("•", "- ", "* ", "– ", "— ")
    private val SHA256_HEX = Regex("^[0-9a-fA-F]{64}$")
}

/** A changelog laid out for the UI: an optional lead sentence, then one row per change. */
@Immutable
data class Changelog(val lead: String?, val items: List<String>) {
    val isEmpty: Boolean get() = lead == null && items.isEmpty()
}
