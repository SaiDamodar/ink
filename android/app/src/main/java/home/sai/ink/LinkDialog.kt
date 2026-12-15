package home.sai.ink

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

/**
 * Notewise fragment_canvas_link_dialog: Page / Website chips, URL field, "Link to this note", "Link to another note",
 * "Remove link", Save. [onDone] gets the stored link string ("" = remove). The page chip takes a page number of this note.
 */
@Composable
fun LinkDialog(notes: List<NoteRef>, self: NoteRef, pages: Int, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var kind by remember { mutableStateOf("page") }
    var picking by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    val pageN = page.toIntOrNull()?.takeIf { it in 1..pages }
    val fixedUrl = url.trim().let { if (it.isEmpty() || "://" in it) it else "https://$it" }
    val urlOk = fixedUrl.startsWith("http://", true) || fixedUrl.startsWith("https://", true)
    val result = if (kind == "page") pageN?.let { "page:$it" } else if (urlOk) fixedUrl else null
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        NwPanel("Link", onDismiss) {
            if (picking) {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(notes.filter { it != self }) { r ->
                        Text(r.path, Modifier.fillMaxWidth().clickable { onDone("note:${r.id}") }.padding(vertical = 12.dp))
                    }
                }
                TextButton({ picking = false }) { Text("Back") }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(kind == "page", { kind = "page" }, { Text("Page") })
                    FilterChip(kind == "url", { kind = "url" }, { Text("Website") })
                }
                if (kind == "url") OutlinedTextField(url, { url = it }, label = { Text("Enter website URL") }, singleLine = true, isError = url.isNotEmpty() && !urlOk,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                else OutlinedTextField(page, { page = it.filter(Char::isDigit).take(4) }, label = { Text("Page (1-$pages)") }, singleLine = true,
                    isError = page.isNotEmpty() && pageN == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                Spacer(Modifier.height(8.dp))
                LinkMenuRow(R.drawable.nw_link, "Link to this note") { kind = "page" }
                LinkMenuRow(R.drawable.nw_next, "Link to another note") { picking = true }
                LinkMenuRow(R.drawable.nw_unlink, "Remove link") { onDone("") }
                Button({ result?.let(onDone) }, Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 42.dp), enabled = result != null) {
                    Ic(R.drawable.nw_check, 18.dp); Spacer(Modifier.width(6.dp)); Text("Save")
                }
            }
        }
    }
}

@Composable
private fun LinkMenuRow(icon: Int, text: String, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().height(48.dp).clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        Ic(icon, 22.dp); Spacer(Modifier.width(12.dp)); Text(text, style = MaterialTheme.typography.bodyMedium)
    }
