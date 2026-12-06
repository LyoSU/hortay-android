package dev.lyo.hortay.data.web

import dev.lyo.hortay.data.AlbumItem
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.StringResolver
import dev.lyo.hortay.ui.media.toAlbumItems
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Guest-mode GIFs map to the same [PostContent.Animation] TDLib mode uses for them. */
class WebPostAdapterGifTest {

    private fun post(text: String, media: List<WebMedia>) = WebPostAdapter.toTimelinePost(
        seq = 1L,
        publishedAtIso = "2026-11-27T10:00:00+00:00",
        textHtml = text,
        mediaList = media,
        webPreview = null,
        forwarded = null,
        viewsRaw = null,
        reactionsList = emptyList(),
        channelUsername = "example",
        channelTitle = "Example",
        channelAvatarUrl = null,
        strings = EmptyStringResolver,
    )

    private val gif = WebMedia(
        kind = WebMedia.Kind.Gif,
        url = "https://cdn.example/g.mp4",
        aspectRatio = 0.5f,
        durationSec = null,
        thumbnailUrl = "https://cdn.example/g.jpg",
    )

    private val photo = WebMedia(
        kind = WebMedia.Kind.Photo,
        url = "https://cdn.example/p.jpg",
        aspectRatio = 1f,
        durationSec = null,
        thumbnailUrl = null,
    )

    @Test
    fun `a lone GIF with a caption is an animation with its stream, poster and proportions`() {
        val content = post("funny", listOf(gif)).content
        assertTrue(content is PostContent.Animation)
        content as PostContent.Animation
        assertEquals("https://cdn.example/g.mp4", content.remoteVideoUrl)
        assertEquals("https://cdn.example/g.jpg", content.media.remoteUrl)
        assertEquals(0, content.playbackFileId)
        assertEquals("funny", content.caption.text)
        assertEquals(0.5f, content.media.width.toFloat() / content.media.height, 0.01f)
    }

    @Test
    fun `the viewer gets the GIF stream, not only the poster`() {
        val item = post("", listOf(gif)).content.toAlbumItems()!!.single()
        assertTrue(item is AlbumItem.Animation)
        assertEquals("https://cdn.example/g.mp4", (item as AlbumItem.Animation).remoteVideoUrl)
    }

    @Test
    fun `a GIF inside an album stays an album animation with its stream`() {
        val content = post("", listOf(photo, gif)).content
        assertTrue(content is PostContent.PhotoAlbum)
        val item = (content as PostContent.PhotoAlbum).items[1]
        assertTrue(item is AlbumItem.Animation)
        assertEquals("https://cdn.example/g.mp4", (item as AlbumItem.Animation).remoteVideoUrl)
        assertEquals("https://cdn.example/g.jpg", item.media.remoteUrl)
    }

    private object EmptyStringResolver : StringResolver {
        override fun getString(id: Int): String = ""
        override fun getString(id: Int, vararg args: Any?): String = ""
        override fun getQuantityString(id: Int, count: Int, vararg args: Any?): String = ""
    }
}
