package home.sai.ink

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Multi-point connector tool (Notewise ws.a.b): each pen tap adds a corner; tapping the last corner again finishes.
 * The first / last tap attach to an element under them (a grouped one attaches to its whole group), the taps between
 * become the connector's `pts` waypoints (world coordinates, see Connectors.route). Switching tool cancels.
 */
class PolyConn {
    private val pts = ArrayList<FloatArray>()
    private val ends = ArrayList<org.json.JSONObject>()
    val active get() = pts.isNotEmpty()

    fun clear() { pts.clear(); ends.clear() }

    /** [r] = finish radius in page units. Returns the finished connector, if this tap completed one. */
    fun tap(w: FloatArray, target: Element?, elements: List<Element>, r: Float, colour: String, size: Float): Element? {
        val last = pts.lastOrNull()
        if (last != null && hypot(w[0] - last[0], w[1] - last[1]) < r) {
            if (pts.size < 2) return null
            val all = pts.toList(); val cfrom = ends.first(); val cto = ends.last(); clear()
            val mid = all.subList(1, all.size - 1)
            val l = all.minOf { it[0] }; val t = all.minOf { it[1] }
            return Element(type = "connector", x = l - 4f, y = t - 4f, w = max(4f, all.maxOf { it[0] } - l + 8f), h = max(4f, all.maxOf { it[1] } - t + 8f),
                c = colour, size = size, heads = "end", cfrom = cfrom, cto = cto, pts = mid.map { floatArrayOf(it[0], it[1]) })
        }
        pts += floatArrayOf(w[0], w[1]); ends += Connectors.dropEnd(target, w, elements)
        return null
    }

    fun preview(c: Canvas, view: Matrix, p: Paint) {
        if (pts.isEmpty()) return
        val path = Path()
        pts.forEachIndexed { i, q ->
            val s = floatArrayOf(q[0], q[1]).also { view.mapPoints(it) }
            if (i == 0) path.moveTo(s[0], s[1]) else path.lineTo(s[0], s[1])
            c.drawCircle(s[0], s[1], 8f, p)
        }
        c.drawPath(path, p)
    }
}
