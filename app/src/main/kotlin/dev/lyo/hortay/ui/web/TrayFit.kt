package dev.lyo.hortay.ui.web

import androidx.compose.runtime.Immutable

/**
 * What the picker island's avatar stack shows: [avatars] picked channels' avatars, then a
 * "+N" chip when [more] is true (N = picked − [avatars]). [slots] is the number of circles
 * drawn, the chip included — it takes one step of width like an avatar.
 */
@Immutable
internal data class TrayFit(val avatars: Int, val more: Boolean) {
    val slots: Int get() = avatars + if (more) 1 else 0

    companion object {
        val None = TrayFit(avatars = 0, more = false)
    }
}

/**
 * How many of [picked] avatars fit an overlapping stack [available] wide: every circle is
 * [avatar] wide and each next one starts [step] after the previous, so `k` circles take
 * `avatar + (k − 1) · step`. At most [cap] avatars are shown; when not all picked channels
 * get an avatar, the last circle that fits becomes the "+N" chip instead, so the chip is
 * always counted. Room for a single circle with more than one pick shows one avatar and no
 * chip (a lone "+N" would only repeat the button's count); no room at all shows nothing.
 * Units are the caller's (px or dp), as long as all three widths share them.
 */
internal fun fitTray(available: Int, picked: Int, avatar: Int, step: Int, cap: Int): TrayFit {
    require(avatar > 0 && step > 0 && cap >= 1)
    if (picked <= 0 || available < avatar) return TrayFit.None
    val room = 1 + (available - avatar) / step
    if (picked <= minOf(cap, room)) return TrayFit(avatars = picked, more = false)
    // Not everyone gets an avatar: one circle goes to the chip.
    val avatars = minOf(cap, room - 1)
    return if (avatars >= 1) TrayFit(avatars = avatars, more = true) else TrayFit(avatars = 1, more = false)
}
