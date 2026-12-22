package dev.lyo.hortay.data.about

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OpenSourceLicensesTest {
    private val dir = File("src/main/assets/${OpenSourceLicenses.ASSET_DIR}")

    @Test
    fun `every component has its licence text and no text is orphaned`() {
        val shipped = dir.listFiles().orEmpty().map { it.name }.toSet()
        assertEquals(OpenSourceLicenses.ALL.map { it.asset }.toSet(), shipped)
        assertTrue(dir.listFiles().orEmpty().all { it.length() > 500 })
    }

    @Test
    fun `component names are unique`() {
        val names = OpenSourceLicenses.ALL.map { it.name }
        assertEquals(names.size, names.toSet().size)
    }
}
