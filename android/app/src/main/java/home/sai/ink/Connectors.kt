package home.sai.ink

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Connector endpoint resolution (Notewise F4/F12): each end is `cfrom`/`cto` on an Element —
 * {"id","fx","fy"} a fraction of the target's unrotated box mapped through its rotation, {"id","center":true},
 * or {"x","y"} a free point. Resolved fresh from the doc's elements on every draw, so a connector follows its
 * targets for free; if a target id is gone the connector is dropped (not drawn) rather than pinned to a stale point.
 */
object Connectors {
    val TARGET_TYPES = setOf("shape", "image", "text", "sticky")
    val ANCHORS = listOf(0.5f to 0f, 1f to 0.5f, 0.5f to 1f, 0f to 0.5f)   // top, right, bottom, left edge midpoints

    /** World point of a box fraction (0..1), rotated with the element — same convention as Element.corners(). */
    fun anchorPoint(e: Element, fx: Float, fy: Float): FloatArray {
        val a = Math.toRadians(e.rot.toDouble()); val c = cos(a).toFloat(); val s = sin(a).toFloat()
        val lx = e.x + fx * e.w - e.cx; val ly = e.y + fy * e.h - e.cy
        return floatArrayOf(e.cx + lx * c - ly * s, e.cy + lx * s + ly * c)
    }

    /** Inverse of anchorPoint: a world point's box fraction, for dropping a connector end onto a target. */
    fun worldToFraction(e: Element, p: FloatArray): Pair<Float, Float> {
        val a = Math.toRadians(-e.rot.toDouble()); val dx = p[0] - e.cx; val dy = p[1] - e.cy
        val lx = (dx * cos(a) - dy * sin(a)).toFloat(); val ly = (dx * sin(a) + dy * cos(a)).toFloat()
        return (if (e.w > 0f) (lx + e.w / 2) / e.w else 0.5f) to (if (e.h > 0f) (ly + e.h / 2) / e.h else 0.5f)
    }

    /** Group targets (Notewise kr.b): an end whose id is "g:<group id>" attaches to the bounding box of that group's
     *  elements. Built fresh with the id map, so it follows members like any element target and vanishes with them. */
    const val GROUP_PREFIX = "g:"
    private fun byIdWithGroups(elements: List<Element>): Map<String, Element> {
        val m = HashMap<String, Element>(); elements.forEach { m[it.id] = it }
        elements.filter { it.g != null && it.type != "connector" }.groupBy { it.g!! }.forEach { (g, members) ->
            val cs = members.flatMap { it.corners() }
            val l = cs.minOf { it[0] }; val t = cs.minOf { it[1] }
            m[GROUP_PREFIX + g] = Element(id = GROUP_PREFIX + g, type = "group", x = l, y = t, w = cs.maxOf { it[0] } - l, h = cs.maxOf { it[1] } - t)
        }
        return m
    }

    /** End JSON for a connector dropped at [w] over [target] (null = free point). A grouped target attaches to its whole group. */
    fun dropEnd(target: Element?, w: FloatArray, elements: List<Element>): org.json.JSONObject {
        if (target == null) return org.json.JSONObject().put("x", w[0].toDouble()).put("y", w[1].toDouble())
        val t = target.g?.let { g -> byIdWithGroups(elements)[GROUP_PREFIX + g] } ?: target
        val (fx, fy) = worldToFraction(t, w)
        return if (hypot(fx - 0.5f, fy - 0.5f) < 0.01f) org.json.JSONObject().put("id", t.id).put("center", true)
        else org.json.JSONObject().put("id", t.id).put("fx", fx.coerceIn(0f, 1f).toDouble()).put("fy", fy.coerceIn(0f, 1f).toDouble())
    }

    private fun resolveEnd(a: org.json.JSONObject?, byId: Map<String, Element>): FloatArray? {
        a ?: return null
        if (a.has("x")) return floatArrayOf(a.getDouble("x").toFloat(), a.getDouble("y").toFloat())
        val e = byId[if (a.has("id")) a.getString("id") else return null] ?: return null
        return if (a.optBoolean("center", false)) floatArrayOf(e.cx, e.cy)
        else anchorPoint(e, a.optDouble("fx", 0.5).toFloat(), a.optDouble("fy", 0.5).toFloat())
    }

    private fun targetOf(a: org.json.JSONObject?, byId: Map<String, Element>) = a?.let { if (it.has("id")) byId[it.getString("id")] else null }

    /** Outline used to clip a connector end: tri/poly shapes get their real outline, everything else its rotated box. */
    private fun outline(e: Element): List<FloatArray> = if (e.type == "shape" && e.kind in setOf("tri", "poly")) Shapes.worldOutline(e) else e.corners()

    /** Point where the ray from [far] to [near] first crosses [poly] — the entry point into the target's outline. */
    private fun clipToOutline(near: FloatArray, far: FloatArray, poly: List<FloatArray>): FloatArray {
        var bestT = -1f; var best: FloatArray? = null
        for (i in poly.indices) {
            val a = poly[i]; val b = poly[(i + 1) % poly.size]
            val d1x = near[0] - far[0]; val d1y = near[1] - far[1]; val d2x = b[0] - a[0]; val d2y = b[1] - a[1]
            val denom = d1x * d2y - d1y * d2x
            if (abs(denom) < 1e-6f) continue
            val t = ((a[0] - far[0]) * d2y - (a[1] - far[1]) * d2x) / denom
            val u = ((a[0] - far[0]) * d1y - (a[1] - far[1]) * d1x) / denom
            if (t in 0f..1f && u in 0f..1f && t > bestT) { bestT = t; best = floatArrayOf(far[0] + t * d1x, far[1] + t * d1y) }
        }
        return best ?: near
    }

    /** Both ends' final (clipped) world points, or null if either end can't resolve (dropped — see class doc). */
    fun resolve(e: Element, elements: List<Element>): Pair<FloatArray, FloatArray>? {
        val byId = byIdWithGroups(elements)
        val rawA = resolveEnd(e.cfrom, byId) ?: return null
        val rawB = resolveEnd(e.cto, byId) ?: return null
        val elA = targetOf(e.cfrom, byId); val elB = targetOf(e.cto, byId)
        // a multi-point connector (waypoints in `pts`) leaves / enters its targets along the first / last leg
        val nextA = e.pts.firstOrNull() ?: rawB; val nextB = e.pts.lastOrNull() ?: rawA
        val a = elA?.let { clipToOutline(rawA, nextA, outline(it)) } ?: rawA
        val b = elB?.let { clipToOutline(rawB, nextB, outline(it)) } ?: rawB
        return a to b
    }

    /** Routed path: [pts] is a polyline (for curved, a sampled flattening used only for hit-testing); [c1]/[c2] are the
     *  Bézier controls when curved. [headA]/[headB] are the points the path leaves a / arrives at b from, so arrowheads
     *  follow the true end-segment direction. */
    class Route(val pts: List<FloatArray>, val c1: FloatArray?, val c2: FloatArray?) {
        val a get() = pts.first(); val b get() = pts.last()
        val headA get() = c1 ?: pts[1]
        val headB get() = c2 ?: pts[pts.size - 2]
    }

    /** World unit normal of the box side an attached end sits on (nearest edge of the target's box), or null for free/centre ends. */
    private fun sideNormal(end: org.json.JSONObject?, byId: Map<String, Element>): FloatArray? {
        end ?: return null
        if (end.optBoolean("center", false) || !end.has("id")) return null
        val t = byId[end.getString("id")] ?: return null
        val fx = end.optDouble("fx", 0.5).toFloat(); val fy = end.optDouble("fy", 0.5).toFloat()
        val d = floatArrayOf(fx, 1f - fx, fy, 1f - fy)   // distance to left, right, top, bottom edge
        val (lx, ly) = when (d.indices.minByOrNull { d[it] }) { 0 -> -1f to 0f; 1 -> 1f to 0f; 2 -> 0f to -1f; else -> 0f to 1f }
        val r = Math.toRadians(t.rot.toDouble()); val c = cos(r).toFloat(); val s = sin(r).toFloat()
        return floatArrayOf(lx * c - ly * s, lx * s + ly * c)
    }

    private fun axisSnap(n: FloatArray) = if (abs(n[0]) >= abs(n[1])) floatArrayOf(if (n[0] >= 0) 1f else -1f, 0f) else floatArrayOf(0f, if (n[1] >= 0) 1f else -1f)

    private fun elbowPts(a: FloatArray, b: FloatArray, na: FloatArray?, nb: FloatArray?): List<FloatArray> {
        // free/centre ends leave along the dominant axis toward the other end
        val da = axisSnap(na ?: floatArrayOf(b[0] - a[0], b[1] - a[1]))
        val db = axisSnap(nb ?: floatArrayOf(a[0] - b[0], a[1] - b[1]))
        val m = 20f
        val pa = floatArrayOf(a[0] + da[0] * m, a[1] + da[1] * m); val pb = floatArrayOf(b[0] + db[0] * m, b[1] + db[1] * m)
        val aH = da[0] != 0f; val bH = db[0] != 0f
        val mid: List<FloatArray> = if (aH != bH) {
            listOf(if (aH) floatArrayOf(pb[0], pa[1]) else floatArrayOf(pa[0], pb[1]))   // one bend
        } else if (aH) {
            val facing = da[0] == -db[0] && (pb[0] - pa[0]) * da[0] >= 0f
            val mx = if (facing) (pa[0] + pb[0]) / 2 else if (da[0] > 0) max(pa[0], pb[0]) else min(pa[0], pb[0])
            listOf(floatArrayOf(mx, pa[1]), floatArrayOf(mx, pb[1]))                       // two bends
        } else {
            val facing = da[1] == -db[1] && (pb[1] - pa[1]) * da[1] >= 0f
            val my = if (facing) (pa[1] + pb[1]) / 2 else if (da[1] > 0) max(pa[1], pb[1]) else min(pa[1], pb[1])
            listOf(floatArrayOf(pa[0], my), floatArrayOf(pb[0], my))
        }
        return listOf(a, pa) + mid + listOf(pb, b)
    }

    /** Catmull-Rom through [cp], sampled — curved connector with user control points. */
    private fun smooth(cp: List<FloatArray>): List<FloatArray> {
        val out = ArrayList<FloatArray>()
        for (i in 0 until cp.size - 1) {
            val p0 = cp[max(i - 1, 0)]; val p1 = cp[i]; val p2 = cp[i + 1]; val p3 = cp[min(i + 2, cp.size - 1)]
            for (k in 0 until 8) {
                val t = k / 8f; val t2 = t * t; val t3 = t2 * t
                out += FloatArray(2) { d -> 0.5f * (2 * p1[d] + (p2[d] - p0[d]) * t + (2 * p0[d] - 5 * p1[d] + 4 * p2[d] - p3[d]) * t2 + (-p0[d] + 3 * p1[d] - 3 * p2[d] + p3[d]) * t3) }
            }
        }
        return out + cp.last()
    }

    /** Draggable control polygon of a connector: ends plus user bend points (resolved), for handles. */
    fun controlPoints(e: Element, elements: List<Element>): List<FloatArray>? = resolve(e, elements)?.let { (a, b) -> listOf(a) + e.pts + listOf(b) }

    /** [e] with its box re-fitted around its resolved ends and bend points. */
    fun rebox(e: Element, elements: List<Element>): Element {
        val cp = controlPoints(e, elements) ?: return e
        val l = cp.minOf { it[0] }; val t = cp.minOf { it[1] }
        return e.copy(x = l - 4f, y = t - 4f, w = max(4f, cp.maxOf { it[0] } - l + 8f), h = max(4f, cp.maxOf { it[1] } - t + 8f))
    }

    /** SVG markup (stroke path + end heads) of the routed connector, or "" if an end is gone. Heads mirror Wave17.addHead. */
    fun svg(e: Element, elements: List<Element>, stroke: String): String {
        val r = route(e, elements) ?: return ""
        fun f(v: Float) = if (v == v.toInt().toFloat()) v.toInt().toString() else "%.1f".format(java.util.Locale.US, v)
        fun pl(p: List<FloatArray>, close: Boolean = false) = p.mapIndexed { i, q -> (if (i == 0) "M" else "L") + f(q[0]) + " " + f(q[1]) }.joinToString("") + if (close) "Z" else ""
        val dash = when (e.lt) { "dash" -> " stroke-dasharray=\"16 10\""; "dot" -> " stroke-dasharray=\"2 8\""; "dashdot" -> " stroke-dasharray=\"16 8 2 8\""; else -> "" }
        val line = "stroke=\"$stroke\" stroke-width=\"${f(e.size)}\" stroke-linecap=\"round\" stroke-linejoin=\"round\""
        val sb = StringBuilder("<path d=\"${pl(r.pts)}\" fill=\"none\" $line$dash/>")
        for ((atEnd, from, tip) in listOf(Triple(true, r.headB, r.b), Triple(false, r.headA, r.a))) {
            val st = Wave17.headStyle(e, atEnd); if (st == "none") continue
            if (st == "arrow") { sb.append("<path d=\"${pl(Shapes.head(from, tip, e.size))}\" fill=\"none\" $line/>"); continue }
            val len = max(14f, e.size * 4f).coerceAtMost(hypot(tip[0] - from[0], tip[1] - from[1]) * 0.45f)
            val ang = Math.atan2((from[1] - tip[1]).toDouble(), (from[0] - tip[0]).toDouble()); val ux = cos(ang).toFloat(); val uy = sin(ang).toFloat()
            fun at(al: Float, sd: Float) = floatArrayOf(tip[0] + ux * al - uy * sd, tip[1] + uy * al + ux * sd)
            when (st) {
                "bar" -> sb.append("<path d=\"${pl(listOf(at(0f, len / 2), at(0f, -len / 2)))}\" fill=\"none\" $line/>")
                "circle" -> at(len / 2, 0f).let { c -> sb.append("<circle cx=\"${f(c[0])}\" cy=\"${f(c[1])}\" r=\"${f(len / 2)}\" fill=\"$stroke\" $line/>") }
                else -> sb.append("<path d=\"${pl(when (st) {
                    "tri" -> listOf(tip, at(len * 1.3f, len * 0.6f), at(len * 1.3f, -len * 0.6f))
                    "rect" -> listOf(at(0f, len / 2), at(len, len / 2), at(len, -len / 2), at(0f, -len / 2))
                    else -> listOf(tip, at(len / 2, len / 2), at(len, 0f), at(len / 2, -len / 2)) }, true)}\" fill=\"$stroke\" $line/>")
            }
        }
        return sb.toString()
    }

    /** The connector's drawn path from its route field, recomputed from the current element boxes; null if an end is gone. */
    fun route(e: Element, elements: List<Element>): Route? {
        val (a, b) = resolve(e, elements) ?: return null
        if (e.pts.isNotEmpty()) return Route(if (e.route == "curved") smooth(listOf(a) + e.pts + listOf(b)) else listOf(a) + e.pts + listOf(b), null, null)   // control points override auto-routing
        if (e.route != "elbow" && e.route != "curved") return Route(listOf(a, b), null, null)
        val byId = byIdWithGroups(elements)
        val na = sideNormal(e.cfrom, byId); val nb = sideNormal(e.cto, byId)
        if (e.route == "elbow") return Route(elbowPts(a, b, na, nb), null, null)
        val d = hypot(b[0] - a[0], b[1] - a[1])
        if (d < 1e-3f) return Route(listOf(a, b), null, null)
        val k = d * 0.4f
        val ua = na ?: floatArrayOf((b[0] - a[0]) / d, (b[1] - a[1]) / d); val ub = nb ?: floatArrayOf((a[0] - b[0]) / d, (a[1] - b[1]) / d)
        val c1 = floatArrayOf(a[0] + ua[0] * k, a[1] + ua[1] * k); val c2 = floatArrayOf(b[0] + ub[0] * k, b[1] + ub[1] * k)
        val pts = (0..24).map { i ->
            val t = i / 24f; val u = 1 - t
            val w0 = u * u * u; val w1 = 3 * u * u * t; val w2 = 3 * u * t * t; val w3 = t * t * t
            floatArrayOf(w0 * a[0] + w1 * c1[0] + w2 * c2[0] + w3 * b[0], w0 * a[1] + w1 * c1[1] + w2 * c2[1] + w3 * b[1])
        }
        return Route(pts, c1, c2)
    }

    /** Distance from a point to the routed connector path (selection and eraser). */
    fun distanceTo(e: Element, elements: List<Element>, px: Float, py: Float): Float {
        val pts = route(e, elements)?.pts ?: return Float.MAX_VALUE
        var best = Float.MAX_VALUE
        for (i in 0 until pts.size - 1) {
            val a = pts[i]; val b = pts[i + 1]
            val dx = b[0] - a[0]; val dy = b[1] - a[1]; val len2 = dx * dx + dy * dy
            val t = if (len2 < 1e-6f) 0f else (((px - a[0]) * dx + (py - a[1]) * dy) / len2).coerceIn(0f, 1f)
            best = min(best, hypot(px - (a[0] + t * dx), py - (a[1] + t * dy)))
        }
        return best
    }
}
