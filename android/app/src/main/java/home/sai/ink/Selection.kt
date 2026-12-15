package home.sai.ink

import android.graphics.Matrix
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Oriented selection frame (Notewise F1, see NOTEWISE_MAP.md): centre, unrotated size, angle in degrees clockwise.
 * Every move / resize / rotate is "old frame → new frame", applied to strokes and elements as one matrix, so the box
 * stays tilted with its content instead of snapping back to an upright bounding box.
 */
data class Frame(val cx: Float, val cy: Float, val w: Float, val h: Float, val ang: Float) {
    private val rad get() = Math.toRadians(ang.toDouble())

    /** Local offset from the centre (unrotated frame) → page units. */
    fun toWorld(lx: Float, ly: Float): FloatArray {
        val c = cos(rad).toFloat(); val s = sin(rad).toFloat()
        return floatArrayOf(cx + lx * c - ly * s, cy + lx * s + ly * c)
    }
    fun toLocal(x: Float, y: Float): FloatArray {
        val c = cos(rad).toFloat(); val s = sin(rad).toFloat(); val dx = x - cx; val dy = y - cy
        return floatArrayOf(dx * c + dy * s, -dx * s + dy * c)
    }
    /** Corner k in local coordinates: 0 top-left, 1 top-right, 2 bottom-right, 3 bottom-left. */
    fun cornerLocal(k: Int) = floatArrayOf(if (k == 1 || k == 2) w / 2 else -w / 2, if (k >= 2) h / 2 else -h / 2)
    fun corners() = (0..3).map { cornerLocal(it).let { l -> toWorld(l[0], l[1]) } }
    fun contains(x: Float, y: Float) = toLocal(x, y).let { abs(it[0]) <= w / 2 && abs(it[1]) <= h / 2 }

    /** Content matrix taking this frame onto [o]: scale happens along the frame's own axes. */
    fun matrixTo(o: Frame) = Matrix().apply {
        setTranslate(-cx, -cy); postRotate(-ang)
        postScale(if (w > 0f) o.w / w else 1f, if (h > 0f) o.h / h else 1f)
        postRotate(o.ang); postTranslate(o.cx, o.cy)
    }

    companion object {
        const val SNAP_STEP = 45f       // F1: nearest of 0/45/90 after mod 90 → every 45°
        const val SNAP_WITHIN = 5f      // lu.d0: 5° to engage

        /** Rotation snapping: lands exactly on a multiple of 45° when within 5° of it. */
        fun snapAngle(a: Float): Float {
            val n = (a / SNAP_STEP).roundToInt() * SNAP_STEP
            return if (abs(a - n) <= SNAP_WITHIN) n else a
        }
        fun norm(a: Float) = ((a % 360f) + 540f) % 360f - 180f     // → (-180, 180]
        fun pointerAngle(cx: Float, cy: Float, x: Float, y: Float) = Math.toDegrees(atan2((y - cy).toDouble(), (x - cx).toDouble())).toFloat()
    }
}

/** A stroke carried along by a frame change; widths follow the area scale. */
fun transformStroke(d: StrokeData, m: Matrix, sx: Float, sy: Float): StrokeData {
    val flat = FloatArray(d.pts.size * 2).also { a -> d.pts.forEachIndexed { i, p -> a[2 * i] = p[0]; a[2 * i + 1] = p[1] } }
    m.mapPoints(flat)
    return d.copy(pts = d.pts.mapIndexed { i, p -> floatArrayOf(flat[2 * i], flat[2 * i + 1], p[2]) },
        w = d.w * sqrt(abs(sx * sy)).coerceIn(0.25f, 6f))
}

/**
 * An element carried along by a frame change. Its own box stays a rectangle: when it sits square to the frame the
 * frame's x/y scale map onto its w/h (swapped at 90°); at any other relative angle it scales uniformly.
 */
fun transformElement(e: Element, from: Frame, to: Frame): Element {
    val m = from.matrixTo(to)
    val c = floatArrayOf(e.cx, e.cy).also { m.mapPoints(it) }
    val sx = if (from.w > 0f) to.w / from.w else 1f; val sy = if (from.h > 0f) to.h / from.h else 1f
    val rel = ((e.rot - from.ang) % 180f + 180f) % 180f
    val (nw, nh) = when {
        rel < 1f || rel > 179f -> e.w * sx to e.h * sy
        abs(rel - 90f) < 1f -> e.w * sy to e.h * sx
        else -> sqrt(abs(sx * sy)).let { s -> e.w * s to e.h * s }
    }
    val rot = Frame.norm(e.rot + (to.ang - from.ang)).let { if (abs(it) < 0.01f) 0f else it }
    val out = e.copy(x = c[0] - nw / 2, y = c[1] - nh / 2, w = nw, h = nh, rot = rot)
    // connectors (F4/F12): an attached end (has "id") re-resolves itself from its target's new box on the next draw;
    // a free end ({"x","y"}) has no target to follow, so it must be carried through the same matrix by hand.
    return if (e.type == "connector") out.copy(cfrom = mapFreeConnectorEnd(e.cfrom, m), cto = mapFreeConnectorEnd(e.cto, m), pts = e.pts.map { p -> floatArrayOf(p[0], p[1]).also { m.mapPoints(it) } }) else out
}

private fun mapFreeConnectorEnd(end: org.json.JSONObject?, m: Matrix): org.json.JSONObject? {
    if (end == null || end.has("id")) return end
    val p = floatArrayOf(end.optDouble("x", 0.0).toFloat(), end.optDouble("y", 0.0).toFloat())
    m.mapPoints(p)
    return org.json.JSONObject().put("x", p[0].toDouble()).put("y", p[1].toDouble())
}

/** Axis-aligned frame around strokes' boxes and elements' rotated corners. */
fun frameAround(boxes: List<android.graphics.RectF>, els: List<Element>): Frame? {
    val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
    boxes.forEach { xs += it.left; xs += it.right; ys += it.top; ys += it.bottom }
    els.forEach { e -> e.corners().forEach { xs += it[0]; ys += it[1] } }
    if (xs.isEmpty()) return null
    val l = xs.min(); val r = xs.max(); val t = ys.min(); val b = ys.max()
    return Frame((l + r) / 2, (t + b) / 2, r - l, b - t, 0f)
}

/** Resize by dragging corner [k] of [start] to world point [p]; the opposite corner stays put. */
fun resizeFrame(start: Frame, k: Int, p: FloatArray, keepAspect: Boolean, minSize: Float = 20f): Frame {
    val q = start.toLocal(p[0], p[1]); val opp = start.cornerLocal((k + 2) % 4)
    var w = abs(q[0] - opp[0]).coerceAtLeast(minSize); var h = abs(q[1] - opp[1]).coerceAtLeast(minSize)
    if (keepAspect && start.w > 0f && start.h > 0f) {
        val ar = start.w / start.h
        if (w / h > ar) h = w / ar else w = h * ar
    }
    val lx = opp[0] + (if (q[0] >= opp[0]) w else -w) / 2; val ly = opp[1] + (if (q[1] >= opp[1]) h else -h) / 2
    val c = start.toWorld(lx, ly)
    return Frame(c[0], c[1], w, h, start.ang)
}

/** Distance helper for handle hit tests (screen pixels). */
fun near(ax: Float, ay: Float, bx: Float, by: Float, r: Float) = hypot(ax - bx, ay - by) <= r

/** Side-handle resize (Wave 19, at.b.m): drag the middle of side [side] (0 top, 1 right, 2 bottom, 3 left) of [start] to [p]; the opposite side stays put. */
fun resizeSide(start: Frame, side: Int, p: FloatArray, minSize: Float = 20f): Frame {
    val q = start.toLocal(p[0], p[1]); val horiz = side == 1 || side == 3
    val dir = if (side == 1 || side == 2) 1f else -1f
    val fixed = -dir * (if (horiz) start.w else start.h) / 2
    val n = ((if (horiz) q[0] else q[1]) - fixed).times(dir).coerceAtLeast(minSize)
    val mid = fixed + dir * n / 2
    val c = if (horiz) start.toWorld(mid, 0f) else start.toWorld(0f, mid)
    return if (horiz) Frame(c[0], c[1], n, start.h, start.ang) else Frame(c[0], c[1], start.w, n, start.ang)
}
fun sideMid(f: Frame, k: Int): FloatArray = when (k) { 0 -> f.toWorld(0f, -f.h / 2); 1 -> f.toWorld(f.w / 2, 0f); 2 -> f.toWorld(0f, f.h / 2); else -> f.toWorld(-f.w / 2, 0f) }
/** Side handle within [r] screen px of (sx,sy), or -1. */
fun sideAt(f: Frame, view: Matrix, sx: Float, sy: Float, r: Float): Int =
    (0..3).firstOrNull { k -> sideMid(f, k).also { view.mapPoints(it) }.let { near(sx, sy, it[0], it[1], r) } } ?: -1
fun drawSideHandles(c: android.graphics.Canvas, f: Frame, view: Matrix, fill: android.graphics.Paint, stroke: android.graphics.Paint) {
    for (k in 0..3) { val p = sideMid(f, k).also { view.mapPoints(it) }; c.drawRect(p[0] - 9f, p[1] - 9f, p[0] + 9f, p[1] + 9f, fill); c.drawRect(p[0] - 9f, p[1] - 9f, p[0] + 9f, p[1] + 9f, stroke) }
}

/** Mirror about the frame's own vertical axis ([horizontal]) or horizontal axis, in its (possibly rotated) axes. */
fun flipMatrix(f: Frame, horizontal: Boolean) = Matrix().apply {
    setTranslate(-f.cx, -f.cy); postRotate(-f.ang); postScale(if (horizontal) -1f else 1f, if (horizontal) 1f else -1f); postRotate(f.ang); postTranslate(f.cx, f.cy)
}
/** Element carried through a flip: centre mirrored, angle reflected; shape points mirrored when the element sits square to the frame. Text and images keep their glyphs/pixels. */
fun flipElement(e: Element, f: Frame, m: Matrix, horizontal: Boolean): Element {
    val c = floatArrayOf(e.cx, e.cy).also { m.mapPoints(it) }
    val rot = Frame.norm(2 * f.ang - e.rot).let { if (abs(it) < 0.01f) 0f else it }
    val rel = ((e.rot - f.ang) % 180f + 180f) % 180f
    val aligned = rel < 1f || rel > 179f; val quarter = abs(rel - 90f) < 1f
    val out = e.copy(x = c[0] - e.w / 2, y = c[1] - e.h / 2, rot = rot)
    if (e.type == "connector") return out.copy(cfrom = mapFreeConnectorEnd(e.cfrom, m), cto = mapFreeConnectorEnd(e.cto, m), pts = e.pts.map { p -> floatArrayOf(p[0], p[1]).also { m.mapPoints(it) } })
    val fx = (aligned && horizontal) || (quarter && !horizontal); val fy = (aligned && !horizontal) || (quarter && horizontal)
    return if (e.pts.isEmpty() || !(fx || fy)) out else out.copy(pts = e.pts.map { p -> floatArrayOf(if (fx) 1f - p[0] else p[0], if (fy) 1f - p[1] else p[1]) + p.drop(2) })
}

/** Selection-bar buttons: mirror left-right / top-bottom. */
@Composable
fun FlipButtons(canvas: NoteCanvas) {
    TextButton({ canvas.flipSelection(true) }) { Text("Flip H") }
    TextButton({ canvas.flipSelection(false) }) { Text("Flip V") }
}
