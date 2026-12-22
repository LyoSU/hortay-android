package dev.lyo.hortay.ui.media

import android.net.Uri
import android.view.TextureView
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import dev.lyo.hortay.data.AudioQueueRepository
import dev.lyo.hortay.data.DownloadPriority
import dev.lyo.hortay.data.MediaCache
import dev.lyo.hortay.data.MediaState
import dev.lyo.hortay.data.PlaybackPositionStore
import dev.lyo.hortay.data.TdMedia
import dev.lyo.hortay.data.isResumable
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.text.NumberFormat
import java.util.Locale

/**
 * Process-singleton session holder for every AUDIBLE inline playback, shared by all
 * consumers app-wide: the regular feed's Audio / VoiceNote posts
 * ([dev.lyo.hortay.ui.timeline.InlineAudioPlayerRow] via `AudioBlock` / `VoiceNoteBlock`),
 * the rich-message audio / voice blocks, and round video messages
 * ([dev.lyo.hortay.ui.timeline.VideoNoteBubble], TDLib and guest mode alike). There is one
 * player and one session, so these surfaces can never talk over each other.
 *
 * Exactly ONE audio source plays at a time across the whole app: starting a new track
 * stops the previous one. That invariant is structural, not policed — the session
 * owns a single [ExoPlayer] (audio-capable, acquired from the shared [ExoPlayerPool])
 * and swaps its media item per track. The player OUTLIVES the row composables that drive
 * it, so playback survives scrolling the source row off-screen; a row re-attaches to the
 * live [state] on remount (keyed on the playback key).
 *
 * Threading: every [ExoPlayer] touch happens on the main looper via [scope]
 * ([Dispatchers.Main.immediate]). [MediaCache] observe/ensure is thread-safe and rides
 * the same scope.
 *
 * Session-scoped state hard rule: [endSession] runs on TDLib `loggedOut` via an
 * `AccountSession` end hook, on Main — a fresh sign-in never inherits the previous
 * account's playing track, its player or its listened marks. (Resume positions live in
 * [PlaybackPositionStore], which registers its own wipe.)
 *
 * Audio citizenship: the pooled audible player carries media [AudioAttributes] with
 * ExoPlayer-managed audio focus and becoming-noisy handling (see [ExoPlayerPool]); the
 * session re-tags each track as speech (voice note, round video) or music (audio track).
 * When ExoPlayer drops `playWhenReady` on its own — another app took focus for good,
 * headphones were unplugged — the listener folds that into [Phase.Paused] so the UI never
 * shows a pause button for a silent track.
 *
 * Failure contract ([failureAction]): a failed download parks the track as [Phase.Paused]
 * with [PlaybackError.Download] (it used to clear the state silently); a player error leaves
 * ExoPlayer IDLE, which the listener folds into Paused at the last position. A cached TDLib
 * file that vanished (storage optimiser, "Clear cache") is invalidated in [MediaCache] and
 * re-downloaded once without bothering the user; a second failure, an undecodable file
 * ([PlaybackError.Decode]) or a failing guest stream ([PlaybackError.Download]) is shown on
 * the row / mini-player and posted once to the message bus ([Dependencies.reportError]).
 * The next Play clears the error and reloads the track through the download path, seeking
 * back to the saved position — re-preparing the old path would just fail again.
 *
 * Background contract: playback continues with the screen off and the app in the
 * background through [PlaybackService], a media3 `MediaSessionService` with
 * `foregroundServiceType="mediaPlayback"` — lock-screen / notification controls, headset
 * and Bluetooth buttons. The service is started only when a track starts PLAYING
 * ([Dependencies.startService]), holds the session's player through [PlaybackHost], and
 * stops itself after [PlaybackService.PAUSE_STOP_MS] paused, when the session is cleared
 * (close button, logout, notification dismissed) or when the task is removed while paused.
 * While a track plays the player holds a partial wake lock (`WAKE_MODE_LOCAL`, or
 * `WAKE_MODE_NETWORK` for a guest stream; reset to `WAKE_MODE_NONE` when the player goes
 * back to the pool). [onAppBackgrounded] — wired to the process lifecycle in `HortayApp` —
 * still cancels a pending download-then-play and takes the round video's picture away (the
 * note continues as sound); it pauses a playing track only when the service isn't running.
 * It never auto-resumes on return. Earlier versions had no service and paused everything
 * on ON_STOP — the "music stops when the screen turns off" complaint.
 *
 * Mini-player contract: rows that render the session's controls register through
 * [attachRow] / [detachRow] while composed. [showMiniPlayer] is true while a track is
 * loaded but no row showing that track is composed (scrolled away, other tab, other
 * screen) — the app-level mini-player then takes over the controls. A round video in that
 * position goes to [showFloatingVideoNote] instead ([playbackOverlay]): the draggable
 * floating round ([FloatingVideoNote]) lends its own surface and carries the controls, so
 * the strip never shows beside it with the same track.
 *
 * Sources: a track is keyed by an `Int` ([Playback.key]) and loaded from a [MediaSource] — a
 * TDLib file (download-then-play through [MediaCache]; the key is the fileId) or a remote
 * URL (guest mode; streamed by the pool player's proxy-routed OkHttp data source, keyed by
 * [urlPlaybackKey], which never collides with a TDLib fileId). Every feature of the session
 * (speed, focus, mini-player, background playback) applies to both alike; the features that
 * need the owning message ([TrackInfo.source]: auto-next, listened marks, resume, the
 * mini-player's jump to the post) are TDLib-only — guest and rich-block tracks pass no source.
 *
 * Queue ([PlayQueue], published as [upNext]): tapping a track starts a queue of that track
 * alone; "Play all" on a post of several audio files queues the album in order
 * ([playAll]). Next / previous / auto-next walk the queue. When it runs out at either end and
 * the track has a channel-post source, the session asks [AudioQueueRepository] for a WINDOW
 * of up to 20 neighbouring tracks of the same family (voice + round video, or audio) in the
 * same chat — ONE on-demand `searchChatMessages` through the FLOOD_WAIT gate, one in flight
 * ([SessionQueue]), capped at [QUEUE_LOOKUP_TIMEOUT_MS], skipped while FLOOD_WAIT is armed — and
 * caches it; the next tracks of that window then start with no request. A look-up runs only
 * when a track ends on its own, on a next / previous press (strip, sheet, notification,
 * headset) or when the reader opens the Now playing sheet ([loadUpNext]) — never a prefetch,
 * never in the background on its own, never a poll. Not for comment sources (no thread id to
 * keep the search inside the thread). Auto-next ([shouldAutoAdvance]) doesn't run while a
 * fullscreen video holds the session or in the background without the service, and its
 * result is re-gated ([shouldStartNext]) before it may start sound. Previous restarts the
 * track past its first 3 s, else plays the one before ([previousAction]). Repeat one
 * ([repeatOne], music only) replays the track at its end instead of advancing.
 *
 * Listened: the first time a voice message or round video with a source starts playing the
 * session calls [Dependencies.openContent] (TDLib `openMessageContent`) once and marks it in
 * [openedMessages] at once, so the unlistened dot clears without waiting for the echo.
 *
 * Resume: audio tracks of 10 min or more remember their position ([PlaybackPositionStore])
 * on pause, seek, track switch, clear and leaving the app, and every few seconds while
 * playing; the next Play of that track continues from there.
 *
 * Speed: one per bucket ([SpeedBucket] — speech for voice and round video, music for audio),
 * persisted as a reading preference ([Dependencies.speeds]).
 *
 * Video capability: a track with [TrackInfo.hasVideo] (a round video message) is an
 * ordinary track whose bubble also lends the session a [TextureView] through
 * [attachVideoSurface] / [detachVideoSurface]. The audible pool player carries full
 * renderers, so it decodes the picture too. The surface is a borrowed view, never a
 * condition for playback: with no surface (bubble scrolled away, app in the background)
 * ExoPlayer keeps playing the sound and the mini-player takes over; a surface re-attached
 * later shows the live position. Several bubbles of one track (feed + comments anchor) may
 * attach at once — the last attached gets the picture, and detaching one hands it back to
 * the previous one ([VideoSurfaceRegistry]). A surface is bound only while its key is the
 * active track, so a voice note started over a note never paints into the note's view. Like
 * every session track a note plays once and parks at 0:00 at its end; the silent looping
 * preview of a note is NOT a session track (it runs on its own muted pool player in the
 * bubble), so it never shows the mini-player, takes audio focus or stops the session.
 *
 * Fullscreen video: [holdForVideo] pauses a playing track while a viewer video page is
 * active and resumes it when the last hold is released — unless the user touched playback
 * meanwhile. It used to yield on every active page and never resume.
 *
 * Duration: the caller's estimate seeds [Playback.durationMs]; the container's real
 * duration replaces it once the player is READY.
 */
@Stable
class AudioPlaybackSession(
    private val pool: ExoPlayerPool,
    private val cache: MediaCache,
    private val deps: Dependencies = Dependencies(),
) {
    /** Playback phase for the single active track. */
    enum class Phase { Loading, Playing, Paused }

    /** Why the loaded track isn't playing; cleared by the next Play. */
    enum class PlaybackError {
        /** The file couldn't be downloaded (or the guest stream fetched). */
        Download,

        /** The file is on disk but the player can't decode it. */
        Decode,
    }

    /**
     * Snapshot of the one active track, or `null` when nothing is loaded. [key] is the
     * playback key — a row renders its player state only when `state.key == its key`.
     */
    @Immutable
    data class Playback(
        val key: Int,
        val phase: Phase,
        val positionMs: Long,
        val durationMs: Long,
        val track: TrackInfo? = null,
        val error: PlaybackError? = null,
    )

    /** What kind of message a track is; drives presentation and the audio content type. */
    enum class TrackKind {
        /** Voice note: speech attributes, the mini-player titles it "Voice message". */
        Voice,

        /** Audio track (music attributes): title + performer. */
        Audio,

        /**
         * Round video message: speech attributes (it is someone talking to camera), and the
         * picture renders into a surface lent through [attachVideoSurface].
         */
        VideoNote,
    }

    /**
     * The message a track belongs to — for auto-next, listened marks, resume positions and the
     * mini-player's jump to the post. [isComment] marks a discussion-thread comment: those get
     * listened marks but no auto-next (the thread id isn't known here) and no jump.
     */
    @Immutable
    data class MessageRef(
        val chatId: Long,
        val messageId: Long,
        val threadId: Long? = null,
        val isComment: Boolean = false,
    ) {
        val key: MessageKey get() = MessageKey(chatId, messageId)
    }

    /** Identity of a message, without the presentation flags of [MessageRef]. */
    @Immutable
    data class MessageKey(val chatId: Long, val messageId: Long)

    /**
     * What the mini-player shows for the active track — the request a row hands to
     * [toggle] alongside the media. [title] may be blank (rich blocks without a file name).
     * [artwork] is an optional small image the mini-player and lock screen show (a round
     * note's poster, an album cover). [source] is the owning message, when known.
     */
    @Immutable
    data class TrackInfo(
        val title: String,
        val performer: String?,
        val kind: TrackKind,
        val artwork: TdMedia? = null,
        val source: MessageRef? = null,
    ) {
        val isVoice: Boolean get() = kind == TrackKind.Voice
        val hasVideo: Boolean get() = kind == TrackKind.VideoNote
    }

    /** Where a track's media comes from. */
    sealed interface MediaSource {
        /** A TDLib file: downloaded through [MediaCache] (foreground priority), then played. */
        @Immutable
        data class TdFile(val fileId: Int) : MediaSource

        /**
         * A remote URL (guest mode). Streamed directly by the pool player, whose HTTP stack
         * is the app's proxy-routed web client. [onStale] receives the URL when playback
         * fails, so an expired CDN link gets refreshed (`LocalWebStaleMedia`); `null` when
         * no reporter is wired.
         */
        class Url(val url: String, val onStale: ((String) -> Unit)?) : MediaSource
    }

    /** Playback speed of each [SpeedBucket]. */
    @Immutable
    data class PlaybackSpeeds(val speech: Float = 1f, val music: Float = 1f) {
        fun of(bucket: SpeedBucket): Float = if (bucket == SpeedBucket.Speech) speech else music
    }

    /** Persisted speed preference (Settings store); `null` in tests and previews. */
    interface SpeedPrefs {
        val speech: Flow<Float>
        val music: Flow<Float>
        suspend fun save(bucket: SpeedBucket, speed: Float)
    }

    /**
     * The background service while it runs: it receives the session's (forwarding) player to
     * publish through its media session, and `null` when the session is cleared.
     */
    interface PlaybackHost {
        fun onPlayerChanged(player: Player?)

        /**
         * Keep the CPU awake (a timed partial wake lock) while an auto-next / next hand-over
         * runs in the background, or let it go. Between one track's end and the next
         * track's `playWhenReady` nothing else holds the CPU: ExoPlayer drops its own wake
         * lock when the ended track parks (`playWhenReady = false`), and the next file's
         * wake mode is set only once it is local. With the screen off the device could
         * suspend inside the queue look-up or the next file's download, and the queue
         * stopped after one track. Idempotent both ways, except that a repeated `true`
         * restarts the timeout: each hand-over gets its own full window.
         */
        fun setHandOverAwake(awake: Boolean) = Unit
    }

    /** Collaborators wired by `AppGraph`; every one is optional so tests can build a bare session. */
    class Dependencies(
        val speeds: SpeedPrefs? = null,
        val positions: PlaybackPositionStore? = null,
        val queue: AudioQueueRepository? = null,
        /** TDLib `openMessageContent` for a voice message / round video that started playing. */
        val openContent: (suspend (MessageRef) -> Unit)? = null,
        /** One-shot user-facing message for a playback failure. */
        val reportError: ((PlaybackError) -> Unit)? = null,
        /**
         * Start [PlaybackService] (called when a track starts playing). Returns whether the
         * platform accepted the start; until the service attaches, the session counts it as
         * a pending host (see [onAppBackgrounded]).
         */
        val startService: (() -> Boolean)? = null,
        /** Whether TDLib's FLOOD_WAIT gate is armed: a queue lookup would only sleep in it. */
        val floodGateArmed: () -> Boolean = { false },
        /** Settings → Privacy: show the track's title / cover on the lock screen. */
        val lockScreenDetails: () -> Boolean = { true },
        /**
         * The same setting as a stream. When given it wins over [lockScreenDetails]: the
         * session reads it from here, starts from the conservative value (details HIDDEN)
         * until the persisted value arrives, and republishes the loaded track's metadata the
         * moment the reader flips the switch — reading the getter only when a media item was
         * built left the title and cover of the track already playing on the lock screen
         * after the reader turned details off.
         */
        val lockScreenDetailsUpdates: Flow<Boolean>? = null,
        /** The source chat's title from TDLib's local cache (Now playing sheet); `null` when unknown. */
        val chatTitle: (suspend (Long) -> String?)? = null,
        /** "Voice message" / "Audio track" / "Video message" for metadata without a title. */
        val kindLabel: (TrackKind) -> String = { "" },
        val appName: String = "",
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow<Playback?>(null)
    val state: StateFlow<Playback?> = _state.asStateFlow()

    private val _speeds = MutableStateFlow(PlaybackSpeeds())
    val speeds: StateFlow<PlaybackSpeeds> = _speeds.asStateFlow()

    private val _opened = MutableStateFlow<PersistentSet<MessageKey>>(persistentSetOf())

    /** Messages played in this session — their unlistened dot is off before TDLib's echo lands. */
    val openedMessages: StateFlow<PersistentSet<MessageKey>> = _opened.asStateFlow()

    private val queueHolder = SessionQueue(scope, deps.queue, deps.floodGateArmed, QUEUE_LOOKUP_TIMEOUT_MS)
    private val _queue get() = queueHolder.state

    /** The tracks queued after the loaded one, in playback order (the sheet's "Up next"). */
    val upNext: StateFlow<List<QueueEntry>> = _queue.map { it.upcoming }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** A queue look-up is in flight (the sheet shows a quiet progress row). */
    val queueLoading: StateFlow<Boolean> get() = queueHolder.loading

    private val _repeatOne = MutableStateFlow(false)

    /** Repeat the loaded audio track at its end instead of advancing (music only). */
    val repeatOne: StateFlow<Boolean> = _repeatOne.asStateFlow()

    // fileId → number of composed rows rendering that track's controls. Main thread only
    // (composition effects), so a plain map is enough; [mountedKeys] publishes the key set.
    private val rowCounts = HashMap<Int, Int>()
    private val mountedKeys = MutableStateFlow<Set<Int>>(emptySet())

    // Key of a track that played to its end and still sits parked there; cleared by the next
    // load / resume / clear. A round video that ended hides its floating round (Telegram).
    private val endedKey = MutableStateFlow<Int?>(null)

    // Which app-level surface carries the loaded track while none of its rows is composed.
    private val overlay: StateFlow<PlaybackOverlay> = combine(_state, mountedKeys, endedKey) { playback, keys, ended ->
        playbackOverlay(
            activeKey = playback?.key,
            kind = playback?.track?.kind,
            mountedKeys = keys,
            ended = ended != null && ended == playback?.key && playback.phase == Phase.Paused,
        )
    }.stateIn(scope, SharingStarted.Eagerly, PlaybackOverlay.None)

    /**
     * True while a voice note or audio track is loaded and no composed row shows its controls.
     * A round video in that position gets [showFloatingVideoNote] instead, never both.
     */
    val showMiniPlayer: StateFlow<Boolean> = overlay.map { it == PlaybackOverlay.MiniPlayer }
        .stateIn(scope, SharingStarted.Eagerly, false)

    /**
     * True while a round video is loaded, has not played to its end, and none of its bubbles
     * is composed — the floating round ([FloatingVideoNote]) carries it then.
     */
    val showFloatingVideoNote: StateFlow<Boolean> = overlay.map { it == PlaybackOverlay.FloatingVideoNote }
        .stateIn(scope, SharingStarted.Eagerly, false)

    private var player: ExoPlayer? = null
    private var forwarding: SessionForwardingPlayer? = null
    private var playerListener: Player.Listener? = null
    // Source of the loaded track, for the reload-after-error path in [resume].
    private var activeSource: MediaSource? = null
    // The silent re-download after a vanished cached file is tried once per track.
    private var redownloadTried = false

    // Borrowed video surfaces (round-video bubbles), main thread only. [boundSurface] is the
    // one currently set on [player]; [bindSurface] reconciles it with the active track.
    private val surfaces = VideoSurfaceRegistry<TextureView>()
    private var boundSurface: TextureView? = null

    // The player holds an item of an EARLIER load, paused, while the next track's file
    // downloads (see [holdItemForLoad]). Its picture and its callbacks aren't the loaded
    // track's. Main thread only.
    private var itemHeld = false

    private var host: PlaybackHost? = null
    // The service was asked to start and hasn't attached yet: backgrounding in that window
    // must not pause the track the service is about to carry.
    private var hostPending = false
    private var appForeground = true
    private var videoHolds = 0
    private var resumeAfterHold = false

    // The lock-screen details setting as last read from [Dependencies.lockScreenDetailsUpdates];
    // false (hidden) until the persisted value arrives. Main thread only.
    private var lockScreenDetailsShown = false

    // The track whose metadata the player's current media item carries, for republishing it
    // when the lock-screen setting changes. Set with the media item, null once it is cleared.
    private var publishedTrack: TrackInfo? = null

    private var loadJob: Job? = null
    private var tickJob: Job? = null
    private var advanceJob: Job? = null

    // The hand-over wake lock held through [host] (see [PlaybackHost.setHandOverAwake]).
    private val handOverWake = HandOverWakeHold { host }

    init {
        // A track change (new key, or cleared) rebinds the picture: the previous track's
        // bubble loses it, the new track's bubble (if attached) gains it.
        scope.launch { _state.map { it?.key }.distinctUntilChanged().collect { bindSurface() } }
        // Start the background service whenever a track starts playing; it stops itself.
        scope.launch {
            _state.map { it?.phase == Phase.Playing }.distinctUntilChanged().collect { playing ->
                if (playing && host == null) hostPending = deps.startService?.invoke() == true
            }
        }
        // The notification's previous / next buttons follow the loaded track and its queue.
        scope.launch {
            combine(_state, _queue) { _, _ -> canSkipToNext to canSkipToPrevious }
                .distinctUntilChanged()
                .collect { forwarding?.refreshAvailableCommands() }
        }
        // Settings → Privacy → lock-screen details: republish the loaded track's metadata on
        // every change, so turning details off hides the playing track's title and cover at
        // once (and turning them back on restores them) without touching playback.
        deps.lockScreenDetailsUpdates?.let { updates ->
            scope.launch {
                updates.distinctUntilChanged().collect { shown ->
                    if (shown == lockScreenDetailsShown) return@collect
                    lockScreenDetailsShown = shown
                    republishMetadata()
                }
            }
        }
        deps.speeds?.let { prefs ->
            scope.launch {
                combine(prefs.speech, prefs.music) { speech, music -> PlaybackSpeeds(speech, music) }
                    .collect { speeds ->
                        _speeds.value = speeds
                        applySpeed()
                    }
            }
        }
    }

    /** Whether the session is playing sound right now (the service's task-removed rule). */
    val isPlaying: Boolean get() = _state.value?.phase == Phase.Playing

    /**
     * Tap handler for a play/pause button. Same track playing → pause; same track paused →
     * resume; anything else → stop whatever's playing and download-then-play [fileId]. A tap
     * while [Phase.Loading] cancels the load, so a stuck download never locks the button.
     */
    fun toggle(fileId: Int, durationSec: Int, track: TrackInfo? = null) =
        toggle(key = fileId, media = MediaSource.TdFile(fileId), durationSec = durationSec, track = track)

    /**
     * [toggle] for any [MediaSource]: [key] identifies the track in [state] (the fileId for a
     * [MediaSource.TdFile], [urlPlaybackKey] for a [MediaSource.Url]). A different key starts
     * from 0:00 (or a long track's saved position) and stops whatever was loaded — one
     * audible source app-wide.
     */
    fun toggle(key: Int, media: MediaSource, durationSec: Int, track: TrackInfo? = null) {
        userTouched()
        val current = _state.value
        when (toggleAction(current?.key, current?.phase, key)) {
            ToggleAction.Pause -> pause()
            ToggleAction.Resume -> {
                // A guest stream's CDN link rotates under the same post: resume (or reload
                // after an error) from the row's current URL, not the one first played.
                if (media is MediaSource.Url && activeSource is MediaSource.Url) activeSource = media
                resume()
            }
            ToggleAction.CancelLoad -> {
                stopInternal()
                _state.value = null
            }
            ToggleAction.Start -> {
                val entry = QueueEntry(key, media, durationSec * 1000L, track ?: TrackInfo("", null, TrackKind.Audio))
                // A track that is already queued (the next album member tapped in its post)
                // keeps the queue around it; anything else starts a queue of its own.
                val queued = _queue.value.indexOfKey(key)
                _queue.value = if (queued >= 0) _queue.value.moveTo(queued) else PlayQueue.single(entry)
                load(key, media, durationSec * 1000L, track, startPositionMs = null)
            }
        }
    }

    /**
     * "Play all" of a post with several audio files: queue [entries] in order and start
     * [start] — unless that track is already the loaded one, which only adopts the queue (a
     * second press never restarts what is playing). Needs no look-up: the album is known.
     */
    fun playAll(entries: List<QueueEntry>, start: Int = 0) {
        if (entries.isEmpty()) return
        userTouched()
        val queue = PlayQueue.of(entries, start)
        val first = queue.current ?: return
        _queue.value = queue
        val current = _state.value
        if (current?.key == first.key) {
            if (current.phase == Phase.Paused) resume()
            return
        }
        load(first.key, first.media, first.durationMs, first.track, startPositionMs = null)
    }

    /** Play the [upNextIndex]-th track of [upNext] (a tap in the sheet's list). */
    fun playUpNext(upNextIndex: Int) {
        userTouched()
        val queue = _queue.value
        val target = queue.index + 1 + upNextIndex
        val entry = queue.entries.getOrNull(target) ?: return
        _queue.value = queue.moveTo(target)
        load(entry.key, entry.media, entry.durationMs, entry.track, startPositionMs = null)
    }

    /** Toggle [repeatOne]. */
    fun toggleRepeatOne() {
        _repeatOne.update { !it }
    }

    /** The title of [ref]'s chat (the Now playing sheet's source line); `null` when unknown. */
    suspend fun sourceTitle(ref: MessageRef): String? = deps.chatTitle?.invoke(ref.chatId)

    /**
     * The reader opened the Now playing sheet: fill "Up next" with ONE look-up when nothing is
     * queued after the loaded track yet. User-initiated and on demand, like a next press.
     */
    fun loadUpNext() {
        if (_queue.value.next != null) return
        scope.launch { queueHolder.fetchNewer() }
    }

    /** Toggle play / pause of whatever is loaded — the mini-player's button. No-op when idle. */
    fun togglePlayPause() {
        userTouched()
        val current = _state.value ?: return
        when (current.phase) {
            Phase.Playing -> pause()
            Phase.Paused -> resume()
            Phase.Loading -> Unit
        }
    }

    /** Play the loaded track (notification / headset). */
    fun play() {
        userTouched()
        if (_state.value?.phase == Phase.Paused) resume()
    }

    /** Pause the loaded track (notification / headset). */
    fun pauseFromController() {
        userTouched()
        if (_state.value?.phase == Phase.Playing) pause()
    }

    /**
     * Seek the loaded track [key] to [positionMs]. Works while paused too (the next Play
     * continues from there) and after an error (the reload seeks there).
     */
    fun seekTo(key: Int, positionMs: Long) {
        val current = _state.value ?: return
        if (current.key != key || current.phase == Phase.Loading) return
        userTouched()
        val max = current.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
        val target = positionMs.coerceIn(0L, max)
        val active = player
        if (active != null && active.playbackState != Player.STATE_IDLE && current.error == null) {
            active.seekTo(target)
        }
        _state.update { it?.copy(positionMs = target) }
        persistPosition()
    }

    /** Seek the loaded track by [deltaMs] (skip back 10 s / forward 30 s). */
    fun seekBy(deltaMs: Long) {
        val current = _state.value ?: return
        val pos = player?.currentPosition?.takeIf { current.error == null } ?: current.positionMs
        seekTo(current.key, (pos + deltaMs).coerceAtLeast(0L))
    }

    /** The speed of [kind]'s bucket. */
    fun speedFor(kind: TrackKind?): Float = _speeds.value.of(kind.bucket)

    /** Step [kind]'s bucket to the next speed in [PLAYBACK_SPEEDS]. */
    fun cycleSpeed(kind: TrackKind?) = setSpeed(kind, nextPlaybackSpeed(speedFor(kind)))

    /** Set [kind]'s bucket to [speed]; applies to the loaded track when it is in that bucket. */
    fun setSpeed(kind: TrackKind?, speed: Float) {
        val bucket = kind.bucket
        _speeds.update { if (bucket == SpeedBucket.Speech) it.copy(speech = speed) else it.copy(music = speed) }
        applySpeed()
        deps.speeds?.let { prefs -> scope.launch { prefs.save(bucket, speed) } }
    }

    private fun applySpeed() {
        val active = player ?: return
        active.setPlaybackSpeed(speedFor(_state.value?.track?.kind))
    }

    /**
     * Where track [source] lasting [durationMs] would resume, in ms — also what an idle row
     * draws as its saved progress. `null` when nothing is saved or the track is too short.
     */
    suspend fun savedPositionMs(source: MessageRef, durationMs: Long): Long? {
        if (!isResumable(durationMs)) return null
        return deps.positions?.get(source.chatId, source.messageId)
    }

    /** A row showing [fileId]'s controls entered composition. Pair with [detachRow]. */
    fun attachRow(fileId: Int) {
        rowCounts[fileId] = (rowCounts[fileId] ?: 0) + 1
        mountedKeys.value = rowCounts.keys.toSet()
    }

    /** Whether a row showing track [key] is composed right now (main thread). */
    internal fun isRowMounted(key: Int): Boolean = key in rowCounts

    /** A row registered by [attachRow] left composition. */
    fun detachRow(fileId: Int) {
        val left = (rowCounts[fileId] ?: 0) - 1
        if (left > 0) rowCounts[fileId] = left else rowCounts.remove(fileId)
        mountedKeys.value = rowCounts.keys.toSet()
    }

    /**
     * Lend [view] to the session as the picture of track [key] (a round-video bubble while
     * that track is active). The last attached view of a key wins. Main thread only; pair
     * with [detachVideoSurface] from the same view's release.
     */
    fun attachVideoSurface(key: Int, view: TextureView) {
        surfaces.attach(key, view)
        bindSurface()
    }

    /**
     * Take back [view]. Clears the player's surface only when [view] is the bound one, and
     * then hands the picture to the previous view attached for the same track, if any.
     * Playback itself is untouched — without a surface the sound simply continues.
     */
    fun detachVideoSurface(view: TextureView) {
        surfaces.detach(view)
        bindSurface()
    }

    private fun bindSurface() {
        val active = player
        // No picture in the background: the bubble isn't visible, and a round note goes on
        // as sound only.
        // Nor while the player still holds the previous track's item: the new track's bubble
        // would show that track's last frame.
        val target = if (active == null || !appForeground || itemHeld) null else surfaces.surfaceFor(_state.value?.key)
        if (target === boundSurface) return
        boundSurface?.let { active?.clearVideoTextureView(it) }
        target?.let { active?.setVideoTextureView(it) }
        boundSurface = target
    }

    /** The background service started; it receives the current player (or `null`). */
    fun attachHost(playbackHost: PlaybackHost): Player? {
        host = playbackHost
        hostPending = false
        return forwarding
    }

    /** The background service stopped. */
    fun detachHost(playbackHost: PlaybackHost) {
        if (host === playbackHost) {
            host = null
            handOverWake.onHostDetached()
        }
        hostPending = false
    }

    private val hasHost: Boolean get() = host != null || hostPending

    /**
     * Download-then-play (or, for a URL, stream) [source] as track [key]. [startPositionMs]
     * is the position to start from; `null` = a fresh start (0:00, or a long track's saved
     * position). Shared by a fresh start in [toggle], auto-next and [resume] after an error.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun load(key: Int, source: MediaSource, durationMs: Long, track: TrackInfo?, startPositionMs: Long?) {
        val sameTrack = _state.value?.key == key
        persistPosition()
        if (hasHost && (player?.mediaItemCount ?: 0) > 0) holdItemForLoad(track) else stopInternal()
        if (!sameTrack) redownloadTried = false
        endedKey.value = null
        activeSource = source
        _state.value = Playback(
            key,
            Phase.Loading,
            positionMs = startPositionMs ?: 0L,
            durationMs = durationMs,
            track = track,
        )
        loadJob = scope.launch {
            val ref = track?.source
            val start = startPositionMs ?: run {
                if (track?.kind == TrackKind.Audio && ref != null) savedPositionMs(ref, durationMs) ?: 0L else 0L
            }
            if (start > 0L) _state.update { it?.copy(positionMs = start) }
            val uri = when (source) {
                is MediaSource.Url -> source.url.toUri()
                is MediaSource.TdFile -> cache.awaitLocalFile(source.fileId)?.let { Uri.fromFile(File(it)) }
            }
            // A newer tap may have superseded this track while the download was in flight.
            if (_state.value?.key != key) return@launch
            // The service stopped itself during a long download (its paused timeout) and the
            // app isn't visible: starting now would be sound nobody can stop.
            if (!appForeground && !hasHost) {
                stopInternal()
                _state.value = null
                return@launch
            }
            if (uri == null) {
                dropItem()
                fail(PlaybackError.Download)
                return@launch
            }
            val active = ensurePlayer()
            // Speech for voice notes and round videos, music otherwise; focus stays
            // ExoPlayer-managed.
            active.setAudioAttributes(
                when (track?.kind.bucket) {
                    SpeedBucket.Speech -> SPEECH_ATTRIBUTES
                    SpeedBucket.Music -> MUSIC_ATTRIBUTES
                },
                /* handleAudioFocus = */ true,
            )
            // A partial wake lock while playing, so the screen turning off doesn't stall the
            // decoder; the network variant keeps a guest stream's Wi-Fi awake too.
            active.setWakeMode(if (source is MediaSource.Url) C.WAKE_MODE_NETWORK else C.WAKE_MODE_LOCAL)
            // Session tracks play once: a pooled instance arrives reset to REPEAT_MODE_OFF,
            // set it anyway so a round note never loops with sound.
            active.repeatMode = Player.REPEAT_MODE_OFF
            active.setPlaybackSpeed(speedFor(track?.kind))
            // Uri.fromFile percent-encodes the path; a raw "file://$path" string broke on file
            // names containing '#' (parsed as a fragment) or '%' (parsed as an escape).
            active.setMediaItem(
                MediaItem.Builder()
                    .setUri(uri)
                    .setMediaMetadata(trackMediaMetadata(track, deps, cache, showLockScreenDetails()))
                    .build(),
            )
            publishedTrack = track
            itemHeld = false
            bindSurface()
            active.prepare()
            if (start > 0L) active.seekTo(start)
            active.playWhenReady = true
            _state.update { it?.copy(phase = Phase.Playing, error = null) }
            startTicker()
            markOpened(track)
        }
    }

    /** Park the loaded track as Paused with [error] and say so once. */
    private fun fail(error: PlaybackError) {
        tickJob?.cancel()
        _state.update { it?.copy(phase = Phase.Paused, error = error) }
        deps.reportError?.invoke(error)
    }

    /**
     * Hold the session while a fullscreen video page plays: a playing track pauses in place
     * (and resumes when the last hold is released, unless the user touched playback in
     * between); a track still downloading is cancelled so it can't start over the video once
     * its file lands. Returns the release function; releasing twice is a no-op.
     */
    fun holdForVideo(): () -> Unit {
        videoHolds++
        // A next-track lookup in flight would start sound over the video once it returns.
        advanceJob?.cancel()
        if (videoHolds == 1) {
            val current = _state.value
            when (current?.phase) {
                Phase.Playing -> {
                    pause()
                    resumeAfterHold = true
                }
                Phase.Loading -> {
                    stopInternal()
                    _state.value = null
                }
                Phase.Paused, null -> Unit
            }
        }
        var released = false
        return {
            if (!released) {
                released = true
                videoHolds = (videoHolds - 1).coerceAtLeast(0)
                if (videoHolds == 0 && resumeAfterHold) {
                    // Next main-loop turn: swiping from one video page to the next releases
                    // the old hold before the new page takes its own, and resuming in that
                    // gap would blip the audio. Never resume into the background.
                    scope.launch(Dispatchers.Main) {
                        if (videoHolds != 0 || !resumeAfterHold) return@launch
                        resumeAfterHold = false
                        val current = _state.value
                        if (appForeground && current?.phase == Phase.Paused && current.error == null) resume()
                    }
                }
            }
        }
    }

    /**
     * The app left the foreground (process lifecycle ON_STOP). A playing track keeps playing
     * through [PlaybackService]; without the service it pauses in place, as it always did. A
     * pending download-then-play is cancelled (it would start unseen) unless it is a hand-over
     * the service carries ([loadSurvivesBackground]), and a round video loses its picture
     * until the app returns.
     */
    fun onAppBackgrounded() {
        appForeground = false
        bindSurface()
        persistPosition()
        // Without a service nobody could stop a track a pending lookup would start unseen.
        if (!hasHost) advanceJob?.cancel()
        val current = _state.value ?: return
        when (current.phase) {
            Phase.Playing -> if (!hasHost) pause()
            Phase.Loading -> if (!loadSurvivesBackground(serviceRunning = hasHost, itemHeld = itemHeld)) {
                stopInternal()
                _state.value = null
            }
            Phase.Paused -> Unit
        }
    }

    /** The app is visible again (ON_START): give a round video its picture back. Never resumes. */
    fun onAppForegrounded() {
        appForeground = true
        bindSurface()
    }

    private fun userTouched() {
        resumeAfterHold = false
        advanceJob?.cancel()
    }

    private fun pause() {
        player?.playWhenReady = false
        tickJob?.cancel()
        val pos = player?.currentPosition?.coerceAtLeast(0L)
        _state.update { it?.copy(phase = Phase.Paused, positionMs = pos ?: it.positionMs) }
        persistPosition()
    }

    /**
     * ExoPlayer dropped `playWhenReady` itself (permanent focus loss, headphones unplugged,
     * end of media) — mirror it as Paused so the button offers Play again.
     */
    private fun onPlayerPaused() {
        val current = _state.value ?: return
        if (current.phase != Phase.Playing) return
        tickJob?.cancel()
        val pos = player?.currentPosition?.coerceAtLeast(0L) ?: current.positionMs
        _state.update { it?.copy(phase = Phase.Paused, positionMs = pos) }
        persistPosition()
    }

    /**
     * ExoPlayer set `playWhenReady` itself (or another caller of the same instance did) —
     * mirror it as Playing and restart the ticker, so the UI never shows Play over sound.
     * Ignored while Loading (the load path flips the phase itself) and on an IDLE player.
     */
    private fun onPlayerResumed() {
        val current = _state.value ?: return
        if (current.phase != Phase.Paused) return
        if (player?.playbackState == Player.STATE_IDLE) return
        endedKey.value = null
        _state.update { it?.copy(phase = Phase.Playing) }
        startTicker()
    }

    /**
     * The media is prepared: take the real duration from the container, replacing the
     * caller's estimate (TDLib's rounded seconds, or 0 for a guest stream).
     */
    private fun onPlayerReady() {
        val duration = player?.duration ?: return
        if (duration == C.TIME_UNSET || duration <= 0L) return
        _state.update { it?.copy(durationMs = duration) }
    }

    private fun resume() {
        val current = _state.value ?: return
        endedKey.value = null
        val active = player
        // IDLE with a loaded track = a player error parked it (see [onPlayerFailed]), and a
        // failed download never prepared one. Flipping playWhenReady alone would leave it
        // silent; reload through the download path instead, which also waits out a
        // re-download after invalidation.
        if (current.error != null || active == null || active.playbackState == Player.STATE_IDLE) {
            val source = activeSource ?: MediaSource.TdFile(current.key)
            load(current.key, source, current.durationMs, current.track, current.positionMs)
            return
        }
        active.playWhenReady = true
        _state.update { it?.copy(phase = Phase.Playing) }
        startTicker()
    }

    /**
     * ExoPlayer failed and went IDLE (it keeps `playWhenReady`, so without this the UI
     * showed "playing" at a frozen position forever). Parks the track as Paused at the last
     * position and acts on [failureAction]: a vanished cached file is invalidated and
     * reloaded once silently; anything else shows its error.
     */
    private fun onPlayerFailed(error: PlaybackException) {
        val current = _state.value ?: return
        tickJob?.cancel()
        val pos = player?.currentPosition?.coerceAtLeast(0L) ?: current.positionMs
        _state.update { it?.copy(phase = Phase.Paused, positionMs = pos) }
        // After the state flip, so the listener's onPlayerPaused sees Paused and no-ops.
        player?.playWhenReady = false
        val source = activeSource
        if (source is MediaSource.Url) source.onStale?.invoke(source.url)
        val action = failureAction(
            isUrl = source is MediaSource.Url,
            errorCode = error.errorCode,
            redownloadTried = redownloadTried,
        )
        when (action) {
            FailureAction.Redownload -> {
                redownloadTried = true
                (source as? MediaSource.TdFile)?.let { cache.invalidate(it.fileId, DownloadPriority.Foreground) }
                load(current.key, source ?: MediaSource.TdFile(current.key), current.durationMs, current.track, pos)
            }
            is FailureAction.Show -> fail(action.error)
        }
    }

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        // Audio-capable (not muted) — this is the one place the app streams sound.
        val created = pool.acquire(muted = false)
        val listener = object : Player.Listener {
            // While a load is pending the player can only be reporting on the held item of an
            // earlier track ([holdItemForLoad]): its duration, end or error isn't this track's.
            private val loading get() = _state.value?.phase == Phase.Loading

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (loading) return
                when (playbackState) {
                    Player.STATE_ENDED -> onTrackEnded()
                    Player.STATE_READY -> onPlayerReady()
                    else -> Unit
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (playWhenReady) onPlayerResumed() else onPlayerPaused()
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!loading) onPlayerFailed(error)
            }
        }
        created.addListener(listener)
        player = created
        playerListener = listener
        val wrapped = SessionForwardingPlayer(created, this)
        forwarding = wrapped
        host?.onPlayerChanged(wrapped)
        return created
    }

    private fun onTrackEnded() {
        tickJob?.cancel()
        val ended = _state.value
        val canCarrySound = videoHolds == 0 && (appForeground || hasHost)
        val endedTrack = ended?.track
        if (_repeatOne.value && endedTrack?.kind == TrackKind.Audio && canCarrySound) {
            // Repeat one: straight back to the start, still playing. The resume point goes —
            // the track was heard to its end.
            endedTrack.source?.let { deps.positions?.remove(it.chatId, it.messageId) }
            player?.let {
                it.seekTo(0)
                it.playWhenReady = true
            }
            _state.update { it?.copy(positionMs = 0L, phase = Phase.Playing) }
            startTicker()
            return
        }
        // Park at the start so the next tap replays from the beginning (Telegram's behaviour).
        player?.let {
            it.playWhenReady = false
            it.seekTo(0)
        }
        _state.update { it?.copy(phase = Phase.Paused, positionMs = 0L) }
        endedKey.value = ended?.key
        val ref = ended?.track?.source
        if (ref != null) deps.positions?.remove(ref.chatId, ref.messageId)
        val advance = shouldAutoAdvance(
            hasQueuedNext = _queue.value.next != null,
            hasSource = ref != null,
            isComment = ref?.isComment == true,
            hasQueue = deps.queue != null,
            videoHeld = videoHolds > 0,
            foreground = appForeground,
            serviceRunning = hasHost,
        )
        if (advance && ended != null) advanceFrom(ended, requireIdleAtEnd = true)
    }

    /**
     * "Next" (strip, sheet, notification, headset): the next queued track, or — when the queue
     * has none yet — the same look-up as auto-next, on demand. Presses while a hand-over is in
     * flight are ignored — one look-up at a time.
     */
    fun skipToNext() {
        if (advanceJob?.isActive == true) return
        resumeAfterHold = false
        val current = _state.value ?: return
        advanceFrom(current, requireIdleAtEnd = false)
    }

    /** Whether "next" can do anything for the loaded track (the notification's next button). */
    val canSkipToNext: Boolean get() = _state.value != null && queueHolder.canNext()

    /** Whether "previous" can go to another track (otherwise it only restarts the loaded one). */
    val canSkipToPrevious: Boolean get() = _state.value != null && queueHolder.canPrevious()

    /**
     * "Previous" (strip, sheet, notification, headset): past the first 3 s restart the track,
     * else play the one before it — from the queue, or after ONE look-up of the older window —
     * and restart when there is none ([previousAction]).
     */
    fun skipToPrevious() {
        if (advanceJob?.isActive == true) return
        resumeAfterHold = false
        val current = _state.value ?: return
        if (current.phase == Phase.Loading) return
        val position = player?.currentPosition?.takeIf { current.error == null } ?: current.positionMs
        val queue = _queue.value
        val canLookup = queueHolder.canLookupOlder() && !deps.floodGateArmed()
        when (previousAction(position, hasCachedPrevious = queue.previous != null, canLookupOlder = canLookup)) {
            PreviousAction.Restart -> seekTo(current.key, 0L)
            PreviousAction.PlayCached -> playQueuedAt(queue.index - 1)
            PreviousAction.LookupOlder -> {
                advanceJob = scope.launch {
                    queueHolder.fetchOlder()
                    val now = _queue.value
                    if (!mayHandOver(current.key, requireIdleAtEnd = false) || now.current?.key != current.key) return@launch
                    if (now.previous != null) playQueuedAt(now.index - 1) else seekTo(current.key, 0L)
                }
            }
        }
    }

    private fun playQueuedAt(index: Int) {
        val queue = _queue.value
        val entry = queue.entries.getOrNull(index) ?: return
        _queue.value = queue.moveTo(index)
        load(entry.key, entry.media, entry.durationMs, entry.track, startPositionMs = null)
    }

    private fun advanceFrom(from: Playback, requireIdleAtEnd: Boolean) {
        advanceJob?.cancel()
        // The CPU stays awake from here until the next track is playing (its load job
        // ends after `playWhenReady = true`, when ExoPlayer's own wake lock has taken
        // over), fails, or the hand-over is abandoned / superseded / cleared.
        val wake = handOverWake.hold()
        var handedToLoad = false
        advanceJob = scope.launch {
            // The cached window already has the next track: no request.
            if (_queue.value.next == null) queueHolder.fetchNewer()
            val queue = _queue.value
            if (!mayHandOver(from.key, requireIdleAtEnd) || queue.current?.key != from.key || queue.next == null) return@launch
            playQueuedAt(queue.index + 1)
            loadJob?.let { load ->
                handedToLoad = true
                load.invokeOnCompletion { handOverWake.release(wake) }
            }
        }.also { job -> job.invokeOnCompletion { if (!handedToLoad) handOverWake.release(wake) } }
    }

    /**
     * [shouldStartNext] on the session as it is now. The preconditions are re-read after a
     * look-up: meanwhile the user may have replayed, cleared or switched tracks, a fullscreen
     * video may have taken over, or the app may have gone to the background with no service.
     */
    private fun mayHandOver(fromKey: Int, requireIdleAtEnd: Boolean): Boolean {
        val now = _state.value
        return shouldStartNext(
            fromKey = fromKey,
            nowKey = now?.key,
            nowPhase = now?.phase,
            nowPositionMs = now?.positionMs ?: 0L,
            requireIdleAtEnd = requireIdleAtEnd,
            videoHeld = videoHolds > 0,
            foreground = appForeground,
            serviceRunning = hasHost,
        )
    }

    private fun markOpened(track: TrackInfo?) {
        val ref = track?.source ?: return
        if (track.kind == TrackKind.Audio) return
        val key = ref.key
        if (key in _opened.value) return
        _opened.update { it.adding(key) }
        deps.openContent?.let { open -> scope.launch { open(ref) } }
    }

    /** Remember a long track's position (see [PlaybackPositionStore] for the rules). */
    private fun persistPosition() {
        val store = deps.positions ?: return
        val current = _state.value ?: return
        val track = current.track ?: return
        val ref = track.source ?: return
        if (track.kind != TrackKind.Audio || current.phase == Phase.Loading) return
        val pos = player?.currentPosition?.takeIf { current.error == null && current.phase == Phase.Playing }
            ?: current.positionMs
        store.save(ref.chatId, ref.messageId, pos, current.durationMs)
    }

    private fun startTicker() {
        tickJob?.cancel()
        tickJob = scope.launch {
            var ticks = 0
            while (true) {
                val p = player ?: break
                val pos = p.currentPosition.coerceAtLeast(0L)
                _state.update { it?.copy(positionMs = pos) }
                if (++ticks % PERSIST_EVERY_TICKS == 0) persistPosition()
                delay(POSITION_TICK_MS)
            }
        }
    }

    private fun stopInternal() {
        loadJob?.cancel()
        tickJob?.cancel()
        dropItem()
    }

    /** Leave the player IDLE and empty; media3 then takes the service out of the foreground. */
    private fun dropItem() {
        publishedTrack = null
        itemHeld = false
        player?.let {
            it.stop()
            it.clearMediaItems()
        }
    }

    /**
     * Start loading [track] while the service is attached: pause the player but keep its
     * current item until the next file is on disk. media3 removes the notification and calls
     * `stopForeground` as soon as the session's timeline is empty, and Android 12+ refuses to
     * enter the foreground again from the background — a hand-over with the screen off would
     * play on unprotected, or not at all. The item already carries the next track's metadata,
     * so the lock screen names the track being loaded.
     */
    private fun holdItemForLoad(track: TrackInfo?) {
        loadJob?.cancel()
        tickJob?.cancel()
        player?.playWhenReady = false
        itemHeld = true
        publishedTrack = track ?: publishedTrack
        republishMetadata()
    }

    /** Whether lock-screen metadata may carry the track's title and cover (Settings → Privacy). */
    private fun showLockScreenDetails(): Boolean =
        if (deps.lockScreenDetailsUpdates != null) lockScreenDetailsShown else deps.lockScreenDetails()

    /**
     * Rebuild the current media item's metadata for the lock-screen setting now in force.
     * `replaceMediaItem` with the same URI (same local configuration) is applied in place by
     * ExoPlayer — the progressive source accepts the update without being re-created — so
     * playback, buffer and position are untouched; the media session sees a metadata change
     * through the forwarding player's listener and refreshes the notification / lock screen.
     */
    private fun republishMetadata() {
        val p = player ?: return
        val item = p.currentMediaItem ?: return
        val track = publishedTrack ?: return
        val updated = item.buildUpon()
            .setMediaMetadata(trackMediaMetadata(track, deps, cache, showLockScreenDetails()))
            .build()
        p.replaceMediaItem(p.currentMediaItemIndex, updated)
    }

    /**
     * Stop playback and release the pooled player. Idempotent. Used by the mini-player's
     * close button, the notification's dismiss / stop and [endSession]. The background
     * service is told first (it drops its media session and stops itself), then the
     * session's listener is detached — the pooled instance goes on to other audible callers
     * (fullscreen video), whose end / pause events must not reach this session.
     */
    fun clear() = clearInternal(persist = true)

    /**
     * [clear] on the next main-loop turn — for a media-session command (Stop), so the service
     * doesn't release its session from inside that session's own command dispatch.
     */
    fun clearSoon() {
        scope.launch(Dispatchers.Main) { clear() }
    }

    private fun clearInternal(persist: Boolean) {
        userTouched()
        if (persist) persistPosition()
        stopInternal()
        hostPending = false
        host?.onPlayerChanged(null)
        forwarding = null
        // Hand back the borrowed surface before the instance goes to other pool callers.
        boundSurface?.let { player?.clearVideoTextureView(it) }
        boundSurface = null
        activeSource = null
        player?.let { p ->
            playerListener?.let { p.removeListener(it) }
            pool.release(p, muted = false)
        }
        player = null
        playerListener = null
        endedKey.value = null
        _queue.value = PlayQueue.EMPTY
        _state.value = null
    }

    /**
     * Logout: [clear] without saving the playing track's position (the store was just wiped
     * for this account) plus the account's listened marks. Speeds are a preference and stay.
     */
    fun endSession() {
        clearInternal(persist = false)
        _opened.value = persistentSetOf()
        _repeatOne.value = false
    }

    private companion object {
        // 200 ms keeps the elapsed-time readout and progress bar visibly live without
        // waking the main thread more often than a user can perceive.
        const val POSITION_TICK_MS = 200L

        // Save a long track's position every ~5 s of playback, besides pause / seek / switch.
        const val PERSIST_EVERY_TICKS = 25

        // A next-track lookup that takes longer is dropped: starting a track that late
        // would surprise the reader.
        const val QUEUE_LOOKUP_TIMEOUT_MS = 5_000L

        val SPEECH_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()

        val MUSIC_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
    }
}

/**
 * Lock-screen / notification metadata of [track]. With details off (Settings → Privacy) only the
 * app name and the kind of recording; the artwork only from a file already on disk — never a
 * URL, which media3's bitmap loader would fetch around the app's proxy.
 */
internal fun trackMediaMetadata(
    track: AudioPlaybackSession.TrackInfo?,
    deps: AudioPlaybackSession.Dependencies,
    cache: MediaCache,
    showDetails: Boolean = deps.lockScreenDetails(),
): MediaMetadata {
    val kind = track?.kind ?: AudioPlaybackSession.TrackKind.Audio
    val label = deps.kindLabel(kind)
    val builder = MediaMetadata.Builder()
    if (!showDetails) {
        return builder.setTitle(label).setArtist(deps.appName).build()
    }
    val isAudio = kind == AudioPlaybackSession.TrackKind.Audio
    builder.setTitle(if (isAudio) track?.title?.takeIf { it.isNotBlank() } ?: label else label)
    builder.setArtist(track?.performer?.takeIf { it.isNotBlank() && isAudio } ?: deps.appName)
    val artworkPath = track?.artwork?.fileId?.let { id -> (cache.observe(id).value as? MediaState.Ready)?.path }
    if (!artworkPath.isNullOrEmpty()) builder.setArtworkUri(Uri.fromFile(File(artworkPath)))
    return builder.build()
}

/**
 * Download [fileId] (foreground priority) and return its local path, or `null` when the download
 * ended without a file (failed / cancelled).
 */
internal suspend fun MediaCache.awaitLocalFile(fileId: Int): String? {
    // A track whose last download failed or was cancelled restarts it; anything else
    // (idle, in flight, on disk) just ensures.
    val previous = observe(fileId).value
    if (previous is MediaState.Failed || previous is MediaState.Paused) {
        retry(fileId, DownloadPriority.Foreground)
    } else {
        ensure(fileId, DownloadPriority.Foreground)
    }
    // Suspend until the file lands on disk (Ready with a non-empty path) or the download
    // ends without it (failed / cancelled) — waiting on Ready alone left the track stuck
    // in Loading forever after a failed download.
    val outcome = observe(fileId).first { st ->
        (st is MediaState.Ready && st.path.isNotEmpty()) || st is MediaState.Failed || st is MediaState.Paused
    }
    return (outcome as? MediaState.Ready)?.path
}

/** Speed preference bucket: speech (voice, round video) vs music (audio tracks). */
enum class SpeedBucket { Speech, Music }

/** The bucket of a track kind; an unknown kind counts as music. */
val AudioPlaybackSession.TrackKind?.bucket: SpeedBucket
    get() = when (this) {
        AudioPlaybackSession.TrackKind.Voice, AudioPlaybackSession.TrackKind.VideoNote -> SpeedBucket.Speech
        AudioPlaybackSession.TrackKind.Audio, null -> SpeedBucket.Music
    }

/** Speeds the speed chip's tap cycles through, in order. ExoPlayer keeps pitch natural on change. */
internal val PLAYBACK_SPEEDS: List<Float> = listOf(1f, 1.5f, 2f)

/** Speeds the speed chip's long-press picker offers, slowest first. */
internal val PLAYBACK_PICKER_SPEEDS: List<Float> = listOf(0.5f, 1f, 1.25f, 1.5f, 1.75f, 2f)

/**
 * The speed after [current] in the tap cycle [PLAYBACK_SPEEDS]: the next step above it,
 * wrapping from the fastest back to 1×. A speed picked off the cycle (1.25× from the
 * picker) steps up to the next cycle value (1.5×) instead of jumping back to 1×.
 */
internal fun nextPlaybackSpeed(current: Float): Float =
    PLAYBACK_SPEEDS.firstOrNull { it > current + SPEED_EPSILON } ?: PLAYBACK_SPEEDS.first()

/** Locale-aware number part of the speed label: `1`, `1.5` (`1,5` in uk / de), `2`. */
internal fun formatPlaybackSpeed(speed: Float, locale: Locale): String =
    NumberFormat.getNumberInstance(locale).apply {
        minimumFractionDigits = 0
        maximumFractionDigits = 2
    }.format(speed.toDouble())

/** What a tap on a track's play control does, given the session's loaded track. */
internal enum class ToggleAction { Pause, Resume, CancelLoad, Start }

/**
 * [AudioPlaybackSession.toggle]'s decision: the loaded track ([activeKey], [phase]) tapped
 * again pauses / resumes / cancels its load; any other [key] — a voice note while a round
 * video plays, or the reverse — starts fresh, which stops the loaded track.
 */
internal fun toggleAction(activeKey: Int?, phase: AudioPlaybackSession.Phase?, key: Int): ToggleAction =
    if (activeKey == null || activeKey != key || phase == null) {
        ToggleAction.Start
    } else {
        when (phase) {
            AudioPlaybackSession.Phase.Playing -> ToggleAction.Pause
            AudioPlaybackSession.Phase.Paused -> ToggleAction.Resume
            AudioPlaybackSession.Phase.Loading -> ToggleAction.CancelLoad
        }
    }

/**
 * Session key of a URL track (guest mode). Always negative — TDLib fileIds are positive —
 * so a URL track can never be mistaken for a file track.
 */
internal fun urlPlaybackKey(url: String): Int = url.hashCode() or Int.MIN_VALUE

/**
 * Session key of a guest post's URL track, from the post's identity (see
 * `GuestTrackId`). Negative like [urlPlaybackKey], so it never meets a TDLib fileId.
 */
internal fun guestPlaybackKey(chatId: Long, messageId: Long): Int =
    (chatId * 1_000_003L xor messageId).hashCode() or Int.MIN_VALUE

/** Mini-player visibility rule: a track is loaded and none of its rows is composed. */
internal fun isMiniPlayerNeeded(activeKey: Int?, mountedKeys: Set<Int>): Boolean =
    activeKey != null && activeKey !in mountedKeys

/** The app-level surface that carries a loaded track whose rows are all off screen. */
internal enum class PlaybackOverlay { None, MiniPlayer, FloatingVideoNote }

/**
 * [isMiniPlayerNeeded], split by kind: a round video goes to the floating round (its picture
 * stays live and it carries its own controls), everything else to the mini-player strip. A
 * round video that [ended] (parked at 0:00 after playing through) shows neither — Telegram
 * hides its round at the end; the bubble shows the parked note when scrolled back.
 */
internal fun playbackOverlay(
    activeKey: Int?,
    kind: AudioPlaybackSession.TrackKind?,
    mountedKeys: Set<Int>,
    ended: Boolean = false,
): PlaybackOverlay = when {
    !isMiniPlayerNeeded(activeKey, mountedKeys) -> PlaybackOverlay.None
    kind == AudioPlaybackSession.TrackKind.VideoNote ->
        if (ended) PlaybackOverlay.None else PlaybackOverlay.FloatingVideoNote
    else -> PlaybackOverlay.MiniPlayer
}

/**
 * Whether a track that just ended on its own should hand over to the next one: the queue
 * already holds a next track ([hasQueuedNext], e.g. "Play all" of an album), or it has a
 * channel-post source (not a comment, whose thread isn't known) and a queue is wired; no
 * fullscreen video holds the session, and the app is visible or the background service is
 * running — never a silent advance nobody can stop.
 */
internal fun shouldAutoAdvance(
    hasSource: Boolean,
    isComment: Boolean,
    hasQueue: Boolean,
    videoHeld: Boolean,
    foreground: Boolean,
    serviceRunning: Boolean,
    hasQueuedNext: Boolean = false,
): Boolean = (hasQueuedNext || (hasSource && !isComment && hasQueue)) && !videoHeld && (foreground || serviceRunning)

/**
 * Whether a next track found by a lookup that started from track [fromKey] should start now.
 * Re-checked when the lookup returns, since it may take seconds: the loaded track must still
 * be [fromKey] (and, for auto-next, still parked at its start after ending), no fullscreen
 * video may hold the session, and the app must be visible or the background service running.
 */
internal fun shouldStartNext(
    fromKey: Int,
    nowKey: Int?,
    nowPhase: AudioPlaybackSession.Phase?,
    nowPositionMs: Long,
    requireIdleAtEnd: Boolean,
    videoHeld: Boolean,
    foreground: Boolean,
    serviceRunning: Boolean,
): Boolean {
    if (nowKey != fromKey) return false
    if (requireIdleAtEnd && (nowPhase != AudioPlaybackSession.Phase.Paused || nowPositionMs != 0L)) return false
    return !videoHeld && (foreground || serviceRunning)
}

/**
 * Whether a pending download-then-play goes on when the app leaves the foreground: only a
 * hand-over the service can carry — it runs, and the player still holds an item ([itemHeld]),
 * so its notification (and with it the way to stop the next track) is up. Anything else would
 * start sound unseen.
 */
internal fun loadSurvivesBackground(serviceRunning: Boolean, itemHeld: Boolean): Boolean = serviceRunning && itemHeld

/** What the session does about a player error. */
internal sealed interface FailureAction {
    /** The cached file vanished: invalidate it and download again, silently, once. */
    data object Redownload : FailureAction

    /** Show [error] on the controls and post it once. */
    data class Show(val error: AudioPlaybackSession.PlaybackError) : FailureAction
}

/**
 * [AudioPlaybackSession]'s reaction to a player error [errorCode]: a guest stream's I/O error
 * is a download problem (an expired link is reported for refresh on the side); a TDLib file
 * that is gone or unreadable is re-downloaded once, then reported as a download problem;
 * anything else (parsing, decoding, renderer) is a decode problem.
 */
internal fun failureAction(isUrl: Boolean, errorCode: Int, redownloadTried: Boolean): FailureAction {
    val io = errorCode in IO_ERROR_CODES
    return when {
        isUrl -> FailureAction.Show(
            if (io) AudioPlaybackSession.PlaybackError.Download else AudioPlaybackSession.PlaybackError.Decode,
        )
        errorCode in FILE_GONE_ERRORS && !redownloadTried -> FailureAction.Redownload
        io -> FailureAction.Show(AudioPlaybackSession.PlaybackError.Download)
        else -> FailureAction.Show(AudioPlaybackSession.PlaybackError.Decode)
    }
}

/** Player errors meaning the cached file is gone or unreadable, not a decoder problem. */
private val FILE_GONE_ERRORS = setOf(
    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
    PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
)

/** media3 groups every input / output error code in the 2xxx range. */
private val IO_ERROR_CODES = 2000..2999

private const val SPEED_EPSILON = 0.01f
