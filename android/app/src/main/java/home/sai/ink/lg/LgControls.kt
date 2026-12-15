package home.sai.ink.lg

import android.graphics.Bitmap
import android.graphics.RuntimeShader
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * controls/glass/runtime.ts uniform setup (`render()` + `createUniforms()`) for [LgShaders.CONTROL]: the second shader set,
 * for Switch / Checkbox / RangeSlider. The control paints two layers itself (`uBack`: track, fill, labels; `uFront`: crisp
 * content) as shaders (BitmapShader over a Bitmap, or any Shader), and gives one lens in design units.
 */
object LgControlUniforms {
    /** device px per design unit of the hero slider on a typical laptop (runtime.ts SHADER_DPR_REF). */
    const val SHADER_DPR_REF = 2.27f
    private val rgb = FloatArray(3)

    /**
     * @param devW/devH canvas size in device px; @param unit dp per design unit; @param dpr density.
     * @param surface the colour the control sits on (tokens.surface or `--glass-surface`), ARGB.
     * @param lightDirAim cursor light aim in radians (-PI/2 = fixed studio light); @param lightMix 0 = fixed lighting.
     * @param light pointer light: x, y (design units from the lens centre), radius, how white (0 = off).
     */
    fun apply(
        s: RuntimeShader, g: LgShaderGuard, lens: LgControlPhysics.LensState, devW: Float, devH: Float, unit: Float, dpr: Float,
        tokens: LgTokens.Tokens, surface: Int = tokens.surface, fgHide: Float = 0f,
        lightDirAim: Float = (-Math.PI / 2).toFloat(), lightMix: Float = 0f, light: FloatArray? = null,
    ) {
        g.f2(s, "uSize", devW, devH)
        g.f1(s, "uUnit", unit * dpr)
        g.f1(s, "uDevicePx", 1f / (unit * dpr))
        g.f1(s, "uBlurShift", (ln(max((unit * dpr) / SHADER_DPR_REF, 1e-3f).toDouble()) / ln(2.0)).toFloat())
        g.f2(s, "uCenter", lens.x, lens.y)
        g.f2(s, "uHalf", max(lens.hx, 0.5f), max(lens.hy, 0.5f))
        g.f1(s, "uRadius", max(0f, min(lens.radius, min(lens.hx, lens.hy) - 0.5f)))
        g.f1(s, "uBevel", max(lens.bevel, 1f))
        g.f1(s, "uRefract", lens.refract)
        g.f1(s, "uMag", lens.mag)
        g.f1(s, "uDisp", lens.disp)
        g.f1(s, "uBlurC", lens.blurCenter)
        g.f1(s, "uBlurE", lens.blurEdge)
        g.f1(s, "uFrost", lens.frost)
        g.f1(s, "uRim", lens.rim)
        g.f1(s, "uCaustic", lens.caustic)
        g.f1(s, "uInner", lens.inner)
        g.f1(s, "uTopRefl", lens.topRefl)
        g.f1(s, "uShOp", lens.shadowOpacity)
        g.f1(s, "uShSoft", lens.shadowSoftness)
        g.f1(s, "uShOff", lens.shadowOffset)
        g.f2(s, "uStretch", lens.stretchX, lens.stretchY)
        g.f2(s, "uShift", lens.shiftX, 0f)
        LgTokens.rgb(lens.frostCenter ?: tokens.frostCenter, rgb); g.f3(s, "uFrostCenter", rgb[0], rgb[1], rgb[2])
        LgTokens.rgb(lens.frostEdge ?: tokens.frostEdge, rgb); g.f3(s, "uFrostEdge", rgb[0], rgb[1], rgb[2])
        LgTokens.rgb(surface, rgb); g.f3(s, "uSurface", rgb[0], rgb[1], rgb[2])
        g.f1(s, "uLensOn", if (lens.visible) 1f else 0f)
        g.f1(s, "uFgHide", fgHide)
        g.f2(s, "uLightDir", cos(lightDirAim), sin(lightDirAim))
        g.f1(s, "uLightMix", lightMix)
        if (light != null) g.f4(s, "uLight", light[0], light[1], light[2], light[3]) else g.f4(s, "uLight", 0f, 0f, 1f, 0f)
    }
}

/**
 * controls/glass/refractionMap.ts: the liquid-glass.vercel.app edge refraction baked into a displacement image (R/G hold the
 * x/y sample offset around 0.5). The source feeds an SVG feDisplacementMap; here it is a Bitmap + `scale`, for any shader or
 * RenderEffect that wants the same offsets. `shape`: rounded | rectangle | circle | ellipse.
 */
object LgRefractionMap {
    enum class Shape { Rounded, Rectangle, Circle, Ellipse }

    class Map(val bitmap: Bitmap, val scale: Float)

    private fun smoothstep(a: Float, b: Float, x: Float): Float {
        val t = min(max((x - a) / (b - a), 0f), 1f)
        return t * t * (3f - 2f * t)
    }

    private fun sdBox(px: Float, py: Float, bx: Float, by: Float): Float {
        val dx = abs(px) - bx; val dy = abs(py) - by
        return hypot(max(dx, 0f), max(dy, 0f)) + min(max(dx, dy), 0f)
    }

    private fun sdEllipse(px: Float, py: Float, a: Float, b: Float): Float {
        val k0 = hypot(px / a, py / b)
        val k1 = hypot(px / (a * a), py / (b * b))
        return if (k1 == 0f) -min(a, b) else (k0 * (k0 - 1f)) / k1
    }

    /** Offsets follow the reference shader: -dir * strength * ratio^8, strength a fraction of `basis` (its full-window canvas). */
    fun create(shape: Shape, width: Float, height: Float, radius: Float, strength: Float, basisW: Float, basisH: Float): Map {
        val w = max(1, Math.round(width)); val h = max(1, Math.round(height))
        val hx = width / 2f; val hy = height / 2f
        val minHalf = min(hx, hy)
        val r = min(radius, minHalf)
        val offsets = FloatArray(w * h * 2)
        var maxV = 0f
        for (y in 0 until h) for (x in 0 until w) {
            val px = x + 0.5f - hx; val py = y + 0.5f - hy
            val d: Float; val ratio: Float
            when (shape) {
                Shape.Circle -> { d = hypot(px, py) - hx; ratio = hypot(px, py) / hx }
                Shape.Ellipse -> { d = sdEllipse(px, py, hx, hy); ratio = hypot(px / hx, py / hy) }
                else -> { d = if (shape == Shape.Rounded) sdBox(px, py, hx - r, hy - r) - r else sdBox(px, py, hx, hy); ratio = min(max(1f - abs(d) / minHalf, 0f), 1f) }
            }
            val len = max(hypot(px, py), 0.0001f)
            val k = strength * min(ratio, 1f).pow(8) * smoothstep(1.5f, -0.5f, d)
            val ox = (-px / len) * k * basisW
            val oy = (-py / len) * k * basisH
            offsets[(y * w + x) * 2] = ox; offsets[(y * w + x) * 2 + 1] = oy
            maxV = max(maxV, max(abs(ox), abs(oy)))
        }
        val scale = max(maxV * 2f, 1f)
        val px = IntArray(w * h)
        for (i in 0 until w * h) {
            val rr = Math.round((offsets[i * 2] / scale + 0.5f) * 255f)
            val gg = Math.round((offsets[i * 2 + 1] / scale + 0.5f) * 255f)
            px[i] = (255 shl 24) or (rr shl 16) or (gg shl 8) or 128
        }
        val bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        return Map(bmp, scale)
    }
}
