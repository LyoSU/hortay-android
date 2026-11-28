package dev.lyo.hortay.ui.media

import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player

/**
 * The session's player as the outside world (lock screen, notification, headset, Bluetooth,
 * Wear / Auto controllers) sees it through [PlaybackService]'s media session.
 *
 * Every transport command is routed back into [AudioPlaybackSession] instead of straight to
 * ExoPlayer, so the session's state machine stays the one owner: Play after an error reloads
 * the track through the download path, pause persists a long track's position, "next" and
 * "previous" walk the session's queue (looking up a window on demand when it runs out;
 * previous restarts the track past its first 3 s), Stop (also sent when the paused
 * notification is swiped away) clears the session and with it the service. Only play / pause,
 * seeking inside the track, previous, next and stop are offered — no playlist editing, no
 * repeat / shuffle, no speed or volume from outside (the speed is the reader's per-bucket
 * preference, repeat-one lives in the Now playing sheet).
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class SessionForwardingPlayer(
    player: Player,
    private val session: AudioPlaybackSession,
) : ForwardingPlayer(player) {

    override fun play() = session.play()

    override fun pause() = session.pauseFromController()

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (playWhenReady) session.play() else session.pauseFromController()
    }

    // media3's play-button handling prepares an IDLE player before play(); the session's
    // play() reloads an errored track itself, so a bare prepare would only replay the error.
    override fun prepare() = Unit

    override fun seekTo(positionMs: Long) {
        session.state.value?.key?.let { session.seekTo(it, positionMs) }
    }

    override fun seekTo(mediaItemIndex: Int, positionMs: Long) = seekTo(positionMs)

    override fun seekToNext() = session.skipToNext()

    override fun seekToNextMediaItem() = session.skipToNext()

    override fun hasNextMediaItem(): Boolean = session.canSkipToNext

    override fun seekToPrevious() = session.skipToPrevious()

    override fun seekToPreviousMediaItem() = session.skipToPrevious()

    override fun hasPreviousMediaItem(): Boolean = session.canSkipToPrevious

    // Posted: Stop clears the session, which makes the service release this player's media
    // session — not from inside that session's own command dispatch.
    override fun stop() = session.clearSoon()

    // Listeners are wrapped so the media session hears THIS player's restricted command set,
    // never the wrapped ExoPlayer's full one, and hears again when previous / next come or go.
    private val wrappers = LinkedHashMap<Player.Listener, CommandFilteringListener>()
    private var lastCommands: Player.Commands? = null

    override fun addListener(listener: Player.Listener) {
        val wrapper = CommandFilteringListener(listener)
        wrappers[listener] = wrapper
        super.addListener(wrapper)
    }

    override fun removeListener(listener: Player.Listener) {
        val wrapper = wrappers.remove(listener) ?: return
        super.removeListener(wrapper)
    }

    /** The loaded track changed whether previous / next are possible: tell the media session. */
    fun refreshAvailableCommands() {
        val commands = getAvailableCommands()
        if (commands == lastCommands) return
        lastCommands = commands
        wrappers.values.toList().forEach { it.delegate.onAvailableCommandsChanged(commands) }
    }

    /**
     * Forwards EVERY callback explicitly. Tried `Player.Listener by delegate` first: Kotlin
     * interface delegation does not generate forwarders for Java `default` methods, and every
     * [Player.Listener] method is one — the compiled class carried only the one override, so
     * the media session never heard a state change and the notification sat on a buffering
     * spinner while the track played. Keep this list in step with [Player.Listener].
     */
    @Suppress("DEPRECATION", "TooManyFunctions")
    private inner class CommandFilteringListener(val delegate: Player.Listener) : Player.Listener {
        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
            val commands = getAvailableCommands()
            lastCommands = commands
            delegate.onAvailableCommandsChanged(commands)
        }

        override fun onEvents(player: Player, events: Player.Events) =
            delegate.onEvents(this@SessionForwardingPlayer, events)
        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) =
            delegate.onTimelineChanged(timeline, reason)
        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) =
            delegate.onMediaItemTransition(mediaItem, reason)
        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) = delegate.onTracksChanged(tracks)
        override fun onMediaMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) =
            delegate.onMediaMetadataChanged(mediaMetadata)
        override fun onPlaylistMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) =
            delegate.onPlaylistMetadataChanged(mediaMetadata)
        override fun onIsLoadingChanged(isLoading: Boolean) = delegate.onIsLoadingChanged(isLoading)
        override fun onLoadingChanged(isLoading: Boolean) = delegate.onLoadingChanged(isLoading)
        override fun onTrackSelectionParametersChanged(parameters: androidx.media3.common.TrackSelectionParameters) =
            delegate.onTrackSelectionParametersChanged(parameters)
        override fun onPlayerStateChanged(playWhenReady: Boolean, playbackState: Int) =
            delegate.onPlayerStateChanged(playWhenReady, playbackState)
        override fun onPlaybackStateChanged(playbackState: Int) = delegate.onPlaybackStateChanged(playbackState)
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) =
            delegate.onPlayWhenReadyChanged(playWhenReady, reason)
        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) =
            delegate.onPlaybackSuppressionReasonChanged(playbackSuppressionReason)
        override fun onIsPlayingChanged(isPlaying: Boolean) = delegate.onIsPlayingChanged(isPlaying)
        override fun onRepeatModeChanged(repeatMode: Int) = delegate.onRepeatModeChanged(repeatMode)
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) =
            delegate.onShuffleModeEnabledChanged(shuffleModeEnabled)
        override fun onPlayerError(error: androidx.media3.common.PlaybackException) = delegate.onPlayerError(error)
        override fun onPlayerErrorChanged(error: androidx.media3.common.PlaybackException?) =
            delegate.onPlayerErrorChanged(error)
        override fun onPositionDiscontinuity(reason: Int) = delegate.onPositionDiscontinuity(reason)
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) = delegate.onPositionDiscontinuity(oldPosition, newPosition, reason)
        override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) =
            delegate.onPlaybackParametersChanged(playbackParameters)
        override fun onSeekBackIncrementChanged(seekBackIncrementMs: Long) =
            delegate.onSeekBackIncrementChanged(seekBackIncrementMs)
        override fun onSeekForwardIncrementChanged(seekForwardIncrementMs: Long) =
            delegate.onSeekForwardIncrementChanged(seekForwardIncrementMs)
        override fun onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs: Long) =
            delegate.onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs)
        override fun onAudioSessionIdChanged(audioSessionId: Int) = delegate.onAudioSessionIdChanged(audioSessionId)
        override fun onAudioAttributesChanged(audioAttributes: androidx.media3.common.AudioAttributes) =
            delegate.onAudioAttributesChanged(audioAttributes)
        override fun onVolumeChanged(volume: Float) = delegate.onVolumeChanged(volume)
        override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) =
            delegate.onSkipSilenceEnabledChanged(skipSilenceEnabled)
        override fun onDeviceInfoChanged(deviceInfo: androidx.media3.common.DeviceInfo) =
            delegate.onDeviceInfoChanged(deviceInfo)
        override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) = delegate.onDeviceVolumeChanged(volume, muted)
        override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) =
            delegate.onVideoSizeChanged(videoSize)
        override fun onSurfaceSizeChanged(width: Int, height: Int) = delegate.onSurfaceSizeChanged(width, height)
        override fun onRenderedFirstFrame() = delegate.onRenderedFirstFrame()
        override fun onCues(cues: List<androidx.media3.common.text.Cue>) = delegate.onCues(cues)
        override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) = delegate.onCues(cueGroup)
        override fun onMetadata(metadata: androidx.media3.common.Metadata) = delegate.onMetadata(metadata)
    }

    override fun getAvailableCommands(): Player.Commands {
        val builder = Player.Commands.Builder()
        super.getAvailableCommands().let { wrapped ->
            for (command in OFFERED_COMMANDS) if (wrapped.contains(command)) builder.add(command)
        }
        builder.add(Player.COMMAND_PLAY_PAUSE)
        builder.add(Player.COMMAND_STOP)
        if (session.canSkipToNext) {
            builder.add(Player.COMMAND_SEEK_TO_NEXT)
            builder.add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        }
        // Previous always works while a track is loaded — it restarts the track when there is
        // nothing before it; the media-item variant only when another track can follow.
        if (session.state.value != null) builder.add(Player.COMMAND_SEEK_TO_PREVIOUS)
        if (session.canSkipToPrevious) builder.add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
        return builder.build()
    }

    override fun isCommandAvailable(command: Int): Boolean = getAvailableCommands().contains(command)

    private companion object {
        /** Read / seek commands passed through as the underlying player reports them. */
        val OFFERED_COMMANDS = intArrayOf(
            Player.COMMAND_PREPARE,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_TIMELINE,
            Player.COMMAND_GET_METADATA,
            Player.COMMAND_GET_AUDIO_ATTRIBUTES,
            Player.COMMAND_GET_TRACKS,
        )
    }
}
