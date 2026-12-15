package home.sai.ink.lg

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * glass-slide-to-confirm.tsx: a slide-to-confirm track whose thumb is a liquid glass lens.
 *
 *   idle      ( > )  Slide to send $240       the thumb rests as frosted white glass; the label is dim and a band of light keeps
 *                                             crossing it, at rest and under the glass alike (`shimmer`)
 *   drag      ###=( > )  to send $240         clear glass: it bends the fill and the label it passes and stretches with its speed;
 *                                             its icon takes the fill's text colour; the fill trails it on a bridge that thins as
 *                                             they pull apart, and the track swells around it like a membrane. The end confirms as
 *                                             the thumb reaches it, finger still down; against the start the wall gives a little
 *   pending              Sending ((o))        the track draws in to a ring around the thumb; the chevron gives way to a spinner
 *   success                 Sent  ( v )       the glass takes the fill's colour and the chevron's stroke bends into a check
 *
 * Android: one state machine ([LgSlideController], the kit's `tick`/`write`), the track and the fill drawn on a Canvas by
 * [drawSlideTrack] (also the picture the glass thumb bends: drawn into the glass's own layer as its `underlay`), the thumb's marks
 * as composables over the glass. Springs, constants and formulas are the kit's (see the constants below).
 */

enum class LgSlideState { Idle, Pending, Success }
enum class LgSlideSize(val h: Dp, val d: Dp, val text: TextUnit, val icon: Dp) {
    Sm(40.dp, 32.dp, 13.sp, 16.dp), Md(48.dp, 40.dp, 14.sp, 18.dp), Lg(56.dp, 48.dp, 15.sp, 20.dp), Xl(96.dp, 88.dp, 20.sp, 32.dp),
}

private const val OPTION_UNITS = 80f
private const val OPTICS = (OPTION_UNITS * 1.35f) / 120f
private object Flick { const val SPEED = 0.6f; const val FROM = 0.5f; const val WINDOW = 80f }
private const val SWELL = 0.12f
private const val STRETCH_W = 0.2f
private const val STRETCH_H = 0.12f
private val TAIL = LgSpringSpec(17f, 0.8f)
private const val NECK_SLOPE = 0.2f
private const val NECK_PINCH = 0.74f
private const val BULGE = 0.043f
private const val BULGE_REACH = 1.35f
private const val BULGE_SPEED = 0.8f
private val MEMBRANE = LgSpringSpec(24f, 0.32f)
private const val RUBBER_TRACK = 0.78f
private const val OVERFLOW = 16f
private const val WALL_GIVE = 0.75f
private const val SQUASH_RATE = 1.15f
private const val SQUASH = 0.2f
private const val SQUASH_TALL = 0.6f
private const val FILL_BULGE = 0.8f
private const val FILL_SHOWN = 6f
private const val HOLD_SECONDS = 0.9f
private const val HINT_EVERY = 4200L
private const val SHIMMER_SECONDS = 2f
private const val SHIMMER_SPREAD = 2f
private const val SHIMMER_REACH = 0.75f
private const val SPIN_AT = 0.6f
private val SPIN = LgSpringSpec(18f, 1f)
private val DISSOLVE = LgSpringSpec(40f, 1f)
private val MORPH = LgSpringSpec(20f, 1f)
private val SWAP = LgSpringSpec(30f, 1f)
private const val SWAP_SCALE = 0.25f
private const val SWAP_BLUR = 4f
private const val REFORM = 0.75f
private const val REOPEN = 0.09f
private const val POP = 0.12f
private const val POP_KICK_X = 29f
private const val POP_KICK_Y = 18.7f
private const val DRAWN = 0.99f
private val DRAW = LgSpringSpec(13.4f, 1f)
private val HOME = LgSpringSpec(22f, 0.75f)
/** The track's and the fill's boxes are 8 dp taller on both sides than the track, to leave the swell room. */
private const val MARGIN = 8f
private const val RIM = 8f

private val CHEVRON = floatArrayOf(9.5f, 5.5f, 16f, 12f, 9.5f, 18.5f)
private val CHECKP = floatArrayOf(4.5f, 12.75f, 10.5f, 18.75f, 19.5f, 5.25f)

private enum class Input { None, Drag, Hold, Keys }

/** The kit's per-slide state machine (the `useEffect` body of GlassSlideToConfirm). */
class LgSlideController {
    @JvmField val g = LgGlass()
    var root: LgRoot? = null
    var scope: kotlinx.coroutines.CoroutineScope? = null
    var density = 1f
    // live props
    var state = LgSlideState.Idle
    var threshold = 0.9f
    var hint = true
    var disabled = false
    var fillOn = true
    var mirror = false
    var shimmers = true
    var runConfirm: () -> Unit = {}
    var onProgress: (Float, Boolean) -> Unit = { _, _ -> }
    // colours
    var discColor: Color = Color.White
    var fillColor: Color = Color(0xFF3291FF)
    var inkColor: Color = Color.White
    var trackColor: Color = Color.White.copy(alpha = 0.1f)

    // geometry (dp)
    @JvmField var W = 0f; @JvmField var h = 0f; @JvmField var d = 0f; @JvmField var pad = 0f; @JvmField var travel = 1f
    // gesture
    private var input = Input.None
    private var locked = false
    @JvmField var arrived = false
    private var reopening = false
    private var dragGoal = 0f; private var grab = 0f
    private var finger = -1L
    private val trailX = ArrayList<Float>(); private val trailT = ArrayList<Long>()
    private var hold = 0f; private var keyValue = 0f
    private var nudged = false
    @JvmField var lensOn = false
    private val x = LgSpring(); private val tail = LgSpring()
    @JvmField var stretchX = 1f; @JvmField var stretchY = 1f
    @JvmField var shown = 0f
    private val swell = LgSpring()
    private var homing = false
    private val press = LgSpring()
    private val collapse = LgSpring()
    private val spin = LgSpring(); private val dissolve = LgSpring(); private val morph = LgSpring(); private val swap = LgSpring()
    private val popX = LgSpring(); private val popY = LgSpring()
    private var greeted = false
    private var shimmerClock = 0f

    // drawn state (written by `write`, read by the draws)
    @JvmField var trackX0 = 0f; @JvmField var trackW = 0f
    @JvmField var fillOrigin = 0f; @JvmField var fillW = 0f
    @JvmField var fillVeil = 1f
    @JvmField var labelShift = 0f; @JvmField var labelFade = 1f; @JvmField var statusAlpha = 0f
    @JvmField var markS = 0f; @JvmField var markU = 0f; @JvmField var markK = 0f; @JvmField var markV = 0f
    @JvmField val bedPath = Path(); @JvmField val fillPath = Path()
    @JvmField var statusText = ""
    @JvmField var traveling = false
    @JvmField var moving = false
    @JvmField var shimmerPhase = 0f
    @JvmField var lensDark = false

    init {
        g.swell = false; g.pull = false; g.material = LgMaterial.Clear
        g.lensOverride = { gl, m -> fill(gl, m) }
        g.extraStep = { dt, still -> tick(dt, still) }
    }

    fun usable() = !locked && !disabled && state == LgSlideState.Idle
    fun along() = lgClamp(x.x / travel)

    fun measure(wPx: Float, hPx: Float, dDp: Float) {
        val dd = density
        W = wPx / dd; h = hPx / dd; d = dDp; pad = (h - d) / 2f; travel = max(1f, W - h)
        if (arrived && input == Input.None) { x.x = travel; tail.x = travel }
    }

    fun begin() {
        locked = state != LgSlideState.Idle
        arrived = locked
        collapse.x = if (locked) 1f else 0f
        greeted = state == LgSlideState.Success
        if (locked) { x.x = travel; tail.x = travel }
        if (greeted) { dissolve.x = 1f; swap.x = 1f; morph.x = 1f }
    }

    fun unlock() {
        if (!locked) return
        // The track opens first; the thumb waits at the end and then goes home as it is, a white disc: the glass opens only under a finger.
        arrived = false; reopening = true; input = Input.None
        g.wake?.invoke()
    }

    private fun startLens() {
        if (lensOn || root == null || !LgShaderRepo.supported || root?.still == true) return
        lensOn = true
    }

    private fun stopLens() {
        if (!lensOn) return
        lensOn = false
        press.x = 0f; press.v = 0f
        moving = false; traveling = false
        g.invalidate()
    }

    private fun commit() { locked = true; input = Input.None }

    // ------------------------------------------------------------------------------ write
    private fun smoothF(a: Float, b: Float, v: Float) = lgSmooth(a, b, v)

    /** Writes the springs to the draw state: thumb, fill, both labels, the retreating track (`write` of the kit). */
    private fun write() {
        val p = lgClamp(x.x / travel)
        val c = lgClamp(collapse.x)
        val off = c * travel
        val r = d / 2f
        // Landing against the start the thumb squashes into the wall; a finger only leans it in.
        val push = if (input == Input.Drag) 0f else max(0f, -x.x)
        val squash = min(SQUASH, (SQUASH_RATE * push) / d)
        // Where the thumb sits: past the start it leans in only as far as its squashed edge stays inside the track.
        val at = max(x.x, -(pad + r * squash))
        shown = at
        // The fill starts at the thumb's squashed edge, so its cap stays under the disc.
        val back = min(0f, shown + r * squash)
        val tailAt = max(0f, tail.x - off - back)
        val headAt = max(0f, shown - off - back)
        val gap = headAt - tailAt
        val shift = 12f * p
        val speed = lgClamp(abs(x.v) / (22f * d))
        val lead = min(OVERFLOW, WALL_GIVE * min(pad, max(0f, -at)))
        val stretch = min(OVERFLOW, RUBBER_TRACK * max(0f, at - travel))
        stretchX = (1f + STRETCH_W * speed) * (1f - squash) * (1f + POP * popX.x)
        stretchY = (1f - STRETCH_H * speed) * (1f + SQUASH_TALL * squash) * (1f + POP * popY.x)
        labelFade = (1f - 0.7f * p) * (1f - smoothF(0f, 1f / 3f, c))
        // The membrane: how far the held thumb pushes the track outward, and how wide that bell is.
        val amp = max(0f, swell.x) * BULGE * h * (1f + BULGE_SPEED * speed)
        val reach = (BULGE_REACH * d) / 2f
        trackX0 = off - lead
        trackW = W - off + lead + stretch
        fillOrigin = off + back
        fillW = max(tailAt, headAt) + d
        // The fill's outline: the tail's pill and the thumb's disc, joined by a bridge that thins as they pull apart.
        val lift = amp * FILL_BULGE
        val fp = fillPath
        fp.reset()
        if (gap > 0.5f || lift > 0.02f) {
            val a = tailAt + r; val b = headAt + r
            fun rise(at2: Float) = lift * exp(-(((at2 - b) / reach) * ((at2 - b) / reach)))
            val steps = max(1, ((a - r) / 6f).roundToInt())
            val upperX = FloatArray(steps + 1); val upperY = FloatArray(steps + 1); val lowerY = FloatArray(steps + 1)
            for (i in 0..steps) { val at2 = r + ((a - r) * i) / steps; val up = rise(at2); upperX[i] = at2; upperY[i] = RIM - up; lowerY[i] = RIM + d + up }
            var end = a
            var waist = 0f; var mid = 0f
            if (gap > 0.5f) { waist = min(NECK_SLOPE * gap, NECK_PINCH * r); mid = a + gap / 2f; end = b }
            val first = rise(r); val last = rise(end)
            fp.moveTo(r, RIM - first)
            for (i in 0..steps) fp.lineTo(upperX[i], upperY[i])
            if (gap > 0.5f) fp.cubicTo(mid, RIM + waist, mid, RIM + waist, b, RIM - rise(b))
            // cap(last): half an ellipse r wide and (r + last) tall, through the right
            fp.arcTo(androidx.compose.ui.geometry.Rect(end - r, RIM + d / 2f - (r + last), end + r, RIM + d / 2f + (r + last)), -90f, 180f, false)
            if (gap > 0.5f) fp.cubicTo(mid, RIM + d - waist, mid, RIM + d - waist, a, RIM + d + rise(a))
            for (i in steps downTo 0) fp.lineTo(upperX[i], lowerY[i])
            fp.arcTo(androidx.compose.ui.geometry.Rect(r - r, RIM + d / 2f - (r + first), r + r, RIM + d / 2f + (r + first)), 90f, 180f, false)
            fp.close()
        } else fp.addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, RIM, fillW, RIM + d, CornerRadius(r)))
        // Lying only under the thumb, the fill would just fringe its edge: under the flat disc it waits hidden, and under the glass it
        // shows only as far as the glass is clear. It comes out over its first few pixels of reach.
        val out = max(tailAt, headAt) - 0.5f
        fillVeil = if (fillOn) lgLerp(if (lensOn) lgClamp(press.x) else 0f, 1f, lgClamp(out / FILL_SHOWN)) else 0f
        // The track's outline: a pill whose long edges rise in a bell around the thumb.
        val width = W - off + lead + stretch
        val bp = bedPath
        bp.reset()
        if (amp > 0.02f && width - h > 1f) {
            val R = h / 2f
            val centre = pad + shown + d / 2f - off + lead
            fun rise(at2: Float) = amp * exp(-(((at2 - centre) / reach) * ((at2 - centre) / reach)))
            val steps = max(2, ((width - h) / 6f).roundToInt())
            val upX = FloatArray(steps + 1); val upY = FloatArray(steps + 1); val loY = FloatArray(steps + 1)
            for (i in 0..steps) { val at2 = R + ((width - h) * i) / steps; val up = rise(at2); upX[i] = at2; upY[i] = MARGIN - up; loY[i] = MARGIN + h + up }
            val start = rise(R); val end = rise(width - R)
            bp.moveTo(R, MARGIN - start)
            for (i in 0..steps) bp.lineTo(upX[i], upY[i])
            bp.arcTo(androidx.compose.ui.geometry.Rect(width - R - R, MARGIN + h / 2f - (R + end), width - R + R, MARGIN + h / 2f + (R + end)), -90f, 180f, false)
            for (i in steps downTo 0) bp.lineTo(upX[i], loY[i])
            bp.arcTo(androidx.compose.ui.geometry.Rect(R - R, MARGIN + h / 2f - (R + start), R + R, MARGIN + h / 2f + (R + start)), 90f, 180f, false)
            bp.close()
        } else bp.addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, MARGIN, width, MARGIN + h, CornerRadius(h / 2f)))
        statusAlpha = smoothF(0.5f, 1f, c)
        markS = lgClamp(spin.x); markU = lgClamp(dissolve.x); markK = lgClamp(morph.x); markV = lgClamp(swap.x)
        onProgress(lgClamp(x.x / travel), input != Input.None)
    }

    // ------------------------------------------------------------------------------ tick
    /** One step of every spring (the kit's `tick`). Returns true while anything moves. */
    private fun tick(dt: Float, still: Boolean): Boolean {
        var goal = if (locked) travel else 0f
        when (input) {
            Input.Drag -> goal = if (dragGoal < 0f) (pad * dragGoal) / (d / 2f - dragGoal) else min(dragGoal, travel)
            Input.Keys -> goal = keyValue * travel
            Input.Hold -> { hold = if (still) 1f else min(1f, hold + dt / HOLD_SECONDS); goal = hold * travel; if (hold >= 1f) commit() }
            else -> {}
        }
        var moving2 = false
        if (still) {
            x.x = goal; tail.x = goal; x.v = 0f; tail.v = 0f; swell.x = 0f; swell.v = 0f
            stopLens()
        } else {
            val following = input == Input.Drag || input == Input.Hold
            if (input != Input.None) homing = false
            val a = lgStepSpring(x, goal, if (following) LgSprings.drag else if (homing) HOME else LgSprings.slide, dt)
            if (!a) homing = false
            // The lens stays clear until it is within 6 % of the thumb's width from its target.
            val open = lensOn && (following || abs(x.x - goal) > d * 0.06f)
            val b = lensOn && lgStepSpring(press, if (open) 1f else 0f, LgSprings.press, dt)
            if (lensOn) {
                // While the lens is clear the icon is written in the fill's text colour. On a bare track the clear glass shows the page itself,
                // so a thumb that has landed keeps that colour until the lens is half frosted over.
                val landing = locked && input == Input.None && !fillOn && press.x > 0.5f
                traveling = if (!open && !landing) false else moving
            }
            val c = lgStepSpring(tail, x.x, TAIL, dt)
            val e = lgStepSpring(swell, if (following) 1f else 0f, MEMBRANE, dt)
            moving2 = a || b || c || e
        }
        // The thumb reached the end: the action starts and the track draws into the thumb.
        if (locked && !arrived && !reopening && abs(x.x - travel) <= d * 0.06f) {
            arrived = true; nudged = true
            runConfirm()
        }
        val target = if (arrived) 1f else 0f
        var closing = false
        if (still) { collapse.x = target; collapse.v = 0f } else closing = lgStepSpring(collapse, target, DRAW, dt)
        // The track is open again: the thumb goes home.
        var freed = false
        if (reopening && collapse.x <= REOPEN) { reopening = false; locked = false; freed = true; homing = true }
        val now = state
        // A success shows once the track has drawn in around the thumb, however soon it came.
        val confirmed = now == LgSlideState.Success && input == Input.None && collapse.x > DRAWN
        // The check's first frame kicks the swell, once per success.
        if (confirmed && !greeted && !still) {
            popX.v += POP_KICK_X; popY.v += POP_KICK_Y
            // The thumb is lit as it swells, as a button is by a press (the engine's rule, above GLOW).
            g.light(brief = true)
        }
        greeted = confirmed
        val spinGoal = if (now == LgSlideState.Pending && collapse.x > SPIN_AT) 1f else 0f
        // Opening again, the disc forms back once the track has let go of the thumb.
        val dissolveGoal = if (confirmed || (now != LgSlideState.Success && dissolve.x > 0.5f && collapse.x > REFORM)) 1f else 0f
        val morphGoal = if (confirmed) 1f else 0f
        var marking = false
        if (still) {
            spin.x = spinGoal; dissolve.x = dissolveGoal; swap.x = dissolveGoal; morph.x = morphGoal
            popX.x = 0f; popY.x = 0f
            spin.v = 0f; dissolve.v = 0f; morph.v = 0f; swap.v = 0f; popX.v = 0f; popY.v = 0f
        } else {
            // The spinner comes in softly and leaves as fast as the disc dissolves.
            val a = lgStepSpring(spin, spinGoal, if (spinGoal != 0f) SPIN else DISSOLVE, dt)
            val b = lgStepSpring(dissolve, dissolveGoal, DISSOLVE, dt)
            val c = lgStepSpring(morph, morphGoal, MORPH, dt)
            val e = lgStepSpring(swap, dissolveGoal, if (customIcon) SWAP else DISSOLVE, dt)
            val f = lgStepSpring(popX, 0f, LgSprings.hoverX, dt)
            val gg = lgStepSpring(popY, 0f, LgSprings.hoverY, dt)
            marking = a || b || c || e || f || gg
        }
        // The shimmer: its band crosses the label while it shows (not once the track has drawn in, nor with reduced motion).
        val shimmering = shimmers && !still && labelFade > 0.01f
        if (shimmering) shimmerClock = (shimmerClock + dt) % SHIMMER_SECONDS
        shimmerPhase = shimmerClock / SHIMMER_SECONDS
        write()
        val moveFlag = g.lensReady
        if (moveFlag != moving) moving = moveFlag
        // While the glass is clear over a shimmering label, its picture is taken on every frame: the band moves in it.
        val glinting = shimmering && lensOn && press.x > 0.05f
        return moving2 || closing || marking || freed || glinting || (input == Input.Hold && !still) || shimmering
    }
    var customIcon = false

    // ------------------------------------------------------------------------------ lens
    private fun rgb(c: Color, out: FloatArray) { out[0] = c.red; out[1] = c.green; out[2] = c.blue }

    /** glass-slide-to-confirm.tsx `lens()`. */
    private fun fill(gl: LgGlass, m: LgLens): Boolean {
        if (!lensOn) return false
        val p = lgClamp(press.x, -0.12f, 1.15f)
        val pc = lgClamp(press.x)
        val frost = 1f - pc
        // Room for the thumb's shadow on either side; a thumb that ended in success is lit past its edge (the halo): more room.
        val spill = if (state != LgSlideState.Idle) 72f else 0f
        val padX = round(d * 0.75f + 12f) + OVERFLOW + spill
        val padTop = round(d * 0.3f + 6f) + spill
        val padBottom = round(d * 1.1f + 8f) + spill
        val cx = pad + shown + d / 2f
        m.left = -padX; m.top = -padTop; m.width = W + 2f * padX; m.height = h + padTop + padBottom
        m.unit = d / OPTION_UNITS
        m.cx = padX + cx; m.cy = padTop + h / 2f
        m.hx = (d / 2f) * (1f + SWELL * p) * stretchX
        m.hy = (d / 2f) * (1f + SWELL * p) * stretchY
        m.radius = 999f; m.bodyX = 0f
        m.bevel = lgLerp(OPTION_UNITS * 0.42f, 62f * OPTICS, pc)
        m.shadow = 0.12f * lgLerp(0.55f, 1f, pc)
        m.shadowSoftness = 34f * OPTICS * lgLerp(0.6f, 1f, pc)
        m.shadowOffset = 22f * OPTICS * lgLerp(0.5f, 1f, pc)
        m.strength = 1f
        val dis = lgClamp(dissolve.x)
        m.color[0] = lgLerp(discColor.red, fillColor.red, dis); m.color[1] = lgLerp(discColor.green, fillColor.green, dis); m.color[2] = lgLerp(discColor.blue, fillColor.blue, dis)
        rgb(root?.surface ?: Color.Black, m.surface)
        m.edgeClear = 0f
        m.refractionOn = true
        m.refract = lgLerp(6f, 37f, pc) * OPTICS * lgLerp(0.06f, 1f, pc)
        m.magnify = 0.12f * pc
        m.dispersion = 0.12f * pc
        m.blurCenter = lgLerp(0.35f, 4f, frost)
        m.blurEdge = lgLerp(2.2f, 4f, frost)
        m.frost = frost
        m.cursorLight = true
        // With `mirror`, what the thumb's rim mirrors while it is held (clear): the page around the track.
        if (mirror) { m.reflectionOn = true; m.reflectionHeight = d }
        gl.finishLens(m, d)
        if (m.lightWhite > 0f) { m.lightX -= (cx - W / 2f); }
        return true
    }

    // ------------------------------------------------------------------------------ pointer & keys
    fun onDown(id: Long, xLocal: Float, time: Long): Boolean {
        if (finger != -1L || input == Input.Drag || !usable()) return false
        val left = pad + x.x
        // Only the thumb starts a slide: a press elsewhere on the track does nothing.
        if (xLocal < left - 10f || xLocal > left + d + 10f) return false
        nudged = true
        input = Input.Drag; finger = id
        grab = xLocal - x.x; dragGoal = x.x
        trailX.clear(); trailT.clear(); trailX += x.x; trailT += time
        startLens()
        g.wake?.invoke()
        return true
    }

    fun onMove(id: Long, xLocal: Float, time: Long) {
        if (input != Input.Drag || id != finger) return
        dragGoal = xLocal - grab
        trailX += dragGoal; trailT += time
        while (trailX.size > 2 && time - trailT[0] > Flick.WINDOW) { trailX.removeAt(0); trailT.removeAt(0) }
        // The end confirms by itself, without waiting for the finger to lift.
        if (dragGoal >= travel) commit()
        g.wake?.invoke()
    }

    fun onUp(id: Long, up: Boolean, time: Long) {
        if (input != Input.Drag || id != finger) return
        finger = -1L
        val way = lgClamp(dragGoal, 0f, travel) / travel
        val dtt = if (trailT.isNotEmpty()) time - trailT[0] else 0L
        val speed = if (trailX.isNotEmpty() && dtt > 0 && dtt <= Flick.WINDOW * 2) (dragGoal - trailX[0]) / dtt else 0f
        trailX.clear(); trailT.clear()
        if (up && (way >= threshold || (way >= Flick.FROM && speed >= Flick.SPEED))) commit() else input = Input.None
        g.wake?.invoke()
    }

    fun onKey(key: Key, down: Boolean, repeat: Boolean): Boolean {
        if (!usable()) return false
        val step = when (key) { Key.DirectionRight, Key.DirectionUp -> 0.1f; Key.DirectionLeft, Key.DirectionDown -> -0.1f; Key.PageUp -> 0.25f; Key.PageDown -> -0.25f; else -> 0f }
        val holds = key == Key.Spacebar || key == Key.Enter
        if (step == 0f && !holds && key != Key.MoveHome && key != Key.MoveEnd) return false
        if (!down) { if (holds && input == Input.Hold) { input = Input.None; g.wake?.invoke() }; return true }
        if (input == Input.Drag || (holds && repeat)) return true
        nudged = true
        if (holds) { input = Input.Hold; hold = lgClamp(x.x / travel) }
        else {
            keyValue = if (key == Key.MoveHome) 0f else if (key == Key.MoveEnd) 1f else lgClamp((if (input == Input.Keys) keyValue else 0f) + step)
            input = Input.Keys
            if (keyValue >= 0.999f) commit() else if (keyValue <= 0.001f) input = Input.None
        }
        startLens()
        g.wake?.invoke()
        return true
    }

    /** The idle nudge: a small push the spring returns, until the thumb has been touched. */
    fun nudge() {
        if (nudged || !hint || !usable() || input != Input.None || root?.still == true) return
        x.v = 8f * d
        g.wake?.invoke()
    }

    fun begunLens() = startLens()
    fun updateLensAvailability() { if (!lensOn) startLens() }
}

private fun markPath(k: Float, out: Path) {
    out.reset()
    val p = FloatArray(6) { lgLerp(CHEVRON[it], CHECKP[it], k) }
    out.moveTo(p[0], p[1]); out.lineTo(p[2], p[3]); out.lineTo(p[4], p[5])
}

/**
 * Draws the track, the fill and the label (with the shimmer): the picture of the track that the glass thumb bends (the kit's
 * `drawDom(root, skip thumb)` + `paintBand`) and what lies under it on screen. Origin = the slide's top-left (px).
 */
private fun DrawScope.drawSlideTrack(c: LgSlideController, m: TextMeasurer, text: String, status: String, labelStyle: TextStyle, dark: Boolean, failed: Boolean) {
    val d = density
    val h = c.h; val W = c.W
    val R = h / 2f
    val u = c.markU
    val bedAlpha = if (u > 0f) 1f - u else 1f
    val lensOn = c.lensOn
    // The track: the bell-shaped bed (clipped to its box with room for the swell).
    translate(c.trackX0 * d, -8f * d) {
        scale(d, d, Offset.Zero) {
            drawPath(c.bedPath, c.trackColor.copy(alpha = c.trackColor.alpha * bedAlpha))
            // The success disc: the track's own pill in the fill's colour, inside the retreating track.
            val doneA = if (lensOn) 0f else sqrt(u)
            if (doneA > 0.001f) drawRoundRect(c.fillColor.copy(alpha = c.fillColor.alpha * doneA), Offset(0f, 8f), Size(c.trackW, h), CornerRadius(R))
        }
    }
    // The status text leaves with the track's edge.
    if (status.isNotEmpty() && c.statusAlpha > 0.001f) {
        val lay = m.measure(status, labelStyle)
        val col = (if (dark) Color.White else LgNeutral900).copy(alpha = c.statusAlpha)
        drawText(lay, col, Offset((c.trackX0 - 12f) * d - lay.size.width, (h * d - lay.size.height) / 2f))
    }
    // The label (dim, with the shimmer band crossing it) centred right of the thumb's home.
    val lay = m.measure(text, labelStyle)
    val lx = ((h + W) / 2f + c.labelShift) * d - lay.size.width / 2f
    val ly = (h * d - lay.size.height) / 2f
    val base = when { failed -> if (dark) Color(0xFFF87171) else Color(0xFFDC2626); c.shimmers -> if (dark) Color(0xFF737373) else Color(0xFFA3A3A3); else -> if (dark) Color(0xFFD4D4D4) else Color(0xFF525252) }
    drawText(lay, base.copy(alpha = base.alpha * c.labelFade), Offset(lx, ly))
    if (c.shimmers && !failed && c.labelFade > 0.01f) {
        // The band of light: the lit label under a mask the shape of the band, moving from 75 % before the label to 75 % past it.
        val lit = if (dark) Color.White else Color.Black
        val litLay = lay
        val half = SHIMMER_SPREAD * text.length * d
        val centre = lx + litLay.size.width / 2f + lgLerp(-SHIMMER_REACH, SHIMMER_REACH, c.shimmerPhase) * litLay.size.width
        drawIntoCanvas { cv ->
            val bounds = androidx.compose.ui.geometry.Rect(lx - 2f, ly - 2f, lx + litLay.size.width + 2f, ly + litLay.size.height + 2f)
            cv.saveLayer(bounds, Paint())
            drawText(litLay, lit.copy(alpha = c.labelFade), Offset(lx, ly))
            val mask = Paint().apply {
                blendMode = BlendMode.DstIn
                shader = androidx.compose.ui.graphics.LinearGradientShader(
                    Offset(centre - half, 0f), Offset(centre + half, 0f), listOf(Color.Transparent, Color.Black, Color.Transparent), null, TileMode.Clamp,
                )
            }
            cv.drawRect(bounds, mask)
            cv.restore()
        }
    }
    // The fill the thumb pulls behind it, with its own copy of the label.
    if (c.fillVeil > 0.01f) {
        translate((c.pad + c.fillOrigin) * d, (c.pad - RIM) * d) {
            scale(d, d, Offset.Zero) {
                drawPath(c.fillPath, c.fillColor.copy(alpha = c.fillColor.alpha * c.fillVeil))
            }
            clipPath(Path().also { it.addPath(c.fillPath, Offset.Zero); }.let { p ->
                val s = android.graphics.Matrix(); s.setScale(d, d)
                val ap = p.asAndroidPath(); ap.transform(s); p
            }) {
                // (The copy lies exactly over the label, wherever the fill starts: drawn back in the slide's own coordinates.)
                translate(-(c.pad + c.fillOrigin) * d, -(c.pad - RIM) * d) {
                    drawText(lay, c.inkColor.copy(alpha = c.inkColor.alpha * c.labelFade * c.fillVeil), Offset(lx, ly))
                }
            }
        }
    }
}

private fun Path.asAndroidPath(): android.graphics.Path = (this as androidx.compose.ui.graphics.AndroidPath).internalPath

private fun DrawScope.drawText(l: TextLayoutResult, color: Color, at: Offset) {
    translate(at.x, at.y) { l.multiParagraph.paint(drawContext.canvas, color = color) }
}

/**
 * glass-slide-to-confirm.tsx `GlassSlideToConfirm`: drag the thumb to the end to run one deliberate action; let go early and it
 * springs back. [onConfirm] runs once the thumb reaches the end (suspend: pending lasts until it returns; throw to fail: the thumb
 * springs back, [errorLabel] replaces the instruction until the next slide, [onConfirmError] is called). [resetAfter] (ms): the
 * track opens again after a success. [fill] draws the fill the thumb pulls behind it ([fillColor] its colour, [fillInk] the text
 * colour written on it). [mirror]: the held thumb's rim mirrors the page around the track.
 *
 * [pageTurn]: the one action that turns the whole page: the page leans in as the slide is pulled (`pullPage`) and, on a success,
 * a wave crosses the screen with the new page behind it (`sweepPage`); its [LgSweepSpec.change] turns the page.
 */
@Composable
fun GlassSlideToConfirm(
    label: String,
    onConfirm: suspend () -> Unit,
    modifier: Modifier = Modifier,
    onConfirmError: ((Throwable) -> Unit)? = null,
    pendingLabel: String? = null,
    successLabel: String? = null,
    errorLabel: String? = null,
    threshold: Float = 0.9f,
    resetAfter: Long = 0L,
    hint: Boolean = true,
    shimmer: Boolean = true,
    icon: (@Composable (Color, Dp) -> Unit)? = null,
    size: LgSlideSize = LgSlideSize.Md,
    fillColor: Color = Color(0xFF3291FF),
    fillInk: Color = Color.White,
    fill: Boolean = true,
    mirror: Boolean = false,
    enabled: Boolean = true,
    dark: Boolean = true,
    pageTurn: LgSweepSpec? = null,
) {
    val root = LocalLgRoot.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val ctl = remember { LgSlideController() }
    var state by remember { mutableStateOf(LgSlideState.Idle) }
    var failed by remember { mutableStateOf(false) }
    var touched by remember { mutableStateOf(false) }
    var lastStatus by remember { mutableStateOf("") }
    val alive = remember { booleanArrayOf(true) }
    val measurer = rememberTextMeasurer()
    val statusText = when (state) { LgSlideState.Pending -> pendingLabel ?: ""; LgSlideState.Success -> successLabel ?: ""; else -> "" }
    if (statusText.isNotEmpty()) lastStatus = statusText
    val text = if (failed) (errorLabel ?: label) else label

    ctl.root = root; ctl.scope = scope; ctl.density = density.density
    ctl.state = state; ctl.threshold = threshold; ctl.hint = hint; ctl.disabled = !enabled; ctl.fillOn = fill; ctl.mirror = mirror
    ctl.shimmers = shimmer && !failed && enabled
    ctl.customIcon = icon != null
    ctl.discColor = Color.White; ctl.fillColor = fillColor; ctl.inkColor = fillInk
    ctl.trackColor = if (dark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.06f)
    if (root != null) ctl.g.surface = root.surface
    val labelStyle = TextStyle(fontSize = size.text, fontWeight = FontWeight.Medium)

    fun toIdle(didFail: Boolean) { state = LgSlideState.Idle; failed = didFail; ctl.unlock() }
    ctl.runConfirm = {
        touched = true; failed = false; state = LgSlideState.Pending
        val work = CompletableDeferred<Unit>()
        scope.launch { try { onConfirm(); work.complete(Unit) } catch (e: Throwable) { work.completeExceptionally(e) } }
        val land = { if (alive[0]) state = LgSlideState.Success }
        val fail = { e: Throwable -> if (alive[0]) toIdle(true); onConfirmError?.invoke(e) }
        val turn = pageTurn
        if (turn == null) scope.launch { try { work.await(); land() } catch (e: Throwable) { fail(e) } }
        else {
            val d = density.density
            val box = Rect(ctl.g.winX, ctl.g.winY, ctl.g.winX + ctl.W * d, ctl.g.winY + ctl.h * d)
            val thumb = Rect(box.left + (ctl.pad + ctl.shown) * d, box.top + ctl.pad * d, box.left + (ctl.pad + ctl.shown + ctl.d) * d, box.top + (ctl.pad + ctl.d) * d)
            val target = lgSweepFrom(box, turn.from ?: LgSweepConfig.from, d, root, ended = true, under = thumb, keepRadiusDp = ctl.h / 2f)
            val change = { land(); turn.change?.invoke(); Unit }
            val played = root?.sweep?.sweepPage(target, work, change, turn.colors, turn.tune) == true
            if (played) scope.launch { try { work.await() } catch (e: Throwable) { fail(e) } }
            else scope.launch { try { work.await(); change() } catch (e: Throwable) { fail(e) } }
        }
    }
    LaunchedEffect(state) { ctl.g.wake?.invoke(); ctl.g.invalidate() }
    LaunchedEffect(state, resetAfter) { if (state == LgSlideState.Success && resetAfter > 0) { delay(resetAfter); toIdle(false) } }
    DisposableEffect(ctl) { alive[0] = true; onDispose { alive[0] = false } }
    DisposableEffect(root, ctl) {
        val g = ctl.g
        g.wake = { root?.wake(g) }
        root?.buttons?.add(g)
        onDispose { root?.buttons?.remove(g); g.wake = null }
    }
    // The page leans in as the thumb is pulled (pullPage).
    ctl.onProgress = { along, down ->
        if (pageTurn != null) {
            val d = density.density
            val box = Rect(ctl.g.winX, ctl.g.winY, ctl.g.winX + ctl.W * d, ctl.g.winY + ctl.h * d)
            root?.sweep?.pull(lgSweepFrom(box, pageTurn.from ?: LgSweepConfig.from, d, root, ended = true, keepRadiusDp = ctl.h / 2f), along, down)
        }
    }
    // The idle nudge.
    LaunchedEffect(ctl) { while (true) { delay(HINT_EVERY); ctl.nudge() } }
    LaunchedEffect(root) { ctl.begin(); ctl.begunLens(); ctl.g.invalidate() }

    val interaction = Modifier
        .height(size.h).fillMaxWidth()
        .onGloballyPositioned { c ->
            val p = c.positionInWindow()
            ctl.g.winX = p.x; ctl.g.winY = p.y
            val wasW = ctl.W
            ctl.measure(c.size.width.toFloat(), c.size.height.toFloat(), size.d.value)
            if (wasW != ctl.W) { ctl.g.wake?.invoke(); ctl.g.invalidate() }
        }
        .semantics {
            role = Role.Button; contentDescription = label
            progressBarRangeInfo = ProgressBarRangeInfo(if (state == LgSlideState.Idle) 0f else 100f, 0f..100f)
            if (statusText.isNotEmpty()) stateDescription = statusText
            if (!enabled || state != LgSlideState.Idle) disabled()
        }
        .alpha(if (enabled) 1f else 0.4f)
        .focusable()
        .onPreviewKeyEvent { e -> ctl.onKey(e.key, e.type == KeyEventType.KeyDown, false) }
        .pointerInput(ctl) {
            awaitPointerEventScope {
                while (true) {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    val ch = e.changes.firstOrNull() ?: continue
                    val xl = ch.position.x / density.density
                    when (e.type) {
                        PointerEventType.Press -> if (ctl.onDown(ch.id.value, xl, ch.uptimeMillis)) ch.consume()
                        PointerEventType.Move -> { ctl.onMove(ch.id.value, xl, ch.uptimeMillis); if (ch.pressed) { /* keep the slide alive outside the track */ } }
                        PointerEventType.Release -> ctl.onUp(ch.id.value, true, ch.uptimeMillis)
                        else -> {}
                    }
                }
            }
        }

    Box(interaction) {
        // The track, the fill and the label as they lie on screen.
        Box(Modifier.matchParentSizeCompat().drawBehind { ctl.g.tick.value; drawSlideTrack(ctl, measurer, text, lastStatus, labelStyle, dark, failed) })
        // The thumb's glass (a lens at rest, clear under a finger), over the track and under the thumb's marks.
        Box(
            Modifier.matchParentSizeCompat().liquidGlass(
                material = LgMaterial.Clear, swell = false, pull = false, interactive = false, state = ctl.g,
                fallback = LgFallback(Color.Transparent),
                underlay = { _ -> drawSlideTrack(ctl, measurer, text, lastStatus, labelStyle, dark, failed) },
            ),
        )
        // The thumb: the flat disc (the fallback, hidden once the glass draws) and its marks.
        val d = size.d
        Box(
            Modifier
                .offset { androidx.compose.ui.unit.IntOffset(((ctl.pad + ctl.shown) * density.density).roundToInt(), (ctl.pad * density.density).roundToInt()) }
                .size(d)
                .graphicsLayer { ctl.g.tick.value; translationX = 0f },
            contentAlignment = Alignment.Center,
        ) {
            ThumbMarks(ctl, size, icon, fillInk, dark, fill, touched, root?.still == true)
        }
    }
}

// matchParentSize is only on BoxScope; this slide's Box has fixed height/width so fillMaxSize inside is the same.
private fun Modifier.matchParentSizeCompat(): Modifier = this.then(Modifier.fillMaxSizeCompat())
private fun Modifier.fillMaxSizeCompat(): Modifier = this.then(Modifier.fillMaxSize())

@Composable
private fun ThumbMarks(c: LgSlideController, size: LgSlideSize, icon: (@Composable (Color, Dp) -> Unit)?, ink: Color, dark: Boolean, fill: Boolean, touched: Boolean, still: Boolean) {
    val d = LocalDensity.current.density
    val chev = remember { Path() }
    val trav = c.traveling
    // [data-glass-traveling] writes the icon in the fill's text colour (on a bare track: white on a dark page, dark on a light one).
    val idleInk = if (fill) ink else if (dark) Color.White else LgNeutral900
    val markColor = if (trav) idleInk else LgNeutral900
    val animated by androidx.compose.animation.animateColorAsState(markColor, androidx.compose.animation.core.tween(150), label = "mark")
    Box(Modifier.size(size.d), contentAlignment = Alignment.Center) {
        // The flat disc: white, with its two shadows; it hides once the glass draws (and dissolves into the fill on a success).
        Box(
            Modifier.fillMaxSizeCompat().graphicsLayer {
                c.g.tick.value
                val a = if (c.moving) 0f else (if (c.markU > 0f && !c.lensOn) 1f - c.markU else 1f)
                alpha = a
                scaleX = c.stretchX; scaleY = c.stretchY
            }.shadow(3.dp, CircleShape).drawBehind { drawCircle(Color.White) },
        )
        // The mark (the chevron that bends into the check, or a custom icon), the spinner and the check.
        Box(Modifier.size(size.icon).graphicsLayer {
            c.g.tick.value
            alpha = (1f - c.markS) * (1f - c.markV)
            if (icon != null) { val v = c.markV; if (v > 0f && v < 1f) { val s = lgLerp(1f, SWAP_SCALE, v); scaleX = s; scaleY = s; val b = SWAP_BLUR * v * d; renderEffect = if (b > 0.3f) BlurEffect(b, b, TileMode.Decal) else null } else renderEffect = null }
        }, contentAlignment = Alignment.Center) {
            if (icon != null) icon(animated, size.icon)
            else Canvas(Modifier.size(size.icon)) {
                c.g.tick.value
                markPath(c.markK, chev)
                val k = this.size.width / 24f
                scale(k, k, Offset.Zero) { drawPath(chev, animated, style = Stroke(2.25f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
            }
        }
        Box(Modifier.size(size.icon).graphicsLayer { c.g.tick.value; alpha = c.markS }, contentAlignment = Alignment.Center) { LgIconSpinner(animated, size.icon, still = still) }
        Box(Modifier.size(size.icon).graphicsLayer {
            c.g.tick.value
            alpha = (1f - c.markS) * c.markV
            if (icon != null) { val v = c.markV; if (v > 0f && v < 1f) { val s = lgLerp(SWAP_SCALE, 1f, v); scaleX = s; scaleY = s; val b = SWAP_BLUR * (1f - v) * d; renderEffect = if (b > 0.3f) BlurEffect(b, b, TileMode.Decal) else null } else renderEffect = null }
        }, contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(size.icon)) {
                val k = this.size.width / 24f
                val p = Path(); markPath(1f, p)
                scale(k, k, Offset.Zero) { drawPath(p, ink, style = Stroke(if (icon != null) 2.5f else 2.25f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
            }
        }
    }
}
