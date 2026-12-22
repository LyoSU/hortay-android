package dev.lyo.hortay.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * GetFile sharing between [MediaCache.resync] and [MediaCache.ensure]. A card's media
 * binding fires both in the same frame when the scroll gate opens; on a cold slot each
 * used to issue its own GetFile for the same file ahead of the DownloadFile.
 *
 * Only `runCurrent` is used, never `advanceUntilIdle`: the stall watchdog loops on
 * `delay` in the cache's scope for as long as the test runs.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MediaCacheLookupTest {

    private val fileId = 42

    private fun coldFile(): TdApi.File = TdApi.File(
        fileId,
        1_000L,
        1_000L,
        TdApi.LocalFile("", true, false, false, false, 0L, 0L, 0L),
        TdApi.RemoteFile("remote", "unique", false, true, 1_000L),
    )

    private fun TestScope.newCache(td: FakeTdSender) = MediaCache(
        td = td,
        scope = backgroundScope,
        connection = MutableStateFlow(ConnectionStatus.Ready),
        foreground = MutableStateFlow(true),
        networkType = MutableStateFlow(HortayNetworkType.Wifi),
        res = FakeStrings,
        ioDispatcher = StandardTestDispatcher(testScheduler),
        clock = { 0L },
    )

    @Test
    fun `resync and ensure on a cold slot share one GetFile`() = runTest {
        val td = FakeTdSender()
        val gate = CompletableDeferred<Unit>()
        td.onAnySuspending("GetFile") {
            gate.await()
            coldFile()
        }
        td.onAny("DownloadFile") { coldFile() }
        val cache = newCache(td)
        val state = cache.observe(fileId)
        runCurrent()

        cache.resync(fileId)
        launch { cache.ensure(fileId, DownloadPriority.VisibleMedia) }
        runCurrent()
        assertEquals(1, td.rpcCount("GetFile"), "ensure must join the resync's in-flight GetFile")
        assertEquals(0, td.rpcCount("DownloadFile"), "DownloadFile waits for the lookup")

        gate.complete(Unit)
        runCurrent()

        assertEquals(1, td.rpcCount("GetFile"))
        assertEquals(1, td.rpcCount("DownloadFile"))
        assertTrue(state.value is MediaState.Downloading, "the shared reply still reaches the reducer: ${state.value}")
    }

    @Test
    fun `a finished lookup is not reused`() = runTest {
        val td = FakeTdSender()
        td.onAny("GetFile") { coldFile() }
        val cache = newCache(td)
        cache.observe(fileId)
        runCurrent()

        cache.resync(fileId)
        runCurrent()
        cache.resync(fileId)
        runCurrent()

        assertEquals(2, td.rpcCount("GetFile"))
    }

    @Test
    fun `retry starts a fresh lookup instead of joining one in flight`() = runTest {
        val td = FakeTdSender()
        val gate = CompletableDeferred<Unit>()
        td.onAnySuspending("GetFile") {
            gate.await()
            coldFile()
        }
        td.onAny("DownloadFile") { coldFile() }
        val cache = newCache(td)
        cache.observe(fileId)
        runCurrent()

        cache.resync(fileId)
        runCurrent()
        launch { cache.retry(fileId, DownloadPriority.VisibleMedia) }
        runCurrent()

        assertEquals(2, td.rpcCount("GetFile"), "retry's lookup must start after its Reset, not join an older one")

        gate.complete(Unit)
        runCurrent()
        assertEquals(1, td.rpcCount("DownloadFile"))
    }

    @Test
    fun `invalidate re-downloads a Ready file once the reducer has reset it`() = runTest {
        val td = FakeTdSender()
        val readyFile = TdApi.File(
            fileId,
            1_000L,
            1_000L,
            TdApi.LocalFile("/cache/photos/42.jpg", true, false, false, true, 0L, 1_000L, 1_000L),
            TdApi.RemoteFile("remote", "unique", false, true, 1_000L),
        )
        var lookups = 0
        // First lookup: the file is on disk. Every later one: TDLib's optimiser evicted it.
        td.onAny("GetFile") { if (lookups++ == 0) readyFile else coldFile() }
        td.onAny("DownloadFile") { coldFile() }
        val cache = newCache(td)
        val state = cache.observe(fileId)
        runCurrent()

        launch { cache.ensure(fileId, DownloadPriority.VisibleMedia) }
        runCurrent()
        assertTrue(state.value is MediaState.Ready, "seeded Ready: ${state.value}")
        assertEquals(0, td.rpcCount("DownloadFile"))

        cache.invalidate(fileId)
        runCurrent()

        assertEquals(
            1,
            td.rpcCount("DownloadFile"),
            "ensure must run after the reducer applied the reset, not see the stale Ready and return",
        )
        assertTrue(state.value is MediaState.Downloading, "slot restarts the download: ${state.value}")
    }

    @Test
    fun `a user-cancelled file stays paused until an explicit retry`() = runTest {
        val td = FakeTdSender()
        td.onAny("GetFile") { coldFile() }
        td.onAny("DownloadFile") { coldFile() }
        td.onAny("CancelDownloadFile") { TdApi.Ok() }
        val cache = newCache(td)
        val state = cache.observe(fileId)
        runCurrent()

        launch { cache.ensure(fileId, DownloadPriority.VisibleMedia) }
        runCurrent()
        assertEquals(1, td.rpcCount("DownloadFile"))

        cache.cancelExplicit(fileId)
        runCurrent()
        assertEquals(MediaState.Paused, state.value)

        // A scroll-settle / re-mount ensure must not restart what the user cancelled.
        launch { cache.ensure(fileId, DownloadPriority.VisibleCenter) }
        runCurrent()
        assertEquals(1, td.rpcCount("DownloadFile"), "ensure must leave a Paused slot alone")
        assertEquals(MediaState.Paused, state.value)

        launch { cache.retry(fileId, DownloadPriority.VisibleMedia) }
        runCurrent()
        assertEquals(2, td.rpcCount("DownloadFile"), "retry is the explicit way out of Paused")
        assertTrue(state.value is MediaState.Downloading, "retry restarts the download: ${state.value}")
    }

    @Test
    fun `requestDownload resumes a paused file`() = runTest {
        val td = FakeTdSender()
        td.onAny("GetFile") { coldFile() }
        td.onAny("DownloadFile") { coldFile() }
        td.onAny("CancelDownloadFile") { TdApi.Ok() }
        val cache = newCache(td)
        val state = cache.observe(fileId)
        runCurrent()

        cache.cancelExplicit(fileId)
        runCurrent()
        assertEquals(MediaState.Paused, state.value)

        cache.requestDownload(fileId)
        runCurrent()
        assertEquals(1, td.rpcCount("DownloadFile"))
    }

    /** Past the debounce of [MediaCache.cancelDeferred] on Wi-Fi and mobile data alike. */
    private fun TestScope.passCancelDebounce() {
        advanceTimeBy(5_000)
        runCurrent()
    }

    @Test
    fun `a card that comes back while its download is being cancelled gets it restarted`() = runTest {
        val td = FakeTdSender()
        val cancelGate = CompletableDeferred<Unit>()
        td.onAny("GetFile") { coldFile() }
        td.onAny("DownloadFile") { coldFile() }
        td.onAnySuspending("CancelDownloadFile") {
            cancelGate.await()
            TdApi.Ok()
        }
        val cache = newCache(td)
        val state = cache.observe(fileId)
        runCurrent()
        launch { cache.ensure(fileId, DownloadPriority.VisibleMedia) }
        runCurrent()
        assertEquals(1, td.rpcCount("DownloadFile"))

        cache.cancelDeferred(fileId)
        passCancelDebounce()
        assertEquals(1, td.rpcCount("CancelDownloadFile"))

        // The card is back on screen, and its DownloadFile overtakes the cancel.
        val watching = backgroundScope.launch { state.collect { } }
        launch { cache.ensure(fileId, DownloadPriority.VisibleMedia) }
        runCurrent()
        val beforeCancelLanded = td.rpcCount("DownloadFile")
        assertEquals(2, beforeCancelLanded, "ensure must not trust the priority of the download being killed")

        cancelGate.complete(Unit)
        runCurrent()
        assertEquals(beforeCancelLanded + 1, td.rpcCount("DownloadFile"), "the cancel killed it, so it starts over")
        watching.cancel()
    }

    @Test
    fun `a cancelled download nobody watches stays cancelled`() = runTest {
        val td = FakeTdSender()
        td.onAny("GetFile") { coldFile() }
        td.onAny("DownloadFile") { coldFile() }
        td.onAny("CancelDownloadFile") { TdApi.Ok() }
        val cache = newCache(td)
        cache.observe(fileId)
        runCurrent()
        launch { cache.ensure(fileId, DownloadPriority.VisibleMedia) }
        runCurrent()

        cache.cancelDeferred(fileId)
        passCancelDebounce()

        assertEquals(1, td.rpcCount("CancelDownloadFile"))
        assertEquals(1, td.rpcCount("DownloadFile"))

        // And its next appearance downloads it again.
        launch { cache.ensure(fileId, DownloadPriority.VisibleMedia) }
        runCurrent()
        assertEquals(2, td.rpcCount("DownloadFile"))
    }

    @Test
    fun `a lookup issued before clear never lands in the next account's slot for the same id`() = runTest {
        val td = FakeTdSender()
        val gate = CompletableDeferred<Unit>()
        val previousAccountsFile = TdApi.File(
            fileId,
            1_000L,
            1_000L,
            TdApi.LocalFile("/cache/photos/a.jpg", true, false, false, true, 0L, 1_000L, 1_000L),
            TdApi.RemoteFile("remote", "unique", false, true, 1_000L),
        )
        td.onAnySuspending("GetFile") {
            gate.await()
            previousAccountsFile
        }
        val cache = newCache(td)
        cache.observe(fileId)
        runCurrent()
        cache.resync(fileId)
        runCurrent()

        // Logout, then the next account opens a slot for the same (reused) file id.
        cache.clear()
        val next = cache.observe(fileId)
        runCurrent()
        val before = next.value

        gate.complete(Unit)
        runCurrent()

        assertEquals(before, next.value, "the previous account's GetFile reply must be dropped")
    }

    @Test
    fun `a download that finishes before its DownloadFile returns keeps no stale priority`() = runTest {
        val td = FakeTdSender()
        val readyFile = TdApi.File(
            fileId,
            1_000L,
            1_000L,
            TdApi.LocalFile("/cache/photos/42.jpg", true, false, false, true, 0L, 1_000L, 1_000L),
            TdApi.RemoteFile("remote", "unique", false, true, 1_000L),
        )
        val gate = CompletableDeferred<Unit>()
        td.onAny("GetFile") { coldFile() }
        td.onAnySuspending("DownloadFile") {
            gate.await()
            coldFile()
        }
        val cache = newCache(td)
        val state = cache.observe(fileId)
        runCurrent()

        launch { cache.ensure(fileId, DownloadPriority.VisibleMedia) }
        runCurrent()
        assertEquals(1, td.rpcCount("DownloadFile"))

        // The final UpdateFile is reduced while the DownloadFile reply is still on its way.
        td.emitUpdate(TdApi.UpdateFile(readyFile))
        runCurrent()
        assertTrue(state.value is MediaState.Ready, "finished: ${state.value}")
        gate.complete(Unit)
        runCurrent()
        assertTrue(state.value is MediaState.Ready, "the late reply must not disturb Ready: ${state.value}")

        // TDLib's storage optimiser evicts the file; the next mount must download it again.
        td.emitUpdate(TdApi.UpdateFile(coldFile()))
        runCurrent()
        launch { cache.ensure(fileId, DownloadPriority.VisibleMedia) }
        runCurrent()

        assertEquals(
            2,
            td.rpcCount("DownloadFile"),
            "no priority record may survive on the finished slot, or ensure returns early",
        )
    }
}
