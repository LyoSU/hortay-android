package dev.lyo.hortay.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * A translation still on the wire when its message is edited, deleted or swapped for a
 * bot's private version — or when the account logs out — must not be cached afterwards.
 */
class TranslationsStoreRaceTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val td = FakeTdSender()
    private val store = TranslationsStore(
        td = td,
        scope = scope,
        userMessages = UserMessageBus(),
        connection = MutableStateFlow(ConnectionStatus.Ready),
        res = FakeStrings,
    )

    @AfterEach
    fun tearDown() = scope.cancel()

    private fun parkTranslation(): Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>> {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        td.onAnySuspending("TranslateMessageText") {
            started.complete(Unit)
            release.await()
            TdApi.FormattedText("old translation", emptyArray())
        }
        return started to release
    }

    private fun raceWith(invalidating: suspend () -> Unit) = runBlocking {
        val (started, release) = parkTranslation()
        val pending = async(Dispatchers.Default) { store.translate(CHAT, MESSAGE) }
        started.await()
        invalidating()
        release.complete(Unit)
        assertFalse(pending.await(), "the stale result is reported as not applied")
        assertNull(store.translation(CHAT, MESSAGE))
    }

    @Test
    fun `an edit during the request drops its result`() = raceWith {
        td.emitUpdate(TdApi.UpdateMessageContent(CHAT, MESSAGE, TdApi.MessageText()))
    }

    @Test
    fun `a permanent delete during the request drops its result`() = raceWith {
        td.emitUpdate(TdApi.UpdateDeleteMessages(CHAT, longArrayOf(MESSAGE), true, false))
    }

    @Test
    fun `an ephemeral swap during the request drops its result`() = raceWith {
        td.emitUpdate(TdApi.UpdateMessageEphemeralContent().apply { chatId = CHAT; messageId = MESSAGE })
    }

    @Test
    fun `logout during the request drops its result`() = raceWith { store.clear() }

    @Test
    fun `an untouched request is cached`() = runBlocking {
        val (_, release) = parkTranslation()
        release.complete(Unit)
        store.translate(CHAT, MESSAGE)
        assertNotNull(store.translation(CHAT, MESSAGE))
    }

    private companion object {
        const val CHAT = -100L
        const val MESSAGE = 5L
    }
}
