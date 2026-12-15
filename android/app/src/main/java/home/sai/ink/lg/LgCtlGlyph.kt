package home.sai.ink.lg

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.material3.LocalContentColor

/**
 * controls/Icon.tsx: the kit's small stroke icon set (24 x 24 viewBox, round caps and joins, `currentColor`). The path data is
 * the source's, byte for byte (Icon.tsx `iconShapes`, shared with the canvas drawing of glass/draw.ts `drawIcon`).
 */
enum class LgCtlGlyphName(val key: String) {
    Sun("sun"), Moon("moon"), Plus("plus"), Minus("minus"), Check("check"), Close("close"), Search("search"), ArrowRight("arrow-right"),
    ChevronDown("chevron-down"), Settings("settings"), Bell("bell"), Volume("volume"), Sparkle("sparkle"),
}

private class Shape(val paths: List<String>, val circles: List<FloatArray> = emptyList())

private val shapes: Map<LgCtlGlyphName, Shape> = mapOf(
    LgCtlGlyphName.Sun to Shape(listOf("M12 2.5v2M12 19.5v2M4.6 4.6l1.4 1.4M18 18l1.4 1.4M2.5 12h2M19.5 12h2M4.6 19.4 6 18M18 6l1.4-1.4"), listOf(floatArrayOf(12f, 12f, 4f))),
    LgCtlGlyphName.Moon to Shape(listOf("M20.5 14.2A8.5 8.5 0 0 1 9.8 3.5a8.5 8.5 0 1 0 10.7 10.7Z")),
    LgCtlGlyphName.Plus to Shape(listOf("M12 5v14M5 12h14")),
    LgCtlGlyphName.Minus to Shape(listOf("M5 12h14")),
    LgCtlGlyphName.Check to Shape(listOf("m5 12.5 4.5 4.5L19 7.5")),
    LgCtlGlyphName.Close to Shape(listOf("M6 6l12 12M18 6 6 18")),
    LgCtlGlyphName.Search to Shape(listOf("m16 16 4.5 4.5"), listOf(floatArrayOf(11f, 11f, 6.5f))),
    LgCtlGlyphName.ArrowRight to Shape(listOf("M4.5 12h15M13.5 6l6 6-6 6")),
    LgCtlGlyphName.ChevronDown to Shape(listOf("m6 9 6 6 6-6")),
    LgCtlGlyphName.Settings to Shape(
        listOf("M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09A1.65 1.65 0 0 0 9 19.4a1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06A1.65 1.65 0 0 0 4.6 15a1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09A1.65 1.65 0 0 0 4.6 9a1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06A1.65 1.65 0 0 0 9 4.6a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06A1.65 1.65 0 0 0 19.4 9a1.65 1.65 0 0 0 1.51 1H21a2 2 0 1 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1Z"),
        listOf(floatArrayOf(12f, 12f, 3f)),
    ),
    LgCtlGlyphName.Bell to Shape(listOf("M18 8.5a6 6 0 1 0-12 0c0 7-3 8.5-3 8.5h18s-3-1.5-3-8.5Z", "M13.7 20.5a2 2 0 0 1-3.4 0")),
    LgCtlGlyphName.Volume to Shape(listOf("M11 5 6 9H2.5v6H6l5 4V5Z", "M15.5 8.5a5 5 0 0 1 0 7M18.5 5.5a9 9 0 0 1 0 13")),
    LgCtlGlyphName.Sparkle to Shape(listOf("M12 3c.6 4.6 2.4 6.4 7 7-4.6.6-6.4 2.4-7 7-.6-4.6-2.4-6.4-7-7 4.6-.6 6.4-2.4 7-7Z")),
)

private val parsed = HashMap<String, Path>()
private fun pathOf(d: String): Path = parsed.getOrPut(d) { PathParser().parsePathString(d).toPath() }

/** Icon.tsx `Icon`: [size] dp, [strokeWidth] in the 24-unit box (default 2), coloured by [color] (the current content colour). */
@Composable
fun LgCtlGlyph(name: LgCtlGlyphName = LgCtlGlyphName.Sparkle, modifier: Modifier = Modifier, size: Dp = 15.dp, strokeWidth: Float = 2f, color: Color = LocalContentColor.current) {
    val shape = shapes.getValue(name)
    Canvas(modifier.size(size)) {
        withTransform({ scale(this.size.width / 24f, this.size.height / 24f, Offset.Zero) }) {
            val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
            for (c in shape.circles) drawCircle(color, c[2], Offset(c[0], c[1]), style = stroke)
            for (d in shape.paths) drawPath(pathOf(d), color, style = stroke)
        }
    }
}
