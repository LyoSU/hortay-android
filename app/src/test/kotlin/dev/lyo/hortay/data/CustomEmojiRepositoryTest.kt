package dev.lyo.hortay.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CustomEmojiRepositoryTest {

    private fun tdSticker(customEmojiId: Long): TdApi.Sticker = TdApi.Sticker(
        customEmojiId,
        0L,
        100,
        100,
        "",
        TdApi.StickerFormatTgs(),
        TdApi.StickerFullTypeCustomEmoji(customEmojiId, false),
        null,
        TdApi.File(
            customEmojiId.toInt(),
            1_000L,
            1_000L,
            TdApi.LocalFile("", true, false, false, false, 0L, 0L, 0L),
            TdApi.RemoteFile("remote", "unique", false, true, 1_000L),
        ),
    )

    private fun stickersFor(query: TdApi.Function<*>): TdApi.Stickers =
        TdApi.Stickers((query as TdApi.GetCustomEmojiStickers).customEmojiIds.map(::tdSticker).toTypedArray())

    private fun webSticker(id: Long) = CustomEmojiSticker(
        customEmojiId = id,
        media = TdMedia(fileId = null, width = 100, height = 100, remoteUrl = "https://t.me/i/emoji/$id.tgs"),
        thumb = null,
        format = StickerFormat.Tgs,
        needsRepainting = false,
    )

    private fun TestScope.newRepo(td: FakeTdSender) =
        CustomEmojiRepository(td, backgroundScope, StandardTestDispatcher(testScheduler))

    @Test
    fun `a request during an in-flight flush does not drop the drained ids`() = runTest {
        val td = FakeTdSender()
        val gate = CompletableDeferred<Unit>()
        td.onAnySuspending("GetCustomEmojiStickers") { query ->
            gate.await()
            stickersFor(query)
        }
        val repo = newRepo(td)

        repo.request(listOf(1L))
        advanceTimeBy(100)
        runCurrent()
        assertEquals(1, td.rpcCount("GetCustomEmojiStickers"), "first flush is awaiting TDLib")

        repo.request(listOf(2L))
        advanceTimeBy(100)
        runCurrent()

        gate.complete(Unit)
        runCurrent()

        assertNotNull(repo.get(1L), "id drained by the first flush must still resolve")
        assertNotNull(repo.get(2L))
    }

    @Test
    fun `web population never overwrites a TDLib-resolved sticker`() = runTest {
        val td = FakeTdSender()
        td.onAny("GetCustomEmojiStickers") { stickersFor(it) }
        val repo = newRepo(td)

        repo.request(listOf(7L))
        advanceTimeBy(100)
        runCurrent()
        assertEquals(7, repo.get(7L)?.media?.fileId)

        repo.populate(mapOf(7L to webSticker(7L), 8L to webSticker(8L)))

        assertEquals(7, repo.get(7L)?.media?.fileId, "TDLib entry wins")
        assertEquals(null, repo.get(8L)?.media?.fileId, "unrelated web entry is stored")
    }

    @Test
    fun `a web-populated id gets one TDLib lookup`() = runTest {
        val td = FakeTdSender()
        td.onAny("GetCustomEmojiStickers") { stickersFor(it) }
        val repo = newRepo(td)

        repo.populate(mapOf(9L to webSticker(9L)))
        repo.request(listOf(9L))
        advanceTimeBy(100)
        runCurrent()

        assertEquals(1, td.rpcCount("GetCustomEmojiStickers"))
        assertEquals(9, repo.get(9L)?.media?.fileId, "TDLib entry replaces the guest one")

        repo.request(listOf(9L))
        advanceTimeBy(100)
        runCurrent()
        assertEquals(1, td.rpcCount("GetCustomEmojiStickers"))
    }
}
