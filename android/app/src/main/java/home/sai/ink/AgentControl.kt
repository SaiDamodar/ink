package home.sai.ink

import android.content.Context
import android.content.ContextWrapper
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Generic, data-driven remote control (docs/AGENT_CONTROL.md). The laptop (`ink app ...`, the ink MCP server) queues commands on
 * the server; while Ink is in the foreground this loop long-polls GET api/agent/next (returns the moment a command lands),
 * executes each on the main thread and POSTs the result to api/agent/ack. No background service: the loop only runs while the
 * activity is STARTED. New kinds of change should be a new `op` string here or - mostly - need no APK at all:
 *   pref.set {key,value} writes any SharedPreferences key; content edits happen server-side on the note JSON (agentctl.rs).
 * Unknown ops are answered "unsupported", never a crash.
 */
object AgentControl {
    /** Bumped after a pref/theme change so screens that cached prefs in `remember` (Home) re-read them. */
    val uiTick = mutableIntStateOf(0)
    /** True until the server has answered api/agent/next once: older servers only have the legacy 8 s `api/command` poll. */
    @Volatile var legacy = true

    class EditorHandle(val ref: NoteRef, val canvas: NoteCanvas, val setTool: (String) -> Unit)
    @Volatile var editor: EditorHandle? = null

    class Host(val open: (NoteRef) -> Unit, val home: () -> Unit, val settings: (Boolean) -> Unit, val current: () -> NoteRef?, val inSettings: () -> Boolean)

    private fun activityOf(ctx: Context): ComponentActivity? { var c = ctx; while (c is ContextWrapper) { if (c is ComponentActivity) return c; c = c.baseContext }; return null }

    /** Call from a LaunchedEffect in App(). Runs only while the activity is visible; reconnects with backoff. */
    suspend fun run(ctx: Context, store: Store, host: Host) {
        val act = activityOf(ctx) ?: return
        act.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var after = 0L; var fail = 0
            while (isActive) {
                try {
                    val res = withContext(Dispatchers.IO) {
                        JSONObject(String(Api(Sync.base(ctx)).call("GET", "api/agent/next?after=$after&wait=25", timeout = 12000)))
                    }
                    legacy = false; fail = 0
                    after = res.optLong("seq", after)
                    val cmds = res.optJSONArray("cmds") ?: JSONArray()
                    for (i in 0 until cmds.length()) {
                        val c = cmds.getJSONObject(i)
                        val ack = try { withContext(Dispatchers.Main) { execute(ctx, store, host, c) } } catch (e: CancellationException) { throw e } catch (e: Throwable) { fail(e.message ?: e.toString()) }
                        withContext(Dispatchers.IO) { try { Api(Sync.base(ctx)).json("POST", "api/agent/ack", ack.put("id", c.optString("id"))) } catch (_: Exception) {} }
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Api.HttpError) { if (e.code == 404) { legacy = true; delay(30_000) } else { fail++; delay(backoff(fail)) } }
                catch (e: Exception) { fail++; delay(backoff(fail)) }
            }
        }
    }
    private fun backoff(n: Int) = (1000L shl n.coerceAtMost(5)).coerceAtMost(30_000L) + (Math.random() * 500).toLong()

    /** Old-server fallback: `ink open` commands from the legacy queue run through the same executor. */
    suspend fun legacyCommand(ctx: Context, store: Store, host: Host, c: JSONObject) {
        val op = JSONObject(c.toString()).put("op", c.optString("type"))
        withContext(Dispatchers.Main) { execute(ctx, store, host, op) }
    }

    fun ok(msg: String = "ok", data: Any? = null) = JSONObject().put("ok", true).put("message", msg).also { if (data != null) it.put("data", data) }
    fun fail(msg: String) = JSONObject().put("ok", false).put("message", msg)

    private fun JSONObject.f(k: String, d: Float = 0f) = optDouble(k, d.toDouble()).toFloat()
    private fun rectOf(o: JSONObject): FloatArray? = o.optJSONArray("rect")?.takeIf { it.length() == 4 }?.let { a ->
        val y0 = o.optInt("page", 0) * PAGE_H
        floatArrayOf(minOf(a.getDouble(0), a.getDouble(2)).toFloat(), minOf(a.getDouble(1), a.getDouble(3)).toFloat() + y0, maxOf(a.getDouble(0), a.getDouble(2)).toFloat(), maxOf(a.getDouble(1), a.getDouble(3)).toFloat() + y0)
    }

    /** Runs one command on the main thread and returns the ack body. */
    suspend fun execute(ctx: Context, store: Store, host: Host, c: JSONObject): JSONObject {
        val op = c.optString("op")
        return when (op) {
            "batch" -> {
                val ops = c.optJSONArray("ops") ?: return fail("batch needs ops")
                val out = JSONArray(); var allOk = true
                for (i in 0 until ops.length()) {
                    val r = try { execute(ctx, store, host, ops.getJSONObject(i)) } catch (e: CancellationException) { throw e } catch (e: Throwable) { fail(e.message ?: "error") }
                    out.put(r); if (!r.optBoolean("ok")) { allOk = false; if (c.optBoolean("stop_on_error", true)) break }
                }
                JSONObject().put("ok", allOk).put("message", if (allOk) "${out.length()} ops ok" else "a batch op failed").put("data", out)
            }
            "ping" -> ok("pong", JSONObject().put("version", BuildConfigCompat.version(ctx)))
            "state" -> state(ctx, store, host)
            "toast" -> { Toast.makeText(ctx, c.optString("text"), Toast.LENGTH_LONG).show(); ok() }
            "sync", "reload" -> {
                val online = withContext(Dispatchers.IO) { Sync.run(ctx, store, force = true) }
                if (online) ok("synced") else fail("sync failed (laptop unreachable?)")
            }
            "open", "note.open" -> {
                val r = NoteRef(c.optString("f"), c.optString("n"))
                if (store.meta(r)?.deleted != false) { withContext(Dispatchers.IO) { Sync.run(ctx, store, force = true) } }
                if (store.meta(r)?.deleted != false) return fail("no such note ${r.id} on the tablet (synced?)")
                host.settings(false); host.open(r)
                if (c.has("page") || c.has("rect") || c.has("zoom")) { awaitEditor(r)?.let { view(it, c) } ?: return ok("opened (editor not ready for view)") }
                ok("opened ${r.id}")
            }
            "home", "close" -> { host.settings(false); host.home(); ok("home") }
            "settings.open" -> { host.settings(c.optBoolean("on", true)); ok() }
            "view", "scroll", "zoom" -> {
                val ed = editor ?: return fail("no note is open in the editor")
                view(ed, c); ok("viewing")
            }
            "select" -> {
                val ed = editor ?: return fail("no note is open in the editor")
                val r = rectOf(c) ?: return fail("select needs rect:[x0,y0,x1,y1] (+ page)")
                ed.setTool("lasso"); ed.canvas.tool = "lasso"
                ed.canvas.selectWorldRect(r[0], r[1], r[2], r[3])
                if (c.optBoolean("view", false)) ed.canvas.zoomToSelection()
                ok("selected ${ed.canvas.selectionCount} items", JSONObject().put("count", ed.canvas.selectionCount))
            }
            "selection.clear" -> { editor?.canvas?.let { it.clearSelection(); it.deselectElement() }; ok() }
            "action" -> action(c)
            "tool" -> tool(ctx, c)
            "pref.set" -> setPref(ctx, c.optString("key"), c.opt("value"))
            "pref.get" -> Prefs(ctx).p.all[c.optString("key")].let { ok("value", JSONObject().put("value", jsonOf(it))) }
            "pref.list" -> ok("prefs", JSONObject().also { o -> Prefs(ctx).p.all.filterKeys { k -> !k.startsWith("pos:") && k !in SECRET }.forEach { (k, v) -> o.put(k, jsonOf(v)) } })
            "prefs" -> { val s = c.optJSONObject("set") ?: return fail("prefs needs set:{key:value,...}"); val bad = s.keys().asSequence().map { it to setPref(ctx, it, s.get(it)) }.filter { !it.second.optBoolean("ok") }.map { it.first + ": " + it.second.optString("message") }.toList(); if (bad.isEmpty()) ok("${s.length()} prefs set") else fail(bad.joinToString("; ")) }
            "theme" -> theme(ctx, c)
            "library.sort" -> {
                val p = Prefs(ctx)
                c.optString("by").takeIf { it.isNotEmpty() }?.let { if (it !in setOf("modified", "name", "created")) return fail("by: modified | name | created"); p.sort = it }
                if (c.has("foldersTop")) p.foldersTop = c.optBoolean("foldersTop")
                if (c.has("view")) p.listView = c.optString("view") != "grid"
                uiTick.intValue++; ok("sort=${p.sort} foldersTop=${p.foldersTop} list=${p.listView}")
            }
            "folder.pin" -> { val f = c.optString("folder"); val pinned = f in FolderPins.all(ctx); if (pinned != c.optBoolean("on", !pinned)) FolderPins.toggle(ctx, f); uiTick.intValue++; ok("pin $f = ${f in FolderPins.all(ctx)}") }
            "folder.color" -> { FolderColours.set(ctx, c.optString("folder"), c.optString("color").ifEmpty { null }); uiTick.intValue++; ok() }
            "tag.color" -> { TagStore.setColour(ctx, c.optString("tag"), c.optString("color")); uiTick.intValue++; ok() }
            else -> fail("unsupported op '$op' (app ops: batch ping state toast sync reload open home settings.open view select selection.clear action tool pref.set pref.get pref.list prefs theme library.sort folder.pin folder.color tag.color)")
        }
    }

    private suspend fun awaitEditor(r: NoteRef): EditorHandle? {
        repeat(30) { editor?.takeIf { it.ref == r && it.canvas.loaded }?.let { return it }; delay(100) }
        return null
    }

    private fun view(ed: EditorHandle, c: JSONObject) {
        val cv = ed.canvas
        val r = rectOf(c)
        when {
            r != null -> cv.showWorldRect(r[0], r[1], r[2], r[3])
            c.has("page") -> { cv.goPage(c.optInt("page")); if (c.has("zoom")) cv.setZoom(c.f("zoom", 1f)) }
            c.has("zoom") -> cv.setZoom(c.f("zoom", 1f))
            c.optString("fit") == "page" || c.optString("fit") == "width" -> cv.zoomToFit()
            c.optString("fit") == "height" -> cv.fitHeight()
        }
    }

    private fun state(ctx: Context, store: Store, host: Host): JSONObject {
        val p = Prefs(ctx); val o = JSONObject()
        o.put("screen", when { host.inSettings() -> "settings"; host.current() != null -> "note"; else -> "home" })
        host.current()?.let { o.put("note", it.id) }
        editor?.takeIf { it.canvas.loaded }?.let { e ->
            o.put("editor", JSONObject().put("note", e.ref.id).put("page", e.canvas.currentPage()).put("pages", e.canvas.doc.pages).put("zoom", e.canvas.zoom.toDouble())
                .put("tool", e.canvas.tool).put("selection", e.canvas.selectionCount).put("penColour", p.penColour).put("penSize", p.penSize).put("hlColour", p.hlColour))
        }
        o.put("theme", p.theme).put("sort", p.sort).put("foldersTop", p.foldersTop).put("listView", p.listView)
        o.put("version", BuildConfigCompat.version(ctx))
        return ok("state", o)
    }

    private fun tool(ctx: Context, c: JSONObject): JSONObject {
        val p = Prefs(ctx)
        c.optString("tool").takeIf { it.isNotEmpty() }?.let { t ->
            if (t !in setOf("pen", "hl", "eraser", "lasso", "hand")) return fail("tool: pen | hl | eraser | lasso | hand")
            val e = editor ?: return fail("no note is open in the editor")
            e.setTool(t); e.canvas.tool = t
        }
        c.optString("color").ifEmpty { c.optString("colour") }.takeIf { it.isNotEmpty() }?.let { col -> if ((c.optString("tool").ifEmpty { editor?.canvas?.tool } ?: "pen") == "hl") p.hlColour = col else p.penColour = col }
        if (c.has("hlColor")) p.hlColour = c.optString("hlColor")
        if (c.has("width")) p.penSize = c.optInt("width").coerceIn(1, 60)
        if (c.has("hlOpacity")) p.hlOpacity = c.optInt("hlOpacity")
        if (c.has("penKind")) p.penKind = c.optString("penKind")
        uiTick.intValue++
        return ok("tool set")
    }

    /** Editor actions by name, run on the current selection (select first) or the whole editor. */
    private fun action(c: JSONObject): JSONObject {
        val ed = editor ?: return fail("no note is open in the editor")
        val cv = ed.canvas; val name = c.optString("name")
        when (name) {
            "delete" -> cv.deleteSelection()
            "duplicate" -> cv.duplicateSelection()
            "copy" -> cv.copySelection()
            "cut" -> cv.cutSelection()
            "paste" -> cv.pasteClipboard()
            "group" -> cv.groupSelection()
            "ungroup" -> cv.ungroupSelection()
            "undo" -> cv.undo()
            "redo" -> cv.redo()
            "flipH" -> cv.flipSelection(true)
            "flipV" -> cv.flipSelection(false)
            "straighten" -> cv.straightenSelection()
            "toShapes" -> cv.selectionToShapes()
            "recolor" -> cv.recolourSelection(c.optString("color"))
            "restyle" -> cv.restyleSelection(if (c.has("width")) c.f("width") else null, c.optString("ls").ifEmpty { null }, if (c.has("opacity")) c.optInt("opacity") else null)
            "rotate" -> cv.setSelectionAngle(c.f("deg"))
            "zoomToSelection" -> cv.zoomToSelection()
            "addPage" -> cv.addPage()
            "goPage" -> cv.goPage(c.optInt("page"))
            "fit" -> cv.zoomToFit()
            "fitHeight" -> cv.fitHeight()
            "zoom" -> cv.setZoom(c.f("zoom", 1f))
            "clearSelection" -> cv.clearSelection()
            else -> return fail("unknown action '$name' (delete duplicate copy cut paste group ungroup undo redo flipH flipV straighten toShapes recolor{color} restyle{width,ls,opacity} rotate{deg} zoomToSelection addPage goPage{page} fit fitHeight zoom{zoom} clearSelection)")
        }
        return ok("$name done (selection ${cv.selectionCount})")
    }

    // ------------------------------------------------------------------ prefs
    private val SECRET = setOf("deviceKey", "pinSalt", "pinHash")
    private val LOCKED = SECRET + setOf("appLock", "server", "serverFallback")
    private fun jsonOf(v: Any?): Any? = when (v) { null -> JSONObject.NULL; is Set<*> -> JSONArray(v.toList()); else -> v }

    /** Generic pref write: the stored type wins (so getInt/getBoolean readers never break); a new key takes the JSON value's type. */
    fun setPref(ctx: Context, key: String, value: Any?): JSONObject {
        if (key.isEmpty()) return fail("key required")
        if (key in LOCKED) return fail("'$key' is protected")
        val p = Prefs(ctx)
        val old = p.p.all[key]
        val e = p.p.edit()
        fun num() = (value as? Number)?.toDouble() ?: value.toString().toDoubleOrNull() ?: throw IllegalArgumentException("'$key' needs a number")
        fun bool() = value as? Boolean ?: value.toString().lowercase().let { if (it == "true" || it == "1" || it == "on") true else if (it == "false" || it == "0" || it == "off") false else throw IllegalArgumentException("'$key' needs true/false") }
        try {
            when {
                value == null || value == JSONObject.NULL -> e.remove(key)
                old is Boolean -> e.putBoolean(key, bool())
                old is Int -> e.putInt(key, num().toInt())
                old is Long -> e.putLong(key, num().toLong())
                old is Float -> e.putFloat(key, num().toFloat())
                old is Set<*> -> e.putStringSet(key, (value as? JSONArray)?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: setOf(value.toString()))
                old is String -> e.putString(key, value.toString())
                value is Boolean -> e.putBoolean(key, value)
                value is Int -> e.putInt(key, value)
                value is Long -> e.putLong(key, value)
                value is Number -> e.putFloat(key, value.toFloat())
                else -> e.putString(key, value.toString())
            }
        } catch (ex: IllegalArgumentException) { return fail(ex.message ?: "bad value") }
        e.apply()
        when (key) {   // prefs whose setters have side effects beyond the stored value
            "theme" -> AppTheme.mode.value = p.theme
            "adaptInk" -> adaptInkOn = p.p.getBoolean("adaptInk", true)
            "fingerMode" -> p.fingerDraw = p.fingerMode == "draw"
        }
        if (key.startsWith("agent.")) AgentTheme.reload(p.p)
        uiTick.intValue++
        return ok("$key = ${jsonOf(p.p.all[key])}")
    }

    /** theme {mode: dark|light|system, accent: "#hex"|null, dynamic: bool (Material You), surface: "#hex"|null} */
    private fun theme(ctx: Context, c: JSONObject): JSONObject {
        val p = Prefs(ctx)
        c.optString("mode").takeIf { it.isNotEmpty() }?.let { if (it !in setOf("dark", "light", "system")) return fail("mode: dark | light | system"); p.theme = it; AppTheme.mode.value = it }
        val e = p.p.edit()
        for ((arg, key) in listOf("accent" to "agent.accent", "surface" to "agent.surface")) if (c.has(arg)) {
            val v = c.opt(arg)
            if (v == null || v == JSONObject.NULL || v.toString().isEmpty()) e.remove(key)
            else { try { android.graphics.Color.parseColor(v.toString()) } catch (_: Exception) { return fail("$arg: bad colour ${v}") }; e.putString(key, v.toString()) }
        }
        if (c.has("dynamic")) e.putBoolean("agent.dynamic", c.optBoolean("dynamic", true))
        e.apply(); AgentTheme.reload(p.p); uiTick.intValue++
        return ok("theme ${p.theme} accent=${p.p.getString("agent.accent", null)} dynamic=${p.p.getBoolean("agent.dynamic", true)} surface=${p.p.getString("agent.surface", null)}")
    }
}

/** App-wide colour overrides set over the agent channel (prefs agent.accent / agent.surface / agent.dynamic). No overrides = the scheme untouched. */
object AgentTheme {
    private val accent = mutableStateOf<Int?>(null)
    private val surface = mutableStateOf<Int?>(null)
    private val dynamic = mutableStateOf(true)
    private var loaded = false
    private var dynamicExplicit = false   // dark mode only follows the wallpaper when the agent pref was set on purpose
    fun reload(p: android.content.SharedPreferences) {
        accent.value = p.getString("agent.accent", null)?.let { try { android.graphics.Color.parseColor(it) } catch (_: Exception) { null } }
        surface.value = p.getString("agent.surface", null)?.let { try { android.graphics.Color.parseColor(it) } catch (_: Exception) { null } }
        dynamic.value = p.getBoolean("agent.dynamic", true); dynamicExplicit = p.contains("agent.dynamic"); loaded = true
    }
    /** Wrap the scheme MaterialTheme is about to use. */
    fun apply(ctx: Context, base: ColorScheme, dark: Boolean): ColorScheme {
        if (!loaded) reload(Prefs(ctx).p)
        var s = if (!dynamic.value || (dark && !dynamicExplicit)) (if (dark) darkColorScheme() else lightColorScheme()) else base
        if (dark && (!dynamic.value || !dynamicExplicit)) {   // true pitch black, neutral greys, no wallpaper tint (Sai 2026-12-06)
            val k = Color(0xFF000000); val w = Color(0xFFFFFFFF)
            s = s.copy(primary = w, onPrimary = k, primaryContainer = Color(0xFF1C1C1C), onPrimaryContainer = Color(0xFFEEEEEE),
                secondary = Color(0xFFCCCCCC), onSecondary = k, secondaryContainer = Color(0xFF1C1C1C), onSecondaryContainer = Color(0xFFEEEEEE),
                tertiary = Color(0xFFBBBBBB), onTertiary = k, tertiaryContainer = Color(0xFF1C1C1C), onTertiaryContainer = Color(0xFFEEEEEE),
                background = k, onBackground = Color(0xFFEEEEEE), surface = k, onSurface = Color(0xFFEEEEEE), surfaceVariant = Color(0xFF121212), onSurfaceVariant = Color(0xFFA8A8A8),
                surfaceTint = k, surfaceDim = k, surfaceBright = Color(0xFF1A1A1A), surfaceContainerLowest = k, surfaceContainerLow = k,
                surfaceContainer = Color(0xFF0A0A0A), surfaceContainerHigh = Color(0xFF101010), surfaceContainerHighest = Color(0xFF161616),
                outline = Color(0xFF3A3A3A), outlineVariant = Color(0xFF222222), inverseSurface = Color(0xFFEEEEEE), inverseOnSurface = k, inversePrimary = k, scrim = k)
        }
        accent.value?.let { a ->
            val on = if (luminance(a) > 0.5f) Color.Black else Color.White
            val contI = mix(a, if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt(), if (dark) 0.55f else 0.75f); val cont = Color(contI)
            s = s.copy(primary = Color(a), onPrimary = on, primaryContainer = cont, onPrimaryContainer = if (luminance(contI) > 0.5f) Color.Black else Color.White, surfaceTint = Color(a))
        }
        // pitch-black default in dark mode (Sai 2026-12-06: "pitch dark", no gradient); agent.surface still overrides
        (surface.value ?: if (dark) 0xFF000000.toInt() else null)?.let { b ->
            val bg = Color(b)
            s = s.copy(surface = bg, background = bg, surfaceContainerLowest = bg, surfaceContainerLow = Color(mix(b, if (luminance(b) > 0.5f) 0xFF000000.toInt() else 0xFFFFFFFF.toInt(), 0.04f)),
                surfaceContainer = Color(mix(b, if (luminance(b) > 0.5f) 0xFF000000.toInt() else 0xFFFFFFFF.toInt(), 0.08f)),
                surfaceContainerHigh = Color(mix(b, if (luminance(b) > 0.5f) 0xFF000000.toInt() else 0xFFFFFFFF.toInt(), 0.12f)),
                surfaceContainerHighest = Color(mix(b, if (luminance(b) > 0.5f) 0xFF000000.toInt() else 0xFFFFFFFF.toInt(), 0.16f)),
                onSurface = if (luminance(b) > 0.5f) Color(0xFF1a1a1a) else Color(0xFFeeeeee))
            val w = if (luminance(b) > 0.5f) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
            s = s.copy(surfaceDim = bg, surfaceBright = Color(mix(b, w, 0.16f)), surfaceVariant = Color(mix(b, w, 0.10f)), inverseOnSurface = bg)
        }
        return s
    }
}
