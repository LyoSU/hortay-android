@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.lyo.hortay.ui.text

import kotlinx.coroutines.delay
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import dev.lyo.hortay.R
import dev.lyo.hortay.ui.components.accentFrameTint
import dev.lyo.hortay.ui.components.drawAccentLine
import dev.lyo.hortay.ui.components.rememberFrameAccent
import dev.lyo.hortay.ui.media.SpoilerParticles
import dev.lyo.hortay.ui.theme.LocalPostAccent
import dev.lyo.hortay.ui.media.SpoilerRipple
import dev.lyo.hortay.ui.media.SpoilerTileKind
import dev.lyo.hortay.ui.media.SpoilerTilePaint
import dev.lyo.hortay.ui.media.drawSpoilerParticles
import dev.lyo.hortay.ui.media.rememberSpoilerMotion

// Block-decoration geometry. Calibrated to line up with the sp text indents in
// FormattedTextRenderer (QUOTE_TEXT_INDENT / CODE_TEXT_INDENT) at the default font scale.
private val BLOCK_CORNER = 8.dp
private val QUOTE_BAR_WIDTH = 3.dp
private val BLOCK_VPAD = 6.dp
private val CODE_LABEL_FONT = 11.sp
private val CODE_LABEL_PAD = 6.dp
private val CODE_LABEL_CORNER = 4.dp

// Pressed-link highlight: a rounded fill behind the pressed link, inflated past the
// glyphs so it reads as a padded pill rather than a tight background. [LINK_HIGHLIGHT_VPAD]
// lifts the fill off the glyph top/bottom; it's applied only to the OUTER edges of a wrapped
// run (top of the first line, bottom of the last line) so the interior line joins stay flush
// and the whole run reads as one connected outline, not a stack of separate pills.
private val LINK_HIGHLIGHT_PAD = 4.dp
private val LINK_HIGHLIGHT_VPAD = 1.5.dp
private val LINK_HIGHLIGHT_CORNER = 6.dp

/**
 * Drop-in [Text] replacement with link-tap handling, long-press, spoiler particle cover,
 * and paragraph-level block decorations (block quotes, code blocks).
 *
 * Block decorations ([RenderableText.blockDecorations]) are painted on a single backing
 * [Text] — the body never splits into separate composables, so the `maxLines` clamp and
 * the "Показати більше" toggle keep working, and every surface (feed / channel / comments /
 * detail) renders the block identically. Backgrounds are drawn with [Modifier.drawBehind]
 * (behind the glyphs); the code-block language label and the spoiler cover are drawn on
 * top via [Modifier.drawWithContent]. All geometry is read from the captured
 * [TextLayoutResult], so a quote/code block clipped away by `maxLines` simply isn't drawn.
 *
 * Spoiler model: see [RenderableText]. Each [SpoilerGroupInfo] is painted as ONE particle cover
 * over its line boxes ([buildSpoilerGeometry]) and reveals behind one ripple from the tap point:
 * particles are cleared inside the growing circle and the glyphs fade in behind its front.
 */
@Composable
fun LinkAwareText(
    renderable: RenderableText,
    style: TextStyle,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = true,
    onTextLayout: (TextLayoutResult) -> Unit = {},
) {
    // Key on [renderable.contentKey] (source text identity) rather than `renderable`
    // or its `text` AnnotatedString: RenderableText carries a `spoilerRevealStart`
    // lambda whose identity flips per-recomposition, and `text` itself mutates when
    // a spoiler is revealed (Transparent → onSurface). contentKey is stable across
    // both, so long-press sheet and captured TextLayout survive reactions / edits /
    // expand-toggles / spoiler reveals.
    //
    // The captured layout lives in a plain holder, NOT a snapshot state: every draw-phase reader
    // (block boxes, highlights, spoiler cover, code labels) reads it from the holder, so a text
    // block composes ONCE when it appears instead of twice (the second pass used to be the
    // recomposition triggered by writing the layout from onTextLayout). A relayout always
    // redraws the node, so the draw readers never see a stale layout.
    val layoutHolder = remember(renderable.contentKey) { TextLayoutHolder() }
    // The gesture modifiers ([linkLongPress], [linkPressHighlight]) read the layout from the
    // same holder at each pointer-down, through a provider that is stable per text. They used
    // to take it by value as a pointerInput key, which forced a snapshot copy of the layout and
    // so a second composition of every text with tappable entities; now those compose once too.
    val layoutProvider = remember(layoutHolder) { { layoutHolder.layout } }
    val pressableRanges = renderable.pressableRanges
    var pressedLink by remember(renderable.contentKey) { mutableStateOf<String?>(null) }
    var pressedRange by remember(renderable.contentKey) { mutableStateOf<IntRange?>(null) }

    val linkMod = if (renderable.linkRanges.isNotEmpty()) {
        Modifier.linkLongPress(
            linkRanges = renderable.linkRanges,
            layoutResult = layoutProvider,
            onLongPress = { range -> pressedLink = range.url },
        )
    } else Modifier

    // ---- Pressed-link highlight (all tappable entity kinds) ----
    val linkHighlight = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
    val pressMod = if (pressableRanges.isNotEmpty()) {
        Modifier.linkPressHighlight(
            ranges = pressableRanges,
            layoutResult = layoutProvider,
            onPressedRangeChange = { pressedRange = it },
        )
    } else Modifier
    val highlightMod = if (pressableRanges.isNotEmpty()) {
        Modifier.drawBehind {
            val layout = layoutHolder.layout ?: return@drawBehind
            val range = pressedRange ?: return@drawBehind
            val chars = layout.layoutInput.text
            val len = chars.length
            if (len == 0 || layout.lineCount == 0) return@drawBehind
            // Trim whitespace off the entity edges so the highlight starts/ends exactly
            // where the visible glyphs do, not on a leading/trailing space. Bounded by the
            // last visible glyph: offsets clipped by maxLines may fall in a paragraph the
            // layout never measured, where the offset lookups below can throw.
            val visible = visibleLayoutSpan(range, len, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
                ?: return@drawBehind
            var startOff = visible.first
            var endOff = visible.last + 1
            while (startOff < endOff && chars[startOff].isWhitespace()) startOff++
            while (endOff > startOff && chars[endOff - 1].isWhitespace()) endOff--
            if (endOff <= startOff) return@drawBehind
            val firstLine = layout.getLineForOffset(startOff)
            val lastLine = layout.getLineForOffset(endOff - 1)
            val padH = LINK_HIGHLIGHT_PAD.toPx()
            val padV = LINK_HIGHLIGHT_VPAD.toPx()
            val cr = CornerRadius(LINK_HIGHLIGHT_CORNER.toPx())
            val flat = CornerRadius.Zero
            // Build ONE silhouette across every wrapped line of the run, then fill it in a
            // single pass. Per-line rects were drawn separately before, so a multi-line link
            // read as a stack of fully-rounded pills with a darkened seam where the
            // semi-transparent fills overlapped. Here only the outermost corners are
            // chamfered (top of the first line, bottom of the last) and the interior line
            // edges stay square + flush, so the run reads as one connected highlight.
            val path = Path()
            for (line in firstLine..lastLine) {
                // Clip to THIS line's slice of the link, bounded by the last VISIBLE glyph.
                // Use per-glyph bounding boxes for the edges — getHorizontalPosition at a
                // wrap-boundary offset is ambiguous (resolves to the next line's start ≈ 0),
                // which collapsed the highlight to the first character on wrapped lines.
                val segStart = maxOf(startOff, layout.getLineStart(line))
                val segEnd = minOf(endOff, layout.getLineEnd(line, visibleEnd = true))
                if (segStart >= segEnd) continue
                val firstBox = layout.getBoundingBox(segStart)
                val lastBox = layout.getBoundingBox(segEnd - 1)
                val left = minOf(firstBox.left, lastBox.left)
                val right = maxOf(firstBox.right, lastBox.right)
                val x = (left - padH).coerceAtLeast(0f)
                val r = (right + padH).coerceAtMost(size.width)
                if (r <= x) continue
                val top = layout.getLineTop(line) - if (line == firstLine) padV else 0f
                val bottom = layout.getLineBottom(line) + if (line == lastLine) padV else 0f
                path.addRoundRect(
                    RoundRect(
                        rect = Rect(x, top, r, bottom),
                        topLeft = if (line == firstLine) cr else flat,
                        topRight = if (line == firstLine) cr else flat,
                        bottomRight = if (line == lastLine) cr else flat,
                        bottomLeft = if (line == lastLine) cr else flat,
                    ),
                )
            }
            drawPath(path, linkHighlight)
        }
    } else Modifier

    // ---- Tapped-quote highlight (see [QuoteHighlights]) ----
    // The fragment a reader just tapped in a quote card lights up here, then fades. The
    // alpha is read inside drawBehind, so the fade only redraws — no recomposition.
    val quote = LocalQuoteHighlight.current
    val quoteSpan = remember(renderable.contentKey, quote) {
        quote?.let { quoteRange(renderable.text.text, it.text) }
    }
    val quoteAlpha = remember(quote?.token) { Animatable(0f) }
    val quoteIn = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val quoteOut = MaterialTheme.motionScheme.slowEffectsSpec<Float>()
    if (quote != null && quoteSpan != null) {
        LaunchedEffect(quote.token) {
            // Release the process-wide target once the reader has seen it, or the card
            // would replay the whole fade every time it re-enters composition (scroll back,
            // tab swap). A cancellation counts only after the fade-in completed: a card
            // composed for a frame mid-navigation must not consume the highlight before
            // the landing card shows it. finished() ignores a newer target.
            var seen = false
            try {
                quoteAlpha.animateTo(1f, quoteIn)
                seen = true
                delay(QUOTE_HOLD_MS)
                quoteAlpha.animateTo(0f, quoteOut)
            } finally {
                if (seen) QuoteHighlights.finished(quote)
            }
        }
    }
    val quoteColor = MaterialTheme.colorScheme.primary
    val quoteMod = if (quoteSpan != null) {
        Modifier.drawBehind {
            val layout = layoutHolder.layout ?: return@drawBehind
            val a = quoteAlpha.value
            if (a <= 0f) return@drawBehind
            if (layout.lineCount == 0) return@drawBehind
            val len = layout.layoutInput.text.length
            val lastVisible = layout.getLineEnd(layout.lineCount - 1, visibleEnd = true)
            val visible = visibleLayoutSpan(quoteSpan, len, lastVisible) ?: return@drawBehind
            val start = visible.first
            val end = visible.last + 1
            drawPath(layout.getPathForRange(start, end), quoteColor.copy(alpha = QUOTE_HIGHLIGHT_ALPHA * a))
        }
    } else Modifier

    // ---- Block decorations (quote bar + tint, code box, code language label) ----
    val blockDecorations = renderable.blockDecorations
    // Quotes wear the message's own sender colour (Telegram's rule), multi-colour line included;
    // the theme accent where there is none. Tint and line match the shared AccentFrame.
    val quoteAccent = rememberFrameAccent(LocalPostAccent.current)
    val quoteTint = accentFrameTint(quoteAccent.color1)
    // Reused by every draw (rewound per block), so painting a quote allocates nothing.
    val quoteClip = remember { Path() }
    val quoteStripes = remember { Path() }
    val codeBoxBg = MaterialTheme.colorScheme.surfaceContainerHigh
    val codeLabelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val codeLabelChip = MaterialTheme.colorScheme.surfaceContainerHighest
    val textMeasurer = rememberTextMeasurer()
    val codeLabels = remember(blockDecorations) {
        blockDecorations.filter { it.kind == BlockDecoration.Kind.Code && !it.language.isNullOrBlank() }
    }

    val blockMod = if (blockDecorations.isNotEmpty()) {
        Modifier.drawBehind {
            val layout = layoutHolder.layout ?: return@drawBehind
            val len = layout.layoutInput.text.length
            if (len == 0 || layout.lineCount == 0) return@drawBehind
            // Last character actually laid out — anything past it was clipped by maxLines.
            val lastVisible = layout.getLineEnd(layout.lineCount - 1, visibleEnd = true)
            val corner = CornerRadius(BLOCK_CORNER.toPx())
            val vpad = BLOCK_VPAD.toPx()
            // The backing Text is inset by [BLOCK_VPAD] vertically (see the chain below), but
            // this draw runs in the OUTER node space, so every line coordinate is shifted down
            // by that inset. Folding it in lets the box keep its [vpad] breathing room even
            // when a block sits at the very top or bottom of the post — there the old
            // `coerceAtMost(size.height)` clamped the box flush to the last glyph because the
            // node had no slack past the text. Now the inset provides that slack at both edges.
            val yOff = BLOCK_VPAD.toPx()
            for (deco in blockDecorations) {
                val visible = visibleLayoutSpan(deco.start until deco.end, len, lastVisible) ?: continue
                val s = visible.first
                val eIncl = visible.last
                val firstLine = layout.getLineForOffset(s)
                val lastLine = layout.getLineForOffset(eIncl)
                val top = (yOff + layout.getLineTop(firstLine) - vpad).coerceAtLeast(0f)
                val bottom = (yOff + layout.getLineBottom(lastLine) + vpad).coerceAtMost(size.height)
                if (bottom <= top) continue
                val boxSize = Size(size.width, bottom - top)
                when (deco.kind) {
                    BlockDecoration.Kind.Quote -> {
                        drawRoundRect(quoteTint, Offset(0f, top), boxSize, corner)
                        // Clip the bar to the box's rounded silhouette so its outer
                        // corners get the same chamfer (matches the old QuoteRow look).
                        quoteClip.rewind()
                        quoteClip.addRoundRect(RoundRect(Rect(0f, top, size.width, bottom), corner))
                        // The bar sits on the paragraph's START edge, the side its text indent
                        // is on: the right edge for an RTL paragraph (ar, fa), whatever the
                        // UI direction.
                        val barWidth = QUOTE_BAR_WIDTH.toPx()
                        val rtlParagraph = layout.getParagraphDirection(s) == ResolvedTextDirection.Rtl
                        val barX = if (rtlParagraph) size.width - barWidth else 0f
                        clipPath(quoteClip) {
                            drawAccentLine(
                                accent = quoteAccent,
                                left = barX,
                                top = top,
                                width = barWidth,
                                height = bottom - top,
                                mirror = rtlParagraph,
                                scratch = quoteStripes,
                            )
                        }
                    }
                    BlockDecoration.Kind.Code -> {
                        drawRoundRect(codeBoxBg, Offset(0f, top), boxSize, corner)
                    }
                }
            }
        }
    } else Modifier

    // ---- Spoiler cover + reveal ripple (see RenderableText / SpoilerReveal) ----
    val spoilerGroups = renderable.spoilerGroups
    val spoilerRevealStart = renderable.spoilerRevealStart
    // Particles take the text's own colour, as Telegram tints them with the layout paint.
    val spoilerColor = style.color.takeOrElse { LocalContentColor.current }
    val spoilerMotion = rememberSpoilerMotion()
    val density = LocalDensity.current
    val spoilerFx = remember(renderable.contentKey) { SpoilerTextFx() }
    val spoilerPaints = remember(renderable.contentKey) { HashMap<Int, SpoilerTilePaint>() }
    val spoilerSlop = with(density) { SPOILER_TAP_SLOP.toPx() }

    // Records where a tap lands (Initial pass, never consumed) so the ripple starts under the
    // finger; the reveal itself comes from the spoiler's own click annotation.
    val spoilerTapMod = if (spoilerGroups.isNotEmpty()) {
        Modifier.pointerInput(spoilerFx) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                spoilerFx.lastDown[0] = down.position.x
                spoilerFx.lastDown[1] = down.position.y
            }
        }
    } else Modifier

    // Time fraction of a group's running ripple (draw phase), 1 once it has passed.
    fun rippleFraction(start: Long, maxRadius: Float): Float {
        SpoilerParticles.markRevealing()
        val duration = if (spoilerMotion.reduced) {
            SpoilerRipple.REDUCED_MOTION_FADE_MS
        } else {
            SpoilerRipple.durationMs(maxRadius)
        }
        return SpoilerRipple.fraction(SpoilerParticles.frameTimeMs(), start, duration)
    }

    fun maxRadiusOf(geo: SpoilerGeometry, origin: FloatArray): Float =
        SpoilerRipple.farthestCorner(origin[0], origin[1], geo.left, geo.top, geo.right, geo.bottom)

    // One overlay pass over the content: spoiler cover first, then code language chips.
    // Both sit ON TOP of the glyphs, and a single drawWithContent owns the one drawContent()
    // call (chaining two drawWithContent modifiers would paint the text twice).
    val overlayMod = if (spoilerGroups.isNotEmpty() || codeLabels.isNotEmpty()) {
        Modifier.drawWithContent {
            val canvas = drawContext.canvas.nativeCanvas
            // Line-box geometry per group, rebuilt ONLY when the text layout changes — never per
            // frame (cached in the holder on layout identity).
            val spoilerGeometry = layoutHolder.spoilerGeometry(
                groups = spoilerGroups,
                cornerPx = SPOILER_CORNER.toPx(),
                insetPx = SPOILER_INSET.toPx(),
            )
            // A running ripple masks the freshly revealed glyphs outside its front, which needs
            // an offscreen layer — only for the few hundred ms of a reveal, never while idle.
            var rippling = false
            if (!spoilerMotion.reduced) {
                for (geo in spoilerGeometry) {
                    val start = spoilerRevealStart(geo.groupId)
                    if (start <= SPOILER_COVERED) continue
                    val origin = spoilerFx.origin(geo, spoilerSlop)
                    if (rippleFraction(start, maxRadiusOf(geo, origin)) < 1f) {
                        rippling = true
                        break
                    }
                }
            }
            if (rippling) {
                val save = canvas.saveLayer(0f, 0f, size.width, size.height, null)
                drawContent()
                for (geo in spoilerGeometry) {
                    val start = spoilerRevealStart(geo.groupId)
                    if (start <= SPOILER_COVERED) continue
                    val origin = spoilerFx.origin(geo, spoilerSlop)
                    val maxRadius = maxRadiusOf(geo, origin)
                    val fraction = rippleFraction(start, maxRadius)
                    if (fraction >= 1f) continue
                    val radius = SpoilerRipple.radius(SpoilerRipple.EaseInQuad.transform(fraction), maxRadius)
                    spoilerFx.erase(canvas, geo, origin, radius.coerceAtLeast(1f))
                }
                canvas.restoreToCount(save)
            } else {
                drawContent()
            }
            for (geo in spoilerGeometry) {
                val start = spoilerRevealStart(geo.groupId)
                if (start == SPOILER_SETTLED) continue
                val paint = spoilerPaints.getOrPut(geo.groupId) { SpoilerTilePaint(SpoilerTileKind.Text, geo.seed) }
                if (start == SPOILER_COVERED) {
                    drawSpoilerParticles(paint, spoilerMotion, spoilerColor, path = geo.cover)
                    continue
                }
                if (spoilerMotion.reduced) {
                    val fraction = rippleFraction(start, 0f)
                    if (fraction < 1f) {
                        drawSpoilerParticles(paint, spoilerMotion, spoilerColor, alpha = 1f - fraction, path = geo.cover)
                    }
                    continue
                }
                val origin = spoilerFx.origin(geo, spoilerSlop)
                val maxRadius = maxRadiusOf(geo, origin)
                val fraction = rippleFraction(start, maxRadius)
                if (fraction >= 1f) continue
                // `SpoilerEffect`: particles vanish inside the circle and the rest fade with it.
                val eased = SpoilerRipple.EaseInQuad.transform(fraction)
                val save = canvas.save()
                canvas.clipOutPath(spoilerFx.circle(origin, SpoilerRipple.radius(eased, maxRadius)))
                drawSpoilerParticles(paint, spoilerMotion, spoilerColor, alpha = 1f - eased, path = geo.cover)
                canvas.restoreToCount(save)
            }
            val layout = layoutHolder.layout
            if (layout != null && codeLabels.isNotEmpty() && layout.lineCount > 0) {
                val len = layout.layoutInput.text.length
                val lastVisible = layout.getLineEnd(layout.lineCount - 1, visibleEnd = true)
                val pad = CODE_LABEL_PAD.toPx()
                for (deco in codeLabels) {
                    val lang = deco.language ?: continue
                    if (len == 0 || deco.start >= lastVisible) continue
                    val line = layout.getLineForOffset(deco.start.coerceIn(0, len - 1))
                    val measured = textMeasurer.measure(
                        text = lang,
                        style = TextStyle(
                            color = codeLabelColor,
                            fontSize = CODE_LABEL_FONT,
                            fontFamily = FontFamily.Monospace,
                        ),
                    )
                    val tw = measured.size.width.toFloat()
                    val th = measured.size.height.toFloat()
                    // Opaque chip in the box's top-right corner so the label stays legible
                    // even when the first code line runs long underneath it.
                    val chipW = tw + pad
                    val chipH = th + pad * 0.5f
                    val chipLeft = (size.width - chipW - pad).coerceAtLeast(0f)
                    val chipTop = (layout.getLineTop(line) + BLOCK_VPAD.toPx()).coerceAtLeast(0f)
                    drawRoundRect(
                        color = codeLabelChip,
                        topLeft = Offset(chipLeft, chipTop),
                        size = Size(chipW, chipH),
                        cornerRadius = CornerRadius(CODE_LABEL_CORNER.toPx()),
                    )
                    drawText(measured, topLeft = Offset(chipLeft + pad * 0.5f, chipTop + pad * 0.25f))
                }
            }
        }
    } else Modifier

    // Covered spoilers stay out of the semantics tree: what a screen reader (or any other
    // accessibility service) gets says "hidden text", which itself reveals them on activation.
    // Outermost on the Text's own node, so it overrides the text the Text publishes.
    val revealSpoilers = renderable.onRevealSpoilers
    val spoilerSemantics = if (revealSpoilers != null) {
        val hiddenLabel = stringResource(R.string.spoiler_text_hidden)
        val revealLabel = stringResource(R.string.spoiler_text_reveal)
        val spoken = remember(renderable.text, spoilerGroups, hiddenLabel, revealSpoilers) {
            redactSpoilers(renderable.text, spoilerGroups, hiddenLabel, revealSpoilers)
        }
        Modifier.semantics {
            this.text = spoken
            customActions = listOf(
                CustomAccessibilityAction(revealLabel) {
                    revealSpoilers()
                    true
                },
            )
        }
    } else Modifier

    Text(
        text = renderable.text,
        inlineContent = renderable.inlineContent,
        style = style,
        maxLines = maxLines,
        overflow = overflow,
        softWrap = softWrap,
        onTextLayout = { layout ->
            layoutHolder.layout = layout
            onTextLayout(layout)
        },
        // Draw order (behind → front): block boxes, pressed-link highlight, then the
        // glyphs, then spoiler cover / code labels on top.
        //
        // [blockMod] sits OUTSIDE the vertical padding so its boxes can paint into the inset
        // strip that gives edge-of-post blocks their breathing room; every modifier after the
        // padding (gestures, link highlight, overlay) runs in the inset text space, so their
        // coordinates stay aligned with the laid-out glyphs (gesture hit-testing reads
        // positions relative to its own node — keep it text-relative). The padding collapses
        // to zero when the post has no blocks, so plain text is unaffected.
        modifier = modifier
            .then(spoilerSemantics)
            .then(blockMod)
            .padding(vertical = if (blockDecorations.isNotEmpty()) BLOCK_VPAD else 0.dp)
            .then(linkMod)
            .then(pressMod)
            .then(quoteMod)
            .then(highlightMod)
            .then(spoilerTapMod)
            .then(overlayMod),
    )

    pressedLink?.let { url ->
        LinkActionsSheet(url = url, onDismiss = { pressedLink = null })
    }
}

/**
 * The last [TextLayoutResult] of one [LinkAwareText], plus the spoiler geometry derived from it.
 * Plain fields, not snapshot state: written from `onTextLayout` (measure) and read only in the
 * draw phase, which always follows a relayout — so nothing has to recompose to see it. Main
 * thread only.
 */
private class TextLayoutHolder {
    var layout: TextLayoutResult? = null

    private var geometryLayout: TextLayoutResult? = null
    private var geometryGroups: List<SpoilerGroupInfo>? = null
    private var geometry: List<SpoilerGeometry> = emptyList()

    /** Spoiler geometry for the current [layout], rebuilt only when the layout or [groups] change. */
    fun spoilerGeometry(groups: List<SpoilerGroupInfo>, cornerPx: Float, insetPx: Float): List<SpoilerGeometry> {
        val current = layout ?: return emptyList()
        if (current !== geometryLayout || groups != geometryGroups) {
            geometry = buildSpoilerGeometry(current, groups, cornerPx, insetPx)
            geometryLayout = current
            geometryGroups = groups
        }
        return geometry
    }
}

/** Rounding of a spoiler run's ends (Telegram Web A's `border-radius` on the cover). */
private val SPOILER_CORNER = 4.dp

/** Vertical inset of the particles inside a line box (`SpoilerEffect.VERTICAL_PADDING_DP`). */
private val SPOILER_INSET = 2.5.dp

/** How far off a spoiler a tap may land and still be taken as its ripple origin. */
private val SPOILER_TAP_SLOP = 24.dp

/** How long a tapped quote stays fully lit before it fades. */
private const val QUOTE_HOLD_MS = 1_600L

/** Peak opacity of the tapped-quote highlight over the primary colour. */
private const val QUOTE_HIGHLIGHT_ALPHA = 0.28f
