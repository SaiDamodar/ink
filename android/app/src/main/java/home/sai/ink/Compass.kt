package home.sai.ink

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Wave 30: compass overlay — centre pin + radius handle; a pen stroke starting on the circumference follows the circle. Page units, not saved. */
class Compass(var cx: Float, var cy: Float, var r: Float = 220f) {
    var sweep = 0f; private var last = 0f; var tracking = false    // degrees swept by the current/last stroke
    private val hAng = Math.toRadians(-45.0)

    fun handle() = floatArrayOf(cx + r * cos(hAng).toFloat(), cy + r * sin(hAng).toFloat())
    fun near(p: FloatArray, tol: Float) = kotlin.math.abs(hypot(p[0] - cx, p[1] - cy) - r) <= tol
    fun project(p: FloatArray): FloatArray { val d = max1(hypot(p[0] - cx, p[1] - cy)); return floatArrayOf(cx + r * (p[0] - cx) / d, cy + r * (p[1] - cy) / d) }
    private fun max1(v: Float) = if (v < 1e-3f) 1e-3f else v
    private fun ang(p: FloatArray) = Math.toDegrees(atan2((p[1] - cy).toDouble(), (p[0] - cx).toDouble())).toFloat()
    fun startSweep(p: FloatArray) { sweep = 0f; last = ang(p); tracking = true }
    fun track(p: FloatArray) { val a = ang(p); sweep += Frame.norm(a - last); last = a }
    /** 0 = pin, 1 = radius handle, -1 = none (screen coords). */
    fun hit(sx: Float, sy: Float, view: Matrix, density: Float): Int {
        val pts = floatArrayOf(cx, cy).also { view.mapPoints(it) }; val h = handle().also { view.mapPoints(it) }
        return if (hypot(h[0] - sx, h[1] - sy) < 24f * density) 1 else if (hypot(pts[0] - sx, pts[1] - sy) < 24f * density) 0 else -1
    }

    fun draw(c: Canvas, view: Matrix, dark: Boolean, density: Float, imperial: Boolean) {
        val col = if (dark) 0xAAFFFFFF.toInt() else 0x99000000.toInt()
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f * density; color = col; pathEffect = android.graphics.DashPathEffect(floatArrayOf(8f, 6f), 0f) }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col; textSize = 11f * density; textAlign = Paint.Align.CENTER }
        val hf = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = if (dark) 0xFF444444.toInt() else 0xFFEEEEEE.toInt() }
        val o = floatArrayOf(cx, cy).also { view.mapPoints(it) }; val h = handle().also { view.mapPoints(it) }; val sr = hypot(h[0] - o[0], h[1] - o[1])
        c.drawCircle(o[0], o[1], sr, line); c.drawLine(o[0], o[1], h[0], h[1], line)
        line.pathEffect = null; hf.let { c.drawCircle(o[0], o[1], 7f * density, it); c.drawCircle(o[0], o[1], 7f * density, line); c.drawCircle(h[0], h[1], 14f * density, it); c.drawCircle(h[0], h[1], 14f * density, line) }
        val lbl = if (imperial) "%.2f in".format(r / Ruler.CM / 2.54f) else "%.1f cm".format(r / Ruler.CM)
        c.drawText("↔ $lbl", (o[0] + h[0]) / 2, (o[1] + h[1]) / 2 - 6f * density, text)
        if (tracking) c.drawText("${Math.round(kotlin.math.abs(sweep).coerceAtMost(360f))}°", o[0], o[1] + 26f * density, text)
    }
}
