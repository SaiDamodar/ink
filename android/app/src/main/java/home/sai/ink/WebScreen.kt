package home.sai.ink

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.speech.tts.TextToSpeech
import android.view.MotionEvent
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.Stroke
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.math.hypot

/**
 * Ink on glass over a web page. Stroke points are CSS pixels of the page's document (scroll-independent),
 * kept per page/chapter ("key" = URL, hash included — the scratchpads are one page with #chapter routes).
 * Stylus draws; fingers scroll, tap and select text exactly as in a browser.
 */
@SuppressLint("ViewConstructor")
class WebInkLayer(ctx: Context, private val prefs: Prefs, private val web: WebView, private val onChanged: () -> Unit) : FrameLayout(ctx) {
    var onHistory: (Boolean, Boolean) -> Unit = { _, _ -> }   // (canUndo, canRedo) for the toolbar
    var tool = "pen"           // pen | hl | eraser | hand (stylus taps the page)
    var key = ""; set(v) { field = v; rebuild() }
    var dark = false; set(v) { field = v; rebuild() }
    // default white / black ink follows the page: white ink on a light article would be invisible
    private fun contrast(c: String) = when (c.lowercase()) { "#f2f2f2", "#ffffff", "#000000" -> if (dark) "#f2f2f2" else "#000000"; else -> c }
    val all = HashMap<String, MutableList<StrokeData>>()
    private val shown = ArrayList<Pair<StrokeData, Stroke>>()
    private val undo = ArrayList<Pair<List<StrokeData>, List<StrokeData>>>()   // (removed, added)
    private val redo = ArrayList<Pair<List<StrokeData>, List<StrokeData>>>()
    private val renderer = CanvasStrokeRenderer.create()
    private val live = InProgressStrokesView(ctx)
    private val toWorld = Matrix(); private val toScreen = Matrix()
    private var strokeId: InProgressStrokeId? = null
    private var erasing = false
    private val tools = HashMap<InProgressStrokeId, String>()

    private val done = object : View(ctx) {
        override fun onDraw(c: Canvas) {
            c.save(); c.concat(toScreen)
            val hl = shown.filter { it.first.t == "hl" }
            if (hl.isNotEmpty()) { c.saveLayerAlpha(null, HL_ALPHA); hl.forEach { renderer.draw(c, it.second, toScreen) }; c.restore() }
            shown.filter { it.first.t != "hl" }.forEach { renderer.draw(c, it.second, toScreen) }
            c.restore()
        }
    }

    init {
        addView(done, LayoutParams(-1, -1)); addView(live, LayoutParams(-1, -1))
        live.addFinishedStrokesListener(object : InProgressStrokesFinishedListener {
            override fun onStrokesFinished(strokes: Map<InProgressStrokeId, Stroke>) {
                for ((id, st) in strokes) {
                    val hl = tools.remove(id) == "hl"
                    val ins = st.inputs
                    val pts = List(ins.size) { i -> val p = ins.get(i); floatArrayOf(p.x, p.y, if (p.pressure < 0) 0.5f else p.pressure) }
                    val sd = StrokeData(t = if (hl) "hl" else "pen", c = colourHex(st.brush.colorIntArgb), w = if (hl) prefs.hlSize.toFloat() else prefs.penSize * 0.6f,
                        pts = pts, pk = if (hl) null else prefs.penKind, sens = if (hl) null else prefs.sens)
                    add(listOf(sd), emptyList())
                }
                live.removeFinishedStrokes(strokes.keys)
            }
        })
        web.setOnScrollChangeListener { _, _, _, _, _ -> sync() }
    }

    /** CSS px of the document -> screen px of this view. */
    fun sync() {
        val d = resources.displayMetrics.density
        toScreen.reset(); toScreen.postScale(d, d); toScreen.postTranslate(-web.scrollX.toFloat(), -web.scrollY.toFloat())
        toScreen.invert(toWorld); done.invalidate()
    }

    private fun rebuild() { shown.clear(); all[key]?.forEach { shown += it to toInkStroke(it.copy(c = contrast(it.c))) }; sync() }
    private fun add(added: List<StrokeData>, removed: List<StrokeData>, record: Boolean = true) {
        val list = all.getOrPut(key) { mutableListOf() }
        list.removeAll(removed.toSet()); list.addAll(added)
        if (record) { undo += removed to added; redo.clear() }
        rebuild(); onChanged(); onHistory(undo.isNotEmpty(), redo.isNotEmpty())
    }
    fun undo() { val s = undo.removeLastOrNull() ?: return; redo += s; add(s.first, s.second, record = false) }
    fun redo() { val s = redo.removeLastOrNull() ?: return; undo += s; add(s.second, s.first, record = false) }

    private fun brush() = if (tool == "hl") brushFor("hl", null, prefs.hlColour, prefs.hlSize.toFloat())
        else brushFor("pen", prefs.penKind, contrast(prefs.penColour), prefs.penSize * 0.6f)

    private fun eraseAt(x: Float, y: Float) {
        val w = floatArrayOf(x, y).also { toWorld.mapPoints(it) }
        val hit = all[key]?.filter { s -> s.pts.any { hypot(it[0] - w[0], it[1] - w[1]) < 10f + s.w } } ?: return
        if (hit.isNotEmpty()) add(emptyList(), hit)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val pen = e.getToolType(0).let { it == MotionEvent.TOOL_TYPE_STYLUS || it == MotionEvent.TOOL_TYPE_ERASER }
        if (!pen || tool == "hand") return false            // fingers (and the pen in hand mode) reach the page
        val erase = tool == "eraser" || e.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER ||
            (e.buttonState and (MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_STYLUS_SECONDARY)) != 0
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                sync()
                if (erase) { erasing = true; eraseAt(e.x, e.y); return true }
                requestUnbufferedDispatch(e)
                val ce = if (tool == "pen" && prefs.penKind == "natural") curvedEvent(e, 0, prefs.pressCurve) else e
                strokeId = try { live.startStroke(ce, 0, brush(), toWorld).also { tools[it] = tool } } finally { if (ce !== e) ce.recycle() }
            }
            MotionEvent.ACTION_MOVE -> if (erasing) eraseAt(e.x, e.y) else strokeId?.let {
                val ce = if (tool == "pen" && prefs.penKind == "natural") curvedEvent(e, 0, prefs.pressCurve) else e
                try { live.addToStroke(ce, 0, it, null) } finally { if (ce !== e) ce.recycle() }
            }
            MotionEvent.ACTION_UP -> { if (!erasing) strokeId?.let { live.finishStroke(e, 0, it) }; strokeId = null; erasing = false }
            MotionEvent.ACTION_CANCEL -> { strokeId?.let { live.cancelStroke(it, e) }; strokeId = null; erasing = false }
        }
        return true
    }

    fun toJson() = JSONObject().also { o -> all.forEach { (k, v) -> if (v.isNotEmpty()) o.put(k, JSONArray().also { a -> v.forEach { a.put(it.toJson()) } }) } }
    fun load(o: JSONObject?) {
        all.clear()
        o?.keys()?.forEach { k -> val a = o.getJSONArray(k); all[k] = MutableList(a.length()) { StrokeData.from(a.getJSONObject(it)) } }
        rebuild()
    }
}

/** Opens the saved site (zip) or the live URL. */
private fun startUrl(store: Store, ref: NoteRef, web: JSONObject): Pair<String?, String?> {
    web.optString("url").ifEmpty { null }?.let { return it to null }
    val zip = File(store.assets(ref), web.optString("file"))
    if (!zip.isFile) return null to "The page hasn't synced to this tablet yet — open Ink while the laptop is reachable."
    val out = File(store.root.parentFile, "web/${ref.path}/${zip.nameWithoutExtension}")   // once per zip version
    if (!File(out, ".done").exists()) {
        out.parentFile?.deleteRecursively(); out.mkdirs()
        ZipInputStream(zip.inputStream()).use { z ->
            generateSequence { z.nextEntry }.forEach { e ->
                val f = File(out, e.name)
                if (!f.canonicalPath.startsWith(out.canonicalPath + File.separator)) return@forEach   // zip slip
                if (e.isDirectory) f.mkdirs() else { f.parentFile?.mkdirs(); f.outputStream().use { z.copyTo(it) } }
            }
        }
        File(out, ".done").writeText("")
    }
    return "file://" + File(out, web.optString("entry").ifEmpty { "index.html" }).path to null
}

/**
 * "Dark" for any site: invert the whole page, then invert pictures back so photos look normal.
 * Works where a site has no dark theme of its own (Aeon renders dim grey on black otherwise).
 */
private const val DARK_JS = """(function(d){var s=d.getElementById('ink-dark');
if(!s){s=d.createElement('style');s.id='ink-dark';(d.head||d.documentElement).appendChild(s);}
s.textContent='html{background:#fff!important;filter:invert(1) hue-rotate(180deg)!important}'+
'img,video,picture,canvas,iframe,svg image,[style*="background-image"]{filter:invert(1) hue-rotate(180deg)!important}';})(document)"""
/** Luminance 0..1 of what the page paints behind its text (transparent = the WebView's white). */
private const val BG_JS = """(function(){var e=[document.body,document.documentElement];for(var i=0;i<2;i++){if(!e[i])continue;
var c=getComputedStyle(e[i]).backgroundColor.match(/[\d.]+/g);if(c&&(c.length<4||+c[3]>0))return (0.299*c[0]+0.587*c[1]+0.114*c[2])/255;}return 1})()"""
private const val LIGHT_JS = "(function(d){var s=d.getElementById('ink-dark');if(s)s.remove();})(document)"

/** Appended to Firefox's Readability.js (assets): "R" if this is already our reader page, the article as JSON, or "" if none. */
private const val READER_JS = """;(function(){if(document.documentElement.getAttribute('data-ink-reader'))return 'R';
try{var a=new Readability(document.cloneNode(true)).parse();if(!a||(a.textContent||'').length<300)return '';
return JSON.stringify({t:a.title||'',b:a.byline||'',s:a.siteName||'',c:a.content||''});}catch(e){return ''}})()"""

private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

/** Firefox-style reader page: one column, serif, text + pictures only. The site's scripts don't come along. */
private fun readerHtml(a: JSONObject, dark: Boolean): String {
    val (bg, fg, dim, link) = if (dark) listOf("#000", "#e8e6e3", "#9a9a9a", "#8ab4f8") else listOf("#fff", "#1d1d1f", "#666", "#1a5fb4")
    val by = listOf(a.optString("b"), a.optString("s")).filter { it.isNotBlank() }.joinToString(" · ")
    return """<!doctype html><html data-ink-reader="1"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><style>
html,body{background:$bg;color:$fg;margin:0}
body{font:21px/1.65 Georgia,'Noto Serif',serif;padding:28px 6vw 120px;max-width:44em;margin:auto}
h1{font:700 1.6em/1.25 sans-serif;margin:.2em 0 .3em}
.by{color:$dim;font:15px sans-serif;margin-bottom:2em}
a{color:$link}
img,video,figure,picture,svg{max-width:100%!important;height:auto!important}
figure{margin:1.5em 0}figcaption{color:$dim;font:14px/1.4 sans-serif}
blockquote{border-left:3px solid $dim;margin-left:0;padding-left:1em;color:$dim}
pre,code{white-space:pre-wrap}
</style></head><body><h1>${esc(a.optString("t"))}</h1><div class="by">${esc(by)}</div>${a.optString("c")}</body></html>"""
}

/** Word card: dictionaryapi.dev (free, flaky: retried), then Wiktionary; speech is on-device TTS. */
private fun lookup(word: String): String {
    val w = URLEncoder.encode(word.lowercase(), "UTF-8")
    var offline = false
    repeat(3) {
        try { return dictCard(URL("https://api.dictionaryapi.dev/api/v2/entries/en/$w").readText()) }
        catch (_: java.io.FileNotFoundException) { }
        catch (_: Exception) { offline = true; Thread.sleep(400) }
    }
    try { return wiktCard(URL("https://en.wiktionary.org/api/rest_v1/page/definition/$w").readText()) }
    catch (_: java.io.FileNotFoundException) { }
    catch (_: Exception) { offline = true }
    return if (offline) "Offline — tap 🔊 to hear it." else "No dictionary entry — tap 🔊 to hear it."
}

private fun wiktCard(json: String): String {
    val ms = JSONObject(json).getJSONArray("en")
    val sb = StringBuilder()
    for (i in 0 until minOf(3, ms.length())) {
        val m = ms.getJSONObject(i); sb.append("## ${m.optString("partOfSpeech").lowercase()}\n")
        val ds = m.getJSONArray("definitions")
        for (j in 0 until minOf(2, ds.length()))
            sb.append("- ${ds.getJSONObject(j).optString("definition").replace(Regex("<[^>]*>"), "").trim()}\n")
    }
    return sb.toString()
}

private fun dictCard(json: String): String {
    val a = JSONArray(json)
    val e = a.getJSONObject(0)
    val ipa = e.optString("phonetic").ifEmpty { e.optJSONArray("phonetics")?.let { p -> (0 until p.length()).map { p.getJSONObject(it).optString("text") }.firstOrNull { it.isNotEmpty() } } ?: "" }
    val sb = StringBuilder(if (ipa.isNotEmpty()) "**$ipa**\n\n" else "")
    val ms = e.getJSONArray("meanings")
    for (i in 0 until minOf(3, ms.length())) {
        val m = ms.getJSONObject(i); sb.append("## ${m.optString("partOfSpeech")}\n")
        val ds = m.getJSONArray("definitions")
        for (j in 0 until minOf(2, ds.length())) {
            val d = ds.getJSONObject(j); sb.append("- ${d.optString("definition")}\n")
            d.optString("example").ifEmpty { null }?.let { sb.append("  - “$it”\n") }
        }
    }
    return sb.toString()
}

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
fun WebScreen(store: Store, ref: NoteRef, onClose: () -> Unit, onSwitch: (NoteRef) -> Unit = {}) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val prefs = remember { Prefs(ctx) }
    val doc = remember(ref.id) { store.load(ref) }
    val web = doc.web ?: JSONObject()
    var url by remember(ref.id) { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf("") }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var layer by remember { mutableStateOf<WebInkLayer?>(null) }
    var tool by remember { mutableStateOf("pen") }
    var selected by remember { mutableStateOf("") }
    var card by remember { mutableStateOf<Pair<String, String?>?>(null) }
    var dark by remember(ref.id) { mutableStateOf(web.optBoolean("dark", false)) }
    var pageDark by remember { mutableStateOf(false) }
    var reader by remember(ref.id) { mutableStateOf(web.optBoolean("reader", false)) }
    var article by remember { mutableStateOf<JSONObject?>(null) }   // last extracted article, so Dark can re-render it
    var realUrl by remember { mutableStateOf("") }                    // the site page behind the reader view
    fun showReader(v: WebView, a: JSONObject) =
        v.loadDataWithBaseURL(realUrl, readerHtml(a, dark), "text/html", "utf-8", "$realUrl#ink-reader")
    fun applyTheme(v: WebView?) {
        if (reader) {   // reader page carries its own colours; inverting it would undo them
            v?.evaluateJavascript(LIGHT_JS, null)
            v?.evaluateJavascript(BG_JS) { r -> layer?.dark = (r.toFloatOrNull() ?: 1f) < 0.5f }
            return
        }
        v?.evaluateJavascript(if (dark) DARK_JS else LIGHT_JS, null)
        // ink contrast follows what's actually on screen: a site's own dark theme, flipped by our invert
        v?.evaluateJavascript(BG_JS) { r -> pageDark = (r.toFloatOrNull() ?: 1f) < 0.5f; layer?.dark = pageDark != dark }
    }
    var tts by remember { mutableStateOf<TextToSpeech?>(null) }    // bound on first use: keeps it off the page-open path
    DisposableEffect(Unit) { onDispose { tts?.shutdown() } }
    fun speak(t: String) {
        tts?.let { it.language = Locale.US; it.speak(t, TextToSpeech.QUEUE_FLUSH, null, "ink"); return }
        var engine: TextToSpeech? = null
        engine = TextToSpeech(ctx) { ok -> if (ok == TextToSpeech.SUCCESS) engine?.let { it.language = Locale.US; it.speak(t, TextToSpeech.QUEUE_FLUSH, null, "ink") } }
        tts = engine
    }
    fun save() {
        val l = layer ?: return
        doc.extra.put("webInk", l.toJson())
        val json = doc.toJson().toString()
        scope.launch(Dispatchers.IO) { store.write(ref, json); InkApp.syncSoon(ctx) }
    }
    LaunchedEffect(ref.id) {
        withContext(Dispatchers.IO) { startUrl(store, ref, web) }.let { (u, e) -> url = u; error = e ?: "" }
    }
    val readJs = remember { ctx.assets.open("Readability.js").bufferedReader().use { it.readText() } + READER_JS }
    fun extract(v: WebView, pageUrl: String) = v.evaluateJavascript(readJs) { r ->
        val s = (org.json.JSONTokener(r ?: "null").nextValue() as? String).orEmpty()
        when {
            s == "R" -> { layer?.key = "$realUrl#ink-reader"; applyTheme(v); layer?.sync() }   // ink drawn in reader view stays with it
            s.isEmpty() -> {
                reader = false; web.put("reader", false); save(); applyTheme(v); layer?.sync()
                android.widget.Toast.makeText(ctx, "No article on this page for reader view", android.widget.Toast.LENGTH_SHORT).show()
            }
            else -> { realUrl = pageUrl; JSONObject(s).also { article = it; showReader(v, it) } }
        }
    }
    var optsOpen by remember { mutableStateOf(prefs.optsOpen) }
    var optTick by remember { mutableIntStateOf(0) }
    var minimal by remember { mutableStateOf(prefs.minimal) }
    var quickSwitch by remember { mutableStateOf(false) }
    var canUndo by remember { mutableStateOf(false) }; var canRedo by remember { mutableStateOf(false) }
    var barInset by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(tool) { layer?.tool = tool }
    LaunchedEffect(layer) { layer?.onHistory = { u, r -> canUndo = u; canRedo = r } }
    // in reader view Back leaves the note: going back to the site page would just re-open the reader
    BackHandler { if (quickSwitch) quickSwitch = false else if (!reader && webView?.canGoBack() == true) webView?.goBack() else onClose() }

    val sbTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val webTop = if (minimal || barInset <= 0f) sbTop else maxOf(sbTop, with(androidx.compose.ui.platform.LocalDensity.current) { barInset.toDp() })
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(top = webTop)) {
        Box(Modifier.fillMaxSize()) {
            when {
                error.isNotEmpty() -> Text(error, Modifier.padding(24.dp), color = cs.onSurfaceVariant)
                url == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                else -> AndroidView({ c ->
                    val wv = WebView(c).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true           // the scratchpads keep progress in localStorage
                        settings.allowFileAccess = true
                        settings.mediaPlaybackRequiresUserGesture = false
                        settings.setSupportZoom(false)             // ink is pinned to CSS px; a zoomed page would slide under it
                        setBackgroundColor(android.graphics.Color.WHITE)   // pages assume white behind them
                        webChromeClient = WebChromeClient()
                        addJavascriptInterface(object {
                            @JavascriptInterface fun sel(t: String) { post { selected = t.trim().take(200) } }
                        }, "InkBridge")
                    }
                    val lay = WebInkLayer(c, prefs, wv) { save() }.also { l ->
                        l.tool = tool; l.load(doc.extra.optJSONObject("webInk"))
                        wv.webViewClient = object : WebViewClient() {
                            override fun doUpdateVisitedHistory(v: WebView, u: String, reload: Boolean) { l.key = if (u.startsWith("file:")) u.substringAfter("/site-").substringAfter("/") else u }   // survives re-imports of the zip
                            override fun onPageFinished(v: WebView, u: String) {
                                v.evaluateJavascript("document.addEventListener('selectionchange',()=>{clearTimeout(window.__ik);" +
                                    "window.__ik=setTimeout(()=>InkBridge.sel(String(getSelection())),400)})", null)
                                if (reader) extract(v, u) else { realUrl = u; applyTheme(v); l.sync() }
                            }
                        }
                    }
                    webView = wv; layer = lay
                    wv.loadUrl(url!!)
                    FrameLayout(c).apply { addView(wv, FrameLayout.LayoutParams(-1, -1)); addView(lay, FrameLayout.LayoutParams(-1, -1)) }
                }, Modifier.fillMaxSize(), onRelease = { webView?.destroy() })
            }
            if (selected.isNotEmpty()) Surface(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp), shape = MaterialTheme.shapes.extraLarge,
                color = cs.secondaryContainer, tonalElevation = 4.dp, shadowElevation = 6.dp) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("“${selected.take(40)}${if (selected.length > 40) "…" else ""}”", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(end = 8.dp))
                    TextButton({ speak(selected) }) { Text("🔊 Speak") }
                    if (selected.split(Regex("\\s+")).size <= 3) TextButton({
                        val w = selected; card = w to null
                        scope.launch { val md = withContext(Dispatchers.IO) { lookup(w.trim { !it.isLetter() }) }; card = w to md }
                    }) { Text("Meaning") }
                }
            }
        }
        }
        WebBars(prefs, tool, onTool = { k -> if (tool == k) { optsOpen = !optsOpen; prefs.optsOpen = optsOpen } else { tool = k; optsOpen = true; prefs.optsOpen = true } },
            canUndo, canRedo, onUndo = { layer?.undo() }, onRedo = { layer?.redo() }, onHome = onClose, quickSwitch = quickSwitch, onQuickSwitch = { quickSwitch = !quickSwitch },
            dark = dark, onDark = { dark = !dark; web.put("dark", dark); save()
                val a = article; val v = webView
                if (reader && a != null && v != null) showReader(v, a) else applyTheme(v) },
            reader = reader, onReader = {
                reader = !reader; web.put("reader", reader); save()
                webView?.let { v -> if (reader) extract(v, v.url ?: realUrl) else v.loadUrl(realUrl.ifEmpty { url ?: "" }) }
            }, onReload = { webView?.reload() }, minimal = minimal, onMinimal = { minimal = it; prefs.minimal = it },
            optsOpen = optsOpen, onOpts = { optsOpen = it; prefs.optsOpen = it }, optTick = optTick, onOptChange = { optTick++ }, topInset = { barInset = it })
        androidx.compose.animation.AnimatedVisibility(quickSwitch, Modifier.align(Alignment.CenterStart)) {
            QuickSwitchPanel(store, prefs, ref, Modifier.statusBarsPadding().padding(top = 64.dp), onSwitch = { quickSwitch = false; onSwitch(it) }, onClose = { quickSwitch = false })
        }
    }
    card?.let { (w, md) ->
        ModalBottomSheet({ card = null }) {
            Column(Modifier.padding(horizontal = 24.dp).verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(w, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                    FilledTonalButton({ speak(w) }) { Text("🔊 Speak") }
                }
                Spacer(Modifier.height(8.dp))
                if (md == null) CircularProgressIndicator() else Markdown(md)
                Spacer(Modifier.height(32.dp))
            }
        }
    }
}
