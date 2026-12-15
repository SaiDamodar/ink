package home.sai.ink.lg

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sqrt

/** glass-layer.tsx `GlassMaterial`. */
enum class LgMaterial { Clear, Tinted }

/** glass-layer.tsx `GlassOptics.bendMode`. */
enum class LgBendMode { Edge, Radial, Bezel }

/** glass-layer.tsx `GlassOptics.dark`: dark glass's own tint cover, colour and rim line. */
data class LgDark(
    val tint: Float? = null, val tintColor: Color? = null, val borderColor: Color? = null, val borderAlpha: Float? = null,
    val outlineColor: Color? = null, val outlineAlpha: Float? = null,
)

/**
 * glass-layer.tsx `GlassOptics`: fine-tuning of the glass, every field defaults to the kit's own value. Read on every
 * frame; widths are in dp. `null` = the kit's default.
 */
data class LgOptics(
    val tintColor: Color? = null,
    val borderColor: Color? = null, val borderAlpha: Float? = null, val borderWidth: Float? = null,
    val outlineColor: Color? = null, val outlineAlpha: Float? = null, val outlineWidth: Float? = null,
    val frostMix: Float? = null, val frostEdge: Float? = null, val saturation: Float? = null,
    val clearBlur: Float? = null, val clearBlurEdge: Float? = null,
    val refraction: Float? = null, val bendMode: LgBendMode? = null, val bendDepth: Float? = null, val bendCurve: Float? = null,
    val dispersion: Float? = null, val magnify: Float? = null, val zoom: Float? = null, val rimShine: Float? = null,
    val light: Float? = null, val rim: Float? = null, val rimWidth: Float? = null, val bevel: Float? = null,
    val fresnel: Float? = null, val inner: Float? = null, val reflection: Float? = null, val caustic: Float? = null, val mirror: Float? = null,
    val cursorLight: Boolean? = null,
    val shadow: Float? = null, val shadowSoftness: Float? = null, val shadowOffset: Float? = null, val shadowFlush: Boolean? = null,
    val dark: LgDark? = null,
)

/** The cursor (mouse / stylus hover) shared by every glass of a window: engine.ts `pointer` (the cursor light). */
object LgPointer {
    @JvmField var x = 0f
    @JvmField var y = 0f
    @JvmField var active = false
    @JvmField var moved = false
    @JvmField var mix = 0f
}

/**
 * The per-glass state of glass-layer.tsx's `GlassLayer` (its springs, press/hover, pulse) together with the parts of
 * engine.ts that belong to one view: the light of a press (LIGHT, `stepLight`/`shineOf`), the flash of a press (GLOW,
 * `flash`/`stepFlash`/`flashOf`) and the pull (PULL, `stepPull`). [step] advances all of it, [fillLens] writes the frame's
 * [LgLens]. Nothing here allocates per frame.
 */
class LgGlass {
    // ---- configuration (written from composition, read on every frame)
    @JvmField var material = LgMaterial.Clear
    @JvmField var tint = 0.6f
    @JvmField var blur = 0f
    @JvmField var backdropBlur = 0f
    @JvmField var optics: LgOptics? = null
    @JvmField var live = false
    @JvmField var swell = true
    @JvmField var pull = true
    @JvmField var restHeight: Float? = null
    /** The colour of tinted glass (the host's own `bg-*` colour in the kit) and its optional border colour. */
    var fill: Color = Color.White
    var fillBorder: Color? = null
    @JvmField var fillBorderWidth = 1f
    /** The page colour the glass sits on (surfaceColorOf). */
    var surface: Color = Color.Black
    /** Pill unless a corner radius (dp) is given. Per-corner radii: tl, tr, br, bl. */
    @JvmField var cornerDp = -1f
    @JvmField var hasCorners = false
    @JvmField val cornerDps = FloatArray(4)
    @JvmField var disabled = false
    /** Phase 2C: the gooey droplet / bud row of this glass (LgLayerExtras.kt), null = none. */
    @JvmField var droplet: LgDroplet? = null
    /** Phase 2C: the root this glass belongs to (set by the node), for the innermost-glass-gets-the-press rule. */
    @JvmField var root: LgRoot? = null
    private var nod = 0f

    // ---- measured by the node
    @JvmField var w = 0f
    @JvmField var h = 0f
    /** The host's rest centre in the window (dp). */
    @JvmField var screenX = 0f
    @JvmField var screenY = 0f
    /** The host's top-left in the window (px), set by the node. */
    @JvmField var winX = 0f
    @JvmField var winY = 0f
    /** The host's outline (cached per size), for the CSS-equivalent fallback. */
    @JvmField var outline: androidx.compose.ui.graphics.Outline? = null

    // ---- outputs
    /** "light" or "dark": what the glass's tint ended up as (the text colour follows it; kit data-glass-tone). */
    @JvmField var darkGlass = false
    /** Scale the host's content takes (the kit scales the host element with `scale`), times a pull's stretch. */
    @JvmField var contentScale = 1f
    @JvmField var contentScaleX = 1f
    @JvmField var contentScaleY = 1f
    @JvmField var pullX = 0f
    @JvmField var pullY = 0f
    /** `--glass-bend` (pulse): extra stretch for content. */
    @JvmField var bendX = 1f
    @JvmField var bendY = 1f

    // ---- glass-layer.tsx state
    private val press = LgSpring()
    private val growX = LgSpring()
    private val growY = LgSpring()
    private val scale = LgSpring(1f)
    @JvmField var pressed = false
    @JvmField var hovered = false
    private var settle = 0f
    private var bend = 0f
    private var bendFrom = 0f
    private var colorT = 1f
    @JvmField var pulseHold: Float? = null
    /** The glass has drawn its first frame (the kit's data-glass-ready). */
    @JvmField var ready = false

    // ---- LIGHT (engine.ts lights)
    private val lightGlow = LgSpring()
    private var lightX = 0f
    private var lightY = 0f
    private var lightPress = false
    @JvmField var lightKey = false

    // ---- GLOW (engine.ts flashes)
    private val flashGlow = LgSpring()
    private val flashSpread = LgSpring()
    private var flashX = 0f
    private var flashY = 0f
    private var flashHold = 0f
    private var flashLevel = 0f
    private var flashSmall = 0f
    private var flashHeight = 0f
    private var flashBy = false
    private var flashKey = false
    private var flashChoice = false
    /** How bright the flash of a press is now (read by popups, which carry it on when the control becomes the surface). */
    val glowNow: Float get() = flashGlow.x
    private var flashHalo = false
    private var flashBrief = false

    // ---- PULL (engine.ts pulls)
    private val pullSx = LgSpring()
    private val pullSy = LgSpring()
    private var pullBy = false
    private var byX = 0f; private var byY = 0f; private var nowX = 0f; private var nowY = 0f
    private var byCx = 0f; private var byCy = 0f; private var lastX = 0f; private var lastY = 0f; private var bySize = 0f
    private var driftX = 0f
    private var driftY = 0f
    private var stretchSx = 1f
    private var stretchSy = 1f
    /** Set by [step]: a pointer holds this glass and may be pulling it (engine `held`). */
    @JvmField var held = false

    @JvmField val lens = LgLens()
    /** Read by the node's draw block: bumping it redraws the glass (and nothing else). */
    @JvmField val tick = LgTick()
    fun invalidate() = tick.bump()
    /** Measured body (engine.ts `Melt`), set by [LgCohere]. */
    @JvmField var mX = 0f; @JvmField var mY = 0f; @JvmField var mHx = 0f; @JvmField var mHy = 0f
    @JvmField var mR = 0f; @JvmField var mFr = 0f; @JvmField var mRest = 0f; @JvmField var mDu = 0f
    /** True once [fillLens] filled [lens] at least once. */
    @JvmField var lensReady = false

    /**
     * A component with its own lens (GlassBadge: glass-badge.tsx builds a lens of its own, not GlassLayer's): fills the lens
     * instead of [fillLens]'s GlassLayer maths and returns false while too small. Call [finishLens] at its end.
     */
    @JvmField var lensOverride: ((LgGlass, LgLens) -> Boolean)? = null
    /** Extra per-frame motion (the badge's flowing text): advanced by [step], true while it moves. */
    @JvmField var extraStep: ((Float, Boolean) -> Boolean)? = null

    /** Called by the node when something changed that needs a frame. */
    @JvmField var wake: (() -> Unit)? = null

    // ----------------------------------------------------------------------------------- input
    fun pointerDown(xWin: Float, yWin: Float, isMouse: Boolean) {
        if (disabled) return
        if (swell) { pressed = true }
        // engine.ts `innermost`: a press belongs to the innermost glass under it (a button on a card lights up, the card does not).
        val inner = root?.let { LgInnermost.under(it, this, xWin, yWin) } == true
        // LIGHT: where the press landed, from the lens centre.
        if (LgLight.on && !inner) { lightPress = true; lightX = xWin - screenX; lightY = yWin - screenY }
        // GLOW: a button takes the flash of a press.
        if (swell && !inner) flash(xWin, yWin, false, false, false)
        // PULL: held glass follows the pointer a little way.
        if (pull && swell && LgPull.on && !inner) {
            pullBy = true; held = true
            byX = xWin; byY = yWin; nowX = xWin; nowY = yWin; byCx = screenX; byCy = screenY; lastX = screenX; lastY = screenY
            bySize = max(w, h)
        }
        wake?.invoke()
    }

    fun pointerMove(xWin: Float, yWin: Float) {
        if (pullBy) { nowX = xWin; nowY = yWin; wake?.invoke() }
    }

    fun pointerUp() {
        pressed = false
        lightPress = false
        flashBy = false
        pullBy = false; held = false
        wake?.invoke()
    }

    fun hoverEnter() { if (swell && !disabled) { hovered = true; wake?.invoke() } }
    fun hoverExit() { pressed = false; hovered = false; wake?.invoke() }

    /** `pulse`: the glass swells as if hovered and pressed for a moment (glass-layer.tsx pulseRef). */
    fun pulse() {
        if (!swell || disabled) return
        if (hovered) { growX.v += LgLayerConst.PULSE_KICK_X; growY.v += LgLayerConst.PULSE_KICK_Y }
        settle = max(0f, pulseHold ?: LgLayerConst.PULSE)
        // A button is lit as it swells, as by a press at its centre (the engine's rule, above GLOW).
        flash(0f, 0f, true, false, false, false)
        wake?.invoke()
    }

    /** engine.ts `lit(view)`: its light (a press's or a brief one) has not gone out yet. */
    fun lit(): Boolean = lightGlow.x > 0.004f || flashGlow.x > 0.004f || flashHold > 0f || lightPress || lightKey

    /** glass-layer.tsx `playNod`: a hover's swell alone for PULSE seconds (a droplet splitting off or melting in). */
    fun nod() {
        if (!swell || disabled) return
        if (hovered) { growX.v += LgLayerConst.PULSE_KICK_X; growY.v += LgLayerConst.PULSE_KICK_Y } else nod = LgLayerConst.PULSE
        wake?.invoke()
    }

    /** engine.light(view): lights the glass at its centre with no press behind it. `brief`: GLOW_BRIEF timing. */
    fun light(brief: Boolean = false, halo: Boolean = false) { flash(0f, 0f, true, false, halo, brief); wake?.invoke() }

    /** engine.ts `flash`: light on this glass at this window point (dp) or, [centre], at its centre. Presses add up to `stack`. */
    private fun flash(x: Float, y: Float, centre: Boolean, choice: Boolean, halo: Boolean, brief: Boolean = false) {
        // A light that is still bright keeps spreading from where it is: only a fresh one starts small.
        if (flashGlow.x < 0.08f) { flashSpread.x = 0f; flashSpread.v = 0f }
        flashX = if (centre) 0f else lgClamp(x - screenX, -w / 2f, w / 2f)
        flashY = if (centre) 0f else lgClamp(y - screenY, -h / 2f, h / 2f)
        flashChoice = choice; flashHalo = halo; flashBrief = brief
        flashHeight = h
        // (A surface takes the wide set of values, whatever its own shape.)
        flashSmall = if (choice) 0f else 1f - lgSmooth(2f, 2.4f, w / max(h, 1f))
        val tune = flashTune(flashSmall, flashBrief)
        flashLevel = min(max(flashGlow.x, 0f) + (if (choice) tune.select else 1f), tune.stack)
        flashHold = tune.hold
        flashBy = !centre
    }

    private class FlashTune(val amount: Float, val stack: Float, val select: Float, val selectReach: Float, val selectSpread: Float, val reach: Float, val spread: Float,
                            val hold: Float, val riseSpeed: Float, val fadeSpeed: Float, val spreadSpeed: Float, val halo: Float)
    private val tuneCache = arrayOfNulls<FlashTune>(1)

    /** engine.ts `flashTune`: GLOW blended towards GLOW_SMALL by `small`, optionally with GLOW_BRIEF's timing. */
    private fun flashTune(small: Float, brief: Boolean): FlashTune {
        val a = LgGlow.GLOW; val b = LgGlow.SMALL
        val s = lgClamp(small)
        fun m(x: Float, y: Float) = if (s <= 0f) x else if (s >= 1f) y else lgLerp(x, y, s)
        return FlashTune(
            a.amount, m(a.stack, b.stack), a.select, a.selectReach, a.selectSpread, m(a.reach, b.reach), m(a.spread, b.spread),
            if (brief) LgGlow.BRIEF_HOLD else m(a.hold, b.hold), if (brief) LgGlow.BRIEF_RISE else m(a.riseSpeed, b.riseSpeed),
            if (brief) LgGlow.BRIEF_FADE else m(a.fadeSpeed, b.fadeSpeed), if (brief) LgGlow.BRIEF_SPREAD else m(a.spreadSpeed, b.spreadSpeed), a.halo,
        )
    }

    // ----------------------------------------------------------------------------------- frame
    /**
     * glass-layer.tsx `view.step` + engine.ts `stepLight` + `stepFlash` + `stepPull`. [still]: reduced motion (springs sit at
     * their targets). Returns true while anything still moves.
     */
    fun step(dt: Float, still: Boolean): Boolean {
        if (still) {
            extraStep?.invoke(0f, true)
            press.x = 0f; growX.x = 0f; growY.x = 0f; press.v = 0f; growX.v = 0f; growY.v = 0f
            bendFrom = if (hovered) 1f else 0f
            settle = 0f; bend = 0f; bendX = 1f; bendY = 1f; nod = 0f
            droplet?.still(this)
            scale.x = 1f; scale.v = 0f
            contentScale = 1f
            val changed = colorT != 1f
            colorT = 1f
            lightGlow.x = if (LgLight.on && (lightPress || lightKey)) LgLight.press else 0f; lightGlow.v = 0f
            flashGlow.x = 0f; flashGlow.v = 0f; flashSpread.x = 0f; flashSpread.v = 0f; flashHold = 0f
            pullSx.x = 0f; pullSx.v = 0f; pullSy.x = 0f; pullSy.v = 0f; driftX = 0f; driftY = 0f
            pullX = 0f; pullY = 0f; stretchSx = 1f; stretchSy = 1f
            contentScaleX = 1f; contentScaleY = 1f
            return changed
        }
        val greeting = settle > 0f
        settle = max(0f, settle - dt)
        val nodding = nod > 0f
        nod = max(0f, nod - dt)
        val hov = if (hovered || greeting || nodding) 1f else 0f
        // A pulse swells the glass as a press does, on top of the hover.
        val down = pressed || (swell && held) || greeting
        val target = if (down) min(LgLayerConst.PRESS_SCALE, maxScale()) else if (hov > 0f) min(LgLayerConst.HOVER_SCALE, maxScale()) else 1f
        val a = lgStepSpring(press, if (down) 1f else 0f, LgSprings.press, dt)
        val b = lgStepSpring(growX, hov, LgSprings.hoverX, dt)
        val c = lgStepSpring(growY, hov, LgSprings.hoverY, dt)
        val d = lgStepSpring(scale, target, LgSprings.press, dt)
        val e = droplet?.step(this, dt, pressed) ?: false
        // The content follows the glass while the pulse lasts, and lets go as it settles.
        bend = lgClamp(bend + ((if (greeting) 1f else 0f) - bend) * min(1f, dt * (if (greeting) LgLayerConst.BEND_IN else LgLayerConst.BEND_OUT)))
        if (!greeting && bend < 0.004f) bend = 0f
        bendFrom = lgClamp(bendFrom + (hov - bendFrom) * min(1f, dt * (if (hov > bendFrom) LgLayerConst.BEND_EVEN else LgLayerConst.BEND_BACK)))
        val by = bend * LgLayerConst.BEND_AMOUNT * 2f * LgLayerConst.HOVER_GROW
        if (bend > 0f) { bendX = 1f + (by * (growX.x - bendFrom) * h) / max(w, 1f); bendY = 1f + by * (growY.x - bendFrom) } else { bendX = 1f; bendY = 1f }
        val fading = 1f - colorT > 0.004f
        colorT = if (fading) colorT + (1f - colorT) * min(1f, dt * 14f) else 1f
        // engine.ts stepLight
        val heldLight = lightPress || lightKey
        val lightTarget = if (LgLight.on && heldLight) LgLight.press else 0f
        val l = if (heldLight) lgStepSpring(lightGlow, lightTarget, (2f * Math.PI.toFloat()) / max(LgLight.rise, 0.01f), lgClamp(1f - LgLight.riseBounce, 0.05f, 1f), dt)
        else lgStepSpring(lightGlow, lightTarget, (2f * Math.PI.toFloat()) / max(LgLight.fade, 0.01f), 1f, dt)
        // engine.ts stepFlash
        val f = stepFlash(dt)
        // engine.ts stepPull
        val p = stepPull(dt)
        contentScale = scale.x
        val x = extraStep?.invoke(dt, still) ?: false
        return x || a || b || c || d || e || greeting || nodding || bend > 0f || fading || l || f || p
    }

    private fun stepFlash(dt: Float): Boolean {
        if (flashGlow.x == 0f && flashLevel == 0f && flashHold == 0f && !flashBy && !flashKey) return false
        val lit = flashBy || flashKey || flashHold > 0f
        val holding = flashHold > 0f
        flashHold = max(0f, flashHold - dt)
        val tune = flashTune(flashSmall, flashBrief)
        val a = lgStepSpring(flashGlow, if (lit) flashLevel else 0f, if (lit) tune.riseSpeed else tune.fadeSpeed, 1f, dt)
        val b = lgStepSpring(flashSpread, if (lit || flashGlow.x > 0.004f) 1f else 0f, tune.spreadSpeed, 1f, dt)
        // A press held still changes nothing: the loop rests until the hold runs out or the press ends.
        return holding || a || (b && flashGlow.x > 0.004f)
    }

    private fun stepPull(dt: Float): Boolean {
        if (!pullBy && pullSx.x == 0f && pullSy.x == 0f && pullSx.v == 0f && pullSy.v == 0f && driftX == 0f && driftY == 0f) {
            pullX = 0f; pullY = 0f; stretchSx = 1f; stretchSy = 1f; contentScaleX = scale.x; contentScaleY = scale.x
            return false
        }
        if (pullBy && (!pull || !LgPull.on)) { pullBy = false; held = false }
        val wv = max(w, 1f); val hv = max(h, 1f)
        val size = max(wv, hv)
        val small = size <= LgPull.smallUntil
        var tx = 0f; var ty = 0f
        if (pullBy) {
            // The glass's rest centre, without the pull.
            val atX = screenX; val atY = screenY
            // Small glass: how far the pointer has gone since the press. Larger: how far past the edge it is.
            val dx = if (small) nowX - byX - (atX - byCx) else nowX - lgClamp(nowX, atX - wv / 2f, atX + wv / 2f)
            val dy = if (small) nowY - byY - (atY - byCy) else nowY - lgClamp(nowY, atY - hv / 2f, atY + hv / 2f)
            val limit = if (small) LgPull.smallReach + LgPull.smallReachPerPx * size else min(LgPull.reachMax, LgPull.reach + LgPull.reachPerPx * size)
            tx = lgRubberBand(dx, limit, LgPull.resistance)
            ty = lgRubberBand(dy, limit, LgPull.resistance)
            if (dt > 0f) {
                driftX += ((atX - lastX) / dt - driftX) * min(1f, dt * LgPull.driftIn)
                driftY += ((atY - lastY) / dt - driftY) * min(1f, dt * LgPull.driftIn)
            }
            lastX = atX; lastY = atY
        } else {
            driftX = if (abs(driftX) < 1f) 0f else driftX * kotlin.math.exp(-dt * LgPull.driftOut)
            driftY = if (abs(driftY) < 1f) 0f else driftY * kotlin.math.exp(-dt * LgPull.driftOut)
        }
        val omega: Float; val zeta: Float
        if (pullBy) { omega = (2f * Math.PI.toFloat()) / (LgPull.follow + LgPull.followPerPx * bySize); zeta = 1f }
        else { omega = (2f * Math.PI.toFloat()) / LgPull.release; zeta = 1f - LgPull.releaseBounce }
        val mx = lgStepSpring(pullSx, tx, omega, zeta, dt)
        val my = lgStepSpring(pullSy, ty, omega, zeta, dt)
        val most = if (small) LgPull.smallStretchMax else LgPull.stretchMax
        val kx = min(most, (LgPull.stretch * abs(pullSx.x)) / wv + LgPull.stretchPerSpeed * abs(pullSx.v) + LgPull.stretchPerDrift * abs(driftX))
        val ky = min(most, (LgPull.stretch * abs(pullSy.x)) / hv + LgPull.stretchPerSpeed * abs(pullSy.v) + LgPull.stretchPerDrift * abs(driftY))
        stretchSx = (1f + kx) / sqrt(1f + ky)
        stretchSy = (1f + ky) / sqrt(1f + kx)
        val on = abs(pullSx.x) > 0.01f || abs(pullSy.x) > 0.01f
        pullX = if (on) pullSx.x else 0f
        pullY = if (on) pullSy.x else 0f
        val even = abs(stretchSx - 1f) < 1e-4f && abs(stretchSy - 1f) < 1e-4f
        if (even) { stretchSx = 1f; stretchSy = 1f }
        contentScaleX = scale.x * stretchSx; contentScaleY = scale.x * stretchSy
        return pullBy || mx || my || driftX != 0f || driftY != 0f
    }

    private fun maxScale() = 1f + (2f * LgLayerConst.MAX_GROW_PX) / max(w, 1f)

    // ----------------------------------------------------------------------------------- lens
    private fun rgb(c: Color, out: FloatArray) { out[0] = c.red; out[1] = c.green; out[2] = c.blue }

    /** The tint colour clear glass ends up as (glass-layer.tsx `lens()`: yours, else the dark glass's, else white on a light page and black on a dark one). */
    fun tintColor(): Color {
        val o = optics
        val lum = luminanceOf(surface)
        val custom: Color? = o?.tintColor ?: (if (lum > 0.5f) null else o?.dark?.tintColor)
        return custom ?: if (lum > 0.5f) Color.White else Color.Black
    }

    /** Clear glass is dark (white text) when its tint is: the kit's `data-glass-tone`. Safe to read while composing. */
    fun isDark(): Boolean = material == LgMaterial.Clear && luminanceOf(tintColor()) <= 0.5f

    /** The glass's tone for text: true when the glass ended up dark (white text), glass-layer.tsx `darkGlass`. */
    private fun luminanceOf(c: Color) = 0.2126f * c.red + 0.7152f * c.green + 0.0722f * c.blue

    /**
     * glass-layer.tsx `lens()` (the part after the measuring): fills [m] for this frame. `dpr` is only used to size the
     * canvas room. Returns false while the glass is too small to draw.
     */
    fun fillLens(m: LgLens): Boolean {
        if (w < 2f || h < 2f) return false
        m.reset()
        lensOverride?.let { return it(this, m) }
        val clear = material == LgMaterial.Clear
        val o = optics
        val pc = lgClamp(press.x)
        val p = lgClamp(press.x, -0.12f, 1.15f)
        // (The kit scales the host with the glass spring and divides it out of the canvas; here the glass is never scaled, so s = 1.)
        val k = lgLerp(1f, min(LgLayerConst.PRESS_SCALE, maxScale()), p)
        val grow = h * LgLayerConst.HOVER_GROW
        val sh = max(1f, restHeight ?: h)
        val hy = (h / 2f) * k + grow * growY.x
        // The gooey droplet (glass-layer.tsx): `t` how far out it is, `pull` how far the body's end draws back for it.
        val dr = droplet?.takeIf { it.active }
        val row = dr != null && dr.row
        val t = if (dr != null) lgClamp(dr.drop.x, 0f, if (row) 1.2f else 1.06f) else 0f
        if (dr != null) dr.measure(w, h)
        val dpull = if (row) dr!!.budPull * t else h * (1f + LgLayerConst.DROPLET_GAP) * t
        val dropX = (w / 2f - h / 2f) * k + grow * lgLerp(growX.x - growY.x, growX.x * 0.5f, lgSmooth(0f, 0.15f, t))
        val swing = if (row) ceil((dr!!.spots[dr.spots.size - 1].x - (w / 2f - dr.budPull)) * LgBud.overshoot) + 2f else 0f
        val reach = max((w / 2f) * k + grow * growX.x, if (!row && t > 0.001f) dropX + hy else 0f)
        val px = stretchSx
        val py = stretchSy
        // Room for the longest a pull can make it, taken once.
        val most = if (px == 1f && py == 1f) 0f else if (max(w, h) <= LgPull.smallUntil) LgPull.smallStretchMax else LgPull.stretchMax
        // A button also keeps room for its side of a bridge to glass it melts into (COHESION).
        val melt = if (swell) ceil(LgCohesion.softness(h) / 4f) + 3f else 0f
        val cast = (o?.shadow ?: 1f) > 0f
        val softly = (if (swell) 34f else 34f * 0.6f) * max(0.05f, o?.shadowSoftness ?: 1f) * 1.5f
        val below = ((if (swell) 22f else 22f * 0.5f) * max(0f, o?.shadowOffset ?: 1f) * 1.6f + softly) / LG_DESIGN_HEIGHT
        val beside = if (cast && (o?.shadowSoftness ?: 1f) > 1f) ceil((sh * softly) / LG_DESIGN_HEIGHT) + 8f else 0f
        // A bezel (see GlassOptics.bendMode): its bevel's width and the pull at the very edge, in dp.
        val bd = o?.bendDepth
        val bevelWidth = if (o?.bendMode != LgBendMode.Bezel) 0f else if (bd == null) min(0.3f * min(w, h), 36f) else (lgClamp(bd) * min(w, h)) / 2f
        val bezelBend = (o?.refraction ?: 2f) * 0.5f * bevelWidth
        val outward = if (bevelWidth > 0f && bezelBend < 0f) ceil(-bezelBend) + 2f else 0f
        val padX = maxOf(8f, ceil(reach * (1f + most) - w / 2f + 2f), melt, swing, beside, outward)
        val above = maxOf(10f, ceil(hy * (1f + most) - h / 2f + 2f), melt, ceil(beside / 3f), outward)
        // Below the glass the canvas keeps room for its drop shadow.
        val padBottom = max(if (!cast) above else round(sh * max(0.8f, below + 0.08f) + 4f) + (if (beside > 0f) 8f else 0f), outward)
        val padTop = above
        val unit = sh / LG_DESIGN_HEIGHT
        val bevel = lgLerp(LG_DESIGN_HEIGHT * 0.42f, 62f, pc)
        val pill = cornerDp < 0f
        // Square corners swell with the glass.
        val radius = if (pill) 999f else cornerDp * (hy / (h / 2f))
        // The engine scales the shadow with the light too; divide it back out, so they tune apart.
        val strength = max(lgClamp(o?.light ?: 1f, 0f, 3f), 1e-4f)

        m.left = -padX; m.top = -padTop; m.width = w + 2f * padX; m.height = h + padTop + padBottom
        m.unit = unit
        m.cx = padX + w / 2f; m.cy = padTop + h / 2f
        m.hx = ((w / 2f - dpull / 2f) * k + grow * growX.x) * px
        m.hy = hy * py
        m.radius = radius
        if (hasCorners && !pill) { m.hasCorners = true; for (i in 0 until 4) m.corners[i] = cornerDps[i] * (hy / (h / 2f)) }
        m.bodyX = (-dpull / 2f) * k * px
        if (dr != null) dr.fillLens(m, this, t, k, grow, hy, dropX, dpull, px, py, sh)
        // Shading bands deeper than a square corner would meet in diagonal seams: the bevel stays within the corner, and
        // the bend keeps the depth it has on a pill.
        m.bevel = (if (pill) bevel else min(bevel, (radius / unit) * 1.2f)) * max(0.05f, o?.bevel ?: 1f)
        m.band = if (pill || dr != null) 0f else bevel * 0.35f * max(0.05f, o?.bendDepth ?: 1f)
        m.shadow = (0.12f * lgLerp(0.55f, 1f, pc) * max(0f, o?.shadow ?: 1f)) / strength
        m.shadowSoftness = 34f * lgLerp(0.6f, 1f, pc) * max(0.05f, o?.shadowSoftness ?: 1f)
        m.shadowOffset = 22f * lgLerp(0.5f, 1f, pc) * max(0f, o?.shadowOffset ?: 1f)
        m.shadowFlush = o?.shadowFlush == true
        m.strength = strength
        if (o != null) {
            m.tRim = o.rim ?: 1f; m.tRimWidth = o.rimWidth ?: 1f; m.tFresnel = o.fresnel ?: 1f; m.tInner = o.inner ?: 1f
            m.tReflection = o.reflection ?: 1f; m.tCaustic = o.caustic ?: 1f; m.tMirror = o.mirror ?: 1f
            m.tBendCurve = o.bendCurve ?: 1.6f; m.tBendDepth = o.bendDepth ?: 1f; m.tSaturation = o.saturation ?: 1f; m.tFrostEdge = o.frostEdge ?: 1f
        }
        m.edgeClear = 0.2f
        m.cursorLight = o?.cursorLight ?: true
        rgb(surface, m.surface)
        if (clear) {
            val lum = luminanceOf(surface)
            // Yours first; on a dark page, the dark glass's own colour before plain black.
            val custom: Color? = o?.tintColor ?: (if (lum > 0.5f) null else o?.dark?.tintColor)
            val tc = custom ?: if (lum > 0.5f) Color.White else Color.Black
            // Light or dark glass: lets the host pick a readable text colour.
            darkGlass = luminanceOf(tc) <= 0.5f
            rgb(tc, m.color)
            // An optional line just inside the rim.
            val bColor = if (darkGlass) o?.dark?.borderColor ?: o?.borderColor else o?.borderColor
            val bAlpha = if (darkGlass) o?.dark?.borderAlpha ?: o?.borderAlpha else o?.borderAlpha
            if (bColor != null && (bAlpha ?: 0f) > 0f) {
                m.hasBorder = true; rgb(bColor, m.border); m.borderAlpha = lgClamp((bAlpha ?: 0f) * bColor.alpha)
            } else { m.hasBorder = false; m.borderAlpha = 1f }
            m.borderWidth = o?.borderWidth ?: 1f
            val oColor = if (darkGlass) o?.dark?.outlineColor ?: o?.outlineColor else o?.outlineColor
            val oAlpha = if (darkGlass) o?.dark?.outlineAlpha ?: o?.outlineAlpha else o?.outlineAlpha
            if ((oAlpha ?: 0f) > 0f) {
                val oc = oColor ?: Color.Black
                m.outlineOn = true; rgb(oc, m.outline); m.outlineAlpha = lgClamp((oAlpha ?: 0f) * oc.alpha); m.outlineWidth = max(0f, o?.outlineWidth ?: 1f)
            }
        } else {
            rgb(fill, m.color)
            val fb = fillBorder
            if (fb != null) { m.hasBorder = true; rgb(fb, m.border); m.borderWidth = fillBorderWidth }
        }
        if (clear) {
            m.refractionOn = true
            m.refract = lgLerp(44f, 37f, pc) * max(0f, o?.refraction ?: 1f)
            m.magnify = max(0f, o?.magnify ?: 0f)
            m.dispersion = max(0f, o?.dispersion ?: 0.12f)
            m.blurCenter = max(0f, o?.clearBlur ?: 0.35f)
            m.blurEdge = max(0f, o?.clearBlurEdge ?: 2.2f)
            m.frost = lgClamp(if (darkGlass) (o?.dark?.tint ?: tint) else tint)
            m.blur = blur
            m.blurMix = o?.frostMix ?: 1f
            if (o?.bendMode == LgBendMode.Radial) m.radial = 0.065f * max(0f, o?.refraction ?: 1f)
            if (bevelWidth > 0f) {
                m.bezelDepth = bevelWidth; m.bezelBend = bezelBend; m.bezelZoom = o?.zoom ?: 1f
                m.bezelSplit = 0.2f * max(0f, o?.dispersion ?: 0.6f); m.bezelShine = o?.rimShine ?: 0f
            }
            // What the rim of clear glass mirrors: the page around it. Tinted glass mirrors nothing.
            m.reflectionOn = true; m.reflectionHeight = sh
        }
        finishLens(m, sh)
        return true
    }

    /** The end of every lens: the flash of a press (GLOW), the light of a press (LIGHT) and the cursor light (engine.ts aimOf). */
    fun finishLens(m: LgLens, sh: Float): Boolean {
        glowInto(m)
        lightInto(m, sh)
        val dx = LgPointer.x - screenX
        val dy = LgPointer.y - screenY
        val d = hypot(dx, dy)
        val mix = if (m.cursorLight) LgPointer.mix else 0f
        m.lightMix = mix
        m.aim = if (mix > 0f && d > 0.5f) (round(kotlin.math.atan2(dy, dx) * (360f / Math.PI.toFloat())) * Math.PI.toFloat()) / 360f else (-Math.PI / 2).toFloat()
        return true
    }

    /** engine.ts `flashOf`: the flash as the lens's `glow`. */
    private fun glowInto(m: LgLens) {
        if (flashGlow.x <= 0.004f) { m.glowOn = false; return }
        val tune = flashTune(flashSmall, flashBrief)
        val far = lgClamp(flashSpread.x)
        val reach = if (flashChoice) tune.selectReach + tune.selectSpread * far else tune.reach + tune.spread * far
        m.glowOn = true; m.glowX = flashX; m.glowY = flashY; m.glowR = flashHeight * reach
        m.glowAmount = max(0f, flashGlow.x) * tune.amount; m.glowBlob = 1f
        if (flashHalo) { m.glowHaloAround = 1; m.glowHaloAmount = tune.halo } else { m.glowHaloAround = 0; m.glowHaloAmount = 0f }
    }

    /** engine.ts `shineOf`: the light of a press as the shader takes it. */
    private fun lightInto(m: LgLens, sh: Float) {
        val shine = if (LgLight.on) lgClamp(lightGlow.x) else 0f
        if (shine <= 0f) { m.lightWhite = 0f; return }
        val pageL = luminanceOf(surface)
        val side = max(m.hx, m.hy)
        val span = lgClamp(LgLight.size * 2f * side, LgLight.sizeMin, max(LgLight.sizeMin, LgLight.sizeMax))
        m.lightX = lightX; m.lightY = lightY; m.lightSpan = span
        m.lightWhite = shine * lgClamp(lgLerp(LgLight.strengthDark, LgLight.strength, lgSmooth(0.25f, 0.6f, pageL)))
    }
}
