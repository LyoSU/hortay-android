package dev.lyo.hortay.data.web

import dev.lyo.hortay.data.FakeStrings
import dev.lyo.hortay.data.PeerNameColor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Guest-mode name colours: what the t.me page and the discussion widget say about a peer's
 * colour (saved fixtures only), and how a guest post / comment turns it into a
 * [PeerNameColor].
 */
class GuestNameColorTest {

    private fun samplePage(name: String) =
        javaClass.classLoader!!.getResourceAsStream("tme-samples/$name")!!.bufferedReader().use { it.readText() }

    private fun discussion(name: String) =
        javaClass.classLoader!!.getResourceAsStream("tme-discussion/$name")!!.bufferedReader().use { it.readText() }

    @Test
    fun `a channel's own colour is read from the post markup`() {
        // @durov picked colour 12: every post carries `user-color-12`.
        val posts = TmePageParser.parse(samplePage("durov-real.html"), "durov")!!.posts
        assertTrue(posts.isNotEmpty())
        assertTrue(posts.all { it.extras.nameColorId == 12 })
    }

    @Test
    fun `a channel without a colour of its own has none in the markup`() {
        val posts = TmePageParser.parse(samplePage("telegram-real.html"), "telegram")!!.posts
        assertTrue(posts.isNotEmpty())
        assertTrue(posts.all { it.extras.nameColorId == null })
    }

    @Test
    fun `explicit colour wins, else Telegram's default for the real channel id`() {
        assertEquals(PeerNameColor(12), WebPostAdapter.guestChannelNameColor(nameColorId = 12, channelPeerId = 1_006_503_122L))
        // Bare channel id, as `channel.channel_id` stores it: 1005640892 % 7 = 4.
        assertEquals(PeerNameColor(4), WebPostAdapter.guestChannelNameColor(nameColorId = null, channelPeerId = 1_005_640_892L))
        assertNull(WebPostAdapter.guestChannelNameColor(nameColorId = null, channelPeerId = null))
    }

    @Test
    fun `the default by id matches the letter tile t me draws for the channel`() {
        // t.me's `bgcolor<index>` on a channel's photo is its id mod 7: @telegram (1005640892) → 4.
        val html = samplePage("telegram-real.html")
        assertTrue("tgme_widget_message_user_photo bgcolor4" in html)
        assertEquals(PeerNameColor(4), PeerNameColor.defaultForChannelId(1_005_640_892L))
    }

    @Test
    fun `guest post stamps the colour from extras or the channel id`() {
        fun post(extras: WebPostExtras, channelPeerId: Long?) = WebPostAdapter.toTimelinePost(
            seq = 1L,
            publishedAtIso = "2026-11-27T10:00:00+00:00",
            textHtml = "text",
            mediaList = emptyList(),
            webPreview = null,
            forwarded = null,
            viewsRaw = null,
            reactionsList = emptyList(),
            channelUsername = "durov",
            channelTitle = "Pavel Durov",
            channelAvatarUrl = null,
            strings = FakeStrings,
            extras = extras,
            channelPeerId = channelPeerId,
        )
        assertEquals(PeerNameColor(12), post(WebPostExtras(nameColorId = 12), 1_006_503_122L).nameColor)
        assertEquals(PeerNameColor(2), post(WebPostExtras(), 1_006_503_122L).nameColor)
        assertNull(post(WebPostExtras(), null).nameColor)
    }

    @Test
    fun `commenters take their own colour, else the widget's letter-tile index`() {
        val lyblog = WebDiscussionParser.parsePage(discussion("lyblog_8194.html")) as DiscussionPage.Thread
        assertEquals(
            mapOf(1774800L to 9, 1774801L to 18, 1774802L to 5, 1774803L to 1, 1774808L to 9),
            lyblog.fragment.comments.associate { it.id to it.nameColorId },
        )
        val tginfo = WebDiscussionParser.parsePage(discussion("tginfo_4462.html")) as DiscussionPage.Thread
        assertEquals(
            mapOf(1840264L to 1, 1840305L to 3, 1840307L to 3, 1840352L to 3),
            tginfo.fragment.comments.associate { it.id to it.nameColorId },
        )
    }

    @Test
    fun `a guest comment carries its author's colour`() {
        val page = WebDiscussionParser.parsePage(discussion("lyblog_8194.html")) as DiscussionPage.Thread
        val comment = page.fragment.comments.first { it.id == 1774801L }
        val post = WebPostAdapter.commentToTimelinePost(comment, threadChatId = -1L, showReplyCard = false, strings = FakeStrings)
        assertEquals(PeerNameColor(18), post.nameColor)
    }
}
