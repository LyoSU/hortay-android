package dev.lyo.hortay.data.stories

import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.ui.timeline.dominantStoryScript
import dev.lyo.hortay.ui.timeline.feedKey

/**
 * The language a post is written in, as a BCP-47 tag (only its language subtag is read), or
 * null when it can't tell. On a device: the platform's on-device language identification
 * ([PlatformStoryLanguageDetector]); in tests a fake. Called off the main thread, from the
 * digest pass only, for a few dozen posts at most ([StoryLanguageCache]).
 */
fun interface StoryLanguageDetector {
    fun detect(text: String): String?
}

/**
 * The language the reader reads the app in — the app's own language choice, else the
 * system's — and the Unicode script it is written in (null when unknown), the fallback when a
 * post's language can't be detected.
 */
data class StoryReaderLanguage(val language: String, val script: Character.UnicodeScript?)

/**
 * The language subtag of [tag], lower case, with Java's legacy codes folded to the current
 * ones ("in" → "id", "iw" → "he", "ji" → "yi"): `pt-BR` and `pt` are one language here.
 */
internal fun storyLanguageCode(tag: String?): String? {
    val language = tag?.trim()?.replace('_', '-')?.substringBefore('-')?.lowercase()
    if (language.isNullOrEmpty() || language == "und") return null
    return when (language) {
        "in" -> "id"
        "iw" -> "he"
        "ji" -> "yi"
        else -> language
    }
}

/** Posts' languages for the digest, bounded and kept only for the process's session. */
internal const val STORY_LANGUAGE_CACHE_SIZE = 512

/** Characters of a post handed to the detector: its opening is enough to tell the language. */
internal const val STORY_LANGUAGE_MAX_CHARS = 600

/**
 * Detected languages by post key and edit version, an LRU of [capacity] entries (a "can't
 * tell" is remembered too). Memory only; [StoryEngine.clear] empties it on a session end. NOT
 * thread-safe: the engine's caller serialises passes.
 */
internal class StoryLanguageCache(
    private val detector: StoryLanguageDetector,
    private val capacity: Int = STORY_LANGUAGE_CACHE_SIZE,
) {
    private val entries = object : LinkedHashMap<String, String>(capacity, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > capacity
    }

    /** Detector calls so far — a cache miss each. */
    var detectCalls: Int = 0
        private set

    fun languageOf(post: TimelinePost): String? {
        val key = "${post.feedKey()}#${post.editDate}"
        entries[key]?.let { return it.ifEmpty { null } }
        val text = post.publishedContent.captionPlain.trim().take(STORY_LANGUAGE_MAX_CHARS)
        val language = if (text.isEmpty()) {
            null
        } else {
            detectCalls++
            storyLanguageCode(runCatching { detector.detect(text) }.getOrNull())
        }
        entries[key] = language.orEmpty()
        return language
    }

    fun clear() = entries.clear()

    private companion object {
        const val LOAD_FACTOR = 0.75f
    }
}

/**
 * How a post's language relates to the reader's ([storyReaderMatch]).
 *
 * Only [Reader] attracts the title; [Script] — the reader's script where the language can't
 * be told (no detector below Android 10, or too little text) — takes it only from [None].
 * A post detected in another language ([Foreign]) is never displaced by a mere script match:
 * that is the case the script can't tell, Ukrainian and Russian being both Cyrillic.
 */
internal enum class StoryReaderMatch {
    /** Detected, and the reader's language. */
    Reader,

    /** Not detected, written in the reader's script. */
    Script,

    /** Detected, another language. */
    Foreign,

    /** Not detected, another script. */
    None,
    ;

    /** Whether a post matching like this should head a story instead of one matching [other]. */
    fun beats(other: StoryReaderMatch): Boolean = when (this) {
        Reader -> other != Reader
        Script -> other == None
        Foreign, None -> false
    }
}

/** How [post] matches the [reader]'s language; [languages] null = no detector (script only). */
internal fun storyReaderMatch(post: TimelinePost, reader: StoryReaderLanguage, languages: StoryLanguageCache?): StoryReaderMatch {
    val detected = languages?.languageOf(post)
    if (detected != null) return if (detected == reader.language) StoryReaderMatch.Reader else StoryReaderMatch.Foreign
    val script = reader.script ?: return StoryReaderMatch.None
    val own = dominantStoryScript(post.publishedContent.captionPlain)
    return if (own == script) StoryReaderMatch.Script else StoryReaderMatch.None
}
