package dev.lyo.hortay.ui.report

import dev.lyo.hortay.data.FakeStrings
import dev.lyo.hortay.data.FakeTdSender
import dev.lyo.hortay.data.report.ReportLogStore
import dev.lyo.hortay.data.report.ReportRepository
import dev.lyo.hortay.data.report.ReportState
import dev.lyo.hortay.testutil.withMain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** [ReportFlowViewModel]: Telegram's question-by-question report, up to the answer or a way to retry. */
class ReportFlowViewModelTest {

    @TempDir
    lateinit var dir: File

    private val td = FakeTdSender()
    private val sent = mutableListOf<TdApi.ReportChat>()

    private fun answers(vararg results: TdApi.Object) {
        for (r in results) td.onNext { req -> sent += req as TdApi.ReportChat; r }
    }

    private fun test(block: suspend (ReportFlowViewModel) -> Unit) = withMain(Dispatchers.Unconfined) { store ->
        val repo = ReportRepository(td, FakeStrings, ReportLogStore(File(dir, "log.jsonl")))
        runBlocking { block(store.own(ReportFlowViewModel(repo, 7L, 100L))) }
    }

    private suspend inline fun <reified S : ReportState> ReportFlowViewModel.await(): S =
        withTimeout(5_000) { state.first { it is S } as S }

    @Test
    fun `an option, then a comment, then sent`() {
        val option = TdApi.ReportOption(byteArrayOf(1), "Spam")
        answers(
            TdApi.ReportChatResultOptionRequired("Why?", arrayOf(option)),
            TdApi.ReportChatResultTextRequired(byteArrayOf(9), true),
            TdApi.ReportChatResultOk(),
        )
        test { vm ->
            assertEquals(listOf(option), vm.await<ReportState.OptionSelection>().options)
            vm.selectOption(option)
            assertEquals(true, vm.await<ReportState.TextRequired>().isOptional)
            vm.submitText("details")
            vm.await<ReportState.Success>()

            assertArrayEquals(byteArrayOf(1), sent[1].optionId)
            assertArrayEquals(byteArrayOf(9), sent[2].optionId, "the comment goes with the option Telegram asked about")
            assertEquals("details", sent[2].text)
            assertArrayEquals(longArrayOf(100L), sent[2].messageIds)
        }
    }

    @Test
    fun `a rate limit says how long, and retry starts over`() {
        answers(
            TdApi.Error(429, "Too Many Requests: retry after 12"),
            TdApi.ReportChatResultOptionRequired("Why?", emptyArray()),
        )
        test { vm ->
            assertEquals(12, vm.await<ReportState.FloodWait>().retryAfterSeconds)
            vm.retry()
            vm.await<ReportState.OptionSelection>()
            assertArrayEquals(byteArrayOf(), sent.last().optionId)
        }
    }
}
