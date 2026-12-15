package home.sai.ink.lg

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/*
 * glass-layer.tsx's droplet machinery for a host that is a glass with `data-glass-drop` children (GlassInput's clear button,
 * GlassSearch's layers): the `drop` spring, the row of `budSprings` (BUD in engine.ts), the pull of the body, the gooey bridge
 * and where each droplet's own element rides. Kept in this file (not in LgGlass) so it merges cleanly with the other
 * phase-2 ports; it plugs into the phase-1 engine through two hooks that already exist: [LgGlass.lensOverride] (wraps the
 * standard lens, then adds the droplets) and [LgGlass.extraStep] (springs on the glass's frame).
 *
 * Both hosts are `swell = false` (a field is a surface), so glass-layer's hover/press growth and the "nod" (nodRef returns at
 * once when !swell) never apply: the lens is the standard one with the body pulled back.
 */

/** What a droplet's own element is told (`--glass-drop-x`, `--glass-drop-size`, `--glass-drop-out`): snapshot state, read in draw blocks. */
class LgRide {
    var dx by mutableFloatStateOf(0f)
    var size by mutableFloatStateOf(1f)
    var out by mutableFloatStateOf(0f)
}

class LgDropletDriver {
    /** `droplet === 'apart'`: the droplet(s) separated from the body. */
    @JvmField var apart = false
    /** 0 = no droplet child, 1 = one droplet at the host's end (GlassInput), more = a row (GlassSearch). Four at most. */
    @JvmField var count = 0
    /** A row's elements: each [element] dp wide and tall, [pitch] dp apart, the last flush with the host's right edge. */
    @JvmField var element = 48f
    @JvmField var pitch = 56f
    /** The host's width in dp for the row's rest places (set from the measured host). */
    @JvmField var hostW = 0f
    @JvmField var hostH = 0f

    private val drop = LgSpring()
    private val buds = Array(4) { LgSpring() }
    @JvmField val ride = Array(4) { LgRide() }
    private var budClock = 0f
    private var closing = 0f
    private var wasStill = false

    private val row get() = count > 1

    // where each droplet rests, from the host's centre, and its radius (glass-layer.tsx `buds`)
    private fun restX(i: Int, w: Float) = w - (count - 1 - i) * pitch - element / 2f - w / 2f
    private fun restY(h: Float) = element / 2f - h / 2f
    private val rest0 get() = restX(0, hostW)

    /** How far the body pulls back for the row: it ends as far before the first droplet as the droplets are from each other. */
    private fun budPull(w: Float): Float {
        if (count < 2) return 0f
        val r = element / 2f
        val b0 = restX(0, w); val b1 = restX(1, w)
        return max(0f, w / 2f - (b0 - r - max(0f, b1 - r - b0 - r)))
    }

    /** glass-layer.tsx `view.step` (the droplet part). True while it moves. */
    fun step(dt: Float, still: Boolean): Boolean {
        if (count == 0) { for (r in ride) { r.dx = 0f; r.size = 1f; r.out = 0f }; return false }
        if (still) {
            drop.x = if (apart) 1f else 0f; drop.v = 0f
            for (b in buds) { b.x = drop.x; b.v = 0f }
            closing = if (drop.x != 0f) 0f else 1f
            updateRide()
            return false
        }
        val isRow = row
        var e = lgStepSpring(drop, if (apart) 1f else 0f, if (isRow) (if (apart) LgSprings.budBody else LgSprings.budIn) else (if (apart) LgSprings.dropletOut else LgSprings.dropletIn), dt)
        // The row: the body pulls back first, then the droplets come out, one a moment after the other.
        budClock = if (isRow && apart) budClock + dt else 0f
        if (isRow) for (i in 0 until min(count, 4)) {
            val out = apart && budClock >= LgBud.wait + (if (i > 0) LgBud.lead + (i - 1) * LgBud.stagger else 0f)
            if (lgStepSpring(buds[i], if (out) 1f else 0f, if (out) LgSprings.budOut else LgSprings.budIn, dt) || (apart && !out)) e = true
        }
        closing = lgClamp(closing + (if (apart) -1f else 1f) * dt * 12f)
        updateRide()
        return e
    }

    private val shape = FloatArray(3) // x, size, out of the droplet last asked for

    /** A row's droplet i: its centre x from the host's centre, its size (x its own) and how far out it is; false while it is not out. */
    private fun budShape(i: Int, w: Float): Boolean {
        val d = min(buds[i].x, 1f + LgBud.overshoot)
        val size = lgLerp(LgBud.seed, 1f, lgSmooth(0f, min(1f, LgBud.grown + i * LgBud.grownStep), d))
        val b0 = restX(0, w); val bx = restX(i, w)
        shape[0] = lgLerp(lgLerp(b0, bx, lgClamp(LgBud.from)), bx, d)
        shape[1] = size
        shape[2] = d
        return d > 0.001f
    }

    /** `ride(i, x - b.x, size, clamp(d))`: tell each droplet's element where it is. */
    private fun updateRide() {
        if (!row || hostW <= 0f) return
        for (i in 0 until min(count, 4)) {
            budShape(i, hostW)
            ride[i].dx = shape[0] - restX(i, hostW); ride[i].size = shape[1]; ride[i].out = lgClamp(shape[2])
        }
    }

    /**
     * The standard lens ([LgGlass.fillLens] with this hook lifted) plus glass-layer.tsx's droplet part of `lens()`. Install as
     * `g.lensOverride = { g, m -> driver.fill(g, m) }`.
     */
    fun fill(g: LgGlass, m: LgLens): Boolean {
        val outer = g.lensOverride
        g.lensOverride = null
        val ok = try { g.fillLens(m) } finally { g.lensOverride = outer }
        if (!ok || count == 0) return ok
        val w = g.w; val h = g.h
        hostW = w; hostH = h
        val isRow = row
        val sh = m.unit * LG_DESIGN_HEIGHT
        val t = lgClamp(drop.x, 0f, if (isRow) 1.2f else 1.06f)
        val pullBy = if (isRow) budPull(w) else 0f
        val pull = if (isRow) pullBy * t else h * (1f + LgLayerConst.DROPLET_GAP) * t
        val hy = m.hy
        // A row's droplets rest inside the host; the canvas keeps room for the furthest one's swing past its place.
        if (isRow) {
            val swing = ceil((restX(count - 1, w) - (w / 2f - pullBy)) * LgBud.overshoot) + 2f
            val have = -m.left
            if (swing > have) { val extra = swing - have; m.left -= extra; m.width += 2f * extra; m.cx += extra }
        }
        m.hx = w / 2f - pull / 2f
        m.bodyX = -pull / 2f
        // (band: undefined with a droplet.)
        m.band = 0f
        if (!isRow) {
            if (t > 0.001f) {
                // The gooey bridge opens as the droplet leaves and closes once it has snapped.
                val bridge = h * 0.34f * lgSmooth(0f, 0.15f, t) * (1f - lgSmooth(0.8f, 1f, t))
                // On its way in, the droplet ends up inside the body's end: the bridge only fills the dip between the two.
                val dip = hypot(hy, pull / 2f) - hy
                m.dropOn = true
                m.dropX = w / 2f - h / 2f
                m.dropR = hy
                m.dropK = lgLerp(bridge, min(bridge, 4f * dip), closing)
            }
            return true
        }
        // A row: the first droplet swells where it belongs, as the body's end passes it; the others leave its far side, small.
        var n = 0
        for (i in 0 until min(count, 4)) {
            if (!budShape(i, w)) continue
            val d = shape[2]
            val soft = sh * LgBud.softness * lgSmooth(0f, 0.15f, d) * (1f - lgSmooth(0.8f, 1f, d))
            m.drops[n * 4] = shape[0]; m.drops[n * 4 + 1] = restY(h)
            m.drops[n * 4 + 2] = (element / 2f) * shape[1]
            // On its way in a droplet is let go of sooner: its bridge would swell the body's end.
            m.drops[n * 4 + 3] = soft * (1f - 0.6f * closing)
            n++
        }
        m.dropCount = n
        return true
    }
}
