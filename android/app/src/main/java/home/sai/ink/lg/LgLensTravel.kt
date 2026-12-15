package home.sai.ink.lg

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/*
 * glass-lens.tsx (the travelling lens of a segmented control / tab bar), ported line for line as far as Compose allows.
 *
 * The lens leaves the old highlight, swells into clear glass that bends and magnifies the options it passes, then settles into
 * the flat highlight again. A label reads in the selected colour wherever the lens covers it (the "front" copy of the content,
 * clipped to the lens's shape) and in its own colour everywhere else. Press and hold opens the glass where the press lands: on
 * the selected option the lens opens in place; on another, glass grows out of the press while the highlight fades, and settles
 * there when the press is let go (a quick click still travels). Drag it and release to select.
 *
 * Android structure (see docs/LIQUID_GLASS_PORT_2C.md): [GlassLens] composes the content three times: Live (what you see and
 * touch), Back (recorded into a GraphicsLayer = the kit's `back` picture of the options that the lens bends: the track and the
 * labels in their `through` colour) and Front (the labels in the selected colour, clipped to the lens). The lens itself is one
 * `Modifier.liquidGlass` whose lens is filled by [LgLensController.fill] (the kit's `lens()`), on the engine's frame.
 */

/** One option is designed 80 units tall; the optics are scaled to the slider's 120-unit lens. */
private const val OPTION_UNITS = 80f
private const val OPTICS = (OPTION_UNITS * 1.35f) / 120f
/** The lens swells while it travels: width +12 %, height +35 %. */
private const val TRAVEL_W = 0.12f
private const val TRAVEL_H = 0.35f
/** A press on another option is held this long (ms) before glass appears under it. */
private const val HOLD_MS = 100L
/** The click that chooses comes right after the press is let go: this long (ms) without one, and the glass that appeared goes out. */
private const val GRACE_MS = 80L

enum class LgLensMode { Live, Back, Front }

/** An option's centre and size (dp, from the host's top-left); `r` = its corner radius, null for a pill. */
class LgLensBox(@JvmField var x: Float, @JvmField var y: Float, @JvmField var w: Float, @JvmField var h: Float, @JvmField var r: Float?)

class LgLensOption(val key: Any, var box: LgLensBox, var enabled: Boolean)

/** What the content of a [GlassLens] sees: which copy it is composing and how the lens stands. */
class LgLensScope internal constructor(val mode: LgLensMode, internal val ctl: LgLensController) {
    /** `data-glass-traveling`: paint the selected label as unselected, so it reads under clear glass. */
    val traveling get() = ctl.traveling
    /** `data-glass-moving`: the flat highlight is hidden (the lens has drawn). */
    val moving get() = ctl.moving
    val selected get() = ctl.shown
    val selectedColor get() = ctl.selectedColor
    /** Beneath the clear lens a label takes the selected colour too, unless it would be lost on the track: then it keeps its own. */
    fun through(own: Color): Color = if (ctl.reads(ctl.selectedColor) >= ctl.reads(own)) ctl.selectedColor else own
    /** Registers an option's place (Live copy only) and its enabled state. */
    fun Modifier.lensOption(key: Any, enabled: Boolean = true): Modifier =
        if (mode != LgLensMode.Live) this else this.onGloballyPositioned { c ->
            val p = c.positionInWindow()
            ctl.setOption(key, p.x, p.y, c.size.width.toFloat(), c.size.height.toFloat(), enabled)
        }
}

/** The state machine of glass-lens.tsx. One per [GlassLens]. */
class LgLensController {
    @JvmField val g = LgGlass()
    var root: LgRoot? = null
    var scope: CoroutineScope? = null
    var density = 1f
    var onSelect: (Any) -> Unit = {}

    // host geometry
    @JvmField var hostWinX = 0f; @JvmField var hostWinY = 0f; @JvmField var hostW = 0f; @JvmField var hostH = 0f
    private val options = LinkedHashMap<Any, LgLensOption>()
    /** The key the lens has been told (set by an effect, so that a change finds the lens at the old place and slides). */
    var selectedKey: Any? = null
    /** The key being composed now (labels follow it at once). */
    var shown: Any? = null
    var selectedColor: Color = Color.White
    var lensColor: Color = Color.White
    var trackColor: Color = Color.Transparent
    var enabled = true

    var traveling by mutableStateOf(false)
    var moving by mutableStateOf(false)
    /** The flat highlight fades out while the glass is apart from it (140 ms ease-out, `fade` animation), 0 = shown, 1 = gone. */
    @JvmField var fade = 0f
    private var fadeTo = 0f

    // state (glass-lens.tsx locals)
    private var target: LgLensBox? = null
    @JvmField var active = false
    private var pressed = false
    private var finger = -1L
    private var dragX: Float? = null
    private var dragY: Float? = null
    private var apart = false
    private var leaving = false
    private var holdJob: Job? = null
    private var graceJob: Job? = null
    private var wasTraveling = false
    private var downX = 0f; private var downY = 0f; private var moved = false
    private val mx = LgSpring(); private val my = LgSpring(); private val mw = LgSpring(); private val mh = LgSpring()
    private val mr = LgSpring(); private val press = LgSpring(); private val bud = LgSpring(1f, 0f)
    /** The lens's shape this frame (dp from the host's top-left): for the Front copy's clip. */
    @JvmField var shapeX = 0f; @JvmField var shapeY = 0f; @JvmField var shapeHx = 0f; @JvmField var shapeHy = 0f; @JvmField var shapeR = 0f
    @JvmField var shapeOn = false
    private var track = floatArrayOf(1f, 1f, 1f)

    init {
        g.swell = false; g.pull = false; g.material = LgMaterial.Clear
        g.lensOverride = { gl, m -> fill(gl, m) }
        g.extraStep = { dt, still -> step(dt, still) }
    }

    // ------------------------------------------------------------------------------ options
    fun setOption(key: Any, winX: Float, winY: Float, wPx: Float, hPx: Float, enabled: Boolean) {
        val d = density
        val w = wPx / d; val h = hPx / d
        val x = (winX - hostWinX) / d + w / 2f
        val y = (winY - hostWinY) / d + h / 2f
        val o = options[key]
        if (o == null) options[key] = LgLensOption(key, LgLensBox(x, y, w, h, null), enabled)
        else { o.box.x = x; o.box.y = y; o.box.w = w; o.box.h = h; o.enabled = enabled }
        if (key == selectedKey) sync(false)
    }

    fun forget(keys: Set<Any>) { options.keys.retainAll(keys) }

    /** The box of the selected option (the flat highlight's place). */
    fun selectedBox(): LgLensBox? = options[selectedKey]?.box

    private fun nearest(x: Float, y: Float): LgLensOption? {
        var best: LgLensOption? = null
        var d = Float.POSITIVE_INFINITY
        for (o in options.values) {
            val dd = abs(o.box.x - x) + abs(o.box.y - y) * 4f
            if (dd < d) { d = dd; best = o }
        }
        return best
    }

    private fun optionAt(x: Float, y: Float): LgLensOption? =
        options.values.firstOrNull { abs(it.box.x - x) <= it.box.w / 2f && abs(it.box.y - y) <= it.box.h / 2f }

    private fun luminance(c: FloatArray): Float {
        fun lin(v: Float) = if (v <= 0.04045f) v / 12.92f else Math.pow(((v + 0.055f) / 1.055f).toDouble(), 2.4).toFloat()
        return 0.2126f * lin(c[0]) + 0.7152f * lin(c[1]) + 0.0722f * lin(c[2])
    }

    /** How well a colour reads on the track: its contrast with it, 1 to 21 (glass-lens.tsx `reads`). */
    fun reads(c: Color): Float {
        val surface = root?.surface ?: Color.Black
        val t = trackColor
        // The track as the clear lens shows it: the track colour over the page.
        track[0] = lgLerp(surface.red, t.red, t.alpha); track[1] = lgLerp(surface.green, t.green, t.alpha); track[2] = lgLerp(surface.blue, t.blue, t.alpha)
        val mixed = floatArrayOf(lgLerp(track[0], c.red, c.alpha), lgLerp(track[1], c.green, c.alpha), lgLerp(track[2], c.blue, c.alpha))
        val a = luminance(mixed); val b = luminance(track)
        return (max(a, b) + 0.05f) / (min(a, b) + 0.05f)
    }

    // ------------------------------------------------------------------------------ sync
    private fun measure(): LgLensBox? {
        val o = options[selectedKey] ?: return null
        val b = o.box
        if (b.w < 2f || b.h < 2f) return null
        return LgLensBox(b.x, b.y, b.w, b.h, null)
    }

    /** `sync(slide)`: the selection (or its place) changed. */
    fun sync(slide: Boolean) {
        val old = target
        val next = measure()
        val same = next != null && old != null && abs(next.x - old.x) < 0.5f && abs(next.y - old.y) < 0.5f && abs(next.w - old.w) < 0.5f && abs(next.h - old.h) < 0.5f && next.r == old.r
        if (same) return
        // Glass that appeared under the press is the selection's lens from here on: it settles.
        if (apart) { apart = false; leaving = false; graceJob?.cancel(); fadeTo = 0f }
        val still = root?.still == true
        if (!slide || next == null || old == null || !visible() || still) {
            target = next
            if (next != null && !active) place(next)
            if (active && !pressed) stop()
            return
        }
        start()
        target = next
        g.wake?.invoke()
    }

    private fun visible() = hostW > 0f && hostH > 0f

    private fun place(b: LgLensBox) {
        mx.x = b.x; my.x = b.y; mw.x = b.w; mh.x = b.h; mr.x = b.r ?: (min(b.w, b.h) / 2f)
        mx.v = 0f; my.v = 0f; mw.v = 0f; mh.v = 0f; mr.v = 0f
    }

    private fun stop() {
        active = false
        press.x = 0f; press.v = 0f
        apart = false; leaving = false
        bud.x = 1f; bud.v = 0f
        fadeTo = 0f; fade = 0f
        target?.let { place(it) }
        traveling = false; moving = false
        g.invalidate()
    }

    private fun start() {
        if (active || target == null) return
        place(target!!)
        active = true
    }

    // ------------------------------------------------------------------------------ step
    private fun step(dt: Float, still: Boolean): Boolean {
        // The highlight's fade (a 140 ms ease-out animation in the kit).
        var fading = false
        if (fade != fadeTo) {
            val k = dt / 0.14f
            fade = if (fadeTo > fade) min(fadeTo, fade + k) else max(fadeTo, fade - k)
            fading = true
        }
        val tg = target
        if (!active || tg == null) return fading
        if (still) { stop(); return false }
        var goal = tg
        val dx = dragX
        if (dx != null) {
            val all = options.values.toList()
            val near = nearest(dx, dragY ?: my.x)
            if (near != null && all.isNotEmpty()) {
                val xs = all.map { it.box.x }
                goal = LgLensBox(lgClamp(dx, xs.min(), xs.max()), near.box.y, near.box.w, near.box.h, tg.r)
            }
        } else if (apart) goal = LgLensBox(mx.x, my.x, mw.x, mh.x, tg.r) // Let go, it stays where it appeared.
        val spec = if (dx != null) LgSprings.drag else LgSprings.slide
        val a = lgStepSpring(mx, goal.x, spec, dt)
        val b = lgStepSpring(my, goal.y, spec, dt)
        val c = lgStepSpring(mw, goal.w, spec, dt)
        val d = lgStepSpring(mh, goal.h, spec, dt)
        val f = goal.r != null && lgStepSpring(mr, goal.r!!, spec, dt)
        // The lens stays clear until it is within 6 % of an option's width from its target.
        val travelingNow = dx == null && hypot(mx.x - goal.x, my.x - goal.y) > tg.w * 0.06f
        // A lens that arrives by itself is lit softly as it lands (the engine's rule, above GLOW).
        if (wasTraveling && !travelingNow && !pressed && !apart && !leaving) g.light(brief = true)
        wasTraveling = travelingNow
        // Glass apart from the selection stays clear, on its way out too.
        val open = pressed || travelingNow || apart
        val movingNow = g.lensReady
        if (movingNow != moving) moving = movingNow
        val tr = if (!open || leaving) false else movingNow
        if (tr != traveling) traveling = tr
        val e = lgStepSpring(press, if (open) 1f else 0f, LgSprings.press, dt)
        val gg = lgStepSpring(bud, if (leaving) 0f else 1f, LgSprings.press, dt)
        if (leaving && bud.x < 0.02f) { stop(); return false }
        val movingAny = a || b || c || d || e || f || gg || fading
        // The lens has landed, and stays for as long as its light does: handed back to the flat highlight sooner, the rest of
        // the light would go out in one frame.
        if (!movingAny && !pressed && !apart && !g.lit()) stop()
        return movingAny
    }

    // ------------------------------------------------------------------------------ lens
    private fun rgb(c: Color, out: FloatArray) { out[0] = c.red; out[1] = c.green; out[2] = c.blue }

    /** glass-lens.tsx `lens()`. Fills [m] (dp from the host's top-left); false = no lens (the flat highlight shows). */
    private fun fill(gl: LgGlass, m: LgLens): Boolean {
        val tg = target
        shapeOn = false
        if (!active || tg == null) return false
        // Glass that appears apart from the selection grows out of the press, whole and already clear: the open lens, scaled about its centre.
        val s = lgClamp(bud.x, 0f, 1.15f)
        if (s < 0.02f) return false
        val p = lgClamp(press.x, -0.12f, 1.15f)
        val pc = lgClamp(press.x)
        val frost = 1f - pc
        val padX = 16f
        // Room for the larger of the lens and its target: it may travel between sizes.
        val tall = max(tg.h, mh.x)
        val padTop = round(tall * 0.3f + 6f)
        val padBottom = round(tall * 1.1f + 8f)
        // The optics follow the lens's own height, so they scale as it changes size.
        val unit = (mh.x / OPTION_UNITS) * s
        val swell = 1f + TRAVEL_H * p
        val hx = (mw.x / 2f) * (1f + TRAVEL_W * p) * s
        val hy = (mh.x / 2f) * swell * s
        val bevel = lgLerp(OPTION_UNITS * 0.42f, 62f * OPTICS, pc)
        val pill = tg.r == null
        // The highlight's corners, growing with the glass; a pill stays a pill.
        val radius = if (pill) 999f else min(min(mr.x * swell * s, hx), hy)
        m.left = -padX; m.top = -padTop; m.width = hostW + 2f * padX; m.height = hostH + padTop + padBottom
        m.unit = unit
        m.cx = padX + mx.x; m.cy = padTop + my.x
        m.hx = hx; m.hy = hy; m.radius = radius; m.bodyX = 0f
        // Shading deeper than a square corner would meet in diagonal seams: the bevel stays within the corner, and the bend keeps the depth it has on a pill.
        m.bevel = if (pill) bevel else min(bevel, (radius / unit) * 1.2f)
        m.band = if (pill) 0f else bevel * 0.35f
        m.shadow = 0.12f * lgLerp(0.55f, 1f, pc)
        m.shadowSoftness = 34f * OPTICS * lgLerp(0.6f, 1f, pc)
        m.shadowOffset = 22f * OPTICS * lgLerp(0.5f, 1f, pc)
        m.strength = pc
        rgb(lensColor, m.color)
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
        // What the lens's rim mirrors while it travels (clear): the page around the options.
        m.reflectionOn = true; m.reflectionHeight = tall
        gl.finishLens(m, tall)
        // The press light is kept where the press landed, measured from the host's centre: the lens is elsewhere.
        if (m.lightWhite > 0f) { m.lightX -= (mx.x - hostW / 2f); m.lightY -= (my.x - hostH / 2f) }
        shapeX = mx.x; shapeY = my.x; shapeHx = hx; shapeHy = hy; shapeR = min(radius, min(hx, hy)); shapeOn = true
        return true
    }

    // ------------------------------------------------------------------------------ pointer
    private fun appear() {
        holdJob = null
        val tg = target
        if (!pressed || active || tg == null || !visible()) return
        val x = dragX ?: downX
        val near = nearest(x, downY) ?: return
        val xs = options.values.map { it.box.x }
        place(LgLensBox(lgClamp(x, xs.min(), xs.max()), near.box.y, near.box.w, near.box.h, tg.r))
        bud.x = 0f; bud.v = 0f
        press.x = 1f; press.v = 0f
        apart = true; active = true
        dragX = x; dragY = downY
        // 140 ms: the highlight is gone before the glass has grown or gone.
        fadeTo = 1f
        g.wake?.invoke()
    }

    /** The press chose nothing: the glass goes back into the point it grew from, and the highlight returns. */
    private fun leave() {
        graceJob = null
        if (!apart || pressed) return
        leaving = true
        fadeTo = 0f
        g.wake?.invoke()
    }

    /** The host's pointer stream (Initial pass; nothing is consumed: a tap still clicks the option). */
    fun onPointer(type: PointerEventType, id: Long, xHost: Float, yHost: Float, xWin: Float, yWin: Float, mouse: Boolean, isPrimary: Boolean) {
        val sc = scope ?: return
        val reduced = root?.still == true
        when (type) {
            PointerEventType.Press -> {
                if (!isPrimary || finger != -1L || reduced || target == null || !visible() || !enabled) return
                val option = optionAt(xHost, yHost) ?: return
                g.pointerDown(xWin, yWin, mouse)
                holdJob?.cancel(); graceJob?.cancel()
                // A new press ends glass that was on its way out.
                if (leaving) stop()
                pressed = true; finger = id; moved = false
                downX = xHost; downY = yHost
                // The glass opens where the press lands. On the selected option the lens opens in place, at once. On another, a quick click
                // sends the lens travelling as ever; held (HOLD) or dragged, the press has glass appear under it.
                val other = !active && option.key != selectedKey && option.enabled
                if (other) holdJob = sc.launch { delay(HOLD_MS); appear() } else start()
                g.wake?.invoke()
            }
            PointerEventType.Move -> {
                if (id != finger) return
                if (!moved && abs(xHost - downX) < 4f) return
                moved = true
                dragX = xHost
                // Dragged before it was held long enough: the glass appears now.
                if (holdJob != null) { holdJob?.cancel(); appear() }
                g.wake?.invoke()
            }
            PointerEventType.Release -> end(id, true)
            PointerEventType.Exit -> {}
            else -> {}
        }
    }

    fun cancel(id: Long) = end(id, false)

    private fun end(id: Long, up: Boolean) {
        if (id != finger) return
        val sc = scope ?: return
        finger = -1L
        holdJob?.cancel(); holdJob = null
        pressed = false
        g.pointerUp()
        val dx = dragX
        if (moved && dx != null && up) {
            val near = nearest(dx, dragY ?: my.x)
            if (near != null && near.key != selectedKey && near.enabled) { onSelect(near.key) } else apart = false // Dragged back over the selected option, the glass settles on it like any dragged lens.
        }
        // Let go where it appeared: the click that follows chooses the option. A press that is cancelled, or one no click follows, chooses nothing.
        if (apart) { if (!up) leave() else graceJob = sc.launch { delay(GRACE_MS); leave() } }
        dragX = null; dragY = null
        g.wake?.invoke()
    }
}

/**
 * The sliding lens of a segmented control / tab bar (glass-lens.tsx `GlassLens`), as a building block: put your options in
 * [content] (mark each with `Modifier.lensOption(key)` in its Live copy), and the lens travels to `selected` when it changes.
 * [lensColor] is the flat highlight's colour (the lens colour), [selectedColor] the colour of a label under the lens, [trackColor]
 * the track the options sit on (drawn under the options, and in the picture the lens bends). Without a root / RuntimeShader
 * the highlight simply jumps.
 *
 * The three copies of [content] (see [LgLensMode]) must lay out identically.
 */
@Composable
fun GlassLens(
    selected: Any?,
    onSelect: (Any) -> Unit,
    lensColor: Color,
    selectedColor: Color,
    trackColor: Color,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(percent = 50),
    enabled: Boolean = true,
    content: @Composable LgLensScope.() -> Unit,
) {
    val root = LocalLgRoot.current
    val density = LocalDensity.current.density
    val scope = rememberCoroutineScope()
    val ctl = remember { LgLensController() }
    ctl.root = root; ctl.scope = scope; ctl.density = density; ctl.onSelect = onSelect
    ctl.lensColor = lensColor; ctl.selectedColor = selectedColor; ctl.trackColor = trackColor; ctl.enabled = enabled
    if (root != null) ctl.g.surface = root.surface
    val live = remember(ctl) { LgLensScope(LgLensMode.Live, ctl) }
    val back = remember(ctl) { LgLensScope(LgLensMode.Back, ctl) }
    val front = remember(ctl) { LgLensScope(LgLensMode.Front, ctl) }
    val backLayer = rememberGraphicsLayer()
    ctl.shown = selected
    LaunchedEffect(selected) { ctl.selectedKey = selected; ctl.sync(true); ctl.g.invalidate() }
    LaunchedEffect(lensColor, selectedColor, trackColor) { ctl.g.invalidate() }
    DisposableEffect(root, ctl) {
        val g = ctl.g
        g.wake = { root?.wake(g) }
        root?.buttons?.add(g)
        onDispose { root?.buttons?.remove(g); g.wake = null }
    }

    Box(
        modifier
            .onGloballyPositioned { c ->
                val p = c.positionInWindow()
                ctl.hostWinX = p.x; ctl.hostWinY = p.y
                ctl.hostW = c.size.width / density; ctl.hostH = c.size.height / density
                ctl.sync(false)
            }
            .pointerInput(ctl) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent(PointerEventPass.Initial)
                        val c = e.changes.firstOrNull() ?: continue
                        val xh = c.position.x / density; val yh = c.position.y / density
                        val mouse = c.type == PointerType.Mouse || c.type == PointerType.Stylus
                        when {
                            e.type == PointerEventType.Press -> ctl.onPointer(e.type, c.id.value, xh, yh, (ctl.hostWinX / density) + xh, (ctl.hostWinY / density) + yh, mouse, true)
                            e.type == PointerEventType.Move -> ctl.onPointer(e.type, c.id.value, xh, yh, 0f, 0f, mouse, true)
                            e.type == PointerEventType.Release -> ctl.onPointer(e.type, c.id.value, xh, yh, 0f, 0f, mouse, true)
                        }
                    }
                }
            },
    ) {
        // Live: the track, the flat highlight under the selected option, the options.
        Box(
            Modifier
                .background(trackColor, shape)
                .drawBehind {
                    ctl.g.tick.value
                    val o = ctl.selectedBox()
                    val a = (1f - ctl.fade) * (if (ctl.moving) 0f else 1f)
                    if (o != null && a > 0.001f) {
                        val d = density
                        val r = o.r ?: (min(o.w, o.h) / 2f)
                        drawRoundRect(lensColor.copy(alpha = lensColor.alpha * a), Offset((o.x - o.w / 2f) * d, (o.y - o.h / 2f) * d), Size(o.w * d, o.h * d), CornerRadius(r * d))
                    }
                },
        ) { live.content() }
        // Back: the track and the options as the lens sees them (never shown, only recorded).
        Box(
            Modifier.matchParentSize().drawWithContent { backLayer.record { this@drawWithContent.drawContent() } },
        ) {
            Box(Modifier.matchParentSize().background(trackColor, shape))
            back.content()
        }
        // The lens: glass over the options, drawn by the engine; it takes no press of its own (the host's pointer stream drives it).
        Box(
            Modifier.matchParentSize().liquidGlass(
                material = LgMaterial.Clear, swell = false, pull = false, interactive = false, state = ctl.g,
                fallback = LgFallback(Color.Transparent),
                underlay = { gl -> drawLayer(backLayer) },
            ),
        )
        // Front: the labels in the selected colour, cut to the lens's shape.
        Box(
            Modifier.matchParentSize().drawWithContent {
                ctl.g.tick.value
                if (!ctl.shapeOn) return@drawWithContent
                val d = density
                val path = Path().apply {
                    addRoundRect(
                        RoundRect(
                            (ctl.shapeX - ctl.shapeHx) * d, (ctl.shapeY - ctl.shapeHy) * d, (ctl.shapeX + ctl.shapeHx) * d, (ctl.shapeY + ctl.shapeHy) * d,
                            CornerRadius(ctl.shapeR * d),
                        ),
                    )
                }
                clipPath(path) { this@drawWithContent.drawContent() }
            },
        ) { front.content() }
    }
}
