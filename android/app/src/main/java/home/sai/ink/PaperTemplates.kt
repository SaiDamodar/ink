package home.sai.ink

import android.graphics.Canvas
import android.graphics.Paint
import java.time.LocalDate

// Procedural dated paper (calendar / weekly / to-do / timetable). Everything is page units (page = 1000 x 1414),
// laid out once per Tpl and drawn by NoteCanvas.drawPaper and the template picker preview. Page 0 only.
val DATED_KINDS = setOf("calendar", "weekly", "todo", "timetable")

class PaperText(val s: String, val x: Float, val y: Float, val size: Float, val align: Paint.Align)
class PaperLayout(val lines: List<FloatArray>, val texts: List<PaperText>)   // line = x0,y0,x1,y1; axis-aligned

private val MONTHS = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
private val DAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

fun tplDate(t: Tpl): LocalDate = runCatching { LocalDate.parse(t.date) }.getOrElse { LocalDate.now() }

private fun short(d: LocalDate) = "${d.dayOfMonth} ${MONTHS[d.monthValue - 1].take(3)}"
private fun long(d: LocalDate) = "${DAYS[d.dayOfWeek.value - 1]}, ${d.dayOfMonth} ${MONTHS[d.monthValue - 1]} ${d.year}"

/** Picker label for the chosen date of a dated kind. */
fun tplDateLabel(t: Tpl): String {
    val d = tplDate(t)
    return when (t.kind) {
        "calendar" -> "${MONTHS[d.monthValue - 1]} ${d.year}"
        "weekly" -> "Week of ${short(d.minusDays(d.dayOfWeek.value - 1L))} ${d.year}"
        else -> "${DAYS[d.dayOfWeek.value - 1].take(3)} ${short(d)} ${d.year}"
    }
}

/** Step the date by one month (calendar), one week (weekly) or one day. */
fun tplShift(t: Tpl, dir: Int): Tpl {
    val d = tplDate(t)
    val n = dir.toLong()
    return t.copy(date = (when (t.kind) { "calendar" -> d.plusMonths(n); "weekly" -> d.plusWeeks(n); else -> d.plusDays(n) }).toString())
}

private var layoutCache: Pair<Tpl, PaperLayout?>? = null

fun paperLayout(t: Tpl): PaperLayout? {
    if (t.kind !in DATED_KINDS) return null
    layoutCache?.let { if (it.first == t) return it.second }
    val lay = buildLayout(t)
    layoutCache = t to lay
    return lay
}

private fun buildLayout(t: Tpl): PaperLayout {
    val lines = ArrayList<FloatArray>(); val texts = ArrayList<PaperText>()
    val m = 50f; val r = PAGE_W - m; val bottom = PAGE_H - 50f
    fun h(y: Float, x0: Float = m, x1: Float = r) { lines.add(floatArrayOf(x0, y, x1, y)) }
    fun v(x: Float, y0: Float, y1: Float) { lines.add(floatArrayOf(x, y0, x, y1)) }
    fun tx(s: String, x: Float, y: Float, size: Float, a: Paint.Align = Paint.Align.LEFT) { texts.add(PaperText(s, x, y, size, a)) }
    val d = tplDate(t)
    when (t.kind) {
        "calendar" -> {
            val first = d.withDayOfMonth(1)
            val lead = first.dayOfWeek.value - 1
            val rows = (lead + first.lengthOfMonth() + 6) / 7
            val cw = (r - m) / 7f; val ch = 190f; val top = 210f
            tx("${MONTHS[d.monthValue - 1]} ${d.year}", m, 120f, 58f)
            for (c in 0 until 7) tx(DAYS[c].take(3), m + cw * (c + 0.5f), top - 12f, 24f, Paint.Align.CENTER)
            h(top - 40f)
            for (i in 0..rows) h(top + i * ch)
            for (c in 0..7) v(m + c * cw, top - 40f, top + rows * ch)
            for (day in 1..first.lengthOfMonth()) {
                val i = lead + day - 1
                tx("$day", m + (i % 7) * cw + 8f, top + (i / 7) * ch + 26f, 20f)
            }
        }
        "weekly" -> {
            val mon = d.minusDays(d.dayOfWeek.value - 1L)
            tx("Week of ${short(mon)} - ${short(mon.plusDays(6))} ${mon.plusDays(6).year}", m, 100f, 44f)
            val top = 140f; val cw = (r - m) / 2f; val ch = (bottom - top) / 4f
            for (i in 0..4) h(top + i * ch)
            for (c in 0..2) v(m + c * cw, top, bottom)
            for (i in 0 until 8) {
                val x = m + (i % 2) * cw + 10f; val y = top + (i / 2) * ch + 30f
                if (i < 7) tx("${DAYS[i].take(3)} ${mon.plusDays(i.toLong()).dayOfMonth}", x, y, 26f) else tx("Notes", x, y, 26f)
            }
        }
        "todo" -> {
            tx(long(d), m, 110f, 44f)
            h(140f)
            val pitch = 58f; val top = 180f
            for (i in 0 until 20) {
                val y = top + i * pitch
                val x1 = m + 30f; val y0 = y + 14f; val y1 = y + 44f
                h(y0, m, x1); h(y1, m, x1); v(m, y0, y1); v(x1, y0, y1)
                h(y + pitch, m + 46f, r)
            }
        }
        "timetable" -> {
            tx("Study timetable  -  ${long(d)}", m, 100f, 38f)
            val top = 150f; val hdr = 40f; val rows = 18; val ch = (bottom - top - hdr) / rows
            val x1 = m + 110f; val x2 = r - 90f
            tx("Time", m + 10f, top + 28f, 22f); tx("Task", x1 + 10f, top + 28f, 22f); tx("Done", (x2 + r) / 2f, top + 28f, 22f, Paint.Align.CENTER)
            h(top)
            for (i in 0..rows) h(top + hdr + i * ch)
            for (x in listOf(m, x1, x2, r)) v(x, top, bottom)
            for (i in 0 until rows) tx("%02d:00".format(6 + i), m + 10f, top + hdr + i * ch + ch * 0.62f, 24f)
        }
    }
    return PaperLayout(lines, texts)
}

private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)

/** Draw a layout at [scale] px per page unit with page origin (ox, oy). Line thickness is fixed px [lw] like the ruled paper. */
fun drawPaperLayout(c: Canvas, lay: PaperLayout, paint: Paint, scale: Float, ox: Float, oy: Float, lw: Float, lineColour: Int, textColour: Int) {
    paint.style = Paint.Style.FILL; paint.color = lineColour
    for (l in lay.lines) {
        val x0 = l[0] * scale + ox; val y0 = l[1] * scale + oy
        c.drawRect(x0, y0, if (l[0] == l[2]) x0 + lw else l[2] * scale + ox, if (l[1] == l[3]) y0 + lw else l[3] * scale + oy, paint)
    }
    textPaint.color = textColour
    for (t in lay.texts) {
        val sz = t.size * scale
        if (sz < 4f) continue
        textPaint.textSize = sz; textPaint.textAlign = t.align
        c.drawText(t.s, t.x * scale + ox, t.y * scale + oy, textPaint)
    }
}
