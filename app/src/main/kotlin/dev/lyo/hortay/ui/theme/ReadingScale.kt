package dev.lyo.hortay.ui.theme

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isSpecified

/**
 * Multiplier for READING text only — post bodies (feed, channel, comments) and rich-article
 * paragraphs / headings. Chrome, labels and counters never read it. Provided by [HortayTheme]
 * from [dev.lyo.hortay.data.ReadingTextSize.scale]; `1f` outside the theme (previews, tests).
 *
 * Static local: it changes only when the user picks another size in Settings, and then every
 * reader of it SHOULD recompose — a dynamic local would only add per-read tracking cost on the
 * hottest composable in the app (the post body).
 */
val LocalReadingScale = staticCompositionLocalOf { 1f }

/**
 * [this] with font size and line height multiplied by [scale] together, so the line rhythm
 * stays proportional. Unspecified units are left alone (multiplying `TextUnit.Unspecified`
 * throws), and `1f` returns the same instance so the default size allocates nothing.
 */
fun TextStyle.scaledForReading(scale: Float): TextStyle {
    if (scale == 1f) return this
    return copy(
        fontSize = fontSize.scaledBy(scale),
        lineHeight = lineHeight.scaledBy(scale),
    )
}

private fun TextUnit.scaledBy(scale: Float): TextUnit = if (isSpecified) this * scale else this

/**
 * [this] with [LineBreak.Paragraph] — the high-quality (whole-paragraph optimal) line breaker
 * instead of Compose's default greedy [LineBreak.Simple]. For multi-line READING bodies only
 * (post text, captions, comments, quotes, article paragraphs): it evens out the ragged right
 * edge of long Ukrainian / Russian words. Never apply it to titles, labels, chips, counters or
 * editable text — the optimal breaker re-balances earlier lines as later text changes, which
 * makes a text field jump while typing, and buys nothing on a single line.
 *
 * Deliberately WITHOUT `Hyphens.Auto`. Hyphenation is paragraph-wide in Compose (no per-span
 * off switch), so alphabetic inline code and `#hashtag` tokens would be split mid-token; and the
 * hyphenation patterns come from the text paint's locale — the app UI language — not the
 * post's language, so a Ukrainian post under an English UI gets no hyphenation while a Russian
 * post under a Ukrainian UI gets Ukrainian patterns.
 *
 * Clamp-safe: the optimal breaker lays out the whole paragraph regardless of `maxLines`, so a
 * collapsed body's lines are exactly the first lines of its expanded layout — expanding never
 * reflows what was already visible. Callers [remember] the result keyed on the input style.
 */
fun TextStyle.withReadingLineBreak(): TextStyle =
    if (lineBreak == LineBreak.Paragraph) this else copy(lineBreak = LineBreak.Paragraph)

/**
 * Re-provides the theme's typography with the READING set — `bodyLarge`, `bodyMedium`,
 * `bodySmall`, `titleMedium` and `titleSmall` — scaled together by [LocalReadingScale]. These are
 * the styles in-post content resolves: the post body, media captions and the rich feed preview's
 * clamp (`bodyLarge`), poll questions / descriptions and options, link-preview titles and
 * descriptions, file / audio / location rows, table cells and captions. Scaling only `bodyLarge`
 * left a 20 sp poll option under a 16 sp question, or a link preview at 12–14 sp next to a 20 sp
 * body, at the largest size.
 *
 * The `label*`, `headline*` and `display*` styles keep the stock scale: chips, counters, the
 * "Show more" link and media overlay badges inside the provider are all `label*`, so they stay
 * put. Wrap ONLY a post's content in it — never the card chrome (channel header, action row),
 * which uses the title / body styles too. [LocalTextStyle] is restored to the outer value so
 * un-styled `Text`s inside don't silently grow.
 *
 * A no-op at the default size, so the common path adds no provider at all.
 */
@Composable
fun ProvideReadingTypography(content: @Composable () -> Unit) {
    val scale = LocalReadingScale.current
    if (scale == 1f) {
        content()
        return
    }
    val typography = MaterialTheme.typography
    val outerTextStyle = LocalTextStyle.current
    val scaled = remember(typography, scale) {
        typography.copy(
            bodyLarge = typography.bodyLarge.scaledForReading(scale),
            bodyMedium = typography.bodyMedium.scaledForReading(scale),
            bodySmall = typography.bodySmall.scaledForReading(scale),
            titleMedium = typography.titleMedium.scaledForReading(scale),
            titleSmall = typography.titleSmall.scaledForReading(scale),
        )
    }
    MaterialTheme(
        colorScheme = MaterialTheme.colorScheme,
        shapes = MaterialTheme.shapes,
        typography = scaled,
    ) {
        CompositionLocalProvider(LocalTextStyle provides outerTextStyle, content = content)
    }
}
