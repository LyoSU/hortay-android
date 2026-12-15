package dev.lyo.hortay.data

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Whose bookmarks are current: the signed-in Telegram account, guest mode, or nobody yet.
 *
 * [None] covers every moment no owner is known — the auth screen, `AuthStage.Loading`
 * (cold start, logout), and the gap between `AuthStage.Ready` and `GetMe` answering. It reads
 * as an empty set, never as somebody else's.
 */
sealed interface BookmarkOwner {
    data object None : BookmarkOwner
    data object Guest : BookmarkOwner
    data class Account(val userId: Long) : BookmarkOwner

    companion object {
        /**
         * Mirrors `MainActivity`'s routing: `Ready` → the signed-in account (once [me] is
         * known), else guest mode when its flag is on, else nobody.
         */
        fun of(auth: AuthStage, me: Long?, isGuest: Boolean): BookmarkOwner = when {
            auth == AuthStage.Ready -> if (me != null) Account(me) else None
            isGuest -> Guest
            else -> None
        }

        fun flow(auth: Flow<AuthStage>, me: Flow<Long?>, isGuest: Flow<Boolean>): Flow<BookmarkOwner> =
            combine(auth, me, isGuest, ::of).distinctUntilChanged()
    }
}

/**
 * Persistent set of bookmarked posts, keyed by `chatId/messageId`, one set per owner
 * ([BookmarkOwner]): each signed-in Telegram account and guest mode keep their own.
 *
 * **Why namespaced.** It used to be one set for the whole install. A public post is the same
 * `chatId/messageId` for every account, so account A's bookmarks showed as saved to account B
 * once that post reached B's feed, and B un-saving it removed A's bookmark. Signed-in sets are
 * keyed by the Telegram user id, so signing back in to A brings A's bookmarks back; they are
 * not wiped on logout (bookmarks were always durable across sign-outs — ARCHITECTURE.md →
 * "Durable Saved"), only no longer visible to anyone else.
 *
 * **Migration.** The pre-namespace set (key `bookmarks`) goes, whole and exactly once, to the
 * first owner that reads or toggles after the upgrade — in practice the account (or guest
 * mode) the reader was using. The move and the legacy key's removal happen in one DataStore
 * edit, so two concurrent readers can't both claim it. [BookmarkOwner.None] never claims it.
 *
 * [bookmarks] and [toggle] keep their old shape and act on the CURRENT owner, so callers did
 * not change. [guestBookmarks] always reads guest mode's set — for the web.db mirror, which
 * must not follow a mode switch (an account's set written there would clear the guest flags
 * that keep saved guest posts out of vacuum).
 *
 * Backed by a Preferences DataStore — async I/O, survives process death, no main-thread
 * blocking. The sets are [Flow]s so bookmarks toggle live across the UI without an event bus.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BookmarkStore internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val owner: Flow<BookmarkOwner>,
) {

    constructor(context: Context, owner: Flow<BookmarkOwner>) :
        this(context.applicationContext.bookmarkDataStore, owner)

    /** The current owner's bookmarks; empty while there is none. */
    val bookmarks: Flow<Set<String>> = owner.distinctUntilChanged().flatMapLatest { o ->
        val key = keyFor(o) ?: return@flatMapLatest flowOf(emptySet())
        setFor(o, key)
    }

    /** Guest mode's bookmarks, whatever the current mode. */
    val guestBookmarks: Flow<Set<String>> = setFor(BookmarkOwner.Guest, GUEST_KEY)

    /**
     * Guest mode's set for the web.db mirror, with whether it is [GuestBookmarks.known]: the
     * guest key exists in the file. An empty set is then the reader's own doing; a missing key
     * means guest mode never wrote one here — a fresh install, the pre-namespace set claimed by
     * an account, or a corrupt file replaced by an empty one (the handler below). In that state
     * the mirror must not un-flag web.db's saved posts: vacuum and "Clear cache" would then
     * delete the only copy left. It restores the set from those flags instead
     * ([restoreGuestBookmarks]).
     */
    val guestBookmarkState: Flow<GuestBookmarks> = flow {
        claimLegacyIfAny(BookmarkOwner.Guest)
        emitAll(
            dataStore.data
                .map { prefs -> prefs[GUEST_KEY].let { GuestBookmarks(it ?: emptySet(), known = it != null) } }
                .distinctUntilChanged(),
        )
    }

    /** Adds [keys] to guest mode's set, writing the key if it was missing; see [guestBookmarkState]. */
    suspend fun restoreGuestBookmarks(keys: Set<String>) {
        if (keys.isEmpty()) return
        dataStore.edit { prefs -> restoreGuestIn(prefs, keys) }
    }

    private fun setFor(o: BookmarkOwner, key: Preferences.Key<Set<String>>): Flow<Set<String>> = flow {
        claimLegacyIfAny(o)
        emitAll(dataStore.data.map { prefs -> prefs[key] ?: emptySet() }.distinctUntilChanged())
    }

    /** Toggles [post] in the current owner's set; ignored while there is no owner. */
    suspend fun toggle(post: TimelinePost) {
        val o = owner.first()
        if (keyFor(o) == null) {
            Log.w(TAG, "bookmark toggle with no signed-in account or guest mode; ignored")
            return
        }
        val key = post.bookmarkKey()
        dataStore.edit { prefs -> toggleIn(prefs, o, key) }
    }

    private suspend fun claimLegacyIfAny(o: BookmarkOwner) {
        if (keyFor(o) == null) return
        // Read first: after the one-time move this is a plain read, no write per collector.
        if (dataStore.data.first()[LEGACY_KEY] == null) return
        dataStore.edit { prefs -> claimLegacy(prefs, o) }
    }

    internal companion object {
        private const val TAG = "BookmarkStore"

        /** The single pre-namespace set; see the class KDoc → Migration. */
        val LEGACY_KEY = stringSetPreferencesKey("bookmarks")
        val GUEST_KEY = stringSetPreferencesKey("bookmarks_guest")

        fun keyFor(o: BookmarkOwner): Preferences.Key<Set<String>>? = when (o) {
            BookmarkOwner.None -> null
            BookmarkOwner.Guest -> GUEST_KEY
            is BookmarkOwner.Account -> stringSetPreferencesKey("bookmarks_user_${o.userId}")
        }

        /**
         * Moves the legacy set into [o]'s set (merged with whatever [o] already has) and drops
         * the legacy key. A no-op once the key is gone, so the move happens exactly once.
         */
        fun claimLegacy(prefs: MutablePreferences, o: BookmarkOwner) {
            val key = keyFor(o) ?: return
            val legacy = prefs[LEGACY_KEY] ?: return
            prefs[key] = (prefs[key] ?: emptySet()) + legacy
            prefs.remove(LEGACY_KEY)
        }

        /** Merges [keys] into guest mode's set (after [claimLegacy], like [toggleIn]). */
        fun restoreGuestIn(prefs: MutablePreferences, keys: Set<String>) {
            claimLegacy(prefs, BookmarkOwner.Guest)
            prefs[GUEST_KEY] = (prefs[GUEST_KEY] ?: emptySet()) + keys
        }

        /** [claimLegacy] first, so a toggle before any read can't strand the legacy set. */
        fun toggleIn(prefs: MutablePreferences, o: BookmarkOwner, postKey: String) {
            val key = keyFor(o) ?: return
            claimLegacy(prefs, o)
            val current = prefs[key] ?: emptySet()
            prefs[key] = if (postKey in current) current - postKey else current + postKey
        }
    }
}

/** Guest mode's bookmark set; [known] = the set was ever written (see [BookmarkStore.guestBookmarkState]). */
data class GuestBookmarks(val keys: Set<String>, val known: Boolean)

// A corrupt file is replaced by an empty one: every owner's set is lost, and guest mode's is
// rebuilt from web.db's saved flags (see [BookmarkStore.guestBookmarkState]).
private val Context.bookmarkDataStore by preferencesDataStore(
    name = "bookmarks",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

fun TimelinePost.bookmarkKey(): String = "$chatId/$id"
