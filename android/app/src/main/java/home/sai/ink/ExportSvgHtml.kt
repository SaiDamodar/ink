package home.sai.ink

import android.content.Context
import android.util.Base64
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * BACKLOG Wave 12 "Export to SVG" / "Export to HTML" (Notewise px.h.p / at.f.apply).
 *
 * SVG: one file per page, viewBox 1000 x 1414 (page units), strokes as polyline <path>s from the raw points (no
 * smoothing, constant width), elements as <text>/<image>/<path>. Several pages -> a ZIP of "<note>-<n>.svg"
 * (a single page shares a bare .svg). Not exported: PDF page backgrounds, paper ruling, tables, tape
 * texture, rich-text spans — ponytail: add each when someone actually opens an export and misses it.
 * HTML: one self-contained file, each page an inline SVG, then the on-device transcription (Doc.ocr) and any
 * recording transcripts; recordings embed as base64 <audio> only when their total is under 20 MB.
 */
private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
private val HEX = Regex("#[0-9a-fA-F]{3,8}")
private fun col(c: String?, def: String) = if (c != null && HEX.matches(c)) c else def
private fun acol(c: String?, def: String, dark: Boolean, adapt: Boolean = true) = col(c, def).let { if (adapt) adaptHex(it, dark) else it }   // wave31
private fun n(v: Float) = if (v == v.toInt().toFloat()) v.toInt().toString() else "%.1f".format(java.util.Locale.US, v)

private fun linePath(pts: List<FloatArray>, close: Boolean = false) =
    pts.mapIndexed { i, p -> (if (i == 0) "M" else "L") + n(p[0]) + " " + n(p[1]) }.joinToString("") + if (close) "Z" else ""

private fun mime(name: String) = when (name.substringAfterLast('.', "").lowercase()) {
    "png" -> "image/png"; "webp" -> "image/webp"; "gif" -> "image/gif"; "svg" -> "image/svg+xml"; else -> "image/jpeg"
}

/** One page (0-based [p]) as a standalone <svg> element string. [assets] = the note's .assets dir for image elements. */
fun svgPage(doc: Doc, assets: File, p: Int, withBg: Boolean): String {
    val top = p * PAGE_H; val bot = top + PAGE_H
    val sb = StringBuilder()
    sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 ${n(top)} ${n(PAGE_W)} ${n(PAGE_H)}\" width=\"${n(PAGE_W)}\" height=\"${n(PAGE_H)}\">")
    if (withBg) sb.append("<rect x=\"0\" y=\"${n(top)}\" width=\"${n(PAGE_W)}\" height=\"${n(PAGE_H)}\" fill=\"${col(doc.tpl.bg, "#ffffff")}\"/>")
    fun onPage(e: Element) = e.y < bot && e.y + e.h > top
    fun wrap(e: Element, inner: String) {
        sb.append(if (e.rot != 0f) "<g transform=\"rotate(${n(e.rot)} ${n(e.cx)} ${n(e.cy)})\">$inner</g>" else inner)
    }
    for (e in doc.elements) if (e.type != "tape" && onPage(e)) when (e.type) {
        "image" -> {
            val f = e.file?.let { File(assets, it) }?.takeIf { it.isFile }
            if (f != null) wrap(e, "<image x=\"${n(e.x)}\" y=\"${n(e.y)}\" width=\"${n(e.w)}\" height=\"${n(e.h)}\" preserveAspectRatio=\"none\"" +
                (if (e.op != null) " opacity=\"${e.op / 100f}\"" else "") +
                " href=\"data:${mime(f.name)};base64,${Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)}\"/>")
        }
        "text", "sticky" -> {
            val lines = e.text.split("\n")
            val t = StringBuilder()
            if (e.type == "sticky") t.append("<rect x=\"${n(e.x)}\" y=\"${n(e.y)}\" width=\"${n(e.w)}\" height=\"${n(e.h)}\" fill=\"${col(e.bg, "#ffe082")}\"/>")
            t.append("<text x=\"${n(e.x)}\" y=\"${n(e.y)}\" font-size=\"${n(e.size)}\" font-family=\"sans-serif\" fill=\"${acol(e.c, "#f2f2f2", doc.tpl.dark, e.type != "sticky")}\" xml:space=\"preserve\">")
            lines.forEachIndexed { i, l -> t.append("<tspan x=\"${n(e.x)}\" y=\"${n(e.y + e.size * (1 + i * 1.25f))}\">${esc(l)}</tspan>") }
            wrap(e, t.append("</text>").toString())
        }
        "table" -> e.tbl?.let { tbl ->
            val c = acol(e.c, "#f2f2f2", doc.tpl.dark); val t = StringBuilder()
            t.append("<path d=\"${Table.gridSegments(tbl, e.w, e.h).joinToString("") { "M${n(e.x + it[0])} ${n(e.y + it[1])}L${n(e.x + it[2])} ${n(e.y + it[3])}" }}\" stroke=\"$c\" stroke-width=\"${n(e.size)}\" fill=\"none\"/>")
            for (b in Table.blocks(tbl)) {
                val txt = Table.cellText(tbl, b[0], b[1]); if (txt.isEmpty()) continue
                val r = Table.cellRect(tbl, b[0], b[1], e.w, e.h)
                t.append("<text font-size=\"20\" font-family=\"sans-serif\" fill=\"$c\" xml:space=\"preserve\">")
                txt.split("\n").forEachIndexed { i, l -> t.append("<tspan x=\"${n(e.x + r.left + 6)}\" y=\"${n(e.y + r.top + 6 + 20 * (1 + i * 1.25f))}\">${esc(l)}</tspan>") }
                t.append("</text>")
            }
            wrap(e, t.toString())
        }
        "shape" -> {
            val d = Shapes.outline(e).joinToString("") { linePath(it, e.kind in setOf("rect", "tri", "poly", "ellipse")) }
            val dash = when (e.lt) { "dash" -> " stroke-dasharray=\"16 10\""; "dot" -> " stroke-dasharray=\"2 8\""; "dashdot" -> " stroke-dasharray=\"16 8 2 8\""; else -> "" }
            wrap(e, "<path d=\"$d\" fill=\"${e.bg?.let { col(it, "none") } ?: "none"}\" stroke=\"${acol(e.c, "#f2f2f2", doc.tpl.dark)}\" stroke-width=\"${n(e.size)}\" stroke-linecap=\"round\" stroke-linejoin=\"round\"$dash/>")
        }
    }
    for (s in doc.strokes) {
        if (s.pts.isEmpty() || (s.pts[0][1] / PAGE_H).toInt() != p) continue
        val hl = s.t == "hl"
        val d = if (s.pts.size == 1) linePath(listOf(s.pts[0], floatArrayOf(s.pts[0][0] + 0.1f, s.pts[0][1]))) else linePath(s.pts)
        sb.append("<path d=\"$d\" fill=\"none\" stroke=\"${if (hl) col(s.c, "#f2f2f2") else acol(s.c, "#f2f2f2", doc.tpl.dark)}\" stroke-width=\"${n(if (hl) s.w * 3 else s.w)}\" stroke-linecap=\"round\" stroke-linejoin=\"round\"${if (hl) " opacity=\"0.35\"" else ""}/>")
    }
    for (e in doc.elements) if (e.type == "connector" && onPage(e)) sb.append(Connectors.svg(e, doc.elements, acol(e.c, "#f2f2f2", doc.tpl.dark)))
    for (e in doc.elements) if (e.type == "tape" && onPage(e))
        wrap(e, "<rect x=\"${n(e.x)}\" y=\"${n(e.y)}\" width=\"${n(e.w)}\" height=\"${n(e.h)}\" fill=\"${col(e.c, "#ffd54f")}\" opacity=\"0.5\"/>")
    return sb.append("</svg>").toString()
}

/** Writes "<name>.svg" (one page) or "<name>.zip" of per-page SVGs to cacheDir/share and shares it. */
fun exportSvg(ctx: Context, canvas: NoteCanvas, store: Store, r: NoteRef, withBg: Boolean, pages: List<Int>?) {
    val sel = pages ?: (0 until canvas.doc.pages).toList()
    val assets = store.assets(r)
    val xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
    if (sel.size == 1) {
        val f = File(ctx.cacheDir, "share/${r.name}.svg").apply { parentFile?.mkdirs() }
        f.writeText(xml + svgPage(canvas.doc, assets, sel[0], withBg))
        shareFile(ctx, f, "image/svg+xml", r.name)
        return
    }
    val f = File(ctx.cacheDir, "share/${r.name}-svg.zip").apply { parentFile?.mkdirs() }
    ZipOutputStream(f.outputStream().buffered()).use { z ->
        sel.forEach { p -> z.putNextEntry(ZipEntry("${r.name}-${p + 1}.svg")); z.write((xml + svgPage(canvas.doc, assets, p, withBg)).toByteArray()); z.closeEntry() }
    }
    shareFile(ctx, f, "application/zip", r.name)
}

private const val AUDIO_CAP = 20_000_000L

/** Self-contained "<name>.html": inline-SVG pages, transcription cached in the note (Doc.ocr + recording transcripts),
 *  recordings as <audio> when together < 20 MB. The laptop's LLM transcription (.md) is not fetched — offline only. */
fun exportHtml(ctx: Context, canvas: NoteCanvas, store: Store, r: NoteRef, withBg: Boolean, pages: List<Int>?) {
    val doc = canvas.doc
    val sel = pages ?: (0 until doc.pages).toList()
    val assets = store.assets(r)
    val sb = StringBuilder("<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>${esc(r.name)}</title>")
    sb.append("<style>body{font-family:sans-serif;max-width:900px;margin:0 auto;padding:16px;background:#222;color:#eee}svg{width:100%;height:auto;margin:12px 0;box-shadow:0 0 6px #000}h1,h2{font-weight:500}audio{width:100%}pre{white-space:pre-wrap}</style></head><body><h1>${esc(r.name)}</h1>")
    sel.forEach { p -> sb.append("<h2>Page ${p + 1}</h2>").append(svgPage(doc, assets, p, withBg)) }
    val selSet = sel.toSet()
    val lines = doc.ocr.filter { it.page in selSet }.groupBy { it.page }.toSortedMap()
    if (lines.isNotEmpty()) {
        sb.append("<h2>Transcription</h2>")
        lines.forEach { (p, es) -> sb.append("<h3>Page ${p + 1}</h3><pre>${esc(es.joinToString("\n") { it.text })}</pre>") }
    }
    if (doc.recordings.isNotEmpty()) {
        val files = doc.recordings.map { File(assets, it.file) }
        val total = files.filter { it.isFile }.sumOf { it.length() }
        sb.append("<h2>Recordings</h2>")
        if (total >= AUDIO_CAP) sb.append("<p><i>Audio omitted: ${total / 1_000_000} MB is over the 20 MB limit for a self-contained file.</i></p>")
        doc.recordings.forEachIndexed { i, rec ->
            sb.append("<h3>${esc(rec.name)}</h3>")
            val f = files[i]
            if (total < AUDIO_CAP && f.isFile) sb.append("<audio controls src=\"data:audio/mp4;base64,${Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)}\"></audio>")
            rec.transcript?.takeIf { it.isNotEmpty() }?.let { t ->
                sb.append("<pre>${esc(t.joinToString("\n") { "[%d:%02d] %s".format(java.util.Locale.US, (it.startS / 60).toInt(), (it.startS % 60).toInt(), it.text) })}</pre>")
            }
        }
    }
    val f = File(ctx.cacheDir, "share/${r.name}.html").apply { parentFile?.mkdirs() }
    f.writeText(sb.append("</body></html>").toString())
    shareFile(ctx, f, "text/html", r.name)
}
