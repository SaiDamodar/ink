package home.sai.ink

import android.content.Context
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Draws [sel] (0-based page indices) of [canvas] onto [pdf] as A4 pages numbered from [firstNo]. Shared by exportPdf and bulk export. */
fun appendPdfPages(pdf: PdfDocument, canvas: NoteCanvas, sel: List<Int>, withBg: Boolean, firstNo: Int, invert: Boolean = false) {
    val (sw, sh) = pageSizeOf(canvas.doc); val ph = Math.round(595 * sh / sw)   // the note's page shape (page size presets); A4 by default
    sel.forEachIndexed { i, p ->
        val pg = pdf.startPage(PdfDocument.PageInfo.Builder(595, ph, firstNo + i).create())
        val bmp = canvas.renderPage(p, 1654, withBg)
        // the sheet keeps its shape inside the chosen page: scaled to fit, centred, paper colour around it
        val k = minOf(595f / PAGE_W, ph / PAGE_H); val dw = PAGE_W * k; val dh = PAGE_H * k
        if (dw < 594f || dh < ph - 1f) pg.canvas.drawColor(if (bmp.width > 0) bmp.getPixel(2, 2) else android.graphics.Color.WHITE)
        pg.canvas.drawBitmap(bmp, null, android.graphics.RectF((595 - dw) / 2, (ph - dh) / 2, (595 + dw) / 2, (ph + dh) / 2), (if (invert) Wave23.invertPaint else null) ?: Paint(Paint.FILTER_BITMAP_FLAG))
        bmp.recycle()
        pdf.finishPage(pg)
    }
}

/** Bulk export dialog: [notes] in selection order -> one combined PDF or a ZIP of per-note PDFs, then the same share sheet single export uses. */
@Composable
fun BulkExportDialog(store: Store, prefs: Prefs, notes: List<NoteRef>, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var zip by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var done by remember { mutableIntStateOf(0) }
    AlertDialog(onDismissRequest = { if (!running) onDismiss() }, title = { Text("Export ${notes.size} notes") },
        text = {
            Column {
                Row {
                    FilterChip(!zip, { if (!running) zip = false }, label = { Text("One PDF") }, modifier = Modifier.padding(end = 6.dp))
                    FilterChip(zip, { if (!running) zip = true }, label = { Text("ZIP of PDFs") })
                }
                if (running) {
                    Text("Exporting $done / ${notes.size}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
                    LinearProgressIndicator({ done / notes.size.toFloat() }, Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = { TextButton({
            running = true; done = 0
            scope.launch {
                try {
                    val f = bulkExport(ctx, store, prefs, notes, zip) { done = it }
                    if (f == null) GlassToast.makeText(ctx, "Nothing to export (locked or web notes are skipped)", Toast.LENGTH_LONG).show()
                    else shareFile(ctx, f, if (zip) "application/zip" else "application/pdf", f.nameWithoutExtension)
                    onDismiss()
                } catch (e: Exception) {
                    GlassToast.makeText(ctx, "Export failed: ${e.message}", Toast.LENGTH_LONG).show(); running = false
                }
            }
        }, enabled = !running) { Text("Export") } },
        dismissButton = { TextButton(onDismiss, enabled = !running) { Text("Cancel") } })
}

/** Renders each note through a headless NoteCanvas (created on Main, rendered on Default) with the same page code as exportPdf.
 *  Locked and web notes are skipped. Returns the file in cacheDir/share, or null if nothing was exportable. */
suspend fun bulkExport(ctx: Context, store: Store, prefs: Prefs, notes: List<NoteRef>, zip: Boolean, onProgress: (Int) -> Unit): File? {
    val out = File(ctx.cacheDir, "share/Ink export ${System.currentTimeMillis()}.${if (zip) "zip" else "pdf"}").apply { parentFile?.mkdirs() }
    val combined = if (zip) null else PdfDocument()
    val zos = if (zip) ZipOutputStream(out.outputStream().buffered()) else null
    var pageNo = 1; var exported = 0
    val names = HashSet<String>()
    try {
        notes.forEachIndexed { idx, r ->
            val doc = withContext(Dispatchers.IO) { if (store.meta(r)?.locked == true) null else store.load(r) }
            if (doc != null && doc.web == null) {
                val pdfF = store.pdfFile(r).takeIf { doc.pdf && it.exists() }
                val canvas = withContext(Dispatchers.Main) { NoteCanvas(ctx, prefs).also { it.load(doc, pdfF) } }
                val all = (0 until doc.pages).toList()
                withContext(Dispatchers.Default) {
                    if (combined != null) { appendPdfPages(combined, canvas, all, true, pageNo); pageNo += all.size }
                    else {
                        val one = PdfDocument(); appendPdfPages(one, canvas, all, true, 1)
                        val bytes = ByteArrayOutputStream().also { one.writeTo(it); one.close() }.toByteArray()
                        val base = r.name.replace('/', '_')
                        var n = base; var k = 2
                        while (!names.add(n)) n = "$base (${k++})"
                        zos!!.putNextEntry(ZipEntry("$n.pdf")); zos.write(bytes); zos.closeEntry()
                    }
                }
                exported++
            }
            onProgress(idx + 1)
        }
        if (combined != null && exported > 0) withContext(Dispatchers.IO) { out.outputStream().use { combined.writeTo(it) } }
    } finally { combined?.close(); zos?.close() }
    if (exported == 0) { out.delete(); return null }
    return out
}

/** Blank PDF of [pages] pages, A4 (595x842pt) or US Letter (612x792pt), written to [f]. */
fun blankPdf(f: File, letter: Boolean, pages: Int) {
    val pdf = PdfDocument()
    for (i in 1..pages) pdf.finishPage(pdf.startPage(PdfDocument.PageInfo.Builder(if (letter) 612 else 595, if (letter) 792 else 842, i).create()))
    f.outputStream().use { pdf.writeTo(it) }; pdf.close()
}

@Composable
fun BlankPdfDialog(onDismiss: () -> Unit, onCreate: (letter: Boolean, pages: Int) -> Unit) {
    var letter by remember { mutableStateOf(false) }
    var pages by remember { mutableIntStateOf(1) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Blank PDF") },
        text = {
            Column {
                Row {
                    FilterChip(!letter, { letter = false }, label = { Text("A4") }, modifier = Modifier.padding(end = 6.dp))
                    FilterChip(letter, { letter = true }, label = { Text("Letter") })
                }
                Text("Pages: $pages", modifier = Modifier.padding(top = 12.dp))
                Slider(pages.toFloat(), { pages = it.toInt().coerceIn(1, 50) }, valueRange = 1f..50f, steps = 48)
            }
        },
        confirmButton = { TextButton({ onCreate(letter, pages) }) { Text("Create") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}
