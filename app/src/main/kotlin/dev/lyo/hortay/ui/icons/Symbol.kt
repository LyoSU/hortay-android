package dev.lyo.hortay.ui.icons

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R

/**
 * App-wide icon entry point.
 *
 * Resolves a Material Symbols snake_case name to a bundled `res/drawable/sym_*.xml`
 * vector drawable. Source axis pinned to **Rounded · weight 500 · grade 0 · 24 dp**
 * — Google's canonical pairing for M3 Expressive consumer apps with bold display
 * typography (Plus Jakarta Sans Bold here). Weight 400 reads thin against
 * `displaySmall` 32 sp ExtraBold; weight 500 balances visually without crossing
 * into "loud" weight 600+.
 *
 * Some icons ship a `_filled` companion drawable (e.g. `sym_home_filled.xml`,
 * `sym_bookmark_filled.xml`) for the `filled = true` axis — used to express
 * selected / active state in nav bars and toggles, the M3 Expressive convention.
 * When a drawable lacks a filled twin the parameter is silently a no-op so call
 * sites can pass `filled = isSelected` without branching.
 *
 * To add a new symbol:
 *   1. Visit https://fonts.google.com/icons, pick the icon, choose "Rounded".
 *   2. Set Weight=500, Optical size=24px, Fill=0, Grade=0.
 *   3. Click Android → save as `res/drawable/sym_<name>.xml`.
 *   4. Add a `"<name>" -> R.drawable.sym_<name>` line below.
 *
 * The `line_*` names are a second, deliberately lighter family: hand-drawn 24 × 24 stroke
 * vectors (stroke 1.9, round caps and joins, no fill) for the post card's quiet chrome —
 * the action line under a post (comment, forward, views, bookmark, share) and the header's
 * edited / pinned marks. Weight-500 Material glyphs are filled outlines whose mass outweighs a
 * 14 sp count beside them; a single thin stroke family lets those glyphs sit at ~20 dp next
 * to their counts without lifting the row to the body's visual level (the Threads rhythm).
 * Keep the two families apart: the rest of the app stays on Material Symbols (a whole-app
 * reskin was tried and reverted), and a `line_*` glyph should never sit next to a weight-500
 * one in the same row. `line_bookmark` has a filled twin for the saved state.
 */
@Composable
fun Symbol(
    name: String,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    tint: Color = LocalContentColor.current,
    size: Dp = 24.dp,
    filled: Boolean = false,
) {
    Icon(
        painter = painterResource(symbolDrawable(name, filled)),
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier.size(size),
    )
}

@DrawableRes
private fun symbolDrawable(name: String, filled: Boolean = false): Int {
    if (filled) {
        when (name) {
            "home" -> return R.drawable.sym_home_filled
            "bookmark" -> return R.drawable.sym_bookmark_filled
            "person" -> return R.drawable.sym_person_filled
            "forum" -> return R.drawable.sym_forum_filled
            "dynamic_feed" -> return R.drawable.sym_dynamic_feed_filled
            "chat_bubble" -> return R.drawable.sym_chat_bubble_filled
            "push_pin" -> return R.drawable.sym_push_pin_filled
            "notifications_active" -> return R.drawable.sym_notifications_active_filled
            "star" -> return R.drawable.sym_star_filled
            "users_group" -> return R.drawable.sym_users_group_filled
            "line_bookmark" -> return R.drawable.sym_line_bookmark_filled
            // No filled variant bundled — fall through to the outline below.
        }
    }
    return when (name) {
        "add" -> R.drawable.sym_add
        "arrow_back" -> R.drawable.sym_arrow_back
        "arrow_downward" -> R.drawable.sym_arrow_downward
        "arrow_forward" -> R.drawable.sym_arrow_forward
        "arrow_upward" -> R.drawable.sym_arrow_upward
        "audio_file" -> R.drawable.sym_audio_file
        "ballot" -> R.drawable.sym_ballot
        "bookmark" -> R.drawable.sym_bookmark
        "call" -> R.drawable.sym_call
        "call_end" -> R.drawable.sym_call_end
        "call_received" -> R.drawable.sym_call_received
        "campaign" -> R.drawable.sym_campaign
        // `card_giftcard` / `place` / `poll` were renamed in Material Symbols —
        // keep legacy aliases so older call sites resolve to the modern glyph.
        "card_giftcard" -> R.drawable.sym_redeem
        "chat_bubble" -> R.drawable.sym_chat_bubble
        "check_box" -> R.drawable.sym_check_box
        "check_box_outline_blank" -> R.drawable.sym_check_box_outline_blank
        "check_circle" -> R.drawable.sym_check_circle
        "chevron_right" -> R.drawable.sym_chevron_right
        "child_care" -> R.drawable.sym_child_care
        "close" -> R.drawable.sym_close
        "cloud_off" -> R.drawable.sym_cloud_off
        "code" -> R.drawable.sym_code
        "content_copy" -> R.drawable.sym_content_copy
        "data_saver_on" -> R.drawable.sym_data_saver_on
        "delete" -> R.drawable.sym_delete
        "delete_sweep" -> R.drawable.sym_delete_sweep
        "description" -> R.drawable.sym_description
        "dns" -> R.drawable.sym_dns
        "download" -> R.drawable.sym_download
        "download_for_offline" -> R.drawable.sym_download_for_offline
        "dynamic_feed" -> R.drawable.sym_dynamic_feed
        "edit" -> R.drawable.sym_edit
        "error" -> R.drawable.sym_error
        "favorite" -> R.drawable.sym_favorite
        "block" -> R.drawable.sym_block
        "flag" -> R.drawable.sym_flag
        "local_fire_department" -> R.drawable.sym_local_fire_department
        "format_quote" -> R.drawable.sym_format_quote
        "forum" -> R.drawable.sym_forum
        "forward" -> R.drawable.sym_forward
        "gif_box" -> R.drawable.sym_gif_box
        "hide_image" -> R.drawable.sym_hide_image
        "history" -> R.drawable.sym_history
        "home" -> R.drawable.sym_home
        "hourglass_empty" -> R.drawable.sym_hourglass_empty
        "how_to_vote" -> R.drawable.sym_how_to_vote
        "image" -> R.drawable.sym_image
        "info" -> R.drawable.sym_info
        "ios_share" -> R.drawable.sym_ios_share
        "lan" -> R.drawable.sym_lan
        "lightbulb" -> R.drawable.sym_lightbulb
        "line_bookmark" -> R.drawable.sym_line_bookmark
        "line_comment" -> R.drawable.sym_line_comment
        "line_edit" -> R.drawable.sym_line_edit
        "line_forward" -> R.drawable.sym_line_forward
        "line_pin" -> R.drawable.sym_line_pin
        "line_share" -> R.drawable.sym_line_share
        "line_views" -> R.drawable.sym_line_views
        "link" -> R.drawable.sym_link
        "location_on" -> R.drawable.sym_location_on
        "lock" -> R.drawable.sym_lock
        "login" -> R.drawable.sym_login
        "logout" -> R.drawable.sym_logout
        "mic" -> R.drawable.sym_mic
        "mic_off" -> R.drawable.sym_mic_off
        "keyboard_arrow_down" -> R.drawable.sym_keyboard_arrow_down
        "more_horiz" -> R.drawable.sym_more_horiz
        "network_check" -> R.drawable.sym_network_check
        "notifications_active" -> R.drawable.sym_notifications_active
        "notifications_off" -> R.drawable.sym_notifications_off
        "open_in_new" -> R.drawable.sym_open_in_new
        "palette" -> R.drawable.sym_palette
        "pause" -> R.drawable.sym_pause
        "person" -> R.drawable.sym_person
        "photo_camera" -> R.drawable.sym_photo_camera
        "pin" -> R.drawable.sym_pin
        "place" -> R.drawable.sym_location_on
        "play_arrow" -> R.drawable.sym_play_arrow
        "play_circle" -> R.drawable.sym_play_circle
        "poll" -> R.drawable.sym_ballot
        "public" -> R.drawable.sym_public
        "push_pin" -> R.drawable.sym_push_pin
        "redeem" -> R.drawable.sym_redeem
        "refresh" -> R.drawable.sym_refresh
        "repeat" -> R.drawable.sym_repeat
        "reply" -> R.drawable.sym_reply
        "rocket_launch" -> R.drawable.sym_rocket_launch
        "rss_feed" -> R.drawable.sym_rss_feed
        "search" -> R.drawable.sym_search
        "search_off" -> R.drawable.sym_search_off
        "share" -> R.drawable.sym_share
        "skip_back" -> R.drawable.sym_skip_back
        "skip_forward" -> R.drawable.sym_skip_forward
        "skip_next" -> R.drawable.sym_skip_next
        "skip_previous" -> R.drawable.sym_skip_previous
        "music_note" -> R.drawable.sym_music_note
        "repeat_one" -> R.drawable.sym_repeat_one
        "shield" -> R.drawable.sym_shield
        "signal_cellular_alt" -> R.drawable.sym_signal_cellular_alt
        "smart_display" -> R.drawable.sym_smart_display
        "smartphone" -> R.drawable.sym_smartphone
        "speed" -> R.drawable.sym_speed
        "storage" -> R.drawable.sym_storage
        "swap_horiz" -> R.drawable.sym_swap_horiz
        "sync" -> R.drawable.sym_sync
        "timer" -> R.drawable.sym_timer
        "translate" -> R.drawable.sym_translate
        "users_group" -> R.drawable.sym_users_group
        "verified" -> R.drawable.sym_verified
        "video_call" -> R.drawable.sym_video_call
        "video_camera_front" -> R.drawable.sym_video_camera_front
        "videocam_off" -> R.drawable.sym_videocam_off
        "visibility" -> R.drawable.sym_visibility
        "visibility_off" -> R.drawable.sym_visibility_off
        "volume_off" -> R.drawable.sym_volume_off
        "volume_up" -> R.drawable.sym_volume_up
        "vpn_key" -> R.drawable.sym_vpn_key
        "warning" -> R.drawable.sym_warning
        "wifi" -> R.drawable.sym_wifi
        "wifi_off" -> R.drawable.sym_wifi_off
        // Channel topics (ChannelTopic.symbol).
        "newspaper" -> R.drawable.sym_newspaper
        "account_balance" -> R.drawable.sym_account_balance
        "payments" -> R.drawable.sym_payments
        "currency_bitcoin" -> R.drawable.sym_currency_bitcoin
        "work" -> R.drawable.sym_work
        "memory" -> R.drawable.sym_memory
        "science" -> R.drawable.sym_science
        "sports_soccer" -> R.drawable.sym_sports_soccer
        "sports_esports" -> R.drawable.sym_sports_esports
        "theater_comedy" -> R.drawable.sym_theater_comedy
        "sentiment_very_satisfied" -> R.drawable.sym_sentiment_very_satisfied
        "restaurant" -> R.drawable.sym_restaurant
        "flight" -> R.drawable.sym_flight
        "spa" -> R.drawable.sym_spa
        "directions_car" -> R.drawable.sym_directions_car
        "shopping_bag" -> R.drawable.sym_shopping_bag
        "location_city" -> R.drawable.sym_location_city
        "category" -> R.drawable.sym_category
        else -> R.drawable.sym_help
    }
}
