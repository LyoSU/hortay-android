package dev.lyo.hortay.ui.timeline

import dev.lyo.hortay.data.FormattedText
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.Reactions
import dev.lyo.hortay.data.TimelinePost
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PendingScrollResolverTest {

    private fun post(
        chatId: Long,
        id: Long,
        album: List<Long> = emptyList(),
    ): TimelinePost = TimelinePost(
        id = id,
        chatId = chatId,
        mediaAlbumId = 0L,
        senderName = "ch",
        senderHandle = null,
        avatarThumb = null,
        avatarFileId = null,
        content = PostContent.Text(FormattedText.plain("body")),
        views = 0,
        date = 0L,
        editDate = 0L,
        forwardOrigin = null,
        authorSignature = null,
        reply = null,
        reactions = Reactions(0, emptyList()),
        commentCount = null,
        albumMessageIds = album,
    )

    @Test
    fun `returns index of direct match`() {
        val items = listOf(
            FeedItem.Post(post(1L, 100L)),
            FeedItem.Post(post(1L, 200L)),
            FeedItem.Post(post(1L, 300L)),
        )
        assertEquals(1, resolveTargetIndex(items, 1L, 200L))
    }

    @Test
    fun `returns index of album member match`() {
        val items = listOf(
            FeedItem.Post(post(1L, 100L)),
            FeedItem.Post(post(1L, 200L, album = listOf(200L, 201L, 202L))),
        )
        assertEquals(1, resolveTargetIndex(items, 1L, 202L))
    }

    @Test
    fun `returns minus one when target missing`() {
        val items = listOf(FeedItem.Post(post(1L, 100L)))
        assertEquals(-1, resolveTargetIndex(items, 1L, 999L))
    }

    @Test
    fun `returns minus one for different chatId`() {
        val items = listOf(FeedItem.Post(post(1L, 100L)))
        assertEquals(-1, resolveTargetIndex(items, 2L, 100L))
    }

    @Test
    fun `reply jump index skips the unread boundary row`() {
        val items = listOf(
            FeedItem.Post(post(1L, 300L)),
            FeedItem.Boundary(epoch = 0L),
            FeedItem.Post(post(1L, 200L)),
            FeedItem.Post(post(1L, 100L)),
        )
        assertEquals(3, resolveTargetIndex(items, 1L, 100L))
        // Another chat's post with the same id is never the target.
        assertEquals(-1, resolveTargetIndex(items, 2L, 100L))
    }

    @Test
    fun `a quote that is found in the landed post replaces the whole-card tint`() {
        val item = FeedItem.Post(post(1L, 200L))
        try {
            dev.lyo.hortay.ui.text.QuoteHighlights.show(1L, 200L, "body")
            assertEquals(true, quoteMarksLanding(item, 1L))
            dev.lyo.hortay.ui.text.QuoteHighlights.show(1L, 200L, "words that are not in the post at all")
            assertEquals(false, quoteMarksLanding(item, 1L))
            dev.lyo.hortay.ui.text.QuoteHighlights.show(1L, 999L, "body")
            assertEquals(false, quoteMarksLanding(item, 1L))
        } finally {
            dev.lyo.hortay.ui.text.QuoteHighlights.target?.let { dev.lyo.hortay.ui.text.QuoteHighlights.finished(it) }
        }
    }
}
