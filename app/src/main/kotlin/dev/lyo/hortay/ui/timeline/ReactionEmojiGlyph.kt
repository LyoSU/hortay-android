package dev.lyo.hortay.ui.timeline

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.airbnb.lottie.LottieComposition
import com.airbnb.lottie.compose.LottieAnimatable
import com.airbnb.lottie.compose.LottieAnimation
import dev.lyo.hortay.data.DownloadPriority
import dev.lyo.hortay.data.MediaCache
import dev.lyo.hortay.data.MediaState
import dev.lyo.hortay.data.ReactionEmojiIcon
import dev.lyo.hortay.data.ReactionKind
import dev.lyo.hortay.data.stableKey
import dev.lyo.hortay.data.TdMedia
import dev.lyo.hortay.ui.media.LocalMediaCache
import dev.lyo.hortay.ui.media.LocalReactionEmojiIcons
import dev.lyo.hortay.ui.media.LottieCompositionStore
import dev.lyo.hortay.ui.media.TdMediaImage
import dev.lyo.hortay.ui.media.rememberRevealAlpha
import dev.lyo.hortay.ui.util.rememberReducedMotion
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/**
 * A standard (unicode) reaction emoji, drawn with Telegram's own static reaction artwork
 * when [LocalReactionEmojiIcons] provides a resolver, else with the device's emoji font.
 *
 * No layout jump, ever: the box is always measured by the text emoji, which stays
 * composed in every state (just faded out once the artwork is on disk), and the artwork
 * draws inside that same box with [Modifier.matchParentSize]. So the glyph's size is
 * identical while loading, after the swap, on a failed lookup, in guest mode and under
 * either emoji-style setting. The text also stays the screen-reader label.
 *
 * Fallback to the text emoji while the artwork resolves or downloads, when TDLib has no
 * artwork for it (the resolver caches the miss), and whenever the local is null (guest
 * mode, [dev.lyo.hortay.data.EmojiStyle.System]) — in that case no TDLib call is made.
 *
 * Telegram's one-shot animations (TGS, played through the app's Lottie pipeline):
 *   - **Choose effect.** Each increment of [chooseEffectTrigger] above 0 plays the
 *     reaction's `centerAnimation` once in place of the static icon, and its
 *     `aroundAnimation` (the burst) once, centred on the glyph at [AROUND_SCALE]× its size.
 *     The burst is laid out at the glyph's own size and only DRAWS larger, so nothing is
 *     re-measured — the chip, its row and the post keep their size. The trigger starts at
 *     0 in every fresh composition (the caller owns it in `remember`), so a recycled
 *     LazyColumn item or a re-entering chip never replays an old effect.
 *   - **Appear.** With a non-negative [appearOrder] (the long-press picker strip opening)
 *     the glyph itself pops in on a spring, staggered by its position in the strip. This
 *     is deliberately NOT Telegram's `appearAnimation` TGS: that file is drawn in the
 *     glossy style of the full-size emoji and at its own proportions, while the glyph
 *     rests on the flat, outlined `staticIcon` — playing it made the strip show one set of
 *     emoji while animating and snap to a visibly different, larger set when it ended.
 *     Animating the resting artwork keeps a single look from the first frame on. It runs
 *     with either artwork (also the device font in guest mode / System style).
 *
 * The choose effect does not play under reduced motion, without the Telegram artwork
 * (guest mode, System style, failed lookup), or before the static icon is on screen — the
 * centre animation's last frame hands back to the static icon, so it needs the icon to
 * hand back to. Its files (two small TGS per emoji, kept in TDLib's file cache afterwards)
 * are fetched at [DownloadPriority.Avatar] as soon as a glyph shows its static icon, so
 * they are on disk before the first tap. A play waits for its files and for the static
 * icon up to [CHOOSE_START_BUDGET_MS] and is skipped past it, while the download finishes
 * for the next one. The wait matters for a chip that is NEW with this very pick — the first
 * reaction on a post — whose icon binds a frame or two after the effect is asked for.
 * Nothing here gates the tap or the optimistic reaction flip, which run before any of it.
 *
 * [fitTextToBox] (the reaction chip only; needs a sized [modifier]): the box is the
 * modifier's, not the text's, and the text emoji is drawn scaled so its ink fills the box
 * like the artwork does ([fittedEmoji]) instead of at [style]'s font size. Vendor emoji
 * fonts draw very different ink for one font size — Samsung's is visibly smaller than
 * Noto's — so a font-size guess left a fallback glyph a size smaller than the Telegram
 * artwork beside it. [style] is unused in that mode.
 */
@Composable
internal fun ReactionEmojiGlyph(
    emoji: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    chooseEffectTrigger: Int = 0,
    appearOrder: Int = NO_APPEAR,
    fitTextToBox: Boolean = false,
) {
    val resolver = LocalReactionEmojiIcons.current
    // Per-emoji snapshot state: this glyph recomposes when ITS emoji resolves, not when any
    // other emoji of the session does (a collector of the whole icons map did, per chip).
    val iconState = if (resolver != null) remember(resolver, emoji) { resolver.iconState(emoji) } else null
    val icon: ReactionEmojiIcon? = iconState?.value
    if (resolver != null && icon == null) {
        // Lazy, per composed glyph — the resolver dedupes, so N chips of one emoji cost
        // one TDLib call per session at most. Not composed once the icon is known.
        LaunchedEffect(resolver, emoji) { resolver.request(emoji) }
    }
    val cache = LocalMediaCache.current
    // Whether the artwork file is on disk. Observe-only: the [TdMediaImage] below owns the
    // download (ensure / resync / cancel), so a second full binding here only duplicated that
    // work per chip. Read through derivedStateOf, so download progress ticks don't recompose
    // the glyph — only the flip to Ready does.
    val iconFileId = icon?.media?.fileId
    val fileReady = if (iconFileId != null) {
        val fileState = remember(cache, iconFileId) { cache.observe(iconFileId) }.collectAsStateWithLifecycle()
        remember(fileState) { derivedStateOf { fileState.value is MediaState.Ready } }.value
    } else {
        false
    }
    // Crossfade text → artwork; snaps under reduced motion, and starts at 1 when the
    // artwork is already on disk at first composition (no fade on scroll-back).
    val artworkAlpha = rememberRevealAlpha(revealed = fileReady)

    val reducedMotion = rememberReducedMotion()
    val canAnimate = icon != null && fileReady && !reducedMotion
    // Warm the choose effect while the reaction is merely on screen: fetched on the tap
    // instead, the files missed the start budget and the first pick played nothing.
    if (canAnimate) {
        LaunchedEffect(icon) {
            cache.prefetchReactionAnimation(icon?.centerAnimation)
            cache.prefetchReactionAnimation(icon?.aroundAnimation)
        }
    }
    // The choose effect's state (Lottie animatables, the playing compositions) exists only
    // once a choose was asked for: a resting chip — nearly every chip — carries none of it.
    // The trigger never returns to 0 within one composition (the caller owns it in
    // `remember`), so the state, once created, stays for the glyph's lifetime.
    val effect = if (chooseEffectTrigger > 0) remember(emoji) { ChooseEffect() } else null
    if (effect != null) {
        // Re-checked right before a play starts: the files may land after the icon state
        // changed (style switched to System, reduced motion turned on).
        val canAnimateNow by rememberUpdatedState(canAnimate)
        val iconNow by rememberUpdatedState(icon)
        LaunchedEffect(chooseEffectTrigger) {
            if (reducedMotion) return@LaunchedEffect
            val startedAt = SystemClock.uptimeMillis()
            // A chip created by this pick has no resolved icon on its first frames.
            withTimeoutOrNull(CHOOSE_START_BUDGET_MS) { snapshotFlow { canAnimateNow }.first { it } }
                ?: return@LaunchedEffect
            val target = iconNow ?: return@LaunchedEffect
            val centerMedia = target.centerAnimation
            val aroundMedia = target.aroundAnimation
            if (centerMedia == null && aroundMedia == null) return@LaunchedEffect
            // Kick both downloads first and outside the budget, so a skipped effect still
            // leaves the files on disk for the next tap.
            cache.prefetchReactionAnimation(centerMedia)
            cache.prefetchReactionAnimation(aroundMedia)
            val budget = CHOOSE_START_BUDGET_MS - (SystemClock.uptimeMillis() - startedAt)
            val (centerComp, aroundComp) = coroutineScope {
                val c = async { centerMedia?.let { cache.loadReactionAnimation(it, budget) } }
                val a = async { aroundMedia?.let { cache.loadReactionAnimation(it, budget) } }
                c.await() to a.await()
            }
            if (!canAnimateNow) return@LaunchedEffect
            coroutineScope {
                if (centerComp != null) {
                    launch {
                        playOnce(centerComp, effect.innerProgress) { effect.inner = it }
                    }
                }
                if (aroundComp != null) launch { playOnce(aroundComp, effect.aroundProgress) { effect.around = it } }
            }
        }
    }
    // Compositions currently playing; null = at rest on the static icon. Set only while
    // a one-shot runs, so the card never recomposes per frame — Lottie reads the
    // animatable's progress in its draw phase.
    val inner = effect?.inner
    val around = effect?.around

    // The picker entrance. Armed by the glyph's first composition only, like the Animatable's
    // starting value always was: a glyph that composed at rest never runs the effect or
    // carries the layer, and one that started its entrance finishes it even if reduced motion
    // turns on meanwhile.
    val appears = appearOrder >= 0 && !reducedMotion
    val appearArmed = remember(emoji) { appears }
    val appear = remember(emoji) { Animatable(if (appears) APPEAR_FROM else 1f) }
    val appearSpec = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    if (appearArmed) {
        LaunchedEffect(appear) {
            if (appear.value == 1f) return@LaunchedEffect
            delay(appearOrder * APPEAR_STAGGER_MS)
            appear.animateTo(1f, appearSpec)
        }
    }

    val innerPlaying = inner != null
    Box(
        modifier = if (appearArmed) {
            modifier.graphicsLayer {
                val value = appear.value
                scaleX = value
                scaleY = value
                alpha = ((value - APPEAR_FROM) / APPEAR_FADE_SPAN).coerceIn(0f, 1f)
            }
        } else {
            modifier
        },
        contentAlignment = Alignment.Center,
    ) {
        val display = emoji.withEmojiPresentation()
        if (fitTextToBox) {
            Spacer(
                Modifier
                    .matchParentSize()
                    .semantics { contentDescription = display }
                    .graphicsLayer { alpha = if (innerPlaying) 0f else 1f - artworkAlpha }
                    .fittedEmoji(display),
            )
        } else {
            Text(
                text = display,
                style = style,
                modifier = Modifier.graphicsLayer { alpha = if (innerPlaying) 0f else 1f - artworkAlpha },
            )
        }
        if (icon != null) {
            TdMediaImage(
                media = icon.media,
                contentDescription = null,
                modifier = Modifier
                    .matchParentSize()
                    // The playing animation stands in for the static icon; its last frame
                    // is Telegram's resting pose, so the swap back is seamless.
                    .graphicsLayer { alpha = if (innerPlaying) 0f else artworkAlpha },
                contentScale = ContentScale.Fit,
                placeholderColor = null,
                showProgress = false,
                priority = DownloadPriority.Avatar,
            )
        }
        inner?.let { comp ->
            LottieAnimation(
                composition = comp,
                progress = { effect?.innerProgress?.progress ?: 0f },
                modifier = Modifier.matchParentSize().drawOversized(CENTER_SCALE),
            )
        }
        around?.let { comp ->
            LottieAnimation(
                composition = comp,
                progress = { effect?.aroundProgress?.progress ?: 0f },
                modifier = Modifier
                    .matchParentSize()
                    .drawOversized(AROUND_SCALE),
            )
        }
    }
}

/** A glyph's choose-effect state; created on the first choose only (see [ReactionEmojiGlyph]). */
@Stable
private class ChooseEffect {
    val innerProgress: LottieAnimatable = LottieAnimatable()
    val aroundProgress: LottieAnimatable = LottieAnimatable()
    var inner: LottieComposition? by mutableStateOf(null)
    var around: LottieComposition? by mutableStateOf(null)
}

/**
 * Plays [composition] once on [animatable], publishing it through [show] while it runs
 * and clearing it afterwards — also when the run is cancelled (a newer trigger, the
 * glyph leaving composition).
 */
private suspend fun playOnce(
    composition: LottieComposition,
    animatable: LottieAnimatable,
    show: (LottieComposition?) -> Unit,
) {
    // Rewind before the composition becomes visible, so the first drawn frame is frame 0
    // and not the previous run's last frame.
    animatable.snapTo(composition = composition, progress = 0f, iteration = 1)
    show(composition)
    try {
        animatable.animate(composition = composition, iteration = 1, iterations = 1)
    } finally {
        show(null)
    }
}

/** Starts (or promotes) the download of a reaction animation file; returns at once. */
private suspend fun MediaCache.prefetchReactionAnimation(media: TdMedia?) {
    media?.fileId?.let { ensure(it, DownloadPriority.Avatar) }
}

/**
 * The parsed animation once its file is on disk, or null when that takes longer than
 * [budgetMs] or the file doesn't parse (the store memoises parse failures).
 */
private suspend fun MediaCache.loadReactionAnimation(media: TdMedia, budgetMs: Long): LottieComposition? {
    val fileId = media.fileId ?: return null
    if (budgetMs <= 0) return null
    val path = withTimeoutOrNull(budgetMs) {
        observe(fileId).filterIsInstance<MediaState.Ready>().first { it.path.isNotEmpty() }.path
    } ?: return null
    return LottieCompositionStore.load(path)
}

/**
 * Draws the content [scale]× the size it is laid out at, centred on the same point. The
 * node still reports its laid-out size to its parent, so nothing around it re-measures;
 * the extra area simply draws past the bounds (it is clipped only by an ancestor that
 * clips — the comments' horizontally scrolling reaction row does).
 */
private fun Modifier.drawOversized(scale: Float): Modifier = layout { measurable, constraints ->
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val side = (minOf(width, height) * scale).roundToInt()
    val placeable = measurable.measure(Constraints.fixed(side, side))
    layout(width, height) {
        placeable.place((width - side) / 2, (height - side) / 2)
    }
}

/**
 * Draws [text] (one emoji) centred, scaled so its ink — the glyph's measured bounds, not
 * the font's line box — spans [EMOJI_INK_FRACTION] of the node's smaller side, whatever the
 * device's emoji font. Measured once per node size in [drawWithCache] (one `getTextBounds`
 * at a reference size, then a linear scale); the draw itself only calls `drawText` with the
 * cached paint and offsets, so nothing is measured or allocated per frame. Independent of
 * the font scale: the size comes from the node, in px.
 */
internal fun Modifier.fittedEmoji(text: String): Modifier = drawWithCache {
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    paint.textSize = EMOJI_MEASURE_TEXT_SIZE_PX
    val bounds = android.graphics.Rect()
    paint.getTextBounds(text, 0, text.length, bounds)
    val ink = maxOf(bounds.width(), bounds.height())
    if (ink <= 0 || size.minDimension <= 0f) return@drawWithCache onDrawBehind {}
    val scale = size.minDimension * EMOJI_INK_FRACTION / ink
    paint.textSize = EMOJI_MEASURE_TEXT_SIZE_PX * scale
    val x = (size.width - bounds.width() * scale) / 2f - bounds.left * scale
    val y = (size.height - bounds.height() * scale) / 2f - bounds.top * scale
    onDrawBehind { drawIntoCanvas { it.nativeCanvas.drawText(text, x, y, paint) } }
}

/** Reference text size for measuring an emoji's ink in [fittedEmoji]; the result scales linearly. */
private const val EMOJI_MEASURE_TEXT_SIZE_PX = 100f

/**
 * Share of the box a fitted text emoji's ink spans: Telegram's static reaction artwork leaves
 * a small transparent margin (its ink is ~0.92–0.97 of the box on device), so a fallback
 * glyph at the full box would read a touch larger than the artwork that replaces it.
 */
private const val EMOJI_INK_FRACTION = 0.92f

/**
 * One-shot hand-off from a long-press reaction picker to the reaction chips of the same
 * message: the picker dismisses as it toggles the reaction, so the choose effect has to
 * play on the chip in the row underneath, which only exists (or turns chosen) a frame
 * later. The picker [request]s; the chip whose key matches plays once it reads as chosen
 * and [consume]s. A request nobody consumed — the toggle failed, the chip never turned
 * chosen — expires after [EFFECT_REQUEST_TTL_MS] so it can't fire on a later, unrelated
 * change (e.g. a reaction cast from another device).
 *
 * Owned per message in `remember` (PostCard, the comment row), so a recycled LazyColumn
 * item starts without a request.
 */
@Stable
internal class ReactionEffectRequest {
    var key: String? by mutableStateOf(null)
        private set

    fun request(kind: ReactionKind) {
        // Paid and custom-emoji reactions have no Telegram reaction animation here.
        if (kind is ReactionKind.Emoji) key = kind.stableKey
    }

    fun consume() {
        key = null
    }
}

@Composable
internal fun rememberReactionEffectRequest(): ReactionEffectRequest {
    val request = remember { ReactionEffectRequest() }
    // Read through snapshotFlow, not in composition: a pick must not recompose the card.
    LaunchedEffect(request) {
        snapshotFlow { request.key }.collectLatest { key ->
            if (key != null) {
                delay(EFFECT_REQUEST_TTL_MS)
                request.consume()
            }
        }
    }
    return request
}

/** [ReactionEmojiGlyph]'s `appearOrder` for a glyph that is simply there, with no entrance. */
internal const val NO_APPEAR = -1

/** Scale the picker entrance starts from. */
private const val APPEAR_FROM = 0.4f

/** Part of the entrance's scale travel over which the glyph fades in. */
private const val APPEAR_FADE_SPAN = 0.3f

/** Delay between neighbouring picker emoji starting their entrance. */
private const val APPEAR_STAGGER_MS = 24L

/** The centre animation's drawn size relative to the glyph box (its glyph fills ~half the canvas). */
private const val CENTER_SCALE = 2f

/** The burst's drawn size relative to the glyph box. */
private const val AROUND_SCALE = 3f

/** From the tap: how long the centre/around files may take to be ready and parsed. */
private const val CHOOSE_START_BUDGET_MS = 1_500L

/** Lifetime of an unconsumed [ReactionEffectRequest]. */
private const val EFFECT_REQUEST_TTL_MS = 2_000L
