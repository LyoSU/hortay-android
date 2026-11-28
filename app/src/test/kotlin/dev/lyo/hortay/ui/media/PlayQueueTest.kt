package dev.lyo.hortay.ui.media

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlayQueueTest {

    private fun entry(id: Long, chat: Long = 1L) = QueueEntry(
        key = id.toInt(),
        media = AudioPlaybackSession.MediaSource.TdFile(id.toInt()),
        durationMs = 60_000L,
        track = AudioPlaybackSession.TrackInfo(
            title = "t$id",
            performer = null,
            kind = AudioPlaybackSession.TrackKind.Audio,
            source = AudioPlaybackSession.MessageRef(chat, id),
        ),
    )

    private fun ids(queue: PlayQueue) = queue.entries.map { it.messageId }

    @Test
    fun `a tapped track starts a queue of its own with nothing around it`() {
        val q = PlayQueue.single(entry(20))
        assertEquals(20L, q.current?.messageId)
        assertNull(q.next)
        assertNull(q.previous)
        assertTrue(q.upcoming.isEmpty())
    }

    @Test
    fun `a newer window is appended oldest first, without the current track or duplicates`() {
        val q = PlayQueue.single(entry(20)).appendNewer(listOf(entry(40), entry(20), entry(30), entry(10), entry(30)))
        assertEquals(listOf(20L, 30L, 40L), ids(q))
        assertEquals(0, q.index)
        assertEquals(30L, q.next?.messageId)
        assertEquals(listOf(30L, 40L), q.upcoming.map { it.messageId })
        assertFalse(q.newerExhausted)
    }

    @Test
    fun `the cached window serves the following tracks without another lookup`() {
        val q = PlayQueue.single(entry(20)).appendNewer(listOf(entry(30), entry(40), entry(50)))
        val second = q.moveTo(q.index + 1)
        assertEquals(30L, second.current?.messageId)
        assertEquals(40L, second.next?.messageId)
        val third = second.moveTo(second.index + 1)
        assertEquals(50L, third.next?.messageId)
        assertNull(third.moveTo(third.index + 1).next)
    }

    @Test
    fun `an empty newer window marks the end so the queue stops asking`() {
        val q = PlayQueue.single(entry(20)).appendNewer(emptyList())
        assertTrue(q.newerExhausted)
        assertEquals(listOf(20L), ids(q))
        assertTrue(PlayQueue.single(entry(20)).appendNewer(listOf(entry(5))).newerExhausted)
    }

    @Test
    fun `an older window goes in front and keeps the current track loaded`() {
        val q = PlayQueue.single(entry(20)).appendNewer(listOf(entry(30)))
            .prependOlder(listOf(entry(5), entry(15), entry(25), entry(10)))
        assertEquals(listOf(5L, 10L, 15L, 20L, 30L), ids(q))
        assertEquals(20L, q.current?.messageId)
        assertEquals(15L, q.previous?.messageId)
        assertTrue(PlayQueue.single(entry(20)).prependOlder(emptyList()).olderExhausted)
    }

    @Test
    fun `an album queue starts at the given track and clamps a bad start`() {
        val album = listOf(entry(1), entry(2), entry(3))
        assertEquals(2L, PlayQueue.of(album, 1).current?.messageId)
        assertEquals(3L, PlayQueue.of(album, 9).current?.messageId)
        assertSame(PlayQueue.EMPTY, PlayQueue.of(emptyList(), 0))
        assertEquals(1, PlayQueue.of(album, 0).indexOfKey(2))
        assertEquals(-1, PlayQueue.of(album, 0).indexOfKey(99))
    }

    @Test
    fun `previous restarts past three seconds, else steps back`() {
        assertEquals(PreviousAction.Restart, previousAction(3_001L, hasCachedPrevious = true, canLookupOlder = true))
        assertEquals(PreviousAction.PlayCached, previousAction(3_000L, hasCachedPrevious = true, canLookupOlder = true))
        assertEquals(PreviousAction.LookupOlder, previousAction(500L, hasCachedPrevious = false, canLookupOlder = true))
        assertEquals(PreviousAction.Restart, previousAction(0L, hasCachedPrevious = false, canLookupOlder = false))
    }

    @Test
    fun `a queued next track advances even without a lookup source`() {
        assertTrue(shouldAutoAdvance(false, false, false, false, foreground = true, serviceRunning = false, hasQueuedNext = true))
        assertFalse(shouldAutoAdvance(false, false, false, true, foreground = true, serviceRunning = false, hasQueuedNext = true))
        assertFalse(shouldAutoAdvance(false, false, false, false, foreground = false, serviceRunning = false, hasQueuedNext = true))
    }
}
