package dev.lyo.hortay.data

import kotlinx.coroutines.test.runTest
import org.drinkless.tdlib.TdApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * A bot's private version of a post (`Message.ephemeral_content`) is what the reader sees,
 * while every "what the channel published" consumer keeps the original — see
 * [EphemeralContent] and [TimelinePost.ephemeralOriginal].
 */
class EphemeralContentTest {

    private val channelId = -1_000_000_000_001L
    private val messageId = 7L shl 20

    private fun text(s: String) = TdApi.MessageText(TdApi.FormattedText(s, emptyArray()), null, null)

    private fun keyboard(label: String) = TdApi.ReplyMarkupInlineKeyboard(
        arrayOf(
            arrayOf(
                TdApi.InlineKeyboardButton(
                    label,
                    0L,
                    TdApi.ButtonStyleDefault(),
                    TdApi.InlineKeyboardButtonTypeCallback(byteArrayOf(1)),
                ),
            ),
        ),
        false,
    )

    private fun chat() = TdApi.Chat().apply {
        id = channelId
        title = "Channel"
        type = TdApi.ChatTypeSupergroup(1L, true)
    }

    private fun td() = FakeTdSender().apply {
        onAny("GetSupergroup") { _ -> TdApi.Supergroup().apply { usernames = null } }
        onAny("GetUser") { _ -> TdApi.User().apply { firstName = "User" } }
        onAny("GetChat") { _ -> chat() }
    }

    private fun message(ephemeral: TdApi.EphemeralMessageContent?) = TdApi.Message().apply {
        id = messageId
        chatId = channelId
        senderId = TdApi.MessageSenderChat(channelId)
        isChannelPost = true
        canBeSaved = true
        date = 1_000
        content = text("published")
        replyMarkup = keyboard("Vote")
        ephemeralContent = ephemeral
    }

    private fun ephemeral(body: String, markup: TdApi.ReplyMarkup?, canBeSaved: Boolean) =
        TdApi.EphemeralMessageContent().apply {
            this.canBeSaved = canBeSaved
            content = text(body)
            replyMarkup = markup
        }

    private val InlineKeyboard?.firstLabel: String? get() = this?.rows?.firstOrNull()?.firstOrNull()?.text

    @Test
    fun `a post shows the private version and keeps the published side`() = runTest {
        val msg = message(ephemeral("only for you", keyboard("Back"), canBeSaved = false))
        val post = MessageMapper(td(), FakeStrings).toChannelPost(msg, chat(), networkReplies = false)

        assertTrue(post.isEphemeral)
        assertEquals("only for you", post.content.captionPlain)
        assertEquals("Back", post.inlineKeyboard.firstLabel)
        assertTrue(post.protectedContent)
        assertEquals("published", post.publishedContent.captionPlain)
        assertEquals("Vote", post.publishedKeyboard.firstLabel)
        assertFalse(post.ephemeralOriginal!!.protectedContent)
        // Not an edit.
        assertEquals(0L, post.editDate)
        assertEquals(0, post.revisionCount)
    }

    @Test
    fun `ephemeral content without a keyboard drops the keyboard`() = runTest {
        val msg = message(ephemeral("only for you", null, canBeSaved = true))
        val post = MessageMapper(td(), FakeStrings).toChannelPost(msg, chat(), networkReplies = false)

        assertNull(post.inlineKeyboard)
        assertFalse(post.protectedContent)
        assertEquals("Vote", post.publishedKeyboard.firstLabel)
    }

    @Test
    fun `an ordinary post has no ephemeral side`() = runTest {
        val post = MessageMapper(td(), FakeStrings).toChannelPost(message(null), chat(), networkReplies = false)

        assertFalse(post.isEphemeral)
        assertNull(post.ephemeralOriginal)
        assertEquals("published", post.content.captionPlain)
        assertSame(post.content, post.publishedContent)
        assertEquals("Vote", post.inlineKeyboard.firstLabel)
    }

    @Test
    fun `a thread comment maps its ephemeral content the same way`() = runTest {
        val comment = TdApi.Message().apply {
            id = messageId
            chatId = channelId
            senderId = TdApi.MessageSenderUser(10L)
            canBeSaved = true
            content = text("published")
            ephemeralContent = ephemeral("only for you", keyboard("Back"), canBeSaved = false)
        }
        val post = MessageMapper(td(), FakeStrings).toThreadComment(comment)

        assertTrue(post.isEphemeral)
        assertEquals("only for you", post.content.captionPlain)
        assertEquals("published", post.publishedContent.captionPlain)
        assertTrue(post.protectedContent)
    }

    @Test
    fun `apply and revert are pure and never touch the edit state`() {
        val base = post("published").copy(editDate = 5_000L, revisionCount = 2)
        val payload = ephemeral("private", keyboard("Back"), canBeSaved = false)
        val view = EphemeralContent.viewOf(payload, messageId, FakeStrings)

        val shown = EphemeralContent.apply(base, view)
        assertEquals("private", shown.content.captionPlain)
        assertEquals("published", shown.publishedContent.captionPlain)
        assertTrue(shown.protectedContent)
        assertEquals(5_000L, shown.editDate)
        assertEquals(2, shown.revisionCount)
        // The input snapshot is left as it was.
        assertFalse(base.isEphemeral)
        assertEquals("published", base.content.captionPlain)

        // A second private version replaces the first, never the stored original.
        val second = EphemeralContent.viewOf(ephemeral("private 2", null, canBeSaved = true), messageId, FakeStrings)
        val shownAgain = EphemeralContent.apply(shown, second)
        assertEquals("private 2", shownAgain.content.captionPlain)
        assertEquals("published", shownAgain.publishedContent.captionPlain)

        val reverted = EphemeralContent.apply(shownAgain, null)
        assertEquals(base, reverted)

        // Reverting a post that shows nothing private is a no-op on the same instance.
        assertSame(base, EphemeralContent.apply(base, null))
    }

    @Test
    fun `a published edit during a private version lands in the original`() {
        val view = EphemeralContent.viewOf(ephemeral("private", null, canBeSaved = true), messageId, FakeStrings)
        val shown = EphemeralContent.apply(post("published"), view)

        val edited = EphemeralContent.withPublishedContent(shown, PostContent.Text(FormattedText.plain("published v2")))
        assertEquals("private", edited.content.captionPlain)
        assertEquals("published v2", edited.publishedContent.captionPlain)
        assertEquals("published v2", EphemeralContent.apply(edited, null).content.captionPlain)

        val plain = EphemeralContent.withPublishedContent(post("a"), PostContent.Text(FormattedText.plain("b")))
        assertEquals("b", plain.content.captionPlain)
    }

    @Test
    fun `the word filter judges the published text, not the private version`() {
        val rules = MuteRules(words = setOf("secret"), hideAds = false)
        val privateWord = EphemeralContent.apply(
            post("published"),
            EphemeralContent.viewOf(ephemeral("a secret", null, canBeSaved = true), messageId, FakeStrings),
        )
        assertFalse(rules.mutes(privateWord))

        val publishedWord = EphemeralContent.apply(
            post("a secret"),
            EphemeralContent.viewOf(ephemeral("clean", null, canBeSaved = true), messageId, FakeStrings),
        )
        assertTrue(rules.mutes(publishedWord))
    }

    private fun post(text: String): TimelinePost = TimelinePost(
        id = messageId,
        chatId = channelId,
        mediaAlbumId = 0L,
        senderName = "Channel",
        senderHandle = null,
        avatarThumb = null,
        avatarFileId = null,
        content = PostContent.Text(FormattedText.plain(text)),
        views = 0,
        date = 1L,
        editDate = 0L,
        forwardOrigin = null,
        authorSignature = null,
        reply = null,
        reactions = Reactions(0, emptyList()),
        commentCount = null,
        albumMessageIds = emptyList(),
        parentId = null,
    )
}
