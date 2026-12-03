package dev.lyo.hortay.data

import androidx.compose.runtime.Immutable

/**
 * The colours Telegram draws a peer's reply block, block quote and link-preview frame with
 * (Telegram for Android's `ReplyMessageLine`), as opaque ARGB:
 *  - [color1] — the peer's name colour ([resolvePeerNameColorArgb]): the solid line, the 10 %
 *    background and the name / title text;
 *  - [color2], [color3] — the slanted stripes a two- or three-colour server palette entry
 *    (accent id ≥ 7) adds to the line. Already in DRAW order: with three colours Telegram
 *    swaps the list's 2nd and 3rd entries, so [color2] is the list's third colour and [color3]
 *    its second. Both null for a single-colour peer (built-in ids 0–6, collectibles, a
 *    one-colour server entry); [color3] is non-null only together with [color2].
 */
@Immutable
data class PeerAccentColors(
    val color1: Int,
    val color2: Int? = null,
    val color3: Int? = null,
)

/**
 * Resolves [nameColor] to the colours of its reply / quote / link-preview frame in a light or
 * [dark] theme, or null when there is nothing to colour with (no [nameColor], or no [palette]
 * in this mode) — the caller then falls back to the theme accent.
 *
 *  1. [color1][PeerAccentColors.color1] is exactly the name colour, so the frame and the name
 *     above it never disagree;
 *  2. a collectible colour for this theme is single-colour;
 *  3. a server id (≥ 7) the palette lists adds the 2nd / 3rd colours of the theme's list (the
 *     dark list in a dark theme, the light list when the dark one is empty), the 2nd and 3rd
 *     swapped when there are three;
 *  4. built-in ids 0–6, an entry with fewer than two colours and an id the palette doesn't
 *     list are single-colour.
 */
fun resolvePeerAccentColors(
    nameColor: PeerNameColor?,
    palette: PeerNamePalette?,
    dark: Boolean,
): PeerAccentColors? {
    if (nameColor == null || palette == null) return null
    val color1 = resolvePeerNameColorArgb(nameColor, palette, dark)
    val gift = if (dark) nameColor.giftDarkRgb else nameColor.giftLightRgb
    val id = nameColor.accentColorId
    if (gift != null || id in 0 until BUILT_IN_NAME_COLOR_COUNT) return PeerAccentColors(color1)
    val entry = palette[id] ?: return PeerAccentColors(color1)
    val themed = if (dark && entry.darkRgb.isNotEmpty()) entry.darkRgb else entry.lightRgb
    return when {
        themed.size >= THREE_COLORS -> PeerAccentColors(
            color1 = color1,
            color2 = themed[2].rgbToOpaqueArgb(),
            color3 = themed[1].rgbToOpaqueArgb(),
        )
        themed.size == 2 -> PeerAccentColors(color1 = color1, color2 = themed[1].rgbToOpaqueArgb())
        else -> PeerAccentColors(color1)
    }
}

private const val THREE_COLORS = 3
