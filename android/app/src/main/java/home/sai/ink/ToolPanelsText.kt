package home.sai.ink

import android.graphics.Typeface
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Wave 33: defaults for the NEXT text box / sticky note placed (applied by Element.withTextDefaults at creation). Style flags use RichText.B/I/U/S.
private fun Prefs.str(k: String): String? = p.getString(k, "")!!.ifEmpty { null }
private fun Prefs.put(k: String, v: String?) = p.edit().putString(k, v ?: "").apply()
var Prefs.textSize: Float get() = p.getFloat("textDefSize", 30f); set(v) = p.edit().putFloat("textDefSize", v).apply()
var Prefs.textFont: String? get() = str("textDefFont"); set(v) = put("textDefFont", v)
var Prefs.textFlags: Int get() = p.getInt("textDefFlags", 0); set(v) = p.edit().putInt("textDefFlags", v).apply()
var Prefs.textAlign: String get() = p.getString("textDefAlign", "l")!!; set(v) = p.edit().putString("textDefAlign", v).apply()
var Prefs.textColor: String? get() = str("textDefColor"); set(v) = put("textDefColor", v)
var Prefs.textBg: String? get() = str("textDefBg"); set(v) = put("textDefBg", v)
var Prefs.textBgOpacity: Int get() = p.getInt("textDefBgOp", 100); set(v) = p.edit().putInt("textDefBgOp", v).apply()
var Prefs.textPad: Float get() = p.getFloat("textDefPad", 0f); set(v) = p.edit().putFloat("textDefPad", v).apply()
var Prefs.textRadius: Float get() = p.getFloat("textDefRad", 8f); set(v) = p.edit().putFloat("textDefRad", v).apply()
var Prefs.stickySize: Float get() = p.getFloat("stickyDefSize", 26f); set(v) = p.edit().putFloat("stickyDefSize", v).apply()
var Prefs.stickyFlags: Int get() = p.getInt("stickyDefFlags", 0); set(v) = p.edit().putInt("stickyDefFlags", v).apply()
var Prefs.stickyAlign: String get() = p.getString("stickyDefAlign", "l")!!; set(v) = p.edit().putString("stickyDefAlign", v).apply()
var Prefs.stickyVAlign: String get() = p.getString("stickyDefVAlign", "t")!!; set(v) = p.edit().putString("stickyDefVAlign", v).apply()
var Prefs.stickyFill: String get() = p.getString("stickyDefFill", "#fde68a")!!; set(v) = p.edit().putString("stickyDefFill", v).apply()

/** bg as stored on an element: #RRGGBB, or #AARRGGBB when translucent (Wave23.textBg honours the alpha). */
private fun bgWithOpacity(hex: String?, op: Int) = hex?.takeIf { it.length == 7 }?.let { if (op >= 100) it else "#%02x%s".format(op * 255 / 100, it.drop(1)) } ?: hex

/** Applies the panel defaults to a freshly built text/sticky element (not to edits of existing ones). */
fun Element.withTextDefaults(pr: Prefs): Element {
    val st = type == "sticky"; val fl = if (st) pr.stickyFlags else pr.textFlags
    val a = if (st) pr.stickyAlign else pr.textAlign
    return copy(size = if (st) pr.stickySize else pr.textSize, al = a.takeIf { it != "l" }, va = if (st) pr.stickyVAlign.takeIf { it != "t" } else va,
        spans = spans ?: if (fl != 0 && text.isNotEmpty()) RichText.toSpans(IntArray(text.length) { fl }) else null,
        ff = if (st) ff else pr.textFont, c = if (st) c else pr.textColor, bg = if (st) pr.stickyFill else bgWithOpacity(pr.textBg, pr.textBgOpacity),
        pd = if (st) pd else pr.textPad, rad = if (st) rad else pr.textRadius)
}

private val STYLE = listOf<Pair<Int?, String>>(R.drawable.nw_text_bold to "B", R.drawable.nw_text_italic to "I", R.drawable.nw_text_underlined to "U", R.drawable.nw_text_strikethrough to "S")
private val HALIGN = listOf<Pair<Int?, String>>(R.drawable.nw_alignment_left to "", R.drawable.nw_alignment_center to "", R.drawable.nw_alignment_right to "")
private val VALIGN = listOf<Pair<Int?, String>>(R.drawable.nw_alignment_top to "", R.drawable.nw_alignment_middle to "", R.drawable.nw_alignment_bottom to "")
private val HK = listOf("l", "c", "r")
private val VK = listOf("t", "m", "b")
private val TEXT_COLOURS = listOf(null, "#1e1e1e", "#e03131", "#f08c00", "#2f9e44", "#1971c2", "#9c36b5", "#868e96", "#ffffff")
// Notewise zv.u2 palette: only five of its nine hexes survive decompilation; padded with Ink's four existing sticky fills.
private val STICKY_FILLS = listOf("#fde68a", "#FFD3A8", "#B4EFBD", "#A8DAFF", "#FFA8DB", "#E6E6E6", "#bbf7d0", "#bfdbfe", "#fbcfe8")

private fun flagStyle(fl: Int) = Triple(if (fl and RichText.B != 0) FontWeight.Bold else FontWeight.Normal, if (fl and RichText.I != 0) FontStyle.Italic else FontStyle.Normal,
    TextDecoration.combine(listOfNotNull(TextDecoration.Underline.takeIf { fl and RichText.U != 0 }, TextDecoration.LineThrough.takeIf { fl and RichText.S != 0 })))
private fun talign(k: String) = when (k) { "c" -> TextAlign.Center; "r" -> TextAlign.End; else -> TextAlign.Start }
private fun fam(k: String?) = k?.let { FontFamily(Typeface.create(it, Typeface.NORMAL)) }

@Composable private fun Pill(text: String, fontFamily: FontFamily? = null, onClick: () -> Unit) =
    Box(Modifier.height(36.dp).clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest).clickable(onClick = onClick).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center) { Text(text, style = MaterialTheme.typography.labelLarge, fontFamily = fontFamily, maxLines = 1) }

@Composable
fun TextToolPanel(a: ToolPanelArgs) {
    val pr = a.prefs; var t by remember { mutableIntStateOf(0) }; t.let { }   // t: re-read prefs after each change
    fun ch(f: () -> Unit) { f(); t++; a.onChanged() }
    var fontOpen by remember { mutableStateOf(false) }; var bgOpen by remember { mutableStateOf(false) }
    val (w, i, d) = flagStyle(pr.textFlags)
    val bg = pr.textBg?.let { Color(parseColour(it)).copy(alpha = pr.textBgOpacity / 100f) }
    NwPanel("Textbox", a.onClose, a.modifier) {
        NwPreview { Text("Text", Modifier.clip(RoundedCornerShape(pr.textRadius.coerceAtMost(24f).dp)).background(bg ?: Color.Transparent).padding((pr.textPad / 3f + 2f).dp),
            fontSize = (pr.textSize * 0.6f).sp, fontWeight = w, fontStyle = i, textDecoration = d, textAlign = talign(pr.textAlign),
            color = pr.textColor?.let { Color(parseColour(it)) } ?: MaterialTheme.colorScheme.onSurface, fontFamily = fam(pr.textFont)) }
        NwSlider("Font size", pr.textSize, 10f..50f) { v -> ch { pr.textSize = v } }
        NwDivider()
        NwRow("Font") {
            Box { Pill(Wave22.FONTS.firstOrNull { it.first == pr.textFont }?.second ?: "Default", fam(pr.textFont)) { fontOpen = true }
                DropdownMenu(fontOpen, { fontOpen = false }) { Wave22.FONTS.forEach { (k, n) ->
                    DropdownMenuItem({ Text(n, fontFamily = fam(k)) }, { fontOpen = false; ch { pr.textFont = k } }) } }
            }
        }
        NwRow("Text background") { Pill(if (pr.textBg == null) "None" else "${pr.textBgOpacity}%") { bgOpen = !bgOpen } }
        if (bgOpen) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)).padding(horizontal = 12.dp)) {
            NwColorRow("Background color", TEXT_COLOURS + listOf("#fde68a", "#bbf7d0", "#bfdbfe", "#fbcfe8"), pr.textBg, { c -> ch { pr.textBg = c } })
            if (pr.textBg != null) NwSlider("Opacity", pr.textBgOpacity.toFloat(), 10f..100f, format = { "${it.toInt()}%" }) { v -> ch { pr.textBgOpacity = v.toInt() } }
            NwSlider("Corner radius", pr.textRadius, 0f..100f) { v -> ch { pr.textRadius = v } }
            NwSlider("Padding", pr.textPad, 0f..100f) { v -> ch { pr.textPad = v } }
        }
        NwRow("Style") { NwToggleGroup(STYLE, { pr.textFlags and (1 shl it) != 0 }) { k -> ch { pr.textFlags = pr.textFlags xor (1 shl k) } } }
        NwRow("Horizontal alignment") { NwToggleGroup(HALIGN, { HK[it] == pr.textAlign }) { k -> ch { pr.textAlign = HK[k] } } }
        NwColorRow("Color", TEXT_COLOURS, pr.textColor, { c -> ch { pr.textColor = c } })
    }
}

@Composable
fun StickyToolPanel(a: ToolPanelArgs) {
    val pr = a.prefs; var t by remember { mutableIntStateOf(0) }; t.let { }
    fun ch(f: () -> Unit) { f(); t++; a.onChanged() }
    val (w, i, d) = flagStyle(pr.stickyFlags)
    NwPanel("Sticky note", a.onClose, a.modifier) {
        NwPreview { Column(Modifier.size(150.dp, 76.dp).clip(RoundedCornerShape(6.dp)).background(Color(parseColour(pr.stickyFill))).padding(8.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = when (pr.stickyVAlign) { "m" -> Alignment.CenterStart; "b" -> Alignment.BottomStart; else -> Alignment.TopStart }) {
                Text("Note", Modifier.fillMaxWidth(), fontSize = (pr.stickySize * 0.5f).sp, fontWeight = w, fontStyle = i, textDecoration = d, textAlign = talign(pr.stickyAlign), color = Color(0xFF1E1E1E), maxLines = 1)
            }
            Text("Author Name", fontSize = 8.sp, color = Color(0x991E1E1E))
        } }
        NwSlider("Font size", pr.stickySize, 10f..50f) { v -> ch { pr.stickySize = v } }
        NwDivider()
        NwRow("Style") { NwToggleGroup(STYLE, { pr.stickyFlags and (1 shl it) != 0 }) { k -> ch { pr.stickyFlags = pr.stickyFlags xor (1 shl k) } } }
        NwRow("Horizontal alignment") { NwToggleGroup(HALIGN, { HK[it] == pr.stickyAlign }) { k -> ch { pr.stickyAlign = HK[k] } } }
        NwRow("Vertical alignment") { NwToggleGroup(VALIGN, { VK[it] == pr.stickyVAlign }) { k -> ch { pr.stickyVAlign = VK[k] } } }
        NwColorRow("Fill color", STICKY_FILLS, pr.stickyFill, { c -> ch { pr.stickyFill = c ?: pr.stickyFill } })
    }
}
