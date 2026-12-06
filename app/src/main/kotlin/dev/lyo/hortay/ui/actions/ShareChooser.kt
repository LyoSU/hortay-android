package dev.lyo.hortay.ui.actions

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Parcelable
import android.service.chooser.ChooserAction
import androidx.annotation.RequiresApi
import androidx.core.net.toUri
import dev.lyo.hortay.R

/**
 * The system share sheet for every share in the app. On Android 14+ the sheet carries the
 * app's own actions next to the share targets ([Intent.EXTRA_CHOOSER_CUSTOM_ACTIONS]):
 *  - "Copy link" when the shared thing has a `t.me` link — copies just the link, where the
 *    sheet's own Copy would copy the whole text (excerpt + attribution + link);
 *  - "Open in Telegram" when a Telegram client is installed — targeted at that client's
 *    package, so the link doesn't bounce back to Hortay, which also claims `t.me` links.
 *
 * Each action is a [PendingIntent] the sheet fires when tapped: Copy goes to
 * [ShareActionReceiver] (a manifest receiver, `exported="false"` — a PendingIntent runs
 * with this app's identity, so the system sheet can still deliver it), Open is a plain
 * activity PendingIntent. Below Android 14 this is a plain [Intent.createChooser].
 *
 * Both actions are about a link only, never about the shared file or text: a protected post
 * (no saving / copying) may still share and copy its link, as everywhere else in the app.
 */
object ShareChooser {

    /**
     * Wraps [send] (an `ACTION_SEND` intent) in a chooser with the custom actions [link]
     * allows. [title] is the sheet's optional title. The result carries
     * `FLAG_ACTIVITY_NEW_TASK` (safe from any context) and, when [send] grants read access to
     * a content URI, the same grant, so the picked target can read it.
     */
    fun intent(
        context: Context,
        send: Intent,
        title: CharSequence? = null,
        link: String? = null,
    ): Intent {
        val chooser = Intent.createChooser(send, title).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if ((send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0) {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        val telegramLink = link?.takeIf { it.isTelegramLink() } ?: return chooser
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val actions = buildList<Parcelable> {
                add(copyLinkAction(context, telegramLink))
                openInTelegramAction(context, telegramLink)?.let { add(it) }
            }
            chooser.putExtra(Intent.EXTRA_CHOOSER_CUSTOM_ACTIONS, actions.toTypedArray())
        }
        return chooser
    }

    /** [intent] + `startActivity`. Throws what `startActivity` throws; callers catch. */
    fun start(context: Context, send: Intent, title: CharSequence? = null, link: String? = null) {
        context.startActivity(intent(context, send, title, link))
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun copyLinkAction(context: Context, link: String): ChooserAction {
        val intent = Intent(context, ShareActionReceiver::class.java)
            .setAction(ShareActionReceiver.ACTION_COPY_LINK)
            .putExtra(Intent.EXTRA_TEXT, link)
        val pending = PendingIntent.getBroadcast(
            context,
            REQUEST_COPY_LINK,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return ChooserAction.Builder(
            Icon.createWithResource(context, R.drawable.sym_link),
            context.getString(R.string.link_action_copy),
            pending,
        ).build()
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun openInTelegramAction(context: Context, link: String): ChooserAction? {
        val pm = context.packageManager
        // The <queries> block in the manifest lists these packages, so the lookup sees them.
        val pkg = TELEGRAM_PACKAGES.firstOrNull { pm.getLaunchIntentForPackage(it) != null } ?: return null
        val view = Intent(Intent.ACTION_VIEW, link.toUri())
            .setPackage(pkg)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pending = PendingIntent.getActivity(
            context,
            REQUEST_OPEN_IN_TELEGRAM,
            view,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return ChooserAction.Builder(
            Icon.createWithResource(context, R.drawable.sym_open_in_new),
            context.getString(R.string.post_open_telegram),
            pending,
        ).build()
    }

    private fun String.isTelegramLink(): Boolean {
        val uri = runCatching { toUri() }.getOrNull() ?: return false
        val host = uri.host?.lowercase()?.removePrefix("www.") ?: return false
        return uri.scheme in setOf("https", "http") && host in TELEGRAM_HOSTS
    }

    private const val REQUEST_COPY_LINK = 0x5C1
    private const val REQUEST_OPEN_IN_TELEGRAM = 0x5C2

    private val TELEGRAM_HOSTS = setOf("t.me", "telegram.me", "telegram.dog")

    /** Same list as `openTelegramApp` and the manifest's `<queries>`. */
    private val TELEGRAM_PACKAGES = listOf(
        "org.telegram.messenger",
        "org.telegram.messenger.web",
        "org.telegram.plus",
        "nekox.messenger",
    )
}

/**
 * Target of the share sheet's "Copy link" action ([ShareChooser]). Not exported: only this
 * app's own PendingIntent reaches it. The action exists on Android 14+ only, where the
 * system confirms every clipboard write itself — so no toast here.
 */
class ShareActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_COPY_LINK) return
        val link = intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() } ?: return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("link", link))
    }

    companion object {
        const val ACTION_COPY_LINK = "dev.lyo.hortay.action.SHARE_COPY_LINK"
    }
}
