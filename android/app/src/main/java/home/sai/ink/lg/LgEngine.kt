package home.sai.ink.lg

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Liquid Glass engine constants, springs and helpers. Kotlin port of the non-GPU parts of
 * src/components/liquid-glass/engine.ts and controls/glass/physics.ts from
 * https://github.com/bilalgursen/liquid-glass (MIT, (c) 2026 Bilal Abdullah Gursen; see
 * assets/licenses/liquid-glass-LICENSE.txt). Do not tune the numbers: they are the look.
 * Lengths are "css px" in the source; here they are dp (1 css px == 1 dp).
 */

/** Damped spring state (engine.ts `Spring`). */
class LgSpring(@JvmField var x: Float = 0f, @JvmField var v: Float = 0f)

/** engine.ts SPRINGS entry: omega = speed (rad/s), zeta = damping ratio. */
class LgSpringSpec(@JvmField val omega: Float, @JvmField val zeta: Float)

/** engine.ts `stepSpring`, verbatim. Returns true while moving. Allocation free. */
fun lgStepSpring(s: LgSpring, target: Float, omega: Float, zeta: Float, dt: Float): Boolean {
    val d = s.x - target
    if (zeta > 0.9995f) {
        val b = s.v + omega * d
        val e = exp(-omega * dt)
        s.x = target + (d + b * dt) * e
        s.v = (s.v - omega * b * dt) * e
    } else {
        val wd = omega * sqrt(1f - zeta * zeta)
        val b = (s.v + zeta * omega * d) / wd
        val e = exp(-zeta * omega * dt)
        val c = cos(wd * dt)
        val sn = sin(wd * dt)
        val x = (d * c + b * sn) * e
        s.x = target + x
        s.v = e * wd * (b * c - d * sn) - zeta * omega * x
    }
    // Thresholds scale with the target so pixel springs do not idle on an invisible tail.
    val scale = max(1f, abs(target))
    val settled = abs(s.x - target) < 5e-4f * scale && abs(s.v) < 0.005f * scale
    if (settled) { s.x = target; s.v = 0f }
    return !settled
}

fun lgStepSpring(s: LgSpring, target: Float, spec: LgSpringSpec, dt: Float) = lgStepSpring(s, target, spec.omega, spec.zeta, dt)

fun lgLerp(a: Float, b: Float, t: Float) = a + (b - a) * t
fun lgClamp(v: Float, a: Float = 0f, b: Float = 1f) = max(a, min(b, v))
fun lgSmooth(a: Float, b: Float, v: Float): Float { val t = lgClamp((v - a) / (b - a)); return t * t * (3f - 2f * t) }

/** A rubber band: a short pull follows almost one to one, a long one nears `limit` and never reaches it. */
fun lgRubberBand(offset: Float, limit: Float, resistance: Float = 0.55f): Float {
    if (!(limit > 0f)) return 0f
    return sign(offset) * limit * (1f - 1f / ((abs(offset) * resistance) / limit + 1f))
}

/** The lens is designed 120 units tall; every optic is in those units (engine.ts DESIGN_HEIGHT). */
const val LG_DESIGN_HEIGHT = 120f

/** engine.ts SPRINGS. */
object LgSprings {
    val press = LgSpringSpec(16f, 0.6f)
    val hoverX = LgSpringSpec(17f, 0.42f)
    val hoverY = LgSpringSpec(12f, 0.34f)
    val dropletOut = LgSpringSpec(5f, 0.72f)
    val dropletIn = LgSpringSpec(13f, 0.7f)
    val budBody = LgSpringSpec(9f, 0.6f)
    val budOut = LgSpringSpec(10.8f, 0.75f)
    val budIn = LgSpringSpec(31.46f, 1f)
    val slide = LgSpringSpec(14f, 0.75f)
    val drag = LgSpringSpec(40f, 0.999f)
}

/** engine.ts GLOW: the flash of a press on a button. */
class LgGlowSpec(
    val amount: Float, val stack: Float, val select: Float, val selectReach: Float, val selectSpread: Float, val selectLeave: Float,
    val reach: Float, val spread: Float, val hold: Float, val riseSpeed: Float, val fadeSpeed: Float, val spreadSpeed: Float,
    val cover: Float, val coverUntil: Float, val coverFadeSpeed: Float, val halo: Float,
) {
    fun copy(stack: Float = this.stack, reach: Float = this.reach, spread: Float = this.spread, hold: Float = this.hold, riseSpeed: Float = this.riseSpeed, coverUntil: Float = this.coverUntil) =
        LgGlowSpec(amount, stack, select, selectReach, selectSpread, selectLeave, reach, spread, hold, riseSpeed, fadeSpeed, spreadSpeed, cover, coverUntil, coverFadeSpeed, halo)
}

object LgGlow {
    val GLOW = LgGlowSpec(3.55f, 3f, 0.45f, 1.6f, 1.2f, 0.5f, 1.65f, 3f, 0.2f, 60f, 5.5f, 5f, 0.9f, 0.1f, 10f, 0.35f)
    val SMALL = GLOW.copy(reach = 0.7f, spread = 0.7f, riseSpeed = 24f, coverUntil = 0.5f)
    /** engine.ts GLOW_BRIEF: replaces hold/riseSpeed/fadeSpeed/spreadSpeed for one brief light. */
    const val BRIEF_HOLD = 0.05f
    const val BRIEF_RISE = 90f
    const val BRIEF_FADE = 11f
    const val BRIEF_SPREAD = 10f
    val MORPH = GLOW.copy(stack = 3.5f, hold = 0.5f)
    val MORPH_SMALL = SMALL.copy(stack = MORPH.stack, hold = MORPH.hold)
}

/** engine.ts MIRROR: what the rim mirrors of the page around the glass. */
object LgMirror {
    const val line = 1f
    const val band = 0.7f
    const val depth = 0.58f
    const val fall = 1f
    const val soft = 1f
    const val gain = 1.8f
    const val dim = 0.65f
    const val under = 0.08f
    const val underFull = 0.24f
    const val reach = 0.55f
    const val reachMin = 24f
    const val reachMax = 96f
    const val near = 0.25f
    const val mid = 0.35f
    const val far = 0.4f
    const val bounce = 0.6f
    const val tint = 1f
}

/** engine.ts LIGHT: the light every glass takes under a press. */
object LgLight {
    var on = true
    const val strength = 0.3f
    const val strengthDark = 0.16f
    const val press = 1f
    const val size = 0.9f
    const val sizeMin = 36f
    const val sizeMax = 180f
    const val rise = 0.24f
    const val riseBounce = 0.2f
    const val fade = 0.42f
}

/** engine.ts PULL: glass a held pointer drags after itself. */
object LgPull {
    var on = true
    const val smallUntil = 72f
    const val smallReach = 4f
    const val smallReachPerPx = 0.15f
    const val reach = 3f
    const val reachPerPx = 0.04f
    const val reachMax = 10f
    const val resistance = 0.55f
    const val follow = 0.18f
    const val followPerPx = 5e-4f
    const val release = 0.5f
    const val releaseBounce = 0.42f
    const val stretch = 0.5f
    const val stretchPerSpeed = 7e-5f
    const val stretchPerDrift = 5e-5f
    const val smallStretchMax = 0.2f
    const val stretchMax = 0.12f
    const val driftIn = 12f
    const val driftOut = 10f
}

/** engine.ts COHESION: two buttons that come near each other melt into one body. */
object LgCohesion {
    var on = true
    const val reach = 1.2f
    const val reachMin = 2f
    const val reachMax = 6f
    const val light = 0.07f
    const val lightFade = 1f
    /** engine.ts cohesionSoftness. */
    fun softness(height: Float): Float {
        if (!on) return 0f
        return min(max(reach * height, reachMin), max(reachMin, reachMax))
    }
}

/** engine.ts BUD: a row of droplets let out of a body's end (phase 2: GlassActionButton, GlassSearch). */
object LgBud {
    const val wait = 0.117f
    const val lead = 0.05f
    const val stagger = 0.02f
    const val from = 0.5f
    const val seed = 0.35f
    const val grown = 0.55f
    const val grownStep = 0.05f
    const val overshoot = 0.06f
    const val softness = 0.26f
}

/** engine.ts GOOEY (popup) numbers that phase 2 needs are ported there; QUICK tempo values are kept here. */
object LgQuick {
    const val stretchOpen = 2.12f
    const val stretchClose = 1.12f
    const val morphOpen = 3.4f
    const val morphClose = 2.08f
    const val menuOpen = 0.4f
    const val menuClose = 0.27f
}

/** glass-layer.tsx constants. */
object LgLayerConst {
    const val PRESS_SCALE = 1.08f
    const val HOVER_SCALE = 1.04f
    const val HOVER_GROW = 0.08f
    const val MAX_GROW_PX = 6f
    const val DROPLET_GAP = 0.25f
    const val PULSE = 0.16f
    const val NOD_AT = 0.15f
    const val PULSE_KICK_X = 24f
    const val PULSE_KICK_Y = 20f
    const val BEND_AMOUNT = 0.5f
    const val BEND_IN = 30f
    const val BEND_OUT = 5f
    const val BEND_EVEN = 4f
    const val BEND_BACK = 12f
}

/** controls/glass/physics.ts: the Switch/Checkbox/RangeSlider press physics (phase 2 uses it; the engine is ported now). */
object LgControlPhysics {
    val PRESS = LgSpringSpec(16f, 0.6f)
    val HOVER_X = LgSpringSpec(17f, 0.42f)
    val HOVER_Y = LgSpringSpec(12f, 0.34f)

    class Optics(
        val refraction: Float, val restRefraction: Float, val bevelWidth: Float, val cornerRadius: Float, val magnification: Float, val dispersion: Float,
        val blurCenter: Float, val blurEdge: Float, val frostBlur: Float, val rimIntensity: Float, val topReflection: Float, val innerShading: Float,
        val causticStrength: Float, val shadowOpacity: Float, val shadowSoftness: Float, val shadowOffset: Float,
    )

    /** physics.ts `sliderOptics`. */
    val sliderOptics = Optics(37f, 6f, 62f, 126f, 0f, 0.12f, 0.35f, 2.2f, 4f, 0.55f, 0.3f, 0.1f, 0.08f, 0.12f, 34f, 22f)

    /** physics.ts `LensState` (design units). Mutable so a control reuses one. */
    class LensState {
        @JvmField var x = 0f; @JvmField var y = 0f; @JvmField var hx = 0f; @JvmField var hy = 0f
        @JvmField var radius = 0f; @JvmField var bevel = 0f; @JvmField var refract = 0f; @JvmField var mag = 0f
        @JvmField var disp = 0f; @JvmField var blurCenter = 0f; @JvmField var blurEdge = 0f; @JvmField var frost = 0f
        @JvmField var rim = 0f; @JvmField var caustic = 0f; @JvmField var inner = 0f; @JvmField var topRefl = 0f
        @JvmField var shadowOpacity = 0f; @JvmField var shadowSoftness = 0f; @JvmField var shadowOffset = 0f
        @JvmField var stretchX = 1f; @JvmField var stretchY = 1f; @JvmField var shiftX = 0f
        @JvmField var frostCenter: Int? = null; @JvmField var frostEdge: Int? = null; @JvmField var visible = true
    }

    /** physics.ts `pressedLens`: morph between a small resting pill and the big pressed lens. Fills [out]. */
    fun pressedLens(press: Float, restW: Float, restH: Float, lensW: Float, lensH: Float, frostAtRest: Float, out: LensState, o: Optics = sliderOptics) {
        val p = max(-0.12f, min(1.15f, press))
        val pc = lgClamp(press)
        val hx = lgLerp(restW / 2f, lensW / 2f, p)
        val hy = lgLerp(restH / 2f, lensH / 2f, p)
        val frost = frostAtRest * (1f - pc)
        val clear = 1f - frost
        out.hx = hx; out.hy = hy
        out.radius = min(lgLerp(restH / 2f, o.cornerRadius, pc), min(hx, hy) - 1f)
        out.bevel = max(lgLerp(restH * 0.42f, o.bevelWidth, pc), 2f)
        out.refract = lgLerp(o.restRefraction, o.refraction, pc) * lgLerp(0.06f, 1f, clear)
        out.mag = o.magnification * pc
        out.disp = o.dispersion * clear
        out.blurCenter = lgLerp(o.blurCenter, o.frostBlur, frost)
        out.blurEdge = lgLerp(o.blurEdge, o.frostBlur, frost)
        out.frost = frost
        out.rim = o.rimIntensity * lgLerp(0.04f, 1f, clear)
        out.caustic = o.causticStrength * clear
        out.inner = o.innerShading * clear
        out.topRefl = o.topReflection * clear
        out.shadowOpacity = o.shadowOpacity * lgLerp(0.55f, 1f, pc) * clear
        out.shadowSoftness = o.shadowSoftness * lgLerp(0.6f, 1f, pc)
        out.shadowOffset = o.shadowOffset * lgLerp(0.5f, 1f, pc)
    }

    /** draw.ts `scaleOptics`: scales the slider's spatial optics (designed for a 120-unit lens) to another lens height. */
    fun scaleOptics(o: Optics, k: Float) = Optics(
        o.refraction * k, o.restRefraction * k, o.bevelWidth * k, o.cornerRadius, o.magnification, o.dispersion, o.blurCenter, o.blurEdge, o.frostBlur,
        o.rimIntensity, o.topReflection, o.innerShading, o.causticStrength, o.shadowOpacity, o.shadowSoftness * k, o.shadowOffset * k,
    )
}

/** controls/glass/tokens.ts (colours as 0xAARRGGBB ints; the surface of a themed control). */
object LgTokens {
    class Tokens(val surface: Int, val track: Int, val accent: Int, val accentDeep: Int, val frostCenter: Int, val frostEdge: Int, val text: Int, val textMuted: Int, val well: Int)
    val light = Tokens(0xFFDEDFE2.toInt(), 0xFFC6C5C9.toInt(), 0xFF3291FF.toInt(), 0xFF02458F.toInt(), 0xFFF9FAFC.toInt(), 0xFFE2E4E9.toInt(), 0xFF1D1D1F.toInt(), 0xFF6E6E75.toInt(), 0x0E000000)
    val dark = Tokens(0xFF17181C.toInt(), 0xFF34353B.toInt(), 0xFF3291FF.toInt(), 0xFF02458F.toInt(), 0xFF2A2C31.toInt(), 0xFF1C1D21.toInt(), 0xFFF5F5F7.toInt(), 0xFF8D8D95.toInt(), 0x0FFFFFFF)
    /** tokens.ts hexToRgb -> 0..1 floats. */
    fun rgb(argb: Int, out: FloatArray, at: Int = 0) {
        out[at] = ((argb shr 16) and 255) / 255f; out[at + 1] = ((argb shr 8) and 255) / 255f; out[at + 2] = (argb and 255) / 255f
    }
}
