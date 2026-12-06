package dev.lyo.hortay.ui.channels

import dev.lyo.hortay.data.discover.DiscoverChannel
import dev.lyo.hortay.data.discover.RecommendedChannel
import dev.lyo.hortay.ui.timeline.EmptyKind
import dev.lyo.hortay.ui.timeline.FEED_EMPTY_RECOMMENDED_MAX
import dev.lyo.hortay.ui.timeline.showsRecommendations
import dev.lyo.hortay.ui.timeline.storedCards
import kotlinx.collections.immutable.persistentListOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SimilarChannelsFilterTest {

    private fun card(id: Long, member: Boolean = false) = DiscoverChannel(
        chatId = id,
        username = null,
        title = "Channel $id",
        subscribers = null,
        avatarThumb = null,
        avatarFileId = null,
        isMember = member,
    )

    @Test
    fun `similar lists drop the channel itself, joined and followed channels`() {
        val list = listOf(card(-1L), card(-2L, member = true), card(-3L), card(-4L))
        val shown = visibleSimilar(list, followed = setOf(-3L), self = -1L)
        assertEquals(listOf(-4L), shown.map { it.chatId })
    }

    @Test
    fun `the empty feed shows stored recommendations without joined or followed ones, capped`() {
        val items = (1L..10L).map { id ->
            RecommendedChannel(card(-id, member = id == 2L), persistentListOf(-500L), null)
        }
        val cards = storedCards(items, followed = setOf(-3L))
        assertEquals(FEED_EMPTY_RECOMMENDED_MAX, cards.size)
        assertEquals(listOf(-1L, -4L, -5L, -6L, -7L), cards.map { it.chatId })
    }

    @Test
    fun `only the caught-up and no-channels empty feeds recommend channels`() {
        val recommending = EmptyKind.entries.filter { it.showsRecommendations() }
        assertEquals(setOf(EmptyKind.CaughtUp, EmptyKind.Default), recommending.toSet())
    }
}
