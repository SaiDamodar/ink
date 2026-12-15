package home.sai.ink

import android.media.MediaPlayer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Wave 13: image export scale, recording reorder, recording clip. */
object ExportScale { var v by mutableFloatStateOf(1f) }   // 0.5x..2x of the 1240px page width

/** Total pixel height capped so a long note at 2x can't OOM the single stacked bitmap. */
fun shareWidth(pages: Int): Int {
    val maxH = 16000; val ratio = PAGE_H / PAGE_W
    return minOf((1240 * ExportScale.v).toInt(), (maxH / (ratio * pages.coerceAtLeast(1))).toInt()).coerceAtLeast(320)
}

@Composable
fun ExportScaleSlider() {
    Text("Resolution: ${(1240 * ExportScale.v).toInt()} px wide (${"%.2f".format(ExportScale.v)}x)", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp))
    Slider(ExportScale.v, { ExportScale.v = (Math.round(it * 4) / 4f) }, valueRange = 0.5f..2f, steps = 5)
}

fun clipEnded(rec: Recording, pos: Int) = rec.clipE > 0 && pos >= rec.clipE

/** Move up/down (drag-free reorder) + Clip, inside a recording's ⋯ menu. */
@Composable
fun RecordingMenuExtras(canvas: NoteCanvas, rec: Recording, close: () -> Unit, changed: () -> Unit, clip: (Recording) -> Unit) {
    val l = canvas.doc.recordings; val i = l.indexOfFirst { it.file == rec.file }
    fun move(d: Int) { val j = i + d; if (i < 0 || j !in l.indices) return; val t = l[i]; l[i] = l[j]; l[j] = t; canvas.onChanged?.invoke(); changed(); close() }
    DropdownMenuItem({ Text("Move up") }, { move(-1) }, enabled = i > 0)
    DropdownMenuItem({ Text("Move down") }, { move(1) }, enabled = i in 0 until l.size - 1)
    DropdownMenuItem({ Text(if (rec.clipS > 0 || rec.clipE > 0) "Edit clip" else "Clip playback") }, { clip(rec); close() })
}

@Composable
fun ClipDialog(canvas: NoteCanvas, rec: Recording, playingRec: MutableState<Recording?>, player: MutableState<MediaPlayer?>, onDismiss: () -> Unit, changed: () -> Unit) {
    val total = rec.durMs.toFloat().coerceAtLeast(1f)
    var r by remember { mutableStateOf(rec.clipS.toFloat()..(if (rec.clipE > 0) rec.clipE.toFloat() else total)) }
    fun mmss(ms: Float) = "%d:%02d".format(ms.toInt() / 60000, ms.toInt() / 1000 % 60)
    fun save(s: Int, e: Int) {
        val idx = canvas.doc.recordings.indexOfFirst { it.file == rec.file }
        if (idx >= 0) {
            val n = canvas.doc.recordings[idx].copy(clipS = s, clipE = e)
            canvas.doc.recordings[idx] = n; canvas.onChanged?.invoke()
            if (playingRec.value?.file == rec.file) { playingRec.value = n; player.value?.seekTo(s) }
            changed()
        }
        onDismiss()
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Clip playback") },
        text = { Column {
            Text("${mmss(r.start)} – ${mmss(r.endInclusive)} of ${mmss(total)}")
            RangeSlider(r, { r = it }, valueRange = 0f..total)
        } },
        confirmButton = { TextButton({ save(r.start.toInt(), if (r.endInclusive >= total - 500) 0 else r.endInclusive.toInt()) }) { Text("Save") } },
        dismissButton = { TextButton({ save(0, 0) }) { Text("Clear") } })
}
