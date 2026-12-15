package home.sai.ink

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Notewise fragment_canvas_quick_switch_dialog: centred "Quick switch" title + close, then a list with
 * "Pinned" / "Recent" headers (view_canvas_quick_switch_header, LabelLarge) and 60 dp item rows.
 */
@Composable
fun QuickSwitchPanel(store: Store, prefs: Prefs, current: NoteRef, modifier: Modifier, onSwitch: (NoteRef) -> Unit, onClose: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick
    val pinnedIds = prefs.pinned.split("\n").filter { it.isNotBlank() }
    val pinned = pinnedIds.map { store.ref(it) }.filter { store.meta(it)?.deleted == false }
    val recent = store.liveNotes().filter { it != current && it.id !in pinnedIds }.sortedByDescending { store.meta(it)?.t ?: 0 }.take(15)
    fun togglePin(id: String) {
        prefs.pinned = (if (id in pinnedIds) pinnedIds - id else pinnedIds + id).joinToString("\n"); tick++
    }

    val ctx = LocalContext.current
    var q by remember { mutableStateOf("") }
    var openFolder by remember { mutableStateOf<String?>(null) }
    val hits = q.trim()
    val folders = store.allFolders().filter { hits.isNotEmpty() && it.substringAfterLast('/').contains(hits, true) }
    val found = store.liveNotes().filter { n -> if (openFolder != null) n.folder == openFolder else hits.isNotEmpty() && n.name.contains(hits, true) }
        .sortedByDescending { store.meta(it)?.t ?: 0 }
    fun newIn(f: String) {   // same steps as the home "New note" dialog, minus the name prompt
        val r = NoteRef(f, Wave27.unique(store, f, W37.noteName(ctx))); store.write(r, Doc(tpl = prefs.tpl)); store.changed(); InkApp.syncSoon(ctx); onSwitch(r)
    }

    NwPanel("Quick switch", onClose, modifier, width = 320.dp) {
        GlassSearch(q, { q = it; openFolder = null }, Modifier.fillMaxWidth(), "Search notes and folders")
        if (hits.isNotEmpty() || openFolder != null) {
            openFolder?.let { f -> QuickSwitchHeader(f) }
            if (openFolder == null) folders.forEach { f -> key(f) {
                Row(Modifier.fillMaxWidth().height(48.dp).clickable { openFolder = f }, verticalAlignment = Alignment.CenterVertically) {
                    Ic(R.drawable.nw_folder, 20.dp); Text(f, Modifier.weight(1f).padding(horizontal = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton({ newIn(f) }) { Text("+ new canvas") }
                } } }
            else TextButton({ newIn(openFolder!!) }) { Text("+ new canvas") }
            found.forEach { r -> key(r.id) { QuickSwitchRow(store, r, pinned = false, onOpen = { onSwitch(r) }, onTogglePin = { togglePin(r.id) }) } }
            if (folders.isEmpty() && found.isEmpty()) Text("No match.", color = cs.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
            return@NwPanel
        }
        if (pinned.isNotEmpty()) {
            QuickSwitchHeader("Pinned")
            pinned.forEachIndexed { i, r -> key(r.id) {
                PinnedDrag(i, pinned.size, { a, b -> prefs.pinned = movePinned(pinned.map { it.id }, a, b).joinToString("\n"); tick++ }) {
                    QuickSwitchRow(store, r, pinned = true, onOpen = { onSwitch(r) }, onTogglePin = { togglePin(r.id) }) } } }
        }
        QuickSwitchHeader("Recent")
        if (recent.isEmpty()) Text("Nothing else yet.", color = cs.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
        recent.forEach { r -> key(r.id) { QuickSwitchRow(store, r, pinned = false, onOpen = { onSwitch(r) }, onTogglePin = { togglePin(r.id) }) } }
    }
}

@Composable
private fun QuickSwitchHeader(title: String) =
    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))

/** view_canvas_quick_switch_item: 40 dp thumbnail, title over folder, reorder handle (pinned only), more button -> Pin/Unpin popup. */
@Composable
fun QuickSwitchRow(store: Store, r: NoteRef, pinned: Boolean, onOpen: () -> Unit, onTogglePin: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(60.dp).clickable(onClick = onOpen), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(8.dp))) { NoteThumb(store, r) }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(r.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(r.folder.ifEmpty { "Home" }, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (pinned) Ic(R.drawable.nw_reorder, 18.dp, cs.onSurfaceVariant)
        Box {
            IconButton({ menu = true }, Modifier.size(40.dp)) { Ic(R.drawable.nw_ellipsis, 20.dp) }
            DropdownMenu(menu, { menu = false }, Modifier.widthIn(min = 200.dp)) {
                DropdownMenuItem({ Text(if (pinned) "Unpin" else "Pin") }, { menu = false; onTogglePin() },
                    leadingIcon = { Ic(if (pinned) R.drawable.nw_remove else R.drawable.nw_pin, 18.dp) })
            }
        }
    }
}
