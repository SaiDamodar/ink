package home.sai.ink

import android.graphics.Path
import java.io.File
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/** Wave 17: connector end-cap styles (independent start/end), drawn-line to connector, embedded image export. */
object Wave17 {
    val HEAD_STYLES = listOf("none", "arrow", "tri", "circle", "rect", "diamond", "bar")

    /** Style of a connector end: explicit hs/he, else derived from the legacy `heads` (none | end | both; null = end). */
    fun headStyle(e: Element, atEnd: Boolean): String {
        (if (atEnd) e.he else e.hs)?.let { return it }
        val h = e.heads ?: "end"
        return if (h == "both" || (atEnd && h == "end")) "arrow" else "none"
    }

    fun withHeads(e: Element, hs: String, he: String) = e.copy(hs = hs, he = he,
        heads = if (hs != "none" && he != "none") "both" else if (he != "none") "end" else "none")   // legacy field for older readers

    /** Adds the cap for [style] at [tip], pointing away from [from], to [path]. */
    fun addHead(path: Path, style: String, from: FloatArray, tip: FloatArray, size: Float) {
        if (style == "none") return
        if (style == "arrow") { Shapes.head(from, tip, size).let { path.moveTo(it[0][0], it[0][1]); it.drop(1).forEach { p -> path.lineTo(p[0], p[1]) } }; return }
        val len = max(14f, size * 4f).coerceAtMost(hypot(tip[0] - from[0], tip[1] - from[1]) * 0.45f)
        val ang = atan2((from[1] - tip[1]).toDouble(), (from[0] - tip[0]).toDouble())
        val ux = cos(ang).toFloat(); val uy = sin(ang).toFloat()
        fun at(along: Float, side: Float) = floatArrayOf(tip[0] + ux * along - uy * side, tip[1] + uy * along + ux * side)
        val poly: List<FloatArray> = when (style) {
            "bar" -> { path.moveTo(tip[0] - uy * len / 2, tip[1] + ux * len / 2); path.lineTo(tip[0] + uy * len / 2, tip[1] - ux * len / 2); return }
            "tri" -> listOf(tip, at(len * 1.3f, len * 0.6f), at(len * 1.3f, -len * 0.6f))
            "rect" -> listOf(at(0f, len / 2), at(len, len / 2), at(len, -len / 2), at(0f, -len / 2))
            "diamond" -> listOf(tip, at(len / 2, len / 2), at(len, 0f), at(len / 2, -len / 2))
            else -> { val c = at(len / 2, 0f); path.addCircle(c[0], c[1], len / 2, Path.Direction.CW); return }
        }
        path.moveTo(poly[0][0], poly[0][1]); for (i in 1 until poly.size) path.lineTo(poly[i][0], poly[i][1]); path.close()
    }

    /** A drawn line/arrow from one target element to a different one becomes an attached connector; null when either end is free. */
    fun connectorFor(elements: List<Element>, a: FloatArray, b: FloatArray, col: String, wid: Float, arrow: Boolean): Element? {
        fun hit(p: FloatArray) = elements.lastOrNull { it.type in Connectors.TARGET_TYPES && !it.lock && it.contains(p[0], p[1]) }
        val ea = hit(a) ?: return null; val eb = hit(b) ?: return null
        if (ea.id == eb.id) return null
        fun end(t: Element, p: FloatArray) = Connectors.worldToFraction(t, p).let { (fx, fy) ->
            org.json.JSONObject().put("id", t.id).put("fx", fx.coerceIn(0f, 1f).toDouble()).put("fy", fy.coerceIn(0f, 1f).toDouble()) }
        return Element(type = "connector", x = minOf(a[0], b[0]) - 4f, y = minOf(a[1], b[1]) - 4f,
            w = max(4f, abs(b[0] - a[0]) + 8f), h = max(4f, abs(b[1] - a[1]) + 8f),
            c = col, size = max(1.6f, wid), heads = if (arrow) "end" else "none", cfrom = end(ea, a), cto = end(eb, b))
    }

    /** Copies the embedded image out of the note's assets and opens the share sheet with it. */
    fun shareEmbeddedImage(ctx: android.content.Context, assets: File, e: Element): Boolean {
        val src = File(assets, e.file ?: return false).takeIf { it.exists() } ?: return false
        val ext = src.extension.ifEmpty { "png" }.lowercase()
        val f = File(ctx.cacheDir, "share/image-${e.id}.$ext").apply { parentFile?.mkdirs() }
        src.copyTo(f, true)
        shareFile(ctx, f, if (ext == "jpg" || ext == "jpeg") "image/jpeg" else "image/$ext", "Image")
        return true
    }
}
