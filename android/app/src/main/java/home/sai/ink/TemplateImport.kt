package home.sai.ink

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * "Import as template" (Notewise iv.b.onClick): the first page of a PDF, or an image, becomes a full-page image in a
 * custom template's layer. The JPEG lives in filesDir/templates/assets/tpl_*.jpg; a note that uses the template gets a
 * copy in its own assets (copyAssets on apply, fetch as a fallback in NoteCanvas.bitmap) so it renders and syncs.
 */
object TemplateImport {
    private const val PREFIX = "tpl_"
    private fun dir(ctx: Context) = File(ctx.filesDir, "templates/assets").apply { mkdirs() }

    private fun render(ctx: Context, uri: Uri): Bitmap? {
        if (ctx.contentResolver.getType(uri) == "application/pdf") {
            val pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: return null
            pfd.use { PdfRenderer(it).use { r ->
                if (r.pageCount == 0) return null
                r.openPage(0).use { pg ->
                    val w = 1240
                    Bitmap.createBitmap(w, (w.toFloat() * pg.height / pg.width).toInt(), Bitmap.Config.ARGB_8888).also { b ->
                        b.eraseColor(Color.WHITE); pg.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
            } }.let { return it }
        }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        var k = 1; while (maxOf(o.outWidth, o.outHeight) / k > 2400) k *= 2
        return ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = k }) }
    }

    private fun displayName(ctx: Context, uri: Uri): String {
        val raw = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        return (raw ?: "Imported").substringBeforeLast('.').replace(Regex("[^\\w .,()&+-]"), "").trim().take(60).ifEmpty { "Imported" }
    }

    /** Saves the template; returns its name, or null if the file couldn't be read as a PDF / image. */
    fun import(ctx: Context, uri: Uri): String? {
        val bmp = try { render(ctx, uri) } catch (_: Exception) { null } ?: return null
        val file = PREFIX + java.lang.Long.toString(System.currentTimeMillis(), 36) + ".jpg"
        File(dir(ctx), file).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        var w = PAGE_W; var h = PAGE_W * bmp.height / bmp.width
        if (h > PAGE_H) { h = PAGE_H; w = PAGE_H * bmp.width / bmp.height }
        val el = Element(type = "image", x = (PAGE_W - w) / 2, y = 0f, w = w, h = h, file = file)
        val taken = CustomTemplates.names(ctx).toSet()
        val base = displayName(ctx, uri); var name = base; var n = 2
        while (name in taken) name = "$base ${n++}"
        CustomTemplates.save(ctx, name, Tpl(kind = "blank", bg = "#ffffff"), JSONObject().put("strokes", JSONArray()).put("elements", JSONArray().put(el.toJson())))
        return name
    }

    /** Copies any template images the layer refers to into the note's assets dir; true if something was added. */
    fun copyAssets(ctx: Context, tpl: Tpl, dst: File): Boolean {
        if (tpl.layer.isEmpty() || PREFIX !in tpl.layer) return false
        val els = runCatching { JSONObject(tpl.layer).optJSONArray("elements") }.getOrNull() ?: return false
        var any = false
        for (i in 0 until els.length()) any = fetch(ctx, els.getJSONObject(i).optString("file"), dst) != null || any
        return any
    }

    /** The note-assets copy of a template image, made from the template store if it isn't there yet. */
    fun fetch(ctx: Context, file: String, dst: File): File? {
        if (!file.startsWith(PREFIX) || '/' in file) return null
        val out = File(dst, file); if (out.exists()) return null
        val src = File(dir(ctx), file); if (!src.exists()) return null
        dst.mkdirs(); src.copyTo(out); return out
    }
}

/** Button for the template sheet: pick a PDF / image, it lands in "My templates". */
@Composable
fun TemplateImportButton(onDone: () -> Unit) {
    val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val name = withContext(Dispatchers.IO) { TemplateImport.import(ctx, uri) }
            GlassToast.makeText(ctx, if (name != null) "Saved template \"$name\"" else "Couldn't read that file", android.widget.Toast.LENGTH_SHORT).show()
            onDone()
        }
    }
    TextButton({ pick.launch(arrayOf("application/pdf", "image/*")) }) { Text("Import PDF / image as template") }
}
