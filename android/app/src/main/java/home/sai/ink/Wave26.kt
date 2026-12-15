package home.sai.ink

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import kotlin.math.cos
import kotlin.math.sin

/** Wave 26: opacity row with % + gradient preview, extra preset shapes (pie/arc/sphere/pyramid), sticky drop shadow + roundness.
 *  Sticky shadow/roundness live in Element.sp as "sh" (1) and "rr" (corner radius, default 10). */
object Wave26 {
    private fun p(x: Float, y: Float) = floatArrayOf(x, y)
    val IDS = listOf("pie" to "Pie", "arc" to "Arc", "sphere" to "Sphere", "pyramid" to "Pyramid")

    private fun arcPts(a0: Double, a1: Double, n: Int, centre: Boolean): List<FloatArray> {
        val l = List(n + 1) { i -> val a = a0 + (a1 - a0) * i / n; p(0.5f + 0.5f * cos(a).toFloat(), 0.5f + 0.5f * sin(a).toFloat()) }
        return if (centre) listOf(p(.5f, .5f)) + l else l
    }
    private val PYR = listOf(p(.5f, 0f), p(0f, .8f), p(.6f, 1f), p(1f, .75f))

    /** Kind + points fractions for the new ids (pts stay filled so the laptop server can draw an outline); null = not ours. */
    fun preset(id: String): Pair<String, List<FloatArray>>? = when (id) {
        "pie" -> "poly" to arcPts(0.0, 1.5 * Math.PI, 28, true)   // 270 degree wedge
        "arc" -> "curve" to arcPts(Math.PI, 2 * Math.PI, 12, false)   // upper half circle
        "sphere" -> "sphere" to arcPts(0.0, 2 * Math.PI, 36, false)
        "pyramid" -> "pyramid" to PYR
        else -> null
    }

    fun outline(e: Element, steps: Int = 72): List<List<FloatArray>> {
        fun at(x: Float, y: Float) = floatArrayOf(e.x + x * e.w, e.y + y * e.h)
        return when (e.kind) {
            "sphere" -> listOf(List(steps + 1) { i -> val t = i * 2 * Math.PI / steps; at(0.5f + 0.5f * cos(t).toFloat(), 0.5f + 0.5f * sin(t).toFloat()) },
                List(steps / 2 + 1) { i -> val t = i * Math.PI / (steps / 2); at(0.5f + 0.5f * cos(t).toFloat(), 0.5f + 0.13f * sin(t).toFloat()) })
            else -> { val q = PYR.map { at(it[0], it[1]) }
                listOf(listOf(q[0], q[1], q[2], q[0]), listOf(q[0], q[3], q[2]), listOf(q[1], q[2], q[3])) }
        }
    }

    /** Slider with a % readout and a transparent-to-colour gradient bar marking the current level. */
    @Composable
    fun OpacityRow(label: String, colour: String, pct: Int, onChange: (Int) -> Unit) {
        var v by remember { mutableFloatStateOf(pct.toFloat()) }
        val col = Color(parseColour(colour) or (0xff shl 24)); val mark = MaterialTheme.colorScheme.onSurface
        Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text("${v.toInt()}%", style = MaterialTheme.typography.labelLarge)
        }
        androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
            drawRect(Brush.horizontalGradient(listOf(col.copy(alpha = 0.05f), col)))
            val x = size.width * (v - 5f) / 95f
            drawLine(mark, Offset(x, 0f), Offset(x, size.height), 3f)
        }
        Slider(v, { v = it; onChange(it.toInt()) }, valueRange = 5f..100f, steps = 94)
    }

    fun radius(e: Element) = e.sp?.optDouble("rr", 10.0)?.toFloat() ?: 10f
    fun shadow(e: Element) = e.sp?.optInt("sh", 0) == 1
    fun drawShadow(c: Canvas, e: Element, p: Paint) {
        if (!shadow(e)) return
        p.style = Paint.Style.FILL; p.color = 0x44000000
        c.drawRoundRect(RectF(e.x + 6f, e.y + 8f, e.x + e.w + 6f, e.y + e.h + 8f), radius(e), radius(e), p)
    }

    @Composable
    fun StickyExtras(el: Element, upd: (Element) -> Unit) {
        fun bag() = JSONObject(el.sp?.toString() ?: "{}")
        AssistChip({ upd(el.copy(sp = bag().put("sh", if (shadow(el)) 0 else 1))) }, label = { Text(if (shadow(el)) "Shadow *" else "Shadow") }, modifier = Modifier.padding(horizontal = 4.dp))
        val rs = listOf(0f, 10f, 24f, 48f)
        AssistChip({ upd(el.copy(sp = bag().put("rr", rs[(rs.indexOfFirst { it >= radius(el) - 0.5f } + 1) % rs.size].toDouble()))) }, label = { Text("Round ${radius(el).toInt()}") }, modifier = Modifier.padding(horizontal = 4.dp))
    }
}
