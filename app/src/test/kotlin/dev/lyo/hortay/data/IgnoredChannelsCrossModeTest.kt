package dev.lyo.hortay.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class IgnoredChannelsCrossModeTest {

    private val guest = -1_000_123_456_789L
    private val real = -1_001_006_503_122L
    private val pair = ChannelIdAlias(guestChatId = guest, realChatId = real)

    @Test
    fun `a channel hidden by its real id is also hidden under its guest id`() {
        assertEquals(setOf(real, guest), IgnoredChannelsStore.expandAcrossModes(setOf(real), listOf(pair)))
    }

    @Test
    fun `a channel hidden by its guest id is also hidden under its real id`() {
        assertEquals(setOf(guest, real), IgnoredChannelsStore.expandAcrossModes(setOf(guest), listOf(pair)))
    }

    @Test
    fun `pairs of channels nobody hid add nothing`() {
        val other = ChannelIdAlias(guestChatId = -1_000_000_000_007L, realChatId = -1_000_000_000_008L)
        assertEquals(setOf(real), IgnoredChannelsStore.expandAcrossModes(setOf(real), listOf(other)))
        assertEquals(emptySet<Long>(), IgnoredChannelsStore.expandAcrossModes(emptySet(), listOf(pair)))
    }

    @Test
    fun `a running snooze expands like a permanent hide and stops with it`() {
        val snoozes = mapOf(real to 1_000L)
        val before = IgnoredChannelsStore.hiddenAt(emptySet(), snoozes, at = 999L)
        val after = IgnoredChannelsStore.hiddenAt(emptySet(), snoozes, at = 1_000L)
        assertEquals(setOf(real, guest), IgnoredChannelsStore.expandAcrossModes(before, listOf(pair)))
        assertEquals(emptySet<Long>(), IgnoredChannelsStore.expandAcrossModes(after, listOf(pair)))
    }
}
