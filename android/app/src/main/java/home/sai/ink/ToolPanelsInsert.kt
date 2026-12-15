package home.sai.ink

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

// ---- Wave 33 insert-tool defaults (Prefs extensions; the shared prefs file is `p`)
var Prefs.tblRows: Int get() = p.getInt("tblRows", 3); set(v) = p.edit().putInt("tblRows", v).apply()
var Prefs.tblCols: Int get() = p.getInt("tblCols", 3); set(v) = p.edit().putInt("tblCols", v).apply()
var Prefs.tblHdrRow: Boolean get() = p.getBoolean("tblHdrRow", false); set(v) = p.edit().putBoolean("tblHdrRow", v).apply()
var Prefs.tblHdrCol: Boolean get() = p.getBoolean("tblHdrCol", false); set(v) = p.edit().putBoolean("tblHdrCol", v).apply()
var Prefs.tblBorderW: Float get() = p.getFloat("tblBorderW", 2f); set(v) = p.edit().putFloat("tblBorderW", v).apply()
var Prefs.tblBorderCol: String? get() = p.getString("tblBorderCol", null); set(v) = p.edit().putString("tblBorderCol", v).apply()
var Prefs.tblFillCol: String? get() = p.getString("tblFillCol", null); set(v) = p.edit().putString("tblFillCol", v).apply()
var Prefs.tblAltCol: String? get() = p.getString("tblAltCol", null); set(v) = p.edit().putString("tblAltCol", v).apply()
var Prefs.tapeCol: String get() = p.getString("tapeCol", "#6e8cc8") ?: "#6e8cc8"; set(v) = p.edit().putString("tapeCol", v).apply()
var Prefs.tapePat: String? get() = p.getString("tapePat", null); set(v) = p.edit().putString("tapePat", v).apply()
/** Notewise "Draw straight line" for tape: 0 hold to draw, 1 always, 2 never. Stored only; the tape drag doesn't read it yet. */
var Prefs.tapeStraight: Int get() = p.getInt("tapeStraight", 0); set(v) = p.edit().putInt("tapeStraight", v).apply()
var Prefs.stickerRecents: List<String> get() = (p.getString("stickerRecents", "") ?: "").split('\n').filter { it.isNotEmpty() }
    set(v) = p.edit().putString("stickerRecents", v.take(24).joinToString("\n")).apply()

/** A new table at (cx, cy) built from the Table-panel defaults. */
fun Prefs.newTable(cx: Float, cy: Float): Element {
    val r = tblRows; val c = tblCols; val w = (c * 200f).coerceIn(300f, 900f); val h = (r * 80f).coerceIn(80f, 1200f)
    var t = Table.make(r, c)
    if (tblHdrRow) t = Table.setLineStyle(t, true, 0, null, true)
    if (tblHdrCol) t = Table.setLineStyle(t, false, 0, null, true)
    return Element(type = "table", x = cx - w / 2, y = cy - h / 2, w = w, h = h, size = tblBorderW, c = tblBorderCol, bg = tblFillCol, alt = tblAltCol, tbl = t)
}

private val PAL = listOf("#141414", "#6e8cc8", "#e5a64a", "#7cb87c", "#c77dba", "#e05555", "#f2f2f2")
private val FILLS = listOf(null, "#fde68a", "#bbf7d0", "#bfdbfe", "#fbcfe8", "#e5e7eb")

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun StickerToolPanel(a: ToolPanelArgs) {
    val ctx = LocalContext.current; val cs = MaterialTheme.colorScheme
    var names by remember { mutableStateOf(Stickers.names(ctx)) }
    var cat by remember { mutableIntStateOf(if (a.prefs.stickerRecents.isNotEmpty()) 0 else 1) }   // 0 Recents, 1 My stickers
    var q by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf<String?>(null) }
    val recents = a.prefs.stickerRecents.filter { it in names }
    val shown = (if (cat == 0) recents else names).filter { q.isBlank() || it.contains(q, true) }
    NwPanel("Sticker", a.onClose, a.modifier) {
        Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Recents" to (recents.firstOrNull() ?: names.firstOrNull()), "My stickers" to names.firstOrNull()).forEachIndexed { i, (label, n) ->
                Box(Modifier.width(60.dp).height(36.dp).clip(RoundedCornerShape(10.dp)).background(cs.surfaceContainerHighest)
                    .then(if (cat == i) Modifier.border(2.dp, cs.primary, RoundedCornerShape(10.dp)) else Modifier).clickable { cat = i }, contentAlignment = Alignment.Center) {
                    val bmp = remember(n, names) { n?.let { BitmapFactory.decodeFile(Stickers.thumb(ctx, it).path)?.asImageBitmap() } }
                    if (bmp != null) Image(bmp, label, Modifier.fillMaxSize().padding(3.dp), contentScale = ContentScale.Fit) else Text(label.take(1), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (cat == 0) "Recents" else "My stickers", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Ic(R.drawable.nw_search, 18.dp)
            BasicTextField(q, { q = it }, Modifier.width(120.dp).padding(start = 6.dp), singleLine = true, textStyle = MaterialTheme.typography.bodyMedium.copy(color = cs.onSurface),
                decorationBox = { f -> if (q.isEmpty()) Text("Search", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant); f() })
        }
        Box(Modifier.fillMaxWidth().height(320.dp), contentAlignment = Alignment.Center) {
            if (shown.isEmpty()) Text(when { q.isNotBlank() -> "No Result Found"; cat == 0 -> "No recent stickers"; else -> "Lasso something and tap \"Sticker\" to save it here." },
                color = cs.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            else LazyVerticalGrid(GridCells.Adaptive(70.dp), Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(shown) { name ->
                    val bmp = remember(name) { BitmapFactory.decodeFile(Stickers.thumb(ctx, name).path)?.asImageBitmap() }
                    Box(Modifier.size(70.dp).clip(RoundedCornerShape(12.dp)).combinedClickable(onLongClick = { menu = name }) {
                        a.prefs.p.edit().putString("stickerPick", name).apply()
                        a.prefs.stickerRecents = listOf(name) + a.prefs.stickerRecents.filter { it != name }
                        a.actions["sticker.insert"]?.invoke(); a.onClose()
                    }, contentAlignment = Alignment.Center) {
                        if (bmp != null) Image(bmp, name, Modifier.fillMaxSize().padding(4.dp), contentScale = ContentScale.Fit)
                        DropdownMenu(menu == name, { menu = null }) {
                            DropdownMenuItem({ Text("Delete", color = cs.error) }, { menu = null; Stickers.delete(ctx, name); names = Stickers.names(ctx); a.prefs.stickerRecents = a.prefs.stickerRecents.filter { it != name } })
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ImageToolPanel(a: ToolPanelArgs) {
    val cs = MaterialTheme.colorScheme
    // no "image.scan": the editor's scanner yields a PDF note, not an image, so Scan is left out
    val opts = listOf(Triple("image.camera", R.drawable.nw_camera, "Take photo"), Triple("image.gallery", R.drawable.nw_add_photo, "Gallery"),
        Triple("image.files", R.drawable.nw_folder_outline, "Files")).filter { it.first in a.actions }
    NwPanel("Image", a.onClose, a.modifier) {
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            opts.forEach { (key, icon, label) ->
                Column(Modifier.clip(RoundedCornerShape(16.dp)).clickable { a.actions[key]?.invoke(); a.onClose() }.padding(horizontal = 16.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(56.dp).clip(RoundedCornerShape(16.dp)).background(cs.secondaryContainer), contentAlignment = Alignment.Center) { Ic(icon, 24.dp) }
                    Text(label, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
fun TableToolPanel(a: ToolPanelArgs) {
    val p = a.prefs
    var n by remember { mutableIntStateOf(0) }   // re-reads prefs after each write
    fun set(f: () -> Unit) { f(); n++; a.onChanged() }
    n.let {
        NwPanel("Table", a.onClose, a.modifier) {
            NwSwitchRow("Header column", p.tblHdrCol) { v -> set { p.tblHdrCol = v } }
            NwSwitchRow("Header row", p.tblHdrRow) { v -> set { p.tblHdrRow = v } }
            NwSlider("Column count", p.tblCols.toFloat(), 1f..50f) { v -> set { p.tblCols = v.toInt() } }
            NwSlider("Row count", p.tblRows.toFloat(), 1f..50f) { v -> set { p.tblRows = v.toInt() } }
            NwDivider()
            NwSlider("Border width", p.tblBorderW, 1f..10f) { v -> set { p.tblBorderW = v } }
            NwColorRow("Border color", listOf<String?>(null) + PAL, p.tblBorderCol, { c -> set { p.tblBorderCol = c } })
            NwColorRow("Fill color", FILLS, p.tblFillCol, { c -> set { p.tblFillCol = c } })
            NwColorRow("Alternating rows", FILLS, p.tblAltCol, { c -> set { p.tblAltCol = c } })
        }
    }
}

@Composable
fun TapeToolPanel(a: ToolPanelArgs) {
    val p = a.prefs; val cs = MaterialTheme.colorScheme
    var n by remember { mutableIntStateOf(0) }
    fun set(f: () -> Unit) { f(); n++; a.onChanged() }
    val pats = listOf<String?>(null, "dots", "lines", "grid")
    n.let {
        NwPanel("Tape", a.onClose, a.modifier) {
            NwSlider("Thickness", p.tapeW.coerceIn(10f, 100f), 10f..100f) { v -> set { p.tapeW = v } }
            NwDivider()
            NwRow("Pattern", 48.dp) {
                pats.forEach { pt ->
                    Canvas(Modifier.padding(start = 6.dp).size(56.dp, 30.dp).clip(RoundedCornerShape(6.dp)).then(if (p.tapePat == pt) Modifier.border(2.dp, cs.primary, RoundedCornerShape(6.dp)) else Modifier)
                        .clickable { set { p.tapePat = pt } }) {
                        drawRect(Color(parseColour(p.tapeCol) or (0xff shl 24)))
                        val w = Color.White.copy(alpha = 0.55f); val g = 8.dp.toPx()
                        var y = g / 2; while (y < size.height) {
                            if (pt == "lines" || pt == "grid") drawLine(w, Offset(0f, y), Offset(size.width, y), 1f)
                            if (pt == "dots") { var x = g / 2; while (x < size.width) { drawCircle(w, 1.5f, Offset(x, y)); x += g } }
                            y += g
                        }
                        if (pt == "grid") { var x = g / 2; while (x < size.width) { drawLine(w, Offset(x, 0f), Offset(x, size.height), 1f); x += g } }
                    }
                }
            }
            NwRow("Draw straight line", 48.dp, sub = listOf("Hold to draw", "Always", "Never")[p.tapeStraight]) {}
            NwSegment(listOf(null to "Hold to draw", null to "Always", null to "Never"), p.tapeStraight) { v -> set { p.tapeStraight = v } }
            NwColorRow("Color", PAL, p.tapeCol, { c -> if (c != null) set { p.tapeCol = c } })
        }
    }
}
