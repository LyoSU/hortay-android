package dev.lyo.hortay.data.stories

import androidx.compose.runtime.Immutable
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import dev.lyo.hortay.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The reader's last break from the app: from when it left the foreground ([startMs]) to
 * when it came back ([endMs]). "While you were away · 9 h" reads [durationMs].
 */
@Immutable
data class StoryBreak(val startMs: Long, val endMs: Long) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

/** A gap shorter than this (a share sheet, a quick look at another app) isn't a break. */
internal const val STORY_BREAK_MIN_MS = 30L * 60 * 1000

/**
 * The break the app is coming back from at [nowMs], given the stored marks: when it last
 * left the foreground ([lastSeenMs]) and the last real break ([storedStart] – [storedEnd]).
 *
 * A gap of at least [STORY_BREAK_MIN_MS] starts a new break. A shorter one keeps the previous
 * break, so stepping out to a share sheet in the middle of reading the digest doesn't turn
 * "while you were away · 9 h" into "· 2 min". A clock set back (negative gap) is a short gap.
 * Null before the app has ever left the foreground.
 */
internal fun resolveStoryBreak(nowMs: Long, lastSeenMs: Long, storedStart: Long, storedEnd: Long): StoryBreak? {
    if (lastSeenMs <= 0L) return null
    val gap = nowMs - lastSeenMs
    if (gap >= STORY_BREAK_MIN_MS) return StoryBreak(lastSeenMs, nowMs)
    return if (storedStart > 0L && storedEnd >= storedStart) StoryBreak(storedStart, storedEnd) else null
}

/**
 * Where "while you were away" starts. Observes the process lifecycle
 * (`ProcessLifecycleOwner`): leaving the foreground stores the time, coming back resolves the
 * break ([resolveStoryBreak]) and publishes it in [current].
 *
 * Why the foreground and not the read cursors: a read cursor also moves when the reader
 * reads in Telegram's own app (`UpdateChatReadInbox`), moves per chat, and moves on every
 * dwell — none of which says when the reader was last HERE. The foreground edge is one
 * local, monotonic event per visit, costs one DataStore write, and survives process death.
 * It is device state, not account state: it says when the reader last looked at the app,
 * so a logout leaves it alone.
 *
 * Both edges run in [scope] under one mutex, so a quick stop → start can't read the marks
 * before the stop has written them.
 */
class StoryBreakTracker(
    private val settings: SettingsStore,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) : DefaultLifecycleObserver {

    private val mutex = Mutex()
    private val _current = MutableStateFlow<StoryBreak?>(null)

    /** The break the current visit came back from; null until resolved, or before any break. */
    val current: StateFlow<StoryBreak?> = _current.asStateFlow()

    override fun onStart(owner: LifecycleOwner) {
        val now = clock()
        scope.launch {
            mutex.withLock {
                val (lastSeen, storedStart, storedEnd) = settings.storiesBreakMarks()
                val resolved = resolveStoryBreak(now, lastSeen, storedStart, storedEnd)
                if (resolved != null && (resolved.startMs != storedStart || resolved.endMs != storedEnd)) {
                    settings.setStoriesBreak(resolved.startMs, resolved.endMs)
                }
                _current.value = resolved
            }
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        val now = clock()
        scope.launch { mutex.withLock { settings.setStoriesLastSeenAt(now) } }
    }
}
