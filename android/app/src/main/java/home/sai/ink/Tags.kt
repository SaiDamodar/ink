package home.sai.ink

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.json.JSONObject

/** Tag list dialog (Notewise fragment_tag_list_dialog + popup_tag_item_context): every tag with its note count, edit (rename + colour), delete.
 *  Rename/delete rewrite Doc.tags on each note (so they sync); colours stay in the device-local TagStore registry. */
object TagOps {
    private fun saveReg(ctx: Context, m: Map<String, String>) {
        val o = JSONObject(); m.forEach { (k, v) -> o.put(k, v) }
        ctx.getSharedPreferences("ink", Context.MODE_PRIVATE).edit().putString("tagColours", o.toString()).apply()
    }
    private fun retag(store: Store, f: (MutableList<String>) -> Unit) {
        for (r in store.liveNotes()) {
            if (store.meta(r)?.tags.isNullOrEmpty()) continue
            val d = store.load(r); val t = d.tags.toMutableList(); f(t)
            if (t != d.tags.toList()) { d.tags = t.distinct().sorted().toMutableList(); store.write(r, d) }
        }
        store.changed()
    }
    fun delete(ctx: Context, store: Store, name: String) { retag(store) { it.remove(name) }; saveReg(ctx, TagStore.all(ctx) - name) }
    fun rename(ctx: Context, store: Store, from: String, to: String, hex: String) {
        if (from.isNotEmpty() && from != to) retag(store) { if (it.remove(from)) it.add(to) }
        saveReg(ctx, TagStore.all(ctx) - from + (to to hex))
    }
}

@Composable
fun TagManagerDialog(store: Store, onFilter: (String) -> Unit, onDone: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<String?>(null) }   // "" = new tag
    var deleting by remember { mutableStateOf<String?>(null) }
    val reg = remember(tick) { TagStore.all(ctx) }
    val counts = remember(tick) { store.liveNotes().flatMap { store.meta(it)?.tags ?: emptySet() }.groupingBy { it }.eachCount() }
    val names = (reg.keys + counts.keys).toSortedSet()
    AlertDialog(onDismissRequest = onDone, title = { Text("Tags") }, text = {
        Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
            if (names.isEmpty()) Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Ic(R.drawable.nw_tag_outline, 40.dp, MaterialTheme.colorScheme.onSurfaceVariant)
                Text("No tags found", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            names.forEach { n ->
                var menu by remember { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().height(44.dp).clickable { onFilter(n); onDone() }, verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(14.dp).clip(CircleShape).background(Color(parseColour(TagStore.colourOf(reg, n)))))
                    Text(n, Modifier.padding(start = 12.dp).weight(1f), maxLines = 1)
                    Text("${counts[n] ?: 0}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Box {
                        IconButton({ menu = true }) { Ic(R.drawable.nw_more_formats) }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("Edit") }, { menu = false; editing = n }, leadingIcon = { Ic(R.drawable.nw_edit) })
                            DropdownMenuItem({ Text("Delete") }, { menu = false; deleting = n }, leadingIcon = { Ic(R.drawable.nw_trash) })
                        }
                    }
                }
            }
        }
    }, confirmButton = { TextButton({ editing = "" }) { Ic(R.drawable.nw_plus, 18.dp); Spacer(Modifier.width(4.dp)); Text("New tag") } },
        dismissButton = { TextButton(onDone) { Text("Close") } })
    editing?.let { old ->
        var name by remember { mutableStateOf(old) }
        var hex by remember { mutableStateOf(if (old.isEmpty()) TAG_PALETTE[0] else TagStore.colourOf(reg, old)) }
        val taken = name.trim() != old && name.trim() in names
        AlertDialog({ editing = null }, title = { Text(if (old.isEmpty()) "New tag" else "Edit tag") }, text = {
            Column {
                OutlinedTextField(name, { name = it.filter { c -> c.isLetterOrDigit() || c == ' ' || c == '_' }.take(100) }, singleLine = true, label = { Text("Name") },
                    isError = taken, supportingText = if (taken) ({ Text("Tag already exists") }) else null)
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TAG_PALETTE.forEach { h -> Box(Modifier.size(28.dp).clip(CircleShape).background(Color(parseColour(h)))
                        .border(if (h == hex) 2.dp else 0.dp, MaterialTheme.colorScheme.onSurface, CircleShape).clickable { hex = h }) }
                }
            }
        }, confirmButton = { TextButton({ TagOps.rename(ctx, store, old, name.trim(), hex); editing = null; tick++; InkApp.syncSoon(ctx) },
            enabled = TAG_NAME_RE.matches(name.trim()) && !taken) { Text("Save") } }, dismissButton = { TextButton({ editing = null }) { Text("Cancel") } })
    }
    deleting?.let { n -> ConfirmSlide("Delete the tag \"$n\"?", "Slide to delete tag", "Notes keep their content.") { ok -> deleting = null; if (ok) { TagOps.delete(ctx, store, n); tick++; InkApp.syncSoon(ctx) } } }
}
