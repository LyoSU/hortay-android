package dev.lyo.hortay.ui.web

import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.web.WebSearchResult
import dev.lyo.hortay.testutil.testPost
import dev.lyo.hortay.testutil.withMain
import dev.lyo.hortay.ui.web.WebChannelSearchState.Phase
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WebChannelSearchViewModelTest {

    private val clock = TestCoroutineScheduler()
    private var stored = listOf<TimelinePost>()
    private val asked = mutableListOf<Pair<String, Long?>>()
    private var answer: suspend (String, Long?) -> WebSearchResult = { _, _ -> found() }

    private fun found(vararg ids: Long, next: Long? = null) =
        WebSearchResult.Page(ids.map { testPost(id = it, senderName = "t.me") }.toImmutableList(), next)

    private fun test(block: (WebChannelSearchViewModel) -> Unit) = withMain(StandardTestDispatcher(clock)) { store ->
        val vm = store.own(
            WebChannelSearchViewModel(
                stored = { stored },
                remote = { query, before ->
                    asked += query to before
                    answer(query, before)
                },
            ),
        )
        vm.setActive(true)
        block(vm)
        // The harness joins the scope, which finishes on this dispatcher.
        store.clear()
        clock.advanceUntilIdle()
    }

    private fun WebChannelSearchViewModel.ids() = state.value.posts.map { it.id }

    @Test
    fun `typing sends one request for the finished word`() = test { vm ->
        for (text in listOf("p", "pr", "pri", "priv ")) {
            vm.setQuery(text)
            clock.advanceTimeBy(100)
        }
        clock.advanceUntilIdle()
        vm.setQuery("priv")
        clock.advanceUntilIdle()
        assertEquals(listOf<Pair<String, Long?>>("priv" to null), asked)
    }

    @Test
    fun `stored posts show first and t_me's copies replace them`() = test { vm ->
        stored = listOf(testPost(id = 9), testPost(id = 5))
        val reply = CompletableDeferred<WebSearchResult>()
        answer = { _, _ -> reply.await() }
        vm.setQuery("word")
        clock.advanceUntilIdle()
        assertEquals(listOf(9L, 5L), vm.ids())
        assertEquals(Phase.Loading, vm.state.value.phase)

        reply.complete(found(12, 9, 2))
        clock.advanceUntilIdle()
        assertEquals(listOf(12L, 9L, 5L, 2L), vm.ids())
        assertEquals("t.me", vm.state.value.posts[1].senderName)
        assertEquals(Phase.Idle, vm.state.value.phase)
    }

    @Test
    fun `older pages load until the last one`() = test { vm ->
        answer = { _, before -> if (before == null) found(30, 20, next = 20) else found(10) }
        vm.setQuery("word")
        clock.advanceUntilIdle()
        vm.loadOlder()
        vm.loadOlder()
        clock.advanceUntilIdle()
        vm.loadOlder()
        clock.advanceUntilIdle()
        assertEquals(listOf(30L, 20L, 10L), vm.ids())
        assertEquals(listOf("word" to null, "word" to 20L), asked)
    }

    @Test
    fun `a failure keeps what is on the device until a tap`() = test { vm ->
        stored = listOf(testPost(id = 5))
        answer = { _, _ -> WebSearchResult.Failed }
        vm.setQuery("word")
        clock.advanceUntilIdle()
        assertEquals(Phase.Offline, vm.state.value.phase)
        assertEquals(listOf(5L), vm.ids())
        assertEquals(1, asked.size)

        answer = { _, before -> if (before == null) found(8, next = 8) else WebSearchResult.RateLimited }
        vm.retry()
        clock.advanceUntilIdle()
        vm.loadOlder()
        clock.advanceUntilIdle()
        assertEquals(Phase.OlderFailed, vm.state.value.phase)
        assertEquals(listOf(8L, 5L), vm.ids())

        answer = { _, _ -> found(3) }
        vm.retry()
        clock.advanceUntilIdle()
        assertEquals(listOf(8L, 5L, 3L), vm.ids())
    }

    @Test
    fun `an older page of the last query never lands in the next one`() = test { vm ->
        val late = CompletableDeferred<WebSearchResult>()
        answer = { query, before -> if (query == "one" && before != null) late.await() else found(30, next = 20) }
        vm.setQuery("one")
        clock.advanceUntilIdle()
        vm.setQuery("two")
        // The old results are still on screen while the debounce runs.
        vm.loadOlder()
        clock.advanceTimeBy(WebChannelSearchViewModel.DEBOUNCE_MS + 1)
        late.complete(found(1))
        clock.advanceUntilIdle()
        assertEquals("two", vm.state.value.query)
        assertEquals(listOf(30L), vm.ids())
    }

    @Test
    fun `closing the search clears it`() = test { vm ->
        answer = { _, _ -> found(30) }
        vm.setQuery("word")
        clock.advanceUntilIdle()
        vm.setActive(false)
        assertEquals(WebChannelSearchState(), vm.state.value)
        assertTrue(vm.query.value.isEmpty())
    }
}
