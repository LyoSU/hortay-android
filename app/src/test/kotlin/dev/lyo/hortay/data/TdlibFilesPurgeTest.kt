package dev.lyo.hortay.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class TdlibFilesPurgeTest {

    @TempDir
    lateinit var root: File

    private val dir get() = File(root, "tdlib-files")

    /** A fresh instance per call stands in for a process restart. */
    private fun purge() = TdlibFilesPurge { dir }

    private fun download(name: String) = File(dir, "photos/$name").apply {
        parentFile!!.mkdirs()
        writeText("x")
    }

    @Test
    fun `a signed-out account's files are gone and the next account's stay`() {
        download("old.jpg")
        purge().request()
        purge().detach()
        assertFalse(dir.exists())

        // The next account downloads while the old files are still being deleted.
        val new = download("new.jpg")
        purge().deleteDetached()
        assertEquals(listOf("tdlib-files"), root.list()!!.toList())

        // Later starts of that account touch nothing.
        purge().detach()
        purge().deleteDetached()
        assertTrue(new.exists())
    }

    @Test
    fun `without a logout nothing is deleted`() {
        val file = download("a.jpg")
        purge().detach()
        purge().deleteDetached()
        assertTrue(file.exists())
    }

    @Test
    fun `leftovers of an interrupted deletion don't block the next logout`() {
        download("first.jpg")
        purge().request()
        purge().detach()
        download("second.jpg")
        purge().request()
        purge().detach()
        assertFalse(dir.exists())
        purge().deleteDetached()
        assertTrue(root.list()!!.isEmpty())
    }

    @Test
    fun `a logout with no files directory leaves none behind`() {
        purge().request()
        assertFalse(dir.exists())
    }
}
