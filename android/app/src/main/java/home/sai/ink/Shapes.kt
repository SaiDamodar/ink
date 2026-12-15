package home.sai.ink

import android.graphics.Path
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Geometry of `shape` elements (Notewise F3: shapes are objects with their own box + angle, not ink).
 * Everything here is in the element's unrotated frame, page units; NoteCanvas.drawElement rotates the canvas.
 */
object Shapes {
    private fun at(e: Element, p: FloatArray) = floatArrayOf(e.x + p[0] * e.w, e.y + p[1] * e.h)

    /** Polylines making up the outline (an arrow is shaft + head). Curves are Catmull-Rom smoothed. */
    fun outline(e: Element, steps: Int = 72): List<List<FloatArray>> = Wave20.outline(e) ?: when (e.kind) {
        "ellipse" -> listOf(List(steps + 1) { i -> val t = i * 2 * Math.PI / steps
            floatArrayOf(e.cx + e.w / 2 * cos(t).toFloat(), e.cy + e.h / 2 * sin(t).toFloat()) })
        "rect" -> listOf(listOf(floatArrayOf(e.x, e.y), floatArrayOf(e.x + e.w, e.y), floatArrayOf(e.x + e.w, e.y + e.h), floatArrayOf(e.x, e.y + e.h), floatArrayOf(e.x, e.y)))
        "tri", "poly" -> listOf(e.pts.map { at(e, it) }.let { it + listOf(it.first()) })
        "line" -> withHeads(e, e.pts.map { at(e, it) })
        "arrow" -> withHeads(e, listOf(at(e, e.pts[0]), at(e, e.pts[1])))
        "curve" -> withHeads(e, catmullRom(e.pts.map { at(e, it) }))
        "cylinder" -> {
            val ry = 0.12f
            val top = List(steps + 1) { i -> val t = i * 2 * Math.PI / steps
                floatArrayOf(e.x + e.w * (0.5f + 0.5f * cos(t).toFloat()), e.y + e.h * (ry + ry * sin(t).toFloat())) }
            val bottom = List(steps / 2 + 1) { i -> val t = Math.PI + i * Math.PI / (steps / 2)
                floatArrayOf(e.x + e.w * (0.5f + 0.5f * cos(t).toFloat()), e.y + e.h * (1f - ry + ry * sin(t).toFloat())) }
            listOf(top, bottom, listOf(floatArrayOf(e.x, e.y + e.h * ry), floatArrayOf(e.x, e.y + e.h * (1f - ry))),
                listOf(floatArrayOf(e.x + e.w, e.y + e.h * ry), floatArrayOf(e.x + e.w, e.y + e.h * (1f - ry))))
        }
        "cube" -> {
            // front/top/right faces of an isometric cube, each its own closed loop (shared edges just retrace)
            val fbl = at(e, floatArrayOf(0f, 1f)); val fbr = at(e, floatArrayOf(.65f, 1f))
            val ftr = at(e, floatArrayOf(.65f, .35f)); val ftl = at(e, floatArrayOf(0f, .35f))
            val btl = at(e, floatArrayOf(.35f, 0f)); val btr = at(e, floatArrayOf(1f, 0f)); val bbr = at(e, floatArrayOf(1f, .65f))
            listOf(listOf(fbl, fbr, ftr, ftl, fbl), listOf(ftl, ftr, btr, btl, ftl), listOf(fbr, ftr, btr, bbr, fbr))
        }
        "cone" -> {
            val ry = 0.12f; val apex = at(e, floatArrayOf(.5f, 0f))
            val base = List(steps + 1) { i -> val t = i * 2 * Math.PI / steps
                floatArrayOf(e.x + e.w * (0.5f + 0.5f * cos(t).toFloat()), e.y + e.h * (1f - ry + ry * sin(t).toFloat())) }
            listOf(base, listOf(apex, at(e, floatArrayOf(0f, 1f - ry))), listOf(apex, at(e, floatArrayOf(1f, 1f - ry))))
        }
        "sphere", "pyramid" -> Wave26.outline(e, steps)
        "axes" -> {
            val o = at(e, floatArrayOf(.06f, .94f)); val xe = at(e, floatArrayOf(.97f, .94f)); val ye = at(e, floatArrayOf(.06f, .03f))
            listOf(listOf(o, xe), head(o, xe, e.size), listOf(o, ye), head(o, ye, e.size))
        }
        else -> emptyList()
    }

    /** line/arrow/curve plus arrowhead wedges at whichever ends `e.heads` calls for (arrow defaults to "end"). */
    private fun withHeads(e: Element, line: List<FloatArray>): List<List<FloatArray>> {
        val heads = e.heads ?: if (e.kind == "arrow") "end" else "none"
        if (heads == "none" || line.size < 2) return listOf(line)
        val out = mutableListOf(line, head(line[line.size - 2], line.last(), e.size))
        if (heads == "both") out += head(line[1], line.first(), e.size)
        return out
    }

    /** A wedge for the head at `tip`, aimed away from `from`. Reused by Connectors' draw code. */
    fun head(from: FloatArray, tip: FloatArray, size: Float): List<FloatArray> {
        val len = max(18f, size * 5f).coerceAtMost(hypot(tip[0] - from[0], tip[1] - from[1]) * 0.45f)
        val ang = atan2((from[1] - tip[1]).toDouble(), (from[0] - tip[0]).toDouble())
        fun wing(d: Double) = floatArrayOf(tip[0] + len * cos(ang + d).toFloat(), tip[1] + len * sin(ang + d).toFloat())
        return listOf(wing(0.49), tip, wing(-0.49))
    }

    fun path(e: Element): Path = Path().apply {
        if (e.kind == "ellipse") { addOval(e.x, e.y, e.x + e.w, e.y + e.h, Path.Direction.CW); return@apply }
        for (line in outline(e)) line.forEachIndexed { i, p -> if (i == 0) moveTo(p[0], p[1]) else lineTo(p[0], p[1]) }
        if (e.kind in setOf("rect", "tri", "poly")) close()
    }

    /** Outline points in page coordinates (rotation applied) — for the eraser and lasso. */
    fun worldOutline(e: Element): List<FloatArray> {
        val a = Math.toRadians(e.rot.toDouble()); val c = cos(a).toFloat(); val s = sin(a).toFloat()
        return outline(e).flatten().map { p -> val dx = p[0] - e.cx; val dy = p[1] - e.cy; floatArrayOf(e.cx + dx * c - dy * s, e.cy + dx * s + dy * c) }
    }

    fun catmullRom(p: List<FloatArray>, seg: Int = 12): List<FloatArray> {
        if (p.size < 3) return p
        val out = ArrayList<FloatArray>()
        for (i in 0 until p.size - 1) {
            val p0 = p[max(0, i - 1)]; val p1 = p[i]; val p2 = p[i + 1]; val p3 = p[min(p.size - 1, i + 2)]
            for (k in 0 until seg) {
                val t = k / seg.toFloat(); val t2 = t * t; val t3 = t2 * t
                fun f(a: Float, b: Float, c: Float, d: Float) = 0.5f * (2 * b + (-a + c) * t + (2 * a - 5 * b + 4 * c - d) * t2 + (-a + 3 * b - 3 * c + d) * t3)
                out += floatArrayOf(f(p0[0], p1[0], p2[0], p3[0]), f(p0[1], p1[1], p2[1], p3[1]))
            }
        }
        out += p.last(); return out
    }

    /**
     * A shape element from page-space points: its box is their bounding box (padded so a flat line still has a box),
     * points stored as fractions. `rot` stays 0 — the points already carry any tilt.
     */
    fun fromPoints(kind: String, pts: List<FloatArray>, colour: String, width: Float, fill: String? = null): Element {
        val minX = pts.minOf { it[0] }; val maxX = pts.maxOf { it[0] }; val minY = pts.minOf { it[1] }; val maxY = pts.maxOf { it[1] }
        val w = max(maxX - minX, 1f); val h = max(maxY - minY, 1f)
        return Element(type = "shape", kind = kind, x = minX, y = minY, w = w, h = h, c = colour, size = width, bg = fill,
            pts = pts.map { floatArrayOf((it[0] - minX) / w, (it[1] - minY) / h) })
    }

    /** Rectangle / ellipse from an oriented frame (4 corners TL, TR, BR, BL): unrotated box + angle. */
    fun fromFrame(kind: String, c: List<FloatArray>, colour: String, width: Float, squareSnap: Boolean = true): Element {
        val cx = c.sumOf { it[0].toDouble() }.toFloat() / 4; val cy = c.sumOf { it[1].toDouble() }.toFloat() / 4
        var w = hypot(c[1][0] - c[0][0], c[1][1] - c[0][1]); var h = hypot(c[3][0] - c[0][0], c[3][1] - c[0][1])
        // F2: width/height within 0.8–1.25 → a true square / circle
        if (squareSnap && h > 0f && w / h in 0.8f..1.25f) { val m = (w + h) / 2; w = m; h = m }
        val rot = Math.toDegrees(atan2((c[1][1] - c[0][1]).toDouble(), (c[1][0] - c[0][0]).toDouble())).toFloat()
        return Element(type = "shape", kind = kind, x = cx - w / 2, y = cy - h / 2, w = w, h = h, rot = Frame.norm(rot).let { if (kotlin.math.abs(it) < 0.01f) 0f else it },
            c = colour, size = width)
    }

    // ------------------------------------------------------------------ shape-insert menu (NOTEWISE_MAP F4's 32-shape catalogue)
    /** Menu id -> label, in catalogue order. Most ids just pick a preset point list for the existing "poly"/"tri"/
     *  "curve"/"arrow" kinds (they already fill, dash and clip like any other shape); only cylinder/cube/cone/axes
     *  need their own outline() case above, since they're not a single closed polygon. */
    val CATALOGUE = listOf(
        "rect" to "Rectangle", "rrect" to "Rounded rect", "ellipse" to "Ellipse", "tri" to "Triangle",
        "righttri" to "Right triangle", "diamond" to "Diamond", "pentagon" to "Pentagon", "hexagon" to "Hexagon",
        "octagon" to "Octagon", "star" to "Star", "parallelogram" to "Parallelogram", "trapezoid" to "Trapezoid",
        "cross" to "Cross", "arrowblock" to "Arrow block", "dblarrowblock" to "Double arrow block", "chevron" to "Chevron",
        "heart" to "Heart", "cloud" to "Cloud", "callout" to "Speech callout", "cylinder" to "Cylinder", "cube" to "Cube",
        "cone" to "Cone", "line" to "Line", "arrow" to "Arrow", "dblarrow" to "Double arrow", "parabola" to "Parabola",
        "sine" to "Sine wave", "axes" to "Axes",
    ) + Wave26.IDS

    private fun p(x: Float, y: Float) = floatArrayOf(x, y)
    private fun regular(n: Int, r: Float = 0.5f) = List(n) { i -> val a = -Math.PI / 2 + i * 2 * Math.PI / n
        p(0.5f + r * cos(a).toFloat(), 0.5f + r * sin(a).toFloat()) }
    /** Rescale any point list to exactly fill [0,1]x[0,1] — for parametric outlines (heart, cloud) that aren't naturally unit-sized. */
    private fun fitUnit(pts: List<FloatArray>): List<FloatArray> {
        val minX = pts.minOf { it[0] }; val maxX = pts.maxOf { it[0] }; val minY = pts.minOf { it[1] }; val maxY = pts.maxOf { it[1] }
        val w = (maxX - minX).coerceAtLeast(1e-3f); val h = (maxY - minY).coerceAtLeast(1e-3f)
        return pts.map { p((it[0] - minX) / w, (it[1] - minY) / h) }
    }
    private fun roundedRect(r: Float, arcSteps: Int = 6): List<FloatArray> {
        fun corner(ccx: Float, ccy: Float, a0: Double) = List(arcSteps + 1) { i ->
            val a = a0 + i * (Math.PI / 2) / arcSteps; p(ccx + r * cos(a).toFloat(), ccy + r * sin(a).toFloat()) }
        return corner(1f - r, r, -Math.PI / 2) + corner(1f - r, 1f - r, 0.0) + corner(r, 1f - r, Math.PI / 2) + corner(r, r, Math.PI)
    }

    /** A ready-to-add element for menu id [id] (from CATALOGUE), [size]x[size] page units centred on ([cx],[cy]). */
    fun preset(id: String, colour: String, width: Float, cx: Float, cy: Float, size: Float = 200f): Element {
        val spec: Triple<String, List<FloatArray>, String?> = when (id) {
            "rect" -> Triple("rect", emptyList(), null)
            "ellipse" -> Triple("ellipse", emptyList(), null)
            "tri" -> Triple("tri", listOf(p(.5f, 0f), p(1f, 1f), p(0f, 1f)), null)
            "righttri" -> Triple("tri", listOf(p(0f, 0f), p(0f, 1f), p(1f, 1f)), null)
            "rrect" -> Triple("poly", roundedRect(0.16f), null)
            "diamond" -> Triple("poly", listOf(p(.5f, 0f), p(1f, .5f), p(.5f, 1f), p(0f, .5f)), null)
            "pentagon" -> Triple("poly", regular(5), null)
            "hexagon" -> Triple("poly", regular(6), null)
            "octagon" -> Triple("poly", regular(8), null)
            "star" -> Triple("poly", List(10) { i -> val a = -Math.PI / 2 + i * Math.PI / 5; val r = if (i % 2 == 0) .5f else .2f
                p(.5f + r * cos(a).toFloat(), .5f + r * sin(a).toFloat()) }, null)
            "parallelogram" -> Triple("poly", listOf(p(.2f, 0f), p(1f, 0f), p(.8f, 1f), p(0f, 1f)), null)
            "trapezoid" -> Triple("poly", listOf(p(.2f, 0f), p(.8f, 0f), p(1f, 1f), p(0f, 1f)), null)
            "cross" -> Triple("poly", listOf(p(.33f, 0f), p(.67f, 0f), p(.67f, .33f), p(1f, .33f), p(1f, .67f), p(.67f, .67f),
                p(.67f, 1f), p(.33f, 1f), p(.33f, .67f), p(0f, .67f), p(0f, .33f), p(.33f, .33f)), null)
            "arrowblock" -> Triple("poly", listOf(p(0f, .3f), p(.6f, .3f), p(.6f, .1f), p(1f, .5f), p(.6f, .9f), p(.6f, .7f), p(0f, .7f)), null)
            "dblarrowblock" -> Triple("poly", listOf(p(0f, .5f), p(.2f, .1f), p(.2f, .3f), p(.8f, .3f), p(.8f, .1f), p(1f, .5f),
                p(.8f, .9f), p(.8f, .7f), p(.2f, .7f), p(.2f, .9f)), null)
            "chevron" -> Triple("poly", listOf(p(0f, 0f), p(.75f, 0f), p(1f, .5f), p(.75f, 1f), p(0f, 1f), p(.25f, .5f)), null)
            "heart" -> Triple("poly", fitUnit(List(32) { i -> val t = i * 2 * Math.PI / 32; val s = sin(t).toFloat()
                p(16f * s * s * s, -(13 * cos(t) - 5 * cos(2 * t) - 2 * cos(3 * t) - cos(4 * t)).toFloat()) }), null)
            // ponytail: bumpy circle (sin-perturbed radius), not real arcs — good enough for a note icon
            "cloud" -> Triple("poly", fitUnit(List(48) { i -> val t = i * 2 * Math.PI / 48; val r = 1f + 0.22f * sin(6 * t).toFloat()
                p(r * cos(t).toFloat(), r * sin(t).toFloat()) }), null)
            "callout" -> Triple("poly", listOf(p(0f, 0f), p(1f, 0f), p(1f, .72f), p(.55f, .72f), p(.38f, 1f), p(.38f, .72f), p(0f, .72f)), null)
            "cylinder", "cube", "cone", "axes" -> Triple(id, emptyList(), null)
            "line" -> Triple("line", listOf(p(0f, .5f), p(1f, .5f)), null)
            "arrow" -> Triple("arrow", listOf(p(0f, .5f), p(1f, .5f)), "end")
            "dblarrow" -> Triple("arrow", listOf(p(0f, .5f), p(1f, .5f)), "both")
            "parabola" -> Triple("curve", List(7) { i -> val t = -1f + i / 3f; p((t + 1f) / 2f, t * t) }, null)
            "sine" -> Triple("curve", List(9) { i -> val t = i / 8f; p(t, 0.5f - 0.4f * sin(t * 2 * Math.PI).toFloat()) }, null)
            else -> Wave26.preset(id)?.let { (k, pp) -> Triple(k, pp, null) } ?: Triple("rect", emptyList(), null)
        }
        val (kind, pts, heads) = spec
        return Wave20.tag(id, Element(type = "shape", kind = kind, x = cx - size / 2, y = cy - size / 2, w = size, h = size,
            c = colour, size = width, pts = pts, heads = heads))
    }
}
