package home.sai.ink.lg

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RenderEffect
import android.graphics.Shader
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.channels.Channel
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * Phase 2A: the shared parts of Switch / Checkbox / RangeSlider (controls/shared.ts + controls/glass/{runtime,draw,useGlassCanvas}.ts).
 * A control paints its own track on a canvas the size of the control plus margins (the kit's `bg` layer), the controls'
 * shader ([LgShaders.CONTROL], ported in phase 1) turns the lens over it into glass. The controls need no [LiquidGlassRoot]
 * capture: nothing but their own track lies under the lens (as in the kit, where `bg` is a private canvas).
 */

/** controls/shared.ts `Theme`: per-component override; null follows the page (here: the root's surface, else the system). */
enum class LgCtlTheme {
    Light, Dark;

    val tokens: LgTokens.Tokens get() = if (this == Dark) LgTokens.dark else LgTokens.light
    /** `text-neutral-900 dark:text-white`. */
    val text: Color get() = if (this == Dark) Color.White else LgNeutral900
    /** `text-neutral-500`. */
    val muted: Color get() = LgCtlNeutral500
}

val LgCtlNeutral500 = Color(0xFF737373)
/** shared.ts `focusRing`: focus-visible:outline-2 outline-offset-2 outline-[#3291FF]. */
val LgCtlFocusBlue = Color(0xFF3291FF)

@Composable
fun lgCtlTheme(theme: LgCtlTheme?): LgCtlTheme {
    if (theme != null) return theme
    val root = LocalLgRoot.current
    val dark = if (root != null) (0.2126f * root.surface.red + 0.7152f * root.surface.green + 0.0722f * root.surface.blue) <= 0.5f else isSystemInDarkTheme()
    return if (dark) LgCtlTheme.Dark else LgCtlTheme.Light
}

/** shared.ts `useSyncedState`: mirrors a prop into local state so a control works without a handler yet follows the prop. */
class LgCtlSynced<T>(initial: T) {
    var value by mutableStateOf(initial)
    var onChange: ((T) -> Unit)? = null
    fun update(next: T) { value = next; onChange?.invoke(next) }
}

@Composable
fun <T> rememberLgCtlSynced(value: T, onChange: ((T) -> Unit)?): LgCtlSynced<T> {
    val s = remember { LgCtlSynced(value) }
    s.onChange = onChange
    LaunchedEffect(value) { s.value = value }
    return s
}

/** physics.ts `saturate`. */
fun lgSaturate(v: Float) = max(0f, min(1f, v))

/** JS `Math.round` (half rounds up). */
fun lgJsRound(v: Float): Float = floor(v + 0.5f)

/** draw.ts `scaleOptics` returns a copy with some fields replaced: Kotlin has no object spread. */
fun lgCtlOptics(
    o: LgControlPhysics.Optics, refraction: Float = o.refraction, restRefraction: Float = o.restRefraction, cornerRadius: Float = o.cornerRadius,
    magnification: Float = o.magnification, dispersion: Float = o.dispersion, rimIntensity: Float = o.rimIntensity,
) = LgControlPhysics.Optics(
    refraction, restRefraction, o.bevelWidth, cornerRadius, magnification, dispersion, o.blurCenter, o.blurEdge, o.frostBlur,
    rimIntensity, o.topReflection, o.innerShading, o.causticStrength, o.shadowOpacity, o.shadowSoftness, o.shadowOffset,
)

/** draw.ts `roundRect` + fill: radius clamped to half the shorter side, a negative size is empty. Units are the scope's (dp when scaled). */
fun DrawScope.lgCtlRoundRect(x: Float, y: Float, w: Float, h: Float, r: Float, color: Color, alpha: Float = 1f) {
    val rr = max(0f, min(r, min(w / 2f, h / 2f)))
    drawRoundRect(color, Offset(x, y), Size(max(w, 0f), max(h, 0f)), CornerRadius(rr, rr), alpha = alpha)
}

/** draw.ts `drawTrack`: a flat inactive pill plus a flat accent fill ending at [fillEnd]. */
fun DrawScope.lgCtlDrawTrack(x: Float, y: Float, length: Float, height: Float, fillEnd: Float, track: Color, accent: Color, fillOpacity: Float = 1f) {
    lgCtlRoundRect(x, y - height / 2f, length, height, height / 2f, track)
    val end = max(x + height, fillEnd)
    if (fillEnd <= x || fillOpacity <= 0f) return
    lgCtlRoundRect(x, y - height / 2f, end - x, height, height / 2f, accent, fillOpacity)
}

/** The 1 x 1 transparent `uFront` (the controls here never paint a foreground layer: labels are Compose text). */
private object LgCtlEmpty {
    val shader: BitmapShader by lazy { BitmapShader(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
}

/**
 * One control's glass view: runtime.ts `View` (what it last drew, the pointer light) plus the frame loop of
 * useGlassCanvas / `tick` (runs only while something moves).
 */
class LgCtlView {
    @JvmField val tick = LgTick()
    /** The control's own motion (its `step(dt, reduced)`), true while it moves. */
    @JvmField var stepper: (Float, Boolean) -> Boolean = { _, _ -> false }
    @JvmField var still = false
    /** The host's top-left in the window, px. */
    @JvmField var winX = 0f
    @JvmField var winY = 0f
    @JvmField var density = 1f
    @JvmField val lens = LgControlPhysics.LensState()
    // runtime.ts View.lensX/lensY/lensHx/lensHy: last lens centre (design units) and half size as drawn
    @JvmField var lensHx = 0f
    @JvmField var lensHy = 0f
    @JvmField var unit = 1f
    @JvmField var marginX = 0f
    @JvmField var marginTop = 0f
    @JvmField var dark = true
    // pointer light (View.light)
    private val glow = LgSpring()
    private var lightX = 0f
    private var lightY = 0f
    private var lightPress = false
    @JvmField var lightKey = false
    @JvmField val light = FloatArray(4)
    private var aimStep = 9999
    private val signal = Channel<Unit>(Channel.CONFLATED)

    fun wake() { signal.trySend(Unit) }

    /** The window position (dp) of the lens centre as last drawn. */
    private fun centreX() = winX / density - marginX + lens.x * unit
    private fun centreY() = winY / density - marginTop + lens.y * unit

    /** A press at this window point (dp): lights the glass where it lands, when it lands on the lens (runtime.ts `pointerLight`). */
    fun pointerDown(xWin: Float, yWin: Float, enabled: Boolean = true) {
        if (!LgLight.on || !enabled || lensHx <= 0f) { wake(); return }
        val cx = centreX(); val cy = centreY()
        if (abs(xWin - cx) <= lensHx * unit && abs(yWin - cy) <= lensHy * unit) {
            lightPress = true; lightX = xWin - cx; lightY = yWin - cy
        }
        wake()
    }

    fun pointerUp() { lightPress = false; wake() }

    /** Space / Enter on the focused control lights it at its centre. */
    fun key(down: Boolean) {
        if (down && !lightKey && !lightPress) { lightX = 0f; lightY = 0f }
        lightKey = down && LgLight.on
        wake()
    }

    /** runtime.ts `pointerLight` stepping; true while the light still changes. */
    private fun stepLight(dt: Float, still: Boolean): Boolean {
        val held = lightPress || lightKey
        val target = if (LgLight.on && held) LgLight.press else 0f
        var moving = false
        if (still) { glow.x = target; glow.v = 0f } else {
            moving = if (held) lgStepSpring(glow, target, (2f * PI.toFloat()) / max(LgLight.rise, 0.01f), lgClamp(1f - LgLight.riseBounce, 0.05f, 1f), dt)
            else lgStepSpring(glow, target, (2f * PI.toFloat()) / max(LgLight.fade, 0.01f), 1f, dt)
        }
        return moving
    }

    /** Fills [light] as the shader takes it (design units): from the lens centre, the span, how white. */
    fun fillLight() {
        val shine = lgClamp(glow.x)
        if (shine <= 0f) { light[0] = 0f; light[1] = 0f; light[2] = 1f; light[3] = 0f; return }
        val strength = if (dark) LgLight.strengthDark else LgLight.strength
        val span = min(max(LgLight.sizeMin, LgLight.sizeMax), max(LgLight.sizeMin, LgLight.size * 2f * max(lensHx, lensHy) * unit))
        light[0] = lightX / unit; light[1] = lightY / unit; light[2] = span / unit; light[3] = shine * lgClamp(strength)
    }

    /** runtime.ts `aimLight`: the cursor light's direction, in half degrees; also fills the mix. Returns the angle. */
    fun aim(): Float {
        val dx = LgPointer.x - centreX()
        val dy = LgPointer.y - centreY()
        val d = hypot(dx, dy)
        if (d > 0.5f) aimStep = round(atan2(dy, dx) * (360f / PI.toFloat())).toInt()
        return if (aimStep == 9999) (-PI / 2).toFloat() else (aimStep * PI.toFloat()) / 360f
    }

    /** One loop per control, asleep while nothing moves (useGlassCanvas -> engine `wake`). */
    suspend fun drive() {
        while (true) {
            signal.receive()
            var last = 0L
            var go = true
            while (go) {
                withFrameNanos { now ->
                    val dt = if (last == 0L) 1f / 60f else min((now - last) / 1e9f, 1f / 30f)
                    last = now
                    val a = stepper(dt, still)
                    val b = stepLight(dt, still)
                    go = a || b
                    tick.bump()
                }
            }
        }
    }
}

/** Sets up a control's view and its frame loop. [step] is the control's `step(dt, reduced)`. */
@Composable
fun rememberLgCtlView(step: (Float, Boolean) -> Boolean): LgCtlView {
    val view = remember { LgCtlView() }
    val ctx = LocalContext.current
    val root = LocalLgRoot.current
    view.stepper = step
    view.still = root?.still ?: lgReducedMotion(ctx)
    view.density = androidx.compose.ui.platform.LocalDensity.current.density
    LaunchedEffect(view) { view.drive() }
    // useGlassCanvas: any render (new props, theme, size) repaints once.
    SideEffect { view.wake() }
    return view
}

/**
 * useGlassCanvas + runtime.ts `render`: draws the control's canvas (back layer through the controls' shader) behind the
 * content. The canvas is [canvasW] x [canvasH] dp and sits [marginX]/[marginTop] dp off the host's top-left (it overhangs
 * it, for the lens and its shadow). [unit] = dp per design unit. [drawBack] paints the track etc. in dp (the scope is scaled
 * to density); [lens] fills the lens in design units. Without the shader (API < 33, a failed compile) the back layer is
 * drawn with a plain white knob under the lens ([fallbackKnob]).
 */
@Composable
fun Modifier.lgCtlCanvas(
    view: LgCtlView, canvasW: Float, canvasH: Float, marginX: Float, marginTop: Float, unit: Float, theme: LgCtlTheme,
    fallbackKnob: Boolean = true, active: Boolean = true,
    drawBack: DrawScope.(LgCtlView) -> Unit, lens: (LgControlPhysics.LensState) -> Unit,
): Modifier {
    val layer = rememberGraphicsLayer()
    val root = LocalLgRoot.current
    val tokens = theme.tokens
    view.dark = theme == LgCtlTheme.Dark
    view.unit = unit; view.marginX = marginX; view.marginTop = marginTop
    val surface = root?.surface?.toArgb() ?: tokens.surface
    return this
        .onGloballyPositioned { c -> val p = c.positionInWindow(); view.winX = p.x; view.winY = p.y }
        .drawWithContent {
            view.tick.value
            if (active && canvasW > 1f && canvasH > 1f) {
                val d = density
                val st = view.lens
                lens(st)
                view.lensHx = if (st.visible) st.hx * st.stretchX else 0f
                view.lensHy = if (st.visible) st.hy * st.stretchY else 0f
                val ox = round(-marginX * d); val oy = round(-marginTop * d)
                val shader = LgShaderRepo.programControl()
                if (shader == null) {
                    translate(ox, oy) {
                        withTransform({ scale(d, d, Offset.Zero) }) {
                            drawBack(view)
                            if (fallbackKnob && st.visible) lgCtlRoundRect((st.x - st.hx) * unit, (st.y - st.hy) * unit, st.hx * 2f * unit, st.hy * 2f * unit, st.radius * unit, Color.White)
                        }
                    }
                } else {
                    val devW = max(2, (canvasW * d).roundToInt()); val devH = max(2, (canvasH * d).roundToInt())
                    layer.record(size = IntSize(devW, devH)) { withTransform({ scale(d, d, Offset.Zero) }) { drawBack(view) } }
                    view.fillLight()
                    val mix = LgPointer.mix
                    LgControlUniforms.apply(shader, LgShaderRepo.guard, st, devW.toFloat(), devH.toFloat(), unit, d, tokens, surface, 0f, if (mix > 0f) view.aim() else (-PI / 2).toFloat(), mix, view.light)
                    shader.setInputShader("uFront", LgCtlEmpty.shader)
                    layer.renderEffect = RenderEffect.createRuntimeShaderEffect(shader, "uBack").asComposeRenderEffect()
                    translate(ox, oy) { drawLayer(layer) }
                }
            }
            drawContent()
        }
}

/** shared.ts `focusRing`: a 2 dp #3291FF outline, 2 dp off the host (keyboard focus). */
fun Modifier.lgCtlFocusRing(focused: Boolean, shape: Shape, offset: Dp = 2.dp): Modifier =
    if (!focused) this else this.drawWithContent {
        drawContent()
        val o = offset.toPx()
        val outline = shape.createOutline(Size(size.width + 2f * o, size.height + 2f * o), layoutDirection, this)
        translate(-o, -o) { drawOutline(outline, LgCtlFocusBlue, style = Stroke(2.dp.toPx())) }
    }
