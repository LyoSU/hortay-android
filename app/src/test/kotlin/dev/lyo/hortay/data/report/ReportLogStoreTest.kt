package dev.lyo.hortay.data.report

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** Sign-out keeps the report log's record of what was sent, not of what it was about. */
class ReportLogStoreTest {

    @TempDir
    lateinit var dir: File

    private fun entry(mode: String, username: String?) = ReportLogEntry(
        timestamp = 1L,
        mode = mode,
        channelUsername = username,
        chatId = -100L,
        messageId = 7L,
        deliveryMethod = "tdlib",
        deliveryStatus = "ok",
    )

    @Test
    fun `sign-out strips what signed-in entries name and keeps guest entries`() = runTest {
        val file = File(dir, "report_log.jsonl")
        val store = ReportLogStore(file)
        val auth = entry("auth", "secret")
        val guest = entry("guest", "public")
        store.log(auth)
        file.appendText("not json about secret\n")
        store.log(guest)

        store.forgetAccount()

        assertEquals(
            listOf(auth.copy(channelUsername = null, chatId = null, messageId = null), guest),
            store.snapshot(),
        )
        assertFalse(file.readText().contains("secret"))

        // The log still appends whole lines after the rewrite.
        store.log(guest)
        assertEquals(3, store.snapshot().size)
    }

    @Test
    fun `sign-out without a log creates none`() = runTest {
        val file = File(dir, "report_log.jsonl")
        ReportLogStore(file).forgetAccount()
        assertFalse(file.exists())
    }
}
