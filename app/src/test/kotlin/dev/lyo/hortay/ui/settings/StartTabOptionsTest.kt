package dev.lyo.hortay.ui.settings

import dev.lyo.hortay.data.FeedStartTab
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class StartTabOptionsTest {
    private fun options(stored: FeedStartTab, shown: Set<Int>, hasArchive: Boolean) = startTabOptions(
        folders = listOf(1 to "News", 2 to "People"),
        stored = stored,
        isShown = { it in shown },
        hasArchive = hasArchive,
        allLabel = "All",
        archiveLabel = "Archive",
    ).map { it.label }

    @Test
    fun `lists only folders the feed shows, between All and Archive`() {
        assertEquals(listOf("All", "News", "Archive"), options(FeedStartTab.All, setOf(1), hasArchive = true))
    }

    @Test
    fun `the picked folder stays listed while the feed doesn't show it`() {
        assertEquals(listOf("All", "People"), options(FeedStartTab.Folder(2), emptySet(), hasArchive = false))
    }

    @Test
    fun `a deleted folder leaves nothing to choose`() {
        assertEquals(listOf("All"), options(FeedStartTab.Folder(9), emptySet(), hasArchive = false))
    }
}
