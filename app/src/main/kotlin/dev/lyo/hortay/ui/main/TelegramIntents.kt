package dev.lyo.hortay.ui.main

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri

/**
 * Telegram apps the "open in Telegram" actions look for, in order of preference. The one list
 * for the whole app; the manifest's `<queries>` must name the same packages, or Android 11+
 * hides them from the lookup.
 */
internal val TELEGRAM_PACKAGES = listOf(
    "org.telegram.messenger",
    "org.telegram.messenger.web",
    "org.telegram.plus",
    "nekox.messenger",
    "org.thunderdog.challegram",
)

/** Launch an installed Telegram app, or open telegram's site in the browser when there is none. */
internal fun openTelegramApp(context: Context) {
    val pm = context.packageManager
    for (pkg in TELEGRAM_PACKAGES) {
        val intent = pm.getLaunchIntentForPackage(pkg) ?: continue
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(intent) }.isSuccess) return
    }
    openInBrowser(context, "https://t.me/".toUri())
}

/**
 * Open [uri] (`tg://` or `https://t.me/`) in an installed Telegram app. The intent names the
 * package: Hortay handles both kinds of link itself, so an open one could come straight back
 * here. False when no Telegram app took it.
 */
internal fun openInTelegramClient(context: Context, uri: Uri): Boolean = TELEGRAM_PACKAGES.any { pkg ->
    val intent = Intent(Intent.ACTION_VIEW, uri)
        .setPackage(pkg)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }.isSuccess
}

/**
 * Open [uri] in the default browser and never in an app that claims the link, Hortay included.
 * False when there is no browser.
 */
internal fun openInBrowser(context: Context, uri: Uri): Boolean {
    val intent = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER)
        .setData(uri)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching { context.startActivity(intent) }.isSuccess
}

internal fun openExternalUrl(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, url.toUri())
        .apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    runCatching { context.startActivity(intent) }
}
