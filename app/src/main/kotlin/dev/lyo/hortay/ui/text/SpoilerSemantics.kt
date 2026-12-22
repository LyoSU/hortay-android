package dev.lyo.hortay.ui.text

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink

/**
 * [text] with every spoiler group replaced by [label] — what accessibility services read while the
 * spoilers are covered. Each label is a link that calls [onReveal], so it can be activated from a
 * screen reader's links menu as well.
 *
 * A group is replaced as a whole, from its first range to its last: one visual cover often comes as
 * several adjacent ranges, and must not be announced several times.
 */
internal fun redactSpoilers(
    text: AnnotatedString,
    groups: List<SpoilerGroupInfo>,
    label: String,
    onReveal: () -> Unit,
): AnnotatedString {
    val hidden = groups
        .filter { it.ranges.isNotEmpty() }
        .map { group -> group.ranges.minOf { it.first } to group.ranges.maxOf { it.last } + 1 }
        .sortedBy { it.first }
    return buildAnnotatedString {
        var position = 0
        for ((start, end) in hidden) {
            // Nested or overlapping with the previous group: already covered by its label.
            if (start < position) {
                position = maxOf(position, end)
                continue
            }
            append(text.subSequence(position, start))
            withLink(LinkAnnotation.Clickable("spoiler-hidden", linkInteractionListener = LinkInteractionListener { onReveal() })) {
                append(label)
            }
            position = end
        }
        if (position < text.length) append(text.subSequence(position, text.length))
    }
}
