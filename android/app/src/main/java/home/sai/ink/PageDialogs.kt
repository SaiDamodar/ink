package home.sai.ink

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// Wave 35: Notewise canvas dialogs rebuilt from docs/notewise-ui (page.md, template.md, canvas.md add_content / context).
// Entry points: PageDlg.open = "add" | "scroll" | "stylus" (menu items), PageDialogsHost (mounted once in the editor), PageTemplateDialog.

/** Which canvas dialog the editor menu asked for; the menu sheet closes itself, so the dialogs live in [PageDialogsHost]. */
object PageDlg { var open by mutableStateOf<String?>(null) }

private const val MAX_PAGES = 1000

@Composable
private fun PdFrame(title: String, onClose: () -> Unit, tall: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val cs = MaterialTheme.colorScheme
    val maxH = (LocalConfiguration.current.screenHeightDp * 0.9f).dp
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        GlassSurface(Modifier.widthIn(max = 440.dp).fillMaxWidth(0.94f).then(if (tall) Modifier.height(maxH) else Modifier.heightIn(max = maxH)), RoundedCornerShape(28.dp)) {
            Column(Modifier.padding(bottom = 12.dp)) {
                Box(Modifier.fillMaxWidth().height(56.dp)) {
                    Text(title, Modifier.align(Alignment.Center), style = MaterialTheme.typography.titleLarge, maxLines = 1)
                    Box(Modifier.align(Alignment.CenterEnd).padding(end = 12.dp).size(32.dp).clip(CircleShape).background(cs.surfaceContainerHighest)
                        .clickable(onClick = onClose), contentAlignment = Alignment.Center) { Ic(R.drawable.nw_cross, 18.dp) }
                }
                content()
            }
        }
    }
}

/** RowButtonForMenu: 48 dp, optional icon, text + optional subtitle, optional trailing check. */
@Composable
private fun MenuRow(text: String, icon: Int? = null, subtitle: String? = null, check: Boolean? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) { Ic(icon, 22.dp); Spacer(Modifier.width(16.dp)) }
        Column(Modifier.weight(1f)) {
            Text(text, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (check == true) Ic(R.drawable.nw_check, 20.dp)
    }
}

/** RowWithTrailingOptionsButton: label, then an outlined button showing the current option that opens [items]. */
@Composable
private fun OptionRow(label: String, option: String, items: @Composable (close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    NwRow(label) {
        Box {
            OutlinedButton({ open = true }, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.heightIn(min = 40.dp)) {
                Text(option, style = MaterialTheme.typography.labelLarge); Spacer(Modifier.width(6.dp)); Ic(R.drawable.nw_expand_up_down, 16.dp)
            }
            DropdownMenu(open, { open = false }, Modifier.widthIn(min = 200.dp)) { items { open = false } }
        }
    }
}

// ================================================================ template dialog

private val PD_PAPERS = listOf("#ffffff", "#f8f6ea", "#d5c6a7", "#dce3ed", "#2e2e2e", "#000000")
private val PD_CATS = listOf("Basic" to listOf("blank", "rule", "grid", "dot"), "Notes" to listOf("cornell", "cornellB", "legal"),
    "Technical" to listOf("engineering", "music", "hex", "guitar"), "Planner" to listOf("calendar", "weekly", "todo", "timetable"))
private val PD_LABELS = mapOf("blank" to "Blank", "rule" to "Rule", "grid" to "Grid", "dot" to "Dot", "cornell" to "Cornell A", "cornellB" to "Cornell B", "legal" to "Legal",
    "engineering" to "Engineering", "music" to "Music", "hex" to "Hex grid", "guitar" to "Guitar tab", "calendar" to "Monthly calendar", "weekly" to "Weekly planner",
    "todo" to "Daily to-do", "timetable" to "Study timetable")

private data class PdSize(val name: String, val w: String, val h: String, val lock: Boolean = true)
private val PD_SIZES = listOf(PdSize("A4", "1000", "1414"), PdSize("Letter", "1000", "1294"), PdSize("Square", "1000", "1000"), PdSize("16:9", "1000", "563"))

@Composable
private fun TplThumb(label: String, t: Tpl, on: Boolean, width: Dp = 96.dp, onClick: () -> Unit, onLong: (() -> Unit)? = null) {
    val cs = MaterialTheme.colorScheme
    @OptIn(ExperimentalFoundationApi::class)
    Column(Modifier.width(width).combinedClickable(onClick = onClick, onLongClick = onLong), horizontalAlignment = Alignment.CenterHorizontally) {
        TemplatePreview(t, Modifier.fillMaxWidth().aspectRatio(1 / 1.414f).clip(RoundedCornerShape(12.dp))
            .border(if (on) 3.dp else 1.dp, if (on) cs.primary else cs.outlineVariant, RoundedCornerShape(12.dp)))
        Text(label, color = if (on) cs.primary else cs.onSurface, style = MaterialTheme.typography.labelMedium, maxLines = 1, modifier = Modifier.padding(top = 4.dp))
    }
}

/** fragment_page_template_dialog + template details + action dropdown. [onApply] gets (template, allPages, setAsDefault). */
@Composable
fun PageTemplateDialog(current: Tpl, onDismiss: () -> Unit, canDefault: Boolean = true, pageSize: Pair<Float, Float> = PAGE_W to PAGE_H,
                       onSize: (Pair<Float, Float>) -> Unit = {}, onApply: (Tpl, Boolean, Boolean) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    var t by remember { mutableStateOf(current.copy(kind = if (current.kind == "pdf") "rule" else current.kind)) }
    var custom by remember { mutableStateOf(current.layer.isNotEmpty()) }
    var mine by remember { mutableStateOf(CustomTemplates.names(ctx)) }
    var mineMenu by remember { mutableStateOf<String?>(null) }
    var mineRename by remember { mutableStateOf<String?>(null) }
    var details by remember { mutableStateOf<String?>(null) }   // built-in kind, or "custom:<name>"
    var collapsed by remember { mutableStateOf(setOf<String>()) }
    var drop by remember { mutableStateOf(false) }
    var asDefault by remember { mutableStateOf(true) }
    var sizeOpen by remember { mutableStateOf(false) }
    // Page size is per note (Doc.extra "pageSize", see pageSizeOf): the editor keeps its fixed portrait sheet; exports (PDF / image) are cut to this shape.
    var size by remember { mutableStateOf(PD_SIZES.firstOrNull { Math.abs(it.w.toFloat() / it.h.toFloat() - pageSize.first / pageSize.second) < 0.005f }
        ?: PdSize("Custom", "%.0f".format(pageSize.first), "%.0f".format(pageSize.second))) }
    fun commitSize() { val w = size.w.toFloatOrNull(); val h = size.h.toFloatOrNull(); if (w != null && h != null && w in 100f..5000f && h in 100f..5000f) onSize(w to h) }
    mineRename?.let { old ->
        AskName("Rename template", old, { n -> if (n != old && n in mine) "A template with that name exists" else null }) { n ->
            mineRename = null
            if (n != null && n != old) { CustomTemplates.rename(ctx, old, n); mine = CustomTemplates.names(ctx) }
        }
    }
    fun pick(kind: String) { t = t.copy(kind = kind, layer = "", date = if (kind in DATED_KINDS && t.date.isEmpty()) java.time.LocalDate.now().toString() else t.date) }
    fun detailTpl(d: String): Tpl = if (d.startsWith("custom:")) CustomTemplates.load(ctx, d.removePrefix("custom:")) ?: t.copy(kind = "blank", layer = "") else t.copy(kind = d, layer = "")
    fun select(d: String) { if (d.startsWith("custom:")) CustomTemplates.load(ctx, d.removePrefix("custom:"))?.let { t = it } else pick(d); details = null }
    PdFrame("Template", onDismiss, tall = true) {
        val d = details
        if (d != null) {
            // ---- fragment_template_details: one page per template here
            val dt = detailTpl(d)
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ details = null }) { Ic(R.drawable.nw_back) }
                Column(Modifier.weight(1f)) {
                    Text(if (d.startsWith("custom:")) d.removePrefix("custom:") else PD_LABELS[d] ?: d, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    Text("1 page", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
                Spacer(Modifier.size(48.dp))
            }
            Text("Template size: ${size.w} x ${size.h}. Current page size: ${"%.0f".format(pageSize.first)} x ${"%.0f".format(pageSize.second)}.", Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, color = cs.onSurfaceVariant)
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                TplThumb("Page 1", dt, false, width = 100.dp, onClick = {})
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton({ select(d) }) { Text("Select this page") }
                Spacer(Modifier.width(8.dp))
                Button({ select(d) }) { Text("Select entire template") }
            }
            return@PdFrame
        }
        // ---- top section: Built-in / Custom chips + size button
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(!custom, { custom = false }, { Text("Built-in") })
            Spacer(Modifier.width(8.dp))
            FilterChip(custom, { custom = true }, { Text("Custom") })
            Spacer(Modifier.weight(1f))
            OutlinedButton({ sizeOpen = !sizeOpen }, contentPadding = PaddingValues(horizontal = 12.dp)) {
                Text("Size: ${size.name}"); Spacer(Modifier.width(6.dp)); Ic(R.drawable.nw_expand_up_down, 16.dp)
            }
        }
        if (sizeOpen) PageSizeView(size) { size = it }
        // ---- body
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PD_PAPERS.forEach { c ->
                    Box(Modifier.size(52.dp).clip(CircleShape).background(androidx.compose.ui.graphics.Color(parseColour(c))).border(if (t.bg == c) 3.dp else 1.dp, if (t.bg == c) cs.primary else cs.outlineVariant, CircleShape)
                        .clickable { t = t.copy(bg = c) })
                }
            }
            NwSlider("Density", t.density.toFloat(), 3f..10f) { t = t.copy(density = it.toInt()) }
            NwSlider("Line width", t.lw.toFloat(), 1f..10f) { t = t.copy(lw = it.toInt()) }
            if (t.kind in DATED_KINDS && !custom) NwRow(tplDateLabel(t)) {
                IconButton({ t = tplShift(t, -1) }) { Ic(R.drawable.nw_chevron_left) }
                IconButton({ t = tplShift(t, 1) }) { Ic(R.drawable.nw_chevron_right) }
            }
            NwDivider()
            if (!custom) PD_CATS.forEach { (title, kinds) ->
                val open = title !in collapsed
                Row(Modifier.fillMaxWidth().height(48.dp).clickable { collapsed = if (open) collapsed + title else collapsed - title }, verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    if (t.kind in kinds && t.layer.isEmpty()) Box(Modifier.padding(start = 8.dp).size(6.dp).clip(CircleShape).background(cs.primary))
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.rotate(if (open) 180f else 0f)) { Ic(R.drawable.nw_chevron_down, 20.dp) }
                }
                if (open) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    kinds.forEach { k -> TplThumb(PD_LABELS[k] ?: k, t.copy(kind = k, layer = ""), t.kind == k && t.layer.isEmpty(), onClick = { details = k }) }
                }
            } else {
                if (mine.isEmpty()) Text("No custom templates yet. Import a PDF or image, or save a page as a template from the note menu.", style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                mine.chunked(3).forEach { rowNames ->
                    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        rowNames.forEach { name ->
                            val loaded = remember(name) { CustomTemplates.load(ctx, name) }
                            Box {
                                TplThumb(name, loaded?.copy(layer = "") ?: t.copy(kind = "blank", layer = ""), loaded != null && t.layer == loaded.layer, onClick = { details = "custom:$name" }, onLong = { mineMenu = name })
                                DropdownMenu(mineMenu == name, { mineMenu = null }) {
                                    DropdownMenuItem({ Text("Rename") }, { mineMenu = null; mineRename = name })
                                    DropdownMenuItem({ Text("Delete", color = cs.error) }, { mineMenu = null; CustomTemplates.delete(ctx, name); mine = CustomTemplates.names(ctx) })
                                }
                            }
                        }
                    }
                }
                TemplateImportButton { mine = CustomTemplates.names(ctx) }
            }
        }
        // ---- bottom actions; ponytail: no progress indicator, applying is synchronous
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            Button({ commitSize(); onApply(t, false, canDefault && asDefault) }, Modifier.heightIn(min = 40.dp), shape = RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp, topEnd = 4.dp, bottomEnd = 4.dp)) { Text("Apply to current page") }
            Spacer(Modifier.width(2.dp))
            Box {
                Button({ drop = true }, Modifier.heightIn(min = 40.dp), contentPadding = PaddingValues(horizontal = 12.dp),
                    shape = RoundedCornerShape(topStart = 4.dp, bottomStart = 4.dp, topEnd = 20.dp, bottomEnd = 20.dp)) { Ic(R.drawable.nw_expand_up, 20.dp) }
                DropdownMenu(drop, { drop = false }, Modifier.widthIn(min = 200.dp)) {
                    MenuRow("Apply to all pages") { drop = false; commitSize(); onApply(t, true, canDefault && asDefault) }
                    if (canDefault) Row(Modifier.fillMaxWidth().clickable { asDefault = !asDefault }.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(asDefault, { asDefault = it }); Text("Set as default template", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

/** view_page_size: preview box, preset popup, W / H fields, aspect lock, swap, validation message. */
@Composable
private fun PageSizeView(size: PdSize, onChange: (PdSize) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val w = size.w.toFloatOrNull(); val h = size.h.toFloatOrNull()
    val ok = w != null && h != null && w in 100f..5000f && h in 100f..5000f
    var presets by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(160.dp), contentAlignment = Alignment.Center) {
            val r = if (ok) w!! / h!! else 0.7f
            Box(Modifier.then(if (r >= 1f) Modifier.width(160.dp).aspectRatio(r) else Modifier.height(160.dp).aspectRatio(r)).background(androidx.compose.ui.graphics.Color.White).border(1.dp, cs.outline))
        }
        Box {
            TextButton({ presets = true }) { Text("Choose a preset size", style = MaterialTheme.typography.labelLarge); Spacer(Modifier.width(6.dp)); Ic(R.drawable.nw_expand_up_down, 16.dp) }
            DropdownMenu(presets, { presets = false }, Modifier.widthIn(min = 200.dp)) {
                PD_SIZES.forEach { s -> MenuRow("${s.name}  (${s.w} x ${s.h})", check = s.name == size.name) { presets = false; onChange(s.copy(lock = size.lock)) } }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("W "); PdNum(size.w) { v -> onChange(size.copy(name = "Custom", w = v, h = if (size.lock && w != null && h != null && v.toFloatOrNull() != null) "%.0f".format(v.toFloat() * h / w) else size.h)) }
            Spacer(Modifier.width(8.dp)); Text("H "); PdNum(size.h) { v -> onChange(size.copy(name = "Custom", h = v, w = if (size.lock && w != null && h != null && v.toFloatOrNull() != null) "%.0f".format(v.toFloat() * w / h) else size.w)) }
            IconButton({ onChange(size.copy(lock = !size.lock)) }) { Ic(if (size.lock) R.drawable.nw_link else R.drawable.nw_unlink, 18.dp) }
            IconButton({ onChange(size.copy(name = "Custom", w = size.h, h = size.w)) }) { Ic(R.drawable.nw_exchange, 18.dp) }
        }
        if (!ok) Text("Invalid page size. Each side must be between 100 and 5000. Some aspect ratios might not be supported.", Modifier.widthIn(max = 300.dp),
            style = MaterialTheme.typography.bodySmall, color = cs.error, textAlign = TextAlign.Center)
    }
}

@Composable
private fun PdNum(v: String, onChange: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    BasicTextField(v, { onChange(it.filter(Char::isDigit).take(5)) }, Modifier.width(56.dp).border(1.dp, cs.outline, RoundedCornerShape(8.dp)).padding(horizontal = 6.dp, vertical = 8.dp),
        singleLine = true, textStyle = TextStyle(color = cs.onSurface, textAlign = TextAlign.Center), cursorBrush = SolidColor(cs.primary),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}

// ================================================================ host: add content, page insert, scroll layout, stylus & finger

@Composable
fun PageDialogsHost(canvas: NoteCanvas, store: Store, ref: NoteRef, prefs: Prefs, tplOpen: Boolean, onTplClose: () -> Unit, onPenFlip: () -> Unit) {
    val ctx = LocalContext.current
    if (tplOpen) PageTemplateDialog(canvas.doc.tplFor(canvas.currentPage()), onTplClose, pageSize = pageSizeOf(canvas.doc), onSize = { setPageSize(canvas.doc, it) }) { tpl, all, def ->
        onTplClose()
        val p = canvas.currentPage()
        if (TemplateImport.copyAssets(ctx, tpl, store.assets(ref))) { store.meta(ref)?.let { it.assetsDirty = true }; store.save() }
        val wasDark = canvas.doc.tpl.dark
        if (all) { canvas.doc.ptpl.clear(); canvas.doc.tpl = tpl } else if (tpl == canvas.doc.tpl) canvas.doc.ptpl.remove(p) else canvas.doc.ptpl[p] = tpl
        canvas.onChanged?.invoke(); canvas.refreshPaper()
        if (def) prefs.tpl = tpl
        // white ink vanishes on white paper (and black on black): flip the default pen to match
        if (all && wasDark != tpl.dark && prefs.penColour in listOf("#f2f2f2", "#000000")) { prefs.penColour = if (tpl.dark) "#f2f2f2" else "#000000"; onPenFlip() }
    }
    when (PageDlg.open) {
        "add" -> AddContentDialog(canvas, store, ref) { PageDlg.open = null }
        "scroll" -> ScrollLayoutDialog(canvas, prefs) { PageDlg.open = null }
        "stylus" -> StylusFingerDialog(prefs) { PageDlg.open = null }
    }
}

/** fragment_canvas_add_content: new page / imports, then the insert position. Imports go through [PageInsertDialog]. */
@Composable
private fun AddContentDialog(canvas: NoteCanvas, store: Store, ref: NoteRef, onClose: () -> Unit) {
    val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    var pos by remember { mutableIntStateOf(0) }   // 0 after current, 1 before current, 2 first, 3 last
    var pending by remember { mutableStateOf<List<Element>?>(null) }
    var busy by remember { mutableStateOf(false) }
    val cur = canvas.currentPage()
    fun render(uris: List<Uri>) { if (uris.isNotEmpty()) scope.launch {
        busy = true
        val els = withContext(Dispatchers.IO) { renderInsertPages(ctx, store, ref, uris) }
        busy = false
        if (els.isEmpty()) GlassToast.makeText(ctx, "Couldn't read that file", Toast.LENGTH_SHORT).show() else pending = els
    } }
    val pickPdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u: Uri? -> if (u != null) render(listOf(u)) }
    val pickImgs = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { render(it) }
    val scan = rememberDocScanner { render(listOf(it)) }
    pending?.let { els ->
        PageInsertDialog(canvas, store, ref, els, when (pos) { 0 -> cur; 1 -> cur - 1; 2 -> -1; else -> canvas.doc.pages - 1 }, onCancel = {
            els.forEach { e -> e.file?.let { File(store.assets(ref), it).delete() } }; pending = null
        }) { after ->
            els.indices.forEach { k -> canvas.insertPageAfter(after + k) }
            els.forEachIndexed { k, e -> canvas.addElement(e.copy(y = e.y + (after + 1 + k) * PAGE_H)) }
            canvas.goPage(after + 1); onClose()
        }
        return
    }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        GlassSurface(Modifier.width(320.dp), RoundedCornerShape(28.dp)) {
            Column(Modifier.padding(vertical = 8.dp).verticalScroll(rememberScrollState())) {
                MenuRow("New page", R.drawable.nw_add_page) {
                    val after = when (pos) { 0 -> cur; 1 -> cur - 1; 2 -> -1; else -> canvas.doc.pages - 1 }
                    canvas.insertPageAfter(after); canvas.goPage(after + 1); onClose()
                }
                MenuRow("Import PDF", R.drawable.nw_doc_outline) { pickPdf.launch(arrayOf("application/pdf")) }
                MenuRow("Import images", R.drawable.nw_tool_image) { pickImgs.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                // ponytail: no .notewise parser; page import covers PDF and images only
                MenuRow("Import Notewise file", R.drawable.nw_file_format_notewise) { GlassToast.makeText(ctx, "Notewise files can't be imported yet. Export as PDF first.", Toast.LENGTH_LONG).show() }
                MenuRow("Import more formats", R.drawable.nw_more_formats, "ppt, doc, markdown etc") { GlassToast.makeText(ctx, "Export it as PDF, then use Import PDF.", Toast.LENGTH_LONG).show() }
                MenuRow("Scan", R.drawable.nw_scan) { scan() }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                listOf("After current page", "Before current page", "First page", "Last page").forEachIndexed { i, s -> MenuRow(s, check = pos == i) { pos = i } }
            }
        }
    }
}

/** fragment_page_insert + view_page_insert_item: thumbnails of what will go in, and where. [after] = page index to insert after (-1 = before first). */
@Composable
private fun PageInsertDialog(canvas: NoteCanvas, store: Store, ref: NoteRef, els: List<Element>, after: Int, onCancel: () -> Unit, onInsert: (Int) -> Unit) {
    val pages = canvas.doc.pages
    var mode by remember { mutableIntStateOf(if (after < 0) 0 else if (after >= pages - 1) 1 else 2) }
    var n by remember { mutableIntStateOf((after + 1).coerceIn(1, pages)) }   // "After page: n" (1-based)
    val tooMany = pages + els.size > MAX_PAGES
    PdFrame("Insert ${els.size} page${if (els.size > 1) "s" else ""}", onCancel) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                els.forEachIndexed { i, e ->
                    val bmp by produceState<Bitmap?>(null, e.file) { value = withContext(Dispatchers.IO) { e.file?.let { f -> BitmapFactory.decodeFile(File(store.assets(ref), f).path, BitmapFactory.Options().apply { inSampleSize = 4 }) } } }
                    Box(Modifier.size(80.dp, 130.dp)) {
                        Card(Modifier.fillMaxSize().padding(bottom = 18.dp)) { bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) } }
                        Text("${i + 1}", Modifier.align(Alignment.BottomCenter), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            if (tooMany) Text("Each note can only have a maximum of $MAX_PAGES pages.", Modifier.fillMaxWidth().padding(vertical = 4.dp),   // ponytail: no Upgrade button, Ink has no paid tier
                color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
            Text("Insert pages at", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(mode == 0, { mode = 0 }); Text("Before first page") }
            Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(mode == 1, { mode = 1 }); Text("After last page") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(mode == 2, { mode = 2 }); Text("After page:")
                IconButton({ mode = 2; n = (n - 1).coerceAtLeast(1) }) { Ic(R.drawable.nw_remove, 18.dp) }
                BasicTextField(n.toString(), { v -> v.filter(Char::isDigit).take(4).toIntOrNull()?.let { mode = 2; n = it.coerceIn(1, pages) } },
                    Modifier.width(80.dp).border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp)).padding(8.dp), singleLine = true,
                    textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center), cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                IconButton({ mode = 2; n = (n + 1).coerceAtMost(pages) }) { Ic(R.drawable.nw_plus, 18.dp) }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onCancel) { Text("Cancel") }
                Button({ onInsert(when (mode) { 0 -> -1; 1 -> pages - 1; else -> n - 1 }) }, enabled = !tooMany) { Text("Insert") }
            }
        }
    }
}

/** fragment_page_scroll_layout_settings(+_dialog): direction, page layout, scrollbar side, scope note. */
@Composable
private fun ScrollLayoutDialog(canvas: NoteCanvas, prefs: Prefs, onClose: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    var rev by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") rev
    PdFrame("Scroll and layout", onClose) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            OptionRow("Scrollbar position", when (prefs.scrollbarPos) { "left" -> "Left"; "right" -> "Right"; else -> "Auto" }) { close ->
                listOf("auto" to "Auto", "left" to "Left", "right" to "Right").forEach { (k, s) -> MenuRow(s, check = prefs.scrollbarPos == k) { prefs.scrollbarPos = k; rev++; close() } }   // ponytail: stored only, the canvas draws no scrollbar
            }
            OptionRow("Scroll direction", if (prefs.scrollDir == "horizontal") "Horizontal" else "Vertical") { close ->
                MenuRow("Vertical", R.drawable.nw_vertical_arrows, check = prefs.scrollDir == "vertical") { canvas.setScrollDir(false); rev++; close() }
                MenuRow("Horizontal", R.drawable.nw_horizontal_arrows, check = prefs.scrollDir == "horizontal") { canvas.setScrollDir(true); rev++; close() }
            }
            OptionRow("Page layout", if (prefs.twoPage) "Two page" else "Single page") { close ->
                MenuRow("Single page", R.drawable.nw_single_page, check = !prefs.twoPage) { canvas.setTwoPage(false); rev++; close() }
                MenuRow("Two page", R.drawable.nw_two_page, "Landscape only", check = prefs.twoPage) { canvas.setTwoPage(true); rev++; close() }
            }
            NwDivider()
            Text("Toolbox position", style = MaterialTheme.typography.bodyMedium)
            Text("To move your toolbox, tap the settings button at the end of your toolbar's tool list.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            Text("These settings apply to this note only. For the default, go to app settings.", Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
    }
}

/** Context menu "Stylus & finger" (input selection). */
@Composable
private fun StylusFingerDialog(prefs: Prefs, onClose: () -> Unit) {
    var rev by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") rev
    val fingers = listOf("draw", "scroll", "ignore"); val holds = listOf("off", "erase", "lasso")
    PdFrame("Stylus & finger", onClose) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Text("One finger", Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
            NwSegment(listOf(R.drawable.nw_finger_draw to "Draws", R.drawable.nw_finger_scroll to "Scrolls", R.drawable.nw_finger_ignored to "Ignored"), fingers.indexOf(prefs.fingerMode).coerceAtLeast(0)) { prefs.fingerMode = fingers[it]; rev++ }
            Text("Stylus hold (before writing)", Modifier.padding(top = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.bodyMedium)
            NwSegment(listOf(null to "Nothing", null to "Erase", null to "Lasso"), holds.indexOf(prefs.stylusHold).coerceAtLeast(0)) { prefs.stylusHold = holds[it]; rev++ }
            Spacer(Modifier.height(8.dp))
        }
    }
}

// ================================================================ canvas context menu pieces

/** fragment_canvas_context header: 60 dp thumbnail, title, page count, last modified, created. */
@Composable
fun CanvasContextHeader(store: Store, ref: NoteRef, canvas: NoteCanvas) {
    val cs = MaterialTheme.colorScheme
    val thumb by produceState<Bitmap?>(null, ref) { value = withContext(Dispatchers.IO) { thumbnail(store, ref) } }
    val m = store.meta(ref)
    fun fmt(ms: Long) = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(ms))
    Row(Modifier.fillMaxWidth().height(80.dp).padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
        Card(Modifier.size(60.dp)) { thumb?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } }
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(ref.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, fontWeight = FontWeight.Medium)
            Text("${canvas.doc.pages} page${if (canvas.doc.pages > 1) "s" else ""} · ${ref.folder}", fontSize = 11.sp, color = cs.onSurfaceVariant)
            if (m != null) { Text("Last modified: ${fmt(m.t)}", fontSize = 11.sp, color = cs.onSurfaceVariant); Text("Created at: ${fmt(m.created)}", fontSize = 11.sp, color = cs.onSurfaceVariant) }
        }
    }
}

/** The two context rows Notewise puts between "Change template" and "Settings". */
@Composable
fun CanvasContextRows(onPick: () -> Unit) {
    ListItem({ Text("Scroll and layout") }, leadingContent = { Ic(R.drawable.nw_arrow_up_down) }, modifier = Modifier.clickable { onPick(); PageDlg.open = "scroll" })
    ListItem({ Text("Stylus & finger") }, leadingContent = { Ic(R.drawable.nw_gesture) }, modifier = Modifier.clickable { onPick(); PageDlg.open = "stylus" })
}

/** Per-note page shape (Doc.extra "pageSize" = "w:h"; A4 when unset). Only the ratio matters: exports cut each page to it. */
fun pageSizeOf(d: Doc): Pair<Float, Float> = d.extra.optString("pageSize").split(":").let {
    val w = it.getOrNull(0)?.toFloatOrNull(); val h = it.getOrNull(1)?.toFloatOrNull()
    if (it.size == 2 && w != null && h != null && w > 0 && h > 0) w to h else PAGE_W to PAGE_H
}
fun setPageSize(d: Doc, s: Pair<Float, Float>) { if (s.first / s.second == PAGE_W / PAGE_H) d.extra.remove("pageSize") else d.extra.put("pageSize", "${s.first}:${s.second}") }
