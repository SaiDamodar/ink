package home.sai.ink

import android.graphics.Matrix
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Perspective transform of a selection (Notewise ft.g.b): each edge of the selection frame is widened / narrowed about
 * its middle, and the frame's four corners are mapped to the resulting quadrilateral with Matrix.setPolyToPoly (a true
 * projective map). Strokes are warped point by point; elements are only moved to where their centre lands — a box
 * element can't be drawn as a quad.
 */
object Perspective {
    /** Edge amounts are fractions of the frame's size, -0.6..0.6 (0 = unchanged). null if the quad degenerates. */
    fun matrix(f: Frame, top: Float, bottom: Float, left: Float, right: Float): Matrix? {
        val src = f.corners()
        val dst = listOf(
            f.toWorld(-f.w / 2 * (1 + top), -f.h / 2 * (1 + left)), f.toWorld(f.w / 2 * (1 + top), -f.h / 2 * (1 + right)),
            f.toWorld(f.w / 2 * (1 + bottom), f.h / 2 * (1 + right)), f.toWorld(-f.w / 2 * (1 + bottom), f.h / 2 * (1 + left)),
        )
        val s = FloatArray(8) { src[it / 2][it % 2] }; val d = FloatArray(8) { dst[it / 2][it % 2] }
        return Matrix().takeIf { it.setPolyToPoly(s, 0, d, 0, 4) }
    }

    fun moveElement(e: Element, m: Matrix): Element {
        val c = floatArrayOf(e.cx, e.cy).also { m.mapPoints(it) }
        return e.copy(x = c[0] - e.w / 2, y = c[1] - e.h / 2)
    }
}

/** Selection-bar button + dialog with one slider per edge; applies as one undo step. */
@Composable
fun PerspectiveButton(canvas: NoteCanvas) {
    var open by remember { mutableStateOf(false) }
    var top by remember { mutableFloatStateOf(0f) }; var bottom by remember { mutableFloatStateOf(0f) }
    var left by remember { mutableFloatStateOf(0f) }; var right by remember { mutableFloatStateOf(0f) }
    TextButton({ top = 0f; bottom = 0f; left = 0f; right = 0f; open = true }) { Text("Perspective") }
    FeatureIntro(open, "perspective", "Perspective", "Drag each edge slider to skew the selection; it applies as one undo step.")
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("Perspective") },
        text = {
            Column {
                @Composable fun row(label: String, v: Float, set: (Float) -> Unit) {
                    Text("$label ${(v * 100).toInt()}%", Modifier.padding(top = 8.dp)); Slider(v, set, valueRange = -0.6f..0.6f)
                }
                row("Top edge", top) { top = it }; row("Bottom edge", bottom) { bottom = it }
                row("Left edge", left) { left = it }; row("Right edge", right) { right = it }
            }
        },
        confirmButton = { TextButton({ open = false; canvas.perspectiveSelection(top, bottom, left, right) }) { Text("Apply") } },
        dismissButton = { TextButton({ open = false }) { Text("Cancel") } },
    )
}
