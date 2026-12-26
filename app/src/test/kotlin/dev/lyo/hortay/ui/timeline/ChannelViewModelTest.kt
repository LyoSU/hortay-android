package dev.lyo.hortay.ui.timeline

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import dev.lyo.hortay.data.TdClient.TdException
import dev.lyo.hortay.data.BookmarkOwner
import dev.lyo.hortay.data.BookmarkStore
import dev.lyo.hortay.data.ChannelDirectory
import dev.lyo.hortay.testutil.PostsRepositoryTestHarness
import dev.lyo.hortay.testutil.TestViewModels
import dev.lyo.hortay.testutil.withMain
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** [ChannelViewModel]: the chat is open only while its screen is, and the history lands in one piece. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChannelViewModelTest {

    @TempDir
    lateinit var dir: File

    private val chatId = -1_007_001L
    private lateinit var harness: PostsRepositoryTestHarness

    private fun test(block: suspend (TestViewModels, () -> ChannelViewModel) -> Unit) = runTest {
        harness = PostsRepositoryTestHarness(this)
        harness.td.onAny("OpenChat") { TdApi.Ok() }
        harness.td.onAny("CloseChat") { TdApi.Ok() }
        harness.td.onAny("SearchChatMessages") { TdApi.FoundChatMessages(0, emptyArray(), 0) }
        harness.td.onAny("GetChatHistory") { history() }
        withMain(UnconfinedTestDispatcher(testScheduler)) { store ->
            val prefs = PreferenceDataStoreFactory.create(scope = backgroundScope) { File(dir, "b.preferences_pb") }
            block(store) {
                store.own(
                    ChannelViewModel(
                        harness.repo,
                        ChannelDirectory(harness.td, harness.registry),
                        BookmarkStore(prefs, MutableStateFlow(BookmarkOwner.None)),
                        chatId,
                        scrollToMessageId = null,
                    ),
                )
            }
        }
    }

    private fun history(vararg ids: Long) =
        TdApi.Messages(ids.size, Array(ids.size) { harness.fakeChannelMessage(chatId, ids[it]) })

    private val opens get() = harness.td.rpcCount("OpenChat")
    private val closes get() = harness.td.rpcCount("CloseChat")

    @Test
    fun `the chat is closed while the screen is hidden and opened again on return`() = test { store, open ->
        val vm = open()
        harness.runCurrent()
        assertEquals(1 to 0, opens to closes)

        vm.setScreenVisible(false)
        harness.runCurrent()
        assertEquals(1 to 1, opens to closes)

        vm.setScreenVisible(true)
        harness.runCurrent()
        assertEquals(2 to 1, opens to closes)

        store.clear()
        harness.runCurrent()
        assertEquals(2 to 2, opens to closes)
    }

    @Test
    fun `the history shows once it has loaded, not before`() = test { _, open ->
        val gate = CompletableDeferred<Unit>()
        harness.td.onAnySuspending("GetChatHistory") { req ->
            gate.await()
            if ((req as TdApi.GetChatHistory).fromMessageId == 0L) history(3L shl 20, 2L shl 20, 1L shl 20) else history()
        }
        val vm = open()
        harness.runCurrent()
        assertTrue(vm.data.value is ChannelData.Loading)

        gate.complete(Unit)
        harness.advanceUntilIdle()
        val loaded = vm.data.value as ChannelData.Loaded
        assertEquals(setOf(1L shl 20, 2L shl 20, 3L shl 20), loaded.posts.map { it.id }.toSet())
    }

    @Test
    fun `a failed first load is reported and a retry shows the posts`() = test { _, open ->
        var failing = true
        harness.td.onAnySuspending("GetChatHistory") { req ->
            if (failing) throw TdException(500, "boom")
            if ((req as TdApi.GetChatHistory).fromMessageId == 0L) history(1L shl 20) else history()
        }
        val vm = open()
        harness.advanceUntilIdle()
        assertTrue(vm.loadFailed.value)

        failing = false
        vm.retryLoad()
        harness.advanceUntilIdle()
        assertEquals(false, vm.loadFailed.value)
        assertEquals(listOf(1L shl 20), (vm.data.value as ChannelData.Loaded).posts.map { it.id })
    }
}
