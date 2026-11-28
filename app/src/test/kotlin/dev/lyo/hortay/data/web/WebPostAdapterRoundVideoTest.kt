package dev.lyo.hortay.data.web

import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.StringResolver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Guest-mode round videos render as the round bubble, not as a square album video. */
class WebPostAdapterRoundVideoTest {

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

    private val round = WebMedia(
        kind = WebMedia.Kind.RoundVideo,
        url = "https://cdn.example/round.mp4",
        aspectRatio = 1f,
        durationSec = 12,
        thumbnailUrl = "https://cdn.example/round.jpg",
    )

    @Test
    fun `a lone round video maps to a video note carrying the stream url`() {
        val content = post("", listOf(round)).content
        assertTrue(content is PostContent.VideoNote)
        content as PostContent.VideoNote
        assertEquals("https://cdn.example/round.mp4", content.remoteVideoUrl)
        assertEquals("https://cdn.example/round.jpg", content.thumb?.remoteUrl)
        assertEquals(12, content.durationSec)
        assertNull(content.video)
    }

    @Test
    fun `a round video with a caption keeps the album path so the text survives`() {
        val content = post("hello", listOf(round)).content
        assertTrue(content is PostContent.PhotoAlbum)
    }

    private object EmptyStringResolver : StringResolver {
        override fun getString(id: Int): String = ""
        override fun getString(id: Int, vararg args: Any?): String = ""
        override fun getQuantityString(id: Int, count: Int, vararg args: Any?): String = ""
    }
}
