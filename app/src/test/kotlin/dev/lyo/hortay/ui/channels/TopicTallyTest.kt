package dev.lyo.hortay.ui.channels

import dev.lyo.hortay.data.topics.ChannelTopic
import dev.lyo.hortay.data.topics.ChannelTopicAssignment
import kotlinx.collections.immutable.persistentListOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TopicTallyTest {

    private val news = ChannelTopicAssignment(auto = persistentListOf(ChannelTopic.News))
    private val tech = ChannelTopicAssignment(auto = persistentListOf(ChannelTopic.Tech))
    private val unplaced = ChannelTopicAssignment()

    @Test
    fun `unplaced channels count under Other`() {
        val tally = topicTally(listOf(1L, 2L, 3L), mapOf(1L to news, 2L to tech, 3L to unplaced))
        assertEquals(mapOf(ChannelTopic.News to 1, ChannelTopic.Tech to 1, ChannelTopic.Other to 1), tally.counts)
        assertTrue(tally.ready)
    }

    @Test
    fun `chips wait until nearly every channel is classified`() {
        val ids = (1L..10L).toList()
        val partial = topicTally(ids, mapOf(1L to news, 2L to tech))
        assertFalse(partial.ready)
        assertNull(partial.active(ChannelTopic.News))
        val full = topicTally(ids, ids.associateWith { if (it % 2 == 0L) news else tech })
        assertTrue(full.ready)
        assertEquals(ChannelTopic.News, full.active(ChannelTopic.News))
        assertNull(full.active(ChannelTopic.Sport))
    }

    @Test
    fun `counts cover exactly the given channels`() {
        val tally = topicTally(listOf(1L, 2L), mapOf(1L to news, 2L to news, 3L to tech))
        assertEquals(mapOf(ChannelTopic.News to 2), tally.counts)
        // One topic filters nothing: no chips.
        assertFalse(tally.ready)
    }
}
