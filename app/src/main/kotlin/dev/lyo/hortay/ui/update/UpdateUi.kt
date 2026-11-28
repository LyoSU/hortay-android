package dev.lyo.hortay.ui.update

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import dev.lyo.hortay.BuildConfig
import dev.lyo.hortay.data.UserMessageBus
import dev.lyo.hortay.data.update.AppUpdater
import dev.lyo.hortay.data.update.UpdateStore
import dev.lyo.hortay.data.update.WhatsNew

/**
 * What the update surfaces share: the updater, the bundled "What's new", and which of the two
 * sheets is open. One instance per post-auth scaffold, provided by [AppUpdateHost] through
 * [LocalUpdateUi] so Settings and About reach it without threading it through every call site.
 */
@Stable
class UpdateUi(
    val updater: AppUpdater,
    val whatsNew: WhatsNew,
    val store: UpdateStore,
    /** For the "Update downloaded · Install" snackbar when the sheet was closed meanwhile. */
    val messages: UserMessageBus,
) {
    /** The update sheet is up. */
    var sheetOpen by mutableStateOf(false)

    /** The reader asked to check (About): open the sheet if the check finds something. */
    var openSheetWhenFound by mutableStateOf(false)

    /** Non-null while the "What's new" sheet shows these notes. */
    var whatsNewShown by mutableStateOf<WhatsNew.Notes?>(null)

    val distribution: String get() = BuildConfig.DISTRIBUTION
}

/** Null outside the post-auth scaffolds (sign-in screen, previews): the update UI hides itself. */
val LocalUpdateUi = staticCompositionLocalOf<UpdateUi?> { null }
