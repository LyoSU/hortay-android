package dev.lyo.hortay.ui.timeline

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.lyo.hortay.R
import dev.lyo.hortay.data.FileAlbumItem
import dev.lyo.hortay.data.FormattedText
import dev.lyo.hortay.data.PostContent
import dev.lyo.hortay.ui.icons.Symbol
import dev.lyo.hortay.ui.media.AudioPlaybackSession
import dev.lyo.hortay.ui.media.LocalAudioPlaybackSession
import dev.lyo.hortay.ui.media.LocalGuestTrackId
import dev.lyo.hortay.ui.media.LocalMediaPassive
import dev.lyo.hortay.ui.media.QueueEntry
import dev.lyo.hortay.ui.media.LocalPlaybackSource
import dev.lyo.hortay.ui.theme.HortaySpacing
import kotlinx.collections.immutable.ImmutableList

/** Gap between two members of a file group — the files read as one list, not separate cards. */
private val FILE_ALBUM_GAP = 8.dp

/**
 * A media group of documents or audio tracks ([PostContent.FileAlbum]): every member in
 * posting order, stacked, each followed by its own caption — Telegram's layout, where a
 * bot's caption on the last file sits under that file. Each audio member is its own
 * [AudioBlock], so it plays independently through the shared inline audio player.
 *
 * [contentProtected] keeps document members on "open in Telegram" (see [DocumentBlock]).
 *
 * [translation] is the post's translated caption; it replaces the first captioned member's
 * caption, the one [PostContent.FileAlbum.captionPlain] leads with.
 *
 * Albums of two or more playable audio tracks — an artist's release posted as one group —
 * lead with a quiet "Play all" ([AlbumPlayAll]) that queues the tracks in order. Tapping one
 * track plays through too (the session's look-up finds the members that follow it); "Play all"
 * just starts from the first and needs no look-up. A plain text action, not a container
 * (ARCHITECTURE.md → Container budget).
 */
@Composable
internal fun FileAlbumBlock(
    content: PostContent.FileAlbum,
    captionLimit: Int,
    translation: FormattedText?,
    onOpenInSource: () -> Unit,
    contentProtected: Boolean = false,
) {
    val translatedId = remember(content) {
        content.items.firstOrNull { it.file.caption.text.isNotBlank() }?.messageId
    }
    // Each member is its own message: its audio row queues / resumes from its own id.
    val albumSource = LocalPlaybackSource.current
    val albumGuestId = LocalGuestTrackId.current
    if (!LocalMediaPassive.current) AlbumPlayAll(content.items, albumSource)
    content.items.forEachIndexed { index, item ->
        key(item.messageId) {
            val memberSource = remember(albumSource, item.messageId) { albumSource?.copy(messageId = item.messageId) }
            val memberGuestId = remember(albumGuestId, item.messageId) { albumGuestId?.copy(messageId = item.messageId) }
            CompositionLocalProvider(
                LocalPlaybackSource provides memberSource,
                LocalGuestTrackId provides memberGuestId,
            ) {
                if (index > 0) Spacer(Modifier.height(FILE_ALBUM_GAP))
                val itemTranslation = translation.takeIf { item.messageId == translatedId }
                when (val file = item.file) {
                    is PostContent.Document -> DocumentBlock(file, captionLimit, itemTranslation, onOpenInSource, contentProtected)
                    is PostContent.Audio -> AudioWithCaption(file, captionLimit, itemTranslation, onOpenInSource)
                }
            }
        }
    }
}

/** An audio track with the caption the poster gave it, below the player (audio has no caption-above). */
@Composable
internal fun AudioWithCaption(
    content: PostContent.Audio,
    captionLimit: Int,
    translation: FormattedText?,
    onOpenInSource: () -> Unit,
) {
    AudioBlock(content, onOpenInSource)
    MediaCaption(translation ?: content.caption, captionLimit, above = false, show = true)
}

/**
 * "Play all" of an audio album: queues every member with a TDLib file, in posting order, through
 * [dev.lyo.hortay.ui.media.AudioPlaybackSession.playAll]. Each entry is built exactly like the
 * member's own row ([AudioBlock]: same key, title fallback, cover and source), so the rows
 * recognise the playing track. Hidden below two playable tracks.
 */
@Composable
private fun AlbumPlayAll(items: ImmutableList<FileAlbumItem>, albumSource: AudioPlaybackSession.MessageRef?) {
    val session = LocalAudioPlaybackSession.current
    val fallbackTitle = stringResource(R.string.content_audio_fallback)
    val entries = remember(items, albumSource, fallbackTitle) {
        items.mapNotNull { item ->
            val audio = item.file as? PostContent.Audio ?: return@mapNotNull null
            val fileId = audio.fileId ?: return@mapNotNull null
            QueueEntry(
                key = fileId,
                media = AudioPlaybackSession.MediaSource.TdFile(fileId),
                durationMs = audio.durationSec.coerceAtLeast(0) * 1000L,
                track = AudioPlaybackSession.TrackInfo(
                    title = audio.title.ifBlank { fallbackTitle },
                    performer = audio.performer.takeUnless { it.isBlank() },
                    kind = AudioPlaybackSession.TrackKind.Audio,
                    artwork = audio.cover,
                    source = albumSource?.copy(messageId = item.messageId),
                ),
            )
        }
    }
    if (entries.size < 2) return
    val label = stringResource(R.string.audio_play_all)
    val cd = pluralStringResource(R.plurals.audio_play_all_cd, entries.size, entries.size)
    Row(
        modifier = Modifier
            .padding(bottom = HortaySpacing.xs)
            // The layout stays compact; the clickable's touch area still extends to 48 dp.
            .heightIn(min = 36.dp)
            .clip(MaterialTheme.shapes.small)
            .clickable(role = Role.Button, onClick = { session.playAll(entries) })
            .semantics(mergeDescendants = true) { contentDescription = cd }
            .padding(horizontal = HortaySpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(HortaySpacing.xs),
    ) {
        Symbol(name = "play_arrow", tint = MaterialTheme.colorScheme.primary, size = 20.dp, filled = true)
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}
