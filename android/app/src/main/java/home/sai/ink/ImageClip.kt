package home.sai.ink

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.RectF
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** Non-destructive image crop (Element.clip, element-local 0..1) as a Path in page units for the box (x, y, w, h); null = unknown shape, draw uncropped. */
fun clipPathOf(clip: JSONObject, x: Float, y: Float, w: Float, h: Float): Path? {
    val p = Path()
    when (clip.optString("shape")) {
        "oval" -> p.addOval(RectF(x, y, x + w, y + h), Path.Direction.CW)
        "rect" -> {
            val r = clip.optJSONArray("r") ?: return null
            if (r.length() < 4) return null
            p.addRect(RectF(x + r.getDouble(0).toFloat() * w, y + r.getDouble(1).toFloat() * h, x + r.getDouble(2).toFloat() * w, y + r.getDouble(3).toFloat() * h), Path.Direction.CW)
        }
        "path" -> {
            val a = clip.optJSONArray("pts") ?: return null
            if (a.length() < 3) return null
            for (i in 0 until a.length()) {
                val q = a.getJSONArray(i)
                val px = x + q.getDouble(0).toFloat() * w; val py = y + q.getDouble(1).toFloat() * h
                if (i == 0) p.moveTo(px, py) else p.lineTo(px, py)
            }
            p.close()
        }
        else -> return null
    }
    return p
}

/** Clip JSON for a drag over a box of [size]: a rectangle (bbox of the drag) or a freehand lasso. Null if too short to mean anything. */
private fun clipFromDrag(pts: List<Offset>, size: IntSize, free: Boolean): JSONObject? {
    if (pts.size < 3 || size.width == 0 || size.height == 0) return null
    fun nx(v: Float) = Math.round((v / size.width).coerceIn(0f, 1f) * 1000) / 1000.0
    fun ny(v: Float) = Math.round((v / size.height).coerceIn(0f, 1f) * 1000) / 1000.0
    return if (free) JSONObject().put("shape", "path").put("pts", JSONArray().also { a -> pts.forEach { a.put(JSONArray().put(nx(it.x)).put(ny(it.y))) } })
    else JSONObject().put("shape", "rect").put("r", JSONArray().put(nx(pts.minOf { it.x })).put(ny(pts.minOf { it.y })).put(nx(pts.maxOf { it.x })).put(ny(pts.maxOf { it.y })))
}

/** Draw a rectangle or a freehand lasso over the picture; [onDone] gets the clip JSON, or null on cancel. Oval needs no dialog. */
@Composable
fun CropDialog(file: File, aspect: Float, onDone: (JSONObject?) -> Unit) {
    val bmp = remember(file) { android.graphics.BitmapFactory.decodeFile(file.path)?.asImageBitmap() }
    var free by remember { mutableStateOf(true) }
    val pts = remember { mutableStateListOf<Offset>() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    Dialog({ onDone(null) }) {
        GlassSurface(Modifier, RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!free, { free = false; pts.clear() }, { Text("Rectangle") })
                    FilterChip(free, { free = true; pts.clear() }, { Text("Freeform") })
                }
                Text(if (free) "Draw around the part to keep" else "Drag a box over the part to keep", Modifier.padding(vertical = 6.dp))
                Box(Modifier.fillMaxWidth().heightIn(max = 480.dp).aspectRatio(aspect).onSizeChanged { size = it }
                    .pointerInput(Unit) { detectDragGestures(onDragStart = { pts.clear(); pts.add(it) }, onDrag = { c, _ -> pts.add(c.position) }) }) {
                    bmp?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) }
                    Canvas(Modifier.fillMaxSize()) {
                        if (pts.size > 1) {
                            if (free) drawPath(androidx.compose.ui.graphics.Path().apply { moveTo(pts[0].x, pts[0].y); pts.forEach { lineTo(it.x, it.y) }; close() }, Color(0xFFE5332A), style = Stroke(3f))
                            else drawRect(Color(0xFFE5332A), Offset(minOf(pts.first().x, pts.last().x), minOf(pts.first().y, pts.last().y)),
                                androidx.compose.ui.geometry.Size(kotlin.math.abs(pts.last().x - pts.first().x), kotlin.math.abs(pts.last().y - pts.first().y)), style = Stroke(3f))
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton({ onDone(null) }) { Text("Cancel") }
                    TextButton({ onDone(clipFromDrag(pts.toList(), size, free)) }) { Text("Apply") }
                }
            }
        }
    }
}

internal fun decodeSampled(ctx: android.content.Context, uri: Uri): Bitmap? = try {
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
    var s = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (s * 2) >= 2000) s *= 2
    val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = s }
    ctx.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, opts) }
} catch (_: Exception) { null }

private fun exifDegrees(ctx: android.content.Context, uri: Uri): Float = try {
    ctx.contentResolver.openInputStream(uri)?.use {
        when (android.media.ExifInterface(it).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_NORMAL)) {
            android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
    } ?: 0f
} catch (_: Exception) { 0f }

/** One A4-proportioned page per picked image (portrait or landscape by the picture), fitted and EXIF-rotated, downscaled to ~150 dpi
 *  and JPEG round-tripped to keep the file small. Writes [out]; returns false if nothing decoded. Blocking: call off the main thread. */
fun imagesToPdf(ctx: android.content.Context, uris: List<Uri>, out: File): Boolean {
    val doc = android.graphics.pdf.PdfDocument()
    var n = 0
    for (uri in uris) {
        var bmp: Bitmap = decodeSampled(ctx, uri) ?: continue
        val deg = exifDegrees(ctx, uri)
        if (deg != 0f) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(deg) }, true)
        val land = bmp.width > bmp.height
        val pw = if (land) 842 else 595
        val ph = if (land) 595 else 842
        val fit = minOf(pw.toFloat() / bmp.width, ph.toFloat() / bmp.height)
        val dw = bmp.width * fit
        val dh = bmp.height * fit
        val px = (dw * 2.08f).toInt().coerceAtLeast(1)   // 595pt is about 1240px = 150 dpi
        val py = (dh * 2.08f).toInt().coerceAtLeast(1)
        val small = if (px < bmp.width) Bitmap.createScaledBitmap(bmp, px, py, true) else bmp
        val jpg = java.io.ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 82, it) }.toByteArray()
        val draw = android.graphics.BitmapFactory.decodeByteArray(jpg, 0, jpg.size) ?: small
        n++
        val page = doc.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(pw, ph, n).create())
        page.canvas.drawColor(android.graphics.Color.WHITE)
        val l = (pw - dw) / 2f
        val t = (ph - dh) / 2f
        page.canvas.drawBitmap(draw, null, RectF(l, t, l + dw, t + dh), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        doc.finishPage(page)
    }
    if (n == 0) { doc.close(); return false }
    try { out.outputStream().use { doc.writeTo(it) } } finally { doc.close() }
    return true
}
