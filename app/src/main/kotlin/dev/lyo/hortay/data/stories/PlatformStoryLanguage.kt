package dev.lyo.hortay.data.stories

import android.content.Context
import android.icu.util.ULocale
import android.os.Build
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import androidx.annotation.RequiresApi
import dev.lyo.hortay.data.LocaleStore
import java.util.Locale

/**
 * Least confidence of the platform's top language hypothesis to count. Below it a post is
 * "can't tell" and falls back to its script ([storyReaderMatch]).
 */
internal const val STORY_LANGUAGE_MIN_CONFIDENCE = 0.6f

/**
 * The platform's on-device language identification ([android.view.textclassifier.TextClassifier.detectLanguage],
 * Android 10+): offline, system-provided, no download and no Google Play dependency. Blocking —
 * call it off the main thread (the digest pass runs on `Dispatchers.Default`). Null on older
 * Android, where the digest compares scripts instead.
 */
internal fun platformStoryLanguageDetector(context: Context): StoryLanguageDetector? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) PlatformStoryLanguageDetector(context.applicationContext) else null

@RequiresApi(Build.VERSION_CODES.Q)
private class PlatformStoryLanguageDetector(private val context: Context) : StoryLanguageDetector {
    override fun detect(text: String): String? {
        val manager = context.getSystemService(TextClassificationManager::class.java) ?: return null
        val result = manager.textClassifier.detectLanguage(TextLanguage.Request.Builder(text).build())
        if (result.localeHypothesisCount == 0) return null
        val top = result.getLocale(0)
        return top.toLanguageTag().takeIf { result.getConfidenceScore(top) >= STORY_LANGUAGE_MIN_CONFIDENCE }
    }
}

/**
 * The reader's language for the digest: the app's own language choice ([LocaleStore]), else
 * the default locale, with its likely script (ICU's likely subtags: "uk" → Cyrillic).
 * Cheap enough to read once per pass, off the main thread.
 */
internal fun readerStoryLanguage(context: Context): StoryReaderLanguage? {
    val tag = LocaleStore.read(context) ?: Locale.getDefault().toLanguageTag()
    val language = storyLanguageCode(tag) ?: return null
    val script = runCatching {
        val code = ULocale.addLikelySubtags(ULocale.forLanguageTag(tag)).script
        if (code.isNullOrEmpty()) null else Character.UnicodeScript.forName(code)
    }.getOrNull()
    return StoryReaderLanguage(language, script)
}
