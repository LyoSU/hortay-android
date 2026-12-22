package dev.lyo.hortay.ui.timeline

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StartTabPendingTest {
    private fun pending(
        folderId: Int? = null,
        archive: Boolean = false,
        known: List<Int> = emptyList(),
        members: Boolean = false,
        syncDone: Boolean = false,
    ) = startTabPending(folderId, archive, known, members, syncDone)

    @Test
    fun `All never waits`() = assertFalse(pending())

    @Test
    fun `a folder waits for the list and then for its members`() {
        assertTrue(pending(folderId = 3))
        assertTrue(pending(folderId = 3, known = listOf(2, 3)))
        assertFalse(pending(folderId = 3, known = listOf(2, 3), members = true))
    }

    @Test
    fun `a deleted folder doesn't wait`() = assertFalse(pending(folderId = 3, known = listOf(2)))

    @Test
    fun `the archive waits for the session sync`() {
        assertTrue(pending(archive = true))
        assertFalse(pending(archive = true, syncDone = true))
    }
}
