package dev.lyo.hortay.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until

/*
 * Critical user journeys that need no Telegram account, shared by BaselineProfileGenerator
 * and the benchmarks: guest mode reads public channels through t.me, so a profiling device
 * with no credentials still reaches the feed, a channel, a post's comments and the media
 * viewer.
 *
 * Every step is best-effort. A profiling device may have no network, a step's screen may
 * not appear (the app state persists across iterations: the second run starts in guest
 * mode with the channels already added), or a label may differ — each helper waits with a
 * timeout and returns `false` instead of failing, and callers skip the rest of the journey.
 * The profile then covers what was reached; a run that fails outright would cover nothing.
 *
 * Selectors are the app's English UI texts and content descriptions (forceEnglishUi pins
 * the app's locale to English on API 33+). They break when a label is reworded; the
 * app exposes no test tags yet.
 */
/** The `benchmark` build type of :app keeps the release application id (no suffix). */
internal const val TARGET_PACKAGE = "dev.lyo.hortay"

// English labels, mirroring app/src/main/res/values/strings.xml.
private const val READ_WITHOUT_ACCOUNT = "Read without an account" // auth_continue_without_login
private const val ADD_CHANNEL = "Add channel" // web_add_channel
private const val FIND = "Find" // web_add_lookup
private const val ADD = "Add" // web_add_confirm
private const val FEED_ORDER_CONTINUE = "Continue" // onboarding_feed_order_confirm
private const val GOT_IT = "Got it" // onboarding_got_it
private const val NAV_FEED = "Feed" // nav_feed
private const val NAV_CHANNELS = "Channels" // nav_channels
// The Share button under every post card. Its description is "Share", or "Share, Forwarded
// N times" when the post has forwards, hence a prefix match. (The header's "More actions"
// button this used to find is gone: a post's actions are long-press only now.)
private const val POST_SHARE = "Share" // post_share
private const val PHOTO = "Photo" // media_desc_photo

/** Well-known public channels with steady, media-rich posts. */
private val CHANNELS = listOf("telegram", "durov")

private const val SHORT_WAIT_MS = 3_000L
private const val UI_WAIT_MS = 5_000L
private const val NETWORK_WAIT_MS = 15_000L

/**
 * Pins the app's locale to English so the text selectors match. `cmd locale` exists on
 * API 33+; on older devices the command fails harmlessly and the device locale decides.
 */
internal fun MacrobenchmarkScope.forceEnglishUi() {
    runCatching { device.executeShellCommand("cmd locale set-app-locales $packageName --locales en-US") }
}

/**
 * From whatever screen a cold start lands on to the guest feed with channels in it.
 * Returns `false` when the guest feed could not be reached.
 */
internal fun MacrobenchmarkScope.reachGuestFeed(): Boolean {
    findOrNull(By.text(READ_WITHOUT_ACCOUNT), UI_WAIT_MS)?.let { safeClick(it) }
    dismissOnboarding()
    if (!hasFeedContent(SHORT_WAIT_MS)) addChannels()
    dismissOnboarding()
    return hasFeedContent(NETWORK_WAIT_MS)
}

/** Fling the feed down and back up a few times. Returns `false` when nothing scrolled. */
internal fun MacrobenchmarkScope.scrollFeed(): Boolean {
    val list = findOrNull(By.scrollable(true), UI_WAIT_MS) ?: return false
    return runCatching {
        list.setGestureMargin(device.displayWidth / 5)
        repeat(3) {
            list.fling(Direction.DOWN)
            device.waitForIdle()
        }
        repeat(3) {
            list.fling(Direction.UP)
            device.waitForIdle()
        }
        true
    }.getOrDefault(false)
}

/** Channels tab → first followed channel → scroll it → back to the feed. */
internal fun MacrobenchmarkScope.openChannelAndBack() {
    val tab = findOrNull(By.text(NAV_CHANNELS), UI_WAIT_MS) ?: return
    if (!safeClick(tab)) return
    dismissOnboarding()
    val row = CHANNELS.firstNotNullOfOrNull { findOrNull(By.textContains("@$it"), UI_WAIT_MS) }
    if (row != null && safeClick(row)) {
        findOrNull(By.scrollable(true), NETWORK_WAIT_MS)?.let { list ->
            runCatching {
                list.setGestureMargin(device.displayWidth / 5)
                list.fling(Direction.UP)
                device.waitForIdle()
                list.fling(Direction.DOWN)
                device.waitForIdle()
            }
        }
        device.pressBack()
        device.waitForIdle()
    }
    findOrNull(By.text(NAV_FEED), SHORT_WAIT_MS)?.let { safeClick(it) }
}

/**
 * Opens a post (its comments screen) by tapping just above a post's Share button, where the
 * post body ends, then goes back. On a post whose body ends with a picture the tap opens
 * the media viewer instead — both are journeys worth profiling.
 */
internal fun MacrobenchmarkScope.openPostAndBack() {
    val share = findOrNull(By.descStartsWith(POST_SHARE), UI_WAIT_MS) ?: return
    val bounds = runCatching { share.visibleBounds }.getOrNull() ?: return
    val y = bounds.top - bounds.height()
    if (y <= device.displayHeight / 10) return
    device.click(device.displayWidth / 2, y)
    device.waitForIdle()
    findOrNull(By.scrollable(true), NETWORK_WAIT_MS)
    device.pressBack()
    device.waitForIdle()
}

/** Opens the first photo on screen in the fullscreen viewer, then closes it. */
internal fun MacrobenchmarkScope.openMediaViewerAndBack() {
    val photo = findOrNull(By.desc(PHOTO), UI_WAIT_MS) ?: return
    if (!safeClick(photo)) return
    device.waitForIdle()
    device.pressBack()
    device.waitForIdle()
}

private fun MacrobenchmarkScope.addChannels() {
    for (username in CHANNELS) {
        val open = findOrNull(By.text(ADD_CHANNEL), UI_WAIT_MS) ?: findOrNull(By.desc(ADD_CHANNEL), SHORT_WAIT_MS)
        if (open == null || !safeClick(open)) return
        val field = findOrNull(By.clazz("android.widget.EditText"), UI_WAIT_MS)
        if (field == null || runCatching { field.text = username }.isFailure) {
            device.pressBack()
            return
        }
        findOrNull(By.text(FIND), SHORT_WAIT_MS)?.let { safeClick(it) }
        // The preview card shows the resolved @username next to its Add button.
        if (findOrNull(By.textContains("@$username"), NETWORK_WAIT_MS) != null) {
            findOrNull(By.text(ADD), SHORT_WAIT_MS)?.let { safeClick(it) }
            device.waitForIdle()
        }
        // Close the keyboard, then the sheet (whichever is still up).
        device.pressBack()
        device.waitForIdle()
        if (device.hasObject(By.clazz("android.widget.EditText"))) {
            device.pressBack()
            device.waitForIdle()
        }
    }
}

/** One-time prompts that would otherwise cover the screen: feed order, swipe tips. */
private fun MacrobenchmarkScope.dismissOnboarding() {
    findOrNull(By.text(FEED_ORDER_CONTINUE), SHORT_WAIT_MS)?.let { safeClick(it) }
    findOrNull(By.text(GOT_IT), 500L)?.let { safeClick(it) }
}

private fun MacrobenchmarkScope.hasFeedContent(timeoutMs: Long): Boolean =
    findOrNull(By.descStartsWith(POST_SHARE), timeoutMs) != null

private fun MacrobenchmarkScope.findOrNull(selector: BySelector, timeoutMs: Long): UiObject2? =
    runCatching { device.wait(Until.findObject(selector), timeoutMs) }.getOrNull()

/** A click that tolerates the node going stale between lookup and tap. */
private fun MacrobenchmarkScope.safeClick(target: UiObject2): Boolean =
    runCatching {
        target.click()
        device.waitForIdle()
    }.isSuccess
