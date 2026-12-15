package home.sai.ink

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

// Same JSON note format as the web app and ~/dev/ink/server.py: page units, page width = 1000.
const val PAGE_W = 1000f
const val PAGE_H = 1414f
const val GUT = 40f   // two-page spread gutter, world units

data class Tpl(
    val kind: String = "rule",      // blank | rule | grid | dot | cornell | legal | pdf | calendar | weekly | todo | timetable
    val bg: String = "#000000",
    val density: Int = 6,
    val lw: Int = 4,
    val date: String = "",          // ISO yyyy-MM-dd for calendar | weekly | todo | timetable ("" = today)
    val layer: String = "",         // custom template: {"strokes":[...],"elements":[...]} page-0 JSON drawn as fixed background on every page
) {
    val gap get() = 7.27f * density
    val dark get() = luminance(parseColour(bg)) < 0.5f
    fun toJson() = JSONObject().put("kind", kind).put("bg", bg).put("density", density).put("lw", lw).also { if (date.isNotEmpty()) it.put("date", date); if (layer.isNotEmpty()) it.put("layer", JSONObject(layer)) }

    companion object {
        fun from(o: JSONObject?) = if (o == null) Tpl() else Tpl(
            o.optString("kind", "rule"), o.optString("bg", "#000000"), o.optInt("density", 6), o.optInt("lw", 4), o.optString("date", ""), o.optJSONObject("layer")?.toString() ?: "",
        )
    }
}

/** One stroke. pts = [x, y, pressure] in page units. `pk` = natural | ball | cal; `t` = pen | hl. */
data class StrokeData(
    val t: String = "pen",
    val c: String = "#f2f2f2",
    val w: Float = 2.4f,
    val pts: List<FloatArray>,
    val pk: String? = null,
    val sens: Int? = null,
    val pressured: Boolean = false,   // legacy web strokes
    val ts: Long? = null,             // wall-clock ms when the stroke began (mock / session replay)
    val dur: Int? = null,             // ms from pen-down to pen-up
    val g: String? = null,            // group id (optional): strokes/elements sharing one id select as a unit
    val ls: String? = null,           // line style: "dash" | "dot" (null = solid)
    val link: String? = null,         // "note:<folder>/<name>" | "page:<1-based>" | "http(s)://…" — see NoteCanvas.followLink
    val bm: String? = null,           // hl blend mode: multiply | darken | lighten (null = normal)
) {
    fun toJson(): JSONObject {
        val o = JSONObject().put("t", t).put("c", c).put("w", w.toDouble())
        val a = JSONArray()
        for (p in pts) a.put(JSONArray().put(r1(p[0])).put(r1(p[1])).put(Math.round(p[2] * 100) / 100.0))
        o.put("pts", a)
        pk?.let { o.put("pk", it) }
        sens?.let { o.put("sens", it) }
        if (pressured) o.put("pressured", true)
        ts?.let { o.put("ts", it) }; dur?.let { o.put("dur", it) }
        g?.let { o.put("g", it) }; link?.let { o.put("link", it) }; ls?.let { o.put("ls", it) }; bm?.let { o.put("bm", it) }
        return o
    }

    companion object {
        private fun r1(v: Float) = Math.round(v * 10) / 10.0
        fun from(o: JSONObject): StrokeData {
            val a = o.getJSONArray("pts")
            val pts = List(a.length()) { i ->
                val p = a.getJSONArray(i)
                floatArrayOf(p.getDouble(0).toFloat(), p.getDouble(1).toFloat(), p.optDouble(2, 0.5).toFloat())
            }
            return StrokeData(
                o.optString("t", "pen"), o.optString("c", "#f2f2f2"), o.optDouble("w", 2.4).toFloat(), pts,
                if (o.has("pk")) o.getString("pk") else null,
                if (o.has("sens")) o.getInt("sens") else null,
                o.optBoolean("pressured", false),
                if (o.has("ts")) o.getLong("ts") else null,
                if (o.has("dur")) o.getInt("dur") else null,
                if (o.has("g")) o.getString("g") else null,
                link = o.optString("link").ifEmpty { null },
                ls = o.optString("ls").ifEmpty { null },
                bm = o.optString("bm").ifEmpty { null },
            )
        }
    }
}

/**
 * Non-ink objects on the page (page units). type = text | sticky | image | tape | shape.
 * shape (Notewise F3: a parametric object, not ink): `kind` rect | ellipse | tri | poly | line | arrow | curve,
 * outline colour `c`, width `size`, fill `bg` (null = none), `pts` = vertices / line ends as 0..1 fractions of the box.
 */
data class Element(
    val id: String = "e" + java.lang.Long.toString(System.nanoTime(), 36),
    val type: String,
    val x: Float, val y: Float, val w: Float, val h: Float,
    val text: String = "",
    val size: Float = 28f,
    val c: String? = null,        // text colour (text/sticky) or tape colour
    val bg: String? = null,       // sticky background
    val file: String? = null,     // image asset file name
    val rot: Float = 0f,          // degrees clockwise about the box centre, any angle; x/y/w/h is the unrotated box
    val kind: String? = null,     // shape kind
    val pts: List<FloatArray> = emptyList(),   // shape points, fractions of the unrotated box
    val ts: Long? = System.currentTimeMillis(),   // when it was put on the page
    val lt: String? = null,       // shape outline: solid (default) | dash | dot | dashdot
    val heads: String? = null,    // line/arrow/curve ends: none | end | both (arrow kind defaults to "end")
    // connector ends (type "connector", F4/F12): {"id","fx","fy"} box fraction of the target, {"id","center":true},
    // or {"x","y"} a free point. Kept as raw JSON, not a dedicated class, to match every other Element field.
    val cfrom: JSONObject? = null,
    val cto: JSONObject? = null,
    val tbl: JSONObject? = null,  // table (type = "table"): {"rows":[fracs],"cols":[fracs],"cells":{"r,c":{"t":text}},"merge":[[r,c,rs,cs]]} — see Table.kt
    val g: String? = null,        // group id (optional): elements sharing one id select as a unit with strokes of the same g
    val lock: Boolean = false,    // locked: not selectable by tap/lasso, not movable, not erasable (ToolboxQuickControlFragment.M1)
    val link: String? = null,     // same format as StrokeData.link
    val tex: String? = null,      // image rendered from LaTeX by the laptop (/api/latex): the source, so it can be edited and re-rendered
    val spans: JSONArray? = null, // rich text runs for text/sticky: [{"s","e","b","i","u","st"}] — see RichText.kt
    val clip: JSONObject? = null, // image crop, non-destructive: {"shape":"oval"} | {"shape":"rect","r":[l,t,r,b]} | {"shape":"path","pts":[[x,y]..]}, element-local 0..1 (ImageClip.kt)
    val op: Int? = null,          // image opacity 10..100 (null = 100)
    val bw: Float = 0f,           // image border width in element units (0 = none)
    val bc: String? = null,       // image border colour
    val rad: Float = 0f,          // image corner radius in element units (applies to no-clip / rect-clip only)
    val route: String? = null,    // connector path: null/"straight" | "elbow" | "curved" (older readers ignore it and draw straight)
    val hs: String? = null,       // connector start cap: none | arrow | tri | circle | rect | diamond | bar (null = derive from `heads`)
    val he: String? = null,       // connector end cap, same values
    val sp: JSONObject? = null,   // shape params / sticky state (Wave20.kt): {"n"} sides, {"sn","ir"} star, {"cr":[fractions]} corner radii, {"mw","mh"} minimized sticky's real size
    val grad: String? = null,     // shape fill gradient: "lin" | "rad" (null = solid `bg`); second colour in bg2 (Wave21.kt)
    val bg2: String? = null,
    val va: String? = null,       // text/sticky vertical alignment: "m" | "b" (null = top)
    val fold: Boolean = false,    // sticky dog-ear corner
    val alt: String? = null,      // table: colour of every other row (Wave22.kt)
    val pat: String? = null,      // tape pattern: dots | lines | grid
    val ff: String? = null,       // text/sticky font family (Android system family name)
    val al: String? = null,       // text/sticky horizontal alignment: "c" | "r" (null = left) (Wave23.kt)
    val pd: Float = 0f,           // text/sticky extra inner padding (Wave23.kt)
    val sh: Boolean = false,      // table: soft shadow under the grid lines (Wave27.kt)
    val orig: String? = null,     // image: original file name before "Remove background" (BgRemove.kt); `file` is then the PNG cut-out
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("type", type).put("x", x.toDouble()).put("y", y.toDouble())
        .put("w", w.toDouble()).put("h", h.toDouble()).put("text", text).put("size", size.toDouble())
        .also { o -> c?.let { o.put("c", it) }; bg?.let { o.put("bg", it) }; file?.let { o.put("file", it) }; if (rot != 0f) o.put("rot", rot.toDouble())
            kind?.let { o.put("kind", it) }; ts?.let { o.put("ts", it) }
            lt?.let { o.put("lt", it) }; heads?.let { o.put("heads", it) }; tbl?.let { o.put("tbl", it) }
            cfrom?.let { o.put("cfrom", it) }; cto?.let { o.put("cto", it) }
            g?.let { o.put("g", it) }; if (lock) o.put("lock", true); link?.let { o.put("link", it) }; tex?.let { o.put("tex", it) }
            spans?.let { o.put("spans", it) }
            clip?.let { o.put("clip", it) }
            op?.let { o.put("op", it) }; if (bw > 0f) o.put("bw", bw.toDouble()); bc?.let { o.put("bc", it) }; if (rad > 0f) o.put("rad", rad.toDouble())
            route?.let { o.put("route", it) }; hs?.let { o.put("hs", it) }; he?.let { o.put("he", it) }; sp?.let { o.put("sp", it) }
            grad?.let { o.put("grad", it) }; bg2?.let { o.put("bg2", it) }; va?.let { o.put("va", it) }; if (fold) o.put("fold", true)
            alt?.let { o.put("alt", it) }; pat?.let { o.put("pat", it) }; ff?.let { o.put("ff", it) }
            al?.let { o.put("al", it) }; if (pd > 0f) o.put("pd", pd.toDouble()); if (sh) o.put("sh", true); orig?.let { o.put("orig", it) }
            if (pts.isNotEmpty()) o.put("pts", JSONArray().also { a -> pts.forEach { p -> a.put(JSONArray().put(Math.round(p[0] * 10000) / 10000.0).put(Math.round(p[1] * 10000) / 10000.0)) } }) }
    fun moved(dx: Float, dy: Float) = copy(x = x + dx, y = y + dy, pts = if (type == "connector" && pts.isNotEmpty()) pts.map { floatArrayOf(it[0] + dx, it[1] + dy) } else pts)   // connector waypoints are world points
    val cx get() = x + w / 2
    val cy get() = y + h / 2
    /** Hit test in the element's own (unrotated) frame. */
    fun contains(px: Float, py: Float): Boolean {
        if (rot == 0f) return px in x..(x + w) && py in y..(y + h)
        val a = Math.toRadians(-rot.toDouble()); val dx = px - cx; val dy = py - cy
        val lx = (dx * Math.cos(a) - dy * Math.sin(a)).toFloat() + cx; val ly = (dx * Math.sin(a) + dy * Math.cos(a)).toFloat() + cy
        return lx in x..(x + w) && ly in y..(y + h)
    }
    /** The four corners after rotation, clockwise from top-left. */
    fun corners(): List<FloatArray> {
        val a = Math.toRadians(rot.toDouble()); val c = Math.cos(a).toFloat(); val s = Math.sin(a).toFloat()
        return listOf(floatArrayOf(-w / 2, -h / 2), floatArrayOf(w / 2, -h / 2), floatArrayOf(w / 2, h / 2), floatArrayOf(-w / 2, h / 2))
            .map { (lx, ly) -> floatArrayOf(cx + lx * c - ly * s, cy + lx * s + ly * c) }
    }

    companion object {
        fun from(o: JSONObject) = Element(o.optString("id"), o.optString("type"), o.optDouble("x").toFloat(), o.optDouble("y").toFloat(),
            o.optDouble("w").toFloat(), o.optDouble("h").toFloat(), o.optString("text"), o.optDouble("size", 28.0).toFloat(),
            o.optString("c").ifEmpty { null }, o.optString("bg").ifEmpty { null }, o.optString("file").ifEmpty { null }, o.optDouble("rot", 0.0).toFloat(),
            o.optString("kind").ifEmpty { null },
            o.optJSONArray("pts")?.let { a -> List(a.length()) { i -> a.getJSONArray(i).let { p -> floatArrayOf(p.getDouble(0).toFloat(), p.getDouble(1).toFloat()) } } } ?: emptyList(),
            if (o.has("ts")) o.getLong("ts") else null,
            o.optString("lt").ifEmpty { null }, o.optString("heads").ifEmpty { null },
            o.optJSONObject("cfrom"), o.optJSONObject("cto"), o.optJSONObject("tbl"),
            o.optString("g").ifEmpty { null }, o.optBoolean("lock", false), o.optString("link").ifEmpty { null }, o.optString("tex").ifEmpty { null },
            o.optJSONArray("spans"), o.optJSONObject("clip"),
            if (o.has("op")) o.getInt("op") else null, o.optDouble("bw", 0.0).toFloat(), o.optString("bc").ifEmpty { null }, o.optDouble("rad", 0.0).toFloat(),
            o.optString("route").ifEmpty { null }, o.optString("hs").ifEmpty { null }, o.optString("he").ifEmpty { null }, o.optJSONObject("sp"),
            o.optString("grad").ifEmpty { null }, o.optString("bg2").ifEmpty { null }, o.optString("va").ifEmpty { null }, o.optBoolean("fold", false),
            o.optString("alt").ifEmpty { null }, o.optString("pat").ifEmpty { null }, o.optString("ff").ifEmpty { null },
            o.optString("al").ifEmpty { null }, o.optDouble("pd", 0.0).toFloat(), o.optBoolean("sh", false), o.optString("orig").ifEmpty { null })
    }
}

/** A named section of a note: tapping it scrolls to `page` (0-based). Not a separate canvas. */
data class NoteTab(val name: String, val page: Int) {
    fun toJson(): JSONObject = JSONObject().put("name", name).put("page", page)
    companion object { fun from(o: JSONObject) = NoteTab(o.optString("name"), o.optInt("page")) }
}

/** One outline entry (Notewise "Outline" tab): flat list + `level` = simplest tree. `pdf` = read-only, came from the PDF's own TOC. */
data class OutlineEntry(val title: String, val page: Int, val level: Int, val pdf: Boolean = false) {
    fun toJson(): JSONObject = JSONObject().put("title", title).put("page", page).put("level", level).also { if (pdf) it.put("pdf", true) }
    companion object {
        fun from(o: JSONObject) = OutlineEntry(o.optString("title"), o.optInt("page"), o.optInt("level"), o.optBoolean("pdf", false))
    }
}

/** One time-aligned line of a recording's transcript (server.py POST /api/transcribe, Gemini on Vertex). */
data class TranscriptSegment(val startS: Double, val endS: Double, val text: String) {
    fun toJson(): JSONObject = JSONObject().put("start_s", startS).put("end_s", endS).put("text", text)
    companion object {
        fun from(o: JSONObject) = TranscriptSegment(o.optDouble("start_s", 0.0), o.optDouble("end_s", 0.0), o.optString("text"))
    }
}

/** Audio recorded while writing. `file` is the .m4a name in the note's assets dir, `start`/`durMs` place it
 *  on the wall clock so a stroke's `ts` can be located inside it. `gaps` are wall-clock [start,end] spans where
 *  recording was paused (Notewise `hw.d.h`/`f`) — the encoder skips them, so `durMs` already excludes them, and
 *  a stroke's `ts` needs the same spans subtracted to land at the right spot in the (shorter) audio file.
 *  `transcript` is null until "Transcribe" is tapped (Wave 3, Notewise `j00.u.m`); empty list = no speech found. */
data class Recording(val file: String, val start: Long, val durMs: Long, val name: String, val gaps: List<LongArray> = emptyList(),
                      val transcript: List<TranscriptSegment>? = null,
                      val clipS: Int = 0, val clipE: Int = 0) {   // clip: play only [clipS, clipE] ms of the audio file; clipE 0 = to the end
    fun toJson(): JSONObject = JSONObject().put("file", file).put("start", start).put("durMs", durMs).put("name", name)
        .also { o -> if (gaps.isNotEmpty()) o.put("gaps", JSONArray().also { a -> gaps.forEach { g -> a.put(JSONArray().put(g[0]).put(g[1])) } }) }
        .also { o -> if (clipS > 0) o.put("clipS", clipS); if (clipE > 0) o.put("clipE", clipE) }
        .also { o -> transcript?.let { t -> o.put("transcript", JSONArray().also { a -> t.forEach { a.put(it.toJson()) } }) } }
    val gapsMs get() = gaps.sumOf { it[1] - it[0] }
    /** Wall-clock time this recording (including any paused stretches) ends. */
    val wallEnd get() = start + durMs + gapsMs
    /** Position inside the gap-free audio file for a wall-clock timestamp, e.g. tap-to-seek from a stroke. */
    fun audioPos(wallMs: Long): Int {
        var off = wallMs - start
        for (g in gaps) if (wallMs > g[0]) off -= (minOf(wallMs, g[1]) - g[0])
        return off.toInt().coerceIn(0, durMs.toInt())
    }
    /** Inverse of [audioPos]: the wall-clock time a position inside the (gap-free) audio file lands at —
     *  used to dim not-yet-reached strokes while a recording plays (Wave 4, Notewise `hw.d.b`).
     *  ponytail: doesn't special-case a position that itself falls inside a gap (writing while paused is
     *  rare and the miss is at most one gap's length) — tighten if the highlight visibly drifts. */
    fun wallAt(posMs: Int): Long {
        var wall = start + posMs
        var removed = 0L
        for (g in gaps) {
            val trimmedGapPos = g[0] - start - removed
            if (posMs > trimmedGapPos) { val gd = g[1] - g[0]; wall += gd; removed += gd }
        }
        return wall
    }
    companion object {
        fun from(o: JSONObject) = Recording(o.optString("file"), o.optLong("start"), o.optLong("durMs"), o.optString("name"),
            o.optJSONArray("gaps")?.let { a -> List(a.length()) { i -> a.getJSONArray(i).let { g -> longArrayOf(g.getLong(0), g.getLong(1)) } } } ?: emptyList(),
            o.optJSONArray("transcript")?.let { a -> List(a.length()) { i -> TranscriptSegment.from(a.getJSONObject(i)) } },
            o.optInt("clipS"), o.optInt("clipE"))
    }
}

/** On-device handwriting recognition (Handwriting.kt, ML Kit Digital Ink): one entry per recognised line.
 *  `box` = [l,t,r,b] in page units, y relative to the page (0..PAGE_H, not the doc-wide y).
 *  `ids` reserved for the strokes that made the line, once strokes carry a stable id — always null today. */
data class OcrEntry(val page: Int, val text: String, val box: FloatArray, val ids: List<String>? = null) {
    fun toJson(): JSONObject = JSONObject().put("page", page).put("text", text)
        .put("box", JSONArray().put(box[0].toDouble()).put(box[1].toDouble()).put(box[2].toDouble()).put(box[3].toDouble()))
        .also { o -> ids?.let { o.put("ids", JSONArray(it)) } }
    companion object {
        fun from(o: JSONObject): OcrEntry {
            val b = o.getJSONArray("box")
            return OcrEntry(o.optInt("page"), o.optString("text"),
                floatArrayOf(b.getDouble(0).toFloat(), b.getDouble(1).toFloat(), b.getDouble(2).toFloat(), b.getDouble(3).toFloat()),
                o.optJSONArray("ids")?.let { a -> List(a.length()) { i -> a.getString(i) } })
        }
    }
}

class Doc(
    var strokes: MutableList<StrokeData> = mutableListOf(),
    var pages: Int = 1,
    var tpl: Tpl = Tpl(),
    var pdf: Boolean = false,          // background pages come from <note>.pdf
    var elements: MutableList<Element> = mutableListOf(),
    var fav: Boolean = false,
    var marks: MutableSet<Int> = mutableSetOf(),   // bookmarked pages (0-based) — the note's outline
    var outline: MutableList<OutlineEntry> = mutableListOf(),   // PDF TOC (pdf=true) merged with user entries, doc order
    var web: JSONObject? = null,       // web page note: {"file": "<zip in assets>", "entry": "index.html", "thumb": "<jpg>"}
    var recordings: MutableList<Recording> = mutableListOf(),
    var ocr: MutableList<OcrEntry> = mutableListOf(),   // Handwriting.kt: recognised lines, refreshed after idle
    var tags: MutableList<String> = mutableListOf(),   // library:tag — names only; colour lives in TagStore (device-local)
    var tabs: MutableList<NoteTab> = mutableListOf(),   // named sections = page anchors; older readers carry the key via `extra`
    // fields this version doesn't know, carried through untouched: an older app once saved a note
    // without "web" and synced the loss back to the laptop
    val extra: JSONObject = JSONObject(),
    var lang: String? = null,          // handwriting language hint (Prefs.hwLang) the laptop passes to Gemini when transcribing; null = auto
    var ptpl: MutableMap<Int, Tpl> = mutableMapOf(),   // per-page template override (0-based page); pages absent here use [tpl]
    var cover: String? = null,         // asset file shown as the home-grid thumbnail instead of page 1
    var pmap: MutableList<Int>? = null,   // PDF notes: note page -> 0-based PDF page, -1 = blank page; null = identity
) {
    /** PDF page behind note page [p]; -1 = blank (draw the template). */
    fun pdfPage(p: Int): Int = if (!pdf) -1 else pmap?.getOrNull(p) ?: p
    fun toJson(): JSONObject {
        val a = JSONArray(); strokes.forEach { a.put(it.toJson()) }
        val e = JSONArray(); elements.forEach { e.put(it.toJson()) }
        val ol = JSONArray(); outline.forEach { ol.put(it.toJson()) }
        val rec = JSONArray(); recordings.forEach { rec.put(it.toJson()) }
        val oc = JSONArray(); ocr.forEach { oc.put(it.toJson()) }
        return JSONObject().put("strokes", a).put("pages", pages).put("tpl", tpl.toJson()).put("pdf", pdf).put("elements", e).put("fav", fav).put("marks", JSONArray(marks.sorted())).put("outline", ol)
            .put("recordings", rec).put("ocr", oc).put("tags", JSONArray(tags))
            .also { o -> if (tabs.isNotEmpty()) o.put("tabs", JSONArray().also { a -> tabs.forEach { a.put(it.toJson()) } }) }
            .also { o -> if (ptpl.isNotEmpty()) o.put("ptpl", JSONObject().also { m -> ptpl.forEach { (p, t) -> m.put(p.toString(), t.toJson()) } }) }
            .also { o -> pmap?.let { m -> o.put("pmap", JSONArray(m)) } }
            .also { o -> cover?.let { o.put("cover", it) }; lang?.let { o.put("lang", it) }; web?.let { o.put("web", it) }; extra.keys().forEach { k -> if (!o.has(k)) o.put(k, extra.get(k)) } }
    }

    companion object {
        private val KNOWN = setOf("strokes", "pages", "tpl", "pdf", "elements", "fav", "marks", "outline", "web", "recordings", "ocr", "tags", "tabs", "lang", "ptpl", "cover", "pmap")
        fun from(s: String): Doc {
            val o = JSONObject(s)
            val a = o.optJSONArray("strokes") ?: JSONArray()
            val e = o.optJSONArray("elements") ?: JSONArray()
            val ol = o.optJSONArray("outline") ?: JSONArray()
            val rec = o.optJSONArray("recordings") ?: JSONArray()
            val oc = o.optJSONArray("ocr") ?: JSONArray()
            val tg = o.optJSONArray("tags") ?: JSONArray()
            val tb = o.optJSONArray("tabs") ?: JSONArray()
            return Doc(
                MutableList(a.length()) { StrokeData.from(a.getJSONObject(it)) },
                o.optInt("pages", 1), Tpl.from(o.optJSONObject("tpl")), o.optBoolean("pdf", false),
                MutableList(e.length()) { Element.from(e.getJSONObject(it)) }, o.optBoolean("fav", false),
                o.optJSONArray("marks")?.let { m -> MutableList(m.length()) { m.getInt(it) }.toMutableSet() } ?: mutableSetOf(),
                MutableList(ol.length()) { OutlineEntry.from(ol.getJSONObject(it)) },
                o.optJSONObject("web"),
                MutableList(rec.length()) { Recording.from(rec.getJSONObject(it)) },
                MutableList(oc.length()) { OcrEntry.from(oc.getJSONObject(it)) },
                MutableList(tg.length()) { tg.getString(it) },
                MutableList(tb.length()) { NoteTab.from(tb.getJSONObject(it)) },
                JSONObject().also { x -> o.keys().forEach { k -> if (k !in KNOWN) x.put(k, o.get(k)) } },
                o.optString("lang").ifEmpty { null },
                o.optJSONObject("ptpl")?.let { m -> m.keys().asSequence().mapNotNull { k -> k.toIntOrNull()?.let { it to Tpl.from(m.optJSONObject(k)) } }.toMap().toMutableMap() } ?: mutableMapOf(),
                o.optString("cover").ifEmpty { null },
                o.optJSONArray("pmap")?.let { m -> MutableList(m.length()) { m.getInt(it) } },
            )
        }
    }
}

/** Notewise's shared folder/tag colour palette (kz.a's colors_recycler_view and j00.u.k's folder
 *  color_picker_button use the same six swatches — folder_color_{blue,green,orange,purple,red,yellow}). */
val TAG_PALETTE = listOf("#61a0ff", "#80dc78", "#ff9200", "#e371ff", "#ff6a61", "#ffc52f")

/** Tag name -> hex colour. Colour is decorative only: the names that matter for filtering live on each note's
 *  Doc.tags, which already syncs to the laptop like every other note field. Neither folders nor any other
 *  app-wide setting has a synced-metadata channel today (server.py's api/folder is just mkdir), so this
 *  registry — like FolderColours below — stays device-local in Prefs rather than growing one just for this. */
object TagStore {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("ink", Context.MODE_PRIVATE)
    fun all(ctx: Context): Map<String, String> {
        val o = JSONObject(prefs(ctx).getString("tagColours", "{}")!!)
        return LinkedHashMap<String, String>().apply { o.keys().forEach { put(it, o.getString(it)) } }
    }
    private fun save(ctx: Context, m: Map<String, String>) {
        val o = JSONObject(); m.forEach { (k, v) -> o.put(k, v) }
        prefs(ctx).edit().putString("tagColours", o.toString()).apply()
    }
    fun setColour(ctx: Context, name: String, hex: String) { save(ctx, all(ctx) + (name to hex)) }
    /** Registry colour if set, else a stable pick from the palette so an untouched tag (e.g. one the CLI's
     *  `ink tag` created) still renders a consistent dot instead of always the same default. */
    fun colourOf(registry: Map<String, String>, name: String) = registry[name] ?: TAG_PALETTE[Math.floorMod(name.hashCode(), TAG_PALETTE.size)]
}
val TAG_NAME_RE = Regex("^[\\w ]{1,100}$")   // Notewise: alphanumeric + spaces, 1-100 chars

/** Folder path -> hex colour, or absent = no colour. Same device-local reasoning as TagStore. */
object FolderColours {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("ink", Context.MODE_PRIVATE)
    fun all(ctx: Context): Map<String, String> {
        val o = JSONObject(prefs(ctx).getString("folderColours", "{}")!!)
        return LinkedHashMap<String, String>().apply { o.keys().forEach { put(it, o.getString(it)) } }
    }
    fun get(ctx: Context, folder: String): String? = all(ctx)[folder]
    fun set(ctx: Context, folder: String, hex: String?) {
        val m = if (hex == null) all(ctx) - folder else all(ctx) + (folder to hex)
        val o = JSONObject(); m.forEach { (k, v) -> o.put(k, v) }
        prefs(ctx).edit().putString("folderColours", o.toString()).apply()
    }
}

object FolderPins {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("ink", Context.MODE_PRIVATE)
    fun all(ctx: Context): Set<String> = prefs(ctx).getStringSet("pinnedFolders", emptySet())!!.toSet()
    fun toggle(ctx: Context, f: String): Set<String> =
        all(ctx).let { if (f in it) it - f else it + f }.also { prefs(ctx).edit().putStringSet("pinnedFolders", it).apply() }
}

fun parseColour(hex: String): Int = try {
    android.graphics.Color.parseColor(if (hex.length == 4) "#" + hex.drop(1).map { "$it$it" }.joinToString("") else hex)
} catch (_: IllegalArgumentException) { 0xFFF2F2F2.toInt() }

fun luminance(c: Int): Float {
    val r = (c shr 16 and 0xff) / 255f; val g = (c shr 8 and 0xff) / 255f; val b = (c and 0xff) / 255f
    return 0.299f * r + 0.587f * g + 0.114f * b
}

fun mix(a: Int, b: Int, f: Float): Int {
    fun ch(s: Int) = (((a shr s and 0xff) + ((b shr s and 0xff) - (a shr s and 0xff)) * f).toInt()) and 0xff
    return (0xff shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
}

fun colourHex(c: Int) = String.format("#%06x", c and 0xffffff)

val NAME_RE = Regex("^[\\w][\\w .,()&+-]{0,79}$")   // mirrors server.py safe()
fun validName(n: String) = NAME_RE.matches(n) && n.trim() == n
