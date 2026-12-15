package home.sai.ink

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Freehand tape (Notewise zv.c2.e0): a tape drag that bends away from its chord becomes a strip of tape following the
 * path — a "tape" Element with `pts` (fractions of its box) and `size` = strip width. A straight drag still makes
 * the old rectangle, so the tape tool needs no mode switch.
 */
class FreeTape {
    private val pts = ArrayList<FloatArray>()
    private var maxDev = 0f
    val isFree get() = maxDev > BEND

    fun begin(w: FloatArray) { pts.clear(); maxDev = 0f; pts += floatArrayOf(w[0], w[1]) }

    fun add(w: FloatArray) {
        val l = pts.lastOrNull() ?: return
        if (hypot(w[0] - l[0], w[1] - l[1]) < STEP) return
        pts += floatArrayOf(w[0], w[1])
        val a = pts[0]; val dx = w[0] - a[0]; val dy = w[1] - a[1]; val len = hypot(dx, dy)
        // deviation of the newest point from the start→newest chord; the bend only ever needs to exceed BEND once
        if (len > 1f) maxDev = maxOf(maxDev, pts.maxOf { abs((it[0] - a[0]) * dy - (it[1] - a[1]) * dx) / len })
    }

    /** The finished strip, or null when the drag was straight (caller makes the rectangle). Always resets. */
    fun take(width: Float = WIDTH): Element? {
        val out = if (isFree && pts.size >= 3) {
            val r = width / 2
            val l = pts.minOf { it[0] } - r; val t = pts.minOf { it[1] } - r
            val w = pts.maxOf { it[0] } + r - l; val h = pts.maxOf { it[1] } + r - t
            Element(type = "tape", x = l, y = t, w = w, h = h, size = width, pts = pts.map { floatArrayOf((it[0] - l) / w, (it[1] - t) / h) })
        } else null
        pts.clear(); maxDev = 0f
        return out
    }

    /** Live preview while dragging (screen space via [view]). */
    fun preview(c: Canvas, view: Matrix, p: Paint) {
        if (!isFree) return
        val path = Path(); pts.forEachIndexed { i, q -> val s = floatArrayOf(q[0], q[1]).also { view.mapPoints(it) }; if (i == 0) path.moveTo(s[0], s[1]) else path.lineTo(s[0], s[1]) }
        c.drawPath(path, p)
    }

    companion object {
        const val WIDTH = 44f
        private const val STEP = 6f
        private const val BEND = 40f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }

        fun draw(c: Canvas, e: Element, revealed: Boolean) {
            if (e.pts.size < 2) return
            val path = Path()
            e.pts.forEachIndexed { i, q -> val x = e.x + q[0] * e.w; val y = e.y + q[1] * e.h; if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
            paint.strokeWidth = e.size
            if (!revealed) { paint.color = 0x38000000; c.save(); c.translate(0f, 3f); c.drawPath(path, paint); c.restore() }
            paint.color = if (revealed) 0x336E8CC8 else parseColour(e.c ?: "#6e8cc8") or (0xff shl 24)
            c.drawPath(path, paint)
            if (!revealed && e.pat != null) Wave22.tapePattern(c, e, Path().also { paint.getFillPath(path, it) })
        }
    }
}
