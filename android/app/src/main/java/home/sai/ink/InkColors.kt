package home.sai.ink

/** Adaptive ink colours (wave 31): display-time only, like a browser's dark mode — stored colours never change. Mirrored by tools/adapt_test.py and server.py. */
var adaptInkOn = true   // mirrors Prefs.adaptInk (set in Prefs init/setter) so non-UI code (SVG export, thumbnails) can read it

/** HSL lightness flip toward the paper (light paper darkens L > 0.5, dark paper lightens L < 0.5), then a 3:1 contrast floor
 *  against black/white paper so saturated mids (yellow on white, blue on black) still read; hue, saturation and alpha kept. */
fun adaptInk(argb: Int, paperDark: Boolean): Int {
    val r = (argb shr 16 and 0xff) / 255f; val g = (argb shr 8 and 0xff) / 255f; val b = (argb and 0xff) / 255f
    val mx = maxOf(r, g, b); val mn = minOf(r, g, b); val l = (mx + mn) / 2f
    var l2 = if (if (paperDark) l < 0.5f else l > 0.5f) 1f - l else l
    if (l2 == l && readable(argb, paperDark)) return argb
    val d = mx - mn
    val s = if (d == 0f) 0f else d / (1f - Math.abs(2f * l - 1f))
    val h = when { d == 0f -> 0f; mx == r -> ((g - b) / d).mod(6f); mx == g -> (b - r) / d + 2f; else -> (r - g) / d + 4f }
    var out = hsl(argb, h, s, l2)
    repeat(20) { if (readable(out, paperDark)) return out; l2 = (l2 + if (paperDark) 0.03f else -0.03f).coerceIn(0f, 1f); out = hsl(argb, h, s, l2) }
    return out
}

private fun hsl(argb: Int, h: Float, s: Float, l: Float): Int {
    val c = (1f - Math.abs(2f * l - 1f)) * s
    val x = c * (1f - Math.abs(h.mod(2f) - 1f)); val m = l - c / 2f
    val (r1, g1, b1) = when (h.toInt()) { 0 -> Triple(c, x, 0f); 1 -> Triple(x, c, 0f); 2 -> Triple(0f, c, x); 3 -> Triple(0f, x, c); 4 -> Triple(x, 0f, c); else -> Triple(c, 0f, x) }
    fun ch(v: Float) = Math.round((v + m) * 255f).coerceIn(0, 255)
    return (argb and 0xff000000.toInt()) or (ch(r1) shl 16) or (ch(g1) shl 8) or ch(b1)
}

/** WCAG contrast ≥ 3 against black (lum ≥ 0.1) or white (lum ≤ 0.3) paper. */
private fun readable(argb: Int, paperDark: Boolean): Boolean {
    fun lin(v: Int) = (v / 255.0).let { if (it <= 0.04045) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
    val y = 0.2126 * lin(argb shr 16 and 0xff) + 0.7152 * lin(argb shr 8 and 0xff) + 0.0722 * lin(argb and 0xff)
    return if (paperDark) y >= 0.1 else y <= 0.3
}

/** One-tap light ↔ dark paper (top bar): every page background RGB-inverted, so a second tap restores it exactly; ink follows via adaptInk. */
fun invertBg(hex: String) = colourHex(parseColour(hex) xor 0xffffff)
fun Doc.flipPaper() { tpl = tpl.copy(bg = invertBg(tpl.bg)); ptpl.replaceAll { _, t -> t.copy(bg = invertBg(t.bg)) } }

/** [argb] adapted when the setting is on. */
fun adaptOn(argb: Int, paperDark: Boolean) = if (adaptInkOn) adaptInk(argb, paperDark) else argb

private val HEXC = Regex("#[0-9a-fA-F]{3}|#[0-9a-fA-F]{6}|#[0-9a-fA-F]{8}")
/** Hex string (#rgb | #rrggbb | #aarrggbb) adapted; anything else passes through. Setting off = unchanged. */
fun adaptHex(hex: String, paperDark: Boolean): String {
    if (!adaptInkOn || !HEXC.matches(hex)) return hex
    val a = adaptInk(parseColour(hex) or (0xff shl 24), paperDark)
    return if (hex.length == 9) "#" + hex.substring(1, 3) + colourHex(a).substring(1) else colourHex(a)
}

/** Highlighters are exempt (meant to be light and translucent). */
fun adaptedStroke(s: StrokeData, paperDark: Boolean) = if (!adaptInkOn || s.t == "hl") s else s.copy(c = adaptHex(s.c, paperDark))
