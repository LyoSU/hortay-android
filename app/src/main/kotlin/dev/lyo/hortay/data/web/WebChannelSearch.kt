package dev.lyo.hortay.data.web

import dev.lyo.hortay.data.StringResolver
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.suspendRunCatching
import dev.lyo.hortay.data.warnRedactedUnlessCancelled
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList

/** Outcome of one [WebChannelSearch.search] request. */
sealed interface WebSearchResult {
    /** Matches newest first; [nextBefore] asks for the older ones, null when there are none. */
    data class Page(val posts: ImmutableList<TimelinePost>, val nextBefore: Long?) : WebSearchResult

    /** The shared t.me rate-limit backoff holds or t.me answered 429; nothing was waited on. */
    data object RateLimited : WebSearchResult

    /** Network error, or an answer that carried no page. */
    data object Failed : WebSearchResult
}

/**
 * Post search inside one guest channel, done by t.me itself (`t.me/s/<channel>?q=`), so it
 * reaches the channel's whole history and not only what `web.db` holds. One request per call:
 * the reader's own typing (debounced by the caller) or scrolling to the end of the results.
 * It never waits on the shared rate-limit gate, like [WebPostLocator].
 *
 * Results are mapped in memory and **never stored**: a search page lists scattered posts, and
 * storing it as a page would delete every stored post it skips. t.me marks the words it
 * matched (`<mark>`), which the mapped text carries as `FormattedText.Style.SearchMatch`.
 *
 * There is no such search across channels without an account: `t.me/s/?q=` is Telegram's home
 * page. **Don't** fan this out over the followed channels — a request per channel per typed
 * word is what t.me's rate limit is for.
 */
internal class WebChannelSearch(
    private val strings: StringResolver,
    private val isGated: () -> Boolean,
    private val fetch: suspend (username: String, query: String, before: Long?) -> FetchResult,
    private val onPage: (WebChannelPage) -> Unit = {},
) {
    suspend fun search(username: String, query: String, before: Long? = null): WebSearchResult {
        if (isGated()) return WebSearchResult.RateLimited
        val key = username.lowercase()
        return suspendRunCatching {
            when (val result = fetch(key, query.take(MAX_QUERY_CHARS), before)) {
                is FetchResult.Page -> {
                    val page = result.page
                    onPage(page)
                    WebSearchResult.Page(
                        posts = page.posts.filter { it.belongsTo(key) }
                            .map { it.toUnstoredTimelinePost(page, strings) }
                            .sortedByDescending { it.id }
                            .toImmutableList(),
                        // Only ever downwards, so a page that repeats itself ends the walk.
                        nextBefore = page.moreBefore?.takeIf { before == null || it < before },
                    )
                }
                is FetchResult.RateLimited -> WebSearchResult.RateLimited
                else -> WebSearchResult.Failed
            }
        }.warnRedactedUnlessCancelled(TAG, "channel search").getOrElse { WebSearchResult.Failed }
    }

    private companion object {
        const val TAG = "WebChannelSearch"

        /** Longer input is a pasted paragraph, not a search; keeps the URL within reason. */
        const val MAX_QUERY_CHARS = 200
    }
}
