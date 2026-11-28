package dev.lyo.hortay.data.update

import androidx.compose.runtime.Immutable
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * `update.json`, attached to every GitHub release (and the rolling `beta` pre-release) by
 * `scripts/release/make-update-manifest.py`. Unsigned on purpose: the APK it points at is
 * checked against [Apk.sha256] AND against this install's signing certificate before it is
 * handed to the system installer, and Android itself refuses an update signed by another key.
 *
 * Unknown fields are ignored, so a newer schema never breaks an older app; [schema] only bumps
 * for a change an old app must not misread.
 */
@Immutable
@Serializable
data class UpdateManifest(
    val schema: Int = 1,
    val versionCode: Int,
    val versionName: String,
    /** ISO-8601 instant the release was cut, for "2 days ago". Optional. */
    val publishedAt: String? = null,
    val minSdk: Int = 26,
    val apk: Apk,
    /** Changelog per fastlane locale directory name (`en-US`, `uk`, `pt-BR`, …), plain text. */
    val notes: Map<String, String> = emptyMap(),
    /** Human-readable release page, opened from the sheet's overflow. */
    val releaseUrl: String? = null,
) {
    @Immutable
    @Serializable
    data class Apk(
        val url: String,
        val size: Long,
        @SerialName("sha256") val sha256: String,
    )

    companion object {
        const val SUPPORTED_SCHEMA = 1

        internal val json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }

        fun parse(text: String): UpdateManifest = json.decodeFromString(serializer(), text)
    }
}
