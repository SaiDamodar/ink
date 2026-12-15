package home.sai.ink.lg

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/*
 * glass-wave-model.ts + glass-wave-renderer.ts: the wave that Sweep turns a page behind (the lens, the progressive blur, the
 * colour on the front and on the edges, the particles).
 *
 * Not ours: taken whole from Distortion Waves 0.1.0 by Jakub Antalik (libraries.dev/waves), github.com/Jakubantalik/Libraries.dev,
 * packages/distortion-waves, MIT License, Copyright (c) 2026 Jakub Antalik (the notice is kept at assets/licenses/ with the kit's).
 * The model is ported line for line (everything on screen is a pure function of one progress number); the renderer's MAIN_FRAG is
 * translated to AGSL (the kit's glass-wave-renderer.ts) with the changes listed in docs/LIQUID_GLASS_PORT_2C.md.
 * Lengths are in "points": the wave was tuned on a 393 x 852 phone and a point is as many dp as the screen is larger.
 */

enum class LgWaveType { Vertical, Horizontal, Center }

class LgWavePalette(val colors: List<FloatArray>, val ahead: FloatArray, val behind: FloatArray)

private fun rgb(r: Int, g: Int, b: Int) = floatArrayOf(r.toFloat(), g.toFloat(), b.toFloat())
private fun mixRgb(a: FloatArray, b: FloatArray, t: Float) = floatArrayOf(a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t)

object LgWavePalettes {
    val colorful = LgWavePalette(
        listOf(rgb(255, 201, 21), rgb(126, 196, 255), rgb(180, 40, 230), rgb(235, 100, 160), rgb(255, 176, 122), rgb(154, 160, 255), rgb(127, 217, 238)),
        rgb(255, 122, 182), rgb(90, 190, 255),
    )
    val green = LgWavePalette(
        listOf(rgb(53, 186, 0), rgb(140, 235, 90), rgb(0, 196, 110), rgb(190, 250, 130), rgb(40, 160, 60), rgb(110, 225, 160), rgb(90, 210, 40)),
        rgb(196, 255, 120), rgb(0, 150, 70),
    )
    val ocean = LgWavePalette(
        listOf(rgb(40, 120, 255), rgb(90, 200, 255), rgb(20, 80, 200), rgb(120, 230, 240), rgb(60, 150, 255), rgb(150, 180, 255), rgb(0, 180, 220)),
        rgb(150, 230, 255), rgb(30, 70, 220),
    )
    val sunset = LgWavePalette(
        listOf(rgb(255, 140, 60), rgb(255, 90, 120), rgb(255, 200, 80), rgb(240, 70, 90), rgb(255, 170, 120), rgb(220, 90, 200), rgb(255, 120, 80)),
        rgb(255, 220, 120), rgb(200, 60, 160),
    )
    val mono = LgWavePalette(
        listOf(rgb(240, 240, 245), rgb(200, 205, 215), rgb(255, 255, 255), rgb(170, 175, 190), rgb(225, 228, 235), rgb(190, 195, 205), rgb(245, 245, 250)),
        rgb(255, 255, 255), rgb(160, 165, 180),
    )

    /** One colour, lighter ahead of the front and deeper behind it (DistortionWavePalette.single). */
    fun single(c: FloatArray) = LgWavePalette(
        listOf(c, mixRgb(c, rgb(255, 255, 255), 0.25f), c, mixRgb(c, rgb(0, 0, 0), 0.15f)),
        mixRgb(c, rgb(255, 255, 255), 0.45f), mixRgb(c, rgb(0, 0, 0), 0.3f),
    )
}

/** glass-wave-model.ts `WaveStyle`. */
class LgWaveStyle(var type: LgWaveType) {
    var anticipation = 0.5f; var travel = 2.28f; var launchGap = 0f; var linger = -0.35f; var rimFade = 3.03f; var returnSpeed = 1.45f
    var easeX1: Float? = null; var easeY1: Float? = null; var easeX2: Float? = null; var easeY2: Float? = null
    var pull = 24f; var inhale = 56f; var gatherGlow = 0.33f; var gatherDots = 1f
    var amplitude = 34f; var lensWidth = 150f; var aberration = 0.78f; var swell = 22f
    var blur = 18f; var blurAhead = 90f; var blurBehind = 240f
    var lead = 130f; var tail = 300f; var strength = 0.92f
    var rimWidth = 14f; var rimUnevenness = 1f; var rimStrength = 0.82f; var rimSoftness = 343f; var cornerRadius = 62f; var rimPulse = 0.6f
    var hairlineWidth = 1.5f; var hairlineOpacity = 0.9f; var hairlineWhite = 0.95f; var hairlineLinger = 0.47f; var hairlineFade = 3f
    var orientation = 0.5f
    var particleCount = 64f; var particleSize = 1.8f; var particleReach = 150f; var particleFlight = 30f; var particleGap = 24f; var particleLife = 2.19f; var particleSpread = 1f
    var palette: LgWavePalette = LgWavePalettes.colorful

    /** Sets one of the numbers by its name (`SweepWave` = a partial of these). Unknown names are ignored. */
    fun put(name: String, v: Float) {
        when (name) {
            "anticipation" -> anticipation = v; "travel" -> travel = v; "launchGap" -> launchGap = v; "linger" -> linger = v
            "rimFade" -> rimFade = v; "returnSpeed" -> returnSpeed = v; "easeX1" -> easeX1 = v; "easeY1" -> easeY1 = v; "easeX2" -> easeX2 = v; "easeY2" -> easeY2 = v
            "pull" -> pull = v; "inhale" -> inhale = v; "gatherGlow" -> gatherGlow = v; "gatherDots" -> gatherDots = v
            "amplitude" -> amplitude = v; "lensWidth" -> lensWidth = v; "aberration" -> aberration = v; "swell" -> swell = v
            "blur" -> blur = v; "blurAhead" -> blurAhead = v; "blurBehind" -> blurBehind = v
            "lead" -> lead = v; "tail" -> tail = v; "strength" -> strength = v
            "rimWidth" -> rimWidth = v; "rimUnevenness" -> rimUnevenness = v; "rimStrength" -> rimStrength = v; "rimSoftness" -> rimSoftness = v
            "cornerRadius" -> cornerRadius = v; "rimPulse" -> rimPulse = v
            "hairlineWidth" -> hairlineWidth = v; "hairlineOpacity" -> hairlineOpacity = v; "hairlineWhite" -> hairlineWhite = v
            "hairlineLinger" -> hairlineLinger = v; "hairlineFade" -> hairlineFade = v; "orientation" -> orientation = v
            "particleCount" -> particleCount = v; "particleSize" -> particleSize = v; "particleReach" -> particleReach = v; "particleFlight" -> particleFlight = v
            "particleGap" -> particleGap = v; "particleLife" -> particleLife = v; "particleSpread" -> particleSpread = v
        }
    }

    companion object {
        /** glass-wave-model.ts `defaultStyle`. */
        fun of(type: LgWaveType): LgWaveStyle {
            val s = LgWaveStyle(type)
            if (type != LgWaveType.Center) return s
            s.anticipation = 0.25f; s.travel = 3.43f; s.rimFade = 2.51f; s.hairlineLinger = 0.96f; s.strength = 0.6f; s.rimStrength = 0.6f
            s.aberration = 0f; s.gatherGlow = 0f; s.gatherDots = 0f; s.particleCount = 89f; s.particleLife = 3.93f; s.particleSpread = 0.64f
            s.palette = LgWavePalettes.green; s.cornerRadius = 48f; s.pull = 14.4f; s.inhale = 33.6f; s.amplitude = 20.4f; s.lensWidth = 90f; s.swell = 13.2f
            s.blur = 10.8f; s.blurAhead = 54f; s.blurBehind = 144f; s.lead = 78f; s.tail = 180f; s.rimSoftness = 205.8f
            s.particleReach = 90f; s.particleFlight = 18f; s.particleGap = 11f
            return s
        }
    }
}

/** The wave's total length in seconds: until the front has cleared and the last dot has faded. */
fun lgWaveDuration(s: LgWaveStyle) = s.anticipation + max(max(s.travel * 0.6f, s.linger + s.rimFade), max(s.linger + s.hairlineLinger + s.hairlineFade, s.particleLife))

fun lgBezierEase(x1: Float, y1: Float, x2: Float, y2: Float): (Float) -> Float {
    fun b(s: Float, a: Float, c: Float): Float { val r = 1f - s; return 3f * r * r * s * a + 3f * r * s * s * c + s * s * s }
    return { x ->
        if (x <= 0f) 0f else if (x >= 1f) 1f else {
            var lo = 0f; var hi = 1f
            for (i in 0 until 24) { val s = (lo + hi) / 2f; if (b(s, x1, x2) < x) lo = s else hi = s }
            b((lo + hi) / 2f, y1, y2)
        }
    }
}

private val EASING = lgBezierEase(0.22f, 1f, 0.36f, 1f)
private var curve = floatArrayOf(0.22f, 1f, 0.36f, 1f)
private var curveFn = EASING
private fun frontEasing(s: LgWaveStyle): (Float) -> Float {
    val a = s.easeX1 ?: 0.22f; val b = s.easeY1 ?: 1f; val c = s.easeX2 ?: 0.36f; val d = s.easeY2 ?: 1f
    if (a == 0.22f && b == 1f && c == 0.36f && d == 1f) return EASING
    if (a != curve[0] || b != curve[1] || c != curve[2] || d != curve[3]) {
        curve = floatArrayOf(a, b, c, d)
        curveFn = lgBezierEase(min(max(a, 0f), 1f), b, min(max(c, 0f), 1f), d)
    }
    return curveFn
}
private val RIM_EASING = lgBezierEase(0.42f, 0f, 0.58f, 1f)

class LgRectF(@JvmField var x: Float, @JvmField var y: Float, @JvmField var w: Float, @JvmField var h: Float)

/** glass-wave-model.ts `Front`. */
class LgWaveFront {
    @JvmField var ox = 0f; @JvmField var oy = 0f; @JvmField var tilt = 0f; @JvmField var spine = 0f; @JvmField var radius = 0f; @JvmField var moved = 0f
    @JvmField var squash = 1f; @JvmField var time = 0f; @JvmField var energy = 0f; @JvmField var swell = 0f; @JvmField var width = 0f; @JvmField var height = 0f
    @JvmField var gravity = 0f; @JvmField var glow = 0f; @JvmField var clearRadius = 0f; @JvmField var hairClearRadius = 0f; @JvmField var rim = 0f; @JvmField var sparkle = 0f
    @JvmField var flying = 0f; @JvmField var launched = false; @JvmField var hasCleared = false; @JvmField var ring = false; @JvmField var sideways = false; @JvmField var hold = 0f
}

const val LG_COVER_ZONE = 60f
private const val ARC_SQUASH = 1.4f
private const val RELEASE = 0.22f
private const val GATHERED_GLOW = 0.5f
private const val OVERSHOOT = 100f
private const val MAX_TILT = 0.45f
private const val SETTLE_START = 0.2f
private const val SETTLE_END = 0.55f

/** glass-wave-model.ts `waveFront`: where the front, its colour and its edges are at [progress] (0-1). */
fun lgWaveFront(progress: Float, source: LgRectF, width: Float, height: Float, style: LgWaveStyle, focus: Offset?, out: LgWaveFront) {
    val dur = lgWaveDuration(style)
    val t = min(max(progress, 0f), 1f) * dur
    val sinceLaunch = t - style.anticipation
    val gathered = lgSmooth(0f, max(style.anticipation, 0.001f), t)
    val x = min(max(sinceLaunch / style.travel, 0f), 1f)
    val moved = frontEasing(style)(x)

    val ring = style.type == LgWaveType.Center
    val sideways = style.type == LgWaveType.Horizontal
    val fullSquash = if (ring) 1f else ARC_SQUASH
    val midX = source.x + source.w / 2f
    val midY = source.y + source.h / 2f
    val startRadius = min(source.w, source.h) / 2f
    val length = if (sideways) source.h else source.w
    val startSpine = if (ring) 0f else max(0f, length / 2f - startRadius)
    val turned = if (sideways) (PI / 2).toFloat() else 0f
    val ax = cos(turned); val ay = sin(turned)

    var lean = 0f
    if (!ring && focus != null) {
        val off = if (sideways) focus.y - midY else focus.x - midX
        lean = min(max(off / max(length / 2f, 1f), -1f), 1f)
    }
    val fullShift = ((lean * length) / 2f) * style.orientation
    val fullLean = lean * style.orientation * MAX_TILT
    val fullTilt = turned + fullLean
    val opening = lgSmooth(0f, 0.45f, moved)

    val cs = cos(fullTilt); val sn = sin(fullTilt)
    var reach = 0f
    for (i in 0 until 4) {
        val dx = (if (i and 1 != 0) width else 0f) - midX - fullShift * ax
        val dy = (if (i and 2 != 0) height else 0f) - midY - fullShift * ay
        reach = max(reach, hypot((cs * dx + sn * dy) * fullSquash, -sn * dx + cs * dy))
    }
    val crossed = reach + (style.swell + LG_COVER_ZONE) * fullSquash
    val settling = 1f - lgSmooth(SETTLE_START, SETTLE_END, x)
    val launchRadius = startRadius + max(style.launchGap, 0f)
    val radius = if (sinceLaunch < 0f) launchRadius + style.inhale * (1f - gathered) else launchRadius + (crossed + OVERSHOOT - launchRadius) * moved
    val gatheredGlow = min(GATHERED_GLOW * max(style.gatherGlow, 0f), 1f)
    val clearStart = startRadius - style.rimSoftness
    val clearEnd = reach + (style.rimSoftness + style.swell) * fullSquash
    val f = out
    val facing = lgSmooth(0f, 0.1f, moved)
    f.ox = midX + fullShift * facing * ax
    f.oy = midY + fullShift * facing * ay
    f.tilt = turned + fullLean * facing
    f.spine = startSpine * (1f - opening)
    f.radius = radius
    f.moved = moved
    f.squash = 1f + (fullSquash - 1f) * lgSmooth(0f, 0.5f, moved)
    f.time = t
    f.energy = lgSmooth(0f, 0.05f, x) * settling
    f.swell = style.swell * lgSmooth(0f, 0.3f, moved)
    f.width = width; f.height = height
    f.gravity = style.pull * gathered * (1f - lgSmooth(0f, RELEASE, sinceLaunch))
    f.glow = if (sinceLaunch < 0f) gatheredGlow * gathered else (gatheredGlow + (1f - gatheredGlow) * lgSmooth(0f, 0.07f, x)) * settling
    f.clearRadius = clearStart + (clearEnd - clearStart) * RIM_EASING((sinceLaunch - style.linger) / max(style.rimFade, 0.01f))
    f.hairClearRadius = clearStart + (clearEnd - clearStart) * RIM_EASING((sinceLaunch - style.linger - style.hairlineLinger) / max(style.hairlineFade, 0.01f))
    f.rim = style.rimStrength * lgSmooth(0f, 0.1f, x) * (1f - lgSmooth(0.9f, 1f, t / dur))
    f.sparkle = lgSmooth(0f, max(style.anticipation, 0.001f) * 0.35f, t)
    f.flying = max(sinceLaunch, 0f)
    f.launched = sinceLaunch > 0f
    f.hasCleared = radius > crossed
    f.ring = ring; f.sideways = sideways
    f.hold = if (ring) startRadius else 0f
}

const val LG_LUMPS = 7
private val LUMP_BUFFER = FloatArray(LG_LUMPS * 3)
private fun lumpHash(i: Int, a: Float, b: Float): Float {
    val v = (sin((i * a + b).toDouble()) * 43758.5453).toFloat()
    return v - floor(v)
}

/** glass-wave-model.ts `rimLumps`: the rim's uneven thickness, flattened, worked out once a frame (a shared buffer). */
fun lgRimLumps(time: Float, width: Float, height: Float, cornerRadius: Float, pulse: Float): FloatArray {
    val ex = max(width / 2f - cornerRadius, 0f)
    val ey = max(height / 2f - cornerRadius, 0f)
    val perimeter = 4f * (ex + ey + 0.5f * PI.toFloat() * cornerRadius)
    val out = LUMP_BUFFER
    for (i in 0 until LG_LUMPS) {
        val a = lumpHash(i, 12.9898f, 1.3f); val b = lumpHash(i, 78.233f, 4.1f); val c = lumpHash(i, 39.425f, 2.7f)
        val centre = (perimeter * (i + 0.35f * a)) / LG_LUMPS + time * (-22f + 44f * b) * (1f + 2f * pulse)
        val length = (perimeter / LG_LUMPS) * (0.2f + 0.25f * c)
        val breath = (0.25f + 0.3f * pulse) * sin(time * (1.1f + 1.2f * a) * (1f + pulse) + i * 2.4f)
        out[i * 3] = centre; out[i * 3 + 1] = length; out[i * 3 + 2] = (0.2f + 2.6f * b) * (1f + breath)
    }
    return out
}

private const val FAN = 0.22f
private const val BOW = 0.3f
private fun pHash(i: Int, n: Int, salt: Int): Float {
    val v = (sin((i * 12.9898 + n * 78.233 + salt * 37.719)) * 43758.5453)
    return (v - floor(v)).toFloat()
}

class LgWaveParticle(
    val index: Int, val column: Float, val heading: Float, val pace: Float, val drift: Float, val sway: Float, val swayRate: Float, val twinkleRate: Float,
    val phase: Float, val life: Float, val size: Float, val brightness: Float, val hop: Float, val hopOffset: Float,
)

class LgSpot { @JvmField var x = 0f; @JvmField var y = 0f; @JvmField var a = 0f }

fun lgMakeParticles(style: LgWaveStyle): List<LgWaveParticle> {
    val out = ArrayList<LgWaveParticle>()
    for (k in 0 until Math.round(style.particleCount)) {
        val i = k + 1
        fun scatter(step: Double): Float { val v = (i * step) % 1.0; return v.toFloat() }
        val small = scatter(0.5497004779)
        out += LgWaveParticle(
            i, (scatter(0.7548776662) * 2f - 1f) * 0.92f, scatter(0.7548776662) * 2f * PI.toFloat(), 0.35f + 0.72f * kotlin.math.sqrt(scatter(0.8191725134)),
            15f + 50f * scatter(0.6710436067), 3f + 11f * scatter(0.4142135624), 2.5f + 3.5f * scatter(0.7320508076), 8f + 12f * scatter(0.2360679775),
            scatter(0.6180339887) * 2f * PI.toFloat(), style.particleLife * (0.4f + 0.6f * scatter(0.6457513111)), style.particleSize * (0.55f + 0.45f * small * small),
            0.3f + 0.7f * scatter(0.6055512755), 0.16f + 0.14f * scatter(0.1231056256), scatter(0.472135955),
        )
    }
    return out
}

/** glass-wave-model.ts `particleAt`: where a particle is, and how bright. Fills [out]. */
fun lgParticleAt(p: LgWaveParticle, front: LgWaveFront, source: LgRectF, style: LgWaveStyle, out: LgSpot) {
    val twinkle = 0.5f + 0.5f * sin(front.time * p.twinkleRate + p.phase)
    val glint = p.brightness * (0.7f + 0.3f * twinkle)
    val spread = min(max(style.particleSpread, 0f), 1f)
    val midX = source.x + source.w / 2f
    val midY = source.y + source.h / 2f
    if (!front.launched) {
        val hops = front.time / p.hop + p.hopOffset
        val count = floor(hops).toInt()
        val along = hops - count
        val hopping = lgSmooth(0f, 0.25f, along) * (1f - lgSmooth(0.55f, 1f, along))
        val ending = 1f - lgSmooth(style.anticipation * 0.75f, style.anticipation, front.time)
        val a = front.sparkle * hopping * ending * glint * style.gatherDots
        if (front.ring) {
            val angle = pHash(p.index, count, 1) * 2f * PI.toFloat()
            val nearest = min(source.w, source.h) / 2f + style.particleGap + style.particleFlight
            val away = nearest + max(style.particleReach - nearest, 0f) * pHash(p.index, count, 2)
            val d = away - style.particleFlight * along * along
            out.x = midX + cos(angle) * d; out.y = midY + sin(angle) * d; out.a = a
            return
        }
        val half = (if (front.sideways) source.h else source.w) / 2f
        val face = (if (front.sideways) source.w else source.h) / 2f
        val x = (pHash(p.index, count, 1) * 2f - 1f) * (half + 24f)
        val nearest = style.particleGap + style.particleFlight
        val away = nearest + max(style.particleReach - nearest, 0f) * pHash(p.index, count, 2)
        val corner = min(source.w, source.h) / 2f
        val far = face + away
        val landing = min(max(x, -half + corner), half - corner)
        val startX = if (front.sideways) midX + far else midX + x
        val startY = if (front.sideways) midY + x else midY - far
        val dx = (if (front.sideways) midX + face else midX + landing) - startX
        val dy = (if (front.sideways) midY + landing else midY - face) - startY
        val len = max(hypot(dx, dy), 1f)
        val travelled = style.particleFlight * along * along
        out.x = startX + (dx / len) * travelled; out.y = startY + (dy / len) * travelled; out.a = a
        return
    }
    val burning = 1f - lgSmooth(p.life * 0.55f, p.life, front.flying)
    val a = burning * glint
    val swaying = p.sway * sin(p.swayRate * front.flying + p.phase) * min(front.flying / 0.25f, 1f)
    if (front.ring) {
        val edge = min(source.w, source.h) / 2f
        val d = edge + ((front.radius - edge) * p.pace + p.drift * front.flying) * spread
        val dx = cos(p.heading); val dy = sin(p.heading)
        out.x = front.ox + dx * d - dy * swaying; out.y = front.oy + dy * d + dx * swaying; out.a = a
        return
    }
    val start = min(source.w, source.h) / 2f
    val widening = 1f + FAN * front.moved * p.pace * spread
    val xx = ((p.column * (if (front.sideways) source.h else source.w)) / 2f) * widening + swaying
    val h = (start + (front.radius - start) * p.pace * spread) * (1f - BOW * p.column * p.column) + p.drift * front.flying * spread
    val cs = cos(front.tilt); val sn = sin(front.tilt)
    out.x = front.ox + cs * xx + sn * h
    out.y = front.oy + sn * xx - cs * h
    out.a = a
}

/** glass-wave-model.ts `oklab`: an 0-255 colour to Oklab. */
fun lgOklab(c: FloatArray, out: FloatArray, at: Int) {
    fun lin(v: Float): Float { val x = v / 255f; return if (x <= 0.04045f) x / 12.92f else ((x + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat() }
    val r = lin(c[0]); val g = lin(c[1]); val b = lin(c[2])
    val l = cbrt(0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b)
    val m = cbrt(0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b)
    val s = cbrt(0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b)
    out[at] = 0.2104542553f * l + 0.793617785f * m - 0.0040720468f * s
    out[at + 1] = 1.9779984951f * l - 2.428592205f * m + 0.4505937099f * s
    out[at + 2] = 0.0259040371f * l + 0.7827717662f * m - 0.808675766f * s
}

// ========================================================================================================= the renderer

/** One screen of the wave: its picture and its near and far blurred copies (bitmaps in the window's own pixels / half of them). */
class LgWaveScreen(val sharp: Bitmap, val near: Bitmap, val far: Bitmap)

class LgWaveFrameOptions(@JvmField var gain: Float = 1f, @JvmField var round: Boolean = true, @JvmField var same: Boolean = false, @JvmField var release: Float = 0f, @JvmField var floor: Float = 0f)

object LgWave {
    /** MAIN_FRAG of glass-wave-renderer.ts in AGSL. The two screens' blurred copies come in as six child shaders addressed in wave points. */
    val SRC = """
uniform shader uC0;
uniform shader uC1;
uniform shader uC2;
uniform shader uR0;
uniform shader uR1;
uniform shader uR2;
uniform float2 uSize;
uniform float2 uPx;
uniform float uF[19];
uniform float uContent;
uniform float uRevealed;
uniform float uLens;
uniform float uSame;
uniform float uRound;
uniform float uFloor;
uniform float uRelease;
uniform float uAmplitude;
uniform float uLensWidth;
uniform float uAberration;
uniform float uBlur;
uniform float uBlurAhead;
uniform float uBlurBehind;
uniform float uNear;
uniform float3 uPal[9];
uniform float uPalCount;
uniform float3 uAhead;
uniform float3 uBehind;
uniform float uLead;
uniform float uTail;
uniform float uStrength;
uniform float uRimWidth;
uniform float uRimSoftness;
uniform float uCorner;
uniform float uUneven;
uniform float uPulse;
uniform float uHairW;
uniform float uHairO;
uniform float uHairWhite;
uniform float3 uLumps[7];

const float coverZone = 60.0;
const float PI = 3.14159265;

struct Field { float d; float2 n; float2 q; float2 raw; float g; };

float heldAt(float2 p) {
  if (uF[16] <= 0.0) return 1.0;
  return smoothstep(uF[16] * 0.9, uF[16] * 1.8, length(p - float2(uF[0], uF[1])));
}

Field fieldAt(float2 p) {
  float2 raw = p - float2(uF[0], uF[1]);
  float cs = cos(uF[14]); float sn = sin(uF[14]);
  float2 q = float2(cs * raw.x + sn * raw.y, -sn * raw.x + cs * raw.y);
  float spine = uF[2]; float radius = uF[3]; float squash = uF[4]; float time = uF[5]; float swell = uF[7];
  float mx = q.x * squash;
  float2 v = float2(max(abs(mx) - spine, 0.0), q.y);
  float l = max(length(v), 1e-3);
  float2 grad = float2(v.x * sign(q.x) * squash, v.y) / l;
  float g = max(length(grad), 1e-3);
  float bend;
  if (uF[15] > 0.5) {
    float a = atan(q.y, q.x);
    bend = 0.62 * sin(2.0 * a + time * 1.1) + 0.38 * sin(3.0 * a - time * 1.5 + 1.7);
  } else {
    float s = mx * 0.0058;
    bend = 0.62 * sin(s + time * 1.1) + 0.38 * sin(s * 2.1 - time * 1.5 + 1.7);
  }
  float2 n = grad / g;
  Field o;
  o.d = (l - radius) / g + swell * bend;
  o.n = float2(cs * n.x - sn * n.y, sn * n.x + cs * n.y);
  o.q = q;
  o.raw = raw;
  o.g = g;
  return o;
}

// The progressive blur, as the stacked blurred copies: near over sharp, far over that. (One function per screen: a child
// shader cannot be a parameter.)
float3 sideC(float2 s, float tn, float tf) {
  float2 u = clamp(s, float2(0.5), uSize - 0.5);
  float3 col = uC0.eval(u).rgb;
  if (tn > 0.0) col = mix(col, uC1.eval(u).rgb, tn);
  if (tf > 0.0) col = mix(col, uC2.eval(u).rgb, tf);
  return col;
}
float3 sideR(float2 s, float tn, float tf) {
  float2 u = clamp(s, float2(0.5), uSize - 0.5);
  float3 col = uR0.eval(u).rgb;
  if (tn > 0.0) col = mix(col, uR1.eval(u).rgb, tn);
  if (tf > 0.0) col = mix(col, uR2.eval(u).rgb, tf);
  return col;
}

float3 spectrumAt(int i) {
  if (i == 0) return float3(0.571, 0.0, 0.0);
  if (i == 1) return float3(0.343, 0.206, 0.0);
  if (i == 2) return float3(0.086, 0.588, 0.086);
  if (i == 3) return float3(0.0, 0.206, 0.343);
  return float3(0.0, 0.0, 0.571);
}

float3 lensedC(float2 s, float2 split, float tn, float tf) {
  if (dot(split, split) < 0.0625) return sideC(s, tn, tf);
  float3 o = float3(0.0);
  for (int i = 0; i < 5; i++) {
    float along = float(i) / 4.0 * 2.0 - 1.0;
    o += sideC(s + split * along, tn, tf) * spectrumAt(i);
  }
  return o;
}
float3 lensedR(float2 s, float2 split, float tn, float tf) {
  if (dot(split, split) < 0.0625) return sideR(s, tn, tf);
  float3 o = float3(0.0);
  for (int i = 0; i < 5; i++) {
    float along = float(i) / 4.0 * 2.0 - 1.0;
    o += sideR(s + split * along, tn, tf) * spectrumAt(i);
  }
  return o;
}

float continuousRectSDF(float2 p, float2 halfSize, float radius) {
  float a = min(radius * 1.528665, min(halfSize.x, halfSize.y));
  float2 q = abs(p) - (halfSize - a);
  if (q.x <= 0.0 || q.y <= 0.0) return max(abs(p.x) - halfSize.x, abs(p.y) - halfSize.y);
  float n = 3.26;
  float2 u = q / a;
  float norm = pow(pow(u.x, n) + pow(u.y, n), 1.0 / n);
  float2 gg = pow(u / max(norm, 1e-4), float2(n - 1.0));
  return (norm - 1.0) * a / max(length(gg), 1e-3);
}

float edgeSDF(float2 p, float2 halfSize, float radius) {
  if (uRound < 0.5) return continuousRectSDF(p, halfSize, radius);
  float r = min(radius, min(halfSize.x, halfSize.y));
  float2 q = abs(p) - (halfSize - r);
  return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

float2 perimeterAt(float2 p, float2 halfSize, float r) {
  float ex = max(halfSize.x - r, 0.0);
  float ey = max(halfSize.y - r, 0.0);
  float arc = 0.5 * PI * r;
  float P = 4.0 * (ex + ey + arc);
  float ax = abs(p.x); float ay = abs(p.y);
  if (ax > ex && ay > ey) {
    float2 v = p - float2(sign(p.x) * ex, sign(p.y) * ey);
    float a; float base;
    if (p.x >= 0.0 && p.y < 0.0) { a = atan(v.x, -v.y); base = ex; }
    else if (p.x >= 0.0) { a = atan(v.y, v.x); base = ex + arc + 2.0 * ey; }
    else if (p.y >= 0.0) { a = atan(-v.x, v.y); base = 3.0 * ex + 2.0 * arc + 2.0 * ey; }
    else { a = atan(-v.y, -v.x); base = 3.0 * ex + 3.0 * arc + 4.0 * ey; }
    return float2(base + r * clamp(a, 0.0, 0.5 * PI), P);
  }
  bool sideHit = ax > ex ? true : (ay > ey ? false : (halfSize.x - ax) < (halfSize.y - ay));
  if (sideHit) return float2(p.x >= 0.0 ? ex + arc + (p.y + ey) : 3.0 * ex + 3.0 * arc + 2.0 * ey + (ey - p.y), P);
  return float2(p.y < 0.0 ? (p.x >= 0.0 ? p.x : P + p.x) : ex + 2.0 * arc + 2.0 * ey + (ex - p.x), P);
}

float rimThickness(float s, float P) {
  float t = 0.08;
  for (int i = 0; i < 7; i++) {
    float ds = s - uLumps[i].x;
    ds -= P * floor(ds / P + 0.5);
    float k = ds / uLumps[i].y;
    t += uLumps[i].z * exp(-k * k);
  }
  return t / 1.0498;
}

float dither(float2 p) { return fract(52.9829189 * fract(dot(p, float2(0.06711056, 0.00583715)))) - 0.5; }

float3 paletteAt(float u) {
  float x = fract(u) * uPalCount;
  int i = int(min(x, uPalCount - 1.0));  // AGSL: no min(int,int)
  int j = i + 1 == int(uPalCount) ? 0 : i + 1;
  float m = fract(x);
  m = m * m * (3.0 - 2.0 * m);
  float3 a = uPal[0];
  float3 b = uPal[0];
  for (int k = 0; k < 9; k++) {
    if (k == i) a = uPal[k];
    if (k == j) b = uPal[k];
  }
  return mix(a, b, m);
}

float3 oklabToSRGB(float3 c) {
  float l = c.x + 0.3963377774 * c.y + 0.2158037573 * c.z;
  float m = c.x - 0.1055613458 * c.y - 0.0638541728 * c.z;
  float s = c.x - 0.0894841775 * c.y - 1.2914855480 * c.z;
  l = l * l * l; m = m * m * m; s = s * s * s;
  float3 lin = clamp(float3(
    4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
    -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
    -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s
  ), 0.0, 1.0);
  float3 hi = 1.055 * pow(lin, float3(1.0 / 2.4)) - 0.055;
  float3 lo = 12.92 * lin;
  return float3(lin.x > 0.0031308 ? hi.x : lo.x, lin.y > 0.0031308 ? hi.y : lo.y, lin.z > 0.0031308 ? hi.z : lo.z);
}

half4 main(float2 fc) {
  float2 p = fc * (uSize.x / uPx.x);

  Field w = fieldAt(p);
  float energy = uF[6]; float gravity = uF[10];
  float held = heldAt(p);

  // The two screens, through the swell (waveLens)
  float2 s = p;
  float2 split = float2(0.0);
  if (uLens > 0.5) {
    float u = w.d / (uLensWidth * (w.d > 0.0 ? 0.85 : 1.5));
    float lift = exp(-u * u);
    float r = max(length(w.raw), 1.0);
    float2 swollen = w.n * energy * uAmplitude * lift * held;
    float2 inward = w.raw / r;
    s = p - swollen + inward * gravity * exp(-r / 900.0) * held;
    split = (swollen - inward * gravity * exp(-r / 240.0) * held) * uAberration;
  }
  // The progressive blur, read where the pixel is (waveBlurMask).
  float bu = w.d / (w.d > 0.0 ? uBlurAhead : uBlurBehind);
  float radius = energy * uBlur * exp(-bu * bu) * held;
  float tn = clamp(radius / max(uNear, 1e-3), 0.0, 1.0);
  tn = tn * tn * (3.0 - 2.0 * tn);
  float tf = clamp((radius - uNear) / max(uBlur - uNear, 1e-3), 0.0, 1.0);
  tf = tf * tf * (3.0 - 2.0 * tf);

  float cover = 1.0;
  if (uContent > 0.5 && uF[17] > 0.5) cover = smoothstep(-coverZone, coverZone, w.d);
  if (uContent < 0.5) cover = 0.0;

  // How much of this pixel the canvas owns: only what the wave changes, over a page.
  float own = uFloor;
  if (own < 1.0) {
    float moved = max(smoothstep(0.03, 0.4, length(s - p)), smoothstep(0.03, 0.4, length(split)));
    own = max(own, max(moved, smoothstep(0.0, 0.6, radius)));
    float kept = uRelease > 0.0 ? smoothstep(-uRelease - 40.0, -uRelease, w.d) : 1.0;
    if (uSame < 0.5 && uContent > 0.5) own = max(own, (1.0 - smoothstep(0.9, 1.0, cover)) * kept);
  }

  float3 col = float3(0.0);
  if (own > 0.0) {
    if (uSame > 0.5) {
      col = lensedC(s, split, tn, tf);
    } else {
      bool showRevealed = uRevealed > 0.5 && w.d <= coverZone + 6.0 && cover < 1.0;
      if (showRevealed) col = lensedR(s, split, tn, tf);
      if (cover > 0.0) col = mix(col, lensedC(s, split, tn, tf), cover);
    }
  }

  // The colour (waveBand)
  float d = w.d; float time = uF[5]; float glow = uF[11]; float rim = uF[13];
  float2 c = p - uSize * 0.5;
  float inset = max(-edgeSDF(c, uSize * 0.5, uCorner), 0.0);
  bool nearEdge = rim > 0.0 && inset < max(uRimWidth * 2.2 * (1.0 + 1.9 * uUneven), uHairW * 0.5 + 0.75);
  if (glow <= 0.0 && !nearEdge) {
    return half4(half3((col + dither(fc) / 255.0) * own), half(own));
  }
  bool ring = uF[15] > 0.5;
  float turn = atan(w.q.y, w.q.x);
  float along = w.q.x * 0.0068;
  float lobes = ring
    ? 0.5 + 0.5 * sin(2.0 * turn + time * 1.4) * cos(turn - time * 0.7 + 1.2)
    : 0.5 + 0.5 * sin(along * 1.3 + time * 1.4) * cos(along * 0.6 - time * 0.7 + 1.2);
  float bandA = 0.0;
  if (glow > 0.0 && d < uLead) {
    if (d >= 0.0) {
      float k = 1.0 - d / uLead;
      bandA = k * k * k * (k * (k * 6.0 - 15.0) + 10.0);
    } else {
      float tt = 1.0 - clamp(-d / (uTail * mix(0.6, 1.3, lobes)), 0.0, 1.0);
      bandA = pow(tt, 2.3);
    }
    bandA *= glow * uStrength * mix(0.6, 1.0, exp(-inset / 140.0)) * held;
  }
  float aroundA = atan(c.y / uSize.y, c.x / uSize.x);
  float rimA = 0.0;
  float hairA = 0.0;
  float shimmer = 0.5;
  if (nearEdge) {
    float2 edge = perimeterAt(c, uSize * 0.5, uCorner);
    float thickness = 1.0;
    if (uUneven > 0.0) thickness = max(1.0 + (rimThickness(edge.x, edge.y) - 1.0) * uUneven, 0.04);
    float hk = inset / (uRimWidth * thickness);
    float hug = exp(-hk * hk);
    float reached = 1.0 - smoothstep(-uLead * 0.7, uLead * 0.5, d);
    float kept = smoothstep(-uRimSoftness, uRimSoftness, d + (uF[3] - uF[12]) / w.g);
    shimmer = 0.5 + 0.5 * sin(time * 3.4 - edge.x / edge.y * 4.0 * PI);
    rimA = hug * reached * kept * rim * mix(1.0, 0.7 + 0.3 * shimmer, uPulse);
    if (uHairW > 0.0) {
      float line = 1.0 - smoothstep(uHairW * 0.5, uHairW * 0.5 + 0.75, inset);
      float hairKept = smoothstep(-uRimSoftness, uRimSoftness, d + (uF[3] - uF[18]) / w.g);
      hairA = line * reached * hairKept * rim * uHairO
        * mix(0.5, 1.0, smoothstep(0.1, 1.5, thickness))
        * mix(1.0, 0.55 + 0.45 * shimmer, uPulse);
    }
  }
  float a = 1.0 - (1.0 - bandA) * (1.0 - rimA);
  float total = 1.0 - (1.0 - a) * (1.0 - hairA);
  if (total <= 0.0005) {
    return half4(half3((col + dither(fc) / 255.0) * own), half(own));
  }
  float flow = 0.62 + (ring ? turn / (2.0 * PI) : along * 0.2) + time * 0.13 + d * 0.0015 + (ring ? 0.0 : 0.05 * sin(w.q.y * 0.009 + time));
  float3 lab = paletteAt(flow);
  float pa = (d - 30.0) / 50.0;
  lab = mix(lab, uAhead, 0.5 * exp(-(pa * pa)));
  float pb = (d + 84.0) / 72.0;
  lab = mix(lab, uBehind, 0.5 * exp(-(pb * pb)));
  lab.yz *= 1.22;
  float pr = (d + 8.0) / 26.0;
  lab = mix(lab, float3(0.99, 0.0, 0.0), 0.7 * exp(-(pr * pr)));
  float3 rimLab = paletteAt(aroundA / (2.0 * PI) + time * (0.12 + 0.25 * uPulse) + inset * 0.0012);
  rimLab.yz *= 1.1;
  lab = mix(lab, rimLab, rimA / (rimA + bandA + 1e-4));
  float3 rgb = oklabToSRGB(lab);
  if (hairA > 0.0) {
    float3 hair = mix(oklabToSRGB(rimLab), float3(1.0), uHairWhite * (0.5 + 0.5 * shimmer));
    rgb = (rgb * a * (1.0 - hairA) + hair * hairA) / total;
  }
  float noise = dither(fc) * 2.0 / 255.0;
  // The colour over the screens — premultiplied, so it lies as well over the page where the canvas is clear.
  float over = clamp(total + noise, 0.0, 1.0);
  float3 outc = col * own * (1.0 - over) + clamp(rgb + noise, 0.0, 1.0) * over;
  return half4(half3(outc), half(1.0 - (1.0 - own) * (1.0 - over)));
}"""

    private var shader: RuntimeShader? = null
    private var failed = false
    private val paint = Paint()
    private val field = FloatArray(19)
    private val pal = FloatArray(27)
    private var palKey: LgWavePalette? = null
    private val ahead = FloatArray(3)
    private val behind = FloatArray(3)
    private val matrix = Matrix()
    /** The wave's near copy blurs by this many points (the SwiftUI stage's). */
    const val NEAR = 7f

    fun program(): RuntimeShader? {
        if (!LgShaderRepo.supported) return null
        if (shader != null) return shader
        if (failed) return null
        return try { RuntimeShader(SRC).also { shader = it } } catch (e: Throwable) { failed = true; LgShaderRepo.report("lg-shader-compile", "wave: ${e.message}"); null }
    }

    /** A bitmap as a child shader addressed in wave points (the bitmap spans [wPt] x [hPt] points; mirrored when asked). */
    fun childOf(b: Bitmap, wPt: Float, hPt: Float, flipX: Boolean, flipY: Boolean): BitmapShader {
        val s = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        matrix.reset()
        val sx = wPt / b.width; val sy = hPt / b.height
        matrix.setScale(if (flipX) -sx else sx, if (flipY) -sy else sy)
        matrix.postTranslate(if (flipX) wPt else 0f, if (flipY) hPt else 0f)
        s.setLocalMatrix(matrix)
        return s
    }

    /** Every non-child uniform of a frame (the self-check calls it with defaults). */
    fun apply(s: RuntimeShader, front: LgWaveFront, style: LgWaveStyle, lumps: FloatArray, sizePt: Offset, pxW: Float, pxH: Float, o: LgWaveFrameOptions, sameScreen: Boolean, hasContent: Boolean = true) {
        val g = LgShaderRepo.guard
        g.f2(s, "uSize", sizePt.x, sizePt.y)
        g.f2(s, "uPx", pxW, pxH)
        val gain = if (hasContent) lgClamp(o.gain) else 0f
        val energy = front.energy * gain
        val gravity = front.gravity * gain
        val f = field
        f[0] = front.ox; f[1] = front.oy; f[2] = front.spine; f[3] = front.radius; f[4] = front.squash; f[5] = front.time; f[6] = energy; f[7] = front.swell
        f[8] = front.width; f[9] = front.height; f[10] = gravity; f[11] = front.glow; f[12] = front.clearRadius; f[13] = front.rim; f[14] = front.tilt
        f[15] = if (front.ring) 1f else 0f; f[16] = front.hold; f[17] = if (front.launched) 1f else 0f; f[18] = front.hairClearRadius
        g.fa(s, "uF", f)
        val acting = energy > 0f
        g.f1(s, "uContent", if (front.hasCleared) 0f else 1f)
        g.f1(s, "uRevealed", if (front.launched) 1f else 0f)
        g.f1(s, "uLens", if (acting || gravity > 0f) 1f else 0f)
        g.f1(s, "uSame", if (o.same || sameScreen) 1f else 0f)
        g.f1(s, "uRound", if (o.round) 1f else 0f)
        g.f1(s, "uFloor", lgClamp(o.floor))
        g.f1(s, "uRelease", max(o.release, 0f))
        g.f1(s, "uAmplitude", style.amplitude)
        g.f1(s, "uLensWidth", style.lensWidth)
        g.f1(s, "uAberration", style.aberration)
        g.f1(s, "uBlur", if (acting) max(style.blur, NEAR) else 0f)
        g.f1(s, "uBlurAhead", style.blurAhead)
        g.f1(s, "uBlurBehind", style.blurBehind)
        g.f1(s, "uNear", NEAR)
        val colors = min(style.palette.colors.size, 9)
        if (palKey !== style.palette) {
            palKey = style.palette
            java.util.Arrays.fill(pal, 0f)
            for (i in 0 until colors) lgOklab(style.palette.colors[i], pal, i * 3)
            lgOklab(style.palette.ahead, ahead, 0)
            lgOklab(style.palette.behind, behind, 0)
        }
        g.fa(s, "uPal", pal)
        g.f1(s, "uPalCount", max(colors, 1).toFloat())
        g.f3(s, "uAhead", ahead[0], ahead[1], ahead[2])
        g.f3(s, "uBehind", behind[0], behind[1], behind[2])
        g.f1(s, "uLead", style.lead)
        g.f1(s, "uTail", style.tail)
        g.f1(s, "uStrength", style.strength)
        g.f1(s, "uRimWidth", style.rimWidth)
        g.f1(s, "uRimSoftness", style.rimSoftness)
        g.f1(s, "uCorner", style.cornerRadius)
        g.f1(s, "uUneven", style.rimUnevenness)
        g.f1(s, "uPulse", style.rimPulse)
        g.f1(s, "uHairW", style.hairlineWidth)
        g.f1(s, "uHairO", style.hairlineOpacity)
        g.f1(s, "uHairWhite", style.hairlineWhite)
        g.fa(s, "uLumps", lumps)
    }

    /**
     * One frame of the wave over a window of [pxW] x [pxH] px (the canvas is the window): the shader over the whole window, then the
     * dots. [content] = the old page's screen, [revealed] = the new page's (null = the same on both sides of the wave). The canvas
     * is mirrored by [flipX]/[flipY] (the kit takes the wave's pictures mirrored and turns the canvas over: from the top / right).
     */
    fun draw(scope: DrawScope, content: LgWaveScreen, revealed: LgWaveScreen?, front: LgWaveFront, style: LgWaveStyle, lumps: FloatArray,
             dots: FloatArray, dotCount: Int, sizePt: Offset, pxW: Float, pxH: Float, flipX: Boolean, flipY: Boolean, o: LgWaveFrameOptions): Boolean {
        val s = program() ?: return false
        apply(s, front, style, lumps, sizePt, pxW, pxH, o, revealed == null)
        val rev = revealed ?: content
        s.setInputShader("uC0", childOf(content.sharp, sizePt.x, sizePt.y, flipX, flipY))
        s.setInputShader("uC1", childOf(content.near, sizePt.x, sizePt.y, flipX, flipY))
        s.setInputShader("uC2", childOf(content.far, sizePt.x, sizePt.y, flipX, flipY))
        s.setInputShader("uR0", childOf(rev.sharp, sizePt.x, sizePt.y, flipX, flipY))
        s.setInputShader("uR1", childOf(rev.near, sizePt.x, sizePt.y, flipX, flipY))
        s.setInputShader("uR2", childOf(rev.far, sizePt.x, sizePt.y, flipX, flipY))
        paint.shader = s
        scope.drawIntoCanvas { c ->
            val nc = c.nativeCanvas
            nc.save()
            if (flipX || flipY) nc.scale(if (flipX) -1f else 1f, if (flipY) -1f else 1f, pxW / 2f, pxH / 2f)
            nc.drawRect(0f, 0f, pxW, pxH, paint)
            nc.restore()
        }
        // The dots: a second, tiny pass (white, premultiplied) in the same mirrored space.
        if (dotCount > 0) {
            val scale = pxW / sizePt.x
            scope.drawIntoCanvas { c ->
                val nc = c.nativeCanvas
                nc.save()
                if (flipX || flipY) nc.scale(if (flipX) -1f else 1f, if (flipY) -1f else 1f, pxW / 2f, pxH / 2f)
                for (i in 0 until dotCount) {
                    val a = dots[i * 3 + 2] - floor(dots[i * 3 + 2])
                    val size = floor(dots[i * 3 + 2]) / 10f
                    dotPaint.setARGB((a * 255f).toInt().coerceIn(0, 255), 255, 255, 255)
                    nc.drawCircle(dots[i * 3] * scale, dots[i * 3 + 1] * scale, size * scale * 0.5f, dotPaint)
                }
                nc.restore()
            }
        }
        return true
    }

    private val dotPaint = Paint().apply { isAntiAlias = true }
}
