package dev.lyo.hortay.ui.media

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import java.util.ArrayDeque

/**
 * Reusable [ExoPlayer] pool. Each `ExoPlayer.Builder().build()` allocates MediaCodec
 * decoders, surface threads, and a per-instance `WakeLockManager` partial wakelock —
 * cheap-looking on paper but expensive enough that fast scrolling through a feed of
 * autoplay videos stalled the main thread (we measured 38 instances created in 30 s
 * with many living 0 ms — pure DSP wake/sleep churn).
 *
 * **Two sub-pools**: muted vs. audio-capable. A muted instance is built with
 * [VideoOnlyRenderersFactory] which skips the audio renderer entirely — that drops
 * the `AudioMix` partial wakelock that AudioTrack would otherwise hold for the
 * lifetime of every player, even at volume=0. Muted callers: timeline autoplay,
 * the silent looping preview of round-video notes, and guest-mode (URL) WebM stickers. TDLib-mode WebM stickers
 * and custom emoji moved to the ffmpeg alpha path ([WebmAlphaImage]) and no longer
 * consume ExoPlayer instances. Audio-capable callers: the inline audio session (voice notes,
 * audio tracks and round-video notes played with sound — one instance, video rendered into
 * a surface the note's bubble lends it) and the fullscreen video viewer.
 * Pool reuse only happens between callers of the same mute regime — handing an
 * audio-capable instance to a sticker would re-arm AudioMix even though we don't need it.
 *
 * **Audio focus lives on the audible sub-pool only.** Audio-capable instances (inline
 * audio session, fullscreen video) are built with media
 * [AudioAttributes] and `handleAudioFocus = true` plus becoming-noisy handling, so they
 * pause other apps' music, duck or pause for calls, and stop when headphones are
 * unplugged. Muted instances keep the default attributes WITHOUT focus handling — a
 * silent autoplay clip must never interrupt the user's music. Because reuse never
 * crosses regimes, the attributes can't leak from an audible use into a muted one;
 * [release] still restores the audible default so a per-track override (the session
 * tags voice notes as speech) doesn't carry into the next audible caller.
 *
 * Threading: ExoPlayer must be touched from the application looper (main thread).
 * All compose call sites already are, so no extra locking is needed beyond the
 * `@Synchronized` belt — kept for defensive correctness if a future caller offloads.
 */
class ExoPlayerPool(
    private val context: Context,
    /**
     * HTTP stack for URL media (guest-mode WebM / video). The app's shared web client, so URL
     * streams follow the user's proxy ([dev.lyo.hortay.data.proxy.WebProxyRouting]) — ExoPlayer's
     * default `DefaultHttpDataSource` uses `HttpURLConnection` and would bypass it. Local
     * `file://` media (everything TDLib downloads) still goes through `DefaultDataSource`.
     */
    private val httpCallFactory: () -> okhttp3.Call.Factory,
    private val maxSize: Int = DEFAULT_MAX_SIZE,
) {

    private val mutedAvailable = ArrayDeque<ExoPlayer>(maxSize)
    private val audioAvailable = ArrayDeque<ExoPlayer>(maxSize)

    private val mainHandler = Handler(Looper.getMainLooper())
    private var prewarmScheduled = false

    @Synchronized
    fun acquire(muted: Boolean): ExoPlayer {
        val pool = if (muted) mutedAvailable else audioAvailable
        return pool.pollFirst() ?: build(muted)
    }

    /**
     * Reset and pool, or destroy if the corresponding sub-pool is at capacity. Called
     * on Composable dispose.
     *
     * Reset semantics matter: a pooled instance is handed straight to the next caller's
     * `setMediaItem`/`prepare`, so any leftover queue, surface attachment, or playWhenReady
     * flag from the previous user must be cleared. `stop()` flushes the source and parks
     * the player in IDLE; `clearMediaItems()` empties the playlist; the attribute resets
     * give the next caller a known starting state. The [PlaybackParameters] reset is
     * load-bearing: the fullscreen viewer and the audio session both change the speed, and
     * an audible instance can next serve the fullscreen viewer, which must start at 1×. So are
     * the wake-mode reset (the session's background wake lock must not ride along) and
     * `clearVideoSurface()`: a surface left set would make the next caller decode into a
     * stale (possibly released) view of the previous one.
     *
     * Note: we deliberately do NOT call `setVideoEffects(emptyList())` here. The
     * implementation reflection-loads `androidx.media3.effect.SingleInputVideoGraph$Factory`
     * even when the list is empty; without `media3-effect` on the runtime classpath the
     * call throws `ClassNotFoundException → IllegalStateException("Could not find
     * required lib-effect dependencies")`. The app intentionally doesn't include
     * `media3-effect` (the only caller, the guest-mode luma-key shader, was removed
     * because it had unfixable visual artefacts on glyphs with intentional black
     * regions). If a future feature adds back `setVideoEffects`, also re-add the
     * `media3-effect` dependency *and* re-introduce a defensive clear here.
     */
    @Synchronized
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun release(player: ExoPlayer, muted: Boolean) {
        player.stop()
        player.clearMediaItems()
        // A caller's TextureView must not ride into the next caller (the fullscreen viewer
        // after the audio session's round-video bubble).
        player.clearVideoSurface()
        player.playWhenReady = false
        player.repeatMode = Player.REPEAT_MODE_OFF
        player.volume = 1f
        player.playbackParameters = PlaybackParameters.DEFAULT
        if (!muted) {
            player.setAudioAttributes(AUDIBLE_ATTRIBUTES, /* handleAudioFocus = */ true)
            // The audio session raises the wake mode for background playback; nobody else may
            // inherit a wake lock from it.
            player.setWakeMode(C.WAKE_MODE_NONE)
        }
        val pool = if (muted) mutedAvailable else audioAvailable
        if (pool.size < maxSize) {
            pool.offerLast(player)
        } else {
            player.release()
        }
    }

    /**
     * Release every idle pooled instance. Players currently handed out are untouched — they
     * come back through [release] and repopulate the pool on demand.
     *
     * Called when the process leaves the foreground (ProcessLifecycleOwner ON_STOP, wired in
     * [dev.lyo.hortay.AppGraph]) and from [android.app.Application.onTrimMemory]: an idle
     * player still pins its MediaCodec decoders and playback thread, which a backgrounded
     * app has no use for and which would otherwise live until process death. Pooling while
     * the user scrolls is unaffected — the pool only drains on those two signals.
     */
    @Synchronized
    fun drainIdle() {
        for (pool in arrayOf(mutedAvailable, audioAvailable)) {
            while (true) {
                val player = pool.pollFirst() ?: break
                player.release()
            }
        }
    }

    /**
     * Build one idle muted player ahead of need, so the first inline video of a session doesn't
     * pay `ExoPlayer.Builder().build()` inside a composition frame ([TdVideoPlayer] acquires in
     * `remember`, and an empty pool builds synchronously there — on a scroll frame).
     *
     * Called on every return to the foreground (the ON_STOP drain empties the pool). Runs on the
     * main thread — ExoPlayer is bound to the application looper — but off the critical path:
     * [PREWARM_DELAY_MS] after the call, then only once the main queue goes idle, so neither cold
     * start nor a scroll frame carries it. Only muted: feed autoplay is the hot path, and an idle
     * muted instance holds no audio renderer and no wake lock (wake mode NONE from [build]).
     * Skipped when [stillForeground] says the app left in the meantime (the drain already ran and
     * must not be undone) or when a muted player is already pooled. Main thread only.
     */
    fun prewarmWhenIdle(stillForeground: () -> Boolean) {
        if (prewarmScheduled) return
        prewarmScheduled = true
        mainHandler.postDelayed({
            Looper.getMainLooper().queue.addIdleHandler {
                prewarmScheduled = false
                if (stillForeground()) prewarmMuted()
                false
            }
        }, PREWARM_DELAY_MS)
    }

    @Synchronized
    private fun prewarmMuted() {
        if (mutedAvailable.isEmpty()) mutedAvailable.offerLast(build(muted = true))
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun build(muted: Boolean): ExoPlayer {
        val builder = ExoPlayer.Builder(context).apply {
            if (muted) {
                setRenderersFactory(VideoOnlyRenderersFactory(context))
            } else {
                // Audible only: request audio focus while playing and pause on headphone
                // unplug. Muted players keep the no-focus default (see class KDoc).
                setAudioAttributes(AUDIBLE_ATTRIBUTES, /* handleAudioFocus = */ true)
                setHandleAudioBecomingNoisy(true)
            }
            // WAKE_MODE_NONE by default: inline / fullscreen video never plays on with the
            // screen off, and disabling the wake mode keeps ExoPlayer's `WakeLockManager` from
            // acquiring its partial wakelock during the brief window between play() and
            // pause(). The one exception is the audio session, which raises it per track
            // while its background service runs ([AudioPlaybackSession], [release] resets it).
            setWakeMode(C.WAKE_MODE_NONE)
            setMediaSourceFactory(
                androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
                    androidx.media3.datasource.DefaultDataSource.Factory(
                        context,
                        androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(httpCallFactory()),
                    ),
                ),
            )
        }
        return builder.build()
    }

    private companion object {
        // Sized for a typical timeline: one foreground (fullscreen viewer or autoplay
        // dead-centre), one previous, one next. Beyond that the user is scrolling fast
        // enough that off-viewport players never get to render a frame anyway, so
        // building+tearing-down on overflow is cheaper than holding more idle instances.
        const val DEFAULT_MAX_SIZE = 3

        /** Delay before [prewarmWhenIdle] starts waiting for an idle main queue — past cold start. */
        const val PREWARM_DELAY_MS = 1_500L

        /** Default for audible players; the audio session re-tags voice notes as speech. */
        val AUDIBLE_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
    }
}

/**
 * [DefaultRenderersFactory] that skips audio renderers entirely. Used by [ExoPlayerPool]
 * for muted instances — no AudioTrack means the AudioMix system wakelock is never taken,
 * which was the dominant remaining wakelock cost after we eliminated per-instance churn.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class VideoOnlyRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        // intentionally empty — audio is silenced at the platform layer, not just at
        // volume=0. Saves AudioTrack allocation, AudioMix wakelock, and the audio
        // decoder MediaCodec.
    }
}
