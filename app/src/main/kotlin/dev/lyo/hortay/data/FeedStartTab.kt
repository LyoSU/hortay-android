package dev.lyo.hortay.data

import androidx.compose.runtime.Immutable

/**
 * The feed tab a fresh launch opens on ([SettingsStore.feedStartTab], issue #54). Stored under
 * the same scope strings as the per-tab feed views ([FeedViewScope]). "For you" is not offered:
 * it depends on the server and the account, and opening it sends a request.
 */
@Immutable
sealed interface FeedStartTab {
    data object All : FeedStartTab
    data object Archive : FeedStartTab

    /** A Telegram folder. Its id belongs to the account: forgotten on logout. */
    data class Folder(val id: Int) : FeedStartTab

    fun serialize(): String = when (this) {
        All -> FeedViewScope.ALL
        Archive -> FeedViewScope.ARCHIVE
        is Folder -> FeedViewScope.folder(id)
    }

    companion object {
        private const val FOLDER_PREFIX = "folder:"

        /** Anything unknown or malformed reads as [All]. */
        fun parse(stored: String?): FeedStartTab = when {
            stored == FeedViewScope.ARCHIVE -> Archive
            stored != null && stored.startsWith(FOLDER_PREFIX) ->
                stored.removePrefix(FOLDER_PREFIX).toIntOrNull()?.let(::Folder) ?: All
            else -> All
        }
    }
}
