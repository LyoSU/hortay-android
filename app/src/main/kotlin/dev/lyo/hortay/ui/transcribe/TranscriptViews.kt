@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lyo.hortay.ui.transcribe

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.R
import dev.lyo.hortay.data.transcribe.FailReason
import dev.lyo.hortay.data.transcribe.TranscriptKey
import dev.lyo.hortay.data.transcribe.TranscriptSource
import dev.lyo.hortay.data.transcribe.TranscriptionRequest
import dev.lyo.hortay.data.transcribe.TranscriptionState
import dev.lyo.hortay.data.transcribe.UnavailableReason
import dev.lyo.hortay.data.transcribe.VoiceTranscription
import dev.lyo.hortay.ui.components.LocalContentProtected
import dev.lyo.hortay.ui.media.LocalGuestTrackId
import dev.lyo.hortay.ui.media.LocalPlaybackSource

/**
 * The transcription engine, provided by `MainActivity` around both modes (heavy singleton →
 * CompositionLocal, ARCHITECTURE.md "Compose"). Null hides every transcript control.
 */
val LocalVoiceTranscription = staticCompositionLocalOf<VoiceTranscription?> { null }

/** Opens Settings → Voice transcription (the speech-pack list); null hides the link. */
val LocalOpenTranscriptionSettings = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * One voice / round-video row's transcript: the request, the live state and whether the text
 * block is open. Shared by [TranscribeButton] (next to the duration) and [TranscriptBlock]
 * (under the waveform / bubble), which the row places independently.
 */
@Stable
class TranscriptHandle internal constructor(
    val request: TranscriptionRequest,
    private val engine: VoiceTranscription,
    stateSource: State<TranscriptionState>,
    expandedState: MutableState<Boolean>,
) {
    val state: TranscriptionState by stateSource
    var expanded: Boolean by expandedState
        private set

    /** Button tap: open (starting the work when nothing is there yet) or fold the block. */
    fun toggle() {
        if (expanded) {
            expanded = false
            return
        }
        expanded = true
        when (state) {
            TranscriptionState.Idle,
            is TranscriptionState.Failed,
            is TranscriptionState.Unavailable,
            -> {
                engine.reset(request.key)
                engine.start(request)
            }
            else -> Unit
        }
    }

    fun retry() {
        engine.reset(request.key)
        engine.start(request)
    }
}

/**
 * Builds the handle for the message around this row — [LocalPlaybackSource] in TDLib mode,
 * [LocalGuestTrackId] in guest mode — or null when there is nothing to transcribe with (no
 * engine, no message identity, or guest mode on a build without on-device recognition).
 */
@Composable
fun rememberTranscript(
    kind: TranscriptionRequest.Kind,
    durationSec: Int,
    fileId: Int?,
    remoteUrl: String?,
): TranscriptHandle? {
    val engine = LocalVoiceTranscription.current ?: return null
    val source = LocalPlaybackSource.current
    val guest = LocalGuestTrackId.current
    val key = when {
        source != null -> TranscriptKey(source.chatId, source.messageId)
        guest != null -> TranscriptKey(guest.chatId, guest.messageId)
        else -> return null
    }
    val telegramMessage = source != null && fileId != null
    if (!telegramMessage && !engine.onDeviceSupported) return null
    val request = remember(key, kind, durationSec, fileId, remoteUrl, telegramMessage) {
        TranscriptionRequest(
            key = key,
            kind = kind,
            durationSec = durationSec,
            fileId = fileId,
            remoteUrl = remoteUrl?.takeIf { fileId == null && it.isNotBlank() },
            telegramMessage = telegramMessage,
        )
    }
    val stateFlow = remember(engine, key) { engine.state(key) }
    val state = stateFlow.collectAsStateWithLifecycle(TranscriptionState.Idle)
    // Saveable so a transcript stays open across rotation; a cold start forgets it (the cache
    // is in memory only).
    val expanded = rememberSaveable(key.chatId, key.messageId) { mutableStateOf(false) }
    return remember(request, engine, state, expanded) {
        TranscriptHandle(request, engine, state, expanded)
    }
}

/**
 * The "→A" control next to a voice note's duration or under a round video. Quiet tile, 32 dp
 * tall touch-friendly via [heightIn]; shows a small ring while working.
 */
@Composable
fun TranscribeButton(handle: TranscriptHandle, modifier: Modifier = Modifier) {
    val working = handle.state is TranscriptionState.Working
    val label = stringResource(if (handle.expanded) R.string.transcribe_hide else R.string.transcribe_action)
    val busy = stringResource(R.string.transcribe_working)
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .heightIn(min = 28.dp)
            .widthIn(min = 36.dp)
            .clip(ButtonShape)
            .background(if (handle.expanded) scheme.secondaryContainer else scheme.surfaceContainerHighest)
            .clickable(onClickLabel = label, role = Role.Button) { handle.toggle() }
            .semantics {
                contentDescription = label
                if (working) stateDescription = busy
            }
            .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (working) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = scheme.onSurfaceVariant,
            )
        } else {
            Text(
                text = GLYPH,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (handle.expanded) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

/**
 * The transcript under the row, open while [TranscriptHandle.expanded]. Quiet surface (no
 * nested container: it sits inside the row's own block), selectable text (unless the chat
 * forbids saving, [LocalContentProtected]), the source in a
 * small label under it. Height animates only on the user's tap, through [AnimatedVisibility]
 * with the motion scheme's spatial spec — no `animateContentSize`.
 */
@Composable
fun TranscriptBlock(handle: TranscriptHandle, modifier: Modifier = Modifier) {
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<androidx.compose.ui.unit.IntSize>()
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    AnimatedVisibility(
        visible = handle.expanded,
        modifier = modifier,
        enter = expandVertically(spatial) + fadeIn(effects),
        exit = shrinkVertically(spatial) + fadeOut(effects),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TranscriptContent(handle)
        }
    }
}

@Composable
private fun TranscriptContent(handle: TranscriptHandle) {
    val scheme = MaterialTheme.colorScheme
    val body = MaterialTheme.typography.bodyMedium
    val meta = MaterialTheme.typography.labelSmall
    when (val s = handle.state) {
        TranscriptionState.Idle -> Unit
        is TranscriptionState.Working -> {
            if (!s.partial.isNullOrBlank()) {
                Text(text = s.partial, style = body, color = scheme.onSurfaceVariant)
            } else {
                Text(text = stringResource(R.string.transcribe_working), style = meta, color = scheme.onSurfaceVariant)
            }
            val p = s.progress
            if (p != null) {
                LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
        is TranscriptionState.Done -> {
            val transcript = @Composable { Text(text = s.text, style = body, color = scheme.onSurface) }
            if (LocalContentProtected.current) transcript() else SelectionContainer { transcript() }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(
                        when (s.source) {
                            TranscriptSource.Telegram -> R.string.transcribe_source_telegram
                            TranscriptSource.OnDevice -> R.string.transcribe_source_on_device
                        },
                    ),
                    style = meta,
                    color = scheme.onSurfaceVariant,
                )
                if (s.source == TranscriptSource.Telegram) TrialNote()
            }
        }
        is TranscriptionState.Unavailable -> {
            Text(
                text = stringResource(
                    when (s.reason) {
                        UnavailableReason.NoPack -> R.string.transcribe_no_pack
                        UnavailableReason.PremiumRequired -> R.string.transcribe_premium_required
                        UnavailableReason.TooLong -> R.string.transcribe_too_long
                    },
                ),
                style = body,
                color = scheme.onSurfaceVariant,
            )
            val openSettings = LocalOpenTranscriptionSettings.current
            val engine = LocalVoiceTranscription.current
            if (openSettings != null && engine?.onDeviceSupported == true && s.reason != UnavailableReason.TooLong) {
                TextButton(onClick = openSettings, modifier = Modifier.heightIn(min = 40.dp)) {
                    Text(stringResource(R.string.transcribe_open_settings))
                }
            }
        }
        is TranscriptionState.Failed -> {
            Text(
                text = stringResource(
                    when (s.reason) {
                        FailReason.Audio -> R.string.transcribe_failed_audio
                        FailReason.RateLimited -> R.string.transcribe_rate_limited
                        FailReason.NoSpeech -> R.string.transcribe_no_speech
                        FailReason.Other -> R.string.transcribe_failed
                    },
                ),
                style = body,
                color = scheme.onSurfaceVariant,
            )
            if (s.reason != FailReason.NoSpeech) {
                TextButton(onClick = handle::retry, modifier = Modifier.heightIn(min = 40.dp)) {
                    Text(stringResource(R.string.transcribe_retry))
                }
            }
        }
    }
}

@Composable
private fun TrialNote() {
    val trialFlow = LocalVoiceTranscription.current?.trial ?: return
    val trial by trialFlow.collectAsStateWithLifecycle()
    val t = trial ?: return
    if (t.weeklyCount <= 0) return
    Text(
        text = stringResource(R.string.meta_separator) + pluralStringResource(R.plurals.transcribe_trial_left, t.leftCount, t.leftCount),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Telegram's own glyph for "transcribe": an arrow into a letter. Not translated. */
private const val GLYPH = "→A"

private val ButtonShape = RoundedCornerShape(8.dp)
