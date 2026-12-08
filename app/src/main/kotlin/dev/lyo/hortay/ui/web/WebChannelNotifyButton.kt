package dev.lyo.hortay.ui.web

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.IconToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.lyo.hortay.AppGraph
import dev.lyo.hortay.R
import dev.lyo.hortay.data.UserMessageBus
import dev.lyo.hortay.ui.icons.Symbol
import kotlinx.coroutines.launch

/**
 * The bell in a guest channel's header: new-post notifications for this channel, off by
 * default (see [dev.lyo.hortay.data.web.WebNotifyCoordinator]). Turning it on asks for
 * POST_NOTIFICATIONS on Android 13+ when not yet granted; denied — or notifications
 * blocked for the app on any version — the bell stays off and a snackbar offers the app's
 * notification settings.
 */
@Composable
internal fun WebChannelNotifyButton(
    username: String,
    notifyOn: Boolean,
    graph: AppGraph,
) {
    val setNotify = rememberWebNotifyToggle(username, graph)
    IconToggleButton(checked = notifyOn, onCheckedChange = setNotify) {
        Symbol(
            name = "notifications_active",
            filled = notifyOn,
            contentDescription = stringResource(
                if (notifyOn) R.string.web_notify_turn_off else R.string.web_notify_turn_on,
            ),
        )
    }
}

/**
 * The bell's toggle, shared by the header button and the guest channel's info sheet: `false`
 * turns the channel's notifications off; `true` turns them on, asking for POST_NOTIFICATIONS
 * first where needed and offering the app's notification settings when they are blocked.
 */
@Composable
internal fun rememberWebNotifyToggle(username: String, graph: AppGraph): (Boolean) -> Unit {
    val toggle = rememberWebNotifyToggles(graph)
    return remember(username, toggle) { { on -> toggle(username, on) } }
}

/**
 * [rememberWebNotifyToggle] for a list of channels (the guest Channels tab's row bells): one
 * permission launcher for the whole list, the channel waiting on the permission answer kept
 * in saved state so a recreated activity still turns the right bell on.
 */
@Composable
internal fun rememberWebNotifyToggles(graph: AppGraph): (username: String, on: Boolean) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val enabledText = stringResource(R.string.web_notify_enabled)
    val blockedText = stringResource(R.string.web_notify_permission_denied)
    val settingsLabel = stringResource(R.string.web_notify_open_settings)
    var pendingUsername by rememberSaveable { mutableStateOf<String?>(null) }
    val turnOn = rememberUpdatedState { username: String ->
        scope.launch { graph.webNotifyCoordinator.setNotify(username, on = true) }
        graph.userMessages.post(text = enabledText, severity = UserMessageBus.Severity.Info)
    }
    val explainBlocked = remember(context, blockedText, settingsLabel) {
        {
            graph.userMessages.post(
                text = blockedText,
                severity = UserMessageBus.Severity.Info,
                action = UserMessageBus.Action.Run(settingsLabel) { openAppNotificationSettings(context) },
            )
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val username = pendingUsername
        pendingUsername = null
        when {
            username == null -> Unit
            granted && NotificationManagerCompat.from(context).areNotificationsEnabled() -> turnOn.value(username)
            else -> explainBlocked()
        }
    }
    return remember(context, scope, explainBlocked, permissionLauncher) {
        { username, on ->
            when {
                !on -> scope.launch { graph.webNotifyCoordinator.setNotify(username, on = false) }
                needsPermissionRequest(context) -> {
                    pendingUsername = username
                    permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                !NotificationManagerCompat.from(context).areNotificationsEnabled() -> explainBlocked()
                else -> turnOn.value(username)
            }
        }
    }
}

private fun needsPermissionRequest(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
        PackageManager.PERMISSION_GRANTED

private fun openAppNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
        .recoverCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
}
