package home.sai.ink

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.WeakHashMap
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** Dashed / dotted pen strokes: StrokeData.ls = "dash" | "dot" (null = solid). The ink renderer can't leave gaps, so these draw as a dashed Path. */
object StrokeStyle {
    private val cache = WeakHashMap<Item, Pair<Path, Paint>>()
    fun draw(c: Canvas, it: Item, dark: Boolean = false) {
        val (path, paint) = cache.getOrPut(it) {
            val d = it.data; val w = d.w
            val p = Path().apply { d.pts.forEachIndexed { i, q -> if (i == 0) moveTo(q[0], q[1]) else lineTo(q[0], q[1]) } }
            val dot = d.ls == "dot"
            p to Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = w; color = parseColour(d.c) or (0xff shl 24)
                strokeCap = if (dot) Paint.Cap.ROUND else Paint.Cap.BUTT; strokeJoin = Paint.Join.ROUND
                pathEffect = if (dot) DashPathEffect(floatArrayOf(0.01f, w * 2.2f), 0f) else DashPathEffect(floatArrayOf(w * 4f, w * 2.5f), 0f)
            }
        }
        paint.color = adaptOn(parseColour(it.data.c) or (0xff shl 24), dark)
        c.drawPath(path, paint)
    }
}

/** Angle snapping: a nearly straight freehand stroke within [TOL] degrees of a multiple of `step` becomes a straight line at that angle. */
object AngleSnap {
    private const val TOL = 8.0
    fun line(pts: List<FloatArray>, step: Int): List<FloatArray>? {
        if (step <= 0 || pts.size < 3) return null
        val a = pts.first(); val b = pts.last(); val len = hypot(b[0] - a[0], b[1] - a[1])
        if (len < 60f) return null
        val dev = pts.maxOf { kotlin.math.abs((b[0] - a[0]) * (a[1] - it[1]) - (a[0] - it[0]) * (b[1] - a[1])) / len }
        if (dev > 0.05f * len) return null
        val deg = Math.toDegrees(atan2((b[1] - a[1]).toDouble(), (b[0] - a[0]).toDouble()))
        val snapped = (deg / step).roundToInt() * step.toDouble()
        if (kotlin.math.abs(snapped - deg) > TOL) return null
        val r = Math.toRadians(snapped); val n = (len / 6f).toInt().coerceAtLeast(2); val pr = pts.map { it[2] }.average().toFloat()
        return List(n + 1) { i -> val d = len * i / n; floatArrayOf(a[0] + (d * cos(r)).toFloat(), a[1] + (d * sin(r)).toFloat(), pr) }
    }
}

/** Extra pen-panel rows: line style, angle snap, hover cursor. */
@Composable
fun PenWave18Rows(prefs: Prefs, onChange: () -> Unit) {
    ChoiceRow("Line style", listOf("solid" to "Solid", "dash" to "Dashed", "dot" to "Dotted"), prefs.penStyle) { prefs.penStyle = it; onChange() }
    ChoiceRow("Angle snap", listOf("0" to "Off", "15" to "Every 15°", "45" to "Every 45°", "90" to "Every 90°"), prefs.angleSnap.toString()) { prefs.angleSnap = it.toInt(); onChange() }
    SwitchRow("Hover cursor", "Show the brush tip while the stylus hovers", prefs.hoverCursor) { prefs.hoverCursor = it; onChange() }
}

var rulerAngleOpen by mutableStateOf(false)

/** Ruler menu extras: units, 360° protractor, exact angle. Call inside the ruler DropdownMenu. */
@Composable
fun RulerWave18Items(canvas: NoteCanvas, prefs: Prefs, close: () -> Unit) {
    val r = canvas.ruler ?: return
    DropdownMenuItem({ Text(if (prefs.rulerImperial) "Units: inches (tap for cm)" else "Units: cm (tap for inches)") },
        { prefs.rulerImperial = !prefs.rulerImperial; r.imperial = prefs.rulerImperial; canvas.rulerUpdated(); close() })
    if (r.kind == "protractor") DropdownMenuItem({ Text(if (prefs.protractor360) "Protractor: full 360° (tap for 180°)" else "Protractor: 180° (tap for 360°)") },
        { prefs.protractor360 = !prefs.protractor360; r.full = prefs.protractor360; canvas.rulerUpdated(); close() })
    if (r.kind != "straight") DropdownMenuItem({ Text(if (rulerFixSize) "Fix size: on" else "Fix size: off") }, { rulerFixSize = !rulerFixSize; canvas.rulerUpdated(); close() })
    DropdownMenuItem({ Text("Set exact angle…") }, { rulerAngleOpen = true; close() })
}

@Composable
fun RulerAngleDialog(canvas: NoteCanvas) {
    val r = canvas.ruler
    if (!rulerAngleOpen || r == null) return
    var ang by remember { mutableFloatStateOf((((r.ang % 360f) + 360f) % 360f)) }
    var txt by remember { mutableStateOf(Math.round(ang).toString()) }
    fun set(v: Float) { ang = v.coerceIn(0f, 360f); r.ang = ang; canvas.rulerUpdated() }
    AlertDialog(onDismissRequest = { rulerAngleOpen = false }, confirmButton = { TextButton({ rulerAngleOpen = false }) { Text("Done") } },
        title = { Text("Ruler angle") },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(txt, { txt = it; it.toFloatOrNull()?.let { v -> set(v) } }, singleLine = true, modifier = Modifier.width(110.dp), suffix = { Text("°") })
                }
                Slider(ang, { set(it); txt = Math.round(it).toString() }, valueRange = 0f..360f)
            }
        })
}
