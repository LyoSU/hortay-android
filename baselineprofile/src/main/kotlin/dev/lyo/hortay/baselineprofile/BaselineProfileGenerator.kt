package dev.lyo.hortay.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Generates the AOT baseline profile shipped with release builds.
 *
 * The macrobenchmark runtime launches the app fresh, lets us drive a representative
 * scenario, then captures the JIT-hottest classes/methods and writes them as a
 * baseline profile. AGP picks the result up via the `baselineProfile {}` configuration
 * in `app/build.gradle.kts` and bundles it into the APK; `androidx.profileinstaller`
 * then applies it to ART's compilation database so the same code paths run AOT-compiled
 * from the very first cold launch on a user's device.
 *
 * Two scenarios:
 *  - [generate]: cold start to "first useful frame" — `Application.onCreate`, `AppGraph`
 *    wiring, TDLib JNI startup, Compose first composition and the first render of the auth
 *    screen, the guest feed or the signed-in timeline. The ONLY scenario flagged
 *    `includeInStartupProfile`, so the startup profile (dex layout) stays limited to the
 *    launch path.
 *  - [generateGuestJourneys]: the screens a reader spends time in — the feed scrolling, a
 *    channel, a post with its comments, the media viewer — driven through guest mode, so
 *    no Telegram credentials are needed on the profiling device (see GuestJourney.kt).
 *    Each step is skipped when its screen does not show up (no network, changed label).
 *    Feeds the baseline profile only.
 *
 * **Run this manually** when you want to refresh the profile:
 *
 * ```
 * ./gradlew :app:generateBaselineProfile
 * ```
 *
 * which orchestrates the benchmark run on the connected device. The resulting
 * profile lands in `app/src/main/generated/baselineProfiles/` and should be
 * checked into version control.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generate() {
        rule.collect(
            packageName = PACKAGE,
            includeInStartupProfile = true,
        ) {
            // Cold start. `pressHome()` first ensures we're at a known starting
            // surface (no leftover task), then `startActivityAndWait` launches our
            // MainActivity and blocks until it reports its first rendered frame.
            // That window is exactly what we want AOT-compiled.
            pressHome()
            startActivityAndWait()
        }
    }

    @Test
    fun generateGuestJourneys() {
        rule.collect(
            packageName = PACKAGE,
            includeInStartupProfile = false,
        ) {
            forceEnglishUi()
            pressHome()
            startActivityAndWait()
            if (!reachGuestFeed()) return@collect
            scrollFeed()
            openPostAndBack()
            openMediaViewerAndBack()
            openChannelAndBack()
            scrollFeed()
        }
    }

    private companion object {
        const val PACKAGE = TARGET_PACKAGE
    }
}
