package home.sai.ink

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** One to-do. `updated` (ms) decides which copy wins when phone, tablet and laptop disagree; deletes stay as
 *  tombstones so a device that was offline can't bring an item back. */
data class TodoItem(val id: String, val text: String, val done: Boolean = false, val due: String = "",
                    val created: Long = System.currentTimeMillis(), val updated: Long = System.currentTimeMillis(), val deleted: Boolean = false) {
    fun json(): JSONObject = JSONObject().put("id", id).put("text", text).put("done", done).put("due", due)
        .put("created", created).put("updated", updated).put("deleted", deleted)
    companion object {
        fun of(o: JSONObject) = TodoItem(o.optString("id"), o.optString("text"), o.optBoolean("done"), o.optString("due"),
            o.optLong("created"), o.optLong("updated"), o.optBoolean("deleted"))
    }
}

/** The to-do list: offline-first on the device (files/todos.json), merged with the laptop (POST api/todos ->
 *  ~/Documents/AI-OS/wiki/notes/todo.json + todo.md) whenever it changes, when the screen opens and on every sync. */
object Todos {
    val items = mutableStateListOf<TodoItem>()
    @Volatile var synced: Boolean? = null; private set
    private var loaded = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pending: Job? = null

    private fun file(ctx: Context) = java.io.File(ctx.filesDir, "todos.json")

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val list = runCatching { JSONObject(file(ctx).readText()).getJSONArray("items") }.getOrNull() ?: return
        items.clear(); for (i in 0 until list.length()) items += TodoItem.of(list.getJSONObject(i))
    }

    private fun save(ctx: Context) {
        val a = JSONArray(); items.forEach { a.put(it.json()) }
        runCatching { file(ctx).writeText(JSONObject().put("items", a).toString()) }
    }

    private fun change(ctx: Context, id: String, f: (TodoItem) -> TodoItem) {
        val i = items.indexOfFirst { it.id == id }; if (i < 0) return
        items[i] = f(items[i]).copy(updated = System.currentTimeMillis()); save(ctx); syncSoon(ctx)
    }

    fun add(ctx: Context, text: String, due: String = "") {
        val t = text.trim(); if (t.isEmpty()) return
        items += TodoItem(id = java.util.UUID.randomUUID().toString(), text = t, due = due); save(ctx); syncSoon(ctx)
    }
    fun toggle(ctx: Context, id: String) = change(ctx, id) { it.copy(done = !it.done) }
    fun edit(ctx: Context, id: String, text: String) { if (text.isNotBlank()) change(ctx, id) { it.copy(text = text.trim()) } }
    fun setDue(ctx: Context, id: String, due: String) = change(ctx, id) { it.copy(due = due) }
    fun delete(ctx: Context, id: String) = change(ctx, id) { it.copy(deleted = true) }
    fun clearDone(ctx: Context) {
        val now = System.currentTimeMillis()
        for (i in items.indices) if (items[i].done && !items[i].deleted) items[i] = items[i].copy(deleted = true, updated = now)
        save(ctx); syncSoon(ctx)
    }

    fun syncSoon(ctx: Context) {
        val app = ctx.applicationContext
        pending?.cancel(); pending = scope.launch { delay(600); sync(app) }
    }

    /** Send everything (tombstones too), take the laptop's merged list back. Keeps any edit made while in flight. */
    fun sync(ctx: Context): Boolean {
        load(ctx)
        val sent = items.toList()
        val body = JSONObject().put("items", JSONArray().apply { sent.forEach { put(it.json()) } })
        val got = runCatching { JSONObject(Api(Prefs(ctx).server).json("POST", "api/todos", body)).getJSONArray("items") }.getOrNull()
        synced = got != null
        if (got == null) return false
        val merged = LinkedHashMap<String, TodoItem>()
        for (i in 0 until got.length()) TodoItem.of(got.getJSONObject(i)).let { merged[it.id] = it }
        for (local in items.toList()) { val m = merged[local.id]; if (m == null || local.updated > m.updated) merged[local.id] = local }
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            items.clear(); items.addAll(merged.values.sortedBy { it.created }); save(ctx)
        }
        return true
    }
}

private fun dueLabel(due: String): Pair<String, Boolean>? {
    if (due.isEmpty()) return null
    val d = runCatching { LocalDate.parse(due) }.getOrNull() ?: return due to false
    val today = LocalDate.now()
    return when {
        d.isBefore(today) -> "Overdue · ${d.dayOfMonth} ${d.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }}" to true
        d == today -> "Today" to false
        d == today.plusDays(1) -> "Tomorrow" to false
        else -> "${d.dayOfMonth} ${d.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }}" to false
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TodoScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    BackHandler { onBack() }
    LaunchedEffect(Unit) { Todos.load(ctx); withContext(Dispatchers.IO) { Todos.sync(ctx) } }
    var text by remember { mutableStateOf("") }
    var due by remember { mutableStateOf("") }
    var showDone by remember { mutableStateOf(false) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<TodoItem?>(null) }
    val today = LocalDate.now().toString(); val tomorrow = LocalDate.now().plusDays(1).toString()

    val live = Todos.items.filter { !it.deleted }
    val open = live.filter { !it.done }.sortedWith(compareBy<TodoItem>({ it.due.isEmpty() }, { it.due }, { it.created }))
    val done = live.filter { it.done }.sortedByDescending { it.updated }

    Column(Modifier.fillMaxSize().background(cs.background).statusBarsPadding().navigationBarsPadding().imePadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Ic(R.drawable.nw_back) }
            Text("To-do", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            val s = Todos.synced
            Text(if (s == false) "Not synced" else if (open.isEmpty()) "All done" else "${open.size} open",
                style = MaterialTheme.typography.labelLarge, color = if (s == false) Color(0xFFFF8A8A) else cs.onSurfaceVariant)
        }
        // add: type, or write with the pen straight into the field (Android stylus handwriting)
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), placeholder = { Text("Add a to-do") }, singleLine = true,
            shape = RoundedCornerShape(16.dp),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { Todos.add(ctx, text, due); text = ""; due = "" }),
            trailingIcon = { if (text.isNotBlank()) TextButton({ Todos.add(ctx, text, due); text = ""; due = "" }) { Text("Add") } })
        if (text.isNotBlank()) Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((label, d) in listOf("Today" to today, "Tomorrow" to tomorrow))
                FilterChip(due == d, { due = if (due == d) "" else d }, { Text(label) })
        }
        LazyColumn(Modifier.weight(1f).padding(top = 8.dp)) {
            if (open.isEmpty()) item { Text("Nothing to do. Add something above.", color = cs.onSurfaceVariant, modifier = Modifier.padding(vertical = 24.dp)) }
            items(open, key = { it.id }) { t -> TodoRow(t, menuFor == t.id, { menuFor = if (menuFor == t.id) null else t.id }, { editing = t }) }
            if (done.isNotEmpty()) item {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { showDone = !showDone }.padding(vertical = 14.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Done (${done.size})", style = MaterialTheme.typography.titleSmall, color = cs.onSurfaceVariant, modifier = Modifier.weight(1f))
                    if (showDone) TextButton({ Todos.clearDone(ctx) }) { Text("Clear done") }
                    Text(if (showDone) "Hide" else "Show", color = cs.primary)
                }
            }
            if (showDone) items(done, key = { it.id }) { t -> TodoRow(t, menuFor == t.id, { menuFor = if (menuFor == t.id) null else t.id }, { editing = t }) }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
    editing?.let { t ->
        var v by remember(t.id) { mutableStateOf(t.text) }
        AlertDialog(onDismissRequest = { editing = null }, title = { Text("Edit") },
            text = { OutlinedTextField(v, { v = it }, Modifier.fillMaxWidth()) },
            confirmButton = { TextButton({ Todos.edit(ctx, t.id, v); editing = null }) { Text("Save") } },
            dismissButton = { TextButton({ editing = null }) { Text("Cancel") } })
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TodoRow(t: TodoItem, menu: Boolean, onMenu: () -> Unit, onEdit: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val today = LocalDate.now().toString(); val tomorrow = LocalDate.now().plusDays(1).toString()
    Column(Modifier.fillMaxWidth().animateContentSize()) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).combinedClickable(onClick = onEdit, onLongClick = onMenu)
            .padding(vertical = 10.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(32.dp).clip(CircleShape).clickable { Todos.toggle(ctx, t.id) }, contentAlignment = Alignment.Center) {
                Ic(if (t.done) R.drawable.nw_checkbox_checked else R.drawable.nw_checkbox_unchecked, 24.dp, if (t.done) cs.onSurfaceVariant else cs.onSurface)
            }
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(t.text, style = MaterialTheme.typography.bodyLarge, color = if (t.done) cs.onSurfaceVariant else cs.onSurface,
                    textDecoration = if (t.done) TextDecoration.LineThrough else null)
                dueLabel(t.due)?.let { (label, late) ->
                    Text(label, style = MaterialTheme.typography.labelMedium, color = if (late && !t.done) Color(0xFFFF8A8A) else cs.onSurfaceVariant)
                }
            }
        }
        if (menu) Row(Modifier.padding(start = 46.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AssistChip({ Todos.setDue(ctx, t.id, today); onMenu() }, { Text("Today") })
            AssistChip({ Todos.setDue(ctx, t.id, tomorrow); onMenu() }, { Text("Tomorrow") })
            if (t.due.isNotEmpty()) AssistChip({ Todos.setDue(ctx, t.id, ""); onMenu() }, { Text("No date") })
            AssistChip({ Todos.delete(ctx, t.id); onMenu() }, { Text("Delete") }, leadingIcon = { Ic(R.drawable.nw_trash, 16.dp) })
        }
    }
}
