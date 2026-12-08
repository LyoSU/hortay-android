package dev.lyo.hortay.data.web

import androidx.compose.runtime.Immutable

/**
 * What the guest Channels tab shows for one channel beside its name, read from web.db
 * ([WebRepository.observeChannelPreviews]): the newest stored post's date and text (blank for
 * a post without text), and how many stored posts sit above the local read cursor (0 while the
 * channel has no cursor, as in the feed).
 */
@Immutable
data class GuestChannelPreview(
    val lastPostMs: Long,
    val excerpt: String,
    val unreadCount: Int,
)
