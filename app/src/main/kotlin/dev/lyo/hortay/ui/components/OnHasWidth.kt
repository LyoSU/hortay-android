package dev.lyo.hortay.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout

/**
 * Reports, on every measure, whether the content measured any width. Floating chrome uses it
 * so an empty slot (no navigation icon, no actions) gets no island instead of a stub: the
 * flag is written in layout and read only in the draw phase (the island's `presence`).
 *
 * The content is measured and placed as is; nothing about its size or position changes.
 */
internal fun Modifier.onHasWidth(onHasWidth: (Boolean) -> Unit): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        onHasWidth(placeable.width > 0)
        layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
    }
