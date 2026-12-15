package home.sai.ink.lg

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/*
 * glass-gather.ts: the page leans in towards a point, lets go, and a ripple runs out of it.
 * Ported from GlimmScope, the page effect of glimm (glimm.dev, MIT, Noman Ijaz) as the kit does; numbers are the kit's.
 *
 * What is different on Android: the kit moves a picture of the page painted by dom-snapshot on a WebGL2 canvas over the page. Here
 * the picture is a Bitmap of the page (LgSweep captures the root's GraphicsLayer) and the field is one AGSL pass drawn over the page
 * in the root's overlay. The picture shows only where it differs from the page under it (`shown`), exactly as the kit. Lengths are
 * dp (= css px). Gather as a stand-alone toast effect (`gatherPage`) is [LgSweep.gather].
 */
object LgGatherConfig {
    @JvmField var span = 420f
    @JvmField var reach = 1.15f
    @JvmField var inMs = 360f
    @JvmField var release = 220f
    @JvmField var run = 1100f
    @JvmField var ramp = 140f
    @JvmField var ringIn = 120f
    @JvmField var peek = 0.08f
    @JvmField var tight = 28f
    @JvmField var pull = 0.16f
    @JvmField var falloff = 0.45f
    @JvmField var haze = 16f
    @JvmField var crest = 22f
    @JvmField var trough = 8f
    @JvmField var wake = 14f
    @JvmField var split = 2f
}

/** The furthest a lean goes: twice the gather's own. Past 1 the page is drawn in harder than a gather draws it (a blow, before it is let go). */
const val LG_LEAN_DEEPEST = 2f

/** One frame of the field: how far in the page is, how soft the ring around the point is, where the crest is (dp from the point) and how strong. */
class LgGatherFrame(@JvmField var gather: Float = 0f, @JvmField var haze: Float = 0f, @JvmField var front: Float = 0f, @JvmField var ring: Float = 0f)

object LgGather {
    /** glass-gather.ts FRAGMENT in AGSL (see the notes at LgSweep.kt: no mip chain -> `soft` reads boxes as wide as the mip texel; `pow(x, 2)` -> x*x). */
    val SRC = """
uniform shader uPage;
uniform float2 uRes;    // the window, dp
uniform float  uDpr;
uniform float2 uO;      // the point, dp
uniform float  uSpan;
uniform float  uReach;
uniform float  uScale;
uniform float  uGather;
uniform float  uHaze;
uniform float  uFront;
uniform float  uWidth;
uniform float  uRing;
uniform float2 uLean;
uniform float4 uWave;
uniform float  uSplit;
uniform float4 uKeep;
uniform float  uKeepR;

half4 page(float2 p, float lod) {
  // The mip texel of this level: a box that wide around the point (AGSL has no mip chain).
  float w = max(lod, 1.0);
  float2 q = clamp(p, float2(0.0), uRes) * uDpr;
  if (w <= 1.0) return uPage.eval(q);
  float h = 0.5 * w;
  return (uPage.eval(q + float2(-h, -h)) + uPage.eval(q + float2(h, -h)) + uPage.eval(q + float2(-h, h)) + uPage.eval(q + float2(h, h))) * 0.25;
}

half4 soft(float2 p, float r) {
  if (r < 0.4) return page(p, 0.0);
  float lod = max(0.0, r * uDpr / 5.0);
  half4 acc = page(p, lod);
  for (int i = 1; i < 16; i++) {
    float fi = float(i);
    float a = fi * 2.39996;
    acc += page(p + float2(cos(a), sin(a)) * sqrt(fi / 16.0) * r, lod);
  }
  return acc / 16.0;
}

half4 main(float2 fragCoord) {
  float2 px = fragCoord / uDpr;
  float2 d = px - uO;
  float dist = length(d);
  float2 dir = dist > 0.001 ? d / dist : float2(0.0);
  float within = 1.0 - smoothstep(0.6 * uReach, uReach, dist);

  float near = exp(-dist / (uLean.y * uSpan));
  float2 move = d * uGather * uLean.x * near;
  float blur = uHaze * uWave.x * uScale * near * near * smoothstep(48.0, 48.0 + 0.22 * uSpan, dist);

  float u = (dist - uFront) / uWidth;
  float crest = exp(-u * u);
  float tr = (u + 2.6) / 1.4;
  float trough = exp(-(tr * tr));
  move -= dir * (crest * uWave.y - trough * uWave.z) * uRing * uScale;
  float bh = (u * 0.5 + 0.2) / 0.9;
  blur += uWave.w * uScale * uRing * exp(-(bh * bh));

  move *= within;
  blur *= within;

  float shown = smoothstep(0.2, 1.2, length(move) + blur);
  if (uKeep.z > 0.0) {
    float2 q = abs(px - uKeep.xy) - uKeep.zw + uKeepR;
    shown *= smoothstep(-0.5, 0.5, length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - uKeepR);
  }
  if (shown <= 0.0) return half4(0.0);

  float2 sp = px + move;
  half4 col = soft(sp, blur);

  float split = crest * uRing * uSplit * uScale * within;
  if (split > 0.3) {
    float lod = max(0.0, blur * uDpr / 5.0);
    col.r = page(sp + dir * split, lod).r;
    col.b = page(sp - dir * split, lod).b;
  }
  return half4(col.rgb * shown, shown);
}"""

    private var shader: RuntimeShader? = null
    private var failed = false
    private val paint = Paint()

    fun program(): RuntimeShader? {
        if (!LgShaderRepo.supported) return null
        if (shader != null) return shader
        if (failed) return null
        return try { RuntimeShader(SRC).also { shader = it } } catch (e: Throwable) { failed = true; LgShaderRepo.report("lg-shader-compile", "gather: ${e.message}"); null }
    }

    /** The span-dependent numbers of one lean (glass-gather.ts `play`). */
    class Field(@JvmField val point: android.graphics.PointF, @JvmField val span: Float, @JvmField val reach: Float, @JvmField val scale: Float, @JvmField val width: Float, @JvmField val hazeDp: Float)

    fun fieldOf(x: Float, y: Float, span: Float, haze: Float = LgGatherConfig.haze): Field {
        val s = max(120f, span)
        val reach = s * LgGatherConfig.reach
        return Field(android.graphics.PointF(x, y), s, reach, lgClamp(s / 600f, 0.25f, 1f), (0.5f * reach) / kotlin.math.sqrt(LgGatherConfig.tight), haze)
    }

    /**
     * How far from the point a lean can show at all (dp): 0 when it shows nowhere, `reach` when that is not known to be less
     * (glass-gather.ts `shownWithin`): the GPU is not asked for a lean that has only begun.
     */
    fun shownWithin(a: Float, b: Float, l: Float, reach: Float): Float {
        val shows = 0.19f
        fun most(dist: Float) = dist * a * exp(-dist / l) + b * exp((-2f * dist) / l)
        if ((a * l) / Math.E.toFloat() + b * exp(-96f / l) < shows) return 0f
        if (most(reach) >= shows) return reach
        var lo = min(l, reach)
        if (most(lo) < shows) return lo
        var hi = reach
        for (i in 0 until 24) { val mid = (lo + hi) / 2f; if (most(mid) >= shows) lo = mid else hi = mid }
        return hi
    }

    /** Sets every uniform for a frame (used by the draw and by the self-check). */
    fun apply(s: RuntimeShader, f: Field, frame: LgGatherFrame, windowW: Float, windowH: Float, dpr: Float, keepL: Float, keepT: Float, keepR: Float, keepB: Float, keepRadius: Float) {
        val g = LgShaderRepo.guard
        g.f2(s, "uRes", windowW, windowH)
        g.f1(s, "uDpr", dpr)
        g.f2(s, "uO", f.point.x, f.point.y)
        g.f1(s, "uSpan", f.span)
        g.f1(s, "uReach", f.reach)
        g.f1(s, "uScale", f.scale)
        g.f1(s, "uWidth", f.width)
        g.f2(s, "uLean", LgGatherConfig.pull, LgGatherConfig.falloff)
        g.f4(s, "uWave", f.hazeDp, LgGatherConfig.crest, LgGatherConfig.trough, LgGatherConfig.wake)
        g.f1(s, "uSplit", LgGatherConfig.split)
        if (keepR > keepL) {
            g.f4(s, "uKeep", (keepL + keepR) / 2f, (keepT + keepB) / 2f, (keepR - keepL) / 2f, (keepB - keepT) / 2f)
            g.f1(s, "uKeepR", min(min((keepR - keepL) / 2f, (keepB - keepT) / 2f), keepRadius))
        } else { g.f4(s, "uKeep", 0f, 0f, 0f, 0f); g.f1(s, "uKeepR", 0f) }
        g.f1(s, "uGather", frame.gather)
        g.f1(s, "uHaze", frame.haze)
        g.f1(s, "uFront", frame.front)
        g.f1(s, "uRing", frame.ring)
    }

    /** Draws one frame of the field over the page (window px canvas): [page] = the picture of the page. */
    fun draw(scope: DrawScope, page: Bitmap, f: Field, frame: LgGatherFrame, windowW: Float, windowH: Float, dpr: Float,
             keepL: Float = 0f, keepT: Float = 0f, keepR: Float = 0f, keepB: Float = 0f, keepRadius: Float = 0f, bitmapShader: BitmapShader? = null): Boolean {
        val s = program() ?: return false
        val ring = frame.ring
        val far = if (ring > 0f) f.reach else shownWithin(abs(frame.gather) * LgGatherConfig.pull, abs(frame.haze) * f.hazeDp * f.scale, LgGatherConfig.falloff * f.span, f.reach)
        if (far <= 0f) return true
        apply(s, f, frame, windowW, windowH, dpr, keepL, keepT, keepR, keepB, keepRadius)
        val bs = bitmapShader ?: BitmapShader(page, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        s.setInputShader("uPage", bs)
        paint.shader = s
        val l = max(0f, (f.point.x - far - 1f) * dpr); val t = max(0f, (f.point.y - far - 1f) * dpr)
        val r = min(windowW * dpr, (f.point.x + far + 1f) * dpr); val b = min(windowH * dpr, (f.point.y + far + 1f) * dpr)
        scope.drawIntoCanvas { it.nativeCanvas.drawRect(l, t, r, b, paint) }
        return true
    }

    /** glass-gather.ts `gatherPage` timeline: where the page is [t] ms in, [from] how far in the run before it had it. Null = finished. */
    fun gatherFrame(t: Float, from: Float, reach: Float, topOut: FloatArray, out: LgGatherFrame): LgGatherFrame? {
        fun ease(x: Float) = x * x * (3f - 2f * x)
        if (t < LgGatherConfig.inMs) {
            val pull = t / LgGatherConfig.inMs
            topOut[0] = from + (1f - from) * ease(pull) * pull
            out.gather = topOut[0]; out.haze = topOut[0]; out.front = 0f; out.ring = 0f
            return out
        }
        val since = t - LgGatherConfig.inMs
        val k = lgClamp(since / LgGatherConfig.run)
        if (k >= 1f) return null
        val gather = topOut[0] * max(0f, 1f - since / LgGatherConfig.release).pow(2)
        out.gather = gather; out.haze = gather
        out.front = (LgGatherConfig.peek + (1f - LgGatherConfig.peek) * (1f - (1f - k).pow(2.4f))) * reach
        out.ring = (1f - k).pow(1.2f) * ease(lgClamp(since / LgGatherConfig.ramp)) * ease(lgClamp(since / LgGatherConfig.ringIn))
        return out
    }
}
