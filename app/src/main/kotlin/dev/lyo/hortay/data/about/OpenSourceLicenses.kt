package dev.lyo.hortay.data.about

import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/** One bundled third-party component. [asset] names its licence text under `assets/licenses/`. */
@Immutable
data class LicensedComponent(val name: String, val license: String, val asset: String)

/**
 * Everything the APK redistributes, with the licence text it ships under. Most of these licences
 * require the text to travel with the binary, so a new native library, font or dependency
 * family gets a row here in the same commit. Names and licence titles are proper nouns and stay
 * untranslated.
 */
object OpenSourceLicenses {
    const val ASSET_DIR = "licenses"

    private const val APACHE = "Apache License 2.0"
    private const val APACHE_TEXT = "apache-2.0.txt"
    private const val GPL3 = "GNU GPL 3.0 or later"
    private const val GPL3_TEXT = "gpl-3.0.txt"
    private const val OFL = "SIL Open Font License 1.1"

    val ALL: ImmutableList<LicensedComponent> = persistentListOf(
        LicensedComponent("Hortay", GPL3, GPL3_TEXT),
        LicensedComponent("TDLib", "Boost Software License 1.0", "boost-1.0.txt"),
        LicensedComponent("OpenSSL", APACHE, APACHE_TEXT),
        LicensedComponent("FFmpeg", "GNU LGPL 2.1 or later", "lgpl-2.1.txt"),
        LicensedComponent("libvpx", "BSD 3-Clause", "libvpx.txt"),
        LicensedComponent("llama.cpp, ggml", "MIT License", "llama-cpp.txt"),
        LicensedComponent("tinyasr", GPL3, GPL3_TEXT),
        LicensedComponent("Silero VAD", "MIT License", "silero-vad.txt"),
        LicensedComponent("JLaTeXMath", "GNU GPL 2.0 or later with linking exception", "jlatexmath.txt"),
        LicensedComponent("Greek fonts for JLaTeXMath", "GNU GPL 2.0", "gpl-2.0.txt"),
        LicensedComponent("AndroidX, Jetpack Compose, Media3", APACHE, APACHE_TEXT),
        LicensedComponent("Kotlin, kotlinx libraries", APACHE, APACHE_TEXT),
        LicensedComponent("OkHttp, Okio", APACHE, APACHE_TEXT),
        LicensedComponent("Coil", APACHE, APACHE_TEXT),
        LicensedComponent("Haze", APACHE, APACHE_TEXT),
        LicensedComponent("Lottie", APACHE, APACHE_TEXT),
        LicensedComponent("SQLDelight", APACHE, APACHE_TEXT),
        LicensedComponent("java-diff-utils", APACHE, APACHE_TEXT),
        LicensedComponent("jsoup", "MIT License", "jsoup.txt"),
        LicensedComponent("Protocol Buffers", "BSD 3-Clause", "protobuf.txt"),
        LicensedComponent("Material Symbols", APACHE, APACHE_TEXT),
        LicensedComponent("Inter", OFL, "inter.txt"),
        LicensedComponent("Plus Jakarta Sans", OFL, "plus-jakarta-sans.txt"),
    )
}
