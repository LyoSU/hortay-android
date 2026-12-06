package dev.lyo.hortay.ui.media

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.Player
import dev.lyo.hortay.R
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * Picture-in-picture for the fullscreen video viewer — one controller per activity, reached
 * from any composable through [rememberPipController] (no CompositionLocal: it finds the
 * [ComponentActivity] behind [LocalContext], which also works inside the viewer's Dialog
 * window, whose context wraps the activity).
 *
 * At most ONE [PipSession] is attached at a time: the fullscreen viewer's active video page
 * ([TdVideoPlayer] with `onPictureInPictureDismissed`). The session holds the pooled player
 * only to read its play state and to play / pause it from the PiP window's button — the
 * player still belongs to [TdVideoPlayer], which acquires and releases it through
 * [ExoPlayerPool] exactly as before.
 *
 * Entering:
 *  - API 31+: `setAutoEnterEnabled(true)` is set on the activity's params while the attached
 *    video plays and cleared otherwise (pause, end, page swiped away, viewer closed), so the
 *    system animates into PiP on the home gesture by itself.
 *  - API 26–30: the activity's user-leave hint ([ComponentActivity.addOnUserLeaveHintListener],
 *    no MainActivity override needed) calls `enterPictureInPictureMode` while the video plays.
 *
 * Inside PiP the activity is PAUSED, not stopped: [keepsPlaying] tells the player's ON_PAUSE
 * handler to leave this one video running. The PiP window carries one play / pause
 * [RemoteAction], delivered through a receiver registered only while a session is attached.
 *
 * Leaving: expand (lifecycle back at STARTED) restores the viewer as it was; the PiP close
 * button (lifecycle left at CREATED) pauses the player and calls the session's dismiss
 * callback, which closes the viewer — its player is then released to the pool.
 */
@Stable
class PipController private constructor(private val activity: ComponentActivity) {

    /** True while the activity is shown in a picture-in-picture window. Compose state. */
    var isInPip: Boolean by mutableStateOf(safeIsInPip())
        private set

    private val supported: Boolean =
        activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private var session: PipSession? = null

    /** Set on the leave hint when PiP is about to start (26–30: entered, 31+: auto-enter armed). */
    private var enteringAtMs = 0L

    private var receiverRegistered = false

    private val toggleReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_TOGGLE_PLAYBACK) session?.togglePlayback()
        }
    }

    private val modeListener = Consumer<PictureInPictureModeChangedInfo> { info ->
        onModeChanged(info.isInPictureInPictureMode)
    }

    private val leaveHintListener = Runnable { onUserLeaveHint() }

    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_RESUME -> enteringAtMs = 0L
            Lifecycle.Event.ON_DESTROY -> dispose()
            else -> Unit
        }
    }

    init {
        activity.addOnPictureInPictureModeChangedListener(modeListener)
        activity.addOnUserLeaveHintListener(leaveHintListener)
        activity.lifecycle.addObserver(lifecycleObserver)
    }

    /**
     * Attach [player] as the video PiP shows. Replaces any earlier session (a pager page
     * swap attaches the new page before the old one's dispose runs — the old session's
     * [PipSession.detach] is then a no-op). [onDismissed] runs on the main thread when the
     * user closes the PiP window; the player is already paused by then.
     */
    fun attach(player: Player, onDismissed: () -> Unit): PipSession {
        session?.unbind()
        val s = PipSession(this, player, onDismissed)
        session = s
        player.addListener(s)
        registerReceiver()
        refreshParams()
        return s
    }

    /**
     * Whether [player]'s ON_PAUSE should leave it playing: it is the attached video and the
     * activity is in PiP or on its way there (the pause right after the leave hint).
     */
    fun keepsPlaying(player: Player): Boolean {
        if (session?.player !== player) return false
        if (safeIsInPip()) return true
        val entering = enteringAtMs
        return entering != 0L && SystemClock.uptimeMillis() - entering < ENTER_GRACE_MS
    }

    /** True while the activity is actually in PiP right now (platform read, not state). */
    fun isInPipNow(): Boolean = safeIsInPip()

    internal fun detach(s: PipSession) {
        if (session !== s) return
        s.unbind()
        session = null
        unregisterReceiver()
        refreshParams()
    }

    internal fun refreshParams() {
        if (!supported) return
        runCatching { activity.setPictureInPictureParams(buildParams(session)) }
            .onFailure { Log.w(TAG, "setPictureInPictureParams failed", it) }
    }

    private fun onUserLeaveHint() {
        val s = session ?: return
        if (!supported || !s.isPlaying()) return
        enteringAtMs = SystemClock.uptimeMillis()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            // 31+ enters on its own through setAutoEnterEnabled; calling this there too would
            // race the system's own transition.
            val entered = runCatching { activity.enterPictureInPictureMode(buildParams(s)) }
                .onFailure { Log.w(TAG, "enterPictureInPictureMode failed", it) }
                .getOrDefault(false)
            if (!entered) enteringAtMs = 0L
        }
    }

    private fun onModeChanged(inPip: Boolean) {
        isInPip = inPip
        enteringAtMs = 0L
        if (inPip) return
        val s = session ?: return
        // Leaving PiP. Expanded back to fullscreen → the activity is STARTED (about to
        // resume) and the viewer simply stays. Closed with the PiP window's X → the activity
        // is left stopped at CREATED: stop the sound and let the viewer close.
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            s.player.pause()
            s.onDismissed()
        }
    }

    private fun buildParams(s: PipSession?): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
        if (s != null) {
            s.aspectRational()?.let { builder.setAspectRatio(it) }
            builder.setActions(listOf(playPauseAction(s.isPlaying())))
        } else {
            builder.setActions(emptyList())
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(s != null && s.isPlaying())
            // Video content: the default cross-fade on resize is smoother than a seamless
            // stretch of the frame (platform guidance for video players).
            builder.setSeamlessResizeEnabled(false)
        }
        return builder.build()
    }

    private fun playPauseAction(playing: Boolean): RemoteAction {
        val label = activity.getString(if (playing) R.string.video_control_pause else R.string.video_control_play)
        val icon = Icon.createWithResource(activity, if (playing) R.drawable.sym_pause else R.drawable.sym_play_arrow)
        val intent = Intent(ACTION_TOGGLE_PLAYBACK).setPackage(activity.packageName)
        val pending = PendingIntent.getBroadcast(
            activity,
            REQUEST_TOGGLE_PLAYBACK,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return RemoteAction(icon, label, label, pending)
    }

    private fun registerReceiver() {
        if (receiverRegistered || !supported) return
        ContextCompat.registerReceiver(
            activity,
            toggleReceiver,
            IntentFilter(ACTION_TOGGLE_PLAYBACK),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        receiverRegistered = true
    }

    private fun unregisterReceiver() {
        if (!receiverRegistered) return
        runCatching { activity.unregisterReceiver(toggleReceiver) }
        receiverRegistered = false
    }

    private fun dispose() {
        session?.unbind()
        session = null
        unregisterReceiver()
        activity.removeOnPictureInPictureModeChangedListener(modeListener)
        activity.removeOnUserLeaveHintListener(leaveHintListener)
        activity.lifecycle.removeObserver(lifecycleObserver)
        controllers.remove(activity)
    }

    private fun safeIsInPip(): Boolean = activity.isInPictureInPictureMode

    companion object {
        private const val TAG = "PipController"
        private const val ACTION_TOGGLE_PLAYBACK = "dev.lyo.hortay.action.PIP_TOGGLE_PLAYBACK"
        private const val REQUEST_TOGGLE_PLAYBACK = 0x51F

        /** How long after the leave hint the following ON_PAUSE still counts as "entering PiP". */
        private const val ENTER_GRACE_MS = 1_500L

        /** Main-thread only; entries leave on the activity's ON_DESTROY. */
        private val controllers = WeakHashMap<ComponentActivity, PipController>()

        internal fun of(activity: ComponentActivity): PipController =
            controllers.getOrPut(activity) { PipController(activity) }
    }
}

/**
 * The attached video: its player, its frame aspect and the viewer's close callback. Also the
 * player listener that keeps the PiP params (auto-enter, play / pause icon) in step with
 * playback.
 */
class PipSession internal constructor(
    private val controller: PipController,
    internal val player: Player,
    private val dismissed: () -> Unit,
) : Player.Listener {

    private var aspect = 0f
    private var bound = true

    /** The video frame's width / height; 0 or less = unknown (the system default shape). */
    fun setAspectRatio(value: Float) {
        if (value == aspect) return
        aspect = value
        if (bound) controller.refreshParams()
    }

    /** Drop this session (page swiped away, viewer closed, player disposed). */
    fun detach() = controller.detach(this)

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.containsAny(
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_PLAYBACK_STATE_CHANGED,
            )
        ) {
            controller.refreshParams()
        }
    }

    internal fun isPlaying(): Boolean =
        player.playWhenReady &&
            (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)

    internal fun togglePlayback() {
        if (isPlaying()) {
            player.pause()
        } else {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
            player.play()
        }
    }

    internal fun onDismissed() = dismissed()

    internal fun unbind() {
        if (!bound) return
        bound = false
        player.removeListener(this)
    }

    internal fun aspectRational(): Rational? {
        val a = aspect
        if (a <= 0f || a.isNaN() || a.isInfinite()) return null
        // The platform rejects ratios outside 1:2.39 … 2.39:1 (IllegalArgumentException).
        val clamped = a.coerceIn(MIN_ASPECT, MAX_ASPECT)
        return Rational((clamped * ASPECT_DENOMINATOR).roundToInt(), ASPECT_DENOMINATOR)
    }

    private companion object {
        const val MAX_ASPECT = 2.39f
        const val MIN_ASPECT = 1f / 2.39f
        const val ASPECT_DENOMINATOR = 10_000
    }
}

/**
 * The activity's [PipController], or null when there is no [ComponentActivity] behind
 * [LocalContext] (previews) — callers then simply have no picture-in-picture.
 */
@Composable
fun rememberPipController(): PipController? {
    val context = LocalContext.current
    return remember(context) { context.findComponentActivity()?.let(PipController::of) }
}

/** Whether the activity is in a picture-in-picture window; false without an activity. */
@Composable
fun rememberIsInPictureInPicture(): Boolean = rememberPipController()?.isInPip == true

private tailrec fun Context.findComponentActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.findComponentActivity()
    else -> null
}
