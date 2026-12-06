package dev.lyo.hortay.ui.speech

import androidx.compose.ui.platform.LocalLocale
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import dev.lyo.hortay.data.TimelinePost
import dev.lyo.hortay.data.speech.PostLanguage
import dev.lyo.hortay.data.speech.SpeechKey

/**
 * Whether a post menu should offer "Translate" for [post]: `false` once [PostLanguage] finds
 * the post confidently (≥ [PostLanguage.TRANSLATE_HIDE_CONFIDENCE]) in the app's UI language —
 * translating it would hand back the same text. Unknown (API < 29, short or mixed text, no
 * classifier) keeps the offer.
 *
 * The first frame uses the cached answer when there is one; otherwise the offer shows and the
 * detection (off the main thread) withdraws it if needed — on-device detection usually returns
 * before the menu's enter animation settles. Gate only "Translate", never "Show original".
 */
@Composable
fun rememberTranslateOffered(post: TimelinePost): Boolean {
    val context = LocalContext.current
    val uiLocale = LocalLocale.current.platformLocale
    val text = post.content.captionPlain
    val key = remember(post.chatId, post.id) { SpeechKey(post.chatId, post.id) }
    val initial = remember(key, text, uiLocale) {
        PostLanguage.offerTranslate(PostLanguage.cached(key, text), uiLocale)
    }
    val offered by produceState(initial, key, text, uiLocale) {
        value = PostLanguage.offerTranslate(PostLanguage.detect(context, key, text), uiLocale)
    }
    return offered
}
