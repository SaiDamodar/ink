package home.sai.ink

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Sticker library: filesDir/stickers/<name>/{sticker.json, thumb.png, <image assets>}.
 * sticker.json = {"strokes": [...], "elements": [...]} with everything translated so the content's top-left is (0,0).
 * Insert goes through NoteCanvas.pasteData, so a sticker lands centred on the view as a live selection.
 */
object Stickers {
    private fun root(ctx: Context) = File(ctx.filesDir, "stickers").apply { mkdirs() }
    private fun dir(ctx: Context, name: String) = File(root(ctx), name)
    fun thumb(ctx: Context, name: String) = File(dir(ctx, name), "thumb.png")

    fun names(ctx: Context): List<String> = root(ctx).listFiles { f -> File(f, "sticker.json").exists() }?.map { it.name }?.sorted() ?: emptyList()

    fun save(ctx: Context, name: String, strokes: List<StrokeData>, els: List<Element>, ox: Float, oy: Float, thumb: Bitmap, assets: File?): Boolean = runCatching {
        val d = dir(ctx, name).apply { mkdirs() }
        val sa = JSONArray(); strokes.forEach { s -> sa.put(s.copy(pts = s.pts.map { floatArrayOf(it[0] - ox, it[1] - oy, it[2]) }).toJson()) }
        val ea = JSONArray()
        els.forEach { e ->
            ea.put(e.moved(-ox, -oy).toJson())
            e.file?.let { f -> File(assets ?: return@let, f).takeIf { it.exists() }?.copyTo(File(d, f), overwrite = true) }
        }
        File(d, "sticker.json").writeText(JSONObject().put("strokes", sa).put("elements", ea).toString())
        File(d, "thumb.png").outputStream().use { thumb.compress(Bitmap.CompressFormat.PNG, 100, it) }
        true
    }.getOrDefault(false)

    /** Fresh copies ready for NoteCanvas.pasteData; image assets are copied into the note's [assets] dir as "stk_<file>". */
    fun load(ctx: Context, name: String, assets: File?): Pair<List<StrokeData>, List<Element>>? = runCatching {
        val d = dir(ctx, name); val o = JSONObject(File(d, "sticker.json").readText())
        val sa = o.optJSONArray("strokes") ?: JSONArray(); val ea = o.optJSONArray("elements") ?: JSONArray()
        val els = List(ea.length()) { Element.from(ea.getJSONObject(it)) }.map { e ->
            val f = e.file ?: return@map e
            val src = File(d, f); val out = "stk_$f"
            if (assets != null && src.exists()) { assets.mkdirs(); val dst = File(assets, out); if (!dst.exists()) src.copyTo(dst) }
            e.copy(file = out)
        }
        List(sa.length()) { StrokeData.from(sa.getJSONObject(it)) } to els
    }.getOrNull()

    fun rename(ctx: Context, old: String, new: String) { dir(ctx, old).renameTo(dir(ctx, new)) }
    fun delete(ctx: Context, name: String) { dir(ctx, name).deleteRecursively() }
}

/** Grid of saved stickers; tap inserts, long-press offers rename / delete. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun StickerSheet(onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val ctx = LocalContext.current; val cs = MaterialTheme.colorScheme
    var names by remember { mutableStateOf(Stickers.names(ctx)) }
    var menu by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<String?>(null) }
    renaming?.let { old ->
        AskName("Rename sticker", old, { n -> if (n != old && n in names) "A sticker with that name exists" else null }) { n ->
            renaming = null
            if (n != null && n != old) { Stickers.rename(ctx, old, n); names = Stickers.names(ctx) }
        }
    }
    ModalBottomSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp)) {
            Text("Stickers", style = MaterialTheme.typography.titleLarge)
            if (names.isEmpty()) Text("Lasso something and tap \"Sticker\" to save it here.", color = cs.onSurfaceVariant, modifier = Modifier.padding(vertical = 16.dp))
            else Text("Tap to insert · long-press to rename or delete", color = cs.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp))
            LazyVerticalGrid(GridCells.Fixed(3), Modifier.heightIn(max = 560.dp).padding(bottom = 24.dp),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(14.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(14.dp)) {
                items(names) { name ->
                    val bmp = remember(name) { BitmapFactory.decodeFile(Stickers.thumb(ctx, name).path)?.asImageBitmap() }
                    Box {
                        Column(Modifier.combinedClickable(onClick = { onPick(name) }, onLongClick = { menu = name })) {
                            if (bmp != null) Image(bmp, name, Modifier.fillMaxWidth().aspectRatio(1f).clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)), contentScale = ContentScale.Fit)
                            Text(name, maxLines = 1, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
                        }
                        DropdownMenu(menu == name, { menu = null }) {
                            DropdownMenuItem({ Text("Rename") }, { menu = null; renaming = name })
                            DropdownMenuItem({ Text("Delete", color = cs.error) }, { menu = null; Stickers.delete(ctx, name); names = Stickers.names(ctx) })
                        }
                    }
                }
            }
        }
    }
}
