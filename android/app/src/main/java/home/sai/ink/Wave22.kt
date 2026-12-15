package home.sai.ink

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File

/** Table alternating rows (Element.alt), tape patterns (Element.pat), font families (Element.ff), note covers (Doc.cover). */
object Wave22 {
    private val PAL = listOf("#fde68a", "#bbf7d0", "#bfdbfe", "#fbcfe8")
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Odd rows (1, 3, ..) painted with e.alt behind the grid, after the table fill. */
    fun altRows(c: Canvas, e: Element, tbl: org.json.JSONObject) {
        val col = parseColour(e.alt ?: return); paint.style = Paint.Style.FILL; paint.color = (col and 0xFFFFFF) or (0x88 shl 24)
        var y = 0f
        Table.rows(tbl).forEachIndexed { i, f -> val h = f * e.h; if (i % 2 == 1) c.drawRect(e.x, e.y + y, e.x + e.w, e.y + y + h, paint); y += h }
    }

    /** Pattern over tape, clipped to [outline] (the tape's filled shape). Callers skip it while the tape is peeled open. */
    fun tapePattern(c: Canvas, e: Element, outline: Path) {
        val pat = e.pat ?: return
        c.save(); c.clipPath(outline)
        paint.color = 0x88FFFFFF.toInt(); paint.style = Paint.Style.FILL; paint.strokeWidth = 2f
        val g = 14f; val r = RectF(); outline.computeBounds(r, true)
        var y = r.top
        while (y < r.bottom) {
            if (pat == "lines" || pat == "grid") c.drawLine(r.left, y, r.right, y, paint)
            if (pat == "dots") { var x = r.left; while (x < r.right) { c.drawCircle(x, y, 2.5f, paint); x += g } }
            y += g
        }
        if (pat == "grid") { var x = r.left; while (x < r.right) { c.drawLine(x, r.top, x, r.bottom, paint); x += g } }
        c.restore()
    }

    val FONTS = listOf<Pair<String?, String>>(null to "Default", "sans-serif-light" to "Light", "sans-serif-medium" to "Medium", "sans-serif-condensed" to "Condensed",
        "serif" to "Serif", "monospace" to "Mono", "cursive" to "Cursive", "casual" to "Casual", "serif-monospace" to "Typewriter")
    fun face(ff: String?): Typeface? = ff?.let { Typeface.create(it, Typeface.NORMAL) }

    @Composable
    fun TableAlt(el: Element, upd: (Element) -> Unit) {
        AssistChip({ val i = PAL.indexOf(el.alt); upd(el.copy(alt = if (i + 1 < PAL.size) PAL[i + 1] else null)) }, label = { Text(if (el.alt == null) "Alt rows" else "Alt rows *") }, modifier = Modifier.padding(horizontal = 4.dp))
    }

    @Composable
    fun TapePattern(el: Element, upd: (Element) -> Unit) {
        val ps = listOf(null, "dots", "lines", "grid")
        AssistChip({ upd(el.copy(pat = ps[(ps.indexOf(el.pat) + 1) % ps.size])) }, label = { Text("Pattern: ${el.pat ?: "none"}") }, modifier = Modifier.padding(horizontal = 4.dp))
    }

    @Composable
    fun FontPicker(el: Element, upd: (Element) -> Unit) {
        var open by remember { mutableStateOf(false) }
        Box {
            AssistChip({ open = true }, label = { Text("Font: ${FONTS.firstOrNull { it.first == el.ff }?.second ?: "Default"}") }, modifier = Modifier.padding(horizontal = 4.dp))
            if (open) NwFontDialog(el.ff, { upd(el.copy(ff = it)) }) { open = false }
        }
    }

    /** Copies the picked image into the note's assets as a down-scaled cover jpg and returns its file name. */
    fun importCover(ctx: Context, store: Store, ref: NoteRef, uri: Uri): String? = runCatching {
        val src = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: return@runCatching null
        val s = 640f / maxOf(src.width, src.height).coerceAtLeast(1)
        val bmp = if (s < 1f) Bitmap.createScaledBitmap(src, (src.width * s).toInt().coerceAtLeast(1), (src.height * s).toInt().coerceAtLeast(1), true) else src
        val dir = store.assets(ref).apply { mkdirs() }; val name = "cover" + System.currentTimeMillis().toString(36) + ".jpg"
        File(dir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        name
    }.getOrNull()

    /** Grid thumbnail from the note's cover image, or null to fall back to the page render. */
    fun coverThumb(store: Store, r: NoteRef, d: Doc): Bitmap? {
        val f = File(store.assets(r), d.cover ?: return null).takeIf { it.exists() } ?: return null
        val src = BitmapFactory.decodeFile(f.path) ?: return null
        val w = 320; val out = Bitmap.createBitmap(w, w, Bitmap.Config.ARGB_8888); val c = Canvas(out)
        val s = maxOf(w.toFloat() / src.width, w.toFloat() / src.height)
        c.drawBitmap(src, null, RectF((w - src.width * s) / 2, (w - src.height * s) / 2, (w + src.width * s) / 2, (w + src.height * s) / 2), Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }
}
