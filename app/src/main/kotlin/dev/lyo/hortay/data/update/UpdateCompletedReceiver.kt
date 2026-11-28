package dev.lyo.hortay.data.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.lyo.hortay.BuildConfig
import dev.lyo.hortay.HortayApp
import kotlinx.coroutines.launch

/**
 * `MY_PACKAGE_REPLACED`: the new version is in place. When the install was one Hortay started
 * ([UpdateStore.Snapshot.installStartedVersionCode]), posts the "updated — tap to open" notice.
 * Declared only in the self-update manifest overlay.
 */
class UpdateCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context.applicationContext as? HortayApp ?: return
        val graph = app.graph
        val pending = goAsync()
        graph.appScope.launch {
            try {
                val started = graph.updateStore.current().installStartedVersionCode
                if (started != null && started <= BuildConfig.VERSION_CODE) {
                    graph.updateStore.setInstallStarted(null)
                    UpdateNotifier(context).postUpdated(BuildConfig.VERSION_NAME.substringBefore('-'))
                }
            } finally {
                pending.finish()
            }
        }
    }
}
