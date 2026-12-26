package dev.lyo.hortay.data

/** The device's default network: its handle (null = no network) and coarse type. */
internal data class NetworkSnapshot(val handle: Long?, val type: HortayNetworkType) {
    companion object {
        val NONE = NetworkSnapshot(handle = null, type = HortayNetworkType.None)
    }
}

/**
 * Decides when TDLib needs `setNetworkType`. The call is not idempotent: TDLib reopens every
 * network connection on each one, even when the type is unchanged, so it goes out only when
 *  - the default network itself or its type differs from what TDLib was last told, or
 *  - the app comes back after at least [STALE_AFTER_MS] in the background: a socket can die
 *    silently under Doze or a NAT timeout, and with invisible reading on nothing else makes
 *    TDLib probe it quickly.
 *
 * Pure bookkeeping, no Android types; the caller serialises the calls.
 */
internal class NetworkPushGate {
    @Volatile private var pushed: NetworkSnapshot? = null
    @Volatile private var backgroundSinceMs: Long? = null

    fun onBackground(nowMs: Long) {
        backgroundSinceMs = nowMs
    }

    fun needsPush(current: NetworkSnapshot, resumed: Boolean, nowMs: Long): Boolean {
        if (current != pushed) return true
        val since = backgroundSinceMs ?: return false
        return resumed && nowMs - since >= STALE_AFTER_MS
    }

    fun onPushed(snapshot: NetworkSnapshot) {
        pushed = snapshot
        backgroundSinceMs = null
    }

    /** The TDLib client went away: the next one has been told nothing. */
    fun reset() {
        pushed = null
    }

    companion object {
        const val STALE_AFTER_MS = 60_000L
    }
}
