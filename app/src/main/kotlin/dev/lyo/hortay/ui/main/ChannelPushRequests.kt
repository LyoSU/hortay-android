package dev.lyo.hortay.ui.main

/**
 * Channel opens waiting on their history prefetch (see `pushChannel` in [MainScaffold]).
 *
 * One prefetch runs per channel, and of all taps made meanwhile only the LATEST may land:
 * tapping A, then B, then A again opens A, at the message the last tap asked for. A push also
 * stands down when the back stack's top changed since its tap — the reader went elsewhere.
 * Main thread only.
 */
internal class ChannelPushRequests {
    class Push(val scrollTo: Long?, val onPushed: (() -> Unit)?, val intent: Int, val topAtTap: Any?, val replace: Boolean)

    private val pending = HashMap<Long, Push>()
    private var latestIntent = 0

    /**
     * Records a tap on [chatId]. True when the caller must start the prefetch; false when one
     * already runs for this channel and will land this request instead of the earlier one.
     * [replace]: the channel was picked in the list beside the detail pane ([openDetail]).
     */
    fun request(
        chatId: Long,
        scrollTo: Long?,
        topAtTap: Any?,
        onPushed: (() -> Unit)?,
        replace: Boolean = false,
    ): Boolean {
        val previous = pending[chatId]
        // A repeated tap keeps the first one's follow-up: opening from search closes the
        // overlay on the first tap, so the second no longer knows to bring it back.
        pending[chatId] = Push(scrollTo, onPushed ?: previous?.onPushed, ++latestIntent, topAtTap, replace)
        return previous == null
    }

    /** The push to perform now that [chatId]'s prefetch is done, or null when it was superseded. */
    fun landing(chatId: Long, top: Any?): Push? =
        pending[chatId]?.takeIf { it.intent == latestIntent && it.topAtTap == top }

    /** [chatId]'s prefetch ended, landed or not. */
    fun finish(chatId: Long) {
        pending.remove(chatId)
    }
}
