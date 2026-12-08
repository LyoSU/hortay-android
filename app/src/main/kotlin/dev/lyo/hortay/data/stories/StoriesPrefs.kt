package dev.lyo.hortay.data.stories

import androidx.compose.runtime.Immutable

/** How the "Головне" list orders its stories. */
enum class StoryOrder {
    /** Independent sources, views against each channel's usual, and recency ([storyImportance]). */
    Importance,

    /** Most recently updated first. */
    Time;

    companion object {
        fun fromStored(value: String?): StoryOrder = entries.firstOrNull { it.name == value } ?: Importance
    }
}

/**
 * Settings → Головне ([dev.lyo.hortay.data.SettingsStore.storiesPrefs]).
 *
 * @property inFeed a story several channels wrote folds into one row of the feed, and the
 *   feed header offers the list of stories ("Головне · N").
 * @property awayCard the "While you were away" card tops the "All" feed after a long break.
 * @property minSources independent sources a story needs (2, 3 or 4).
 * @property minSourcesChosen the reader picked [minSources] in Settings; while not, a thin pool
 *   lowers it to two ([storyMinSources]).
 * @property order how the list orders its stories.
 * @property reprintsOneSource forwards, near-identical copies and channels that forward each
 *   other count as one source.
 * @property pictureEvidence the same photograph links two posts whose texts alone fall short.
 *
 * [inFeed] and [awayCard] are off by default, like every feature beyond plain reading; with
 * both off the feed doesn't collect the digest, so no pass runs.
 */
@Immutable
data class StoriesPrefs(
    val inFeed: Boolean = false,
    val awayCard: Boolean = false,
    val minSources: Int = DEFAULT_STORY_MIN_SOURCES,
    val minSourcesChosen: Boolean = false,
    val order: StoryOrder = StoryOrder.Importance,
    val reprintsOneSource: Boolean = true,
    val pictureEvidence: Boolean = true,
)

/** What Settings offers for [StoriesPrefs.minSources]. */
val STORY_MIN_SOURCES_CHOICES: List<Int> = listOf(2, 3, 4)

const val DEFAULT_STORY_MIN_SOURCES = 3

/** A stored value outside [STORY_MIN_SOURCES_CHOICES] falls back to the default. */
internal fun storyMinSourcesFromStored(value: Int?): Int =
    value?.takeIf { it in STORY_MIN_SOURCES_CHOICES } ?: DEFAULT_STORY_MIN_SOURCES

/** The fewest sources a story ever needs, thin pool or not. */
internal const val STORY_THIN_POOL_MIN_SOURCES = 2

/**
 * Below this many posts per channel in the digest's 36 h horizon the pool is "thin": it holds
 * little more than each channel's latest post. Measured on a signed-in device with 444
 * channels right after a process start: 194 posts from 168 channels (1.15 per channel; 154
 * channels with exactly one), where three channels' LATEST posts must match for a story — two
 * to four stories; two sources gave five more, mostly genuine two-channel pairs. A pool the
 * app has watched for a while, or a guest pool (`web.db` keeps each channel's recent page),
 * holds several posts per active channel and stays above this.
 */
internal const val STORY_THIN_POSTS_PER_CHANNEL = 1.5

/** True when [recent] (the digest's horizon) has fewer than [STORY_THIN_POSTS_PER_CHANNEL] posts per channel. */
internal fun storyPoolThin(recent: List<dev.lyo.hortay.data.TimelinePost>): Boolean {
    if (recent.isEmpty()) return false
    val channels = recent.mapTo(HashSet()) { it.chatId }.size
    return recent.size < channels * STORY_THIN_POSTS_PER_CHANNEL
}

/**
 * The sources a story needs in this pass: the reader's choice when they made one in Settings,
 * otherwise the default — lowered to [STORY_THIN_POOL_MIN_SOURCES] while the pool is thin
 * ([storyPoolThin]), and back as soon as it isn't. Never below two. A two-source story still
 * counts a reprint, a forward or a channel that forwards the other as one source.
 */
internal fun storyMinSources(prefs: StoriesPrefs, recent: List<dev.lyo.hortay.data.TimelinePost>): Int = when {
    prefs.minSourcesChosen -> prefs.minSources
    storyPoolThin(recent) -> minOf(prefs.minSources, STORY_THIN_POOL_MIN_SOURCES)
    else -> prefs.minSources
}.coerceAtLeast(STORY_THIN_POOL_MIN_SOURCES)
