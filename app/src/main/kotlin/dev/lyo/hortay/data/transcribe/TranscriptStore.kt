package dev.lyo.hortay.data.transcribe

import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * In-memory transcripts and in-flight states per message, bounded to [MAX_ENTRIES] by recency
 * of the last write. Session-scoped: [clear] runs from `AppGraph.session.onEnd("transcripts")`.
 * Nothing is persisted — a transcript is cheap to redo and never leaves the process.
 *
 * Entries that are still [TranscriptionState.Working] are never evicted (their job would write
 * back into a key the map forgot); only settled ones count against the bound.
 */
class TranscriptStore {
    private val _states = MutableStateFlow<PersistentMap<TranscriptKey, TranscriptionState>>(persistentMapOf())
    val states: StateFlow<PersistentMap<TranscriptKey, TranscriptionState>> = _states.asStateFlow()

    /** Write order, oldest first; guarded by [lock]. */
    private val order = LinkedHashSet<TranscriptKey>()
    private val lock = Any()

    fun stateOf(key: TranscriptKey): Flow<TranscriptionState> =
        _states.map { it[key] ?: TranscriptionState.Idle }.distinctUntilChanged()

    fun current(key: TranscriptKey): TranscriptionState = _states.value[key] ?: TranscriptionState.Idle

    fun put(key: TranscriptKey, state: TranscriptionState) {
        synchronized(lock) {
            order.remove(key)
            order.add(key)
            val evict = ArrayList<TranscriptKey>()
            if (order.size > MAX_ENTRIES) {
                val snapshot = _states.value
                val it = order.iterator()
                var excess = order.size - MAX_ENTRIES
                while (excess > 0 && it.hasNext()) {
                    val k = it.next()
                    if (k != key && snapshot[k] !is TranscriptionState.Working) {
                        evict += k
                        it.remove()
                        excess--
                    }
                }
            }
            _states.update { map ->
                var next = map.putting(key, state)
                for (k in evict) next = next.removing(k)
                next
            }
        }
    }

    fun remove(key: TranscriptKey) {
        synchronized(lock) {
            order.remove(key)
            _states.update { it.removing(key) }
        }
    }

    fun clear() {
        synchronized(lock) {
            order.clear()
            _states.value = persistentMapOf()
        }
    }

    companion object {
        const val MAX_ENTRIES = 200
    }
}
