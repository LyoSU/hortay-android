package dev.lyo.hortay.data.search

import androidx.compose.runtime.Immutable
import dev.lyo.hortay.data.TdSender
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.suspendRunCatching
import dev.lyo.hortay.data.warnUnlessCancelled
import org.drinkless.tdlib.TdApi

/**
 * Search across public channels the account doesn't follow — the "All of Telegram" tab of the
 * signed-in post search. Two Telegram sources, both free:
 *
 * - `searchPublicPosts`: Telegram's global post search. The server grants a few free queries
 *   a day and charges Telegram Stars past them. **This app never pays**: every call passes
 *   `star_count = 0`, and it runs only when `getPublicPostSearchLimits` says the query is
 *   free (a repeat of a paid-for query, or free queries left today). A spent quota is shown
 *   to the reader with the time until the next free query — never an offer to pay.
 *   Each call spends a free query, so the UI runs it only on an explicit request (a button or
 *   the keyboard's search key), never on a debounce while typing.
 * - `searchPublicMessagesByTag` for a lone `#hashtag` / `$cashtag`: not quota-limited, so it
 *   runs like any search.
 *
 * Results are mapped by the same offline mapper as the own-channel search
 * ([dev.lyo.hortay.data.posts.PostsRepository.mapForeignMessages]) and never enter the feed
 * pool. One page per query, no pagination: a next page would spend another free query.
 */
class PublicPostSearch(
    private val td: TdSender,
    private val mapMessages: suspend (List<TdApi.Message>) -> List<TimelinePost>,
) {
    /** The free quota for [query], or null when Telegram couldn't tell (offline, an error). */
    suspend fun quota(query: String): PublicSearchQuota? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null
        return suspendRunCatching { td.send(TdApi.GetPublicPostSearchLimits(trimmed)) }
            .warnUnlessCancelled(TAG, "getPublicPostSearchLimits")
            .getOrNull()
            ?.toQuota()
    }

    /**
     * Runs the free public search for [query]. Checks the quota first and sends nothing when
     * the query would cost Stars; the answer then carries [PublicSearchQuota.Exhausted].
     */
    suspend fun search(query: String): PublicSearchResult {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return PublicSearchResult.Failed
        val quota = quota(trimmed) ?: return PublicSearchResult.Failed
        if (quota is PublicSearchQuota.Exhausted) return PublicSearchResult.LimitReached(quota)
        val found = suspendRunCatching {
            td.send(TdApi.SearchPublicPosts(trimmed, "", PAGE_LIMIT, FREE_STAR_COUNT))
        }
            .warnUnlessCancelled(TAG, "searchPublicPosts")
            .getOrNull() ?: return PublicSearchResult.Failed
        val after = found.searchLimits?.toQuota() ?: quota
        if (found.areLimitsExceeded) {
            return PublicSearchResult.LimitReached(after as? PublicSearchQuota.Exhausted ?: PublicSearchQuota.Exhausted(0))
        }
        val posts = mapMessages(found.messages.orEmpty().toList())
        return PublicSearchResult.Found(posts, after)
    }

    /** Public posts carrying the hashtag or cashtag [tag] (with its `#` / `$`). */
    suspend fun searchTag(tag: String): List<TimelinePost>? {
        val trimmed = tag.trim()
        if (!isTagQuery(trimmed)) return emptyList()
        val found = suspendRunCatching { td.send(TdApi.SearchPublicMessagesByTag(trimmed, "", PAGE_LIMIT)) }
            .warnUnlessCancelled(TAG, "searchPublicMessagesByTag")
            .getOrNull() ?: return null
        return mapMessages(found.messages.orEmpty().toList())
    }

    companion object {
        private const val TAG = "PublicPostSearch"
        private const val PAGE_LIMIT = 50

        /** `star_count` of every public search: zero, the free search. Never anything else. */
        private const val FREE_STAR_COUNT = 0L

        /** A lone hashtag or cashtag — searched by tag, outside the daily quota. */
        fun isTagQuery(query: String): Boolean {
            val q = query.trim()
            return q.length >= 2 && (q[0] == '#' || q[0] == '$') && q.none { it.isWhitespace() }
        }
    }
}

/** Telegram's free quota of public post searches, as it applies to one query. */
@Immutable
sealed interface PublicSearchQuota {
    /** The query is free: a repeat of a query already searched, or free queries left today. */
    data class Free(val remaining: Int, val daily: Int) : PublicSearchQuota

    /** No free query left today; the next one comes in [nextFreeInSeconds] (0 = unknown). */
    data class Exhausted(val nextFreeInSeconds: Int) : PublicSearchQuota
}

sealed interface PublicSearchResult {
    data class Found(val posts: List<TimelinePost>, val quota: PublicSearchQuota) : PublicSearchResult
    data class LimitReached(val quota: PublicSearchQuota.Exhausted) : PublicSearchResult
    data object Failed : PublicSearchResult
}

/**
 * Free when the query repeats one already searched (`is_current_query_free` — measured: it is
 * false for a new query even with free queries left) or free queries remain today and the next
 * one may go now. The call itself passes `star_count = 0`, so a query the server would charge
 * fails instead of costing Stars.
 */
internal fun TdApi.PublicPostSearchLimits.toQuota(): PublicSearchQuota =
    if (isCurrentQueryFree || (remainingFreeQueryCount > 0 && nextFreeQueryIn <= 0)) {
        PublicSearchQuota.Free(
            remaining = remainingFreeQueryCount.coerceAtLeast(0),
            daily = dailyFreeQueryCount.coerceAtLeast(0),
        )
    } else {
        PublicSearchQuota.Exhausted(nextFreeQueryIn.coerceAtLeast(0))
    }
