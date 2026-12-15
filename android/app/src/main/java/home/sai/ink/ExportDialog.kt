package home.sai.ink

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

/**
 * Notewise fragment_canvas_export_dialog: "Select pages" (Select all / Deselect all, page cards, range field),
 * "Export as" (PDF / Image / Notewise + this app's SVG / HTML / Markdown), format options, Cancel / Export.
 * [kind] preselects the format; [onExport] gets the chosen kind ("Share" = image, "Export PDF", "Export SVG", ...),
 * the background flag, and 0-based pages (null = all).
 */
private val FORMATS = listOf("Export PDF" to "PDF", "Share" to "Image", "Notewise" to "Notewise", "Export SVG" to "SVG", "Export HTML" to "HTML", "Export Markdown" to "MD")

@Composable
fun ExportDialog(kind: String, totalPages: Int, currentPage: Int, onDismiss: () -> Unit, thumb: ((Int, Int) -> android.graphics.Bitmap)? = null, onExport: (kind: String, withBg: Boolean, pages: List<Int>?) -> Unit) {
    var fmt by remember { mutableStateOf(kind) }
    var invert by remember { mutableStateOf(false) }
    var invertMedia by remember { mutableStateOf(false) }
    var raster by remember { mutableStateOf(false) }
    var withBg by remember { mutableStateOf(true) }
    var sel by remember { mutableStateOf((0 until totalPages).toSet()) }
    var rangeText by remember { mutableStateOf("") }
    val cs = MaterialTheme.colorScheme
    val rangeBad = rangeText.isNotBlank() && parsePageRange(rangeText, totalPages) == null
    val isPdf = fmt == "Export PDF"; val isImg = fmt == "Share"
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        NwPanel("Export", onDismiss) {
            Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Select pages", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                TextButton({ sel = (0 until totalPages).toSet() }) { Text("Select all") }
                TextButton({ sel = emptySet() }) { Text("Deselect all") }
            }
            LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items((0 until totalPages).toList()) { p ->
                    val on = p in sel
                    OutlinedCard(Modifier.size(80.dp, 130.dp).clickable { sel = if (on) sel - p else sel + p },
                        border = BorderStroke(if (on) 2.dp else 1.dp, if (on) cs.primary else cs.outlineVariant)) {
                        Box(Modifier.fillMaxSize()) {
                            val bmp = remember(p) { thumb?.let { r -> runCatching { r(p, 160).asImageBitmap() }.getOrNull() } }
                            if (bmp != null) androidx.compose.foundation.Image(bmp, null, Modifier.fillMaxSize().padding(2.dp), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
                            Text("${p + 1}", Modifier.align(if (bmp != null) Alignment.BottomStart else Alignment.Center).padding(4.dp), style = MaterialTheme.typography.titleMedium)
                            Box(Modifier.align(Alignment.BottomEnd)) { Ic(if (on) R.drawable.nw_checkbox_checked else R.drawable.nw_checkbox_unchecked, 24.dp, tint = if (on) cs.primary else cs.outline) }
                        }
                    }
                }
            }
            OutlinedTextField(rangeText, { rangeText = it; parsePageRange(it, totalPages)?.let { l -> sel = l.toSet() } }, singleLine = true, isError = rangeBad,
                placeholder = { Text("Enter page range to export, e.g. 2-5, 8") }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            Text("Export as", Modifier.padding(top = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmall)
            val fi = FORMATS.indexOfFirst { it.first == fmt }.coerceAtLeast(0)
            NwToggleGroup(FORMATS.map { null to it.second }, { it == fi }, { fmt = FORMATS[it].first })
            Column(Modifier.padding(top = 8.dp)) {
                if (isImg || isPdf) {
                    // ponytail: PDF page scale / size has no backing (PDF is fixed A4 @72dpi); only image export honours ExportScale
                    NwSlider("Page Scale", ExportScale.v * 100, 50f..200f, 5f, { "${it.toInt()}%" }) { ExportScale.v = it / 100 }
                    NwSwitchRow("Invert color", invert) { invert = it }
                    // ponytail: no separate media layer to invert; Invert color already flips images too
                    NwSwitchRow("Invert media", invertMedia) { invertMedia = it }
                }
                if (isPdf) // ponytail: PDF pages are already raster bitmaps, so this is a no-op
                    NwSwitchRow("Rasterization", raster, "The exported PDF will be rasterized, turning it into a fixed image where text and objects can no longer be selected.") { raster = it }
                if (fmt != "Export Markdown" && fmt != "Notewise") NwSwitchRow("Include paper background", withBg) { withBg = it }
                if (fmt == "Notewise") // ponytail: Notewise's own .notewise format is proprietary; this writes Ink's equivalent archive (note.json + assets), always the whole note
                    Text("Export the whole note in Ink's native archive (note data plus its images and files). Suitable for data backup and moving a note to another device.", style = MaterialTheme.typography.bodyMedium)
            }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onDismiss) { Text("Cancel") }
                Button({
                    Wave23.invert = invert && (isImg || isPdf)
                    onExport(fmt, withBg, if (sel.size == totalPages) null else sel.sorted())
                }, enabled = sel.isNotEmpty() || fmt == "Notewise") { Text("Export") }
            }
        }
    }
}

/** "3-5, 8" (1-based, matching the field the user sees) -> sorted distinct 0-based page indices, clamped to
 *  1..[total]; null on anything that doesn't parse (non-numeric, out-of-range, a reversed span like "5-3"). */
fun parsePageRange(text: String, total: Int): List<Int>? {
    val parts = text.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.isEmpty()) return null
    val pages = sortedSetOf<Int>()
    for (part in parts) {
        val span = part.split("-").map { it.trim() }
        when (span.size) {
            1 -> {
                val n = span[0].toIntOrNull() ?: return null
                if (n !in 1..total) return null
                pages += n - 1
            }
            2 -> {
                val a = span[0].toIntOrNull(); val b = span[1].toIntOrNull()
                if (a == null || b == null || a > b || a !in 1..total || b !in 1..total) return null
                for (n in a..b) pages += n - 1
            }
            else -> return null
        }
    }
    return pages.toList()
}

/** "Notewise" export: Ink's native archive, `<name>.ink.zip` = note.json + assets/<files>. Whole note; shared through the share sheet. */
fun exportNativeArchive(ctx: android.content.Context, canvas: NoteCanvas, store: Store, ref: NoteRef) {
    val f = java.io.File(ctx.cacheDir, "share/${ref.name}.ink.zip").apply { parentFile?.mkdirs() }
    java.util.zip.ZipOutputStream(f.outputStream().buffered()).use { z ->
        z.putNextEntry(java.util.zip.ZipEntry("note.json")); z.write(canvas.doc.toJson().toString().toByteArray()); z.closeEntry()
        store.assets(ref).listFiles()?.filter { it.isFile }?.forEach { a -> z.putNextEntry(java.util.zip.ZipEntry("assets/${a.name}")); a.inputStream().use { it.copyTo(z) }; z.closeEntry() }
    }
    shareFile(ctx, f, "application/zip", ref.name)
}
