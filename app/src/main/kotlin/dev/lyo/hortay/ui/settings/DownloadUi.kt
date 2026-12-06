package dev.lyo.hortay.ui.settings

import androidx.compose.runtime.Immutable

/**
 * Download state of an optional on-device file (smart-grouping model, speech pack), reduced to
 * what its Settings row draws. Each screen maps its own store state onto this; the wording of a
 * failure stays with the screen (it goes in a [DownloadStatusLine]).
 */
@Immutable
internal sealed interface DownloadUi {
    data object Absent : DownloadUi
    data class Downloading(val fraction: Float) : DownloadUi
    /** Verifying or unpacking a finished download: nothing to tap. */
    data object Busy : DownloadUi
    /** Queued until an allowed network appears; can be cancelled. */
    data object Waiting : DownloadUi
    data object Installed : DownloadUi
    /** [partial] = a broken-off download that can resume from [fraction], and be deleted. */
    data class Failed(val partial: Boolean, val fraction: Float = 0f) : DownloadUi
}
