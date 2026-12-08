package dev.lyo.hortay.data.newsfeed

import androidx.compose.runtime.Immutable
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.bookmarkKey
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import org.drinkless.tdlib.TdApi

/**
 * State of the "For you" list — Telegram's server-ranked recommendations
 * (`getRecommendedNewsfeed`). [Error] keeps the items a failed refresh would have replaced,
 * so pull-to-refresh offline never blanks a list the reader was looking at.
 */
@Immutable
sealed interface ForYouState {
    data object Idle : ForYouState
    data object Loading : ForYouState
    data class Ready(val items: PersistentList<ForYouItem>, val refreshing: Boolean = false) : ForYouState
    data class Error(
        val message: String?,
        val items: PersistentList<ForYouItem> = persistentListOf(),
    ) : ForYouState
}

/** One row of the "For you" list, in the server's rank order. [key] is stable across loads. */
@Immutable
sealed interface ForYouItem {
    val key: String

    /** A recommended post; an album is ONE post. [rank] is the server's 1-based rank. */
    data class Post(val post: TimelinePost, val rank: Int) : ForYouItem {
        override val key: String get() = "post:${post.bookmarkKey()}"
    }

    /** The server asks for the reader's interest topics at this position. */
    data object InterestPicker : ForYouItem {
        override val key: String get() = "interests"
    }
}

/** A newsfeed interest topic (td_api.tl `newsfeedInterestCategory`). */
@Immutable
data class NewsfeedInterest(val id: Int, val title: String, val emoji: String, val customEmojiId: Long)

/** The offered topics and the ids the reader picked (td_api.tl `newsfeedInterestCategories`). */
@Immutable
data class NewsfeedInterests(val categories: PersistentList<NewsfeedInterest>, val selected: PersistentSet<Int>)

/**
 * Telegram's newsfeed gate: `is_newsfeed_available`, and Premium when the server sets
 * `need_premium_for_newsfeed` (td_api.tl: every newsfeed method "can be used only by
 * Telegram Premium users" then). Pure so the gate is testable without a client.
 */
internal fun newsfeedAvailable(isAvailable: Boolean, needPremium: Boolean, isPremium: Boolean): Boolean =
    isAvailable && (!needPremium || isPremium)

/** Every message of [items], in list order — the input of the foreign-message mapping. */
internal fun newsfeedMessages(items: Array<out TdApi.NewsfeedItem>?): List<TdApi.Message> {
    if (items.isNullOrEmpty()) return emptyList()
    val out = ArrayList<TdApi.Message>(items.size)
    for (item in items) {
        when (item) {
            is TdApi.NewsfeedItemMessage -> item.message?.let(out::add)
            is TdApi.NewsfeedItemMessageAlbum -> item.messages?.filterNotNullTo(out)
            else -> Unit
        }
    }
    return out
}

/**
 * Lays [posts] (already mapped, albums merged into one card) out in the order of [items]:
 * a message item becomes the card holding its id, an album item the card holding its first
 * member, the interest block [ForYouItem.InterestPicker] at its own position. A card listed
 * twice (two members of one album recommended separately) keeps its first, best-ranked
 * place; an item whose message didn't map (unsupported content, unresolvable chat) drops.
 */
internal fun buildForYouItems(
    items: Array<out TdApi.NewsfeedItem>?,
    posts: List<TimelinePost>,
): PersistentList<ForYouItem> {
    if (items.isNullOrEmpty()) return persistentListOf()
    val byMessage = HashMap<Pair<Long, Long>, TimelinePost>(posts.size * 2)
    for (p in posts) {
        byMessage[p.chatId to p.id] = p
        for (id in p.albumMessageIds) byMessage.putIfAbsent(p.chatId to id, p)
    }
    val seen = HashSet<String>()
    val out = ArrayList<ForYouItem>(items.size)
    for (item in items) {
        val row: ForYouItem? = when (item) {
            is TdApi.NewsfeedItemMessage -> item.message
                ?.let { byMessage[it.chatId to it.id] }
                ?.let { ForYouItem.Post(it, item.recommendationRank) }
            is TdApi.NewsfeedItemMessageAlbum -> item.messages?.firstNotNullOfOrNull { m ->
                m?.let { byMessage[it.chatId to it.id] }
            }?.let { ForYouItem.Post(it, item.firstRecommendationRank) }
            is TdApi.NewsfeedItemInterestCategories -> ForYouItem.InterestPicker
            else -> null
        }
        if (row != null && seen.add(row.key)) out += row
    }
    return out.toPersistentList()
}

/** [items] without the row keyed [key]; the index it held, or -1. */
internal fun PersistentList<ForYouItem>.withoutKey(key: String): Pair<PersistentList<ForYouItem>, Int> {
    val index = indexOfFirst { it.key == key }
    return if (index < 0) this to -1 else removeAt(index) to index
}
