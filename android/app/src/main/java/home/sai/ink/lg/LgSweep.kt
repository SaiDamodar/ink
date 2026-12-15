package home.sai.ink.lg

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * glass-sweep.ts: a page turns behind a wave of colour. For the one moment a page is asked for something and becomes another (a
 * slide that opens the next step, a button that signs in): the page leans in towards where the wave will come from while the work
 * runs and is struck further in when it is done, a wave of colour crosses the screen, bending and blurring the page as it passes,
 * and the new page is there behind it. A moment, not a habit: one place in an app.
 *
 *   root.sweep.sweepPage(lgSweepFrom(buttonBoundsPx, from, density, root), work, change)   // false: nothing plays, turn the page yourself
 *   root.sweep.pull(target, along, down)                                                   // a slide: the page leans in as it is pulled
 *
 * Ported from glimm (glimm.dev, MIT, Noman Ijaz): the lean and the blow, to the number; the wave that crosses is Jakub Antalik's
 * Distortion Waves (LgWave.kt). Android port, see docs/LIQUID_GLASS_PORT_2C.md:
 *   - the page's pictures are Bitmaps of the root's content (a GraphicsLayer recorded while a sweep is on: `recording`), taken with
 *     `GraphicsLayer.toImageBitmap()`; the browser's View Transition (old page held in front of the new one, cut to what is ahead of
 *     the front) is the overlay: the old picture clipped to the front's polygon (`ahead()`), then the lean, then the wave;
 *   - `change` runs when the blow lands, behind that picture; the new page is pictured a few frames later and the wave starts;
 *   - the band (the kit's no-WebGL2 fallback look) is not ported: without AGSL (API < 33) or under reduced motion nothing plays and
 *     the caller turns the page as it did before.
 */

enum class LgSweepFrom { Top, Bottom, Left, Right, Center }

/** SWEEP's numbers (the ones this port plays: the lean, the blow, the wave). `null` fields of a [LgSweepTune] keep these. */
object LgSweepConfig {
    @JvmField var from = LgSweepFrom.Top
    @JvmField var letGo = 240f
    @JvmField var drag = 0.2f
    @JvmField var dragCurve = 3f
    @JvmField var dragHaze = 1f
    @JvmField var gather = 1500f
    @JvmField var hold = 1.35f
    @JvmField var strike = 1.8f
    @JvmField var snap = 700f
    @JvmField var beat = 0f
    /** The wave's own numbers over the defaults of its type (`SweepWave`): by name, see [LgWaveStyle.put]. */
    @JvmField var wave: Map<String, Float> = emptyMap()
    /** The kit's palette: a + b x cos(2 pi (c x t + d)), a triplet each. */
    val palA = floatArrayOf(0.3868f, 0.4775f, 0.9051f)
    val palB = floatArrayOf(0.3987f, 0.2431f, 0.0931f)
    val palC = floatArrayOf(0.5f, 0.5f, 0.5f)
    val palD = floatArrayOf(0.4333f, 0.0268f, 0.7671f)
}

/** Numbers of `SWEEP` for one turn alone (sweepPage `tune`). */
class LgSweepTune(
    val letGo: Float? = null, val drag: Float? = null, val dragCurve: Float? = null, val dragHaze: Float? = null, val gather: Float? = null,
    val hold: Float? = null, val strike: Float? = null, val snap: Float? = null, val beat: Float? = null, val wave: Map<String, Float>? = null,
)

internal class LgSweepNumbers(t: LgSweepTune?) {
    val letGo = t?.letGo ?: LgSweepConfig.letGo
    val drag = t?.drag ?: LgSweepConfig.drag
    val dragCurve = t?.dragCurve ?: LgSweepConfig.dragCurve
    val dragHaze = t?.dragHaze ?: LgSweepConfig.dragHaze
    val gather = t?.gather ?: LgSweepConfig.gather
    val hold = t?.hold ?: LgSweepConfig.hold
    val strike = t?.strike ?: LgSweepConfig.strike
    val snap = t?.snap ?: LgSweepConfig.snap
    val beat = t?.beat ?: LgSweepConfig.beat
    val wave: Map<String, Float> = (t?.wave ?: LgSweepConfig.wave)
}

/**
 * What a sweep leans towards and leaves from (glass-sweep.ts `sweepOptions`/`sweepFrom`): [at] the point the page leans towards (window px),
 * [keep] what is left as it is (the pressed control's box, window px) with its corner radius, [under] what a ring comes out from under.
 */
data class LgSweepTarget(
    val at: Offset, val keep: Rect?, val keepRadius: Float, val under: Rect?, val span: Float, val above: Float, val from: LgSweepFrom,
)

/**
 * glass-sweep.ts `sweepFrom`: where the sweep comes from and how far its lean reaches, for the control at [control] (window px). The
 * page leans in towards where the band comes from, so that the bend and the light are one thing: for a band from a side, the place on
 * that side of the screen in line with the control; for a ring, the control's middle, or the far end of a slide's track ([ended]),
 * where the slide ended. [under] = what a ring comes out from under (default: the control; a slide's thumb).
 */
fun lgSweepFrom(control: Rect, from: LgSweepFrom, density: Float, root: LgRoot?, ended: Boolean = false, under: Rect? = control, keepRadiusDp: Float = 0f): LgSweepTarget {
    val w = (root?.windowW ?: 1f) * density
    val h = (root?.windowH ?: 1f) * density
    val mid = Offset(if (ended) control.right - control.height / 2f else control.center.x, control.center.y)
    val at = when (from) {
        LgSweepFrom.Top -> Offset(mid.x, 0f)
        LgSweepFrom.Bottom -> Offset(mid.x, h)
        LgSweepFrom.Left -> Offset(0f, mid.y)
        LgSweepFrom.Right -> Offset(w, mid.y)
        LgSweepFrom.Center -> mid
    }
    return LgSweepTarget(at, control, keepRadiusDp * density, under, min(w, h) / density, 0f, from)
}

/**
 * glass-sweep.ts, per root. Draws into the root's overlay ([Modifier.lgSweepLayer]); needs the root to give it the page's
 * GraphicsLayer ([attach]).
 */
class LgSweep(private val root: LgRoot) {
    internal var pageLayer: GraphicsLayer? = null
    private var gc: GraphicsContext? = null
    private var scope: CoroutineScope? = null
    @JvmField val tick = LgTick()
    /** The root's content is being recorded into the page layer (and drawn from it): a picture can be taken. */
    @JvmField var recording = false
    @JvmField var playing = false
    private var play: Play? = null
    private var pulled: Pulled? = null

    fun attach(layer: GraphicsLayer, gc: GraphicsContext, scope: CoroutineScope) { this.pageLayer = layer; this.gc = gc; this.scope = scope }

    /** Whether a sweep can play here and now: AGSL, no reduced motion, nothing playing. */
    fun canSweep() = LgShaderRepo.supported && !root.still && !playing && pageLayer != null && scope != null && root.windowW > 1f

    private class Pulled(val target: LgSweepTarget) {
        var bmp: Bitmap? = null
        var field: LgGather.Field? = null
        var gather = 0f
        var haze = 0f
        var capturing = false
        var shader: BitmapShader? = null
        val frame = LgGatherFrame()
    }

    private fun bump() = tick.bump()

    // ------------------------------------------------------------------------------------------ pictures
    /** A picture of the page as the root draws it now (the layer has to have been recorded: waits two frames). */
    private suspend fun capturePage(): Bitmap? {
        val l = pageLayer ?: return null
        recording = true; bump()
        withFrameNanos { }; withFrameNanos { }
        return try { l.toImageBitmap().asAndroidBitmap() } catch (e: Throwable) { LgShaderRepo.report("lg-sweep", "capture: ${e.message}"); null }
    }

    /** A blurred copy of [src] at half its size (the wave's near and far copies): `sigmaPx` is in src px. */
    private suspend fun blurred(src: Bitmap, sigmaPx: Float): Bitmap? {
        val g = gc ?: return null
        val w = max(1, src.width / 2); val h = max(1, src.height / 2)
        val l = g.createGraphicsLayer()
        return try {
            l.record(androidx.compose.ui.unit.Density(root.density), androidx.compose.ui.unit.LayoutDirection.Ltr, IntSize(w, h)) { scale(0.5f, 0.5f, Offset.Zero) { drawIntoCanvas { it.nativeCanvas.drawBitmap(src, 0f, 0f, null) } } }
            val s = max(0.01f, sigmaPx * 0.5f)
            l.renderEffect = BlurEffect(s, s, TileMode.Clamp)
            l.toImageBitmap().asAndroidBitmap()
        } catch (e: Throwable) { LgShaderRepo.report("lg-sweep", "blur: ${e.message}"); null } finally { g.releaseGraphicsLayer(l) }
    }

    private suspend fun screenOf(src: Bitmap, vw: Float, nearPt: Float, farPt: Float): LgWaveScreen? {
        val pxPerPt = src.width / vw
        val near = blurred(src, nearPt * pxPerPt) ?: return null
        val far = blurred(src, max(farPt, nearPt) * pxPerPt) ?: return null
        return LgWaveScreen(src, near, far)
    }

    // ------------------------------------------------------------------------------------------ pulling
    /**
     * glass-sweep.ts `pullPage`: the page leans in as a slide is pulled, before its sweep: `drag` of the way by the end of the track,
     * back with the thumb when it is let go early. [along] is the thumb's way (0-1), [down] a finger or a key is on the slide.
     * The `sweepPage` that the slide's confirm calls takes the lean from where the slide left it.
     */
    fun pull(target: LgSweepTarget, along: Float, down: Boolean) {
        val sc = scope ?: return
        if (playing) return
        val N = LgSweepNumbers(null)
        var p = pulled
        if (p == null) {
            if (!(along > 0f) || N.drag <= 0f || !canSweep()) return
            p = Pulled(target); pulled = p
        }
        if (!p.capturing && p.bmp == null) {
            p.capturing = true
            sc.launch {
                val bmp = capturePage()
                if (bmp == null || pulled !== p) { if (pulled === p) { pulled = null }; if (pulled == null && !playing) recording = false; bump(); return@launch }
                p.bmp = bmp
                p.field = LgGather.fieldOf(target.at.x / root.density, target.at.y / root.density, target.span)
                p.shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                bump()
            }
        }
        // Let go and back at the start: the page is the page again.
        if (along <= 0f && !down) { drop(p); return }
        val k = along.pow(max(0.05f, N.dragCurve))
        p.gather = N.drag * k
        p.haze = N.dragHaze * k
        p.frame.gather = p.gather; p.frame.haze = p.haze
        bump()
    }

    private fun drop(p: Pulled) {
        if (pulled === p) { pulled = null; if (!playing) recording = false; bump() }
    }

    // ------------------------------------------------------------------------------------------ gather (stand-alone)
    /**
     * glass-gather.ts `gatherPage`: the page around a point leans in for a third of a second, lets go, and one crest runs outwards
     * (what a toast lands with). [at] in window px. Returns false when nothing plays. One at a time.
     */
    fun gather(at: Offset, spanDp: Float = LgGatherConfig.span, keep: Rect? = null, keepRadiusDp: Float = 0f, hazeDp: Float = LgGatherConfig.haze): Boolean {
        val sc = scope ?: return false
        if (!canSweep()) return false
        playing = true
        sc.launch {
            try {
                val bmp = capturePage() ?: return@launch
                val field = LgGather.fieldOf(at.x / root.density, at.y / root.density, spanDp, hazeDp)
                val shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                val top = floatArrayOf(1f)
                val frame = LgGatherFrame()
                var began = 0L
                while (true) {
                    var done = false
                    withFrameNanos { now ->
                        if (began == 0L) began = now
                        val t = (now - began) / 1e6f
                        val f = LgGather.gatherFrame(t, 0f, field.reach, top, frame)
                        if (f == null) done = true else { gOverlay = GatherDraw(bmp, shader, field, frame, keep, keepRadiusDp); bump() }
                    }
                    if (done) break
                }
            } finally { gOverlay = null; playing = false; recording = false; bump() }
        }
        return true
    }

    private class GatherDraw(val bmp: Bitmap, val shader: BitmapShader, val field: LgGather.Field, val frame: LgGatherFrame, val keep: Rect?, val keepRadiusDp: Float)
    private var gOverlay: GatherDraw? = null

    // ------------------------------------------------------------------------------------------ the turn
    private enum class Phase { Waiting, Snap, Turn, Run }

    private class Play(val target: LgSweepTarget, val N: LgSweepNumbers) {
        var phase = Phase.Waiting
        var old: Bitmap? = null
        var oldShader: BitmapShader? = null
        var field: LgGather.Field? = null
        val lean = LgGatherFrame()
        var leanOn = true
        var oldOn = true
        var oldScreen: LgWaveScreen? = null
        var newScreen: LgWaveScreen? = null
        var two = false
        lateinit var style: LgWaveStyle
        val front = LgWaveFront()
        var particles: List<LgWaveParticle> = emptyList()
        var dots = FloatArray(0)
        var dotCount = 0
        var lumps = FloatArray(LG_LUMPS * 3)
        val opts = LgWaveFrameOptions()
        var k = 1f; var vw = 1f; var vh = 1f
        var flipX = false; var flipY = false
        var wave = false
        val aheadPath = Path()
        var aheadOn = false
        var pxW = 1f; var pxH = 1f
    }

    private fun ease(t: Float) = t * t * (3f - 2f * t)
    private fun land(t: Float) = 1f - (1f - t).pow(3)

    /**
     * glass-sweep.ts `sweepPage`: turns the page behind a wave. [work] is what the page waits on (it leans in for as long as this takes,
     * `gather` ms at the least, so that the lean is seen however soon the work is done), [change] turns the page (runs behind the old
     * picture when the blow lands). False when nothing plays (reduced motion, no AGSL, a sweep already on the screen): [change] is not
     * called then. A failed [work] lets the page go by itself (and nothing turns).
     */
    fun sweepPage(target: LgSweepTarget, work: Deferred<*>, change: () -> Unit, colors: List<Color>? = null, tune: LgSweepTune? = null): Boolean {
        val sc = scope ?: return false
        val taken = pulled
        pulled = null
        if (!canSweep() || LgWave.program() == null) { if (taken != null) { recording = false; bump() }; return false }
        val N = LgSweepNumbers(tune)
        playing = true
        val P = Play(target, N)
        play = P
        sc.launch {
            try { playTurn(P, taken, work, change, colors) } finally {
                playing = false; recording = false; play = null; pulled = null; bump()
            }
        }
        return true
    }

    private suspend fun playTurn(P: Play, taken: Pulled?, work: Deferred<*>, change: () -> Unit, colors: List<Color>?) {
        val d = root.density
        val W = root.windowW; val H = root.windowH
        val N = P.N
        val target = P.target
        // The page as it is now: the lean's picture (a slide that pulled it has taken it already).
        val held = taken?.takeIf { it.bmp != null }
        val old = held?.bmp ?: capturePage()
        if (old == null) { work.runCatching { await() }.onSuccess { change() }; return }
        P.old = old
        P.oldShader = held?.shader ?: BitmapShader(old, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        P.pxW = old.width.toFloat(); P.pxH = old.height.toFloat()
        P.field = held?.field ?: LgGather.fieldOf(target.at.x / d, target.at.y / d, target.span)
        val leanFrom = held?.gather ?: 0f
        val hazeFrom = held?.haze ?: 0f

        // The wave of this turn: the kit's goes up from the bottom or across from the left; from the top or the right it is that one in a mirror.
        val ring = target.from == LgSweepFrom.Center
        val type = if (ring) LgWaveType.Center else if (target.from == LgSweepFrom.Left || target.from == LgSweepFrom.Right) LgWaveType.Horizontal else LgWaveType.Vertical
        P.flipX = target.from == LgSweepFrom.Right
        P.flipY = target.from == LgSweepFrom.Top
        val k = lgClamp(sqrt((W * H) / (393f * 852f)), 0.6f, 2.2f)
        P.k = k
        val vw = W / k; val vh = H / k
        P.vw = vw; P.vh = vh
        val style = LgWaveStyle.of(type)
        // AT_ONCE: the wave leaves at once, the page has leaned in and been struck already.
        style.anticipation = 0f; style.pull = 0f; style.inhale = 0f; style.gatherGlow = 0f; style.gatherDots = 0f
        for ((name, v) in N.wave) style.put(name, v)
        style.palette = paletteOf(colors)
        style.cornerRadius = 0f
        // The hairline and the particles grow with the square root of the scale.
        style.hairlineWidth /= sqrt(k)
        style.particleSize /= sqrt(k)
        P.style = style
        val total = lgWaveDuration(style)
        P.particles = lgMakeParticles(style)
        P.dots = FloatArray(P.particles.size * 3)
        val front = P.front
        val px = (if (P.flipX) W - target.at.x / d else target.at.x / d)
        val py = (if (P.flipY) H - target.at.y / d else target.at.y / d)
        val css = if (ring) {
            val u = target.under
            if (u != null && u.width > 0f) LgRectF(u.left / d, u.top / d, u.width / d, u.height / d) else LgRectF(px - 29f * k, py - 29f * k, 58f * k, 58f * k)
        } else if (type == LgWaveType.Horizontal) {
            val long = min(H * 0.5f, 240f * k)
            LgRectF(-20f * k, py - long / 2f, 40f * k, long)
        } else {
            val long = min(W - 48f * k, 345f * k)
            LgRectF(px - long / 2f, H - 20f * k, long, 40f * k)
        }
        // (A ring from under something mirrored: the source's rectangle is mirrored with the screen.)
        if (ring && (P.flipX || P.flipY)) { if (P.flipX) css.x = W - css.x - css.w; if (P.flipY) css.y = H - css.y - css.h }
        val src = LgRectF(css.x / k, css.y / k, css.w / k, css.h / k)
        val release = LG_COVER_ZONE + style.swell + 12f

        var readyAt = 0L
        var snapFrom = 0f
        var runAt = 0L
        var breakFrom = 1f
        var failed = false
        var gather = leanFrom; var haze = hazeFrom
        // The page is given the time it takes to lean in, however soon the work is done.
        val sc = scope!!
        val waiter = sc.launch {
            try {
                work.await()
                delay(N.gather.toLong())
                if (N.beat > 0f) delay(N.beat.toLong())
                readyAt = -1L // read by the frame loop
            } catch (e: Throwable) { failed = true }
        }
        var began = 0L
        // ---- waiting / snap
        loop@ while (true) {
            var turnNow = false
            withFrameNanos { now ->
                if (began == 0L) began = now
                if (failed) return@withFrameNanos
                if (readyAt == -1L) { readyAt = now; snapFrom = gather; P.phase = Phase.Snap }
                val t = (now - began) / 1e6f
                val pull = lgClamp(t / (N.gather + N.beat))
                gather = leanFrom + max(0f, N.hold - leanFrom) * ease(pull) * pull
                haze = hazeFrom
                if (P.phase == Phase.Snap) {
                    val top = max(N.strike, snapFrom)
                    val length = if (top > 0f) N.snap * (1f - snapFrom / top) else 0f
                    val blow = if (length > 0f) lgClamp((now - readyAt) / 1e6f / length) else 1f
                    gather = snapFrom + (top - snapFrom) * land(blow)
                    haze = hazeFrom + (1f - hazeFrom) * ease(blow)
                    if (blow >= 1f) turnNow = true
                }
                P.lean.gather = gather; P.lean.haze = haze
                bump()
            }
            if (failed) return   // the work failed: the page is let go and nothing turns
            if (turnNow) break@loop
        }
        waiter.cancel()
        // ---- turn: the page under the lean is about to be another page: its picture stays as it is.
        P.phase = Phase.Turn
        val os = screenOf(old, vw, LgWave.NEAR, style.blur)
        if (os == null) { change(); return }
        P.oldScreen = os
        change()
        // The new page is there, under the picture of the old one: its own picture is taken now (a few frames for the change to be laid out).
        withFrameNanos { }
        val fresh = capturePage()
        val newScreen = if (fresh != null) screenOf(fresh, vw, LgWave.NEAR, style.blur) else null
        P.newScreen = newScreen
        P.two = newScreen != null
        // ---- run
        P.wave = true
        P.phase = Phase.Run
        breakFrom = gather
        runAt = 0L
        while (true) {
            var done = false
            withFrameNanos { now ->
                if (runAt == 0L) runAt = now
                val since = (now - runAt) / 1e6f
                val p = lgClamp(since / (total * 1000f))
                // The wave leaves and the page is let go: what the blow drew in springs back as the front opens.
                val go = max(0f, 1f - since / max(1f, N.letGo)).pow(2)
                gather = breakFrom * go
                haze = min(1f, breakFrom) * go
                if (p >= 1f) { done = true; return@withFrameNanos }
                lgWaveFront(p, src, vw, vh, style, null, front)
                // Nothing of the old page is left on the screen: the old picture goes, and the lean with it.
                if (front.hasCleared) { P.oldOn = false; P.leanOn = false }
                else if (P.oldOn) buildAhead(P, W, H, d)
                P.lean.gather = gather; P.lean.haze = haze
                var count = 0
                val spot = LgSpot()
                for (particle in P.particles) {
                    lgParticleAt(particle, front, src, style, spot)
                    if (spot.a <= 0.002f) continue
                    P.dots[count * 3] = spot.x; P.dots[count * 3 + 1] = spot.y
                    P.dots[count * 3 + 2] = kotlin.math.floor(particle.size * 10f) + min(spot.a, 0.999f)
                    count++
                }
                P.dotCount = count
                P.lumps = lgRimLumps(p * total, vw, vh, 0f, style.rimPulse)
                P.opts.gain = 1f; P.opts.round = true; P.opts.floor = 0f; P.opts.same = !P.two; P.opts.release = if (P.two) release else 0f
                bump()
            }
            if (done) break
        }
    }

    /** `ahead()`: what is still ahead of the wave, as a polygon of the screen (evenodd): the screen, with a hole a little behind the front. */
    private fun buildAhead(P: Play, W: Float, H: Float, d: Float) {
        val front = P.front
        val l = front.radius - LG_COVER_ZONE
        val path = P.aheadPath
        path.reset()
        if (l <= 0f) { P.aheadOn = false; return }
        P.aheadOn = true
        path.fillType = PathFillType.EvenOdd
        val s = d
        path.moveTo(-0.02f * W * s, -0.02f * H * s); path.lineTo(1.02f * W * s, -0.02f * H * s); path.lineTo(1.02f * W * s, 1.02f * H * s); path.lineTo(-0.02f * W * s, 1.02f * H * s); path.close()
        val cs = cos(front.tilt); val sn = sin(front.tilt)
        for (i in 0..56) {
            val turn = (i / 56f) * Math.PI.toFloat() * 2f
            // The front's own shape: a circle, or one drawn out along the edge it left (its spine) and squashed.
            val qx = ((if (cos(turn) >= 0f) front.spine else -front.spine) + l * cos(turn)) / front.squash
            val qy = l * sin(turn)
            val x = (front.ox + cs * qx - sn * qy) * P.k * s
            val y = (front.oy + sn * qx + cs * qy) * P.k * s
            val fx = if (P.flipX) W * s - x else x
            val fy = if (P.flipY) H * s - y else y
            if (i == 0) path.moveTo(fx, fy) else path.lineTo(fx, fy)
        }
        path.close()
    }

    private fun paletteOf(colors: List<Color>?): LgWavePalette {
        fun rgb255(c: Color) = floatArrayOf(c.red * 255f, c.green * 255f, c.blue * 255f)
        fun blend(a: FloatArray, b: FloatArray, t: Float) = floatArrayOf(a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t)
        if (!colors.isNullOrEmpty()) {
            val deep = rgb255(colors[0 % colors.size]); val vivid = rgb255(colors[1 % colors.size]); val light = rgb255(colors[2 % colors.size]); val pale = rgb255(colors[3 % colors.size])
            return LgWavePalette(listOf(vivid, light, deep, pale, vivid, blend(light, pale, 0.5f), blend(vivid, deep, 0.5f)), pale, deep)
        }
        fun at(t: Float): FloatArray = FloatArray(3) { i ->
            lgClamp(LgSweepConfig.palA[i] + LgSweepConfig.palB[i] * cos(2f * Math.PI.toFloat() * (LgSweepConfig.palC[i] * t + LgSweepConfig.palD[i]))) * 255f
        }
        return LgWavePalette((0 until 7).map { at(it / 7f) }, blend(at(0.2f), floatArrayOf(255f, 255f, 255f), 0.45f), blend(at(0.7f), floatArrayOf(0f, 0f, 0f), 0.3f))
    }

    // ------------------------------------------------------------------------------------------ overlay
    /** Draws the sweep over the root's content (window px canvas). */
    fun drawOverlay(scope: DrawScope) {
        val d = root.density
        val W = root.windowW; val H = root.windowH
        val g = gOverlay
        if (g != null) {
            val keep = g.keep
            LgGather.draw(scope, g.bmp, g.field, g.frame, W, H, d, (keep?.left ?: 0f) / d, (keep?.top ?: 0f) / d, (keep?.right ?: 0f) / d, (keep?.bottom ?: 0f) / d, g.keepRadiusDp, g.shader)
            return
        }
        val p = pulled
        if (p != null && p.bmp != null && p.field != null && play == null) {
            val keep = p.target.keep
            LgGather.draw(scope, p.bmp!!, p.field!!, p.frame, W, H, d, (keep?.left ?: 0f) / d, (keep?.top ?: 0f) / d, (keep?.right ?: 0f) / d, (keep?.bottom ?: 0f) / d, p.target.keepRadius / d, p.shader)
            return
        }
        val P = play ?: return
        val old = P.old ?: return
        val field = P.field ?: return
        val keep = P.target.keep
        val kl = (keep?.left ?: 0f) / d; val kt = (keep?.top ?: 0f) / d; val kr = (keep?.right ?: 0f) / d; val kb = (keep?.bottom ?: 0f) / d
        when (P.phase) {
            Phase.Waiting, Phase.Snap -> LgGather.draw(scope, old, field, P.lean, W, H, d, kl, kt, kr, kb, P.target.keepRadius / d, P.oldShader)
            Phase.Turn, Phase.Run -> {
                if (P.oldOn) {
                    // The old picture stays in front of the new page, cut to what is ahead of the wave; the lean on it.
                    val draw: DrawScope.() -> Unit = {
                        drawIntoCanvas { it.nativeCanvas.drawBitmap(old, 0f, 0f, null) }
                        if (P.leanOn) LgGather.draw(this, old, field, P.lean, W, H, d, kl, kt, kr, kb, P.target.keepRadius / d, P.oldShader)
                    }
                    if (P.phase == Phase.Run && P.aheadOn) scope.clipPath(P.aheadPath) { draw() } else scope.draw()
                }
                if (P.phase == Phase.Run) {
                    val sc = P.oldScreen ?: return
                    LgWave.draw(scope, sc, P.newScreen, P.front, P.style, P.lumps, P.dots, P.dotCount, Offset(P.vw, P.vh), P.pxW, P.pxH, P.flipX, P.flipY, P.opts)
                }
            }
        }
    }
}

/**
 * The sweep's layer of the root: while a sweep is on, the root's content is recorded into the page layer (and drawn from it) so a
 * picture of the page can be taken; the sweep's overlay (lean, old picture, wave) is drawn over everything after the content.
 * Put last in the root's modifier chain (LiquidGlassRoot does).
 */
fun Modifier.lgSweepLayer(root: LgRoot): Modifier = this.drawWithContent {
    val sw = root.sweep
    sw.tick.value
    val layer = sw.pageLayer
    if (sw.recording && layer != null) {
        layer.record { this@drawWithContent.drawContent() }
        drawLayer(layer)
    } else drawContent()
    sw.drawOverlay(this)
}

/** Shaders of this phase (the self-check builds them and sets every uniform). */
object LgMotionShaders {
    /** name, source, a function that sets every uniform the Kotlin side writes (the children excluded). */
    fun all(): List<Triple<String, String, (RuntimeShader) -> Unit>> = listOf(
        Triple("gather", LgGather.SRC) { s ->
            LgGather.apply(s, LgGather.fieldOf(100f, 100f, 420f), LgGatherFrame(), 400f, 300f, 2f, 0f, 0f, 10f, 10f, 4f)
        },
        Triple("wave", LgWave.SRC) { s ->
            val st = LgWaveStyle.of(LgWaveType.Vertical)
            LgWave.apply(s, LgWaveFront(), st, FloatArray(LG_LUMPS * 3), Offset(393f, 852f), 786f, 1704f, LgWaveFrameOptions(), false)
        },
    )
}
