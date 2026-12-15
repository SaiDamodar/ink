package home.sai.ink

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.hypot
import kotlin.math.min

/** Gradient shape fills (Element.grad/bg2), text vertical alignment (va), sticky dog-ear (fold) and table quick controls. */
object Wave21 {
    private val PAL = listOf("#fde68a", "#bbf7d0", "#bfdbfe", "#fbcfe8")

    /** Fills [path] with e.bg, as a gradient bg to bg2 when e.grad is "lin"/"rad". Box is the unrotated element frame. */
    fun fill(c: Canvas, e: Element, path: Path, p: Paint) {
        p.pathEffect = null; p.style = Paint.Style.FILL
        val c1 = parseColour(e.bg ?: return) or (0xff shl 24)
        val c2 = parseColour(e.bg2 ?: "#ffffff") or (0xff shl 24)
        p.shader = when (e.grad) {
            "lin" -> LinearGradient(e.x, e.y, e.x + e.w, e.y + e.h, c1, c2, Shader.TileMode.CLAMP)
            "rad" -> RadialGradient(e.cx, e.cy, (hypot(e.w, e.h) / 2f).coerceAtLeast(1f), c1, c2, Shader.TileMode.CLAMP)
            else -> null
        }
        if (p.shader == null) p.color = c1
        c.drawPath(path, p); p.shader = null
    }

    /** Sticky body; with e.fold the bottom-right corner is cut and a darker flap drawn over it. */
    fun sticky(c: Canvas, e: Element, p: Paint) {
        val col = parseColour(e.bg ?: "#fde68a") or (0xff shl 24)
        p.style = Paint.Style.FILL; p.color = col
        Wave26.drawShadow(c, e, p); p.color = col
        val rr = Wave26.radius(e)
        val body = Path().apply { addRoundRect(RectF(e.x, e.y, e.x + e.w, e.y + e.h), rr, rr, Path.Direction.CW) }
        if (!e.fold) { c.drawPath(body, p); return }
        val f = (min(e.w, e.h) * 0.2f).coerceIn(16f, 44f); val r = e.x + e.w; val b = e.y + e.h
        body.op(Path().apply { moveTo(r - f, b + 1f); lineTo(r + 1f, b - f); lineTo(r + 1f, b + 1f); close() }, Path.Op.DIFFERENCE)
        c.drawPath(body, p)
        p.color = Color.rgb((Color.red(col) * .82f).toInt(), (Color.green(col) * .82f).toInt(), (Color.blue(col) * .82f).toInt())
        c.drawPath(Path().apply { moveTo(r - f, b); lineTo(r, b - f); lineTo(r - f, b - f); close() }, p)
    }

    /** Downward offset of the text block inside a box of height e.h with [pad] top/bottom padding. */
    fun textDy(e: Element, textH: Int, pad: Float): Float {
        val free = e.h - 2 * pad - textH
        return when (e.va) { "m" -> free / 2f; "b" -> free; else -> 0f }.coerceAtLeast(0f)
    }

    /** Table background behind the grid. */
    fun tableFill(c: Canvas, e: Element, p: Paint) {
        p.style = Paint.Style.FILL; p.color = parseColour(e.bg ?: return) or (0xff shl 24)
        c.drawRect(e.x, e.y, e.x + e.w, e.y + e.h, p)
    }

    @Composable
    fun TextExtras(el: Element, upd: (Element) -> Unit) {
        val vas = listOf(null, "m", "b")
        AssistChip({ upd(el.copy(va = vas[(vas.indexOf(el.va) + 1) % 3])) }, label = { Text(when (el.va) { "m" -> "V: Mid"; "b" -> "V: Bottom"; else -> "V: Top" }) }, modifier = Modifier.padding(horizontal = 4.dp))
        if (el.type == "sticky") AssistChip({ upd(el.copy(fold = !el.fold)) }, label = { Text(if (el.fold) "Dog-ear *" else "Dog-ear") }, modifier = Modifier.padding(horizontal = 4.dp))
        if (el.type == "sticky") Wave26.StickyExtras(el, upd)
    }

    @Composable
    fun ShapeGradient(el: Element, upd: (Element) -> Unit) {
        val gs = listOf(null, "lin", "rad")
        AssistChip({ val g = gs[(gs.indexOf(el.grad) + 1) % 3]; upd(el.copy(grad = g, bg = el.bg ?: if (g != null) PAL[0] else null)) },
            label = { Text(when (el.grad) { "lin" -> "Linear"; "rad" -> "Radial"; else -> "Solid" }) }, modifier = Modifier.padding(horizontal = 4.dp))
        if (el.grad != null) PAL.forEach { f -> Swatch(f, el.bg2 == f) { upd(el.copy(bg2 = f)) } }
    }

    @Composable
    fun TableQuick(el: Element, upd: (Element) -> Unit) {
        TextButton({ upd(el.copy(bg = null)) }) { Text("No fill") }
        PAL.forEach { f -> Swatch(f, el.bg == f) { upd(el.copy(bg = f)) } }
        val ws = listOf(1f, 2f, 4f, 6f)
        AssistChip({ upd(el.copy(size = ws[(ws.indexOfFirst { it >= el.size } + 1) % ws.size])) }, label = { Text("Border ${el.size.toInt()}") }, modifier = Modifier.padding(horizontal = 4.dp))
    }
}
