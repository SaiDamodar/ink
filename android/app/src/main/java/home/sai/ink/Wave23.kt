package home.sai.ink

import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp

/** Wave 23: rich-text toolbar extras, favourite shapes, toolbox customisation, export colour inversion. */
object Wave23 {
    // ---------------------------------------------------------------- text alignment / padding / background
    fun pad(e: Element) = (if (e.type == "sticky") 14f else 0f) + e.pd
    fun align(e: Element) = when (e.al) { "c" -> Layout.Alignment.ALIGN_CENTER; "r" -> Layout.Alignment.ALIGN_OPPOSITE; else -> Layout.Alignment.ALIGN_NORMAL }
    /** Plain text boxes get a fill from `bg` (sticky draws its own in Wave21.sticky). */
    fun textBg(c: Canvas, e: Element, p: Paint) {
        if (e.type != "text" || e.bg == null) return
        p.style = Paint.Style.FILL; p.color = parseColour(e.bg).let { if (e.bg.length == 9) it else it or (0xff shl 24) }   // #AARRGGBB = translucent (text tool panel)
        c.drawRoundRect(RectF(e.x, e.y, e.x + e.w, e.y + e.h), e.rad, e.rad, p)
    }

    private val BGS = listOf("#fde68a", "#bbf7d0", "#bfdbfe", "#fbcfe8")

    @Composable
    fun TextFormat(el: Element, upd: (Element) -> Unit) {
        val m = Modifier.padding(horizontal = 4.dp)
        fun whole(bit: Int) = upd(el.copy(spans = RichText.toSpans(RichText.toggle(RichText.flagsFrom(el.text, el.spans), 0, el.text.length, bit))))
        TextButton({ whole(RichText.B) }) { Text("B", fontWeight = FontWeight.Bold) }
        TextButton({ whole(RichText.I) }) { Text("I", fontStyle = FontStyle.Italic) }
        TextButton({ whole(RichText.U) }) { Text("U", textDecoration = TextDecoration.Underline) }
        val als = listOf(null, "c", "r")
        AssistChip({ upd(el.copy(al = als[(als.indexOf(el.al) + 1) % 3])) }, label = { Text(when (el.al) { "c" -> "Align: Centre"; "r" -> "Align: Right"; else -> "Align: Left" }) }, modifier = m)
        val pds = listOf(0f, 8f, 16f, 32f)
        AssistChip({ upd(el.copy(pd = pds[(pds.indexOfFirst { it >= el.pd }.coerceAtLeast(0) + 1) % pds.size])) }, label = { Text("Pad ${el.pd.toInt()}") }, modifier = m)
        if (el.type == "text") {
            TextButton({ upd(el.copy(bg = null)) }) { Text("No bg") }
            BGS.forEach { c -> Swatch(c, el.bg == c) { upd(el.copy(bg = c)) } }
        }
    }

    // ---------------------------------------------------------------- favourite shapes
    /** Shape picker: favourites on top; long-press a shape to star/unstar it. */
    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    fun ShapeGrid(prefs: Prefs, onPick: (String) -> Unit) {
        var favs by remember { mutableStateOf(prefs.favShapes) }
        val labels = Shapes.CATALOGUE.toMap()
        @Composable fun RowScope.cell(id: String) {
            Text((if (id in favs) "★ " else "") + (labels[id] ?: id), style = MaterialTheme.typography.labelSmall, maxLines = 1, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f).combinedClickable(onLongClick = { favs = if (id in favs) favs - id else favs + id; prefs.favShapes = favs }) { onPick(id) }.padding(6.dp))
        }
        if (favs.isNotEmpty()) {
            Text("Favourites", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(start = 12.dp, top = 4.dp))
            favs.chunked(4).forEach { row -> Row(Modifier.width(288.dp)) { row.forEach { cell(it) } } }
        }
        Text("Long-press a shape to favourite it", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(start = 12.dp, top = 4.dp))
        // not a LazyVerticalGrid: DropdownMenu measures intrinsics, which lazy layouts throw on
        Shapes.CATALOGUE.chunked(4).forEach { row -> Row(Modifier.width(288.dp)) { row.forEach { (id, _) -> cell(id) } } }
    }

    // ---------------------------------------------------------------- toolbox customisation
    val TOOLS = listOf("lasso" to "Lasso", "pen" to "Pen", "hl" to "Highlighter", "eraser" to "Eraser", "div1" to "Divider", "text" to "Text", "sticky" to "Sticky note",
        "table" to "Table", "shape" to "Shapes", "sticker" to "Stickers", "image" to "Image", "formula" to "Formula", "tape" to "Tape", "polyline" to "Polyline",
        "laser" to "Laser pointer", "zoom" to "Zoom box", "ruler" to "Ruler", "swap" to "Swap tool", "div2" to "Divider")
    var toolboxOpen by mutableStateOf(false)
    var toolVer by mutableIntStateOf(0)   // read while composing the tool row so a save re-renders it

    fun order(prefs: Prefs): List<String> { toolVer; return prefs.toolOrder ?: TOOLS.map { it.first } }

    @Composable
    fun ToolboxItem(onOpen: () -> Unit) = ListItem({ Text("Customise toolbar") }, supportingContent = { Text("Reorder or hide the editor tools") },
        modifier = Modifier.clickable { onOpen(); toolboxOpen = true })

    @Composable
    fun ToolboxDialog(prefs: Prefs) {
        if (!toolboxOpen) return
        val all = TOOLS.map { it.first }; val names = TOOLS.toMap()
        fun start(): List<Pair<String, Boolean>> { val vis = prefs.toolOrder ?: all; return vis.filter { it in all }.map { it to true } + all.filter { it !in vis }.map { it to false } }
        var rows by remember { mutableStateOf(start()) }
        fun move(i: Int, d: Int) { val j = i + d; if (j !in rows.indices) return; rows = rows.toMutableList().also { val t = it[i]; it[i] = it[j]; it[j] = t } }
        AlertDialog(onDismissRequest = { toolboxOpen = false }, title = { Text("Customise toolbar") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    rows.forEachIndexed { i, (id, on) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(on, { c -> rows = rows.toMutableList().also { it[i] = id to c } })
                            Text(names[id] ?: id, Modifier.weight(1f))
                            TextButton({ move(i, -1) }, enabled = i > 0) { Text("Up") }
                            TextButton({ move(i, 1) }, enabled = i < rows.size - 1) { Text("Down") }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ prefs.toolOrder = rows.filter { it.second }.map { it.first }; toolVer++; toolboxOpen = false }) { Text("Save") } },
            dismissButton = { Row { TextButton({ prefs.toolOrder = null; toolVer++; toolboxOpen = false }) { Text("Reset") }; TextButton({ toolboxOpen = false }) { Text("Cancel") } } })
    }

    // ---------------------------------------------------------------- export colour inversion
    /** Set by ExportDialog on confirm; read by shareImage / exportPdf. */
    @Volatile var invert = false
    val invertPaint: Paint? get() = if (!invert) null else Paint(Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f)))
    }
}
