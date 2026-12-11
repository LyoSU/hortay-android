package dev.lyo.hortay.data.archive

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Locks the archive wipe's promise for copied media: a file that refuses deletion is not
 * forgotten. Its index row stays, and the next sweep (the next foreground entry) removes it,
 * as it removes a file the index never knew.
 */
class ArchivedMediaClearTest {

    @TempDir
    lateinit var dir: File

    @Test
    fun `a file that failed to delete on clear is removed by the next sweep`() = runTest {
        val db = newArchiveDb()
        val stuck = File(dir, "aaa.bin").apply { writeText("photo") }
        val gone = File(dir, "bbb.bin").apply { writeText("video") }
        db.archivedMediaFileQueries.insert("aaa", stuck.absolutePath, 5, null, 0, 0)
        db.archivedMediaFileQueries.insert("bbb", gone.absolutePath, 5, null, 0, 0)

        var failing = true
        val store = ArchivedMediaStore(
            db = db,
            mediaDir = { dir },
            clock = { 10 * 3_600_000L },
            deleteFile = { f -> if (failing && f == stuck) false else f.delete() },
        )

        assertFalse(store.clearAll(), "a failed deletion must be reported")
        assertTrue(stuck.exists())
        assertFalse(gone.exists())
        assertEquals(listOf(stuck.absolutePath), db.archivedMediaFileQueries.selectAllPaths().executeAsList())

        // Next launch: the filesystem lets go.
        failing = false
        store.sweepOrphans()

        assertFalse(stuck.exists())
        assertEquals(0, db.archivedMediaFileQueries.selectAllPaths().executeAsList().size)
    }

    @Test
    fun `the sweep removes files the index doesn't know`() = runTest {
        val db = newArchiveDb()
        val leftover = File(dir, "ccc.bin").apply { writeText("x") }
        val store = ArchivedMediaStore(db = db, mediaDir = { dir }, clock = { 0L })

        assertEquals(1, store.sweepOrphans())
        assertFalse(leftover.exists())
    }
}
