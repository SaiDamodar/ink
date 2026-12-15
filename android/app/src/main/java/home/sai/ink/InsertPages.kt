package home.sai.ink

import android.graphics.Bitmap
import android.net.Uri
import java.io.File

/** Renders each picked PDF page / image to a JPEG asset of [r] and returns one full-page image Element per page, all at page 0 (caller offsets y).
 *  Blocking: call off the main thread. Unreadable or encrypted files are skipped. */
fun renderInsertPages(ctx: android.content.Context, store: Store, r: NoteRef, uris: List<Uri>): List<Element> {
    val dir = store.assets(r).apply { mkdirs() }
    val stamp = java.lang.Long.toString(System.currentTimeMillis(), 36)
    val out = ArrayList<Element>()
    fun add(bmp: Bitmap) {
        val id = "ins$stamp${out.size}"
        File(dir, "$id.jpg").outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        val fit = minOf(PAGE_W / bmp.width, PAGE_H / bmp.height)
        val w = bmp.width * fit; val h = bmp.height * fit
        out += Element(id = id, type = "image", x = (PAGE_W - w) / 2, y = (PAGE_H - h) / 2, w = w, h = h, file = "$id.jpg")
    }
    for (uri in uris) {
        if (ctx.contentResolver.getType(uri) == "application/pdf") {
            try {
                ctx.contentResolver.openFileDescriptor(uri, "r")?.use { fd ->
                    android.graphics.pdf.PdfRenderer(fd).use { pr ->
                        for (i in 0 until pr.pageCount) pr.openPage(i).use { pg ->
                            val s = 1400f / pg.width
                            val b = Bitmap.createBitmap(1400, (pg.height * s).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also { it.eraseColor(android.graphics.Color.WHITE) }
                            pg.render(b, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            add(b)
                        }
                    }
                }
            } catch (_: Exception) { }   // encrypted / corrupt: skip this file
        } else decodeSampled(ctx, uri)?.let { add(it) }
    }
    if (out.isNotEmpty()) { store.meta(r)?.let { it.assetsDirty = true }; store.save() }
    return out
}
