package dev.lyo.hortay.data.web

import android.util.Log
import dev.lyo.hortay.data.suspendRunCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Collections

/**
 * Names the forwards the `t.me/s/` list prints without a source.
 *
 * The list page leaves `.tgme_widget_message_forwarded_from_name` empty on many forwards
 * from public channels — measured 2026-12: every such forward on five Ukrainian and
 * Russian news channels (8 of 8) named its source, with a link, on that post's embed page
 * (`t.me/<channel>/<seq>?embed=1`). Without it a guest card read a bare "Forwarded" under
 * the forwarding channel, and nobody could tell where the post came from.
 *
 * On demand only: a card that shows an unnamed guest forward asks for it ([request], from
 * `LocalWebForwardResolver`), so only posts the reader actually sees cost a request — never
 * a sweep, never a fan-out over the feed. Requests run one at a time,
 * [SPACING_MS] apart, each post at most once per process (a failure is not retried until
 * the next launch), skipped — not queued — while the t.me client's backoff gate is up, and
 * skipped without a request when the stored source already has a name (a private channel
 * the list page names without a link). The name is written into the stored post
 * ([WebRepository.nameForwardSource]), which the feed flows pick up; later list fetches
 * keep it ([WebRepository] ingest, [WebPostDiff]).
 */
class WebForwardResolver(
    private val repository: WebRepository,
    private val fetchEmbed: suspend (username: String, seq: Long) -> String?,
    private val isGated: () -> Boolean,
    scope: CoroutineScope,
) {
    private val attempted: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val queue = Channel<Pair<String, Long>>(capacity = QUEUE_CAPACITY)

    init {
        scope.launch {
            for ((username, seq) in queue) {
                if (resolve(username, seq)) delay(SPACING_MS)
            }
        }
    }

    /**
     * Asks for the source of post [seq] of [username]; cheap to call on every composition
     * of the card. A full queue drops the request, and the post can ask again next launch.
     */
    fun request(username: String, seq: Long) {
        if (username.isBlank() || seq <= 0L) return
        val key = "${username.lowercase()}/$seq"
        if (!attempted.add(key)) return
        if (queue.trySend(username to seq).isFailure) attempted.remove(key)
    }

    /** True when a request went out, so the next one waits [SPACING_MS]. */
    private suspend fun resolve(username: String, seq: Long): Boolean {
        val stored = suspendRunCatching { repository.forwardSource(username, seq) }.getOrNull()
        if (stored?.isUnnamed != true) return false
        if (isGated()) {
            // Not this launch's last chance: let a later composition ask again.
            attempted.remove("${username.lowercase()}/$seq")
            return false
        }
        val html = fetchEmbed(username, seq) ?: return true
        val named = runCatching { TmePageParser.parseEmbedForward(html, seq) }.getOrNull()
        if (named == null || named.isUnnamed) {
            Log.i(TAG, "embed page names no forward source")
            return true
        }
        suspendRunCatching { repository.nameForwardSource(username, seq, named) }
            .onFailure { Log.w(TAG, "storing the forward source failed: ${it.javaClass.simpleName}") }
        return true
    }

    private companion object {
        const val TAG = "WebForwardResolver"

        /** Gap between two embed fetches: a screen of such forwards trickles in. */
        const val SPACING_MS = 1_000L

        /** Posts waiting at once; a scroll past dozens of them drops the rest. */
        const val QUEUE_CAPACITY = 32
    }
}
