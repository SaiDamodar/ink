package home.sai.ink

import android.graphics.RectF
import org.json.JSONArray
import org.json.JSONObject

/**
 * Table element data (Notewise F8/F16): `Element.tbl` json = {"rows":[fractions summing to 1], "cols":[...],
 * "cells":{"r,c":{"t":text}} (sparse, only merge origins hold text), "merge":[[row,col,rowSpan,colSpan],...]}.
 * Every mutator returns a fresh JSONObject (deep copy via reparse) so undo's before/after element snapshots
 * never alias the same mutable tree.
 */
object Table {
    fun make(rows: Int, cols: Int): JSONObject {
        val r = JSONArray(); repeat(rows) { r.put(1.0 / rows) }
        val c = JSONArray(); repeat(cols) { c.put(1.0 / cols) }
        return JSONObject().put("rows", r).put("cols", c).put("cells", JSONObject()).put("merge", JSONArray())
    }

    fun rows(tbl: JSONObject): List<Float> = tbl.getJSONArray("rows").let { a -> List(a.length()) { a.getDouble(it).toFloat() } }
    fun cols(tbl: JSONObject): List<Float> = tbl.getJSONArray("cols").let { a -> List(a.length()) { a.getDouble(it).toFloat() } }
    private fun edges(fracs: List<Float>, total: Float): List<Float> {
        val out = ArrayList<Float>(fracs.size + 1); var acc = 0f; out += 0f
        for (f in fracs) { acc += f * total; out += acc }
        return out
    }

    /** Merge span [row, col, rowSpan, colSpan] covering (r, c), or null if it's a plain cell. */
    fun mergeAt(tbl: JSONObject, r: Int, c: Int): IntArray? {
        val m = tbl.optJSONArray("merge") ?: return null
        for (i in 0 until m.length()) {
            val s = m.getJSONArray(i)
            val sr = s.getInt(0); val sc = s.getInt(1); val rs = s.getInt(2); val cs = s.getInt(3)
            if (r in sr until sr + rs && c in sc until sc + cs) return intArrayOf(sr, sc, rs, cs)
        }
        return null
    }

    fun cellText(tbl: JSONObject, r: Int, c: Int): String {
        val m = mergeAt(tbl, r, c); val rr = m?.get(0) ?: r; val cc = m?.get(1) ?: c
        return tbl.optJSONObject("cells")?.optJSONObject("$rr,$cc")?.optString("t") ?: ""
    }
    fun setCellText(tbl: JSONObject, r: Int, c: Int, text: String): JSONObject {
        val m = mergeAt(tbl, r, c); val rr = m?.get(0) ?: r; val cc = m?.get(1) ?: c
        val out = JSONObject(tbl.toString())
        val cells = out.optJSONObject("cells") ?: JSONObject().also { out.put("cells", it) }
        val al = cells.optJSONObject("$rr,$cc")?.optString("al").orEmpty()   // keep the cell's alignment across text edits
        if (text.isBlank() && al.isEmpty()) cells.remove("$rr,$cc")
        else cells.put("$rr,$cc", JSONObject().put("t", if (text.isBlank()) "" else text).also { if (al.isNotEmpty()) it.put("al", al) })
        return out
    }

    /** Optional per-cell text alignment "l" | "c" | "r" (stored as "al"; absent = left). Older readers ignore it. */
    fun cellAlign(tbl: JSONObject, r: Int, c: Int): String {
        val m = mergeAt(tbl, r, c); val rr = m?.get(0) ?: r; val cc = m?.get(1) ?: c
        return tbl.optJSONObject("cells")?.optJSONObject("$rr,$cc")?.optString("al").orEmpty()
    }
    fun setCellAlign(tbl: JSONObject, r: Int, c: Int, al: String): JSONObject {
        val m = mergeAt(tbl, r, c); val rr = m?.get(0) ?: r; val cc = m?.get(1) ?: c
        val out = JSONObject(tbl.toString())
        val cells = out.optJSONObject("cells") ?: JSONObject().also { out.put("cells", it) }
        val cell = cells.optJSONObject("$rr,$cc") ?: JSONObject().also { cells.put("$rr,$cc", it) }
        if (al == "l") cell.remove("al") else cell.put("al", al)
        if (cell.optString("t").isEmpty() && !cell.has("al")) cells.remove("$rr,$cc")
        return out
    }

    /** Rect (element-local 0,0..w,h) of the cell/merged-block containing (r, c). */
    fun cellRect(tbl: JSONObject, r: Int, c: Int, w: Float, h: Float): RectF {
        val colE = edges(cols(tbl), w); val rowE = edges(rows(tbl), h)
        val m = mergeAt(tbl, r, c)
        val sr = m?.get(0) ?: r; val sc = m?.get(1) ?: c; val rs = m?.get(2) ?: 1; val cs = m?.get(3) ?: 1
        return RectF(colE[sc], rowE[sr], colE[sc + cs], rowE[sr + rs])
    }

    /** Every (row, col, rowSpan, colSpan) block covering the grid exactly once — merge origins plus plain cells. */
    fun blocks(tbl: JSONObject): List<IntArray> {
        val nr = rows(tbl).size; val nc = cols(tbl).size
        val seen = Array(nr) { BooleanArray(nc) }
        val out = ArrayList<IntArray>()
        for (r in 0 until nr) for (c in 0 until nc) {
            if (seen[r][c]) continue
            val m = mergeAt(tbl, r, c)
            val sr = m?.get(0) ?: r; val sc = m?.get(1) ?: c; val rs = m?.get(2) ?: 1; val cs = m?.get(3) ?: 1
            for (rr in sr until minOf(sr + rs, nr)) for (cc in sc until minOf(sc + cs, nc)) seen[rr][cc] = true
            out += intArrayOf(sr, sc, rs, cs)
        }
        return out
    }

    /** Grid line segments (element-local, x1,y1,x2,y2) — interior boundaries of a merged block are skipped. */
    fun gridSegments(tbl: JSONObject, w: Float, h: Float): List<FloatArray> {
        val colFr = cols(tbl); val rowFr = rows(tbl)
        val colE = edges(colFr, w); val rowE = edges(rowFr, h)
        val nr = rowFr.size; val nc = colFr.size
        fun origin(r: Int, c: Int): IntArray { val m = mergeAt(tbl, r, c); return intArrayOf(m?.get(0) ?: r, m?.get(1) ?: c) }
        val segs = ArrayList<FloatArray>()
        for (i in 0..nr) for (c in 0 until nc) {
            val interior = i in 1 until nr && origin(i - 1, c).contentEquals(origin(i, c))
            if (!interior) segs += floatArrayOf(colE[c], rowE[i], colE[c + 1], rowE[i])
        }
        for (j in 0..nc) for (r in 0 until nr) {
            val interior = j in 1 until nc && origin(r, j - 1).contentEquals(origin(r, j))
            if (!interior) segs += floatArrayOf(colE[j], rowE[r], colE[j], rowE[r + 1])
        }
        return segs
    }

    /** (row, col) at a world point, in the element's own rotated frame — same transform as Element.contains. */
    fun hitTest(e: Element, wx: Float, wy: Float): Pair<Int, Int>? {
        val tbl = e.tbl ?: return null
        if (!e.contains(wx, wy)) return null
        val a = Math.toRadians(-e.rot.toDouble()); val dx = wx - e.cx; val dy = wy - e.cy
        val lx = (dx * Math.cos(a) - dy * Math.sin(a)).toFloat() + e.cx
        val ly = (dx * Math.sin(a) + dy * Math.cos(a)).toFloat() + e.cy
        val px = (lx - e.x).coerceIn(0f, e.w); val py = (ly - e.y).coerceIn(0f, e.h)
        val colE = edges(cols(tbl), e.w); val rowE = edges(rows(tbl), e.h)
        fun idx(edg: List<Float>, p: Float): Int { for (i in 0 until edg.size - 2) if (p < edg[i + 1]) return i; return edg.size - 2 }
        return idx(rowE, py) to idx(colE, px)
    }

    // ---- row/column styling (Wave 5): optional "rowStyle"/"colStyle" = {"<index>":{"bg":"#rrggbb","hdr":true}}; older readers ignore them
    /** (background colour or null, header?) of one row or column. */
    fun lineStyle(tbl: JSONObject, row: Boolean, i: Int): Pair<String?, Boolean> {
        val o = tbl.optJSONObject(if (row) "rowStyle" else "colStyle")?.optJSONObject("$i") ?: return null to false
        return o.optString("bg").ifEmpty { null } to o.optBoolean("hdr", false)
    }
    fun setLineStyle(tbl: JSONObject, row: Boolean, i: Int, bg: String?, hdr: Boolean): JSONObject {
        val key = if (row) "rowStyle" else "colStyle"
        val out = JSONObject(tbl.toString())
        val st = out.optJSONObject(key) ?: JSONObject().also { out.put(key, it) }
        if (bg == null && !hdr) st.remove("$i") else st.put("$i", JSONObject().also { o -> bg?.let { o.put("bg", it) }; if (hdr) o.put("hdr", true) })
        if (st.length() == 0) out.remove(key)
        return out
    }
    /** Effective (fill, header?) of the block whose origin is (r, c): column style first, row style overrides the fill. */
    fun blockStyle(tbl: JSONObject, r: Int, c: Int): Pair<String?, Boolean> {
        val (rb, rh) = lineStyle(tbl, true, r); val (cb, ch) = lineStyle(tbl, false, c)
        return (rb ?: cb) to (rh || ch)
    }
    /** Re-index a rowStyle/colStyle map after rows/cols at >= [from] shift by [delta]; [drop] removes that index. */
    private fun shiftStyle(tbl: JSONObject, key: String, from: Int, delta: Int, drop: Int = -1): JSONObject {
        val st = tbl.optJSONObject(key) ?: return tbl
        val ns = JSONObject()
        st.keys().forEach { k -> val i = k.toInt(); if (i != drop) ns.put("${if (i >= from) i + delta else i}", st.get(k)) }
        return tbl.put(key, ns)
    }

    // ---- structure edits: rows/cols keep fractions summing to 1 by splitting/merging one entry, not rescaling all ----
    private fun splitFrac(fracs: List<Float>, at: Int): List<Float> {
        val f = fracs[at] / 2f
        val out = fracs.toMutableList(); out[at] = f; out.add(at + 1, f); return out
    }
    private fun mergeFrac(fracs: List<Float>, at: Int): List<Float> {
        if (fracs.size <= 1) return fracs
        val into = if (at > 0) at - 1 else at + 1
        val out = fracs.toMutableList(); out[into] = out[into] + out[at]; out.removeAt(at); return out
    }
    private fun shiftCellRows(cells: JSONObject, from: Int, delta: Int, drop: Int = -1): JSONObject {
        val out = JSONObject()
        cells.keys().forEach { k ->
            val p = k.split(","); val r = p[0].toInt(); val c = p[1].toInt()
            if (r == drop) return@forEach
            out.put("${if (r >= from) r + delta else r},$c", cells.get(k))
        }
        return out
    }
    private fun shiftCellCols(cells: JSONObject, from: Int, delta: Int, drop: Int = -1): JSONObject {
        val out = JSONObject()
        cells.keys().forEach { k ->
            val p = k.split(","); val r = p[0].toInt(); val c = p[1].toInt()
            if (c == drop) return@forEach
            out.put("$r,${if (c >= from) c + delta else c}", cells.get(k))
        }
        return out
    }
    private fun shiftMergeRows(merges: List<IntArray>, insertAt: Int): List<IntArray> = merges.map { m ->
        val sr = m[0]; val sc = m[1]; val rs = m[2]; val cs = m[3]
        when { insertAt <= sr -> intArrayOf(sr + 1, sc, rs, cs); insertAt < sr + rs -> intArrayOf(sr, sc, rs + 1, cs); else -> m }
    }
    private fun dropMergeRow(merges: List<IntArray>, row: Int): List<IntArray> = merges.mapNotNull { m ->
        val sr = m[0]; val sc = m[1]; val rs = m[2]; val cs = m[3]
        when { row < sr -> intArrayOf(sr - 1, sc, rs, cs); row < sr + rs -> if (rs - 1 <= 0) null else intArrayOf(sr, sc, rs - 1, cs); else -> m }
    }
    private fun shiftMergeCols(merges: List<IntArray>, insertAt: Int): List<IntArray> = merges.map { m ->
        val sr = m[0]; val sc = m[1]; val rs = m[2]; val cs = m[3]
        when { insertAt <= sc -> intArrayOf(sr, sc + 1, rs, cs); insertAt < sc + cs -> intArrayOf(sr, sc, rs, cs + 1); else -> m }
    }
    private fun dropMergeCol(merges: List<IntArray>, col: Int): List<IntArray> = merges.mapNotNull { m ->
        val sr = m[0]; val sc = m[1]; val rs = m[2]; val cs = m[3]
        when { col < sc -> intArrayOf(sr, sc - 1, rs, cs); col < sc + cs -> if (cs - 1 <= 0) null else intArrayOf(sr, sc, rs, cs - 1); else -> m }
    }
    private fun mergeList(tbl: JSONObject): List<IntArray> {
        val m = tbl.optJSONArray("merge") ?: return emptyList()
        return List(m.length()) { i -> val s = m.getJSONArray(i); intArrayOf(s.getInt(0), s.getInt(1), s.getInt(2), s.getInt(3)) }
    }
    private fun withMerges(tbl: JSONObject, merges: List<IntArray>): JSONObject {
        val out = JSONObject(tbl.toString())
        val arr = JSONArray()
        merges.filter { it[2] > 1 || it[3] > 1 }.forEach { m -> arr.put(JSONArray().put(m[0]).put(m[1]).put(m[2]).put(m[3])) }
        return out.put("merge", arr)
    }

    /** New empty row at index [r] (above the old row r); same shifting as addRowBelow(r - 1) but valid for r = 0. */
    fun addRowAbove(tbl: JSONObject, r: Int): JSONObject {
        val out = JSONObject(tbl.toString())
        out.put("rows", JSONArray(splitFrac(rows(tbl), r).map { it.toDouble() }))
        out.put("cells", shiftCellRows(tbl.optJSONObject("cells") ?: JSONObject(), from = r, delta = 1))
        shiftStyle(out, "rowStyle", r, 1)
        return withMerges(out, shiftMergeRows(mergeList(tbl), insertAt = r))
    }
    fun addColLeft(tbl: JSONObject, c: Int): JSONObject {
        val out = JSONObject(tbl.toString())
        out.put("cols", JSONArray(splitFrac(cols(tbl), c).map { it.toDouble() }))
        out.put("cells", shiftCellCols(tbl.optJSONObject("cells") ?: JSONObject(), from = c, delta = 1))
        shiftStyle(out, "colStyle", c, 1)
        return withMerges(out, shiftMergeCols(mergeList(tbl), insertAt = c))
    }
    /** Fold the text of every block inside g [r0,c0,r1,c1] into its top-left cell (non-empty texts joined by a space), dropping the other cells. */
    private fun joinTexts(tbl: JSONObject, g: IntArray): JSONObject {
        val out = JSONObject(tbl.toString())
        val cells = out.optJSONObject("cells") ?: return out
        val texts = ArrayList<String>()
        for (r in g[0]..g[2]) for (c in g[1]..g[3]) cells.optJSONObject("$r,$c")?.optString("t")?.takeIf { it.isNotBlank() }?.let { texts += it }
        val al = cells.optJSONObject("${g[0]},${g[1]}")?.optString("al").orEmpty()
        for (r in g[0]..g[2]) for (c in g[1]..g[3]) cells.remove("$r,$c")
        if (texts.isNotEmpty() || al.isNotEmpty()) cells.put("${g[0]},${g[1]}", JSONObject().put("t", texts.joinToString(" ")).also { if (al.isNotEmpty()) it.put("al", al) })
        return out
    }

    fun addRowBelow(tbl: JSONObject, r: Int): JSONObject {
        val out = JSONObject(tbl.toString())
        out.put("rows", JSONArray(splitFrac(rows(tbl), r).map { it.toDouble() }))
        out.put("cells", shiftCellRows(tbl.optJSONObject("cells") ?: JSONObject(), from = r + 1, delta = 1))
        shiftStyle(out, "rowStyle", r + 1, 1)
        return withMerges(out, shiftMergeRows(mergeList(tbl), insertAt = r + 1))
    }
    fun addColRight(tbl: JSONObject, c: Int): JSONObject {
        val out = JSONObject(tbl.toString())
        out.put("cols", JSONArray(splitFrac(cols(tbl), c).map { it.toDouble() }))
        out.put("cells", shiftCellCols(tbl.optJSONObject("cells") ?: JSONObject(), from = c + 1, delta = 1))
        shiftStyle(out, "colStyle", c + 1, 1)
        return withMerges(out, shiftMergeCols(mergeList(tbl), insertAt = c + 1))
    }
    fun deleteRow(tbl: JSONObject, r: Int): JSONObject {
        if (rows(tbl).size <= 1) return tbl
        val out = JSONObject(tbl.toString())
        out.put("rows", JSONArray(mergeFrac(rows(tbl), r).map { it.toDouble() }))
        out.put("cells", shiftCellRows(tbl.optJSONObject("cells") ?: JSONObject(), from = r + 1, delta = -1, drop = r))
        shiftStyle(out, "rowStyle", r + 1, -1, drop = r)
        return withMerges(out, dropMergeRow(mergeList(tbl), r))
    }
    fun deleteCol(tbl: JSONObject, c: Int): JSONObject {
        if (cols(tbl).size <= 1) return tbl
        val out = JSONObject(tbl.toString())
        out.put("cols", JSONArray(mergeFrac(cols(tbl), c).map { it.toDouble() }))
        out.put("cells", shiftCellCols(tbl.optJSONObject("cells") ?: JSONObject(), from = c + 1, delta = -1, drop = c))
        shiftStyle(out, "colStyle", c + 1, -1, drop = c)
        return withMerges(out, dropMergeCol(mergeList(tbl), c))
    }

    /** Merge with the block to the right, if it lines up as a plain rectangle (same row start + row span). */
    fun mergeRight(tbl: JSONObject, r: Int, c: Int): JSONObject {
        val nc = cols(tbl).size
        val a = mergeAt(tbl, r, c) ?: intArrayOf(r, c, 1, 1)
        val sr = a[0]; val sc = a[1]; val rs = a[2]; val cs = a[3]
        val rightCol = sc + cs
        if (rightCol >= nc) return tbl
        val b = mergeAt(tbl, sr, rightCol) ?: intArrayOf(sr, rightCol, 1, 1)
        if (b[0] != sr || b[2] != rs) return tbl   // ponytail: rectangular merges only, mismatched spans are skipped
        val merges = mergeList(tbl).filterNot { (it[0] == sr && it[1] == sc) || (it[0] == b[0] && it[1] == b[1]) } +
            listOf(intArrayOf(sr, sc, rs, cs + b[3]))
        return withMerges(joinTexts(tbl, intArrayOf(sr, sc, sr + rs - 1, sc + cs + b[3] - 1)), merges)
    }
    /** Merge with the block below, if it lines up as a plain rectangle (same col start + col span). */
    fun mergeDown(tbl: JSONObject, r: Int, c: Int): JSONObject {
        val nr = rows(tbl).size
        val a = mergeAt(tbl, r, c) ?: intArrayOf(r, c, 1, 1)
        val sr = a[0]; val sc = a[1]; val rs = a[2]; val cs = a[3]
        val downRow = sr + rs
        if (downRow >= nr) return tbl
        val b = mergeAt(tbl, downRow, sc) ?: intArrayOf(downRow, sc, 1, 1)
        if (b[1] != sc || b[3] != cs) return tbl
        val merges = mergeList(tbl).filterNot { (it[0] == sr && it[1] == sc) || (it[0] == b[0] && it[1] == b[1]) } +
            listOf(intArrayOf(sr, sc, rs + b[2], cs))
        return withMerges(joinTexts(tbl, intArrayOf(sr, sc, sr + rs + b[2] - 1, sc + cs - 1)), merges)
    }
    fun unmerge(tbl: JSONObject, r: Int, c: Int): JSONObject {
        val a = mergeAt(tbl, r, c) ?: return tbl
        return withMerges(tbl, mergeList(tbl).filterNot { it[0] == a[0] && it[1] == a[1] })
    }

    // ---- multi-cell range (drag select): IntArray [r0, c0, r1, c1] inclusive, normalised, grown to whole merged blocks
    fun expandRange(tbl: JSONObject, a: Pair<Int, Int>, b: Pair<Int, Int>): IntArray {
        val nr = rows(tbl).size; val nc = cols(tbl).size
        var r0 = minOf(a.first, b.first).coerceIn(0, nr - 1); var r1 = maxOf(a.first, b.first).coerceIn(0, nr - 1)
        var c0 = minOf(a.second, b.second).coerceIn(0, nc - 1); var c1 = maxOf(a.second, b.second).coerceIn(0, nc - 1)
        var grew = true
        while (grew) {
            grew = false
            for (m in mergeList(tbl)) {
                val hit = m[0] <= r1 && m[0] + m[2] - 1 >= r0 && m[1] <= c1 && m[1] + m[3] - 1 >= c0
                if (hit && (m[0] < r0 || m[1] < c0 || m[0] + m[2] - 1 > r1 || m[1] + m[3] - 1 > c1)) {
                    r0 = minOf(r0, m[0]); c0 = minOf(c0, m[1]); r1 = maxOf(r1, m[0] + m[2] - 1); c1 = maxOf(c1, m[1] + m[3] - 1); grew = true
                }
            }
        }
        return intArrayOf(r0, c0, r1, c1)
    }
    fun clampRange(tbl: JSONObject, g: IntArray): IntArray = expandRange(tbl, g[0] to g[1], g[2] to g[3])
    fun rangeRect(tbl: JSONObject, g: IntArray, w: Float, h: Float): RectF {
        val colE = edges(cols(tbl), w); val rowE = edges(rows(tbl), h)
        return RectF(colE[g[1]], rowE[g[0]], colE[g[3] + 1], rowE[g[2] + 1])
    }
    /** One merged block over the whole range; the top-left cell's text is kept. */
    fun mergeRange(tbl: JSONObject, g: IntArray): JSONObject {
        if (g[0] == g[2] && g[1] == g[3]) return tbl
        val inside = { m: IntArray -> m[0] >= g[0] && m[1] >= g[1] && m[0] + m[2] - 1 <= g[2] && m[1] + m[3] - 1 <= g[3] }
        return withMerges(joinTexts(tbl, g), mergeList(tbl).filterNot(inside) + listOf(intArrayOf(g[0], g[1], g[2] - g[0] + 1, g[3] - g[1] + 1)))
    }
    fun deleteRows(tbl: JSONObject, r0: Int, r1: Int): JSONObject { var t = tbl; for (r in r1 downTo r0) t = deleteRow(t, r); return t }
    fun deleteCols(tbl: JSONObject, c0: Int, c1: Int): JSONObject { var t = tbl; for (c in c1 downTo c0) t = deleteCol(t, c); return t }

    /** Equalise rows (or columns) [from]..[to] so each gets the same share of what that range already occupied — total size is unchanged. */
    fun distribute(tbl: JSONObject, rowsAxis: Boolean, from: Int, to: Int): JSONObject {
        val f = if (rowsAxis) rows(tbl) else cols(tbl)
        val a = from.coerceIn(0, f.size - 1); val b = to.coerceIn(a, f.size - 1)
        val each = (a..b).sumOf { f[it].toDouble() } / (b - a + 1)
        val out = JSONObject(tbl.toString())
        out.put(if (rowsAxis) "rows" else "cols", JSONArray(f.mapIndexed { i, v -> if (i in a..b) each else v.toDouble() }))
        return out
    }
}
