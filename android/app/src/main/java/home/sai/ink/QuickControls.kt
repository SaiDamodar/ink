package home.sai.ink

import android.graphics.Typeface
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties

// Wave 34: Notewise quick controls (fragment_toolbox_quick_control + its dialogs), colour/angle/font dialogs.

private val PEN_QUICK = listOf("#000000", "#f2f2f2", "#5ecaf9", "#ed8443", "#5ece3c")
private val HL_QUICK = listOf("#ed8443", "#e5332a", "#5ece3c", "#f6ca45", "#5ecaf9")
private val DIALOG_COLOURS = listOf("#f2f2f2", "#000000", "#e5332a", "#5ecaf9", "#5ece3c", "#f6ca45", "#ed8443", "#891af5", "#0209c9")

@Composable
private fun NwDialog(title: String, onClose: () -> Unit, width: androidx.compose.ui.unit.Dp = 380.dp, content: @Composable ColumnScope.() -> Unit) =
    GlassDialog(onClose) { NwPanel(title, onClose, width = width, content = content) }

/** IconTextOptionButton: icon over a caption, tinted pill when selected. */
@Composable
private fun OptBtn(icon: Int, label: String, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(modifier.height(72.dp).padding(3.dp).clip(RoundedCornerShape(16.dp)).background(if (on) cs.secondaryContainer else Color.Transparent).clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Ic(icon, 24.dp, tint = if (on) cs.onSecondaryContainer else cs.onSurface)
        Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1, color = if (on) cs.onSecondaryContainer else cs.onSurfaceVariant)
    }
}

/** fragment_tool_details_color_with_opacity_dialog: colour row (+ wheel) over an optional opacity slider; [opacity] null hides the slider. onPick fires live. */
@Composable
fun NwColorDialog(title: String, colour: String, opacity: Int?, onPick: (String, Int?) -> Unit, onDismiss: () -> Unit, palette: List<String> = DIALOG_COLOURS) {
    var c by remember { mutableStateOf(colour) }; var o by remember { mutableStateOf(opacity) }; var wheel by remember { mutableStateOf(false) }
    NwDialog("", onDismiss) {
        NwColorRow(title, (palette + c).distinct(), c, { it?.let { n -> c = n; onPick(n, o) } }, onWheel = { wheel = true })
        o?.let { NwSlider("Opacity", it.toFloat(), 5f..100f, format = { v -> "${v.toInt()}%" }) { v -> o = v.toInt(); onPick(c, o) } }
    }
    if (wheel) ColourPicker(c, { wheel = false }) { n -> c = n; wheel = false; onPick(n, o) }
}

/** fragment_toolbox_angle_control_dialog: 0-359 slider with +/- buttons. Applied once on close (each apply is an undo step on the canvas). */
@Composable
fun NwAngleDialog(deg: Float, onChange: (Float) -> Unit, onDismiss: () -> Unit = {}) {
    var d by remember { mutableFloatStateOf(((deg % 360f) + 360f) % 360f) }
    val close = { if (Math.round(d) != Math.round(deg)) onChange(d); onDismiss() }
    NwDialog("", close, 340.dp) { NwSlider("Angle", d, 0f..359f, format = { "${it.toInt()}°" }) { d = it } }
}

private val LINE_TYPES = listOf(Triple("solid", R.drawable.nw_line_solid, "Solid"), Triple("dot", R.drawable.nw_line_dotted, "Dotted"), Triple("dash", R.drawable.nw_line_dashed_long, "Dashed"))
private val STRAIGHT = listOf("never" to R.drawable.nw_draw_straight_never, "hold" to R.drawable.nw_draw_straight_hold, "always" to R.drawable.nw_draw_straight_always)

/** Notewise quick-control strip: [line type | opacity, straight] [3 widths] | [palette] | settings. [tick] only forces a re-read of prefs. */
@Composable
fun QuickBar(tool: String, prefs: Prefs, onChange: () -> Unit, onSettings: (() -> Unit)?, onClear: (() -> Unit)?, onClose: (() -> Unit)? = null, tick: Int = 0) = Bar {
    var t by remember { mutableIntStateOf(0) }; @Suppress("UNUSED_EXPRESSION") t
    var dlg by remember(tool) { mutableStateOf<String?>(null) }
    val ch = { t++; onChange() }
    val cs = MaterialTheme.colorScheme
    val pen = tool == "pen"; val er = tool == "eraser"
    val presets = if (pen) listOf(2, 4, 7) else if (er) listOf(8, 14, 24) else listOf(12, 20, 30)
    val range = if (pen) 1f..10f else if (er) 3f..60f else 6f..40f
    val size = if (pen) prefs.penSize else if (er) prefs.eraserSize else prefs.hlSize
    fun setSize(s: Int) { if (pen) prefs.penSize = s else if (er) prefs.eraserSize = s else prefs.hlSize = s; ch() }
    val ink = if (er) null else (if (pen) prefs.penColour else prefs.hlColour)
    @Composable fun Div() = VerticalDivider(Modifier.height(26.dp).padding(horizontal = 4.dp))
    if (pen) { ToolBtn(R.drawable.nw_line_dotted_dashed) { dlg = "line" }; Div() }
    if (tool == "hl") {
        ToolBtn(R.drawable.nw_opacity) { dlg = "opacity" }
        val i = STRAIGHT.indexOfFirst { it.first == prefs.hlStraight }.coerceAtLeast(0)
        ToolBtn(STRAIGHT[i].second) { prefs.hlStraight = STRAIGHT[(i + 1) % STRAIGHT.size].first; ch() }; Div()
    }
    // widths: tapping the selected preset (or the summary button when the size is custom) opens the dialog
    presets.forEachIndexed { i, s ->
        val on = size == s
        Box(Modifier.size(width = 40.dp, height = 36.dp).clip(RoundedCornerShape(12.dp)).background(if (on) cs.secondaryContainer else Color.Transparent)
            .clickable { if (on) dlg = "width" else setSize(s) }, contentAlignment = Alignment.Center) {
            Box(Modifier.width(26.dp).height(listOf(3, 5, 8)[i].dp).clip(RoundedCornerShape(3.dp)).background(ink?.let { Color(parseColour(it)) } ?: cs.onSurface))
        }
    }
    if (size !in presets) ToolBtn(R.drawable.nw_stroke_width, true) { dlg = "width" }
    if (er && onClear != null) { Div(); ToolBtn(R.drawable.nw_mop) { onClear() } }
    else {
        Div()
        val cur = ink!!
        val list = ((if (pen) PEN_QUICK else HL_QUICK) + prefs.palette).distinct().take(7).let { if (cur in it) it else listOf(cur) + it.take(6) }
        list.forEach { c -> Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
            NwSwatch(c, c.equals(cur, true), 26.dp) { if (c.equals(cur, true)) dlg = "colour" else { if (pen) prefs.penColour = c else prefs.hlColour = c; ch() } } } }
    }
    if (onSettings != null) { Div(); ToolBtn(R.drawable.nw_tool_settings) { onSettings() } }
    if (onClose != null) ToolBtn(R.drawable.nw_cross) { onClose() }

    when (dlg) {
        "line" -> NwDialog("Line type", { dlg = null }, 340.dp) {
            Row(Modifier.fillMaxWidth()) { LINE_TYPES.forEach { (k, ic, l) -> OptBtn(ic, l, prefs.penStyle == k, Modifier.weight(1f)) { prefs.penStyle = k; ch(); dlg = null } } }
        }
        "width" -> NwDialog("Thickness", { dlg = null }) {
            Row(Modifier.fillMaxWidth()) { listOf(R.drawable.nw_stroke_width_thin to "Thin", R.drawable.nw_stroke_width_normal to "Normal", R.drawable.nw_stroke_width_thick to "Thick").forEachIndexed { i, (ic, l) ->
                OptBtn(ic, l, size == presets[i], Modifier.weight(1f)) { setSize(presets[i]) } } }
            NwSlider("Thickness", size.toFloat(), range) { setSize(it.toInt()) }
        }
        "opacity" -> NwDialog("Opacity", { dlg = null }) { NwSlider("Opacity", prefs.hlOpacity.toFloat(), 5f..100f, format = { "${it.toInt()}%" }) { prefs.hlOpacity = it.toInt(); ch() } }
        "colour" -> NwColorDialog("Color", ink!!, if (tool == "hl") prefs.hlOpacity else null, { c, o ->
            if (pen) prefs.penColour = c else prefs.hlColour = c
            o?.let { prefs.hlOpacity = it }
            if (c !in DIALOG_COLOURS && c !in prefs.palette) prefs.palette = (prefs.palette + c).takeLast(1000)
            ch()
        }, { dlg = null }, (DIALOG_COLOURS + prefs.palette).distinct())
    }
}

private fun fam(k: String?) = k?.let { FontFamily(Typeface.create(it, Typeface.NORMAL)) }
private fun fontCat(k: String?) = when (k) { "serif" -> "Serif"; "monospace", "serif-monospace" -> "Monospace"; "cursive", "casual" -> "Handwriting"; else -> "Sans Serif" }
private val FONT_CATS = listOf("Sans Serif" to R.drawable.nw_font_category_sans_serif, "Serif" to R.drawable.nw_font_category_serif, "Monospace" to R.drawable.nw_font_category_monospace, "Handwriting" to R.drawable.nw_font_category_handwriting)

/** fragment_font_selection_dialog: search, filter + sort row, "System" row, "All Fonts" list with each name set in its own face; check on the current one. */
@Composable
fun NwFontDialog(current: String?, onPick: (String?) -> Unit, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    var q by remember { mutableStateOf("") }; var byName by remember { mutableStateOf(false) }; var cat by remember { mutableStateOf<String?>(null) }
    var fMenu by remember { mutableStateOf(false) }; var sMenu by remember { mutableStateOf(false) }
    fun pick(k: String?) { onPick(k); onDismiss() }
    @Composable fun Row56(label: String, k: String?, face: FontFamily?) = Row(Modifier.fillMaxWidth().height(56.dp).clickable { pick(k) }, verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 16.sp, fontFamily = face, maxLines = 1)
        if (k == current) Ic(R.drawable.nw_check, 24.dp)
    }
    NwDialog("Font", onDismiss) {
        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            Ic(R.drawable.nw_search, 20.dp, tint = cs.onSurfaceVariant); Spacer(Modifier.width(10.dp))
            Box(Modifier.weight(1f)) {
                if (q.isEmpty()) Text("Search fonts", fontSize = 14.sp, color = cs.onSurfaceVariant)
                BasicTextField(q, { q = it }, Modifier.fillMaxWidth(), singleLine = true, textStyle = TextStyle(color = cs.onSurface, fontSize = 14.sp), cursorBrush = SolidColor(cs.primary))
            }
            if (q.isNotEmpty()) IconButton({ q = "" }, Modifier.size(28.dp)) { Ic(R.drawable.nw_cross, 16.dp) }
        }
        Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                Row(Modifier.fillMaxHeight().clickable { fMenu = true }, verticalAlignment = Alignment.CenterVertically) {
                    Ic(R.drawable.nw_three_line_filter, 20.dp, tint = if (cat != null) cs.primary else LocalContentColor.current)
                    cat?.let { Text(it, Modifier.padding(start = 6.dp), fontSize = 13.sp, color = cs.primary) }
                }
                DropdownMenu(fMenu, { fMenu = false }) {
                    FONT_CATS.forEach { (n, ic) -> DropdownMenuItem({ Text(n) }, { cat = if (cat == n) null else n; fMenu = false }, leadingIcon = { Ic(ic, 20.dp) }) }
                }
            }
            Spacer(Modifier.weight(1f))
            Box {
                Row(Modifier.fillMaxHeight().clickable { sMenu = true }, verticalAlignment = Alignment.CenterVertically) {
                    Ic(R.drawable.nw_arrow_up_down, 20.dp); Text(if (byName) "Name" else "Popular", Modifier.padding(start = 6.dp), fontSize = 13.sp)
                }
                DropdownMenu(sMenu, { sMenu = false }) { listOf(false to "Popular", true to "Name").forEach { (v, n) -> DropdownMenuItem({ Text(n) }, { byName = v; sMenu = false }) } }
            }
        }
        val all = Wave22.FONTS.filter { it.first != null && it.second.contains(q, true) && (cat == null || fontCat(it.first) == cat) }.let { l -> if (byName) l.sortedBy { it.second } else l }
        if (cat == null && "System".contains(q, true)) Row56("System", null, null)
        if (all.isNotEmpty()) Text("All Fonts", Modifier.padding(top = 8.dp, bottom = 4.dp), fontSize = 13.sp, color = cs.onSurfaceVariant)
        all.forEach { (k, n) -> Row56(n, k, fam(k)) }
    }
}
