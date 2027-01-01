package dev.lyo.hortay.ui.timeline

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import dev.lyo.hortay.data.BookmarkOwner
import dev.lyo.hortay.data.BookmarkStore
import dev.lyo.hortay.data.FeedSource
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.bookmarkKey
import dev.lyo.hortay.testutil.testPost
import dev.lyo.hortay.testutil.withMain
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** [TimelineViewModel]'s arrivals: held back as pending until accepted, and forgotten with the session. */
class TimelineViewModelTest {

    @TempDir
    lateinit var dir: File

    private class FakeFeed(vararg initial: TimelinePost) : FeedSource {
        override val posts = MutableStateFlow<PersistentList<TimelinePost>>(initial.toList().toPersistentList())
        override val sessionGeneration = MutableStateFlow(0L)
        var onRefresh: suspend () -> Unit = {}
        var savedOnly: Set<String> = emptySet()
        override fun currentSavedOnlyKeys(): Set<String> = savedOnly
        override suspend fun refresh() = onRefresh()
        override suspend fun refreshIfStale() = Unit

        fun arrive(vararg new: TimelinePost) {
            posts.value = posts.value.addingAll(new.toList())
        }
    }

    private val now = System.currentTimeMillis()
    private val minute = 60_000L
    private val feed = FakeFeed(post(1, now - 30 * minute), post(2, now - 20 * minute))

    private fun post(id: Long, date: Long, chatId: Long = 1L) = testPost(id = id, chatId = chatId, date = date)

    /** [more] is in the feed from the start: a channel joining later is seeded on another thread. */
    private fun test(vararg more: TimelinePost, block: suspend CoroutineScope.(TimelineViewModel) -> Unit) =
        withMain(Dispatchers.Unconfined) { store ->
            feed.arrive(*more)
            val vm = store.own(
                TimelineViewModel(
                    feed,
                    BookmarkStore(
                        PreferenceDataStoreFactory.create { File(dir, "b.preferences_pb") },
                        MutableStateFlow(BookmarkOwner.None),
                    ),
                ),
            )
            runBlocking {
                val screen = listOf(vm.posts.launchIn(this), vm.pendingNew.launchIn(this))
                vm.awaitShown(1, 2, *more.map { it.id }.toLongArray())
                block(vm)
                screen.forEach { it.cancel() }
            }
        }

    private suspend fun TimelineViewModel.awaitShown(vararg ids: Long) = withTimeout(5_000) {
        posts.first { list -> list?.map { it.id }?.toSet() == ids.toSet() }
    }

    private suspend fun TimelineViewModel.awaitPending(vararg ids: Long) = withTimeout(5_000) {
        pendingNew.first { list -> list.map { it.id }.toSet() == ids.toSet() }
    }

    @Test
    fun `a new post waits as pending until it is accepted`() = test { vm ->
        feed.arrive(post(3, now))
        vm.awaitPending(3)
        vm.awaitShown(1, 2)

        vm.acceptIds(listOf(1L to 3L))
        vm.awaitShown(1, 2, 3)
        vm.awaitPending()
    }

    @Test
    fun `older posts and a channel new to the feed go straight in`() = test { vm ->
        feed.arrive(post(0, now - 60 * minute), post(10, now, chatId = 2L))
        vm.awaitShown(0, 1, 2, 10)
        vm.awaitPending()
    }

    @Test
    fun `accepting one channel's posts leaves another's pending`() = test(post(10, now - 10 * minute, chatId = 2L)) { vm ->
        feed.arrive(post(3, now), post(11, now, chatId = 2L))
        vm.awaitPending(3, 11)

        vm.acceptIds(listOf(1L to 3L))
        vm.awaitPending(11)
        vm.awaitShown(1, 2, 3, 10)
    }

    @Test
    fun `a hidden channel kept only by a saved post brings no pending posts when shown again`() {
        val saved = post(10, now - 60 * minute, chatId = 2L)
        feed.savedOnly = setOf(saved.bookmarkKey())
        test(saved) { vm ->
            // "Show in feed": the saved row becomes an ordinary one and the recent posts return.
            feed.savedOnly = emptySet()
            feed.arrive(post(11, now - minute, chatId = 2L))
            vm.awaitShown(1, 2, 10, 11)
            vm.awaitPending()
        }
    }

    @Test
    fun `pull-to-refresh runs once at a time and shows what it brought`() = test { vm ->
        val gate = CompletableDeferred<Unit>()
        var runs = 0
        feed.onRefresh = {
            runs++
            gate.await()
        }
        vm.refresh()
        vm.refresh()
        assertTrue(vm.refreshing.value)
        assertEquals(1, runs)
        feed.arrive(post(3, now))
        vm.awaitPending(3)

        gate.complete(Unit)
        vm.awaitShown(1, 2, 3)
        assertFalse(vm.refreshing.value)
    }

    @Test
    fun `the next session starts without the previous one's marks`() = test { vm ->
        vm.markColdStartCursorsSettled()
        feed.posts.value = persistentListOf()
        feed.sessionGeneration.value = 1
        assertFalse(vm.coldStartCursorsSettled.value)

        feed.posts.value = persistentListOf(post(5, now), post(6, now - minute))
        vm.awaitShown(5, 6)
        vm.awaitPending()
    }
}
