package dev.lyo.hortay.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class FeedStartTabTest {
    @Test
    fun `every tab survives a round trip`() {
        for (tab in listOf(FeedStartTab.All, FeedStartTab.Archive, FeedStartTab.Folder(7))) {
            assertEquals(tab, FeedStartTab.parse(tab.serialize()))
        }
    }

    @Test
    fun `an absent or malformed value opens All`() {
        for (stored in listOf(null, "", "folder:", "folder:x", "foryou")) {
            assertEquals(FeedStartTab.All, FeedStartTab.parse(stored))
        }
    }
}
