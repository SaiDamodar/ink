package home.sai.ink

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private fun errText(e: Exception) = when (e) {
    is Api.HttpError -> e.message?.substringAfter(": ")?.let { runCatching { JSONObject(it).optString("error", it) }.getOrDefault(it) } ?: "failed"
    else -> "Laptop unreachable — AI runs there."
}

/** Magic Select: the lassoed region goes to the laptop, which renders it and asks the model to solve/explain. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MagicSheet(store: Store, prefs: Prefs, ref: NoteRef, rect: RectF, onBeforeAsk: () -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var ask by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var answer by remember { mutableStateOf<String?>(null) }
    var logged by remember { mutableStateOf<String?>(null) }
    fun logIt() {
        val md = answer ?: return
        logged = "Saving…"
        scope.launch {
            logged = withContext(Dispatchers.IO) {
                try {
                    val body = JSONObject().put("f", ref.folder).put("n", ref.name).put("ask", ask.trim()).put("md", md)
                        .put("rect", JSONArray(listOf(rect.left, rect.top, rect.right, rect.bottom).map { it.toDouble() }))
                    JSONObject(Api(prefs.server).slow("api/errorlog", body)).let { "Logged: ${it.optString("topic")} — ${it.optString("gap")}" }
                } catch (e: Exception) { errText(e) }
            }
        }
    }
    fun go() {
        busy = true; answer = null; logged = null
        scope.launch {
            onBeforeAsk()
            withContext(Dispatchers.IO) { Sync.run(ctx, store) }
            val body = JSONObject().put("f", ref.folder).put("n", ref.name).put("ask", ask.trim()).put("lang", prefs.hwLang)
                .put("rect", JSONArray(listOf(rect.left, rect.top, rect.right, rect.bottom).map { it.toDouble() }))
            // tokens render as they arrive (throttled); closing the sheet cancels this scope, which closes the socket
            val th = AiStream.Throttle { answer = it }
            answer = try {
                AiStream.run(prefs.server, "api/magic/stream", body, th::add).optString("md").ifBlank { th.text() }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) {
                if (AiStream.unsupported(e)) withContext(Dispatchers.IO) { try { JSONObject(Api(prefs.server).slow("api/magic", body)).optString("md") } catch (e2: Exception) { errText(e2) } }
                else th.text().ifBlank { errText(e) }
            }
            busy = false
        }
    }
    ModalBottomSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp).heightIn(max = 640.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Ic(R.drawable.nw_magic_wand, 22.dp, cs.primary); Spacer(Modifier.width(10.dp))
                Text("Magic select", style = MaterialTheme.typography.titleLarge)
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(ask, { ask = it }, Modifier.fillMaxWidth(), placeholder = { Text("Ask about it (empty = solve / explain)") }, singleLine = true)
            Row(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Solve step by step", "Explain simply", "Check my working", "Faster method?").forEach { s ->
                    AssistChip({ ask = s; go() }, label = { Text(s) }, enabled = !busy)
                }
            }
            Button(::go, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(if (answer == null) "Ask" else "Ask again") }
            Spacer(Modifier.height(12.dp))
            if (busy && answer == null) Row(verticalAlignment = Alignment.CenterVertically) { TypingDots(); Spacer(Modifier.width(12.dp)); Text("Reading your handwriting…") }
            answer?.let { Column(Modifier.verticalScroll(rememberScrollState())) {
                Markdown(it)
                if (!busy) OutlinedButton(::logIt, enabled = logged == null, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    Text(logged ?: "Add to CAT error log")
                }
                Spacer(Modifier.height(32.dp))
            } }
        }
    }
}

/** Three pulsing dots: "the model is thinking" until the first token lands. */
@Composable
fun TypingDots() {
    val cs = MaterialTheme.colorScheme
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "dots")
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        for (i in 0..2) {
            val a by t.animateFloat(0.25f, 1f, androidx.compose.animation.core.infiniteRepeatable(
                androidx.compose.animation.core.keyframes { durationMillis = 900; 0.25f at (i * 150); 1f at (i * 150 + 250); 0.25f at (i * 150 + 500) }), label = "dot$i")
            Box(Modifier.size(8.dp).clip(androidx.compose.foundation.shape.CircleShape).background(cs.onSurfaceVariant.copy(alpha = a)))
        }
    }
}

private const val CHAT_MAX_IMAGES = 3
private val CHAT_STYLES = listOf("concise" to "Concise", "step" to "Step-by-step", "deep" to "Deep dive", "tutor" to "Like a tutor")
private val CHAT_LENGTHS = listOf("short" to "Short", "medium" to "Medium", "long" to "Long")

/** Longest side <= 1600 px (chat attachments). */
private fun downscale1600(b: Bitmap): Bitmap {
    val k = 1600f / maxOf(b.width, b.height)
    return if (k >= 1f) b else Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true)
}

private fun decodeGallery(ctx: android.content.Context, uri: android.net.Uri): Bitmap? = try {
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
    var s = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (s * 2) >= 1600) s *= 2
    val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = s }
    // ponytail: EXIF rotation ignored -- phone photos may arrive sideways; the model copes, add exif rotate if not
    ctx.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, opts) }?.let(::downscale1600)
} catch (_: Exception) { null }

/** JPEG q85 -> base64 (no line wraps); white-flattened so transparent ink PNGs don't go black. */
private fun bmpToB64(b: Bitmap): String {
    val flat = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
    android.graphics.Canvas(flat).apply { drawColor(android.graphics.Color.WHITE); drawBitmap(b, 0f, 0f, null) }
    val o = java.io.ByteArrayOutputStream()
    flat.compress(Bitmap.CompressFormat.JPEG, 85, o)
    return android.util.Base64.encodeToString(o.toByteArray(), android.util.Base64.NO_WRAP)
}

/** In-note or whole-library chat, answered on the laptop from the transcriptions. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatPane(store: Store, prefs: Prefs, ref: NoteRef, onBeforeAsk: () -> Unit, modifier: Modifier, onCite: (NoteRef, Int) -> Unit = { _, _ -> },
             grabImage: (Boolean) -> Bitmap? = { null }) {   // grabImage(true) = lasso selection, false = current page
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val sp = remember { ctx.getSharedPreferences("ink", android.content.Context.MODE_PRIVATE) }   // not Prefs: Sync.kt is off-limits this wave
    var style by remember { mutableStateOf(sp.getString("chatStyle", "step")!!) }
    var length by remember { mutableStateOf(sp.getString("chatLength", "medium")!!) }
    var styleMenu by remember { mutableStateOf(false) }
    var attachMenu by remember { mutableStateOf(false) }
    val pending = remember { mutableStateListOf<Bitmap>() }
    val thumbs = remember(ref.id) { mutableStateMapOf<Int, List<Bitmap>>() }   // msg index -> attached images
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { u ->
        if (u != null && pending.size < CHAT_MAX_IMAGES) scope.launch { withContext(Dispatchers.IO) { decodeGallery(ctx, u) }?.let { pending += it } }
    }
    var global by remember { mutableStateOf(false) }
    val msgs = remember(ref.id) { mutableStateListOf<Pair<String, String>>() }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var live by remember { mutableStateOf<String?>(null) }   // partial answer while streaming
    var web by remember { mutableStateOf(false) }
    val sources = remember(ref.id) { mutableStateMapOf<Int, List<Pair<String, String>>>() }   // reply index in msgs -> (title, url)
    val cites = remember(ref.id) { mutableStateMapOf<Int, List<Triple<Int, NoteRef, Int>>>() }   // reply index -> (n, note, 1-based page)
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    val list = rememberLazyListState()
    fun send() {
        val text = input.trim().ifEmpty { if (pending.isNotEmpty()) "Where did I go wrong?" else "" }; if (text.isEmpty() || busy) return
        val imgs = pending.toList(); pending.clear()
        if (imgs.isNotEmpty()) thumbs[msgs.size] = imgs
        input = ""; msgs += "user" to text; busy = true
        scope.launch {
            onBeforeAsk()
            var found = emptyList<Pair<String, String>>()
            var cited = emptyList<Triple<Int, NoteRef, Int>>()
            val b64 = withContext(Dispatchers.Default) { imgs.map(::bmpToB64) }
            withContext(Dispatchers.IO) { Sync.run(ctx, store) }
            live = null
            val body = JSONObject().put("messages", JSONArray(msgs.map { JSONObject().put("role", it.first).put("text", it.second) }))
            if (!global) body.put("f", ref.folder).put("n", ref.name)
            if (web) body.put("web", true)
            body.put("style", style).put("length", length)
            if (b64.isNotEmpty()) body.put("images", JSONArray(b64))   // applies to the last user message
            fun take(res: JSONObject): String {
                res.optJSONArray("sources")?.let { a -> found = List(a.length()) { a.getJSONObject(it).let { o -> o.optString("title") to o.optString("url") } } }
                res.optJSONArray("citations")?.let { a -> cited = List(a.length()) { a.getJSONObject(it).let { o -> Triple(o.optInt("n"), NoteRef(o.optString("f"), o.optString("note")), o.optInt("page", 1)) } } }
                return res.optString("md")
            }
            // tokens render as they arrive (throttled to ~32 ms); leaving the pane cancels this scope, which closes the socket
            val th = AiStream.Throttle { live = it }
            val reply = try {
                take(AiStream.run(prefs.server, "api/chat/stream", body, th::add)).ifBlank { th.text() }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) {
                if (AiStream.unsupported(e)) withContext(Dispatchers.IO) { try { take(JSONObject(Api(prefs.server).slow("api/chat", body))) } catch (e2: Exception) { errText(e2) } }
                else th.text().ifBlank { errText(e) }
            }
            live = null
            if (found.isNotEmpty()) sources[msgs.size] = found
            if (cited.isNotEmpty()) cites[msgs.size] = cited
            msgs += "assistant" to reply; busy = false
            list.animateScrollToItem(msgs.size)
        }
    }
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilterChip(!global, { global = false }, label = { Text("This note") }); Spacer(Modifier.width(6.dp))
            FilterChip(global, { global = true }, label = { Text("All notes") }); Spacer(Modifier.width(6.dp))
            FilterChip(web, { web = !web }, label = { Text("Web") })
            Spacer(Modifier.weight(1f))
            if (msgs.isNotEmpty()) TextButton({ msgs.clear() }) { Text("Clear") }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (msgs.isEmpty()) item { Text(if (global) "Ask across everything you've written — \"where did I note the mixtures shortcut?\"" else "Ask about this page — \"what did I get wrong here?\"",
                color = cs.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp)) }
            itemsIndexed(msgs) { idx, (role, text) ->
                val mine = role == "user"
                Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
                    Box(Modifier.fillMaxWidth(if (mine) 0.85f else 1f).clip(RoundedCornerShape(16.dp))
                        .background(if (mine) cs.primaryContainer else cs.surfaceContainerHigh).padding(12.dp)) {
                        if (mine) Column {
                            thumbs[idx]?.let { ts -> Row(Modifier.padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                ts.forEach { b -> androidx.compose.foundation.Image(b.asImageBitmap(), null, Modifier.size(72.dp).clip(RoundedCornerShape(8.dp)),
                                    contentScale = androidx.compose.ui.layout.ContentScale.Crop) }
                            } }
                            Text(text, color = cs.onPrimaryContainer)
                        } else Column {
                            Markdown(text)
                            cites[idx]?.let { cs2 ->
                                FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    cs2.forEach { (n, r, p) -> AssistChip({ onCite(r, p) }, label = { Text("[$n] ${r.name} p$p", maxLines = 1) }) }
                                }
                            }
                            sources[idx]?.let { srcs ->
                                Text("Sources", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                                srcs.forEach { (t, u) -> Text(t.ifBlank { u }, style = MaterialTheme.typography.bodySmall, color = cs.primary, maxLines = 1,
                                    textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline,
                                    modifier = Modifier.clickable { try { uri.openUri(u) } catch (_: Exception) {} }.padding(vertical = 3.dp)) }
                            }
                        }
                    }
                }
            }
            if (busy) item {
                if (live == null) Box(Modifier.clip(RoundedCornerShape(16.dp)).background(cs.surfaceContainerHigh).padding(horizontal = 14.dp, vertical = 12.dp)) { TypingDots() }
                else Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(cs.surfaceContainerHigh).padding(12.dp)) { Markdown(live!!) }
            }
        }
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                AssistChip({ styleMenu = true }, label = { Text("${CHAT_STYLES.first { it.first == style }.second} · ${CHAT_LENGTHS.first { it.first == length }.second}") })
                DropdownMenu(styleMenu, { styleMenu = false }) {
                    CHAT_STYLES.forEach { (k, l) -> DropdownMenuItem({ Text((if (k == style) "✓ " else "") + l) }, { style = k; sp.edit().putString("chatStyle", k).apply() }) }
                    HorizontalDivider()
                    CHAT_LENGTHS.forEach { (k, l) -> DropdownMenuItem({ Text((if (k == length) "✓ " else "") + l) }, { length = k; sp.edit().putString("chatLength", k).apply() }) }
                }
            }
            pending.forEachIndexed { i, b ->
                androidx.compose.foundation.Image(b.asImageBitmap(), "Remove attachment", Modifier.padding(start = 6.dp).size(36.dp).clip(RoundedCornerShape(6.dp))
                    .clickable { pending.removeAt(i) }, contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
            Box {
                IconButton({ attachMenu = true }, enabled = pending.size < CHAT_MAX_IMAGES) { Ic(R.drawable.nw_tool_image, 22.dp) }
                DropdownMenu(attachMenu, { attachMenu = false }) {
                    DropdownMenuItem({ Text("Gallery image") }, { attachMenu = false; pick.launch("image/*") })
                    DropdownMenuItem({ Text("Lasso selection") }, { attachMenu = false; grabImage(true)?.let { pending += downscale1600(it) } })
                    DropdownMenuItem({ Text("Current page") }, { attachMenu = false; grabImage(false)?.let { pending += downscale1600(it) } })
                }
            }
            OutlinedTextField(input, { input = it }, Modifier.weight(1f), placeholder = { Text("Ask…") }, maxLines = 4,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Send),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { send() }))
            Spacer(Modifier.width(8.dp))
            FilledIconButton(::send, enabled = (input.isNotBlank() || pending.isNotEmpty()) && !busy) { Ic(R.drawable.nw_magic_wand, 18.dp) }
        }
    }
}

/** Notewise "Interactive tabs" generation options, remembered per kind (flashcards | quiz | podcast) so Regenerate keeps them. */
object GenOpts {
    private fun sp(ctx: android.content.Context) = ctx.getSharedPreferences("ink", android.content.Context.MODE_PRIVATE)
    fun get(ctx: android.content.Context, kind: String, key: String, def: String) = sp(ctx).getString("gen.$kind.$key", def)!!
    fun put(ctx: android.content.Context, kind: String, key: String, v: String) = sp(ctx).edit().putString("gen.$kind.$key", v).apply()
    fun count(ctx: android.content.Context, kind: String): Int =
        (if (kind == "quiz") mapOf("fewer" to 4, "standard" to 6, "more" to 12) else mapOf("fewer" to 5, "standard" to 10, "more" to 20))[get(ctx, kind, "count", "standard")] ?: 10
}

/** Notewise auto-name: a note still carrying a default name ("2026-10-06 1432", "Untitled 2", "New note") gets a short title from the laptop's transcription. */
object AutoName {
    private val GENERIC = Regex("""(?i)(PDF )?\d{4}-\d{2}-\d{2}( \d{4})?( \(\d+\))?|untitled( note)?( \d+)?|new note( \d+)?""")
    fun generic(name: String) = GENERIC.matches(name.trim())
    /** Null when the note is already named differently, the laptop is unreachable or there isn't enough written yet. */
    suspend fun suggest(ctx: android.content.Context, store: Store, prefs: Prefs, ref: NoteRef): String? = withContext(Dispatchers.IO) {
        if (!generic(ref.name)) return@withContext null
        try {
            Sync.run(ctx, store)
            val n = JSONObject(Api(prefs.server).slow("api/autoname", JSONObject().put("f", ref.folder).put("n", ref.name))).optString("name").trim()
            n.takeIf { it.isNotEmpty() && it != ref.name }
        } catch (_: Exception) { null }
    }
}

/** Notewise result tiers by % remembered / correct. */
fun resultTier(pct: Int): Pair<String, String> = when {
    pct >= 90 -> "Excellent work!" to "You've really got this down."
    pct >= 70 -> "Great job!" to "Just a few left to polish."
    pct >= 40 -> "Good progress!" to "Keep going, it's sticking."
    else -> "Keep going!" to "Another round will make it stick."
}

/** Options form for [kind]; "voices" (podcast) hides the voice row unless the laptop has more than one. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GenOptionsForm(kind: String, regen: Boolean, voices: List<String> = emptyList(), onGo: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var rev by remember { mutableIntStateOf(0) }
    fun v(key: String, def: String) = GenOpts.get(ctx, kind, key, def).also { rev.hashCode() }
    @Composable fun chips(title: String, key: String, def: String, opts: List<Pair<String, String>>) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            opts.forEach { (k, l) -> FilterChip(v(key, def) == k, { GenOpts.put(ctx, kind, key, k); rev++ }, label = { Text(l) }) }
        }
    }
    Column {
        if (kind != "podcast") chips(if (kind == "quiz") "Number of questions" else "Number of flashcards", "count", "standard",
            listOf("fewer" to "Fewer", "standard" to "Standard", "more" to "More"))
        if (kind != "podcast") chips("Difficulty", "diff", "medium", listOf("easy" to "Easy", "medium" to "Medium", "hard" to "Hard"))
        if (kind == "quiz") {
            Text("Question types", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
            val t = v("types", "single")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                fun flip(has: Boolean, other: Boolean, single: Boolean) {   // keep at least one type selected
                    if (has && !other) return
                    val s = if (single) !has else other; val m = if (single) other else !has
                    GenOpts.put(ctx, kind, "types", if (s && m) "both" else if (s) "single" else "multiple"); rev++
                }
                val s = t == "single" || t == "both"; val m = t == "multiple" || t == "both"
                FilterChip(s, { flip(s, m, true) }, label = { Text("Single choice") })
                FilterChip(m, { flip(m, s, false) }, label = { Text("Multiple choice") })
            }
        }
        if (kind == "podcast") {
            chips("Length", "len", "auto", listOf("auto" to "Auto", "short" to "Short", "medium" to "Medium", "long" to "Long"))
            if (voices.size > 1) chips("Voice", "voice", "female", listOf("male" to "Male", "female" to "Female").filter { it.first in voices })
        }
        Button(onGo, Modifier.fillMaxWidth().padding(top = 20.dp)) { Text(if (regen) "Regenerate" else "Generate") }
    }
}

private class Q(val q: String, val options: List<String>, val answers: Set<Int>, val hint: String, val why: String)

private fun letters(s: Set<Int>) = s.sorted().joinToString(", ") { ('A' + it).toString() }

/** Interactive quiz generated from the note: options form, one question at a time (Hint / Check answer), results, review, retry. */
@Composable
fun QuizPane(store: Store, prefs: Prefs, ref: NoteRef, onBeforeAsk: () -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var qs by remember(ref.id) { mutableStateOf<List<Q>>(emptyList()) }
    var phase by remember(ref.id) { mutableStateOf("options") }   // options | taking | results | review
    var cur by remember(ref.id) { mutableIntStateOf(0) }
    var sel by remember(ref.id) { mutableStateOf(setOf<Int>()) }
    var checked by remember(ref.id) { mutableStateOf(false) }
    var hint by remember(ref.id) { mutableStateOf(false) }
    val outcome = remember(ref.id) { mutableStateMapOf<Int, Boolean>() }   // question -> correct?; absent = skipped
    val picks = remember(ref.id) { mutableStateMapOf<Int, Set<Int>>() }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    fun start() { cur = 0; sel = emptySet(); checked = false; hint = false; outcome.clear(); picks.clear(); phase = "taking" }
    fun next() { if (cur + 1 < qs.size) { cur++; sel = emptySet(); checked = false; hint = false } else phase = "results" }
    fun make() {
        busy = true; error = ""; phase = "options"
        scope.launch {
            onBeforeAsk()
            withContext(Dispatchers.IO) {
                Sync.run(ctx, store)
                try {
                    val body = JSONObject().put("f", ref.folder).put("n", ref.name).put("count", GenOpts.count(ctx, "quiz"))
                        .put("difficulty", GenOpts.get(ctx, "quiz", "diff", "medium")).put("types", GenOpts.get(ctx, "quiz", "types", "single"))
                    val a = JSONObject(Api(prefs.server).slow("api/quiz", body)).getJSONArray("questions")
                    qs = List(a.length()) { i -> a.getJSONObject(i).let { o ->
                        val ans = o.optJSONArray("answers")?.let { x -> List(x.length()) { x.getInt(it) }.toSet() } ?: setOf(o.getInt("answer"))
                        Q(o.optString("q"), o.getJSONArray("options").let { op -> List(op.length()) { op.getString(it) } }, ans, o.optString("hint"), o.optString("why")) } }
                    start()
                } catch (e: Exception) { error = errText(e) }
            }
            busy = false
        }
    }
    Column(modifier) {
        when {
            busy -> Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(20.dp)); Spacer(Modifier.width(12.dp)); Text("Writing questions…") }
            phase == "options" -> Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Test yourself on this note", style = MaterialTheme.typography.titleMedium)
                if (error.isNotEmpty()) Text(error, color = cs.error, modifier = Modifier.padding(top = 8.dp))
                GenOptionsForm("quiz", qs.isNotEmpty(), onGo = ::make)
            }
            phase == "taking" -> {
                val q = qs[cur]; val multi = q.answers.size > 1
                Text("Question ${cur + 1} of ${qs.size}", style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                LinearProgressIndicator({ (cur + (if (checked) 1 else 0)) / qs.size.toFloat() }, Modifier.fillMaxWidth().padding(vertical = 8.dp))
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    Text(q.q, style = MaterialTheme.typography.bodyLarge)
                    if (multi) Text("Select all that apply", style = MaterialTheme.typography.labelMedium, color = cs.primary, modifier = Modifier.padding(top = 4.dp))
                    q.options.forEachIndexed { j, opt ->
                        val on = j in sel
                        val colour = when { !checked -> if (on) cs.primary else cs.outlineVariant; j in q.answers -> cs.primary; on -> cs.error; else -> cs.outlineVariant }
                        Text(opt, Modifier.padding(top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .background(if (on && !checked) cs.primaryContainer else androidx.compose.ui.graphics.Color.Transparent, RoundedCornerShape(10.dp))
                            .border(1.5.dp, colour, RoundedCornerShape(10.dp))
                            .clickable(enabled = !checked) { sel = if (multi) (if (on) sel - j else sel + j) else setOf(j) }.padding(horizontal = 12.dp, vertical = 10.dp),
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    if (hint && !checked) Text(q.hint, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp))
                    if (checked) Text((if (outcome[cur] == true) "✓ " else "✗ ") + q.why, style = MaterialTheme.typography.bodySmall,
                        color = if (outcome[cur] == true) cs.primary else cs.error, modifier = Modifier.padding(top = 10.dp))
                }
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!checked) {
                        if (q.hint.isNotBlank()) TextButton({ hint = !hint }) { Text("Hint") }
                        TextButton({ next() }) { Text("Skip") }
                        Spacer(Modifier.weight(1f))
                        Button({ outcome[cur] = sel == q.answers; picks[cur] = sel; checked = true }, enabled = sel.isNotEmpty()) { Text("Check answer") }
                    } else {
                        Spacer(Modifier.weight(1f))
                        Button({ next() }) { Text(if (cur + 1 < qs.size) "Next" else "Results") }
                    }
                }
            }
            phase == "results" -> {
                val good = outcome.count { it.value }; val (title, sub) = resultTier(good * 100 / qs.size.coerceAtLeast(1))
                Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
                    Text(title, style = MaterialTheme.typography.headlineMedium)
                    Text(sub, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                    Text("$good of ${qs.size} correct", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 16.dp))
                    Button({ phase = "review" }, Modifier.fillMaxWidth()) { Text("Review your answers") }
                    OutlinedButton(::start, Modifier.fillMaxWidth()) { Text("Retry quiz") }
                    TextButton({ phase = "options" }) { Text("Generate new quiz") }
                }
            }
            else -> Column(Modifier.fillMaxSize()) {
                TextButton({ phase = "results" }) { Text("Back to results") }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    listOf("Correct", "Incorrect", "Skipped").forEach { g ->
                        val ids = qs.indices.filter { when (g) { "Correct" -> outcome[it] == true; "Incorrect" -> outcome[it] == false; else -> outcome[it] == null } }
                        if (ids.isNotEmpty()) {
                            item { Text("$g (${ids.size})", style = MaterialTheme.typography.titleMedium, color = if (g == "Correct") cs.primary else if (g == "Incorrect") cs.error else cs.onSurfaceVariant) }
                            items(ids) { i ->
                                val q = qs[i]
                                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(cs.surfaceContainerHigh).padding(12.dp)) {
                                    Text("${i + 1}. ${q.q}", style = MaterialTheme.typography.bodyMedium)
                                    if (g == "Incorrect") Text("Your answer: ${letters(picks[i] ?: emptySet())}", style = MaterialTheme.typography.bodySmall, color = cs.error, modifier = Modifier.padding(top = 4.dp))
                                    Text("Answer key: ${q.answers.sorted().joinToString("; ") { "${'A' + it}. ${q.options[it]}" }}", style = MaterialTheme.typography.bodySmall, color = cs.primary, modifier = Modifier.padding(top = 4.dp))
                                    if (q.why.isNotBlank()) Text(q.why, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Snapshots the laptop keeps before overwriting a note (server.py snapshot()). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VersionsSheet(prefs: Prefs, ref: NoteRef, onBeforeRestore: () -> Unit, onRestored: () -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val api = remember { Api(prefs.server) }
    var list by remember { mutableStateOf<List<JSONObject>?>(null) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(ref.id) {
        list = withContext(Dispatchers.IO) {
            try { JSONArray(api.json("GET", "api/versions?" + api.q(ref.folder, ref.name))).let { a -> List(a.length()) { a.getJSONObject(it) } } }
            catch (e: Exception) { error = errText(e); emptyList() }
        }
    }
    ModalBottomSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp)) {
            Text("Version history", style = MaterialTheme.typography.titleLarge)
            Text("Restoring keeps your current page as a version too.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            if (error.isNotEmpty()) Text(error, color = cs.error, modifier = Modifier.padding(top = 8.dp))
            if (list == null) CircularProgressIndicator(Modifier.padding(16.dp))
            else if (list!!.isEmpty() && error.isEmpty()) Text("No versions yet — one is kept every 10 minutes you edit.", color = cs.onSurfaceVariant, modifier = Modifier.padding(vertical = 16.dp))
        }
        LazyColumn(Modifier.heightIn(max = 480.dp)) {
            items(list ?: emptyList()) { v ->
                val id = v.optString("id")   // YYYYMMDD-HHMMSS
                val label = runCatching { java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).parse(id)!!.time.let { whenText(it) } }.getOrDefault(id)
                ListItem({ Text(label) }, supportingContent = { Text("${v.optInt("strokes")} strokes · ${v.optInt("pages")} page(s)") },
                    trailingContent = { TextButton({
                        scope.launch {
                            onBeforeRestore()
                            val ok = withContext(Dispatchers.IO) {
                                // push first: a dirty local copy would otherwise overwrite the restored one
                                Sync.run(ctx, (ctx.applicationContext as InkApp).store)
                                try { api.json("POST", "api/versions/restore", JSONObject().put("f", ref.folder).put("n", ref.name).put("id", id)); true }
                                catch (e: Exception) { error = errText(e); false }
                            }
                            if (ok) { onRestored(); onDismiss() }
                        }
                    }) { Text("Restore") } })
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
