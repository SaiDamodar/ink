package home.sai.ink

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.*

/** Settings → Theme override. Global (not scoped to App()'s composition) so the MaterialTheme
 *  root in onCreate — which is built before App() — recomposes the moment Settings changes it. */
object AppTheme { val mode = mutableStateOf("dark") }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        pickHighRefresh()
        home.sai.ink.lg.LgSelfCheck.run(this)   // Liquid Glass port: builds every AGSL program once, logs compile errors (lg/LgSelfCheck.kt)
        val store = (application as InkApp).store
        AppTheme.mode.value = Prefs(this).theme
        AppLock.appLocked.value = AppLock.appLocked.value || Prefs(this).appLock   // cold start
        takeShare(intent)
        setContent {
            // Material You: the scheme Android derives from the wallpaper (12+), plain M3 otherwise;
            // dark/light picked by the theme override, "system" falls back to isSystemInDarkTheme()
            val ctx = LocalContext.current
            val dark = when (AppTheme.mode.value) { "light" -> false; "dark" -> true; else -> androidx.compose.foundation.isSystemInDarkTheme() }
            val baseScheme = if (Build.VERSION.SDK_INT >= 31) { if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx) }
                else if (dark) darkColorScheme() else lightColorScheme()
            val scheme = AgentTheme.apply(ctx, baseScheme, dark)   // colour overrides set over the agent channel (AgentControl.kt)
            val lockPrefs = remember { Prefs(ctx) }
            MaterialTheme(colorScheme = scheme) { Surface(Modifier.fillMaxSize(), color = scheme.surface) {
                InkGlassApp(Modifier.fillMaxSize()) {
                    if (AppLock.appLocked.value) LockScreen(lockPrefs, "Ink is locked") { AppLock.appLocked.value = false } else App(store)
                    InputInspectorPanel()
                    UpdatePill()
                    GlassToaster()
                }
            } }
        }
    }

    /** Android 16 votes the default frame-rate category at 60 Hz (normal=60, high=90). Ask for the panel's best mode <= 120 Hz at the
     *  current resolution, and (API 35+) vote the HIGH category on the whole window. */
    private fun pickHighRefresh() {
        try {
            val d = if (Build.VERSION.SDK_INT >= 30) display else @Suppress("DEPRECATION") windowManager.defaultDisplay
            if (d != null) {
                val cur = d.mode
                val best = d.supportedModes.filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight && it.refreshRate <= 120.5f }
                    .maxByOrNull { it.refreshRate }
                if (best != null) window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId; preferredRefreshRate = best.refreshRate }
            }
            if (Build.VERSION.SDK_INT >= 35) window.decorView.requestedFrameRate = android.view.View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
        } catch (_: Throwable) {}
    }

    override fun onStart() { super.onStart(); AppLock.onStart(Prefs(this)) }
    override fun onStop() { super.onStop(); AppLock.onStop() }
    override fun onResume() { super.onResume(); InkApp.syncSoon(this); NoteBeat.start(this); DevLog.start(this); DevLog.ev("resume") }
    // stylus side buttons that arrive as keys (KEYCODE_STYLUS_BUTTON_PRIMARY..TAIL, API 34)
    override fun dispatchGenericMotionEvent(ev: android.view.MotionEvent): Boolean { InputInspector.motion(this, ev, "HOVER"); return super.dispatchGenericMotionEvent(ev) }
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean { InputInspector.motion(this, ev, "TOUCH"); return super.dispatchTouchEvent(ev) }
    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); InputInspector.note(this, if (hasFocus) "window focus back" else "window LOST focus (system grabbed it — e.g. a pen shortcut overlay)") }
    override fun onPause() { super.onPause(); NoteBeat.stop(this); InputInspector.note(this, "activity paused"); DevLog.ev("pause") }
    private val penRelease = Runnable { PenButton.held = false }
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        InputInspector.key(this, event)
        if (event.repeatCount == 0) DevLog.ev("key", "code" to event.keyCode, "down" to (event.action == android.view.KeyEvent.ACTION_DOWN), "dev" to event.device?.name)
        // Xiaomi pens send their buttons as PAGE_UP/PAGE_DOWN (92/93, Notewise decompile) — only treat them as the pen when no real keyboard sent them
        val xiaomiPen = event.keyCode in 92..93 && event.device?.let { it.name.contains("pen", true) || it.name.contains("stylus", true) ||
            it.keyboardType != android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC } != false
        // Xiaomi Focus Pen Pro: KEYCODE_BUTTON_7 (194) from "Xiaomi Focus Pen Pro Mouse" (input inspector, 2026-10-06), as quick
        // down/up pairs ~0.2 s apart — so release only after a short quiet gap, or a held button would flicker eraser↔pen
        val penDev = event.device?.name?.let { it.contains("pen", true) || it.contains("stylus", true) } == true
        PageNav.key(this, event, xiaomiPen)?.let { return it }
        if (event.keyCode in 308..311 || xiaomiPen || event.keyCode == android.view.KeyEvent.KEYCODE_BUTTON_7 || penDev) {
            window.decorView.removeCallbacks(penRelease)
            if (event.action == android.view.KeyEvent.ACTION_DOWN) PenButton.held = true else window.decorView.postDelayed(penRelease, 350)
            if (event.repeatCount == 0) PenButton.report(this, "key:" + (event.device?.name ?: "?"), event.action, event.keyCode, 0)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onNewIntent(intent: android.content.Intent) { super.onNewIntent(intent); takeShare(intent) }

    private fun takeShare(i: android.content.Intent?) {
        if (DeepLink.take(i)) return
        if (i?.action != android.content.Intent.ACTION_SEND) return
        val text = i.getStringExtra(android.content.Intent.EXTRA_TEXT) ?: return
        val url = Regex("https?://\\S+").find(text)?.value ?: return
        shared.value = url to (i.getStringExtra(android.content.Intent.EXTRA_SUBJECT) ?: text.replace(url, "").trim())
    }

    companion object { val shared = mutableStateOf<Pair<String, String>?>(null) }   // (url, title) from the share sheet
}

/** A note name the server accepts (server.py safe()), made from a page title or URL. */
fun nameFrom(title: String, url: String): String {
    val raw = title.ifBlank { url.substringAfter("://").substringAfter('/').substringBefore('?').replace('/', ' ').replace('-', ' ') }
    return raw.replace(Regex("[^\\w .,()&+-]"), " ").replace(Regex("\\s+"), " ").trim().take(60).trim().ifEmpty { "Web page" }
}

@Composable
fun ShareDialog(store: Store, url: String, title: String, onDone: (NoteRef?) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val folders = remember { store.allFolders() }
    var folder by remember { mutableStateOf(folders.firstOrNull { it == "VARC" } ?: folders.firstOrNull() ?: "Personal") }
    var name by remember { mutableStateOf(nameFrom(title, url)) }
    var pick by remember { mutableStateOf(false) }
    var clip by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    val taken = store.meta(NoteRef(folder, name))?.deleted == false
    AlertDialog(onDismissRequest = { if (!busy) onDone(null) }, title = { Text("Save page to Ink") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(url, style = MaterialTheme.typography.bodySmall, maxLines = 2, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true,
                isError = !validName(name.trim()) || taken, supportingText = { if (taken) Text("A note with that name exists") })
            Box {
                OutlinedButton({ pick = true }, Modifier.fillMaxWidth()) { Ic(R.drawable.nw_folder, 18.dp); Spacer(Modifier.width(8.dp)); Text(folder) }
                DropdownMenu(pick, { pick = false }) { folders.forEach { f -> DropdownMenuItem({ Text(f) }, { folder = f; pick = false }) } }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable(enabled = !busy) { clip = !clip }) {
                Checkbox(clip, { clip = it }, enabled = !busy)
                Text("Clip page text (readable copy, needs the laptop)")
            }
            err?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        } },
        confirmButton = { TextButton({
            val r = NoteRef(folder, name.trim())
            if (!clip) {
                store.write(r, Doc(tpl = Tpl(kind = "blank"), web = org.json.JSONObject().put("url", url).put("reader", true).put("dark", true)).toJson().toString())
                onDone(r); return@TextButton
            }
            busy = true; err = null
            scope.launch {
                val doc = Doc(tpl = Tpl(kind = "blank"), web = org.json.JSONObject().put("url", url))
                val clipped = withContext(Dispatchers.IO) {
                    try { org.json.JSONObject(Api(Prefs(ctx).server).slow("api/clip", org.json.JSONObject().put("url", url))) }
                    catch (e: Exception) { err = "Couldn't clip (${e.message?.take(120) ?: "laptop unreachable"}) — saved the link only"; null }
                }
                if (clipped != null) clipElements(clipped.optString("title"), clipped.optString("text"), url, doc)
                store.write(r, doc.toJson().toString())
                busy = false
                if (clipped != null) onDone(r) else { delay(1800); onDone(r) }
            }
        }, enabled = validName(name.trim()) && !taken && !busy) { Text(if (busy) "Clipping…" else "Save & open") } },
        dismissButton = { TextButton({ onDone(null) }, enabled = !busy) { Text("Cancel") } })
}

/** Web clipper: a linked header (title + source URL) and the readable text below it, as text elements on a
 *  1000-wide page. Heights are estimated (~70 chars/line at size 24, 32 px/line) and pages grow to fit. */
fun clipElements(title: String, text: String, url: String, doc: Doc) {
    val body = text.take(8000)
    val lines = body.split('\n').sumOf { maxOf(1, (it.length + 69) / 70) }
    val head = Element(type = "text", x = 50f, y = 50f, w = 900f, h = 80f, text = (title.ifBlank { "Web page" }) + "\n" + url, size = 24f, c = "#1a5fb4", link = url)
    val bodyH = lines * 32f + 40f
    doc.elements.add(head)
    doc.elements.add(Element(type = "text", x = 50f, y = 140f, w = 900f, h = bodyH, text = body, size = 24f))
    doc.pages = maxOf(1, ((140f + bodyH) / 1414f).let { kotlin.math.ceil(it.toDouble()).toInt() })
}

// ============================================================================ shell
@Composable
fun App(store: Store) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    var open by remember { mutableStateOf(prefs.lastOpen?.takeIf { prefs.restoreLast }?.let { store.ref(it) }?.takeIf { store.meta(it)?.deleted == false }) }
    var settings by remember { mutableStateOf(false) }
    var todo by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    var lastUpdateCheck by remember { mutableLongStateOf(0L) }
    DisposableEffect(Unit) { store.onChange { tick++ }; onDispose { } }
    // keep in step with the laptop while the app is open, and obey `ink open ...` from it
    LaunchedEffect(Unit) {
        while (true) {
            val cmds = withContext(Dispatchers.IO) {
                Sync.run(ctx, store)
                if (System.currentTimeMillis() - lastUpdateCheck > 60_000) { lastUpdateCheck = System.currentTimeMillis(); Updater.check(ctx) }
                if (AgentControl.legacy) Sync.commands(ctx) else emptyList()   // new servers push commands over the long-poll in AgentControl.run
            }
            for (c in cmds) if (c.optString("type") == "open") {
                val r = NoteRef(c.optString("f"), c.optString("n"))
                if (store.meta(r)?.deleted == false) { settings = false; open = r; prefs.lastOpen = r.id }
            }
            delay(8_000)
        }
    }
    // remote control from the laptop (AgentControl.kt): long-poll while the app is in the foreground
    val agentHost = remember { AgentControl.Host(open = { r -> settings = false; open = r; prefs.lastOpen = r.id }, home = { open = null; prefs.lastOpen = null }, settings = { settings = it }, current = { open }, inSettings = { settings }) }
    LaunchedEffect(Unit) { AgentControl.run(ctx, store, agentHost) }
    DeepLinkEffect(store) { settings = false; open = it; prefs.lastOpen = it.id }
    if (Auth.needed.value) PairDialog { Auth.needed.value = false; if (Auth.key.isEmpty()) Auth.snoozedUntil = System.currentTimeMillis() + 10 * 60_000 }
    MainActivity.shared.value?.let { (u, t) -> ShareDialog(store, u, t) { r ->
        MainActivity.shared.value = null
        if (r != null) { InkApp.syncSoon(ctx); settings = false; open = r; prefs.lastOpen = r.id }
    } }
    // screen key: "" home, "settings", or the open note. Opening grows in from slightly smaller (Material
    // container-transform feel); closing shrinks away — instead of the old hard cut between screens
    val screen = when { settings -> "settings"; todo -> "todo"; open != null -> "note:" + open!!.id; else -> "" }
    androidx.compose.animation.AnimatedContent(screen, label = "screen", transitionSpec = {
        val opening = targetState.isNotEmpty() && initialState.isEmpty()
        val closing = targetState.isEmpty()
        val ease = androidx.compose.animation.core.FastOutSlowInEasing
        when {
            opening -> (fadeIn(tween(200, easing = ease)) + androidx.compose.animation.scaleIn(tween(280, easing = ease), initialScale = 0.92f)) togetherWith fadeOut(tween(120))
            closing -> fadeIn(tween(200)) togetherWith (fadeOut(tween(160)) + androidx.compose.animation.scaleOut(tween(220, easing = ease), targetScale = 0.94f))
            else -> fadeIn(tween(180)) togetherWith fadeOut(tween(120))
        }
    }) { s ->
        val r = if (s.startsWith("note:")) store.ref(s.removePrefix("note:")) else null
        when {
            s == "settings" -> SettingsScreen(prefs, store) { settings = false }
            s == "todo" -> TodoScreen { todo = false }
            r != null && store.meta(r)?.locked == true && r.id !in AppLock.unlocked.value && AppLock.canGate(ctx, prefs) ->   // nothing to unlock with = no lock, never a lockout
                LockScreen(prefs, "Unlock note", onCancel = { open = null; prefs.lastOpen = null }) { AppLock.unlocked.value += r.id }
            r != null && store.isWeb(r) -> WebScreen(store, r, onClose = { open = null; prefs.lastOpen = null }, onSwitch = { open = it; prefs.lastOpen = it.id })
            r != null -> EditorScreen(store, prefs, r, onClose = { open = null; prefs.lastOpen = null }, onRename = { open = it; prefs.lastOpen = it.id }, onSettings = { settings = true },
                onSwitch = { open = it; prefs.lastOpen = it.id })
            else -> HomeScreen(store, prefs, tick, onOpen = { open = it; prefs.lastOpen = it.id }, onSettings = { settings = true }, onTodo = { todo = true })
        }
    }
}

@Composable fun Ic(res: Int, size: Dp = 22.dp, tint: Color = LocalContentColor.current) =
    Icon(painterResource(res), null, Modifier.size(size), tint = tint)

@Composable
fun AskName(title: String, initial: String, check: (String) -> String?, action: String = "Save", onDone: (String?) -> Unit) {
    var v by remember { mutableStateOf(initial) }
    var err by remember { mutableStateOf<String?>(null) }
    fun ok() { val s = v.trim(); err = if (!validName(s)) "Letters, numbers, spaces and . , ( ) & + - only" else check(s); if (err == null) onDone(s) }
    CompactDialog(title, { onDone(null) }, confirm = { TextButton({ ok() }) { Text(action) } }, dismiss = { TextButton({ onDone(null) }) { Text("Cancel") } }) {
        GlassField(v, { v = it; err = null }, Modifier.fillMaxWidth(), error = err != null, onDone = { ok() }, focus = true)
        Text(err ?: "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(start = 4.dp, top = if (err != null) 4.dp else 0.dp).heightIn(min = 0.dp))
    }
}

@Composable
fun AskPdfPassword(wrong: Boolean, onDone: (String?) -> Unit) {
    var v by remember { mutableStateOf("") }
    CompactDialog("Password-protected PDF", { onDone(null) }, confirm = { TextButton({ onDone(v) }) { Text("Open") } }, dismiss = { TextButton({ onDone(null) }) { Text("Cancel") } }) {
        GlassField(v, { v = it }, Modifier.fillMaxWidth(), error = wrong, placeholder = "Password", onDone = { onDone(v) }, focus = true)
        if (wrong) Text("Wrong password", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(start = 4.dp, top = 4.dp))
    }
}

/** Apple-style alert: [title] says what is about to happen, Cancel first, the chosen action last (solid, never red: the user chose it). */
@Composable
fun Confirm(title: String, action: String, message: String? = null, onDone: (Boolean) -> Unit) = AlertDialog(onDismissRequest = { onDone(false) }, title = { Text(title) },
    text = message?.let { { Text(it) } },
    confirmButton = { TextButton({ onDone(true) }) { Text(action) } }, dismissButton = { TextButton({ onDone(false) }) { Text("Cancel") } })

/** For what cannot be taken back: the answer is a slide, not a tap. */
@Composable
fun ConfirmSlide(title: String, slideLabel: String, message: String? = null, onDone: (Boolean) -> Unit) = AlertDialog(onDismissRequest = { onDone(false) }, title = { Text(title) },
    text = { Column { if (message != null) Text(message); Spacer(Modifier.height(16.dp)); GlassSlideToConfirm(slideLabel, { kotlinx.coroutines.delay(250); onDone(true) }) } },
    confirmButton = {}, dismissButton = { TextButton({ onDone(false) }) { Text("Cancel") } })

/** Deleting a note is undoable: it is hidden at once, an Undo toast stays for six seconds, then the real delete (laptop .trash) runs. */
object PendingDelete {
    val hidden = mutableStateOf(setOf<String>())
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    fun defer(ctx: android.content.Context, store: Store, refs: List<NoteRef>) {
        if (refs.isEmpty()) return
        val ids = refs.map { it.id }.toSet()
        hidden.value = hidden.value + ids
        val commit = Runnable { val live = refs.filter { it.id in hidden.value }; live.forEach { store.delete(it) }; hidden.value = hidden.value - ids; if (live.isNotEmpty()) InkApp.syncSoon(ctx) }
        GlassToasts.show(if (refs.size == 1) "Deleted \"${refs[0].name}\"" else "Deleted ${refs.size} notes", "Undo", { hidden.value = hidden.value - ids; main.removeCallbacks(commit) })
        main.postDelayed(commit, 6300)
    }
}

private fun stamp() = SimpleDateFormat("yyyy-MM-dd HHmm", Locale.US).format(Date())
fun whenText(t: Long): String {
    val cal = Calendar.getInstance(); val today = cal.get(Calendar.DAY_OF_YEAR) + cal.get(Calendar.YEAR) * 400
    cal.timeInMillis = t; val day = cal.get(Calendar.DAY_OF_YEAR) + cal.get(Calendar.YEAR) * 400
    val time = SimpleDateFormat("h:mm a", Locale.US).format(Date(t)).lowercase()
    return when (today - day) {
        0 -> "Today, $time"; 1 -> "Yesterday, $time"
        in 2..6 -> SimpleDateFormat("EEEE", Locale.US).format(Date(t)) + ", $time"
        else -> SimpleDateFormat("d MMM", Locale.US).format(Date(t)) + ", $time"
    }
}
private fun lastFolder(store: Store) = store.liveNotes().maxByOrNull { store.meta(it)?.t ?: 0 }?.folder ?: "Quant"

// ============================================================================ home
/** Home's folder/tab outlive HomeScreen: AnimatedContent disposes it while a note is open, and back must
 *  return to the folder the note was opened from, not to the root. */
object HomeNav { val folder = mutableStateOf<String?>(null); val tab = mutableStateOf("folders") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(store: Store, prefs: Prefs, tick: Int, onOpen: (NoteRef) -> Unit, onSettings: () -> Unit, onTodo: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    var folder by HomeNav.folder
    var tab by HomeNav.tab
    var newSheet by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf<String?>(null) }
    var search by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<NoteRef?>(null) }
    var picked by remember { mutableStateOf(setOf<String>()) }          // multi-select (note ids); empty = off
    var moving by remember { mutableStateOf<List<NoteRef>?>(null) }
    var movingFolder by remember { mutableStateOf<String?>(null) }
    var bulkExporting by remember { mutableStateOf(false) }
    var blankPdfAsk by remember { mutableStateOf(false) }
    remember { if (!prefs.p.getBoolean("gridDefault202", false)) { prefs.listView = false; prefs.p.edit().putBoolean("gridDefault202", true).apply() }; 0 }   // 2.0.2: Grid is the default; a stored List is moved to Grid once
    var listView by remember(AgentControl.uiTick.intValue) { mutableStateOf(prefs.listView) }
    var sort by remember(AgentControl.uiTick.intValue) { mutableStateOf(prefs.sort) }
    var foldersTop by remember(AgentControl.uiTick.intValue) { mutableStateOf(prefs.foldersTop) }
    var tagFilter by remember { mutableStateOf<String?>(null) }           // library:tag — selected chip, across all folders
    var tagging by remember { mutableStateOf<NoteRef?>(null) }            // note whose "Tags…" dialog is open
    var colouringFolder by remember { mutableStateOf<String?>(null) }     // folder whose "Colour…" dialog is open
    var viewMenu by remember { mutableStateOf(false) }
    var tagsPop by remember { mutableStateOf(false) }
    var tileMenu by remember { mutableStateOf<Pair<Offset, @Composable ColumnScope.(() -> Unit) -> Unit>?>(null) }
    var tileMenuOpen by remember { mutableStateOf(false) }
    val showTileMenu: (Offset, @Composable ColumnScope.(() -> Unit) -> Unit) -> Unit = { o, m -> tileMenu = o to m; tileMenuOpen = true }
    var tagManager by remember { mutableStateOf(false) }
    BackHandler(folder != null || picked.isNotEmpty() || tagFilter != null) {
        if (picked.isNotEmpty()) picked = emptySet()
        else if (tagFilter != null) tagFilter = null
        else folder = folder!!.substringBeforeLast('/', "").ifEmpty { null }
    }
    var pwFor by remember { mutableStateOf<Pair<Uri, Boolean>?>(null) }   // encrypted PDF awaiting a password (uri, last one was wrong)
    fun tryImport(uri: Uri, pw: String?) { scope.launch {
        try { withContext(Dispatchers.IO) { importPdf(ctx, store, uri, folder ?: "", pw) }?.let(onOpen) }
        catch (e: PdfPasswordNeeded) { pwFor = uri to e.wrong }
        catch (e: UnsupportedOperationException) { GlassToast.makeText(ctx, e.message, android.widget.Toast.LENGTH_LONG).show() }
    } }
    pwFor?.let { (u, wrong) -> AskPdfPassword(wrong) { pw -> pwFor = null; if (pw != null) tryImport(u, pw) } }
    val pickPdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) tryImport(uri, null)
    }
    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) scope.launch {
            try {
                val f = File(ctx.cacheDir, "images-${System.currentTimeMillis()}.pdf")
                val ok = withContext(Dispatchers.IO) { imagesToPdf(ctx, uris, f) }
                if (ok) withContext(Dispatchers.IO) { importPdf(ctx, store, Uri.fromFile(f), folder ?: "") }?.let(onOpen)
                else GlassToast.makeText(ctx, "Couldn't read those images", android.widget.Toast.LENGTH_LONG).show()
                f.delete()
            } catch (e: Exception) { GlassToast.makeText(ctx, "Images to PDF failed: ${e.message}", android.widget.Toast.LENGTH_LONG).show() }
        }
    }
    val camNote = rememberCameraNote(store, folder ?: "", onOpen)
    val scanDoc = rememberDocScanner { tryImport(it, null) }
    @Suppress("UNUSED_EXPRESSION") tick
    val folders = store.allFolders()
    val byTime = store.liveNotes().filter { it.id !in PendingDelete.hidden.value }.sortedByDescending { store.meta(it)?.t ?: 0 }
    val notes = when (sort) { "name" -> byTime.sortedBy { it.name.lowercase() }; "created" -> byTime.sortedByDescending { store.meta(it)?.created ?: 0 }; else -> byTime }
    val tagRegistry = TagStore.all(ctx)
    val allTags = (tagRegistry.keys + notes.flatMap { store.meta(it)?.tags ?: emptySet() }).toSortedSet()
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    val days = ((GregorianCalendar(2026, 10, 29).timeInMillis - System.currentTimeMillis()) / 86_400_000L) + 1

    val haze = rememberHazeState()   // kept only as the plumbing token glass(...) still accepts; the lg capture is the screen root below
    val dirtyCount = store.dirtyCount()
    val syncLabel = if (Sync.waitingForWifi) "Waiting for Wi-Fi" else if (Sync.online) (if (Sync.progress.value != null) Sync.progress.value!! else if (dirtyCount > 0) "Syncing $dirtyCount" else "Synced to laptop") else if (dirtyCount > 0) "$dirtyCount saved on tablet" else "Offline"
    // drag a note card onto a folder card to move it there (same store.rename path as "Move to…")
    var dragId by remember { mutableStateOf<String?>(null) }
    var dragOff by remember { mutableStateOf(Offset.Zero) }
    var dragOrigin by remember { mutableStateOf(Offset.Zero) }   // pointer position in root coords at drag start
    val folderRects = remember { HashMap<String, Rect>() }       // plain map: written every scroll frame, must not invalidate anything
    val hoverFolder = if (dragId == null) null else folderRects.entries.firstOrNull { (dragOrigin + dragOff) in it.value }?.key
    val subfolders = folders.filter { f -> if (folder == null) '/' !in f else f.substringBeforeLast('/', "") == folder && f != folder }
    val tf = tagFilter
    val shown = when {
        tf != null -> notes.filter { tf in (store.meta(it)?.tags ?: emptySet()) }
        folder != null -> notes.filter { it.folder == folder }; tab == "recent" -> notes.take(30)
        tab == "folders" -> notes.filter { it.folder.isEmpty() }    // notes moved out to the home page itself
        tab == "fav" -> notes.filter { store.meta(it)?.fav == true }; else -> emptyList() }
    var pins by remember { mutableStateOf(FolderPins.all(ctx)) }
    val showFolders = tagFilter == null && (folder != null || tab == "folders" || (foldersTop && (tab == "recent" || tab == "fav")))
    val inBin = folder == null && tab == "bin" && tagFilter == null
    val wideScreen = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 600

    InkGlassScreen(Modifier.fillMaxSize()) { Scaffold(
        containerColor = cs.surface,
        floatingActionButton = {
            QuickCreateFab({ newSheet = true }, listOf(Triple(R.drawable.nw_canvas, "Canvas") { ask = "note" }, Triple(R.drawable.nw_file_format_pdf, "PDF") { pickPdf.launch(arrayOf("application/pdf")) },
                Triple(R.drawable.nw_tool_image, "Camera") { camNote() }, Triple(R.drawable.nw_folder_outline, "Folder") { ask = "folder" }), { Ic(R.drawable.nw_plus) }, { Text("New") },
                Modifier.glass(RoundedCornerShape(28.dp), haze, tint = Color.White, alpha = 0.16f))
        },
    ) { pad ->
        val barTop = pad.calculateTopPadding() + 8.dp
        Box(Modifier.fillMaxSize()) {
            // everything that scrolls is the Haze source; the bar and the FAB blur it. The aurora is static (drawn once, never animated).
            home.sai.ink.lg.LiquidGlassSource(Modifier.fillMaxSize().background(cs.surface)) {
                if (inBin) Box(Modifier.padding(top = barTop + 56.dp + 8.dp, start = 16.dp, end = 16.dp)) { BinList(store, prefs) }
                else LazyVerticalGrid(if (listView) GridCells.Fixed(if (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 900) 3 else if (wideScreen) 2 else 1) else GridCells.Adaptive(168.dp), Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(if (listView) 8.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(if (listView) 4.dp else 12.dp),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = barTop + 56.dp + 8.dp, bottom = pad.calculateBottomPadding() + 110.dp)) {
                    val hasHead = (folder == null && tagFilter == null && picked.isEmpty()) || Updater.available.value != null || (folder == null && tab != "bin" && allTags.isNotEmpty())
                    if (hasHead) item(key = "head", span = { GridItemSpan(maxLineSpan) }, contentType = "head") {
                        Column {
                            Updater.available.value?.let { v ->
                                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp).glass(RoundedCornerShape(GlassStyle.Tile), tint = Color.White, alpha = 0.08f).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("Ink $v is ready on your laptop", modifier = Modifier.weight(1f))
                                    val p = Updater.progress.value
                                    if (p != null) LinearProgressIndicator({ p }, Modifier.width(120.dp))
                                    else GlassActionButton("Update", "Updating…", "Updated", { withContext(Dispatchers.IO) { Updater.install(ctx) } })
                                }
                            }
                            // greeting: one small line instead of the old big title + subtitle
                            if (folder == null && tagFilter == null) Text(
                                (when { hour < 5 -> "Still up"; hour < 12 -> "Good morning"; hour < 17 -> "Good afternoon"; else -> "Good evening" }) + " · " +
                                    (if (days > 0) "$days days to CAT. One page at a time." else "A moment to gather your thoughts."),
                                style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
                            if (folder == null && tab != "bin" && allTags.isNotEmpty()) Row(Modifier.padding(bottom = 2.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(tagFilter == null, { tagFilter = null }, label = { Text("All") })
                                allTags.forEach { t ->
                                    FilterChip(tagFilter == t, { tagFilter = if (tagFilter == t) null else t }, label = { Text(t) },
                                        leadingIcon = { Box(Modifier.size(10.dp).clip(CircleShape).background(Color(parseColour(TagStore.colourOf(tagRegistry, t))))) })
                                }
                            }
                        }
                    }
                    if (showFolders) items(subfolders, key = { "f:$it" }, contentType = { "folder" }) { f ->
                        val newest3 = notes.filter { it.folder == f || it.folder.startsWith("$f/") }.take(10)
                        val count = folders.count { it.substringBeforeLast('/', "") == f && it != f } + notes.count { it.folder == f }
                        GridCard(compact = listView, thumb = { FolderThumb(store, newest3, listView, FolderColours.get(ctx, f)) }, top = "$count item${if (count == 1) "" else "s"}", name = f.substringAfterLast('/'), dirty = false, onOpen = { folder = f }, badge = if (f in pins) "Pinned" else null, onMenu = showTileMenu,
                            modifier = Modifier.animateItem().onGloballyPositioned { folderRects[f] = it.boundsInRoot() }.then(if (hoverFolder == f) Modifier.border(2.dp, Color.White.copy(alpha = 0.8f), RoundedCornerShape(GlassStyle.Tile)) else Modifier)) { close ->
                            DropdownMenuItem({ Text("New note here") }, { close(); folder = f; ask = "note" }, leadingIcon = { Ic(R.drawable.nw_plus) })
                            DropdownMenuItem({ Text(if (f in pins) "Unpin" else "Pin") }, { close(); pins = FolderPins.toggle(ctx, f) }, leadingIcon = { Ic(R.drawable.nw_star_outline) })
                            DropdownMenuItem({ Text("Colour…") }, { close(); colouringFolder = f }, leadingIcon = { Ic(R.drawable.nw_color_palette) })
                            DropdownMenuItem({ Text("Move to…") }, { close(); movingFolder = f }, leadingIcon = { Ic(R.drawable.nw_folder_outline) })
                            if (count == 0) DropdownMenuItem({ Text("Delete empty folder") }, { close(); store.removeFolder(f); InkApp.syncSoon(ctx) }, leadingIcon = { Ic(R.drawable.nw_trash) })
                        }
                    }
                    dateItems(shown, store, sort) { r ->
                        val rTags = store.meta(r)?.tags ?: emptySet()
                        val cardPos = remember { FloatArray(2) }   // plain array: written every scroll frame, must not invalidate the tile
                        val carried = dragId == r.id
                        val dragMod = Modifier.animateItem().zIndex(if (carried) 1f else 0f).onGloballyPositioned { val p = it.positionInRoot(); cardPos[0] = p.x; cardPos[1] = p.y }
                            .pointerInput(r.id) {   // before graphicsLayer, so the deltas aren't measured inside the moving layer
                                detectDragGesturesAfterLongPress(
                                    onDragStart = { o -> dragId = r.id; dragOff = Offset.Zero; dragOrigin = Offset(cardPos[0], cardPos[1]) + o },
                                    onDrag = { c, d -> c.consume(); dragOff += d },
                                    onDragCancel = { dragId = null; dragOff = Offset.Zero },
                                    onDragEnd = {
                                        val dest = folderRects.entries.firstOrNull { (dragOrigin + dragOff) in it.value }?.key   // read now: this lambda outlives recompositions
                                        dragId = null; dragOff = Offset.Zero
                                        if (dest != null) {
                                            val rs = if (r.id in picked) picked.map { store.ref(it) } else listOf(r)
                                            val clash = rs.filter { store.meta(NoteRef(dest, it.name))?.deleted == false && it.folder != dest }
                                            rs.filter { it !in clash && it.folder != dest }.forEach { store.rename(it, it.name, dest) }
                                            if (clash.isNotEmpty()) GlassToast.makeText(ctx, "${clash.size} not moved — same name already in ${dest.substringAfterLast('/')}", android.widget.Toast.LENGTH_LONG).show()
                                            picked = emptySet(); InkApp.syncSoon(ctx)
                                        }
                                    })
                            }
                            .graphicsLayer { if (carried) { translationX = dragOff.x; translationY = dragOff.y; scaleX = 1.05f; scaleY = 1.05f; alpha = 0.85f } }
                        GridCard(compact = listView, thumb = { if (store.meta(r)?.locked == true) Box(Modifier.fillMaxSize().background(cs.surfaceContainerHighest), Alignment.Center) { Ic(R.drawable.nw_lock_closed, 24.dp) } else NoteThumb(store, r) }, top = whenText(store.meta(r)?.t ?: 0), name = r.name + if (store.meta(r)?.locked == true) " \uD83D\uDD12" else "", dirty = store.meta(r)?.dirty == true,
                            selected = if (picked.isEmpty()) null else r.id in picked,
                            onOpen = { if (picked.isNotEmpty()) picked = if (r.id in picked) picked - r.id else picked + r.id else onOpen(r) },
                            badge = if (store.meta(r)?.fav == true) "Fav" else if (System.currentTimeMillis() - (store.meta(r)?.created ?: 0L) < 3_600_000L) "New" else null, onMenu = showTileMenu,
                            modifier = dragMod,   // long-press now drags; multi-select is the menu's "Select"
                            extra = if (rTags.isEmpty()) null else ({
                                Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    rTags.sorted().forEach { t -> Box(Modifier.size(8.dp).clip(CircleShape).background(Color(parseColour(TagStore.colourOf(tagRegistry, t))))) }
                                }
                            })) { close ->
                            DropdownMenuItem({ Text("Rename") }, { close(); renaming = r }, leadingIcon = { Ic(R.drawable.nw_edit) })
                            DropdownMenuItem({ Text("Duplicate") }, { close(); Wave27.duplicate(ctx, store, r) }, leadingIcon = { Ic(R.drawable.nw_duplicate) })
                            DropdownMenuItem({ Text("Tags…") }, { close(); tagging = r }, leadingIcon = { Ic(R.drawable.nw_color_palette) })
                            DropdownMenuItem({ Text("Move to…") }, { close(); moving = listOf(r) }, leadingIcon = { Ic(R.drawable.nw_folder_outline) })
                            DropdownMenuItem({ Text("Select") }, { close(); picked = picked + r.id }, leadingIcon = { Ic(R.drawable.nw_check) })
                            DropdownMenuItem({ Text("Delete") }, { close(); PendingDelete.defer(ctx, store, listOf(r)) }, leadingIcon = { Ic(R.drawable.nw_trash) })
                        }
                    }
                    if (shown.isEmpty() && (folder != null || tab == "recent" || tab == "fav") && (subfolders.isEmpty() || !showFolders)) item(key = "empty", span = { GridItemSpan(maxLineSpan) }, contentType = "empty") {
                        GlassCard(Modifier.fillMaxWidth().padding(vertical = 24.dp)) {
                            Text(if (tab == "fav" && folder == null) "No favourites yet — star a note from its ⋯ menu." else "No notes yet — tap New to start one.", color = cs.onSurfaceVariant, modifier = Modifier.padding(24.dp))
                        }
                    }
                }
            }
            HomeBar(haze, Modifier.padding(top = barTop, start = 16.dp, end = 16.dp),
                picked = picked.size, folder = folder, tab = tab, tagFilter = tagFilter, syncLabel = syncLabel, syncOk = Sync.online,
                onTab = { tab = it }, onFolder = { folder = it }, onClearTag = { tagFilter = null }, onSync = { InkApp.syncSoon(ctx) }, onSearch = { search = true },
                onMind = { val f = "Personal/Mind"; if (store.folders[f]?.deleted != false) store.addFolder(f)
                    val r = NoteRef(f, Wave27.unique(store, f, W37.noteName(ctx))); store.write(r, Doc(tpl = prefs.tpl)); store.changed(); InkApp.syncSoon(ctx); onOpen(r) },
                onTags = { tagsPop = true }, onView = { viewMenu = true },
                onSettings = onSettings, onTodo = onTodo, onClearPick = { picked = emptySet() }, onMove = { moving = picked.map { store.ref(it) } }, onExport = { bulkExporting = true },
                onDelete = { PendingDelete.defer(ctx, store, picked.map { store.ref(it) }); picked = emptySet() })
            GlassPopupOverlay(newSheet, { newSheet = false }, haze, Alignment.BottomEnd, PaddingValues(end = 16.dp, bottom = pad.calculateBottomPadding() + 16.dp + 56.dp + 10.dp), androidx.compose.ui.graphics.TransformOrigin(1f, 1f), 280.dp) {
                GlassMenuRow(R.drawable.nw_canvas, "Canvas", "A blank notebook page") { newSheet = false; ask = "note" }
                GlassMenuRow(R.drawable.nw_file_format_pdf, "PDF", "Write on a PDF") { newSheet = false; pickPdf.launch(arrayOf("application/pdf")) }
                GlassMenuRow(R.drawable.nw_tool_image, "Images to PDF", "One page per photo") { newSheet = false; pickImages.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                GlassMenuRow(R.drawable.nw_tool_image, "Camera", "Photograph a page") { newSheet = false; camNote() }
                GlassMenuRow(R.drawable.nw_file_format_pdf, "Scan document", "Saved as a PDF note") { newSheet = false; scanDoc() }
                GlassMenuRow(R.drawable.nw_file_format_pdf, "Blank PDF", "A4 or Letter pages") { newSheet = false; blankPdfAsk = true }
                GlassMenuRow(R.drawable.nw_folder_outline, "Folder", if (folder != null) "Inside ${folder!!.substringAfterLast('/')}" else "At the top level") { newSheet = false; ask = "folder" }
            }
            val popTop = barTop + 56.dp + 8.dp
            GlassPopupOverlay(viewMenu, { viewMenu = false }, haze, Alignment.TopEnd, PaddingValues(top = popTop, end = 16.dp), androidx.compose.ui.graphics.TransformOrigin(1f, 0f), 260.dp) {
                GlassMenuLabel("View")
                GlassMenuRow(R.drawable.nw_grid_view, "Grid", checked = !listView) { listView = false; prefs.listView = false; viewMenu = false }
                GlassMenuRow(R.drawable.nw_single_page, "List", checked = listView) { listView = true; prefs.listView = true; viewMenu = false }
                GlassMenuRow(R.drawable.nw_folder_outline, "Folders on top", checked = foldersTop) { foldersTop = !foldersTop; prefs.foldersTop = foldersTop; viewMenu = false }
                GlassMenuLabel("Sort by")
                listOf("modified" to "Last modified", "name" to "Name", "created" to "Date created").forEach { (k, l) ->
                    GlassMenuRow(0, l, checked = sort == k) { sort = k; prefs.sort = k; viewMenu = false }
                }
            }
            GlassPopupOverlay(tagsPop, { tagsPop = false }, haze, Alignment.TopEnd, PaddingValues(top = popTop, end = 16.dp), androidx.compose.ui.graphics.TransformOrigin(1f, 0f), 280.dp) {
                GlassMenuLabel("Tags")
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    GlassMenuRow(R.drawable.nw_home, "All notes", checked = tagFilter == null) { tagFilter = null; tagsPop = false }
                    if (allTags.isEmpty()) Text("No tags yet", Modifier.padding(12.dp), color = cs.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    allTags.forEach { t ->
                        val n = notes.count { t in (store.meta(it)?.tags ?: emptySet()) }
                        GlassMenuRow(R.drawable.nw_tag_outline, t, "$n note${if (n == 1) "" else "s"}", checked = tagFilter == t) { tagFilter = t; folder = null; tagsPop = false }
                    }
                }
                GlassMenuRow(R.drawable.nw_plus, "Manage tags…") { tagsPop = false; tagManager = true }
            }
            if (search) SearchOverlay(store, prefs, haze, barTop, { search = false }) { search = false; onOpen(it) }
            tileMenu?.let { (o, m) -> GlassAnchoredMenu(tileMenuOpen, o, haze, { tileMenuOpen = false }) { m { tileMenuOpen = false } } }
        }
    } }
    when (ask) {
        "note" -> { val f = folder ?: ""   // on Home = a Home note, not the last-used folder
            AskName("New note in ${f.substringAfterLast('/').ifEmpty { "Home" }}", W37.noteName(ctx), { null }, "Create") { n ->
                ask = null; if (n != null) { val r = NoteRef(f, Wave27.unique(store, f, n)); store.write(r, Doc(tpl = prefs.tpl)); store.changed(); InkApp.syncSoon(ctx); onOpen(r) } } }
        "folder" -> { val base = folder?.let { "$it/" } ?: ""
            AskName(if (folder != null) "New folder in ${folder!!.substringAfterLast('/')}" else "New folder", "", { n -> if ((base + n) in folders) "That folder exists" else null }, "Create") { n ->
                ask = null; if (n != null) { store.addFolder(base + n); InkApp.syncSoon(ctx) } } }
    }
    renaming?.let { r -> AskName("Rename", r.name, { null }, "Rename") { n ->
        renaming = null; if (n != null && n != r.name) { store.rename(r, Wave27.unique(store, r.folder, n)); InkApp.syncSoon(ctx) } } }
    moving?.let { rs -> FolderPicker(store, "Move ${if (rs.size == 1) "\"${rs[0].name}\"" else "${rs.size} notes"} to", allowTop = true) { dest ->
        moving = null
        if (dest != null) {
            val clash = rs.filter { store.meta(NoteRef(dest, it.name))?.deleted == false && it.folder != dest }
            rs.filter { it !in clash && it.folder != dest }.forEach { store.rename(it, it.name, dest) }
            if (clash.isNotEmpty()) GlassToast.makeText(ctx, "${clash.size} not moved — same name already in ${dest.ifEmpty { "Home" }}", android.widget.Toast.LENGTH_LONG).show()
            picked = emptySet(); InkApp.syncSoon(ctx)
        }
    } }
    movingFolder?.let { f -> FolderPicker(store, "Move folder \"${f.substringAfterLast('/')}\" to", allowTop = true, exclude = f) { dest ->
        movingFolder = null
        if (dest != null) {
            val to = store.moveFolder(f, dest)
            if (to == null) GlassToast.makeText(ctx, "A folder with that name is already there", android.widget.Toast.LENGTH_LONG).show()
            else { if (folder == f || folder?.startsWith("$f/") == true) folder = to; InkApp.syncSoon(ctx) }
        }
    } }
    if (bulkExporting) BulkExportDialog(store, prefs, picked.map { store.ref(it) }) { bulkExporting = false; picked = emptySet() }
    if (blankPdfAsk) BlankPdfDialog({ blankPdfAsk = false }) { letter, n -> blankPdfAsk = false; scope.launch {
        try {
            val f = File(ctx.cacheDir, "blank-${System.currentTimeMillis()}.pdf")
            withContext(Dispatchers.IO) { blankPdf(f, letter, n); importPdf(ctx, store, Uri.fromFile(f), folder ?: "") }?.let(onOpen)
            f.delete()
        } catch (e: Exception) { GlassToast.makeText(ctx, "Blank PDF failed: ${e.message}", android.widget.Toast.LENGTH_LONG).show() }
    } }
    tagging?.let { r -> TagsDialog(ctx, store.meta(r)?.tags ?: emptySet()) { picked2 ->
        tagging = null
        if (picked2 != null) { val d = store.load(r); d.tags = picked2.sorted().toMutableList(); store.write(r, d); store.changed(); InkApp.syncSoon(ctx) }
    } }
    colouringFolder?.let { f -> FolderColourDialog(ctx, f) { colouringFolder = null } }
    if (tagManager) TagManagerDialog(store, { tagFilter = it; folder = null }) { tagManager = false }
}

/** Note ⋯ menu "Tags…": tick existing tags (from the device-local registry) or add a new one with a colour.
 *  Only the names end up on the note's Doc.tags — the colour never leaves this dialog's registry writes. */
@Composable
fun TagsDialog(ctx: android.content.Context, current: Set<String>, onDone: (Set<String>?) -> Unit) {
    var registry by remember { mutableStateOf(TagStore.all(ctx)) }
    var picked by remember { mutableStateOf(current) }
    var newName by remember { mutableStateOf("") }
    var newColour by remember { mutableStateOf(TAG_PALETTE[0]) }
    AlertDialog(onDismissRequest = { onDone(null) }, title = { Text("Tags") }, text = {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            registry.keys.sorted().forEach { name ->
                Row(Modifier.fillMaxWidth().clickable { picked = if (name in picked) picked - name else picked + name }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(name in picked, null)
                    Box(Modifier.size(14.dp).clip(CircleShape).background(Color(parseColour(registry[name]!!))))
                    Spacer(Modifier.width(10.dp)); Text(name)
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text("New tag", style = MaterialTheme.typography.labelLarge)
            OutlinedTextField(newName, { newName = it.filter { c -> c.isLetterOrDigit() || c == ' ' }.take(100) }, singleLine = true,
                placeholder = { Text("Name") }, modifier = Modifier.padding(top = 6.dp))
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TAG_PALETTE.forEach { hex ->
                    Box(Modifier.size(26.dp).clip(CircleShape).background(Color(parseColour(hex)))
                        .border(if (hex == newColour) 2.dp else 0.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                        .clickable { newColour = hex })
                }
            }
            TextButton({
                val n = newName.trim()
                if (TAG_NAME_RE.matches(n)) { TagStore.setColour(ctx, n, newColour); registry = TagStore.all(ctx); picked = picked + n; newName = "" }
            }, enabled = TAG_NAME_RE.matches(newName.trim())) { Text("Add") }
        }
    }, confirmButton = { TextButton({ onDone(picked) }) { Text("Done") } }, dismissButton = { TextButton({ onDone(null) }) { Text("Cancel") } })
}

/** Folder ⋯ menu "Colour…": same six-swatch palette as tags (Notewise uses one picker for both). */
@Composable
fun FolderColourDialog(ctx: android.content.Context, folder: String, onDone: () -> Unit) {
    var picked by remember { mutableStateOf(FolderColours.get(ctx, folder)) }
    val cs = MaterialTheme.colorScheme
    AlertDialog(onDismissRequest = onDone, title = { Text("Folder colour") }, text = {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(28.dp).clip(CircleShape).background(cs.surfaceVariant).border(if (picked == null) 2.dp else 0.dp, cs.onSurface, CircleShape)
                .clickable { picked = null }, contentAlignment = Alignment.Center) { Ic(R.drawable.nw_cross_small, 14.dp, cs.onSurfaceVariant) }
            TAG_PALETTE.forEach { hex ->
                Box(Modifier.size(28.dp).clip(CircleShape).background(Color(parseColour(hex)))
                    .border(if (hex == picked) 2.dp else 0.dp, cs.onSurface, CircleShape).clickable { picked = hex })
            }
        }
    }, confirmButton = { TextButton({ FolderColours.set(ctx, folder, picked); onDone() }) { Text("Done") } }, dismissButton = { TextButton(onDone) { Text("Cancel") } })
}

/** First contact with the laptop: it shows a 6-digit code on its own screen + Telegram; typing it here earns a key. */
@Composable
fun PairDialog(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Your notes stay on this tablet; syncing waits until the laptop knows this device.") }
    var sent by remember { mutableStateOf(false) }
    val api = remember { Api(Prefs(ctx).server) }
    AlertDialog(onDismissRequest = onDone, title = { Text("Pair with your laptop") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(status, style = MaterialTheme.typography.bodyMedium)
            if (sent) OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, label = { Text("6-digit code") }, singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword))
        }
    }, confirmButton = {
        if (!sent) TextButton({ scope.launch {
            val ok = withContext(Dispatchers.IO) { try { api.json("POST", "api/pair/start", org.json.JSONObject().put("device", Build.MANUFACTURER + " " + Build.MODEL)); true } catch (_: Exception) { false } }
            if (ok) { sent = true; status = "Code sent — it's on the laptop screen and in Telegram." } else status = "Laptop unreachable. Try again when it's on."
        } }) { Text("Send code") }
        else TextButton({ scope.launch {
            val key = withContext(Dispatchers.IO) { try { org.json.JSONObject(api.json("POST", "api/pair/finish", org.json.JSONObject().put("code", code))).optString("key") } catch (e: Exception) { status = if (e is Api.HttpError) e.message!!.substringAfter("\"error\": \"").substringBefore("\"") else "Laptop unreachable."; "" } }
            if (key.isNotEmpty()) { Prefs(ctx).deviceKey = key; Auth.key = key; InkApp.syncSoon(ctx); onDone() }
        } }, enabled = code.length == 6) { Text("Pair") }
    }, dismissButton = { TextButton(onDone) { Text("Later") } })
}

/** The selection's angle (Notewise's "0°" chip); tap to type an exact one. */
@Composable
fun AngleChip(deg: Float, onClick: () -> Unit) {
    AssistChip(onClick, label = { Text("${Math.round(deg)}°") }, leadingIcon = { Ic(R.drawable.nw_rotate_right, 16.dp) }, modifier = Modifier.padding(horizontal = 4.dp))
}

@Composable
fun FormulaDialog(current: String, onDone: () -> Unit, onOk: (String) -> Unit) {
    var v by remember { mutableStateOf(current) }
    AlertDialog(onDismissRequest = onDone, title = { Text("Formula (LaTeX)") }, text = {
        OutlinedTextField(v, { v = it }, placeholder = { Text("\\frac{a}{b} + \\sqrt{x}") }, minLines = 2, maxLines = 5)
    }, confirmButton = { TextButton({ onOk(v.trim()) }, enabled = v.isNotBlank()) { Text("Insert") } }, dismissButton = { TextButton(onDone) { Text("Cancel") } })
}

/** Asks the laptop to typeset `tex` (POST /api/latex) and saves the PNG as a note asset. Null if unreachable or rejected. */
fun renderFormula(store: Store, r: NoteRef, prefs: Prefs, dark: Boolean, tex: String): Element? = try {
    val png = Api(prefs.server).call("POST", "api/latex", JSONObject().put("tex", tex).put("dark", dark).toString().toByteArray(), timeout = 15000)
    val bmp = android.graphics.BitmapFactory.decodeByteArray(png, 0, png.size)
    val id = "fx" + java.lang.Long.toString(System.currentTimeMillis(), 36)
    File(store.assets(r).apply { mkdirs() }, "$id.png").writeBytes(png)
    store.meta(r)?.let { it.assetsDirty = true }; store.save()
    val w = (bmp.width / 300f * 20f * 2.2f).coerceIn(60f, 900f)   // 300 dpi render -> page units, roughly text-sized
    Element(id = id, type = "image", x = 0f, y = 0f, w = w, h = w * bmp.height / bmp.width, file = "$id.png", tex = tex)
} catch (e: Exception) { null }

@Composable
fun AngleDialog(current: Float, onDone: (Float?) -> Unit) {
    var v by remember { mutableStateOf(Math.round(current).toString()) }
    val n = v.trim().toFloatOrNull()
    AlertDialog(onDismissRequest = { onDone(null) }, title = { Text("Rotate to") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(v, { v = it.filter { c -> c.isDigit() || c == '-' || c == '.' }.take(7) }, singleLine = true, suffix = { Text("°") },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf(0, 45, 90, -45, 180).forEach { a -> SuggestionChip({ v = a.toString() }, label = { Text("$a°") }) } }
        }
    }, confirmButton = { TextButton({ onDone(n) }, enabled = n != null) { Text("Rotate") } }, dismissButton = { TextButton({ onDone(null) }) { Text("Cancel") } })
}

/** A setting with a few named options, shown as a dropdown. */
@Composable
fun ChoiceRow(title: String, options: List<Pair<String, String>>, value: String, onPick: (String) -> Unit) {
    var v by remember { mutableStateOf(value) }
    // label on the leading edge, the GlassSelect (48 dp) on the trailing one
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).padding(end = 12.dp), style = MaterialTheme.typography.bodyLarge)
        GlassSelect(options, v, { v = it; onPick(it) }, Modifier.width(210.dp), label = null)
    }
}

/** Pick a destination folder. "" = top level (folders only). Null = cancelled. */
@Composable
fun FolderPicker(store: Store, title: String, allowTop: Boolean, exclude: String? = null, onDone: (String?) -> Unit) {
    val all = remember { store.allFolders().filter { exclude == null || (it != exclude && !it.startsWith("$exclude/")) } }
    AlertDialog(onDismissRequest = { onDone(null) }, title = { Text(title) }, text = {
        LazyColumn(Modifier.heightIn(max = 420.dp)) {
            if (allowTop) item { ListItem({ Text("Home") }, leadingContent = { Ic(R.drawable.nw_home) }, modifier = Modifier.clickable { onDone("") }) }
            items(all) { f ->
                ListItem({ Text(f.substringAfterLast('/')) }, supportingContent = if ('/' in f) ({ Text(f.substringBeforeLast('/')) }) else null,
                    leadingContent = { Ic(R.drawable.nw_folder_outline) }, modifier = Modifier.padding(start = (12 * f.count { it == '/' }).dp).clickable { onDone(f) })
            }
        }
    }, confirmButton = {}, dismissButton = { TextButton({ onDone(null) }) { Text("Cancel") } })
}

/** Home tile = a GlassCard: thumbnail inset in the card, name + meta inside it, a one-word GlassBadge, ⋯ menu (in-window glass menu when [onMenu] is given, else a popup). */
@Composable
fun GridCard(compact: Boolean = false, thumb: @Composable () -> Unit, top: String, name: String, dirty: Boolean, onOpen: () -> Unit,
             selected: Boolean? = null, onLongPress: (() -> Unit)? = null, modifier: Modifier = Modifier, accent: Boolean = false, extra: (@Composable () -> Unit)? = null,
             badge: String? = null, onMenu: ((Offset, @Composable ColumnScope.(() -> Unit) -> Unit) -> Unit)? = null,
             menu: @Composable ColumnScope.(close: () -> Unit) -> Unit) {
    val cs = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    val btn = remember { FloatArray(2) }   // plain array: written while scrolling, must not invalidate the tile
    val thumbShape = RoundedCornerShape(12.dp)
    val menuBtn: @Composable (Modifier, Int) -> Unit = { m, sz ->
        Box(m.size(sz.dp).onGloballyPositioned { val p = it.positionInRoot(); btn[0] = p.x; btn[1] = p.y + it.size.height }) {
            Box(Modifier.fillMaxSize().clip(CircleShape).background(Color.Black.copy(alpha = 0.50f)).glassRim(CircleShape).semantics { contentDescription = "More" }
                .clickable { if (onMenu != null) onMenu(Offset(btn[0], btn[1] + 4f), menu) else open = true }, contentAlignment = Alignment.Center) { Ic(R.drawable.nw_three_dot_more, 18.dp, Color.White) }
            if (onMenu == null) DropdownMenu(open, { open = false }) { menu { open = false } }
        }
    }
    GlassCard(modifier, onClick = onOpen, onLongClick = onLongPress, selected = selected == true) {
        if (!compact) {
            Box(Modifier.padding(8.dp).fillMaxWidth().aspectRatio(0.75f).clip(thumbShape).glassRim(thumbShape)) {
                thumb()
                if (badge != null) GlassBadge(badge, Modifier.align(Alignment.TopStart).padding(6.dp))
                if (selected != null) Checkbox(selected, { onOpen() }, Modifier.align(Alignment.TopEnd))
                else menuBtn(Modifier.align(Alignment.TopEnd).padding(4.dp), 32)
            }
            Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) {
                Text(name + if (dirty) " \u2022" else "", style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(top, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                extra?.invoke()
            }
        } else Row(Modifier.padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(72.dp).clip(thumbShape).glassRim(thumbShape)) { thumb() }
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(top, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant.copy(alpha = 0.7f), maxLines = 1)
                Text(name + if (dirty) " \u2022" else "", style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                if (badge != null) GlassBadge(badge, Modifier.padding(top = 4.dp))
                extra?.invoke()
            }
            if (selected != null) Checkbox(selected, { onOpen() })
            else menuBtn(Modifier, 40)
        }
    }
}

@Composable
fun NoteThumb(store: Store, r: NoteRef) {
    val bmp = rememberThumb(store, r)
    val a by androidx.compose.animation.core.animateFloatAsState(if (bmp != null) 1f else 0f, Motion.std(), label = "thumb")
    Box(Modifier.fillMaxSize().loadingPulse(bmp == null).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        bmp?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, alignment = Alignment.Center, modifier = Modifier.fillMaxSize().graphicsLayer { alpha = a }) }
    }
}

/** Notewise HomeFolderThumbnailView: up to 3 of the folder's latest notes as offset stacked cards,
 *  newest on top; the current folder icon badge stays as a fallback when the folder is empty. */
@Composable
fun FolderThumb(store: Store, latest: List<NoteRef>, compact: Boolean = false, colour: String? = null) {
    val cs = MaterialTheme.colorScheme
    // newest children first; skip blank/unrendered thumbnails so a white tile never fronts a folder
    val usable = latest.map { rememberThumb(store, it) }.filter { it != null && !isBlankThumb(it) }.map { it!! }
    val frontBmp = usable.firstOrNull()
    val step = if (compact) 4.dp else 7.dp
    val corner = if (compact) 8.dp else 12.dp
    // folder colour tints the icon/badge only, never the thumbnail photos underneath
    val tint = colour?.let { Color(parseColour(it) or (0xff shl 24)) }
    val badgeFg = colour?.let { if (luminance(parseColour(it)) < 0.6f) Color.White else Color.Black } ?: cs.onPrimaryContainer
    Box(Modifier.fillMaxSize().background(cs.surfaceContainerHighest)) {
        if (frontBmp == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Ic(R.drawable.nw_folder_outline, 26.dp, tint ?: cs.onSurfaceVariant) }
        else {
            // draw farthest-back card first so later (nearer) cards land on top; the front card is the real newest thumbnail
            val backs = usable.drop(1).take(2).reversed()
            backs.forEachIndexed { i, bmp ->
                val depth = backs.size - i
                Box(Modifier.fillMaxSize(0.88f).offset(x = step * depth, y = -step * depth).align(Alignment.BottomStart).clip(RoundedCornerShape(corner)).background(cs.surfaceContainerHigh)) {
                    bmp.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, alignment = Alignment.Center, modifier = Modifier.fillMaxSize()) }
                }
            }
            Box(Modifier.fillMaxSize(0.88f).align(Alignment.BottomStart).clip(RoundedCornerShape(corner)).background(cs.surfaceContainerHigh)) {
                Image(frontBmp.asImageBitmap(), null, contentScale = ContentScale.Crop, alignment = Alignment.Center, modifier = Modifier.fillMaxSize())
            }
        }
        if (frontBmp != null) Box(Modifier.align(Alignment.BottomStart).padding(6.dp).size(24.dp).clip(RoundedCornerShape(8.dp)).background(tint ?: cs.primaryContainer), contentAlignment = Alignment.Center) {
            Ic(R.drawable.nw_folder_outline, 14.dp, badgeFg)
        }
    }
}

/** True when a sampled grid of pixels is (near) one colour: an empty note or a failed render. */
fun isBlankThumb(b: Bitmap): Boolean {
    val ref = b.getPixel(0, 0); var diff = 0
    for (i in 0 until 24) for (j in 0 until 24) {
        val p = b.getPixel(i * (b.width - 1) / 23, j * (b.height - 1) / 23)
        if (kotlin.math.abs((p shr 16 and 255) - (ref shr 16 and 255)) + kotlin.math.abs((p shr 8 and 255) - (ref shr 8 and 255)) + kotlin.math.abs((p and 255) - (ref and 255)) > 40) diff++
    }
    return diff < 4
}

@Composable
fun rememberThumb(store: Store, r: NoteRef): Bitmap? {
    val t = store.meta(r)?.t
    val key = "${r.id}@$t"
    var bmp by remember(key) { mutableStateOf(ThumbCache.get(key)) }   // a tile scrolled back into view paints at once, no decode
    LaunchedEffect(key) {
        if (bmp != null) return@LaunchedEffect
        bmp = withContext(Dispatchers.IO) { ThumbCache.gate.withPermit { ThumbCache.get(key) ?: thumbnail(store, r)?.also { ThumbCache.put(key, it) } } }
    }
    return bmp
}

/** Size-bounded LRU of tile-sized thumbnails (the files are already ~320 px wide: tile size, never full-res). Generation is limited to 2 at once. */
object ThumbCache {
    private val lru = object : android.util.LruCache<String, Bitmap>(32 * 1024 * 1024) { override fun sizeOf(k: String, v: Bitmap) = v.byteCount }
    val gate = kotlinx.coroutines.sync.Semaphore(2)
    fun get(k: String): Bitmap? = lru.get(k)
    fun put(k: String, b: Bitmap) { lru.put(k, b) }
}

fun thumbnail(store: Store, r: NoteRef): Bitmap? {
    val f = store.thumbFile(r)
    if (f.exists() && f.lastModified() >= maxOf(store.meta(r)?.t ?: 0, 1796575226138L)) // 1796575226138: drop cached thumbs older than the 3:4 portrait tiles (v2 glass home; before that 1792910290248 dropped pre-1.9.36 blank PDF title slides)
        return android.graphics.BitmapFactory.decodeFile(f.path)
    val d = try { store.load(r) } catch (_: Exception) { return null }
    Wave22.coverThumb(store, r, d)?.let { cb -> f.outputStream().use { cb.compress(Bitmap.CompressFormat.JPEG, 80, it) }; return cb }
    val w = 320; val h = 427; val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(bmp)   // 3:4 portrait tile
    d.web?.let { web ->
        c.drawColor(0xFF1B1F24.toInt())
        File(store.assets(r), web.optString("thumb")).takeIf { web.has("thumb") && it.exists() }?.let { tf ->
            android.graphics.BitmapFactory.decodeFile(tf.path)?.let { tb -> c.drawBitmap(tb, null, android.graphics.RectF(0f, 0f, w.toFloat(), w.toFloat() * tb.height / tb.width), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)) }
        }
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        return bmp
    }
    c.drawColor(parseColour(d.tpl.bg) or (0xff shl 24))
    if (d.pdfPage(0) >= 0 && store.pdfFile(r).exists()) try {
        // slide decks often open on a blank title slide: use the first of the first 6 pages that has content
        openPdfRenderer(store.pdfFile(r)).use { pr ->
            val n = minOf(pr.pageCount, d.pdfPage(0) + 6)
            var done = false
            for (pi in d.pdfPage(0) until n) if (!done) pr.openPage(pi).use { pg ->
                val pb = Bitmap.createBitmap(w, (w.toFloat() * pg.height / pg.width).toInt(), Bitmap.Config.ARGB_8888); pb.eraseColor(android.graphics.Color.WHITE)
                pg.render(pb, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                if (pi == d.pdfPage(0) || !isBlankThumb(pb)) { c.drawColor(parseColour(d.tpl.bg) or (0xff shl 24)); c.drawBitmap(pb, 0f, 0f, android.graphics.Paint().apply { if (d.tpl.dark || d.invMedia) colorFilter = INVERT }) }
                if (!isBlankThumb(pb)) done = true
            } }
    } catch (_: Exception) {}
    val m = android.graphics.Matrix().apply { postScale(w / PAGE_W, w / PAGE_W) }
    val renderer = androidx.ink.rendering.android.canvas.CanvasStrokeRenderer.create()
    c.save(); c.concat(m)
    val first = d.strokes.filter { it.pts.isNotEmpty() && it.pts[0][1] < PAGE_W * h / w }
    c.saveLayerAlpha(null, HL_ALPHA); first.filter { it.t == "hl" }.forEach { renderer.draw(c, toInkStroke(it), m) }; c.restore()
    first.filter { it.t != "hl" }.forEach { renderer.draw(c, toInkStroke(adaptedStroke(it, d.tpl.dark)), m) }
    c.restore()
    f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 75, it) }
    return bmp
}

/** Thrown by importPdf when the PDF needs a password (none given, or wrong). */
class PdfPasswordNeeded(val wrong: Boolean) : Exception()
/** Password sidecar next to an imported PDF, so later opens/thumbnails can decrypt it. */
fun pdfPwFile(f: File) = File(f.path + ".pw")
/** Opens a PdfRenderer; uses the sidecar password (or [pw]) on API 35+. Throws SecurityException if the PDF is encrypted and unusable. */
fun openPdfRenderer(f: File, pw: String? = null, onFd: (android.os.ParcelFileDescriptor) -> Unit = {}): android.graphics.pdf.PdfRenderer {
    val fd = android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
    try {
        onFd(fd)
        val p = pw ?: pdfPwFile(f).takeIf { it.exists() }?.readText()
        return if (android.os.Build.VERSION.SDK_INT >= 35 && p != null)
            android.graphics.pdf.PdfRenderer(fd, android.graphics.pdf.LoadParams.Builder().setPassword(p).build())
        else android.graphics.pdf.PdfRenderer(fd)
    } catch (e: Throwable) { fd.close(); throw e }
}

fun importPdf(ctx: android.content.Context, store: Store, uri: Uri, folder: String, password: String? = null): NoteRef? {
    var name = ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
        val i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME); if (c.moveToFirst() && i >= 0) c.getString(i) else null
    }?.removeSuffix(".pdf")?.replace(Regex("[^\\w .,()&+-]"), " ")?.trim()?.take(70)?.ifEmpty { null } ?: "PDF ${stamp()}"
    if (!validName(name)) name = "PDF ${stamp()}"
    var r = NoteRef(folder, name); var k = 2
    while (store.meta(r)?.deleted == false) r = NoteRef(folder, "$name ($k)").also { k++ }
    store.pdfFile(r).parentFile?.mkdirs()
    ctx.contentResolver.openInputStream(uri)?.use { inp -> store.pdfFile(r).outputStream().use { inp.copyTo(it) } } ?: return null
    val pages = try {
        openPdfRenderer(store.pdfFile(r), password).use { it.pageCount }
    } catch (e: SecurityException) {
        store.pdfFile(r).delete()
        if (android.os.Build.VERSION.SDK_INT < 35) throw UnsupportedOperationException("Encrypted PDFs aren't supported on this Android version")
        throw PdfPasswordNeeded(password != null)
    } catch (_: Exception) { store.pdfFile(r).delete(); return null }
    if (password != null) pdfPwFile(store.pdfFile(r)).writeText(password)
    store.write(r, Doc(pages = pages, tpl = Tpl(kind = "pdf", bg = "#ffffff"), pdf = true))
    store.meta(r)?.pdfDirty = true; store.save(); store.changed()
    InkApp.syncSoon(ctx)
    return r
}

/** [text] with every case-insensitive occurrence of [q] bold on a tinted background. */
fun highlightMatches(text: String, q: String, tint: Color): androidx.compose.ui.text.AnnotatedString = androidx.compose.ui.text.buildAnnotatedString {
    append(text)
    if (q.isEmpty()) return@buildAnnotatedString
    var i = text.indexOf(q, 0, ignoreCase = true)
    while (i >= 0) {
        addStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, background = tint), i, i + q.length)
        i = text.indexOf(q, i + q.length, ignoreCase = true)
    }
}

// ---------------------------------------------------------------------------- search
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BoxScope.SearchOverlay(store: Store, prefs: Prefs, haze: HazeState, top: androidx.compose.ui.unit.Dp, onDismiss: () -> Unit, onOpen: (NoteRef) -> Unit) {
    BackHandler { onDismiss() }
    var q by remember { mutableStateOf("") }
    var remote by remember { mutableStateOf<List<Triple<NoteRef, String, Boolean>>>(emptyList()) }
    var status by remember { mutableStateOf("") }
    var regex by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(prefs.searchHistory) }
    LaunchedEffect(q, regex) {
        if (q.trim().length < 2) { remote = emptyList(); status = ""; return@LaunchedEffect }
        delay(300); status = "Searching handwriting…"
        prefs.addSearchQuery(q); history = prefs.searchHistory
        val got = withContext(Dispatchers.IO) {
            try {
                val a = JSONArray(Api(prefs.server).json("GET", "api/search?q=" + URLEncoder.encode(q.trim(), "UTF-8") + if (regex) "&regex=1" else ""))
                List(a.length()) { val o = a.getJSONObject(it); Triple(NoteRef(o.getString("f"), o.getString("n")), o.optString("snippet"), true) }
            } catch (e: Exception) { if (regex && e is Api.HttpError && e.code == 400) emptyList<Triple<NoteRef, String, Boolean>>() else null }   // 400 = server rejected the pattern
        }
        remote = got ?: emptyList()
        status = if (got == null) "Laptop unreachable — matching names only" else if (regex && q.trim().length >= 2 && got.isEmpty()) "No matches, or the pattern is invalid" else ""
    }
    val byName = if (q.isBlank()) emptyList() else store.liveNotes().filter { it.name.contains(q.trim(), true) || it.folder.contains(q.trim(), true) }
    val results = byName.map { Triple(it, it.folder, false) } + remote.filter { r -> byName.none { it == r.first } && store.meta(r.first)?.deleted == false }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)).clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null) { onDismiss() })
    GlassSearch(q, { q = it }, Modifier.align(Alignment.TopCenter).padding(top = top, start = 16.dp, end = 16.dp).widthIn(max = 640.dp).fillMaxWidth(), "Search notes and handwriting", haze, autofocus = true, resultsWhenEmpty = true,
        trailing = { GlassChip({ regex = !regex }, { Text(".*") }, selected = regex); Spacer(Modifier.width(4.dp)) }) {
        if (q.isBlank() && history.isNotEmpty()) Row(Modifier.padding(6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            history.forEach { h ->
                GlassChip({ q = h }, { Text(h) }, trailingIcon = { Box(Modifier.size(16.dp).clickable { prefs.removeSearchQuery(h); history = prefs.searchHistory }) { Ic(R.drawable.nw_cross, 12.dp) } })
            }
            GlassButton({ prefs.searchHistory = emptyList(); history = emptyList() }, size = GlassSize.Sm) { Text("Clear") }
        }
        if (q.isBlank() && history.isEmpty()) Text("Type to search names and handwriting", Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(12.dp))
        results.forEach { (r, snippet, ink) ->
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onOpen(r) }.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Ic(if (ink) R.drawable.nw_edit else R.drawable.nw_canvas, 20.dp, MaterialTheme.colorScheme.onSurfaceVariant)
                Column(Modifier.padding(start = 14.dp)) {
                    Text(r.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(highlightMatches(if (ink) "${r.folder} · “$snippet”" else snippet, q.trim(), Color.White.copy(alpha = 0.28f)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

// ============================================================================ editor
/** (note id, 0-based page) set by an AI citation chip for the next EditorScreen to jump to. */
private var citeTarget: Pair<String, Int>? = null

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(store: Store, prefs: Prefs, ref: NoteRef, onClose: () -> Unit, onRename: (NoteRef) -> Unit, onSettings: () -> Unit, onSwitch: (NoteRef) -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var tool by remember { mutableStateOf(prefs.p.getString("lastTool", "pen")!!.takeIf { it in setOf("pen", "hl", "eraser", "lasso", "hand") } ?: "pen") }
    var tabAdd by remember { mutableStateOf(false) }
    var moreTools by remember { mutableStateOf(false) }
    var lastTool by remember { mutableStateOf("pen") }
    var canUndo by remember { mutableStateOf(false) }; var canRedo by remember { mutableStateOf(false) }
    var pageInfo by remember { mutableStateOf(Triple(0, 1, 1f)) }
    var panel by remember { mutableStateOf(false) }
    var panelTool by remember { mutableStateOf<String?>(null) }   // panel for a button that isn't a drawing mode (sticker, table, …)
    var quickSwitch by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var zoomMenu by remember { mutableStateOf(false) }
    var pagesSheet by remember { mutableStateOf(false) }
    var goToPage by remember { mutableStateOf(false) }
    var quickNav by remember { mutableStateOf(false) }
    var searchOpen by remember { mutableStateOf(false) }
    val editorFocus = remember { FocusRequester() }
    var exporting by remember { mutableStateOf<String?>(null) }   // "Share" or "Export PDF"
    var renaming by remember { mutableStateOf(false) }
    var editorMoving by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var tplSheet by remember { mutableStateOf(false) }
    var split by remember { mutableStateOf<NoteRef?>(null) }   // second pane's note (split view)
    var splitPick by remember { mutableStateOf(false) }
    var splitFrac by remember { mutableFloatStateOf(0.5f) }
    LaunchedEffect(ref.id) { if (split?.id == ref.id) split = null }
    val canvas = remember(ref.id) { NoteCanvas(ctx, prefs) }
    DisposableEffect(canvas) { PageNav.canvas = canvas; onDispose { if (PageNav.canvas === canvas) PageNav.canvas = null } }
    DisposableEffect(canvas) { AgentControl.editor = AgentControl.EditorHandle(ref, canvas) { t -> tool = t }; onDispose { if (AgentControl.editor?.canvas === canvas) AgentControl.editor = null } }
    var selection by remember { mutableIntStateOf(0) }
    var element by remember { mutableStateOf<Element?>(null) }
    var selAngle by remember { mutableStateOf<Float?>(null) }
    var linking by remember { mutableStateOf(false) }
    var convertAsk by remember { mutableStateOf<String?>(null) }   // recognised text awaiting confirm (Convert to text)
    var linkVer by remember { mutableIntStateOf(0) }
    var rulerKind by remember { mutableStateOf<String?>(null) }
    var zoomBoxOn by remember { mutableStateOf(false) }   // "zoom box" writing strip (ZoomBox.kt)
    var rulerMenu by remember { mutableStateOf(false) }
    var shapeMenu by remember { mutableStateOf(false) }   // shape-insert grid (F4 catalogue)
    var stickerSheet by remember { mutableStateOf(false) }
    var savingSticker by remember { mutableStateOf(false) }
    var askAngle by remember { mutableStateOf(false) }
    var layersOpen by remember { mutableStateOf(false) }
    var cropFor by remember { mutableStateOf<Element?>(null) }   // image whose freeform/rectangle crop dialog is open
    var formulaFor by remember { mutableStateOf<Element?>(null) }   // non-null = formula dialog open; blank id-less placeholder = insert, real image = edit
    var textAsk by remember { mutableStateOf<Triple<Float, Float, String>?>(null) }
    var imageAt by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var tableCellAsk by remember { mutableStateOf<Triple<String, Int, Int>?>(null) }   // (elementId, row, col) to edit
    var tableCell by remember { mutableStateOf<Triple<String, Int, Int>?>(null) }      // last tapped cell, for the row/col toolbar
    var tableRange by remember { mutableStateOf<Pair<String, IntArray>?>(null) }       // finger-dragged cell range (elementId, [r0,c0,r1,c1])
    var savingTpl by remember { mutableStateOf(false) }
    var transcript by remember { mutableStateOf<String?>(null) }
    var aiPanel by remember { mutableStateOf(false) }
    var aiLook by remember { mutableStateOf(false) }   // set by the Look button: the panel opens and starts a Look at once
    var magic by remember { mutableStateOf<android.graphics.RectF?>(null) }
    var versions by remember { mutableStateOf(false) }
    var flashcards by remember { mutableStateOf(false) }
    // ---- audio recording / playback (Notewise audio_recording)
    var recSheet by remember { mutableStateOf(false) }
    var podcast by remember { mutableStateOf(false) }
    val recorder = remember { mutableStateOf<MediaRecorder?>(null) }
    var recStart by remember { mutableLongStateOf(0L) }
    var recElapsedMs by remember { mutableIntStateOf(0) }
    var recPaused by remember { mutableStateOf(false) }
    var pauseStart by remember { mutableLongStateOf(0L) }
    val recWave = remember { mutableStateListOf<Int>() }   // 0..255 amplitude per ~80 ms, pauses excluded
    val recGaps = remember { mutableStateListOf<LongArray>() }   // wall-clock [start,end] spans paused this session
    val player = remember { mutableStateOf<MediaPlayer?>(null) }
    val playingRec = remember { mutableStateOf<Recording?>(null) }
    val isPlaying = remember { mutableStateOf(false) }
    val playPos = remember { mutableStateOf(0) }
    var playSpeed by remember { mutableFloatStateOf(prefs.playSpeed) }
    fun stopRecording() {
        val mr = recorder.value ?: return
        if (recPaused) recGaps.add(longArrayOf(pauseStart, System.currentTimeMillis()))
        val dur = System.currentTimeMillis() - recStart - recGaps.sumOf { it[1] - it[0] }
        recorder.value = null
        try { mr.stop() } catch (_: Exception) { }
        mr.release()
        val f = File(store.assets(ref), "rec-$recStart.m4a")
        if (dur > 400 && f.exists()) {
            saveWave(f, recWave)
            canvas.doc.recordings += Recording(f.name, recStart, dur, "Recording ${canvas.doc.recordings.size + 1}", recGaps.toList())
            store.meta(ref)?.let { it.assetsDirty = true }
            canvas.onChanged?.invoke()
        } else f.delete()
        recGaps.clear(); recPaused = false; recWave.clear()
    }
    fun pauseRecording() {
        val mr = recorder.value ?: return
        if (recPaused) return
        try { mr.pause() } catch (_: Exception) { return }
        pauseStart = System.currentTimeMillis()
        recElapsedMs = (pauseStart - recStart - recGaps.sumOf { it[1] - it[0] }).toInt()
        recPaused = true
    }
    fun resumeRecording() {
        val mr = recorder.value ?: return
        if (!recPaused) return
        try { mr.resume() } catch (_: Exception) { return }
        recGaps.add(longArrayOf(pauseStart, System.currentTimeMillis()))
        recPaused = false
    }
    @Suppress("DEPRECATION")
    fun newRecorder() = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else MediaRecorder()
    fun startRecording() {
        val start = System.currentTimeMillis()
        val f = File(store.assets(ref).apply { mkdirs() }, "rec-$start.m4a")
        val mr = newRecorder().apply {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setOutputFile(f.path)
            try { prepare(); start() } catch (_: Exception) { release(); return }
        }
        recorder.value = mr; recStart = start; recElapsedMs = 0; recPaused = false; recGaps.clear(); recWave.clear()
    }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) startRecording() }
    LaunchedEffect(recorder.value, recPaused) {
        while (recorder.value != null && !recPaused) { recElapsedMs = (System.currentTimeMillis() - recStart - recGaps.sumOf { it[1] - it[0] }).toInt(); delay(200) }
    }
    LaunchedEffect(recorder.value, recPaused) {
        while (recorder.value != null && !recPaused) { try { recWave.add(ampToByte(recorder.value!!.maxAmplitude)) } catch (_: Exception) { }; delay(80) }
    }
    LaunchedEffect(isPlaying.value) {
        while (isPlaying.value) {
            player.value?.let { p ->
                if (p.isPlaying) {
                    playPos.value = p.currentPosition
                    playingRec.value?.let { rec -> if (clipEnded(rec, p.currentPosition)) { p.pause(); p.seekTo(rec.clipS); playPos.value = rec.clipS; isPlaying.value = false } }
                    // strokes the recording hasn't reached yet render dimmed (Wave 4 "replay", Notewise hw.d.b)
                    playingRec.value?.let { rec -> canvas.playbackWindow = rec.start..rec.wallEnd; canvas.playbackWall = rec.wallAt(playPos.value) }
                } else isPlaying.value = false
            }
            delay(100)
        }
        // ponytail: clears on pause too, not just a full stop — simplest correct default, tighten if a frozen
        // highlight while paused reads better in practice
        canvas.playbackWall = null; canvas.playbackWindow = null
    }
    val gotImage = { uri: Uri? ->
        val at = imageAt; imageAt = null
        if (uri != null && at != null) scope.launch {
            val el = withContext(Dispatchers.IO) { importImage(ctx, store, ref, uri, at.first, at.second) }
            if (el != null) { canvas.addElement(el); canvas.select(el) }   // ready to move/resize straight away
        }
    }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { gotImage(it) }
    val pickFileImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { gotImage(it) }
    val camFile = remember { File(ctx.cacheDir, "share").apply { mkdirs() }.let { File(it, "cam.jpg") } }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> gotImage(if (ok) Uri.fromFile(camFile) else null) }
    val pickCover = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null && canvas.loaded) scope.launch { withContext(Dispatchers.IO) { Wave22.importCover(ctx, store, ref, uri) }?.let { canvas.doc.cover = it; canvas.onChanged?.invoke() } }
    }
    val pickVideo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val el = try { withContext(Dispatchers.IO) { Video.import(ctx, store, ref, uri, PAGE_W / 2, canvas.scrollWorldY + 100f) } }
                catch (_: IllegalStateException) { GlassToast.makeText(ctx, "Video is over 200 MB", android.widget.Toast.LENGTH_LONG).show(); return@launch }
            if (el != null) { canvas.addElement(el); canvas.select(el) } else GlassToast.makeText(ctx, "Couldn't read that video", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    var pull by remember { mutableFloatStateOf(0f) }
    var opts by remember { mutableIntStateOf(0) }
    var minimal by remember { mutableStateOf(prefs.minimal) }
    var present by remember { mutableStateOf<String?>(null) }   // Presentation.kt: tool to restore on exit
    var optsOpen by remember { mutableStateOf(prefs.optsOpen) }
    var zoomLocked by remember { mutableStateOf(prefs.zoomLocked) }
    var viewLocked by remember { mutableStateOf(prefs.viewLocked) }
    LaunchedEffect(tool, panel, panelTool, optsOpen) { DevLog.ev("ui", "tool" to tool, "panel" to panel, "panelTool" to panelTool, "opts" to optsOpen) }
    var saveJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val activity = ctx as? ComponentActivity

    fun persistNow(json: String = canvas.doc.toJson().toString()) { store.write(ref, json); prefs.setPos(ref.id, canvas.scrollWorldY); InkApp.syncSoon(ctx) }
    DisposableEffect(ref.id) {
        if (prefs.keepScreenOn) activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (prefs.hideBars) activity?.window?.let { w -> WindowCompat.getInsetsController(w, w.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars()); systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE } }
        Editing.current = ref
        canvas.surround = cs.surfaceContainerLowest.toArgb()
        fun saveSoon() {
            Editing.lastEditAt = System.currentTimeMillis()
            saveJob?.cancel()
            saveJob = scope.launch {
                delay(500)
                // serialise here on the UI thread: the pen adds strokes on this thread, and reading the
                // list from IO while a quick follow-up stroke (the dot of a j) lands crashed the app
                val json = canvas.doc.toJson().toString()
                withContext(Dispatchers.IO) { persistNow(json) }
            }
        }
        canvas.onChanged = {
            saveSoon()
            Handwriting.scheduleOcr(scope, canvas) { page, entries ->
                canvas.doc.ocr = (canvas.doc.ocr.filterNot { it.page == page } + entries).toMutableList()
                saveSoon()   // not onChanged: ocr results must not re-trigger another OCR pass
            }
        }
        canvas.onHistory = { u, r -> canUndo = u; canRedo = r }
        canvas.onViewport = { p, n, z -> pageInfo = Triple(p, n, Math.round(z * 100) / 100f) }   // 1% steps: a pinch recomposed the editor every frame
        canvas.onSelection = { selection = it }
        canvas.onElement = { element = it }
        canvas.onAngle = { selAngle = it }
        canvas.onLink = { l ->
            when {
                l.startsWith("page:") -> l.substring(5).toIntOrNull()?.let { canvas.goPage(it - 1) }
                l.startsWith("note:") -> store.ref(l.substring(5)).let { r ->
                    if (store.meta(r)?.deleted == false) onSwitch(r) else GlassToast.makeText(ctx, "Linked note not found", android.widget.Toast.LENGTH_SHORT).show()
                }
                l.startsWith("http://", true) || l.startsWith("https://", true) ->
                    try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(l)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    catch (_: Exception) { GlassToast.makeText(ctx, "No app to open that link", android.widget.Toast.LENGTH_SHORT).show() }
            }
        }
        canvas.onRuler = { rulerKind = it }
        canvas.assetsDir = store.assets(ref)
        canvas.onRequestText = { x, y, type -> element = null; textAsk = Triple(x, y, type) }
        canvas.onCellRange = { id, g -> tableRange = g?.let { id to it }; if (g != null) tableCell = Triple(id, g[0], g[1]) }
        canvas.onRequestTableCell = { el, r, c -> tableCell = Triple(el.id, r, c); tableCellAsk = Triple(el.id, r, c) }
        canvas.onRequestImage = { x, y -> imageAt = x to y; pickImage.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        canvas.onPull = { pull = it }
        canvas.onEraseDone = { if (prefs.eraserBack && tool == "eraser") { tool = lastTool; canvas.tool = lastTool } }
        canvas.onStrokeTapped = { stroke ->
            val rec = playingRec.value; val ts = stroke.ts
            if (rec != null && ts != null && ts in rec.start..rec.wallEnd) {
                player.value?.let { it.seekTo(rec.audioPos(ts)); it.start() }
                isPlaying.value = true; true
            } else false
        }
        Editing.loadedBase = store.meta(ref)?.serverMtime ?: 0.0
        canvas.load(store.load(ref), store.pdfFile(ref).takeIf { it.exists() }, prefs.pos(ref.id))
        canvas.doc.lang = prefs.hwLang.takeIf { it != "auto" }
        Editing.onRemote = { r -> canvas.post { val m = store.meta(r); if (m?.dirty != true) { Editing.loadedBase = m?.serverMtime ?: 0.0; canvas.reloadKeepingView(store.load(r), store.pdfFile(r).takeIf { it.exists() }) } } }
        onDispose {
            saveJob?.cancel()
            if (recorder.value != null) stopRecording()
            if (store.meta(ref)?.deleted == false) { persistNow(); store.thumbFile(ref).delete() }
            Editing.current = null; Editing.onRemote = null
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            activity?.window?.let { w -> WindowCompat.getInsetsController(w, w.decorView).show(WindowInsetsCompat.Type.systemBars()) }
            player.value?.release(); player.value = null
            store.changed()
        }
    }
    val innerBack = searchOpen || quickSwitch || selection > 0
    BackHandler(innerBack) { if (searchOpen) searchOpen = false else if (quickSwitch) quickSwitch = false else canvas.clearSelection() }
    // Predictive back leaves the editor: scale/slide with the gesture, commit on release, spring back on cancel.
    var backP by remember { mutableFloatStateOf(0f) }
    androidx.activity.compose.PredictiveBackHandler(!innerBack) { events ->
        try { events.collect { backP = it.progress }; onClose() }
        catch (e: kotlin.coroutines.cancellation.CancellationException) { androidx.compose.animation.core.animate(backP, 0f) { v, _ -> backP = v }; throw e }
    }
    LassoHint(tool)
    LaunchedEffect(tool) { canvas.tool = tool; if (tool != "eraser") prefs.p.edit().putString("lastTool", tool).apply(); if (tool != "lasso" && prefs.deselectOnSwitch) { canvas.clearSelection(); canvas.deselectElement() } }
    LaunchedEffect(zoomBoxOn) { if (!zoomBoxOn) canvas.zoomBoxRect = null }

    @Composable fun PaperFlipBtn() = ToolBtn(R.drawable.nw_dark_mode) {   // ◐ light ↔ dark paper; ink colours re-shade via adaptInk
        val dark = !canvas.doc.tplFor(canvas.currentPage()).dark
        canvas.doc.flipPaper(); canvas.onChanged?.invoke(); canvas.refreshPaper(); canvas.invalidate()
        if (prefs.penColour in listOf("#f2f2f2", "#000000", "#ffffff")) { prefs.penColour = if (dark) "#f2f2f2" else "#000000"; opts++ }
    }
    val enter = fadeIn(tween(180)) + expandVertically(tween(220), expandFrom = Alignment.Top)
    val exit = fadeOut(tween(150)) + shrinkVertically(tween(200), shrinkTowards = Alignment.Top)
    val barsIn = fadeIn(tween(200)) + scaleIn(tween(220), initialScale = 0.92f)
    val barsOut = fadeOut(tween(160)) + scaleOut(tween(180), targetScale = 0.92f)
    fun pickTool(t: String) {
        // Notewise: tapping the active tool again opens its details panel; insert tools show theirs straight away
        DevLog.ev("pick", "tool" to t, "from" to tool, "panelWasOpen" to panel)
        panelTool = null
        if (tool == t) panel = !panel
        else { if (t == "eraser") lastTool = tool; Wave28.prevTool = tool; tool = t; panel = t in setOf("text", "sticky"); optsOpen = true; prefs.optsOpen = true }
    }

    canvas.onFingerTap = { fingerTapTool(tool)?.let { pickTool(it) } }; canvas.onEdgeSwipe = { quickNav = true }
    LaunchedEffect(Unit) { editorFocus.requestFocus() }
    LaunchedEffect(ref.id) {   // Notewise auto-name: replace a still-generic name once the laptop has transcribed enough
        if (!AutoName.generic(ref.name)) return@LaunchedEffect
        repeat(6) {
            delay(120_000)
            if (prefs.autoName == "never" || !canvas.loaded) return@LaunchedEffect
            saveJob?.cancel(); withContext(Dispatchers.IO) { store.write(ref, canvas.doc) }
            val n = AutoName.suggest(ctx, store, prefs, ref) ?: return@repeat
            saveJob?.cancel(); store.write(ref, canvas.doc)
            val nr = store.rename(ref, Wave27.unique(store, ref.folder, n)); InkApp.syncSoon(ctx); onRename(nr); return@LaunchedEffect
        }
    }
    LaunchedEffect(ref.id) {   // opened from an AI citation chip: jump once the canvas has fitted itself
        citeTarget?.takeIf { it.first == ref.id }?.let { citeTarget = null; delay(400); canvas.goPage(it.second) }
    }
    BoxWithConstraints(Modifier.fillMaxSize().graphicsLayer { val s = 1f - 0.1f * backP; scaleX = s; scaleY = s; translationX = size.width * 0.05f * backP; alpha = 1f - 0.3f * backP; shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp * backP); clip = backP > 0f }) {
    val wide = maxWidth >= 840.dp
    val total = if (wide) maxWidth else maxHeight
    val first = if (split == null) total else (total - 16.dp) * splitFrac
    val paneMod = if (split == null) Modifier.fillMaxSize() else if (wide) Modifier.width(first).fillMaxHeight() else Modifier.height(first).fillMaxWidth()
    Box(paneMod.focusRequester(editorFocus).focusable().onPreviewKeyEvent { event ->
        handleEditorShortcut(event, searchOpen, onOpenSearch = { searchOpen = true },
            onEscape = { if (searchOpen) searchOpen = false else if (selection > 0) canvas.clearSelection() },
            onTool = { pickTool(it) }, canvas = canvas, zoom = pageInfo.third)
    }) {
        AndroidView({ canvas }, Modifier.fillMaxSize())
        ViewLockButtons(canvas, viewLocked, pageInfo.first, pageInfo.second, onGoTo = { goToPage = true }, left = Wave28.pos(prefs) == 3)
        AnimatedVisibility(quickNav, enter = fadeIn(Motion.short()) + androidx.compose.animation.slideInVertically(Motion.std()) { it / 8 },
            exit = fadeOut(Motion.short()) + androidx.compose.animation.slideOutVertically(Motion.short()) { it / 8 }) {
            QuickNav(canvas, pageInfo.first, pageInfo.second, { quickNav = false })
        }
        if (zoomBoxOn) AndroidView({ c -> ZoomStrip(c, canvas) }, Modifier.fillMaxWidth().height(160.dp)
            .align(Alignment.BottomCenter).navigationBarsPadding())
        val top = Modifier.statusBarsPadding().padding(12.dp)
        // measured widths of the left / right bar groups: the tool bar takes exactly the gap between them (>= 8 dp each side) and scrolls inside it
        var leftBarPx by remember { mutableIntStateOf(0) }
        var rightBarPx by remember { mutableIntStateOf(0) }
        val barDensity = androidx.compose.ui.platform.LocalDensity.current.density
        val gapStart = (if (leftBarPx > 0) leftBarPx / barDensity else 176f).dp + 8.dp
        val gapEnd = (if (rightBarPx > 0) rightBarPx / barDensity else 226f).dp + 8.dp
        AnimatedVisibility(minimal && present == null, top.align(Alignment.TopStart), enter = barsIn, exit = barsOut) {
            Bar {
                ToolBtn(R.drawable.nw_expand_up_down) { minimal = false; prefs.minimal = false }
                ToolBtn(R.drawable.nw_stack, quickSwitch) { quickSwitch = !quickSwitch }
                PaperFlipBtn()
            }
        }
        AnimatedVisibility(!minimal, top.align(Alignment.TopStart), enter = barsIn, exit = barsOut) {
            Box(Modifier.onSizeChanged { leftBarPx = it.width }) { Bar {   // minimal top bar: quick switch, overview, finger draw and mic live in the ⋯ sheet
                ToolBtn(R.drawable.nw_home) { onClose() }
                ToolBtn(R.drawable.nw_stack, quickSwitch) { quickSwitch = !quickSwitch }
                ToolBtn(R.drawable.nw_undo, enabled = canUndo) { canvas.undo() }
                ToolBtn(R.drawable.nw_redo, enabled = canRedo) { canvas.redo() }
            } }
        }
        val floatSel = floatingSelBar(ctx)
        val selBars: @Composable ColumnScope.() -> Unit = {
            val env = SelEnv(ctx, canvas, store, ref, prefs, scope, selAngle, { askAngle = true }, { layersOpen = true }, { formulaFor = it }, { cropFor = it },
                { textAsk = Triple(it.x, it.y, it.type) }, tableCell, tableRange, { tableRange = null }, { savingSticker = true }, { linking = true }, linkVer, { linkVer++ },
                { magic = it }, { ocrDialog = it }, { convertAsk = it })
            AnimatedVisibility(element != null, enter = enter, exit = exit) { element?.let { SelectionControl(env, it, 0, floatSel) } }
            AnimatedVisibility(selection > 0, enter = enter, exit = exit) { SelectionControl(env, null, selection, floatSel) }
        }
        var selRect by remember { mutableStateOf<android.graphics.RectF?>(null) }
        LaunchedEffect(floatSel, selection, element) {
            if (!floatSel || (selection == 0 && element == null)) selRect = null
            else while (true) { withFrameNanos { }; val b = canvas.selectionScreenBounds(); if (b != selRect) selRect = b }
        }
        if (floatSel && !minimal && selRect != null) {
            val minY = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 112.dp
            val botY = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            Column(Modifier.layout { m, c ->
                val mg = 8.dp.roundToPx(); val gap = 12.dp.roundToPx()
                val p = m.measure(c.copy(minWidth = 0, minHeight = 0, maxWidth = (c.maxWidth - 2 * mg).coerceAtLeast(0)))
                val r = selRect
                layout(c.maxWidth, c.maxHeight) {
                    if (r != null) {
                        val x = ((r.centerX() - p.width / 2f).toInt()).coerceIn(mg, (c.maxWidth - p.width - mg).coerceAtLeast(mg))
                        val above = r.top.toInt() - gap - p.height
                        val below = r.bottom.toInt() + gap
                        val maxY = c.maxHeight - botY.roundToPx() - p.height - mg
                        p.place(x, if (above >= minY.roundToPx()) above else if (below <= maxY) below else maxY.coerceAtLeast(mg))
                    }
                }
            }, verticalArrangement = Arrangement.spacedBy(8.dp)) { selBars() }
        }
        val vert = Wave28.pos(prefs) >= 2
        SideEffect { if (minimal || Wave28.pos(prefs) != 0) canvas.topInset = 0f }
        SideEffect { canvas.barLeft = Wave28.pos(prefs) == 3 }
        val toolItems: @Composable () -> Unit = {
                    val tools = mutableMapOf<String, @Composable () -> Unit>()   // id -> button; rendered in the saved order (Wave23.TOOLS)
                    tools["lasso"] = { ToolBtn(R.drawable.nw_tool_lasso, tool == "lasso") { pickTool("lasso") } }
                    tools["pen"] = { ToolBtn(R.drawable.nw_tool_pen, tool == "pen") { pickTool("pen") } }
                    tools["hl"] = { ToolBtn(R.drawable.nw_tool_highlighter, tool == "hl") { pickTool("hl") } }
                    tools["eraser"] = { ToolBtn(R.drawable.nw_tool_eraser, tool == "eraser") { pickTool("eraser") } }
                    tools["div1"] = { if (vert) HorizontalDivider(Modifier.width(28.dp).padding(vertical = 4.dp)) else VerticalDivider(Modifier.height(28.dp).padding(horizontal = 4.dp)) }
                    tools["text"] = { ToolBtn(R.drawable.nw_tool_text, tool == "text") { pickTool("text") } }
                    tools["sticky"] = { ToolBtn(R.drawable.nw_tool_sticky_note, tool == "sticky") { pickTool("sticky") } }
                    tools["table"] = { Box(Modifier.size(40.dp).clip(CircleShape).combinedClickable(onLongClick = { panelTool = "table"; panel = true }) { canvas.visibleCenter().let { c -> prefs.newTable(c[0], c[1]) }.let { canvas.addElement(it); canvas.select(it) } }, contentAlignment = Alignment.Center) { Ic(R.drawable.nw_grid_view, 20.dp) } }   // table: tap inserts with the panel defaults, long-press opens the panel
                    tools["shape"] = { ToolBtn(R.drawable.nw_tool_shape, panel && panelTool == "shape") { if (panel && panelTool == "shape") { panel = false; panelTool = null } else { panelTool = "shape"; panel = true } } }   // ToolPanelsShape.kt: type grid inserts, rows are defaults
                    tools["sticker"] = { ToolBtn(R.drawable.nw_template, panelTool == "sticker") { panelTool = "sticker"; panel = true } }   // sticker library (Stickers.kt)
                    tools["image"] = { ToolBtn(R.drawable.nw_tool_image, tool == "image") { pickTool("image") } }
                    tools["formula"] = { ToolBtn(R.drawable.nw_edit) { formulaFor = Element(type = "image", x = 0f, y = 0f, w = 0f, h = 0f) } }   // insert formula (placeholder element = "new")
                    tools["tape"] = { ToolBtn(R.drawable.nw_tool_tape, tool == "tape") { pickTool("tape") } }
                    tools["polyline"] = { ToolBtn(R.drawable.nw_connector_mode, tool == "pconn") { pickTool("pconn") } }   // PolyConn.kt: tap corners, tap the last one to finish
                    tools["laser"] = { ToolBtn(R.drawable.nw_tool_pointer, tool == "laser") { pickTool("laser") } }
                    tools["zoom"] = { ToolBtn(R.drawable.nw_finger_zoom, zoomBoxOn) { if (!zoomBoxOn) zoomBoxOn = true else if (panel && panelTool == "zoom") { panel = false; panelTool = null } else { panelTool = "zoom"; panel = true } } }   // re-tap = Zoombox panel
                    tools["ruler"] = { Box {
                        ToolBtn(R.drawable.nw_tool_ruler, rulerKind != null) { if (rulerKind == null) canvas.showRuler("straight") else if (panel && panelTool == "ruler") { panel = false; panelTool = null } else { panelTool = "ruler"; panel = true } }
                        DropdownMenu(rulerMenu, { rulerMenu = false }) {
                            Ruler.KINDS.forEach { (k, l) -> DropdownMenuItem({ Text(l) }, { canvas.showRuler(k); rulerMenu = false }, trailingIcon = { if (rulerKind == k) Ic(R.drawable.nw_check, 18.dp) }) }
                            DropdownMenuItem({ Text(if (canvas.compass == null) "Compass" else "Put compass away") }, { canvas.showCompass(canvas.compass == null); rulerMenu = false })
                            if (rulerKind != null) DropdownMenuItem({ Text("Put away") }, { canvas.showRuler(null); rulerMenu = false })
                            if (rulerKind != null) RulerWave18Items(canvas, prefs) { rulerMenu = false }
                        }
                        RulerAngleDialog(canvas); OcrResultDialog()
                    } }
                    tools["swap"] = { ToolBtn(R.drawable.nw_arrow_up_down) { pickTool(Wave28.prevTool) } }
                    tools["div2"] = { if (vert) HorizontalDivider(Modifier.width(28.dp).padding(vertical = 4.dp)) else VerticalDivider(Modifier.height(28.dp).padding(horizontal = 4.dp)) }
                    tools["hand"] = { ToolBtn(R.drawable.nw_hand, tool == "hand") { pickTool("hand") } }   // stylus pans the page instead of drawing
                    val extras = setOf("sticky", "table", "sticker", "image", "formula", "polyline", "laser", "zoom", "ruler", "swap")
                    val order = Wave23.order(prefs)
                    tools["hand"]?.invoke()
                    order.filter { it !in extras }.forEach { tools[it]?.invoke() }
                    val more = order.filter { it in extras }
                    if (more.isNotEmpty()) Box {
                        ToolBtn(R.drawable.nw_more_formats, moreTools || tool in setOf("sticky", "image", "laser", "pconn")) { moreTools = true }
                        DropdownMenu(moreTools, { moreTools = false }) {
                            // any tap inside closes the menu after the tool's own click has run
                            Column(Modifier.padding(horizontal = 8.dp).pointerInput(Unit) { awaitPointerEventScope { while (true) { val ev = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Final); if (ev.changes.any { it.changedToUp() }) moreTools = false } } }) {
                                more.forEach { tools[it]?.invoke() }
                            }
                        }
                    }
        }
        // pinned outside the scrolling tool row, so closing the quick strip never needs a scroll to the end
        val optsBtn: @Composable () -> Unit = { ToolBtn(if (optsOpen) R.drawable.nw_chevron_up else R.drawable.nw_chevron_down) { optsOpen = !optsOpen; prefs.optsOpen = optsOpen; panel = false } }
        val closeOpts = { optsOpen = false; prefs.optsOpen = false }
        AnimatedVisibility(!minimal, if (Wave28.pos(prefs) == 1) Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(12.dp) else top.align(Alignment.TopCenter), enter = barsIn, exit = barsOut) {
            // the tool row grew wider than the gap between the left (home…minimise) and right (mic) bars and
            // covered them: keep it inside that gap and let it scroll sideways when it doesn't fit
            Column(Modifier.fillMaxWidth().padding(start = gapStart, end = gapEnd), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.onGloballyPositioned { if (Wave28.pos(prefs) == 0) canvas.topInset = it.positionInRoot().y + it.size.height + 8 * ctx.resources.displayMetrics.density }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!vert) Bar { Row(Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) { toolItems() }; optsBtn() }
                    AnimatedVisibility(!vert && optsOpen && tool in setOf("pen", "hl", "eraser"), enter = enter, exit = exit) {
                        key(tool) { QuickBar(tool, prefs, onChange = { opts++ }, onSettings = { panel = !panel }, onClear = { canvas.clearPage(canvas.currentPage()) }, onClose = closeOpts, tick = opts) }
                    }
                    // under the tools, not above: on top it pushed the tool row down beside the wider AI/menu bar and overlapped it
                    NoteTabStrip(canvas, pageInfo.first, tabAdd) { tabAdd = false }
                }
                if (!floatSel) selBars()
            }
        }
        if (vert) {
            val left = Wave28.pos(prefs) == 2
            AnimatedVisibility(!minimal, Modifier.align(if (left) Alignment.CenterStart else Alignment.CenterEnd).statusBarsPadding().navigationBarsPadding().padding(top = 64.dp, bottom = 64.dp, start = 12.dp, end = 12.dp), enter = barsIn, exit = barsOut) {
                // rail on a side: the pen/highlighter/eraser quick bar opens beside it, towards the canvas
                Row(verticalAlignment = Alignment.Top) {
                    val qb: @Composable () -> Unit = { AnimatedVisibility(optsOpen && tool in setOf("pen", "hl", "eraser"), enter = enter, exit = exit) {
                        key(tool) { QuickBar(tool, prefs, onChange = { opts++ }, onSettings = { panel = !panel }, onClear = { canvas.clearPage(canvas.currentPage()) }, onClose = closeOpts, tick = opts) }
                    } }
                    if (!left) { qb(); Spacer(Modifier.width(8.dp)) }
                    Surface(Modifier.glass(RoundedCornerShape(22.dp), tint = MaterialTheme.colorScheme.surfaceContainerHigh, alpha = 0.92f), shape = RoundedCornerShape(22.dp), color = Color.Transparent) {
                        Column(Modifier.padding(3.dp), horizontalAlignment = Alignment.CenterHorizontally) { Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) { toolItems() }; optsBtn() }
                    }
                    if (left) { Spacer(Modifier.width(8.dp)); qb() }
                }
            }
        }
        AnimatedVisibility(!minimal, top.align(Alignment.TopEnd), enter = barsIn, exit = barsOut) {
            Column(Modifier.onSizeChanged { rightBarPx = it.width }, horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (recorder.value != null) Surface(shape = CircleShape, color = Color(0xFFE5332A)) {
                    Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton({ if (recPaused) resumeRecording() else pauseRecording() }, Modifier.size(28.dp)) {
                            Ic(if (recPaused) R.drawable.nw_play else R.drawable.nw_pause, 16.dp, Color.White)
                        }
                        LiveWaveform(recWave, Color.White, Modifier.width(80.dp).height(24.dp))
                        Text((if (recPaused) "❙❙ " else "● ") + "%d:%02d".format(recElapsedMs / 60000, (recElapsedMs / 1000) % 60), color = Color.White,
                            style = MaterialTheme.typography.labelLarge, modifier = Modifier.clickable { stopRecording() }.padding(horizontal = 6.dp, vertical = 8.dp))
                    }
                }
                Bar {
                    PaperFlipBtn()
                    ToolBtn(R.drawable.nw_magic_wand, on = aiPanel) { aiPanel = !aiPanel }
                    ToolBtn(R.drawable.nw_question_circle) { aiLook = true; aiPanel = true }
                    ToolBtn(R.drawable.nw_three_dot_more) { menu = true }
                    ToolBtn(R.drawable.nw_expand_up_down) { minimal = true; prefs.minimal = true; panel = false }
                }
            }
        }
        if (podcast) PodcastBar(prefs, ref, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(12.dp)) { podcast = false }
        // persistent audio bar (Notewise pq.u2.J0): same MediaPlayer as the sheet, shown while the sheet is closed; stacks above the podcast bar
        playingRec.value?.let { rec ->
            if (!recSheet) Box(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = if (podcast) 72.dp else 12.dp, start = 12.dp, end = 12.dp)) {
                val total = rec.durMs.toInt().coerceAtLeast(1)
                fun seek(np: Int) { val n = np.coerceIn(0, total); playPos.value = n; player.value?.seekTo(n) }
                Bar {
                    Text(rec.name, maxLines = 1, style = MaterialTheme.typography.labelLarge, modifier = Modifier.widthIn(max = 96.dp).padding(start = 10.dp))
                    TextButton({ seek(playPos.value - 10000) }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("-10s") }
                    IconButton({ isPlaying.value = !isPlaying.value; if (isPlaying.value) player.value?.start() else player.value?.pause() }) {
                        Ic(if (isPlaying.value) R.drawable.nw_pause else R.drawable.nw_play)
                    }
                    TextButton({ seek(playPos.value + 10000) }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("+10s") }
                    Text("${mmss(playPos.value)} / ${mmss(total)}", style = MaterialTheme.typography.labelSmall)
                    TextButton({
                        val i = SPEEDS.indexOfFirst { it.first == playSpeed }.let { if (it < 0) 2 else it }
                        val next = SPEEDS[(i + 1) % SPEEDS.size].first
                        playSpeed = next; prefs.playSpeed = next
                        player.value?.let { mp ->
                            val was = mp.isPlaying
                            try { mp.playbackParams = mp.playbackParams.setSpeed(next) } catch (_: Exception) { }
                            if (!was) try { mp.pause() } catch (_: Exception) { }
                        }
                    }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text(SPEEDS.firstOrNull { it.first == playSpeed }?.second ?: "1.0x") }
                    IconButton({ player.value?.release(); player.value = null; playingRec.value = null; isPlaying.value = false; playPos.value = 0 }) { Text("✕") }
                }
            }
        }
        // ---- page / zoom pill
        AnimatedVisibility(present == null, Modifier.align(Alignment.BottomStart).navigationBarsPadding().padding(12.dp), enter = barsIn, exit = barsOut) {
            // frozen view: collapse to a small lock chip; page / zoom text only for a moment after a change
            var infoUntil by remember { mutableLongStateOf(0L) }
            var infoOn by remember { mutableStateOf(false) }
            LaunchedEffect(pageInfo.first, pageInfo.third, viewLocked) { infoOn = true; kotlinx.coroutines.delay(2200); infoOn = false }
            if (viewLocked && !infoOn) Box(Modifier.size(34.dp).glass(CircleShape, tint = Color.Black, alpha = 0.55f).clickable { viewLocked = ViewLock.toggle(ctx, canvas) }, Alignment.Center) {
                Icon(painterResource(R.drawable.nw_lock_closed), "Unfreeze", Modifier.size(16.dp), tint = Color.White.copy(alpha = 0.9f))
            } else Bar {   // the lock lives here in both toolbar modes; hidden-toolbar mode shows only the lock
                if (!minimal) Text("${pageInfo.first + 1} / ${pageInfo.second}", style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.clickable { goToPage = true }.padding(horizontal = 12.dp))
                if (!minimal) VerticalDivider(Modifier.height(24.dp))
                if (!minimal) Box {
                    TextButton({ zoomMenu = true }) {
                        // no padlock badge here: Sai read a zoom-lock padlock as the freeze button (2026-10-22); zoom lock stays in the menu
                        Text("${(pageInfo.third * 100).toInt()}%")
                    }
                    DropdownMenu(zoomMenu, { zoomMenu = false }) {
                        // every row shares one icon column (✓ marks the current level) so the labels line up
                        listOf(50, 100, 200, 300, 400).forEach { z -> DropdownMenuItem({ Text("$z%") }, { canvas.setZoom(z / 100f); zoomMenu = false }, enabled = !zoomLocked,
                            leadingIcon = { if (kotlin.math.abs(pageInfo.third * 100 - z) < 3) Ic(R.drawable.nw_check) else Spacer(Modifier.size(22.dp)) }) }
                        HorizontalDivider()
                        DropdownMenuItem({ Text("Zoom to fit") }, { canvas.zoomToFit(); zoomMenu = false }, leadingIcon = { Ic(R.drawable.nw_single_page) }, enabled = !zoomLocked)
                        DropdownMenuItem({ Text("Fit page height") }, { canvas.fitHeight(); zoomMenu = false }, leadingIcon = { Ic(R.drawable.nw_expand_up_down) }, enabled = !zoomLocked)
                        DropdownMenuItem({ Text(if (zoomLocked) "Unlock zoom" else "Lock zoom") }, { zoomLocked = !zoomLocked; canvas.zoomLocked = zoomLocked; zoomMenu = false },
                            leadingIcon = { Ic(if (zoomLocked) R.drawable.nw_lock_slash else R.drawable.nw_lock_closed) })
                    }
                }
                if (viewLocked) FilledTonalIconButton({ viewLocked = ViewLock.toggle(ctx, canvas) }) { Icon(painterResource(R.drawable.nw_lock_closed), "Freeze", Modifier.size(20.dp)) }
                else IconButton({ viewLocked = ViewLock.toggle(ctx, canvas) }) { Icon(painterResource(R.drawable.nw_lock_slash), "Freeze", Modifier.size(20.dp)) }
            }
        }
        // ---- pull past the last page
        if (pull > 0.05f) GlassSurface(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(24.dp), CircleShape) {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Ic(R.drawable.nw_add_page, 20.dp)
                Spacer(Modifier.width(10.dp))
                Text(if (pull >= 1f) "Keep holding to add a page" else "Pull to add a page", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.width(12.dp))
                CircularProgressIndicator({ pull.coerceIn(0f, 1f) }, Modifier.size(20.dp), strokeWidth = 3.dp)
            }
        }
        androidx.compose.animation.AnimatedVisibility(aiPanel, Modifier.align(Alignment.CenterEnd),
            enter = androidx.compose.animation.slideInHorizontally { it } + fadeIn(), exit = androidx.compose.animation.slideOutHorizontally { it } + fadeOut()) {
            AiPanel(store, prefs, ref, Modifier.statusBarsPadding().padding(top = 64.dp), onClose = { aiPanel = false }, look = aiLook, onLookStarted = { aiLook = false },
                onBeforeGenerate = { saveJob?.cancel(); store.write(ref, canvas.doc.toJson().toString()) },
                grabImage = { sel -> if (sel) canvas.renderSelection() else canvas.renderPage(canvas.currentPage(), 1600) },
                onCite = { r, pg ->
                    if (r.id == ref.id) canvas.goPage(pg - 1)
                    else { saveJob?.cancel(); store.write(ref, canvas.doc.toJson().toString()); citeTarget = r.id to pg - 1; onSwitch(r) }
                })
        }
        var shownPanel by remember { mutableStateOf(tool) }   // keeps the closing panel's content during its exit
        if (panel && shownPanel != (panelTool ?: tool)) shownPanel = panelTool ?: tool
        val origin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0f)
        AnimatedVisibility(panel && !minimal, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 136.dp),
            enter = fadeIn(Motion.short()) + scaleIn(Motion.std(), initialScale = 0.9f, transformOrigin = origin),
            exit = fadeOut(Motion.short()) + scaleOut(Motion.short(), targetScale = 0.94f, transformOrigin = origin)) {
        if (NwToolPanel(shownPanel, prefs, canvas, Modifier,
                onClose = { panel = false; panelTool = null; opts++ }, onChanged = { opts++ },
                actions = mapOf(
                    // wave 33 insert panels add their editor actions here
                    "image.gallery" to { val c = canvas.visibleCenter(); imageAt = c[0] to c[1]; pickImage.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    "image.files" to { val c = canvas.visibleCenter(); imageAt = c[0] to c[1]; pickFileImage.launch("image/*") },
                    "image.camera" to { val c = canvas.visibleCenter(); imageAt = c[0] to c[1]; camFile.delete(); takePhoto.launch(androidx.core.content.FileProvider.getUriForFile(ctx, "home.sai.ink.files", camFile)) },
                    "sticker.insert" to { prefs.p.getString("stickerPick", null)?.let { n ->
                        Stickers.load(ctx, n, store.assets(ref))?.let { (st, els) ->
                            canvas.pasteData(st, els)
                            if (els.any { it.file != null }) { store.meta(ref)?.let { it.assetsDirty = true }; store.save() }
                        } } },
                    "zoomboxOff" to { zoomBoxOn = false },
                ))) Unit
        else ToolPanel(tool, prefs, Modifier, onClose = { panel = false; opts++ },
            onClear = { canvas.clearPage(canvas.currentPage()); panel = false },
            onEyedrop = {
                val t = tool; panel = false
                canvas.eyedropper = { c ->
                    if (c !in prefs.palette) prefs.palette = (prefs.palette + c).takeLast(1000)
                    if (t == "pen") prefs.penColour = c else prefs.hlColour = c; opts++ }
            })
        }
        androidx.compose.animation.AnimatedVisibility(quickSwitch, Modifier.align(Alignment.CenterStart),
            enter = androidx.compose.animation.slideInHorizontally { -it } + fadeIn(), exit = androidx.compose.animation.slideOutHorizontally { -it } + fadeOut()) {
            QuickSwitchPanel(store, prefs, ref, Modifier.statusBarsPadding().padding(top = 64.dp), onSwitch = { quickSwitch = false; Wave24.click(ctx, prefs); onSwitch(it) }, onClose = { quickSwitch = false })
        }
        FeatureIntro(present != null, "present", "Present mode", "Full screen with the laser pointer. Tap Exit at the top right to come back to your tool.")
        FeatureIntro(tool == "pconn", "pconn", "Polyline connector", "Tap each corner in turn, then tap the last one again to finish the line.")
        PresentMode(present != null, Modifier.align(Alignment.TopEnd).statusBarsPadding()) { tool = present ?: "pen"; present = null; minimal = prefs.minimal }
        AnimatedVisibility(searchOpen, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 200.dp),
            enter = fadeIn(Motion.short()) + androidx.compose.animation.slideInVertically(Motion.std()) { -it / 3 },
            exit = fadeOut(Motion.short()) + androidx.compose.animation.slideOutVertically(Motion.short()) { -it / 3 }) {
            SearchBar(canvas, onDismiss = { searchOpen = false })
        }
    }
    split?.let { sref ->
        Box(Modifier.then(if (wide) Modifier.offset(x = first).width(16.dp).fillMaxHeight() else Modifier.offset(y = first).height(16.dp).fillMaxWidth())
            .background(cs.outlineVariant)
            .pointerInput(wide, total) { detectDragGestures { c, d -> c.consume()
                splitFrac = (splitFrac + (if (wide) d.x else d.y) / (total - 16.dp).toPx()).coerceIn(0.2f, 0.8f) } })
        key(sref.id) {
            SplitPane(store, prefs, sref, tool, onClose = { split = null },
                modifier = if (wide) Modifier.offset(x = first + 16.dp).width(total - first - 16.dp).fillMaxHeight()
                           else Modifier.offset(y = first + 16.dp).height(total - first - 16.dp).fillMaxWidth())
        }
    }
    }
    if (splitPick) Dialog({ splitPick = false }) {
        QuickSwitchPanel(store, prefs, ref, Modifier.height(500.dp), onSwitch = { splitPick = false; split = it }, onClose = { splitPick = false })
    }

    if (menu) ModalBottomSheet({ menu = false }) {
        CanvasContextHeader(store, ref, canvas)
        Row(Modifier.padding(horizontal = 16.dp, vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(Triple(R.drawable.nw_share, "Share") { menu = false; exporting = "Share" },
                Triple(R.drawable.nw_file_format_pdf, "Export PDF") { menu = false; exporting = "Export PDF" },
                Triple(R.drawable.nw_export, "SVG") { menu = false; exporting = "Export SVG" },
                Triple(R.drawable.nw_export, "HTML") { menu = false; exporting = "Export HTML" },
                Triple(R.drawable.nw_export, "MD") { menu = false; exporting = "Export Markdown" },
                Triple(R.drawable.nw_edit, "Rename") { menu = false; renaming = true },
                Triple(R.drawable.nw_go_to, "Pages") { menu = false; pagesSheet = true }).forEach { (ic, label, act) ->
                FilledTonalButton(act, Modifier.weight(1f), contentPadding = PaddingValues(vertical = 14.dp)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) { Ic(ic); Text(label, style = MaterialTheme.typography.labelMedium) }
                }
            }
        }
        Column(Modifier.verticalScroll(rememberScrollState())) {   // the menu outgrew the sheet: items past the fold were unreachable
        ListItem({ Text("New tab") }, supportingContent = { Text("Name a section starting at this page") }, leadingContent = { Ic(R.drawable.nw_plus_square) }, modifier = Modifier.clickable { menu = false; tabAdd = true })
        ListItem({ Text("Quick switch") }, leadingContent = { Ic(R.drawable.nw_grid_view) }, modifier = Modifier.clickable { menu = false; quickSwitch = true })
        ListItem({ Text("Page overview") }, leadingContent = { Ic(R.drawable.nw_overview) }, modifier = Modifier.clickable { menu = false; pagesSheet = true })
        ListItem({ Text(if (prefs.fingerMode == "draw") "Finger drawing: on" else "Finger drawing: off") }, leadingContent = { Ic(R.drawable.nw_finger_draw) },
            modifier = Modifier.clickable { menu = false; prefs.fingerMode = if (prefs.fingerMode == "draw") "scroll" else "draw"; opts++ })
        if (recorder.value == null) ListItem({ Text("Record audio") }, leadingContent = { Ic(R.drawable.nw_mic) }, modifier = Modifier.clickable { menu = false; recSheet = true })
        ListItem({ Text("Input inspector") }, supportingContent = { Text("Show what the pen button / keys send (debug)") }, leadingContent = { Ic(R.drawable.nw_template) },
            modifier = Modifier.clickable { menu = false; InputInspector.on = true })
        ListItem({ Text(if (canvas.doc.fav) "Remove from favourites" else "Add to favourites") }, leadingContent = { Ic(if (canvas.doc.fav) R.drawable.nw_star_filled else R.drawable.nw_star_outline) },
            modifier = Modifier.clickable { menu = false; canvas.doc.fav = !canvas.doc.fav; canvas.onChanged?.invoke() })
        ListItem({ Text(if (canvas.doc.extra.optBoolean("locked")) "Unlock note" else "Lock note") }, supportingContent = { Text("Ask for fingerprint, screen lock or PIN before opening") },
            leadingContent = { Ic(if (canvas.doc.extra.optBoolean("locked")) R.drawable.nw_lock_slash else R.drawable.nw_lock_closed) },
            modifier = Modifier.clickable {
                menu = false
                if (canvas.doc.extra.optBoolean("locked")) { canvas.doc.extra.remove("locked"); canvas.onChanged?.invoke() }
                else if (AppLock.canGate(ctx, prefs)) { canvas.doc.extra.put("locked", true); AppLock.unlocked.value += ref.id; canvas.onChanged?.invoke() }
                else GlassToast.makeText(ctx, "Set a screen lock on the device or an app PIN in Settings first", android.widget.Toast.LENGTH_LONG).show()
            })
        Wave23.ToolboxItem { menu = false }
        Wave28.PositionItem(prefs) { menu = false }
        ListItem({ Text(if (viewLocked) "Unlock view" else "Lock view") }, supportingContent = { Text("Freeze scroll and zoom; only the page buttons move") }, leadingContent = { Ic(if (viewLocked) R.drawable.nw_lock_slash else R.drawable.nw_lock_closed) },
            modifier = Modifier.clickable { menu = false; viewLocked = ViewLock.toggle(ctx, canvas) })
        ListItem({ Text("Page strip") }, leadingContent = { Ic(R.drawable.nw_add_page) }, modifier = Modifier.clickable { menu = false; quickNav = true })
        ListItem({ Text("Present") }, supportingContent = { Text("Full screen with the laser pointer") }, leadingContent = { Ic(R.drawable.nw_tool_pointer) },
            modifier = Modifier.clickable { menu = false; present = tool; minimal = true; panel = false; tool = "laser" })
        ListItem({ Text("Copy note link") }, supportingContent = { Text("ink://open link that opens this note from anywhere") }, leadingContent = { Ic(R.drawable.nw_copy) },
            modifier = Modifier.clickable { menu = false; (ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("Ink link", DeepLink.url(ref))) })
        ListItem({ Text("Search") }, supportingContent = { Text("Find text in this note's handwriting and typed text") }, leadingContent = { Ic(R.drawable.nw_search) },
            modifier = Modifier.clickable { menu = false; searchOpen = true })
        ListItem({ Text(if (split == null) "Split view" else "Change split note") }, supportingContent = { Text("Open a second note beside this one") }, leadingContent = { Ic(R.drawable.nw_grid_view) },
            modifier = Modifier.clickable { menu = false; splitPick = true })
        ListItem({ Text("Listen to summary") }, supportingContent = { Text("A 2–4 minute spoken revision of this note") }, leadingContent = { Ic(R.drawable.nw_play) },
            modifier = Modifier.clickable { menu = false; podcast = true })
        ListItem({ Text("Transcription") }, supportingContent = { Text("What the laptop read from this page") }, leadingContent = { Ic(R.drawable.nw_ocr) },
            modifier = Modifier.clickable { menu = false; transcript = "Loading…"
                scope.launch { transcript = withContext(Dispatchers.IO) { try { Api(prefs.server).json("GET", "api/transcript?" + Api(prefs.server).q(ref.folder, ref.name)).split("---").last().trim().ifEmpty { "Not transcribed yet — it runs ~20 s after you stop writing." } } catch (_: Exception) { "Laptop unreachable." } } } })
        ListItem({ Text("Flashcards") }, supportingContent = { Text("Revise 10 Q/A cards made from this note") }, leadingContent = { Ic(R.drawable.nw_ocr) },
            modifier = Modifier.clickable { menu = false; flashcards = true })
        ListItem({ Text("Move to folder…") }, leadingContent = { Ic(R.drawable.nw_folder_outline) }, modifier = Modifier.clickable { menu = false; editorMoving = true })
        ListItem({ Text("Version history") }, supportingContent = { Text("Snapshots kept on the laptop, every 10 min of editing") }, leadingContent = { Ic(R.drawable.nw_refresh) },
            modifier = Modifier.clickable { menu = false; versions = true })
        if (canvas.hasTapes) ListItem({ Text("Reveal / cover all tapes") }, supportingContent = { Text("Revision: peel every tape open, or hide them all again") }, leadingContent = { Ic(R.drawable.nw_tool_tape) },
            modifier = Modifier.clickable { menu = false; Wave28.tapeToast(ctx, canvas.toggleAllTapes()) })
        ListItem({ Text("Set note cover") }, supportingContent = { Text("Image shown on the home grid instead of page 1") }, leadingContent = { Ic(R.drawable.nw_tool_image) },
            modifier = Modifier.clickable { menu = false; pickCover.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) })
        ListItem({ Text("Insert video") }, supportingContent = { Text("Plays in place on the page (up to 200 MB)") }, leadingContent = { Ic(R.drawable.nw_tool_image) },
            modifier = Modifier.clickable { menu = false; pickVideo.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) })
        ListItem({ Text("Add page") }, leadingContent = { Ic(R.drawable.nw_add_page) }, modifier = Modifier.clickable { menu = false; PageDlg.open = "add" })
        if (!Clipboard.isEmpty) ListItem({ Text("Paste") }, leadingContent = { Ic(R.drawable.nw_copy) }, modifier = Modifier.clickable { menu = false; canvas.pasteClipboard() })
        if (canvas.doc.elements.any { it.lock }) ListItem({ Text("Unlock all on this page") }, leadingContent = { Ic(R.drawable.nw_lock_slash) },
            modifier = Modifier.clickable { menu = false; canvas.unlockPage(canvas.currentPage()) })
        ListItem({ Text(if (canvas.doc.invMedia) "Invert media: on" else "Invert media: off") }, supportingContent = { Text("Flip images and PDF pages for dark paper") },
            leadingContent = { Ic(R.drawable.nw_template) }, modifier = Modifier.clickable { menu = false; canvas.doc.invMedia = !canvas.doc.invMedia; canvas.onChanged?.invoke(); canvas.refreshPaper(); canvas.invalidate() })
        if (canvas.doc.pdf) ListItem({ Text(if (canvas.doc.tpl.dark) "Light PDF pages" else "Dark PDF pages") }, supportingContent = { Text("Invert the PDF so it reads white-on-black") },
            leadingContent = { Ic(R.drawable.nw_template) }, modifier = Modifier.clickable {
                menu = false
                val dark = !canvas.doc.tpl.dark
                canvas.doc.tpl = canvas.doc.tpl.copy(bg = if (dark) "#000000" else "#ffffff"); canvas.onChanged?.invoke(); canvas.refreshPaper()
                if (prefs.penColour in listOf("#f2f2f2", "#000000")) { prefs.penColour = if (dark) "#f2f2f2" else "#000000"; opts++ }
            })
        if (!canvas.doc.pdf) ListItem({ Text("Save as template") }, supportingContent = { Text("This page becomes a fixed background you can reuse") }, leadingContent = { Ic(R.drawable.nw_template) },
            modifier = Modifier.clickable { menu = false; savingTpl = true })
        if (!canvas.doc.pdf) ListItem({ Text("Change template") }, leadingContent = { Ic(R.drawable.nw_template) }, modifier = Modifier.clickable { menu = false; tplSheet = true })
        CanvasContextRows { menu = false }
        ListItem({ Text("Settings") }, leadingContent = { Ic(R.drawable.nw_gear) }, modifier = Modifier.clickable { menu = false; onSettings() })
        ListItem({ Text("Delete note", color = cs.error) }, leadingContent = { Ic(R.drawable.nw_trash, tint = cs.error) }, modifier = Modifier.clickable { menu = false; deleting = true })
        Spacer(Modifier.height(24.dp))
        }
    }
    if (savingSticker) AskName("Save selection as sticker", "", { n -> if (n in Stickers.names(ctx)) "A sticker with that name exists" else null }) { n ->
        savingSticker = false
        if (n != null) GlassToast.makeText(ctx, if (canvas.saveSelectionAsSticker(n)) "Saved sticker \"$n\"" else "Couldn't save sticker", android.widget.Toast.LENGTH_SHORT).show()
    }
    if (stickerSheet) StickerSheet(onDismiss = { stickerSheet = false }) { n ->
        stickerSheet = false
        Stickers.load(ctx, n, store.assets(ref))?.let { (st, els) ->
            canvas.pasteData(st, els)
            if (els.any { it.file != null }) { store.meta(ref)?.let { it.assetsDirty = true }; store.save() }
        }
    }
    if (savingTpl) AskName("Save page as template", "", { n -> if (n in CustomTemplates.names(ctx)) "A template with that name exists" else null }) { n ->
        savingTpl = false
        if (n != null) {
            CustomTemplates.save(ctx, n, canvas.doc.tpl, canvas.templateLayer(canvas.currentPage()))
            GlassToast.makeText(ctx, "Saved template \"$n\" — pick it under Change template", android.widget.Toast.LENGTH_LONG).show()
        }
    }
    PageDialogsHost(canvas, store, ref, prefs, tplSheet, { tplSheet = false }) { opts++ }
    if (editorMoving) FolderPicker(store, "Move \"${ref.name}\" to", allowTop = true) { dest ->
        editorMoving = false
        if (dest != null && dest != ref.folder) {
            if (store.meta(NoteRef(dest, ref.name))?.deleted == false) GlassToast.makeText(ctx, "A note with that name is already in $dest", android.widget.Toast.LENGTH_LONG).show()
            else { saveJob?.cancel(); store.write(ref, canvas.doc); val nr = store.rename(ref, ref.name, dest); InkApp.syncSoon(ctx); onRename(nr) }
        }
    }
    if (renaming) AskName("Rename", ref.name, { null }) { n ->
        renaming = false
        if (n != null && n != ref.name) { saveJob?.cancel(); store.write(ref, canvas.doc); val nr = store.rename(ref, Wave27.unique(store, ref.folder, n)); InkApp.syncSoon(ctx); onRename(nr) }
    }
    if (deleting) LaunchedEffect(Unit) { deleting = false; PendingDelete.defer(ctx, store, listOf(ref)); onClose() }   // undoable: do it + Undo toast, no confirm dialog
    if (pagesSheet) PagesSheet(canvas, pageInfo.first, ref, prefs, store, onDismiss = { pagesSheet = false })
    if (goToPage) GoToPageDialog(pageInfo.first, pageInfo.second, onDismiss = { goToPage = false }, onJump = { canvas.goPage(it) }) { p -> goToPage = false; canvas.goPage(p) }
    exporting?.let { kind -> ExportDialog(kind, canvas.doc.pages, pageInfo.first, onDismiss = { exporting = null }, thumb = { p, w -> canvas.renderPage(p, w, true) }) { k, withBg, pages ->
        exporting = null
        when (k) {
            "Share" -> shareImage(ctx, canvas, ref, withBg, pages)
            "Notewise" -> exportNativeArchive(ctx, canvas, store, ref)
            "Export SVG" -> exportSvg(ctx, canvas, store, ref, withBg, pages)
            "Export HTML" -> exportHtml(ctx, canvas, store, ref, withBg, pages)
            "Export Markdown" -> exportMarkdown(ctx, canvas, ref, pages)
            else -> exportPdf(ctx, canvas, ref, withBg, pages)
        }
    } }
    Wave23.ToolboxDialog(prefs)
    if (linking) LinkDialog(store.liveNotes().sortedBy { it.path }, ref, canvas.doc.pages, onDismiss = { linking = false }) { l -> linking = false; canvas.setSelectionLink(l.ifEmpty { null }); linkVer++ }
    formulaFor?.let { old ->
        FormulaDialog(old.tex ?: "", onDone = { formulaFor = null }) { tex ->
            formulaFor = null
            scope.launch {
                val el = withContext(Dispatchers.IO) { renderFormula(store, ref, prefs, canvas.doc.tpl.dark, tex) }
                if (el == null) { GlassToast.makeText(ctx, "Laptop unreachable or can't typeset that", android.widget.Toast.LENGTH_LONG).show(); return@launch }
                if (old.tex != null) canvas.updateElement(old.copy(file = el.file, tex = tex, h = old.w * el.h / el.w))
                else { val ctr = canvas.visibleCenter(); val e2 = el.copy(x = (ctr[0] - el.w / 2).coerceIn(0f, PAGE_W - el.w), y = ctr[1] - el.h / 2); canvas.addElement(e2); canvas.select(e2) }
            }
        }
    }
    if (layersOpen) LayersSheet(canvas) { layersOpen = false }
    cropFor?.let { el -> el.file?.let { f -> CropDialog(File(store.assets(ref), f), el.w / el.h) { clip -> cropFor = null; if (clip != null) canvas.updateElement(el.copy(clip = clip)) } } }
    if (askAngle) NwAngleDialog(canvas.selectionAngle ?: 0f, { canvas.setSelectionAngle(it) }) { askAngle = false }
    magic?.let { r -> MagicSheet(store, prefs, ref, r, onBeforeAsk = { saveJob?.cancel(); store.write(ref, canvas.doc.toJson().toString()) }) { magic = null } }
    if (versions) VersionsSheet(prefs, ref, onBeforeRestore = { saveJob?.cancel(); store.write(ref, canvas.doc.toJson().toString()) },
        onRestored = { scope.launch { withContext(Dispatchers.IO) { Sync.run(ctx, store) }; canvas.reloadKeepingView(store.load(ref), store.pdfFile(ref).takeIf { it.exists() }) } }) { versions = false }
    if (recSheet) RecordingsSheet(canvas, store, ref, prefs, player, playingRec, isPlaying, playPos, playSpeed = playSpeed, onSpeedChange = { playSpeed = it; prefs.playSpeed = it },
        onNewRecording = {
            recSheet = false
            if (android.content.pm.PackageManager.PERMISSION_GRANTED == ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)) startRecording()
            else askMic.launch(android.Manifest.permission.RECORD_AUDIO)
        }, onDismiss = { recSheet = false })
    transcript?.let { t -> ModalBottomSheet({ transcript = null }) {
        Column(Modifier.padding(horizontal = 24.dp).verticalScroll(rememberScrollState())) {
            Text("Transcription", style = MaterialTheme.typography.titleLarge); Spacer(Modifier.height(12.dp))
            Text(t, style = MaterialTheme.typography.bodyLarge); Spacer(Modifier.height(32.dp))
        }
    } }
    if (flashcards) FlashcardScreen(store, prefs, ref) { flashcards = false }
    textAsk?.let { (x, y, type) ->
        val editing = element?.takeIf { it.type in setOf("text", "sticky") }
        TextDialog(editing?.text ?: "", if (type == "sticky") "Sticky note" else "Text", onDismiss = { textAsk = null }, rich = true, initialSpans = editing?.spans) { txt, sp ->
            textAsk = null
            if (txt.isBlank()) { if (editing != null) canvas.deleteSelectedElement(); return@TextDialog }
            val base = editing?.copy(text = txt, spans = sp) ?: Element(type = type, x = x, y = y, w = if (type == "sticky") 360f else 560f, h = 60f, text = txt,
                size = if (type == "sticky") 26f else 30f, bg = if (type == "sticky") "#fde68a" else null, spans = sp).withTextDefaults(prefs)
            val el = base.copy(h = canvas.measuredHeight(base))
            if (editing != null) canvas.updateElement(el) else { canvas.addElement(el); canvas.select(el) }
        }
    }
    convertAsk?.let { t ->
        TextDialog(t, "Convert to text", onDismiss = { convertAsk = null }) { txt, _ -> convertAsk = null; canvas.replaceSelectionWithText(txt) }
    }
    tableCellAsk?.let { (elId, r, c) ->
        val el = canvas.doc.elements.find { it.id == elId }?.takeIf { it.tbl != null }
        if (el == null) tableCellAsk = null
        else TextDialog(Table.cellText(el.tbl!!, r, c), "Cell", onDismiss = { tableCellAsk = null }) { txt, _ ->
            tableCellAsk = null; canvas.updateElement(el.copy(tbl = Table.setCellText(el.tbl!!, r, c, txt)))
        }
    }
}

// ---------------------------------------------------------------------------- split view
/** Second, independent note pane. Same load/save/sync calls as EditorScreen; tool comes from the primary toolbar
 *  (pen settings live in prefs, so they are shared already). ponytail: no toolbar, elements needing dialogs (text, image, table cell) are inert here. */
@Composable
fun SplitPane(store: Store, prefs: Prefs, ref: NoteRef, tool: String, modifier: Modifier, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val canvas = remember(ref.id) { NoteCanvas(ctx, prefs) }
    LaunchedEffect(tool) { canvas.tool = tool }
    DisposableEffect(ref.id) {
        var saveJob: kotlinx.coroutines.Job? = null
        fun persistNow(json: String) { store.write(ref, json); prefs.setPos(ref.id, canvas.scrollWorldY); InkApp.syncSoon(ctx) }
        fun saveSoon() {
            saveJob?.cancel()
            saveJob = scope.launch {
                delay(500)
                val json = canvas.doc.toJson().toString()
                withContext(Dispatchers.IO) { persistNow(json) }
            }
        }
        canvas.surround = cs.surfaceContainerLowest.toArgb()
        canvas.assetsDir = store.assets(ref)
        canvas.onChanged = {
            saveSoon()
            Handwriting.scheduleOcr(scope, canvas) { page, entries ->
                canvas.doc.ocr = (canvas.doc.ocr.filterNot { it.page == page } + entries).toMutableList()
                saveSoon()
            }
        }
        canvas.load(store.load(ref), store.pdfFile(ref).takeIf { it.exists() }, prefs.pos(ref.id))
        onDispose {
            saveJob?.cancel()
            if (store.meta(ref)?.deleted == false) { persistNow(canvas.doc.toJson().toString()); store.thumbFile(ref).delete() }
            store.changed()
        }
    }
    Box(modifier) {
        AndroidView({ canvas }, Modifier.fillMaxSize())
        GlassSurface(Modifier.align(Alignment.TopEnd).padding(8.dp), CircleShape) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(ref.name, Modifier.padding(start = 14.dp).widthIn(max = 160.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(onClose, Modifier.size(36.dp)) { Ic(R.drawable.nw_cross, 18.dp) }
            }
        }
    }
}

/** Floating-selection-toolbar pref, kept here (not in Prefs) so it stays out of Sync.kt. */
fun floatingSelBar(c: android.content.Context) = c.getSharedPreferences("ink", android.content.Context.MODE_PRIVATE).getBoolean("floatSelBar", true)

@Composable
// Notewise view_canvas_navigation_bar / action_bar: 44 dp opaque pill, hairline outline, no shadow — ink never shows through
fun Bar(scroll: Boolean = false, content: @Composable RowScope.() -> Unit) = Surface(Modifier.glass(RoundedCornerShape(22.dp), tint = MaterialTheme.colorScheme.surfaceContainer, alpha = 0.90f), shape = RoundedCornerShape(22.dp), color = Color.Transparent) {   // glass, tinted variant (Haze can't see the canvas)
    Row(Modifier.heightIn(min = 44.dp).padding(horizontal = 2.dp).then(if (scroll) Modifier.horizontalScroll(rememberScrollState()) else Modifier), verticalAlignment = Alignment.CenterVertically, content = content)
}

@Composable
fun ToolBtn(icon: Int, on: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val view = androidx.compose.ui.platform.LocalView.current
    val src = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val base = LocalContentColor.current
    val bg by androidx.compose.animation.animateColorAsState(if (on) cs.secondaryContainer else Color.Transparent, Motion.std(), label = "tbBg")
    val fg by androidx.compose.animation.animateColorAsState(when { !enabled -> base.copy(alpha = 0.38f); on -> cs.onSecondaryContainer; else -> base }, Motion.std(), label = "tbFg")
    Box(Modifier.size(40.dp).pressScale(src).clip(CircleShape).background(bg)
        .clickable(src, ripple(), enabled = enabled, role = androidx.compose.ui.semantics.Role.Button) { Haptics.tick(view); onClick() },
        contentAlignment = Alignment.Center) { Ic(icon, 22.dp, tint = fg) }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun Swatch(c: String, on: Boolean, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) = Box(
    Modifier.padding(horizontal = 4.dp).size(26.dp).clip(CircleShape).background(Color(parseColour(c)))
        .border(if (on) 3.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape)
        .combinedClickable(onLongClick = onLongClick, onClick = onClick),
)


// thickness samples are drawn in the tool's current ink colour, as in Notewise (grey only for the eraser)
@Composable private fun Thick(i: Int, on: Boolean, colour: String? = null, onClick: () -> Unit) = Box(
    Modifier.size(width = 40.dp, height = 36.dp).clip(RoundedCornerShape(12.dp)).background(if (on) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent).clickable(onClick = onClick),
    contentAlignment = Alignment.Center,
) {
    val c = colour?.let { Color(parseColour(it)) } ?: MaterialTheme.colorScheme.onSurface
    Box(Modifier.width(26.dp).height(listOf(3, 5, 8)[i].dp).clip(RoundedCornerShape(3.dp)).background(c)
        .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(3.dp)))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ToolPanel(tool: String, prefs: Prefs, modifier: Modifier, onClose: () -> Unit, onClear: () -> Unit, onEyedrop: () -> Unit = {}) {
    val cs = MaterialTheme.colorScheme
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick
    Surface(modifier.width(400.dp), shape = RoundedCornerShape(28.dp), color = Color.Transparent, contentColor = cs.onSurface, shadowElevation = 6.dp) {   // glass, tinted variant
        Column(Modifier.glass(RoundedCornerShape(28.dp), tint = cs.surfaceContainerHigh, alpha = GlassStyle.POPUP_ALPHA).padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(when (tool) { "pen" -> "Pen"; "hl" -> "Highlighter"; else -> "Eraser" }, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                IconButton(onClose) { Ic(R.drawable.nw_cross) }
            }
            if (tool != "eraser") StrokePreview(tool, prefs, tick)
            if (tool == "pen") {
                GlassTabs(listOf("natural" to "Natural", "ball" to "Ball", "cal" to "Callig.", "pencil" to "Pencil", "oil" to "Oil").map { (k, l) -> GlassTab(k, l) }, prefs.penKind, { prefs.penKind = it; tick++ }, Modifier.padding(top = 8.dp), fill = true)
                SliderRow("Thickness", prefs.penSize.toFloat(), 1f..10f) { prefs.penSize = it.toInt(); tick++ }
                if (prefs.penKind == "natural") ChoiceRow("Pressure curve", listOf("0" to "Soft", "1" to "Linear", "2" to "Firm"), prefs.pressCurve.toString()) { prefs.pressCurve = it.toInt(); tick++ }
                SliderRow("Stabilisation", prefs.stabLevel.toFloat(), 0f..10f) { prefs.stabLevel = it.toInt(); tick++ }
                PenWave18Rows(prefs) { tick++ }
                SwitchRow("Pen sound", "Soft scratch while writing, louder when you write faster", prefs.penSound) { prefs.penSound = it; tick++ }
                SwitchRow("Hold to draw shape", "Hold the pen still at the end of a stroke: line, ellipse, rectangle, triangle", prefs.holdShape) { prefs.holdShape = it; tick++ }
                SwitchRow("Volume keys turn pages", "Volume up = previous page, down = next, while a note is open", prefs.volumeKeysTurnPages) { prefs.volumeKeysTurnPages = it; tick++ }
                SwitchRow("Scribble to erase", "Scribble over ink to erase it", prefs.scribbleErase) { prefs.scribbleErase = it; tick++ }
                SwitchRow("Xiaomi pen prediction", "On-device latency prediction from the pen engine (Xiaomi/HyperOS tablets only; degrades automatically elsewhere)", prefs.xiaomiPrediction) { prefs.xiaomiPrediction = it; tick++ }
            }
            if (tool == "hl") {
                SliderRow("Thickness", prefs.hlSize.toFloat(), 6f..40f) { prefs.hlSize = it.toInt(); tick++ }
                Wave26.OpacityRow("Opacity", prefs.hlColour, prefs.hlOpacity) { prefs.hlOpacity = it; tick++ }
                HlBlendPicker { tick++ }
                Text("On PDF text", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
                Text("Start on a word and drag: snaps to the lines like selecting text", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                GlassTabs(listOf("highlight" to "Highlight", "underline" to "Underline", "strike" to "Strike", "off" to "Freehand").map { (k, l) -> GlassTab(k, l) }, prefs.hlSnap, { prefs.hlSnap = it; tick++ }, Modifier.padding(top = 8.dp), fill = true)
            }
            if (tool == "eraser") {
                SliderRow("Size", prefs.eraserSize.toFloat(), 2f..60f) { prefs.eraserSize = it.toInt(); tick++ }
                SwitchRow("Switch back after erasing", "Return to the previous tool when the eraser lifts", prefs.eraserBack) { prefs.eraserBack = it; tick++ }
                SwitchRow("Erase entire object", "Off: the eraser cuts through strokes instead of removing them whole", prefs.eraseWhole) { prefs.eraseWhole = it; tick++ }
                Text("Erase the following", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp, bottom = 8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("pen" to "Pen", "hl" to "Highlighter", "shape" to "Shapes", "image" to "Images", "text" to "Text", "tape" to "Tape").forEach { (k, l) ->
                        val kinds = prefs.eraseKinds
                        FilterChip(k in kinds, { prefs.eraseKinds = if (k in kinds) kinds - k else kinds + k; tick++ }, label = { Text(l) })
                    }
                }
                Text("The stylus eraser end or side button erases with any tool.", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                FilledTonalButton(onClear, Modifier.fillMaxWidth()) { Text("Clear current page") }
            } else {
                Text("Colour", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp, bottom = 8.dp))
                Row {
                    listOf("#f2f2f2", "#000000", "#e5332a", "#5ecaf9", "#5ece3c", "#f6ca45", "#ed8443", "#891af5", "#0209c9").forEach { c ->
                        Swatch(c, (if (tool == "pen") prefs.penColour else prefs.hlColour) == c) { if (tool == "pen") prefs.penColour = c else prefs.hlColour = c; tick++ }
                    }
                }
                var picking by remember { mutableStateOf(false) }
                val cur = if (tool == "pen") prefs.penColour else prefs.hlColour
                FlowRow(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    prefs.palette.forEach { c ->
                        Swatch(c, cur == c, onLongClick = { prefs.palette = prefs.palette - c; tick++ }) { if (tool == "pen") prefs.penColour = c else prefs.hlColour = c; tick++ }
                    }
                    if (prefs.palette.size < 1000) Box(Modifier.padding(horizontal = 4.dp).size(26.dp).clip(CircleShape)
                        .border(1.dp, cs.outline, CircleShape).clickable { picking = true }, contentAlignment = Alignment.Center) { Text("+", color = cs.onSurfaceVariant) }
                }
                TextButton(onEyedrop) { Text("Eyedropper: pick from page") }
                Text("Tap + to save a colour; long-press a saved one to delete it.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                if (picking) ColourPicker(cur, { picking = false }) { c ->
                    if (c !in prefs.palette) prefs.palette = (prefs.palette + c).takeLast(1000)
                    if (tool == "pen") prefs.penColour = c else prefs.hlColour = c; tick++; picking = false }
            }
        }
    }
}

/** Slider that shows live but commits one updateElement (one undo step) when the drag ends. */
@Composable
private fun ImageStyleSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onCommit: (Float) -> Unit) {
    var v by remember(value) { mutableFloatStateOf(value) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
        Text("${v.toInt()}", style = MaterialTheme.typography.labelLarge)
    }
    Slider(v, { v = it }, valueRange = range, onValueChangeFinished = { onCommit(v) })
}

@Composable
fun SliderRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    var v by remember { mutableFloatStateOf(value) }
    Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        Text("${v.toInt()}", style = MaterialTheme.typography.labelLarge)
    }
    Slider(v, { v = it; onChange(it) }, valueRange = range, steps = (range.endInclusive - range.start).toInt() - 1)
}

@Composable
fun SwitchRow(title: String, sub: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    var v by remember { mutableStateOf(checked) }
    ListItem({ Text(title) }, supportingContent = sub?.let { { Text(it) } }, trailingContent = { Switch(v, { v = it; onChange(it) }) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent), modifier = Modifier.clickable { v = !v; onChange(v) })
}

// ---------------------------------------------------------------------------- recordings
private fun mmss(ms: Int) = "%d:%02d".format(ms / 60000, (ms / 1000) % 60)

// Notewise's playback-speed steps (as.a / a30.ve): 0.5x .. 2.0x, default 1.0x.
private val SPEEDS = listOf(0.5f to "0.5x", 0.75f to "0.75x", 1f to "1.0x", 1.25f to "1.25x", 1.5f to "1.5x", 2f to "2.0x")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordingsSheet(canvas: NoteCanvas, store: Store, ref: NoteRef, prefs: Prefs, player: MutableState<MediaPlayer?>, playingRec: MutableState<Recording?>,
                     isPlaying: MutableState<Boolean>, playPos: MutableState<Int>, playSpeed: Float, onSpeedChange: (Float) -> Unit,
                     onNewRecording: () -> Unit, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var rev by remember { mutableIntStateOf(0) }         // bumped after a rename, to re-show the new name
    var renamingRec by remember { mutableStateOf<Recording?>(null) }
    var clipping by remember { mutableStateOf<Recording?>(null) }
    clipping?.let { rec -> ClipDialog(canvas, rec, playingRec, player, { clipping = null }) { rev++ } }
    val transcribing = remember { mutableStateMapOf<String, Boolean>() }    // rec.file -> in flight
    val transcribeError = remember { mutableStateMapOf<String, String>() }
    // Wave 3 audio transcription (Notewise j00.u.m): POST /api/transcribe, Gemini on the laptop's Vertex tier
    fun transcribe(rec: Recording) {
        transcribing[rec.file] = true; transcribeError.remove(rec.file)
        scope.launch {
            withContext(Dispatchers.IO) { Sync.run(ctx, store) }   // the .m4a must have reached the laptop first
            try {
                val body = org.json.JSONObject().put("f", ref.folder).put("n", ref.name).put("file", rec.file)
                val segsJson = withContext(Dispatchers.IO) { org.json.JSONObject(Api(prefs.server).slow("api/transcribe", body)) }.getJSONArray("segments")
                val segs = List(segsJson.length()) { i -> TranscriptSegment.from(segsJson.getJSONObject(i)) }
                val idx = canvas.doc.recordings.indexOfFirst { it.file == rec.file }
                if (idx >= 0) {
                    canvas.doc.recordings[idx] = canvas.doc.recordings[idx].copy(transcript = segs)
                    canvas.onChanged?.invoke(); rev++
                    if (playingRec.value?.file == rec.file) playingRec.value = canvas.doc.recordings[idx]
                }
            } catch (e: Exception) {
                transcribeError[rec.file] = if (e is Api.HttpError) e.message?.substringAfter(": ")
                    ?.let { m -> runCatching { org.json.JSONObject(m).optString("error", m) }.getOrDefault(m) } ?: "Transcription failed."
                else "Laptop unreachable — transcription runs there."
            }
            transcribing[rec.file] = false
        }
    }
    fun applySpeed(mp: MediaPlayer, speed: Float) {
        val wasPlaying = mp.isPlaying
        try { mp.playbackParams = mp.playbackParams.setSpeed(speed) } catch (_: Exception) { }
        if (!wasPlaying) try { mp.pause() } catch (_: Exception) { }   // setSpeed() auto-resumes a paused player
    }
    fun load(rec: Recording) {
        player.value?.release()
        val mp = MediaPlayer().apply {
            setDataSource(File(store.assets(ref), rec.file).path)
            setOnCompletionListener { isPlaying.value = false; playPos.value = 0 }
            prepare(); if (rec.clipS > 0) seekTo(rec.clipS)
            try { playbackParams = playbackParams.setSpeed(playSpeed) } catch (_: Exception) { }
        }
        player.value = mp; playingRec.value = rec; playPos.value = 0; isPlaying.value = false
    }
    ModalBottomSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp)) {
            Text("Recordings", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            FilledTonalButton(onNewRecording, Modifier.fillMaxWidth()) { Ic(R.drawable.nw_mic, 18.dp); Spacer(Modifier.width(8.dp)); Text("New recording") }
            Spacer(Modifier.height(8.dp))
        }
        if (canvas.doc.recordings.isEmpty()) Text("No recordings yet.", color = cs.onSurfaceVariant, modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp))
        LazyColumn(Modifier.heightIn(max = 460.dp)) {
            items(canvas.doc.recordings, key = { "${it.file}:$rev" }) { rec ->
                val active = playingRec.value?.file == rec.file
                Column(Modifier.padding(horizontal = 24.dp, vertical = 4.dp)) {
                    ListItem({ Text(rec.name) }, supportingContent = { Text(mmss(rec.durMs.toInt())) },
                        leadingContent = { IconButton({
                            if (active) { isPlaying.value = !isPlaying.value; if (isPlaying.value) player.value?.start() else player.value?.pause() }
                            else { load(rec); isPlaying.value = true; player.value?.start() }
                        }) { Ic(if (active && isPlaying.value) R.drawable.nw_pause else R.drawable.nw_play) } },
                        trailingContent = {
                            Box {
                                var menu by remember { mutableStateOf(false) }
                                IconButton({ menu = true }) { Ic(R.drawable.nw_three_dot_more, 18.dp) }
                                DropdownMenu(menu, { menu = false }) {
                                    DropdownMenuItem({ Text("Rename") }, { renamingRec = rec; menu = false }, leadingIcon = { Ic(R.drawable.nw_edit) })
                                    RecordingMenuExtras(canvas, rec, { menu = false }, { rev++ }) { clipping = it }
                                    DropdownMenuItem({ Text(if (transcribing[rec.file] == true) "Transcribing…" else "Transcribe") },
                                        { transcribe(rec); menu = false }, enabled = transcribing[rec.file] != true, leadingIcon = { Ic(R.drawable.nw_tool_text) })
                                }
                            }
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent))
                    if (active) {
                        val total = rec.durMs.toInt().coerceAtLeast(1)
                        val pos = playPos.value.coerceIn(0, total)
                        // strokes written during this recording, placed along the timeline by when they started;
                        // audioPos() maps a wall-clock stroke time into the (pause-trimmed) audio file's own timeline
                        val dots = canvas.doc.strokes.mapNotNull { s ->
                            val ts = s.ts ?: return@mapNotNull null
                            if (ts !in rec.start..rec.wallEnd) return@mapNotNull null
                            (rec.audioPos(ts).toFloat() / total).takeIf { it in 0f..1f }
                        }
                        BoxWithConstraints(Modifier.fillMaxWidth().height(40.dp)) {
                            val wave = remember(rec.file) { loadWave(File(store.assets(ref), rec.file)) }
                            if (wave != null) SeekWaveform(wave, pos.toFloat() / total, cs.primary, cs.onSurfaceVariant.copy(alpha = 0.4f),
                                { f -> val np = (f * total).toInt(); playPos.value = np; player.value?.seekTo(np) }, Modifier.fillMaxWidth().height(32.dp).align(Alignment.Center))
                            else Slider(pos.toFloat(), { v -> playPos.value = v.toInt(); player.value?.seekTo(v.toInt()) },
                                valueRange = 0f..total.toFloat(), modifier = Modifier.fillMaxWidth().align(Alignment.Center))
                            dots.forEach { f -> Box(Modifier.align(Alignment.BottomStart).offset(x = maxWidth * f - 3.dp).size(6.dp).clip(CircleShape).background(cs.primary)) }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            TextButton({ val np = (pos - 10000).coerceAtLeast(0); playPos.value = np; player.value?.seekTo(np) }) { Text("-10s") }
                            IconButton({ isPlaying.value = !isPlaying.value; if (isPlaying.value) player.value?.start() else player.value?.pause() }) {
                                Ic(if (isPlaying.value) R.drawable.nw_pause else R.drawable.nw_play)
                            }
                            TextButton({ val np = (pos + 10000).coerceAtMost(total); playPos.value = np; player.value?.seekTo(np) }) { Text("+10s") }
                            Spacer(Modifier.weight(1f))
                            TextButton({   // cycle 0.5x..2.0x, as Notewise's AudioPlaybackSpeedButton
                                val i = SPEEDS.indexOfFirst { it.first == playSpeed }.let { if (it < 0) 2 else it }
                                val next = SPEEDS[(i + 1) % SPEEDS.size].first
                                onSpeedChange(next); player.value?.let { applySpeed(it, next) }
                            }) { Text(SPEEDS.firstOrNull { it.first == playSpeed }?.second ?: "1.0x") }
                            Text("${mmss(pos)} / ${mmss(total)}", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                        }
                        if (transcribing[rec.file] == true) Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(16.dp)); Spacer(Modifier.width(8.dp))
                            Text("Transcription in progress…", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                        }
                        transcribeError[rec.file]?.let { Text(it, color = cs.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp)) }
                        rec.transcript?.let { segs ->
                            if (segs.isEmpty()) Text("No speech detected", color = cs.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                            else Column(Modifier.padding(top = 8.dp).heightIn(max = 200.dp).verticalScroll(rememberScrollState())) {
                                segs.forEach { seg ->
                                    // current segment while playing (Wave 3 transcript follow, Notewise j00.u.m)
                                    val current = isPlaying.value && pos >= (seg.startS * 1000).toInt() && pos < (seg.endS * 1000).toInt()
                                    Text(seg.text, style = MaterialTheme.typography.bodySmall, color = if (current) cs.onPrimaryContainer else cs.onSurfaceVariant,
                                        modifier = Modifier.fillMaxWidth()
                                            .background(if (current) cs.primaryContainer else Color.Transparent, RoundedCornerShape(6.dp))
                                            .clickable {
                                                val np = (seg.startS * 1000).toInt(); playPos.value = np; player.value?.seekTo(np)
                                                isPlaying.value = true; player.value?.start()
                                            }.padding(horizontal = 6.dp, vertical = 5.dp))
                                }
                            }
                        }
                    }
                }
                HorizontalDivider()
            }
        }
        Spacer(Modifier.height(24.dp))
    }
    renamingRec?.let { rec -> AskRecordingName(rec.name) { name -> renamingRec = null
        if (name != null) {
            val idx = canvas.doc.recordings.indexOfFirst { it.file == rec.file }
            if (idx >= 0) { canvas.doc.recordings[idx] = rec.copy(name = name); canvas.onChanged?.invoke(); rev++
                if (playingRec.value?.file == rec.file) playingRec.value = canvas.doc.recordings[idx] }
        } } }
}

/** Rename dialog for a recording — Notewise `CanvasAudioRenameDialogFragment`, 100-char max like its other renames. */
@Composable
fun AskRecordingName(initial: String, onDone: (String?) -> Unit) {
    var v by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = { onDone(null) }, title = { Text("Rename recording") },
        text = { OutlinedTextField(v, { if (it.length <= 100) v = it }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton({ v.trim().let { if (it.isNotEmpty()) onDone(it) } }) { Text("Rename") } },
        dismissButton = { TextButton({ onDone(null) }) { Text("Cancel") } })
}

// ---------------------------------------------------------------------------- export
/** [pages] = 0-based page indices to render, in order; null = every page (the previous default). */
fun shareImage(ctx: android.content.Context, canvas: NoteCanvas, r: NoteRef, withBg: Boolean = true, pages: List<Int>? = null) {
    val sel = pages ?: (0 until canvas.doc.pages).toList()
    val w = shareWidth(sel.size); val ph = (w * PAGE_H / PAGE_W).toInt()
    val bmp = Bitmap.createBitmap(w, ph * sel.size, Bitmap.Config.ARGB_8888); val c = Canvas(bmp)
    sel.forEachIndexed { i, p -> c.drawBitmap(canvas.renderPage(p, w, withBg), 0f, (i * ph).toFloat(), Wave23.invertPaint) }
    val f = File(ctx.cacheDir, "share/${r.name}.png").apply { parentFile?.mkdirs() }
    f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    shareFile(ctx, f, "image/png", r.name)
}

/** [pages] = 0-based page indices to render, in order; null = every page (the previous default). */
fun exportPdf(ctx: android.content.Context, canvas: NoteCanvas, r: NoteRef, withBg: Boolean = true, pages: List<Int>? = null) {
    val sel = pages ?: (0 until canvas.doc.pages).toList()
    val pdf = android.graphics.pdf.PdfDocument()
    appendPdfPages(pdf, canvas, sel, withBg, 1, Wave23.invert)   // A4 at 72 dpi, print-friendly resolution
    val f = File(ctx.cacheDir, "share/${r.name}.pdf").apply { parentFile?.mkdirs() }
    f.outputStream().use { pdf.writeTo(it) }; pdf.close()
    shareFile(ctx, f, "application/pdf", r.name)
}

fun shareFile(ctx: android.content.Context, f: File, type: String, title: String) {
    val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), title))
}

/** Notewise cs.a: put an image straight on the clipboard (not a share sheet) — the FileProvider URI grants
 *  read access to whatever app pastes it, same as it does for shareFile's ACTION_SEND. */
fun copyImageToClipboard(ctx: android.content.Context, f: File, label: String) {
    val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
    ctx.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(android.content.ClipData.newUri(ctx.contentResolver, label, uri))
}

// ============================================================================ settings (SettingsHub.kt)
@Composable
fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(24.dp)
    Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 8.dp))
    Column(Modifier.fillMaxWidth().glassTile(shape).padding(vertical = 6.dp), content = content)
}

object BuildConfigCompat {
    fun version(ctx: android.content.Context) = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (_: Exception) { "" }
    fun code(ctx: android.content.Context) = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode } catch (_: Exception) { 0L }
}

/** Over-the-air updates from the laptop: server.py /api/version + /ink.apk (the same release build Telegram links to). */
object Updater {
    val available = mutableStateOf<String?>(null)     // newer versionName, when the laptop has one
    val progress = mutableStateOf<Float?>(null)       // download 0..1 while fetching
    fun check(ctx: android.content.Context) {
        try {
            val o = org.json.JSONObject(Api(Prefs(ctx).server).json("GET", "api/version"))
            available.value = if (o.optLong("versionCode") > BuildConfigCompat.code(ctx)) o.optString("versionName") else null
        } catch (_: Exception) { }
    }
    /** Download, then hand the file to Android's installer (it asks once to allow installs from Ink). */
    fun install(ctx: android.content.Context) {
        val f = java.io.File(ctx.cacheDir, "update/ink.apk").apply { parentFile?.mkdirs() }
        try {
            val c = java.net.URL(Net.preferred(Prefs(ctx).server) + "/ink.apk").openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 10000; c.readTimeout = 60000
            val total = c.contentLengthLong.coerceAtLeast(1)
            c.inputStream.use { i -> f.outputStream().use { o ->
                val buf = ByteArray(64 * 1024); var n: Int; var got = 0L
                while (i.read(buf).also { n = it } > 0) { o.write(buf, 0, n); got += n; progress.value = got.toFloat() / total }
            } }
        } catch (e: Exception) { progress.value = null; return }
        progress.value = null
        val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "home.sai.ink.files", f)
        ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** Same offer as the home banner, but on every screen (the editor included), so a new build shows up without leaving the note. */
@Composable
fun BoxScope.UpdatePill() {
    val v = Updater.available.value ?: return
    val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    Row(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 24.dp).shadow(12.dp, RoundedCornerShape(50), clip = false)
        .glass(RoundedCornerShape(50), tint = MaterialTheme.colorScheme.surfaceContainerHigh, alpha = GlassStyle.POPUP_ALPHA).padding(start = 18.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Ink $v ready")
        Spacer(Modifier.width(12.dp))
        val p = Updater.progress.value
        if (p != null) LinearProgressIndicator({ p }, Modifier.width(100.dp))
        else GlassButton({ scope.launch(Dispatchers.IO) { Updater.install(ctx) } }, primary = true) { Text("Update") }
    }
}

// ============================================================================ template sheet
private val PAPERS = listOf("#ffffff", "#f8f6ea", "#d5c6a7", "#dce3ed", "#2e2e2e", "#000000")
private val TEMPLATES = listOf("blank" to "Blank", "rule" to "Rule", "grid" to "Grid", "dot" to "Dot", "cornell" to "Cornell A", "cornellB" to "Cornell B",
    "legal" to "Legal", "engineering" to "Engineering", "music" to "Music", "hex" to "Hex grid", "guitar" to "Guitar tab",
    "calendar" to "Monthly calendar", "weekly" to "Weekly planner", "todo" to "Daily to-do", "timetable" to "Study timetable")

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun TemplateSheet(current: Tpl, onDismiss: () -> Unit, onApply: (Tpl, Boolean) -> Unit) {
    val cs = MaterialTheme.colorScheme
    var t by remember { mutableStateOf(current.copy(kind = if (current.kind == "pdf") "rule" else current.kind)) }
    var asDefault by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    var mine by remember { mutableStateOf(CustomTemplates.names(ctx)) }
    var mineMenu by remember { mutableStateOf<String?>(null) }
    var mineRename by remember { mutableStateOf<String?>(null) }
    mineRename?.let { old ->
        AskName("Rename template", old, { n -> if (n != old && n in mine) "A template with that name exists" else null }) { n ->
            mineRename = null
            if (n != null && n != old) { CustomTemplates.rename(ctx, old, n); mine = CustomTemplates.names(ctx) }
        }
    }
    ModalBottomSheet(onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp).verticalScroll(rememberScrollState())) {
            Text("Template", style = MaterialTheme.typography.titleLarge)
            Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally)) {
                PAPERS.forEach { c ->
                    Box(Modifier.size(44.dp).clip(CircleShape).background(Color(parseColour(c))).border(if (t.bg == c) 3.dp else 1.dp, if (t.bg == c) cs.primary else cs.outlineVariant, CircleShape)
                        .clickable { t = t.copy(bg = c) })
                }
            }
            SliderRow("Density", t.density.toFloat(), 3f..10f) { t = t.copy(density = it.toInt()) }
            SliderRow("Line width", t.lw.toFloat(), 1f..10f) { t = t.copy(lw = it.toInt()) }
            if (t.kind in DATED_KINDS) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ t = tplShift(t, -1) }) { Text("<") }
                Text(tplDateLabel(t), Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.titleSmall)
                TextButton({ t = tplShift(t, 1) }) { Text(">") }
            }
            LazyVerticalGrid(GridCells.Fixed(3), Modifier.padding(top = 8.dp).heightIn(max = 560.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                items(TEMPLATES) { (kind, label) ->
                    val on = t.kind == kind
                    Column(Modifier.clickable { t = t.copy(kind = kind, layer = "", date = if (kind in DATED_KINDS && t.date.isEmpty()) java.time.LocalDate.now().toString() else t.date) }, horizontalAlignment = Alignment.CenterHorizontally) {
                        TemplatePreview(t.copy(kind = kind), Modifier.fillMaxWidth().aspectRatio(1 / 1.414f).clip(RoundedCornerShape(12.dp))
                            .border(if (on) 3.dp else 1.dp, if (on) cs.primary else cs.outlineVariant, RoundedCornerShape(12.dp)))
                        Text(label, color = if (on) cs.primary else cs.onSurface, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
            if (mine.isNotEmpty()) {
                Text("My templates (long-press to rename or delete)", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(mine) { name ->
                        val loaded = remember(name) { CustomTemplates.load(ctx, name) }
                        val on = loaded != null && t.layer == loaded.layer
                        Box {
                            Column(Modifier.width(96.dp).combinedClickable(onClick = { loaded?.let { t = it } }, onLongClick = { mineMenu = name }), horizontalAlignment = Alignment.CenterHorizontally) {
                                TemplatePreview(loaded?.copy(layer = "") ?: t.copy(kind = "blank"), Modifier.fillMaxWidth().aspectRatio(1 / 1.414f).clip(RoundedCornerShape(12.dp))
                                    .border(if (on) 3.dp else 1.dp, if (on) cs.primary else cs.outlineVariant, RoundedCornerShape(12.dp)))
                                Text(name, color = if (on) cs.primary else cs.onSurface, style = MaterialTheme.typography.labelLarge, maxLines = 1, modifier = Modifier.padding(top = 6.dp))
                            }
                            DropdownMenu(mineMenu == name, { mineMenu = null }) {
                                DropdownMenuItem({ Text("Rename") }, { mineMenu = null; mineRename = name })
                                DropdownMenuItem({ Text("Delete", color = cs.error) }, { mineMenu = null; CustomTemplates.delete(ctx, name); mine = CustomTemplates.names(ctx) })
                            }
                        }
                    }
                }
            }
            TemplateImportButton { mine = CustomTemplates.names(ctx) }
            SwitchRow("Also use for new notes", null, asDefault) { asDefault = it }
            Button({ onApply(t, asDefault) }, Modifier.fillMaxWidth().padding(vertical = 16.dp)) { Text("Apply to this note") }
        }
    }
}

@Composable
fun TemplatePreview(t: Tpl, modifier: Modifier) {
    androidx.compose.foundation.Canvas(modifier) {
        val k = size.width / PAGE_W
        drawRect(Color(parseColour(t.bg)))
        val rule = Color(mix(parseColour(t.bg), if (t.dark) android.graphics.Color.WHITE else android.graphics.Color.BLACK, if (t.dark) 0.25f else 0.2f))
        val lw = maxOf(1f, t.lw / 4f)
        fun h(y: Float) = drawRect(rule, androidx.compose.ui.geometry.Offset(0f, y * k), androidx.compose.ui.geometry.Size(size.width, lw))
        fun v(x: Float, y0: Float = 0f, y1: Float = PAGE_H) = drawRect(rule, androidx.compose.ui.geometry.Offset(x * k, y0 * k), androidx.compose.ui.geometry.Size(lw, (y1 - y0) * k))
        val g = t.gap
        when (t.kind) {
            "rule", "cornell", "cornellB", "legal" -> { var y = g; while (y < PAGE_H) { h(y); y += g } }
            "grid", "engineering" -> { var y = g; while (y < PAGE_H) { h(y); y += g }; var x = g; while (x < PAGE_W) { v(x); x += g } }
            "music" -> { var y = 90f; while (y + 56f < PAGE_H - 40f) { for (j in 0 until 5) h(y + j * 14f); y += 120f } }
            "hex", "guitar" -> drawIntoCanvas { cv -> Wave28.paper(cv.nativeCanvas, t.kind, android.graphics.Paint().apply { color = rule.toArgb() }, k, 0f, 0f, 0f, PAGE_H, g, lw) }
            "dot" -> { var y = g; while (y < PAGE_H) { var x = g; while (x < PAGE_W) { drawCircle(rule, 1.2f, androidx.compose.ui.geometry.Offset(x * k, y * k)); x += g }; y += g } }
        }
        if (t.kind == "cornell") { v(PAGE_W * .28f, 0f, PAGE_H * .8f); h(PAGE_H * .8f) }
        if (t.kind == "cornellB") { h(PAGE_H * .1f); v(PAGE_W * .28f, PAGE_H * .1f, PAGE_H) }
        paperLayout(t)?.let { L -> val fg = if (t.dark) android.graphics.Color.WHITE else android.graphics.Color.BLACK
            drawIntoCanvas { cv -> drawPaperLayout(cv.nativeCanvas, L, android.graphics.Paint(), k, 0f, 0f, lw, mix(parseColour(t.bg), fg, if (t.dark) 0.25f else 0.2f), mix(parseColour(t.bg), fg, if (t.dark) 0.5f else 0.45f)) } }
        if (t.kind == "legal") drawRect(Color(0xFFC83C3C), androidx.compose.ui.geometry.Offset(PAGE_W * .12f * k, 0f), androidx.compose.ui.geometry.Size(lw, size.height))
    }
}


/** The pen panel's live sample stroke, drawn with the real ink brush. */
@Composable
fun StrokePreview(tool: String, prefs: Prefs, tick: Int) {
    val bg = MaterialTheme.colorScheme.surfaceContainerHighest
    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(96.dp).padding(vertical = 8.dp).clip(RoundedCornerShape(16.dp)).background(bg)) {
        @Suppress("UNUSED_EXPRESSION") tick
        val w = size.width; val h = size.height
        val pts = List(48) { i -> val x = i / 47f
            floatArrayOf(w * (0.12f + 0.76f * x), h * (0.7f - 0.45f * kotlin.math.sin(x * 3.6f)), 0.25f + 0.6f * kotlin.math.sin(x * 3.1f).coerceAtLeast(0f)) }
        val scale = h / 90f   // page units -> preview px, roughly the on-page size at 100%
        val sd = if (tool == "hl") StrokeData(t = "hl", c = prefs.hlColour, w = prefs.hlSize.toFloat() * scale, pts = pts)
                 else StrokeData(t = "pen", c = prefs.penColour, w = prefs.penSize * 0.6f * scale, pts = pts, pk = prefs.penKind)
        drawIntoCanvas { c -> val nc = c.nativeCanvas; if (tool == "hl") nc.saveLayerAlpha(null, HL_ALPHA)
            androidx.ink.rendering.android.canvas.CanvasStrokeRenderer.create().draw(nc, toInkStroke(sd), android.graphics.Matrix())
            if (tool == "hl") nc.restore() }
    }
}

@Composable
fun TextDialog(initial: String, title: String, onDismiss: () -> Unit, rich: Boolean = false, initialSpans: org.json.JSONArray? = null, onDone: (String, org.json.JSONArray?) -> Unit) {
    var v by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(initial)) }
    var flags by remember { mutableStateOf(RichText.flagsFrom(initial, initialSpans)) }
    // new transformation instance whenever styles change, so the field re-renders on a toggle that leaves the text alone
    val vt = remember(flags) {
        androidx.compose.ui.text.input.VisualTransformation { t ->
            val styled = androidx.compose.ui.text.buildAnnotatedString {
                append(t.text)
                for (i in 0 until minOf(flags.size, t.text.length)) {
                    val f = flags[i]; if (f == 0) continue
                    addStyle(androidx.compose.ui.text.SpanStyle(
                        fontWeight = if (f and RichText.B != 0) androidx.compose.ui.text.font.FontWeight.Bold else null,
                        fontStyle = if (f and RichText.I != 0) androidx.compose.ui.text.font.FontStyle.Italic else null,
                        textDecoration = when {
                            f and RichText.U != 0 && f and RichText.S != 0 -> androidx.compose.ui.text.style.TextDecoration.combine(listOf(androidx.compose.ui.text.style.TextDecoration.Underline, androidx.compose.ui.text.style.TextDecoration.LineThrough))
                            f and RichText.U != 0 -> androidx.compose.ui.text.style.TextDecoration.Underline
                            f and RichText.S != 0 -> androidx.compose.ui.text.style.TextDecoration.LineThrough
                            else -> null
                        }), i, i + 1)
                }
            }
            androidx.compose.ui.text.input.TransformedText(styled, androidx.compose.ui.text.input.OffsetMapping.Identity)
        }
    }
    fun toggle(bit: Int) { flags = RichText.toggle(flags, v.selection.min, v.selection.max, bit) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            Column {
                if (rich) Row {
                    TextButton({ toggle(RichText.B) }) { Text("B", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold) }
                    TextButton({ toggle(RichText.I) }) { Text("I", fontStyle = androidx.compose.ui.text.font.FontStyle.Italic) }
                    TextButton({ toggle(RichText.U) }) { Text("U", textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline) }
                    TextButton({ toggle(RichText.S) }) { Text("S", textDecoration = androidx.compose.ui.text.style.TextDecoration.LineThrough) }
                }
                OutlinedTextField(v, { nv ->
                    if (rich && nv.text != v.text) flags = RichText.reconcile(flags, v.text, nv.text)
                    v = nv
                }, Modifier.fillMaxWidth().heightIn(min = 120.dp), placeholder = { Text("Type here") }, visualTransformation = if (rich) vt else androidx.compose.ui.text.input.VisualTransformation.None)
            }
        },
        confirmButton = { TextButton({ onDone(v.text, if (rich) RichText.toSpans(flags) else null) }) { Text("Done") } }, dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

/** Copy a picked image into the note's assets (downscaled), and make a page element for it at (x, y). */
fun importImage(ctx: android.content.Context, store: Store, r: NoteRef, uri: Uri, x: Float, y: Float): Element? {
    val src = ctx.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it) } ?: return null
    val scale = minOf(1f, 1600f / maxOf(src.width, src.height))
    val bmp = if (scale < 1f) Bitmap.createScaledBitmap(src, (src.width * scale).toInt(), (src.height * scale).toInt(), true) else src
    val id = "img" + java.lang.Long.toString(System.currentTimeMillis(), 36)
    val dir = store.assets(r).apply { mkdirs() }
    File(dir, "$id.jpg").outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
    store.meta(r)?.let { it.assetsDirty = true }; store.save()
    val w = 600f; val h = w * bmp.height / bmp.width
    return Element(id = id, type = "image", x = (x - w / 2).coerceIn(0f, PAGE_W - w), y = y, w = w, h = h, file = "$id.jpg")
}

@Composable
fun BinList(store: Store, prefs: Prefs) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<org.json.JSONObject>?>(null) }
    var msg by remember { mutableStateOf("") }
    suspend fun load() { items = withContext(Dispatchers.IO) { try { JSONArray(Api(prefs.server).json("GET", "api/trash")).let { a -> List(a.length()) { a.getJSONObject(it) } } } catch (_: Exception) { null } } }
    LaunchedEffect(Unit) { load() }
    val list = items
    when {
        list == null -> Text("The bin lives on the laptop — it's unreachable right now.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 24.dp))
        list.isEmpty() -> Text("Bin is empty.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 24.dp))
        else -> LazyColumn(contentPadding = PaddingValues(bottom = 110.dp)) {
            if (msg.isNotEmpty()) item { Text(msg, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 8.dp)) }
            items(list) { o ->
                GlassCard(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    Row(Modifier.padding(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Ic(R.drawable.nw_trash, 22.dp, MaterialTheme.colorScheme.onSurfaceVariant)
                        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                            Text(o.optString("n"), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${o.optString("f")} · deleted ${o.optString("deleted").take(8)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                        GlassActionButton("Restore", "Restoring…", "Restored", {
                            val ok = withContext(Dispatchers.IO) { try { Api(prefs.server).json("POST", "api/restore", org.json.JSONObject().put("id", o.optString("id"))); Sync.run(ctx, store); true } catch (_: Exception) { false } }
                            if (!ok) { GlassToast.makeText(ctx, "Couldn't restore — a note with that name may exist", android.widget.Toast.LENGTH_LONG).show(); error("restore failed") }
                            load()
                        }, resetAfterMs = 900)
                    }
                }
            }
        }
    }
}

/** Current page's elements top-to-bottom: tap selects, long-press + drag reorders (one undo step per drop). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LayersSheet(canvas: NoteCanvas, onDismiss: () -> Unit) {
    var rev by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") rev
    val list = canvas.layers()
    val rowH = 52.dp; val rowPx = with(androidx.compose.ui.platform.LocalDensity.current) { rowH.toPx() }
    var dragId by remember { mutableStateOf<String?>(null) }
    var dragDy by remember { mutableFloatStateOf(0f) }
    ModalBottomSheet(onDismiss) {
        Text("Layers (top first)", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
        if (list.isEmpty()) Text("No objects on this page.", Modifier.padding(24.dp))
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            list.forEachIndexed { i, el ->
                val label = when (el.type) { "text", "sticky" -> el.text.lineSequence().firstOrNull().orEmpty().take(28); "shape" -> el.kind.orEmpty(); else -> "" }
                Row(Modifier.fillMaxWidth().height(rowH).zIndex(if (dragId == el.id) 1f else 0f)
                    .graphicsLayer { translationY = if (dragId == el.id) dragDy else 0f }
                    .clickable { canvas.select(el); onDismiss() }
                    .pointerInput(el.id) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { dragId = el.id; dragDy = 0f },
                            onDrag = { ch, d -> ch.consume(); dragDy += d.y },
                            onDragEnd = {
                                // list is top-first: moving down the sheet (+y) lowers the draw position
                                val shift = Math.round(dragDy / rowPx); val newTop = (i + shift).coerceIn(0, list.size - 1)
                                canvas.moveElementTo(el.id, list.size - 1 - newTop); dragId = null; dragDy = 0f; rev++
                            },
                            onDragCancel = { dragId = null; dragDy = 0f })
                    }.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(el.type.replaceFirstChar { it.uppercase() } + if (el.lock) " (locked)" else "", style = MaterialTheme.typography.titleSmall, modifier = Modifier.width(110.dp))
                    Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            }
        }
    }
}
