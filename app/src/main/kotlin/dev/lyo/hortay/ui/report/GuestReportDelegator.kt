// CSAE-COMPLIANCE: Google Play Child Safety Standards
// Policy: https://support.google.com/googleplay/android-developer/answer/14747720
// Hortay published standards: BuildConfig.CHILD_SAFETY_POLICY_URL
// Architecture: delegation to Telegram moderation via TDLib reportChat dynamic flow

package dev.lyo.hortay.ui.report

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import dev.lyo.hortay.data.report.ReportLogEntry
import dev.lyo.hortay.data.report.ReportLogStore
import dev.lyo.hortay.ui.main.openInBrowser
import dev.lyo.hortay.ui.main.openInTelegramClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Handles reporting from guest (anonymous) mode where no TDLib session is present.
 *
 * Delegation try-chain:
 *  1. tg:// deep link → an installed Telegram app, by package (Hortay handles tg:// too).
 *  2. The browser → t.me/<user>/<post>.
 *  3. mailto: intent → abuse@telegram.org as last resort.
 *
 * Each step logs to [ReportLogStore] with the appropriate deliveryMethod /
 * deliveryStatus so compliance audits can verify every report was attempted.
 *
 * [report] is intentionally NOT a suspend fun — it is called from a Composable
 * click handler via a plain coroutineScope.launch. All I/O (log writes) is
 * dispatched to [Dispatchers.IO] inside [ReportLogStore.log].
 */
class GuestReportDelegator(
    private val context: Context,
    private val log: ReportLogStore,
    private val logScope: CoroutineScope,
) {
    enum class Outcome {
        OpenedTelegram,
        OpenedWeb,
        OpenedEmail,
        AllFailed,
    }

    /**
     * Try to hand the report off to Telegram or a fallback surface.
     * Returns the [Outcome] so callers can decide whether to show
     * [ReportInstructionDialog].
     */
    fun report(channelUsername: String?, postId: Long?): Outcome {
        if (channelUsername.isNullOrBlank()) {
            logOutcome(channelUsername, postId, "delegated", "no_handle")
            return Outcome.AllFailed
        }
        // 1. An installed Telegram app.
        if (openInTelegramClient(context, deepLink(channelUsername, postId))) {
            logOutcome(channelUsername, postId, "deep_link", "delegated")
            return Outcome.OpenedTelegram
        }
        return openWebFallback(channelUsername, postId)
    }

    // -------------------------------------------------------------------------

    private fun openWebFallback(channelUsername: String, postId: Long?): Outcome {
        // 2. The browser, at t.me/<user> or t.me/<user>/<post>.
        val encodedUser = Uri.encode(channelUsername)
        val webUri = if (postId != null && postId != 0L) {
            Uri.parse("https://t.me/$encodedUser/$postId")
        } else {
            Uri.parse("https://t.me/$encodedUser")
        }
        if (!openInBrowser(context, webUri)) return openEmailFallback(channelUsername, postId)
        logOutcome(channelUsername, postId, "web", "delegated")
        return Outcome.OpenedWeb
    }

    private fun openEmailFallback(channelUsername: String, postId: Long?): Outcome {
        // 3. Email intent to abuse@telegram.org.
        val subject = "Report: Telegram channel @$channelUsername"
        val body = buildString {
            append("I would like to report the following Telegram channel for potential violations:\n\n")
            append("Channel: @$channelUsername\n")
            if (postId != null && postId != 0L) append("Post ID: $postId\n")
            append("\nPlease review this channel for content that may violate Telegram's Terms of Service and child safety standards.\n")
        }
        return try {
            val intent = Intent(Intent.ACTION_SENDTO).apply {
                data = Uri.parse("mailto:")
                putExtra(Intent.EXTRA_EMAIL, arrayOf("abuse@telegram.org"))
                putExtra(Intent.EXTRA_SUBJECT, subject)
                putExtra(Intent.EXTRA_TEXT, body)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            logOutcome(channelUsername, postId, "email", "delegated")
            Outcome.OpenedEmail
        } catch (_: ActivityNotFoundException) {
            logOutcome(channelUsername, postId, "email", "failed")
            Outcome.AllFailed
        }
    }

    private fun deepLink(username: String, postId: Long?): Uri {
        val encoded = Uri.encode(username)
        return if (postId != null && postId != 0L) {
            Uri.parse("tg://resolve?domain=$encoded&post=$postId")
        } else {
            Uri.parse("tg://resolve?domain=$encoded")
        }
    }

    private fun logOutcome(
        channelUsername: String?,
        postId: Long?,
        method: String,
        status: String,
    ) {
        logScope.launch(Dispatchers.IO) {
            runCatching {
                log.log(
                    ReportLogEntry(
                        timestamp = System.currentTimeMillis(),
                        mode = "guest",
                        channelUsername = channelUsername,
                        chatId = null,
                        messageId = postId,
                        deliveryMethod = method,
                        deliveryStatus = status,
                    ),
                )
            }
        }
    }
}
