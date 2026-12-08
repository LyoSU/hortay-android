package dev.lyo.hortay.ui.channels

import dev.lyo.hortay.data.subscriptions.FollowedChannel
import dev.lyo.hortay.testutil.testPost
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ChannelSectionsTest {

    @Test
    fun `joined wins over followed, and a channel that is neither is not listed`() {
        assertEquals(ChannelSection.Joined, channelSection(1, joined = setOf(1), followed = setOf(1)))
        assertEquals(ChannelSection.NotJoined, channelSection(2, joined = setOf(1), followed = setOf(2)))
        assertNull(channelSection(3, joined = setOf(1), followed = setOf(2)))
    }

    @Test
    fun `rows split into both sections in display order, a left channel dropped`() {
        val followed = FollowedChannel(-2L, "f", "F", 0L, 0L, 0L, FollowedChannel.Status.Ok)
        val rows = channelSummaries(
            listOf(
                testPost(id = 1, chatId = -3L, date = 30),
                testPost(id = 1, chatId = -1L, date = 20),
                testPost(id = 1, chatId = -4L, date = 10),
            ),
            mapOf(-2L to followed),
        )
        val sections = partitionChannels(rows, joined = setOf(-1L, -4L), followed = setOf(-2L))
        assertEquals(ChannelSection.entries, sections.keys.toList())
        assertEquals(listOf(-1L, -4L), sections.getValue(ChannelSection.Joined).map { it.chatId })
        assertEquals(listOf(-2L), sections.getValue(ChannelSection.NotJoined).map { it.chatId })
        // -3 is in the pool (a channel the account left, an opened preview) but not listed.
        assertEquals(setOf(-1L, -2L, -4L), sections.values.flatten().mapTo(HashSet()) { it.chatId })
        val listed = listedChannels(rows, joined = setOf(-1L, -4L), followed = setOf(-2L))
        assertEquals(rows.map { it.chatId }.filter { it != -3L }, listed.map { it.chatId })
    }

    @Test
    fun `empty sections are still present`() {
        val sections = partitionChannels(emptyList(), emptySet(), emptySet())
        assertEquals(2, sections.size)
        sections.values.forEach { assertEquals(0, it.size) }
    }

    @Test
    fun `a member channel missing from the chat lists is joined`() {
        val joined = joinedChatIds(members = setOf(-1L), main = setOf(-2L), archived = setOf(-3L))
        assertEquals(setOf(-1L, -2L, -3L), joined)
        assertEquals(ChannelSection.Joined, channelSection(-1L, joined, followed = emptySet()))
        // Hand-off: a member still in the followed store is already joined.
        assertEquals(ChannelSection.Joined, channelSection(-1L, joined, followed = setOf(-1L)))
        assertNull(channelSection(-4L, joined, followed = emptySet()))
    }
}
