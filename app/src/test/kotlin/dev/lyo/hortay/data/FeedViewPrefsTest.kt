package dev.lyo.hortay.data

import kotlinx.collections.immutable.persistentMapOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Covers the stored-value mapping, density walk and per-scope resolution behind Settings → Feed view. */
class FeedViewPrefsTest {

    @Test
    fun `feed view round-trips and falls back to Cards`() {
        FeedView.entries.forEach { assertEquals(it, FeedView.fromStored(it.name)) }
        assertEquals(FeedView.Cards, FeedView.fromStored(null))
        assertEquals(FeedView.Cards, FeedView.fromStored("Magazine"))
        assertEquals(FeedView.Cards, FeedView.fromStored("list"), "stored names are case-sensitive")
    }

    @Test
    fun `pinch walks BigPhotos to Cards to List and stops at the ends`() {
        assertEquals(FeedView.Cards, FeedView.BigPhotos.denser())
        assertEquals(FeedView.List, FeedView.Cards.denser())
        assertNull(FeedView.List.denser())
        assertEquals(FeedView.Cards, FeedView.List.sparser())
        assertEquals(FeedView.BigPhotos, FeedView.Cards.sparser())
        assertNull(FeedView.BigPhotos.sparser())
    }

    @Test
    fun `overrides round-trip through the stored string`() {
        val overrides = persistentMapOf(
            FeedViewScope.ALL to FeedView.List,
            FeedViewScope.ALL_WITH_ARCHIVE to FeedView.BigPhotos,
            FeedViewScope.folder(7) to FeedView.Cards,
            FeedViewScope.CHANNEL to FeedView.List,
        )
        assertEquals(overrides, FeedViewOverrides.parse(FeedViewOverrides.serialize(overrides)))
    }

    @Test
    fun `parse skips malformed entries and unknown views`() {
        val parsed = FeedViewOverrides.parse("all=List;;=Cards;archive;folder:3=Magazine;channel=BigPhotos;x=")
        assertEquals(persistentMapOf("all" to FeedView.List, "channel" to FeedView.BigPhotos), parsed)
    }

    @Test
    fun `parse of nothing is empty`() {
        assertTrue(FeedViewOverrides.parse(null).isEmpty())
        assertTrue(FeedViewOverrides.parse("").isEmpty())
    }

    @Test
    fun `serialize drops scopes that would break the format`() {
        val stored = FeedViewOverrides.serialize(
            mapOf("all" to FeedView.List, "a;b" to FeedView.Cards, "c=d" to FeedView.Cards, " " to FeedView.Cards),
        )
        assertEquals("all=List", stored)
    }

    @Test
    fun `resolve uses the scope override only while per-tab views are on`() {
        val overrides = mapOf("all" to FeedView.List)
        assertEquals(FeedView.List, FeedViewOverrides.resolve(FeedView.Cards, perTab = true, overrides, "all"))
        assertEquals(FeedView.Cards, FeedViewOverrides.resolve(FeedView.Cards, perTab = true, overrides, "archive"))
        assertEquals(FeedView.BigPhotos, FeedViewOverrides.resolve(FeedView.BigPhotos, perTab = false, overrides, "all"))
    }

    @Test
    fun `default prefs keep the shipped feed`() {
        val prefs = FeedViewPrefs()
        assertEquals(FeedView.Cards, prefs.viewFor(FeedViewScope.ALL))
        assertEquals(FeedView.Cards, prefs.viewFor(FeedViewScope.CHANNEL))
        assertTrue(prefs.perTab)
        assertTrue(prefs.pinch)
    }
}
