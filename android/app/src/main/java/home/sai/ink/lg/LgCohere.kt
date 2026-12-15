package home.sai.ink.lg

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * engine.ts COHESION (`measure`, `nearValues`, `cohere`): buttons near each other melt into one body. A glass `a` takes the
 * (up to four) buttons of its root within the bridge's reach, nearest first, as the uNear* uniforms of the shader. Works on
 * each glass's last filled [LgGlass.lens]; allocation free.
 */
object LgCohere {
    private val gap = FloatArray(LgUniforms.NEAR)
    private val kk = FloatArray(LgUniforms.NEAR)
    private val jn = FloatArray(LgUniforms.NEAR)
    private val who = arrayOfNulls<LgGlass>(LgUniforms.NEAR)
    private val after = BooleanArray(LgUniforms.NEAR)

    /** engine.ts `measure`: the body on screen (window dp), set on the glass. g = 1 (the glass is never scaled here). */
    fun measure(v: LgGlass): Boolean {
        val m = v.lens
        if (!v.lensReady || m.width < 2f || m.height < 2f) return false
        val radius = max(0f, min(m.radius, min(m.hx - 0.5f, m.hy - 0.5f)))
        val band = if (m.refractionOn) m.band * m.unit else 0f
        v.mX = v.screenX + v.pullX + m.bodyX
        v.mY = v.screenY + v.pullY
        v.mHx = max(m.hx, 0.5f * m.unit); v.mHy = max(m.hy, 0.5f * m.unit)
        v.mR = radius
        v.mFr = min(max(radius, band), max(0f, min(m.hx, m.hy) - 0.5f))
        v.mRest = LG_DESIGN_HEIGHT * m.unit
        v.mDu = m.unit
        return true
    }

    /** Fills `a.lens.near` from the other buttons of [buttons]; sets nearCount. */
    fun update(a: LgGlass, buttons: List<LgGlass>) {
        val am = a.lens
        am.nearCount = 0
        if (!LgCohesion.on || !a.swell || !measure(a)) return
        var found = 0
        var aIndex = -1
        for (i in buttons.indices) if (buttons[i] === a) { aIndex = i; break }
        for (i in buttons.indices) {
            val b = buttons[i]
            if (b === a || !b.swell || !measure(b)) continue
            val soft = LgCohesion.softness(min(a.mRest, b.mRest))
            if (soft <= 0f) continue
            val gp = max(abs(b.mX - a.mX) - a.mHx - b.mHx, abs(b.mY - a.mY) - a.mHy - b.mHy)
            // The bridge eases in as they near each other: none at `soft` apart, all of it at half that.
            val k = soft * (1f - lgSmooth(0.5f, 1f, gp / soft))
            if (k > 0.05f) {
                // Joined from the moment the bridge forms (half of `soft` apart), fully once it has some body.
                val join = (1f - lgSmooth(soft / 4f, soft / 2f, gp)) * lgClamp(LgCohesion.light)
                // insertion into the nearest-first list of NEAR
                var pos = found
                while (pos > 0 && gap[pos - 1] > gp) pos--
                if (pos >= LgUniforms.NEAR) continue
                val last = min(found, LgUniforms.NEAR - 1)
                var j = last
                while (j > pos) { gap[j] = gap[j - 1]; kk[j] = kk[j - 1]; jn[j] = jn[j - 1]; who[j] = who[j - 1]; after[j] = after[j - 1]; j-- }
                gap[pos] = gp; kk[pos] = k; jn[pos] = join; who[pos] = b; after[pos] = i > aIndex
                if (found < LgUniforms.NEAR) found++
            }
        }
        for (i in 0 until found) nearValues(a, who[i]!!, kk[i], jn[i], after[i], am.near, i * LgUniforms.NEAR_VALUES)
        am.nearCount = found
        for (i in 0 until found) who[i] = null
    }

    /** What glass `a` takes for its neighbour `b` (see uNear* in the shader), in a's design units, at bridge softness `k` (dp). */
    private fun nearValues(a: LgGlass, b: LgGlass, k: Float, join: Float, over: Boolean, out: FloatArray, at0: Int) {
        var at = at0
        val to = 1f / a.mDu
        val m = b.lens
        val width = if (m.hasBorder) max(0f, m.borderWidth) else 0f
        val line = if (m.hasBorder) m.border else m.color
        fun put(x: Float) { out[at++] = x }
        put((b.mX - a.screenX - a.pullX) * to); put((b.mY - a.screenY - a.pullY) * to); put(b.mHx * to); put(b.mHy * to)
        put(b.mR * to); put(b.mFr * to); put(max(k * to, 1e-3f)); put(max(m.bevel, 2f) * b.mDu * to)
        put(m.color[0]); put(m.color[1]); put(m.color[2]); put(if (m.refractionOn) lgClamp(m.frost) else 0f)
        put(line[0]); put(line[1]); put(line[2]); put(if (width > 0f) lgClamp(m.borderAlpha) else 0f)
        put((if (m.refractionOn) m.refract else 0f) * b.mDu * to); put(if (m.refractionOn) 1f else 0f); put(width * to); put(m.aim)
        put(m.shadow * m.strength); put(m.shadowSoftness * b.mDu * to); put(m.shadowOffset * b.mDu * to); put(b.mDu * to)
        // mirrorShapeOf(b): how far into the glass the mirrored band goes, how far the rim looks, how soft the picture is.
        val reached = if (m.reflectionOn) lgClamp(m.reflectionHeight * LgMirror.reach, LgMirror.reachMin, max(LgMirror.reachMin, LgMirror.reachMax)) else 0f
        val deep = max(0.01f, LgMirror.depth) * max(1f, min(min(m.hx, m.hy), if (reached > 0f) reached else Float.POSITIVE_INFINITY))
        val bMirror = LgUniforms.mirrorAmount(m)
        val aMirror = LgUniforms.mirrorAmount(a.lens)
        put(deep * to); put((if (bMirror > 0f && m.reflectionOn) reached else 0f) * to); put(max(0f, LgMirror.soft) * reached * to); put(if (aMirror > 0f) bMirror / aMirror else 0f)
        // Its flash (GLOW), where it is on screen.
        if (m.glowOn) { put((b.mX + m.glowX - a.screenX - a.pullX) * to); put((b.mY + m.glowY - a.screenY - a.pullY) * to); put(m.glowR * to); put(max(0f, m.glowAmount)) }
        else { put(0f); put(0f); put(1f); put(0f) }
        // Its light of a press (LIGHT).
        if (m.lightWhite > 0f) { put((b.mX + m.lightX - a.screenX - a.pullX) * to); put((b.mY + m.lightY - a.screenY - a.pullY) * to); put(m.lightSpan * to); put(m.lightWhite) }
        else { put(0f); put(0f); put(1f); put(0f) }
        // Glass later in paint order lies over glass before it.
        put(if (over) 1f else 0f); put(join)
    }
}
