package dev.lyo.hortay.ui.media

import android.app.PendingIntent
import android.content.Intent
import android.os.PowerManager
import androidx.media3.common.Player
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import dev.lyo.hortay.HortayApp
import dev.lyo.hortay.MainActivity
import dev.lyo.hortay.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Background playback for [AudioPlaybackSession]: a media3 [MediaSessionService] declared with
 * `foregroundServiceType="mediaPlayback"`. It publishes the session's player
 * ([SessionForwardingPlayer]) as a [MediaSession], so the track keeps playing with the screen
 * off or the app in the background, shows lock-screen / notification controls, and answers
 * headset and Bluetooth buttons. media3 promotes the service to the foreground while the
 * player plays and demotes it (notification kept, dismissable) when it pauses.
 *
 * Lifetime — strictly tied to audible playback:
 *  - started by the session only when a track starts PLAYING (`Dependencies.startService`);
 *  - stops itself when the session clears its player ([onPlayerChanged] with `null`: the
 *    mini-player's close button, logout, the notification swiped away → Stop);
 *  - stops itself after [PAUSE_STOP_MS] without playing — the track stays loaded in the app,
 *    the next Play starts the service again;
 *  - stops (and clears the session) when the task is swiped away while paused.
 *
 * A stop is `stopSelf()`, which does not destroy an instance a system controller (SystemUI,
 * Bluetooth) is still bound to. The next start then reaches [onStartCommand] without a new
 * [onCreate], so the host attach lives there too — otherwise the session counted that start as
 * a pending host forever and played on in the background with no foreground service and no
 * notification. Not sticky: after the process dies there is nothing to resume, and a sticky
 * restart would only build the whole app graph to stop again.
 *
 * No network, no FCM, no analytics: it only mirrors what the in-app player is doing. Only
 * the platform's own controllers may connect (see [ControllerGate]).
 */
class PlaybackService : MediaSessionService(), AudioPlaybackSession.PlaybackHost {

    private var mediaSession: MediaSession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var pauseTimer: Job? = null

    // Hand-over wake lock (see [AudioPlaybackSession.PlaybackHost.setHandOverAwake]): not
    // reference-counted, always acquired with a timeout, released on destroy.
    private val handOverWake: PowerManager.WakeLock by lazy {
        (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Hortay:playbackHandOver")
            .apply { setReferenceCounted(false) }
    }
    private var handOverWakeCreated = false

    private val audio: AudioPlaybackSession
        get() = (application as HortayApp).graph.audioPlaybackSession

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setChannelName(R.string.playback_notification_channel)
                .build()
                .apply { setSmallIcon(R.drawable.ic_stat_notify) },
        )
        // Runs for the instance's lifetime, attached or not: an instance re-attached through
        // onStartCommand keeps the pause timer. A stop while unattached is a no-op detach.
        scope.launch {
            audio.state
                .map { it?.phase == AudioPlaybackSession.Phase.Playing }
                .distinctUntilChanged()
                .collect { playing ->
                    pauseTimer?.cancel()
                    if (!playing) {
                        pauseTimer = launch {
                            delay(PAUSE_STOP_MS)
                            stopService()
                        }
                    }
                }
        }
        attach()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // An instance that survived its own stop (still bound) comes back here, not via onCreate.
        if (mediaSession == null) attach()
        return START_NOT_STICKY
    }

    /** Take the session's player, or stop when there is nothing to play. True when attached. */
    private fun attach(): Boolean {
        val player = audio.attachHost(this)
        if (player == null) {
            stopService()
            return false
        }
        onPlayerChanged(player)
        return true
    }

    override fun onPlayerChanged(player: Player?) {
        if (player == null) {
            stopService()
            return
        }
        val existing = mediaSession
        if (existing != null) {
            existing.player = player
            return
        }
        val session = MediaSession.Builder(this, player)
            .setSessionActivity(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            .setCallback(ControllerGate)
            .build()
        mediaSession = session
        addSession(session)
    }

    override fun setHandOverAwake(awake: Boolean) {
        if (awake) {
            handOverWakeCreated = true
            handOverWake.acquire(HAND_OVER_WAKE_TIMEOUT_MS)
        } else if (handOverWakeCreated && handOverWake.isHeld) {
            handOverWake.release()
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!audio.isPlaying) {
            audio.clear()
            stopService()
        }
    }

    override fun onDestroy() {
        audio.detachHost(this)
        setHandOverAwake(false)
        scope.cancel()
        releaseSession()
        super.onDestroy()
    }

    private fun stopService() {
        audio.detachHost(this)
        setHandOverAwake(false)
        releaseSession()
        stopSelf()
    }

    private fun releaseSession() {
        mediaSession?.let { session ->
            removeSession(session)
            session.release()
        }
        mediaSession = null
    }

    /**
     * The service is exported (media3 needs that for system UI, Bluetooth and Android Auto),
     * so any installed app could bind and read what is playing. Only the controllers media3
     * documents as the platform's are accepted: the media notification, Android Auto /
     * Automotive, and controllers media3 marks trusted (holders of MEDIA_CONTENT_CONTROL —
     * SystemUI, Bluetooth, the lock screen — and enabled notification listeners such as a
     * watch companion). Anything else is rejected and sees no metadata. The app itself
     * never binds a controller.
     */
    private object ControllerGate : MediaSession.Callback {
        // isTrusted and the controller-kind checks are media3 @UnstableApi.
        @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val trusted = controller.isTrusted ||
                session.isMediaNotificationController(controller) ||
                session.isAutoCompanionController(controller) ||
                session.isAutomotiveController(controller)
            return if (trusted) {
                MediaSession.ConnectionResult.AcceptedResultBuilder(session).build()
            } else {
                MediaSession.ConnectionResult.reject()
            }
        }
    }

    companion object {
        /** A paused track keeps its notification this long, then the service stops (5 min). */
        const val PAUSE_STOP_MS = 5L * 60_000L

        /**
         * Upper bound of one hand-over's wake lock: the queue look-up's 5 s cap plus the
         * next file's download. Released as soon as the next track plays or the hand-over
         * ends; the timeout only bounds a hand-over that never reports back.
         */
        const val HAND_OVER_WAKE_TIMEOUT_MS = 60_000L
    }
}
