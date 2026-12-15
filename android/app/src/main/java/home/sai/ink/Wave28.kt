package home.sai.ink

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** Wave 28: tape width/shadow/eraser, hex + guitar-tab paper, translate, tool swap, toolbar position. */
object Wave28 {
    // ---------------------------------------------------------------- tape
    /** Eraser hit test in page units; [r] = eraser radius. */
    fun tapeHit(e: Element, x: Float, y: Float, r: Float): Boolean =
        if (e.pts.isEmpty()) e.contains(x, y)
        else e.pts.any { hypot(e.x + it[0] * e.w - x, e.y + it[1] * e.h - y) < r + e.size / 2 + 3f }

    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0x38000000 }
    fun tapeShadow(c: Canvas, r: RectF) { c.drawRoundRect(r.left, r.top + 3f, r.right, r.bottom + 3f, 6f, 6f, shadow) }

    /** Selected tape's thickness; also becomes the width of new tape. Free tape re-fits its box around the same centre-line. */
    fun withWidth(e: Element, v: Float): Element {
        if (e.pts.isEmpty()) return e.copy(y = e.y + e.h / 2 - v / 2, h = v)
        val ro = e.size / 2; val rn = v / 2
        val nx = e.x + ro - rn; val ny = e.y + ro - rn
        val nw = e.w - 2 * ro + 2 * rn; val nh = e.h - 2 * ro + 2 * rn
        return e.copy(x = nx, y = ny, w = nw, h = nh, size = v, pts = e.pts.map { floatArrayOf((e.x + it[0] * e.w - nx) / nw, (e.y + it[1] * e.h - ny) / nh) })
    }

    @Composable
    fun TapeWidth(el: Element, prefs: Prefs, upd: (Element) -> Unit) {
        val cur = if (el.pts.isEmpty()) el.h else el.size
        Slider(cur.coerceIn(16f, 120f), { prefs.tapeW = it; upd(withWidth(el, it)) }, Modifier.width(120.dp), valueRange = 16f..120f)
    }

    fun tapeToast(ctx: Context, nowOpen: Boolean) = GlassToast.makeText(ctx, if (nowOpen) "All tape revealed" else "All tape hidden", Toast.LENGTH_SHORT).show()

    // ---------------------------------------------------------------- toolbar position
    private var barVer by androidx.compose.runtime.mutableIntStateOf(0)   // read while composing so the toggle re-lays the bar
    fun pos(prefs: Prefs): Int { barVer; return prefs.toolbarPos }
    private val POS = listOf("top", "bottom", "left", "right")
    @Composable
    fun PositionItem(prefs: Prefs, onDone: () -> Unit) = androidx.compose.material3.ListItem({ Text("Toolbar: ${POS[prefs.toolbarPos]} (tap to move)") },
        modifier = Modifier.clickable { prefs.toolbarPos = (prefs.toolbarPos + 1) % 4; barVer++; onDone() })

    // ---------------------------------------------------------------- tool swap
    @JvmField var prevTool = "pen"

    // ---------------------------------------------------------------- translate
    fun translate(ctx: Context, text: String) {
        val t = text.trim(); if (t.isEmpty()) return
        val pkg = "com.google.android.apps.translate"
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t)
        try { ctx.startActivity(Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain").setPackage(pkg).putExtra(Intent.EXTRA_PROCESS_TEXT, t).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (_: ActivityNotFoundException) {
            try { ctx.startActivity(Intent(send).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            catch (_: ActivityNotFoundException) { ctx.startActivity(Intent.createChooser(send, "Translate with").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    fun translateStrokes(ctx: Context, scope: CoroutineScope, strokes: List<StrokeData>) {
        if (strokes.isEmpty()) { GlassToast.makeText(ctx, "No handwriting in the selection", Toast.LENGTH_SHORT).show(); return }
        scope.launch {
            val text = Handwriting.recognizeSelection(strokes)
            if (text.isBlank()) GlassToast.makeText(ctx, "Couldn't recognise: ${Handwriting.lastError ?: "empty result"}", Toast.LENGTH_LONG).show() else translate(ctx, text)
        }
    }

    @Composable
    fun TranslateBtn(el: Element, ctx: Context) { if (el.type in setOf("text", "sticky") && el.text.isNotBlank()) TextButton({ translate(ctx, el.text) }) { Text("Translate") } }

    // ---------------------------------------------------------------- paper: hex grid + guitar tab (page units; s/ox/oy = page->screen)
    private val hexPath = Path()
    fun paper(c: Canvas, kind: String, p: Paint, s: Float, ox: Float, oy: Float, y0: Float, y1: Float, g: Float, lw: Float) {
        p.style = Paint.Style.STROKE; p.strokeWidth = lw
        if (kind == "hex") {
            val rad = g * 0.75f; val dx = rad * 1.5f; val dy = rad * sqrt(3f) / 2
            hexPath.rewind()
            var col = 0; var x = 0f
            while (x < PAGE_W + rad) {
                var y = y0 + (if (col % 2 == 0) 0f else dy)
                while (y < y1 + rad) {
                    for (k in 0..5) {
                        val a = Math.PI / 3 * k
                        val px = (x + rad * cos(a).toFloat()) * s + ox; val py = (y + rad * sin(a).toFloat()) * s + oy
                        if (k == 0) hexPath.moveTo(px, py) else hexPath.lineTo(px, py)
                    }
                    hexPath.close(); y += dy * 2
                }
                x += dx; col++
            }
            c.drawPath(hexPath, p)
        } else {   // 6-line tab staves with end bars, one per 150 units
            var y = y0 + 90f
            while (y + 5 * 18f < y1 - 40f) {
                for (j in 0 until 6) { val sy = (y + j * 18f) * s + oy; c.drawLine(50f * s + ox, sy, (PAGE_W - 50f) * s + ox, sy, p) }
                for (x in floatArrayOf(50f, PAGE_W - 50f)) c.drawLine(x * s + ox, y * s + oy, x * s + ox, (y + 90f) * s + oy, p)
                y += 150f
            }
        }
        p.style = Paint.Style.FILL
    }
}

/** Wave 32: per-note "Invert media" (images + PDF pages for dark paper); lives in Doc.extra so it round-trips. */
var Doc.invMedia: Boolean get() = extra.optBoolean("invMedia"); set(v) { extra.put("invMedia", v) }

/** Wave 32: Markdown export — title, per-page text/sticky elements (top to bottom) and the handwriting transcription. */
fun exportMarkdown(ctx: Context, canvas: NoteCanvas, r: NoteRef, pages: List<Int>?) {
    val doc = canvas.doc
    val sel = pages ?: (0 until doc.pages).toList()
    val sb = StringBuilder("# ${r.name}\n\n")
    sel.forEach { p ->
        val els = doc.elements.filter { (it.y / PAGE_H).toInt() == p && it.type in setOf("text", "sticky") && it.text.isNotBlank() }.sortedBy { it.y }
        val ocr = doc.ocr.filter { it.page == p }
        if (els.isEmpty() && ocr.isEmpty()) return@forEach
        sb.append("## Page ${p + 1}\n\n")
        els.forEach { e -> sb.append(if (e.type == "sticky") e.text.trim().lines().joinToString("\n") { "> $it" } else e.text.trim()).append("\n\n") }
        if (ocr.isNotEmpty()) sb.append(ocr.joinToString("\n\n") { it.text }).append("\n\n")
    }
    val f = java.io.File(ctx.cacheDir, "share/${r.name}.md").apply { parentFile?.mkdirs() }
    f.writeText(sb.toString())
    shareFile(ctx, f, "text/markdown", r.name)
}
