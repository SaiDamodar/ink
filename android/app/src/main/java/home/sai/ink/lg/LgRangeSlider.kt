package home.sai.ink.lg

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.max as fMax
import kotlin.math.min as fMin

/*
 * controls/RangeSlider.tsx. A range slider with a glass thumb: a small pill at rest that opens into a wide lens while you
 * hold it. Drag the glass, or press the track to bring it there; held, the thumb swells into a clear lens that bends the
 * track and the fill beneath it and squashes / stretches with its speed. Keyboard (UI SDK's slider): arrows, Home, End,
 * Page Up / Down (largeStep = range / 10). Not ported: `name` (form input).
 */

/** RangeSlider.tsx `trackHeights`: 8 / 12 / 18 / 26 px (dp). */
enum class LgSliderSize(val track: Float) { Sm(8f), Md(12f), Lg(18f), Xl(26f) }

// The hero slider's design units (params.ts / engine.ts).
private const val TRACK = 32f
private const val LENS_W = 245f
private const val LENS_H = 120f
private const val REST_W = 132f
private const val REST_H = 68f
private const val PRESS_LEAD = 22f
private const val MARGIN_X = 80f
private const val MARGIN_TOP = 80f
private const val MARGIN_BOTTOM = 220f

private class SliderSim(fraction: Float) {
    val value = LgSpring(fraction)
    val press = LgSpring()
    var stretch = 0f
    var pressed = false
}

@Composable
fun GlassRangeSlider(
    modifier: Modifier = Modifier,
    value: Float = 50f,
    onChange: ((Float) -> Unit)? = null,
    min: Float = 0f,
    max: Float = 100f,
    step: Float = 1f,
    label: String = "Volume",
    theme: LgCtlTheme? = null,
    /** Colour of the filled part of the track; defaults to the kit's blue. */
    color: Color? = null,
    size: LgSliderSize = LgSliderSize.Md,
    startIcon: LgCtlGlyphName? = null,
    endIcon: LgCtlGlyphName? = null,
    showValue: Boolean = true,
    /** At rest: 1 (default) = a flat white pill, 0 = clear glass. Held, it is always clear glass. */
    restFrost: Float = 1f,
    refraction: Float = 37f,
    dispersion: Float = 0.12f,
    rimIntensity: Float = 0.55f,
    magnification: Float = 0f,
    motionStretch: Float = 3f,
    motionSmoothing: Float = 30f,
    pressSpeed: Float = LgControlPhysics.PRESS.omega,
    pressBounce: Float = 1f - LgControlPhysics.PRESS.zeta,
) {
    val th = lgCtlTheme(theme)
    val tokens = th.tokens
    val synced = rememberLgCtlSynced(value, onChange)
    val current = synced.value
    val d = LocalDensity.current.density
    var areaPx by remember { mutableIntStateOf(0) }
    val areaW = areaPx / d

    val unit = size.track / TRACK
    val length = fMax(areaW / unit, 1f)
    val areaH = REST_H * unit + 8f
    val fraction = if (max > min) lgSaturate((current - min) / (max - min)) else 0f
    val sim = remember { SliderSim(fraction) }
    val optics = LgControlPhysics.sliderOptics.let { lgCtlOptics(it, refraction = refraction, dispersion = dispersion, rimIntensity = rimIntensity, magnification = magnification) }

    // The latest props, for the frame loop and the gestures (read at call time).
    val fractionNow by rememberUpdatedState(fraction)
    val lengthNow by rememberUpdatedState(length)
    val restFrostNow by rememberUpdatedState(restFrost)
    val opticsNow by rememberUpdatedState(optics)
    val stretchNow by rememberUpdatedState(motionStretch)
    val smoothNow by rememberUpdatedState(motionSmoothing)
    val pressSpeedNow by rememberUpdatedState(pressSpeed)
    val pressBounceNow by rememberUpdatedState(pressBounce)
    val minNow by rememberUpdatedState(min)
    val maxNow by rememberUpdatedState(max)
    val stepNow by rememberUpdatedState(step)
    val unitNow by rememberUpdatedState(unit)
    val areaWNow by rememberUpdatedState(areaW)
    val lensTmp = remember { LgControlPhysics.LensState() }

    /** The thumb's centre (design units) and its lens (RangeSlider.tsx `glassCenter`). */
    fun glassCenter(out: LgControlPhysics.LensState): Float {
        val s = sim
        LgControlPhysics.pressedLens(s.press.x, REST_W, REST_H, LENS_W, LENS_H, restFrostNow, out, opticsNow)
        val pc = lgSaturate(s.press.x)
        val inset = out.hx * (1f - 0.44f * pc)
        return fMin(lengthNow - inset, fMax(inset, s.value.x * lengthNow - PRESS_LEAD * pc))
    }

    val view = rememberLgCtlView { dt, reduced ->
        val s = sim
        val pressTarget = if (s.pressed) 1f else 0f
        if (reduced) {
            s.value.x = fractionNow; s.value.v = 0f
            s.press.x = pressTarget; s.press.v = 0f
            s.stretch = 0f
            false
        } else {
            val moving = lgStepSpring(s.value, fractionNow, fMax(smoothNow, 0.01f), 1f, dt)
            // Velocity-driven squash & stretch
            val speed = s.value.v * lengthNow
            val stretch = fMax(-0.04f, fMin(0.04f, speed * 3e-5f * stretchNow))
            s.stretch += (stretch - s.stretch) * fMin(1f, dt * 18f)
            val zeta = fMin(1f, fMax(0.05f, 1f - pressBounceNow))
            val pressing = lgStepSpring(s.press, pressTarget, fMax(pressSpeedNow, 0.01f), zeta, dt)
            moving || pressing || abs(s.stretch) > 1e-4f
        }
    }
    LaunchedEffect(fraction, length) { view.wake() }
    var focused by remember { mutableStateOf(false) }
    val accent = color ?: Color(tokens.accent)
    val track = Color(tokens.track)

    fun setCurrent(v: Float) { synced.update(v) }
    fun setFraction(f: Float) {
        val raw = minNow + lgSaturate(f) * (maxNow - minNow)
        setCurrent(fMin(maxNow, fMax(minNow, lgJsRound(raw / stepNow) * stepNow)))
    }
    val slop = LocalViewConfiguration.current.touchSlop

    Column(modifier.widthIn(max = 448.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (label.isNotEmpty() || showValue) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = th.text)
                if (showValue) Text(lgJsRound(current).toInt().toString(), style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"), color = th.muted)
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            val iconSize = fMax(14f, size.track + 4f).dp
            if (startIcon != null) LgCtlGlyph(startIcon, size = iconSize, color = th.muted)
            Box(
                Modifier
                    .weight(1f)
                    .height(areaH.dp)
                    .onSizeChanged { areaPx = it.width }
                    .lgCtlFocusRing(focused, RoundedCornerShape(percent = 50), 4.dp)
                    .lgCtlCanvas(
                        view, canvasW = areaW + MARGIN_X * 2f * unit, canvasH = (MARGIN_TOP + MARGIN_BOTTOM) * unit,
                        marginX = MARGIN_X * unit, marginTop = MARGIN_TOP * unit - areaH / 2f, unit = unit, theme = th, active = areaPx > 0,
                        drawBack = {
                            lgCtlDrawTrack(
                                x = MARGIN_X * unit, y = MARGIN_TOP * unit, length = areaW, height = TRACK * unit,
                                fillEnd = (MARGIN_X + sim.value.x * length) * unit, track = track, accent = accent,
                            )
                        },
                        lens = { st ->
                            val x = glassCenter(st)
                            val s = sim
                            st.x = MARGIN_X + x
                            st.y = MARGIN_TOP
                            st.stretchX = 1f + abs(s.stretch)
                            st.stretchY = 1f - abs(s.stretch) * 0.45f
                            st.shiftX = s.stretch * -60f
                            // The resting thumb is a white pill in both themes; it turns to glass only while held.
                            st.frostCenter = 0xFFFFFFFF.toInt(); st.frostEdge = 0xFFE9EBEF.toInt(); st.visible = true
                        },
                    )
                    .onFocusChanged { focused = it.isFocused }
                    .onKeyEvent { e ->
                        val big = (maxNow - minNow) / 10f
                        val delta = when (e.key) {
                            Key.DirectionRight, Key.DirectionUp -> stepNow
                            Key.DirectionLeft, Key.DirectionDown -> -stepNow
                            Key.PageUp -> big
                            Key.PageDown -> -big
                            else -> return@onKeyEvent false
                        }
                        if (e.type == KeyEventType.KeyDown) { setCurrent(fMin(maxNow, fMax(minNow, synced.value + delta))); true } else e.type == KeyEventType.KeyUp
                    }
                    .onKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                        when (e.key) {
                            Key.MoveHome -> { setCurrent(minNow); true }
                            Key.MoveEnd -> { setCurrent(maxNow); true }
                            else -> false
                        }
                    }
                    .focusable()
                    .semantics {
                        if (label.isNotEmpty()) contentDescription = label
                        val steps = if (step > 0f && max > min) (((max - min) / step).toInt() - 1).coerceAtLeast(0) else 0
                        progressBarRangeInfo = ProgressBarRangeInfo(current.coerceIn(min, max), min..max, steps)
                        stateDescription = lgJsRound(current).toInt().toString()
                        setProgress { v -> setCurrent(fMin(max, fMax(min, v))); true }
                    }
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
                            val dd = density
                            val s = sim
                            s.pressed = true
                            view.pointerDown((view.winX + down.position.x) / dd, (view.winY + down.position.y) / dd)
                            val x = down.position.x / dd
                            val gx = glassCenter(lensTmp)
                            val before = synced.value
                            var start = fractionNow
                            // Clicked the track rather than the glass: jump there, then drag relative to it.
                            if (abs(x / unitNow - gx) > lensTmp.hx + 8f) { start = x / areaWNow; setFraction(start) }
                            val startX = x
                            val startFraction = start
                            var moved = false
                            var claimed = down.type == PointerType.Mouse
                            var cancelled = false
                            var totalDx = 0f; var totalDy = 0f
                            val touchStart = down.position
                            while (true) {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull { it.id == down.id }
                                if (ch == null || ch.isConsumed) { cancelled = true; break }
                                if (!ch.pressed) { ch.consume(); break }
                                val lx = ch.position.x / dd
                                if (!claimed) {
                                    totalDx = ch.position.x - touchStart.x; totalDy = ch.position.y - touchStart.y
                                    // touch-pan-y: a vertical pan is the page's.
                                    if (abs(totalDx) > slop || abs(totalDy) > slop) {
                                        if (abs(totalDy) > abs(totalDx)) { cancelled = true; break }
                                        claimed = true
                                    }
                                }
                                val dx = lx - startX
                                if (abs(dx) > 3f) moved = true
                                setFraction(startFraction + dx / areaWNow)
                                if (claimed) ch.consume()
                                view.wake()
                            }
                            s.pressed = false
                            view.pointerUp()
                            // A touch the page took for a scroll leaves the value as it found it.
                            if (cancelled && !moved) setCurrent(before)
                            view.wake()
                        }
                    },
            ) {}
            if (endIcon != null) LgCtlGlyph(endIcon, size = iconSize, color = th.muted)
        }
    }
}
