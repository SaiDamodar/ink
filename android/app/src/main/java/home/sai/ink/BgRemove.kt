package home.sai.ink

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import java.io.File

/** Wave 29: image "Remove background" via ML Kit Subject Segmentation. The cut-out is a new PNG beside the original; Element.orig keeps the original file name for "Restore original". */
object BgRemove {
    fun remove(ctx: Context, canvas: NoteCanvas, store: Store, ref: NoteRef, el: Element) {
        val f = el.file ?: return
        val assets = store.assets(ref)
        val src = BitmapFactory.decodeFile(File(assets, f).path)
        if (src == null) { GlassToast.makeText(ctx, "Image file missing", Toast.LENGTH_SHORT).show(); return }
        GlassToast.makeText(ctx, "Removing background...", Toast.LENGTH_SHORT).show()
        val seg = SubjectSegmentation.getClient(SubjectSegmenterOptions.Builder().enableForegroundBitmap().build())
        seg.process(InputImage.fromBitmap(src, 0)).addOnSuccessListener { res ->
            seg.close()
            val fg = res.foregroundBitmap
            if (fg == null) { GlassToast.makeText(ctx, "No subject found", Toast.LENGTH_LONG).show(); return@addOnSuccessListener }
            Thread {
                val name = "bg" + java.lang.Long.toString(System.currentTimeMillis(), 36) + ".png"
                val ok = runCatching { File(assets, name).outputStream().use { fg.compress(Bitmap.CompressFormat.PNG, 100, it) } }.getOrDefault(false)
                canvas.post {
                    if (ok) { store.meta(ref)?.let { it.assetsDirty = true }; store.save(); canvas.updateElement(el.copy(file = name, orig = el.orig ?: f)) }
                    else GlassToast.makeText(ctx, "Couldn't save the cut-out", Toast.LENGTH_LONG).show()
                }
            }.start()
        }.addOnFailureListener {
            seg.close()
            GlassToast.makeText(ctx, "Background removal failed (the model may still be downloading via Google Play services, try again in a minute): ${it.message}", Toast.LENGTH_LONG).show()
        }
    }

    fun restore(canvas: NoteCanvas, el: Element) { el.orig?.let { canvas.updateElement(el.copy(file = it, orig = null)) } }
}
