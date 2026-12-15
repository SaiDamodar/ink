package home.sai.ink

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Flashcard(val q: String, val a: String)

private fun cacheFile(store: Store, ref: NoteRef) = File(store.root.parentFile, ref.id.replace('/', '_') + ".cards.json")

private fun readCards(f: File): List<Flashcard>? = runCatching {
    JSONArray(f.readText()).let { a -> List(a.length()) { a.getJSONObject(it).let { o -> Flashcard(o.getString("q"), o.getString("a")) } } }
}.getOrNull()?.takeIf { it.isNotEmpty() }

/** Lenient: the model may wrap the array in prose or a code fence, so slice from the first '[' to the last ']'. */
private fun parseCards(text: String): List<Flashcard> {
    val s = text.indexOf('['); val e = text.lastIndexOf(']')
    if (s < 0 || e <= s) return emptyList()
    return runCatching {
        JSONArray(text.substring(s, e + 1)).let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }
                .map { Flashcard(it.optString("q").trim(), it.optString("a").trim()) }.filter { it.q.isNotEmpty() && it.a.isNotEmpty() }
        }
    }.getOrDefault(emptyList())
}

private fun writeCards(f: File, cards: List<Flashcard>) = f.writeText(JSONArray(cards.map { JSONObject().put("q", it.q).put("a", it.a) }).toString())

/** Asks the laptop for [n] cards at [diff] difficulty; the new deck replaces the cache. */
private suspend fun makeCards(store: Store, prefs: Prefs, ref: NoteRef, n: Int, diff: String): Pair<List<Flashcard>, String?> = withContext(Dispatchers.IO) {
    try {
        val prompt = "From this note's transcription, write $n $diff-difficulty flashcards for revision. Reply with ONLY a JSON array of objects like [{\"q\":\"question\",\"a\":\"answer\"}], no other text."
        val body = JSONObject().put("f", ref.folder).put("n", ref.name)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("text", prompt)))
        val cards = parseCards(JSONObject(Api(prefs.server).slow("api/chat", body)).optString("md"))
        if (cards.isEmpty()) emptyList<Flashcard>() to "Couldn't make cards from this note yet."
        else { writeCards(cacheFile(store, ref), cards); cards to null }
    } catch (_: Exception) { emptyList<Flashcard>() to "Laptop unreachable — cards are made there." }
}

/** Study flow: options (first time / Generate new) -> cards (Show answer, Got it / Still learning) -> results -> review -> Study again. */
@Composable
fun FlashcardScreen(store: Store, prefs: Prefs, ref: NoteRef, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var deck by remember { mutableStateOf<List<Flashcard>>(emptyList()) }
    var round by remember { mutableStateOf<List<Flashcard>>(emptyList()) }
    var phase by remember { mutableStateOf("loading") }   // loading | options | study | results | review
    var error by remember { mutableStateOf<String?>(null) }
    var idx by remember { mutableIntStateOf(0) }
    var flipped by remember { mutableStateOf(false) }
    val got = remember { mutableStateListOf<Flashcard>() }
    val still = remember { mutableStateListOf<Flashcard>() }
    fun study(cards: List<Flashcard>) { round = cards; idx = 0; flipped = false; got.clear(); still.clear(); phase = "study" }
    LaunchedEffect(ref.id) {
        val cached = withContext(Dispatchers.IO) { readCards(cacheFile(store, ref)) }
        if (cached != null) { deck = cached; study(cached) } else phase = "options"
    }
    fun generate() {
        phase = "loading"; error = null
        scope.launch {
            val (cards, err) = makeCards(store, prefs, ref, GenOpts.count(ctx, "flashcards"), GenOpts.get(ctx, "flashcards", "diff", "medium"))
            error = err
            if (cards.isEmpty()) phase = "options" else { deck = cards; study(cards) }
        }
    }
    fun mark(ok: Boolean) { val c = round[idx]; if (ok) got += c else still += c; if (idx + 1 < round.size) { idx++; flipped = false } else phase = "results" }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = cs.surface) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClose) { Text("Close") }
                    Spacer(Modifier.weight(1f))
                    if (phase == "study") Text("Card ${idx + 1} of ${round.size}", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.weight(1f)); Spacer(Modifier.width(64.dp))
                }
                when (phase) {
                    "loading" -> Box(Modifier.weight(1f), Alignment.Center) { CircularProgressIndicator() }
                    "options" -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).widthIn(max = 480.dp)) {
                        Text("Flashcards", style = MaterialTheme.typography.headlineSmall)
                        error?.let { Text(it, color = cs.error, modifier = Modifier.padding(top = 8.dp)) }
                        GenOptionsForm("flashcards", deck.isNotEmpty(), onGo = ::generate)
                    }
                    "study" -> {
                        val card = round[idx]
                        val rot by animateFloatAsState(if (flipped) 180f else 0f, tween(300), label = "flip")
                        GlassSurface(
                            Modifier.weight(1f).fillMaxWidth().padding(vertical = 16.dp).graphicsLayer { rotationY = rot; cameraDistance = 14f * density }.clickable { flipped = !flipped },
                            RoundedCornerShape(24.dp), shadow = 0.dp
                        ) {
                            val back = rot > 90f
                            Column(Modifier.fillMaxSize().padding(24.dp).graphicsLayer { rotationY = if (back) 180f else 0f },
                                Arrangement.Center, Alignment.CenterHorizontally) {
                                Text(if (back) "ANSWER" else "QUESTION", style = MaterialTheme.typography.labelMedium, color = cs.primary)
                                Spacer(Modifier.height(16.dp))
                                Column(Modifier.verticalScroll(rememberScrollState())) {
                                    Text(if (back) card.a else card.q, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                                }
                            }
                        }
                        if (!flipped) Button({ flipped = true }, Modifier.fillMaxWidth()) { Text("Show answer") }
                        else {
                            TextButton({ flipped = false }) { Text("Show question") }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                OutlinedButton({ mark(false) }, Modifier.weight(1f)) { Text("Still learning") }
                                Button({ mark(true) }, Modifier.weight(1f)) { Text("Got it") }
                            }
                        }
                    }
                    "results" -> {
                        val (title, sub) = resultTier(got.size * 100 / round.size.coerceAtLeast(1))
                        Column(Modifier.weight(1f).widthIn(max = 480.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                            Text(title, style = MaterialTheme.typography.headlineMedium)
                            Text(sub, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                            Text("Got it ${got.size} · Still learning ${still.size}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 16.dp))
                            Button({ phase = "review" }, Modifier.fillMaxWidth()) { Text("Review your cards") }
                            OutlinedButton({ study(if (still.isEmpty()) deck else still.toList()) }, Modifier.fillMaxWidth()) { Text("Study again") }
                            TextButton({ phase = "options" }) { Text("Generate new flashcards") }
                        }
                    }
                    else -> Column(Modifier.weight(1f).fillMaxWidth()) {
                        TextButton({ phase = "results" }) { Text("Back to results") }
                        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            listOf("Got it" to got, "Still learning" to still).forEach { (g, cards) ->
                                if (cards.isNotEmpty()) {
                                    item { Text("$g (${cards.size})", style = MaterialTheme.typography.titleMedium, color = if (g == "Got it") cs.primary else cs.error) }
                                    items(cards.toList()) { c ->
                                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(cs.surfaceContainerHigh).padding(12.dp)) {
                                            Text(c.q, style = MaterialTheme.typography.bodyMedium)
                                            Text(c.a, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
