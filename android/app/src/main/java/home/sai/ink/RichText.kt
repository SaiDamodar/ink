package home.sai.ink

import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import org.json.JSONArray
import org.json.JSONObject

/**
 * Rich text for text/sticky elements. Stored as optional `Element.spans` = [{"s":start,"e":end,"b":true,"i":true,"u":true,"st":true}]
 * next to the plain `text` (older readers ignore it). In memory a style is one flag int per character
 * (B=1, I=2, U=4, S=8), which keeps insert/delete reconciliation trivial.
 */
object RichText {
    const val B = 1; const val I = 2; const val U = 4; const val S = 8

    fun flagsFrom(text: String, spans: JSONArray?): IntArray {
        val f = IntArray(text.length)
        if (spans == null) return f
        for (k in 0 until spans.length()) {
            val o = spans.optJSONObject(k) ?: continue
            val bits = (if (o.optBoolean("b")) B else 0) or (if (o.optBoolean("i")) I else 0) or
                (if (o.optBoolean("u")) U else 0) or (if (o.optBoolean("st")) S else 0)
            for (p in o.optInt("s").coerceAtLeast(0) until o.optInt("e").coerceAtMost(text.length)) f[p] = f[p] or bits
        }
        return f
    }

    /** Runs of equal non-zero flags, or null when nothing is styled (so the field is omitted). */
    fun toSpans(flags: IntArray): JSONArray? {
        val out = JSONArray(); var i = 0
        while (i < flags.size) {
            val fl = flags[i]; var j = i
            while (j < flags.size && flags[j] == fl) j++
            if (fl != 0) {
                val o = JSONObject().put("s", i).put("e", j)
                if (fl and B != 0) o.put("b", true)
                if (fl and I != 0) o.put("i", true)
                if (fl and U != 0) o.put("u", true)
                if (fl and S != 0) o.put("st", true)
                out.put(o)
            }
            i = j
        }
        return if (out.length() == 0) null else out
    }

    /** Flags for [new] after an edit of [old]: keeps the untouched prefix/suffix, inserted chars inherit the style before them. */
    fun reconcile(flags: IntArray, old: String, new: String): IntArray {
        var p = 0
        while (p < old.length && p < new.length && old[p] == new[p]) p++
        var s = 0
        while (s < old.length - p && s < new.length - p && old[old.length - 1 - s] == new[new.length - 1 - s]) s++
        val inherit = if (p > 0) flags[p - 1] else 0
        val out = IntArray(new.length)
        for (k in 0 until p) out[k] = flags[k]
        for (k in p until new.length - s) out[k] = inherit
        for (k in 0 until s) out[new.length - s + k] = flags[old.length - s + k]
        return out
    }

    /** Toggle [bit] over [from, to): cleared if every char already has it, otherwise set on all. */
    fun toggle(flags: IntArray, from: Int, to: Int, bit: Int): IntArray {
        val a = from.coerceIn(0, flags.size); val b = to.coerceIn(a, flags.size)
        if (a == b) return flags
        val all = (a until b).all { flags[it] and bit != 0 }
        val out = flags.copyOf()
        for (k in a until b) out[k] = if (all) out[k] and bit.inv() else out[k] or bit
        return out
    }

    fun spannable(text: String, spans: JSONArray?): CharSequence {
        if (spans == null) return text
        val f = flagsFrom(text, spans)
        val sp = SpannableString(text)
        var i = 0
        while (i < f.size) {
            val fl = f[i]; var j = i
            while (j < f.size && f[j] == fl) j++
            val style = when {
                fl and B != 0 && fl and I != 0 -> Typeface.BOLD_ITALIC
                fl and B != 0 -> Typeface.BOLD
                fl and I != 0 -> Typeface.ITALIC
                else -> -1
            }
            if (style >= 0) sp.setSpan(StyleSpan(style), i, j, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (fl and U != 0) sp.setSpan(UnderlineSpan(), i, j, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (fl and S != 0) sp.setSpan(StrikethroughSpan(), i, j, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            i = j
        }
        return sp
    }
}
