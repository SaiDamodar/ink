package home.sai.ink.lg

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.channels.Channel
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * glass-popup.tsx's React part, as one composable: [LgPopup] is `<GlassPopupAnchor/>` + `<GlassPopupSurface/>` + `useGlassPopup`.
 * The control stays inline (a glass of its own while shut: swell, pull, press light); the surface is composed in the overlay
 * host and refracts the real content; the control is hidden while the popup is out and the popup draws it (see LgPopupMotion).
 */

/** What differs between the components that use the popup: the control's size and the surface's. All dp (css px). */
data class LgPopupSpec(
    val triggerHeight: Dp = 48.dp,
    val triggerPadStart: Dp = 20.dp,
    val triggerPadEnd: Dp = 20.dp,
    val triggerGap: Dp = 8.dp,
    val triggerTextSize: TextUnit = 15.sp,
    val triggerWeight: FontWeight = FontWeight.Medium,
    /** The control fills the width it is given (a select's). */
    val triggerFill: Boolean = false,
    /** Content of the control spread to both ends (a select: the value, and the arrow). */
    val triggerSpread: Boolean = false,
    val surfaceRadius: Dp = 24.dp,
    val surfacePadding: Dp = 6.dp,
    val surfaceMinWidth: Dp = 0.dp,
    /** A fixed width (a popover's w-72), or null: as wide as its content. */
    val surfaceWidth: Dp? = null,
    val surfaceTextSize: TextUnit = 15.sp,
)

/** What a popup's content can ask of it: close it (a menu item, a popover's Close), its glass tone, its motion (the item queue). */
val LocalLgPopupMotion = compositionLocalOf<LgPopupMotion?> { null }
val LocalLgPopupClose = compositionLocalOf<() -> Unit> { {} }
/** The glass reads as light: dark text on it (`data-glass-tone=light`), else white. */
val LocalLgPopupLight = compositionLocalOf { true }
/** Bumped when a morphing control's label comes back: [LgPopupText] plays its letters again. */
val LocalLgPopupLabelTurn = compositionLocalOf { 0 }

internal val LgInk = Color(0xFF171717)

// ===================================================================================================== the popup

/**
 * A control and the surface it opens as one body of liquid glass. [opening]: [LgPopupOpening.Stretch] swells out of the control
 * and holds on by a neck that thins and snaps (Select, Dropdown Menu); [Morph] the control becomes the surface (Popover);
 * [Grow] the control's outline grows into the surface (Menu). Closing plays the motion backwards.
 *
 * @param label the control's content (put plain text in [LgPopupText] to have it come back letter by letter after a morph).
 * @param over the surface lies over its control: centred on it, or from its edge ([side] says which way it grows).
 * @param matchWidth the surface is exactly as wide as the control (Select).
 */
@Composable
fun LgPopup(
    open: Boolean,
    onOpenChange: (Boolean) -> Unit,
    label: @Composable RowScope.() -> Unit,
    modifier: Modifier = Modifier,
    opening: LgPopupOpening = LgPopupOpening.Stretch,
    from: LgPopupFrom = LgPopupFrom.Top,
    tempo: LgTempo? = null,
    matchWidth: Boolean = false,
    spec: LgPopupSpec = LgPopupSpec(),
    side: LgSide = LgSide.Bottom,
    align: LgAlign = LgAlign.Center,
    sideOffset: Dp = 12.dp,
    alignOffset: Dp = 0.dp,
    over: LgOver? = null,
    enabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val root = LocalLgRoot.current
    val d = LocalDensity.current.density
    val motion = remember(opening, from, matchWidth) { LgPopupMotion(opening, from, matchWidth) }
    motion.quick = tempo == LgTempo.Quick
    motion.isOpen = open
    motion.panelRadius = spec.surfaceRadius.value
    motion.listPad = spec.surfacePadding.value
    val g = remember { LgGlass() }
    if (root != null) {
        g.surface = root.surface
        motion.readColours(root.surface.red, root.surface.green, root.surface.blue)
    }
    val toneColor = if (root != null) g.toneColor() else LgInk
    val wake = remember { Channel<Unit>(Channel.CONFLATED) }
    val press = remember { floatArrayOf(Float.NaN, Float.NaN) }
    val lastOpen = remember { booleanArrayOf(false) }
    val currentOpenChange by androidx.compose.runtime.rememberUpdatedState(onOpenChange)

    // The control swells as if hovered when its surface lands back in it (settle), a morph's label comes back (LgPopupText).
    LaunchedEffect(motion, g) {
        motion.onLanded = {
            if (!(motion.morphs && LgMorphTune.closeSoft > 0.5f)) {
                g.hovered = true; g.wake?.invoke()
            }
        }
    }
    LaunchedEffect(motion.released) {
        if (motion.released && g.hovered && !g.disabled) {
            // (SETTLE: the swell lasts this long, then lets go: 0.16 s.)
            kotlinx.coroutines.delay(160)
            g.hovered = false; g.wake?.invoke()
        }
    }

    SideEffect {
        if (open && !lastOpen[0]) {
            motion.begin(g, press[0], press[1])
            wake.trySend(Unit)
        } else if (!open && lastOpen[0]) wake.trySend(Unit)
        lastOpen[0] = open
    }
    // The motion's loop: one frame callback while it moves, nothing at rest.
    LaunchedEffect(motion, root) {
        while (true) {
            wake.receive()
            var last = 0L
            var go = true
            while (go) {
                withFrameNanos { now ->
                    val dt = if (last == 0L) 1f / 60f else min((now - last) / 1e9f, 1f / 30f)
                    last = now
                    val moving = motion.step(dt, root?.still == true)
                    motion.measure()
                    motion.tick.bump()
                    go = moving || (motion.isOpen && !motion.hasPanel)
                }
            }
        }
    }

    val hidden = open || !motion.released
    val shape = RoundedCornerShape(percent = 50)
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier
            .graphicsLayer { alpha = if (hidden) 0f else 1f }
            .then(if (spec.triggerFill) Modifier.fillMaxWidth() else Modifier)
            .height(spec.triggerHeight)
            .onGloballyPositioned { c ->
                val p = c.positionInWindow()
                motion.aL = p.x / d; motion.aT = p.y / d; motion.aW = c.size.width / d; motion.aH = c.size.height / d
                if (motion.active) { motion.measure(); motion.tick.bump() }
            }
            .liquidGlass(shape = shape, material = LgMaterial.Clear, tint = 0.6f, pull = true, enabled = enabled, state = g)
            .pointerInput(motion) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent(PointerEventPass.Initial)
                        if (e.type == PointerEventType.Press) {
                            val c = e.changes.firstOrNull() ?: continue
                            val o = motion
                            press[0] = o.aL + c.position.x / d; press[1] = o.aT + c.position.y / d
                        }
                    }
                }
            }
            .clickable(interaction, null, enabled = enabled && !hidden, role = Role.Button) { currentOpenChange(!open) }
            .padding(start = spec.triggerPadStart, end = spec.triggerPadEnd),
        horizontalArrangement = if (spec.triggerSpread) Arrangement.SpaceBetween else Arrangement.spacedBy(spec.triggerGap, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(LocalContentColor provides toneColor, LocalLgPopupLabelTurn provides motion.labelTurn) {
            ProvideTextStyle(TextStyle(fontSize = spec.triggerTextSize, fontWeight = spec.triggerWeight)) { label() }
        }
    }

    val mounted = open || !motion.released
    LgOverlay(visible = mounted, onBack = if (open) ({ currentOpenChange(false) }) else null) {
        LgPopupLayer(motion, spec, side, align, sideOffset, alignOffset, over, toneColor, open, { currentOpenChange(false) }, label, content)
    }
}

// ===================================================================================================== the layer

@Composable
private fun BoxScope.LgPopupLayer(
    motion: LgPopupMotion, spec: LgPopupSpec, side: LgSide, align: LgAlign, sideOffset: Dp, alignOffset: Dp, over: LgOver?, toneColor: Color,
    open: Boolean, close: () -> Unit, label: @Composable RowScope.() -> Unit, content: @Composable ColumnScope.() -> Unit,
) {
    val ctl = LocalLgOverlay.current ?: return
    val root = LocalLgRoot.current ?: return
    val d = LocalDensity.current.density
    ctl.density = d
    val glassLayer = rememberGraphicsLayer()
    val backLayer = rememberGraphicsLayer()
    val painter = remember { LgPopupPainter(glassLayer, backLayer) }

    // A press outside closes it (and goes no further: the page below does not answer a press that only closes a surface).
    if (open) Box(Modifier.fillMaxSize().pointerInput(motion) { detectTapGestures(onPress = { close() }) })

    // The glass: the control's and the surface's, one shape.
    Spacer(
        Modifier.fillMaxSize().drawBehind {
            motion.tick.value
            if (!motion.measured) return@drawBehind
            val ox = ctl.winX; val oy = ctl.winY
            val ok = LgShaderRepo.supported && root.hasSource && LgShaderRepo.get(LgShaders.BLOB) != null
            if (!ok) { drawPopupFallback(motion, ox, oy); return@drawBehind }
            surfaceShadow(motion, ox, oy)
            for (i in 0 until motion.passCount()) {
                fillPass(painter, motion, i)
                if (!drawPopupLens(root, painter, ox, oy)) { drawPopupFallback(motion, ox, oy); break }
            }
        },
    )

    // The control, where it was: its label lies on the glass (it sways with it, and goes as the glass leaves it).
    Row(
        Modifier
            .offset { motion.tick.value; IntOffset((motion.aL * d - ctl.winX).roundToInt(), (motion.aT * d - ctl.winY).roundToInt()) }
            .layout { m, _ ->
                val w = max(1, (motion.aW * d).roundToInt()); val h = max(1, (motion.aH * d).roundToInt())
                val p = m.measure(Constraints.fixed(w, h))
                layout(w, h) { p.place(0, 0) }
            }
            .graphicsLayer {
                motion.tick.value
                translationX = motion.labelDx * d; translationY = motion.labelDy * d
                scaleX = motion.labelScaleX; scaleY = motion.labelScaleY
                alpha = motion.labelAlpha
                val b = motion.labelBlurDp * d
                renderEffect = if (b > 0.3f) BlurEffect(b, b, TileMode.Decal) else null
            }
            .pointerInput(open) { if (open) detectTapGestures(onPress = { close() }) }
            .padding(start = spec.triggerPadStart, end = spec.triggerPadEnd),
        horizontalArrangement = if (spec.triggerSpread) Arrangement.SpaceBetween else Arrangement.spacedBy(spec.triggerGap, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(LocalContentColor provides toneColor, LocalLgPopupLabelTurn provides 0) {
            ProvideTextStyle(TextStyle(fontSize = spec.triggerTextSize, fontWeight = spec.triggerWeight)) { label() }
        }
    }

    // The surface's content, in its place.
    Layout(
        content = {
            CompositionLocalProvider(
                LocalLgPopupMotion provides motion, LocalLgPopupClose provides close, LocalLgPopupLight provides motion.lightTone,
                LocalContentColor provides toneColor,
            ) {
                ProvideTextStyle(TextStyle(fontSize = spec.surfaceTextSize)) {
                    Box(Modifier.padding(spec.surfacePadding)) {
                        Column(
                            Modifier.fillMaxWidth().graphicsLayer {
                                motion.tick.value
                                val dd = density
                                alpha = motion.listOut.coerceIn(0f, 1f)
                                translationX = motion.listTx * dd; translationY = motion.listTy * dd
                                scaleX = motion.listSx; scaleY = motion.listSy
                                if (motion.clipOn) {
                                    clip = true
                                    shape = InsetRound(motion.clipT * dd, motion.clipR * dd, motion.clipB * dd, motion.clipL * dd, motion.clipRx * dd, motion.clipRy * dd)
                                } else { clip = false; shape = androidx.compose.ui.graphics.RectangleShape }
                                val b = motion.listSoftDp * dd
                                // (Under about 2 device px the blur is dropped: SOFT_MIN in the source.)
                                renderEffect = if (b >= 2f) BlurEffect(b, b, TileMode.Decal) else null
                            },
                        ) { content() }
                    }
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val m = measurables.first()
        val maxW = max(1, constraints.maxWidth - (16f * d).roundToInt())
        val maxH = max(1, constraints.maxHeight - (16f * d).roundToInt())
        var w = when {
            motion.matchWidth -> (motion.aW * d).roundToInt()
            spec.surfaceWidth != null -> (spec.surfaceWidth.value * d).roundToInt()
            else -> try { m.maxIntrinsicWidth(maxH) } catch (_: Throwable) { maxW }
        }
        w = min(max(w, (spec.surfaceMinWidth.value * d).roundToInt()), maxW)
        val p = m.measure(Constraints(minWidth = w, maxWidth = w, minHeight = 0, maxHeight = maxH))
        val sl = ctl.winX / d; val st = ctl.winY / d
        val before = motion.cL + motion.cT * 3f + motion.cW * 7f + motion.cH * 11f
        motion.place(p.width / d, p.height / d, sl, st, sl + constraints.maxWidth / d, st + constraints.maxHeight / d, side, align, sideOffset.value, alignOffset.value, over)
        if (before != motion.cL + motion.cT * 3f + motion.cW * 7f + motion.cH * 11f && motion.active) { motion.measure(); motion.tick.bump() }
        layout(constraints.maxWidth, constraints.maxHeight) {
            p.place((motion.cL * d - ctl.winX).roundToInt(), (motion.cT * d - ctl.winY).roundToInt())
        }
    }
}

/** `inset(t r b l round rx / ry)` of the list's own box (px): glass-popup.tsx's `--glass-clip`. */
private class InsetRound(val t: Float, val r: Float, val b: Float, val l: Float, val rx: Float, val ry: Float) : Shape {
    override fun createOutline(size: androidx.compose.ui.geometry.Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val left = l; val top = t
        val right = max(left, size.width - r); val bottom = max(top, size.height - b)
        val half = CornerRadius(min(rx, (right - left) / 2f).coerceAtLeast(0f), min(ry, (bottom - top) / 2f).coerceAtLeast(0f))
        return Outline.Rounded(RoundRect(left, top, right, bottom, half))
    }
}

// ===================================================================================================== items

/**
 * An option of the surface's queue (`--glass-i`): it comes in one after another, rising 6 px as it fades up; closing fades them
 * out together. [base] is the opacity it settles at (a disabled one: 0.4). Outside a popup it is no-op.
 */
@Composable
fun Modifier.lgPopupItem(index: Int, base: Float = 1f): Modifier {
    val m = LocalLgPopupMotion.current ?: return this
    SideEffect { m.noteItem(index) }
    return this.graphicsLayer {
        m.tick.value
        val fade = max(LgGooey.itemsFade, 0.01f)
        val inn = lgClamp((m.items - index * LgGooey.itemsGap) / fade)
        alpha = base * inn
        translationY = (1f - inn) * 6f * density
    }
}

/**
 * A press on this lights the surface where it lands (a choice in a list, or `data-glass-pick`: a popover's Close). The
 * light stays around the choice and leaves with the surface.
 */
@Composable
fun Modifier.lgPopupPick(enabled: Boolean = true): Modifier {
    val m = LocalLgPopupMotion.current ?: return this
    val d = LocalDensity.current.density
    val origin = remember { floatArrayOf(0f, 0f) }
    return this
        .onGloballyPositioned { val p = it.positionInWindow(); origin[0] = p.x; origin[1] = p.y }
        .pointerInput(m, enabled) {
            if (!enabled) return@pointerInput
            awaitPointerEventScope {
                while (true) {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    if (e.type == PointerEventType.Press) {
                        val c = e.changes.firstOrNull() ?: continue
                        m.light((origin[0] + c.position.x) / d, (origin[1] + c.position.y) / d, 1f, true)
                    }
                }
            }
        }
}

private val EaseOutText = CubicBezierEasing(0f, 0f, 0.58f, 1f)

/**
 * glass-popup.tsx `GlassPopupText`: the label of a morphing control, coming back letter by letter the moment its surface is
 * back in, each letter out of a blur and the dark (`glass-char`: 0.4 s ease-out, 10 ms between letters). [delay] seconds.
 */
@Composable
fun LgPopupText(text: String, modifier: Modifier = Modifier, delay: Float = 0f, color: Color = LocalContentColor.current) {
    val turn = LocalLgPopupLabelTurn.current
    val d = LocalDensity.current.density
    val progress = remember(turn) { Animatable(if (turn > 0) 0f else 1f) }
    val total = 0.4f + text.length * 0.01f + delay
    LaunchedEffect(turn) { if (turn > 0) progress.animateTo(1f, tween((total * 1000).toInt(), easing = LinearEasing)) }
    if (turn == 0 || progress.value >= 1f) { Text(text, modifier, color, maxLines = 1); return }
    Row(modifier) {
        text.forEachIndexed { i, ch ->
            Text(
                ch.toString(), color = lerp(Color.Black, color, 1f), maxLines = 1,
                modifier = Modifier.graphicsLayer {
                    val t = ((progress.value * total - delay - i * 0.01f) / 0.4f).coerceIn(0f, 1f)
                    val e = EaseOutText.transform(t)
                    alpha = e
                    val b = 10f * (1f - e) * d
                    renderEffect = if (b > 0.3f) BlurEffect(b, b, TileMode.Decal) else null
                    compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen
                },
            )
        }
    }
}
