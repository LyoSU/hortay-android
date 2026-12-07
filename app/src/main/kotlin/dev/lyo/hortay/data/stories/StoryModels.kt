package dev.lyo.hortay.data.stories

import androidx.compose.runtime.Immutable
import dev.lyo.hortay.data.TdMedia
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.isUnreadAt
import dev.lyo.hortay.ui.timeline.ChannelBadge
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/**
 * "4 → 5 загиблих": a later post of a story gives a different number for something an
 * earlier one counted. [from], [to] and [word] are null for a plain "Update · 09:40" — a later
 * post brought a new figure, but no clean before / after pair.
 *
 * @property word the counted word as the later post wrote it.
 * @property key the feed key of the post that brought it.
 */
@Immutable
data class StoryUpdate(
    val from: String?,
    val to: String?,
    val word: String?,
    val date: Long,
    val key: String,
)

/** One sentence quoted verbatim from a second source, with that source's channel. */
@Immutable
data class StoryQuote(
    val text: String,
    val channelName: String,
    val chatId: Long,
    val key: String,
)

/**
 * One source of the story screen's "how it developed" timeline.
 *
 * @property first the earliest post of the story ("First").
 * @property newFact brings a figure the earlier posts didn't have ("New").
 * @property repeats posts of other channels that said the same thing, folded under this one.
 * @property repeatReprints how many of [repeats] are forwards or verbatim copies.
 */
@Immutable
data class StoryTimelineEntry(
    val post: TimelinePost,
    val first: Boolean,
    val newFact: Boolean,
    val repeats: ImmutableList<TimelinePost>,
    val repeatReprints: Int,
)

/**
 * One item of the "Головне" digest: a story several channels covered, or ([trending]) one
 * channel's post that gathers views far faster than that channel's usual.
 *
 * @property id stable across recomputes: the key of the story's earliest post when it was
 *   first seen; kept when the story grows or merges with a younger one.
 * @property posts every post of the story, oldest first.
 * @property representative the post the headline is taken from.
 * @property photoPost the post whose first picture illustrates the story, if any.
 * @property channels the channels that wrote about it, earliest first.
 * @property sourceCount independent sources (forwards and copies counted with their origin).
 * @property velocityRatio how much faster than its channels' usual the story gathers views
 *   (1.0 = usual, 0 when unknown): for a story, [storyVelocity] over its sources; for a
 *   trending post, its own [velocityRatio].
 * @property pictures the story screen's photo strip: every picture of [posts] once, a
 *   near-identical copy another channel posted folded into the first one
 *   ([StoryPictureDeduper]).
 * @property copies posts a chat of the story published twice ([storySameChatCopies]: same
 *   text, same picture): left out of [posts] — and so of the timeline, the quote, the update
 *   and the source count — but still members of the story ([members]): its unread count, its
 *   read marks and the feed rows it folds cover them.
 */
@Immutable
data class Story(
    val id: String,
    val trending: Boolean,
    val posts: ImmutableList<TimelinePost>,
    val representative: TimelinePost,
    val photoPost: TimelinePost?,
    val channels: ImmutableList<ChannelBadge>,
    val sourceCount: Int,
    val firstDate: Long,
    val lastDate: Long,
    val update: StoryUpdate?,
    val quote: StoryQuote?,
    val velocityRatio: Double,
    val timeline: ImmutableList<StoryTimelineEntry>,
    val pictures: ImmutableList<TdMedia> = persistentListOf(),
    val copies: ImmutableList<TimelinePost> = persistentListOf(),
) {
    /** Every post of the story: [posts] plus the same-chat [copies] they stand for. */
    val members: List<TimelinePost> get() = if (copies.isEmpty()) posts else posts + copies

    /** Unread posts of the story under [cursorOf] (the chat's read cursor). */
    fun unreadCount(cursorOf: (Long) -> Long?): Int = members.count { it.isUnreadAt(cursorOf(it.chatId)) }

    /**
     * Per chat, the highest message id of the story (album members included): one
     * `ViewMessages` per chat with this id marks the whole story read.
     */
    fun readMarks(): Map<Long, Long> {
        val out = HashMap<Long, Long>()
        for (p in members) {
            val top = p.albumMessageIds.maxOrNull() ?: p.id
            if (top > (out[p.chatId] ?: Long.MIN_VALUE)) out[p.chatId] = top
        }
        return out
    }
}

/**
 * One pass of the digest.
 *
 * @property windowStartMs posts from here on count as "while you were away".
 * @property windowPostCount how many posts the window holds ("… from 236 posts").
 * @property storyBreak the break the window starts from; null when unknown (first launch)
 *   or too short, and the window is the last [STORY_MIN_WINDOW_MS] instead.
 * @property minSources the sources a story needed in this pass ([storyMinSources]).
 */
@Immutable
data class StoriesDigest(
    val stories: ImmutableList<Story>,
    val windowStartMs: Long,
    val windowPostCount: Int,
    val storyBreak: StoryBreak?,
    val computedAtMs: Long,
    val minSources: Int = DEFAULT_STORY_MIN_SOURCES,
) {
    fun story(id: String): Story? = stories.firstOrNull { it.id == id }
}
