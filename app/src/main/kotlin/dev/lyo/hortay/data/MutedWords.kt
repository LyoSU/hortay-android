package dev.lyo.hortay.data

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.IdentityHashMap

/**
 * Words and hashtags the reader does not want in the merged feed. A post whose text
 * contains any of them is left out of the feed in both modes — the same read-side,
 * feed-only scope as [IgnoredChannelsStore]: opening the channel itself still shows
 * everything, and removing a word brings its posts back without a refresh.
 *
 * Entries are stored trimmed and lower-cased; matching is a case-insensitive substring
 * test (see [MutedWordsFilter]).
 *
 * The “Hide ads” switch lives here too: it is the same kind of read-side feed filter
 * (posts the channel marked as advertising, see [AdDetector]) and travels through the
 * same pipeline as [rules], so ads leave the feed exactly the way muted posts do.
 */
class MutedWordsStore(context: Context) {

    private val dataStore = context.applicationContext.mutedWordsDataStore

    val words: Flow<ImmutableSet<String>> = dataStore.data
        .map { prefs -> prefs[KEY_WORDS]?.toPersistentSet() ?: persistentSetOf() }
        .distinctUntilChanged()

    /** “Hide ads” in Settings → Feed; off unless the reader turned it on. */
    val hideAds: Flow<Boolean> = dataStore.data
        .map { prefs -> prefs[KEY_HIDE_ADS] ?: DEFAULT_HIDE_ADS }
        .distinctUntilChanged()

    /** Words and the ad switch as one value — what the feed filters apply. */
    val rules: Flow<MuteRules> = combine(words, hideAds) { words, hideAds -> MuteRules(words, hideAds) }
        .distinctUntilChanged()

    suspend fun setHideAds(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_HIDE_ADS] = enabled }
    }

    /** Adds [raw]; returns false when it is too short to be a usable filter. */
    suspend fun add(raw: String): Boolean {
        val word = normalize(raw) ?: return false
        dataStore.edit { prefs -> prefs[KEY_WORDS] = (prefs[KEY_WORDS] ?: emptySet()) + word }
        return true
    }

    suspend fun remove(word: String) {
        dataStore.edit { prefs -> prefs[KEY_WORDS] = (prefs[KEY_WORDS] ?: emptySet()) - word }
    }

    companion object {
        private val KEY_WORDS = stringSetPreferencesKey("muted_words")
        private val KEY_HIDE_ADS = booleanPreferencesKey("hide_ads")

        /**
         * Off by default, like every feature beyond plain reading — the reader opts in.
         * Measured on 2 571 posts from 41 channels in ten languages, the [AdDetector]
         * rules hid no post that wasn't marked as advertising, so turning it on is safe.
         */
        const val DEFAULT_HIDE_ADS = false

        /** Shortest entry accepted: a single letter would match nearly every post. */
        const val MIN_WORD_LENGTH = 2
        const val MAX_WORD_LENGTH = 64

        /** Trimmed, lower-cased, inner whitespace collapsed; null when unusable. */
        fun normalize(raw: String): String? {
            val word = raw.trim().lowercase().replace(MUTED_WHITESPACE, " ")
            return word.takeIf { it.length in MIN_WORD_LENGTH..MAX_WORD_LENGTH }
        }
    }
}

/** Any run of whitespace, no-break and other Unicode spaces and line breaks included. */
private val MUTED_WHITESPACE = Regex("[\\s\\p{Z}]+")

private val Context.mutedWordsDataStore by preferencesDataStore(
    name = "muted_words",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/** What [MutedWordsFilter] drops: posts with one of [words], and ads when [hideAds]. */
@Immutable
data class MuteRules(val words: Set<String>, val hideAds: Boolean) {
    val isEmpty: Boolean get() = words.isEmpty() && !hideAds

    fun mutes(post: TimelinePost): Boolean =
        MutedWordsFilter.isMuted(post.publishedContent.captionPlain, words) || (hideAds && AdDetector.isAd(post))

    companion object {
        val NONE = MuteRules(emptySet(), hideAds = false)
    }
}

/**
 * Drops the posts whose text contains a muted word, and the ads when the reader hides them.
 *
 * A substring test, not a whole-word one: Ukrainian, Russian and Polish inflect, so a
 * reader muting "реклам" expects "реклама" and "рекламу" gone too, and a hashtag is
 * matched the same way with its `#`. A phrase of several words matches across any whitespace,
 * so a no-break space or a line break between them doesn't let the post through.
 *
 * The feed flow re-emits on every counter tick with nearly all posts unchanged, so the
 * verdict is remembered per [PostContent] instance (posts are immutable and keep their
 * content object across emissions) and only new or edited posts are scanned again. The
 * ad rules also read the post's buttons, so a verdict is reused only while the post keeps
 * the same [InlineKeyboard] instance too — a keyboard edit re-scans the post. The
 * memo is rebuilt on each pass, which bounds it to the posts currently in the feed.
 * Not thread-safe: one instance belongs to one flow collector.
 */
class MutedWordsFilter {

    private var memoRules: MuteRules = MuteRules.NONE
    private var memo = IdentityHashMap<PostContent, Verdict>()

    /** A remembered verdict and the keyboard it was computed with. */
    private class Verdict(val keyboard: InlineKeyboard?, val muted: Boolean)

    /**
     * Keys of the posts the last [apply] kept only because they are saved: a muted word
     * must not make a bookmark vanish from the Saved tab, so those rows stay in the
     * list and the feed drops them by key instead (see `PostsRepository.mutedSavedKeys`).
     */
    var savedOnly: PersistentSet<String> = persistentSetOf()
        private set

    fun apply(
        posts: List<TimelinePost>,
        words: Set<String>,
        savedKeys: Set<String> = emptySet(),
    ): List<TimelinePost> = apply(posts, MuteRules(words, hideAds = false), savedKeys)

    fun apply(
        posts: List<TimelinePost>,
        rules: MuteRules,
        savedKeys: Set<String> = emptySet(),
    ): List<TimelinePost> {
        if (rules.isEmpty) {
            if (memo.isNotEmpty()) memo = IdentityHashMap()
            memoRules = rules
            savedOnly = persistentSetOf()
            return posts
        }
        val previous = if (rules == memoRules) memo else null
        val next = IdentityHashMap<PostContent, Verdict>(posts.size)
        val mutedFlags = BooleanArray(posts.size)
        var anyMuted = false
        for ((index, post) in posts.withIndex()) {
            // What the channel published: a bot's private version for this reader never
            // decides whether the post is filtered (see TimelinePost.ephemeralOriginal).
            val content = post.publishedContent
            val keyboard = post.publishedKeyboard
            val cached = previous?.get(content)?.takeIf { it.keyboard === keyboard }
            val muted = cached?.muted ?: rules.mutes(post)
            next[content] = cached ?: Verdict(keyboard, muted)
            mutedFlags[index] = muted
            if (muted) anyMuted = true
        }
        memo = next
        memoRules = rules
        if (!anyMuted) {
            savedOnly = persistentSetOf()
            return posts
        }
        val kept = HashSet<String>()
        val out = posts.filterIndexed { index, post ->
            if (!mutedFlags[index]) return@filterIndexed true
            val key = post.bookmarkKey()
            (key in savedKeys).also { saved -> if (saved) kept += key }
        }
        savedOnly = if (kept.isEmpty()) persistentSetOf() else kept.toPersistentSet()
        return out
    }

    companion object {
        fun isMuted(text: String, words: Set<String>): Boolean {
            if (text.isEmpty()) return false
            if (words.any { text.contains(it, ignoreCase = true) }) return true
            val phrases = words.filter { ' ' in it }
            if (phrases.isEmpty()) return false
            val flat = MUTED_WHITESPACE.replace(text, " ")
            return phrases.any { flat.contains(it, ignoreCase = true) }
        }
    }
}
