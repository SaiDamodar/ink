package home.sai.ink

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings, one pager. Wide (>= 840 dp): frosted section column on the left (search + sections with a sliding lens), the selected
 * section's glass cards on the right, no navigation push. Narrow: section list, then the section pushed with a slide.
 * Search filters every item (title, summary, section, synonyms) and a tap jumps to the item with a brief highlight.
 * Only presentation lives here: every control still reads/writes the same Prefs keys it always did.
 */
class SItem(val id: String, val title: String, val sub: String?, val kw: String = "", val body: @Composable () -> Unit)
class SGroup(val title: String?, val items: List<SItem>)
class SSection(val id: String, val title: String, val icon: Int, val kw: String, val summary: () -> String, val groups: List<SGroup>)

@Composable
fun SettingsScreen(prefs: Prefs, store: Store, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    var ver by remember { mutableIntStateOf(0) }   // bumped on every change so section summaries re-read the prefs
    var server by remember { mutableStateOf(prefs.server) }
    var serverFallback by remember { mutableStateOf(prefs.serverFallback) }
    var status by remember { mutableStateOf("") }
    var lockTick by remember { mutableIntStateOf(0) }
    var pinDialog by remember { mutableStateOf(false) }
    var enableAfterPin by remember { mutableStateOf(false) }
    if (pinDialog) SetPinDialog(prefs) { saved -> pinDialog = false; if (saved && enableAfterPin) prefs.appLock = true; enableAfterPin = false; lockTick++; ver++ }
    val sp = ctx.getSharedPreferences("ink", Context.MODE_PRIVATE)

    fun sw(id: String, title: String, sub: String?, kw: String = "", get: () -> Boolean, set: (Boolean) -> Unit) =
        SItem(id, title, sub, kw) { SwitchRow(title, sub, get()) { set(it); ver++ } }
    fun ch(id: String, title: String, opts: List<Pair<String, String>>, get: () -> String, set: (String) -> Unit, sub: String? = null, kw: String = "") =
        SItem(id, title, sub, kw) { ChoiceRow(title, opts, get()) { set(it); ver++ }; if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp)) }
    fun W(k: String, d: Boolean) = W37.flag(ctx, k, d)
    fun onOff(b: Boolean) = if (b) "on" else "off"
    fun label(opts: List<Pair<String, String>>, v: String) = opts.firstOrNull { it.first == v }?.second ?: v

    val themeOpts = listOf("system" to "System", "light" to "Light", "dark" to "Dark")
    val langOpts = listOf("auto" to "Auto", "en" to "English", "hi" to "Hindi", "mr" to "Marathi", "hinglish" to "Mixed Hinglish")

    val sections = listOf(
        SSection("appearance", "Appearance", R.drawable.nw_dark_mode, "look theme colour dark light night", { "Theme: ${label(themeOpts, prefs.theme)}" }, listOf(SGroup(null, listOf(
            ch("theme", "Theme", themeOpts, { prefs.theme }, { prefs.theme = it; AppTheme.mode.value = it }, kw = "dark light night mode black system"),
            sw("adaptink", "Adaptive ink colours", "Show white ink dark on light paper and light colours deeper (reverse on dark paper); stored colours never change", "pen colour contrast", { prefs.adaptInk }, { prefs.adaptInk = it }))))),
        SSection("privacy", "Privacy", R.drawable.nw_lock_closed, "lock pin security fingerprint biometric password", { "App lock ${onOff(prefs.appLock)}" }, listOf(SGroup(null, listOf(
            SItem("applock", "App lock", "Ask for fingerprint, screen lock or PIN on open and after a minute away. Only hides the screen: notes stay readable to sync and the laptop", "fingerprint biometric password security") {
                key(lockTick) {
                    ListItem({ Text("App lock") }, supportingContent = { Text("Ask for fingerprint, screen lock or PIN on open and after a minute away. Only hides the screen: notes stay readable to sync and the laptop") },
                        trailingContent = { Switch(prefs.appLock, null) }, colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.clickable {
                            if (prefs.appLock) { prefs.appLock = false; lockTick++ }
                            else if (AppLock.canGate(ctx, prefs)) { prefs.appLock = true; lockTick++ }
                            else { enableAfterPin = true; pinDialog = true }
                            ver++
                        })
                }
            },
            SItem("pin", "App PIN", "4-8 digits, used when fingerprint or screen lock isn't available", "password code set change remove") {
                key(lockTick) {
                    ListItem({ Text(if (prefs.pinHash.isEmpty()) "Set app PIN" else "Change app PIN") }, supportingContent = { Text("4-8 digits, used when fingerprint or screen lock isn't available") },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent), modifier = Modifier.clickable { pinDialog = true })
                    if (prefs.pinHash.isNotEmpty()) ListItem({ Text("Remove app PIN") }, colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.clickable {
                            prefs.pinHash = ""; prefs.pinSalt = ""
                            if (!AppLock.canGate(ctx, prefs)) prefs.appLock = false   // nothing left to unlock with
                            lockTick++; ver++
                        })
                }
            })))),
        SSection("handwriting", "Handwriting", R.drawable.nw_edit, "ocr recognition language names", { "Language: ${label(langOpts, prefs.hwLang)}" }, listOf(SGroup(null, listOf(
            ch("hwlang", "Language hint", langOpts, { prefs.hwLang }, { prefs.hwLang = it }, kw = "ocr recognition hindi marathi english hinglish"),
            ch("autoname", "Auto-name notes", listOf("auto" to "Auto", "never" to "Never"), { prefs.autoName }, { prefs.autoName = it }, "Automatically detect and replace default or generic names", "title rename"))))),
        SSection("notes", "Notes", R.drawable.nw_template, "new note name format reopen last", { "New note: ${W37.noteName(ctx)}" }, listOf(SGroup(null, listOf(
            SItem("newname", "New note name", "Preview: ${W37.noteName(ctx)}", "date time untitled format") {
                key(ver) {
                    ChoiceRow("New note name", W37.NAME_FORMATS, W37.nameFormat(ctx)) { W37.set(ctx, "newNoteFmt", it); ver++ }
                    Text("Preview: ${W37.noteName(ctx)}", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
                }
            },
            sw("restore", "Reopen last note", "Launch straight into the note you had open", "startup resume", { prefs.restoreLast }, { prefs.restoreLast = it }))))),
        SSection("canvas", "Canvas", R.drawable.nw_canvas, "page view screen zoom display", { "Zoom lock ${onOff(prefs.zoomLocked)} · bars ${if (prefs.hideBars) "hidden" else "shown"}" }, listOf(SGroup(null, listOf(
            sw("awake", "Keep screen on", "Stay awake while a note is open", "sleep timeout", { prefs.keepScreenOn }, { prefs.keepScreenOn = it }),
            sw("hidebars", "Hide system bars", "Full screen while a note is open", "fullscreen immersive status navigation", { prefs.hideBars }, { prefs.hideBars = it }),
            sw("dtzoom", "Double tap to zoom", "One-finger double tap switches between fit and 200%", "pinch", { prefs.doubleTapZoom }, { prefs.doubleTapZoom = it }),
            sw("zoomlock", "Lock zoom", null, "pinch freeze", { prefs.zoomLocked }, { prefs.zoomLocked = it }),
            sw("haptics", "Haptic feedback", "A light tick on buttons, colours and snaps", "vibration vibrate", { prefs.haptics }, { prefs.haptics = it }),
            sw("uisounds", "UI sounds", "Click when switching notes", "audio click sound", { prefs.uiSounds }, { prefs.uiSounds = it }),
            sw("volkeys", "Volume keys turn pages", "Volume up = previous page, down = next, while a note is open", "volume page turn buttons", { prefs.volumeKeysTurnPages }, { prefs.volumeKeysTurnPages = it }))))),
        SSection("pen", "Pen & fingers", R.drawable.nw_tool_pen, "stylus pen finger touch palm input draw", { "One finger: ${label(listOf("draw" to "draws", "scroll" to "scrolls", "ignore" to "ignored"), prefs.fingerMode)}" }, listOf(SGroup(null, listOf(
            sw("holdshape", "Hold to draw shape", null, "straighten perfect line circle", { prefs.holdShape }, { prefs.holdShape = it }),
            sw("scribble", "Scribble to erase", null, "scratch out", { prefs.scribbleErase }, { prefs.scribbleErase = it }),
            ch("penbtn", "Pen button (hold)", listOf("eraser" to "Eraser", "lasso" to "Lasso", "hl" to "Highlighter", "pen" to "Pen", "laser" to "Laser", "last" to "Last tool", "off" to "Nothing"), { prefs.buttonAction }, { prefs.buttonAction = it }, kw = "stylus barrel side button"),
            ch("stylushold", "Stylus hold (before writing)", listOf("off" to "Nothing", "erase" to "Erase", "lasso" to "Lasso"), { prefs.stylusHold }, { prefs.stylusHold = it }, kw = "pen long press"),
            ch("finger", "One finger", listOf("draw" to "Draws", "scroll" to "Scrolls", "ignore" to "Ignored"), { prefs.fingerMode }, { prefs.fingerMode = it }, kw = "touch palm rejection"),
            sw("fingertap", "Finger tap toggles pen / eraser", "A quick one-finger tap swaps tools (not while a finger draws)", "touch swap", { prefs.fingerTapSwap }, { prefs.fingerTapSwap = it }),
            sw("gesturedelay", "Ignore touches after gestures", "Brief pause after pinch, scroll or fling so stray touches don't draw", "palm stray", { prefs.gestureDelay }, { prefs.gestureDelay = it }))))),
        SSection("select", "Selection & lasso", R.drawable.nw_tool_lasso, "lasso select selection circle objects", { "Lasso: ${if (prefs.lassoRect) "rectangle" else "freeform"}" }, listOf(SGroup(null, listOf(
            ch("lasso", "Lasso", listOf("free" to "Freeform", "rect" to "Rectangle"), { if (prefs.lassoRect) "rect" else "free" }, { prefs.lassoRect = it == "rect" }),
            sw("circlelasso", "Circle to lasso", "Draw a loop, then hold a finger on it to select what's inside", "loop circle", { prefs.circleToLasso }, { prefs.circleToLasso = it }),
            ch("lassotargets", "Lasso selects", listOf("both" to "Both", "strokes" to "Strokes", "objects" to "Objects"), { prefs.lassoTargets }, { prefs.lassoTargets = it }),
            sw("enclosed", "Completely enclosed", "Lasso only selects things fully inside the loop", "", { prefs.lassoEnclosed }, { prefs.lassoEnclosed = it }),
            sw("deselect", "Deselect on tool change", "Off keeps the selection when you switch tools", "", { prefs.deselectOnSwitch }, { prefs.deselectOnSwitch = it }),
            sw("floatsel", "Floating selection toolbar", "Selection and object bars follow the selection instead of sitting at the top", "", { floatingSelBar(ctx) }, { sp.edit().putBoolean("floatSelBar", it).apply() }))))),
        SSection("snap", "Snap to align", R.drawable.nw_grid_view, "snap align guide magnet angle ruler ratio", { "${listOf(W("snapGuide", true), prefs.snapToObjects, W("snapAngle", true), W("snapAspect", true), W("snapRuler", true), W("snapFrame", false), prefs.snapShapes).count { it }} of 7 on" }, listOf(SGroup(null, listOf(
            sw("snapguide", "Snap to page guideline", null, "", { W("snapGuide", true) }, { W37.setFlag(ctx, "snapGuide", it) }),
            sw("snapobj", "Snap to object", "Moving a selection snaps to other objects' edges/centres and the page centre", "", { prefs.snapToObjects }, { prefs.snapToObjects = it }),
            sw("snapangle", "Snap to angle", null, "", { W("snapAngle", true) }, { W37.setFlag(ctx, "snapAngle", it) }),
            sw("snapaspect", "Snap to aspect ratio", "For shape, image, textbox, sticky note and table, snap to 1:1 or keep the original ratio", "", { W("snapAspect", true) }, { W37.setFlag(ctx, "snapAspect", it) }),
            sw("snapruler", "Snap to ruler graduation", null, "", { W("snapRuler", true) }, { W37.setFlag(ctx, "snapRuler", it) }),
            sw("snapframe", "Snap to shape frame", "Use both the shape frame and its default constraint when snapping", "", { W("snapFrame", false) }, { W37.setFlag(ctx, "snapFrame", it) }),
            sw("snapshapes", "Snap shapes to objects", "A line or arrow being drawn snaps its end to other objects", "", { prefs.snapShapes }, { prefs.snapShapes = it }))))),
        SSection("toolbox", "Toolbox", R.drawable.nw_tool_pen, "tools toolbar order position reorder hide", { "Position: ${listOf("Top", "Bottom", "Left", "Right").getOrElse(prefs.toolbarPos) { "Top" }}" }, listOf(SGroup(null, listOf(
            SItem("toolbox", "Toolbox", "Show, hide and reorder tools; toolbox position", "tools toolbar order position reorder hide") { ToolboxSettingsRow(prefs) })))),
        SSection("sync", "Sync", R.drawable.nw_cloud, "laptop server address wifi pair network", { if (Auth.key.isNotEmpty()) "Paired · ${store.dirtyCount()} waiting" else "Not paired" }, listOf(SGroup(null, listOf(
            SItem("server", "Laptop address", null, "server url ip host") {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text("Laptop address", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(bottom = 6.dp))
                    GlassField(server, { server = it; prefs.server = it.trim() }, Modifier.fillMaxWidth())
                }
            },
            SItem("serverfallback", "Second address (optional)", null, "server fallback backup url ip host") {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text("Second address (optional)", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(bottom = 6.dp))
                    GlassField(serverFallback, { serverFallback = it; prefs.serverFallback = it.trim() }, Modifier.fillMaxWidth())
                }
            },
            sw("wifionly", "Sync only on Wi-Fi", "Automatic syncing waits for Wi-Fi; Sync now always works", "mobile data cellular", { prefs.wifiOnlySync }, { prefs.wifiOnlySync = it }),
            SItem("syncnow", "Sync now", "Notes waiting to sync", "upload backup") {
                ListItem({ Text(status.ifEmpty { "${store.liveNotes().size} notes on this tablet" }) },
                    supportingContent = { Text(if (Sync.waitingForWifi) "Waiting for Wi-Fi" else Sync.progress.value ?: "${store.dirtyCount()} waiting to sync") },
                    trailingContent = { GlassActionButton("Sync now", "Syncing…", "Synced", { Auth.snoozedUntil = 0L; val ok = withContext(Dispatchers.IO) { Sync.run(ctx, store, force = true) }; status = if (ok) "Synced" else "Laptop unreachable"; if (!ok) error("unreachable") }, errorLabel = "Unreachable") },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent))
            },
            SItem("pair", "Pairing", "Re-pair if the laptop stopped accepting this device", "laptop key authenticate") {
                ListItem({ Text(if (Auth.key.isNotEmpty()) "Paired with the laptop" else "Not paired — nothing syncs") },
                    supportingContent = { Text("Re-pair if the laptop stopped accepting this device") },
                    trailingContent = { GlassButton({ Auth.snoozedUntil = 0L; Auth.needed.value = true }) { Text(if (Auth.key.isNotEmpty()) "Re-pair" else "Pair") } },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent))
            })))),
        SSection("storage", "Storage", R.drawable.nw_folder_outline, "space cache clear disk memory", { "${store.liveNotes().size} notes" }, listOf(SGroup(null, listOf(
            SItem("storageused", "Storage used", null, "size space disk") { Wave27.StorageRow(ctx, store) },
            SItem("clearcache", "Clear cache", "Cache helps improve app performance. Notes are not touched", "free space delete temp") {
                ListItem({ Text("Clear cache") }, supportingContent = { Text("Cache helps improve app performance. Notes are not touched") },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent), modifier = Modifier.clickable {
                        ctx.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
                        GlassToast.makeText(ctx, "Cache cleared", android.widget.Toast.LENGTH_SHORT).show(); ver++
                    })
            })))),
        SSection("about", "About", R.drawable.nw_info_circle, "version build debug logo update", { "Ink ${BuildConfigCompat.version(ctx)}" }, listOf(SGroup(null, listOf(
            SItem("version", "Ink ${BuildConfigCompat.version(ctx)}", "Offline-first notes, synced to ~/Documents/AI-OS/wiki/notes/ink", "about logo") {
                // Long-press the version: the Liquid Glass port's debug gallery (lg/LiquidGlassGallery.kt).
                var lgGallery by remember { mutableStateOf(false) }
                if (lgGallery) Dialog({ lgGallery = false }, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
                    home.sai.ink.lg.LiquidGlassGallery { lgGallery = false }
                }
                @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
                Row(Modifier.combinedClickable(onClick = {}, onLongClick = { lgGallery = true }).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(56.dp), Alignment.Center) { Image(painterResource(R.drawable.ic_logo_fg), null, Modifier.requiredSize(112.dp)) }
                    Column(Modifier.padding(start = 12.dp)) {
                        Text("Ink ${BuildConfigCompat.version(ctx)}", style = MaterialTheme.typography.titleMedium)
                        Text("Offline-first notes, synced to ~/Documents/AI-OS/wiki/notes/ink", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    }
                }
            },
            SItem("debug", "Version: ${BuildConfigCompat.version(ctx)} (${BuildConfigCompat.code(ctx)})", "Tap to copy debug info", "debug copy build") {
                ListItem({ Text("Version: ${BuildConfigCompat.version(ctx)} (${BuildConfigCompat.code(ctx)})") }, supportingContent = { Text("Tap to copy debug info") },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent), modifier = Modifier.clickable {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("Ink debug", "Ink ${BuildConfigCompat.version(ctx)} (${BuildConfigCompat.code(ctx)}) · ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE} · ${store.liveNotes().size} notes"))
                    })
            })))),
    )

    var query by remember { mutableStateOf("") }
    var sel by remember { mutableStateOf<String?>(null) }
    var target by remember { mutableStateOf<String?>(null) }   // item to scroll to + pulse after a search tap
    val haze = rememberHazeState()
    val view = LocalView.current
    @Suppress("UNUSED_EXPRESSION") ver

    val toks = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val hits = if (toks.isEmpty()) emptyList() else sections.flatMap { s -> s.groups.flatMap { it.items }.filter { i ->
        val hay = (i.title + " " + (i.sub ?: "") + " " + i.kw + " " + s.title + " " + s.kw).lowercase(); toks.all { it in hay } }.map { s to it } } +
        sections.filter { s -> toks.all { it in (s.title + " " + s.kw).lowercase() } && s.groups.flatMap { it.items }.none { i -> toks.all { t -> t in (i.title + " " + (i.sub ?: "") + " " + i.kw + " " + s.title + " " + s.kw).lowercase() } } }.map { it to null }
    val results = hits.filter { it.second != null }.groupBy({ it.first }, { it.second!! })
    fun openHit(s: SSection, i: SItem?) { Haptics.tick(view); sel = s.id; target = i?.id; query = "" }

    BackHandler { if (query.isNotEmpty()) query = "" else if (sel != null && !wideNow(ctx)) sel = null else onBack() }

    InkGlassScreen(Modifier.fillMaxSize().background(Color.Black)) {
        BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            val wide = maxWidth >= 600.dp   // one layout for every tablet width and orientation; only phones / split-screen use the list -> push fallback
            val cur = sections.firstOrNull { it.id == (sel ?: if (wide) sections.first().id else null) }
            if (wide) Row(Modifier.fillMaxSize().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.width(320.dp).fillMaxHeight().glass(RoundedCornerShape(28.dp), haze, tint = Color.Black, alpha = 0.55f)) {
                    SettingsListPane(sections, cur?.id, query, { query = it }, onBack) { s -> sel = s.id; target = null; query = "" }
                }
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.widthIn(max = 760.dp).fillMaxHeight()) {   // same card width in portrait and landscape
                        if (toks.isNotEmpty()) ResultsPane(results, toks.isNotEmpty(), haze, ::openHit)
                        else cur?.let { SectionPane(it, haze, target, wide = true, onBack = null) { target = null } }
                    }
                }
            } else Box(Modifier.fillMaxSize()) {
                AnimatedContent(if (toks.isNotEmpty()) "?" else cur?.id ?: "", transitionSpec = {
                    if (targetState.isNotEmpty() && initialState.isEmpty() || targetState == "?") (slideInHorizontally(Motion.std()) { it / 3 } + fadeIn(Motion.std())) togetherWith (slideOutHorizontally(Motion.std()) { -it / 6 } + fadeOut(Motion.short()))
                    else (slideInHorizontally(Motion.std()) { -it / 6 } + fadeIn(Motion.std())) togetherWith (slideOutHorizontally(Motion.std()) { it / 3 } + fadeOut(Motion.short()))
                }, label = "settingsNav") { id ->
                    val s = sections.firstOrNull { it.id == id }
                    when {
                        id == "?" -> Column(Modifier.fillMaxSize()) {
                            SettingsSearchRow(query, { query = it }, onBack)
                            Box(Modifier.weight(1f)) { ResultsPane(results, true, haze, ::openHit) }
                        }
                        s == null -> Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
                            SettingsListPane(sections, null, query, { query = it }, onBack) { x -> sel = x.id; target = null }
                        }
                        else -> SectionPane(s, haze, target, wide = false, onBack = { sel = null }) { target = null }
                    }
                }
            }
        }
    }
}

private fun wideNow(ctx: Context) = ctx.resources.configuration.screenWidthDp >= 600

@Composable
private fun SettingsSearchRow(query: String, onQuery: (String) -> Unit, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        GlassIconButton(R.drawable.nw_back, "Back", onBack)
        GlassSearchField(query, onQuery, Modifier.weight(1f))
    }
}

/** Search field: frosted pill with a leading magnifier and a clear button. */
@Composable
fun GlassSearchField(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, placeholder: String = "Search settings") {
    GlassSearch(value, onChange, modifier, placeholder)
}

@Composable
private fun SettingsListPane(sections: List<SSection>, selId: String?, query: String, onQuery: (String) -> Unit, onBack: () -> Unit, onPick: (SSection) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val idx = sections.indexOfFirst { it.id == selId }
    val rowH = 60.dp; val gap = 4.dp
    val lensY by animateDpAsState((rowH + gap) * idx.coerceAtLeast(0), Motion.std(), label = "lens")
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            GlassIconButton(R.drawable.nw_back, "Back", onBack)
            Text("Settings", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 4.dp))
        }
        GlassSearchField(query, onQuery, Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
        Box(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp)) {
            if (idx >= 0) Box(Modifier.offset { IntOffset(0, lensY.roundToPx()) }.fillMaxWidth().height(rowH).glass(RoundedCornerShape(18.dp), tint = Color.White, alpha = 0.10f))
            Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                sections.forEach { s ->
                    val on = s.id == selId
                    val fg by animateColorAsState(if (on) cs.onSurface else cs.onSurface.copy(alpha = 0.86f), Motion.short(), label = "secFg")
                    val view = LocalView.current
                    Row(Modifier.fillMaxWidth().height(rowH).clip18().clickable { Haptics.tick(view); onPick(s) }.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Ic(s.icon, 22.dp, fg)
                        Column(Modifier.padding(start = 14.dp)) {
                            Text(s.title, style = MaterialTheme.typography.titleSmall, color = fg, maxLines = 1)
                            Text(s.summary(), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.clip18() = this.then(Modifier.clip(RoundedCornerShape(18.dp)))

@Composable
private fun ResultsPane(results: Map<SSection, List<SItem>>, active: Boolean, haze: HazeState, onOpen: (SSection, SItem?) -> Unit) {
    val cs = MaterialTheme.colorScheme
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (results.isEmpty()) item { Text("No settings match", color = cs.onSurfaceVariant, modifier = Modifier.padding(24.dp)) }
        results.forEach { (s, items) ->
            item(key = s.id) {
                Text(s.title, style = MaterialTheme.typography.titleSmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 6.dp))
                Column(Modifier.fillMaxWidth().glassTile(RoundedCornerShape(24.dp)).padding(vertical = 6.dp)) {
                    items.forEach { i ->
                        ListItem({ Text(i.title) }, supportingContent = i.sub?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
                            leadingContent = { Ic(s.icon, 20.dp, cs.onSurfaceVariant) }, colors = ListItemDefaults.colors(containerColor = Color.Transparent), modifier = Modifier.clickable { onOpen(s, i) })
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionPane(s: SSection, haze: HazeState, target: String?, wide: Boolean, onBack: (() -> Unit)?, clearTarget: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val state = rememberLazyListState()
    var hl by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(s.id, target) {
        if (target != null) {
            val gi = s.groups.indexOfFirst { g -> g.items.any { it.id == target } }
            if (gi >= 0) state.animateScrollToItem(gi)
            hl = target; delay(1400); hl = null; clearTarget()
        }
    }
    Box(Modifier.fillMaxSize()) {
        home.sai.ink.lg.LiquidGlassSource(Modifier.fillMaxSize()) { LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(if (wide) 4.dp else 12.dp, 64.dp, if (wide) 4.dp else 12.dp, 40.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(s.groups.size) { gi ->
                val g = s.groups[gi]
                Column {
                    if (g.title != null) Text(g.title, style = MaterialTheme.typography.titleSmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, bottom = 8.dp))
                    Column(Modifier.fillMaxWidth().glassTile(RoundedCornerShape(24.dp)).padding(vertical = 6.dp)) {
                        g.items.forEach { i ->
                            val a by animateColorAsState(if (hl == i.id) Color.White.copy(alpha = 0.14f) else Color.Transparent, tween(350), label = "hl")
                            Column(Modifier.fillMaxWidth().background(a)) { i.body() }
                        }
                    }
                }
            }
        } }
        Row(Modifier.fillMaxWidth().height(52.dp).glass(RoundedCornerShape(26.dp), haze, tint = Color.Black, alpha = 0.55f), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) GlassIconButton(R.drawable.nw_back, "Back", onBack) else Spacer(Modifier.width(20.dp))
            Ic(s.icon, 20.dp, cs.onSurfaceVariant)
            Text(s.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 12.dp))
        }
    }
}
