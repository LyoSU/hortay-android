package dev.lyo.hortay.ui.media

/**
 * Which borrowed video surface shows a track's picture — the pure bookkeeping behind
 * [AudioPlaybackSession.attachVideoSurface] / [AudioPlaybackSession.detachVideoSurface].
 *
 * One track can be on screen in more than one bubble at once (the feed card and the comments
 * anchor of the same round video). Each bubble attaches its own surface; the most recently
 * attached one for a key wins, and detaching it hands the picture back to the previous one
 * instead of leaving the track faceless. Detaching a surface that isn't the winner changes
 * nothing for the winner. Surfaces are compared by identity. Main thread only.
 */
internal class VideoSurfaceRegistry<T : Any> {
    private val entries = ArrayList<Pair<Int, T>>()

    /** [surface] now shows track [key]; re-attaching moves it to the top. */
    fun attach(key: Int, surface: T) {
        entries.removeAll { it.second === surface }
        entries += key to surface
    }

    /** [surface] left composition. Unknown surfaces are ignored. */
    fun detach(surface: T) {
        entries.removeAll { it.second === surface }
    }

    /** The surface that should show track [key], or `null` when none is attached for it. */
    fun surfaceFor(key: Int?): T? {
        if (key == null) return null
        return entries.lastOrNull { it.first == key }?.second
    }
}
