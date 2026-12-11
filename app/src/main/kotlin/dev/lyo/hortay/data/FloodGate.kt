package dev.lyo.hortay.data

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The global FLOOD_WAIT gate [TdClient] puts in front of every networked request.
 *
 * Holds the monotonic-ms deadline until which all outbound TDLib calls must back off. Armed
 * by [register] whenever the server returns a `420 FLOOD_WAIT_<n>` (or "Too Many Requests:
 * retry after N") error — Telegram's per-method rate limit. Without honoring this, the next
 * refresh storm would compound the breach and earn a longer sanction (Telegram escalates:
 * 10s → 60s → minutes → an api_id lock).
 *
 * One global gate (vs per-method tracking) is intentional for a read-only client: we
 * generate light traffic anyway, and a single suspended sleep is far simpler than threading
 * per-method state through every callsite.
 *
 * Exposed as a [StateFlow] ([untilMs]) so [ui.main.ConnectionBanner] can surface the
 * throttle to the user when it stretches long enough to feel like the app is frozen — silent
 * multi-second sleeps were the worst part of the previous experience. [update] with a `max`
 * semantics ensures concurrent flood responses can only push the deadline further, never
 * pull it back.
 *
 * Timebase: [nowMs], in production [SystemClock.elapsedRealtime], NOT wall-clock. The
 * deadline is an in-memory interval, and a wall-clock jump (NTP sync, manual time/zone
 * change) would otherwise stretch the gate by hours or release it early into an active
 * sanction. Consumers compare against `SystemClock.elapsedRealtime()`; `0` means "no gate".
 * The clock is injectable so JVM tests can drive it from virtual time; [log] keeps
 * `android.util.Log` out of this class for the same reason.
 */
class FloodGate(
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val log: (String) -> Unit = {},
) {
    private val _untilMs = MutableStateFlow(0L)

    /** The current deadline in [nowMs]'s timebase; `0` (or any past value) means open. */
    val untilMs: StateFlow<Long> = _untilMs.asStateFlow()

    /** True when a request sent right now would not have to wait. */
    fun isOpen(): Boolean = _untilMs.value <= nowMs()

    /**
     * Suspend until the deadline is in the past. Returns at once when the gate is open.
     * Cancellable; a cancelled waiter leaves the gate untouched.
     */
    suspend fun await() {
        // Loop, not single-shot: a concurrent 420/429 landing DURING our delay
        // pushes [_untilMs] further out (via `update { max(...) }` in
        // [register]). Reading the deadline only once would let this send
        // fire the instant the original sleep elapses — straight into the extended
        // flood window, earning another sanction. Re-read after each delay and keep
        // sleeping until the deadline is truly in the past. Same rationale as
        // [WebTelegramClient.awaitGate].
        //
        // Waits on the deadline flow, not a bare `delay`: when the deadline is RESET (the
        // `AuthorizationStateClosed` branch zeroes it for the fresh client) every waiter
        // must wake at once. A fixed sleep kept sends — and anything holding a lock around
        // them, like `PostsRepository.refresh` under its mutex, which logout cleanup takes
        // next — parked for the rest of a sanction that no longer applies.
        while (true) {
            val until = _untilMs.value
            val now = nowMs()
            if (until <= now) return
            log("FLOOD_WAIT throttle: sleeping ${(until - now) / 1000}s before next send")
            withTimeoutOrNull(until - now) { _untilMs.first { it != until } }
        }
    }

    /**
     * [await], THEN call [build] and return its result with the gate still open — for a
     * request whose arguments must reflect state at dispatch time, not at the start of a
     * minutes-long wait ([TdSender.sendBuilt]). If a 420 / 429 re-armed the gate while [build]
     * ran, its result is dropped and the loop waits again and rebuilds: dispatching it would
     * walk into the new flood window. [build] may throw to abort.
     */
    suspend fun <R> awaitThenBuild(build: () -> R): R {
        while (true) {
            await()
            val built = build()
            if (isOpen()) return built
        }
    }

    /**
     * Push the flood deadline forward from a 420 / 429 error [message]. Called from BOTH the
     * TDLib result callback (JNI worker thread, no coroutine context) and [TdClient.send]'s
     * catch, so it must stay thread-safe and non-suspending: only the CAS `update` below
     * touches shared state. Re-registering the same error is a no-op through the `max`.
     * Messages without a parseable positive second count are ignored.
     */
    fun register(message: String) {
        // TDLib formats the error a couple of ways depending on origin: the legacy
        // MTProto layer hands back "FLOOD_WAIT_42"; the newer translated layer uses
        // "Too Many Requests: retry after 42". Pinning to those two prefixes is
        // safer than the previous bare `\d+` scan, which would happily parse a
        // stray number out of any unrelated message text.
        val seconds = parseSeconds(message) ?: return
        if (seconds <= 0) return
        // Cap at FLOOD_WAIT_CAP_SECONDS as a safety belt — Telegram occasionally
        // returns absurd values (hours, days) that would freeze the app entirely.
        // Capping at 5 minutes preserves the throttle's intent (slow down) while
        // letting a stuck client recover via app restart in the worst case.
        val capped = seconds.coerceAtMost(FLOOD_WAIT_CAP_SECONDS)
        val deadline = nowMs() + capped * 1000L
        _untilMs.update { existing -> maxOf(existing, deadline) }
        log("FLOOD_WAIT registered: $message → throttle for ${capped}s")
    }

    /**
     * Drop the deadline and wake every [await]er at once. Used when the native client that
     * earned the sanction is gone (see the `AuthorizationStateClosed` branch in [TdClient]).
     */
    fun reset() {
        _untilMs.value = 0L
    }

    companion object {
        // Telegram's per-method rate-limit error codes. TDLib reports two distinct
        // codes depending on which protocol layer answered: 420 (legacy MTProto,
        // "FLOOD_WAIT_42") and 429 (newer translation, "Too Many Requests:
        // retry after 42"). Both observed in the field — treat as equivalent.
        fun isFloodWaitCode(code: Int): Boolean = code == 420 || code == 429

        // Shared with [register] and [TdClient.parseFloodWaitSeconds]; matches
        // both TDLib formats — "FLOOD_WAIT_<n>" (420 / MTProto) and "retry after
        // <n>" (429 / translated layer; the verbose form is "Too Many Requests:
        // retry after <n>").
        private val FLOOD_WAIT_SECONDS_RX =
            Regex("(?:FLOOD_WAIT_|retry after )(\\d+)")

        /** Seconds carried by a flood-wait error message, or null when it carries none. */
        fun parseSeconds(message: String): Long? =
            FLOOD_WAIT_SECONDS_RX.find(message)?.groupValues?.get(1)?.toLongOrNull()

        // Safety cap on flood-wait throttling. Telegram very occasionally returns
        // multi-hour or multi-day deadlines (typically after egregious abuse). For an
        // interactive client, sleeping that long is worse than failing visibly, so we
        // cap and let a failure path surface to the user.
        const val FLOOD_WAIT_CAP_SECONDS = 300L
    }
}
