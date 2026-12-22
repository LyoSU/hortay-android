package dev.lyo.hortay.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

/**
 * Sends the reader's `ViewMessages` acks from the account's session scope instead of the
 * caller's.
 *
 * An ack can wait minutes on the FLOOD_WAIT gate, and its callers live in a composition: the
 * reader leaves the screen long before the gate opens. The local read cursor has already moved
 * by then, so an ack cancelled with its screen left the post read here and unread in every
 * other Telegram client for good. A logout still cancels it, with [scope].
 *
 * Acks of one chat that are still waiting to be built are merged into one request. Without
 * that, reading through a sanction would queue a request per post and send them all in the
 * instant the gate opens. `force_read` is decided when the request is built, see
 * [ChatPresence.viewMessagesForceIfClosed].
 */
internal class ViewAckQueue(
    private val td: TdSender,
    private val scope: () -> CoroutineScope,
    private val source: () -> TdApi.MessageSource,
) {
    private class Pending(val ids: LinkedHashSet<Long>) {
        lateinit var job: Job
    }

    /** Acks not built yet, by chat. Guarded by itself, together with each entry's ids. */
    private val pending = HashMap<Long, Pending>()

    /**
     * Queues [messageIds] at once, then waits for the request that carries them. Cancelling
     * the caller ends only the wait.
     */
    suspend fun ack(chatId: Long, messageIds: List<Long>) {
        if (messageIds.isEmpty()) return
        val job = synchronized(pending) {
            val waiting = pending[chatId]?.takeUnless { it.job.isCancelled || it.job.isCompleted }
            if (waiting != null) {
                waiting.ids += messageIds
                waiting.job
            } else {
                val fresh = Pending(LinkedHashSet(messageIds))
                fresh.job = scope().launch(start = CoroutineStart.LAZY) { send(chatId, fresh) }
                pending[chatId] = fresh
                fresh.job
            }
        }
        job.start()
        job.join()
    }

    private suspend fun send(chatId: Long, ack: Pending) {
        try {
            ChatPresence.viewMessagesForceIfClosed(td, chatId, source()) { seal(chatId, ack) }
        } finally {
            // Also when the request was never built (the client closed, the scope ended).
            seal(chatId, ack)
        }
    }

    /**
     * Closes [ack] to later ids and returns what it holds. Repeatable: the gate may re-arm
     * between two builds of the same request ([TdSender.sendBuilt]).
     */
    private fun seal(chatId: Long, ack: Pending): LongArray = synchronized(pending) {
        if (pending[chatId] === ack) pending.remove(chatId)
        ack.ids.toLongArray()
    }
}
