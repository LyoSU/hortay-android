package dev.lyo.hortay.ui.theme

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MotionScheme

/**
 * Motion tiers matching the intensity budget (ARCHITECTURE.md → Hard rules → Compose).
 *
 * The app theme runs [MotionScheme.expressive], whose spatial springs overshoot on purpose —
 * right for the `expressive` tier (one primary action, a key transition or a brand moment per
 * screen), wrong for the `quiet` tier: counters, the post's action line, reaction chips, poll
 * result bars and the unread strip repeat on every card of the feed, and a bounce on each of
 * them made the reading surface wobble whenever a number ticked.
 *
 * The quiet tier takes its specs from [MotionScheme.standard] — the same Material springs with
 * (near-)critical damping, so a value settles without passing its target. Both are springs, not
 * duration-based tweens, so an interrupted animation still continues from its current velocity.
 * Reduced motion stays the caller's concern: the quiet specs do not replace the existing
 * `rememberReducedMotion()` gates (snap / crossfade) around them.
 *
 * Expressive one-offs (the reaction choose effect, hero transitions) keep reading
 * `MaterialTheme.motionScheme` directly. The post's jump highlight is quiet
 * ([quietHighlightFade]).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
object HortayMotion {
    private val quiet: MotionScheme = MotionScheme.standard()

    /** Size, position and shape changes of recurring feed-body controls. Does not overshoot. */
    fun <T> quietSpatial(): FiniteAnimationSpec<T> = quiet.fastSpatialSpec()

    /** Colour and opacity changes of recurring feed-body controls. */
    fun <T> quietEffects(): FiniteAnimationSpec<T> = quiet.fastEffectsSpec()

    /**
     * The jump highlight's fade-out: a critically damped (non-overshooting) spring soft
     * enough to take about 1 to 1.5 s, so the tint dissolves rather than blinks off.
     */
    fun <T> quietHighlightFade(): FiniteAnimationSpec<T> =
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = HIGHLIGHT_FADE_STIFFNESS)

    private const val HIGHLIGHT_FADE_STIFFNESS = 25f
}
