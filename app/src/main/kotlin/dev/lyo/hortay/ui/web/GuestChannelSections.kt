package dev.lyo.hortay.ui.web

import dev.lyo.hortay.data.web.ChannelEntry

/**
 * The guest Channels tab lists only channels the reader follows (`is_subscribed = 1`), in
 * order. The rest of `web.db`'s channel table — channels left after unsubscribing, or only
 * seen through a forward or a link — is not listed: a channel the reader left is gone from
 * the tab, as on the signed-in tab (see [dev.lyo.hortay.ui.channels.ChannelSection]).
 */
internal fun followedGuestChannels(entries: List<ChannelEntry>): List<ChannelEntry> =
    entries.filter { it.isSubscribed }
