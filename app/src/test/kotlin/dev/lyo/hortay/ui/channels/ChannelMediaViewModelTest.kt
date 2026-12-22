package dev.lyo.hortay.ui.channels

import dev.lyo.hortay.data.ChannelMediaRepository
import dev.lyo.hortay.data.ChannelMediaState.Status
import dev.lyo.hortay.data.FakeTdSender
import dev.lyo.hortay.testutil.withMain
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** [ChannelMediaViewModel]'s paging: one request at a time, bounded, and stopped by an error until Retry. */
class ChannelMediaViewModelTest {

    private val td = FakeTdSender()
    private val cursors = mutableListOf<Long>()
    private val searches get() = td.rpcCount("SearchChatMessages")

    private fun test(block: (ChannelMediaViewModel) -> Unit) = withMain(Dispatchers.Unconfined) { store ->
        block(store.own(ChannelMediaViewModel(ChannelMediaRepository(td), 7L) { "News" }))
    }

    private fun answer(page: suspend (from: Long) -> TdApi.Object) = td.onAnySuspending("SearchChatMessages") { req ->
        page((req as TdApi.SearchChatMessages).fromMessageId.also(cursors::add))
    }

    private fun page(next: Long, vararg messages: TdApi.Message) = TdApi.FoundChatMessages(messages.size, messages, next)

    private fun photo(id: Long) = message(id, TdApi.MessagePhoto().apply {
        photo = TdApi.Photo().apply { sizes = emptyArray() }
        caption = TdApi.FormattedText("", emptyArray())
    })

    private fun message(id: Long, content: TdApi.MessageContent) = TdApi.Message().apply {
        this.id = id
        this.content = content
    }

    private fun text(id: Long) = message(id, TdApi.MessageText(TdApi.FormattedText("t", emptyArray()), null, null))

    @Test
    fun `opening loads the first page and the next one continues from its cursor`() {
        answer { from -> if (from == 0L) page(50, photo(60)) else page(0, photo(40)) }
        test { vm ->
            assertEquals("News", vm.title.value)
            assertEquals(listOf(60L), vm.state.value.items.map { it.messageId })
            assertEquals(Status.Idle, vm.state.value.status)

            vm.loadMore()
            assertEquals(listOf(60L, 40L), vm.state.value.items.map { it.messageId })
            assertEquals(Status.End, vm.state.value.status)

            vm.loadMore()
            assertEquals(listOf(0L, 50L), cursors)
        }
    }

    @Test
    fun `nothing is requested while a page is on its way`() {
        val gate = CompletableDeferred<Unit>()
        answer { gate.await(); page(50, photo(60)) }
        test { vm ->
            vm.loadMore()
            vm.retry()
            assertEquals(1, searches)
            gate.complete(Unit)
            assertEquals(Status.Idle, vm.state.value.status)
        }
    }

    @Test
    fun `an error waits for Retry, which resumes from the same place`() {
        var broken = false
        answer { from ->
            when {
                broken -> TdApi.Error(500, "broken")
                from == 0L -> page(50, photo(60))
                else -> page(0, photo(40))
            }
        }
        test { vm ->
            broken = true
            vm.loadMore()
            assertEquals(Status.Error, vm.state.value.status)
            vm.loadMore()
            assertEquals(2, searches)

            broken = false
            vm.retry()
            assertEquals(listOf(0L, 50L, 50L), cursors)
            assertEquals(listOf(60L, 40L), vm.state.value.items.map { it.messageId })
        }
    }

    @Test
    fun `pages with nothing to show are walked only so far`() {
        answer { from -> page(if (from == 0L) 1_000 else from - 1, text(from + 1)) }
        test { vm ->
            assertEquals(3, searches)
            assertEquals(Status.Idle, vm.state.value.status)
            vm.loadMore()
            assertEquals(6, searches)
        }
    }
}
