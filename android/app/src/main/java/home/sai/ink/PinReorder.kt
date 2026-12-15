package home.sai.ink

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.zIndex

/** Moves ids[from] to index [to] (clamped). */
fun movePinned(ids: List<String>, from: Int, to: Int): List<String> =
    ids.toMutableList().also { val x = it.removeAt(from); it.add(to.coerceIn(0, it.size), x) }

/** Long-press then drag a pinned row up/down; the order commits on release (rows move by whole row heights). */
@Composable
fun PinnedDrag(index: Int, count: Int, onMove: (Int, Int) -> Unit, content: @Composable () -> Unit) {
    var dy by remember { mutableFloatStateOf(0f) }
    var drag by remember { mutableStateOf(false) }
    var h by remember { mutableIntStateOf(1) }
    Box(Modifier.onSizeChanged { h = it.height.coerceAtLeast(1) }.zIndex(if (drag) 1f else 0f)
        .graphicsLayer { translationY = dy }.alpha(if (drag) 0.85f else 1f)
        .pointerInput(index, count) {
            detectDragGesturesAfterLongPress(
                onDragStart = { drag = true; dy = 0f },
                onDrag = { c, d -> c.consume(); dy += d.y },
                onDragEnd = { val to = (index + Math.round(dy / h)).coerceIn(0, count - 1); drag = false; dy = 0f; if (to != index) onMove(index, to) },
                onDragCancel = { drag = false; dy = 0f })
        }) { content() }
}
