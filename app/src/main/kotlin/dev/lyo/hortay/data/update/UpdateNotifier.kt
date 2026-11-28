package dev.lyo.hortay.data.update

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dev.lyo.hortay.MainActivity
import dev.lyo.hortay.R

/**
 * The one notification the updater posts: "Hortay updated to X — tap to open", right after an
 * install Hortay started. Android closes the app to swap it, so without this the reader is left
 * on the home screen wondering whether it worked. Quiet (low importance, no sound), and only
 * when notifications are already allowed — the updater never asks for the permission.
 */
internal class UpdateNotifier(context: Context) {

    private val context = context.applicationContext
    private val manager = NotificationManagerCompat.from(this.context)

    fun postUpdated(versionName: String) {
        if (!manager.areNotificationsEnabled()) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.update_notify_channel),
            NotificationManager.IMPORTANCE_LOW,
        )
        manager.createNotificationChannel(channel)
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_notify)
            .setContentTitle(context.getString(R.string.update_notify_done_title, versionName))
            .setContentText(context.getString(R.string.update_notify_done_body))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setSilent(true)
            .setTimeoutAfter(TIMEOUT_MS)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
    }

    fun cancelUpdated() {
        manager.cancel(NOTIFICATION_ID)
    }

    private companion object {
        const val CHANNEL_ID = "app_updates"
        const val NOTIFICATION_ID = 0x4f5244
        const val TIMEOUT_MS = 60L * 60 * 1000
    }
}
