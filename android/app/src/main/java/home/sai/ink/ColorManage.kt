package home.sai.ink

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

const val MAX_COLOURS = 1000

/** Append [hex] to the custom list (no duplicates, capped at 1000). */
fun Prefs.addColour(hex: String) { if (palette.none { it.equals(hex, true) }) palette = (palette + hex).takeLast(MAX_COLOURS) }

/** fragment_color_manage_dialog: undo + add on top, then the custom colour list. Long-press a row and drag to reorder, tap to edit, bin to remove. */
@Composable
fun ColorManageDialog(prefs: Prefs, canvas: NoteCanvas? = null, onChanged: () -> Unit, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    var list by remember { mutableStateOf(prefs.palette) }
    val undo = remember { mutableStateListOf<List<String>>() }
    var edit by remember { mutableStateOf<Int?>(null) }   // index being edited; list.size = adding
    fun commit(n: List<String>) { undo.add(list); list = n.take(MAX_COLOURS); prefs.palette = list; onChanged() }
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        NwPanel("Color", onDismiss) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                IconButton({ undo.removeLastOrNull()?.let { list = it; prefs.palette = it; onChanged() } }, enabled = undo.isNotEmpty()) { Ic(R.drawable.nw_undo) }
                IconButton({ edit = list.size }, enabled = list.size < MAX_COLOURS) { Ic(R.drawable.nw_plus) }
                Text("${list.size}/$MAX_COLOURS", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
            }
            if (list.isEmpty()) Text("No custom colors yet. Tap + to add one.", Modifier.padding(16.dp), color = cs.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            list.forEachIndexed { i, hex ->
                key(i, hex) {
                    PinnedDrag(i, list.size, { f, t -> commit(movePinned(list, f, t)) }) {
                        Row(Modifier.fillMaxWidth().height(48.dp).background(cs.surfaceContainerHigh).clickable { edit = i }, verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(28.dp).clip(CircleShape).background(Color(parseColour(hex))).border(1.dp, cs.outlineVariant, CircleShape))
                            Text(hex.uppercase(), Modifier.weight(1f).padding(start = 16.dp), style = MaterialTheme.typography.bodyMedium)
                            IconButton({ commit(list - hex) }, Modifier.size(40.dp)) { Ic(R.drawable.nw_trash, 20.dp) }
                            Ic(R.drawable.nw_reorder, 24.dp, tint = cs.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
    edit?.let { i -> ColourPicker(list.getOrNull(i) ?: "#808080", { edit = null }, canvas) { c ->
        commit(if (i < list.size) list.toMutableList().also { it[i] = c } else list + c); edit = null } }
}
