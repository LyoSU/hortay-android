package dev.lyo.hortay.ui.media

/**
 * [AudioPlaybackSession]'s hand-over wake hold: keeps the CPU awake through
 * [AudioPlaybackSession.PlaybackHost.setHandOverAwake] while an auto-next / next hand-over
 * runs, from the moment it starts until the next track plays, fails or the hand-over is
 * abandoned.
 *
 * Taken only while the background service is attached ([host] non-null): in the foreground
 * the app's own activity keeps the device from suspending soon enough. Each [hold] returns a
 * token that identifies the latest hand-over; a superseded one's [release] must not let go of
 * the lock its successor took. Main thread only.
 */
internal class HandOverWakeHold(private val host: () -> AudioPlaybackSession.PlaybackHost?) {
    private var held = false
    private var token = 0L

    /** Starts a hand-over's hold; returns the token [release] needs. */
    fun hold(): Long {
        val current = ++token
        val h = host() ?: return current
        if (!held) {
            h.setHandOverAwake(true)
            held = true
        }
        return current
    }

    /** Ends the hold of the hand-over [handOver] names, unless a newer one took it over. */
    fun release(handOver: Long) {
        if (handOver != token || !held) return
        held = false
        host()?.setHandOverAwake(false)
    }

    /** The service went away: it lets its own lock go when it is destroyed. */
    fun onHostDetached() {
        held = false
    }
}
