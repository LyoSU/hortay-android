package dev.lyo.hortay.ui.timeline

import dev.lyo.hortay.data.AlbumItem
import dev.lyo.hortay.data.FeedView
import dev.lyo.hortay.data.FormattedText
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.TdMedia
import dev.lyo.hortay.data.VideoQualities
import dev.lyo.hortay.data.VideoQuality
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FeedPostRowTest {

    private fun media(id: Int) = TdMedia(fileId = id, width = 1, height = 1)

    @Test
    fun `content type keeps the card's type for cards and shares one per compact view`() {
        assertEquals("card", feedRowContentType(FeedView.Cards, cardContentType = "card"))
        assertEquals("compact", feedRowContentType(FeedView.List, cardContentType = "card"))
        assertEquals("bigphoto", feedRowContentType(FeedView.BigPhotos, cardContentType = "card"))
    }

    @Test
    fun `album gives its first item and its size`() {
        val album = PostContent.PhotoAlbum(
            items = listOf(
                AlbumItem.Video(media(1), durationSec = 42, playbackFileId = 9, qualities = VideoQualities(VideoQuality(9, 1, 1, "360p", 0L))),
                AlbumItem.Photo(media(2)),
            ),
            caption = FormattedText.Empty,
        )
        val row = feedRowMedia(album)!!
        assertEquals(media(1), row.media)
        assertEquals(FeedRowMediaKind.Video, row.kind)
        assertEquals(42, row.durationSec)
        assertEquals(2, row.count)
        assertFalse(row.hidden)
    }

    @Test
    fun `spoiler media is hidden and text without a preview has none`() {
        val spoiler = PostContent.PhotoAlbum(listOf(AlbumItem.Photo(media(1), hasSpoiler = true)), FormattedText.Empty)
        assertTrue(feedRowMedia(spoiler)!!.hidden)
        assertNull(feedRowMedia(PostContent.Text(FormattedText.plain("hello"))))
    }

    @Test
    fun `swipe follows the finger to the threshold then resists`() {
        assertEquals(0f, swipeThreshold(widthPx = 0, maxPx = 300f))
        assertEquals(100f, swipeThreshold(widthPx = 400, maxPx = 300f))
        assertEquals(300f, swipeThreshold(widthPx = 2000, maxPx = 300f))

        assertEquals(50f, dampedSwipeOffset(50f, threshold = 100f, maxTravel = 200f))
        assertEquals(-50f, dampedSwipeOffset(-50f, threshold = 100f, maxTravel = 200f))
        val past = dampedSwipeOffset(200f, threshold = 100f, maxTravel = 200f)
        assertTrue(past in 100f..200f && past < 200f)
        assertEquals(200f, dampedSwipeOffset(10_000f, threshold = 100f, maxTravel = 200f))
        assertEquals(-200f, dampedSwipeOffset(-10_000f, threshold = 100f, maxTravel = 200f))
    }
}
