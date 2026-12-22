package dev.lyo.hortay.data

import kotlinx.collections.immutable.persistentMapOf
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReadCursorsTest {

    @Test
    fun `post with id above cursor is unread`() {
        val cursors = persistentMapOf(CHAT_ID to 100L)
        assertTrue(post(id = 101L).isUnreadIn(cursors))
    }

    @Test
    fun `post with id equal to cursor is read`() {
        val cursors = persistentMapOf(CHAT_ID to 100L)
        assertFalse(post(id = 100L).isUnreadIn(cursors))
    }

    @Test
    fun `post with id below cursor is read`() {
        val cursors = persistentMapOf(CHAT_ID to 100L)
        assertFalse(post(id = 99L).isUnreadIn(cursors))
    }

    @Test
    fun `post in chat with no recorded cursor counts as read`() {
        // Cold-start race: TDLib has not yet emitted UpdateNewChat for this
        // chat, so we have no cursor. Treat as read — flashing the whole feed as
        // unread for the first 500ms after auth reads as a UI bug.
        assertFalse(post(id = 9_999L).isUnreadIn(EmptyReadCursors))
    }

    @Test
    fun `album stays unread when cursor is below the highest member id`() {
        // External acks (UpdateChatReadInbox from the official Telegram
        // client) can land the cursor mid-album: anchor below cursor, later
        // members above. Comparing only anchor.id would flip the card to
        // "read" prematurely — the card must stay unread until every
        // member is at or below the cursor.
        val cursors = persistentMapOf(CHAT_ID to 102L)
        val album = post(id = 100L).copy(albumMessageIds = listOf(100L, 101L, 102L, 103L, 104L))
        assertTrue(album.isUnreadIn(cursors), "104 > 102 — card must still be unread")
    }

    @Test
    fun `album marked read only when cursor passes the highest member id`() {
        val cursors = persistentMapOf(CHAT_ID to 104L)
        val album = post(id = 100L).copy(albumMessageIds = listOf(100L, 101L, 102L, 103L, 104L))
        assertFalse(album.isUnreadIn(cursors), "cursor at top member — card is read")
    }

    @Test
    fun `discussion thread reply is never marked unread`() {
        val cursors = persistentMapOf(CHAT_ID to 100L)
        val reply = post(id = 200L).copy(parentId = 42L)
        assertFalse(reply.isUnreadIn(cursors))
    }

    private companion object {
        const val CHAT_ID = -1001L
    }

    private fun post(
        id: Long = 1L,
        chatId: Long = CHAT_ID,
        date: Long = 0L,
    ): TimelinePost = TimelinePost(
        id = id, chatId = chatId, mediaAlbumId = 0L,
        senderName = "C", senderHandle = null, avatarThumb = null, avatarFileId = null,
        content = PostContent.Text(FormattedText.Empty),
        views = 0, date = date, editDate = 0L,
        forwardOrigin = null, authorSignature = null, reply = null,
        reactions = Reactions(0, emptyList()), commentCount = null,
        albumMessageIds = emptyList(), parentId = null,
    )
}
