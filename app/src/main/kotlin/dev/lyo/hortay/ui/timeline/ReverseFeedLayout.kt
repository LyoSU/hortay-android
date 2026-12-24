package dev.lyo.hortay.ui.timeline

import androidx.compose.foundation.lazy.LazyListLayoutInfo
import dev.lyo.hortay.data.FeedOrder

/**
 * Reverse feed = newest at the BOTTOM (chat-app idiom). The post data is always
 * sorted descending (newest = index 0); this flag is the ONLY thing that differs
 * between the two feed orders — it flips the LazyColumn's layout direction so
 * index 0 renders at the bottom and scrolling down advances forward in time.
 */
val FeedOrder.reverseLayout: Boolean get() = this == FeedOrder.OldestUnreadFirst

/**
 * Whether the channel/feed should paginate older history. Older posts are always
 * the high-index (oldest) end of the descending data — independent of
 * [reverseLayout], so one condition serves both orders.
 *
 * @param lastVisible last visible item index (highest visible index), or < 0 when none
 * @param total total item count
 * @param threshold rows-from-the-older-edge that arm the load
 */
internal fun shouldLoadOlder(lastVisible: Int, total: Int, threshold: Int): Boolean =
    total > 0 && lastVisible >= 0 && lastVisible >= total - threshold

/**
 * Whether a header that is slid away leaves an empty strip above the list: the list's top
 * padding is the header's [headerHeight], and it shows wherever the rows don't reach the
 * viewport's visual top. A strip of up to half the header is what the header's own
 * end-of-gesture snap leaves hidden too, so only a taller one counts. With no row laid out
 * (skeleton, empty tab) the whole padding is on screen.
 *
 * In a reversed list offsets grow upward from the bottom and the last item is the visual top.
 */
internal fun LazyListLayoutInfo.showsHeaderPadding(headerHeight: Float): Boolean {
    val top = (if (reverseLayout) visibleItemsInfo.lastOrNull() else visibleItemsInfo.firstOrNull()) ?: return true
    val gap = if (reverseLayout) {
        viewportEndOffset - (top.offset + top.size)
    } else {
        top.offset - viewportStartOffset
    }
    return gap > headerHeight / 2f
}
