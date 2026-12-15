package home.sai.ink

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/**
 * Wave 20 (Notewise au.k0 / au.n0 / au.r0 / pt.q.L): adjustable regular polygons, per-corner radii, stars, minimized stickies,
 * plus the snap-while-drawing helper. Shape params live in Element.sp (a small JSON bag); `pts` is always kept filled with the
 * sharp polygon so the server can still draw the outline. `cr` = corner radii as fractions of half the shorter box side.
 */
object Wave20 {
    const val MIN = 40f
    private fun p(x: Float, y: Float) = floatArrayOf(x, y)
    private fun bag(e: Element) = JSONObject(e.sp?.toString() ?: "{}")

    fun regularPts(n: Int) = List(n) { i -> val a = -Math.PI / 2 + i * 2 * Math.PI / n; p(0.5f + 0.5f * cos(a).toFloat(), 0.5f + 0.5f * sin(a).toFloat()) }
    fun starPts(n: Int, ir: Float) = List(2 * n) { i -> val a = -Math.PI / 2 + i * Math.PI / n; val r = if (i % 2 == 0) .5f else .5f * ir
        p(.5f + r * cos(a).toFloat(), .5f + r * sin(a).toFloat()) }

    /** Menu presets that stay editable get their params here. */
    fun tag(id: String, e: Element): Element = when (id) {
        "pentagon" -> e.copy(sp = JSONObject().put("n", 5))
        "hexagon" -> e.copy(sp = JSONObject().put("n", 6))
        "octagon" -> e.copy(sp = JSONObject().put("n", 8))
        "star" -> e.copy(pts = starPts(5, .4f), sp = JSONObject().put("sn", 5).put("ir", .4))
        else -> e
    }

    /** Outline with rounded corners (rect = its 4 corners TL,TR,BR,BL; tri/poly = pts). null = nothing to round. */
    fun outline(e: Element): List<List<FloatArray>>? {
        val cr = e.sp?.optJSONArray("cr")?.takeIf { it.length() > 0 && e.type == "shape" } ?: return null
        val v: List<FloatArray> = when (e.kind) {
            "rect" -> listOf(p(e.x, e.y), p(e.x + e.w, e.y), p(e.x + e.w, e.y + e.h), p(e.x, e.y + e.h))
            "tri", "poly" -> e.pts.map { p(e.x + it[0] * e.w, e.y + it[1] * e.h) }
            else -> return null
        }
        if (v.size < 3) return null
        val m = min(e.w, e.h) / 2
        val out = ArrayList<FloatArray>()
        for (i in v.indices) {
            val a = v[(i - 1 + v.size) % v.size]; val b = v[i]; val c = v[(i + 1) % v.size]
            val r = cr.optDouble(i % cr.length(), 0.0).toFloat() * m
            val d1 = hypot(a[0] - b[0], a[1] - b[1]); val d2 = hypot(c[0] - b[0], c[1] - b[1])
            if (r < 0.5f || d1 < 1e-3f || d2 < 1e-3f) { out += b; continue }
            val u1x = (a[0] - b[0]) / d1; val u1y = (a[1] - b[1]) / d1; val u2x = (c[0] - b[0]) / d2; val u2y = (c[1] - b[1]) / d2
            val th = acos((u1x * u2x + u1y * u2y).toDouble().coerceIn(-1.0, 1.0))
            val tn = tan(th / 2).toFloat()
            if (tn < 1e-3f) { out += b; continue }
            val t = min(r / tn, min(d1, d2) / 2)
            val ax = b[0] + u1x * t; val ay = b[1] + u1y * t; val bx = b[0] + u2x * t; val by = b[1] + u2y * t
            for (k in 0..8) { val s = k / 8f; val q = 1 - s   // quadratic bezier A -> corner -> B
                out += p(q * q * ax + 2 * q * s * b[0] + s * s * bx, q * q * ay + 2 * q * s * b[1] + s * s * by) }
        }
        out += out[0]
        return listOf(out)
    }

    /** Snap a point being drawn to other objects' edges/centres, each axis independently, within [th] page units. */
    fun snapPoint(w: FloatArray, others: List<RectF>, th: Float): FloatArray {
        var bx = th; var by = th; var x = w[0]; var y = w[1]
        fun tx(a: Float) { if (abs(a - w[0]) < bx) { bx = abs(a - w[0]); x = a } }
        fun ty(a: Float) { if (abs(a - w[1]) < by) { by = abs(a - w[1]); y = a } }
        tx(PAGE_W / 2f)
        for (o in others) { tx(o.left); tx(o.centerX()); tx(o.right); ty(o.top); ty(o.centerY()); ty(o.bottom) }
        return p(x, y)
    }

    // ---- minimized sticky notes
    fun minimized(e: Element) = e.type == "sticky" && e.sp?.has("mw") == true
    fun toggleMin(e: Element): Element = if (minimized(e)) e.copy(w = e.sp!!.optDouble("mw").toFloat(), h = e.sp.optDouble("mh").toFloat(), sp = null)
        else e.copy(sp = bag(e).put("mw", e.w.toDouble()).put("mh", e.h.toDouble()), w = MIN, h = MIN)
    fun drawMin(c: Canvas, e: Element, paint: Paint): Boolean {
        if (!minimized(e)) return false
        paint.style = Paint.Style.FILL; paint.color = parseColour(e.bg ?: "#fde68a") or (0xff shl 24)
        c.drawRoundRect(RectF(e.x, e.y, e.x + e.w, e.y + e.h), 8f, 8f, paint)
        return true
    }

    @Composable fun StickyMin(el: Element, update: (Element) -> Unit) {
        if (el.type == "sticky") TextButton({ update(toggleMin(el)) }) { Text(if (minimized(el)) "Expand" else "Minimize") }
    }

    // ---- shape parameter menus (sides / star / corner radii)
    @Composable private fun PSlider(label: String, init: Float, range: ClosedFloatingPointRange<Float>, steps: Int = 0, fmt: (Float) -> String, done: (Float) -> Unit) {
        var v by remember(init) { mutableStateOf(init) }
        Text("$label ${fmt(v)}", style = MaterialTheme.typography.labelMedium)
        Slider(v, { v = it }, valueRange = range, steps = steps, onValueChangeFinished = { done(v) })
    }

    @Composable fun ShapeParams(el: Element, update: (Element) -> Unit) {
        val sp = el.sp
        val n = sp?.optInt("n", 0) ?: 0; val sn = sp?.optInt("sn", 0) ?: 0
        val nv = if (el.kind == "rect") 4 else el.pts.size
        val roundable = el.kind == "rect" || el.kind == "tri" || el.kind == "poly"
        var sidesOpen by remember { mutableStateOf(false) }
        var starOpen by remember { mutableStateOf(false) }
        var cornersOpen by remember { mutableStateOf(false) }
        fun withCr(list: List<Float>) = update(el.copy(sp = bag(el).put("cr", JSONArray().also { a -> list.forEach { a.put(it.toDouble()) } })))
        val cr = sp?.optJSONArray("cr")
        val allCr = cr?.optDouble(0, 0.0)?.toFloat() ?: 0f
        if (n > 0) androidx.compose.foundation.layout.Box {
            TextButton({ sidesOpen = true }) { Text("Sides $n") }
            DropdownMenu(sidesOpen, { sidesOpen = false }) {
                Column(Modifier.padding(horizontal = 12.dp).width(240.dp)) {
                    PSlider("Sides", n.toFloat(), 3f..12f, 8, { it.toInt().toString() }) { update(el.copy(pts = regularPts(it.toInt()), sp = bag(el).put("n", it.toInt()))) }
                }
            }
        }
        if (sn > 0) androidx.compose.foundation.layout.Box {
            TextButton({ starOpen = true }) { Text("Star") }
            DropdownMenu(starOpen, { starOpen = false }) {
                Column(Modifier.padding(horizontal = 12.dp).width(240.dp)) {
                    val ir = sp!!.optDouble("ir", .4).toFloat()
                    PSlider("Points", sn.toFloat(), 3f..12f, 8, { it.toInt().toString() }) { update(el.copy(pts = starPts(it.toInt(), ir), sp = bag(el).put("sn", it.toInt()))) }
                    PSlider("Inner radius", ir, 0.1f..0.9f, 0, { "${(it * 100).toInt()}%" }) { update(el.copy(pts = starPts(sn, it), sp = bag(el).put("ir", it.toDouble()))) }
                    PSlider("Roundness", allCr, 0f..1f, 0, { "${(it * 100).toInt()}%" }) { withCr(listOf(it)) }
                }
            }
        }
        if (roundable && sn == 0) androidx.compose.foundation.layout.Box {
            TextButton({ cornersOpen = true }) { Text(if (cr != null) "Corners *" else "Corners") }
            DropdownMenu(cornersOpen, { cornersOpen = false }) {
                Column(Modifier.padding(horizontal = 12.dp).width(240.dp)) {
                    PSlider("All corners", allCr, 0f..1f, 0, { "${(it * 100).toInt()}%" }) { withCr(listOf(it)) }
                    if (nv <= 8) for (i in 0 until nv) {
                        val cur = cr?.optDouble(i % cr.length(), 0.0)?.toFloat() ?: 0f
                        PSlider("Corner ${i + 1}", cur, 0f..1f, 0, { "${(it * 100).toInt()}%" }) { r ->
                            withCr(List(nv) { j -> if (j == i) r else cr?.optDouble(j % cr.length(), 0.0)?.toFloat() ?: 0f }) }
                    }
                }
            }
        }
    }
}
