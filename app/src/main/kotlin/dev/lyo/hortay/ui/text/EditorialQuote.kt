package dev.lyo.hortay.ui.text

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.ui.components.AccentFrame
import dev.lyo.hortay.ui.components.AccentFrameDefaults
import dev.lyo.hortay.ui.components.rememberFrameAccent
import dev.lyo.hortay.ui.theme.LocalPostAccent
import dev.lyo.hortay.ui.theme.PeerAccent

/**
 * The ONE editorial block-quote container shared by regular posts ([dev.lyo.hortay.ui.text]'s
 * `BlockBox`) and rich messages ([dev.lyo.hortay.ui.rich]'s `RichBlockQuote`). It is the app-wide
 * [AccentFrame] — the same frame as a reply block and a link preview — plus the vertical
 * arrangement of body + optional credit byline, and NOTHING else: collapse-with-chevron (regular
 * posts) and nested block recursion (rich) stay with their callers, layered in via [onClick] /
 * [overlay] / [content].
 *
 * Colour, as Telegram colours a quote: the message's own sender ([LocalPostAccent], provided by
 * the post card / comment row), multi-colour line included; the theme accent where there is no
 * sender colour. No border, no elevation, NO decorative quote glyph. A NESTED quote ([depth] ≥ 1,
 * rich messages only) rotates through the tonal palette instead (see [quoteAccentRole]) so a
 * quote-inside-a-quote reads as a new layer rather than another identical frame.
 *
 * The frame hugs its content unless the caller's [modifier] widens it (rich passes `fillMaxWidth`;
 * a regular post quote hugs so a short quote reads as a pulled-in block, not a full-width band).
 */
@Composable
internal fun EditorialQuoteFrame(
    modifier: Modifier = Modifier,
    depth: Int = 0,
    contentPadding: PaddingValues = AccentFrameDefaults.ContentPadding,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    credit: (@Composable () -> Unit)? = null,
    overlay: (@Composable BoxScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val accent = rememberQuoteAccent(depth)
    AccentFrame(
        accent = accent,
        modifier = modifier,
        contentPadding = contentPadding,
        onClick = onClick,
        onClickLabel = onClickLabel,
        overlay = overlay,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            content()
            credit?.invoke()
        }
    }
}

/**
 * The accent a block quote at [depth] draws with: the message's sender ([LocalPostAccent], else
 * the theme `primary`) at the top level, a tonal role of the theme for a nested quote. Also the
 * colour of a quote's corner glyph (`BlockBox`'s collapse chevron).
 */
@Composable
internal fun rememberQuoteAccent(depth: Int = 0): PeerAccent {
    val top = rememberFrameAccent(LocalPostAccent.current)
    val nested = when (quoteAccentRole(depth)) {
        QuoteAccentRole.Primary -> null
        QuoteAccentRole.Tertiary -> MaterialTheme.colorScheme.tertiary
        QuoteAccentRole.Secondary -> MaterialTheme.colorScheme.secondary
    }
    val nestedAccent = remember(nested) { nested?.let { PeerAccent(it) } }
    return nestedAccent ?: top
}

/** Vertical inset inside [EditorialQuoteFrame] ([AccentFrameDefaults.VerticalPadding]). `internal`
 *  so a regular post's clamp math ([dev.lyo.hortay.ui.text] `ClampedPost`) can snap its line cut
 *  onto the quote's real text grid. */
internal val EDITORIAL_QUOTE_PADDING = AccentFrameDefaults.VerticalPadding

/** Which tonal accent a block quote at [depth] (0 = top-level) paints its bar + tint with.
 *  Nested quotes rotate the hue every level instead of stacking identical accent frames, so a
 *  quote-inside-a-quote reads as a distinct layer; the cycle repeats every three levels, which
 *  caps the visual nesting to three recognisable shades. A PURE function so the mapping is
 *  unit-testable ([dev.lyo.hortay.ui.rich.RichQuoteShadeTest]) without a `MaterialTheme`. */
internal enum class QuoteAccentRole { Primary, Tertiary, Secondary }

internal fun quoteAccentRole(depth: Int): QuoteAccentRole = when (depth.coerceAtLeast(0) % 3) {
    0 -> QuoteAccentRole.Primary
    1 -> QuoteAccentRole.Tertiary
    else -> QuoteAccentRole.Secondary
}
