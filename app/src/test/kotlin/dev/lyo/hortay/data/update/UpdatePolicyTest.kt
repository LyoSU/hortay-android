package dev.lyo.hortay.data.update

import dev.lyo.hortay.data.update.UpdatePolicy.AUTO_CHECK_INTERVAL_MS
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale

class UpdatePolicyTest {

    private val now = 1_800_000_000_000L

    @Test
    fun `auto check runs the first time, then after the interval`() {
        assertTrue(UpdatePolicy.isAutoCheckDue(now, lastCheckMs = null, enabled = true))
        assertFalse(UpdatePolicy.isAutoCheckDue(now, now - AUTO_CHECK_INTERVAL_MS + 1, enabled = true))
        assertTrue(UpdatePolicy.isAutoCheckDue(now, now - AUTO_CHECK_INTERVAL_MS, enabled = true))
    }

    @Test
    fun `auto check never runs when switched off`() {
        assertFalse(UpdatePolicy.isAutoCheckDue(now, lastCheckMs = null, enabled = false))
    }

    @Test
    fun `a clock set back before the last check counts as due`() {
        assertTrue(UpdatePolicy.isAutoCheckDue(now, now + 60_000, enabled = true))
    }

    @Test
    fun `sheet opens once per newer version and never for a skipped one`() {
        assertTrue(UpdatePolicy.shouldAutoPrompt(1200, 1100, skipped = null, prompted = null))
        assertFalse(UpdatePolicy.shouldAutoPrompt(1200, 1100, skipped = null, prompted = 1200))
        assertFalse(UpdatePolicy.shouldAutoPrompt(1200, 1100, skipped = 1200, prompted = null))
        assertTrue(UpdatePolicy.shouldAutoPrompt(1300, 1100, skipped = 1200, prompted = 1200))
        assertFalse(UpdatePolicy.shouldAutoPrompt(1100, 1100, skipped = null, prompted = null))
    }

    @Test
    fun `an offered version comes back once a week later, never when skipped`() {
        val week = UpdatePolicy.REPROMPT_AFTER_MS
        assertFalse(UpdatePolicy.shouldAutoPrompt(1200, 1100, null, prompted = 1200, promptedAtMs = now - week + 1, nowMs = now))
        assertTrue(UpdatePolicy.shouldAutoPrompt(1200, 1100, null, prompted = 1200, promptedAtMs = now - week, nowMs = now))
        assertFalse(UpdatePolicy.shouldAutoPrompt(1200, 1100, skipped = 1200, prompted = 1200, promptedAtMs = now - week, nowMs = now))
    }

    @Test
    fun `banner stays after the prompt and goes on skip`() {
        assertTrue(UpdatePolicy.shouldShowBanner(1200, 1100, skipped = null))
        assertFalse(UpdatePolicy.shouldShowBanner(1200, 1100, skipped = 1200))
        assertFalse(UpdatePolicy.shouldShowBanner(1000, 1100, skipped = null))
    }

    @Test
    fun `what's new shows after an update, not on a fresh install or in debug`() {
        assertTrue(UpdatePolicy.shouldAutoShowWhatsNew(1200, seenVersionCode = 1100, upgradedInstall = false, debug = false))
        assertFalse(UpdatePolicy.shouldAutoShowWhatsNew(1200, seenVersionCode = 1200, upgradedInstall = true, debug = false))
        assertFalse(UpdatePolicy.shouldAutoShowWhatsNew(1200, seenVersionCode = null, upgradedInstall = false, debug = false))
        assertTrue(UpdatePolicy.shouldAutoShowWhatsNew(1200, seenVersionCode = null, upgradedInstall = true, debug = false))
        assertFalse(UpdatePolicy.shouldAutoShowWhatsNew(1200, seenVersionCode = 1100, upgradedInstall = true, debug = true))
    }

    @Test
    fun `apk must come over https from this repository's releases`() {
        assertTrue(UpdatePolicy.isTrustedApkUrl("https://github.com/LyoSU/hortay-android/releases/download/v1/hortay-1.apk"))
        assertFalse(UpdatePolicy.isTrustedApkUrl("https://github.com/someone/else/releases/download/v1/x.apk"))
        assertFalse(UpdatePolicy.isTrustedApkUrl("https://github.com/LyoSU/hortay-android/releases/download/../../../evil/x.apk"))
        assertFalse(UpdatePolicy.isTrustedApkUrl("https://objects.githubusercontent.com/x"))
        assertFalse(UpdatePolicy.isTrustedApkUrl("http://github.com/LyoSU/hortay-android/releases/download/v1/x.apk"))
        assertFalse(UpdatePolicy.isTrustedApkUrl("https://github.com.evil.example/LyoSU/hortay-android/releases/download/x.apk"))
        assertFalse(UpdatePolicy.isTrustedApkUrl("not a url"))
        assertTrue(UpdatePolicy.isTrustedPageUrl("https://github.com/LyoSU/hortay-android/releases/tag/v1"))
        assertFalse(UpdatePolicy.isTrustedPageUrl("intent://github.com/LyoSU/hortay-android/"))
    }

    @Test
    fun `encoded dot segments, slashes and backslashes can't leave this repository`() {
        val base = "https://github.com/LyoSU/hortay-android/releases/download/"
        assertFalse(UpdatePolicy.isTrustedApkUrl(base + "%2e%2e/%2e%2e/%2e%2e/other/repo/releases/download/v1/x.apk"))
        assertFalse(UpdatePolicy.isTrustedApkUrl(base + "%2E%2E/%2E%2E/x.apk"))
        assertFalse(UpdatePolicy.isTrustedApkUrl(base + ".%2e/x.apk"))
        assertFalse(UpdatePolicy.isTrustedApkUrl(base + "v1%2f..%2f..%2fx.apk"))
        assertFalse(UpdatePolicy.isTrustedApkUrl(base + "v1%5c..%5cx.apk"))
        assertFalse(UpdatePolicy.isTrustedApkUrl("https://github.com/LyoSU/hortay-android\\..\\..\\evil/releases/download/x.apk"))
        assertFalse(UpdatePolicy.isTrustedApkUrl("https://user@github.com/LyoSU/hortay-android/releases/download/v1/x.apk"))
        assertFalse(UpdatePolicy.isTrustedApkUrl("https://github.com:8443/LyoSU/hortay-android/releases/download/v1/x.apk"))
        assertFalse(UpdatePolicy.isTrustedPageUrl("https://github.com/LyoSU/hortay-android/%2e%2e/other"))
    }

    @Test
    fun `the url fetched is the url that was checked`() {
        val url = UpdatePolicy.trustedApkUrl("https://github.com/LyoSU/hortay-android/releases/download/v1/hortay-1.apk")
        assertEquals("/LyoSU/hortay-android/releases/download/v1/hortay-1.apk", url?.encodedPath)
        assertEquals("github.com", url?.host)
        assertNull(UpdatePolicy.apkDownloadUrl("https://example.com/x.apk", anyHost = false))
        assertEquals("example.com", UpdatePolicy.apkDownloadUrl("http://example.com/x.apk", anyHost = true)?.host)
    }

    @Test
    fun `signer check fails closed when either side can't be read`() {
        assertTrue(UpdatePolicy.signersMatch(setOf("a", "b"), setOf("b")))
        assertFalse(UpdatePolicy.signersMatch(setOf("a"), setOf("c")))
        assertFalse(UpdatePolicy.signersMatch(setOf("a"), emptySet()))
        assertFalse(UpdatePolicy.signersMatch(emptySet(), setOf("a")))
        assertFalse(UpdatePolicy.signersMatch(emptySet(), emptySet()))
    }

    @Test
    fun `manifest with newer schema, higher minSdk or bad hash is unusable`() {
        val ok = manifest()
        assertTrue(UpdatePolicy.isUsable(ok, sdkInt = 34))
        assertFalse(UpdatePolicy.isUsable(ok.copy(schema = 2), sdkInt = 34))
        assertFalse(UpdatePolicy.isUsable(ok.copy(minSdk = 35), sdkInt = 34))
        assertFalse(UpdatePolicy.isUsable(ok.copy(apk = ok.apk.copy(sha256 = "abc")), sdkInt = 34))
        assertFalse(UpdatePolicy.isUsable(ok.copy(apk = ok.apk.copy(sha256 = "z".repeat(64))), sdkInt = 34))
        assertFalse(UpdatePolicy.isUsable(ok.copy(apk = ok.apk.copy(size = 0)), sdkInt = 34))
    }

    @Test
    fun `locale picks exact tag, then language, then en-US`() {
        val available = listOf("en-US", "uk", "pt-BR", "de-DE", "id", "fa")
        assertEquals("pt-BR", UpdatePolicy.pickLocale(available, listOf(Locale.forLanguageTag("pt-BR"))))
        assertEquals("uk", UpdatePolicy.pickLocale(available, listOf(Locale.forLanguageTag("uk-UA"))))
        assertEquals("de-DE", UpdatePolicy.pickLocale(available, listOf(Locale.GERMAN)))
        assertEquals("id", UpdatePolicy.pickLocale(available, listOf(Locale.forLanguageTag("in-ID"))))
        assertEquals("en-US", UpdatePolicy.pickLocale(available, listOf(Locale.JAPANESE)))
        assertEquals("uk", UpdatePolicy.pickLocale(available, listOf(Locale.JAPANESE, Locale.forLanguageTag("uk"))))
        assertNull(UpdatePolicy.pickLocale(emptyList(), listOf(Locale.ENGLISH)))
    }

    @Test
    fun `notes split into lead and bullets, wrapped lines join the item`() {
        val c = UpdatePolicy.parseNotes(
            """
            A calmer release.

            • First change
              continues here
            - Second change
            """.trimIndent(),
        )
        assertEquals("A calmer release.", c.lead)
        assertEquals(listOf("First change continues here", "Second change"), c.items)
        assertTrue(UpdatePolicy.parseNotes("  \n ").isEmpty)
    }

    @Test
    fun `manifest parses and ignores unknown fields`() {
        val m = UpdateManifest.parse(
            """{"schema":1,"versionCode":1200,"versionName":"0.15.0","extra":true,
               "apk":{"url":"https://github.com/a.apk","size":10,"sha256":"${"a".repeat(64)}"},
               "notes":{"en-US":"• x"}}""",
        )
        assertEquals(1200, m.versionCode)
        assertEquals("• x", m.notes["en-US"])
        assertNull(m.releaseUrl)
    }

    private fun manifest() = UpdateManifest(
        versionCode = 1200,
        versionName = "0.15.0",
        apk = UpdateManifest.Apk(url = "https://github.com/LyoSU/hortay-android/releases/download/v0.15.0/hortay-0.15.0.apk", size = 1, sha256 = "a".repeat(64)),
    )

    @Test
    fun `a failed quiet check is not repeated before the retry spacing`() {
        val t = 10_000_000L
        assertTrue(UpdatePolicy.isQuietAttemptAllowed(t, null))
        assertFalse(UpdatePolicy.isQuietAttemptAllowed(t + 1_000, t), "a return to the app moments later")
        assertFalse(UpdatePolicy.isQuietAttemptAllowed(t + UpdatePolicy.QUIET_RETRY_MS - 1, t))
        assertTrue(UpdatePolicy.isQuietAttemptAllowed(t + UpdatePolicy.QUIET_RETRY_MS, t))
        assertTrue(UpdatePolicy.isQuietAttemptAllowed(t - 1, t), "a clock set back does not freeze checks")
    }
}
