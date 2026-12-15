package dev.lyo.hortay.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.mutablePreferencesOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * [BookmarkStore]: one set per Telegram account and one for guest mode, nobody's set while no
 * owner is known, and the pre-namespace set moved exactly once to the first owner that reads it.
 */
class BookmarkStoreTest {

    @Test
    fun `owner follows the routing`() {
        assertEquals(BookmarkOwner.Account(7), BookmarkOwner.of(AuthStage.Ready, 7, isGuest = true))
        assertEquals(BookmarkOwner.None, BookmarkOwner.of(AuthStage.Ready, null, isGuest = true))
        assertEquals(BookmarkOwner.Guest, BookmarkOwner.of(AuthStage.Loading, null, isGuest = true))
        assertEquals(BookmarkOwner.None, BookmarkOwner.of(AuthStage.Loading, null, isGuest = false))
        assertEquals(BookmarkOwner.None, BookmarkOwner.of(AuthStage.WaitPhone, 7, isGuest = false))
    }

    @Test
    fun `toggle writes only the owner's set`() {
        val prefs = mutablePreferencesOf()
        BookmarkStore.toggleIn(prefs, BookmarkOwner.Account(1), "10/5")
        BookmarkStore.toggleIn(prefs, BookmarkOwner.Account(2), "10/5")
        BookmarkStore.toggleIn(prefs, BookmarkOwner.Account(2), "10/5")
        BookmarkStore.toggleIn(prefs, BookmarkOwner.None, "10/6")

        assertEquals(setOf("10/5"), prefs[BookmarkStore.keyFor(BookmarkOwner.Account(1))!!])
        assertEquals(emptySet<String>(), prefs[BookmarkStore.keyFor(BookmarkOwner.Account(2))!!])
        assertNull(prefs[BookmarkStore.GUEST_KEY])
    }

    @Test
    fun `the legacy set goes to the first claimer only, merged with what it has`() {
        val prefs = mutablePreferencesOf()
        prefs[BookmarkStore.LEGACY_KEY] = setOf("1/1", "2/2")
        prefs[BookmarkStore.keyFor(BookmarkOwner.Account(5))!!] = setOf("3/3")

        BookmarkStore.claimLegacy(prefs, BookmarkOwner.None)
        assertEquals(setOf("1/1", "2/2"), prefs[BookmarkStore.LEGACY_KEY], "nobody claims it while no owner is known")

        BookmarkStore.claimLegacy(prefs, BookmarkOwner.Account(5))
        BookmarkStore.claimLegacy(prefs, BookmarkOwner.Guest)

        assertEquals(setOf("1/1", "2/2", "3/3"), prefs[BookmarkStore.keyFor(BookmarkOwner.Account(5))!!])
        assertNull(prefs[BookmarkStore.LEGACY_KEY])
        assertNull(prefs[BookmarkStore.GUEST_KEY])
    }

    @Test
    fun `a toggle before any read claims the legacy set first`() {
        val prefs = mutablePreferencesOf()
        prefs[BookmarkStore.LEGACY_KEY] = setOf("1/1")
        BookmarkStore.toggleIn(prefs, BookmarkOwner.Guest, "1/1")

        assertEquals(emptySet<String>(), prefs[BookmarkStore.GUEST_KEY])
        assertNull(prefs[BookmarkStore.LEGACY_KEY])
    }

    @Test
    fun `bookmarks follow the current owner and never show another account's`(@TempDir dir: File) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(scope = scope) { File(dir, "bookmarks.preferences_pb") }
        dataStore.edit { it[BookmarkStore.LEGACY_KEY] = setOf("1/1") }
        val owner = MutableStateFlow<BookmarkOwner>(BookmarkOwner.None)
        val store = BookmarkStore(dataStore, owner)

        assertEquals(emptySet<String>(), store.bookmarks.first(), "no owner: empty, not the legacy set")

        owner.value = BookmarkOwner.Account(1)
        assertEquals(setOf("1/1"), store.bookmarks.first())

        owner.value = BookmarkOwner.Account(2)
        assertEquals(emptySet<String>(), store.bookmarks.first())
        assertEquals(emptySet<String>(), store.guestBookmarks.first())

        owner.value = BookmarkOwner.Account(1)
        assertEquals(setOf("1/1"), store.bookmarks.first(), "signing back in brings the account's set back")
        scope.cancel()
    }

    @Test
    fun `guest state is unknown until guest mode writes its set`(@TempDir dir: File) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(scope = scope) { File(dir, "bookmarks.preferences_pb") }
        val store = BookmarkStore(dataStore, MutableStateFlow(BookmarkOwner.Guest))

        assertEquals(GuestBookmarks(emptySet(), known = false), store.guestBookmarkState.first())

        store.restoreGuestBookmarks(setOf("-7/3"))
        assertEquals(GuestBookmarks(setOf("-7/3"), known = true), store.guestBookmarkState.first())

        // The reader removing the last one leaves a known, empty set: the mirror may un-flag.
        dataStore.edit { BookmarkStore.toggleIn(it, BookmarkOwner.Guest, "-7/3") }
        assertEquals(GuestBookmarks(emptySet(), known = true), store.guestBookmarkState.first())
        scope.cancel()
    }

    @Test
    fun `restoring merges into the guest set after claiming the legacy one`() {
        val prefs = mutablePreferencesOf()
        prefs[BookmarkStore.LEGACY_KEY] = setOf("1/1")
        BookmarkStore.restoreGuestIn(prefs, setOf("2/2"))

        assertEquals(setOf("1/1", "2/2"), prefs[BookmarkStore.GUEST_KEY])
        assertNull(prefs[BookmarkStore.LEGACY_KEY])
    }
}
