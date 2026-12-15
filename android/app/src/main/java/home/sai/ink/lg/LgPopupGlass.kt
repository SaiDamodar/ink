package home.sai.ink.lg

import android.graphics.BlurMaskFilter
import android.graphics.RenderEffect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * glass-popup.tsx's two canvases (the control's and the surface's) drawn as ONE shape in the overlay: the lens the source's
 * `lensFor` / `single` / `alone` produce, filled for this frame, and the engine's glass drawn with it. The capture is laid out
 * twice side by side in the glass layer (sharp | blurred) so the control's glass reads the sharp page and the surface's frost
 * the blurred one, as the kit's body and blob do (uFrostDx).
 */

internal const val POPUP_PAD = 28f
internal const val POPUP_PAD_BOTTOM = 56f
internal const val TRIGGER_PAD = 16f

/** The popup's scratch state for drawing: its two layers, its lenses and canvas boxes. One per popup, nothing allocates per frame. */
internal class LgPopupPainter(@JvmField val glass: GraphicsLayer, @JvmField val back: GraphicsLayer) {
    @JvmField val lens = LgLens()
    @JvmField val box = FloatArray(4)
    @JvmField val frame = LgFrame()
}

private fun lgRgb(c: FloatArray, r: Float, g: Float, b: Float) { c[0] = r; c[1] = g; c[2] = b }

/**
 * glass-popup.tsx `lensFor`: the lens common to every pass. `card`: 0 draws the control's glass, 1 the surface alone.
 * Box: left, top, width, height in window dp; the body (cx, cy, hx, hy, r) in window dp.
 */
private fun lensFor(m: LgLens, mo: LgPopupMotion, L: Float, T: Float, W: Float, H: Float, card: Float, cx: Float, cy: Float, hx: Float, hy: Float, radius: Float) {
    val t = mo.tOpen
    m.reset()
    m.width = W; m.height = H; m.left = 0f; m.top = 0f
    // A swollen control's bevel and shadow swell with it.
    m.unit = (mo.aH * mo.sc) / LG_DESIGN_HEIGHT
    m.cx = cx - L; m.cy = cy - T; m.hx = hx; m.hy = hy
    m.radius = radius
    m.bodyX = 0f
    m.bevel = LG_DESIGN_HEIGHT * 0.42f
    m.shadow = 0.12f * lgLerp(0.55f, 1f, t)
    m.shadowSoftness = 34f * lgLerp(0.6f, 1f, t)
    m.shadowOffset = 22f * lgLerp(0.5f, 1f, t)
    // The engine scales the shadow with `strength`, so both leave together as the card arrives.
    m.strength = 1f - card
    m.tBendCurve = lgLerp(1.6f, LgSurface.BEND_CURVE, card)
    m.tBendDepth = lgLerp(1f, LgSurface.BEND_DEPTH, card)
    m.tSaturation = lgLerp(1f, LgSurface.SATURATION, card)
    m.tFrostEdge = LgSurface.FROST_EDGE
    m.tFresnel = 1f - card
    for (i in 0 until 3) m.color[i] = lgLerp(mo.tintC[i], mo.cardTintC[i], card)
    if (card > 0f) {
        m.hasBorder = true
        val k = if (mo.lightTone) 0f else 1f
        lgRgb(m.border, k, k, k)
        m.borderAlpha = card * (if (mo.lightTone) LgSurface.LINE_ALPHA else LgSurface.LINE_DARK)
        m.borderWidth = LgSurface.LINE_WIDTH
    }
    for (i in 0 until 3) m.surface[i] = mo.surface[i]
    m.edgeClear = 0.2f
    m.cursorLight = card < 0.5f
    m.refractionOn = true
    m.refract = 44f; m.magnify = 0f
    m.dispersion = lgLerp(0.12f, 0f, card)
    m.blurCenter = 0.35f; m.blurEdge = 2.2f
    m.frost = lgLerp(mo.cover, mo.cardCover, card)
    m.blur = LgSurface.BLUR * card
    m.blurMix = LgSurface.FROST_MIX
}

/** The surface's own glass as the blob's material (`surfaceGlass()`). */
private fun blobInto(m: LgLens, mo: LgPopupMotion) {
    m.blobOn = true
    m.blobX = mo.blobX; m.blobY = mo.blobY; m.blobHx = mo.blobHx; m.blobHy = mo.blobHy; m.blobR = mo.blobR; m.blobK = mo.blobK
    m.blobNeckX = 0f; m.blobNeckW = mo.neckW
    m.blobFadeAmount = mo.fadeAmount; m.blobFadeReach = mo.fadeReach
    m.blobMaterial = true
    m.blobFrost = mo.cardCover; m.blobBlur = LgSurface.BLUR
    m.blobBendCurve = LgSurface.BEND_CURVE; m.blobBendDepth = LgSurface.BEND_DEPTH
    m.blobBorderAlpha = if (mo.lightTone) LgSurface.LINE_ALPHA else LgSurface.LINE_DARK
    m.blobBorderWidth = LgSurface.LINE_WIDTH
    m.blobHasColor = true
    for (i in 0 until 3) m.blobColor[i] = mo.cardTintC[i]
    m.blobSaturation = LgSurface.SATURATION
    m.blobBorderShade = if (mo.lightTone) 0f else 1f
}

private fun glowInto(m: LgLens, mo: LgPopupMotion, dx: Float, dy: Float, halo: Int, haloAmount: Float) {
    if (!mo.litOn) { m.glowOn = false; return }
    m.glowOn = true
    m.glowX = mo.litX - dx; m.glowY = mo.litY - dy; m.glowR = mo.litR; m.glowAmount = mo.litAmount; m.glowBlob = mo.litBlob
    m.glowHaloAround = halo; m.glowHaloAmount = haloAmount
}

private fun reflectionInto(m: LgLens, mo: LgPopupMotion) { m.reflectionOn = true; m.reflectionHeight = mo.aH }

/** How many passes this frame draws (see [fillPass]). */
internal fun LgPopupMotion.passCount(): Int =
    if (!hasPanel || !hasBlob) 1 else if (!morphs && !grows && parted) 2 else 1

/**
 * Fills pass [i]'s lens and its canvas box. The kit's rules: stretch: one lens (the control and the surface melted at the neck);
 * once the neck has let go, two (the control alone, the surface alone). Morph: the control with the surface laid over it, then
 * the surface alone once the card has taken over. Grow: one shape, the control's outline growing into the surface's.
 */
internal fun fillPass(p: LgPopupPainter, mo: LgPopupMotion, i: Int): Boolean {
    val m = p.lens
    val b = p.box
    val hasC = mo.hasPanel && mo.hasBlob
    val aR = mo.aL + mo.aW; val aB = mo.aT + mo.aH
    val carried = if (mo.morphs) (if (mo.from == LgPopupFrom.Bottom) -1f else 1f) * LgMorphTune.drop else 0f
    val thrownUp = if (mo.morphs) ceil((LgMorphTune.throwPx * LgMorphTune.kick) / (sqrt2(max(LgMorphTune.weight, 0.1f)) * max(LgMorphTune.swingSpeed, 1f))) + 2f else 0f
    // The pull makes the control longer one way: room for the longest it can be.
    val longX = 12f
    val longY = 12f
    fun controlBox() {
        b[0] = floor(mo.aL - TRIGGER_PAD - longX)
        b[1] = floor(mo.aT - TRIGGER_PAD - thrownUp - longY)
        b[2] = ceil(mo.aW + 2f * (TRIGGER_PAD + longX)) + 1f
        b[3] = ceil(mo.aH * 1.8f + 2f * (TRIGGER_PAD + longY) + thrownUp) + 1f
    }
    fun unionBox() {
        val l = floor(min(mo.aL, mo.cL) - POPUP_PAD) - 8f
        val t = floor(min(mo.aT, mo.cT) - POPUP_PAD - max(carried, 0f) - thrownUp)
        b[0] = l; b[1] = t
        b[2] = ceil(max(aR, mo.cL + mo.cW) + POPUP_PAD + 8f - l)
        b[3] = ceil(max(aB, mo.cT + mo.cH) + POPUP_PAD_BOTTOM + max(-carried, 0f) + thrownUp - t)
    }
    if (!hasC) {
        controlBox()
        lensFor(m, mo, b[0], b[1], b[2], b[3], 0f, mo.bCx, mo.bCy, mo.bHx, mo.bHy, 999f)
        glowInto(m, mo, 0f, 0f, 0, 0f)
        reflectionInto(m, mo)
        return true
    }
    if (mo.grows) {
        unionBox()
        // A growing shape is the whole lens: no control beside it, and the light seen from its own centre.
        lensFor(m, mo, b[0], b[1], b[2], b[3], mo.card, mo.gCx, mo.gCy, mo.gHx, mo.gHy, mo.gR)
        glowInto(m, mo, mo.blobX, mo.blobY, 0, 0f)
        if (!mo.parted) reflectionInto(m, mo)
        return true
    }
    if (mo.morphs) {
        unionBox()
        if (mo.parted) {
            // The card alone: it carries the whole body.
            lensFor(m, mo, b[0], b[1], b[2], b[3], 1f, mo.bCx + mo.blobX, mo.bCy + mo.blobY, mo.blobHx, mo.blobHy, mo.blobR)
            if (mo.litOn && mo.litBlob > 0f) glowInto(m, mo, mo.blobX, mo.blobY, 1, mo.sticks * mo.litSpill) else m.glowOn = false
        } else {
            lensFor(m, mo, b[0], b[1], b[2], b[3], mo.card, mo.bCx, mo.bCy, mo.bHx, mo.bHy, 999f)
            blobInto(m, mo)
            glowInto(m, mo, 0f, 0f, if (mo.litOn && mo.litBlob > 0f) 2 else 0, mo.sticks * mo.litSpill)
            reflectionInto(m, mo)
        }
        return true
    }
    // stretch
    if (mo.parted) {
        if (i == 0) {
            controlBox()
            lensFor(m, mo, b[0], b[1], b[2], b[3], 0f, mo.bCx, mo.bCy, mo.bHx, mo.bHy, 999f)
            glowInto(m, mo, 0f, 0f, 0, 0f)
            reflectionInto(m, mo)
        } else {
            unionBox()
            lensFor(m, mo, b[0], b[1], b[2], b[3], 1f, mo.bCx + mo.blobX, mo.bCy + mo.blobY, mo.blobHx, mo.blobHy, mo.blobR)
            if (mo.litOn && mo.litBlob > 0f) glowInto(m, mo, mo.blobX, mo.blobY, 1, mo.sticks * mo.litSpill) else m.glowOn = false
        }
        return true
    }
    unionBox()
    lensFor(m, mo, b[0], b[1], b[2], b[3], 0f, mo.bCx, mo.bCy, mo.bHx, mo.bHy, 999f)
    blobInto(m, mo)
    glowInto(m, mo, 0f, 0f, if (mo.litOn && mo.litBlob > 0f) 2 else 0, mo.sticks * mo.litSpill)
    reflectionInto(m, mo)
    return true
}

private fun sqrt2(v: Float) = kotlin.math.sqrt(v)

/**
 * One glass frame of one pass: record the capture (sharp, and blurred beside it when the lens frosts), put the ported shader on
 * the layer as a RenderEffect and draw it at the canvas. The same steps as LgModifier's `drawGlass`, with the blob variant.
 * [originX]/[originY]: the draw scope's top-left in the window (px).
 */
internal fun DrawScope.drawPopupLens(root: LgRoot, p: LgPopupPainter, originX: Float, originY: Float): Boolean {
    val variant = LgShaders.BLOB
    val shader = LgShaderRepo.get(variant) ?: return false
    val lens = p.lens
    val d = density
    val margin = ceil(LgUniforms.mirrorReach(lens) * d).toInt()
    val devW = max(2, (lens.width * d).roundToInt())
    val devH = max(2, (lens.height * d).roundToInt())
    val layerW = devW + 2 * margin
    val layerH = devH + 2 * margin
    val canvasX = p.box[0] * d
    val canvasY = p.box[1] * d
    val snapX = canvasX.roundToInt().toFloat()
    val snapY = canvasY.roundToInt().toFloat()
    val layerX = snapX - margin
    val layerY = snapY - margin
    val f = p.frame
    f.dpr = d; f.devW = devW.toFloat(); f.devH = devH.toFloat()
    f.offX = margin + (canvasX - snapX); f.offY = margin + (canvasY - snapY)
    f.layerW = layerW.toFloat(); f.layerH = layerH.toFloat()
    f.viewW = root.windowW; f.viewH = root.windowH
    val frost = lens.frost > 0f && (lens.blur > 0f || lens.blobOn && lens.blobMaterial && lens.blobBlur > 0f)
    val sigma = LgSurface.BLUR * d
    if (frost) {
        p.back.record(size = IntSize(layerW, layerH)) { translate(root.sourceX - layerX, root.sourceY - layerY) { drawLayer(root.layer) } }
        p.back.renderEffect = BlurEffect(sigma, sigma, TileMode.Clamp)
    }
    p.glass.record(size = IntSize(if (frost) layerW * 2 else layerW, layerH)) {
        translate(root.sourceX - layerX, root.sourceY - layerY) { drawLayer(root.layer) }
        if (frost) translate(layerW.toFloat(), 0f) { drawLayer(p.back) }
    }
    lens.frostDx = if (frost) layerW.toFloat() else 0f
    LgUniforms.apply(shader, variant, lens, f, LgShaderRepo.guard)
    p.glass.renderEffect = RenderEffect.createRuntimeShaderEffect(shader, "uBack").asComposeRenderEffect()
    translate(layerX - originX, layerY - originY) { drawLayer(p.glass) }
    return true
}

// ===================================================================================================== shadow

private val shadowPaint = android.graphics.Paint().apply { isAntiAlias = true }
private val shadowPath = Path()

/**
 * A CSS box-shadow of a rounded box, drawn outside it only (an outer shadow never paints inside its own box):
 * `0 dy blur rgb(0 0 0 / alpha)`. A CSS blur radius B is a gaussian of B / 2. Window dp box, drawn relative to the origin px.
 */
internal fun DrawScope.softShadow(cx: Float, cy: Float, hx: Float, hy: Float, r: Float, dy: Float, blur: Float, alpha: Float, originX: Float, originY: Float) {
    if (alpha <= 0.002f || hx <= 0.5f || hy <= 0.5f) return
    val d = density
    val rr = min(r, min(hx, hy))
    shadowPath.reset()
    shadowPath.addRoundRect(RoundRect(left = (cx - hx) * d - originX, top = (cy - hy) * d - originY, right = (cx + hx) * d - originX, bottom = (cy + hy) * d - originY, cornerRadius = CornerRadius(rr * d)))
    shadowPaint.color = android.graphics.Color.argb((alpha.coerceIn(0f, 1f) * 255f).roundToInt(), 0, 0, 0)
    shadowPaint.maskFilter = BlurMaskFilter(max(blur / 2f * d, 0.5f), BlurMaskFilter.Blur.NORMAL)
    clipPath(shadowPath, androidx.compose.ui.graphics.ClipOp.Difference) {
        drawIntoCanvas { c ->
            c.nativeCanvas.save(); c.nativeCanvas.translate(0f, dy * d)
            c.nativeCanvas.drawPath(shadowPath.asAndroidPath(), shadowPaint)
            c.nativeCanvas.restore()
        }
    }
}

/** The CSS card shadow of a popup surface (`data-glass-card-shadow`): 0 20px 48px / .105 and 0 3px 10px / .045, dark glass 0 22px 55px / .34. */
internal fun DrawScope.surfaceShadow(mo: LgPopupMotion, originX: Float, originY: Float) {
    if (!mo.hasBlob) return
    val cx = mo.bCx + mo.blobX; val cy = mo.bCy + mo.blobY
    val o = mo.sticks
    if (mo.lightTone) {
        softShadow(cx, cy, mo.blobHx, mo.blobHy, mo.blobR, 20f, 48f, 0.105f * o, originX, originY)
        softShadow(cx, cy, mo.blobHx, mo.blobHy, mo.blobR, 3f, 10f, 0.045f * o, originX, originY)
    } else softShadow(cx, cy, mo.blobHx, mo.blobHy, mo.blobR, 22f, 55f, 0.34f * o, originX, originY)
}

/** Without a shader (API < 33, or it failed to build): a plain frosted panel (data-glass-off): white 86% / #171717 86%, a 1 px line. */
internal fun DrawScope.drawPopupFallback(mo: LgPopupMotion, originX: Float, originY: Float) {
    if (!mo.hasBlob && !mo.hasPanel) return
    val d = density
    val cx: Float; val cy: Float; val hx: Float; val hy: Float; val r: Float
    if (mo.hasBlob) { cx = mo.bCx + mo.blobX; cy = mo.bCy + mo.blobY; hx = mo.blobHx; hy = mo.blobHy; r = mo.blobR }
    else { cx = mo.cL + mo.cW / 2f; cy = mo.cT + mo.cH / 2f; hx = mo.cW / 2f; hy = mo.cH / 2f; r = mo.panelRadius }
    val fill = if (mo.lightTone) Color(1f, 1f, 1f, 0.86f) else Color(23 / 255f, 23 / 255f, 23 / 255f, 0.86f)
    val line = if (mo.lightTone) Color(0f, 0f, 0f, 0.1f) else Color(1f, 1f, 1f, 0.14f)
    val tl = Offset((cx - hx) * d - originX, (cy - hy) * d - originY)
    val sz = Size(hx * 2f * d, hy * 2f * d)
    val cr = CornerRadius(min(r, min(hx, hy)) * d)
    drawRoundRect(fill, tl, sz, cr)
    drawRoundRect(line, tl, sz, cr, style = Stroke(d))
}
