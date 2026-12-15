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
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.Color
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
import kotlin.math.abs

/*
 * controls/Switch.tsx. An on/off toggle whose knob swells into a clear lens while it crosses the track. The behaviour the
 * kit takes from UI SDK (role switch, Space/Enter, the label) is Compose semantics + keys here; the drag, flick, springs
 * and the lens are the source's. Without `onChange` a switch keeps its own state, starting from `checked`.
 * Not ported: `name` (the hidden form input: Compose has no forms).
 */

/** Switch.tsx `heights`: track height 22 / 28 / 36 px (dp). */
enum class LgSwitchSize(val height: Float) { Sm(22f), Md(28f), Lg(36f) }

enum class LgLabelSide { Left, Right }

// Design units: a 60-unit-tall track with a 51-unit frosted knob (iOS proportions).
private const val TRACK_W = 137f
private const val TRACK_H = 60f
private const val KNOB_W = 81f
private const val KNOB_H = 51f
private const val PAD = (TRACK_H - KNOB_H) / 2f
private const val MARGIN_X = 60f
private const val MARGIN_TOP = 50f
private const val MARGIN_BOTTOM = 130f
/** A flick: let go while the knob still moves at least `speed` px per ms (over the last `window` ms), and it goes the way it was flicked. */
private const val FLICK_SPEED = 0.11f
private const val FLICK_WINDOW = 80L

private class SwitchSim {
    val pos = LgSpring()
    val press = LgSpring()
    var pressed = false
    var dragging = false
    var dragPos = 0f
}

@Composable
fun GlassSwitch(
    modifier: Modifier = Modifier,
    checked: Boolean = false,
    onChange: ((Boolean) -> Unit)? = null,
    label: String = "Notifications",
    description: String? = null,
    theme: LgCtlTheme? = null,
    /** Colour of the track while on; defaults to the kit's blue. */
    color: Color? = null,
    size: LgSwitchSize = LgSwitchSize.Md,
    labelSide: LgLabelSide = LgLabelSide.Right,
    enabled: Boolean = true,
    /** Pressed lens size relative to the resting knob. */
    lensScale: Float = 1.55f,
    refraction: Float = 26f,
    knobBounce: Float = 0.3f,
) {
    val th = lgCtlTheme(theme)
    val tokens = th.tokens
    val synced = rememberLgCtlSynced(checked, onChange)
    val on = synced.value
    val unit = size.height / TRACK_H
    val w = TRACK_W * unit
    val h = TRACK_H * unit
    val travel = TRACK_W - KNOB_W - PAD * 2f
    val sim = remember { SwitchSim().also { it.pos.x = if (checked) 1f else 0f } }
    val enabledNow by rememberUpdatedState(enabled)
    val knobBounceNow by rememberUpdatedState(knobBounce)
    val view = rememberLgCtlView { dt, reduced ->
        val s = sim
        val target = if (s.dragging) s.dragPos else if (synced.value) 1f else 0f
        if (reduced) {
            s.pos.x = target; s.pos.v = 0f
            s.press.x = if (s.pressed) 1f else 0f; s.press.v = 0f
            false
        } else {
            // The knob swells into the clear lens while it crosses the track, then settles.
            val travelling = !s.dragging && abs(s.pos.x - target) > 0.08f
            val a = if (s.dragging) lgStepSpring(s.pos, target, 40f, 1f, dt) else lgStepSpring(s.pos, target, 15f, 1f - knobBounceNow, dt)
            val b = lgStepSpring(s.press, if (s.pressed || travelling) 1f else 0f, LgControlPhysics.PRESS.omega, LgControlPhysics.PRESS.zeta, dt)
            a || b
        }
    }
    LaunchedEffect(on) { view.wake() }
    var focused by remember { mutableStateOf(false) }
    val accent = color ?: Color(tokens.accent)
    val track = Color(tokens.track)
    val interaction = remember { MutableInteractionSource() }

    val control: @Composable () -> Unit = { Box(
        Modifier
            .alpha(if (enabled) 1f else 0.4f)
            .size(w.dp, h.dp)
            .lgCtlFocusRing(focused, RoundedCornerShape(percent = 50))
            .lgCtlCanvas(
                view, canvasW = (TRACK_W + MARGIN_X * 2f) * unit, canvasH = (TRACK_H + MARGIN_TOP + MARGIN_BOTTOM) * unit,
                marginX = MARGIN_X * unit, marginTop = MARGIN_TOP * unit, unit = unit, theme = th,
                drawBack = {
                    // Switch.tsx draw(bg): the track, its fill fading in with the knob's position.
                    lgCtlDrawTrack(
                        x = MARGIN_X * unit, y = (MARGIN_TOP + TRACK_H / 2f) * unit, length = w, height = h, fillEnd = (MARGIN_X + TRACK_W) * unit,
                        track = track, accent = accent, fillOpacity = lgSaturate(sim.pos.x),
                    )
                },
                lens = { st ->
                    val k = (KNOB_H * lensScale) / LG_DESIGN_HEIGHT
                    val o = lgCtlOptics(LgControlPhysics.scaleOptics(LgControlPhysics.sliderOptics, k), refraction = refraction, cornerRadius = 999f)
                    LgControlPhysics.pressedLens(sim.press.x, KNOB_W, KNOB_H, KNOB_W * lensScale, KNOB_H * lensScale, 1f, st, o)
                    st.x = MARGIN_X + PAD + KNOB_W / 2f + sim.pos.x * travel
                    st.y = MARGIN_TOP + TRACK_H / 2f
                    st.stretchX = 1f; st.stretchY = 1f; st.shiftX = 0f
                    // The resting knob stays a white pill in both themes.
                    st.frostCenter = 0xFFFFFFFF.toInt(); st.frostEdge = 0xFFE9EBEF.toInt(); st.visible = true
                },
            )
            .onFocusChanged { focused = it.isFocused }
            .onKeyEvent { e ->
                if (!enabledNow) return@onKeyEvent false
                val k = e.key
                if (k != Key.Spacebar && k != Key.Enter && k != Key.NumPadEnter) return@onKeyEvent false
                if (e.type == KeyEventType.KeyDown) { view.key(true); true }
                else if (e.type == KeyEventType.KeyUp) { view.key(false); synced.update(!synced.value); true }
                else false
            }
            .focusable(enabled)
            .semantics(mergeDescendants = true) {
                role = Role.Switch
                toggleableState = if (on) ToggleableState.On else ToggleableState.Off
                if (label.isNotEmpty()) contentDescription = label
                if (enabled) onClick { synced.update(!synced.value); true }
                if (!enabled) disabled()
            }
            .pointerInput(Unit) {
                // One pointer at a time (a second finger changes nothing), and where it has been lately: a flick toggles whatever the knob's place.
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!enabledNow) return@awaitEachGesture
                    if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
                    down.consume()
                    val d = density
                    val s = sim
                    s.pressed = true
                    view.pointerDown((view.winX + down.position.x) / d, (view.winY + down.position.y) / d)
                    val startX = down.position.x / d
                    val startPos = if (synced.value) 1f else 0f
                    val trailX = ArrayList<Float>(); val trailT = ArrayList<Long>()
                    trailX.add(startX); trailT.add(down.uptimeMillis)
                    var moved = false
                    var cancelled = false
                    var lastX = startX
                    var lastT = down.uptimeMillis
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == down.id }
                        if (ch == null || ch.isConsumed) { cancelled = true; break }
                        val x = ch.position.x / d
                        lastX = x; lastT = ch.uptimeMillis
                        if (!ch.pressed) { ch.consume(); break }
                        trailX.add(x); trailT.add(ch.uptimeMillis)
                        while (trailX.size > 2 && ch.uptimeMillis - trailT[0] > FLICK_WINDOW) { trailX.removeAt(0); trailT.removeAt(0) }
                        ch.consume()
                        val dx = x - startX
                        if (!moved && abs(dx) < 3f) continue
                        moved = true
                        s.dragging = true
                        s.dragPos = lgSaturate(startPos + dx / (travel * unit))
                        view.wake()
                    }
                    s.pressed = false
                    view.pointerUp()
                    // Taken by a parent (a scroll, a system gesture): nothing is toggled.
                    if (cancelled) { s.dragging = false; view.wake(); return@awaitEachGesture }
                    val span = lastT - trailT[0]
                    val speed = if (span > 0 && span <= FLICK_WINDOW * 2) (lastX - trailX[0]) / span else 0f
                    val on0 = synced.value
                    val next = if (!moved) !on0 else if (abs(speed) >= FLICK_SPEED) speed > 0f else (if (s.dragging) s.dragPos else 0f) > 0.5f
                    s.dragging = false
                    synced.update(next)
                    view.wake()
                }
            },
    ) {} }

    if (label.isEmpty()) { Box(modifier) { control() }; return }
    val labelBox: @Composable () -> Unit = {
        Column(
            Modifier
                .alpha(if (enabled) 1f else 0.4f)
                .clickable(interaction, null, enabled = enabled) { synced.update(!synced.value) }
                .semantics(mergeDescendants = true) { },
        ) {
            Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = th.text)
            if (description != null) Text(description, fontSize = 12.sp, color = th.muted)
        }
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (labelSide == LgLabelSide.Left) { labelBox(); control() } else { control(); labelBox() }
    }
}
