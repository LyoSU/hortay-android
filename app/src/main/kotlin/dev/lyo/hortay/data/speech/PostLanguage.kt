package dev.lyo.hortay.data.speech

import android.content.Context
import android.os.Build
import android.util.LruCache
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * On-device language detection for a post's text, through the platform
 * [android.view.textclassifier.TextClassifier.detectLanguage] (API 29+). Nothing leaves the
 * device: the classifier is the system's own (Android System Intelligence or the platform's
 * local model) — no Google Play services, no network. Below API 29 every answer is `null`.
 *
 * Used for the voice of "Listen" ([PostSpeaker]) and to hide "Translate" on a post already in
 * the reader's app language ([offerTranslate]).
 *
 * The classifier may block (it can bind to a system service), so [detect] always runs it on
 * [Dispatchers.Default] — never call the platform API on the main thread. Answers, misses
 * included, are kept in a small LRU keyed by the post and a hash of its text, so an edit that
 * rewrites the text is detected again. The cache holds only language codes, but its keys are
 * an account's message ids: [clear] it with the session.
 */
object PostLanguage {

    /** A detection at or above this confidence hides "Translate" for a post in the app language. */
    const val TRANSLATE_HIDE_CONFIDENCE = 0.8f

    /** A detection at or above this confidence picks the "Listen" voice. */
    const val VOICE_CONFIDENCE = 0.5f

    private const val MAX_SAMPLE_CHARS = 1000
    private const val CACHE_ENTRIES = 256

    /** Top hypothesis: a bare ISO 639 language code ([normalizeLanguage]d) and its confidence. */
    @Immutable
    data class Detected(val language: String, val confidence: Float)

    private data class CacheKey(val post: SpeechKey, val textHash: Int)

    /** Negative-cache marker: detection ran and gave nothing usable. */
    private val UNKNOWN = Detected("", 0f)

    private val cache = LruCache<CacheKey, Detected>(CACHE_ENTRIES)

    /** The cached answer for [post] with [rawText], `null` when not detected yet or unknown. */
    fun cached(post: SpeechKey, rawText: String): Detected? =
        cache.get(CacheKey(post, rawText.hashCode()))?.takeIf { it !== UNKNOWN }

    /**
     * Detect the language of [rawText] (the post's plain text; links and emoji are dropped
     * first, see [SpeechText.clean]). `null` below API 29, for blank text, or when the
     * classifier has no answer.
     */
    suspend fun detect(context: Context, post: SpeechKey, rawText: String): Detected? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val key = CacheKey(post, rawText.hashCode())
        cache.get(key)?.let { return it.takeIf { hit -> hit !== UNKNOWN } }
        val app = context.applicationContext
        val result = withContext(Dispatchers.Default) {
            val sample = SpeechText.clean(rawText).take(MAX_SAMPLE_CHARS)
            if (sample.isBlank()) null else detectBlocking(app, sample)
        }
        cache.put(key, result ?: UNKNOWN)
        return result
    }

    /**
     * Whether to offer "Translate" for a post whose language is [detected] to a reader whose
     * app language is [uiLocale]: hidden only when the post is confidently
     * (≥ [TRANSLATE_HIDE_CONFIDENCE]) in that language. Unknown → offered.
     */
    fun offerTranslate(detected: Detected?, uiLocale: Locale): Boolean {
        if (detected == null || detected.confidence < TRANSLATE_HIDE_CONFIDENCE) return true
        return detected.language != normalizeLanguage(uiLocale.language)
    }

    /** Wipe the cache (logout). */
    fun clear() = cache.evictAll()

    /**
     * A bare lower-case language code, with Java's legacy codes mapped to the ISO ones the
     * classifier returns (`in` → `id`, `iw` → `he`, `ji` → `yi`). `und` and blank → blank.
     */
    fun normalizeLanguage(code: String): String {
        val bare = code.substringBefore('-').substringBefore('_').lowercase(Locale.ROOT)
        return when (bare) {
            "in" -> "id"
            "iw" -> "he"
            "ji" -> "yi"
            "und" -> ""
            else -> bare
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun detectBlocking(context: Context, sample: String): Detected? = runCatching {
        val manager = context.getSystemService(TextClassificationManager::class.java)
            ?: return@runCatching null
        val result = manager.textClassifier.detectLanguage(TextLanguage.Request.Builder(sample).build())
        if (result.localeHypothesisCount == 0) return@runCatching null
        val top = result.getLocale(0)
        val language = normalizeLanguage(top.language)
        if (language.isEmpty()) null else Detected(language, result.getConfidenceScore(top))
    }.getOrNull()
}
