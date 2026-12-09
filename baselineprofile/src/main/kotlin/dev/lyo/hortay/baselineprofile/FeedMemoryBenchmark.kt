package dev.lyo.hortay.baselineprofile

import android.os.SystemClock
import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.MemoryUsageMetric
import androidx.benchmark.macro.MemoryUsageMetric.Mode
import androidx.benchmark.macro.MemoryUsageMetric.SubMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Memory of the guest feed, so a regression shows up before a release.
 *
 * - [feedScrollPeak] reports the peak anonymous RSS, Java heap and GPU memory while the
 *   feed scrolls down and back up.
 * - [backgroundAfterScroll] scrolls the same way, sends the app home and waits for the
 *   UI-hidden cache trim, then reports the last sample of anonymous RSS, file RSS, Java heap
 *   and GPU memory: what the app keeps once it is in the background.
 *
 * Only the shipped compilation mode (baseline profile required) is measured: memory is about
 * what users run, and a different compilation mode would only add noise.
 *
 * Uses the same guest journey as [FeedScrollBenchmark] (no Telegram account needed, but the
 * device needs network to load the public channels the first time). The cold start and
 * getting to the feed run in `setupBlock`, outside the measured window. When the feed never
 * shows up the test is skipped through an assumption instead of reporting an empty screen.
 *
 * The numbers are RSS counters from the trace: comparable from run to run on the same
 * device, but not the same as Play's P90 "anonymous RSS + swap" (swap isn't included).
 *
 * Run on a connected device from Android Studio, or through this module's connected
 * Android test task for the benchmark variant filtered to this class.
 *
 * Skipped while `:app:generateBaselineProfile` runs (the plugin enables only the
 * baseline-profile rule there).
 */
@OptIn(ExperimentalMetricApi::class)
@RunWith(AndroidJUnit4::class)
class FeedMemoryBenchmark {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun feedScrollPeak() = measure(
        MemoryUsageMetric(Mode.Max, listOf(SubMetric.RssAnon, SubMetric.HeapSize, SubMetric.Gpu)),
    ) {
        scrollFeed()
    }

    @Test
    fun backgroundAfterScroll() = measure(
        MemoryUsageMetric(
            Mode.Last,
            listOf(SubMetric.RssAnon, SubMetric.RssFile, SubMetric.HeapSize, SubMetric.Gpu),
        ),
    ) {
        scrollFeed()
        pressHome()
        SystemClock.sleep(BACKGROUND_SETTLE_MS)
    }

    private fun measure(
        metric: MemoryUsageMetric,
        block: MacrobenchmarkScope.() -> Unit,
    ) = rule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(metric),
        compilationMode = CompilationMode.Partial(baselineProfileMode = BaselineProfileMode.Require),
        startupMode = StartupMode.COLD,
        iterations = ITERATIONS,
        setupBlock = {
            forceEnglishUi()
            pressHome()
            startActivityAndWait()
            assumeTrue("guest feed did not load (no network?)", reachGuestFeed())
        },
        measureBlock = block,
    )

    private companion object {
        const val ITERATIONS = 5

        /**
         * ProcessLifecycleOwner dispatches ON_STOP about 700 ms after the last activity
         * stops, and the cache trim runs after it; the rest is margin so the last memory
         * sample lands after the trim has settled.
         */
        const val BACKGROUND_SETTLE_MS = 5_000L
    }
}
