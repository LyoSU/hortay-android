package dev.lyo.hortay.data.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import dev.lyo.hortay.HortayApp

/**
 * Receives the [PackageInstaller] session status for [AppUpdater.install]. Declared only in the
 * self-update manifest overlay (`src/selfUpdate/AndroidManifest.xml`), not exported.
 */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_INTENT)
        }
        val app = context.applicationContext as? HortayApp ?: return
        app.graph.appUpdater.onInstallStatus(status, confirm)
    }
}
