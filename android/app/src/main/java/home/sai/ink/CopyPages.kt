package home.sai.ink

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File

/** "2, 4-6" -> [1, 3, 4, 5] (0-based, within [pages], ascending, no repeats). */
fun parsePageList(s: String, pages: Int): List<Int> = s.split(',').flatMap { part ->
    val ab = part.trim().split('-').map { it.trim().toIntOrNull() }
    when { ab.size == 1 && ab[0] != null -> listOf(ab[0]!!); ab.size == 2 && ab[0] != null && ab[1] != null -> (ab[0]!!..ab[1]!!).toList(); else -> emptyList() }
}.map { it - 1 }.filter { it in 0 until pages }.distinct().sorted()

/** Appends copies of [pages] (0-based) of [src] to the end of [dst] with their strokes, objects, image files and page template. */
fun copyPagesToNote(store: Store, src: NoteRef, doc: Doc, pages: List<Int>, dst: NoteRef): Boolean {
    if (pages.isEmpty() || src == dst) return false
    val d = store.load(dst)
    if (d.pdf || d.web != null) return false
    val from = store.assets(src); val to = store.assets(dst)
    var files = 0
    pages.forEachIndexed { k, p ->
        val dy = (d.pages + k - p) * PAGE_H
        fun on(y: Float) = (y / PAGE_H).toInt() == p
        doc.strokes.filter { on(it.pts[0][1]) }.forEach { s -> d.strokes += s.copy(pts = s.pts.map { q -> floatArrayOf(q[0], q[1] + dy, q[2]) }) }
        doc.elements.filter { on(it.y) }.forEach { e ->
            d.elements += e.moved(0f, dy)
            e.file?.let { f -> val sf = File(from, f); if (sf.isFile) { to.mkdirs(); sf.copyTo(File(to, f), overwrite = true); files++ } }
        }
        if (!doc.pdf) doc.tplFor(p).let { t -> if (t != d.tpl) d.ptpl[d.pages + k] = t }
    }
    d.pages += pages.size
    store.write(dst, d)
    if (files > 0) { store.meta(dst)?.let { it.assetsDirty = true }; store.save() }
    return true
}

@Composable
fun CopyPagesDialog(store: Store, canvas: NoteCanvas, ref: NoteRef, page: Int, onDone: (String?) -> Unit, initial: String = "${page + 1}") {
    var q by remember { mutableStateOf("") }
    var pages by remember { mutableStateOf(initial) }
    val notes = remember { store.liveNotes().filter { it != ref && !store.pdfFile(it).exists() && !store.isWeb(it) }.sortedByDescending { store.meta(it)?.t ?: 0 } }
    val shown = notes.filter { q.isBlank() || it.path.contains(q, ignoreCase = true) }.take(40)
    val list = parsePageList(pages, canvas.doc.pages)
    AlertDialog(onDismissRequest = { onDone(null) }, title = { Text("Copy pages to another note") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(pages, { pages = it.filter { c -> c.isDigit() || c == ',' || c == '-' || c == ' ' } }, label = { Text("Pages (e.g. 2, 4-6)") }, singleLine = true, isError = list.isEmpty())
            OutlinedTextField(q, { q = it }, label = { Text("Find note") }, singleLine = true)
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(shown, key = { it.id }) { r ->
                    ListItem({ Text(r.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }, supportingContent = { Text(r.folder.ifEmpty { "Home" }, maxLines = 1) },
                        modifier = Modifier.clickable(enabled = list.isNotEmpty()) {
                            onDone(if (copyPagesToNote(store, ref, canvas.doc, list, r)) "Copied ${list.size} page${if (list.size > 1) "s" else ""} to \"${r.name}\"" else "Couldn't copy")
                        })
                }
            }
        } },
        confirmButton = {}, dismissButton = { TextButton({ onDone(null) }) { Text("Cancel") } })
}
