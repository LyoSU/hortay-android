package dev.lyo.hortay.ui.timeline

import dev.lyo.hortay.data.ExpiredKind
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.bookmarkKey
import dev.lyo.hortay.testutil.testPost
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FeedEmptyKindTest {

    private fun resolve(
        savedOnly: Boolean = false,
        scopeIsAll: Boolean = true,
        postsOutsideScope: Boolean = false,
        pendingInScope: Boolean = false,
        syncDone: Boolean = true,
        feedChannelIds: Set<Long>? = emptySet(),
        hidden: Set<Long> = emptySet(),
        postChatIds: Set<Long> = emptySet(),
    ) = resolveFeedEmptyKind(
        savedOnly = savedOnly,
        scopeIsAll = scopeIsAll,
        postsOutsideScope = postsOutsideScope,
        pendingInScope = pendingInScope,
        syncDone = syncDone,
        feedChannelIds = feedChannelIds,
        hiddenChatIds = hidden,
        postChatIds = postChatIds,
    )

    @Test
    fun `saved wins over every other signal`() {
        assertEquals(EmptyKind.Saved, resolve(savedOnly = true, postsOutsideScope = true, hidden = setOf(1L)))
    }

    @Test
    fun `no channels at all is the only default`() {
        assertEquals(EmptyKind.Default, resolve())
    }

    @Test
    fun `posts left out by a folder or the archive tab name the tab`() {
        assertEquals(EmptyKind.ScopeEmpty, resolve(scopeIsAll = false, postsOutsideScope = true))
    }

    @Test
    fun `an empty All tab with posts elsewhere means everything is archived`() {
        assertEquals(EmptyKind.AllArchived, resolve(scopeIsAll = true, postsOutsideScope = true))
    }

    @Test
    fun `posts waiting behind the arrivals pill read as caught up`() {
        assertEquals(EmptyKind.CaughtUp, resolve(pendingInScope = true, feedChannelIds = setOf(1L)))
    }

    @Test
    fun `every channel hidden`() {
        assertEquals(
            EmptyKind.AllHidden,
            resolve(feedChannelIds = setOf(1L, 2L), hidden = setOf(1L, 2L, 3L), postChatIds = setOf(1L)),
        )
    }

    @Test
    fun `some channels hidden and the rest silent is not all hidden`() {
        assertEquals(EmptyKind.NotLoaded, resolve(feedChannelIds = setOf(1L, 2L), hidden = setOf(1L)))
    }

    @Test
    fun `a visible channel with posts the feed dropped is the word filter`() {
        assertEquals(
            EmptyKind.Filtered,
            resolve(feedChannelIds = setOf(1L, 2L), hidden = setOf(1L), postChatIds = setOf(2L)),
        )
    }

    @Test
    fun `posts from chats outside the channel set do not count as filtered`() {
        // A channel opened from a link but not joined leaves its rows in the source.
        assertEquals(EmptyKind.NotLoaded, resolve(feedChannelIds = setOf(1L), postChatIds = setOf(9L)))
    }

    @Test
    fun `channels without posts could not load`() {
        assertEquals(EmptyKind.NotLoaded, resolve(feedChannelIds = setOf(1L)))
    }

    @Test
    fun `a sync that never finished could not load even with no known channel`() {
        assertEquals(EmptyKind.NotLoaded, resolve(syncDone = false))
    }

    @Test
    fun `guest mode falls back to the chats that have posts`() {
        assertEquals(EmptyKind.AllHidden, resolve(feedChannelIds = null, hidden = setOf(5L), postChatIds = setOf(5L)))
        assertEquals(EmptyKind.Default, resolve(feedChannelIds = null))
    }

    @Test
    fun `a post the tab accepts is not outside the tab`() {
        // The latch's lagging frame and guest mode's "All": posts are in the feed and the tab
        // takes them, so nothing is "outside" — never "everything is archived".
        val posts = listOf(testPost(id = 1L, chatId = 5L))
        assertFalse(hasPostsOutsideScope(posts, emptySet()) { true })
    }

    @Test
    fun `a readable post the tab rejects is outside the tab`() {
        val archived = testPost(id = 1L, chatId = 5L)
        val inAll = testPost(id = 2L, chatId = 6L)
        assertTrue(hasPostsOutsideScope(listOf(archived, inAll), emptySet()) { it.chatId != 5L })
    }

    @Test
    fun `excluded keys and unreadable posts never count as outside the tab`() {
        val savedOnly = testPost(id = 1L, chatId = 5L)
        val expired = testPost(id = 2L, chatId = 5L, content = PostContent.ExpiredMedia(ExpiredKind.Photo))
        assertFalse(hasPostsOutsideScope(listOf(savedOnly, expired), setOf(savedOnly.bookmarkKey())) { false })
    }
}
