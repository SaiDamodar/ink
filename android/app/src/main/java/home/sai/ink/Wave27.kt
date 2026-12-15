package home.sai.ink

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.io.File

/** Wave 27: note duplicate, name-clash numbering, storage stats, table corner radius + grid shadow. */
object Wave27 {
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** `name`, or `name 2`, `name 3`… when a live note of that name already exists in `folder`. */
    fun unique(store: Store, folder: String, name: String): String {
        fun taken(n: String) = store.meta(NoteRef(folder, n))?.deleted == false
        if (!taken(name)) return name
        var i = 2; while (taken("$name $i")) i++
        return "$name $i"
    }

    /** Copies the note (json, pdf, assets) to a fresh name in the same folder; it syncs as a new note. */
    @Synchronized fun duplicate(ctx: Context, store: Store, r: NoteRef): NoteRef {
        val nr = NoteRef(r.folder, unique(store, r.folder, r.name + " copy"))
        val hadPdf = store.pdfFile(r).exists()
        if (hadPdf) store.pdfFile(r).copyTo(store.pdfFile(nr), overwrite = true)
        if (pdfPwFile(store.pdfFile(r)).exists()) pdfPwFile(store.pdfFile(r)).copyTo(pdfPwFile(store.pdfFile(nr)), overwrite = true)
        if (store.assets(r).exists()) store.assets(r).copyRecursively(store.assets(nr), overwrite = true)
        store.write(nr, store.load(r))
        store.meta(nr)?.let { it.pdfDirty = hadPdf; it.assetsDirty = store.assets(nr).exists() }
        store.save(); store.changed(); InkApp.syncSoon(ctx)
        return nr
    }

    private fun size(f: File): Long = if (f.isFile) f.length() else f.listFiles()?.sumOf { size(it) } ?: 0L
    private fun fmt(b: Long) = if (b >= 1 shl 20) "%.1f MB".format(b / 1048576.0) else "${b / 1024} KB"

    @Composable
    fun StorageRow(ctx: Context, store: Store) {
        val s by produceState("Calculating…") {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { "Notes ${fmt(size(store.root))} · Cache ${fmt(size(ctx.cacheDir))}" }
        }
        ListItem({ Text("Storage used") }, supportingContent = { Text(s) }, colors = ListItemDefaults.colors(containerColor = Color.Transparent))
    }

    private fun round(e: Element) = minOf(e.rad, e.w / 2, e.h / 2)

    /** Table fill and alternate rows, clipped to the rounded outline when the table has a corner radius. */
    fun tableFill(c: Canvas, e: Element, p: Paint, tbl: org.json.JSONObject) {
        val r = round(e); c.save()
        if (r > 0f) c.clipPath(Path().apply { addRoundRect(RectF(e.x, e.y, e.x + e.w, e.y + e.h), r, r, Path.Direction.CW) })
        Wave21.tableFill(c, e, p); Wave22.altRows(c, e, tbl); c.restore()
    }

    /** Grid lines (optionally shadowed); with a radius the outer edges are replaced by a rounded-rect stroke. */
    fun tableGrid(c: Canvas, e: Element, tbl: org.json.JSONObject, p: Paint) {
        val r = round(e); val eps = 0.5f
        val segs = Table.gridSegments(tbl, e.w, e.h).filter { s ->
            r <= 0f || !((s[0] < eps && s[2] < eps) || (s[0] > e.w - eps && s[2] > e.w - eps) || (s[1] < eps && s[3] < eps) || (s[1] > e.h - eps && s[3] > e.h - eps))
        }
        fun draw(dx: Float, dy: Float, paint: Paint) {
            for (s in segs) c.drawLine(e.x + s[0] + dx, e.y + s[1] + dy, e.x + s[2] + dx, e.y + s[3] + dy, paint)
            if (r > 0f) c.drawRoundRect(RectF(e.x + dx, e.y + dy, e.x + e.w + dx, e.y + e.h + dy), r, r, paint)
        }
        if (e.sh) {
            shadowPaint.style = Paint.Style.STROKE; shadowPaint.strokeWidth = p.strokeWidth; shadowPaint.color = 0x55000000
            draw(1.5f, 2.5f, shadowPaint)
        }
        draw(0f, 0f, p)
    }

    @Composable
    fun TableLook(el: Element, upd: (Element) -> Unit) {
        val rs = listOf(0f, 8f, 16f, 28f)
        AssistChip({ upd(el.copy(rad = rs[(rs.indexOfFirst { it >= el.rad } + 1) % rs.size])) }, label = { Text("Corners ${el.rad.toInt()}") }, modifier = Modifier.padding(horizontal = 4.dp))
        AssistChip({ upd(el.copy(sh = !el.sh)) }, label = { Text(if (el.sh) "Shadow *" else "Shadow") }, modifier = Modifier.padding(horizontal = 4.dp))
    }
}
