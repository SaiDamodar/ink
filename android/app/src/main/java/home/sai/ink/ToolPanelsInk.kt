package home.sai.ink

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

// Wave 33: Notewise-style details panels for pen, highlighter, eraser, lasso, laser (docs/notewise-ui: fragment_<tool>_details).

/** Highlighter straight-line mode: never | always | hold (hold = pen still for 450 ms before lifting). Hooked in NoteCanvas's stroke-finished listener. */
var Prefs.hlStraight: String get() = p.getString("hlStraight", "never")!!; set(v) = p.edit().putString("hlStraight", v).apply()
/** Eraser may also remove locked objects (NoteCanvas.eraseAt). */
var Prefs.eraseLocked: Boolean get() = p.getBoolean("eraseLocked", false); set(v) = p.edit().putBoolean("eraseLocked", v).apply()
/** Lasso may also pick up locked objects (NoteCanvas.finishLasso). */
var Prefs.lassoLocked: Boolean get() = p.getBoolean("lassoLocked", false); set(v) = p.edit().putBoolean("lassoLocked", v).apply()
/** Lasso "Take screenshot": every finished selection also shares a PNG of its bounds (NoteCanvas.finishLasso). */
var Prefs.lassoShot: Boolean get() = p.getBoolean("lassoShot", false); set(v) = p.edit().putBoolean("lassoShot", v).apply()
/** Laser pointer: dot | line | delay; size 1-5; fade/length/delay in ms (100-500); colour. Read by NoteCanvas's overlay. */
var Prefs.laserKind: String get() = p.getString("laserKind", "line")!!; set(v) = p.edit().putString("laserKind", v).apply()
var Prefs.laserSize: Int get() = p.getInt("laserSize", 3); set(v) = p.edit().putInt("laserSize", v.coerceIn(1, 5)).apply()
var Prefs.laserFade: Int get() = p.getInt("laserFade", 200); set(v) = p.edit().putInt("laserFade", v.coerceIn(100, 500)).apply()
var Prefs.laserColour: String get() = p.getString("laserColour", "#ff3b30")!!; set(v) = p.edit().putString("laserColour", v).apply()

private val PEN_COLOURS = listOf("#f2f2f2", "#000000", "#e5332a", "#5ecaf9", "#5ece3c", "#f6ca45", "#ed8443", "#891af5", "#0209c9")
private val HL_COLOURS = listOf("#f6ca45", "#ed8443", "#e5332a", "#5ece3c", "#5ecaf9", "#f2f2f2", "#891af5")

/** Colour block for pen / highlighter: defaults + custom list; wheel / "+" open the picker, long-press a swatch edits it, the reorder icon opens Color manage. */
@Composable
private fun InkColourRow(a: ToolPanelArgs, hl: Boolean, ch: () -> Unit) {
    val prefs = a.prefs; val cur = if (hl) prefs.hlColour else prefs.penColour
    var pick by remember { mutableStateOf<String?>(null) }   // hex being edited; null = closed
    var manage by remember { mutableStateOf(false) }
    fun set(c: String) { if (hl) prefs.hlColour = c else prefs.penColour = c; ch() }
    NwColorRow("Color", ((if (hl) HL_COLOURS else PEN_COLOURS) + prefs.palette).distinct(), cur, { it?.let(::set) }, onWheel = { pick = cur },
        onAdd = { pick = cur }, onLong = { pick = it }, onManage = { manage = true })
    pick?.let { from -> ColourPicker(from, { pick = null }, a.canvas, if (hl) prefs.hlOpacity else null, if (hl) ({ prefs.hlOpacity = it }) else null, prefs.recentColours) { c ->
        val pal = prefs.palette; val i = pal.indexOfFirst { it.equals(from, true) }
        if (i >= 0 && pal.none { it.equals(c, true) }) prefs.palette = pal.toMutableList().also { it[i] = c } else prefs.addColour(c)
        prefs.noteRecent(c); if (from.equals(cur, true)) set(c) else ch(); pick = null } }
    if (manage) ColorManageDialog(prefs, a.canvas, ch) { manage = false }
}

@Composable
fun PenToolPanel(a: ToolPanelArgs) {
    val prefs = a.prefs; var t by remember { mutableIntStateOf(0) }; val ch = { t++; a.onChanged() }
    NwPanel("Pen", a.onClose, a.modifier) {
        @Suppress("UNUSED_EXPRESSION") t
        NwPreview { StrokePreview("pen", prefs, t) }
        val kinds = listOf("natural", "ball", "cal")
        NwSegment(listOf(R.drawable.nw_pen_natural to "Natural", R.drawable.nw_pen_ball to "Ball", R.drawable.nw_pen_calligraphy to "Calligraphy"),
            kinds.indexOf(prefs.penKind)) { prefs.penKind = kinds[it]; ch() }
        Spacer(Modifier.height(6.dp))
        NwSegment(listOf(null to "Pencil", null to "Oil"), listOf("pencil", "oil").indexOf(prefs.penKind)) { prefs.penKind = listOf("pencil", "oil")[it]; ch() }
        NwSlider("Thickness", prefs.penSize.toFloat(), 1f..10f) { prefs.penSize = it.toInt(); ch() }
        NwDivider()
        val styles = listOf("solid", "dot", "dash")
        NwRow("Line type") { NwToggleGroup(listOf(R.drawable.nw_line_solid to "Solid", R.drawable.nw_line_dotted to "Dotted", R.drawable.nw_line_dashed_long to "Dashed"),
            { styles[it] == prefs.penStyle }) { prefs.penStyle = styles[it]; ch() } }
        NwSwitchRow("Hold to draw shape", prefs.holdShape, "Hold the pen still at the end of a stroke: line, ellipse, rectangle, triangle") { prefs.holdShape = it; ch() }
        NwSwitchRow("Scribble to erase", prefs.scribbleErase, "Scribble over content to erase it.") { prefs.scribbleErase = it; ch() }
        NwSwitchRow("Circle to lasso", prefs.circleToLasso, "Draw a circle, then tap and hold to turn it into a selection.") { prefs.circleToLasso = it; ch() }
        if (prefs.penKind == "natural") {
            val curves = listOf("Soft", "Linear", "Firm")
            NwRow("Pressure curve") { NwToggleGroup(curves.map { null to it }, { it == prefs.pressCurve }) { prefs.pressCurve = it; ch() } }
        }
        NwSlider("Stabilization", prefs.stabLevel.toFloat(), 0f..10f) { prefs.stabLevel = it.toInt(); ch() }
        Text("Increase smoothness and reduces wobbles when writing.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val snaps = listOf(0, 15, 45, 90)
        NwRow("Angle snap") { NwToggleGroup(snaps.map { null to if (it == 0) "Off" else "$it°" }, { snaps[it] == prefs.angleSnap }) { prefs.angleSnap = snaps[it]; ch() } }
        NwSwitchRow("Hover cursor", prefs.hoverCursor, "Show the brush tip while the stylus hovers") { prefs.hoverCursor = it; ch() }
        NwSwitchRow("Pen sound", prefs.penSound, "Soft scratch while writing, louder when you write faster") { prefs.penSound = it; ch() }
        NwSwitchRow("Xiaomi pen prediction", prefs.xiaomiPrediction, "On-device latency prediction (Xiaomi/HyperOS tablets only)") { prefs.xiaomiPrediction = it; ch() }
        NwDivider()
        InkColourRow(a, false, ch)
    }
}

@Composable
fun HighlighterToolPanel(a: ToolPanelArgs) {
    val prefs = a.prefs; var t by remember { mutableIntStateOf(0) }; val ch = { t++; a.onChanged() }
    NwPanel("Highlighter", a.onClose, a.modifier) {
        @Suppress("UNUSED_EXPRESSION") t
        NwPreview { StrokePreview("hl", prefs, t) }
        NwSlider("Thickness", prefs.hlSize.toFloat(), 6f..40f) { prefs.hlSize = it.toInt(); ch() }
        NwSlider("Opacity", prefs.hlOpacity.toFloat(), 5f..100f, format = { "${it.toInt()}%" }) { prefs.hlOpacity = it.toInt(); ch() }
        HlBlendPicker { ch() }
        NwDivider()
        val modes = listOf("hold", "always", "never")
        NwRow("Draw straight line", sub = listOf("Hold to draw", "Always", "Never")[modes.indexOf(prefs.hlStraight).coerceAtLeast(0)]) {
            NwToggleGroup(listOf(R.drawable.nw_draw_straight_hold, R.drawable.nw_draw_straight_always, R.drawable.nw_draw_straight_never).map { it to "" },
                { modes[it] == prefs.hlStraight }) { prefs.hlStraight = modes[it]; ch() } }
        val snaps = listOf("highlight" to "Highlight", "underline" to "Underline", "strike" to "Strike", "off" to "Freehand")
        NwRow("On PDF text", sub = "Start on a word and drag: snaps to the lines like selecting text") {}
        NwSegment(snaps.map { null to it.second }, snaps.indexOfFirst { it.first == prefs.hlSnap }) { prefs.hlSnap = snaps[it].first; ch() }
        NwDivider()
        InkColourRow(a, true, ch)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EraserToolPanel(a: ToolPanelArgs) {
    val prefs = a.prefs; var t by remember { mutableIntStateOf(0) }; val ch = { t++; a.onChanged() }
    var confirm by remember { mutableStateOf(false) }
    NwPanel("Eraser", a.onClose, a.modifier) {
        @Suppress("UNUSED_EXPRESSION") t
        NwPreview { Box(Modifier.size((prefs.eraserSize * 1.2f).dp.coerceAtLeast(12.dp)).border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape)) }
        NwSlider("Size", prefs.eraserSize.toFloat(), 3f..60f) { prefs.eraserSize = it.toInt(); ch() }
        NwDivider()
        NwSwitchRow("Erase entire object", prefs.eraseWhole, "Off: the eraser cuts through strokes instead of removing them whole") { prefs.eraseWhole = it; ch() }
        NwSwitchRow("Erase locked objects", prefs.eraseLocked) { prefs.eraseLocked = it; ch() }
        NwSwitchRow("Erase highlighter only", prefs.eraseKinds == setOf("hl")) { prefs.eraseKinds = if (it) setOf("hl") else setOf("pen", "hl", "shape", "tape"); ch() }
        NwSwitchRow("Auto deselect", prefs.eraserBack, "Switch back to the previous tool after erasing.") { prefs.eraserBack = it; ch() }
        Text("Erase the following", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp, bottom = 8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("pen" to "Pen", "hl" to "Highlighter", "shape" to "Shapes", "image" to "Images", "text" to "Text", "tape" to "Tape").forEach { (k, l) ->
                val kinds = prefs.eraseKinds
                FilterChip(k in kinds, { prefs.eraseKinds = if (k in kinds) kinds - k else kinds + k; ch() }, label = { Text(l) })
            }
        }
        Text("The stylus eraser end or side button erases with any tool.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        NwDivider()
        TextButton({ confirm = true }, Modifier.height(44.dp)) { Ic(R.drawable.nw_mop, 20.dp); Spacer(Modifier.width(8.dp)); Text("Clear page") }
    }
    if (confirm) AlertDialog({ confirm = false }, title = { Text("Clear page?") }, text = { Text("Removes all ink and objects on this page. You can undo it.") },
        confirmButton = { TextButton({ a.canvas.clearPage(a.canvas.currentPage()); confirm = false; a.onClose(); a.onChanged() }) { Text("Clear") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LassoToolPanel(a: ToolPanelArgs) {
    val prefs = a.prefs; var t by remember { mutableIntStateOf(0) }; val ch = { t++; a.onChanged() }
    NwPanel("Lasso", a.onClose, a.modifier) {
        @Suppress("UNUSED_EXPRESSION") t
        NwSegment(listOf(R.drawable.nw_lasso_freeform to "Freeform", R.drawable.nw_lasso_rectangle to "Rectangle"), if (prefs.lassoRect) 1 else 0) { prefs.lassoRect = it == 1; ch() }
        NwSwitchRow("Select locked objects", prefs.lassoLocked, "Also pick up objects you have locked") { prefs.lassoLocked = it; ch() }
        NwSwitchRow("Take screenshot", prefs.lassoShot, "Share a picture of the selected area after each selection") { prefs.lassoShot = it; ch() }
        NwSwitchRow("Full selection only", prefs.lassoEnclosed, "Only select strokes and objects that are completely inside the selection.") { prefs.lassoEnclosed = it; ch() }
        Text("Select the following", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp, bottom = 8.dp))
        val s = prefs.lassoTargets != "objects"; val o = prefs.lassoTargets != "strokes"
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(s, { if (!s || o) { prefs.lassoTargets = if (!s) (if (o) "both" else "strokes") else "objects"; ch() } }, label = { Text("Strokes") })
            FilterChip(o, { if (!o || s) { prefs.lassoTargets = if (!o) (if (s) "both" else "objects") else "strokes"; ch() } }, label = { Text("Objects") })
        }
    }
}

@Composable
fun LaserToolPanel(a: ToolPanelArgs) {
    val prefs = a.prefs; var t by remember { mutableIntStateOf(0) }; val ch = { t++; a.onChanged() }
    NwPanel("Laser pointer", a.onClose, a.modifier) {
        @Suppress("UNUSED_EXPRESSION") t
        val kinds = listOf("dot" to "Dot", "line" to "Line", "delay" to "Delay")
        NwSegment(kinds.map { null to it.second }, kinds.indexOfFirst { it.first == prefs.laserKind }) { prefs.laserKind = kinds[it].first; ch() }
        NwSlider("Size", prefs.laserSize.toFloat(), 1f..5f) { prefs.laserSize = it.toInt(); ch() }
        if (prefs.laserKind != "dot") NwSlider(if (prefs.laserKind == "line") "Length" else "Fade out delay", prefs.laserFade.toFloat(), 100f..500f, 100f, { "${it.toInt()} ms" }) { prefs.laserFade = it.toInt(); ch() }
        NwDivider()
        var picking by remember { mutableStateOf(false) }
        NwColorRow("Color", listOf("#ff3b30", "#ffcc00", "#34c759", "#5ecaf9", "#891af5", "#f2f2f2"), prefs.laserColour, { it?.let { c -> prefs.laserColour = c; ch() } }, onWheel = { picking = true })
        if (picking) ColourPicker(prefs.laserColour, { picking = false }) { c -> prefs.laserColour = c; picking = false; ch() }
    }
}
