package dev.lyo.hortay.data

import java.text.BreakIterator

/**
 * Telegram's letter avatar — what a peer without a photo shows: a circle with a VERTICAL
 * gradient (top colour → bottom colour) and white initials. Pure rules here; drawn by
 * `ui/media/TdAvatar`.
 *
 * Colours: seven gradient pairs indexed like the built-in name colours (0 red, 1 orange,
 * 2 violet, 3 green, 4 cyan, 5 blue, 6 pink), verbatim from Telegram for Android's default
 * (light) theme, `avatar_background{Red,Orange,Violet,Green,Cyan,Blue,Pink}` (top) and
 * `avatar_background2*` (bottom). Its bundled dark theme overrides only the red and orange
 * pairs; the other five keep the light values.
 */
internal const val LETTER_AVATAR_COLOR_COUNT = BUILT_IN_NAME_COLOR_COUNT

/** Gradient tops, light theme, index 0–6, 0xRRGGBB. */
internal val LETTER_AVATAR_TOP_LIGHT = intArrayOf(
    0xFF845E, // red
    0xFEBB5B, // orange
    0xB694F9, // violet
    0x9AD164, // green
    0x5BCBE3, // cyan
    0x5CAFFA, // blue
    0xFF8AAC, // pink
)

/** Gradient bottoms, light theme, index 0–6, 0xRRGGBB. */
internal val LETTER_AVATAR_BOTTOM_LIGHT = intArrayOf(
    0xD45246, // red
    0xF68136, // orange
    0x6C61DF, // violet
    0x46BA43, // green
    0x359AD4, // cyan
    0x408ACF, // blue
    0xD95574, // pink
)

/** Gradient tops, dark theme: the light table with Telegram's dark red and orange. */
internal val LETTER_AVATAR_TOP_DARK = LETTER_AVATAR_TOP_LIGHT.copyOf().also {
    it[0] = 0xE86C6A
    it[1] = 0xF2BC64
}

/** Gradient bottoms, dark theme: the light table with Telegram's dark red and orange. */
internal val LETTER_AVATAR_BOTTOM_DARK = LETTER_AVATAR_BOTTOM_LIGHT.copyOf().also {
    it[0] = 0xE14747
    it[1] = 0xE58943
}

/** One letter-avatar gradient as opaque ARGB: [topArgb] at the top edge, [bottomArgb] at the bottom. */
data class LetterAvatarColors(val topArgb: Int, val bottomArgb: Int)

/** The gradient of colour [index] (taken mod 7) in a light or [dark] theme. */
fun letterAvatarColors(index: Int, dark: Boolean): LetterAvatarColors {
    val i = Math.floorMod(index, LETTER_AVATAR_COLOR_COUNT)
    val top = if (dark) LETTER_AVATAR_TOP_DARK else LETTER_AVATAR_TOP_LIGHT
    val bottom = if (dark) LETTER_AVATAR_BOTTOM_DARK else LETTER_AVATAR_BOTTOM_LIGHT
    return LetterAvatarColors(top[i].rgbToOpaqueArgb(), bottom[i].rgbToOpaqueArgb())
}

/**
 * Which of the seven gradients a peer's letter avatar wears, Telegram's rule:
 *  1. with a [nameColor]: its accent id when it is 0–6; for a server id (≥ 7) the palette
 *     entry's `built_in_accent_color_id` — td_api.tl: "a built-in color to use in places
 *     where only one color is needed", the empty-photo background among them — and
 *     `id mod 7` while the palette doesn't list the id. A collectible (gift) colour does not
 *     change the avatar: only the accent id counts;
 *  2. without one, the peer id: [peerId] is a TDLib chat id (a user's id for a user; a
 *     `-100…` channel / supergroup id or a `-…` basic group id is reduced to the bare peer
 *     id first), and the index is that bare id mod 7 — Telegram's default;
 *  3. with neither, a stable hash of [name], so one peer keeps one colour everywhere even
 *     where the caller has no id (not guaranteed to be Telegram's colour).
 */
fun letterAvatarColorIndex(
    nameColor: PeerNameColor?,
    palette: PeerNamePalette?,
    peerId: Long?,
    name: String,
): Int {
    if (nameColor != null) {
        val id = nameColor.accentColorId
        if (id in 0 until LETTER_AVATAR_COLOR_COUNT) return id
        val builtIn = palette?.get(id)?.builtInAccentColorId ?: id
        return Math.floorMod(builtIn, LETTER_AVATAR_COLOR_COUNT)
    }
    if (peerId != null) return PeerNameColor.defaultForChatId(peerId).accentColorId
    return Math.floorMod(name.hashCode(), LETTER_AVATAR_COLOR_COUNT)
}

/**
 * The letters on a letter avatar, as Telegram picks them: the first character of the first
 * word, plus the first character of the LAST word when the name has more than one word;
 * upper-cased. A "character" is a whole grapheme, so an emoji or a letter with a combining
 * mark is never cut in half. [maxLetters] caps the count for tiny avatars (1 = first word
 * only, 0 = none). Blank names give "".
 */
fun letterAvatarInitials(name: String, maxLetters: Int = 2): String {
    if (maxLetters <= 0) return ""
    val words = words(name)
    if (words.isEmpty()) return ""
    val first = firstGrapheme(words.first())
    val last = if (maxLetters >= 2 && words.size > 1) firstGrapheme(words.last()) else ""
    return (first + last).uppercase()
}

/** [name] split on any Unicode whitespace (no-break spaces included), empty pieces dropped. */
private fun words(name: String): List<String> {
    val out = ArrayList<String>(2)
    var start = -1
    for (i in name.indices) {
        if (name[i].isWhitespace()) {
            if (start >= 0) out += name.substring(start, i)
            start = -1
        } else if (start < 0) {
            start = i
        }
    }
    if (start >= 0) out += name.substring(start)
    return out
}

private fun firstGrapheme(word: String): String {
    val iterator = BreakIterator.getCharacterInstance()
    iterator.setText(word)
    val end = iterator.next()
    return if (end == BreakIterator.DONE) word else word.substring(0, end)
}
