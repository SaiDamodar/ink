package home.sai.ink

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/**
 * On-page ruler (Notewise F5, see NOTEWISE_MAP.md): straight edge, 45° and 30-60-90 set squares, protractor.
 * Lives in page units like the ink; not saved in the note (a drawing aid, like Notewise's).
 */
/** Wave 25: 'fix size' — protractor and set squares can't be resized by handle or pinch (in-memory, survives ruler swaps). */
var rulerFixSize = false

class Ruler(var kind: String, var cx: Float, var cy: Float, var ang: Float = 0f) {
    var size = if (kind == "protractor") 280f else if (kind == "straight") 760f else 420f
    var imperial = false; var full = false      // ruler units · 360° protractor
    private val band = 96f                      // straight edge thickness

    companion object {
        const val CM = 1000f / 21f              // page is A4 wide: 21 cm = 1000 units
        val KINDS = listOf("straight" to "Straight edge", "square45" to "Set square 45°", "square30" to "Set square 30°/60°", "protractor" to "Protractor")
        // tap-the-dial snap sets (xv.b / xv.n / xv.k)
        fun snapAngles(kind: String) = when (kind) {
            "square30" -> listOf(0f, 30f, 90f, 120f, 180f, 210f, 270f, 300f, 360f)
            else -> listOf(0f, 45f, 90f, 135f, 180f, 225f, 270f, 315f, 360f)
        }
    }

    /** Outline in local coordinates (centre at 0,0, unrotated). */
    fun localOutline(): List<FloatArray> = when (kind) {
        "straight" -> listOf(floatArrayOf(-size / 2, -band / 2), floatArrayOf(size / 2, -band / 2), floatArrayOf(size / 2, band / 2), floatArrayOf(-size / 2, band / 2))
        "square45" -> listOf(floatArrayOf(-size / 2, size / 2), floatArrayOf(size / 2, size / 2), floatArrayOf(-size / 2, -size / 2))
        "square30" -> { val h = size * tan(Math.toRadians(30.0)).toFloat()
            listOf(floatArrayOf(-size / 2, h / 2), floatArrayOf(size / 2, h / 2), floatArrayOf(-size / 2, -h / 2)) }
        else -> List(if (full) 72 else 37) { i -> val a = Math.toRadians(180.0 + i * 5.0); floatArrayOf((size * cos(a)).toFloat(), (size * sin(a)).toFloat()) }   // semicircle, flat side down
    }
    fun toWorld(p: FloatArray): FloatArray { val a = Math.toRadians(ang.toDouble()); val c = cos(a).toFloat(); val s = sin(a).toFloat()
        return floatArrayOf(cx + p[0] * c - p[1] * s, cy + p[0] * s + p[1] * c) }
    fun toLocal(x: Float, y: Float): FloatArray { val a = Math.toRadians(ang.toDouble()); val c = cos(a).toFloat(); val s = sin(a).toFloat()
        val dx = x - cx; val dy = y - cy; return floatArrayOf(dx * c + dy * s, -dx * s + dy * c) }
    fun outline() = localOutline().map { toWorld(it) }

    /** Straight edges the pen can snap to (world segments). The protractor snaps to its flat side. */
    fun edges(): List<Pair<FloatArray, FloatArray>> {
        val o = outline()
        return if (kind == "protractor") listOf(o.first() to (if (full) o[36] else o.last()))
        else o.indices.map { o[it] to o[(it + 1) % o.size] }
    }

    /** "Snap to ruler graduation": p (already on edge [ed]) moves to the nearest tick, measured from the end the ticks are drawn from. */
    fun snapGrad(ed: Pair<FloatArray, FloatArray>, p: FloatArray): FloatArray {
        if (kind == "protractor") return p
        val e = edges(); val rev = kind == "straight" && ed.first[0] == e[2].first[0] && ed.first[1] == e[2].first[1]
        val a = if (rev) ed.second else ed.first; val b = if (rev) ed.first else ed.second
        val len = hypot(b[0] - a[0], b[1] - a[1]); if (len < 1f) return p
        val unit = if (imperial) 2.54f * CM / 16f else CM / 10f
        val d = ((p[0] - a[0]) * (b[0] - a[0]) + (p[1] - a[1]) * (b[1] - a[1])) / len
        val t = (Math.round(d / unit) * unit).coerceIn(0f, len)
        return floatArrayOf(a[0] + (b[0] - a[0]) / len * t, a[1] + (b[1] - a[1]) / len * t)
    }

    fun contains(x: Float, y: Float): Boolean {
        val l = toLocal(x, y)
        return when (kind) {
            "straight" -> abs(l[0]) <= size / 2 && abs(l[1]) <= band / 2
            "protractor" -> (full || l[1] <= 0f) && hypot(l[0], l[1]) <= size
            else -> { val p = localOutline(); val path = Path().apply { moveTo(p[0][0], p[0][1]); p.drop(1).forEach { lineTo(it[0], it[1]) }; close() }
                val b = RectF(); path.computeBounds(b, true); b.contains(l[0], l[1]) && pointInTriangle(l, p[0], p[1], p[2]) }
        }
    }
    private fun pointInTriangle(p: FloatArray, a: FloatArray, b: FloatArray, c: FloatArray): Boolean {
        fun s(p1: FloatArray, p2: FloatArray, p3: FloatArray) = (p1[0] - p3[0]) * (p2[1] - p3[1]) - (p2[0] - p3[0]) * (p1[1] - p3[1])
        val d1 = s(p, a, b); val d2 = s(p, b, c); val d3 = s(p, c, a)
        return !((d1 < 0 || d2 < 0 || d3 < 0) && (d1 > 0 || d2 > 0 || d3 > 0))
    }

    /** The dial: where the angle is shown and tapped (centre for the straight edge, else near the right angle / centre). */
    fun dial(): FloatArray = toWorld(when (kind) {
        "straight" -> floatArrayOf(0f, 0f)
        "protractor" -> floatArrayOf(0f, -size * 0.25f)
        else -> localOutline().let { p -> floatArrayOf((p[0][0] * 2 + p[1][0]) / 3, (p[0][1] * 2 + p[2][1]) / 3) }
    })

    /** Nearest edge within [maxDist] of world point p, or null. */
    fun edgeNear(p: FloatArray, maxDist: Float): Pair<FloatArray, FloatArray>? =
        edges().map { it to segDist(p, it.first, it.second) }.filter { it.second <= maxDist }.minByOrNull { it.second }?.first

    // ---- handles: 0 rotate, 1 resize (Notewise gu.a). Sit just outside the shape, a fixed screen distance away.
    fun handleOff(view: Matrix, density: Float) = 30f * density / view.mapRadius(1f)
    fun handlePos(k: Int, off: Float): FloatArray = toWorld(when {
        k == 1 -> floatArrayOf((if (kind == "protractor") size else size / 2) + off, 0f)
        kind == "protractor" -> floatArrayOf(0f, -size - off)
        else -> floatArrayOf(-size / 2 - off, 0f)
    })
    /** Handle under screen point (sx,sy), or -1. */
    fun handleAt(sx: Float, sy: Float, view: Matrix, density: Float): Int {
        for (k in 0..(if (locked()) 0 else 1)) { val h = handlePos(k, handleOff(view, density)).also { view.mapPoints(it) }
            if (hypot(h[0] - sx, h[1] - sy) < 24f * density) return k }
        return -1
    }
    fun locked() = rulerFixSize && kind != "straight"
    private var anim: android.animation.ValueAnimator? = null
    /** Wave 25: ease the ruler to [target] degrees over 180 ms along the shorter way. */
    fun animateAng(target: Float, tick: () -> Unit) {
        anim?.cancel(); val a0 = ang; val d = Frame.norm(target - a0)
        anim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply { duration = 180; addUpdateListener { ang = a0 + d * it.animatedFraction; tick() }; start() }
    }
    fun rotateTo(wx: Float, wy: Float) {
        val base = if (kind == "protractor") -90f else 180f
        val a = Math.toDegrees(kotlin.math.atan2((wy - cy).toDouble(), (wx - cx).toDouble())).toFloat() - base
        val n = ((a % 360f) + 360f) % 360f
        ang = snapAngles(kind).minBy { abs(it - n) }.takeIf { abs(it - n) < 3f } ?: a
    }
    fun resizeTo(wx: Float, wy: Float, off: Float) {
        if (locked()) return
        val d = hypot(wx - cx, wy - cy) - off
        if (kind == "protractor") size = d.coerceIn(120f, 700f) else size = (2 * d).coerceIn(160f, 1400f)
    }
    fun bounds() = outline().let { o -> RectF(o.minOf { it[0] }, o.minOf { it[1] }, o.maxOf { it[0] }, o.maxOf { it[1] }) }
    /** After a drag: nudge the ruler flush with a page side it is within [snap] of; true = pushed clear off the visible area, so put it away. */
    fun settle(vis: RectF, pageW: Float, snap: Float): Boolean {
        val b = bounds()
        if (!RectF(vis).intersect(b)) return true
        if (b.left < snap && b.left > -b.width() / 2) cx -= b.left
        else if (b.right > pageW - snap && b.right < pageW + b.width() / 2) cx += pageW - b.right
        return false
    }
    /** A freehand stroke lying wholly within [tol] of one edge becomes a straight line along it (same pressure profile). */
    fun straighten(pts: List<FloatArray>, tol: Float): List<FloatArray>? {
        if (pts.size < 2) return null
        val e = edges().firstOrNull { (a, b) -> pts.all { segDist(it, a, b) <= tol } } ?: return null
        val out = pts.map { projectOnSeg(it, e.first, e.second).let { q -> floatArrayOf(q[0], q[1], it[2]) } }
        return if (hypot(out.first()[0] - out.last()[0], out.first()[1] - out.last()[1]) < 4 * tol) null else out
    }

    fun draw(c: Canvas, view: Matrix, dark: Boolean, density: Float) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = if (dark) 0x33FFFFFF else 0x22000000 }
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * density; color = if (dark) 0xAAFFFFFF.toInt() else 0x99000000.toInt() }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = line.color; textSize = 10f * density; textAlign = Paint.Align.CENTER }
        val o = outline().map { floatArrayOf(it[0], it[1]).also { q -> view.mapPoints(q) } }
        val path = Path().apply { moveTo(o[0][0], o[0][1]); o.drop(1).forEach { lineTo(it[0], it[1]) }; close() }
        c.drawPath(path, fill); c.drawPath(path, line)
        fun seg(a: FloatArray, b: FloatArray) { val p = floatArrayOf(a[0], a[1], b[0], b[1]); view.mapPoints(p); c.drawLine(p[0], p[1], p[2], p[3], line) }
        if (kind == "protractor") {                      // degree marks along the arc, labels every 30°
            for (d in 0..(if (full) 355 else 180) step 5) {
                val a = Math.toRadians(180.0 + d); val r0 = if (d % 30 == 0) size * 0.86f else if (d % 10 == 0) size * 0.9f else size * 0.94f
                seg(toWorld(floatArrayOf((r0 * cos(a)).toFloat(), (r0 * sin(a)).toFloat())), toWorld(floatArrayOf((size * cos(a)).toFloat(), (size * sin(a)).toFloat())))
                if (d % 30 == 0) { val t = toWorld(floatArrayOf((size * 0.76f * cos(a)).toFloat(), (size * 0.76f * sin(a)).toFloat())); view.mapPoints(t); c.drawText("$d", t[0], t[1] + text.textSize / 3, text)
                    val t2 = toWorld(floatArrayOf((size * 0.64f * cos(a)).toFloat(), (size * 0.64f * sin(a)).toFloat())); view.mapPoints(t2)   // complementary set, read from the other end
                    c.drawText("${(if (full) 360 else 180) - d}", t2[0], t2[1] + text.textSize / 3, Paint(text).apply { textSize *= 0.8f; alpha = 150 }) }
            }
        } else for ((a, b) in if (kind.startsWith("square")) edges() else edges().let { listOf(it[0], it[2].let { e -> e.second to e.first }) }) {   // mm ticks along the edge (every edge of a set square), cm numbers
            val len = hypot(b[0] - a[0], b[1] - a[1])
            val ux = (b[0] - a[0]) / len; val uy = (b[1] - a[1]) / len
            val nx = -uy; val ny = ux                     // into the ruler
            val sign = if (contains(a[0] + ux * 20 + nx * 6, a[1] + uy * 20 + ny * 6)) 1f else -1f
            val per = if (imperial) 16 else 10; val unit = if (imperial) 2.54f * CM / 16f else CM / 10f   // ticks per labelled step · tick spacing
            var mm = 0; var d = 0f
            while (d <= len) {
                val t = if (mm % per == 0) 22f else if (imperial) (if (mm % 8 == 0) 17f else if (mm % 4 == 0) 13f else 9f) else if (mm % 5 == 0) 15f else 9f
                val p0 = floatArrayOf(a[0] + ux * d, a[1] + uy * d)
                seg(p0, floatArrayOf(p0[0] + nx * t * sign, p0[1] + ny * t * sign))
                if (mm % per == 0 && mm > 0) { val q = floatArrayOf(p0[0] + nx * 34f * sign, p0[1] + ny * 34f * sign); view.mapPoints(q); c.drawText("${mm / per}", q[0], q[1] + text.textSize / 3, text) }
                mm++; d = mm * unit
            }
        }
        val hf = Paint(fill).apply { color = if (dark) 0xFF444444.toInt() else 0xFFEEEEEE.toInt() }
        for (k in 0..(if (locked()) 0 else 1)) { val h = handlePos(k, handleOff(view, density)).also { view.mapPoints(it) }
            c.drawCircle(h[0], h[1], 14f * density, hf); c.drawCircle(h[0], h[1], 14f * density, line)
            c.drawText(if (k == 0) "\u27F3" else "\u2194", h[0], h[1] + text.textSize / 3, text) }
        val dl = dial().also { view.mapPoints(it) }; val r = 17f * density
        c.drawCircle(dl[0], dl[1], r, Paint(line).apply { pathEffect = android.graphics.DashPathEffect(floatArrayOf(4f, 4f), 0f) })
        text.textSize = 11f * density
        c.drawText("${Math.round(((ang % 360f) + 360f) % 360f)}°", dl[0], dl[1] + text.textSize / 3, text)
    }
}

/** Distance from p to segment ab. */
fun segDist(p: FloatArray, a: FloatArray, b: FloatArray): Float {
    val dx = b[0] - a[0]; val dy = b[1] - a[1]; val l2 = dx * dx + dy * dy
    val t = if (l2 == 0f) 0f else (((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / l2).coerceIn(0f, 1f)
    return hypot(p[0] - (a[0] + t * dx), p[1] - (a[1] + t * dy))
}

/** p projected onto segment ab (clamped to it). */
fun projectOnSeg(p: FloatArray, a: FloatArray, b: FloatArray): FloatArray {
    val dx = b[0] - a[0]; val dy = b[1] - a[1]; val l2 = max(dx * dx + dy * dy, 1e-6f)
    val t = (((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / l2).coerceIn(0f, 1f)
    return floatArrayOf(a[0] + t * dx, a[1] + t * dy)
}
