package dev.lyo.hortay.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Frame timing of the guest feed scrolling down and back up, with and without the baseline
 * profile. Uses the same guest journey as [BaselineProfileGenerator] (no Telegram account
 * needed, but the device needs network to load the public channels the first time).
 *
 * The cold start and getting to the feed run in `setupBlock`, outside the measured window;
 * only the flings are measured. When the feed never shows up the test is skipped through
 * an assumption instead of reporting frames from an empty screen.
 *
 * Run on a connected device from Android Studio, or through this module's connected
 * Android test task for the benchmark variant filtered to this class.
 */
@RunWith(AndroidJUnit4::class)
class FeedScrollBenchmark {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun scrollNoCompilation() = scroll(CompilationMode.None())

    @Test
    fun scrollBaselineProfile() = scroll(CompilationMode.Partial(baselineProfileMode = BaselineProfileMode.Require))

    private fun scroll(mode: CompilationMode) = rule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = mode,
        startupMode = StartupMode.COLD,
        iterations = ITERATIONS,
        setupBlock = {
            forceEnglishUi()
            pressHome()
            startActivityAndWait()
            assumeTrue("guest feed did not load (no network?)", reachGuestFeed())
        },
    ) {
        // A run that didn't scroll the feed measured nothing worth keeping.
        check(scrollFeed()) { "the feed did not scroll" }
    }

    private companion object {
        const val ITERATIONS = 5
    }
}
