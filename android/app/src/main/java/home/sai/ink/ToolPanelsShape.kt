package home.sai.ink

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

/** Wave 33: shape / ruler / zoombox panels (docs/notewise-ui shape.md, ruler.md, zoom.md). Shape defaults apply to the next inserted or drawn shape. */
var Prefs.shapeSel: String get() = p.getString("shapeSel", "rect")!!; set(v) = p.edit().putString("shapeSel", v).apply()
var Prefs.shapeW: Float get() = p.getFloat("shapeW", 0f); set(v) = p.edit().putFloat("shapeW", v).apply()            // 0 = follow the pen size
var Prefs.shapeLt: String get() = p.getString("shapeLt", "solid")!!; set(v) = p.edit().putString("shapeLt", v).apply()
var Prefs.shapeHs: String get() = p.getString("shapeHs", "none")!!; set(v) = p.edit().putString("shapeHs", v).apply()
var Prefs.shapeHe: String get() = p.getString("shapeHe", "arrow")!!; set(v) = p.edit().putString("shapeHe", v).apply()
var Prefs.shapeCol: String? get() = p.getString("shapeCol", null); set(v) = p.edit().putString("shapeCol", v).apply()    // null = pen colour
var Prefs.shapeFill: String? get() = p.getString("shapeFill", null); set(v) = p.edit().putString("shapeFill", v).apply() // null = no fill
var Prefs.shapeSides: Int get() = p.getInt("shapeSides", 6); set(v) = p.edit().putInt("shapeSides", v).apply()
var Prefs.shapeStar: Int get() = p.getInt("shapeStar", 5); set(v) = p.edit().putInt("shapeStar", v).apply()
var Prefs.shapeRad: Int get() = p.getInt("shapeRad", 0); set(v) = p.edit().putInt("shapeRad", v).apply()
var Prefs.shapeAxes: Int get() = p.getInt("shapeAxes", 2); set(v) = p.edit().putInt("shapeAxes", v).apply()
var Prefs.shapeOrigin: Int get() = p.getInt("shapeOrigin", 0); set(v) = p.edit().putInt("shapeOrigin", v).apply()
var Prefs.shape3d: Boolean get() = p.getBoolean("shape3d", false); set(v) = p.edit().putBoolean("shape3d", v).apply()
var Prefs.rulerTri: String get() = p.getString("rulerTri", "45")!!; set(v) = p.edit().putString("rulerTri", v).apply()

private val CLOSED = setOf("rect", "ellipse", "tri", "poly")
private val HEAD_IDS = listOf("none" to R.drawable.nw_line_head_none, "arrow" to R.drawable.nw_line_head_arrow, "tri" to R.drawable.nw_line_head_triangle,
    "circle" to R.drawable.nw_line_head_circle, "rect" to R.drawable.nw_line_head_rectangle)
private val LINE_IDS = listOf("solid" to R.drawable.nw_line_solid, "dot" to R.drawable.nw_line_dotted, "dash" to R.drawable.nw_line_dashed_long, "dashdot" to R.drawable.nw_line_dotted_dashed)
private val SHAPE_PAL = listOf("#f2f2f2", "#111111", "#e53935", "#fb8c00", "#fdd835", "#43a047", "#1e88e5", "#8e24aa")

/** Applies the panel's defaults to a fresh shape element; a value left at its default changes nothing. */
fun Prefs.styleShape(e: Element, heads: Boolean = true): Element {
    if (e.type != "shape") return e
    var r = e
    if (shapeW > 0f) r = r.copy(size = shapeW)
    shapeCol?.let { r = r.copy(c = it) }
    if (r.kind in CLOSED) shapeFill?.let { r = r.copy(bg = it) }
    if (shapeLt != "solid") r = r.copy(lt = shapeLt)
    if (heads && r.kind in setOf("line", "arrow", "curve") && (p.contains("shapeHs") || p.contains("shapeHe"))) {
        // ponytail: shapes only know none | end | both, so a start-only head draws at the end
        r = r.copy(hs = shapeHs, he = shapeHe, heads = if (shapeHs != "none" && shapeHe != "none") "both" else if (shapeHs != "none" || shapeHe != "none") "end" else "none")
    }
    val sp = r.sp
    if (sp != null && sp.has("n")) r = r.copy(pts = Wave20.regularPts(shapeSides), sp = JSONObject(sp.toString()).put("n", shapeSides))
    else if (sp != null && sp.has("sn")) r = r.copy(pts = Wave20.starPts(shapeStar, sp.optDouble("ir", .4).toFloat()), sp = JSONObject(sp.toString()).put("sn", shapeStar))
    if (shapeRad > 0 && r.kind in setOf("rect", "tri", "poly") && r.sp?.has("sn") != true) {
        val n = if (r.kind == "rect") 4 else r.pts.size
        r = r.copy(sp = JSONObject((r.sp ?: JSONObject()).toString()).put("cr", JSONArray().also { a -> repeat(n) { a.put(shapeRad / 100.0) } }))
    }
    return r
}

/** Notewise grid order (fragment_shape_selection) -> Ink preset id; Notewise shapes Ink can't draw are left out. */
private val GRID = listOf(
    listOf("ellipse" to R.drawable.nw_shape_oval, "tri" to R.drawable.nw_shape_triangle, "rect" to R.drawable.nw_shape_rectangle, "diamond" to R.drawable.nw_shape_diamond,
        "parallelogram" to R.drawable.nw_shape_parallelogram, "trapezoid" to R.drawable.nw_shape_trapezoid),
    listOf("line" to R.drawable.nw_shape_line, "arrow" to R.drawable.nw_shape_line_arrow, "arrowblock" to R.drawable.nw_shape_arrow, "dblarrow" to R.drawable.nw_shape_vector,
        "parabola" to R.drawable.nw_shape_parabola, "hexagon" to R.drawable.nw_shape_hexagon),
    listOf("pie" to R.drawable.nw_shape_pie, "arc" to R.drawable.nw_shape_arc, "star" to R.drawable.nw_shape_star, "sphere" to R.drawable.nw_shape_sphere,
        "cone" to R.drawable.nw_shape_cone, "cylinder" to R.drawable.nw_shape_can),
    listOf("cube" to R.drawable.nw_shape_cube, "pyramid" to R.drawable.nw_shape_pyramid, "sine" to R.drawable.nw_shape_sinusoid, "axes" to R.drawable.nw_shape_coordinate_system,
        "heart" to R.drawable.nw_shape_heart, "callout" to R.drawable.nw_shape_rectangle_callout),
    listOf("cloud" to R.drawable.nw_shape_cloud_callout),
)

/** CapsuleFilledButton: a 32 dp pill that opens a popup of icon (or text) choices. */
@Composable
private fun NwCapsule(icon: Int?, text: String = "", items: List<Triple<String, Int?, String>>, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.widthIn(min = 64.dp).height(32.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable { open = true }.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) Ic(icon, 20.dp) else Text(text, style = MaterialTheme.typography.labelLarge)
        }
        DropdownMenu(open, { open = false }) {
            items.forEach { (id, ic, label) -> DropdownMenuItem({ if (ic != null) Ic(ic, 24.dp) else Text(label) }, { open = false; onPick(id) }, Modifier.widthIn(min = 72.dp)) }
        }
    }
}

@Composable
fun ShapeToolPanel(a: ToolPanelArgs) {
    val pr = a.prefs
    var sel by remember { mutableStateOf(pr.shapeSel) }
    var ver by remember { mutableIntStateOf(0) }
    fun upd(f: () -> Unit) { f(); ver++; a.onChanged() }
    fun insert(id: String) {
        sel = id; pr.shapeSel = id; ver++
        val ctr = a.canvas.visibleCenter()
        val el = pr.styleShape(Shapes.preset(id, pr.penColour, pr.penSize * 0.6f, ctr[0], ctr[1]), id != "dblarrow")
        a.canvas.addElement(el); a.canvas.select(el); a.onChanged()
    }
    ver
    val ex = pr.styleShape(Shapes.preset(sel, pr.penColour, pr.penSize * 0.6f, 0f, 0f), sel != "dblarrow")
    val closed = ex.kind in CLOSED
    val isLine = sel in setOf("line", "arrow", "parabola", "sine"); val isPoly = sel in setOf("pentagon", "hexagon", "octagon"); val isStar = sel == "star"
    val roundable = sel in setOf("rect", "rrect", "tri", "righttri", "diamond", "parallelogram", "trapezoid") || isPoly
    val axes = sel == "axes"
    NwPanel("Shape", a.onClose, a.modifier) {
        NwPreview {
            val col = MaterialTheme.colorScheme.onSurface; val fill = ex.bg?.let { Color(parseColour(it)) }
            Canvas(Modifier.size(64.dp)) {
                val box = ex.copy(x = size.width * .04f, y = size.height * .04f, w = size.width * .92f, h = size.height * .92f)
                val path = Path(); Shapes.outline(box).forEach { l -> l.forEachIndexed { i, q -> if (i == 0) path.moveTo(q[0], q[1]) else path.lineTo(q[0], q[1]) } }
                if (fill != null && closed) drawPath(path, fill)
                drawPath(path, ex.c?.let { Color(parseColour(it)) } ?: col, style = Stroke(ex.size.coerceIn(1f, 6f)))
            }
        }
        GRID.forEach { row -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            row.forEach { (id, ic) ->
                IconButton({ insert(id) }, Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)).background(if (sel == id) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)) { Ic(ic, 24.dp) }
            }
        } }
        val more = Shapes.CATALOGUE.filter { (id, _) -> GRID.none { r -> r.any { it.first == id } } }
        more.chunked(4).forEach { row -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            row.forEach { (id, l) -> TextButton({ insert(id) }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text(l, style = MaterialTheme.typography.labelSmall, maxLines = 1) } } } }
        NwSlider("Border width", if (pr.shapeW > 0f) pr.shapeW else pr.penSize * 0.6f, 1f..100f) { v -> upd { pr.shapeW = v } }
        if (axes) NwSlider("Origin", pr.shapeOrigin.toFloat(), 0f..100f) { v -> upd { pr.shapeOrigin = v.toInt() } }
        NwDivider()
        NwRow("Line type") { NwCapsule(LINE_IDS.first { it.first == pr.shapeLt }.second, items = LINE_IDS.map { Triple(it.first, it.second, it.first) }) { v -> upd { pr.shapeLt = v } } }
        if (isLine) NwRow("Start / End", 44.dp) {
            NwCapsule(HEAD_IDS.first { it.first == pr.shapeHs }.second, items = HEAD_IDS.map { Triple(it.first, it.second, it.first) }) { v -> upd { pr.shapeHs = v } }
            IconButton({ upd { val s = pr.shapeHs; pr.shapeHs = pr.shapeHe; pr.shapeHe = s } }, Modifier.size(40.dp)) { Ic(R.drawable.nw_swap, 20.dp) }
            NwCapsule(HEAD_IDS.first { it.first == pr.shapeHe }.second, items = HEAD_IDS.map { Triple(it.first, it.second, it.first) }) { v -> upd { pr.shapeHe = v } }
        }
        if (axes) NwRow("Axis", 44.dp) { NwCapsule(null, "${pr.shapeAxes}", listOf(Triple("2", null, "2"), Triple("3", null, "3"))) { v -> upd { pr.shapeAxes = v.toInt() } } }
        if (isPoly) NwSlider("Corner count", pr.shapeSides.toFloat(), 3f..12f) { v -> upd { pr.shapeSides = v.toInt() } }
        if (isStar) NwSlider("Corner count", pr.shapeStar.toFloat(), 3f..72f) { v -> upd { pr.shapeStar = v.toInt() } }
        if (roundable) NwSlider("Corner radius", pr.shapeRad.toFloat(), 0f..100f) { v -> upd { pr.shapeRad = v.toInt() } }
        if (axes) NwSwitchRow("Show 3D lines", pr.shape3d) { v -> upd { pr.shape3d = v } }
        NwColorRow("Border color", SHAPE_PAL, pr.shapeCol ?: pr.penColour, { c -> upd { pr.shapeCol = c } })
        if (closed) NwColorRow("Fill color", listOf<String?>(null) + SHAPE_PAL, pr.shapeFill, { c -> upd { pr.shapeFill = c } })
    }
}

@Composable
fun RulerToolPanel(a: ToolPanelArgs) {
    val pr = a.prefs; val cv = a.canvas
    var ver by remember { mutableIntStateOf(0) }
    ver
    val kind = cv.ruler?.kind
    val type = when (kind) { "protractor" -> 1; "square45", "square30" -> 2; else -> 0 }
    fun triKind() = if (pr.rulerTri == "45") "square45" else "square30"
    fun show(k: String) { cv.showRuler(k); ver++; a.onChanged() }
    fun sync() { cv.ruler?.let { it.imperial = pr.rulerImperial; it.full = pr.protractor360 }; cv.rulerUpdated(); ver++; a.onChanged() }
    NwPanel("Ruler", a.onClose, a.modifier) {
        NwSegment(listOf(R.drawable.nw_ruler_straight to "Straight edge", R.drawable.nw_ruler_protractor to "Protractor", R.drawable.nw_ruler_triangle to "Triangle"), type) { i ->
            show(listOf("straight", "protractor", triKind())[i]) }
        NwRow("Ruler units", 44.dp) { NwCapsule(null, if (pr.rulerImperial) "Imperial" else "Metric", listOf(Triple("m", null, "Metric"), Triple("i", null, "Imperial"))) { v -> pr.rulerImperial = v == "i"; sync() } }
        if (type == 1) NwRow("Angles", 44.dp) { NwCapsule(null, if (pr.protractor360) "360°" else "180°", listOf(Triple("180", null, "180°"), Triple("360", null, "360°"))) { v -> pr.protractor360 = v == "360"; sync() } }
        if (type == 2) NwRow("Angles", 44.dp) {
            val tri = listOf("45" to "45°, 45°", "30_60" to "30°, 60°", "60_30" to "60°, 30°")
            NwCapsule(null, tri.first { it.first == pr.rulerTri }.second, tri.map { Triple(it.first, null, it.second) }) { v -> pr.rulerTri = v; show(triKind()) }   // ponytail: 60-30 draws the same 30-60 square
        }
        if (type != 0) NwSwitchRow("Fix size", rulerFixSize) { v -> rulerFixSize = v; ver++; a.onChanged() }
        if (kind != null) TextButton({ cv.showRuler(null); a.onClose() }) { Text("Put away") }
    }
}

@Composable
fun ZoomToolPanel(a: ToolPanelArgs) {
    val cv = a.canvas
    var lock by remember { mutableStateOf(cv.zoomLocked) }
    NwPanel("Zoombox", a.onClose, a.modifier) {
        listOf(50, 100, 200, 300, 400).forEach { z -> NwRow("$z%") { TextButton({ cv.setZoom(z / 100f); a.onChanged() }, enabled = !lock) { Text("Set") } } }
        NwDivider()
        NwRow("Zoom to fit content") { IconButton({ cv.zoomToFit(); a.onChanged() }, enabled = !lock) { Ic(R.drawable.nw_fit_to_content, 20.dp) } }
        NwSwitchRow("Lock zoom", lock) { v -> lock = v; cv.zoomLocked = v; a.onChanged() }
        a.actions["zoomboxOff"]?.let { off -> NwDivider(); NwRow("Zoombox") { TextButton({ off(); a.onClose() }) { Text("Close zoombox") } } }
    }
}
