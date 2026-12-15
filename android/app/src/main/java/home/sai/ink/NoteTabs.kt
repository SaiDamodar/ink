package home.sai.ink

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Thin strip of the note's named sections. Tap = scroll to its page, long-press = rename/delete, "+ Tab" = new tab at the current page.
 *  Only edits doc.tabs and calls onChanged (autosave + sync). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NoteTabStrip(canvas: NoteCanvas, currentPage: Int, addRequest: Boolean = false, onAddHandled: () -> Unit = {}) {
    var rev by remember { mutableIntStateOf(0) }   // doc.tabs is a plain list: bump to recompose
    var adding by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<NoteTab?>(null) }
    var menuFor by remember { mutableStateOf<NoteTab?>(null) }
    val cs = MaterialTheme.colorScheme
    val tabs = if (canvas.loaded) canvas.doc.tabs.toList().also { rev.hashCode() } else emptyList()
    // active = the last tab starting at or before the current page
    val active = tabs.filter { it.page <= currentPage }.maxByOrNull { it.page }
    LaunchedEffect(addRequest) { if (addRequest) { adding = true; onAddHandled() } }
    if (tabs.size > 1) Bar {   // one tab is just a label: the strip only earns its space from two on; "+ Tab" otherwise lives in the ⋯ menu
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            tabs.forEach { t ->
                Box {
                    Box(Modifier.padding(end = 4.dp).clip(RoundedCornerShape(50)).background(if (t == active) Color.White.copy(alpha = 0.20f) else Color.Transparent)
                        .combinedClickable(onClick = { canvas.goPage(t.page) }, onLongClick = { menuFor = t })) {
                        Text(t.name, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
                    }
                    DropdownMenu(menuFor == t, { menuFor = null }) {
                        DropdownMenuItem({ Text("Rename") }, { menuFor = null; renaming = t })
                        DropdownMenuItem({ Text("Delete tab") }, { menuFor = null; canvas.doc.tabs.remove(t); canvas.onChanged?.invoke(); rev++ })
                    }
                }
            }
            Box(Modifier.clip(RoundedCornerShape(50)).combinedClickable(onClick = { adding = true })) {
                Text("+ Tab", style = MaterialTheme.typography.labelLarge, color = cs.onSurface, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
            }
        }
    }
    if (adding) AskName("New tab at page ${currentPage + 1}", "Section ${tabs.size + 1}", { null }) { n ->
        adding = false
        if (!n.isNullOrBlank()) { canvas.doc.tabs.add(NoteTab(n.trim(), currentPage)); canvas.doc.tabs.sortBy { it.page }; canvas.onChanged?.invoke(); rev++ }
    }
    renaming?.let { t -> AskName("Rename tab", t.name, { null }) { n ->
        renaming = null
        if (!n.isNullOrBlank()) { val i = canvas.doc.tabs.indexOf(t); if (i >= 0) { canvas.doc.tabs[i] = t.copy(name = n.trim()); canvas.onChanged?.invoke(); rev++ } }
    } }
}
