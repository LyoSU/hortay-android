package dev.lyo.hortay.data

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Runs the session-start [sync] and, while it leaves [done] false, runs it again each time the
 * connection comes back. Returns once [done] is true, whoever finished it (a pull to refresh
 * runs the same drain).
 *
 * An offline start otherwise kept an undrained chat list for the whole session: nothing else
 * repeats the sync but the reader's own pull. Attempts are tied to reconnects, never to a
 * timer, so a server that keeps refusing isn't asked again until something changed.
 */
internal suspend fun syncUntilDone(
    done: StateFlow<Boolean>,
    connection: StateFlow<ConnectionStatus>,
    sync: suspend () -> Unit,
) = coroutineScope {
    // Counted from before the first attempt: a connection that returns while an attempt is
    // still failing has to earn the next one.
    val reconnects = MutableStateFlow(0)
    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
        connection.map { it == ConnectionStatus.Ready }
            .distinctUntilChanged()
            .drop(1)
            .filter { it }
            .collect { reconnects.update { n -> n + 1 } }
    }
    while (true) {
        val seen = reconnects.value
        sync()
        combine(done, reconnects) { finished, count -> finished || count > seen }.first { it }
        if (done.value) break
    }
    watcher.cancel()
}
