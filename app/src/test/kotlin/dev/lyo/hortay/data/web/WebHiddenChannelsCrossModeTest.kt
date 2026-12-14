package dev.lyo.hortay.data.web

import dev.lyo.hortay.data.ChannelIdAlias
import dev.lyo.hortay.data.FakeStrings
import dev.lyo.hortay.data.IgnoredChannelsStore
import kotlinx.collections.immutable.persistentListOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * A channel hidden while signed in (real chat id) must stay out of the guest feed and its
 * notifications once web.db knows the channel's real id, while guest rows keep their
 * synthetic chat id.
 */
class WebHiddenChannelsCrossModeTest {

    private val bare = 1_006_503_122L
    private val realChatId = -1_001_006_503_122L

    private fun entry(username: String, channelId: Long?) = ChannelEntry(
        info = WebChannelInfo(
            username = username,
            title = username,
            description = "",
            avatarUrl = null,
            subscribers = null,
            isVerified = false,
        ),
        isSubscribed = true,
        lastFetchedAtMs = null,
        status = ChannelFetchStatus.Idle,
        error = null,
        retryAfterMs = null,
        channelId = channelId,
    )

    @Test
    fun `real chat id is the TDLib -100 form of the bare id`() {
        assertEquals(realChatId, WebPostAdapter.realChatId(bare))
    }

    @Test
    fun `a row pairs its synthetic id with its real id only once the real id is known`() {
        assertEquals(
            ChannelIdAlias(WebPostAdapter.stableChatId("news"), realChatId),
            WebFeedSource.aliasOf(entry("news", bare)),
        )
        assertNull(WebFeedSource.aliasOf(entry("news", null)))
        assertNull(WebFeedSource.aliasOf(entry("news", 0L)))
        assertNull(WebFeedSource.aliasOf(entry("news", -5L)))
    }

    @Test
    fun `notification eligibility matches a signed-in hide through the real id`() {
        assertTrue(WebFeedSource.isHiddenIn(setOf(realChatId), "news", bare))
        assertFalse(WebFeedSource.isHiddenIn(setOf(realChatId), "news", null))
        assertTrue(WebFeedSource.isHiddenIn(setOf(WebPostAdapter.stableChatId("News")), "news", null))
        assertFalse(WebFeedSource.isHiddenIn(emptySet(), "news", bare))
    }

    @Test
    fun `the guest feed drops a channel hidden by its real id and keeps synthetic row ids`() {
        val post = WebPostAdapter.toTimelinePost(
            seq = 1,
            publishedAtIso = "2026-01-01T00:00:00+00:00",
            textHtml = "post",
            mediaList = emptyList(),
            webPreview = null,
            forwarded = null,
            viewsRaw = "1",
            reactionsList = emptyList(),
            channelUsername = "news",
            channelTitle = "news",
            channelAvatarUrl = null,
            strings = FakeStrings,
            channelPeerId = bare,
        )
        assertEquals(WebPostAdapter.stableChatId("news"), post.chatId)
        val pairs = listOfNotNull(WebFeedSource.aliasOf(entry("news", bare)))
        val hidden = IgnoredChannelsStore.expandAcrossModes(setOf(realChatId), pairs)
        val composed = WebFeedSource.composeFeed(persistentListOf(post), persistentListOf(), hidden)
        assertTrue(composed.posts.isEmpty())
    }
}
