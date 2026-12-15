package home.sai.ink.lg

import android.graphics.RuntimeShader
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * engine.ts `GlassLens`: one frame of one glass shape. Lengths in dp (= css px of the source); origin = the canvas's
 * top-left, where the canvas is the glass's body plus the room its shadow and bend need. One mutable instance per glass
 * is refilled every frame: nothing is allocated while it animates.
 */
class LgLens {
    // canvas box inside the glass's own box (dp) and size
    @JvmField var left = 0f; @JvmField var top = 0f; @JvmField var width = 0f; @JvmField var height = 0f
    /** dp per design unit (the shading is designed for a 120-unit-tall lens). */
    @JvmField var unit = 1f
    @JvmField var cx = 0f; @JvmField var cy = 0f; @JvmField var hx = 0f; @JvmField var hy = 0f
    @JvmField var radius = 0f
    @JvmField var hasCorners = false
    @JvmField val corners = FloatArray(4)
    @JvmField var bodyX = 0f
    // droplet
    @JvmField var dropOn = false; @JvmField var dropX = 0f; @JvmField var dropR = 0f; @JvmField var dropK = 0f
    @JvmField var dropCount = 0
    /** x, y, r, k per droplet (4 at most). */
    @JvmField val drops = FloatArray(16)
    // blob
    @JvmField var blobOn = false
    @JvmField var blobX = 0f; @JvmField var blobY = 0f; @JvmField var blobHx = 0f; @JvmField var blobHy = 0f; @JvmField var blobR = 0f; @JvmField var blobK = 0f
    @JvmField var blobNeckX = 0f; @JvmField var blobNeckW = 0f; @JvmField var blobFadeAmount = 0f; @JvmField var blobFadeReach = 0.5f
    @JvmField var blobMaterial = false
    @JvmField var blobFrost = 0f; @JvmField var blobBlur = 0f; @JvmField var blobBendCurve = 1.6f; @JvmField var blobBendDepth = 1f
    @JvmField var blobBorderAlpha = 0f; @JvmField var blobBorderWidth = 0f
    @JvmField val blobColor = floatArrayOf(0f, 0f, 0f); @JvmField var blobHasColor = false
    @JvmField var blobSaturation = -1f; @JvmField var blobBorderShade = 1f
    @JvmField var bevel = 50f
    /** Width of the band that bends the backdrop (design units); <= 0 = default bevel * 0.35. */
    @JvmField var band = 0f
    @JvmField var shadow = 0f; @JvmField var shadowSoftness = 0f; @JvmField var shadowOffset = 0f; @JvmField var shadowFlush = false
    @JvmField var strength = 1f
    @JvmField val color = floatArrayOf(1f, 1f, 1f)
    @JvmField val surface = floatArrayOf(1f, 1f, 1f)
    @JvmField var edgeClear = 0.2f
    @JvmField var hasBorder = false
    @JvmField val border = floatArrayOf(0f, 0f, 0f)
    @JvmField var borderAlpha = 1f; @JvmField var borderWidth = 1f
    @JvmField var outlineOn = false
    @JvmField val outline = floatArrayOf(0f, 0f, 0f); @JvmField var outlineAlpha = 0f; @JvmField var outlineWidth = 1f
    // refraction (textured). refractionOn = false -> tinted glass (flat colour).
    @JvmField var refractionOn = false
    @JvmField var refract = 0f; @JvmField var magnify = 0f; @JvmField var dispersion = 0f
    @JvmField var blurCenter = 0f; @JvmField var blurEdge = 0f
    /** 1 = frosted (flat `color`), 0 = perfectly clear. */
    @JvmField var frost = 0f
    /** Frosted blur of the backdrop in dp (gaussian deviation, like CSS blur()). */
    @JvmField var blur = 0f
    @JvmField var blurMix = 1f
    @JvmField var radial = 0f
    @JvmField var bezelDepth = 0f; @JvmField var bezelBend = 0f; @JvmField var bezelZoom = 1f; @JvmField var bezelSplit = 0f; @JvmField var bezelShine = 0f
    // reflection: what the rim mirrors
    @JvmField var reflectionOn = false; @JvmField var reflectionHeight = 0f
    // tune (defaults = the kit's own)
    @JvmField var tRim = 1f; @JvmField var tRimWidth = 1f; @JvmField var tFresnel = 1f; @JvmField var tInner = 1f; @JvmField var tReflection = 1f
    @JvmField var tCaustic = 1f; @JvmField var tMirror = 1f; @JvmField var tBendCurve = 1.6f; @JvmField var tBendDepth = 1f
    @JvmField var tSaturation = 1f; @JvmField var tFrostEdge = 1f
    @JvmField var cursorLight = true
    // glow (a press's flash): x, y (from body centre), r (dp), amount; halo
    @JvmField var glowOn = false; @JvmField var glowX = 0f; @JvmField var glowY = 0f; @JvmField var glowR = 0f; @JvmField var glowAmount = 0f
    @JvmField var glowBlob = 1f; @JvmField var glowHaloAround = 0; @JvmField var glowHaloAmount = 0f
    // pointer light (LIGHT): x, y (from canvas centre), span, strength; span 0 = off
    @JvmField var lightX = 0f; @JvmField var lightY = 0f; @JvmField var lightSpan = 1f; @JvmField var lightWhite = 0f
    // cursor light aim
    @JvmField var aim = (-Math.PI / 2).toFloat(); @JvmField var lightMix = 0f

    /** Neighbours this glass melts into (COHESION): [LgCohere.NEAR_VALUES] numbers each, up to 4. */
    @JvmField var nearCount = 0
    /** Popups: px between the sharp capture and its blurred copy inside the glass layer (0 = one layer, as every other glass). */
    @JvmField var frostDx = 0f
    @JvmField val near = FloatArray(LgUniforms.NEAR * LgUniforms.NEAR_VALUES)

    fun reset() {
        corners.fill(0f); hasCorners = false; bodyX = 0f
        dropOn = false; dropCount = 0; blobOn = false; blobMaterial = false; blobHasColor = false; blobSaturation = -1f
        band = 0f; shadowFlush = false; hasBorder = false; outlineOn = false; refractionOn = false
        magnify = 0f; dispersion = 0f; blur = 0f; blurMix = 1f; radial = 0f; bezelDepth = 0f; bezelShine = 0f; bezelZoom = 1f; bezelSplit = 0f
        reflectionOn = false; glowOn = false; glowBlob = 1f; glowHaloAround = 0; glowHaloAmount = 0f; lightSpan = 1f; lightWhite = 0f; nearCount = 0; frostDx = 0f
        tRim = 1f; tRimWidth = 1f; tFresnel = 1f; tInner = 1f; tReflection = 1f; tCaustic = 1f; tMirror = 1f; tBendCurve = 1.6f; tBendDepth = 1f
        tSaturation = 1f; tFrostEdge = 1f; cursorLight = true; borderAlpha = 1f; borderWidth = 1f; edgeClear = 0.2f; strength = 1f; shadowFlush = false
    }
}

/** Where the glass layer's canvas sits (device px) so the shader maps layer pixels to the canvas: see LgShaders. */
class LgFrame {
    @JvmField var dpr = 1f
    /** The canvas size, device px. */
    @JvmField var devW = 2f; @JvmField var devH = 2f
    /** The canvas's top-left inside the glass layer (the layer has `reach` of room on every side), device px. */
    @JvmField var offX = 0f; @JvmField var offY = 0f
    @JvmField var layerW = 2f; @JvmField var layerH = 2f
    /** The window's size in dp (the radial bend is a share of the viewport). */
    @JvmField var viewW = 1f; @JvmField var viewH = 1f
}

/**
 * The part of engine.ts `draw` that sets the shader's uniforms (`set('uSize', ...)` ... ), one for one. Writes to a
 * shared [RuntimeShader]: the RenderEffect created right after takes a snapshot of the values, so one shader instance
 * serves every glass of a variant (one compile).
 */
object LgUniforms {
    const val NEAR = 4
    /** nine vec4 + one vec2 per neighbour (engine.ts NEAR_VALUES). */
    const val NEAR_VALUES = 9 * 4 + 2
    private val NEAR_NAMES = arrayOf("uNear", "uNearShape", "uNearTint", "uNearLine", "uNearLook", "uNearShade", "uNearMirror", "uNearGlow", "uNearLight")
    private val scratch16 = FloatArray(16)
    private val scratch8 = FloatArray(8)

    /** Reach (dp) the rim looks outside the canvas: engine.ts `reach` clamp(f.height * MIRROR.reach, reachMin, reachMax). */
    fun mirrorReach(m: LgLens): Float {
        if (!m.reflectionOn) return 0f
        return lgClamp(m.reflectionHeight * LgMirror.reach, LgMirror.reachMin, max(LgMirror.reachMin, LgMirror.reachMax))
    }

    /** How much a lens mirrors of its surroundings (engine.ts `mirror` in draw / `mirrorOf`). */
    fun mirrorAmount(m: LgLens): Float {
        if (!m.refractionOn) return 0f
        val clear = lgClamp((1f - m.frost) / 0.4f)
        return m.strength * max(0f, m.tMirror) * clear
    }

    fun apply(s: RuntimeShader, v: LgShaders.Variant, m: LgLens, f: LgFrame, shaderSet: LgShaderGuard) {
        val unit = m.unit
        val dpr = f.dpr
        val mirror = mirrorAmount(m)
        val reflecting = mirror > 1e-3f && m.reflectionOn
        val reached = if (m.reflectionOn) lgClamp(m.reflectionHeight * LgMirror.reach, LgMirror.reachMin, max(LgMirror.reachMin, LgMirror.reachMax)) else 0f
        val g = shaderSet
        g.f2(s, "uSize", f.devW, f.devH)
        g.f2(s, "uOffset", f.offX, f.offY)
        g.f2(s, "uLayer", f.layerW, f.layerH)
        g.f1(s, "uReach", if (reflecting) reached / unit else 0f)
        g.f1(s, "uFrostDx", m.frostDx)
        g.f1(s, "uTextured", if (m.refractionOn) 1f else 0f)
        g.f1(s, "uRefract", if (m.refractionOn) m.refract else 0f)
        g.f1(s, "uMag", if (m.refractionOn) m.magnify else 0f)
        g.f1(s, "uDisp", if (m.refractionOn) m.dispersion else 0f)
        g.f1(s, "uBlurCenter", if (m.refractionOn) m.blurCenter else 0f)
        g.f1(s, "uBlurEdge", if (m.refractionOn) m.blurEdge else 0f)
        // Blur level follows screen density (reference: 2.27 device px per design unit).
        g.f1(s, "uBlurShift", (ln(max((unit * dpr) / 2.27f, 1e-3f).toDouble()) / ln(2.0)).toFloat())
        g.f1(s, "uFrost", if (m.refractionOn) m.frost else 0f)
        g.f1(s, "uFrostBlur", max(0f, if (m.refractionOn) m.blur else 0f) / unit)
        g.f1(s, "uFrostMix", lgClamp(m.blurMix))
        // Radial bend: a share of the viewport per axis, as the SVG card's map was (viewport = the window's dp size).
        val radial = max(0f, if (m.refractionOn) m.radial else 0f)
        g.f2(s, "uRadial", radial * f.viewW / unit, radial * f.viewH / unit)
        val bezelOn = m.refractionOn && m.bezelDepth > 0f
        g.f4(s, "uBezel", if (bezelOn) m.bezelDepth / unit else 0f, if (bezelOn) m.bezelBend / unit else 0f, if (bezelOn) lgClamp(m.bezelZoom, 0.25f, 8f) else 1f, if (bezelOn) max(0f, m.bezelSplit) else 0f)
        g.f1(s, "uBezelShine", if (bezelOn) lgClamp(m.bezelShine) else 0f)
        g.f1(s, "uCssPx", 1f / unit)
        g.f1(s, "uUnit", unit * dpr)
        g.f1(s, "uDevicePx", 1f / (unit * dpr))
        g.f2(s, "uCenter", m.cx / unit, m.cy / unit)
        g.f2(s, "uHalf", max(m.hx / unit, 0.5f), max(m.hy / unit, 0.5f))
        val radius = max(0f, min(m.radius, min(m.hx - 0.5f, m.hy - 0.5f)) / unit)
        g.f1(s, "uRadius", radius)
        // (A bezel turns its way in round corners at least as round as it is wide.)
        val band = if (m.refractionOn) (if (bezelOn) m.bezelDepth / unit else max(m.band, 0f)) else 0f
        g.f1(s, "uBand", band)
        val maxField = max(0f, (min(m.hx, m.hy) - 0.5f) / unit)
        fun field(c: Float) = min(max(c, band), maxField)
        g.f1(s, "uFieldRadius", field(radius))
        val lim = min(m.hx, m.hy) - 0.5f
        val tl: Float; val tr: Float; val br: Float; val bl: Float
        if (m.hasCorners) {
            tl = max(0f, min(m.corners[0], lim) / unit); tr = max(0f, min(m.corners[1], lim) / unit)
            br = max(0f, min(m.corners[2], lim) / unit); bl = max(0f, min(m.corners[3], lim) / unit)
        } else { tl = radius; tr = radius; br = radius; bl = radius }
        g.f4(s, "uCorners", tl, tr, br, bl)
        g.f4(s, "uFieldCorners", field(tl), field(tr), field(br), field(bl))
        g.f1(s, "uBodyX", m.bodyX / unit)
        if (v.blob) {
            g.f3(s, "uDrop", if (m.dropOn) m.dropX / unit else 0f, if (m.dropOn) m.dropR / unit else 0f, if (m.dropOn) m.dropK / unit else 0f)
            val dc = min(4, m.dropCount)
            g.f1(s, "uDropCount", dc.toFloat())
            for (i in 0 until 16) scratch16[i] = 0f
            for (i in 0 until dc) {
                scratch16[i * 4] = m.drops[i * 4] / unit; scratch16[i * 4 + 1] = m.drops[i * 4 + 1] / unit
                scratch16[i * 4 + 2] = m.drops[i * 4 + 2] / unit; scratch16[i * 4 + 3] = m.drops[i * 4 + 3] / unit
            }
            g.fa(s, "uDrops", scratch16)
            val b = m.blobOn
            g.f4(s, "uBlob", if (b) m.blobX / unit else 0f, if (b) m.blobY / unit else 0f, if (b) m.blobHx / unit else 0f, if (b) m.blobHy / unit else 0f)
            g.f2(s, "uBlobShape", if (b) m.blobR / unit else 0f, if (b) m.blobK / unit else 0f)
            g.f2(s, "uBlobNeck", if (b) m.blobNeckX / unit else 0f, if (b) m.blobNeckW / unit else 0f)
            g.f2(s, "uBlobFade", if (b) m.blobFadeAmount else 0f, if (b) m.blobFadeReach else 0.5f)
            val mat = b && m.blobMaterial
            g.f4(s, "uBlobMat", if (mat) lgClamp(m.blobFrost) else 0f, if (mat) max(0f, m.blobBlur) / unit else 0f, if (mat) max(0.05f, m.blobBendCurve) else 1.6f, 0.35f * (if (mat) max(0.05f, m.blobBendDepth) else 1f))
            g.f4(s, "uBlobLine", if (mat) max(0f, m.blobBorderWidth) / unit else 0f, if (mat) lgClamp(m.blobBorderAlpha) else 0f, if (mat) 1f else 0f, if (mat) lgClamp(m.blobBorderShade) else 1f)
            // (Without a colour or a saturation of its own, the blob's glass has the body's.)
            val c = if (mat && m.blobHasColor) m.blobColor else m.color
            g.f4(s, "uBlobLook", c[0], c[1], c[2], max(0f, if (mat && m.blobSaturation >= 0f) m.blobSaturation else m.tSaturation))
        }
        g.f1(s, "uBevel", max(m.bevel, 2f))
        g.f1(s, "uRim", 0.55f * m.strength * m.tRim)
        g.f1(s, "uCaustic", 0.08f * m.strength * m.tCaustic)
        g.f1(s, "uInner", 0.1f * m.strength * m.tInner)
        g.f1(s, "uTopRefl", 0.3f * m.strength * m.tReflection)
        g.f1(s, "uTopBase", 0.02f * m.strength * m.tReflection)
        g.f1(s, "uRimWidth", max(0.05f, m.tRimWidth))
        g.f1(s, "uFresnel", 0.02f * m.tFresnel)
        // The band is as deep as a share of the glass's shorter half, and of its reach on glass taller than that.
        val reachedUnder = if (m.reflectionOn) reached else 0f
        val deep = (max(0.01f, LgMirror.depth) * max(1f, min(min(m.hx, m.hy), if (reachedUnder > 0f) reachedUnder else Float.POSITIVE_INFINITY))) / unit
        g.f4(s, "uMirror", lgClamp(LgMirror.line) * mirror, LgMirror.band * mirror, deep, lgClamp(LgMirror.dim))
        g.f1(s, "uSoft", (max(0f, LgMirror.soft) * reachedUnder) / unit)
        val shares = max(LgMirror.near + LgMirror.mid + LgMirror.far, 1e-3f)
        g.f4(s, "uSeen", LgMirror.near / shares, LgMirror.mid / shares, LgMirror.far / shares, max(0f, LgMirror.gain))
        // The far side of the rim light takes the surroundings' colour on clear glass only.
        val clear = if (m.refractionOn) lgClamp((1f - m.frost) / 0.4f) else 0f
        g.f2(s, "uBounce", max(0f, LgMirror.bounce), lgClamp(LgMirror.tint) * clear)
        g.f1(s, "uFall", max(0.05f, LgMirror.fall))
        g.f2(s, "uUnder", max(0f, LgMirror.under), max(LgMirror.under + 1e-3f, LgMirror.underFull))
        g.f1(s, "uBendCurve", max(0.05f, m.tBendCurve))
        g.f1(s, "uEdgeBand", 0.35f * max(0.05f, m.tBendDepth))
        g.f1(s, "uSaturation", max(0f, m.tSaturation))
        g.f1(s, "uFrostEdge", max(0.05f, m.tFrostEdge))
        g.f1(s, "uShadow", m.shadow * m.strength)
        g.f1(s, "uShadowSoft", m.shadowSoftness)
        g.f1(s, "uShadowOffset", m.shadowOffset)
        g.f1(s, "uShadowFlush", if (m.shadowFlush) 1f else 0f)
        g.f3(s, "uSurface", m.surface[0], m.surface[1], m.surface[2])
        g.f3(s, "uColor", m.color[0], m.color[1], m.color[2])
        g.f1(s, "uEdgeClear", m.edgeClear)
        val bc = if (m.hasBorder) m.border else m.color
        g.f3(s, "uBorder", bc[0], bc[1], bc[2])
        // Under an outline the border line is as much wider as the outline covers of it.
        val outlined = if (m.outlineOn && m.outlineAlpha > 0f) max(0f, m.outlineWidth) else 0f
        g.f1(s, "uBorderWidth", if (m.hasBorder) (max(0f, m.borderWidth) + outlined) / unit else 0f)
        val oc = if (m.outlineOn) m.outline else m.color
        g.f4(s, "uOutline", oc[0], oc[1], oc[2], if (outlined > 0f) lgClamp(m.outlineAlpha) else 0f)
        g.f1(s, "uOutlineWidth", outlined / unit)
        g.f1(s, "uBorderAlpha", lgClamp(m.borderAlpha))
        g.f2(s, "uLightDir", cos(m.aim), sin(m.aim))
        g.f1(s, "uLightMix", m.lightMix)
        g.f4(s, "uGlow", if (m.glowOn) m.glowX / unit else 0f, if (m.glowOn) m.glowY / unit else 0f, if (m.glowOn) m.glowR / unit else 0f, if (m.glowOn) max(0f, m.glowAmount) else 0f)
        g.f2(s, "uGlowHalo", if (m.glowOn && m.glowHaloAround > 0) (if (m.glowHaloAround == 2 && m.blobOn) 2f else 1f) else 0f, if (m.glowOn) lgClamp(m.glowHaloAmount) else 0f)
        g.f1(s, "uGlowBlob", lgClamp(m.glowBlob))
        if (m.lightWhite > 0f) g.f4(s, "uLight", m.lightX / unit, m.lightY / unit, m.lightSpan / unit, m.lightWhite) else g.f4(s, "uLight", 0f, 0f, 1f, 0f)
        if (v.near) {
            val count = min(NEAR, m.nearCount)
            g.f1(s, "uNearCount", count.toFloat())
            g.f1(s, "uNearFade", max(0.01f, LgCohesion.lightFade))
            // uNear arrays: names[j] holds NEAR vec4s, one per neighbour. The source packs per neighbour; unpack to per-name arrays.
            for (j in 0 until NEAR_NAMES.size) {
                for (i in 0 until 16) scratch16[i] = 0f
                for (i in 0 until count) for (k in 0 until 4) scratch16[i * 4 + k] = m.near[i * NEAR_VALUES + j * 4 + k]
                g.fa(s, NEAR_NAMES[j], scratch16)
            }
            for (i in 0 until 8) scratch8[i] = 0f
            for (i in 0 until count) { scratch8[i * 2] = m.near[i * NEAR_VALUES + NEAR_VALUES - 2]; scratch8[i * 2 + 1] = m.near[i * NEAR_VALUES + NEAR_VALUES - 1] }
            g.fa(s, "uNearPair", scratch8)
        }
    }
}

/**
 * Sets uniforms on the shared RuntimeShader. A name the program does not have (a variant without blob/near) is skipped, and
 * logged once: a failure here must never take a frame down.
 */
class LgShaderGuard(private val onProblem: (String) -> Unit) {
    private val seen = HashSet<String>()
    private fun note(name: String, e: Exception) { if (seen.add(name)) onProblem("uniform $name: ${e.message}") }
    fun f1(s: RuntimeShader, n: String, a: Float) { try { s.setFloatUniform(n, a) } catch (e: IllegalArgumentException) { note(n, e) } }
    fun f2(s: RuntimeShader, n: String, a: Float, b: Float) { try { s.setFloatUniform(n, a, b) } catch (e: IllegalArgumentException) { note(n, e) } }
    fun f3(s: RuntimeShader, n: String, a: Float, b: Float, c: Float) { try { s.setFloatUniform(n, a, b, c) } catch (e: IllegalArgumentException) { note(n, e) } }
    fun f4(s: RuntimeShader, n: String, a: Float, b: Float, c: Float, d: Float) { try { s.setFloatUniform(n, a, b, c, d) } catch (e: IllegalArgumentException) { note(n, e) } }
    fun fa(s: RuntimeShader, n: String, a: FloatArray) { try { s.setFloatUniform(n, a) } catch (e: IllegalArgumentException) { note(n, e) } }
}
