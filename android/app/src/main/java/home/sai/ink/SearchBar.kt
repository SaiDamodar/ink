package home.sai.ink

import android.graphics.RectF
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

/** One search match: which page it's on and its box (world/doc-wide units) — [NoteCanvas.goPage] + [NoteCanvas.searchHighlight]. */
data class SearchHit(val page: Int, val box: RectF, val text: String = "")

/**
 * Notewise fs.d.J0/K0 (IN_NOTE_SEARCH_GO_TO_NEXT/PREVIOUS_RESULT), fs.s.U (2-char minimum): case-insensitive
 * substring search over recognised handwriting (Doc.ocr, Handwriting.kt) and typed text (text/sticky/table
 * elements). No PDF text search: android.graphics.pdf.PdfRenderer exposes only rendered bitmaps, no text layer
 * — ponytail: out of scope until a PDF text-extraction library is added.
 *
 * Doc.ocr boxes are page-relative (Model.kt: y in 0..PAGE_H); element boxes are already world/doc-wide, so a
 * table cell's box is its element-local [Table.cellRect] offset by the element's own x/y — rotation is ignored,
 * ponytail: an axis-aligned box on a rotated table is close enough for a highlight, add the rotated transform
 * if a rotated table with searchable text turns out to matter.
 */
fun searchNote(doc: Doc, query: String, regex: Boolean = false): List<SearchHit> {
    val q = query.trim()
    if (q.length < 2) return emptyList()
    // regex mode: invalid patterns throw PatternSyntaxException, caught by SearchBar (shows "invalid pattern"). ponytail: no time budget on-device, notes are small
    val rx = if (regex) Regex(q, RegexOption.IGNORE_CASE) else null
    fun String.hit() = if (rx != null) rx.containsMatchIn(this) else contains(q, ignoreCase = true)
    val hits = ArrayList<SearchHit>()
    doc.ocr.forEach { e ->
        if (e.text.hit())
            hits += SearchHit(e.page, RectF(e.box[0], e.page * PAGE_H + e.box[1], e.box[2], e.page * PAGE_H + e.box[3]), e.text)
    }
    doc.elements.forEach { el ->
        val page = (el.y / PAGE_H).toInt().coerceIn(0, doc.pages - 1)
        if (el.tex?.hit() == true) hits += SearchHit(page, RectF(el.x, el.y, el.x + el.w, el.y + el.h), el.tex ?: "")   // LaTeX source of a formula image
        when (el.type) {
            "text", "sticky" -> if (el.text.hit())
                hits += SearchHit(page, RectF(el.x, el.y, el.x + el.w, el.y + el.h), el.text)
            "table" -> el.tbl?.let { tbl ->
                Table.blocks(tbl).forEach { (r, c, _, _) ->
                    if (Table.cellText(tbl, r, c).hit()) {
                        val cell = Table.cellRect(tbl, r, c, el.w, el.h)
                        hits += SearchHit(page, RectF(el.x + cell.left, el.y + cell.top, el.x + cell.right, el.y + cell.bottom), Table.cellText(tbl, r, c))
                    }
                }
            }
        }
    }
    return hits.sortedWith(compareBy({ it.page }, { it.box.top }))
}

/**
 * Notewise fragment_search_control: 44 dp bar = close, [keyword + counter] (tap opens the results dialog),
 * up / down. The dialog (fragment_canvas_search_dialog) holds the field, counter, "No Result Found" and the
 * result list (view_canvas_search_result_item: outline icon, "Page N" title, 2-line snippet, divider).
 * Closing the bar clears [NoteCanvas.searchHighlight] via the dispose effect.
 */
@Composable
fun SearchBar(canvas: NoteCanvas, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    var query by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf(emptyList<SearchHit>()) }
    var idx by remember { mutableIntStateOf(0) }
    var regex by remember { mutableStateOf(false) }
    var bad by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf(true) }
    val focus = remember { FocusRequester() }

    fun show(i: Int) {
        val h = hits.getOrNull(i)
        canvas.searchHighlight = h?.box
        if (h != null) canvas.goPage(h.page)
    }
    fun run(q: String) {
        bad = false
        hits = try { searchNote(canvas.doc, q, regex) } catch (_: java.util.regex.PatternSyntaxException) { bad = true; emptyList() }
        idx = 0; show(0)
    }
    fun step(d: Int) { if (hits.isEmpty()) return; idx = (idx + d + hits.size) % hits.size; show(idx) }
    val counter = if (query.trim().length < 2) "" else if (bad) "invalid pattern" else if (hits.isEmpty()) "0" else "${idx + 1}/${hits.size}"

    DisposableEffect(Unit) { onDispose { canvas.searchHighlight = null } }

    GlassButtonGroup("Search in note", modifier.widthIn(min = 300.dp, max = 420.dp), GlassSize.Lg) {
        GlassGroupItem(R.drawable.nw_cross, "Close search", { onDismiss() })
        Row(Modifier.weight(1f).fillMaxHeight().clickable { dialog = true }, verticalAlignment = Alignment.CenterVertically) {
            Text(query.ifEmpty { "Search" }, Modifier.weight(1f).padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (query.isEmpty()) cs.onSurfaceVariant else cs.onSurface)
            Text(counter, Modifier.padding(horizontal = 8.dp), maxLines = 1, style = MaterialTheme.typography.labelMedium, color = if (bad) cs.error else cs.onSurfaceVariant)
        }
        GlassGroupItem(R.drawable.nw_expand_up, "Previous match", { step(-1) }, enabled = hits.isNotEmpty())
        GlassGroupItem(R.drawable.nw_expand_down, "Next match", { step(1) }, enabled = hits.isNotEmpty())
    }

    if (dialog) GlassDialog({ dialog = false }) {
        GlassSearch(query, { query = it; run(it) }, Modifier.fillMaxWidth(0.94f).widthIn(max = 560.dp), "Search this note", autofocus = true, onDone = { dialog = false },
            trailing = { GlassChip({ regex = !regex; run(query) }, { Text(".*") }, selected = regex); Spacer(Modifier.width(4.dp)) }) {
            Text(if (query.trim().length < 2) "Type at least two letters" else if (bad) "Invalid pattern" else if (hits.isEmpty()) "No result found" else "${hits.size} results",
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), style = MaterialTheme.typography.labelMedium, color = if (bad) cs.error else cs.onSurfaceVariant)
            hits.forEachIndexed { i, h ->
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { idx = i; show(i); dialog = false }.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(R.drawable.nw_outline), null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                        Text("Page ${h.page + 1}", style = MaterialTheme.typography.titleSmall)
                    }
                    Text(h.text, Modifier.padding(top = 2.dp), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
            }
        }
    }
}
