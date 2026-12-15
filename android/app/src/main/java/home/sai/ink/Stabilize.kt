package home.sai.ink

import kotlin.math.max

/**
 * Pen stabilisation slider (NOTEWISE_MAP.md F7): Jetpack Ink's InProgressStrokesView runs Google's
 * ink-stroke-modeler internally with fixed defaults and no public knobs, so this runs the same
 * damped mass-spring position model as a POST-stroke pass over the finished points instead of
 * live, ~50 lines of it, exactly as F7 says to.
 *
 * spring_mass = (30 + 10*L^2) / 32400, drag = 72 - 0.36*L^2, L = level 0..10 (F7's traced values;
 * L=0 is close to stock, L=10 is ~94x the spring mass and half the drag — heavy, deliberate lag).
 */
object Stabilize {
    /** pts: (x, y, pressure) in recording order; elapsedMs: matching per-point elapsed time
     *  (StrokeInput.elapsedTimeMillis) used as the integrator's real step size. Endpoints are
     *  pinned to the original first/last point so a stabilised stroke still starts/ends exactly
     *  where the pen went down/up. */
    fun smooth(pts: List<FloatArray>, elapsedMs: LongArray, level: Int): List<FloatArray> {
        if (level <= 0 || pts.size < 3) return pts
        val l = level.coerceIn(0, 10).toFloat()
        val springMass = (30f + 10f * l * l) / 32400f
        val drag = 72f - 0.36f * l * l
        val out = ArrayList<FloatArray>(pts.size)
        out += pts[0]
        var px = pts[0][0]; var py = pts[0][1]
        var vx = 0f; var vy = 0f
        for (i in 1 until pts.size) {
            // clamp dt: a pen pause mid-stroke shouldn't fling the spring across the gap
            val dt = (elapsedMs[i] - elapsedMs[i - 1]).coerceIn(1L, 34L) / 1000f
            val tx = pts[i][0]; val ty = pts[i][1]
            vx += (springMass * (tx - px) - drag * vx) * dt
            vy += (springMass * (ty - py) - drag * vy) * dt
            px += vx * dt; py += vy * dt
            out += floatArrayOf(px, py, pts[i][2])
        }
        // blend the last few points back onto the true endpoint so it's pinned, not just close
        val last = pts[pts.size - 1]
        val tailFrom = max(0, out.size - 4)
        val span = out.size - tailFrom
        for (i in tailFrom until out.size) {
            val t = (i - tailFrom + 1).toFloat() / span
            val cur = out[i]
            out[i] = floatArrayOf(cur[0] + (last[0] - cur[0]) * t, cur[1] + (last[1] - cur[1]) * t, cur[2])
        }
        return out
    }
}
