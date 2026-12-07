package dev.lyo.hortay.ui.timeline

import dev.lyo.hortay.data.ForwardOrigin
import dev.lyo.hortay.data.FormattedText
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.data.Reactions
import dev.lyo.hortay.data.ReplyMediaKind
import dev.lyo.hortay.data.TimelinePost
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentSet
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Step 3 of [clusterFeed]: a "Головне" story folds into one row. */
class FeedStoryFoldTest {

    private val minute = 60_000L

    private fun post(
        chatId: Long,
        id: Long,
        date: Long,
        forwardOf: Pair<Long, Long>? = null,
    ): TimelinePost = TimelinePost(
        id = id,
        chatId = chatId,
        mediaAlbumId = 0L,
        senderName = "ch$chatId",
        senderHandle = null,
        avatarThumb = null,
        avatarFileId = null,
        content = PostContent.Text(FormattedText.plain("body")),
        views = 0,
        date = date,
        editDate = 0L,
        forwardOrigin = forwardOf?.let { (src, msg) ->
            ForwardOrigin.Channel(
                channelName = "src$src",
                authorSignature = null,
                sourceChatId = src,
                sourceHandle = null,
                sourceMessageId = msg,
            )
        },
        authorSignature = null,
        reply = null,
        reactions = Reactions(0, emptyList()),
        commentCount = null,
        albumMessageIds = emptyList(),
    )

    private fun badge(p: TimelinePost) =
        ChannelBadge(chatId = p.chatId, title = p.senderName, thumb = null, fileId = null, latestPostDate = p.date)

    private fun story(id: String, vararg members: TimelinePost) = FeedStorySource(
        story = FeedStory(
            id = id,
            headline = PostHeadline(title = "title", snippet = null, mediaKind = ReplyMediaKind.None, titleIsFallback = false),
            channels = persistentListOf(),
            sourceCount = members.size,
            picture = null,
            firstDate = members.minOf { it.date },
            lastDate = members.maxOf { it.date },
            details = null,
        ),
        memberKeys = members.map { it.feedKey() }.toPersistentSet(),
    )

    private fun cluster(posts: List<TimelinePost>, vararg stories: FeedStorySource) =
        clusterFeed(posts, emptySet(), ::badge, stories = stories.toList())

    @Test
    fun `three members fold into the oldest one`() {
        val a = post(chatId = 1, id = 10, date = 0)
        val b = post(chatId = 2, id = 20, date = 10 * minute)
        val c = post(chatId = 3, id = 30, date = 20 * minute)
        val other = post(chatId = 4, id = 40, date = 15 * minute)

        val result = cluster(listOf(c, other, b, a), story("s", a, b, c))

        assertEquals(listOf(other, a), result.posts)
        val annotation = result.annotations.getValue(a.feedKey())
        assertEquals("s", annotation.story?.id)
        assertEquals(setOf(20L, 30L), annotation.story!!.folded.map { it.post.highestId }.toSet())
        assertEquals(a.feedKey(), result.keptKeyOf[b.feedKey()])
        assertEquals(a.feedKey(), result.keptKeyOf[c.feedKey()])
        assertNull(result.annotations[other.feedKey()])
    }

    @Test
    fun `fewer than two members present leaves the feed alone`() {
        val a = post(chatId = 1, id = 10, date = 0)
        val absent = post(chatId = 2, id = 20, date = 10 * minute)
        val other = post(chatId = 4, id = 40, date = 15 * minute)

        val result = cluster(listOf(other, a), story("s", a, absent))

        assertEquals(listOf(other, a), result.posts)
        assertTrue(result.annotations.isEmpty())
        assertTrue(result.keptKeyOf.isEmpty())
    }

    @Test
    fun `trending posts never fold`() {
        // A trending "story" never reaches clusterFeed: feedStorySourceOf drops it. With no
        // sources the feed is unchanged.
        val a = post(chatId = 1, id = 10, date = 0)
        val b = post(chatId = 2, id = 20, date = 10 * minute)
        val result = clusterFeed(listOf(b, a), emptySet(), ::badge, stories = emptyList())
        assertEquals(listOf(b, a), result.posts)
    }

    @Test
    fun `a hidden member's forward copy resolves to the story row and keeps it unread`() {
        val a = post(chatId = 1, id = 10, date = 0)
        val b = post(chatId = 2, id = 20, date = 10 * minute)
        val fwdOfB = post(chatId = 5, id = 50, date = 12 * minute, forwardOf = 2L to 20L)

        val result = cluster(listOf(fwdOfB, b, a), story("s", a, b))

        assertEquals(listOf(a), result.posts)
        // forward copy → b (step 1) → a (step 3): resolved to the visible row.
        assertEquals(a.feedKey(), result.resolveKey(fwdOfB.feedKey()))
        assertEquals(listOf(fwdOfB), result.storyCompanions.getValue(a.feedKey()))
        val annotation = result.annotations.getValue(a.feedKey())
        // Everything read but the copy in chat 5: still unread, one unit (b and its copy).
        val cursors = mapOf(1L to 10L, 2L to 20L, 5L to 0L)
        assertTrue(rowHasUnread(a, annotation) { cursors[it] })
        assertEquals(1, rowUnreadCount(a, annotation) { cursors[it] })
    }

    @Test
    fun `a series row keeps its series and stays out of the story`() {
        val burst = (0 until 5).map { i -> post(chatId = 1, id = 100L + i, date = i * 3 * minute) }.reversed()
        val seriesKept = burst.last()
        val b = post(chatId = 2, id = 20, date = 30 * minute)
        val c = post(chatId = 3, id = 30, date = 40 * minute)

        val result = cluster(listOf(c, b) + burst, story("s", seriesKept, b, c))

        assertEquals(listOf(b, seriesKept), result.posts)
        assertEquals(4, result.annotations.getValue(seriesKept.feedKey()).seriesHidden)
        assertNull(result.annotations.getValue(seriesKept.feedKey()).story)
        assertNotNull(result.annotations.getValue(b.feedKey()).story)
        assertEquals(b.feedKey(), result.resolveKey(c.feedKey()))
        // Series members still resolve to their series row.
        burst.dropLast(1).forEach { assertEquals(seriesKept.feedKey(), result.resolveKey(it.feedKey())) }
    }

    @Test
    fun `unread counting includes hidden members`() {
        val a = post(chatId = 1, id = 10, date = 0)
        val b = post(chatId = 2, id = 20, date = 10 * minute)
        val c = post(chatId = 3, id = 30, date = 20 * minute)

        val result = cluster(listOf(c, b, a), story("s", a, b, c))
        val annotation = result.annotations.getValue(a.feedKey())

        val allUnread = mapOf(1L to 0L, 2L to 0L, 3L to 0L)
        assertEquals(3, rowUnreadCount(a, annotation) { allUnread[it] })

        // The kept post read by the dwell: the hidden members keep the row unread.
        val keptRead = mapOf(1L to 10L, 2L to 0L, 3L to 0L)
        assertTrue(rowHasUnread(a, annotation) { keptRead[it] })
        assertEquals(2, rowUnreadCount(a, annotation) { keptRead[it] })

        val allRead = mapOf(1L to 10L, 2L to 20L, 3L to 30L)
        assertFalse(rowHasUnread(a, annotation) { allRead[it] })
    }

    @Test
    fun `navigation stops counting hidden members once the row's own post is read`() {
        val a = post(chatId = 1, id = 10, date = 0)
        val b = post(chatId = 2, id = 20, date = 10 * minute)
        val c = post(chatId = 3, id = 30, date = 20 * minute)
        val fwdOfA = post(chatId = 5, id = 50, date = 2 * minute, forwardOf = 1L to 10L)

        val result = cluster(listOf(c, b, fwdOfA, a), story("s", a, b, c))
        assertEquals(listOf(a), result.posts)
        val annotation = result.annotations.getValue(a.feedKey())

        // Own post unread: a jump target, and the badge counts the whole story.
        val allUnread = mapOf(1L to 0L, 2L to 0L, 3L to 0L, 5L to 0L)
        assertTrue(rowNeedsVisit(a, annotation) { allUnread[it] })
        assertEquals(3, rowNavigationUnreadCount(a, annotation) { allUnread[it] })

        // Own post read, its forward copy still unread: the same content, still a target.
        val copyUnread = mapOf(1L to 10L, 2L to 0L, 3L to 0L, 5L to 0L)
        assertTrue(rowNeedsVisit(a, annotation) { copyUnread[it] })
        assertEquals(3, rowNavigationUnreadCount(a, annotation) { copyUnread[it] })

        // Own post and copy read (dwell or a "next unread" step): navigation moves on and the
        // badge reaches 0, while the row itself still shows its unread reports.
        val keptRead = mapOf(1L to 10L, 2L to 0L, 3L to 0L, 5L to 50L)
        assertFalse(rowNeedsVisit(a, annotation) { keptRead[it] })
        assertEquals(0, rowNavigationUnreadCount(a, annotation) { keptRead[it] })
        assertTrue(rowHasUnread(a, annotation) { keptRead[it] })
        assertEquals(2, rowUnreadCount(a, annotation) { keptRead[it] })
    }

    @Test
    fun `the next unread scan steps past a read story row and never returns to it`() {
        val a = post(chatId = 1, id = 10, date = 0)
        val b = post(chatId = 2, id = 20, date = 10 * minute)
        val c = post(chatId = 3, id = 30, date = 20 * minute)
        val newer = post(chatId = 4, id = 40, date = 60 * minute)

        val result = cluster(listOf(newer, c, b, a), story("s", a, b, c))
        assertEquals(listOf(newer, a), result.posts)
        val rows = result.posts
        fun target(cursors: Map<Long, Long>): Int = rows.indexOfLast { p ->
            rowNeedsVisit(p, result.annotations[p.feedKey()]) { cursors[it] }
        }

        // Story row's own post unread: it is the oldest unread, the first landing.
        assertEquals(1, target(mapOf(1L to 0L, 2L to 0L, 3L to 0L, 4L to 0L)))
        // Leaving it acks only its own post: the next landing is the newer row …
        assertEquals(0, target(mapOf(1L to 10L, 2L to 0L, 3L to 0L, 4L to 0L)))
        // … and once that is read too, nothing is left — the story row is not a target again.
        assertEquals(-1, target(mapOf(1L to 10L, 2L to 0L, 3L to 0L, 4L to 40L)))
    }

    @Test
    fun `the divider ignores a read story row's hidden reports`() {
        val a = post(chatId = 1, id = 10, date = 0)
        val b = post(chatId = 2, id = 20, date = 10 * minute)
        val newer = post(chatId = 4, id = 40, date = 60 * minute)
        val result = cluster(listOf(newer, b, a), story("s", a, b))
        val items = result.posts.map { FeedItem.Post(it) }
        val cursors = persistentMapOf(1L to 10L, 2L to 0L, 4L to 0L)

        val withDivider = withBoundary(
            items, cursors, epoch = 1L, recencyCutoffMs = 0L, annotations = result.annotations,
        )

        // Divider right after the newer unread row, not after the read story row below it.
        assertEquals(listOf(newer.feedKey(), null, a.feedKey()), withDivider.map { (it as? FeedItem.Post)?.key })
    }

    @Test
    fun `a new member joins behind the kept row`() {
        val a = post(chatId = 1, id = 10, date = 0)
        val b = post(chatId = 2, id = 20, date = 10 * minute)
        val before = cluster(listOf(b, a), story("s", a, b))
        assertEquals(listOf(a), before.posts)

        val c = post(chatId = 3, id = 30, date = 20 * minute)
        val after = cluster(listOf(c, b, a), story("s", a, b, c))

        assertEquals(listOf(a), after.posts)
        assertEquals(a.feedKey(), after.resolveKey(c.feedKey()))
        assertEquals(2, after.annotations.getValue(a.feedKey()).story!!.folded.size)
    }

    @Test
    fun `a story row gets no also-covered-by line`() {
        val a = post(chatId = 1, id = 10, date = 0)
        val b = post(chatId = 2, id = 20, date = 10 * minute)
        val c = post(chatId = 3, id = 30, date = 20 * minute)
        val result = cluster(listOf(c, b, a), story("s", a, b))
        val peers = mapOf(
            a.feedKey() to listOf(StoryPeer(key = c.feedKey(), chatId = 3L), StoryPeer(key = b.feedKey(), chatId = 2L)),
        )
        val scope = listOf(a, b, c).associate { it.chatId to badge(it) }

        val merged = withStoryCoverage(result.annotations, peers, scope)

        assertTrue(merged.getValue(a.feedKey()).coveredBy.isEmpty())
    }

    @Test
    fun `a story sentence never cuts a word and prefers the new figure`() {
        val text = "⚡️ Терміново\nУ Харкові пролунали вибухи, працює ППО. Загинули 5 людей, ще 12 поранені внаслідок удару."
        assertEquals("Загинули 5 людей, ще 12 поранені внаслідок удару.", storySentence(text, prefer = "5", skip = null))
        assertEquals("У Харкові пролунали вибухи, працює ППО.", storySentence(text, prefer = null, skip = null))
        val long = "слово ".repeat(60).trim()
        val clamped = clampSentence(long)
        assertTrue(clamped.endsWith("…"))
        assertTrue(clamped.removeSuffix("…").split(' ').all { it == "слово" })
    }
}
