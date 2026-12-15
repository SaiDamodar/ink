package home.sai.ink

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Notewise's own hold-to-shape classifier (assets/shapes.tflite, lifted from the Notewise 4.0.4 APK):
 * a 224x224 RGB picture of the stroke in, a uint8 score per shape out. The picture has to look the way
 * it was trained — black ink on white, ~8 px line, the stroke fitted with a 15% margin, aspect kept —
 * which scored 79/80 on tilted hand-drawn shapes on the laptop (scratchpad nw_probe.py).
 */
object ShapeModel {
    val LABELS = listOf("arrow", "rectangle", "parallelogram", "star", "triangle", "oval", "diamond", "pentagon", "hexagon", "curve")
    private const val S = 224
    @Volatile private var interp: Interpreter? = null

    // every NoteCanvas calls init(); the result field is only set once the async load finishes, so without this
    // each canvas opened meanwhile started another native model + its thread pool until pthread_create failed
    private val started = java.util.concurrent.atomic.AtomicBoolean(false)

    fun init(ctx: Context) {
        if (interp != null || !started.compareAndSet(false, true)) return
        Thread {
            try {
                ctx.assets.openFd("shapes.tflite").use { fd ->
                    val map = FileInputStream(fd.fileDescriptor).channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
                    interp = Interpreter(map, Interpreter.Options().setNumThreads(2))
                }
            } catch (_: Throwable) { }   // no model: recognise() falls back to the geometric classifier
        }.start()
    }

    /** (label, confidence 0..1) or null when the model isn't loaded. */
    @Synchronized fun classify(pts: List<FloatArray>): Pair<String, Float>? = try { run(pts) } catch (_: Throwable) { null }

    private fun run(pts: List<FloatArray>): Pair<String, Float>? {
        val m = interp ?: return null
        val minX = pts.minOf { it[0] }; val maxX = pts.maxOf { it[0] }; val minY = pts.minOf { it[1] }; val maxY = pts.maxOf { it[1] }
        val sc = S * 0.7f / maxOf(maxX - minX, maxY - minY, 1f)
        val ox = (S - (maxX - minX) * sc) / 2 - minX * sc; val oy = (S - (maxY - minY) * sc) / 2 - minY * sc
        val bmp = Bitmap.createBitmap(S, S, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply {
            drawColor(Color.WHITE)
            val path = Path(); pts.forEachIndexed { i, p -> val x = p[0] * sc + ox; val y = p[1] * sc + oy; if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
            drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 8f; color = Color.BLACK; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND })
        }
        val px = IntArray(S * S); bmp.getPixels(px, 0, S, 0, 0, S, S); bmp.recycle()
        val input = ByteBuffer.allocateDirect(S * S * 3).order(ByteOrder.nativeOrder())
        for (c in px) { input.put((c shr 16 and 0xff).toByte()); input.put((c shr 8 and 0xff).toByte()); input.put((c and 0xff).toByte()) }
        input.rewind()
        val out = Array(1) { ByteArray(LABELS.size) }
        m.run(input, out)
        val scores = out[0].map { it.toInt() and 0xff }
        val best = scores.indices.maxBy { scores[it] }
        return LABELS[best] to scores[best] / 255f
    }
}
