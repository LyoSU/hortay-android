package dev.lyo.hortay.ui.main

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import dev.lyo.hortay.AppGraph
import dev.lyo.hortay.data.UserMessageBus
import dev.lyo.hortay.ui.components.HortaySnackbarTone
import dev.lyo.hortay.ui.components.HortaySnackbarVisuals
import kotlinx.coroutines.launch

/**
 * CompositionLocal handle for leaf Composables that need to post a transient
 * snackbar (e.g. tap on a paid-reaction chip → "Paid reactions only from Telegram").
 * Provided by [MainScaffold] / [dev.lyo.hortay.ui.web.WebModeScaffold] at the root —
 * leaves never have to plumb [UserMessageBus] through their parameter lists.
 *
 * Default is `null` (no bus), so a composable that uses it must null-check; this
 * keeps previews and tests light without forcing a fake bus into every preview.
 */
val LocalUserMessageBus = compositionLocalOf<UserMessageBus?> { null }

/**
 * Subscribes to [AppGraph.userMessages] and surfaces each message on [hostState],
 * dispatching the optional [UserMessageBus.Action] when the user taps the action
 * button. Action targets resolve through [openTelegramApp] / [openExternalUrl]
 * (see [TelegramIntents]) and [AppGraph.guestMode] for SignIn.
 *
 * Single relay shared by [MainScaffold] (TDLib mode) and [dev.lyo.hortay.ui.web.WebModeScaffold]
 * (guest mode). Each message goes out as [HortaySnackbarVisuals] so the host knows its tone
 * (leading icon) and whether it is an undo. Durations: an [UserMessageBus.Action.Undo] gets the
 * host's own [UserMessageBus.UNDO_WINDOW_MS] countdown (shown as a ring), other action-bearing
 * messages [SnackbarDuration.Long] so users have time to decide, plain status pings Short.
 */
@Composable
fun UserMessageSnackbarRelay(
    graph: AppGraph,
    hostState: SnackbarHostState,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        graph.userMessages.messages.collect { msg ->
            val action = msg.action
            val result = hostState.showSnackbar(
                HortaySnackbarVisuals(
                    message = msg.text,
                    actionLabel = action?.label,
                    tone = when (msg.severity) {
                        UserMessageBus.Severity.Info -> HortaySnackbarTone.Info
                        UserMessageBus.Severity.Warning -> HortaySnackbarTone.Warning
                        UserMessageBus.Severity.Error -> HortaySnackbarTone.Error
                    },
                    undoWindowMs = if (action is UserMessageBus.Action.Undo) UserMessageBus.UNDO_WINDOW_MS else null,
                    duration = if (action != null) SnackbarDuration.Long else SnackbarDuration.Short,
                ),
            )
            if (result == SnackbarResult.ActionPerformed && action != null) {
                when (action) {
                    is UserMessageBus.Action.OpenTelegram -> openTelegramApp(context)
                    is UserMessageBus.Action.OpenUrl -> openExternalUrl(context, action.url)
                    is UserMessageBus.Action.SignIn -> scope.launch {
                        graph.guestMode.setGuest(false)
                    }
                    is UserMessageBus.Action.Run -> action.onClick()
                    is UserMessageBus.Action.Undo -> action.onUndo()
                }
            }
        }
    }
}
