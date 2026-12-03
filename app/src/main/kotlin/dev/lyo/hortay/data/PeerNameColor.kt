package dev.lyo.hortay.data

import androidx.compose.runtime.Immutable
import org.drinkless.tdlib.TdApi

/**
 * The colour Telegram gives a peer's (channel's, group's, user's) NAME in a message header,
 * as the peer chose it: the message accent colour id, or a collectible (upgraded gift)
 * colour that overrides it. Resolved to an actual colour at draw time by
 * [resolvePeerNameColorArgb], because the built-in ids are theme-dependent and the server
 * ids come from a palette TDLib pushes once per session ([PeerNamePalette]).
 *
 * Guest mode carries one too, read from the t.me/s/ page and the discussion widget: an explicit
 * colour arrives as the message's `user-color-<id>` class; a peer that never picked one gets
 * Telegram's `peer id % 7` default ([defaultForChannelId] from the channel's real id, or the
 * widget's `bgcolor<index>`, which is the same default). See `WebPostAdapter`.
 *
 * Also picks the colour of the peer's letter avatar — see [letterAvatarColorIndex].
 *
 * This is the MESSAGE accent (`accent_color_id`), never the profile accent
 * (`profile_accent_color_id`) — Telegram uses the profile palette only for profile headers.
 *
 * @property accentColorId `Chat.accent_color_id` / `User.accent_color_id` (TDLib already
 *   applies the `peer id % 7` default to a peer without an explicit colour), or that default
 *   computed locally for a peer TDLib has no object for ([defaultForChatId] /
 *   [defaultForUserId]).
 * @property giftLightRgb `upgraded_gift_colors.light_theme_accent_color` (0xRRGGBB) when the
 *   peer wears a collectible colour; it replaces [accentColorId] in a light theme.
 * @property giftDarkRgb the same for a dark theme.
 */
@Immutable
data class PeerNameColor(
    val accentColorId: Int,
    val giftLightRgb: Int? = null,
    val giftDarkRgb: Int? = null,
) {
    companion object {
        /** Supergroup / channel chat ids are `-10^12 - bareId`. */
        private const val CHANNEL_CHAT_ID_BASE = -1_000_000_000_000L

        fun of(accentColorId: Int, gift: TdApi.UpgradedGiftColors?): PeerNameColor = PeerNameColor(
            accentColorId = accentColorId,
            giftLightRgb = gift?.lightThemeAccentColor,
            giftDarkRgb = gift?.darkThemeAccentColor,
        )

        fun of(chat: TdApi.Chat): PeerNameColor = of(chat.accentColorId, chat.upgradedGiftColors)

        fun of(user: TdApi.User): PeerNameColor = of(user.accentColorId, user.upgradedGiftColors)

        /**
         * Telegram's default for a chat the client has no object for (a forward's source
         * channel missing from TDLib's local store): the BARE peer id mod 7. The bare id of a
         * channel / supergroup chat is `-chatId - 10^12`, of a basic group `-chatId`.
         */
        fun defaultForChatId(chatId: Long): PeerNameColor {
            val bareId = when {
                chatId <= CHANNEL_CHAT_ID_BASE -> -chatId + CHANNEL_CHAT_ID_BASE
                chatId < 0 -> -chatId
                else -> chatId
            }
            return PeerNameColor(Math.floorMod(bareId, BUILT_IN_NAME_COLOR_COUNT.toLong()).toInt())
        }

        /** Telegram's default for a user the client has no object for: user id mod 7. */
        fun defaultForUserId(userId: Long): PeerNameColor =
            PeerNameColor(Math.floorMod(userId, BUILT_IN_NAME_COLOR_COUNT.toLong()).toInt())

        /**
         * Telegram's default for a channel known only by its BARE id (the positive supergroup
         * id, as guest mode reads it from the t.me/s/ view token — not the `-100…` chat id):
         * channel id mod 7.
         */
        fun defaultForChannelId(channelId: Long): PeerNameColor =
            PeerNameColor(Math.floorMod(channelId, BUILT_IN_NAME_COLOR_COUNT.toLong()).toInt())
    }
}

/**
 * Snapshot of the server accent palette from [TdApi.UpdateAccentColors] (ids ≥ 7; the seven
 * built-in ids are not listed there — td_api.tl: "colors with identifiers 0 … 6 must always
 * be supported and aren't included in the list"). Immutable: the registry swaps the whole
 * snapshot, so Compose can key `remember` on it by reference.
 */
@Immutable
class PeerNamePalette private constructor(private val entries: Map<Int, Entry>) {

    /** One server colour: its built-in fallback id and the 1–3 RGB colours per theme. */
    @Immutable
    class Entry(val builtInAccentColorId: Int, val lightRgb: IntArray, val darkRgb: IntArray)

    operator fun get(accentColorId: Int): Entry? = entries[accentColorId]

    companion object {
        val Empty = PeerNamePalette(emptyMap())

        fun from(colors: Array<TdApi.AccentColor>?): PeerNamePalette = PeerNamePalette(
            colors.orEmpty().associate { c ->
                c.id to Entry(
                    builtInAccentColorId = c.builtInAccentColorId,
                    lightRgb = c.lightThemeColors ?: IntArray(0),
                    darkRgb = c.darkThemeColors ?: IntArray(0),
                )
            },
        )
    }
}

/** Ids 0–6: red, orange, violet, green, cyan, blue, pink. */
internal const val BUILT_IN_NAME_COLOR_COUNT = 7

/**
 * Built-in name colours for a light theme, ids 0–6, 0xRRGGBB. Verbatim from Telegram for
 * Android's default (light) theme, the `avatar_nameInMessage{Red,Orange,Violet,Green,Cyan,
 * Blue,Pink}` keys — the colour that client paints a peer's name in a message with.
 */
internal val BUILT_IN_NAME_COLORS_LIGHT = intArrayOf(
    0xCC5049, // red
    0xD67722, // orange
    0x955CDB, // violet
    0x40A920, // green
    0x309EBA, // cyan
    0x368AD1, // blue
    0xC7508B, // pink
)

/**
 * Built-in name colours for a dark theme, ids 0–6, 0xRRGGBB. Verbatim from the same
 * `avatar_nameInMessage*` keys in Telegram for Android's bundled dark themes.
 */
internal val BUILT_IN_NAME_COLORS_DARK = intArrayOf(
    0xE88878, // red
    0xE8AB5A, // orange
    0x8C8DEA, // violet
    0x7DD071, // green
    0x53CCC6, // cyan
    0x5CADEA, // blue
    0xE8749A, // pink
)

/**
 * The name colour, as opaque ARGB, Telegram draws for [color] in a light or [dark] theme:
 *  1. a collectible colour wins over the accent id;
 *  2. ids 0–6 are the theme's built-in colours;
 *  3. a server id (≥ 7) takes the FIRST colour of its list for the theme (the dark list in a
 *     dark theme, the light list when the dark one is empty);
 *  4. a server entry with no colours falls back to its `built_in_accent_color_id`, and an id
 *     the palette doesn't list (not received yet, or unknown) to built-in `id mod 7`.
 */
fun resolvePeerNameColorArgb(color: PeerNameColor, palette: PeerNamePalette, dark: Boolean): Int {
    val gift = if (dark) color.giftDarkRgb else color.giftLightRgb
    if (gift != null) return gift.rgbToOpaqueArgb()
    val id = color.accentColorId
    if (id in 0 until BUILT_IN_NAME_COLOR_COUNT) return builtInNameColorArgb(id, dark)
    val entry = palette[id] ?: return builtInNameColorArgb(id, dark)
    val themed = if (dark && entry.darkRgb.isNotEmpty()) entry.darkRgb else entry.lightRgb
    return themed.firstOrNull()?.rgbToOpaqueArgb() ?: builtInNameColorArgb(entry.builtInAccentColorId, dark)
}

private fun builtInNameColorArgb(id: Int, dark: Boolean): Int {
    val table = if (dark) BUILT_IN_NAME_COLORS_DARK else BUILT_IN_NAME_COLORS_LIGHT
    return table[Math.floorMod(id, BUILT_IN_NAME_COLOR_COUNT)].rgbToOpaqueArgb()
}
