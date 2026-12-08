package dev.lyo.hortay.data.web

import kotlinx.collections.immutable.persistentListOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Every forward-header shape seen on live `t.me/s/` pages (2026-12: ukrainianpravda,
 * suspilnenews, spravdi, nexta_live, meduzalive, PravdaGerashchenko, mvs_ukraine), trimmed
 * to the header, plus the single-post embed page that names the sources the list leaves
 * blank. See [WebForwardResolver].
 */
class WebForwardSourceTest {

    private fun forwardOf(header: String): WebForwardSource? {
        val html = """
            <html><body>
              <div class="tgme_channel_info">
                <div class="tgme_channel_info_header">
                  <div class="tgme_channel_info_header_title"><span>Test</span></div>
                  <div class="tgme_channel_info_header_username"><a href="">@test</a></div>
                </div>
              </div>
              <section class="tgme_channel_history">
                <div class="tgme_widget_message_wrap">
                  <div class="tgme_widget_message" data-post="test/7">
                    $header
                    <div class="tgme_widget_message_text js-message_text">Hello</div>
                    <a class="tgme_widget_message_date" href=""><time datetime="2025-01-01T00:00:00+00:00"></time></a>
                  </div>
                </div>
              </section>
            </body></html>
        """.trimIndent()
        return TmePageParser.parse(html, "test")!!.posts.single().forwardedFrom
    }

    @Test
    fun `a public channel is named and linked`() {
        val forward = forwardOf(
            """<div class="tgme_widget_message_forwarded_from accent_color">Forwarded from&nbsp;<a class="tgme_widget_message_forwarded_from_name" href="https://t.me/espresotb/20327"><span dir="auto">Новини Еспресо.TV</span></a></div>""",
        )
        assertEquals(WebForwardSource("Новини Еспресо.TV", "https://t.me/espresotb/20327"), forward)
        assertFalse(forward!!.isUnnamed)
    }

    @Test
    fun `an emoji in the name stays in the name`() {
        val forward = forwardOf(
            """<div class="tgme_widget_message_forwarded_from accent_color">Forwarded from&nbsp;<a class="tgme_widget_message_forwarded_from_name" href="https://t.me/berezoview/15060"><span dir="auto"><i class="emoji" style="background-image:url('//telegram.org/img/emoji/40/F09F92A5.png')"><b>💥</b></i>BEREZOVIEW</span></a></div>""",
        )
        assertEquals("💥BEREZOVIEW", forward?.channelName)
    }

    @Test
    fun `a source without a public link keeps its name`() {
        val forward = forwardOf(
            """<div class="tgme_widget_message_forwarded_from accent_color">Forwarded from&nbsp;<span class="tgme_widget_message_forwarded_from_name"><span dir="auto">Допомога | Driver | Чернівці</span></span></div>""",
        )
        assertEquals(WebForwardSource("Допомога | Driver | Чернівці", ""), forward)
        assertFalse(forward!!.isUnnamed)
    }

    @Test
    fun `a named source without a link keeps its signature`() {
        val forward = forwardOf(
            """<div class="tgme_widget_message_forwarded_from accent_color">Forwarded from&nbsp;<span class="tgme_widget_message_forwarded_from_name"><span dir="auto">Олег Шарп | Oleg Sharp</span></span>&nbsp;(<span class="tgme_widget_message_forwarded_from_author" dir="auto">Олег Шарп</span>)</div>""",
        )
        assertEquals(WebForwardSource("Олег Шарп | Oleg Sharp", "", author = "Олег Шарп"), forward)
    }

    @Test
    fun `an unnamed source is still a forward, marked unnamed`() {
        val forward = forwardOf(
            """<div class="tgme_widget_message_forwarded_from accent_color">Forwarded from&nbsp;<span class="tgme_widget_message_forwarded_from_name"><span dir="auto"></span></span></div>""",
        )
        assertEquals(WebForwardSource("", ""), forward)
        assertTrue(forward!!.isUnnamed)
    }

    @Test
    fun `an unnamed source with a signature is unnamed too`() {
        val forward = forwardOf(
            """<div class="tgme_widget_message_forwarded_from accent_color">Forwarded from&nbsp;<span class="tgme_widget_message_forwarded_from_name"><span dir="auto"></span></span>&nbsp;(<span class="tgme_widget_message_forwarded_from_author" dir="auto">Антон Хитров</span>)</div>""",
        )
        assertTrue(forward!!.isUnnamed)
        assertEquals("Антон Хитров", forward.author)
    }

    // The embed page of suspilnenews/80673, whose list-page header is the unnamed form.
    private fun embedPage(dataPost: String, header: String) = """
        <html><body class="widget_frame_base tgme_widget body_widget_post emoji_image nodark">
          <div class="tgme_widget_message_wrap js-widget_message_wrap">
            <div class="tgme_widget_message text_not_supported_wrap js-widget_message" data-post="$dataPost" data-post-id="80673">
              <div class="tgme_widget_message_bubble">
                $header
                <div class="tgme_widget_message_text js-message_text" dir="auto">Сьогодні РФ атакувала цивільне підприємство.</div>
              </div>
            </div>
          </div>
        </body></html>
    """.trimIndent()

    private val namedHeader =
        """<div class="tgme_widget_message_forwarded_from accent_color">Forwarded from&nbsp;<a class="tgme_widget_message_forwarded_from_name" href="https://t.me/suspilnesumy/49749"><span dir="auto">Суспільне Суми</span></a></div>"""

    @Test
    fun `the embed page names the source the list left blank`() {
        val forward = TmePageParser.parseEmbedForward(embedPage("suspilnenews/80673", namedHeader), 80673L)
        assertEquals(WebForwardSource("Суспільне Суми", "https://t.me/suspilnesumy/49749"), forward)
    }

    @Test
    fun `the embed page is matched on the seq, whatever handle it prints`() {
        val forward = TmePageParser.parseEmbedForward(embedPage("SuspilneNews/80673", namedHeader), 80673L)
        assertEquals("Суспільне Суми", forward?.channelName)
    }

    @Test
    fun `an embed page of another post names nothing`() {
        assertNull(TmePageParser.parseEmbedForward(embedPage("suspilnenews/80674", namedHeader), 80673L))
    }

    @Test
    fun `an embed page of a post that is not a forward names nothing`() {
        assertNull(TmePageParser.parseEmbedForward(embedPage("suspilnenews/80673", ""), 80673L))
    }

    @Test
    fun `the embed url is the post widget page`() {
        assertEquals("https://t.me/suspilnenews/80673?embed=1&mode=tme", buildTmeEmbedUrl("suspilnenews", 80673L))
        assertNull(buildTmeEmbedUrl("bad/handle", 1L))
        assertNull(buildTmeEmbedUrl("suspilnenews", 0L))
    }

    private fun post(forward: WebForwardSource?) = WebPost(
        id = "demo/1",
        seq = 1L,
        publishedAt = "2026-05-23T10:00:00Z",
        textHtml = "hello",
        media = persistentListOf(),
        webPreview = null,
        forwardedFrom = forward,
        views = null,
        reactions = persistentListOf(),
    )

    @Test
    fun `a list page that blanks a named source again is not an edit`() {
        val named = post(WebForwardSource("Суспільне Суми", "https://t.me/suspilnesumy/49749"))
        val unnamed = post(WebForwardSource("", ""))
        assertNull(WebPostDiff().detectChange(named, unnamed))
        assertNull(WebPostDiff().detectChange(unnamed, named))
    }

    @Test
    fun `a forward that changes source or appears is still an edit`() {
        val a = post(WebForwardSource("A", "https://t.me/a/1"))
        val b = post(WebForwardSource("B", "https://t.me/b/1"))
        assertEquals(WebPostDiff.Change.EDITED, WebPostDiff().detectChange(a, b))
        assertEquals(WebPostDiff.Change.EDITED, WebPostDiff().detectChange(post(null), a))
    }
}
