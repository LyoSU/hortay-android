package dev.lyo.hortay.ui.timeline

import androidx.compose.runtime.staticCompositionLocalOf
import dev.lyo.hortay.data.ReadingPrefs

/**
 * The reader's [ReadingPrefs] (collapsed post length, quiet cards), provided once by
 * `MainActivity` around both modes and read by [PostBody] and [PostCard]. Static: the value
 * changes only from Settings, and a change is meant to repaint every card.
 */
val LocalReadingPrefs = staticCompositionLocalOf { ReadingPrefs() }
