package home.sai.ink

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Region
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import android.widget.OverScroller
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.brush.Brush
import androidx.ink.brush.InputToolType
import androidx.ink.brush.StockBrushes
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInput
import androidx.input.motionprediction.MotionEventPredictor
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private const val SURROUND = 0xFF202020.toInt()

/** A flat nib held at 45°: thin along the nib, broad across it — the width comes from stroke direction. */
@OptIn(androidx.ink.brush.ExperimentalInkCustomBrushApi::class)
private val calligraphyNib by lazy {
    androidx.ink.brush.BrushFamily(
        androidx.ink.brush.BrushTip(1f, 0.22f, 0.3f, 0f, 0f, 45f, 0f, 0L, emptyList()),
        androidx.ink.brush.BrushPaint(emptyList(), emptyList()), "ink:calligraphy",
    )
}

/** Brush for a stroke. Stroke coordinates are page units, so sizes are page units too. */
const val HL_ALPHA = 0x70

/** hlOpacity pref (1-100%) -> the alpha byte it's drawn with. */
fun hlAlpha(pct: Int) = (pct.coerceIn(1, 100) * 255 / 100).coerceIn(1, 255)
/** New highlighter strokes bake their chosen opacity into `c` as #aarrggbb (StrokeData.c already accepts an
 *  ARGB hex string; Color.parseColor takes both). Strokes saved before this existed stay plain #rrggbb and
 *  fall back to the old flat HL_ALPHA default in [strokeAlpha] — never retroactively recoloured. */
fun withHlAlpha(rgbHex: String, pct: Int) = "#%02x%s".format(hlAlpha(pct), rgbHex.removePrefix("#"))
fun strokeAlpha(c: String) = if (c.length == 9) c.substring(1, 3).toInt(16) else HL_ALPHA

/** "Dark pages" on a PDF note (paper colour dark): the textbook reads white-on-black like his other notes. */
val INVERT = android.graphics.ColorMatrixColorFilter(floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f))

/** Stored highlighter strokes are opaque and get their see-through at draw time, in one layer (drawInk). */
fun brushFor(t: String, pk: String?, colour: String, w: Float, opaqueHl: Boolean = false, alpha: Int = HL_ALPHA): Brush {
    val c = parseColour(colour)
    return when {
        t == "hl" -> Brush.createWithColorIntArgb(StockBrushes.highlighter(), ((if (opaqueHl) 0xff else alpha) shl 24) or (c and 0xffffff), w, 0.1f)
        pk == "ball" -> Brush.createWithColorIntArgb(StockBrushes.marker(), c or (0xff shl 24), w, 0.1f)
        pk == "cal" -> Brush.createWithColorIntArgb(calligraphyNib, c or (0xff shl 24), w * 2.6f, 0.1f)
        pk == "pencil" -> Brush.createWithColorIntArgb(StockBrushes.pressurePen(), (c and 0xffffff) or (0xb0 shl 24), w * 1.1f, 0.1f)   // ponytail: translucent graphite, no grain texture (needs bitmap texture layers)
        pk == "oil" -> Brush.createWithColorIntArgb(StockBrushes.marker(), (c and 0xffffff) or (0xe8 shl 24), w * 2.4f, 0.1f)          // ponytail: broad soft marker tip, no bristle texture
        else -> Brush.createWithColorIntArgb(StockBrushes.pressurePen(), c or (0xff shl 24), w * 1.4f, 0.1f)
    }
}

/** Pressure curve (Natural pen): 0 soft p^0.5, 1 linear, 2 firm p^2. Applied to live events, so the stored pts[2] is already remapped. */
fun curvePressure(p: Float, c: Int) = when (c) { 0 -> Math.sqrt(p.toDouble()).toFloat(); 2 -> p * p; else -> p }

/** [e] (pointer [idx] only) with every pressure sample, history included, remapped through the curve; [e] itself when the curve is linear. */
fun curvedEvent(e: MotionEvent, idx: Int, c: Int): MotionEvent {
    if (c == 1) return e
    val props = arrayOf(MotionEvent.PointerProperties().apply { id = e.getPointerId(idx); toolType = e.getToolType(idx) })
    fun coords(h: Int) = arrayOf(MotionEvent.PointerCoords().apply {
        val hist = h >= 0; x = if (hist) e.getHistoricalX(idx, h) else e.getX(idx); y = if (hist) e.getHistoricalY(idx, h) else e.getY(idx)
        val pr = if (hist) e.getHistoricalPressure(idx, h) else e.getPressure(idx)
        pressure = curvePressure(pr.coerceIn(0f, 1f), c); size = if (hist) e.getHistoricalSize(idx, h) else e.getSize(idx)
        setAxisValue(MotionEvent.AXIS_ORIENTATION, if (hist) e.getHistoricalOrientation(idx, h) else e.getOrientation(idx))
        setAxisValue(MotionEvent.AXIS_TILT, if (hist) e.getHistoricalAxisValue(MotionEvent.AXIS_TILT, idx, h) else e.getAxisValue(MotionEvent.AXIS_TILT, idx))
    })
    val ev = MotionEvent.obtain(e.downTime, if (e.historySize > 0) e.getHistoricalEventTime(0) else e.eventTime, e.actionMasked.let { if (it == MotionEvent.ACTION_POINTER_DOWN || it == MotionEvent.ACTION_POINTER_UP) MotionEvent.ACTION_MOVE else it },
        1, props, if (e.historySize > 0) coords(0) else coords(-1), e.metaState, e.buttonState, 1f, 1f, e.deviceId, 0, e.source, e.flags)
    for (h in 1 until e.historySize) ev.addBatch(e.getHistoricalEventTime(h), coords(h), e.metaState)
    if (e.historySize > 0) ev.addBatch(e.eventTime, coords(-1), e.metaState)
    return ev
}

/** Rebuild an ink Stroke from stored points (web strokes, synced strokes, reloads, edits). */
fun toInkStroke(s: StrokeData): Stroke {
    val b = MutableStrokeInputBatch()
    val pressured = s.pk == "natural" || s.pk == "cal" || s.pk == "pencil" || s.pk == "oil" || s.pressured
    s.pts.forEachIndexed { i, p ->
        b.add(InputToolType.STYLUS, p[0], p[1], i * 8L, StrokeInput.NO_STROKE_UNIT_LENGTH,
            if (pressured) p[2].coerceIn(0f, 1f) else StrokeInput.NO_PRESSURE, StrokeInput.NO_TILT, StrokeInput.NO_ORIENTATION)
    }
    return Stroke(brushFor(s.t, s.pk ?: if (s.pressured) "natural" else "ball", s.c, s.w, opaqueHl = true), b)
}

class Item(val data: StrokeData, val ink: Stroke = toInkStroke(data)) {
    // min/max by hand: RectF.union(x, y) updates only one side per axis (if/else-if), so a stroke
    // drawn upward or leftward got an inverted box and was culled from the page
    val box = RectF(data.pts.minOf { it[0] }, data.pts.minOf { it[1] }, data.pts.maxOf { it[0] }, data.pts.maxOf { it[1] })
        .apply { inset(-data.w * 2, -data.w * 2) }
    fun moved(dx: Float, dy: Float) = Item(data.copy(pts = data.pts.map { floatArrayOf(it[0] + dx, it[1] + dy, it[2]) }))
    fun scaled(sx: Float, sy: Float, ax: Float, ay: Float) = Item(data.copy(
        pts = data.pts.map { floatArrayOf(ax + (it[0] - ax) * sx, ay + (it[1] - ay) * sy, it[2]) },
        w = data.w * kotlin.math.sqrt(abs(sx * sy)).coerceIn(0.3f, 4f)))
    fun recoloured(c: String) = Item(data.copy(c = c))
    /** Wave31: the stroke as drawn on light/dark paper (stored colour untouched); `ink` always keeps the true colour. */
    private var inkL: Stroke? = null; private var inkD: Stroke? = null
    fun inkFor(dark: Boolean): Stroke {
        if (!adaptInkOn || data.t == "hl") return ink
        val a = adaptHex(data.c, dark); if (a == data.c) return ink
        return (if (dark) inkD else inkL) ?: toInkStroke(data.copy(c = a)).also { if (dark) inkD = it else inkL = it }
    }
}

// ------------------------------------------------------------------ geometry helpers
private fun densify(pts: List<FloatArray>, step: Float = 3f): List<FloatArray> {
    val out = ArrayList<FloatArray>()
    for (i in 1 until pts.size) {
        val a = pts[i - 1]; val b = pts[i]
        val n = max(1, (hypot(b[0] - a[0], b[1] - a[1]) / step).toInt())
        for (j in 0 until n) out += floatArrayOf(a[0] + (b[0] - a[0]) * j / n, a[1] + (b[1] - a[1]) * j / n, 0.5f)
    }
    out += floatArrayOf(pts.last()[0], pts.last()[1], 0.5f)
    return out
}

private fun rdp(pts: List<FloatArray>, eps: Float): List<FloatArray> {
    if (pts.size < 3) return pts
    val a = pts.first(); val b = pts.last()
    val len = hypot(b[0] - a[0], b[1] - a[1]).coerceAtLeast(1e-3f)
    var worst = 0f; var idx = 0
    for (i in 1 until pts.size - 1) {
        val p = pts[i]
        val d = abs((b[0] - a[0]) * (a[1] - p[1]) - (a[0] - p[0]) * (b[1] - a[1])) / len
        if (d > worst) { worst = d; idx = i }
    }
    return if (worst > eps) rdp(pts.subList(0, idx + 1), eps).dropLast(1) + rdp(pts.subList(idx, pts.size), eps) else listOf(a, b)
}

/** RDP on a closed loop: start == end makes the base segment zero-length, so split at the far point first. */
private fun rdpClosed(pts: List<FloatArray>, eps: Float): List<FloatArray> {
    val loop = pts + listOf(pts.first())
    val far = loop.indices.maxBy { hypot(loop[it][0] - loop[0][0], loop[it][1] - loop[0][1]) }
    val v = rdp(loop.subList(0, far + 1), eps).dropLast(1) + rdp(loop.subList(far, loop.size), eps)
    val c = v.dropLast(1).toMutableList()
    // the pen rarely starts on a corner: drop vertices where the outline runs straight on (> ~155°)
    var i = 0
    while (c.size > 3 && i < c.size) {
        val a = c[(i - 1 + c.size) % c.size]; val p = c[i]; val b = c[(i + 1) % c.size]
        val cosA = ((a[0] - p[0]) * (b[0] - p[0]) + (a[1] - p[1]) * (b[1] - p[1])) / (hypot(a[0] - p[0], a[1] - p[1]) * hypot(b[0] - p[0], b[1] - p[1])).coerceAtLeast(1e-3f)
        if (cosA < -0.9f) c.removeAt(i) else i++
    }
    return c
}

/** "Hold to draw shape": what a held stroke should become. */
private data class Shape(val kind: String, val a: FloatArray, val b: FloatArray, val corners: List<FloatArray> = emptyList())

private const val RECT_FILL = 0.85f   // tune if hand-drawn rectangles still come out round
private const val SNAP_DEG = 8f       // a shape drawn within this of upright comes out square to the page

/** Convex hull, monotone chain. */
private fun hull(pts: List<FloatArray>): List<FloatArray> {
    val s = pts.sortedWith(compareBy({ it[0] }, { it[1] }))
    fun cross(o: FloatArray, a: FloatArray, b: FloatArray) = (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])
    val lo = ArrayList<FloatArray>(); val up = ArrayList<FloatArray>()
    for (q in s) { while (lo.size >= 2 && cross(lo[lo.size - 2], lo.last(), q) <= 0) lo.removeAt(lo.size - 1); lo += q }
    for (q in s.asReversed()) { while (up.size >= 2 && cross(up[up.size - 2], up.last(), q) <= 0) up.removeAt(up.size - 1); up += q }
    return lo.dropLast(1) + up.dropLast(1)
}

/** Smallest rectangle around the points at any rotation: (area, its 4 corners in order). */
private fun minRect(pts: List<FloatArray>): Pair<Float, List<FloatArray>> {
    val h = hull(pts)
    var best = Float.MAX_VALUE; var corners = emptyList<FloatArray>()
    for (i in h.indices) {
        val a = h[i]; val b = h[(i + 1) % h.size]
        val ang = atan2(b[1] - a[1], b[0] - a[0]); val c = cos(ang); val s = sin(ang)
        val us = h.map { it[0] * c + it[1] * s }; val vs = h.map { -it[0] * s + it[1] * c }
        val u0 = us.min(); val u1 = us.max(); val v0 = vs.min(); val v1 = vs.max()
        val area = (u1 - u0) * (v1 - v0)
        if (area < best) {
            best = area
            fun back(u: Float, v: Float) = floatArrayOf(u * c - v * s, u * s + v * c, 0.5f)
            corners = listOf(back(u0, v0), back(u1, v0), back(u1, v1), back(u0, v1))
        }
    }
    return best to corners
}

/** Exactly n corners from the drawn loop, if some RDP tolerance yields them. */
private fun cornersOf(pts: List<FloatArray>, n: Int, diag: Float): List<FloatArray>? {
    var eps = 0.02f * diag
    repeat(30) { val c = rdpClosed(pts, eps); if (c.size == n) return c; if (c.size < n) return null; eps *= 1.15f }
    return null
}

/** Regular n-gon (or star, with inner radius) inscribed in an upright box, first vertex at the top. */
private fun regular(minX: Float, minY: Float, maxX: Float, maxY: Float, n: Int, inner: Float = 1f): List<FloatArray> {
    val cx = (minX + maxX) / 2; val cy = (minY + maxY) / 2; val rx = (maxX - minX) / 2; val ry = (maxY - minY) / 2
    return List(n) { i -> val a = -Math.PI / 2 + i * 2 * Math.PI / n; val r = if (i % 2 == 1) inner else 1f
        floatArrayOf(cx + rx * r * cos(a).toFloat(), cy + ry * r * sin(a).toFloat(), 0.5f) }
}

/** Straight shaft from where the pen started to the far point, plus a clean head. */
private fun arrowOf(pts: List<FloatArray>): Shape {
    val tail = pts.first(); val tip = pts.maxBy { hypot(it[0] - tail[0], it[1] - tail[1]) }
    val len = hypot(tip[0] - tail[0], tip[1] - tail[1]); val head = (len * 0.22f).coerceIn(18f, 70f)
    val ang = atan2(tail[1] - tip[1], tail[0] - tip[0])
    fun wing(d: Double) = floatArrayOf(tip[0] + head * cos(ang + d).toFloat(), tip[1] + head * sin(ang + d).toFloat(), 0.5f)
    return Shape("arrow", tail, tip, listOf(tail, tip, wing(0.5), tip, wing(-0.5)))
}

/**
 * F2 curve (Notewise a00.g.a): the chord from first to last point plus the farthest bend on each side of it, kept
 * when its distance is between L/10 and 0.9·L — drawn later as a smooth Catmull-Rom curve through those points.
 */
private fun curveOf(pts: List<FloatArray>): Shape? {
    val a = pts.first(); val b = pts.last(); val len = hypot(b[0] - a[0], b[1] - a[1])
    if (len < 10f) return null
    fun side(p: FloatArray) = ((b[0] - a[0]) * (p[1] - a[1]) - (b[1] - a[1]) * (p[0] - a[0])) / len
    val pos = pts.indices.maxBy { side(pts[it]) }; val neg = pts.indices.minBy { side(pts[it]) }
    val keep = listOf(pos, neg).filter { abs(side(pts[it])) in (len / 10f)..(0.9f * len) }.distinct().sorted()
    if (keep.isEmpty()) return null
    return Shape("curve", a, b, listOf(a) + keep.map { pts[it] } + listOf(b))
}

/**
 * Mi Canvas's native recogniser first (MiShape): it names 30 shape types and returns their idealised geometry, so a
 * wobbly quad comes back as the exact parallelogram/trapezoid/rectangle the hand meant. Types Ink can't draw yet
 * (curve, parabola, polyline, cloud, heart) return null and fall through to the Notewise classifier below.
 */
/** Arrow from a to b with a head at b (and at a too when [both]); corners[0..1] are always the two ends. */
private fun arrowShape(a: FloatArray, b: FloatArray, both: Boolean): Shape {
    val len = hypot(b[0] - a[0], b[1] - a[1]); val head = (len * 0.22f).coerceIn(18f, 70f)
    fun wings(tip: FloatArray, from: FloatArray): Pair<FloatArray, FloatArray> { val ang = atan2(from[1] - tip[1], from[0] - tip[0])
        fun w(d: Double) = floatArrayOf(tip[0] + head * cos(ang + d).toFloat(), tip[1] + head * sin(ang + d).toFloat(), 0.5f)
        return w(0.5) to w(-0.5) }
    val (b1, b2) = wings(b, a)
    val tail = if (!both) emptyList() else wings(a, b).let { (a1, a2) -> listOf(b, a, a1, a, a2) }
    return Shape(if (both) "arrow2" else "arrow", a, b, listOf(a, b, b1, b, b2) + tail)
}

/**
 * Hold-to-shape follow (Notewise): after the shape appears and before the pen lifts, the pen drags it — closed shapes
 * scale and rotate about their centre with the pen (level within 4°), lines and arrows move their far end.
 */
private fun followShape(s: Shape, start: FloatArray?, end: FloatArray?): Shape {
    if (start == null || end == null) return s
    return when (s.kind) {
        "line" -> s
        "arrow" -> arrowShape(s.corners[0], end, false)
        "arrow2" -> arrowShape(s.corners[0], end, true)
        "rect", "ellipse", "tri", "poly" -> {
            val cx = s.corners.sumOf { it[0].toDouble() }.toFloat() / s.corners.size; val cy = s.corners.sumOf { it[1].toDouble() }.toFloat() / s.corners.size
            val r0 = hypot(start[0] - cx, start[1] - cy); if (r0 < 4f) return s
            val k = (hypot(end[0] - cx, end[1] - cy) / r0).coerceIn(0.15f, 8f)
            var th = atan2(end[1] - cy, end[0] - cx) - atan2(start[1] - cy, start[0] - cx)
            if (abs(Math.toDegrees(th.toDouble())) < 4.0) th = 0f
            val c = cos(th); val sn = sin(th)
            fun t(p: FloatArray) = floatArrayOf(cx + k * ((p[0] - cx) * c - (p[1] - cy) * sn), cy + k * ((p[0] - cx) * sn + (p[1] - cy) * c), 0.5f)
            val cs = s.corners.map(::t)
            Shape(s.kind, floatArrayOf(cs.minOf { it[0] }, cs.minOf { it[1] }), floatArrayOf(cs.maxOf { it[0] }, cs.maxOf { it[1] }), cs)
        }
        else -> s
    }
}

private fun miShapeOf(pts: List<FloatArray>): Shape? {
    val (type, v) = MiShape.recognize(pts) ?: return null
    fun p(i: Int) = floatArrayOf(v[2 * i], v[2 * i + 1], 0.5f)
    val n = v.size / 2
    val shape = when (type) {
        1 -> if (n >= 2) Shape("line", p(0), p(1)) else null
        1101 -> if (n < 2) null else arrowShape(p(0), p(1), false)
        1110 -> if (n < 2) null else arrowShape(p(1), p(0), false)
        1111 -> if (n < 2) null else arrowShape(p(0), p(1), true)
        8 -> if (v.size < 5) null else {   // ellipse: cx, cy, rx, ry, rotation°
            val cx = v[0]; val cy = v[1]; val rx = v[2]; val ry = v[3]; val r = Math.toRadians(v[4].toDouble()); val c = cos(r).toFloat(); val sn = sin(r).toFloat()
            fun q(x: Float, y: Float) = floatArrayOf(cx + x * c - y * sn, cy + x * sn + y * c, 0.5f)
            val frame = listOf(q(-rx, -ry), q(rx, -ry), q(rx, ry), q(-rx, ry))
            Shape("ellipse", floatArrayOf(cx - rx, cy - ry), floatArrayOf(cx + rx, cy + ry), frame)
        }
        3, 301, 304, 4, 400, 7, 9, 901, 5, 6, 10, 14 -> if (n < 3) null else {
            val c = List(n) { p(it) }
            val a = floatArrayOf(c.minOf { it[0] }, c.minOf { it[1] }); val b = floatArrayOf(c.maxOf { it[0] }, c.maxOf { it[1] })
            Shape(if (n == 3) "tri" else if (type == 400 && n == 4) "rect" else "poly", a, b, c)
        }
        else -> null
    }
    if (shape != null) lastGuess = "mi:$type" to 1f
    return shape
}

private fun recognise(pts: List<FloatArray>): Shape {
    miShapeOf(pts)?.let { return it }
    val minX = pts.minOf { it[0] }; val maxX = pts.maxOf { it[0] }; val minY = pts.minOf { it[1] }; val maxY = pts.maxOf { it[1] }
    val diag = hypot(maxX - minX, maxY - minY)
    val closed = hypot(pts[0][0] - pts.last()[0], pts[0][1] - pts.last()[1]) < 0.3f * diag && min(maxX - minX, maxY - minY) > 15f
    // Notewise's classifier decides what it is; the geometry below only fits the shape it names
    val ml = ShapeModel.classify(pts)?.takeIf { it.second >= 0.35f }
    lastGuess = ml
    // open strokes: arrow, else Notewise's curve fit (a straight line when nothing bends more than L/10)
    if (!closed) return if (ml?.first == "arrow") arrowOf(pts) else curveOf(pts) ?: Shape("line", pts.first(), pts.last())
    if (ml != null) {
        val box = listOf(floatArrayOf(minX, minY), floatArrayOf(maxX, minY), floatArrayOf(maxX, maxY), floatArrayOf(minX, maxY))
        val (_, rot) = minRect(pts)
        val tilt = Math.toDegrees(atan2(rot[1][1] - rot[0][1], rot[1][0] - rot[0][0]).toDouble()).toFloat()
        val offAxis = abs(((tilt % 90f) + 90f) % 90f).let { min(it, 90f - it) }
        val frame = if (offAxis < SNAP_DEG) box else rot
        val a = floatArrayOf(minX, minY); val b = floatArrayOf(maxX, maxY)
        when (ml.first) {
            "rectangle" -> return Shape("rect", a, b, frame)
            "oval" -> return Shape("ellipse", a, b, frame)
            "diamond" -> return Shape("poly", a, b, regular(minX, minY, maxX, maxY, 4))
            "triangle" -> return Shape("tri", a, b, cornersOf(pts, 3, diag) ?: regular(minX, minY, maxX, maxY, 3))
            "pentagon" -> return Shape("poly", a, b, cornersOf(pts, 5, diag) ?: regular(minX, minY, maxX, maxY, 5))
            "hexagon" -> return Shape("poly", a, b, cornersOf(pts, 6, diag) ?: regular(minX, minY, maxX, maxY, 6))
            "star" -> return Shape("poly", a, b, regular(minX, minY, maxX, maxY, 10, 0.4f))
            "parallelogram" -> return Shape("poly", a, b, cornersOf(pts, 4, diag) ?: frame)
            "curve" -> return curveOf(pts) ?: Shape("line", pts.first(), pts.last())
        }
    }
    // How much of its tightest (rotated) box the loop fills: rectangle ~0.9-1.0, ellipse pi/4, triangle ~0.5.
    // Against the upright box instead, a rectangle tilted 15-20 degrees read as an ellipse or a triangle
    // (220 of 600 wrong in shape_test.py); corner counting alone misfires because the pen rarely starts on a corner.
    var area = 0f
    for (i in pts.indices) { val a = pts[i]; val b = pts[(i + 1) % pts.size]; area += a[0] * b[1] - b[0] * a[1] }
    val (rectArea, box) = minRect(pts)
    val fill = abs(area) / 2f / rectArea.coerceAtLeast(1f)
    val tilt = Math.toDegrees(atan2(box[1][1] - box[0][1], box[1][0] - box[0][0]).toDouble()).toFloat()
    val offAxis = abs(((tilt % 90f) + 90f) % 90f).let { min(it, 90f - it) }
    val frame = if (offAxis < SNAP_DEG) listOf(floatArrayOf(minX, minY), floatArrayOf(maxX, minY), floatArrayOf(maxX, maxY), floatArrayOf(minX, maxY)) else box
    return when {
        fill >= RECT_FILL -> Shape("rect", floatArrayOf(minX, minY), floatArrayOf(maxX, maxY), frame)
        fill < 0.68f -> { val c = rdpClosed(pts, 0.07f * diag); Shape("tri", floatArrayOf(minX, minY), floatArrayOf(maxX, maxY), if (c.size == 3) c else rdpClosed(pts, 0.15f * diag).take(3)) }
        else -> Shape("ellipse", floatArrayOf(minX, minY), floatArrayOf(maxX, maxY), frame)
    }
}

@Volatile private var lastGuess: Pair<String, Float>? = null

private fun shapePoints(s: Shape, end: FloatArray?): List<FloatArray> = when (s.kind) {
    "line" -> densify(listOf(s.a, end ?: s.b))
    "arrow", "arrow2" -> densify(s.corners)
    "curve" -> densify(Shapes.catmullRom(s.corners).map { floatArrayOf(it[0], it[1], 0.5f) })
    "rect", "tri", "poly" -> densify(s.corners + listOf(s.corners.first()))
    else -> {
        // ellipse inscribed in the (possibly rotated) frame: centre + half of each side vector
        val (p0, p1, _, p3) = s.corners
        val cx = (s.corners.sumOf { it[0].toDouble() } / 4).toFloat(); val cy = (s.corners.sumOf { it[1].toDouble() } / 4).toFloat()
        val ux = (p1[0] - p0[0]) / 2; val uy = (p1[1] - p0[1]) / 2; val vx = (p3[0] - p0[0]) / 2; val vy = (p3[1] - p0[1]) / 2
        densify(List(73) { i -> val t = i * Math.PI / 36; val c = cos(t).toFloat(); val sn = sin(t).toFloat()
            floatArrayOf(cx + ux * c + vx * sn, cy + uy * c + vy * sn, 0.5f) })
    }
}

/** Scroll/zoom smoothness, measured on the tablet: gaps between successive viewport frames while moving, plus how often and how
 *  long the content cache re-records. Summarised to api/diag ("perf") at most every 20 s of movement. */
object FramePerf {
    private var last = 0L; private var frames = 0; private var slow = 0; private var worst = 0L
    private var recs = 0; private var recNs = 0L; private var recWorst = 0L; private var strokes = 0; private var sentAt = 0L
    private var jank = 0; private var gaps = LongArray(512); private var ng = 0
    /** Actual refresh rate of the display this view is on (Hz); 60 if unknown. */
    private fun hz(ctx: Context): Float = try {
        (if (Build.VERSION.SDK_INT >= 30) ctx.display else @Suppress("DEPRECATION") (ctx.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay)?.refreshRate ?: 60f
    } catch (_: Throwable) { 60f }
    fun moved(ctx: Context) {
        val now = System.nanoTime(); val gap = now - last; last = now
        if (gap in 1..200_000_000L) {   // >200 ms = a new gesture, not a frame
            frames++; if (gap > 25_000_000L) slow++; if (gap > worst) worst = gap
            // jank is judged against the real vsync period (8.3 ms at 120 Hz), not a fixed 60 Hz budget; checked at report time
            if (ng < gaps.size) gaps[ng++] = gap
        }
        if (frames >= 60 && now - sentAt > 20_000_000_000L) {
            val rate = hz(ctx); val vs = (1_000_000_000.0 / rate).toLong()
            for (i in 0 until ng) if (gaps[i] > vs * 3 / 2) jank++
            val sorted = gaps.copyOf(ng).also { it.sort() }; val p95 = if (ng > 0) sorted[(ng * 95 / 100).coerceAtMost(ng - 1)] else 0L
            val o = org.json.JSONObject().put("perf", "scroll").put("frames", frames).put("slow_gt25ms", slow).put("worst_ms", worst / 1_000_000)
                .put("records", recs).put("record_avg_ms", if (recs > 0) recNs / recs / 1_000_000 else 0).put("record_worst_ms", recWorst / 1_000_000).put("strokes", strokes)
                .put("refresh_hz", rate.toDouble()).put("vsync_ms", vs / 1e6).put("jank_gt1_5vsync", jank).put("p95_ms", p95 / 1e6).put("worst_ms_f", worst / 1e6)
            Diag.post(ctx, o)
            sentAt = now; frames = 0; slow = 0; worst = 0; recs = 0; recNs = 0; recWorst = 0; jank = 0; ng = 0
        }
    }
    fun recorded(ns: Long, n: Int) { recs++; recNs += ns; if (ns > recWorst) recWorst = ns; strokes = n }
}

/** The stylus side button, however this pen reports it. `held` = currently pressed. */
object PenButton {
    const val MASK = MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_STYLUS_SECONDARY or MotionEvent.BUTTON_SECONDARY or MotionEvent.BUTTON_TERTIARY
    @Volatile var held = false
    private var reports = 0
    /** First few button sightings go to the laptop (api/diag): which route this pen uses. */
    fun report(ctx: Context, via: String, action: Int, buttons: Int, toolType: Int) {
        if (reports++ >= 12) return
        Diag.post(ctx, org.json.JSONObject().put("pen_button", via).put("action", action).put("buttons", buttons).put("tool", toolType))
    }
}

/** "Lines disappear while writing" (2026-10-15): every path that removes strokes reports why to api/diag, with
 *  wall time, so a reported moment can be matched to a cause. */
fun reportVanish(ctx: Context, why: String, n: Int, tool: String) {
    if (n <= 0) return
    val at = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())
    Diag.post(ctx, org.json.JSONObject().put("vanish", why).put("n", n).put("tool", tool).put("button", PenButton.held).put("when", at))
}

/** A scribble: long path folded into a small box with many horizontal reversals. */
private fun isScribble(pts: List<FloatArray>): Boolean {
    if (pts.size < 20) return false
    var len = 0f; var flips = 0; var lastDir = 0
    for (i in 1 until pts.size) {
        val dx = pts[i][0] - pts[i - 1][0]; len += hypot(dx, pts[i][1] - pts[i - 1][1])
        val dir = if (dx > 1.5f) 1 else if (dx < -1.5f) -1 else 0
        if (dir != 0 && lastDir != 0 && dir != lastDir) flips++
        if (dir != 0) lastDir = dir
    }
    val w = pts.maxOf { it[0] } - pts.minOf { it[0] }; val h = pts.maxOf { it[1] } - pts.minOf { it[1] }
    return flips >= 5 && len > 3.2f * hypot(w, h)
}

@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class NoteCanvas(ctx: Context, private val prefs: Prefs) : FrameLayout(ctx) {
    var tool = "pen"                      // pen | hl | eraser | lasso
    var onChanged: (() -> Unit)? = null   // doc edited (autosave)
    var onViewport: ((page: Int, pages: Int, zoom: Float) -> Unit)? = null
    var onHistory: ((canUndo: Boolean, canRedo: Boolean) -> Unit)? = null
    var onSelection: ((count: Int) -> Unit)? = null
    var onFingerTap: (() -> Unit)? = null; var onEdgeSwipe: (() -> Unit)? = null   // wave 29
    private var downT = 0L; private var downX = 0f; private var downY = 0f
    var onPull: ((progress: Float) -> Unit)? = null      // 0 = idle, 0..1 pulling, >= 1 = will add a page
    var onEraseDone: (() -> Unit)? = null
    var surround = SURROUND                // desk colour around the pages (Material You surface)
        set(v) { field = v; page.invalidate() }

    lateinit var doc: Doc; private set
    val loaded get() = ::doc.isInitialized
    private val items = ArrayList<Item>()
    private val meshRenderer = CanvasStrokeRenderer.create()
    // the content cache records strokes into a RenderNode: mesh draws there keep pointing at shared, mutable mesh uniforms
    // that later live draws overwrite (strokes vanished after a scroll), so recording uses the path renderer
    private val pathRenderer = CanvasStrokeRenderer.create(true)
    private var renderer = meshRenderer
    private val page = PageLayer(ctx)
    init { if (Build.VERSION.SDK_INT >= 35) requestedFrameRate = REQUESTED_FRAME_RATE_CATEGORY_HIGH }   // scroll/fling/zoom/ink never sit at the 60 Hz default vote
    private val over = OverLayer(ctx)
    private val live = InProgressStrokesView(ctx)
    private val predictor = MotionEventPredictor.newInstance(live)
    private val xiaomiPredictor = Prediction.Session()   // Xiaomi pen-engine model; falls back to `predictor` above when unavailable/off

    // world (page units) -> screen: scale then translate
    private var scale = 1f; private var tx = 0f; private var ty = 0f
    private var fit = 1f
    private val view = Matrix(); private val inv = Matrix()
    private val scroller = OverScroller(ctx)
    var zoomLocked = prefs.zoomLocked
        set(v) { field = v; prefs.zoomLocked = v }
    /** ViewLock.kt: finger pan/fling/pinch/double-tap/scrollbar/pull-to-add all ignored; only goPage() moves the view. */
    var viewLocked = prefs.viewLocked
        set(v) { field = v; prefs.viewLocked = v; DevLog.ev("lock", "on" to v); if (v) { scroller.forceFinished(true); vpAnimator?.cancel(); if (loaded) goPage(currentPage()) } }
    /** F-zoom box: the target rectangle (page units) the writing strip mirrors, or null when it's off (ZoomBox.kt). */
    var zoomBoxRect: RectF? = null
        set(v) { field = v; over.invalidate() }
    /** In-note search (SearchBar.kt): the current match's box, world units, or null to hide the highlight. */
    var searchHighlight: RectF? = null
        set(v) { field = v; over.invalidate() }

    /** Every edit is a replacement: add = (∅ → new), erase = (old → ∅), move/recolour = (old → new).
     *  Element edits snapshot the element list (els = before → after). */
    private class Op(val old: List<Item>, val new: List<Item>, val els: Pair<List<Element>, List<Element>>? = null)
    var assetsDir: File? = null
    var onElement: ((Element?) -> Unit)? = null
    var onRequestText: ((x: Float, y: Float, type: String) -> Unit)? = null
    var onRequestImage: ((x: Float, y: Float) -> Unit)? = null
    var onRequestTableCell: ((el: Element, row: Int, col: Int) -> Unit)? = null   // tap on a cell of an already-selected table
    /** Finger-dragged cell range on the selected table: (element id, [r0,c0,r1,c1]) or null when cleared. */
    var onCellRange: ((elId: String, range: IntArray?) -> Unit)? = null
    private var cellRange: IntArray? = null
    private var cellAnchor: Pair<Int, Int>? = null
    private var cellFinger = -1
    private fun clearCells() { if (cellRange != null || cellFinger >= 0) { cellRange = null; cellAnchor = null; cellFinger = -1; selectedElement?.let { onCellRange?.invoke(it.id, null) }; over.invalidate() } }
    /** One finger dragged inside the selected table picks a rectangle of cells (pen still writes/moves as before). */
    private fun cellTouch(e: MotionEvent): Boolean {
        val sel = selectedElement?.takeIf { it.type == "table" && it.tbl != null && !it.lock && selected.isEmpty() && selEls.isEmpty() }
        if (sel == null) { if (cellRange != null) clearCells(); return false }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val w = world(e.x, e.y)
                val hit = Table.hitTest(sel, w[0], w[1])
                if (hit == null) { clearCells(); return false }   // tap elsewhere clears
                cellFinger = e.getPointerId(0); cellAnchor = hit
                cellRange = Table.expandRange(sel.tbl!!, hit, hit); onCellRange?.invoke(sel.id, cellRange); over.invalidate(); return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (cellFinger < 0) return false
                val i = e.findPointerIndex(cellFinger); if (i < 0) return true
                val w = world(e.getX(i), e.getY(i))
                Table.hitTest(sel, w[0], w[1])?.let { h ->
                    val a = cellAnchor ?: h
                    val r = Table.expandRange(sel.tbl!!, a, h)
                    if (!r.contentEquals(cellRange)) { cellRange = r; onCellRange?.invoke(sel.id, r); over.invalidate() }
                }
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> { if (cellFinger < 0) return false; cellFinger = -1; return false }   // second finger: back to pinch/pan
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { val was = cellFinger >= 0; cellFinger = -1; return was }
        }
        return cellFinger >= 0
    }
    var onStrokeTapped: ((StrokeData) -> Boolean)? = null   // playback mode: pen tap on a stroke; true = consumed, cancel the dot
    /** Wall-clock position of the recording currently playing (Recording.wallAt(playPos)), or null when
     *  nothing plays. Strokes with `ts` in [playbackWindow] after this render dimmed — Wave 4 "replay",
     *  Notewise `hw.d.b`. Set from the ~10Hz player ticker in EditorScreen; both cleared on stop. */
    var playbackWall: Long? = null
        set(v) { field = v; page.invalidate() }
    var playbackWindow: LongRange? = null
    var selectedElement: Element? = null; private set
    private val revealed = HashSet<String>()       // tapes tapped open this session
    /** Revision mode: peel every tape on the page open, or cover them all again. Returns true if now all open. */
    fun toggleAllTapes(): Boolean {
        val tapes = doc.elements.filter { it.type == "tape" }.map { it.id }
        val open = tapes.any { it !in revealed }
        if (open) revealed.addAll(tapes) else revealed.removeAll(tapes.toSet())
        page.invalidate(); return open
    }
    val hasTapes get() = doc.elements.any { it.type == "tape" }
    private val images = object : LruCache<String, Bitmap>(32 * 1024 * 1024) { override fun sizeOf(k: String, v: Bitmap) = v.byteCount }
    private val laser = ArrayList<Pair<FloatArray, Long>>()
    private var hlHeld = false   // highlighter held still before lift (hlStraight = hold)
    private val undoStack = ArrayList<Op>(); private val redoStack = ArrayList<Op>()

    init { if (!InkApp.nativeOff) { ShapeModel.init(ctx.applicationContext); MiShape.init(ctx.applicationContext); Prediction.init(ctx.applicationContext) } }
    private val penSound = PenSound()
    override fun onDetachedFromWindow() { penSound.release(); super.onDetachedFromWindow() }
    init {
        addView(page, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(over, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(live, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        live.eagerInit()
        live.addFinishedStrokesListener(object : InProgressStrokesFinishedListener {
            override fun onStrokesFinished(strokes: Map<InProgressStrokeId, Stroke>) {
                val ids = strokes.keys
                for ((sid, st) in strokes) {
                    val inputs = st.inputs
                    // (named strokePts, not rawPts: that name is already the class's in-progress pen-tracking field below)
                    val strokePts = List(inputs.size) { i -> val p = inputs.get(i); floatArrayOf(p.x, p.y, if (p.pressure < 0) 0.5f else p.pressure) }
                    val hl = strokeTool.remove(sid) == "hl"
                    if (!hl && prefs.scribbleErase && isScribble(strokePts)) { scribbleErase(strokePts); continue }
                    // stabilisation (F7): re-render from the smoothed points too, not just store them,
                    // so the slider has a visible effect on this stroke immediately, not only after reload/sync
                    val stabilised = !hl && prefs.stabLevel > 0
                    val pts0 = if (hl && (prefs.hlStraight == "always" || prefs.hlStraight == "hold" && hlHeld)) listOf(strokePts.first(), strokePts.last()) else if (stabilised) Stabilize.smooth(strokePts, LongArray(inputs.size) { i -> inputs.get(i).elapsedTimeMillis }, prefs.stabLevel) else strokePts
                    val pts1 = (if (!hl && prefs.penKind == "cal") ruler?.straighten(pts0, 24f * resources.displayMetrics.density / scale) else null) ?: pts0
                    val pts = if (!hl && prefs.angleSnap > 0) AngleSnap.line(pts1, prefs.angleSnap) ?: pts1 else pts1
                    val durMs = if (inputs.size > 0) inputs.get(inputs.size - 1).elapsedTimeMillis.toInt() else 0
                    val sd = StrokeData(ts = System.currentTimeMillis() - durMs, dur = durMs, t = if (hl) "hl" else "pen",
                        c = colourHex(parseColour(if (hl) prefs.hlColour else prefs.penColour)).let { if (hl) withHlAlpha(it, prefs.hlOpacity) else it },
                        w = if (hl) prefs.hlSize.toFloat() else prefs.penSize * 0.6f, pts = pts,
                        pk = if (hl) null else prefs.penKind, sens = if (hl) null else prefs.sens, ls = if (hl) null else prefs.penStyle.takeIf { it != "solid" },
                        bm = if (hl) HlBlend.get(context) else null)
                    apply(Op(emptyList(), listOf(if (hl || pts !== strokePts || sd.ls != null || adaptInkOn) Item(sd) else Item(sd, st))))
                }
                page.invalidate()
                live.removeFinishedStrokes(ids)   // same frame as the page draw: no flicker on hand-off
                Editing.lastStrokeAt = System.currentTimeMillis()
            }
        })
    }

    fun load(d: Doc, pdf: File?, startY: Float = 0f) {
        doc = d
        items.clear(); d.strokes.forEach { items += Item(it) }
        undoStack.clear(); redoStack.clear(); history(); clearSelection()
        page.openPdf(pdf)
        post { fitWidth(); ty = -layY(startY) * scale + topPad(); tx = txFor(pageOf(startY).coerceIn(0, d.pages - 1), scale); clamp(); applyView() }
    }

    fun reloadKeepingView(d: Doc, pdf: File?) {
        reportVanish(context, "sync-reload", items.count { it.data.ts != null } - d.strokes.count { it.ts != null }, tool)
        doc = d; items.clear(); d.strokes.forEach { items += Item(it) }; clearSelection()
        page.openPdf(pdf); page.invalidate()
    }

    fun refreshPaper() = page.invalidate()

    // ------------------------------------------------------------------ viewport
    private fun topPad() = max(150f * resources.displayMetrics.density * 0.62f, topInset)
    /** Px the floating toolbar covers at the top (set from Compose); page 1 rests just below it. */
    var topInset = 0f
        set(v) {
            if (v == field) return
            val old = topPad(); field = v
            if (loaded && width > 0) { if (abs(ty - old) < 1f) ty = topPad(); clamp(); applyView() }
        }
    private fun fitWidth() { updSpread(); fit = width / fitW(); scale = fit; tx = 0f }   // 100% = page edge to edge
    private fun minTy() = min(topPad(), height - PAGE_H * rowsN() * scale - 200f)
    private fun clamp() {
        val w = layW() * scale
        tx = if (w <= width) (width - w) / 2f else tx.coerceIn(width - w, 0f)
        ty = ty.coerceIn(minTy(), topPad())
    }
    private var videoOverlay: VideoOverlay? = null
    fun closeVideo() { videoOverlay?.let { removeView(it) }; videoOverlay = null }
    private fun playVideo(e: Element) {
        val f = File(assetsDir ?: return, e.file ?: return); if (!f.exists()) return
        closeVideo()
        val r = RectF(e.x, e.y, e.x + e.w, e.y + e.h); screenRect(r)
        val lp = LayoutParams(r.width().toInt().coerceAtLeast(1), r.height().toInt().coerceAtLeast(1)).apply { leftMargin = r.left.toInt(); topMargin = r.top.toInt() }
        val ov = VideoOverlay(context, f.path) { closeVideo() }
        videoOverlay = ov; addView(ov, lp)
    }
    private val videoPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun drawVideo(c: Canvas, e: Element) {
        val box = RectF(e.x, e.y, e.x + e.w, e.y + e.h)
        val bmp = e.file?.let { bitmap(Video.poster(it), c.isHardwareAccelerated) }
        if (bmp != null) { videoPaint.isFilterBitmap = true; c.drawBitmap(bmp, null, box, videoPaint) }
        else { videoPaint.style = Paint.Style.FILL; videoPaint.color = 0xFF222222.toInt(); c.drawRect(box, videoPaint) }
        val cx = box.centerX(); val cy = box.centerY(); val r = minOf(e.w, e.h) * 0.14f
        videoPaint.style = Paint.Style.FILL; videoPaint.color = 0xAA000000.toInt(); c.drawCircle(cx, cy, r, videoPaint)
        videoPaint.color = Color.WHITE
        c.drawPath(Path().apply { moveTo(cx - r * 0.3f, cy - r * 0.5f); lineTo(cx - r * 0.3f, cy + r * 0.5f); lineTo(cx + r * 0.55f, cy); close() }, videoPaint)
        if (e.text.isNotEmpty()) {
            videoPaint.textSize = 26f; videoPaint.textAlign = Paint.Align.RIGHT
            val tw = videoPaint.measureText(e.text)
            videoPaint.color = 0xAA000000.toInt(); c.drawRoundRect(RectF(box.right - tw - 24f, box.bottom - 40f, box.right - 6f, box.bottom - 6f), 8f, 8f, videoPaint)
            videoPaint.color = Color.WHITE; c.drawText(e.text, box.right - 15f, box.bottom - 14f, videoPaint)
        }
    }
    private var lockDiagAt = 0L; private var lockDiagN = 0
    private fun applyView() {
        // Sai 2026-10-22: "still able to scroll with fingers in frozen mode" -- report who moves the view while locked
        if (viewLocked && lockDiagN < 30 && android.os.SystemClock.uptimeMillis() - lockDiagAt > 1500) {
            lockDiagAt = android.os.SystemClock.uptimeMillis(); lockDiagN++
            val st = Throwable().stackTrace.drop(1).take(7).joinToString(" < ") { "${it.methodName}:${it.lineNumber}" }
            Diag.post(context, org.json.JSONObject().put("lockmove", st).put("ty", ty))
        }
        updSpread()
        view.reset(); view.postScale(scale, scale); view.postTranslate(tx, ty); view.invert(inv)
        page.viewMoved(); over.invalidate(); FramePerf.moved(context)
        closeVideo()   // ponytail: the player closes on any scroll/zoom instead of tracking the moving rect
        barShownAt = android.os.SystemClock.uptimeMillis(); invalidate()
        onViewport?.invoke(currentPage(), doc.pages, scale / fit)
    }

    // ---- draggable scrollbar: thumb on the right edge, visible while scrolling, fades 1.5 s after; finger-only
    private var barShownAt = 0L
    @JvmField var barLeft = false   // toolbar rail on the right: scrollbar moves to the left edge
    private var barDrag = false; private var barGrab = 0f
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF6D9CF6.toInt() }
    private fun barAlpha(): Float {
        val dt = android.os.SystemClock.uptimeMillis() - barShownAt
        return if (barDrag || dt < 1500) 1f else (1f - (dt - 1500) / 300f).coerceIn(0f, 1f)
    }
    /** Thumb top/height in px, or null when the document fits the viewport. */
    private fun barThumb(): FloatArray? {
        if (!loaded) return null
        val range = topPad() - minTy(); if (range <= 1f) return null
        val h = (height * height / (range + height)).coerceAtLeast(48f * density()).coerceAtMost(height.toFloat())
        return floatArrayOf((topPad() - ty) / range * (height - h), h)
    }
    private fun barTouch(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN && !barDrag) {
            val t = barThumb() ?: return false
            val slop = 12f * density()
            if (viewLocked || isPen(e, 0) || e.pointerCount > 1 || barAlpha() <= 0f || (if (barLeft) e.x > 28f * density() else e.x < width - 28f * density()) || e.y < t[0] - slop || e.y > t[0] + t[1] + slop) return false
            barDrag = true; barGrab = e.y - t[0]; scroller.forceFinished(true); vpAnimator?.cancel()
            return true
        }
        if (!barDrag) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val t = barThumb() ?: return true
                val room = height - t[1]
                if (room > 0f) { ty = topPad() - ((e.y - barGrab) / room).coerceIn(0f, 1f) * (topPad() - minTy()); clamp(); applyView() }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { barDrag = false; barShownAt = android.os.SystemClock.uptimeMillis(); invalidate() }
        }
        return true
    }
    override fun dispatchDraw(c: Canvas) {
        super.dispatchDraw(c)
        val a = barAlpha(); val t = barThumb() ?: return
        if (a <= 0f) return
        val d = density(); barPaint.alpha = (a * (if (barDrag) 230 else 150)).toInt()
        val w = (if (barDrag) 8f else 5f) * d
        val bx = if (barLeft) 3f * d else width - w - 3f * d
        c.drawRoundRect(bx, t[0], bx + w, t[0] + t[1], w / 2, w / 2, barPaint)
        if (!barDrag) postInvalidateOnAnimation()   // keeps ticking through the 1.5 s hold and the fade
    }
    private var loggedPage = -1
    fun currentPage() = pageAtScreen(width / 2f, height / 2f).also { if (it != loggedPage) { loggedPage = it; DevLog.ev("page", "p" to it, "of" to doc.pages, "zoom" to "%.2f".format(scale / fit)) } }
    val zoom get() = scale / fit
    val scrollWorldY get() = worldY((topPad() - ty) / scale)
    fun setZoom(z: Float, fx: Float = width / 2f, fy: Float = height / 2f) {
        val ns = (fit * z).coerceIn(fit * 0.5f, fit * 4f)
        tx = fx - (fx - tx) * ns / scale; ty = fy - (fy - ty) * ns / scale; scale = ns; clamp(); applyView()
    }
    /** Animated variant of setZoom, for the double-tap zoom gesture — pinch itself stays instant via setZoom. */
    private fun animateZoom(z: Float, fx: Float, fy: Float) {
        val ns = (fit * z).coerceIn(fit * 0.5f, fit * 4f)
        animateViewport(ns, fx - (fx - tx) * ns / scale, fy - (fy - ty) * ns / scale)
    }
    // ---- animated viewport jumps (Notewise DocumentZoomView.R: ValueAnimator, 250ms, ease-in-out).
    // Interactive gestures (pinch via setZoom, scroll/fling) stay instant; only programmatic jumps animate.
    private var vpAnimator: ValueAnimator? = null
    private fun animateViewport(targetScale: Float, targetTx: Float, targetTy: Float, ms: Long = 250, interp: android.view.animation.Interpolator = AccelerateDecelerateInterpolator()) {
        vpAnimator?.cancel()
        val s0 = scale; val x0 = tx; val y0 = ty
        if (s0 == targetScale && x0 == targetTx && y0 == targetTy) return
        vpAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            interpolator = interp
            addUpdateListener {
                val f = it.animatedValue as Float
                scale = s0 + (targetScale - s0) * f; tx = x0 + (targetTx - x0) * f; ty = y0 + (targetTy - y0) * f
                clamp(); applyView()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(a: android.animation.Animator) = page.viewMoved() })
            start()
        }
    }
    fun zoomToFit() {
        val c = currentPage(); val targetScale = width / fitW()
        fit = targetScale
        animateViewport(targetScale, txFor(c, targetScale), topPad() - layTop(c) * targetScale)
    }
    /** Notewise FIT_HEIGHT (DocumentZoomView.X): fit the current page's full height into the viewport. */
    fun fitHeight() {
        val c = currentPage(); val targetScale = height / PAGE_H
        animateViewport(targetScale, txFor(c, targetScale), topPad() - layTop(c) * targetScale)
    }
    /** Notewise zoom-to-items (DocumentZoomView.z): fit the selection's bounding box with a margin. */
    fun zoomToSelection() {
        val b = selectionWorldBounds() ?: return
        val margin = 48f * density()
        val targetScale = (((width - margin * 2).coerceAtLeast(1f)) / b.width().coerceAtLeast(1f)).coerceIn(fit * 0.5f, fit * 4f)
        val bp = pgY(b.centerY()); animateViewport(targetScale, width / 2f - (b.centerX() + offX(bp)) * targetScale, height / 2f - (b.centerY() + offY(bp)) * targetScale)
    }
    private var turnTarget = -1
    fun turnPending() = vpAnimator?.isRunning == true && turnTarget >= 0
    /** Page-turn buttons/keys: animated 260 ms emphasized ease; a turn while one is running retargets from the live position (no restart from rest). Returns false at the ends. */
    fun turnBy(delta: Int, src: String): Boolean {
        if (!loaded || width == 0) return false
        val step = if (spread && !horiz) 2 else 1
        val running = vpAnimator?.isRunning == true && turnTarget >= 0
        val base = if (running) turnTarget else currentPage().let { if (step == 2) it / 2 * 2 else it }
        val target = (base + delta * step).coerceIn(0, doc.pages - 1)
        if (target == base) return false
        turnTarget = target
        DevLog.ev("pageturn", "src" to src, "from" to base, "to" to target)
        PageNav.lastTurn = android.os.SystemClock.uptimeMillis()
        animateViewport(scale, if (horiz) txFor(target, scale) else tx, topPad() - layTop(target) * scale, 260, android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f))
        return true
    }
    /** AgentControl: lasso-select everything whose box centre lies in this world rect (same path as a hand-drawn lasso). */
    fun selectWorldRect(l: Float, t: Float, r: Float, b: Float) {
        clearSelection(); lassoPts.clear()
        for (p in listOf(floatArrayOf(l, t), floatArrayOf(r, t), floatArrayOf(r, b), floatArrayOf(l, b))) lassoPts.add(p)
        finishLasso()
    }
    /** AgentControl: scroll/zoom so this world rect fills the view (margin around it). */
    fun showWorldRect(l: Float, t: Float, r: Float, b: Float) {
        val margin = 48f * density()
        val targetScale = (((width - margin * 2).coerceAtLeast(1f)) / (r - l).coerceAtLeast(1f)).coerceIn(fit * 0.5f, fit * 4f)
        val cx = (l + r) / 2; val cy = (t + b) / 2; val bp = pgY(cy)
        animateViewport(targetScale, width / 2f - (cx + offX(bp)) * targetScale, height / 2f - (cy + offY(bp)) * targetScale)
    }
    fun goPage(p: Int) = p.coerceIn(0, doc.pages - 1).let { q -> animateViewport(scale, if (horiz) txFor(q, scale) else tx, topPad() - layTop(q) * scale) }
    /** Page scroll settings "Scroll direction": flips the layout between one column and one row, staying on the current page. */
    fun setScrollDir(horizontal: Boolean) {
        val c = currentPage(); prefs.scrollDir = if (horizontal) "horizontal" else "vertical"; fitWidth(); ty = topPad() - layTop(c) * scale; tx = txFor(c, scale); clamp(); applyView()
    }
    fun setTwoPage(on: Boolean) {
        val c = currentPage(); prefs.twoPage = on; fitWidth(); ty = topPad() - layTop(c) * scale; tx = txFor(c, scale); clamp(); applyView()
    }
    fun addPage() { doc.pages++; onChanged?.invoke(); goPage(doc.pages - 1) }
    private fun pageOf(y: Float) = (y / PAGE_H).toInt()
    /** Rewrite pages with a mapping old page -> new page(s); strokes and elements move with their page. */
    private fun remapPages(newCount: Int, map: (Int) -> List<Int>) {
        val oldItems = items.toList()
        val newItems = ArrayList<Item>()
        for (it in oldItems) for (np in map(pageOf(it.data.pts[0][1]))) newItems += it.moved(0f, (np - pageOf(it.data.pts[0][1])) * PAGE_H)
        val oldEls = doc.elements.toList()
        val newEls = ArrayList<Element>()
        for (e in oldEls) map(pageOf(e.y)).forEachIndexed { k, np -> newEls += e.moved(0f, (np - pageOf(e.y)) * PAGE_H).let { if (k == 0) it else it.copy(id = Element(type = e.type, x = 0f, y = 0f, w = 0f, h = 0f).id) } }
        doc.marks = doc.marks.flatMap(map).toMutableSet(); doc.ptpl = remapPtpl(doc.ptpl, map)
        doc.outline = doc.outline.map { e -> map(e.page).firstOrNull()?.let { e.copy(page = it) } ?: e }.toMutableList()
        if (doc.pdf) { val old = doc.pmap ?: MutableList(doc.pages) { it }; doc.pmap = MutableList(newCount) { -1 }.also { n -> for (q in old.indices) for (np in map(q)) n[np] = old[q] } }
        doc.pages = newCount
        apply(Op(oldItems, newItems, oldEls to newEls)); clamp(); applyView()
    }
    fun duplicatePage(p: Int) = remapPages(doc.pages + 1) { q -> when { q < p -> listOf(q); q == p -> listOf(p, p + 1); else -> listOf(q + 1) } }
    /** Pages sheet ▾ "Insert blank page after": everything from p+1 on shifts down one; page p+1 itself is left empty. */
    fun insertPageAfter(p: Int) = remapPages(doc.pages + 1) { q -> listOf(if (q <= p) q else q + 1) }
    /** PDF notes: a blank (template) page goes in before p. */
    fun insertPageBefore(p: Int) = remapPages(doc.pages + 1) { q -> listOf(if (q < p) q else q + 1) }
    fun movePage(p: Int, to: Int) {
        if (to !in 0 until doc.pages || to == p) return
        remapPages(doc.pages) { q -> listOf(when (q) { p -> to; to -> p; else -> q }) }
    }
    /** Pages sheet "Rotate left/right": the page's ink and elements turn 90 degrees about the page centre, shrunk to keep fitting the portrait sheet
     *  (the template / PDF underneath stays upright; pages are a fixed portrait size). One undo step. */
    fun rotatePage(p: Int, clockwise: Boolean) {
        if (p !in 0 until doc.pages) return
        val k = PAGE_W / PAGE_H; val cx = PAGE_W / 2; val cy = (p + 0.5f) * PAGE_H
        val src = Frame(cx, cy, PAGE_W, PAGE_H, 0f); val dst = Frame(cx, cy, PAGE_W * k, PAGE_H * k, if (clockwise) 90f else -90f)
        val m = src.matrixTo(dst)
        clearSelection()
        val onPage = items.filter { (it.data.pts[0][1] / PAGE_H).toInt() == p }
        val oldEls = doc.elements.toList()
        val newEls = oldEls.map { if (pageOf(it.y + it.h / 2) == p) transformElement(it, src, dst) else it }
        if (onPage.isEmpty() && newEls == oldEls) return
        apply(Op(onPage, onPage.map { Item(transformStroke(it.data, m, k, k)) }, oldEls to newEls))
        onChanged?.invoke(); over.invalidate(); page.invalidate()
    }
    fun toggleMark(p: Int) { if (!doc.marks.remove(p)) doc.marks.add(p); onChanged?.invoke() }
    fun deletePage(p: Int) {
        if (doc.pages <= 1) return
        val top = p * PAGE_H
        val onPage = items.filter { (it.data.pts[0][1] / PAGE_H).toInt() == p }
        val below = items.filter { it.data.pts[0][1] >= top + PAGE_H }
        val oldEls = doc.elements.toList()
        val newEls = oldEls.filter { pageOf(it.y) != p }.map { if (pageOf(it.y) > p) it.moved(0f, -PAGE_H) else it }
        doc.marks = doc.marks.filter { it != p }.map { if (it > p) it - 1 else it }.toMutableSet(); doc.ptpl = ptplAfterDelete(doc.ptpl, p)
        doc.outline = doc.outline.map { if (it.page > p) it.copy(page = it.page - 1) else it }.toMutableList()
        if (doc.pdf) doc.pmap = (doc.pmap ?: MutableList(doc.pages) { it }).also { if (p < it.size) it.removeAt(p) }
        apply(Op(onPage + below, below.map { it.moved(0f, -PAGE_H) }, oldEls to newEls))
        doc.pages--; clamp(); applyView(); onChanged?.invoke()
    }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (::doc.isInitialized) { val z = if (fit > 0 && ow > 0) scale / fit else 1f; fitWidth(); scale = fit * z; clamp(); applyView() }
    }

    // ------------------------------------------------------------------ history / edits
    private fun apply(op: Op, record: Boolean = true) {
        op.els?.let { doc.elements = it.second.toMutableList() }
        if (op.old.isNotEmpty()) { val gone = op.old.toSet(); items.removeAll(gone); doc.strokes.removeAll(op.old.map { it.data }.toSet()) }
        items += op.new; doc.strokes.addAll(op.new.map { it.data })
        if (record) { undoStack += op; redoStack.clear(); history() }
        page.invalidate(); onChanged?.invoke()
    }
    private fun history() = onHistory?.invoke(undoStack.isNotEmpty(), redoStack.isNotEmpty())
    fun undo() { val op = undoStack.removeLastOrNull() ?: return; clearSelection(); reportVanish(context, "undo", op.new.size - op.old.size, tool); apply(Op(op.new, op.old, op.els?.let { it.second to it.first }), false); redoStack += op; history() }
    fun redo() { val op = redoStack.removeLastOrNull() ?: return; clearSelection(); apply(op, false); undoStack += op; history() }
    /** Pages sheet ▾ "Clear page": wipes both ink and elements, keeps the page itself (and its bookmark/outline entries). */
    fun clearPage(p: Int) {
        val gone = items.filter { (it.data.pts[0][1] / PAGE_H).toInt() == p }
        val oldEls = doc.elements.toList(); val newEls = oldEls.filter { pageOf(it.y) != p }
        if (gone.isNotEmpty() || newEls.size != oldEls.size) apply(Op(gone, emptyList(), oldEls to newEls))
    }

    // ------------------------------------------------------------------ erasing
    private var erased: MutableList<Item>? = null                  // whole-object mode: items removed this gesture
    private var cutOriginals: MutableList<Item>? = null             // pixel mode: original strokes first touched this gesture
    private var cutPieces: MutableList<Item>? = null                // pixel mode: their current split remnants (live in `items`)
    private var eraseElsBefore: List<Element>? = null   // elements the eraser removed this gesture (for one undo step)
    private var eraserCursor: FloatArray? = null   // screen coords, while hovering/erasing with the eraser tool (size preview)
    private val erasing get() = erased != null || cutOriginals != null
    private fun startErase() { if (prefs.eraseWhole) erased = mutableListOf() else { cutOriginals = mutableListOf(); cutPieces = mutableListOf() } }
    private fun eraseAt(sx: Float, sy: Float) {
        eraserCursor = floatArrayOf(sx, sy); over.invalidate()
        val pt = floatArrayOf(sx, sy); worldPts(pt)
        val r = prefs.eraserSize.toFloat()
        val kinds = prefs.eraseKinds
        val goneEls = doc.elements.filter { e -> (prefs.eraseLocked || !e.lock) && when (e.type) {
            "shape" -> "shape" in kinds && Shapes.worldOutline(e).any { q -> hypot(q[0] - pt[0], q[1] - pt[1]) < r + e.size }
            "image" -> "image" in kinds && e.contains(pt[0], pt[1])
            "text", "sticky" -> "text" in kinds && e.contains(pt[0], pt[1])
            "connector" -> "shape" in kinds && Connectors.distanceTo(e, doc.elements, pt[0], pt[1]) < r + e.size
            "tape" -> "tape" in kinds && Wave28.tapeHit(e, pt[0], pt[1], r)
            else -> false
        } }
        if (goneEls.isNotEmpty()) { if (eraseElsBefore == null) eraseElsBefore = doc.elements.toList(); doc.elements.removeAll(goneEls.toSet()); page.invalidate() }
        // ponytail: linear scan of stroke boxes then points; spatial index if notes get huge
        val hit = items.filter { (it.data.t == "pen" && "pen" in kinds || it.data.t == "hl" && "hl" in kinds) &&
            it.box.contains(pt[0], pt[1]) && it.data.pts.any { q -> hypot(q[0] - pt[0], q[1] - pt[1]) < r } }
        if (hit.isEmpty()) return
        items.removeAll(hit.toSet()); doc.strokes.removeAll(hit.map { it.data }.toSet())
        if (prefs.eraseWhole) { erased?.addAll(hit); page.invalidate(); return }
        // pixel mode: cut each hit stroke at points within r, keeping the remaining runs (>= 2 pts) as their own strokes
        val pieces = ArrayList<Item>()
        for (item in hit) {
            if (cutPieces?.remove(item) != true) cutOriginals?.add(item)   // first time this original is touched: remember it whole
            val runs = ArrayList<MutableList<FloatArray>>()
            var run: MutableList<FloatArray>? = null
            for (q in item.data.pts) {
                if (hypot(q[0] - pt[0], q[1] - pt[1]) < r) run = null
                else { val cur = run ?: ArrayList<FloatArray>().also { run = it; runs += it }; cur.add(q) }
            }
            runs.filter { it.size >= 2 }.forEach { pieces += Item(item.data.copy(pts = it)) }
        }
        items += pieces; doc.strokes.addAll(pieces.map { it.data })
        cutPieces?.addAll(pieces)
        page.invalidate()
    }
    private fun scribbleErase(pts: List<FloatArray>) {
        val box = RectF(pts.minOf { it[0] }, pts.minOf { it[1] }, pts.maxOf { it[0] }, pts.maxOf { it[1] })
        val hit = items.filter { RectF.intersects(it.box, box) && it.data.pts.count { box.contains(it[0], it[1]) } * 2 >= it.data.pts.size }
        if (hit.isNotEmpty()) { apply(Op(hit, emptyList())); reportVanish(context, "scribble", hit.size + 1, tool) }
    }

    // ------------------------------------------------------------------ elements
    private fun editElements(block: (MutableList<Element>) -> Unit) {
        val before = doc.elements.toList(); val after = before.toMutableList().also(block)
        apply(Op(emptyList(), emptyList(), before to after)); over.invalidate()
    }
    fun addElement(e: Element) = editElements { it += e }
    // onElement fires here too (not just selectElement): a toolbar button chains several updateElement calls
    // (e.g. table "Add row" tapped twice) and each needs the Compose-side `element` snapshot to be current, or
    // the second call would silently redo the first edit from stale data instead of building on it.
    fun updateElement(e: Element) { editElements { l -> val i = l.indexOfFirst { it.id == e.id }; if (i >= 0) l[i] = e }; if (selectedElement?.id == e.id) { selectedElement = e; onElement?.invoke(e) } }
    fun deleteSelectedElement() { val s = selectedElement ?: return; editElements { l -> l.removeAll { it.id == s.id } }; selectElement(null) }
    fun deselectElement() = selectElement(null)
    // ---- z-order: draw order = doc.elements order (tapes always paint last, see drawElement loops)
    /** Current page's elements, top-most first (Layers sheet). */
    fun layers(): List<Element> = doc.elements.filter { pageOf(it.y) == currentPage() }.reversed()
    /** Move element [id] to draw position [pos] among its page's elements (0 = bottom). One undo step. */
    fun moveElementTo(id: String, pos: Int) {
        val el = doc.elements.firstOrNull { it.id == id } ?: return
        val pg = pageOf(el.y)
        val onPg = doc.elements.filter { pageOf(it.y) == pg }
        val target = pos.coerceIn(0, onPg.size - 1)
        if (onPg.indexOfFirst { it.id == id } == target) return
        editElements { l ->
            l.removeAll { it.id == id }
            val rest = l.filter { pageOf(it.y) == pg }
            val at = if (target >= rest.size) l.indexOf(rest.last()) + 1 else l.indexOf(rest[target])
            l.add(if (rest.isEmpty()) l.size else at, el)
        }
    }
    /** delta: -1 backward, +1 forward, or a huge value for front / back. */
    fun reorderSelectedElement(delta: Int) {
        val s = selectedElement ?: return
        val cur = doc.elements.filter { pageOf(it.y) == pageOf(s.y) }.indexOfFirst { it.id == s.id }
        moveElementTo(s.id, (cur.toLong() + delta).coerceIn(0L, 100000L).toInt())
    }
    /** Eyedropper: while non-null the next touch samples the rendered page colour (hex) instead of drawing; lifting calls this. */
    var eyedropper: ((String) -> Unit)? = null
        set(v) { field = v; eyePos = null; over.invalidate() }
    private var eyePos: FloatArray? = null
    private var eyeColour = 0
    private fun sampleColour(x: Float, y: Float): Int {
        val bmp = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp); cv.translate(-x, -y); page.draw(cv)
        return bmp.getPixel(0, 0).also { bmp.recycle() } or (0xFF shl 24)
    }
    private fun eyeTouch(e: MotionEvent, cb: (String) -> Unit): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_CANCEL) { eyedropper = null; return true }
        eyePos = floatArrayOf(e.x, e.y); eyeColour = sampleColour(e.x, e.y)
        if (e.actionMasked == MotionEvent.ACTION_UP) { val hex = colourHex(eyeColour); eyedropper = null; cb(hex) } else over.invalidate()
        return true
    }
    fun select(e: Element) = selectElement(e)
    fun duplicateSelectedElement() { val s = selectedElement ?: return; val d = s.copy(id = Element(type = s.type, x = 0f, y = 0f, w = 0f, h = 0f).id, x = s.x + 30f, y = s.y + 30f); addElement(d); selectElement(d) }
    /** Locking deselects too, since a locked element can no longer be tapped/lassoed to pick it back up for a drag. */
    fun lockSelectedElement() { val s = selectedElement ?: return; updateElement(s.copy(lock = true)); selectElement(null) }
    /** Editor ⋯ menu "Unlock all on this page": the only way back for an object once it's locked. */
    fun unlockPage(p: Int) {
        if (doc.elements.none { it.lock && pageOf(it.y) == p }) return
        editElements { l -> for (i in l.indices) if (pageOf(l[i].y) == p) l[i] = l[i].copy(lock = false) }
    }
    fun rotateSelectedElement() {
        val s = selectedElement ?: return
        updateElement(s.copy(rot = (s.rot + 90f) % 360f))
    }
    // handle drag: which corner (0 tl, 1 tr, 2 br, 3 bl), or -1 = move the whole element
    private var elDrag = -2; private var elPreview: Element? = null
    // ---- connector creation (F4/F12): drag from one of the 4 edge-midpoint buttons on a single selected element
    private var connFrom: Triple<String, Float, Float>? = null   // (source element id, fx, fy) of the anchor being dragged
    private var connEnd = floatArrayOf(0f, 0f)                    // world point of the live drag
    // ---- connector endpoint editing (F13): dragging an existing connector's end handle re-attaches it
    private var connEditId: String? = null                        // id of the connector whose endpoint is being dragged
    private var connEditFrom: Boolean = false                     // true = dragging cfrom, false = cto
    /** Screen position of the connector button at box fraction (fx,fy), offset outward ~16dp along the box normal. */
    private fun connectorButtonPos(f: Frame, fx: Float, fy: Float): FloatArray {
        val p = f.toWorld((fx - 0.5f) * f.w, (fy - 0.5f) * f.h); screenPts(p)
        val nx = fx - 0.5f; val ny = fy - 0.5f; val len = hypot(nx, ny).takeIf { it > 1e-4f } ?: 1f
        val a = Math.toRadians(f.ang.toDouble()); val c = cos(a).toFloat(); val s = sin(a).toFloat()
        val ux = nx / len; val uy = ny / len; val off = 16f * density()
        return floatArrayOf(p[0] + (ux * c - uy * s) * off, p[1] + (ux * s + uy * c) * off)
    }
    /** Which connector button (if any) is under a screen point, only while a single connectable element is selected. */
    private fun connectorButtonAt(sx: Float, sy: Float): Pair<Float, Float>? {
        if (vertexShape() != null) return null   // vertex handles own the edge midpoints
        val e = selectedElement?.takeIf { selected.isEmpty() && selEls.isEmpty() && it.type in Connectors.TARGET_TYPES } ?: return null
        val f = Frame(e.cx, e.cy, e.w, e.h, e.rot); val r = 18f * density()
        return Connectors.ANCHORS.firstOrNull { (fx, fy) -> connectorButtonPos(f, fx, fy).let { near(sx, sy, it[0], it[1], r) } }
    }
    /** Pen-up over another element attaches at the exact fractional drop point (F13: not snapped to the 4 buttons),
     * or its CENTER only when the drop is essentially dead-centre; else a free point. */
    private fun finishConnectorDrag(fromId: String, fx: Float, fy: Float, w: FloatArray) {
        val target = elementAt(w[0], w[1], Connectors.TARGET_TYPES, includeLocked = true)?.takeIf { it.id != fromId }
        val cto = Connectors.dropEnd(target, w, doc.elements)
        val cfrom = JSONObject().put("id", fromId).put("fx", fx.toDouble()).put("fy", fy.toDouble())
        val src = doc.elements.find { it.id == fromId }
        val a = src?.let { Connectors.anchorPoint(it, fx, fy) } ?: w
        addElement(Element(type = "connector", x = min(a[0], w[0]) - 4f, y = min(a[1], w[1]) - 4f,
            w = max(4f, abs(w[0] - a[0]) + 8f), h = max(4f, abs(w[1] - a[1]) + 8f),
            c = prefs.penColour, size = max(1.6f, prefs.penSize * 0.6f), heads = "end", cfrom = cfrom, cto = cto))
        connFrom = null; over.invalidate(); page.invalidate()
    }
    /** Which end (true=from, false=to) of the sole selected connector is under a screen point, if any (F13 endpoint handles). */
    private fun connectorEndAt(sx: Float, sy: Float): Boolean? {
        val e = selectedElement?.takeIf { it.type == "connector" && selected.isEmpty() && selEls.isEmpty() } ?: return null
        val (a, b) = Connectors.resolve(e, doc.elements) ?: return null
        val pa = floatArrayOf(a[0], a[1]).also { screenPts(it) }; val pb = floatArrayOf(b[0], b[1]).also { screenPts(it) }
        val r = 22f * density()
        return when { near(sx, sy, pa[0], pa[1], r) -> true; near(sx, sy, pb[0], pb[1], r) -> false; else -> null }
    }
    // control-point editing: drag a bend point to move it, drag a midpoint handle to add one (index >= pts.size = insert before that leg's end)
    private var connCtlId: String? = null
    private var connCtlIdx = -1
    private fun connectorCtlAt(sx: Float, sy: Float): Int? {
        val e = selectedElement?.takeIf { it.type == "connector" && selected.isEmpty() && selEls.isEmpty() } ?: return null
        val cp = Connectors.controlPoints(e, doc.elements)?.map { floatArrayOf(it[0], it[1]).also { s -> screenPts(s) } } ?: return null
        val r = 22f * density()
        for (i in 1 until cp.size - 1) if (near(sx, sy, cp[i][0], cp[i][1], r)) return i - 1
        for (i in 0 until cp.size - 1) if (near(sx, sy, (cp[i][0] + cp[i + 1][0]) / 2, (cp[i][1] + cp[i + 1][1]) / 2, r)) return e.pts.size + i
        return null
    }
    private fun finishConnectorCtl(id: String, idx: Int, w: FloatArray) {
        connCtlId = null
        val conn = doc.elements.find { it.id == id } ?: return
        val np = floatArrayOf(w[0], w[1])
        val pts = if (idx < conn.pts.size) conn.pts.toMutableList().also { it[idx] = np } else conn.pts.toMutableList().also { it.add(idx - conn.pts.size, np) }
        updateElement(Connectors.rebox(conn.copy(pts = pts), doc.elements))
        over.invalidate(); page.invalidate()
    }
    /** Drop point for a dragged connector endpoint: same rule as finishConnectorDrag, applied to an existing connector. */
    private fun finishConnectorEdit(id: String, isFrom: Boolean, w: FloatArray) {
        connEditId = null
        val conn = doc.elements.find { it.id == id } ?: return
        val target = elementAt(w[0], w[1], Connectors.TARGET_TYPES, includeLocked = true)?.takeIf { it.id != id }
        val end = Connectors.dropEnd(target, w, doc.elements)
        val updated = if (isFrom) conn.copy(cfrom = end) else conn.copy(cto = end)
        val (a, b) = Connectors.resolve(updated, doc.elements) ?: (w to w)
        updateElement(updated.copy(x = min(a[0], b[0]) - 4f, y = min(a[1], b[1]) - 4f, w = max(4f, abs(b[0] - a[0]) + 8f), h = max(4f, abs(b[1] - a[1]) + 8f)))
        over.invalidate(); page.invalidate()
    }
    private fun corners(e: Element) = listOf(floatArrayOf(e.x, e.y), floatArrayOf(e.x + e.w, e.y), floatArrayOf(e.x + e.w, e.y + e.h), floatArrayOf(e.x, e.y + e.h))
    private fun handleAt(e: Element, sx: Float, sy: Float): Int {
        corners(e).forEachIndexed { i, p -> val s = floatArrayOf(p[0], p[1]); screenPts(s); if (hypot(s[0] - sx, s[1] - sy) < 30f) return i }
        return -2
    }
    private fun resized(e: Element, corner: Int, w: FloatArray): Element {
        val opp = corners(e)[(corner + 2) % 4]
        var nw = abs(w[0] - opp[0]).coerceAtLeast(40f); var nh = abs(w[1] - opp[1]).coerceAtLeast(30f)
        if (e.type == "image" || e.type == "video" || e.type == "table") { val ar = e.w / e.h; if (nw / nh > ar) nw = nh * ar else nh = nw / ar }   // keep the picture's proportions
        val nx = if (w[0] < opp[0]) opp[0] - nw else opp[0]; val ny = if (w[1] < opp[1]) opp[1] - nh else opp[1]
        val out = e.copy(x = nx, y = ny, w = nw, h = if (e.type in setOf("text", "sticky") && e.va == null) e.h else nh)
        return if (e.type in setOf("text", "sticky")) out.copy(h = measuredHeight(out)) else out
    }
    // ---- vertex editing (Wave 5): a lone selected tri/poly/line shows a handle per vertex. Drag moves it, long-press deletes it,
    // tapping an edge-midpoint dot inserts one. Every edit rebuilds the box via Shapes.fromPoints and goes through updateElement (undoable).
    private var vIdx = -1; private var vMid = -1; private var vMoved = false; private var vPts: MutableList<FloatArray>? = null
    private fun vertexShape(): Element? = selectedElement?.takeIf {
        it.type == "shape" && it.kind in setOf("tri", "poly", "line", "arrow") && it.pts.size >= 2 && selected.isEmpty() && selEls.isEmpty() && gMode == 0
    }
    private fun vertexWorld(e: Element): MutableList<FloatArray> {
        val a = Math.toRadians(e.rot.toDouble()); val c = cos(a).toFloat(); val s = sin(a).toFloat()
        return e.pts.map { p ->
            val lx = e.x + p[0] * e.w - e.cx; val ly = e.y + p[1] * e.h - e.cy
            floatArrayOf(e.cx + lx * c - ly * s, e.cy + lx * s + ly * c)
        }.toMutableList()
    }
    private fun vertexEdgeCount(e: Element) = if (e.kind == "line") e.pts.size - 1 else e.pts.size
    private fun toScreen(p: FloatArray) = toScreen(p[0], p[1])
    /** (isMidpoint, index) of the vertex handle or edge-midpoint dot under a screen point; vertices win. */
    private fun vertexHit(e: Element, sx: Float, sy: Float): Pair<Boolean, Int>? {
        val wp = vertexWorld(e); val d = density()
        wp.forEachIndexed { i, p -> toScreen(p).let { if (near(sx, sy, it[0], it[1], 22f * d)) return false to i } }
        if (e.kind != "line" && e.kind != "arrow") for (i in 0 until vertexEdgeCount(e)) {
            val a = wp[i]; val b = wp[(i + 1) % wp.size]
            toScreen(floatArrayOf((a[0] + b[0]) / 2, (a[1] + b[1]) / 2)).let { if (near(sx, sy, it[0], it[1], 16f * d)) return true to i }
        }
        return null
    }
    private fun commitVertices(e: Element, pts: List<FloatArray>, kind: String = e.kind ?: "poly") {
        val n = Shapes.fromPoints(kind, pts, "", 0f)
        updateElement(e.copy(kind = kind, x = n.x, y = n.y, w = n.w, h = n.h, pts = n.pts, rot = 0f))
    }
    private fun finishVertex(e: MotionEvent) {
        val sh = vertexShape(); val i = vIdx; val m = vMid; val moved = vPts
        vIdx = -1; vMid = -1; vPts = null; over.invalidate()
        if (sh == null) return
        if (i >= 0) {
            val min = if (sh.kind == "line") 2 else 3
            when {
                vMoved && moved != null -> commitVertices(sh, moved)
                !vMoved && e.eventTime - penDownAt >= 500 && sh.pts.size > min -> commitVertices(sh, vertexWorld(sh).also { it.removeAt(i) })
            }
        } else if (m >= 0 && !vMoved) {
            val wp = vertexWorld(sh); val a = wp[m]; val b = wp[(m + 1) % wp.size]
            wp.add(m + 1, floatArrayOf((a[0] + b[0]) / 2, (a[1] + b[1]) / 2))
            commitVertices(sh, wp, if (sh.kind == "tri") "poly" else sh.kind ?: "poly")   // a 4-point "tri" is a polygon now
        }
    }
    private fun selectElement(e: Element?) {
        if (e?.id != selectedElement?.id) { selFrame = null; clearCells() }
        selectedElement = e; onElement?.invoke(e); onAngle?.invoke(e?.rot); over.invalidate()
    }
    /** [includeLocked] is only for internal hit-tests that aren't a user selection (e.g. connector attach targets);
     *  every path that picks something up for tap/lasso selection leaves it false so locked elements are inert. */
    private fun elementAt(x: Float, y: Float, types: Set<String>? = null, includeLocked: Boolean = false) =
        doc.elements.lastOrNull { (types == null || it.type in types) && (includeLocked || !it.lock) && it.contains(x, y) }
    private val imgPending = HashSet<String>()
    /** [async] (hardware canvas = the live editor): a cache miss decodes on IMG_POOL and repaints when done, instead of a
     *  BitmapFactory.decodeFile (+ possible template fetch) stalling the main thread mid-scroll. Exports pass false and block. */
    private fun bitmap(file: String, async: Boolean = false): Bitmap? {
        images.get(file)?.let { return it }
        val dir = assetsDir ?: return null
        fun load(): Bitmap? {
            val f = File(dir, file).takeIf { it.exists() } ?: TemplateImport.fetch(context, file, dir) ?: return null
            return android.graphics.BitmapFactory.decodeFile(f.path)
        }
        if (!async) return load()?.also { images.put(file, it) }
        if (imgPending.add(file)) IMG_POOL.execute {
            val b = try { load() } catch (_: Throwable) { null }
            post { imgPending.remove(file); if (b != null) { images.put(file, b); page.invalidate() } }
        }
        return null
    }
    /** Text layout in page units; sticky notes pad their text. */
    /** Element colour on its page's paper, adapted (wave31) unless it sits on its own fill. */
    private fun elCol(e: Element, hex: String, onPaper: Boolean = true): Int =
        parseColour(hex).or(0xff shl 24).let { if (onPaper) adaptOn(it, doc.tplFor((e.y / PAGE_H).toInt().coerceIn(0, doc.pages - 1)).dark) else it }
    private fun layoutFor(e: Element): android.text.StaticLayout {
        val tp = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = e.size; typeface = Wave22.face(e.ff)
            color = elCol(e, e.c ?: if (e.type == "sticky") "#1e1e1e" else if (doc.tpl.dark) "#ebebeb" else "#141414", e.type != "sticky" && e.bg == null)
        }
        val pad = Wave23.pad(e)
        return android.text.StaticLayout.Builder.obtain(RichText.spannable(e.text, e.spans), 0, e.text.length, tp, max(20, (e.w - 2 * pad).toInt())).setAlignment(Wave23.align(e)).build()
    }
    /** Height a text element needs for its current text. */
    fun measuredHeight(e: Element) = if (Wave20.minimized(e)) Wave20.MIN else (layoutFor(e).height + 2 * Wave23.pad(e)).let { if (e.va != null) max(it, e.h) else it }
    private val elPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun drawElement(c: Canvas, e: Element) {
        if (e.rot != 0f) { c.save(); c.rotate(e.rot, e.cx, e.cy) }   // everything drawn in the element's own frame
        drawElementFlat(c, e)
        if (e.link != null) c.drawLine(e.x, e.y + e.h + 4f, e.x + e.w, e.y + e.h + 4f, linkPaint)
        if (e.rot != 0f) c.restore()
    }
    private val shapePaint2 = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    /** Round-capped dashes with a near-zero "on" length draw as dots. */
    private fun dashEffect(lt: String?, w: Float): android.graphics.PathEffect? = when (lt) {
        "dash" -> DashPathEffect(floatArrayOf(w * 3f, w * 2f), 0f)
        "dot" -> DashPathEffect(floatArrayOf(0.1f, w * 2f), 0f)
        "dashdot" -> DashPathEffect(floatArrayOf(w * 3f, w * 1.6f, 0.1f, w * 1.6f), 0f)
        else -> null
    }
    private fun drawElementFlat(c: Canvas, e: Element) {
        when (e.type) {
            "shape" -> {
                val path = Shapes.path(e)
                if (e.bg != null && e.kind in setOf("rect", "ellipse", "tri", "poly")) Wave21.fill(c, e, path, shapePaint2)
                shapePaint2.style = Paint.Style.STROKE; shapePaint2.strokeWidth = e.size
                shapePaint2.color = elCol(e, e.c ?: if (doc.tpl.dark) "#f2f2f2" else "#141414")
                shapePaint2.pathEffect = dashEffect(e.lt, e.size)
                c.drawPath(path, shapePaint2)
            }
            "video" -> drawVideo(c, e)
            "image" -> e.file?.let { bitmap(it, c.isHardwareAccelerated) }?.let {
                elPaint.style = Paint.Style.FILL; elPaint.isFilterBitmap = true
                var cp = e.clip?.let { cl -> clipPathOf(cl, e.x, e.y, e.w, e.h) }
                // corner radius: rounds the box, or the crop rect for a rect clip; oval/freeform crops ignore it
                if (e.rad > 0f && (e.clip == null || e.clip.optString("shape") == "rect")) {
                    val rr = cp?.let { p -> RectF().also { p.computeBounds(it, true) } } ?: RectF(e.x, e.y, e.x + e.w, e.y + e.h)
                    val k = e.rad.coerceAtMost(minOf(rr.width(), rr.height()) / 2f)
                    cp = Path().apply { addRoundRect(rr, k, k, Path.Direction.CW) }
                }
                elPaint.alpha = ((e.op ?: 100).coerceIn(10, 100) * 255 / 100)
                if (cp != null) { c.save(); c.clipPath(cp) }
                elPaint.colorFilter = if (doc.invMedia) INVERT else null
                c.drawBitmap(it, null, RectF(e.x, e.y, e.x + e.w, e.y + e.h), elPaint)
                elPaint.colorFilter = null
                if (cp != null) c.restore()
                if (e.bw > 0f) {
                    val bp = cp ?: Path().apply { addRect(RectF(e.x, e.y, e.x + e.w, e.y + e.h), Path.Direction.CW) }
                    elPaint.style = Paint.Style.STROKE; elPaint.strokeWidth = e.bw
                    elPaint.color = elCol(e, e.bc ?: "#141414")
                    elPaint.alpha = ((e.op ?: 100).coerceIn(10, 100) * 255 / 100)
                    c.drawPath(bp, elPaint)
                }
                elPaint.alpha = 255; elPaint.style = Paint.Style.FILL
            }
            "text", "sticky" -> {
                if (Wave20.drawMin(c, e, elPaint)) return
                if (e.type == "sticky") Wave21.sticky(c, e, elPaint)
                val pad = Wave23.pad(e); Wave23.textBg(c, e, elPaint)
                val lay = layoutFor(e)
                c.save(); c.translate(e.x + pad, e.y + pad + Wave21.textDy(e, lay.height, pad)); lay.draw(c); c.restore()
            }
            "connector" -> {
                val r = Connectors.route(e, doc.elements) ?: return   // target gone: drop it, draw nothing
                val a = r.a; val b = r.b
                val path = Path().apply {
                    moveTo(a[0], a[1])
                    if (r.c1 != null && r.c2 != null) cubicTo(r.c1[0], r.c1[1], r.c2[0], r.c2[1], b[0], b[1])
                    else r.pts.drop(1).forEach { lineTo(it[0], it[1]) }
                }
                val hp = Path()   // closed heads (tri/circle/diamond/rect) are filled; arrow and bar stay strokes on the main path
                for ((atEnd, from, tip) in listOf(Triple(true, r.headB, b), Triple(false, r.headA, a))) { val st = Wave17.headStyle(e, atEnd); Wave17.addHead(if (st == "arrow" || st == "bar") path else hp, st, from, tip, e.size) }
                shapePaint2.style = Paint.Style.STROKE; shapePaint2.strokeWidth = e.size
                shapePaint2.color = elCol(e, e.c ?: if (doc.tpl.dark) "#f2f2f2" else "#141414")
                shapePaint2.pathEffect = dashEffect(e.lt, e.size)
                c.drawPath(path, shapePaint2)
                shapePaint2.pathEffect = null; shapePaint2.style = Paint.Style.FILL_AND_STROKE; c.drawPath(hp, shapePaint2)
            }
            "tape" -> {
                if (e.pts.isNotEmpty()) { FreeTape.draw(c, e, e.id in revealed); return }
                val r = RectF(e.x, e.y, e.x + e.w, e.y + e.h)
                elPaint.style = Paint.Style.FILL
                elPaint.color = if (e.id in revealed) 0x336E8CC8 else parseColour(e.c ?: "#6e8cc8") or (0xff shl 24)
                if (e.id !in revealed) Wave28.tapeShadow(c, r)
                c.drawRoundRect(r, 6f, 6f, elPaint)
                if (e.id !in revealed) Wave22.tapePattern(c, e, Path().apply { addRoundRect(r, 6f, 6f, Path.Direction.CW) })
                if (e.id in revealed) { elPaint.style = Paint.Style.STROKE; elPaint.strokeWidth = 1.5f; elPaint.color = 0xFF6E8CC8.toInt(); c.drawRoundRect(r, 6f, 6f, elPaint) }
            }
            "table" -> e.tbl?.let { tbl ->
                Wave27.tableFill(c, e, elPaint, tbl)
                shapePaint2.pathEffect = null; shapePaint2.style = Paint.Style.STROKE; shapePaint2.strokeWidth = e.size
                shapePaint2.color = elCol(e, e.c ?: if (doc.tpl.dark) "#f2f2f2" else "#141414")
                Wave27.tableGrid(c, e, tbl, shapePaint2)
                val tp = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 20f; color = shapePaint2.color }
                for (b in Table.blocks(tbl)) {
                    val (fill, hdr) = Table.blockStyle(tbl, b[0], b[1])
                    if (fill != null || hdr) {   // translucent so the ink colour stays readable on light and dark pages
                        val r = Table.cellRect(tbl, b[0], b[1], e.w, e.h)
                        elPaint.style = Paint.Style.FILL; elPaint.color = (if (fill != null) (parseColour(fill) and 0xFFFFFF) or (0x66 shl 24) else 0x33808080)
                        c.drawRect(e.x + r.left, e.y + r.top, e.x + r.right, e.y + r.bottom, elPaint)
                    }
                }
                for (b in Table.blocks(tbl)) {
                    val txt = Table.cellText(tbl, b[0], b[1]); if (txt.isEmpty()) continue
                    tp.isFakeBoldText = Table.blockStyle(tbl, b[0], b[1]).second
                    val rect = Table.cellRect(tbl, b[0], b[1], e.w, e.h); val pad = 6f
                    val layout = android.text.StaticLayout.Builder.obtain(txt, 0, txt.length, tp, max(20, (rect.width() - 2 * pad).toInt()))
                        .setAlignment(when (Table.cellAlign(tbl, b[0], b[1])) {
                            "c" -> android.text.Layout.Alignment.ALIGN_CENTER
                            "r" -> android.text.Layout.Alignment.ALIGN_OPPOSITE
                            else -> android.text.Layout.Alignment.ALIGN_NORMAL
                        }).build()
                    c.save(); c.translate(e.x + rect.left + pad, e.y + rect.top + pad); layout.draw(c); c.restore()
                }
            }
        }
    }
    // ------------------------------------------------------------------ PDF text snapping (highlighter)
    private var textFrom: FloatArray? = null          // non-null while a highlighter drag is selecting PDF text
    private var textRects: List<RectF> = emptyList()  // current selection, one rect per line, world units
    private var textQueriedAt = 0L
    private fun snapsText() = tool == "hl" && doc.pdf && prefs.hlSnap != "off" && Build.VERSION.SDK_INT >= 35
    private fun updateTextSel(to: FloatArray, force: Boolean) {
        val a = textFrom ?: return
        val now = android.os.SystemClock.uptimeMillis()
        if (!force && now - textQueriedAt < 32) return    // selectContent per stylus sample would lag the pen
        textQueriedAt = now
        if (Build.VERSION.SDK_INT >= 35) textRects = page.textBetween(a, to)
        over.invalidate()
    }
    private fun commitTextSel() {
        val mode = prefs.hlSnap
        val out = textRects.filter { it.width() > 1f }.map { r ->
            val h = r.height()
            when (mode) {
                "underline", "strike" -> {
                    val w = max(1.6f, h * 0.09f); val y = if (mode == "underline") r.bottom + w / 2 else r.centerY()
                    StrokeData(t = "pen", c = prefs.hlColour, w = w, pts = densify(listOf(floatArrayOf(r.left, y), floatArrayOf(r.right, y))), pk = "ball")
                }
                else -> StrokeData(t = "hl", c = withHlAlpha(prefs.hlColour, prefs.hlOpacity), bm = HlBlend.get(context), w = h, pts = densify(listOf(floatArrayOf(r.left + min(h / 2, r.width() / 2), r.centerY()), floatArrayOf(r.right - min(h / 2, r.width() / 2), r.centerY()))))
            }
        }.filter { it.pts.isNotEmpty() }
        if (out.isNotEmpty()) apply(Op(emptyList(), out.map { Item(it) }))
        textFrom = null; textRects = emptyList(); over.invalidate()
    }
    private var shapeTried = false
    private var shapeReports = 0
    /** First few hold-to-shape results go to the laptop (api/diag) so misreads can be looked at. */
    private fun reportShape(kind: String) {
        if (shapeReports++ >= 20) return
        val g = lastGuess
        Diag.post(context, org.json.JSONObject().put("shape", kind).put("model", g?.first ?: "none").put("score", g?.second?.toDouble() ?: 0.0))
    }
    // ------------------------------------------------------------------ ruler (Ruler.kt, F5)
    var ruler: Ruler? = null; private set
    var onRuler: ((String?) -> Unit)? = null
    fun rulerUpdated() = over.invalidate()
    fun showRuler(kind: String?) {
        ruler = kind?.let { k -> val c = world(width / 2f, height / 2f); Ruler(k, c[0], c[1], ruler?.ang ?: 0f).also { it.imperial = prefs.rulerImperial; it.full = prefs.protractor360 } }
        onRuler?.invoke(kind); over.invalidate()
    }
    // ---- compass (Compass.kt, wave 30)
    var compass: Compass? = null; private set
    fun showCompass(on: Boolean) { compass = if (on) world(width / 2f, height / 2f).let { Compass(it[0], it[1]) } else null; over.invalidate() }
    private var cMode = -1
    private fun compassTouch(e: MotionEvent): Boolean {
        val c = compass ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { cMode = c.hit(e.x, e.y, pageMatrix(pgY(c.cy)), density()); return cMode >= 0 }
            MotionEvent.ACTION_MOVE -> { if (cMode < 0) return false; val w = world(e.x, e.y)
                if (cMode == 0) { c.cx = w[0]; c.cy = w[1] } else c.r = hypot(w[0] - c.cx, w[1] - c.cy).coerceIn(40f, 700f)
                over.invalidate() }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { val was = cMode >= 0; cMode = -1; return was }
            else -> return cMode >= 0
        }
        return true
    }
    private var rMode = 0                                   // 1 one-finger drag · 2 two-finger move/rotate/pinch
    private var rLast = floatArrayOf(0f, 0f); private var rDownAt = 0L; private var rDownPt = floatArrayOf(0f, 0f); private var rLastTap = 0L
    private var rAng0 = 0f; private var rVec0 = 0f; private var rMid0 = floatArrayOf(0f, 0f); private var rC0 = floatArrayOf(0f, 0f)
    private var rDist0 = 1f; private var rSize0 = 0f
    private var rulerEdge: ((FloatArray) -> FloatArray)? = null   // projection the current pen stroke is snapped by (ruler edge / compass circle)
    private fun fingerVec(e: MotionEvent) = floatArrayOf(e.getX(1) - e.getX(0), e.getY(1) - e.getY(0))
    /** Fingers on the ruler move it; returns true while the ruler owns the gesture. */
    private fun rulerTouch(e: MotionEvent): Boolean {
        val r = ruler ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { val w = world(e.x, e.y); val hk = r.handleAt(e.x, e.y, pageMatrix(pgY(r.cy)), density())
                if (hk >= 0) { rMode = 3 + hk; return true }
                if (!r.contains(w[0], w[1])) return false
                rMode = 1; rLast = w; rDownAt = e.eventTime; rDownPt = floatArrayOf(e.x, e.y) }
            MotionEvent.ACTION_POINTER_DOWN -> { if (rMode == 0 || rMode > 2 || e.pointerCount != 2) return rMode != 0
                rMode = 2; val v = fingerVec(e); rVec0 = Math.toDegrees(kotlin.math.atan2(v[1].toDouble(), v[0].toDouble())).toFloat()
                rAng0 = r.ang; rMid0 = world((e.getX(0) + e.getX(1)) / 2, (e.getY(0) + e.getY(1)) / 2); rC0 = floatArrayOf(r.cx, r.cy)
                rDist0 = max(1f, hypot(v[0], v[1])); rSize0 = r.size }
            MotionEvent.ACTION_MOVE -> when (rMode) {
                1 -> { val w = world(e.x, e.y); r.cx += w[0] - rLast[0]; r.cy += w[1] - rLast[1]; rLast = w; over.invalidate() }
                2 -> if (e.pointerCount >= 2) {
                    val v = fingerVec(e); val a = Math.toDegrees(kotlin.math.atan2(v[1].toDouble(), v[0].toDouble())).toFloat()
                    r.ang = rAng0 + Frame.norm(a - rVec0)
                    val m = world((e.getX(0) + e.getX(1)) / 2, (e.getY(0) + e.getY(1)) / 2); r.cx = rC0[0] + m[0] - rMid0[0]; r.cy = rC0[1] + m[1] - rMid0[1]
                    val ratio = hypot(v[0], v[1]) / rDist0
                    if (r.kind == "protractor") { if (!r.locked()) r.size = (rSize0 * ratio).coerceIn(120f, 700f) }
                    else if (ratio < 0.8f) { rMode = 0; showRuler(null); return true }   // pinch → put the ruler away
                    over.invalidate()
                }
                3 -> { val w = world(e.x, e.y); r.rotateTo(w[0], w[1]); over.invalidate() }
                4 -> { val w = world(e.x, e.y); r.resizeTo(w[0], w[1], r.handleOff(pageMatrix(pgY(r.cy)), density())); over.invalidate() }
                else -> return false
            }
            MotionEvent.ACTION_UP -> {
                if (rMode == 1 && e.eventTime - rDownAt < 250 && hypot(e.x - rDownPt[0], e.y - rDownPt[1]) < 20f) {
                    if (e.eventTime - rLastTap < 320) { r.animateAng(r.ang - 90f) { over.invalidate() }; rLastTap = 0L }               // double tap: −90°
                    else {
                        rLastTap = e.eventTime
                        val d = r.dial().also { screenPts(it) }
                        if (hypot(e.x - d[0], e.y - d[1]) < 30f * resources.displayMetrics.density) {  // tap the dial: nearest snap angle
                            val cur = ((r.ang % 360f) + 360f) % 360f
                            r.animateAng(Ruler.snapAngles(r.kind).minBy { abs(it - cur) }) { over.invalidate() }
                        }
                    }
                    over.invalidate()
                }
                val was = rMode != 0
                if (rMode in 1..2 && r.settle(RectF(0f, 0f, width.toFloat(), height.toFloat()).also { worldRect(it) }, PAGE_W, 24f * density() / scale)) showRuler(null)
                rMode = 0; over.invalidate(); return was
            }
            MotionEvent.ACTION_CANCEL -> { val was = rMode != 0; rMode = 0; return was }
            else -> return rMode != 0
        }
        return true
    }
    /** The pen event with its position moved onto the ruler edge — the ink engine draws a straight line along it. */
    private fun snapEvent(e: MotionEvent, idx: Int): MotionEvent {
        val w = world(e.getX(idx), e.getY(idx)); val p = rulerEdge!!(w); rawSnap = p
        val s = toScreen(p[0], p[1])
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = e.getPointerId(idx); toolType = e.getToolType(idx) })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { x = s[0]; y = s[1]; pressure = if (tool == "pen" && prefs.penKind == "natural") curvePressure(e.getPressure(idx).coerceIn(0f, 1f), prefs.pressCurve) else e.getPressure(idx); size = e.getSize(idx) })
        val action = when (e.actionMasked) { MotionEvent.ACTION_DOWN -> MotionEvent.ACTION_DOWN; MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
        return MotionEvent.obtain(e.downTime, e.eventTime, action, 1, props, coords, e.metaState, e.buttonState, 1f, 1f, e.deviceId, 0, e.source, e.flags)
    }
    private var rawSnap = floatArrayOf(0f, 0f)
    private val freeTape = FreeTape()
    private val polyConn = PolyConn()
    private var tapeStart: FloatArray? = null; private var tapeEnd: FloatArray? = null
    private var penDownAt = 0L; private var penDownPt = floatArrayOf(0f, 0f)

    // ------------------------------------------------------------------ lasso
    private val lassoPath = Path(); private val lassoPts = ArrayList<FloatArray>()
    private var selected: List<Item> = emptyList()
    /** The closed lasso polygon (world units) while a multi-selection is active, for the fill tint (Notewise lu.m0);
     *  null for a single-element selection, which already gets its own frame outline. Carried through move/resize/
     *  rotate by the same matrix as the selected strokes (commitFrame) so it stays put on the content. */
    private var selShapePath: Path? = null
    private var dragFrom: FloatArray? = null; private var dragOffset = floatArrayOf(0f, 0f)
    val selectionCount get() = selected.size + selEls.size
    /** The lassoed strokes' own data, for handwriting recognition ("Copy as text"). */
    fun selectedStrokeData(): List<StrokeData> = selected.map { it.data }
    // ---- oriented selection frame (Selection.kt): one matrix for strokes + elements; F1 in NOTEWISE_MAP.md
    private var selEls: Set<String> = emptySet()           // element ids in a multi selection (lasso)
    private var selFrame: Frame? = null                     // kept tilted after a rotation, until deselect
    private var gMode = 0                                   // 0 none · 1 move · 2 resize · 3 rotate
    private var gCorner = 0; private var gStart: Frame? = null; private var gNow: Frame? = null
    private var gDown = floatArrayOf(0f, 0f); private var gAng0 = 0f
    private var snapGuides: List<FloatArray> = emptyList()   // F9/F11: magenta guide lines while a move is snapped (Snap.kt)
    var onAngle: ((Float?) -> Unit)? = null                 // selection angle for the angle chip (null = nothing selected)
    private fun selElements(): List<Element> = when {
        selectedElement != null && selected.isEmpty() && selEls.isEmpty() -> listOf(selectedElement!!)
        else -> doc.elements.filter { it.id in selEls }
    }
    private fun currentFrame(): Frame? {
        if (selected.isEmpty() && selEls.isEmpty() && selectedElement == null) return null
        selFrame?.let { return it }
        val els = selElements()
        return if (selected.isEmpty() && els.size == 1) els[0].let { Frame(it.cx, it.cy, it.w, it.h, it.rot) }
        else frameAround(selected.map { it.box }, els)
    }
    private fun density() = resources.displayMetrics.density
    /** Screen position of the rotate handle: just below the middle of the frame's bottom edge (circle_to_lasso.gif). */
    private fun rotateHandle(f: Frame): FloatArray {
        val b = f.toWorld(0f, f.h / 2); screenPts(b)
        val a = Math.toRadians(f.ang.toDouble()); val off = 46f * density()   // clear of the bottom connector button (16dp out)
        return floatArrayOf(b[0] - off * Math.sin(a).toFloat(), b[1] + off * Math.cos(a).toFloat())
    }
    private fun lockAspect() = selected.isEmpty() && selElements().singleOrNull()?.type == "image"
    private fun frameDown(sx: Float, sy: Float, w: FloatArray): Boolean {
        val f = currentFrame() ?: return false
        if (spread && pageAtScreen(sx, sy) != pgY(f.cy)) return false   // handles live on the selection's own page
        val rh = rotateHandle(f); val r = 22f * density()
        gMode = when {
            near(sx, sy, rh[0], rh[1], r) -> 3
            vertexShape() == null && f.corners().indexOfFirst { c -> val s = floatArrayOf(c[0], c[1]); screenPts(s); near(sx, sy, s[0], s[1], r) }.also { gCorner = it } >= 0 -> 2
            vertexShape() == null && !lockAspect() && sideAt(f, pageMatrix(pgY(f.cy)), sx, sy, r).also { if (it >= 0) gCorner = 4 + it } >= 0 -> 2
            f.contains(w[0], w[1]) -> 1
            else -> 0
        }
        if (gMode == 0) return false
        gStart = f; gNow = f; gDown = w; gAng0 = Frame.pointerAngle(f.cx, f.cy, w[0], w[1])
        return true
    }
    private fun frameMove(w: FloatArray, multi: Boolean = false) {
        val s = gStart ?: return
        snapGuides = emptyList()
        val snapOn = !multi   // a second finger held down = free move
        gNow = when (gMode) {
            1 -> {
                val moved = s.copy(cx = s.cx + w[0] - gDown[0], cy = s.cy + w[1] - gDown[1])
                if (snapOn) { val r = snapMove(moved); snapGuides = r.guides; r.frame } else moved
            }
            2 -> {
                val keep = lockAspect()
                if (gCorner >= 4) resizeSide(s, gCorner - 4, w) else if (snapOn) snapResize(s, w, keep) else resizeFrame(s, gCorner, w, keep)
            }
            3 -> s.copy(ang = Frame.norm((s.ang + Frame.norm(Frame.pointerAngle(s.cx, s.cy, w[0], w[1]) - gAng0)).let { a -> if (snapOn && snapFlag("snapAngle", true)) Frame.snapAngle(a) else a }))
            else -> s
        }
        onAngle?.invoke(gNow?.ang)
        over.invalidate(); page.invalidate()
    }
    /** F9/F11: snap [moved] against every other element/stroke and the page centre lines (Snap.kt). */
    /** Wave 37 snap switches (SettingsW37 "Snap to align"); stored beside Prefs in the same file. */
    private fun snapFlag(k: String, d: Boolean) = prefs.p.getBoolean(k, d)
    private fun snapOthers(): List<RectF> {
        val excludeEls = selElements().map { it.id }.toSet()
        val others = ArrayList<RectF>()
        doc.elements.forEach { e -> if (e.id !in excludeEls) others += RectF(e.x, e.y, e.x + e.w, e.y + e.h) }
        items.forEach { it2 -> if (it2 !in selected) others += it2.box }
        return others
    }
    private fun snapMove(moved: Frame): Snap.Result {
        val p = (moved.cy / PAGE_H).toInt().coerceIn(0, doc.pages - 1)
        return Snap.compute(moved, if (prefs.snapToObjects) snapOthers() else emptyList(), p * PAGE_H, (p + 1) * PAGE_H, 8f * density() / scale, snapFlag("snapGuide", true), snapFlag("snapFrame", false))   // ~8 dp in world units
    }
    /** Resize with the dragged corner snapped to other objects' lines / page centre (unrotated frames only), then the aspect snapped to 1:1 or the original. */
    private fun snapResize(s: Frame, w: FloatArray, keep: Boolean): Frame {
        val th = 8f * density() / scale
        val pt = w.copyOf(); val guides = ArrayList<FloatArray>()
        if (s.ang == 0f) {
            val pg = (w[1] / PAGE_H).toInt().coerceIn(0, doc.pages - 1)
            val xs = ArrayList<Float>().apply { if (snapFlag("snapGuide", true)) add(PAGE_W / 2f) }; val ys = ArrayList<Float>().apply { if (snapFlag("snapGuide", true)) add((pg + 0.5f) * PAGE_H) }
            (if (prefs.snapToObjects) snapOthers() else emptyList()).forEach { o -> xs += listOf(o.left, o.centerX(), o.right); ys += listOf(o.top, o.centerY(), o.bottom) }
            xs.minByOrNull { abs(it - w[0]) }?.takeIf { abs(it - w[0]) < th }?.let { pt[0] = it; guides += floatArrayOf(it, pg * PAGE_H, it, (pg + 1) * PAGE_H) }
            ys.minByOrNull { abs(it - w[1]) }?.takeIf { abs(it - w[1]) < th }?.let { pt[1] = it; guides += floatArrayOf(0f, it, PAGE_W, it) }
        }
        snapGuides = guides
        val r = resizeFrame(s, gCorner, pt, keep)
        if (keep || !snapFlag("snapAspect", true) || s.h <= 0f || r.h <= 0f) return r
        val ratio = r.w / r.h
        val target = listOf(1f, s.w / s.h).minByOrNull { abs(ratio - it) } ?: return r
        if (abs(ratio - target) / target > 0.04f) return r
        var nw = r.w; var nh = r.h
        if (ratio > target) nh = nw / target else nw = nh * target
        val opp = s.cornerLocal((gCorner + 2) % 4); val q = s.toLocal(pt[0], pt[1])
        val c = s.toWorld(opp[0] + (if (q[0] >= opp[0]) nw else -nw) / 2, opp[1] + (if (q[1] >= opp[1]) nh else -nh) / 2)
        snapGuides = emptyList()
        return Frame(c[0], c[1], nw, nh, s.ang)
    }
    /** Apply old frame → new frame to everything selected, as one undo step. */
    private fun commitFrame(from: Frame, to: Frame) {
        if (from == to) return
        val m = from.matrixTo(to)
        selShapePath?.transform(m)
        val sx = if (from.w > 0f) to.w / from.w else 1f; val sy = if (from.h > 0f) to.h / from.h else 1f
        val newItems = selected.map { Item(transformStroke(it.data, m, sx, sy)) }
        val ids = selElements().map { it.id }.toSet()
        val before = doc.elements.toList()
        val after = before.map { e -> if (e.id !in ids) e else transformElement(e, from, to).let { n ->
            if (n.type in setOf("text", "sticky")) n.copy(h = measuredHeight(n)) else n } }
        apply(Op(selected, newItems, before to after))
        selected = newItems
        selFrame = to
        selectedElement?.let { se -> after.firstOrNull { it.id == se.id }?.let { selectedElement = it; onElement?.invoke(it) } }
        onAngle?.invoke(to.ang)
    }
    /** Perspective.kt: warp the selection's strokes through the edge-adjusted quad; elements only move. One undo step. */
    fun perspectiveSelection(top: Float, bottom: Float, left: Float, right: Float) {
        val m = Perspective.matrix(currentFrame() ?: return, top, bottom, left, right) ?: return
        val newItems = selected.map { Item(transformStroke(it.data, m, 1f, 1f)) }
        val ids = selElements().map { it.id }.toSet(); val before = doc.elements.toList()
        apply(Op(selected, newItems, before to before.map { if (it.id in ids && it.type != "connector") Perspective.moveElement(it, m) else it }))
        selected = newItems; selFrame = null; over.invalidate(); page.invalidate()
    }
    /** Wave 19: mirror the selection about its own vertical ([horizontal]) or horizontal axis; one undo step. */
    fun flipSelection(horizontal: Boolean) {
        val f = currentFrame() ?: return; val m = flipMatrix(f, horizontal)
        selShapePath?.transform(m)
        val newItems = selected.map { Item(transformStroke(it.data, m, 1f, 1f)) }
        val ids = selElements().map { it.id }.toSet(); val before = doc.elements.toList()
        apply(Op(selected, newItems, before to before.map { if (it.id in ids) flipElement(it, f, m, horizontal) else it }))
        selected = newItems
        selectedElement?.let { se -> doc.elements.firstOrNull { it.id == se.id }?.let { selectedElement = it; onElement?.invoke(it) } }
        over.invalidate(); page.invalidate()
    }
    val selectionAngle: Float? get() = currentFrame()?.ang
    /** The angle chip: type an exact angle. */
    fun setSelectionAngle(deg: Float) { val f = currentFrame() ?: return; commitFrame(f, f.copy(ang = Frame.norm(deg))); over.invalidate() }
    // corner-handle resize of a lasso selection (shapes are strokes, so this is how they get resized)
    private var selResize = -1; private var selAnchor = floatArrayOf(0f, 0f); private var selStartBox: RectF? = null
    private var selSx = 1f; private var selSy = 1f
    private fun selScaleMatrix() = if (selResize < 0) null else Matrix().apply { setScale(selSx, selSy, selAnchor[0], selAnchor[1]) }
    private fun selHandleAt(sx: Float, sy: Float): Int {
        val r = RectF(selectionBox() ?: return -1); screenRect(r)
        return listOf(r.left to r.top, r.right to r.top, r.right to r.bottom, r.left to r.bottom)
            .indexOfFirst { hypot(it.first - sx, it.second - sy) < 40f }
    }
    private fun selectionBox() = if (selected.isEmpty()) null else RectF(selected.minOf { it.box.left }, selected.minOf { it.box.top }, selected.maxOf { it.box.right }, selected.maxOf { it.box.bottom })
    fun selectionRect(): RectF? = selectionBox()
    /** World-space AABB of the whole lasso selection (strokes + elements), for "Zoom to selection". */
    fun selectionWorldBounds(): RectF? = currentFrame()?.corners()?.let { c ->
        RectF(c.minOf { p -> p[0] }, c.minOf { p -> p[1] }, c.maxOf { p -> p[0] }, c.maxOf { p -> p[1] })
    }
    /** Selection bounds in this view's pixel space (follows pan/zoom); null when nothing is selected. */
    fun selectionScreenBounds(): RectF? = selectionWorldBounds()?.let { screenRect(RectF(it)) }?.apply {
        val d = density(); left -= 30 * d; right += 30 * d; top -= 30 * d; bottom += 64 * d   // + handle reach (rotate knob below), so the floating bar never covers them
    }
    fun clearSelection() {
        if (selected.isNotEmpty() || selEls.isNotEmpty()) { selected = emptyList(); selEls = emptySet(); onSelection?.invoke(0) }
        selFrame = null; selShapePath = null; gMode = 0; if (selectedElement == null) onAngle?.invoke(null); over.invalidate()
    }
    /** Group id present on anything already picked (strokes or elements) pulls in every other stroke/element
     *  sharing it, so tapping or lassoing one member of a group selects the whole group. */
    private fun expandGroup(strokes: List<Item>, elIds: Set<String>): Pair<List<Item>, Set<String>> {
        val gids = (strokes.mapNotNull { it.data.g } + doc.elements.filter { it.id in elIds }.mapNotNull { it.g }).toSet()
        if (gids.isEmpty()) return strokes to elIds
        val moreStrokes = items.filter { it.data.g in gids }
        val moreEls = doc.elements.filter { it.g in gids }.map { it.id }
        return (strokes + moreStrokes).distinct() to (elIds + moreEls)
    }
    private fun finishLasso() {
        if (lassoPts.size < 3) { lassoPts.clear(); over.invalidate(); return }
        val p = Path().apply { moveTo(lassoPts[0][0], lassoPts[0][1]); lassoPts.forEach { lineTo(it[0], it[1]) }; close() }
        val b = RectF(); p.computeBounds(b, true)
        val region = Region().apply { setPath(p, Region(b.left.toInt() - 1, b.top.toInt() - 1, b.right.toInt() + 1, b.bottom.toInt() + 1)) }
        val encl = prefs.lassoEnclosed; val tg = prefs.lassoTargets
        var sel = if (tg == "objects") emptyList() else items.filter { RectF.intersects(it.box, b) && it.data.pts.count { q -> region.contains(q[0].toInt(), q[1].toInt()) }.let { n -> if (encl) n == it.data.pts.size else n * 2 >= it.data.pts.size } }
        // objects: fully enclosed, or the lasso drawn inside the object (lasso_select_locked_objects.gif); locked ones sit out
        val loop = lassoPts.toList()
        val els = if (tg == "strokes") emptyList() else doc.elements.filter { e -> (prefs.lassoLocked || !e.lock) && (e.corners().all { region.contains(it[0].toInt(), it[1].toInt()) } || (!encl && loop.all { e.contains(it[0], it[1]) })) }
        lassoPts.clear(); selFrame = null
        val (esel, eids) = expandGroup(sel, els.map { it.id }.toSet())
        sel = esel
        if (sel.isEmpty() && eids.size == 1) { selEls = emptySet(); selShapePath = null; selectElement(doc.elements.first { it.id in eids }); return }
        selected = sel
        selEls = eids
        selShapePath = if (selected.isNotEmpty() || selEls.isNotEmpty()) Path(p) else null
        onSelection?.invoke(selected.size + selEls.size); onAngle?.invoke(if (selected.isEmpty() && selEls.isEmpty()) null else currentFrame()?.ang); over.invalidate()
        if (prefs.lassoShot && (selected.isNotEmpty() || selEls.isNotEmpty())) Wave24.lassoShot(context, this, "Lasso")
    }
    fun deleteSelection() {
        if (selected.isNotEmpty() || selEls.isNotEmpty()) {
            val before = doc.elements.toList(); val after = before.filter { it.id !in selEls }
            apply(Op(selected, emptyList(), if (selEls.isEmpty()) null else before to after))
        }
        clearSelection()
    }
    /** "Convert to text": one undo step swaps the lassoed strokes for a text Element at their bounding box, font sized from the ink height per line. */
    fun replaceSelectionWithText(text: String) {
        if (selected.isEmpty() || text.isBlank()) return
        val box = RectF(selected[0].box); selected.forEach { box.union(it.box) }
        val lines = text.count { it == '\n' } + 1
        // ponytail: 0.6 = rough ink-height to font-size ratio; tune on device
        val base = Element(type = "text", x = box.left, y = box.top, w = maxOf(box.width(), 240f), h = 60f, text = text, size = (box.height() / lines * 0.6f).coerceIn(18f, 80f))
        val el = base.copy(h = measuredHeight(base))
        val before = doc.elements.toList()
        apply(Op(selected, emptyList(), before to before + el))
        clearSelection(); over.invalidate()
    }
    private fun shapeElement(s: Shape, end: FloatArray?, col: String, wid: Float): Element = prefs.styleShape(shapeElement0(s, end, col, wid))
    private fun shapeElement0(s: Shape, end: FloatArray?, col: String, wid: Float): Element = when (s.kind) {
        "rect", "ellipse" -> Shapes.fromFrame(s.kind, s.corners, col, wid)
        "tri", "poly" -> Shapes.fromPoints(s.kind, s.corners, col, wid)
        "arrow" -> Wave17.connectorFor(doc.elements, s.corners[0], s.corners[1], col, wid, true) ?: Shapes.fromPoints("arrow", listOf(s.corners[0], s.corners[1]), col, wid)
        "arrow2" -> Shapes.fromPoints("arrow", listOf(s.corners[0], s.corners[1]), col, wid).copy(heads = "both")
        "curve" -> Shapes.fromPoints("curve", s.corners, col, wid)
        else -> Wave17.connectorFor(doc.elements, s.a, end ?: s.b, col, wid, false) ?: Shapes.fromPoints("line", listOf(s.a, end ?: s.b), col, wid)
    }
    /** "To shape": each lassoed pen stroke the shape classifier recognises becomes a shape element; one undo step.
     *  Returns how many were converted. ponytail: open strokes only convert when the model is confident (else handwriting would all become lines). */
    fun selectionToShapes(): Int {
        val els = ArrayList<Element>(); val old = ArrayList<Item>()
        for (it in selected) {
            val d = it.data; if (d.t == "hl" || d.pts.size < 8) continue
            val pts = d.pts
            val diag = hypot(it.box.width(), it.box.height())
            val closed = hypot(pts[0][0] - pts.last()[0], pts[0][1] - pts.last()[1]) < 0.3f * diag && min(it.box.width(), it.box.height()) > 15f
            val s = recognise(pts)
            if (lastGuess == null && !closed) continue
            if (lastGuess != null && lastGuess!!.second < 0.35f) continue
            els += shapeElement(s, null, d.c, d.w * 0.6f); old += it
        }
        if (els.isEmpty()) return 0
        val before = doc.elements.toList()
        apply(Op(old, emptyList(), before to before + els))
        selected = selected.filter { it !in old }; onSelection?.invoke(selected.size + selEls.size); over.invalidate()
        return els.size
    }
    /** "Straighten": nearly-straight pen strokes become two-point straight strokes (same style); one undo step. */
    fun straightenSelection(): Int {
        val old = ArrayList<Item>(); val new = ArrayList<Item>()
        for (it in selected) {
            val d = it.data; if (d.pts.size < 3) continue
            val a = d.pts.first(); val b = d.pts.last(); val len = hypot(b[0] - a[0], b[1] - a[1])
            if (len < 20f) continue
            val dev = d.pts.maxOf { p -> abs((b[0] - a[0]) * (p[1] - a[1]) - (b[1] - a[1]) * (p[0] - a[0])) / len }
            if (dev > len * 0.06f) continue
            val pr = d.pts.map { it[2] }.average().toFloat()
            old += it; new += Item(d.copy(pts = densify(listOf(a, b)).map { q -> floatArrayOf(q[0], q[1], pr) }))
        }
        if (old.isEmpty()) return 0
        apply(Op(old, new))
        selected = selected.map { s -> new.getOrNull(old.indexOf(s)) ?: s }; over.invalidate()
        return old.size
    }
    fun duplicateSelection() {
        val copies = selected.map { it.moved(24f, 24f) }
        val els = doc.elements.filter { it.id in selEls }.map { it.copy(id = Element(type = it.type, x = 0f, y = 0f, w = 0f, h = 0f).id, x = it.x + 24f, y = it.y + 24f) }
        if (copies.isNotEmpty() || els.isNotEmpty()) {
            val before = doc.elements.toList()
            apply(Op(emptyList(), copies, if (els.isEmpty()) null else before to before + els))
        }
        selected = copies; selEls = els.map { it.id }.toSet(); selFrame = selFrame?.let { it.copy(cx = it.cx + 24f, cy = it.cy + 24f) }
        selShapePath?.transform(Matrix().apply { setTranslate(24f, 24f) })
        onSelection?.invoke(selected.size + selEls.size); over.invalidate()
    }
    fun recolourSelection(c: String) {
        val now = selected.map { it.recoloured(c) }
        val ids = selElements().filter { it.type == "shape" }.map { it.id }.toSet()
        val before = doc.elements.toList(); val after = before.map { if (it.id in ids) it.copy(c = c) else it }
        if (now.isNotEmpty() || ids.isNotEmpty()) apply(Op(selected, now, if (ids.isEmpty()) null else before to after))
        selected = now; selectedElement?.let { se -> after.firstOrNull { it.id == se.id }?.let { selectedElement = it; onElement?.invoke(it) } }
        over.invalidate()
    }

    // ---- clipboard (Clipboard.kt, Notewise qx.y): copy/cut/paste of a lasso selection, strokes + elements
    /** Quick-control edits on the lasso: width / line type (solid = null) / highlighter opacity % on strokes; width and line type also on shape elements. One undo step. */
    fun restyleSelection(w: Float? = null, ls: String? = null, opacity: Int? = null) {
        val now = selected.map { val d = it.data
            Item(d.copy(w = w ?: d.w, ls = if (ls == null) d.ls else if (ls == "solid") null else ls,
                c = if (opacity != null && d.t == "hl") withHlAlpha(d.c.takeLast(6), opacity) else d.c)) }
        val before = doc.elements.toList()
        val after = before.map { if (it.id in selEls && it.type == "shape") it.copy(size = w ?: it.size, lt = ls ?: it.lt) else it }
        if (now.isNotEmpty() || after != before) apply(Op(selected, now, if (after == before) null else before to after))
        selected = now; over.invalidate()
    }
    fun selectionStyle(): StrokeData? = selected.firstOrNull()?.data
    fun copySelection() { if (selected.isNotEmpty() || selEls.isNotEmpty()) Clipboard.set(selected.map { it.data }, selElements()) }
    fun cutSelection() { copySelection(); deleteSelection() }
    /** Places the clipboard centred on the visible viewport, with fresh element ids, and selects the pasted
     *  copy so it can be dragged into place right away — same UX as duplicateSelection. */
    fun pasteClipboard() = pasteData(Clipboard.strokesCopy(), Clipboard.elementsCopy())
    /** Shared by paste and sticker insert: [strokes]/[els] must already be private copies (ids are refreshed here). */
    fun pasteData(strokes: List<StrokeData>, els: List<Element>) {
        val srcItems = strokes.map { Item(it) }
        val srcEls = els
        if (srcItems.isEmpty() && srcEls.isEmpty()) return
        val boxes = srcItems.map { it.box } + srcEls.map { RectF(it.x, it.y, it.x + it.w, it.y + it.h) }
        val l = boxes.minOf { it.left }; val r = boxes.maxOf { it.right }; val t = boxes.minOf { it.top }; val b = boxes.maxOf { it.bottom }
        val target = visibleCenter()
        val dx = target[0] - (l + r) / 2; val dy = target[1] - (t + b) / 2
        val newItems = srcItems.map { it.moved(dx, dy) }
        val newEls = srcEls.map { it.copy(id = Element(type = it.type, x = 0f, y = 0f, w = 0f, h = 0f).id, x = it.x + dx, y = it.y + dy) }
        val before = doc.elements.toList()
        apply(Op(emptyList(), newItems, if (newEls.isEmpty()) null else before to before + newEls))
        selected = newItems; selEls = newEls.map { it.id }.toSet(); selFrame = null; selShapePath = null
        onSelection?.invoke(selected.size + selEls.size); onAngle?.invoke(if (selected.isEmpty() && selEls.isEmpty()) null else currentFrame()?.ang)
        over.invalidate()
    }
    // ---- stickers (Stickers.kt): the lasso selection saved as a reusable, origin-normalised snippet
    fun saveSelectionAsSticker(name: String): Boolean {
        val strokes = selected.map { it.data }; val els = selElements()
        val f = frameAround(selected.map { it.box }, els) ?: return false
        val thumb = renderSticker(strokes, els, f)
        return Stickers.save(context, name, strokes, els, f.cx - f.w / 2, f.cy - f.h / 2, thumb, assetsDir)
    }
    private fun renderSticker(strokes: List<StrokeData>, els: List<Element>, f: Frame): Bitmap {
        val pad = 12f; val k = 256f / maxOf(f.w, f.h, 1f)
        val bmp = Bitmap.createBitmap(((f.w + 2 * pad) * k).toInt().coerceAtLeast(1), ((f.h + 2 * pad) * k).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); c.drawColor(parseColour(doc.tpl.bg) or (0xff shl 24))
        val box = RectF(f.cx - f.w / 2 - pad, f.cy - f.h / 2 - pad, f.cx + f.w / 2 + pad, f.cy + f.h / 2 + pad)
        val m = Matrix().apply { postTranslate(-box.left, -box.top); postScale(k, k) }
        c.save(); c.concat(m); drawInk(c, strokes.map { Item(it) }, m, box); els.forEach { drawElement(c, it) }; c.restore()
        return bmp
    }
    // ---- grouping (optional `g` id on StrokeData/Element, Notewise ft.g.w): one shared id, expanded back to
    // the full membership on tap/lasso (see expandGroup, above finishLasso)
    private fun setSelectionGroup(gid: String?) {
        val now = selected.map { Item(it.data.copy(g = gid)) }
        val before = doc.elements.toList(); val after = before.map { if (it.id in selEls) it.copy(g = gid) else it }
        if (now.isNotEmpty() || selEls.isNotEmpty()) apply(Op(selected, now, if (selEls.isEmpty()) null else before to after))
        selected = now
        over.invalidate()
    }
    // ---- links (optional `link` on StrokeData/Element): underline when drawn, finger tap follows (onSingleTapConfirmed)
    var onLink: ((String) -> Unit)? = null
    fun selectionLink(): String? = selected.firstNotNullOfOrNull { it.data.link } ?: selElements().firstNotNullOfOrNull { it.link }
    fun setSelectionLink(link: String?) {
        val now = selected.map { Item(it.data.copy(link = link)) }
        val before = doc.elements.toList(); val after = before.map { if (it.id in selEls) it.copy(link = link) else it }
        if (now.isNotEmpty() || selEls.isNotEmpty()) apply(Op(selected, now, if (selEls.isEmpty()) null else before to after))
        selected = now
        over.invalidate()
    }
    /** Strokes sharing a link on one page read as one linked span: one box, one underline. */
    private fun linkSpans(): List<Pair<String, RectF>> {
        val by = LinkedHashMap<Pair<String, Int>, RectF>()
        for (it in items) { val l = it.data.link ?: continue; by.getOrPut(l to pageOf(it.data.pts[0][1])) { RectF(it.box) }.union(it.box) }
        return by.map { (k, v) -> k.first to v }
    }
    private val linkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF4A90E2.toInt(); strokeWidth = 3f; alpha = 170; strokeCap = Paint.Cap.ROUND }
    private fun followLinkAt(sx: Float, sy: Float): Boolean {
        val w = world(sx, sy); val slop = 14f * density() / scale
        val el = elementAt(w[0], w[1], includeLocked = true)?.takeIf { it.link != null }
        val hit = el?.link ?: linkSpans().lastOrNull { (_, b) -> RectF(b).apply { inset(-slop, -slop) }.contains(w[0], w[1]) }?.first ?: return false
        onLink?.invoke(hit); return true
    }
    fun groupSelection() = setSelectionGroup("g" + java.lang.Long.toString(System.nanoTime(), 36))
    fun ungroupSelection() {
        if (selected.none { it.data.g != null } && doc.elements.none { it.id in selEls && it.g != null }) return
        setSelectionGroup(null)
    }

    // ------------------------------------------------------------------ input
    private var strokeId: InProgressStrokeId? = null
    private val strokeTool = HashMap<InProgressStrokeId, String>()
    private var penPointer = -1
    private var fingerScrolling = false
    private val holdRedo = Runnable { if (!tapDone && tapFingers == 2 && twoTapMoved < 30f) { tapDone = true; redo() } }   // two-finger tap-and-hold = redo
    private var twoTapDown = 0L; private var twoTapMoved = 0f; private var tapFingers = 0; private var tapDone = false
    private var lastX = 0f; private var lastY = 0f
    private var velocity: android.view.VelocityTracker? = null
    // hold-to-shape
    private val rawPts = ArrayList<FloatArray>()
    private var shape: Shape? = null; private var shapeEnd: FloatArray? = null; private var shapeStart: FloatArray? = null
    private var stillSince = 0L; private var stillAt = floatArrayOf(0f, 0f)
    // pull past the last page to add one
    private var pull = 0f; private var pullHeld = 0L
    private val pullThreshold get() = 140f * resources.displayMetrics.density * 0.62f

    private val scaleDetector = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            if (zoomLocked) return true
            val ns = (scale * d.scaleFactor).coerceIn(fit * 0.5f, fit * 4f)
            tx = d.focusX - (d.focusX - tx) * ns / scale; ty = d.focusY - (d.focusY - ty) * ns / scale
            scale = ns; clamp(); applyView(); return true
        }
        override fun onScaleEnd(d: ScaleGestureDetector) = page.viewMoved()
    })
    private val tapDetector = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        // circle to lasso (Notewise): draw a loop with the pen, then hold a finger on it → it becomes the selection
        override fun onLongPress(e: MotionEvent) {
            if (!prefs.circleToLasso || e.pointerCount > 1) return
            val loop = items.lastOrNull { isLoop(it.data.pts) && it.data.pts.any { q ->
                val s = floatArrayOf(q[0], q[1]); screenPts(s); hypot(s[0] - e.x, s[1] - e.y) < 28f * resources.displayMetrics.density } } ?: return
            fingerScrolling = false
            apply(Op(listOf(loop), emptyList()))
            clearSelection(); selectElement(null)
            lassoPts.clear(); loop.data.pts.forEach { lassoPts += floatArrayOf(it[0], it[1]) }
            finishLasso(); over.pulse()
            Haptics.heavy(this@NoteCanvas)
        }
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (tool == "lasso" || selected.isNotEmpty() || selEls.isNotEmpty() || selectedElement != null || e.pointerCount > 1) return false
            world(e.x, e.y).let { w -> elementAt(w[0], w[1], setOf("video"))?.let { playVideo(it); return true } }
            if (followLinkAt(e.x, e.y)) return true
            if (!doc.pdf || Build.VERSION.SDK_INT < 35 || tapFingers > 1) return false
            val u = page.linkAt(world(e.x, e.y)) ?: return false
            if (u.scheme != "http" && u.scheme != "https") return false
            // lecture-note ▶ links (cat.home/guides/vlc.html?id=&t=): straight into VLC at that second.
            // Going through the browser page failed: Firefox won't follow its JS intent:// redirect.
            val id = u.getQueryParameter("id")
            if (u.path?.endsWith("/vlc.html") == true && id != null) {
                val t = u.getQueryParameter("t")?.toLongOrNull() ?: 0L; val e = u.getQueryParameter("e")?.toLongOrNull()
                // with an end: the laptop cuts just that topic (cat.home/clip, tools/clipd.py) so VLC stops there
                val v = android.net.Uri.parse(if (e != null) "${u.scheme}://${u.host}/clip?id=$id&t=$t&e=$e"
                    else "${u.scheme}://${u.host}/jf/Videos/$id/stream?static=true&MediaSourceId=$id")
                val i = android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(v, "video/*")
                    .setPackage("org.videolan.vlc").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra("position", if (e != null) 0L else t * 1000L)
                    .putExtra("title", u.getQueryParameter("n") ?: "Lecture")
                try { context.startActivity(i); return true } catch (_: Exception) {}   // no VLC: fall through to the browser
            }
            try { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, u).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
            return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (viewLocked || zoomLocked || !prefs.doubleTapZoom) return false
            if (zoom > 1.4f) zoomToFit() else animateZoom(2f, e.x, e.y)
            return true
        }
    })

    private fun isLoop(p: List<FloatArray>): Boolean {
        if (p.size < 10) return false
        val w = p.maxOf { it[0] } - p.minOf { it[0] }; val h = p.maxOf { it[1] } - p.minOf { it[1] }
        return min(w, h) > 20f && hypot(p[0][0] - p.last()[0], p[0][1] - p.last()[1]) < 0.3f * hypot(w, h)
    }
    private fun isPen(e: MotionEvent, i: Int) = e.getToolType(i).let { it == MotionEvent.TOOL_TYPE_STYLUS || it == MotionEvent.TOOL_TYPE_ERASER }
    // Xiaomi Focus Pen Pro's side button arrives from a device NAMED "...Pen Pro Mouse" (key 194): classify by tool type, never by device name.
    private fun isMouse(e: MotionEvent, i: Int) = e.getToolType(i) == MotionEvent.TOOL_TYPE_MOUSE
    private fun wantsErase(e: MotionEvent, i: Int) = tool == "eraser" || e.getToolType(i) == MotionEvent.TOOL_TYPE_ERASER ||
        (prefs.buttonAction == "eraser" && buttonDown(e))
    private fun buttonDown(e: MotionEvent) = PenButton.held || (e.buttonState and PenButton.MASK) != 0
    // pen button mapped to another tool: that tool for this one stroke, restored on lift
    private var toolBefore: String? = null
    private var lastTool = "pen"
    private fun buttonTool(e: MotionEvent) {
        if (toolBefore != null || !buttonDown(e)) return
        val to = when (prefs.buttonAction) { "lasso" -> "lasso"; "hl" -> "hl"; "pen" -> "pen"; "laser" -> "laser"; "last" -> lastTool; else -> return }
        if (to == tool) return
        toolBefore = tool; tool = to
    }
    /** Wave20: pen parked at the start of a stroke swaps to eraser/lasso for this stroke (restored on lift). */
    private fun stylusHold(e: MotionEvent, idx: Int) {
        val id = strokeId ?: return
        live.cancelStroke(id, e); strokeId = null
        if (toolBefore == null) toolBefore = tool
        if (prefs.stylusHold == "lasso") { tool = "lasso"; clearSelection(); selectElement(null); lassoPts.clear(); lassoPts += world(e.getX(idx), e.getY(idx)) }
        else { tool = "eraser"; startErase(); eraseAt(e.getX(idx), e.getY(idx)) }
        Haptics.heavy(this)
    }
    private fun restoreTool() { toolBefore?.let { if (it != tool) lastTool = tool; tool = it }; toolBefore = null }

    // pens report their button three different ways (buttonState, hover BUTTON_PRESS, stylus key codes);
    // hovering is where most of them say it, so track it here as well as on touch
    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_SCROLL && isMouse(e, 0)) {
            if (viewLocked) return true
            scroller.forceFinished(true)
            val v = e.getAxisValue(MotionEvent.AXIS_VSCROLL); val h = e.getAxisValue(MotionEvent.AXIS_HSCROLL)
            if ((e.metaState and android.view.KeyEvent.META_CTRL_ON) != 0 && !zoomLocked) setZoom(zoom * Math.pow(1.1, v.toDouble()).toFloat(), e.x, e.y)
            else { val step = 64f * density(); tx += h * step; ty += v * step; clamp(); applyView() }
            return true
        }
        if (isPen(e, 0)) {
            val held = (e.buttonState and PenButton.MASK) != 0
            if (held != PenButton.held) { PenButton.held = held; PenButton.report(context, "hover", e.actionMasked, e.buttonState, e.getToolType(0)) }
            if (tool == "eraser" || (prefs.hoverCursor && (tool == "pen" || tool == "hl"))) when (e.actionMasked) {
                MotionEvent.ACTION_HOVER_MOVE -> { eraserCursor = floatArrayOf(e.x, e.y); over.invalidate() }
                MotionEvent.ACTION_HOVER_EXIT -> { eraserCursor = null; over.invalidate() }
            }
        }
        return super.onGenericMotionEvent(e)
    }

    private fun currentBrush() = if (tool == "hl") brushFor("hl", null, prefs.hlColour, prefs.hlSize.toFloat(), alpha = hlAlpha(prefs.hlOpacity))
        else brushFor("pen", prefs.penKind, adaptHex(prefs.penColour, doc.tplFor(currentPage()).dark), prefs.penSize * 0.6f)

    // ---- the ONLY screen<->world path: view/inv are touched nowhere else. Two-page spread (landscape + prefs.twoPage): page p's world
    // origin (0,p*PAGE_H) is laid out at (col*(PAGE_W+GUT), row*PAGE_H), so every conversion adds/subtracts that page's offset O_p.
    // `fp` pins the page for the current gesture (set at touch-down) or overlay section, so a drag/lasso stays on the page it started on:
    // in spread, non-pen tools also clamp the pinned point to that page. Unpinned (-1): the page the point lies on (gutter -> nearest page).
    private var spread = false; private var fp = -1
    // Horizontal scroll (prefs.scrollDir): the same tiled layout with every page in one row, page p at x = p*(PAGE_W+GUT).
    private var horiz = false
    private fun updSpread() { horiz = ::doc.isInitialized && prefs.scrollDir == "horizontal" && doc.pages > 1; spread = horiz || (prefs.twoPage && width > height) }
    private fun layW() = if (horiz) doc.pages * PAGE_W + (doc.pages - 1) * GUT else if (spread) 2 * PAGE_W + GUT else PAGE_W
    private fun fitW() = if (horiz) PAGE_W else layW()
    private fun rowsN() = if (horiz) 1 else if (spread) (doc.pages + 1) / 2 else doc.pages
    private fun layTop(p: Int) = if (horiz) 0f else (if (spread) p / 2 else p) * PAGE_H
    /** Horizontal translation that centres page [p] at scale [s] (0 unless scrolling horizontally). */
    private fun txFor(p: Int, s: Float) = if (horiz) width / 2f - (offX(p) + PAGE_W / 2) * s else 0f
    private fun pgY(y: Float) = Math.floor((y / PAGE_H).toDouble()).toInt().coerceIn(0, doc.pages - 1)
    private fun offX(p: Int) = if (horiz) p * (PAGE_W + GUT) else if (spread) (p % 2) * (PAGE_W + GUT) else 0f
    private fun offY(p: Int) = if (horiz) -p * PAGE_H else if (spread) (p / 2 - p) * PAGE_H else 0f
    private fun layY(wy: Float) = if (!spread) wy else if (horiz) wy - Math.floor((wy / PAGE_H).toDouble()).toFloat() * PAGE_H else { val p = Math.floor((wy / PAGE_H).toDouble()).toInt().coerceAtLeast(0); (p / 2) * PAGE_H + (wy - p * PAGE_H) }
    private fun worldY(ly: Float) = if (!spread) ly else if (horiz) ly + pageAtLay((width / 2f - tx) / scale, 0f) * PAGE_H else { val r = Math.floor((ly / PAGE_H).toDouble()).toInt().coerceAtLeast(0); r * 2 * PAGE_H + (ly - r * PAGE_H) }
    private fun pageAtLay(lx: Float, ly: Float): Int {
        val row = Math.floor((ly / PAGE_H).toDouble()).toInt()
        if (horiz) return Math.floor((lx / (PAGE_W + GUT)).toDouble()).toInt().coerceIn(0, doc.pages - 1)
        return if (!spread) row.coerceIn(0, doc.pages - 1) else (row.coerceIn(0, (doc.pages - 1) / 2) * 2 + (if (lx > PAGE_W + GUT / 2) 1 else 0)).coerceAtMost(doc.pages - 1)
    }
    private inline fun <T> pinned(p: Int, f: () -> T): T { val o = fp; fp = p; try { return f() } finally { fp = o } }
    private fun pinDown(e: MotionEvent) { if (e.actionMasked == MotionEvent.ACTION_DOWN) fp = if (spread) pageAtScreen(e.x, e.y) else -1 }
    private fun pinUp(e: MotionEvent) { if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) fp = -1 }
    private fun worldPts(a: FloatArray) = a.also {
        inv.mapPoints(it); if (!spread) return@also
        val clamp = fp >= 0 && tool != "pen" && tool != "hl" && tool != "eraser"
        for (i in 0 until it.size - 1 step 2) {
            val p = if (fp >= 0) fp else pageAtLay(it[i], it[i + 1]); it[i] -= offX(p); it[i + 1] -= offY(p)
            if (clamp) { it[i] = it[i].coerceIn(0f, PAGE_W); it[i + 1] = it[i + 1].coerceIn(p * PAGE_H, (p + 1) * PAGE_H) }
        }
    }
    private fun screenPts(a: FloatArray) = a.also {
        if (spread) for (i in 0 until it.size - 1 step 2) { val p = if (fp >= 0) fp else pgY(it[i + 1]); it[i] += offX(p); it[i + 1] += offY(p) }
        view.mapPoints(it)
    }
    private fun worldRect(r: RectF) = r.also {
        inv.mapRect(it)
        if (spread) { val p = if (fp >= 0) fp else pageAtLay(it.centerX(), it.centerY()); it.offset(-offX(p), -offY(p)) }
    }
    private fun screenRect(r: RectF) = r.also {
        if (spread) { val p = if (fp >= 0) fp else pgY(it.centerY()); it.offset(offX(p), offY(p)) }
        view.mapRect(it)
    }
    private fun world(x: Float, y: Float) = worldPts(floatArrayOf(x, y))
    private fun toScreen(x: Float, y: Float) = screenPts(floatArrayOf(x, y))
    private fun pageMatrix(p: Int): Matrix = if (!spread) view else Matrix(view).apply { preTranslate(offX(p), offY(p)) }
    private fun strokeMatrix(p: Int): Matrix = if (!spread) inv else Matrix().also { pageMatrix(p).invert(it) }
    private fun pageAtScreen(x: Float, y: Float): Int { val l = floatArrayOf(x, y); inv.mapPoints(l); return pageAtLay(l[0], l[1]) }
    private inline fun withPageView(c: Canvas, p: Int, draw: () -> Unit) { c.save(); c.concat(pageMatrix(p)); draw(); c.restore() }
    fun visibleCenter(): FloatArray = world(width / 2f, height / 2f)
    /** Page units -> this view's own screen pixels (inverse of [world]) — for the zoom-box strip (ZoomBox.kt). */
    fun worldToScreen(x: Float, y: Float): FloatArray = toScreen(x, y)
    /** Feed a synthetic pen MotionEvent, already in this view's screen coordinates, into the normal drawing
     *  pipeline — the zoom-box writing strip (ZoomBox.kt) mirrors its writing onto the page this way. */
    fun injectPenEvent(e: MotionEvent): Boolean { pinDown(e); try { return penEvent(e) } finally { pinUp(e) } }

    @SuppressLint("ClickableViewAccessibility")
    var touchBranch = ""   // which handler consumed the event, for DevLog
    override fun onTouchEvent(e: MotionEvent): Boolean {
        touchBranch = "fingers"
        DevLog.touch(e, "in", false, tool, viewLocked, prefs.fingerMode, tx, ty, "")
        pinDown(e)
        var r = false
        try { r = touch(e); return r } finally { pinUp(e); DevLog.touch(e, "out", r, tool, viewLocked, prefs.fingerMode, tx, ty, touchBranch) }
    }
    private fun touch(e: MotionEvent): Boolean {
        if (Wave24.swallow(e, prefs)) { touchBranch = "swallow"; return true }
        if (barTouch(e)) { touchBranch = "scrollbar"; return true }
        eyedropper?.let { return eyeTouch(e, it) }
        if (isPen(e, 0) && e.buttonState != 0) PenButton.report(context, "touch", e.actionMasked, e.buttonState, e.getToolType(0))
        // button pressed mid-stroke: drop the stroke and erase from here on, as Notewise does
        if (e.actionMasked == MotionEvent.ACTION_MOVE && strokeId != null && !erasing && prefs.buttonAction == "eraser" &&
            (PenButton.held || (e.buttonState and PenButton.MASK) != 0)) {
            live.cancelStroke(strokeId!!, e); strokeId = null; startErase()
        }
        if (tool == "hand" && isPen(e, 0)) {   // stylus drags the page; fingers keep their own behaviour
            touchBranch = "hand"
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { scroller.forceFinished(true); lastX = e.x; lastY = e.y }
                MotionEvent.ACTION_MOVE -> { if (!viewLocked) { tx += e.x - lastX; ty += e.y - lastY; clamp(); applyView() }; lastX = e.x; lastY = e.y }
            }
            return true
        }
        val i = e.actionIndex
        val penDown = e.actionMasked == MotionEvent.ACTION_DOWN && (isPen(e, 0) || prefs.fingerMode == "draw") && !isMouse(e, 0)
        if (penDown || penPointer != -1) {
            touchBranch = "pen:$tool"
            if (e.actionMasked == MotionEvent.ACTION_DOWN && isPen(e, 0)) buttonTool(e)
            val r = penEvent(e)
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) restoreTool()
            return r
        }
        if (compassTouch(e) || rulerTouch(e)) { touchBranch = "ruler/compass"; return true }
        if (cellTouch(e)) { touchBranch = "table-cell"; return true }
        // ---- fingers: scroll / pinch / double tap zoom / two-finger tap = undo / three-finger tap = redo / pull to add page
        if (velocity == null) velocity = android.view.VelocityTracker.obtain()
        velocity!!.addMovement(e)
        if (!viewLocked) scaleDetector.onTouchEvent(e)
        tapDetector.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { tapFingers = 1; downT = e.eventTime; downX = e.x; downY = e.y; scroller.forceFinished(true); lastX = e.x; lastY = e.y; fingerScrolling = prefs.fingerMode != "ignore" || isMouse(e, 0); pull = 0f; pullHeld = 0L }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (!fingerScrolling) { fingerScrolling = true; lastX = avg(e) { e.getX(it) }; lastY = avg(e) { e.getY(it) } }   // "ignore": two fingers still pan
                removeCallbacks(holdRedo)
                tapFingers = max(tapFingers, e.pointerCount)
            }
            MotionEvent.ACTION_MOVE -> {
                val cx = avg(e) { e.getX(it) }; val cy = avg(e) { e.getY(it) }
                if (fingerScrolling && !viewLocked) {
                    val dx = cx - lastX; val dy = cy - lastY
                    twoTapMoved += abs(dx) + abs(dy)
                    val wanted = ty + dy
                    tx += dx; ty = wanted; clamp(); applyView()
                    if (e.pointerCount == 1 && wanted < minTy() - 1f) {
                        pull += minTy() - wanted
                        if (pull >= pullThreshold && pullHeld == 0L) { pullHeld = e.eventTime; Haptics.tick(this) }
                        if (pullHeld != 0L && e.eventTime - pullHeld > 450) { addPage(); Haptics.confirm(this); pull = 0f; pullHeld = 0L; fingerScrolling = false }
                    } else if (dy > 0) { pull = max(0f, pull - dy) }
                    onPull?.invoke(pull / pullThreshold)
                }
                lastX = cx; lastY = cy
            }
            MotionEvent.ACTION_POINTER_UP -> {
                removeCallbacks(holdRedo)
                // No finger undo/redo gestures: a resting palm flickers a 2nd contact and fired 230 undos in 23 s
                // mid-mock (2026-10-28). Sai: "remove/disable undo". Undo is the toolbar button / Ctrl+Z only.
                val rest = (0 until e.pointerCount).filter { it != i }
                lastX = rest.map { e.getX(it) }.average().toFloat(); lastY = rest.map { e.getY(it) }.average().toFloat()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // hold-only (as in Notewise): a fast scroll that overshoots the end must never add a page
                pull = 0f; pullHeld = 0L; onPull?.invoke(0f); removeCallbacks(holdRedo)
                velocity!!.computeCurrentVelocity(1000)
                val vx = velocity!!.xVelocity; val vy = velocity!!.yVelocity
                velocity!!.recycle(); velocity = null; fingerScrolling = false
                if (e.actionMasked == MotionEvent.ACTION_UP && tapFingers == 1 && !isPen(e, 0)) {
                    val d = density()
                    if (prefs.fingerTapSwap && prefs.fingerMode != "draw" && e.eventTime - downT < 200 && abs(e.x - downX) < 10 * d && abs(e.y - downY) < 10 * d) onFingerTap?.invoke()
                    else if (downY > height - 48 * d && downY - e.y > 80 * d) onEdgeSwipe?.invoke()
                }
                // frozen: fingers never move the page (a lift-to-turn swipe read as "it scrolls when I lift", 2026-10-22); only ▲▼ do
                if (tapFingers >= 2 || abs(vy) > 300 || abs(vx) > 300) Wave24.gestureEnd = e.eventTime
                if (!viewLocked && e.actionMasked == MotionEvent.ACTION_UP && (abs(vy) > 300 || abs(vx) > 300)) {
                    scroller.fling(tx.toInt(), ty.toInt(), vx.toInt(), vy.toInt(), Int.MIN_VALUE, Int.MAX_VALUE, Int.MIN_VALUE, Int.MAX_VALUE)
                    postInvalidateOnAnimation()
                }
            }
        }
        return true
    }

    private inline fun avg(e: MotionEvent, f: (Int) -> Float): Float {
        var s = 0f; val n = e.pointerCount
        for (k in 0 until n) if (!(e.actionMasked == MotionEvent.ACTION_POINTER_UP && k == e.actionIndex)) s += f(k)
        return s / (if (e.actionMasked == MotionEvent.ACTION_POINTER_UP) n - 1 else n)
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            tx = scroller.currX.toFloat(); ty = scroller.currY.toFloat()
            val bx = tx; val by = ty; clamp(); applyView()
            if (bx != tx && by != ty) scroller.forceFinished(true)
            postInvalidateOnAnimation()
        }
    }

    private fun penEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                penPointer = e.getPointerId(0)
                requestUnbufferedDispatch(e)   // every stylus sample now, not batched per frame
                val w = world(e.x, e.y)
                penDownAt = e.eventTime; penDownPt = floatArrayOf(e.x, e.y)
                vertexShape()?.let { sh -> vertexHit(sh, e.x, e.y)?.let { (isMid, i) ->
                    vMoved = false; if (isMid) vMid = i else { vIdx = i; vPts = vertexWorld(sh) }
                    over.invalidate(); return true
                } }
                connectorButtonAt(e.x, e.y)?.let { (fx, fy) -> connFrom =Triple(selectedElement!!.id, fx, fy); connEnd = w; over.invalidate(); return true }
                connectorEndAt(e.x, e.y)?.let { isFrom -> connEditId = selectedElement!!.id; connEditFrom = isFrom; connEnd = w; over.invalidate(); return true }
                connectorCtlAt(e.x, e.y)?.let { i -> connCtlId = selectedElement!!.id; connCtlIdx = i; connEnd = w; over.invalidate(); return true }
                if (tool == "lasso" || selectedElement != null || selected.isNotEmpty() || selEls.isNotEmpty()) { if (frameDown(e.x, e.y, w)) return true }
                selectedElement?.let { sel ->
                    val h = handleAt(sel, e.x, e.y)
                    when {
                        h >= 0 -> { elDrag = h; elPreview = sel; return true }
                        sel.contains(w[0], w[1]) -> { elDrag = -1; dragFrom = w; dragOffset = floatArrayOf(0f, 0f); return true }
                        else -> selectElement(null)
                    }
                }
                // with an element tool, tapping an existing element of that kind picks it up instead of adding another
                if (tool in setOf("image", "text", "sticky")) elementAt(w[0], w[1], if (tool == "image") setOf("image") else setOf("text", "sticky"))?.let {
                    selectElement(it); elDrag = -1; dragFrom = w; dragOffset = floatArrayOf(0f, 0f); return true
                }
                if (wantsErase(e, 0)) { startErase(); eraseAt(e.x, e.y); return true }
                if (tool == "lasso") {
                    val hh = selHandleAt(e.x, e.y)
                    if (hh >= 0) {
                        val b = selectionBox()!!; selStartBox = RectF(b); selResize = hh; selSx = 1f; selSy = 1f
                        selAnchor = when (hh) { 0 -> floatArrayOf(b.right, b.bottom); 1 -> floatArrayOf(b.left, b.bottom); 2 -> floatArrayOf(b.left, b.top); else -> floatArrayOf(b.right, b.top) }
                        return true
                    }
                    val box = selectionBox()
                    if (box != null && box.contains(w[0], w[1])) { dragFrom = w; dragOffset = floatArrayOf(0f, 0f); return true }
                    val el = if (selected.isEmpty()) elementAt(w[0], w[1]) else null
                    if (el != null && el.g != null) {   // tapping a grouped element selects every member (finishLasso does the same)
                        val (esel, eids) = expandGroup(emptyList(), setOf(el.id))
                        selected = esel; selEls = eids; selFrame = null; selShapePath = null
                        onSelection?.invoke(selected.size + selEls.size); onAngle?.invoke(currentFrame()?.ang)
                        dragFrom = w; dragOffset = floatArrayOf(0f, 0f); over.invalidate(); return true
                    }
                    if (el != null) { selectElement(el); dragFrom = w; dragOffset = floatArrayOf(0f, 0f); return true }
                    selectElement(null); clearSelection(); lassoPts.clear(); lassoPts += w; return true
                }
                if (tool in setOf("text", "sticky", "image")) return true    // placed on pen-up (a tap)
                if (tool == "pconn") return true    // corners are added on pen-up (a tap)
                if (tool == "tape") { tapeStart = w; tapeEnd = w; freeTape.begin(w); return true }
                if (tool == "laser") { laser += w to android.os.SystemClock.uptimeMillis(); over.postInvalidateOnAnimation(); return true }
                if (snapsText() && Build.VERSION.SDK_INT >= 35 && page.textAt(w)) { clearSelection(); textFrom = w; updateTextSel(w, true); return true }
                clearSelection(); if (selectedElement != null) selectElement(null)
                rawPts.clear(); rawPts += w; shape = null; shapeTried = false; hlHeld = false; stillSince = e.eventTime; stillAt = floatArrayOf(e.x, e.y)
                predictor.record(e)
                xiaomiPredictor.reset(); xiaomiPredictor.record(e, 0)
                rulerEdge = if (tool in setOf("pen", "hl")) (ruler?.edgeNear(w, 24f * resources.displayMetrics.density / scale)?.let { ed -> { p: FloatArray -> projectOnSeg(p, ed.first, ed.second).let { q -> if (snapFlag("snapRuler", true)) ruler!!.snapGrad(ed, q) else q } } }
                    ?: compass?.takeIf { it.near(w, 24f * resources.displayMetrics.density / scale) }?.let { cp -> cp.startSweep(w); { p: FloatArray -> cp.project(p).also { q -> cp.track(q); over.invalidate() } } }) else null
                strokeId = if (rulerEdge != null) {
                    shapeTried = true
                    val se = snapEvent(e, 0); rawPts.clear(); rawPts += rawSnap
                    try { live.startStroke(se, 0, currentBrush(), strokeMatrix(pageAtScreen(e.x, e.y))) } finally { se.recycle() }
                } else {
                    val ce = if (tool == "pen" && prefs.penKind == "natural") curvedEvent(e, 0, prefs.pressCurve) else e
                    try { live.startStroke(ce, 0, currentBrush(), strokeMatrix(pageAtScreen(e.x, e.y))) } finally { if (ce !== e) ce.recycle() }
                }
                strokeTool[strokeId!!] = tool
                if (prefs.penSound) penSound.start(e.x, e.y, e.eventTime)
            }
            MotionEvent.ACTION_POINTER_DOWN -> { /* palm or finger while writing: keep the stroke */ }
            MotionEvent.ACTION_MOVE -> {
                val idx = e.findPointerIndex(penPointer); if (idx < 0) return true
                if (connFrom != null) { connEnd = world(e.getX(idx), e.getY(idx)); over.invalidate(); return true }
                if (connEditId != null || connCtlId != null) { connEnd = world(e.getX(idx), e.getY(idx)); over.invalidate(); return true }
                if (vIdx >= 0 || vMid >= 0) {
                    if (hypot(e.getX(idx) - penDownPt[0], e.getY(idx) - penDownPt[1]) > 18f) vMoved = true
                    if (vIdx >= 0 && vMoved) { vPts?.set(vIdx, world(e.getX(idx), e.getY(idx))); over.invalidate() }
                    return true
                }
                if (erasing) { for (h in 0 until e.historySize) eraseAt(e.getHistoricalX(idx, h), e.getHistoricalY(idx, h)); eraseAt(e.getX(idx), e.getY(idx)); return true }
                val w = world(e.getX(idx), e.getY(idx))
                if (gMode != 0) { frameMove(w, e.pointerCount > 1); return true }
                if (elDrag >= 0) { elPreview = resized(selectedElement!!, elDrag, w); over.invalidate(); page.invalidate(); return true }
                if (elDrag == -1) { dragFrom?.let { f -> dragOffset = floatArrayOf(w[0] - f[0], w[1] - f[1]) }; over.invalidate(); page.invalidate(); return true }
                if (tool == "lasso") {
                    if (selResize >= 0) {
                        val b = selStartBox!!
                        val cx = if (selResize == 0 || selResize == 3) b.left else b.right; val cy = if (selResize <= 1) b.top else b.bottom
                        fun ratio(n: Float, d: Float) = (n / d).let { if (it.isFinite() && abs(d) > 1f) it.coerceIn(0.1f, 10f) else 1f }
                        selSx = ratio(w[0] - selAnchor[0], cx - selAnchor[0]); selSy = ratio(w[1] - selAnchor[1], cy - selAnchor[1])
                        over.invalidate(); page.invalidate(); return true
                    }
                    dragFrom?.let { f -> dragOffset = floatArrayOf(w[0] - f[0], w[1] - f[1]); over.invalidate(); page.invalidate(); return true }
                    if (prefs.lassoRect && lassoPts.isNotEmpty()) {   // rectangle lasso: the box from where the pen went down
                        val s0 = lassoPts[0]; lassoPts.clear()
                        lassoPts += s0; lassoPts += floatArrayOf(w[0], s0[1]); lassoPts += w; lassoPts += floatArrayOf(s0[0], w[1])
                    } else lassoPts += w
                    over.invalidate(); return true
                }
                if (tool in setOf("text", "sticky", "image")) return true
                if (tool == "pconn") return true
                if (tool == "tape") { tapeEnd = w; freeTape.add(w); over.invalidate(); return true }
                if (textFrom != null) { updateTextSel(w, false); return true }
                if (tool == "laser") {
                    val now = android.os.SystemClock.uptimeMillis()
                    for (h in 0 until e.historySize) laser += world(e.getHistoricalX(idx, h), e.getHistoricalY(idx, h)) to now
                    laser += w to now; over.postInvalidateOnAnimation(); return true
                }
                shape?.let { shapeEnd = if (prefs.snapShapes) Wave20.snapPoint(w, snapOthers(), 8f * density() / scale) else w; over.invalidate(); return true }
                val id = strokeId ?: return true
                penSound.move(e.getX(idx), e.getY(idx), e.eventTime)
                if (rulerEdge != null) {
                    val se = snapEvent(e, idx); rawPts += rawSnap
                    try { live.addToStroke(se, 0, id, null) } finally { se.recycle() }
                    return true
                }
                for (h in 0 until e.historySize) rawPts += world(e.getHistoricalX(idx, h), e.getHistoricalY(idx, h))
                rawPts += w
                predictor.record(e)
                xiaomiPredictor.record(e, idx)
                val ce = if (tool == "pen" && prefs.penKind == "natural") curvedEvent(e, idx, prefs.pressCurve) else e
                val pred = (if (prefs.xiaomiPrediction) xiaomiPredictor.predict(ce, if (ce === e) idx else 0) else null) ?: predictor.predict()
                try { live.addToStroke(ce, if (ce === e) idx else 0, id, pred) } finally { pred?.recycle(); if (ce !== e) ce.recycle() }
                if (prefs.stylusHold != "off" && rawPts.size < 12 && e.eventTime - stillSince > 550 && tool in setOf("pen", "hl")) stylusHold(e, idx)
                // hold-to-shape: pen still for 450 ms after a real stroke
                if (hypot(e.getX(idx) - stillAt[0], e.getY(idx) - stillAt[1]) > 6f) { stillAt = floatArrayOf(e.getX(idx), e.getY(idx)); stillSince = e.eventTime; hlHeld = false }
                else if (tool == "hl" && e.eventTime - stillSince > 450) hlHeld = true
                else if (prefs.holdShape && tool == "pen" && !shapeTried && rawPts.size > 10 && e.eventTime - stillSince > 450) {
                    shapeTried = true
                    val s = recognise(rawPts)
                    reportShape(s.kind)
                    if (s.kind != "none") { Haptics.confirm(this); reportVanish(context, "hold-shape:" + s.kind, 1, tool); live.cancelStroke(id, e); strokeId = null; shape = s; shapeEnd = w; shapeStart = w; over.invalidate() }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (e.getPointerId(e.actionIndex) != penPointer) return true
                penSound.stop()
                if (tool == "laser" && prefs.laserKind != "line") laser.clear()
                connFrom?.let { (fromId, fx, fy) -> finishConnectorDrag(fromId, fx, fy, world(e.x, e.y)); penPointer = -1; return true }
                connEditId?.let { id -> finishConnectorEdit(id, connEditFrom, world(e.x, e.y)); penPointer = -1; return true }
                connCtlId?.let { id -> finishConnectorCtl(id, connCtlIdx, world(e.x, e.y)); penPointer = -1; return true }
                if (vIdx >= 0 || vMid >= 0) { finishVertex(e); penPointer = -1; return true }
                if (erasing) {
                    val old: List<Item> = erased ?: cutOriginals ?: emptyList()
                    val new: List<Item> = cutPieces ?: emptyList()
                    if (old.isNotEmpty() || new.isNotEmpty() || eraseElsBefore != null) {
                        undoStack += Op(old, new, eraseElsBefore?.let { b -> b to doc.elements.toList() })
                        reportVanish(context, if (tool == "eraser") "eraser" else "button-eraser", old.size - new.size.coerceAtMost(old.size), tool)
                        redoStack.clear(); history(); onChanged?.invoke(); onEraseDone?.invoke()
                    }
                }
                eraseElsBefore = null
                erased = null; cutOriginals = null; cutPieces = null; eraserCursor = null
                val w = world(e.x, e.y)
                if (gMode != 0) {
                    val moveTap = gMode == 1; val a = gStart; val b = gNow; gMode = 0; gStart = null; gNow = null
                    if (a != null && b != null) commitFrame(a, b)
                    // a tap (no drag) on an already-selected table's body opens that cell, instead of moving it
                    if (moveTap && a == b) selectedElement?.takeIf { it.type == "table" && selected.isEmpty() && selEls.isEmpty() }
                        ?.let { sel -> Table.hitTest(sel, w[0], w[1])?.let { (r, cIdx) -> onRequestTableCell?.invoke(sel, r, cIdx) } }
                    penPointer = -1; over.invalidate(); page.invalidate(); return true
                }
                if (elDrag >= 0) { elPreview?.let { updateElement(it) }; elDrag = -2; elPreview = null; penPointer = -1; over.invalidate(); return true }
                if (elDrag == -1) {
                    selectedElement?.let { if (dragOffset[0] != 0f || dragOffset[1] != 0f) updateElement(it.moved(dragOffset[0], dragOffset[1])) }
                    elDrag = -2; dragFrom = null; dragOffset = floatArrayOf(0f, 0f); penPointer = -1; over.invalidate(); page.invalidate(); return true
                }
                val tap = e.eventTime - penDownAt < 280 && hypot(e.x - penDownPt[0], e.y - penDownPt[1]) < 18f
                if (tool == "lasso" && selResize >= 0) {
                    if (selSx != 1f || selSy != 1f) {
                        val s = selected.map { it.scaled(selSx, selSy, selAnchor[0], selAnchor[1]) }
                        apply(Op(selected, s)); selected = s
                    }
                    selResize = -1; selStartBox = null; penPointer = -1; over.invalidate(); page.invalidate(); return true
                }
                if (tool == "lasso") {
                    if (dragFrom != null) {
                        val el = selectedElement
                        val moved = dragOffset[0] != 0f || dragOffset[1] != 0f
                        if (el != null) { if (moved) updateElement(el.moved(dragOffset[0], dragOffset[1])) }
                        else {
                            val m = selected.map { it.moved(dragOffset[0], dragOffset[1]) }
                            if (moved) apply(Op(selected, m))
                            selected = m
                        }
                        dragFrom = null; dragOffset = floatArrayOf(0f, 0f); over.invalidate(); page.invalidate()
                    } else finishLasso()
                }
                if (textFrom != null) { updateTextSel(w, true); commitTextSel(); penPointer = -1; return true }
                if (tool in setOf("text", "sticky") && tap) onRequestText?.invoke(w[0], w[1], tool)
                if (tool == "image" && tap) onRequestImage?.invoke(w[0], w[1])
                if (tool == "pconn" && tap) { polyConn.tap(w, elementAt(w[0], w[1], Connectors.TARGET_TYPES, includeLocked = true), doc.elements, 24f * density() / scale, prefs.penColour, max(1.6f, prefs.penSize * 0.6f))?.let { addElement(it) }; over.invalidate(); page.invalidate() }
                if (tool == "tape") {
                    val a = tapeStart ?: w; val b = tapeEnd ?: w
                    val r = if (hypot(b[0] - a[0], b[1] - a[1]) < 20f) RectF(a[0] - 150f, a[1] - prefs.tapeW / 2, a[0] + 150f, a[1] + prefs.tapeW / 2)
                            else RectF(min(a[0], b[0]), min(a[1], b[1]), max(a[0], b[0]), max(a[1], b[1])).apply { if (height() < 30f) { top = centerY() - prefs.tapeW / 2; bottom = top + prefs.tapeW } }
                    addElement((freeTape.take(prefs.tapeW) ?: Element(type = "tape", x = r.left, y = r.top, w = r.width(), h = r.height())).copy(c = prefs.tapeCol, pat = prefs.tapePat))
                    tapeStart = null; tapeEnd = null
                }
                // a quick pen tap on tape (with any writing tool) peels it open / closes it again
                // a quick pen tap on a shape or other object picks it up instead of leaving a dot
                if (tap && tool in setOf("pen", "hl")) elementAt(w[0], w[1], setOf("shape", "image", "video", "text", "sticky", "table"))?.let { el ->
                    strokeId?.let { live.cancelStroke(it, e) }; strokeId = null
                    selectElement(el); penPointer = -1; over.invalidate(); return true
                }
                // a tap near a connector's resolved (clipped) segment selects it, same as tapping a shape
                if (tap && tool in setOf("pen", "hl")) doc.elements.filter { it.type == "connector" }
                    .minByOrNull { Connectors.distanceTo(it, doc.elements, w[0], w[1]) }
                    ?.takeIf { Connectors.distanceTo(it, doc.elements, w[0], w[1]) < 12f }?.let { el ->
                        strokeId?.let { live.cancelStroke(it, e) }; strokeId = null
                        selectElement(el); penPointer = -1; over.invalidate(); return true
                    }
                if (tap && tool in setOf("pen", "hl")) elementAt(w[0], w[1], setOf("tape"))?.let { tp ->
                    strokeId?.let { live.cancelStroke(it, e) }; strokeId = null
                    if (!revealed.add(tp.id)) revealed.remove(tp.id)
                    page.invalidate(); penPointer = -1; return true
                }
                // recording playback: a tap on a stroke seeks the player to when it was written
                if (tap && tool in setOf("pen", "hl")) onStrokeTapped?.let { cb ->
                    val hit = items.lastOrNull { it.box.contains(w[0], w[1]) && it.data.pts.any { q -> hypot(q[0] - w[0], q[1] - w[1]) < 12f } }
                    if (hit != null && cb(hit.data)) { strokeId?.let { live.cancelStroke(it, e) }; strokeId = null; penPointer = -1; over.invalidate(); return true }
                }
                shape?.let { s ->
                    // F3: the result is a shape object (movable, rotatable, resizable as a shape), not ink
                    val col = prefs.penColour; val wid = prefs.penSize * 0.6f
                    val el = shapeElement(followShape(s, shapeStart, shapeEnd), shapeEnd, col, wid)
                    addElement(el)
                    shape = null; shapeEnd = null; shapeStart = null
                    selectElement(el)   // ready to move / resize / rotate straight away, like Notewise
                    penPointer = -1; over.invalidate(); return true
                }
                strokeId?.let { if (rulerEdge != null) { val se = snapEvent(e, e.actionIndex); try { live.finishStroke(se, 0, it) } finally { se.recycle() } } else live.finishStroke(e, e.actionIndex, it) }
                rulerEdge = null
                strokeId = null; penPointer = -1
            }
            MotionEvent.ACTION_CANCEL -> {
                penSound.stop()
                strokeId?.let { live.cancelStroke(it, e) }
                strokeId = null; erased = null; cutOriginals = null; cutPieces = null; eraserCursor = null; penPointer = -1; shape = null; lassoPts.clear(); dragFrom = null; selResize = -1; gMode = 0; gStart = null; gNow = null; textFrom = null; textRects = emptyList(); connFrom = null; connEditId = null; connCtlId = null; over.invalidate()
            }
        }
        return true
    }

    // ------------------------------------------------------------------ export
    /**
     * Highlighter first, all in one translucent layer, then the pen on top: overlapping highlights stay one
     * flat colour instead of darkening, and never wash out the writing (Saber's compositing).
     * While [playbackWall] is set, strokes still ahead of it (within [playbackWindow]) draw dimmed — the
     * Wave 4 "replay" effect (Notewise `hw.d.b`).
     */
    private fun drawInk(c: Canvas, list: Iterable<Item>, m: Matrix, bounds: RectF) {
        val win = playbackWindow; val wall = playbackWall
        if (win == null || wall == null) return drawInkGroup(c, list, m, bounds)
        val (normal, dim) = list.partition { val ts = it.data.ts; ts == null || ts !in win || ts <= wall }
        drawInkGroup(c, normal, m, bounds)
        if (dim.isNotEmpty()) { c.saveLayerAlpha(bounds, 64); drawInkGroup(c, dim, m, bounds); c.restore() }   // 64/255 ~= 25%
    }

    private fun drawInkGroup(c: Canvas, list: Iterable<Item>, m: Matrix, bounds: RectF) {
        val hl = list.filter { it.data.t == "hl" }
        // one layer per opacity tier: flattens self-overlap within a tier same as before, while strokes drawn
        // at a different opacity (the slider, per-stroke) still composite correctly against what's under them
        hl.groupBy { strokeAlpha(it.data.c) to it.data.bm }.forEach { (k, group) ->
            c.saveLayer(bounds, HlBlend.layerPaint(k.first, k.second))
            group.forEach { renderer.draw(c, it.ink, m) }
            c.restore()
        }
        for (it in list) if (it.data.t != "hl") { val dk = doc.tplFor((it.data.pts[0][1] / PAGE_H).toInt().coerceIn(0, doc.pages - 1)).dark; if (it.data.ls != null) StrokeStyle.draw(c, it, dk) else renderer.draw(c, it.inkFor(dk), m) }
    }

    /** The lassoed ink on its paper (PDF page included), cropped to the selection — for sharing a snippet. */
    fun renderSelection(pxPerUnit: Float = 2f): Bitmap? {
        val box = selectionBox()?.let { RectF(it).apply { inset(-16f, -16f) } } ?: return null
        val bmp = Bitmap.createBitmap((box.width() * pxPerUnit).toInt().coerceIn(1, 4096), (box.height() * pxPerUnit).toInt().coerceIn(1, 4096), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val m = Matrix().apply { postTranslate(-box.left, -box.top); postScale(pxPerUnit, pxPerUnit) }
        for (p in (box.top / PAGE_H).toInt().coerceAtLeast(0)..(box.bottom / PAGE_H).toInt().coerceAtMost(doc.pages - 1)) page.drawPaper(c, m, p, PAGE_W * pxPerUnit)
        c.save(); c.concat(m); drawInk(c, selected, m, box); c.restore()
        return bmp
    }

    /** Renders the ink inside [rect] (page units) scaled to fill [dst] (view-local pixels) — the
     *  zoom-box writing strip (ZoomBox.kt) redraws its magnified preview with this every frame. */
    fun renderRegion(c: Canvas, rect: RectF, dst: RectF) {
        if (!::doc.isInitialized || rect.width() <= 0f || rect.height() <= 0f) return
        val sx = dst.width() / rect.width(); val sy = dst.height() / rect.height()
        val m = Matrix().apply { setTranslate(-rect.left, -rect.top); postScale(sx, sy); postTranslate(dst.left, dst.top) }
        val p = (rect.centerY() / PAGE_H).toInt().coerceIn(0, doc.pages - 1)
        c.save(); c.clipRect(dst)
        page.drawPaper(c, m, p, PAGE_W * sx)
        val onRect = items.filter { RectF.intersects(it.box, rect) }
        c.save(); c.concat(m); drawInk(c, onRect, m, rect); c.restore()
        c.restore()
    }

    private var layerCache: Pair<String, Pair<List<Item>, List<Element>>>? = null
    private fun layerFor(json: String): Pair<List<Item>, List<Element>>? {
        layerCache?.let { if (it.first == json) return it.second }
        val parsed = runCatching {
            val o = JSONObject(json); val sa = o.optJSONArray("strokes"); val ea = o.optJSONArray("elements")
            List(sa?.length() ?: 0) { Item(StrokeData.from(sa!!.getJSONObject(it))) } to List(ea?.length() ?: 0) { Element.from(ea!!.getJSONObject(it)) }
        }.getOrNull()
        if (parsed != null) layerCache = json to parsed
        return parsed
    }
    /** Page [p] as a template layer: its strokes and elements moved to page 0. Images and connectors are left out
     *  (images live in per-note assets, connectors resolve against the note's own elements). */
    fun templateLayer(p: Int): JSONObject {
        val dy = -p * PAGE_H
        val sa = org.json.JSONArray(); val ea = org.json.JSONArray()
        for (it in items) if (pageOf(it.data.pts[0][1]) == p) sa.put(it.data.copy(pts = it.data.pts.map { q -> floatArrayOf(q[0], q[1] + dy, q[2]) }).toJson())
        for (el in doc.elements) if (pageOf(el.y) == p && el.type != "image" && el.type != "connector") ea.put(el.moved(0f, dy).toJson())
        return JSONObject().put("strokes", sa).put("elements", ea)
    }

    /** Render page p (page units → bitmap of width w px), with PDF/template background when present.
     *  Notewise zq.e "Include background": [withBg] = false leaves the page transparent, ink only. */
    fun renderPage(p: Int, w: Int, withBg: Boolean = true): Bitmap {
        val h = (w * PAGE_H / PAGE_W).toInt()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(bmp)
        val m = Matrix().apply { postScale(w / PAGE_W, w / PAGE_W); postTranslate(0f, -p * PAGE_H * w / PAGE_W) }
        if (withBg) page.drawPaper(c, m, p, w.toFloat())
        c.save(); c.concat(m)
        for (el in doc.elements) if (el.type != "tape") drawElement(c, el)
        drawInk(c, items.filter { (it.data.pts[0][1] / PAGE_H).toInt() == p }, m, RectF(0f, p * PAGE_H, PAGE_W, (p + 1) * PAGE_H))
        for (el in doc.elements) if (el.type == "tape") drawElement(c, el)
        c.restore()
        return bmp
    }

    // ------------------------------------------------------------------ drawing
    private inner class OverLayer(ctx: Context) : View(ctx) {
        /** Circle-to-lasso: the selection fill flashes bright and settles. */
        fun pulse() = android.animation.ValueAnimator.ofInt(255, 90).setDuration(400).apply { addUpdateListener { selFillPaint.alpha = it.animatedValue as Int; invalidate() } }.start()
        private val lassoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f; color = 0xFF6D9CF6.toInt(); pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f) }
        private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = 0xFF6D9CF6.toInt(); pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f) }
        private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val selPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f; color = 0xFF2196F3.toInt() }
        private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.WHITE }
        private val accentFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0xFF2196F3.toInt() }
        private val handleRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = Color.WHITE }
        private val faintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = 0x992196F3.toInt() }
        private val framePath = Path()
        private val angleText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2196F3.toInt(); isFakeBoldText = true }
        private val laserPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = 7f; color = 0xFFFF3B30.toInt() }
        private val textSelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val snapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f; color = 0xFFE040FB.toInt() }
        // lasso selection fill (Notewise lu.m0: alpha 90/255); tinted with Ink's own selection blue rather than
        // Notewise's orange, to match the lassoPaint/boxPaint/selPaint already on screen
        private val selFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0xFF6D9CF6.toInt(); alpha = 90 }
        private val eraserCursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f; color = 0x99888888.toInt() }
        // lock badge (lasso mode only): a tiny padlock at a locked element's top-left corner
        private val lockBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0xFF6D9CF6.toInt() }
        private val lockShacklePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = 0xFF6D9CF6.toInt() }
        private val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        // in-note search match (SearchBar.kt) — amber, distinct from the blue selection/lasso family above
        private val searchStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f; color = 0xFFFFC107.toInt() }
        private val searchFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0xFFFFC107.toInt(); alpha = 70 }
        override fun onDraw(c: Canvas) {
            if (!::doc.isInitialized) return
            eyePos?.let { p ->
                val d = resources.displayMetrics.density; val cy = (p[1] - 90f * d).coerceAtLeast(60f * d)
                eyePaint.style = Paint.Style.FILL; eyePaint.color = eyeColour; c.drawCircle(p[0], cy, 36f * d, eyePaint)
                eyePaint.style = Paint.Style.STROKE; eyePaint.strokeWidth = 3f * d; eyePaint.color = 0xFF808080.toInt(); c.drawCircle(p[0], cy, 36f * d, eyePaint)
                eyePaint.style = Paint.Style.FILL; eyePaint.color = 0xFF808080.toInt(); c.drawCircle(p[0], p[1], 4f * d, eyePaint)
                eyePaint.textSize = 12f * d; eyePaint.textAlign = Paint.Align.CENTER; c.drawText(colourHex(eyeColour), p[0], cy + 52f * d, eyePaint)
            }
            searchHighlight?.let { r -> val s = RectF(r); pinned(-1) { screenRect(s) }; c.drawRoundRect(s, 6f, 6f, searchFillPaint); c.drawRoundRect(s, 6f, 6f, searchStrokePaint) }
            if (textRects.isNotEmpty()) {
                textSelPaint.color = (0x60 shl 24) or (parseColour(prefs.hlColour) and 0xffffff)
                textRects.forEach { r -> val s = RectF(r); pinned(-1) { screenRect(s) }; c.drawRoundRect(s, 4f, 4f, textSelPaint) }
            }
            if (lassoPts.size > 1) {
                lassoPath.reset()
                lassoPts.forEachIndexed { k, q -> val s = floatArrayOf(q[0], q[1]); screenPts(s); if (k == 0) lassoPath.moveTo(s[0], s[1]) else lassoPath.lineTo(s[0], s[1]) }
                c.drawPath(lassoPath, lassoPaint)
            }
            ruler?.let { it.draw(c, pageMatrix(pgY(it.cy)), doc.tpl.dark, resources.displayMetrics.density) }
            compass?.let { it.draw(c, pageMatrix(pgY(it.cy)), doc.tpl.dark, resources.displayMetrics.density, prefs.rulerImperial) }
            zoomBoxRect?.let { r -> val s = RectF(r); pinned(-1) { screenRect(s) }; c.drawRect(s, boxPaint) }
            cellRange?.let { g -> selectedElement?.takeIf { it.type == "table" && it.tbl != null }?.let { el ->
                val rr = Table.rangeRect(el.tbl!!, Table.clampRange(el.tbl!!, g), el.w, el.h)
                val a = Math.toRadians(el.rot.toDouble()); val ca = Math.cos(a).toFloat(); val sa = Math.sin(a).toFloat()
                framePath.reset()
                listOf(rr.left to rr.top, rr.right to rr.top, rr.right to rr.bottom, rr.left to rr.bottom).forEachIndexed { k, (lx, ly) ->
                    val dx = el.x + lx - el.cx; val dy = el.y + ly - el.cy
                    val q = floatArrayOf(el.cx + dx * ca - dy * sa, el.cy + dx * sa + dy * ca).also { screenPts(it) }
                    if (k == 0) framePath.moveTo(q[0], q[1]) else framePath.lineTo(q[0], q[1])
                }
                framePath.close(); c.drawPath(framePath, selFillPaint); c.drawPath(framePath, selPaint)
            } }
            currentFrame()?.let { f0 -> val sp0 = pgY(f0.cy); pinned(sp0) {
                val f = gNow ?: f0
                val st = gStart
                selShapePath?.let { sp ->   // Selection Fill Highlight (lu.m0): translucent tint while the lasso selection stands
                    val fm = if (gMode != 0 && st != null) Matrix(pageMatrix(sp0)).apply { preConcat(st.matrixTo(f)) } else pageMatrix(sp0)
                    c.drawPath(Path(sp).apply { transform(fm) }, selFillPaint)
                }
                if (gMode != 0 && st != null) {   // live preview of what the gesture carries
                    val cm = st.matrixTo(f); val m = Matrix(pageMatrix(sp0)).apply { preConcat(cm) }
                    c.save(); c.concat(m); drawInk(c, selected, m, RectF(-PAGE_W, -PAGE_H, 2 * PAGE_W, (doc.pages + 1) * PAGE_H)); c.restore()
                    withPageView(c, sp0) { selElements().forEach { drawElement(c, transformElement(it, st, f)) } }
                }
                if (gMode in 1..2 && snapGuides.isNotEmpty()) {   // F9: magenta guide lines while the move is snapped
                    snapGuides.forEach { g -> val a = floatArrayOf(g[0], g[1]); val b = floatArrayOf(g[2], g[3]); screenPts(a); screenPts(b); c.drawLine(a[0], a[1], b[0], b[1], snapPaint) }
                }
                val cs = f.corners().map { p -> floatArrayOf(p[0], p[1]).also { screenPts(it) } }
                framePath.reset(); framePath.moveTo(cs[0][0], cs[0][1]); for (k in 1..3) framePath.lineTo(cs[k][0], cs[k][1]); framePath.close()
                c.drawPath(framePath, boxPaint)
                if (vertexShape() == null) {   // a polygon is reshaped by its vertices; frame handles on top of them were clutter
                    val hr = 6f * resources.displayMetrics.density
                    for (p in cs) { c.drawCircle(p[0], p[1], hr, handleFill); c.drawCircle(p[0], p[1], hr, selPaint) }
                    if (!lockAspect()) drawSideHandles(c, f, pageMatrix(sp0), handleFill, selPaint)
                }
                val rh = rotateHandle(f); val r = 14f * resources.displayMetrics.density
                val b = f.toWorld(0f, f.h / 2).also { screenPts(it) }
                c.drawLine(b[0], b[1], rh[0], rh[1], selPaint)
                c.drawCircle(rh[0], rh[1], r, handleFill); c.drawCircle(rh[0], rh[1], r, selPaint)
                c.drawArc(RectF(rh[0] - r * 0.5f, rh[1] - r * 0.5f, rh[0] + r * 0.5f, rh[1] + r * 0.5f), -60f, 280f, false, selPaint)   // ⟳
                if (gMode == 3 || abs(f.ang) > 0.05f) {
                    angleText.textSize = 13f * resources.displayMetrics.density
                    c.drawText("${Math.round(f.ang)}°", rh[0] + r + 6f, rh[1] + angleText.textSize / 3, angleText)
                }
                // connector creation buttons (F4/F12 rn_connectors): one arrow per edge midpoint of a lone eligible element
                if (gMode == 0 && connFrom == null && vertexShape() == null && selected.isEmpty() && selEls.isEmpty() && selectedElement?.type?.let { it in Connectors.TARGET_TYPES } == true) {
                    val br = 10f * resources.displayMetrics.density
                    for ((fx, fy) in Connectors.ANCHORS) {
                        val p = connectorButtonPos(f, fx, fy)
                        c.drawCircle(p[0], p[1], br, handleFill); c.drawCircle(p[0], p[1], br, selPaint)
                    }
                }
            } }
            connFrom?.let { (fromId, fx, fy) ->
                val src = doc.elements.find { it.id == fromId }
                if (src != null) {
                    val a = Connectors.anchorPoint(src, fx, fy).also { screenPts(it) }
                    val b = floatArrayOf(connEnd[0], connEnd[1]).also { screenPts(it) }
                    c.drawLine(a[0], a[1], b[0], b[1], boxPaint)
                }
            }
            // F13 endpoint handles: two draggable circles on the sole selected connector's resolved ends
            selectedElement?.takeIf { it.type == "connector" && selected.isEmpty() && selEls.isEmpty() }?.let { conn ->
                Connectors.resolve(conn, doc.elements)?.let { (a, b) ->
                    val br = 11f * resources.displayMetrics.density
                    for ((i, p) in listOf(a, b).withIndex()) {
                        val s = if (connEditId == conn.id && (i == 0) == connEditFrom) floatArrayOf(connEnd[0], connEnd[1]) else p
                        val sp = floatArrayOf(s[0], s[1]).also { screenPts(it) }
                        c.drawCircle(sp[0], sp[1], br * 0.7f, accentFill); c.drawCircle(sp[0], sp[1], br * 0.7f, handleRing)
                    }
                    val cp = (listOf(a) + conn.pts + listOf(b)).map { floatArrayOf(it[0], it[1]).also { s -> screenPts(s) } }
                    for (i in 0 until cp.size - 1) c.drawCircle((cp[i][0] + cp[i + 1][0]) / 2, (cp[i][1] + cp[i + 1][1]) / 2, br * 0.35f, faintPaint)   // midpoint = add a bend
                    for (i in 1 until cp.size - 1) {
                        val sp = if (connCtlId == conn.id && connCtlIdx == i - 1) floatArrayOf(connEnd[0], connEnd[1]).also { screenPts(it) } else cp[i]
                        c.drawCircle(sp[0], sp[1], br * 0.75f, handleFill); c.drawCircle(sp[0], sp[1], br * 0.75f, selPaint)
                    }
                    if (connCtlId == conn.id && connCtlIdx >= conn.pts.size) { val sp = floatArrayOf(connEnd[0], connEnd[1]).also { screenPts(it) }; c.drawCircle(sp[0], sp[1], br * 0.75f, handleFill); c.drawCircle(sp[0], sp[1], br * 0.75f, selPaint) }
                }
            }
            vertexShape()?.let { sh ->
                val wp = vPts ?: vertexWorld(sh); val sp = wp.map { toScreen(it) }; val d = resources.displayMetrics.density
                if (vPts != null) {   // live preview of the drag; the real shape only changes on pen-up
                    val pp = android.graphics.Path(); sp.forEachIndexed { k, p -> if (k == 0) pp.moveTo(p[0], p[1]) else pp.lineTo(p[0], p[1]) }
                    if (sh.kind != "line") pp.close()
                    c.drawPath(pp, boxPaint)
                } else if (sh.kind != "line" && sh.kind != "arrow") for (k in 0 until vertexEdgeCount(sh)) {
                    val a = sp[k]; val b = sp[(k + 1) % sp.size]
                    c.drawCircle((a[0] + b[0]) / 2, (a[1] + b[1]) / 2, 4f * d, faintPaint)
                }
                if (sh.kind == "line" || sh.kind == "arrow") {   // start = hollow ring, end (the tip) = filled accent
                    c.drawCircle(sp.first()[0], sp.first()[1], 7f * d, handleFill); c.drawCircle(sp.first()[0], sp.first()[1], 7f * d, selPaint)
                    c.drawCircle(sp.last()[0], sp.last()[1], 7f * d, accentFill)
                } else for (p in sp) { c.drawCircle(p[0], p[1], 6f * d, accentFill); c.drawCircle(p[0], p[1], 6f * d, handleRing) }
            }
            val ts = tapeStart; val te = tapeEnd
            freeTape.preview(c, pageMatrix(fp.coerceAtLeast(0)), boxPaint)
            if (tool == "pconn") polyConn.preview(c, pageMatrix(fp.coerceAtLeast(0)), boxPaint) else polyConn.clear()
            if (ts != null && te != null && !freeTape.isFree) {
                val r = RectF(min(ts[0], te[0]), min(ts[1], te[1]), max(ts[0], te[0]), max(ts[1], te[1])); screenRect(r)
                c.drawRoundRect(r, 8f, 8f, boxPaint)
            }
            if (laser.isNotEmpty()) {
                val now = android.os.SystemClock.uptimeMillis(); val ms = prefs.laserFade.toLong(); val kind = prefs.laserKind
                laserPaint.color = parseColour(prefs.laserColour) or (0xff shl 24); laserPaint.strokeWidth = 2f + 2.5f * prefs.laserSize
                if (kind == "dot") while (laser.size > 1) laser.removeAt(0)
                else if (kind == "delay") while (laser.size > 1 && now - laser[1].second >= ms) laser.removeAt(0)
                else laser.removeAll { now - it.second > ms }
                if (kind == "line") for (k in 1 until laser.size) {
                    val (a, ta) = laser[k - 1]; val (b, _) = laser[k]
                    val sa = floatArrayOf(a[0], a[1]); val sb = floatArrayOf(b[0], b[1]); screenPts(sa); screenPts(sb)
                    laserPaint.alpha = (255 * (1f - (now - ta).toFloat() / ms)).toInt().coerceIn(0, 255)
                    c.drawLine(sa[0], sa[1], sb[0], sb[1], laserPaint)
                } else laser.lastOrNull()?.takeIf { kind == "dot" || now - it.second >= ms }?.let { (a, _) ->
                    val sa = floatArrayOf(a[0], a[1]); screenPts(sa)
                    laserPaint.style = Paint.Style.FILL; c.drawCircle(sa[0], sa[1], laserPaint.strokeWidth * 1.4f, laserPaint); laserPaint.style = Paint.Style.STROKE
                }
                if (laser.isNotEmpty()) postInvalidateOnAnimation()
            }
            shape?.let { s ->
                shapePaint.color = adaptOn(parseColour(prefs.penColour) or (0xff shl 24), doc.tplFor(currentPage()).dark); shapePaint.strokeWidth = prefs.penSize * 0.6f * scale
                val pts = shapePoints(followShape(s, shapeStart, shapeEnd), shapeEnd); val p = Path()
                pts.forEachIndexed { k, q -> val sp = floatArrayOf(q[0], q[1]); screenPts(sp); if (k == 0) p.moveTo(sp[0], sp[1]) else p.lineTo(sp[0], sp[1]) }
                c.drawPath(p, shapePaint)
            }
            if (tool == "eraser") eraserCursor?.let { p -> c.drawCircle(p[0], p[1], prefs.eraserSize * scale, eraserCursorPaint) }
            else if (strokeId == null && (tool == "pen" || tool == "hl")) eraserCursor?.let { p -> c.drawCircle(p[0], p[1], max(1.5f * resources.displayMetrics.density, (if (tool == "hl") prefs.hlSize.toFloat() else prefs.penSize * 0.6f * (if (prefs.penKind == "cal") 2.6f else 1f)) * scale / 2), eraserCursorPaint) }
            if (tool == "lasso") for (el in doc.elements) if (el.lock) {
                val p = floatArrayOf(el.x, el.y).also { pinned(-1) { screenPts(it) } }
                val s = 6f * resources.displayMetrics.density
                c.drawRoundRect(RectF(p[0] - s, p[1] - s * 0.4f, p[0] + s, p[1] + s * 1.3f), 2f, 2f, lockBodyPaint)
                c.drawArc(RectF(p[0] - s * 0.6f, p[1] - s * 1.6f, p[0] + s * 0.6f, p[1] - s * 0.1f), 180f, 180f, false, lockShacklePaint)
            }
        }
    }

    private inner class PageLayer(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var pdf: PdfRenderer? = null
        private var pdfFd: ParcelFileDescriptor? = null
        // One app-wide thread, not one per PageLayer: every opened note made a new executor that was never shut down,
        // and after enough notes Android refused new threads (OOM "pthread_create failed", 2026-10-22). PdfRenderer is not
        // thread-safe, so a single thread still serialises all renders.
        private val pdfPool = PDF_POOL
        private val pdfCache = object : LruCache<String, Bitmap>(max(48 shl 20, (Runtime.getRuntime().maxMemory() / 4).toInt())) {
            override fun sizeOf(k: String, v: Bitmap) = v.byteCount
        }
        private val pending = HashSet<String>()
        private val main = Handler(Looper.getMainLooper())

        fun openPdf(f: File?) {
            pdfPool.execute { pdf?.close(); pdfFd?.close(); pdf = null; pdfFd = null
                if (f != null && f.exists()) try {
                    pdf = openPdfRenderer(f) { pdfFd = it }
                } catch (_: Exception) {}
                main.post { pdfCache.evictAll(); viewMoved() }   // paper only: the stroke cache stays valid
            }
        }

        /** World rect of PDF page p's content (fit to width, centred like drawPaper) and points → world scale. */
        private fun pdfFrame(p: Int, pw: Int, ph: Int): Pair<RectF, Float> {
            val top = p * PAGE_H + (if (p > 0) 8f else 0f); val bot = (p + 1) * PAGE_H - (if (p < doc.pages - 1) 8f else 0f)
            val s = PAGE_W / pw; val h = ph * s; val y0 = (top + bot) / 2f - h / 2f
            return RectF(0f, y0, PAGE_W, y0 + h) to s
        }
        private fun <T> onPage(w: FloatArray, fallback: T, block: (PdfRenderer.Page, Float, Float, RectF, Float) -> T): T {
            val np = (w[1] / PAGE_H).toInt().coerceIn(0, doc.pages - 1); val p = doc.pdfPage(np)
            if (p < 0) return fallback
            return try { pdfPool.submit<T> {
                val r = pdf ?: return@submit fallback
                if (p >= r.pageCount) return@submit fallback
                r.openPage(p).use { pg -> val (fr, s) = pdfFrame(np, pg.width, pg.height); block(pg, (w[0] - fr.left) / s, (w[1] - fr.top) / s, fr, s) }
            }.get() } catch (_: Exception) { fallback }
        }
        /** Is there PDF text under world point w? (a few points of slack so starting just left of a word counts) */
        @androidx.annotation.RequiresApi(35)
        fun textAt(w: FloatArray): Boolean = onPage(w, false) { pg, x, y, _, _ ->
            pg.textContents.any { tc -> tc.bounds.any { b -> RectF(b).apply { inset(-6f, -3f) }.contains(x, y) } }
        }
        /** Line rects (world) of the PDF text between two world points on the same page, like a text selection. */
        @androidx.annotation.RequiresApi(35)
        fun textBetween(a: FloatArray, b: FloatArray): List<RectF> = onPage(a, emptyList()) { pg, ax, ay, fr, s ->
            val bx = (b[0] - fr.left) / s; val by = ((b[1].coerceIn(fr.top, fr.bottom)) - fr.top) / s
            val sel = pg.selectContent(android.graphics.pdf.models.selection.SelectionBoundary(android.graphics.Point(ax.toInt(), ay.toInt())),
                android.graphics.pdf.models.selection.SelectionBoundary(android.graphics.Point(bx.toInt(), by.toInt()))) ?: return@onPage emptyList()
            sel.selectedTextContents.flatMap { it.bounds }.map { r -> RectF(fr.left + r.left * s, fr.top + r.top * s, fr.left + r.right * s, fr.top + r.bottom * s) }
        }

        /** http/https link under world point w on a PDF page, or null. */
        @androidx.annotation.RequiresApi(35)
        fun linkAt(w: FloatArray): Uri? = onPage<Uri?>(w, null) { pg, x, y, _, _ ->
            pg.linkContents.firstOrNull { l -> l.bounds.any { it.contains(x, y) } }?.uri
        }

        private fun renderPdf(p: Int, bucket: Int): Bitmap? {
            val r = pdf ?: return null
            if (p >= r.pageCount) return null
            return r.openPage(p).use { pg ->
                // a 4096-px slide is ~37 MB: two of those overflowed the cache, each render evicted the
                // other visible page and the pair re-rendered forever (flicker). Keep one page <= 1/4 cache.
                var w = bucket; var h = (bucket.toFloat() * pg.height / pg.width).toInt()
                val budget = pdfCache.maxSize() / 4
                if (w.toLong() * h * 4 > budget) {
                    val f = Math.sqrt(budget.toDouble() / (w.toLong() * h * 4)); w = (w * f).toInt(); h = (h * f).toInt()
                }
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE); pg.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
            }
        }

        private fun pdfBitmap(p: Int, pxWidth: Int, blocking: Boolean = false): Bitmap? {
            val bucket = min(4096, max(256, Integer.highestOneBit(max(1, pxWidth)) * 2))   // re-render only on big zoom steps
            val key = "$p@$bucket"
            pdfCache.get(key)?.let { return it }
            if (blocking) return pdfPool.submit<Bitmap?> { renderPdf(p, bucket) }.get()
            if (pending.add(key)) pdfPool.execute { val bmp = renderPdf(p, bucket); main.post { pending.remove(key); if (bmp != null) pdfCache.put(key, bmp); viewMoved() } }   // paper only: a PDF page arriving must not re-record every stroke
            return pdfCache.snapshot().entries.firstOrNull { it.key.startsWith("$p@") }?.value   // any resolution meanwhile
        }

        /** Paper (template or PDF page) for page p, drawn through matrix m (world → canvas). */
        fun drawPaper(c: Canvas, m: Matrix, p: Int, widthPx: Float, blocking: Boolean = true) {
            val tpl = doc.tplFor(p)
            val bg = parseColour(tpl.bg) or (0xff shl 24)
            val top = p * PAGE_H; val bot = top + PAGE_H
            val r = RectF(0f, top + (if (p > 0) 8f else 0f), PAGE_W, bot - (if (p < doc.pages - 1) 8f else 0f)); m.mapRect(r)
            paint.style = Paint.Style.FILL; paint.color = bg; c.drawRect(r, paint)
            if (doc.pdfPage(p) >= 0) {
                pdfBitmap(doc.pdfPage(p), widthPx.toInt(), blocking)?.let { b ->
                    val h = r.width() * b.height / b.width
                    c.drawBitmap(b, null, RectF(r.left, r.top + (r.height() - h) / 2f, r.right, r.top + (r.height() + h) / 2f),
                        paint.apply { isFilterBitmap = true; colorFilter = if (tpl.dark || doc.invMedia) INVERT else null })
                    paint.colorFilter = null
                }
                return
            }
            val rule = mix(bg, if (tpl.dark) Color.WHITE else Color.BLACK, if (tpl.dark) 0.25f else 0.2f)
            val lw = max(1f, tpl.lw / 4f)
            val v = FloatArray(9); m.getValues(v); val s = v[Matrix.MSCALE_X]; val ox = v[Matrix.MTRANS_X]; val oy = v[Matrix.MTRANS_Y]
            paint.color = rule
            val g = tpl.gap
            fun hline(y: Float) { val sy = y * s + oy; c.drawRect(r.left, sy, r.right, sy + lw, paint) }
            fun vline(x: Float, y0: Float = top, y1: Float = bot) { val sx = x * s + ox; c.drawRect(sx, max(r.top, y0 * s + oy), sx + lw, min(r.bottom, y1 * s + oy), paint) }
            when (tpl.kind) {
                "rule", "cornell", "cornellB", "legal" -> { var y = top + g; while (y < bot) { hline(y); y += g } }
                "grid", "engineering" -> { var y = top + g; while (y < bot) { hline(y); y += g }; var x = g; while (x < PAGE_W) { vline(x); x += g } }
                "music" -> { var y = top + 90f; while (y + 56f < bot - 40f) { for (j in 0 until 5) hline(y + j * 14f); y += 120f } }
                "hex", "guitar" -> { Wave28.paper(c, tpl.kind, paint, s, ox, oy, top, bot, g, lw); paint.color = rule }
                "dot" -> { var y = top + g; while (y < bot) { var x = g; while (x < PAGE_W) { c.drawCircle(x * s + ox, y * s + oy, 1.5f, paint); x += g }; y += g } }
            }
            if (tpl.layer.isNotEmpty()) layerFor(tpl.layer)?.let { (its, els) ->
                // custom template: fixed background, never in doc.strokes/elements so it can't be selected or erased
                val lm = Matrix(m).apply { preTranslate(0f, top) }
                c.save(); c.clipRect(r); c.concat(lm)
                for (el in els) drawElement(c, el)
                drawInkGroup(c, its, lm, RectF(0f, 0f, PAGE_W, PAGE_H))
                c.restore()
            }
            if (p == 0) paperLayout(tpl)?.let { drawPaperLayout(c, it, paint, s, ox, oy, lw, rule, mix(bg, if (tpl.dark) Color.WHITE else Color.BLACK, if (tpl.dark) 0.5f else 0.45f)) }
            if (tpl.kind == "cornell") { vline(PAGE_W * .28f, top, top + PAGE_H * .8f); hline(top + PAGE_H * .8f) }
            if (tpl.kind == "legal") { paint.color = 0xFFC83C3C.toInt(); vline(PAGE_W * .12f) }
            if (tpl.kind == "cornellB") { hline(top + PAGE_H * .1f); vline(PAGE_W * .28f, top + PAGE_H * .1f, bot) }
            if (tpl.kind == "engineering") {
                paint.color = mix(bg, if (tpl.dark) Color.WHITE else Color.BLACK, if (tpl.dark) 0.45f else 0.4f)
                var y = top + 5 * g; while (y < bot) { hline(y); y += 5 * g }; var x = 5 * g; while (x < PAGE_W) { vline(x); x += 5 * g }
            }
        }

        private val fullR = RectF(); private val vis0R = RectF()   // reused every frame (no per-frame allocation in the flat path)
        override fun onDraw(c: Canvas) {
            c.drawColor(surround)
            if (!::doc.isInitialized) return
            val full = fullR.apply { set(0f, 0f, width.toFloat(), height.toFloat()) }; val vis0 = vis0R.apply { set(full); worldRect(this) }
            if (!spread) for (p in 0 until doc.pages) {
                if ((p + 1) * PAGE_H < vis0.top || p * PAGE_H > vis0.bottom) continue
                drawPaper(c, pageMatrix(0), p, PAGE_W * scale, blocking = false)
            }
            // spread: one clipped pass per visible page, each through its own pageMatrix; flat mode is the single pass (page 0) as before
            for (p in if (spread) 0 until doc.pages else 0..0) {
            var vis = vis0
            if (spread) {
                val pr = RectF(0f, p * PAGE_H, PAGE_W, (p + 1) * PAGE_H); val sr = RectF(pr).also { pinned(p) { screenRect(it) } }
                if (!RectF.intersects(sr, full)) continue
                vis = RectF(full).also { Matrix().also { im -> pageMatrix(p).invert(im); im.mapRect(it) } }
                if (!vis.intersect(pr)) continue
                c.save(); c.clipRect(sr); drawPaper(c, pageMatrix(p), p, PAGE_W * scale, blocking = false)
            }
            // the renderer only reads the transform for level of detail; the canvas must carry it too
            if (c.isHardwareAccelerated) drawContentCached(c, p, vis) else withPageView(c, p) { drawContent(c, p, vis) }
            if (spread) c.restore()
            }
            caches.keys.retainAll(drawn).also { drawn.clear() }
        }

        // ---- content cache: strokes + elements recorded once (world coords) into a RenderNode; a pan only replays it under the
        // new view matrix on the GPU instead of re-running every stroke/element draw per frame. Re-recorded when content changes
        // (any page.invalidate()), when zoom changes (stroke level of detail), or when the view leaves the recorded band
        // (visible area ± one screen). Spread: one recording per visible page (whole page, world coords), replayed through
        // that page's pageMatrix; pages that scroll out of view drop their recording.
        private val caches = HashMap<Int, ContentCache>(); private val drawn = HashSet<Int>()
        override fun invalidate() { caches.values.forEach { it.dirty = true }; super.invalidate() }
        /** Pan/zoom only: redraw without throwing away the recorded content. */
        fun viewMoved() { lastMoveNs = System.nanoTime(); super.invalidate() }
        private fun drawContentCached(c: Canvas, p: Int, vis: RectF) {
            val key = if (spread) p else -1
            drawn += key
            val k = caches.getOrPut(key) { ContentCache() }
            // mid-pinch / zoom animation: replay the old recording scaled (path draws stay vector-sharp), re-record once it settles
            val z = scaleDetector.isInProgress || vpAnimator?.isRunning == true
            if (k.dirty || (k.scale != scale && !z) || !k.band.contains(vis)) {
                val band = if (spread) RectF(-1e5f, p * PAGE_H, 1e5f, (p + 1) * PAGE_H)
                    else RectF(vis).apply { val h = height() * (if (z) 3f else 1.5f); top -= h; bottom += h; left = -1e5f; right = 1e5f }
                k.node.setPosition(0, 0, PAGE_W.toInt().coerceAtLeast(1), (doc.pages * PAGE_H).toInt().coerceAtLeast(1))
                val rc = k.node.beginRecording(); val t0 = System.nanoTime()
                renderer = pathRenderer
                try { drawContent(rc, p, band) } finally { renderer = meshRenderer; k.node.endRecording(); FramePerf.recorded(System.nanoTime() - t0, items.size) }
                k.dirty = false; k.scale = scale; k.band.set(band)
            }
            c.save(); c.concat(pageMatrix(p)); c.drawRenderNode(k.node); c.restore()
            // view still inside the band but near its edge: once motion stops, re-centre the band (and prefetch neighbour PDF pages)
            // while idle, so the next pan never has to re-record mid-gesture
            if (!spread && !k.dirty) { val m = vis.height() * 0.4f; if (vis.top - k.band.top < m || k.band.bottom - vis.bottom < m) scheduleIdle() }
        }
        private var lastMoveNs = 0L
        private val idleTask = Runnable {
            if (System.nanoTime() - lastMoveNs < 140_000_000L || scroller.isFinished.not()) { scheduleIdle(); return@Runnable }
            caches.values.forEach { it.dirty = true }; super.invalidate()
            val cp = currentPage()
            if (doc.pages > 0) for (q in intArrayOf(cp + 1, cp - 1)) if (q in 0 until doc.pages && doc.pdfPage(q) >= 0) pdfBitmap(doc.pdfPage(q), (PAGE_W * scale).toInt())
        }
        private fun scheduleIdle() { removeCallbacks(idleTask); postDelayed(idleTask, 160) }

        private fun drawContent(c: Canvas, p: Int, vis: RectF) {
            val moving = selectedElement?.takeIf { dragOffset[0] != 0f || dragOffset[1] != 0f }
            fun shown(el: Element) = when { el.id == elPreview?.id -> elPreview!!; el.id == moving?.id -> el.moved(dragOffset[0], dragOffset[1]); else -> el }
            val carried = if (gMode != 0) selElements().map { it.id }.toSet() else emptySet()
            for (el in doc.elements) if (el.type != "tape" && el.id !in carried && el.y < vis.bottom && el.y + el.h > vis.top) drawElement(c, shown(el))
            val hidden = if (dragOffset[0] != 0f || dragOffset[1] != 0f || selResize >= 0 || gMode != 0) selected.toSet() else emptySet()
            drawInk(c, items.filter { it !in hidden && RectF.intersects(it.box, vis) }, pageMatrix(p), vis)
            for ((_, b) in linkSpans()) if (RectF.intersects(b, vis)) c.drawLine(b.left, b.bottom + 2f, b.right, b.bottom + 2f, linkPaint)
            for (el in doc.elements) if (el.type == "tape" && el.id !in carried) drawElement(c, shown(el))
        }
    }
}

private class ContentCache { val node = android.graphics.RenderNode("ink-content").apply { setClipToBounds(false) }; var dirty = true; var scale = 0f; val band = RectF() }
