package dev.lyo.hortay.ui.main

import androidx.compose.ui.unit.dp
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class WindowLayoutTest {

    @Test
    fun `phones keep the bottom bar in both orientations`() {
        assertEquals(WindowLayout.Compact, windowLayoutFor(412.dp, 915.dp))
        assertEquals(WindowLayout.Compact, windowLayoutFor(915.dp, 412.dp))
    }

    @Test
    fun `medium windows get the rail and expanded ones two panes`() {
        assertEquals(WindowLayout.Rail, windowLayoutFor(600.dp, 960.dp))
        assertEquals(WindowLayout.Rail, windowLayoutFor(839.dp, 960.dp))
        assertEquals(WindowLayout.TwoPane, windowLayoutFor(840.dp, 700.dp))
        assertEquals(WindowLayout.TwoPane, windowLayoutFor(1280.dp, 800.dp))
    }

    @Test
    fun `a push slides forward, a pop back, another row crossfades`() {
        assertEquals(PaneMove.Forward, paneMove(listOf("home", "a"), listOf("home", "a", "b")))
        assertEquals(PaneMove.Back, paneMove(listOf("home", "a", "b"), listOf("home", "a")))
        assertEquals(PaneMove.Replace, paneMove(listOf("home", "a", "b"), listOf("home", "c")))
        assertEquals(PaneMove.Replace, paneMove(listOf("home"), listOf("home", "a")))
        assertEquals(PaneMove.Replace, paneMove(listOf("home", "a"), listOf("home")))
    }

    @Test
    fun `a row picked beside the detail replaces everything open`() {
        val stack = mutableListOf("home", "a", "b")
        stack.openDetail("c", replace = true)
        assertEquals(listOf("home", "c"), stack)
    }

    @Test
    fun `the row already open only closes what was opened from it`() {
        val stack = mutableListOf("home", "a", "b")
        stack.openDetail("A", replace = true) { open, key -> open.equals(key, ignoreCase = true) }
        assertEquals(listOf("home", "a"), stack)
    }

    @Test
    fun `with one pane every open is a push`() {
        val stack = mutableListOf("home", "a")
        stack.openDetail("b", replace = false)
        assertEquals(listOf("home", "a", "b"), stack)
    }

    @Test
    fun `the list pane keeps a phone's width`() {
        assertEquals(340.dp, listPaneWidth(744.dp))
        assertEquals(480.dp, listPaneWidth(1600.dp))
    }
}
