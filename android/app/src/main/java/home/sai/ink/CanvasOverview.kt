package home.sai.ink

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

/**
 * Notewise's canvas overview dialog (fragment_canvas_overview_dialog + view_canvas_overview_dialog_header +
 * view_canvas_overview_page_thumbnail + popup_canvas_overview_* + fragment_canvas_outline). Header: filter dropdown
 * (All pages / Bookmark / Outline), add, select toggle, undo-redo menu, outline filter (outline tab only), close.
 * Select mode shows the bottom edit bar (Delete, Duplicate, Move to, Copy to, Export, Cancel).
 */
@Composable
fun PagesSheet(canvas: NoteCanvas, current: Int, ref: NoteRef, prefs: Prefs, store: Store, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var rev by remember { mutableIntStateOf(0) }           // bump after any page edit to re-render thumbnails
    var tab by remember { mutableStateOf("all") }          // all | bookmark | outline
    var selecting by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf(setOf<Int>()) }
    var deleting by remember { mutableStateOf<List<Int>?>(null) }
    var clearing by remember { mutableStateOf<Int?>(null) }
    var tplFor by remember { mutableStateOf<Int?>(null) }
    var copyFor by remember { mutableStateOf<List<Int>?>(null) }
    var moveFor by remember { mutableStateOf<List<Int>?>(null) }
    var addingOutlineFor by remember { mutableStateOf<Int?>(null) }
    var insertAfter by remember { mutableStateOf(-1) }
    fun insertUris(uris: List<Uri>) {
        val after = insertAfter; insertAfter = -1
        if (after >= 0 && uris.isNotEmpty()) scope.launch {
            val els = withContext(Dispatchers.IO) { renderInsertPages(ctx, store, ref, uris) }
            els.indices.forEach { k -> canvas.insertPageAfter(after + k) }
            els.forEachIndexed { k, e -> canvas.addElement(e.copy(y = e.y + (after + 1 + k) * PAGE_H)) }
            rev++
        }
    }
    val pickInsert = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { insertUris(it) }
    val scanInsert = rememberDocScanner { insertUris(listOf(it)) }
    remember { pageThumbs.evictAll() }   // fresh dialog = the doc may have changed since last time
    val pages = canvas.doc.pages
    fun toast(m: String) = GlassToast.makeText(ctx, m, android.widget.Toast.LENGTH_SHORT).show()
    // Outline tab, PDF note: fetch the PDF's own TOC once and merge it (pdf=true entries) with the user's own.
    LaunchedEffect(tab, canvas.doc.pdf) {
        if (tab == "outline" && canvas.doc.pdf && canvas.doc.outline.none { it.pdf }) {
            try {
                val api = Api(prefs.server)
                val a = JSONArray(withContext(Dispatchers.IO) { api.json("GET", "api/outline?" + api.q(ref.folder, ref.name)) })
                val fetched = List(a.length()) { i -> a.getJSONObject(i).let { OutlineEntry(it.optString("title"), it.optInt("page").let { pp -> canvas.doc.pmap?.indexOf(pp)?.takeIf { i -> i >= 0 } ?: pp }, it.optInt("level"), true) } }
                if (fetched.isNotEmpty()) { canvas.doc.outline = (fetched + canvas.doc.outline.filter { !it.pdf }).toMutableList(); canvas.onChanged?.invoke(); rev++ }
            } catch (_: Exception) { }
        }
    }
    fun endSelect() { selecting = false; picked = emptySet() }

    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        val paneShape = RoundedCornerShape(28.dp)
        Box(Modifier.fillMaxWidth(0.94f).widthIn(max = 720.dp).fillMaxHeight(0.88f).shadow(12.dp, paneShape, clip = false).glass(paneShape, tint = cs.surfaceContainerHigh, alpha = GlassStyle.POPUP_ALPHA)) {
            Column(Modifier.fillMaxSize()) {
                // ---- header: tabs for the view, one icon group for the page actions, close
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    GlassTabs(listOf(GlassTab("all", "All pages"), GlassTab("bookmark", "Bookmarks"), GlassTab("outline", "Outline")), tab, { tab = it; if (it == "outline") endSelect() }, itemWidth = 96.dp)
                    Spacer(Modifier.weight(1f))
                    GlassButtonGroup("Page actions", tint = Color.White, alpha = 0.08f) {
                        GlassGroupItem(R.drawable.nw_plus, "Add page", { canvas.addPage(); rev++ })
                        if (tab != "outline") GlassGroupItem(R.drawable.nw_select, "Select pages", { if (selecting) endSelect() else selecting = true }, on = selecting)
                        GlassGroupItem(R.drawable.nw_undo, "Undo", { canvas.undo(); rev++ })
                        GlassGroupItem(R.drawable.nw_redo, "Redo", { canvas.redo(); rev++ })
                        if (tab == "outline") Box {
                            var of by remember { mutableStateOf(false) }
                            GlassGroupItem(R.drawable.nw_filter, "Filter outline", { of = true })
                            DropdownMenu(of, { of = false }, Modifier.widthIn(min = 200.dp)) {
                                listOf("Show all", "Show pdf outline only", "Show Notewise outline only").forEachIndexed { i, l ->
                                    DropdownMenuItem({ Text(l) }, { outlineFilter = i; of = false }, trailingIcon = { if (outlineFilter == i) Ic(R.drawable.nw_check, 18.dp) })
                                }
                            }
                        }
                    }
                    GlassIconButton(R.drawable.nw_cross, "Close", onDismiss, Modifier.padding(start = 8.dp))
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.10f)))
                // ---- content
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (tab == "outline") OutlineList(canvas, current, rev) { canvas.goPage(it); onDismiss() }
                    else {
                        val shown = (0 until pages).filter { tab != "bookmark" || it in canvas.doc.marks }
                        if (shown.isEmpty()) Text("No bookmarks found", Modifier.align(Alignment.Center), fontSize = 15.sp, color = cs.onSurfaceVariant)
                        val gridState = rememberLazyGridState()
                        var dragIndex by remember { mutableStateOf<Int?>(null) }
                        var dragOffset by remember { mutableStateOf(Offset.Zero) }
                        var hoverIndex by remember { mutableStateOf<Int?>(null) }
                        LazyVerticalGrid(GridCells.Adaptive(110.dp), Modifier.fillMaxSize().padding(horizontal = 12.dp), state = gridState,
                            contentPadding = PaddingValues(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            itemsIndexed(shown, key = { _, p -> "$p:$rev" }) { idx, p ->
                                var bmp by remember(p, rev) { mutableStateOf<Bitmap?>(null) }
                                LaunchedEffect(p, rev) { bmp = withContext(Dispatchers.Default) { canvas.renderPage(p, 280) } }
                                val marked = p in canvas.doc.marks
                                val dragging = dragIndex == idx
                                val isPicked = p in picked
                                Column(Modifier.height(160.dp).zIndex(if (dragging) 1f else 0f)
                                    .graphicsLayer { if (dragging) { translationX = dragOffset.x; translationY = dragOffset.y; scaleX = 1.08f; scaleY = 1.08f; shadowElevation = 12f } },
                                    horizontalAlignment = Alignment.CenterHorizontally) {
                                    Box(Modifier.height(130.dp).aspectRatio(1 / 1.414f).clip(RoundedCornerShape(12.dp))
                                        .border(if (dragging || hoverIndex == idx || p == current || isPicked) 3.dp else 1.dp,
                                            if (hoverIndex == idx && !dragging) cs.secondary else if (p == current || isPicked) cs.primary else cs.outlineVariant, RoundedCornerShape(12.dp))
                                        .clickable { if (selecting) picked = if (isPicked) picked - p else picked + p else { canvas.goPage(p); onDismiss() } }
                                        .pointerInput(p, shown, selecting) {
                                            if (selecting) return@pointerInput
                                            detectDragGesturesAfterLongPress(
                                                onDragStart = { dragIndex = idx; dragOffset = Offset.Zero; hoverIndex = idx },
                                                onDragCancel = { dragIndex = null; hoverIndex = null; dragOffset = Offset.Zero },
                                                onDragEnd = {
                                                    val from = dragIndex; val to = hoverIndex
                                                    dragIndex = null; hoverIndex = null; dragOffset = Offset.Zero
                                                    if (from != null && to != null && from != to) {
                                                        var cur = shown[from]; val target = shown[to]
                                                        while (cur != target) { val step = if (target > cur) cur + 1 else cur - 1; canvas.movePage(cur, step); cur = step }
                                                        rev++
                                                    }
                                                },
                                            ) { change, amount ->
                                                change.consume(); dragOffset += amount
                                                val info = gridState.layoutInfo.visibleItemsInfo.find { it.index == idx } ?: return@detectDragGesturesAfterLongPress
                                                val center = Offset((info.offset.x + info.size.width / 2f) + dragOffset.x, (info.offset.y + info.size.height / 2f) + dragOffset.y)
                                                hoverIndex = gridState.layoutInfo.visibleItemsInfo.minByOrNull { o ->
                                                    val c = Offset(o.offset.x + o.size.width / 2f, o.offset.y + o.size.height / 2f); (c - center).getDistanceSquared()
                                                }?.index
                                            }
                                        }) {
                                        bmp?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                                        if (selecting) Box(Modifier.align(Alignment.BottomEnd).padding(4.dp).size(24.dp).clip(CircleShape)
                                            .background(if (isPicked) cs.primary else cs.surface.copy(alpha = 0.85f))
                                            .border(2.dp, if (isPicked) cs.primary else cs.outline, CircleShape), contentAlignment = Alignment.Center) {
                                            if (isPicked) Ic(R.drawable.nw_check, 16.dp, cs.onPrimary) }
                                        Box(Modifier.align(Alignment.TopEnd).size(30.dp).clickable { canvas.toggleMark(p); rev++ }, contentAlignment = Alignment.Center) {
                                            Ic(if (marked) R.drawable.nw_bookmark else R.drawable.nw_bookmark_inactive, 22.dp, if (marked) cs.primary else cs.onSurfaceVariant) }
                                    }
                                    Box {
                                        var menu by remember { mutableStateOf(false) }
                                        Row(Modifier.height(30.dp).clip(RoundedCornerShape(8.dp)).clickable { menu = true }, verticalAlignment = Alignment.CenterVertically) {
                                            Spacer(Modifier.width(20.dp))
                                            Text("${p + 1}", style = MaterialTheme.typography.labelLarge, color = if (p == current) cs.primary else Color.Unspecified)
                                            Ic(R.drawable.nw_expand_down, 20.dp)
                                        }
                                        DropdownMenu(menu, { menu = false }, Modifier.widthIn(min = 200.dp)) {
                                            MenuRow("Add to outline", R.drawable.nw_outline) { addingOutlineFor = p; menu = false }
                                            MenuRow("Duplicate", R.drawable.nw_duplicate) { canvas.duplicatePage(p); rev++; menu = false }
                                            MenuRow("Rotate left", R.drawable.nw_rotate_left) { canvas.rotatePage(p, false); rev++; menu = false }
                                            MenuRow("Rotate right", R.drawable.nw_rotate_right) { canvas.rotatePage(p, true); rev++; menu = false }
                                            if (pages > 1) MenuRow("Delete", R.drawable.nw_trash) { deleting = listOf(p); menu = false }
                                            // Kept from the pre-Notewise sheet (not in popup_canvas_overview_thumbnail_context.xml) so no feature is lost.
                                            Box(Modifier.padding(vertical = 4.dp).fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.10f)))
                                            MenuRow("Insert blank page after", R.drawable.nw_add_page) { canvas.insertPageAfter(p); rev++; menu = false }
                                            MenuRow("Insert blank page before", R.drawable.nw_add_page) { canvas.insertPageBefore(p); rev++; menu = false }
                                            if (!canvas.doc.pdf) MenuRow("Insert pages from…", R.drawable.nw_import) { insertAfter = p; menu = false; pickInsert.launch(arrayOf("application/pdf", "image/*")) }
                                            if (!canvas.doc.pdf) MenuRow("Insert scanned pages", R.drawable.nw_scan) { insertAfter = p; menu = false; scanInsert() }
                                            if (canvas.doc.pdfPage(p) < 0) MenuRow(if (p in canvas.doc.ptpl) "Page template (custom)…" else "Page template…", R.drawable.nw_template) { tplFor = p; menu = false }
                                            if (p in canvas.doc.ptpl) MenuRow("Use note template", R.drawable.nw_template) { canvas.doc.ptpl.remove(p); canvas.onChanged?.invoke(); canvas.refreshPaper(); rev++; menu = false }
                                            MenuRow("Clear page", R.drawable.nw_mop) { clearing = p; menu = false }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                // ---- bottom edit bar (select mode)
                if (selecting) {
                    val sel = picked.sorted()
                    Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                        val on = sel.isNotEmpty()
                        GlassButtonGroup("Selected pages", tint = Color.White, alpha = 0.08f) {
                            GlassGroupItem(R.drawable.nw_trash, "Delete", { deleting = sel }, enabled = on && sel.size < pages)
                            GlassGroupItem(R.drawable.nw_duplicate, "Duplicate", { sel.asReversed().forEach { canvas.duplicatePage(it) }; endSelect(); rev++ }, enabled = on)
                            GlassGroupItem(R.drawable.nw_next, "Move to", { moveFor = sel }, enabled = on)
                            GlassGroupItem(R.drawable.nw_copy, "Copy to", { copyFor = sel }, enabled = on)
                            GlassGroupItem(R.drawable.nw_export, "Export", { exportPdf(ctx, canvas, ref, true, sel) }, enabled = on)
                            GlassGroupSeparator()
                            GlassGroupItem(R.drawable.nw_cross, "Cancel selection", { endSelect() })
                        }
                    }
                }
            }
        }
    }
    tplFor?.let { PageTplSheet(canvas, it) { tplFor = null; rev++ } }
    copyFor?.let { sel -> CopyPagesDialog(store, canvas, ref, sel.first(), { msg -> copyFor = null; endSelect(); msg?.let { toast(it) } }, initial = sel.joinToString(",") { "${it + 1}" }) }
    moveFor?.let { sel -> MoveToDialog(sel.size, pages) { after -> moveFor = null; if (after != null) { moveSelectedPages(canvas, sel, after); endSelect(); rev++ } } }
    deleting?.let { sel -> Confirm(if (sel.size == 1) "Delete page ${sel[0] + 1}?" else "Delete ${sel.size} pages?", "Delete") { ok ->
        deleting = null; if (ok) { sel.sortedDescending().forEach { canvas.deletePage(it) }; endSelect(); rev++ } } }
    clearing?.let { p -> ConfirmSlide("Clear page ${p + 1}?", "Slide to clear page", "This removes all writing and objects on it.") { ok -> clearing = null; if (ok) { canvas.clearPage(p); rev++ } } }
    addingOutlineFor?.let { p -> AskOutlineTitle { title -> addingOutlineFor = null
        if (title != null) { canvas.doc.outline.add(OutlineEntry(title, p, 0)); canvas.onChanged?.invoke(); rev++ } } }
}

/** RowButtonForMenu: icon + label, 200 dp min width (set on the menu). */
@Composable
private fun MenuRow(text: String, icon: Int, tint: Color = Color.Unspecified, onClick: () -> Unit) =
    DropdownMenuItem({ Text(text, color = tint) }, onClick, leadingIcon = { Ic(icon, tint = if (tint == Color.Unspecified) LocalContentColor.current else tint) })

/** "Move to": drop the selected pages (keeping their order) right after page [after] (0 = to the top). */
@Composable
private fun MoveToDialog(count: Int, pages: Int, onDone: (Int?) -> Unit) {
    var v by remember { mutableStateOf("") }
    val n = v.toIntOrNull()?.takeIf { it in 0..pages }
    AlertDialog(onDismissRequest = { onDone(null) }, title = { Text("Move $count page${if (count > 1) "s" else ""} to") },
        text = { OutlinedTextField(v, { if (it.length <= 4 && it.all(Char::isDigit)) v = it }, singleLine = true, isError = n == null && v.isNotEmpty(),
            label = { Text("After page (0 = top, max $pages)") }) },
        confirmButton = { TextButton({ onDone(n) }, enabled = n != null) { Text("Move") } },
        dismissButton = { TextButton({ onDone(null) }) { Text("Cancel") } })
}

/** Reorders so [sel] (0-based) sit, in order, right after original page [after] (1-based count, 0 = top).
 *  ponytail: bubbles via adjacent movePage swaps (each one undoable, O(n^2) remaps) — fine for a handful of pages. */
private fun moveSelectedPages(canvas: NoteCanvas, sel: List<Int>, after: Int) {
    val all = (0 until canvas.doc.pages).toList()
    val rest = all.filter { it !in sel }
    val at = all.filter { it < after }.count { it !in sel }
    val order = rest.take(at) + sel + rest.drop(at)
    val cur = all.toMutableList()
    order.forEachIndexed { i, pg ->
        var j = cur.indexOf(pg)
        while (j > i) { canvas.movePage(j, j - 1); cur.add(j - 1, cur.removeAt(j)); j-- }
    }
}

@Composable
fun AskOutlineTitle(initial: String = "", onDone: (String?) -> Unit) {
    var tv by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(initial, androidx.compose.ui.text.TextRange(0, initial.length))) }
    val v = tv.text; val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (initial.isNotEmpty()) focus.requestFocus() }
    AlertDialog(onDismissRequest = { onDone(null) }, title = { Text(if (initial.isEmpty()) "Add to outline" else "Rename") },
        text = { OutlinedTextField(tv, { if (it.text.length <= 100) tv = it }, Modifier.focusRequester(focus), singleLine = true, label = { Text("Title") }) },
        confirmButton = { TextButton({ v.trim().let { if (it.isNotEmpty()) onDone(it) } }) { Text(if (initial.isEmpty()) "Add" else "Save") } },
        dismissButton = { TextButton({ onDone(null) }) { Text("Cancel") } })
}

/** In-memory page thumbnails for the outline list, keyed "stamp:page". */
private val pageThumbs = object : android.util.LruCache<String, Bitmap>(8 * 1024 * 1024) { override fun sizeOf(k: String, v: Bitmap) = v.byteCount }

/** Outline drag-and-drop: moves entry [i] with its subtree [hops] siblings down (up if negative), then shifts its level by [dLevel]
 *  (clamped to 0..previous entry's level + 1). Returns false when nothing changed or the block holds read-only PDF entries. */
private fun moveOutlineEntry(list: MutableList<OutlineEntry>, i: Int, hops: Int, dLevel: Int): Boolean {
    if (i !in list.indices) return false
    val lvl = list[i].level
    var j = i + 1; while (j < list.size && list[j].level > lvl) j++
    val block = list.subList(i, j).toList()
    if (block.any { it.pdf } || (hops == 0 && dLevel == 0)) return false
    val orig = list.toList()
    repeat(j - i) { list.removeAt(i) }
    var at = i
    repeat(kotlin.math.abs(hops)) {
        if (hops > 0) {
            if (at < list.size && list[at].level == lvl) { at++; while (at < list.size && list[at].level > lvl) at++ }
        } else {
            var k = at - 1; while (k >= 0 && list[k].level > lvl) k--
            if (k >= 0 && list[k].level == lvl) at = k
        }
    }
    val maxLvl = if (at == 0) 0 else list[at - 1].level + 1
    val delta = (lvl + dLevel).coerceIn(0, maxLvl) - lvl
    list.addAll(at, block.map { it.copy(level = it.level + delta) })
    return list != orig
}

/** fragment_canvas_outline + view_canvas_outline_item: 60 dp rows (expand, 50 dp thumbnail, title + "From PDF", page number, ⋯ rename/delete). */
@Composable
private fun OutlineList(canvas: NoteCanvas, current: Int, stamp: Int, onJump: (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    var rev by remember { mutableIntStateOf(0) }
    var collapsed by remember { mutableStateOf(setOf<Int>()) }
    var renaming by remember { mutableStateOf<Int?>(null) }
    val list = canvas.doc.outline
    val filt = outlineFilter
    var dragI by remember { mutableIntStateOf(-1) }; var dragX by remember { mutableFloatStateOf(0f) }; var dragY by remember { mutableFloatStateOf(0f) }
    var rowH by remember { mutableIntStateOf(1) }
    val dens = LocalContext.current.resources.displayMetrics.density
    if (list.isEmpty()) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("No outline found", color = cs.onSurfaceVariant) }; return }
    fun hasChildren(i: Int) = i + 1 < list.size && list[i + 1].level > list[i].level
    val currentIdx = list.indices.filter { list[it].page <= current }.maxByOrNull { list[it].page }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        var hideBelow = Int.MAX_VALUE
        for (i in list.indices) {
            val e = list[i]
            if ((filt == 1 && !e.pdf) || (filt == 2 && e.pdf)) continue
            if (e.level >= hideBelow) continue else hideBelow = Int.MAX_VALUE
            if (i in collapsed) hideBelow = e.level
            key(i, rev) {
                val onCurrent = i == currentIdx
                Row(Modifier.fillMaxWidth().height(60.dp).zIndex(if (dragI == i) 1f else 0f).graphicsLayer { if (dragI == i) { translationX = dragX; translationY = dragY } }
                    .onGloballyPositioned { rowH = it.size.height.coerceAtLeast(1) }
                    .background(if (dragI == i) cs.surfaceVariant else if (onCurrent) cs.primaryContainer else Color.Transparent)
                    .clickable { onJump(e.page) }
                    .then(if (e.pdf) Modifier else Modifier.pointerInput(i, rev) {   // long-press-drag: vertical = reorder among siblings, horizontal = indent/outdent
                        detectDragGesturesAfterLongPress(
                            onDragStart = { dragI = i; dragX = 0f; dragY = 0f },
                            onDrag = { c, d -> c.consume(); dragX += d.x; dragY += d.y },
                            onDragEnd = {
                                if (moveOutlineEntry(list, i, Math.round(dragY / rowH), Math.round(dragX / (20f * dens)))) { canvas.onChanged?.invoke(); rev++ }
                                dragI = -1 },
                            onDragCancel = { dragI = -1 })
                    }).padding(start = (e.level * 20 + 4).dp), verticalAlignment = Alignment.CenterVertically) {
                    if (hasChildren(i)) IconButton({ collapsed = if (i in collapsed) collapsed - i else collapsed + i }, Modifier.size(40.dp)) {
                        Box(Modifier.rotate(if (i in collapsed) -90f else 0f)) { Ic(R.drawable.nw_expand_down, 20.dp) }
                    } else Spacer(Modifier.size(40.dp))
                    val tp = e.page.coerceIn(0, canvas.doc.pages - 1)
                    var thumb by remember(tp, stamp) { mutableStateOf(pageThumbs.get("$stamp:$tp")) }
                    LaunchedEffect(tp, stamp) {
                        if (thumb == null) thumb = withContext(Dispatchers.Default) { canvas.renderPage(tp, 96) }.also { pageThumbs.put("$stamp:$tp", it) }
                    }
                    Box(Modifier.padding(horizontal = 6.dp).height(50.dp).aspectRatio(1 / 1.414f).clip(RoundedCornerShape(4.dp)).border(1.dp, cs.outlineVariant, RoundedCornerShape(4.dp))) {
                        thumb?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                        Text(e.title, style = MaterialTheme.typography.titleSmall, color = if (onCurrent) cs.primary else Color.Unspecified, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (e.pdf) Text("From PDF", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    }
                    Text("${e.page + 1}", Modifier.width(50.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge)
                    if (e.pdf) Spacer(Modifier.size(48.dp)) else Box {
                        var menu by remember { mutableStateOf(false) }
                        IconButton({ menu = true }) { Ic(R.drawable.nw_ellipsis) }
                        DropdownMenu(menu, { menu = false }, Modifier.widthIn(min = 200.dp)) {
                            MenuRow("Rename", R.drawable.nw_edit) { renaming = i; menu = false }
                            MenuRow("Delete", R.drawable.nw_trash, cs.error) { list.removeAt(i); canvas.onChanged?.invoke(); rev++; menu = false }
                        }
                    }
                }
            }
        }
    }
    renaming?.let { i -> AskOutlineTitle(list[i].title) { title -> renaming = null; if (title != null) { list[i] = list[i].copy(title = title); canvas.onChanged?.invoke(); rev++ } } }
}
