package home.sai.ink

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import com.xiaomi.android.bsp.ui.pen.algorithm.jni.JNICreationInterface
import java.nio.ByteBuffer

/**
 * Mi Canvas's one-stroke shape recogniser (bsp…algorithm.y.c, com.miui.creation 3.0.9). In: the stroke's points plus an
 * ALPHA_8 picture of it (longer side 224 px, stroke scaled to 221, 2 px round antialiased line). Out: [modelId, …params];
 * modelId maps to a ShapeResultType through [TYPES] (decoded from y.b). Params: closed shapes = vertex x,y pairs (first not
 * repeated), ellipse = cx, cy, rx, ry, rotation°, line/arrows = endpoints, in the same coordinates as the input.
 */
object MiShape {
    @Volatile private var handle = 0L
    @Volatile var version: String? = null; private set

    /** model id → Mi Canvas ShapeResultType (y.b; 201 = miuix EaseStyleDef.PERLIN, 701 = TransitionType.TYPE_FROM). */
    private val TYPES = mapOf(0 to 0, 1 to 1, 5 to 2, 1002 to 3, 1003 to 3, 10 to 301, 1001 to 301, 11 to 304, 701 to 4, 6 to 400, 601 to 400,
        13 to 5, 1301 to 6, 8 to 7, 801 to 7, 802 to 7, 2 to 8, 201 to 8, 7 to 9, 9 to 901, 4 to 10, 3 to 11, 15 to 1110, 16 to 1101,
        17 to 1111, 14 to 12, 18 to 1210, 19 to 1201, 20 to 1211, 22 to 13, 12 to 14, 21 to 15)

    // a native crash can't be caught: a marker file spans each native call, and finding it at the next launch means the
    // recogniser killed the app — it then stays off for good (Ink's own classifier takes over) and diag says so
    private var marker: java.io.File? = null
    private var appCtx: Context? = null; private var logged = 0

    // every NoteCanvas calls init(); the result field is only set once the async load finishes, so without this
    // each canvas opened meanwhile started another native model + its thread pool until pthread_create failed
    private val started = java.util.concurrent.atomic.AtomicBoolean(false)

    fun init(ctx: Context) {
        if (handle != 0L || !started.compareAndSet(false, true)) return
        val m = java.io.File(ctx.filesDir, "mishape.inflight"); marker = m; appCtx = ctx.applicationContext
        val dead = java.io.File(ctx.filesDir, "mishape.disabled")
        if (m.exists()) { m.renameTo(dead) }
        if (dead.exists()) { Diag.post(ctx, org.json.JSONObject().put("mishape", "disabled_after_crash")); return }
        Thread {
            try {
                m.writeText("init")
                handle = JNICreationInterface.nativeOneStrokeModelInit(0, ctx.assets, null)
                version = JNICreationInterface.nativeGetOneVersion()
            } catch (_: Throwable) { handle = 0L }
            m.delete()
            Sync.postJson(ctx, "api/diag", org.json.JSONObject().put("mishape", "init").put("ok", handle != 0L).put("version", version ?: ""))
        }.start()
    }

    /** (ShapeResultType, params) or null when unavailable / unrecognised. */
    @Synchronized fun recognize(pts: List<FloatArray>): Pair<Int, FloatArray>? {
        val h = handle; if (h == 0L || pts.size < 2) return null
        return try {
            val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
            for (p in pts) if (xs.isEmpty() || p[0] != xs.last() || p[1] != ys.last()) { xs += p[0]; ys += p[1] }
            val minX = xs.min(); val maxX = xs.max(); val minY = ys.min(); val maxY = ys.max()
            val sc = 221f / maxOf(maxX - minX, maxY - minY, 2f)
            var w = ((maxX - minX) * sc).toInt() + 3; var hh = ((maxY - minY) * sc).toInt() + 3
            if (w > hh) w = 224 else hh = 224
            val bmp = Bitmap.createBitmap(w, hh, Bitmap.Config.ALPHA_8)
            val path = Path(); for (i in xs.indices) { val x = (xs[i] - minX) * sc; val y = (ys[i] - minY) * sc; if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
            Canvas(bmp).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = Paint.Style.STROKE; strokeWidth = 2f
                strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND })
            val buf = ByteBuffer.allocate(bmp.byteCount); bmp.copyPixelsToBuffer(buf); bmp.recycle()
            marker?.writeText("recognize")
            val out = try { JNICreationInterface.nativeRecognizeOne(xs.toFloatArray(), ys.toFloatArray(), buf.array(), w, hh, h) } finally { marker?.delete() } ?: return null
            val type = TYPES[out[0].toInt()] ?: 0
            if (logged++ < 8) appCtx?.let { c -> val o = org.json.JSONObject().put("mishape", "result").put("model", out[0].toInt()).put("type", type)
                .put("vals", out.drop(1).take(12).joinToString(",") { "%.0f".format(it) }).put("bbox", "%.0f,%.0f,%.0f,%.0f".format(minX, minY, maxX, maxY))
                Diag.post(c, o) }
            if (type == 0) null else type to out.copyOfRange(1, out.size)
        } catch (_: Throwable) { null }
    }
}
