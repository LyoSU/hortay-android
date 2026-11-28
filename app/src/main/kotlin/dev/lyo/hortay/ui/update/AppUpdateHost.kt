package dev.lyo.hortay.ui.update

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.BuildConfig
import dev.lyo.hortay.R
import dev.lyo.hortay.data.UserMessageBus
import dev.lyo.hortay.data.update.UpdatePolicy
import dev.lyo.hortay.data.update.UpdateState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Drives the update surfaces from inside the post-auth scaffold:
 *
 *  - on every resume, a quiet check when one is due ([UpdatePolicy.AUTO_CHECK_INTERVAL_MS]) and
 *    [dev.lyo.hortay.data.update.AppUpdater.onAppResumed] (finish an install after the
 *    "Install unknown apps" grant, or bring the button back after a dropped confirmation);
 *  - "What's new", once after an update (decided first, so the two sheets never race), and on
 *    demand through [UpdateUi.whatsNewShown];
 *  - the offer itself is a quiet snackbar, never a sheet the reader has to dismiss: only right
 *    after the app starts (never over a post the reader came back to), once per version and
 *    once more a week later ([UpdatePolicy.shouldAutoPrompt]). On Wi-Fi it waits for the
 *    background download, so the offer is "downloaded · Install"; on mobile data it is "new
 *    version · What's new". The Settings banner and About keep the offer meanwhile. The sheet
 *    opens only when the reader asks: the snackbar action, the banner, About;
 *  - a snackbar with Install when a download the reader started ends while the sheet is closed.
 *
 * [ready] holds "What's new" and the offer back until the scaffold has nothing else to ask (the
 * first-run feed-order question), so two sheets never stack.
 */
@Composable
internal fun AppUpdateHost(ui: UpdateUi, ready: Boolean) {
    val updater = ui.updater
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) { updater.onUiShown() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        updater.checkIfDue()
        updater.onAppResumed()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { updater.onAppPaused() }

    // What's new: decided once per composition of the scaffold, i.e. once per app start.
    val config = LocalConfiguration.current
    var whatsNewDecided by remember { mutableStateOf(false) }
    LaunchedEffect(ready) {
        if (!ready) return@LaunchedEffect
        val locales = (0 until config.locales.size()).map { config.locales[it] } + Locale.getDefault()
        val notes = ui.whatsNew.load(locales)
        if (notes != null && ui.whatsNew.shouldAutoShow(notes, debug = BuildConfig.DEBUG)) ui.whatsNewShown = notes
        whatsNewDecided = true
    }

    val state by updater.state.collectAsStateWithLifecycle()
    val snapshot by ui.store.snapshot.collectAsStateWithLifecycle(initialValue = null)
    val release = state.release

    // The automatic offer belongs to the app's start: the window closes once it was decided or
    // a short while after the scaffold is up (time for the start-up check, or a Wi-Fi download
    // of a few MB, to finish). It waits a moment first, so it never lands on the first frame.
    var promptWindowOpen by remember { mutableStateOf(true) }
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(ready) {
        if (!ready) return@LaunchedEffect
        delay(OFFER_SETTLE_MS)
        settled = true
        delay(PROMPT_WINDOW_MS - OFFER_SETTLE_MS)
        promptWindowOpen = false
    }
    val offerable = state is UpdateState.Available || state is UpdateState.Ready
    val readyOffer = stringResource(R.string.update_snackbar_offer_ready, release?.versionName.orEmpty())
    val availableOffer = stringResource(R.string.update_snackbar_offer_available, release?.versionName.orEmpty())
    val whatsNewLabel = stringResource(R.string.update_whats_new)
    val installLabel = stringResource(R.string.update_snackbar_install)
    LaunchedEffect(promptWindowOpen, settled, whatsNewDecided, ui.whatsNewShown, release?.versionCode, offerable, snapshot) {
        val snap = snapshot ?: return@LaunchedEffect
        if (!promptWindowOpen || !settled || !ready || !whatsNewDecided) return@LaunchedEffect
        if (ui.whatsNewShown != null || ui.sheetOpen) return@LaunchedEffect
        if (release == null || !offerable) return@LaunchedEffect
        promptWindowOpen = false
        val due = UpdatePolicy.shouldAutoPrompt(
            remoteVersionCode = release.versionCode,
            installedVersionCode = BuildConfig.VERSION_CODE,
            skipped = snap.skippedVersionCode,
            prompted = snap.promptedVersionCode,
            promptedAtMs = snap.promptedAtMs,
            nowMs = System.currentTimeMillis(),
        )
        if (!due) return@LaunchedEffect
        updater.markPrompted(release)
        if (state is UpdateState.Ready) {
            ui.messages.post(
                text = readyOffer,
                severity = UserMessageBus.Severity.Info,
                action = UserMessageBus.Action.Run(installLabel) {
                    ui.sheetOpen = true
                    updater.install()
                },
            )
        } else {
            ui.messages.post(
                text = availableOffer,
                severity = UserMessageBus.Severity.Info,
                action = UserMessageBus.Action.Run(whatsNewLabel) { ui.sheetOpen = true },
            )
        }
    }

    // A check the reader asked for (About) opens the sheet when it finds an update.
    LaunchedEffect(ui.openSheetWhenFound, state) {
        if (!ui.openSheetWhenFound) return@LaunchedEffect
        when (state) {
            is UpdateState.Available, is UpdateState.Ready, is UpdateState.Downloading -> {
                ui.openSheetWhenFound = false
                ui.sheetOpen = true
            }
            is UpdateState.UpToDate, is UpdateState.Failed -> ui.openSheetWhenFound = false
            else -> Unit
        }
    }

    // "Update downloaded · Install" when the reader's own download ends with the sheet closed.
    val readyText = stringResource(R.string.update_snackbar_ready)
    var foregroundDownload by remember { mutableStateOf(false) }
    LaunchedEffect(state) {
        when (val s = state) {
            is UpdateState.Downloading -> foregroundDownload = !s.background
            is UpdateState.Ready -> {
                if (foregroundDownload && !ui.sheetOpen) {
                    ui.messages.post(
                        text = readyText,
                        severity = UserMessageBus.Severity.Info,
                        action = UserMessageBus.Action.Run(installLabel) {
                            ui.sheetOpen = true
                            updater.install()
                        },
                    )
                }
                foregroundDownload = false
            }
            else -> foregroundDownload = false
        }
    }

    ui.whatsNewShown?.let { notes ->
        WhatsNewSheet(notes = notes, onDismiss = {
            ui.whatsNewShown = null
            scope.launch { ui.whatsNew.markSeen(notes) }
        })
    }
    LaunchedEffect(release == null) {
        if (release == null) ui.sheetOpen = false
    }
    if (ui.sheetOpen && ui.whatsNewShown == null && release != null) {
        UpdateSheet(ui = ui, state = state, release = release, onDismiss = { ui.sheetOpen = false })
    }
}

private const val PROMPT_WINDOW_MS = 30_000L
private const val OFFER_SETTLE_MS = 2_500L
