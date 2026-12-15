package home.sai.ink.lg

import android.graphics.RenderEffect
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The look before the first glass frame and the permanent look where the glass cannot run (API < 33, no capture, a shader
 * that failed to build): the CSS fallback classes of the kit's components in Compose. `fill` over the shape, an optional
 * 1 dp line. (The CSS `backdrop-blur` has no cheap equivalent without the capture.)
 */
class LgFallback(val fill: Color, val border: Color? = null, val borderDp: Float = 1f, val draw: (DrawScope.(LgGlass) -> Unit)? = null) {
    companion object {
        /** glass-button.tsx / glass-button-group.tsx `fallback.clear`: border-black/10 bg-white/60 (dark: border-white/15 bg-white/10). */
        fun clearButton(darkPage: Boolean) = if (darkPage) LgFallback(Color.White.copy(alpha = 0.10f), Color.White.copy(alpha = 0.15f))
        else LgFallback(Color.White.copy(alpha = 0.60f), Color.Black.copy(alpha = 0.10f))
        /** glass-card.tsx `fallback.clear`: bg-white/tint, border transparent (dark: bg-[#282828]/tint, border-white/45). */
        fun card(tint: Float, darkPage: Boolean) = if (darkPage) LgFallback(Color(0xFF282828).copy(alpha = lgClamp(tint)), Color.White.copy(alpha = 0.45f))
        else LgFallback(Color.White.copy(alpha = lgClamp(tint)), null)
        fun tinted(fill: Color) = LgFallback(fill, null)
    }
}

/**
 * Makes this element liquid glass: the kit's GlassLayer. The glass is drawn behind the element's content and bends what
 * the root's [liquidGlassSource] shows behind it. Without a root, without RuntimeShader (API < 33), before the first frame
 * and when the shader failed to compile, the [fallback] look is drawn (the kit's CSS look).
 *
 * @param tint clear glass: how much of the tint covers the backdrop (0 = invisible, 1 = solid) — `tint` of GlassLayer.
 * @param blur clear glass: frost the backdrop with a blur of this size, like CSS blur() (the shader then reads the blurred
 *        picture: the card's optics).
 * @param backdropBlur blur the backdrop beforehand but keep the sharp-bend optics (the badge's "quarter resolution" blur).
 * @param fill tinted glass: its colour (the host's `bg-*` class in the kit).
 * @param swell hover swell and press growth; false keeps the glass still (a card).
 * @param pull hold and drag: the glass follows the pointer a little way (PULL); ignored when not [swell].
 * @param pulse change it and the glass answers once (glass-layer.tsx `pulse`); not on first composition.
 * @param underlay drawn into the glass's own picture between the backdrop and the glass: what the glass bends along with the
 *        page (GlassBadge's tint and flowing text). Coordinates: origin = the host's top-left, in px.
 * @param state the glass's state holder; pass your own to read [LgGlass.darkGlass] / [LgGlass.contentScale] or to drive it.
 */
@Composable
fun Modifier.liquidGlass(
    shape: Shape = RoundedCornerShape(percent = 50),
    material: LgMaterial = LgMaterial.Clear,
    tint: Float = 0.6f,
    blur: Dp = 0.dp,
    backdropBlur: Dp = 0.dp,
    optics: LgOptics? = null,
    fill: Color = Color.White,
    fillBorder: Color? = null,
    live: Boolean = false,
    swell: Boolean = true,
    pull: Boolean = true,
    restHeight: Dp? = null,
    pulse: Any? = null,
    pulseHold: Float? = null,
    enabled: Boolean = true,
    fallback: LgFallback? = null,
    underlay: (DrawScope.(LgGlass) -> Unit)? = null,
    state: LgGlass = remember { LgGlass() },
    /** Phase 2C: the gooey droplet (`apart`/`merged`), see LgLayerExtras.kt. */
    droplet: LgDropletMode = LgDropletMode.None,
    /** Phase 2C: draw the content first and the glass over it (GlassLens: the glass lies over the labels). */
    over: Boolean = false,
    /** Phase 2C: false = no pointer handling of its own (the owner feeds [LgGlass.pointerDown]/[LgGlass.pointerUp]); keeps siblings under it clickable. */
    interactive: Boolean = true,
): Modifier {
    val root = if (LocalLgInSource.current) null else LocalLgRoot.current   // inside the source: no capture of itself, fallback look
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val d = density.density
    val g = state
    g.material = material; g.tint = tint; g.blur = blur.value; g.backdropBlur = backdropBlur.value; g.optics = optics; g.live = live; g.swell = swell && enabled
    g.pull = pull && enabled; g.restHeight = restHeight?.value; g.fill = fill; g.fillBorder = fillBorder; g.pulseHold = pulseHold
    g.disabled = !enabled
    g.root = root
    lgDropletSync(g, droplet)
    if (root != null) g.surface = root.surface
    val look = fallback ?: if (material == LgMaterial.Tinted) LgFallback.tinted(fill) else LgFallback.clearButton(g.surface.luminanceDark())
    val glassLayer = rememberGraphicsLayer()
    val backLayer = rememberGraphicsLayer()

    if (root != null) {
        DisposableEffect(root, g) {
            g.wake = { root.wake(g) }
            if (!root.buttons.contains(g)) root.buttons.add(g)
            onDispose { root.buttons.remove(g); g.wake = null }
        }
    }
    // The first frame draws the fallback; the glass takes over on the next (the kit's data-glass-ready).
    LaunchedEffect(g, root) { g.ready = true; g.invalidate() }
    // Tint, frost and optics are read on every frame: changing them redraws, never rebuilds.
    LaunchedEffect(material, tint, blur, backdropBlur, optics, fill, fillBorder, restHeight, live, enabled, shape) { g.invalidate() }
    var first = remember { booleanArrayOf(true) }
    LaunchedEffect(pulse) { if (first[0]) first[0] = false else g.pulse() }

    return this
        .onGloballyPositioned { c ->
            val p = c.positionInWindow()
            val w = c.size.width / d; val h = c.size.height / d
            val sx = p.x / d + w / 2f; val sy = p.y / d + h / 2f
            var changed = abs(w - g.w) > 0.01f || abs(h - g.h) > 0.01f || abs(sx - g.screenX) > 0.01f || abs(sy - g.screenY) > 0.01f
            g.winX = p.x; g.winY = p.y
            g.screenX = sx; g.screenY = sy
            if (abs(w - g.w) > 0.01f || abs(h - g.h) > 0.01f || g.outline == null) {
                g.w = w; g.h = h
                val o = shape.createOutline(androidx.compose.ui.geometry.Size(c.size.width.toFloat(), c.size.height.toFloat()), layoutDirection, density)
                g.outline = o
                resolveCorners(g, o, d)
                changed = true
            }
            if (changed) g.invalidate()
        }
        .then(if (!interactive) Modifier else Modifier.pointerInput(g) {
            awaitPointerEventScope {
                while (true) {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    val c = e.changes.firstOrNull() ?: continue
                    val xw = (g.winX + c.position.x) / d
                    val yw = (g.winY + c.position.y) / d
                    val mouse = c.type == PointerType.Mouse || c.type == PointerType.Stylus
                    when (e.type) {
                        PointerEventType.Press -> g.pointerDown(xw, yw, mouse)
                        PointerEventType.Move -> g.pointerMove(xw, yw)
                        PointerEventType.Release -> g.pointerUp()
                        PointerEventType.Enter -> if (mouse) g.hoverEnter()
                        PointerEventType.Exit -> if (mouse) g.hoverExit()
                    }
                }
            }
        })
        .drawWithContent {
            g.tick.value // read: a bump redraws this block
            val sx = g.contentScaleX; val sy = g.contentScaleY
            val plain = g.pullX == 0f && g.pullY == 0f && sx == 1f && sy == 1f && g.bendX == 1f && g.bendY == 1f
            if (over) {
                if (plain) drawContent()
                else withTransform({
                    translate(g.pullX * d, g.pullY * d)
                    scale(sx * g.bendX, sy * g.bendY, Offset(size.width / 2f, size.height / 2f))
                }) { this@drawWithContent.drawContent() }
            }
            val drawn = root != null && g.ready && root.hasSource && drawGlass(root, g, glassLayer, backLayer, underlay)
            if (!drawn) drawFallback(g, look)
            if (!over) {
                if (plain) drawContent()
                else withTransform({
                    translate(g.pullX * d, g.pullY * d)
                    scale(sx * g.bendX, sy * g.bendY, Offset(size.width / 2f, size.height / 2f))
                }) { this@drawWithContent.drawContent() }
            }
        }
}

private fun Color.luminanceDark(): Boolean = (0.2126f * red + 0.7152f * green + 0.0722f * blue) <= 0.5f

/** glass-layer.tsx: the glass takes the host's corners; round enough is a pill. Sets cornerDp / per-corner radii (dp). */
internal fun resolveCorners(g: LgGlass, o: Outline, d: Float) {
    g.hasCorners = false
    when (o) {
        is Outline.Rounded -> {
            val r = o.roundRect
            val tl = r.topLeftCornerRadius.x / d; val tr = r.topRightCornerRadius.x / d
            val br = r.bottomRightCornerRadius.x / d; val bl = r.bottomLeftCornerRadius.x / d
            val minSide = min(r.width, r.height) / d
            if (tl >= minSide / 2f - 0.5f) g.cornerDp = -1f
            else {
                g.cornerDp = tl
                // A host whose corners differ keeps each its own.
                if (abs(tr - tl) > 0.01f || abs(br - tl) > 0.01f || abs(bl - tl) > 0.01f) {
                    g.hasCorners = true; g.cornerDps[0] = tl; g.cornerDps[1] = tr; g.cornerDps[2] = br; g.cornerDps[3] = bl
                }
            }
        }
        is Outline.Rectangle -> g.cornerDp = 0f
        else -> g.cornerDp = -1f
    }
}

private fun DrawScope.drawFallback(g: LgGlass, look: LgFallback) {
    val o = g.outline ?: return
    drawOutline(o, look.fill)
    val b = look.border
    look.draw?.invoke(this, g)
    if (b != null) drawOutline(o, b, style = Stroke(width = look.borderDp * density))
}

/**
 * One glass frame: fill the lens, melt into neighbours, record backdrop (+ underlay) into the glass's own layer sized to the
 * canvas (+ the mirror's reach), put the ported shader on it as a RenderEffect, draw it. Returns false when the shader is not
 * available (the caller draws the fallback).
 */
private fun ContentDrawScope.drawGlass(root: LgRoot, g: LgGlass, glassLayer: androidx.compose.ui.graphics.layer.GraphicsLayer, backLayer: androidx.compose.ui.graphics.layer.GraphicsLayer, underlay: (DrawScope.(LgGlass) -> Unit)?): Boolean {
    if (!LgShaderRepo.supported) return false
    val lens = g.lens
    if (!g.fillLens(lens)) { g.lensReady = false; return false }
    g.lensReady = true
    LgCohere.update(g, root.buttons)
    // Droplets / a blob need the +blob programs (phase 2C).
    val blobbed = lens.dropOn || lens.dropCount > 0 || lens.blobOn
    val variant = if (lens.nearCount > 0) (if (blobbed) LgShaders.ALL else LgShaders.NEAR) else (if (blobbed) LgShaders.BLOB else LgShaders.LEAN)
    val shader = LgShaderRepo.get(variant) ?: return false
    val d = density
    val margin = ceil(LgUniforms.mirrorReach(lens) * d)
    val devW = max(2, (lens.width * d).roundToInt())
    val devH = max(2, (lens.height * d).roundToInt())
    val layerW = devW + 2 * margin.toInt()
    val layerH = devH + 2 * margin.toInt()
    // The canvas's top-left in the window, snapped to whole px so the capture is read without resampling.
    val canvasX = g.winX + (lens.left + g.pullX) * d
    val canvasY = g.winY + (lens.top + g.pullY) * d
    val snapX = canvasX.roundToInt().toFloat()
    val snapY = canvasY.roundToInt().toFloat()
    val layerX = snapX - margin
    val layerY = snapY - margin
    val frame = root.frame
    frame.dpr = d; frame.devW = devW.toFloat(); frame.devH = devH.toFloat()
    frame.offX = margin + (canvasX - snapX); frame.offY = margin + (canvasY - snapY)
    frame.layerW = layerW.toFloat(); frame.layerH = layerH.toFloat()
    frame.viewW = root.windowW; frame.viewH = root.windowH
    val size = IntSize(layerW, layerH)
    val sigmaDp = if (g.material == LgMaterial.Clear) max(g.blur, g.backdropBlur) else 0f
    val frost = sigmaDp > 0f
    if (frost) {
        // The frost: the backdrop blurred beforehand (the source gathers 32 mip taps per pixel).
        backLayer.record(size = size) { translate(root.sourceX - layerX, root.sourceY - layerY) { drawLayer(root.layer) } }
        val sigma = sigmaDp * d
        backLayer.renderEffect = BlurEffect(sigma, sigma, TileMode.Clamp)
    }
    glassLayer.record(size = size) {
        if (frost) drawLayer(backLayer)
        else translate(root.sourceX - layerX, root.sourceY - layerY) { drawLayer(root.layer) }
        if (underlay != null) translate(g.winX - layerX, g.winY - layerY) { underlay(g) }
    }
    LgUniforms.apply(shader, variant, lens, frame, LgShaderRepo.guard)
    glassLayer.renderEffect = RenderEffect.createRuntimeShaderEffect(shader, "uBack").asComposeRenderEffect()
    translate(layerX - g.winX, layerY - g.winY) { drawLayer(glassLayer) }
    return true
}
