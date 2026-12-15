package dev.lyo.hortay.data.embed

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.util.Log
import dev.lyo.hortay.BuildConfig
import kotlinx.coroutines.delay

/**
 * Asked before every batch of inference ([LlamaTextEmbedder.embed]): may the phone spend a few
 * seconds of all big cores right now?
 */
fun interface EmbedGate {
    /** Returns when it may; suspends while it should wait; throws [EmbeddingException] when it may not at all. */
    suspend fun awaitAllowed()

    /**
     * True when [awaitAllowed] would refuse right now (battery saver): asked before a model is
     * opened, so a pass that can't run inference doesn't map a few hundred MB for nothing.
     */
    fun refusesNow(): Boolean = false

    companion object {
        val Open = EmbedGate { }
    }
}

/**
 * The device's own signals. Battery saver: no inference — the pass fails over to words, and a
 * pass whose vectors are all kept never asks. Thermal headroom (API 30+, read at most every
 * [THERMAL_CHECK_MS], as the platform rate-limits it) above [THERMAL_PAUSE_HEADROOM]: wait in
 * [THERMAL_CHECK_MS] steps until it cools — the work keeps its place and nothing heats the
 * phone into throttling the UI. Older releases, or a headroom the device can't forecast
 * (NaN), don't pause. Debug builds log a pause, its end and a battery-saver refusal.
 */
class DeviceEmbedGate(context: Context) : EmbedGate {
    private val power = context.applicationContext.getSystemService(PowerManager::class.java)

    @Volatile private var checkedAtMs = 0L
    @Volatile private var lastHeadroom = Float.NaN

    override fun refusesNow(): Boolean = power?.isPowerSaveMode == true

    override suspend fun awaitAllowed() {
        val pm = power ?: return
        var pausedAt = 0L
        while (true) {
            if (pm.isPowerSaveMode) {
                if (BuildConfig.DEBUG) Log.d(LOG_TAG, "battery saver on: no inference, the pass groups by words")
                throw EmbeddingException("battery saver is on")
            }
            if (!tooHot(pm)) {
                if (pausedAt != 0L && BuildConfig.DEBUG) {
                    val s = (android.os.SystemClock.elapsedRealtime() - pausedAt) / 1000
                    Log.d(LOG_TAG, "cooled down after $s s (headroom $lastHeadroom), resuming")
                }
                return
            }
            if (pausedAt == 0L) {
                pausedAt = android.os.SystemClock.elapsedRealtime()
                if (BuildConfig.DEBUG) Log.d(LOG_TAG, "device hot (headroom $lastHeadroom > $THERMAL_PAUSE_HEADROOM), pausing")
            }
            delay(THERMAL_CHECK_MS)
        }
    }

    private fun tooHot(pm: PowerManager): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val now = android.os.SystemClock.elapsedRealtime()
        if (checkedAtMs == 0L || now - checkedAtMs >= THERMAL_CHECK_MS) {
            lastHeadroom = pm.getThermalHeadroom(THERMAL_FORECAST_S)
            checkedAtMs = now
        }
        val h = lastHeadroom
        return !h.isNaN() && h > THERMAL_PAUSE_HEADROOM
    }

    private companion object {
        const val THERMAL_CHECK_MS = 10_000L
        const val THERMAL_FORECAST_S = 10
        const val THERMAL_PAUSE_HEADROOM = 0.85f

        /** Same tag as the engine's own lines: `adb logcat -s Embed` shows passes and pauses together. */
        const val LOG_TAG = "Embed"
    }
}
