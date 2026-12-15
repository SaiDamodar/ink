package home.sai.ink

import android.graphics.RectF
import kotlin.math.abs

/**
 * Notewise F9/F11 (NOTEWISE_MAP.md): while moving a selection, snap its left/centre/right and
 * top/middle/bottom lines to other objects' same lines and to the page centre lines, within a
 * small screen-distance threshold. Independent on each axis (an X snap and a Y snap can both land
 * at once, like a normal design-tool guide system).
 */
object Snap {
    class Result(val frame: Frame, val guides: List<FloatArray>)   // guide = [x1, y1, x2, y2] in page units

    /**
     * [others] = axis-aligned boxes of everything else on the page (elements + strokes), already
     * excluding the selection itself. [pageTop]/[pageBot] bound the page the frame is currently on,
     * used to extend a page-centre guide line the full height/width of the page.
     */
    fun compute(f: Frame, others: List<RectF>, pageTop: Float, pageBot: Float, thWorld: Float, pageGuides: Boolean = true, shapeFrame: Boolean = false): Result {
        var mySides = floatArrayOf(f.cx - f.w / 2, f.cx, f.cx + f.w / 2)      // left, centre, right
        var myLines = floatArrayOf(f.cy - f.h / 2, f.cy, f.cy + f.h / 2)     // top, middle, bottom
        if (shapeFrame && f.ang != 0f) {   // "Snap to shape frame": a rotated frame also snaps by its visible (axis-aligned) bounds, not only its own frame sides
            val cs = f.corners(); mySides += floatArrayOf(cs.minOf { it[0] }, cs.maxOf { it[0] }); myLines += floatArrayOf(cs.minOf { it[1] }, cs.maxOf { it[1] })
        }
        var dx = 0f; var dxAbs = thWorld; var dxAt = 0f; var dxTarget: RectF? = null; var dxHit = false
        var dy = 0f; var dyAbs = thWorld; var dyAt = 0f; var dyTarget: RectF? = null; var dyHit = false

        fun tryX(at: Float, src: RectF?) { for (m in mySides) { val d = at - m; if (abs(d) < dxAbs) { dxAbs = abs(d); dx = d; dxAt = at; dxTarget = src; dxHit = true } } }
        fun tryY(at: Float, src: RectF?) { for (m in myLines) { val d = at - m; if (abs(d) < dyAbs) { dyAbs = abs(d); dy = d; dyAt = at; dyTarget = src; dyHit = true } } }

        if (pageGuides) { tryX(PAGE_W / 2f, null); tryY((pageTop + pageBot) / 2f, null) }
        others.forEach { o ->
            tryX(o.left, o); tryX(o.centerX(), o); tryX(o.right, o)
            tryY(o.top, o); tryY(o.centerY(), o); tryY(o.bottom, o)
        }

        val snapped = f.copy(cx = f.cx + (if (dxHit) dx else 0f), cy = f.cy + (if (dyHit) dy else 0f))
        val guides = ArrayList<FloatArray>()
        if (dxHit) {
            val t = dxTarget
            val top = minOf(snapped.cy - snapped.h / 2, t?.top ?: pageTop); val bot = maxOf(snapped.cy + snapped.h / 2, t?.bottom ?: pageBot)
            guides += floatArrayOf(dxAt, top, dxAt, bot)
        }
        if (dyHit) {
            val t = dyTarget
            val left = minOf(snapped.cx - snapped.w / 2, t?.left ?: 0f); val right = maxOf(snapped.cx + snapped.w / 2, t?.right ?: PAGE_W)
            guides += floatArrayOf(left, dyAt, right, dyAt)
        }
        return Result(snapped, guides)
    }
}
