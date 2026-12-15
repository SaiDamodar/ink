package home.sai.ink.lg

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.hypot

/*
 * controls/Checkbox.tsx (+ its exported `useGlassCap`, shared with the kit's RadioGroup). A checkbox under a cap of clear
 * glass: the box and its mark are always seen through the lens. Not ported: `name` (form input).
 */

enum class LgCheckboxShape { Rounded, Circle }

/** Checkbox.tsx `boxSizes`: 18 / 22 / 28 px (dp). */
enum class LgCheckboxSize(val box: Float) { Sm(18f), Md(22f), Lg(28f) }

// A 100-unit glass cap over a recessed box.
private const val BOX = 100f
private const val MARGIN_X = 40f
private const val MARGIN_TOP = 40f
private const val MARGIN_BOTTOM = 120f
// The cap overhangs the box and bends it at rest too, so the glass always reads as glass.
private const val CAP = 1.2f
private const val REST_BEND = 0.55f

/**
 * Checkbox.tsx `useGlassCap`: a glass cap over a recessed box whose mark draws beneath it. [modifier] goes on the host (the
 * box, [box] dp square); [pressed] is set by the host's pointer handling. [drawMark] draws in dp with the box's centre.
 */
class LgGlassCap {
    @JvmField var pressed = false
    lateinit var view: LgCtlView
    lateinit var modifier: Modifier
    /** Sets whether the pointer holds the box (read by the cap's step). */
    fun setPressed(v: Boolean) { pressed = v; view.wake() }
}

@Composable
fun rememberLgGlassCap(
    box: Float, radius: Float, on: Boolean, swell: Float, color: Color?, theme: LgCtlTheme,
    drawMark: DrawScope.(progress: Float, cx: Float, cy: Float, box: Float) -> Unit,
): LgGlassCap {
    val unit = box / BOX
    val tokens = theme.tokens
    val fill = remember { LgSpring(if (on) 1f else 0f) }
    val press = remember { LgSpring() }
    val cap = remember { LgGlassCap() }
    val onNow by rememberUpdatedState(on)
    val view = rememberLgCtlView { dt, reduced ->
        val tgt = if (onNow) 1f else 0f
        if (reduced) {
            fill.x = tgt; fill.v = 0f
            press.x = if (cap.pressed) 1f else 0f; press.v = 0f
            false
        } else {
            val a = lgStepSpring(fill, tgt, 18f, 1f, dt)
            val b = lgStepSpring(press, if (cap.pressed) 1f else 0f, LgControlPhysics.PRESS.omega, LgControlPhysics.PRESS.zeta, dt)
            a || b
        }
    }
    LaunchedEffect(on) { view.wake() }
    val accent = color ?: Color(tokens.accent)
    val well = Color(tokens.well)
    val m = Modifier.lgCtlCanvas(
        view, canvasW = (BOX + MARGIN_X * 2f) * unit, canvasH = (BOX + MARGIN_TOP + MARGIN_BOTTOM) * unit,
        marginX = MARGIN_X * unit, marginTop = MARGIN_TOP * unit, unit = unit, theme = theme, fallbackKnob = false,
        drawBack = {
            val x = MARGIN_X * unit; val y = MARGIN_TOP * unit
            val r = (radius / BOX) * box
            // Recessed box, accent fill, then the mark: all beneath the glass.
            lgCtlRoundRect(x, y, box, box, r, well)
            val p = lgSaturate(fill.x)
            if (p > 0f) {
                lgCtlRoundRect(x, y, box, box, r, accent, p)
                drawMark(p, x + box / 2f, y + box / 2f, box)
            }
        },
        lens = { st ->
            val scaled = LgControlPhysics.scaleOptics(LgControlPhysics.sliderOptics, (BOX * CAP * swell) / LG_DESIGN_HEIGHT)
            val o = lgCtlOptics(scaled, restRefraction = scaled.refraction * REST_BEND, cornerRadius = radius * CAP * swell)
            LgControlPhysics.pressedLens(press.x, BOX * CAP, BOX * CAP, BOX * CAP * swell, BOX * CAP * swell, 0f, st, o)
            st.radius = radius * (st.hy / (BOX / 2f))
            st.x = MARGIN_X + BOX / 2f; st.y = MARGIN_TOP + BOX / 2f
            st.stretchX = 1f; st.stretchY = 1f; st.shiftX = 0f
            st.frostCenter = null; st.frostEdge = null; st.visible = true
        },
    )
    cap.view = view; cap.modifier = m
    return cap
}

@Composable
fun GlassCheckbox(
    modifier: Modifier = Modifier,
    checked: Boolean = true,
    onChange: ((Boolean) -> Unit)? = null,
    label: String = "Remember this device",
    description: String? = null,
    theme: LgCtlTheme? = null,
    /** Colour of the box while checked; defaults to the kit's blue. */
    color: Color? = null,
    shape: LgCheckboxShape = LgCheckboxShape.Rounded,
    size: LgCheckboxSize = LgCheckboxSize.Md,
    enabled: Boolean = true,
    /** Lens swell while pressed. */
    swell: Float = 1.18f,
) {
    val th = lgCtlTheme(theme)
    val synced = rememberLgCtlSynced(checked, onChange)
    val on = synced.value
    val box = size.box
    val enabledNow by rememberUpdatedState(enabled)
    val cap = rememberLgGlassCap(
        box = box, radius = if (shape == LgCheckboxShape.Circle) BOX / 2f else 30f, on = on, swell = swell, color = color, theme = th,
        drawMark = { progress, cx, cy, b ->
            if (progress <= 0.02f) return@rememberLgGlassCap
            // The check stroke draws itself in as the fill arrives.
            val px = floatArrayOf(cx + -0.27f * b, cx + -0.08f * b, cx + 0.29f * b)
            val py = floatArrayOf(cy + 0.02f * b, cy + 0.2f * b, cy + -0.2f * b)
            val l1 = hypot(px[1] - px[0], py[1] - py[0]); val l2 = hypot(px[2] - px[1], py[2] - py[1])
            val path = Path().apply { moveTo(px[0], py[0]); lineTo(px[1], py[1]); lineTo(px[2], py[2]) }
            drawPath(
                path, Color.White, alpha = progress,
                style = Stroke(width = b * 0.13f, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(l1 + l2, l1 + l2), (l1 + l2) * (1f - progress))),
            )
        },
    )
    var focused by remember { mutableStateOf(false) }
    val hostShape = if (shape == LgCheckboxShape.Circle) CircleShape else RoundedCornerShape((box * 0.3f).dp)
    val interaction = remember { MutableInteractionSource() }
    val control: @Composable () -> Unit = {
        Box(
            Modifier
                .alpha(if (enabled) 1f else 0.4f)
                .size(box.dp, box.dp)
                .lgCtlFocusRing(focused, hostShape)
                .then(cap.modifier)
                .onFocusChanged { focused = it.isFocused }
                .onKeyEvent { e ->
                    if (!enabledNow) return@onKeyEvent false
                    val k = e.key
                    if (k != Key.Spacebar) return@onKeyEvent false
                    if (e.type == KeyEventType.KeyDown) { cap.view.key(true); cap.setPressed(true); true }
                    else if (e.type == KeyEventType.KeyUp) { cap.view.key(false); cap.setPressed(false); synced.update(!synced.value); true }
                    else false
                }
                .focusable(enabled)
                .semantics(mergeDescendants = true) {
                    role = Role.Checkbox
                    toggleableState = if (on) ToggleableState.On else ToggleableState.Off
                    if (label.isNotEmpty()) contentDescription = label
                    if (enabled) onClick { synced.update(!synced.value); true }
                    if (!enabled) disabled()
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (!enabledNow) return@awaitEachGesture
                        if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
                        val d = density
                        cap.setPressed(true)
                        cap.view.pointerDown((cap.view.winX + down.position.x) / d, (cap.view.winY + down.position.y) / d)
                        var inside = true
                        var tapped = false
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull { it.id == down.id }
                            if (ch == null || ch.isConsumed) break
                            val within = ch.position.x >= 0f && ch.position.y >= 0f && ch.position.x <= this.size.width && ch.position.y <= this.size.height
                            // pointerleave ends the press (onPointerLeave).
                            if (!within && inside) { inside = false; cap.setPressed(false) }
                            if (!ch.pressed) { tapped = within; break }
                        }
                        cap.setPressed(false)
                        cap.view.pointerUp()
                        if (tapped) synced.update(!synced.value)
                    }
                },
        ) {}
    }
    if (label.isEmpty()) { Box(modifier) { control() }; return }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        control()
        Column(
            Modifier
                .heightIn(min = box.dp)
                .alpha(if (enabled) 1f else 0.4f)
                .clickable(interaction, null, enabled = enabled) { synced.update(!synced.value) }
                .semantics(mergeDescendants = true) { },
            verticalArrangement = Arrangement.Center,
        ) {
            Text(label, fontSize = 13.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, color = th.text)
            if (description != null) Text(description, fontSize = 12.sp, color = th.muted)
        }
    }
}
