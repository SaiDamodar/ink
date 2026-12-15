package home.sai.ink

import android.content.Context
import android.view.MotionEvent
import com.miui.penengine.facade.algorithm.JNIPathEstimateInterface
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Xiaomi's on-device pen latency predictor, as Notewise drives it (see NOTEWISE_MAP.md / the
 * report this was built from). Degrades to nothing — NoteCanvas falls back to the existing
 * androidx MotionEventPredictor — on every device except a genuine Xiaomi/HyperOS pen-engine
 * tablet, so every native call is try/catch(Throwable) and gated by [Prediction.available].
 *
 * Reverse-engineered contract of `runModel` (from Notewise's `oi.b` + `pi.e`, decompiled):
 *  - input: 240 floats. Take the last ~180ms of recorded points, resample to 42 points on an
 *    even 4.333ms grid (linear interpolation), then for each of 40 consecutive point-triples
 *    emit 6 floats: dx, dy, d-orientation, d-tilt, d-pressure (all p[i+2]-p[i+1]), and a
 *    Menger-curvature term over the triple.
 *  - output: 26 floats. Indices 0..23 are 12 (dx, dy) pairs, offsets from the last real point
 *    naming up to 12 future points ~1 unit apart. Index 25 is a confidence/reach scalar Notewise
 *    uses (via a device-speed-dependent formula) to decide how many of the 12 pairs to trust;
 *    index 24 is unused here.
 *
 * ponytail: Notewise then runs the 12 raw points through a ~120-line 4x4 Kalman-style resmoother
 * before returning them; that pass is skipped here (the offsets are used as-is) and the
 * confidence->count mapping is a plain linear scale instead of Notewise's speed-warmup formula.
 * If predictions look jittery or overshoot on the Pad 7, that resmoother is the first thing to
 * add back (see pi.e.b() around the `v1_57` matrix block).
 */
private const val RESAMPLE_N = 42
private const val WINDOWS = 40
private const val OUT_LEN = 26
private const val MAX_POINTS = 12
private const val WINDOW_MS = 4.333f

private data class Pt(val x: Float, val y: Float, val t: Long, val pressure: Float, val orientation: Float, val tilt: Float)

object Prediction {
    @Volatile var available = false; private set

    // every NoteCanvas calls init(); the result field is only set once the async load finishes, so without this
    // each canvas opened meanwhile started another native model + its thread pool until pthread_create failed
    private val started = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Async, mirroring Notewise's own background-thread init; safe to call more than once. */
    fun init(ctx: Context) {
        if (available || !started.compareAndSet(false, true)) return
        Thread {
            try {
                JNIPathEstimateInterface.init(ctx.assets, "predict/estimate.hdb", 0, true)
                available = JNIPathEstimateInterface.isEstimateSystemSoEnable()
            } catch (_: Throwable) {
                available = false
            }
            Stats.ctx = ctx.applicationContext
            android.util.Log.i("InkPredict", "init available=$available device=${android.os.Build.DEVICE}")
            Sync.postJson(ctx, "api/diag", org.json.JSONObject().put("predict", "init").put("available", available).put("device", android.os.Build.DEVICE))
        }.start()
    }

    /** Per-stroke predictor: mirrors the record()/predict() shape of androidx's MotionEventPredictor
     *  so wiring it into NoteCanvas is a like-for-like swap. Not thread-safe; one per in-progress stroke. */
    /** How the model behaves on the tablet: posted to api/diag every 300 predictions. */
    internal object Stats {
        var ctx: Context? = null; var calls = 0; var nulls = 0; var pts = 0L; var ns = 0L
        private var sampled = 0
        /** First few raw model outputs, once per launch: proves the bundled engine gives sane numbers on the tablet. */
        fun sample(out: FloatArray?) {
            if (sampled++ >= 3) return
            val c = ctx ?: return
            val o = org.json.JSONObject().put("predict", "raw").put("len", out?.size ?: -1)
            if (out != null && out.size >= 26) o.put("out24", out[24]).put("out25", out[25]).put("first", (0 until 6).joinToString(",") { "%.2f".format(out[it]) })
            android.util.Log.i("InkPredict", o.toString())
            Diag.post(c, o)
        }
        fun add(n: Int, t: Long) {
            calls++; if (n == 0) nulls++; pts += n; ns += t
            if (calls >= 300) { val c = ctx; val o = org.json.JSONObject().put("predict", "stats").put("calls", calls).put("empty", nulls)
                .put("avg_points", pts.toFloat() / calls).put("avg_us", ns / calls / 1000); calls = 0; nulls = 0; pts = 0; ns = 0
                android.util.Log.i("InkPredict", o.toString())
                if (c != null) Diag.post(c, o) }
        }
    }

    class Session {
        private val hist = ArrayDeque<Pt>()
        private var strokeLen = 0f; private var samples = 0
        private val prevDx = FloatArray(MAX_POINTS); private val prevDy = FloatArray(MAX_POINTS)

        fun reset() { hist.clear(); strokeLen = 0f; samples = 0; prevDx.fill(0f); prevDy.fill(0f) }

        fun record(e: MotionEvent, idx: Int) {
            for (h in 0 until e.historySize) hist.addLast(ptFrom(e, idx, h))
            hist.addLast(ptFrom(e, idx, -1))
            samples += e.historySize + 1
            if (hist.size >= 2) { val a = hist[hist.size - 2]; val b = hist.last(); strokeLen += hypot(b.x - a.x, b.y - a.y) }
            while (hist.size > 64) hist.removeFirst()
        }

        private fun ptFrom(e: MotionEvent, idx: Int, h: Int) = if (h < 0) Pt(
            e.getX(idx), e.getY(idx), e.eventTime,
            e.getPressure(idx), e.getOrientation(idx), e.getAxisValue(MotionEvent.AXIS_TILT, idx),
        ) else Pt(
            e.getHistoricalX(idx, h), e.getHistoricalY(idx, h), e.getHistoricalEventTime(h),
            e.getHistoricalPressure(idx, h), e.getHistoricalOrientation(idx, h), e.getHistoricalAxisValue(MotionEvent.AXIS_TILT, idx, h),
        )

        /** Builds a synthetic "future samples" MotionEvent for InProgressStrokesView.addToStroke's
         *  prediction parameter, or null if disabled / too little history / the model declined. */
        fun predict(base: MotionEvent, idx: Int): MotionEvent? {
            if (!Prediction.available || hist.size < 4) return null
            val t0 = System.nanoTime()
            val r = try { predictUnsafe(base, idx) } catch (_: Throwable) { null }
            Stats.add(r?.let { it.historySize + 1 } ?: 0, System.nanoTime() - t0)
            return r
        }

        private fun predictUnsafe(base: MotionEvent, idx: Int): MotionEvent? {
            val resampled = resample(hist) ?: return null
            val features = FloatArray(WINDOWS * 6)
            for (i in 0 until WINDOWS) {
                val p0 = resampled[i]; val p1 = resampled[i + 1]; val p2 = resampled[i + 2]
                val ax = p0.x - p1.x; val ay = p0.y - p1.y   // p0 - p1
                val bx = p2.x - p1.x; val by = p2.y - p1.y   // p2 - p1
                val cx = p2.x - p0.x; val cy = p2.y - p0.y   // p2 - p0
                val cross = 2f * (ax * by - bx * ay)   // decompiled multiplies the cross product by 2.0 before dividing (Menger curvature)
                val curvature = cross / (hypot(ax, ay) * hypot(bx, by) * hypot(cx, cy) + 1e-9f)
                val o = i * 6
                features[o] = p2.x - p1.x; features[o + 1] = p2.y - p1.y
                features[o + 2] = p2.orientation - p1.orientation
                features[o + 3] = p2.tilt - p1.tilt
                features[o + 4] = p2.pressure - p1.pressure
                features[o + 5] = curvature
            }
            val out = JNIPathEstimateInterface.runModel(features, OUT_LEN, 0)
            Stats.sample(out)
            if (out == null) return null
            if (out.size != OUT_LEN) return null
            // Mi Canvas (com.miui.creation 3.0.9, l1Ilili.l1li1ilI1 / bsp...u.f): out[25] is a point COUNT (0..12), not a 0..1
            // confidence — clamping it to 1 made every prediction the full 12 points (~50 ms ahead) and it overshot curves and
            // stroke ends. Their warm-up: ramp with stroke length up to 2 cm (×0.7), then with sample count up to 40.
            val cm = (Stats.ctx?.resources?.displayMetrics?.xdpi ?: 270f).let { if (it > 0f) it else 270f } / 2.54f   // px per cm
            // Mi Canvas ramp kept: a 0.6 cm ramp (1.9.23) predicted 7-10 pts on letters and Sai felt the pen get worse (2026-10-22)
            val warm = if (strokeLen < 2f * cm) strokeLen / (2f * cm) * 0.7f else if (samples < 40) samples / 40f else 1f
            val count = (out[25].coerceAtLeast(0f) * warm).toInt().coerceIn(0, MAX_POINTS)
            if (count == 0) return null
            val last = hist.last()
            // their temporal blend: lean slightly on the previous prediction so the predicted tail doesn't jitter frame to frame.
            // ponytail: fixed 0.1; theirs varies 0.04–0.9 with straightness/speed (bsp...u.b), and they add a Kalman pass after.
            val h = 0.1f
            val avgDt = ((last.t - hist.first().t).toFloat() / (hist.size - 1)).let { if (it.isFinite() && it > 0f) it else 8f }
            val dtMs = avgDt.coerceIn(4f, 16f).roundToInt().toLong().coerceAtLeast(1L)
            val pts = ArrayList<FloatArray>(count)
            val cap = 1.5f * cm; var run = 0f; var px = last.x; var py = last.y   // their 150-unit (0.01 cm) reach cap
            for (i in 0 until count) {
                val dx = prevDx[i] * h + out[2 * i] * (1 - h); val dy = prevDy[i] * h + out[2 * i + 1] * (1 - h)
                prevDx[i] = dx; prevDy[i] = dy
                val x = last.x + dx; val y = last.y + dy
                run += hypot(x - px, y - py); if (run > cap) break
                pts += floatArrayOf(x, y); px = x; py = y
            }
            if (pts.isEmpty()) return null
            return buildEvent(base, idx, pts, dtMs)
        }
    }
}

/** Linear-interpolate `hist` onto 42 points spaced [WINDOW_MS] apart, newest last. Null if there
 *  aren't at least two real points to interpolate between. */
private fun resample(hist: ArrayDeque<Pt>): List<Pt>? {
    if (hist.size < 2) return null
    val src = hist.toList()
    val lastT = src.last().t
    val out = ArrayList<Pt>(RESAMPLE_N)
    var lo = src.size - 2
    for (i in 0 until RESAMPLE_N) {
        val targetT = lastT - (RESAMPLE_N - 1 - i) * WINDOW_MS
        while (lo > 0 && src[lo].t > targetT) lo--
        val a = src[lo]; val b = src[(lo + 1).coerceAtMost(src.size - 1)]
        val span = (b.t - a.t).toFloat()
        val w = if (span > 0f) ((targetT - a.t) / span).coerceIn(0f, 1f) else 0f
        out += Pt(
            a.x + (b.x - a.x) * w, a.y + (b.y - a.y) * w, targetT.toLong(),
            a.pressure + (b.pressure - a.pressure) * w,
            a.orientation + (b.orientation - a.orientation) * w,
            a.tilt + (b.tilt - a.tilt) * w,
        )
    }
    return out
}

private fun buildEvent(base: MotionEvent, idx: Int, pts: List<FloatArray>, dtMs: Long): MotionEvent {
    val props = arrayOf(MotionEvent.PointerProperties().apply { id = base.getPointerId(idx); toolType = base.getToolType(idx) })
    // named basePressure/etc: a bare `pressure` inside the apply{} below would shadow-resolve
    // to PointerCoords' OWN field, silently self-assigning instead of capturing these
    val basePressure = base.getPressure(idx); val baseSize = base.getSize(idx)
    val baseOrientation = base.getOrientation(idx); val baseTilt = base.getAxisValue(MotionEvent.AXIS_TILT, idx)
    fun coords(p: FloatArray) = arrayOf(MotionEvent.PointerCoords().apply {
        x = p[0]; y = p[1]; pressure = basePressure; size = baseSize
        setAxisValue(MotionEvent.AXIS_ORIENTATION, baseOrientation); setAxisValue(MotionEvent.AXIS_TILT, baseTilt)
    })
    var t = base.eventTime
    val ev = MotionEvent.obtain(
        base.downTime, t, MotionEvent.ACTION_MOVE, 1, props, coords(pts[0]),
        base.metaState, base.buttonState, base.xPrecision, base.yPrecision, base.deviceId, base.edgeFlags, base.source, base.flags,
    )
    for (i in 1 until pts.size) { t += dtMs; ev.addBatch(t, coords(pts[i]), base.metaState) }
    return ev
}
