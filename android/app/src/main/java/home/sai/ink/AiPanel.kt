package home.sai.ink

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One AI tab as the server reports it. */
data class AiTab(val name: String, val status: String, val md: String)
data class AiTemplate(val name: String, val description: String, val sections: List<String>)

/**
 * Notewise-style AI tabs: structured views generated on the laptop from the note's
 * handwriting transcription. The last fetched set is cached next to the note so
 * tabs stay readable offline.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun AiPanel(store: Store, prefs: Prefs, ref: NoteRef, modifier: Modifier, onClose: () -> Unit, onBeforeGenerate: () -> Unit, onCite: (NoteRef, Int) -> Unit = { _, _ -> },
            grabImage: (Boolean) -> android.graphics.Bitmap? = { null }, look: Boolean = false, onLookStarted: () -> Unit = {}) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val cache = remember(ref.id) { File(store.root, "${ref.path}.aicache") }
    var tabs by remember(ref.id) { mutableStateOf(readCache(cache)) }
    var templates by remember { mutableStateOf<List<AiTemplate>>(emptyList()) }
    var current by remember(ref.id) { mutableStateOf(tabs.firstOrNull()?.name) }
    var picking by remember { mutableStateOf(false) }
    var custom by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf("Tabs") }
    val api = remember(prefs.server) { Api(prefs.server) }

    suspend fun refresh(): Boolean {
        val got = withContext(Dispatchers.IO) {
            try { JSONArray(api.json("GET", "api/ai?" + api.q(ref.folder, ref.name))).let { a -> List(a.length()) { a.getJSONObject(it) } } } catch (_: Exception) { null }
        }
        if (got == null) { status = "Laptop unreachable — showing saved tabs"; return false }
        status = ""
        tabs = got.map { AiTab(it.optString("name"), it.optString("status"), it.optString("md")) }
        withContext(Dispatchers.IO) { cache.parentFile?.mkdirs(); cache.writeText(JSONArray(got).toString()) }
        if (current == null || tabs.none { it.name == current }) current = tabs.lastOrNull()?.name
        return true
    }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    fun startGenerate(name: String, instructions: String? = null) {
        scope.launch {
            onBeforeGenerate()
            status = "Saving your latest ink…"
            withContext(Dispatchers.IO) { delay(700); Sync.run(ctx, store) }
            val ok = withContext(Dispatchers.IO) {
                try { api.json("POST", "api/ai/generate", JSONObject().put("f", ref.folder).put("n", ref.name).put("tab", name).also { o -> instructions?.let { o.put("instructions", it) } }); true }
                catch (e: Exception) { status = e.message ?: "failed"; false }
            }
            if (ok) { current = name; status = ""; refresh() }
        }
    }
    LaunchedEffect(ref.id) {
        refresh()
        templates = withContext(Dispatchers.IO) {
            try { JSONArray(api.json("GET", "api/ai/templates")).let { a -> List(a.length()) { i -> a.getJSONObject(i).let { o ->
                AiTemplate(o.optString("name"), o.optString("description"), o.optJSONArray("sections")?.let { s -> List(s.length()) { s.getString(it) } } ?: emptyList()) } } } }
            catch (_: Exception) { emptyList() }
        }
        if (tabs.isEmpty()) picking = true
    }
    LaunchedEffect(tabs) { if (tabs.any { it.status == "running" }) { delay(3000); refresh() } }
    LaunchedEffect(look) { if (look) { onLookStarted(); mode = "Tabs"; picking = false; custom = false; startGenerate("Look") } }

    val panelShape = RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp)
    Box(modifier.width(440.dp).fillMaxHeight().imePadding().shadow(8.dp, panelShape, clip = false).glass(panelShape, tint = cs.surfaceContainerHigh, alpha = GlassStyle.POPUP_ALPHA)) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Ic(R.drawable.nw_magic_wand, 22.dp, cs.primary); Spacer(Modifier.width(10.dp))
                Text(if (mode != "Tabs") "AI $mode".replace("AI Chat", "Ask your notes") else if (picking) "New AI tab" else "AI tabs", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (mode == "Tabs" && picking && tabs.isNotEmpty()) TextButton({ picking = false; custom = false }) { Text("Back") }
                IconButton(onClose) { Ic(R.drawable.nw_cross) }
            }
            GlassTabs(listOf("Tabs", "Chat", "Quiz").map { GlassTab(it, it) }, mode, { mode = it }, Modifier.padding(bottom = 12.dp), fill = true)
            if (mode == "Chat") { ChatPane(store, prefs, ref, onBeforeGenerate, Modifier.weight(1f), onCite, grabImage); return@Column }
            if (mode == "Quiz") { QuizPane(store, prefs, ref, onBeforeGenerate, Modifier.weight(1f)); return@Column }
            if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
            if (picking) {
                if (custom) CustomTab { n, ins -> picking = false; custom = false; startGenerate(n, ins) }
                else LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item {
                        Text("Turn this page into a structured view. Generated on your laptop from what you wrote.", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                        OutlinedButton({ custom = true }, Modifier.fillMaxWidth().padding(top = 10.dp)) { Text("Custom tab — your own instructions") }
                    }
                    if (templates.isEmpty()) item { Text("Templates come from the laptop — it's unreachable right now.", color = cs.onSurfaceVariant) }
                    items(templates) { t ->
                        var open by remember { mutableStateOf(false) }
                        GlassAccordionItem(t.name, open, { open = !open }) {
                            Text(t.description, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                t.sections.forEach { s -> GlassBadge(s) }
                            }
                            GlassButton({ picking = false; startGenerate(t.name) }, Modifier.padding(top = 12.dp), primary = true) { Text("Generate") }
                        }
                    }
                }
            } else {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    tabs.forEach { t -> FilterChip(current == t.name, { current = t.name }, label = { Text(t.name) },
                        leadingIcon = if (t.status == "running") ({ CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp) }) else null) }
                    AssistChip({ picking = true }, label = { Text("New tab") }, leadingIcon = { Ic(R.drawable.nw_plus, 16.dp) })
                }
                val tab = tabs.firstOrNull { it.name == current }
                when {
                    tab == null -> Text("No AI tabs yet.", color = cs.onSurfaceVariant)
                    tab.status == "running" -> Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(20.dp)); Spacer(Modifier.width(12.dp)); Text("Writing “${tab.name}”…") }
                    tab.status.startsWith("error") -> Text(tab.status.removePrefix("error: "), color = cs.error)
                    else -> {
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { Markdown(tab.md) }
                        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton({ startGenerate(tab.name) }) { Ic(R.drawable.nw_refresh, 16.dp); Spacer(Modifier.width(6.dp)); Text("Regenerate") }
                            TextButton({ scope.launch {
                                withContext(Dispatchers.IO) { try { api.json("POST", "api/ai/delete", JSONObject().put("f", ref.folder).put("n", ref.name).put("tab", tab.name)) } catch (_: Exception) {} }
                                current = null; refresh()
                            } }) { Text("Delete tab", color = cs.error) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CustomTab(onGo: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var ins by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(name, { name = it }, label = { Text("Tab name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(ins, { ins = it }, label = { Text("Instructions") }, placeholder = { Text("e.g. Turn every problem I solved into a flash card: question, key step, answer") },
            modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp))
        Button({ onGo(name.trim(), ins.trim()) }, enabled = validName(name.trim()) && ins.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("Generate") }
    }
}

/** Tiny Markdown renderer: ## headings, - / * bullets, **bold**; LaTeX shown as written. */
@Composable
fun Markdown(md: String) {
    val cs = MaterialTheme.colorScheme
    md.lines().forEach { raw ->
        val line = raw.trimEnd()
        when {
            line.isBlank() -> Spacer(Modifier.height(6.dp))
            line.startsWith("#") -> Text(line.trimStart('#').trim(), style = MaterialTheme.typography.titleSmall, color = cs.primary, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
            line.trimStart().startsWith("- ") || line.trimStart().startsWith("* ") -> Row(Modifier.padding(start = ((line.length - line.trimStart().length) * 4).dp, bottom = 3.dp)) {
                Box(Modifier.padding(top = 8.dp, end = 10.dp).size(5.dp).clip(CircleShape).background(cs.onSurfaceVariant))
                Text(bold(line.trimStart().drop(2)), style = MaterialTheme.typography.bodyMedium)
            }
            else -> Text(bold(line), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 3.dp))
        }
    }
}

private fun bold(s: String) = buildAnnotatedString {
    val parts = s.replace("_Nothing in this note._", "Nothing in this note.").split("**")
    parts.forEachIndexed { i, p -> if (i % 2 == 1) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(p) } else append(p) }
}

private fun readCache(f: File): List<AiTab> = try {
    JSONArray(f.readText()).let { a -> List(a.length()) { a.getJSONObject(it).let { o -> AiTab(o.optString("name"), o.optString("status"), o.optString("md")) } } }
} catch (_: Exception) { emptyList() }
