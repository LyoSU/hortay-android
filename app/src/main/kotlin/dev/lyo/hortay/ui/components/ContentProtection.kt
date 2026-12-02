package dev.lyo.hortay.ui.components

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * True while composing the body of a message whose chat forbids saving its content
 * (`!Message.can_be_saved`, [dev.lyo.hortay.data.TimelinePost.protectedContent]). Provided by
 * [dev.lyo.hortay.ui.timeline.PostBody] around the whole body, so nested renderers that have no
 * post context of their own — the rich-message blocks above all — can honour the flag: media
 * opens in the viewer with Save / Share / Copy hidden, and copy actions (tables, formulas, code)
 * are not offered.
 *
 * Static: the flag is fixed per message, and a change re-renders the whole body anyway.
 * `false` outside a post body (previews, tests, surfaces that never show protected content).
 */
val LocalContentProtected = staticCompositionLocalOf { false }
