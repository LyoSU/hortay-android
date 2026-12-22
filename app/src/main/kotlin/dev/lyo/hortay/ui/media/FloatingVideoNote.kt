package dev.lyo.hortay.ui.media

import android.view.TextureView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lyo.hortay.R
import dev.lyo.hortay.ui.theme.mediaFrame
import dev.lyo.hortay.ui.timeline.PlayDisc
import dev.lyo.hortay.ui.timeline.PlayGlyph
import dev.lyo.hortay.ui.timeline.drawVideoNoteRing
import dev.lyo.hortay.ui.timeline.videoNoteFrame
import dev.lyo.hortay.ui.util.rememberReducedMotion
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Telegram-parity floating round video (Telegram Android's round-video PiP): while a round
 * video message plays through [AudioPlaybackSession] and none of its bubbles is composed
 * (scrolled away, another tab, another screen — [AudioPlaybackSession.showFloatingVideoNote])
 * the note keeps playing, picture and all, in a small circle over the app.
 *
 * Mounted once per scaffold (`MainScaffold`, `WebModeScaffold`) above `NavDisplay`, so it
 * survives screen and tab changes; dialogs and sheets (the fullscreen viewer) draw over it.
 * The layer is a plain full-size box with no pointer handlers — only the circle takes touches.
 *
 * Transitions (off under reduced motion — it then appears and leaves in place):
 *  - Appearing, the circle flies out of the bubble's last on-screen bounds
 *    ([FloatingVideoNoteAnchor], reported by the bubble while it is the session's track) to
 *    its rest, shrinking from the bubble's size, on a MotionScheme spatial spring.
 *  - When the bubble comes back (scrolled into view, or the post opened by long-press /
 *    double-tap) it flies back into the bubble's LIVE bounds — re-read every frame, so it
 *    follows a bubble that is still scrolling or sliding in with its screen.
 *  - When the track is cleared it scales and fades out; a note that played to its end hides
 *    the circle too (Telegram), while the bubble keeps the parked note.
 *
 * Picture: the circle lends its own [TextureView] through
 * [AudioPlaybackSession.attachVideoSurface]. The registry's last-attached-wins rule does the
 * hand-off both ways: the bubble leaving detaches its view and the circle's attaches the next
 * frame; the bubble coming back attaches after the circle and wins the picture at once (the
 * flying-back circle shows the poster), and the circle's view is detached when it leaves
 * composition. The poster sits under the view, so a frame without a decoded picture shows the
 * poster, never black. In the background the session unbinds every surface itself and
 * rebinds the registry's top on return; nothing here holds the view past composition.
 *
 * Gestures: tap → play / pause (paused shows the play disc over the frame, the ring stays;
 * retry after an error); long-press or double-tap → the source post (channel posts only,
 * [onOpenSource]; without a source neither is wired, so a tap isn't delayed by double-tap
 * detection). Drag freely; on release it settles against the nearest side keeping its
 * height, a fast horizontal fling choosing the side it points to and a vertical fling
 * carrying it along with decay, clamped to the safe area ([releaseTarget]). Dragged or flung
 * well past a side it slides out and playback stops ([AudioPlaybackSession.clear]). Screen
 * readers get play / pause as the click, "Open post" as the long click and "Stop playback"
 * as a custom action.
 *
 * Duplicate-controls rule: the mini-player strip never shows for a round video
 * ([playbackOverlay]); the circle replaces it outright rather than sitting beside a compact
 * strip — two controls for one track read as two players. Speed stays with the bubble's chip.
 *
 * Placement: the resting area clears the status / navigation bars, cutouts, the IME, an app
 * bar's height at the top, [bottomReserved] (the floating tab bar on Home) and a margin. It
 * starts at the top-end corner, as in Telegram; the last side and height are remembered for
 * the process only ([FloatingVideoNoteMemory]). It truly floats over content, so it carries a
 * soft shadow (ARCHITECTURE.md → "Container budget").
 */
@Composable
fun FloatingVideoNote(
    bottomReserved: Dp,
    modifier: Modifier = Modifier,
    onOpenSource: ((AudioPlaybackSession.MessageRef) -> Unit)? = null,
) {
    val session = LocalAudioPlaybackSession.current
    val wanted by session.showFloatingVideoNote.collectAsStateWithLifecycle()
    val playbackState = session.state.collectAsStateWithLifecycle()
    val liveKey by remember(playbackState) { derivedStateOf { playbackState.value?.key } }
    val visible = wanted && liveKey != null

    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val rtl = layoutDirection == LayoutDirection.Rtl
    val reducedMotion = rememberReducedMotion()
    val motion = MaterialTheme.motionScheme

    // Root position of this layer, to turn the bubble's root bounds into layer coordinates.
    val layerOrigin = remember { arrayOf(Offset.Zero) }
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { layerOrigin[0] = it.positionInRoot() },
        contentAlignment = AbsoluteAlignment.TopLeft,
    ) {
        val sizePx = with(density) { FloatingNoteDiameter.toPx() }
        val widthPx = constraints.maxWidth.toFloat()
        val heightPx = constraints.maxHeight.toFloat()
        val safe = WindowInsets.safeDrawing
        val navBottom = WindowInsets.navigationBars.getBottom(density).toFloat()
        val reservedPx = with(density) { bottomReserved.toPx() }
        val area = floatArea(
            width = widthPx,
            height = heightPx,
            size = sizePx,
            left = safe.getLeft(density, layoutDirection).toFloat(),
            top = safe.getTop(density) + with(density) { AppBarClearance.toPx() },
            right = safe.getRight(density, layoutDirection).toFloat(),
            // The IME / cutout inset, or the tab bar above the system navigation bar.
            bottom = maxOf(safe.getBottom(density).toFloat(), navBottom + reservedPx),
            margin = with(density) { FloatingNoteMargin.toPx() },
        )
        val latestArea by rememberUpdatedState(area)
        val rest = restPosition(FloatingVideoNoteMemory.rest, area, rtl).toOffset()
        val latestRest by rememberUpdatedState(rest)
        val scope = rememberCoroutineScope()

        // Rest / drag position (top-left, layer px).
        val pos = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
        // Flight between the bubble (0) and [pos] (1).
        val flight = remember { Animatable(1f) }
        // Plain pop in / out (scale + alpha) when there is no bubble to fly from or to.
        val pop = remember { Animatable(1f) }
        // The bubble bounds a flight runs from while appearing (fixed), or `null` to read the
        // live anchor every frame while flying back.
        var flightFrom by remember { mutableStateOf<Rect?>(null) }
        var shownKey by remember { mutableStateOf<Int?>(null) }
        var dragging by remember { mutableStateOf(false) }
        // Thrown off a side: it leaves from off screen, without a transition.
        var dismissing by remember { mutableStateOf(false) }

        val latestVisible by rememberUpdatedState(visible)
        LaunchedEffect(visible) {
            if (visible) {
                val key = liveKey ?: return@LaunchedEffect
                dismissing = false
                pos.snapTo(latestRest)
                val anchor = FloatingVideoNoteAnchor.boundsFor(key, maxAgeMs = ANCHOR_FRESH_MS)
                if (reducedMotion || anchor == null) {
                    flight.snapTo(1f)
                    pop.snapTo(if (reducedMotion) 1f else 0f)
                } else {
                    flightFrom = anchor
                    pop.snapTo(1f)
                    flight.snapTo(0f)
                }
                shownKey = key
                if (!reducedMotion) {
                    if (anchor != null) flight.animateTo(1f, motion.defaultSpatialSpec())
                    else pop.animateTo(1f, motion.defaultSpatialSpec())
                }
            } else {
                val key = shownKey ?: return@LaunchedEffect
                // finally: a touch that interrupts the exit (snapping the animatables cancels
                // it) must not leave the circle on screen.
                try {
                    if (!dismissing && !reducedMotion) {
                        val flyBack = session.state.value?.key == key && session.isRowMounted(key)
                        if (flyBack) {
                            // Let the bubble lay out once so its live bounds are known.
                            withFrameNanos { }
                        }
                        if (flyBack && FloatingVideoNoteAnchor.boundsFor(key) != null) {
                            flightFrom = null
                            flight.animateTo(0f, motion.fastSpatialSpec())
                        } else {
                            pop.animateTo(0f, motion.fastSpatialSpec())
                        }
                    }
                } finally {
                    // Not when this exit was cancelled because the circle is wanted again.
                    if (!latestVisible) shownKey = null
                }
            }
        }
        // The session can move to another round video (next, auto-next) without [visible] ever
        // dropping: the circle stays where it is and shows the new note.
        LaunchedEffect(visible, liveKey) {
            val key = liveKey
            if (visible && key != null && shownKey != null) shownKey = key
        }
        // Follow the area at rest (IME, tab bar, rotation).
        LaunchedEffect(rest) {
            if (shownKey == null || dragging || dismissing || pos.value == rest) return@LaunchedEffect
            if (reducedMotion) pos.snapTo(rest) else pos.animateTo(rest, motion.defaultSpatialSpec())
        }

        val key = shownKey
        if (key != null) {
            val flingVelocity = with(density) { FlingVelocity.toPx() }
            val dragModifier = Modifier.pointerInput(sizePx, widthPx, rtl, reducedMotion) {
                val tracker = VelocityTracker()
                var at = Offset.Zero
                detectFloatingDrag(
                    onDragStart = {
                        dragging = true
                        tracker.resetTracking()
                        at = pos.value
                        scope.launch {
                            flight.snapTo(1f)
                            pop.snapTo(1f)
                            pos.snapTo(at)
                        }
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        at = clampDrag(at.x + amount.x, at.y + amount.y, latestArea, sizePx).toOffset()
                        tracker.addPosition(change.uptimeMillis, at)
                        scope.launch { pos.snapTo(at) }
                    },
                    onDragEnd = {
                        val velocity = tracker.calculateVelocity()
                        val release = releaseTarget(
                            x = at.x,
                            y = at.y,
                            velocityX = velocity.x,
                            velocityY = velocity.y,
                            decayedY = exponentialDecay<Float>(frictionMultiplier = DECAY_FRICTION)
                                .calculateTargetValue(at.y, velocity.y),
                            area = latestArea,
                            size = sizePx,
                            rtl = rtl,
                            flingVelocity = flingVelocity,
                        )
                        scope.launch {
                            when (release) {
                                is FloatRelease.Snap -> {
                                    FloatingVideoNoteMemory.rest = restOf(release.end, release.y, latestArea)
                                    val target = restPosition(FloatingVideoNoteMemory.rest, latestArea, rtl).toOffset()
                                    if (reducedMotion) {
                                        pos.snapTo(target)
                                    } else {
                                        pos.animateTo(target, motion.defaultSpatialSpec(), Offset(velocity.x, velocity.y))
                                    }
                                    dragging = false
                                }
                                is FloatRelease.Dismiss -> {
                                    dismissing = true
                                    if (!reducedMotion) {
                                        val out = Offset(dismissX(release.toRight, widthPx, sizePx), at.y)
                                        pos.animateTo(out, motion.fastSpatialSpec(), Offset(velocity.x, 0f))
                                    }
                                    dragging = false
                                    session.clear()
                                }
                            }
                        }
                    },
                    onDragCancel = {
                        scope.launch {
                            if (reducedMotion) pos.snapTo(latestRest) else pos.animateTo(latestRest, motion.defaultSpatialSpec())
                            dragging = false
                        }
                    },
                )
            }
            FloatingNoteCircle(
                playbackState = playbackState,
                shownKey = key,
                onOpenSource = onOpenSource,
                modifier = Modifier
                    .absoluteOffset {
                        val frame = currentFrame(key, flightFrom, flight.value, pos.value, sizePx, layerOrigin[0])
                        IntOffset(frame.x.roundToInt(), frame.y.roundToInt())
                    }
                    .graphicsLayer {
                        val frame = currentFrame(key, flightFrom, flight.value, pos.value, sizePx, layerOrigin[0])
                        val popScale = POP_MIN_SCALE + (1f - POP_MIN_SCALE) * pop.value
                        transformOrigin = TransformOrigin(0f, 0f)
                        scaleX = frame.scale * popScale
                        scaleY = frame.scale * popScale
                        // A popping circle shrinks toward its centre, not its corner.
                        translationX = sizePx * frame.scale * (1f - popScale) / 2f
                        translationY = sizePx * frame.scale * (1f - popScale) / 2f
                        alpha = pop.value
                    }
                    // Outside the click handling: a drag past touch slop consumes the pointer,
                    // which cancels the tap / long-press.
                    .then(dragModifier),
            )
        }
    }
}

/**
 * Where the circle is drawn this frame: at [pos] at rest, or [t] of the way from the bubble
 * (the fixed [from] bounds while appearing, the live anchor bounds while flying back).
 */
private fun currentFrame(
    key: Int,
    from: Rect?,
    t: Float,
    pos: Offset,
    size: Float,
    layerOrigin: Offset,
): FlightFrame {
    if (t >= 1f) return FlightFrame(pos.x, pos.y, 1f)
    val bubble = from ?: FloatingVideoNoteAnchor.boundsFor(key) ?: return FlightFrame(pos.x, pos.y, 1f)
    return flightFrame(
        bubbleX = bubble.left - layerOrigin.x,
        bubbleY = bubble.top - layerOrigin.y,
        bubbleSize = bubble.width.takeIf { it > 0f } ?: size,
        restX = pos.x,
        restY = pos.y,
        size = size,
        t = t,
    )
}

/**
 * The circle: poster, the lent video surface, the progress ring and the state disc. Keeps the
 * last state on screen while it animates out after the track is cleared.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FloatingNoteCircle(
    playbackState: State<AudioPlaybackSession.Playback?>,
    shownKey: Int,
    onOpenSource: ((AudioPlaybackSession.MessageRef) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val session = LocalAudioPlaybackSession.current
    val live by remember(playbackState, shownKey) {
        derivedStateOf {
            playbackState.value?.takeIf { it.key == shownKey }
                ?.let { NoteSnapshot(it.phase, it.error != null, it.track) }
        }
    }
    val last = remember(shownKey) { mutableStateOf<NoteSnapshot?>(null) }
    SideEffect { if (live != null) last.value = live }
    val note = live ?: last.value

    val title = stringResource(R.string.media_desc_video_note)
    val clickLabel = when {
        note?.failed == true -> stringResource(R.string.audio_retry)
        note?.phase == AudioPlaybackSession.Phase.Playing -> stringResource(R.string.rich_audio_pause)
        note?.phase == AudioPlaybackSession.Phase.Loading -> stringResource(R.string.rich_audio_loading)
        else -> stringResource(R.string.rich_audio_play)
    }
    val closeLabel = stringResource(R.string.audio_mini_close)
    val openLabel = stringResource(R.string.audio_mini_open_post)
    val source = note?.track?.source?.takeIf { !it.isComment }
    val openSource: (() -> Unit)? = if (source != null && onOpenSource != null) ({ onOpenSource(source) }) else null
    val ringColor = MaterialTheme.colorScheme.primary
    val ringTrack = Color.Black.copy(alpha = 0.25f)

    Box(
        modifier = modifier
            .size(FloatingNoteDiameter)
            .shadow(elevation = 8.dp, shape = CircleShape, clip = false)
            .clip(CircleShape)
            .mediaFrame(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .combinedClickable(
                onClickLabel = clickLabel,
                role = Role.Button,
                onLongClickLabel = if (openSource != null) openLabel else null,
                onLongClick = openSource,
                onDoubleClick = openSource,
                onClick = session::togglePlayPause,
            )
            .semantics(mergeDescendants = true) {
                contentDescription = title
                customActions = listOf(CustomAccessibilityAction(closeLabel) { session.clear(); true })
            }
            .drawWithContent {
                drawContent()
                // Draw-phase read: the 200 ms position tick invalidates only this layer.
                val p = playbackState.value?.takeIf { it.key == shownKey }
                if (p != null && p.phase != AudioPlaybackSession.Phase.Loading && p.error == null && p.durationMs > 0L) {
                    drawVideoNoteRing(ringTrack, 1f)
                    drawVideoNoteRing(ringColor, (p.positionMs.toFloat() / p.durationMs).coerceIn(0f, 1f))
                }
            },
    ) {
        // Poster under the video: a TextureView is transparent until its first frame.
        note?.track?.artwork?.let {
            TdMediaImage(
                media = it,
                contentDescription = null,
                showProgress = false,
                minithumbTint = false,
                modifier = Modifier.fillMaxSize(),
            )
        }
        // key(): a new note (auto-next) gets a fresh view attached for its own key.
        key(shownKey) { FloatingSurface(shownKey) }
        when {
            note?.failed == true ->
                PlayDisc(glyph = PlayGlyph.Error, overMedia = true, modifier = Modifier.align(Alignment.Center))
            note?.phase == AudioPlaybackSession.Phase.Loading ->
                PlayDisc(glyph = PlayGlyph.Loading, overMedia = true, modifier = Modifier.align(Alignment.Center))
            note?.phase == AudioPlaybackSession.Phase.Paused ->
                PlayDisc(glyph = PlayGlyph.Play, overMedia = true, modifier = Modifier.align(Alignment.Center))
            else -> Unit
        }
    }
}

/** The circle's [TextureView], lent to the session for [playbackKey] while composed. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun FloatingSurface(playbackKey: Int) {
    val session = LocalAudioPlaybackSession.current
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            val texture = TextureView(ctx).apply { isOpaque = false }
            session.attachVideoSurface(playbackKey, texture)
            videoNoteFrame(ctx, texture)
        },
        onRelease = { frame -> session.detachVideoSurface(frame.getChildAt(0) as TextureView) },
    )
}

@androidx.compose.runtime.Immutable
private data class NoteSnapshot(
    val phase: AudioPlaybackSession.Phase,
    val failed: Boolean,
    val track: AudioPlaybackSession.TrackInfo?,
)

/**
 * The floating round's last side and height, for the process only — a cold launch starts at
 * the top-end corner again (no persistence across process death, by design). Main thread only.
 */
internal object FloatingVideoNoteMemory {
    var rest: FloatRest by mutableStateOf(FloatRest(end = true, yFraction = 0f))
}

/**
 * Last root-coordinate bounds of the bubble of the session's active round video, reported by
 * [dev.lyo.hortay.ui.timeline.VideoNoteBubble] on every layout while it is the session's track
 * — the floating round flies out of (and back into) them. One slot: only the active note
 * matters. Plain fields, not snapshot state: written on every scroll frame, read only from the
 * floating round's layout / draw lambdas and effects. Main thread only.
 */
internal object FloatingVideoNoteAnchor {
    private var key: Int? = null
    private var bounds: Rect? = null
    private var reportedAtMs = 0L

    fun report(key: Int, bounds: Rect) {
        this.key = key
        this.bounds = bounds
        reportedAtMs = android.os.SystemClock.uptimeMillis()
    }

    /**
     * The bounds of [key]'s bubble, or `null` when another note reported last or the report is
     * older than [maxAgeMs] — a circle appearing long after its bubble left (after a rotation,
     * a cold re-show) pops in place instead of flying from a stale spot.
     */
    fun boundsFor(key: Int, maxAgeMs: Long = Long.MAX_VALUE): Rect? {
        if (this.key != key) return null
        if (android.os.SystemClock.uptimeMillis() - reportedAtMs > maxAgeMs) return null
        return bounds
    }
}

private fun FloatPos.toOffset(): Offset = Offset(x, y)

private val FloatingNoteDiameter = 132.dp
private val FloatingNoteMargin = 12.dp

/** Height of a top app bar: the circle rests below it, as Telegram's does. */
private val AppBarClearance = 64.dp

/** A horizontal fling faster than this picks its side (and may throw the circle off). */
private val FlingVelocity = 1000.dp

/** Friction of the vertical fling's decay; higher stops it sooner. */
private const val DECAY_FRICTION = 2f

/** A bubble that left longer ago than this is not flown from (see [FloatingVideoNoteAnchor]). */
private const val ANCHOR_FRESH_MS = 1_000L

/** Scale a popping circle starts from / shrinks to. */
private const val POP_MIN_SCALE = 0.6f

/**
 * Drag detection that claims the gesture in the [PointerEventPass.Initial] pass.
 *
 * Tried `detectDragGestures` first: the circle floats over the feed / channel list, and a
 * mostly vertical drag on it was also seen by the list's scrollable underneath, which crossed
 * its own touch slop on the same event and scrolled the feed — the circle never moved
 * vertically and the scroll even brought the bubble back, so the circle flew home. Reading
 * the moves in the Initial pass and consuming them once past touch slop lets the circle win
 * before any scrollable sees the change. Below slop nothing is consumed, so the circle's own
 * tap / long-press / double-tap keep working.
 */
private suspend fun PointerInputScope.detectFloatingDrag(
    onDragStart: (Offset) -> Unit,
    onDrag: (PointerInputChange, Offset) -> Unit,
    onDragEnd: () -> Unit,
    onDragCancel: () -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val slop = viewConfiguration.touchSlop
        var pending = Offset.Zero
        var dragging = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id } ?: run {
                if (dragging) onDragCancel()
                return@awaitEachGesture
            }
            if (!change.pressed) {
                if (dragging) {
                    change.consume()
                    onDragEnd()
                }
                return@awaitEachGesture
            }
            val delta = change.positionChange()
            if (!dragging) {
                pending += delta
                if (pending.getDistance() > slop) {
                    dragging = true
                    onDragStart(change.position)
                    change.consume()
                    onDrag(change, pending)
                }
            } else {
                change.consume()
                onDrag(change, delta)
            }
        }
    }
}
