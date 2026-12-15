package dev.lyo.hortay.data.subscriptions

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * [FollowedChannelsStore]: monotonic cursors, the [FOLLOWED_CHANNELS_MAX] cap, the
 * debounced cursor write, the logout race (no write of the previous account after
 * [FollowedChannelsStore.clear]) and corruption → empty list, never a crash.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FollowedChannelsStoreTest {

    /** In-memory disk recording every save; [loadGate] can hold the initial load. */
    class FakeDisk(var stored: String? = null, private val loadGate: CompletableDeferred<Unit>? = null) :
        FollowedChannelsDisk {
        val saves = mutableListOf<String>()

        /** When set, the next save parks on it before storing. */
        var saveGate: CompletableDeferred<Unit>? = null
        override suspend fun load(): String? {
            loadGate?.await()
            return stored
        }

        override suspend fun save(encoded: String) {
            saveGate?.let { saveGate = null; it.await() }
            saves += encoded
            stored = encoded
        }
    }

    private fun entry(chatId: Long, cursor: Long = 0L, seen: Long = 0L) = FollowedChannel(
        chatId = chatId,
        username = "c$chatId",
        title = "Channel $chatId",
        addedAtMs = 1L,
        readCursor = cursor,
        lastSeenMessageId = seen,
        status = FollowedChannel.Status.Ok,
    )

    @Test
    fun `cursor and last seen only move up`() = runTest {
        val store = FollowedChannelsStore(FakeDisk(), backgroundScope)
        store.add(entry(1L, cursor = 10L, seen = 10L))

        store.advanceReadCursor(1L, 15L)
        store.advanceReadCursor(1L, 12L)
        store.markSeen(1L, 20L)
        store.markSeen(1L, 18L)

        val e = store.channels.value.getValue(1L)
        assertEquals(15L, e.readCursor)
        assertEquals(20L, e.lastSeenMessageId)
        assertEquals(mapOf(1L to 15L), store.readCursors.value)
    }

    @Test
    fun `add refuses a duplicate and anything past the cap`() = runTest {
        val store = FollowedChannelsStore(FakeDisk(), backgroundScope)
        repeat(FOLLOWED_CHANNELS_MAX) { assertEquals(AddResult.Added, store.add(entry(it + 1L))) }

        assertEquals(AddResult.AlreadyFollowed, store.add(entry(1L)))
        assertEquals(AddResult.LimitReached, store.add(entry(10_000L)))
        assertEquals(FOLLOWED_CHANNELS_MAX, store.ids.value.size)

        store.remove(1L)
        assertEquals(AddResult.Added, store.add(entry(10_000L)))
    }

    @Test
    fun `cursor moves are coalesced into one write per window`() = runTest {
        val disk = FakeDisk()
        val store = FollowedChannelsStore(disk, backgroundScope)
        store.add(entry(1L))
        val afterAdd = disk.saves.size

        repeat(5) { store.advanceReadCursor(1L, 100L + it) }
        runCurrent()
        assertEquals(afterAdd, disk.saves.size, "nothing written before the debounce elapses")

        advanceTimeBy(CURSOR_WRITE_DEBOUNCE_MS + 1)
        assertEquals(afterAdd + 1, disk.saves.size)
        assertEquals(104L, FollowedChannelsStore.decode(disk.stored).getValue(1L).readCursor)
    }

    @Test
    fun `a cursor move during a running save is written after it`() = runTest {
        val disk = FakeDisk()
        val store = FollowedChannelsStore(disk, backgroundScope)
        store.add(entry(1L))

        store.advanceReadCursor(1L, 100L)
        val gate = CompletableDeferred<Unit>()
        disk.saveGate = gate
        advanceTimeBy(CURSOR_WRITE_DEBOUNCE_MS + 1)
        // The debounced save of 100 is parked inside the disk write; the reader reads on.
        store.advanceReadCursor(1L, 110L)
        gate.complete(Unit)
        runCurrent()

        assertEquals(110L, FollowedChannelsStore.decode(disk.stored).getValue(1L).readCursor, "saves: ${disk.saves}")
        val restored = FollowedChannelsStore(FakeDisk(disk.stored), backgroundScope)
        restored.awaitLoaded()
        assertEquals(110L, restored.channels.value.getValue(1L).readCursor)
    }

    @Test
    fun `clear cancels a pending cursor write so the previous account never lands after it`() = runTest {
        val disk = FakeDisk()
        val store = FollowedChannelsStore(disk, backgroundScope)
        store.add(entry(1L))
        store.advanceReadCursor(1L, 55L)

        store.clear()
        val savesAtClear = disk.saves.size
        advanceTimeBy(CURSOR_WRITE_DEBOUNCE_MS * 3)

        assertEquals(savesAtClear, disk.saves.size, "the debounced write was cancelled")
        assertTrue(FollowedChannelsStore.decode(disk.stored).isEmpty())
        assertTrue(store.ids.value.isEmpty())
    }

    @Test
    fun `a load still running at logout does not install the previous account's list`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val disk = FakeDisk(FollowedChannelsStore.encode(mapOf(1L to entry(1L))), gate)
        val store = FollowedChannelsStore(disk, backgroundScope)
        runCurrent()

        store.clear()
        gate.complete(Unit)
        runCurrent()

        assertTrue(store.channels.value.isEmpty())
    }

    @Test
    fun `stored list survives a restart`() = runTest {
        val disk = FakeDisk()
        val first = FollowedChannelsStore(disk, backgroundScope)
        first.add(entry(7L, cursor = 70L, seen = 71L))
        first.markStatus(7L, FollowedChannel.Status.Unavailable)

        val second = FollowedChannelsStore(disk, backgroundScope)
        second.awaitLoaded()

        val e = second.channels.value.getValue(7L)
        assertEquals(70L, e.readCursor)
        assertEquals(71L, e.lastSeenMessageId)
        assertEquals(FollowedChannel.Status.Unavailable, e.status)
    }

    @Test
    fun `unreadable stored value resets to an empty list`() = runTest {
        val store = FollowedChannelsStore(FakeDisk("{not json"), backgroundScope)
        store.awaitLoaded()

        assertTrue(store.channels.value.isEmpty())
        assertNull(FollowedChannelsStore.decode(null)[1L])
    }

    @Test
    fun `corrupted DataStore file resets to an empty list instead of crashing`(@TempDir dir: File) {
        val file = File(dir, "followed.preferences_pb").apply { writeBytes(byteArrayOf(0x0f, 0x7f, 0x00, 0x13, 0x37)) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dataStore = PreferenceDataStoreFactory.create(
                corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
                scope = scope,
                produceFile = { file },
            )
            val disk = DataStoreFollowedChannelsDisk(dataStore)
            runBlocking {
                assertNull(disk.load())
                val store = FollowedChannelsStore(disk, scope)
                store.awaitLoaded()
                assertTrue(store.channels.value.isEmpty())
                assertEquals(AddResult.Added, store.add(entry(3L)))
                assertEquals(setOf(3L), FollowedChannelsStore.decode(disk.load()).keys)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a pending hand-off leaves the followed set but stays on disk`() = runTest {
        val disk = FakeDisk()
        val store = FollowedChannelsStore(disk, backgroundScope)
        store.add(entry(1L, cursor = 30L))
        store.add(entry(2L, cursor = 5L))

        assertTrue(store.markHandOffPending(1L))
        assertFalse(store.markHandOffPending(1L), "already pending")

        assertEquals(setOf(2L), store.ids.value)
        assertEquals(mapOf(2L to 5L), store.readCursors.value)
        assertEquals(setOf(2L), store.channels.value.keys)
        assertEquals(30L, store.pendingHandOffs.value.getValue(1L).readCursor)
        store.advanceReadCursor(1L, 40L)
        assertEquals(30L, store.pendingHandOffs.value.getValue(1L).readCursor, "a pending entry's cursor is frozen")

        val restarted = FollowedChannelsStore(disk, backgroundScope)
        restarted.awaitLoaded()
        assertEquals(setOf(2L), restarted.ids.value)
        assertEquals(30L, restarted.pendingHandOffs.value.getValue(1L).readCursor)

        assertEquals(30L, store.remove(1L)?.readCursor)
        assertTrue(store.pendingHandOffs.value.isEmpty())
        assertTrue(FollowedChannelsStore.decodeAll(disk.stored).pending.isEmpty())
    }

    @Test
    fun `a list written before pending hand-offs existed decodes as followed`() {
        val legacy = """[{"chatId":5,"username":"c5","title":"T","addedAtMs":1,"readCursor":9,""" +
            """"lastSeenMessageId":10,"status":"Ok"}]"""
        val decoded = FollowedChannelsStore.decodeAll(legacy)
        assertEquals(9L, decoded.active.getValue(5L).readCursor)
        assertTrue(decoded.pending.isEmpty())
        assertEquals(decoded.active, FollowedChannelsStore.decode(legacy))
    }

    @Test
    fun `following anew drops a stale pending hand-off and logout clears both`() = runTest {
        val disk = FakeDisk()
        val store = FollowedChannelsStore(disk, backgroundScope)
        store.add(entry(1L, cursor = 30L))
        store.markHandOffPending(1L)

        assertEquals(AddResult.Added, store.add(entry(1L, cursor = 50L)))
        assertTrue(store.pendingHandOffs.value.isEmpty())
        assertEquals(50L, store.channels.value.getValue(1L).readCursor)

        store.add(entry(2L))
        store.markHandOffPending(2L)
        store.beginSeeding(3L)
        store.clear()
        assertTrue(store.pendingHandOffs.value.isEmpty())
        assertTrue(store.channels.value.isEmpty())
        assertFalse(store.isSeeding(3L))
        val persisted = FollowedChannelsStore.decodeAll(disk.stored)
        assertTrue(persisted.active.isEmpty() && persisted.pending.isEmpty())
    }

    @Test
    fun `ids follow channels when read acks race an unfollow and a logout`() = runBlocking {
        // Real threads: the race is between writers on different dispatcher threads.
        repeat(200) { round ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val store = FollowedChannelsStore(FakeDisk(), scope, writeDebounceMs = 60_000L)
            store.add(entry(1L))
            store.add(entry(2L))
            val acks = scope.launch {
                for (id in 1L..200L) {
                    store.advanceReadCursor(1L, id)
                    store.markSeen(2L, id)
                }
            }
            val unfollow = scope.launch { store.remove(1L) }
            val logout = scope.launch { if (round % 2 == 0) store.clear() }
            acks.join()
            unfollow.join()
            logout.join()

            assertEquals(store.channels.value.keys, store.ids.value, "round $round")
            assertEquals(store.channels.value.mapValues { it.value.readCursor }, store.readCursors.value, "round $round")
            scope.cancel()
        }
    }
}
