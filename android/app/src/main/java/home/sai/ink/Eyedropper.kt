package home.sai.ink

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

/** fragment_color_eye_dropper_dialog: full-screen render of the current page; tap or drag to sample, check confirms with "#rrggbb". */
@Composable
fun EyedropperDialog(canvas: NoteCanvas, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val bmp = remember { canvas.renderPage(canvas.currentPage(), 1200) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    var pt by remember { mutableStateOf<Offset?>(null) }
    // ContentScale.Fit centres the image, so touches map to bitmap pixels through that rect
    val sc = if (box.width == 0) 1f else minOf(box.width.toFloat() / bmp.width, box.height.toFloat() / bmp.height)
    val ox = (box.width - bmp.width * sc) / 2f; val oy = (box.height - bmp.height * sc) / 2f
    val col = pt?.let { p -> bmp.getPixel(((p.x - ox) / sc).toInt().coerceIn(0, bmp.width - 1), ((p.y - oy) / sc).toInt().coerceIn(0, bmp.height - 1)) }
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onDismiss) { Ic(R.drawable.nw_cross, 24.dp) }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            col?.let { Box(Modifier.size(24.dp).clip(CircleShape).background(Color(it or (0xff shl 24)))); Spacer(Modifier.width(8.dp)) }
                            Text(col?.let { colourHex(it).uppercase() } ?: "Tap to pick", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                        }
                    }
                    IconButton({ col?.let { onPick(colourHex(it)) } }, enabled = col != null) { Ic(R.drawable.nw_check, 24.dp) }
                }
                Box(Modifier.weight(1f).fillMaxWidth().onSizeChanged { box = it }
                    .pointerInput(Unit) { detectTapGestures { pt = it } }.pointerInput(Unit) { detectDragGestures({ pt = it }) { c, _ -> c.consume(); pt = c.position } }) {
                    Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize())
                    pt?.let { p -> Canvas(Modifier.fillMaxSize()) {
                        drawCircle(Color.White, 14.dp.toPx(), p, style = Stroke(3.dp.toPx())); drawCircle(Color.Black, 16.dp.toPx(), p, style = Stroke(1.dp.toPx())) } }
                }
            }
        }
    }
}
