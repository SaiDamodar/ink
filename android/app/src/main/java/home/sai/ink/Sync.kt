package home.sai.ink

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Optional second address for the same server (pref `serverFallback`, empty = none). Useful when the main address is
 *  a DNS name that sometimes resolves wrongly from the device (for example a VPN hostname that also has public DNS
 *  records): when the main address fails to connect, the app talks to the fallback instead and keeps using it for
 *  10 minutes. Auth is unchanged: the server still wants this device's pairing key. */
object Net {
    @Volatile var fallback = ""
    private val FALLBACK get() = fallback.trimEnd('/')
    @Volatile private var fallbackUntil = 0L
    /** Bases to try, best first. */
    fun bases(base: String): List<String> {
        val b = base.trimEnd('/')
        if (FALLBACK.isEmpty() || FALLBACK == b) return listOf(b)
        return if (System.currentTimeMillis() < fallbackUntil) listOf(FALLBACK, b) else listOf(b, FALLBACK)
    }
    fun preferred(base: String) = bases(base).first()
    fun worked(b: String) { fallbackUntil = if (b == FALLBACK) System.currentTimeMillis() + 10 * 60_000 else 0L }
    /** Failed before the request reached the server, so retrying elsewhere can't double-apply it. */
    fun unreachable(e: Exception) = e is java.net.UnknownHostException || e is java.net.ConnectException ||
        e is java.net.NoRouteToHostException || e is javax.net.ssl.SSLException ||
        (e is java.net.SocketTimeoutException && (e.message ?: "").contains("connect", ignoreCase = true))
}

/** Talks to the Ink server (server/) — the exact API the web app uses, so all three stay in step. */
class Api(private val base: String) {
    class HttpError(val code: Int, msg: String) : Exception("HTTP $code: $msg")

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    fun q(f: String, n: String) = "f=${enc(f)}&n=${enc(n)}"

    fun call(method: String, path: String, body: ByteArray? = null, type: String = "application/json", timeout: Int = 8000, headers: Map<String, String> = emptyMap(), respHeaders: MutableMap<String, String>? = null): ByteArray {
        val tries = Net.bases(base)
        for ((i, b) in tries.withIndex()) {
            try { return callAt(b, method, path, body, type, timeout, headers, respHeaders).also { Net.worked(b) } }
            catch (e: Exception) { if (i == tries.lastIndex || !Net.unreachable(e)) throw e }
        }
        error("unreachable")
    }

    private fun callAt(b: String, method: String, path: String, body: ByteArray?, type: String, timeout: Int, headers: Map<String, String>, respHeaders: MutableMap<String, String>?): ByteArray {
        val c = URL(b + "/" + path).openConnection() as HttpURLConnection
        c.requestMethod = method; c.connectTimeout = timeout; c.readTimeout = timeout * 3
        Auth.key.takeIf { it.isNotEmpty() }?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (body != null) { c.doOutput = true; c.setRequestProperty("Content-Type", type); c.outputStream.use { it.write(body) } }
        val code = c.responseCode
        respHeaders?.let { c.getHeaderField("Content-Range")?.let { v -> it["Content-Range"] = v } }
        val bytes = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
        if (code == 401 && System.currentTimeMillis() > Auth.snoozedUntil) Auth.needed.value = true            // laptop wants this device paired; nothing local is touched
        if (code >= 400) throw HttpError(code, String(bytes))
        return bytes
    }

    fun json(method: String, path: String, body: JSONObject? = null) = String(call(method, path, body?.toString()?.toByteArray()))
    /** Retry a blocking network step with Sync's backoff curve; 4xx answers are the server saying no, so they're not retried. */
    private fun <T> retrying(times: Int = 6, step: () -> T): T {
        var n = 0
        while (true) try { return step() } catch (e: Exception) {
            if ((e is HttpError && e.code in 400..499) || ++n >= times) throw e
            val b = (Sync.BACKOFF_BASE_MS * Math.pow(Sync.BACKOFF_FACTOR, n - 1.0)).toLong().coerceAtMost(Sync.BACKOFF_MAX_MS)
            Thread.sleep((b + (b * (Math.random() - 0.5)).toLong()).coerceAtLeast(0))
        }
    }

    /** PUT a pdf/asset. Up to BIG_BYTES: one request, exactly as before. Above: 1 MB chunks the server appends under a stable
     *  upload id, so a dropped connection (or a whole later sync pass) resumes from what the laptop already has. */
    fun putFile(kind: String, folder: String, name: String, file: File, assetName: String = "") {
        val total = file.length()
        val target = q(folder, name) + if (kind == "asset") "&file=" + enc(assetName) else ""
        if (total <= BIG_BYTES) {
            call("PUT", (if (kind == "pdf") "api/pdf?" else "api/asset?") + target, file.readBytes(),
                if (kind == "pdf") "application/pdf" else "application/octet-stream", 30000); return
        }
        val id = java.security.MessageDigest.getInstance("MD5").digest("$kind/$folder/$name/$assetName/$total/${file.lastModified()}".toByteArray())
            .joinToString("") { "%02x".format(it) }
        fun received(j: String) = JSONObject(j).getLong("received")
        var off = retrying { received(String(call("GET", "api/upload/status?id=$id"))) }
        java.io.RandomAccessFile(file, "r").use { raf ->
            while (off < total) {
                val buf = ByteArray(minOf(CHUNK_BYTES.toLong(), total - off).toInt())
                raf.seek(off); raf.readFully(buf)
                val hdr = mapOf("X-Upload-Id" to id, "Content-Range" to "bytes $off-${off + buf.size - 1}/$total")
                off = try {
                    retrying { call("PUT", "api/upload?kind=$kind&$target", buf, "application/octet-stream", 30000, hdr) }
                    off + buf.size
                } catch (e: HttpError) {
                    if (e.code != 409) throw e
                    received(e.message!!.substringAfter(": ")).also { if (it == off) throw e }   // lost ack (chunk landed) or stale offset: continue from the laptop's count
                }
            }
        }
    }

    /** GET a pdf/asset into [dest]. First request asks for BIG_BYTES; if that's the whole file it's one request as before,
     *  otherwise the rest arrives in 1 MB ranges appended to dest.part, which survives a drop and is resumed next time. */
    fun getFile(path: String, dest: File) {
        val part = File(dest.path + ".part")
        var off = if (part.exists()) part.length() else 0L
        while (true) {
            val h = mutableMapOf<String, String>()
            val len = if (off == 0L) BIG_BYTES else CHUNK_BYTES
            val bytes = try {
                retrying(step = { call("GET", path, timeout = 30000, headers = mapOf("Range" to "bytes=$off-${off + len - 1}"), respHeaders = h) })
            } catch (e: HttpError) {
                if (e.code == 416 && off > 0) { part.renameTo(dest); return }   // .part already held the whole file
                throw e
            }
            val total = h["Content-Range"]?.substringAfter('/')?.toLongOrNull()
            if (total == null) { part.writeBytes(bytes); part.renameTo(dest); return }   // server ignored Range: it sent the whole file
            if (off == 0L) part.writeBytes(bytes) else part.appendBytes(bytes)
            off += bytes.size
            if (off >= total) { part.renameTo(dest); return }
        }
    }

    companion object { const val BIG_BYTES = 2_000_000; const val CHUNK_BYTES = 1_000_000 }

    /** LLM round-trips on the laptop take 10–90 s. */
    fun slow(path: String, body: JSONObject) = String(call("POST", path, body.toString().toByteArray(), timeout = 60000))
}

/** This device's key for the laptop (server.py pairing). Empty until paired. */
object Auth {
    @Volatile var key = ""
    val needed = androidx.compose.runtime.mutableStateOf(false)
    @Volatile var snoozedUntil = 0L    // "Later": don't re-ask on every 8-second sync
    fun load(ctx: Context) { key = Prefs(ctx).deviceKey }
}

object Sync {
    @Volatile var online = false; private set
    @Volatile var running = false; private set
    /** True when an automatic sync was skipped because "Wi-Fi only" is on and we're not on Wi-Fi. */
    @Volatile var waitingForWifi = false; private set
    /** Live "Uploading name (2/5)" text while a pass runs; null when idle. */
    val progress = androidx.compose.runtime.mutableStateOf<String?>(null)
    private val lock = Any()

    // Notewise ef.b's retry curve for its network streams: 1s base, x1.5 each attempt, capped at 60s, ±50% jitter.
    internal const val BACKOFF_BASE_MS = 1000L
    internal const val BACKOFF_FACTOR = 1.5
    internal const val BACKOFF_MAX_MS = 60_000L
    private const val MAX_RETRY_ATTEMPTS = 8   // ponytail: ceiling so a dead laptop doesn't retry forever; the 15-min WorkManager pass still covers it after
    private val retryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var retryJob: Job? = null
    private var attempt = 0

    fun base(ctx: Context): String = Prefs(ctx).server

    fun wifiAvailable(ctx: Context): Boolean {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true   // ponytail: fail open, never block sync on a lookup error
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /** One full push-then-pull pass. Safe to call from any thread; overlapping calls collapse.
     *  `force`: bypass the Wi-Fi-only gate and skip auto-retry scheduling on failure — only the
     *  explicit "Sync now" button should pass true; every periodic/debounced trigger stays false. */
    fun run(ctx: Context, store: Store, force: Boolean = false): Boolean {
        if (!force && Prefs(ctx).wifiOnlySync && !wifiAvailable(ctx)) { waitingForWifi = true; return online }
        waitingForWifi = false
        synchronized(lock) {
            if (running) return online
            running = true
        }
        var authFailed = false
        try {
            val api = Api(base(ctx))
            // ---- push new folders (deletions go last: the laptop only removes a folder once its notes have left)
            for ((path, m) in synchronized(store) { store.folders.toMap() }) {
                if (!m.dirty || m.deleted) continue
                api.json("POST", "api/folder", JSONObject().put("name", path))
                synchronized(store) { store.folders[path]?.dirty = false }
                store.save()
            }
            // ---- push notes
            val pending = synchronized(store) { store.notes.toMap() }.filter { it.value.dirty || it.value.pdfDirty || it.value.assetsDirty }
            var pushed = 0
            for ((id, m) in pending) {
                val r = store.ref(id)
                progress.value = "Uploading ${r.name} (${++pushed}/${pending.size})"
                try {
                    if (m.deleted) {
                        api.json("POST", "api/delete", JSONObject().put("f", r.folder).put("n", r.name))
                        synchronized(store) { store.notes.remove(id) }; store.save(); continue
                    }
                    if (m.pdfDirty && store.pdfFile(r).exists()) {
                        api.putFile("pdf", r.folder, r.name, store.pdfFile(r))
                        synchronized(store) { m.pdfDirty = false }
                    }
                    if (m.assetsDirty) {
                        store.assets(r).listFiles()?.forEach { f ->
                            api.putFile("asset", r.folder, r.name, f, f.name)
                        }
                        synchronized(store) { m.assetsDirty = false }
                    }
                    if (m.dirty) {
                        val rev = m.rev
                        val body = store.file(r).readBytes()
                        // base = the laptop version this copy was last synced from; the laptop 3-way merges if it has moved on
                        val baseQ = if (m.serverMtime > 0) "&base=" + m.serverMtime else ""
                        val res = JSONObject(String(api.call("PUT", "api/note?" + api.q(r.folder, r.name) + baseQ, body)))
                        synchronized(store) {
                            if (m.rev == rev) {
                                // the laptop merged another device's edits in: adopt its merged copy
                                // pen still moving: adopting the merge reloads the canvas and drops strokes not yet
                                // autosaved (500 ms debounce), so stay dirty on the old base and re-merge next upload
                                if (res.has("merged") && Editing.busy(r)) Unit
                                else if (res.has("merged")) { store.writeFromServer(r, res.getJSONObject("merged").toString(), res.getDouble("mtime")); Editing.remoteUpdate(r) }
                                else { m.serverMtime = res.getDouble("mtime"); m.dirty = false; if (r == Editing.current) Editing.loadedBase = m.serverMtime }
                            }
                            // edited again mid-request: stays dirty, keeps the old base so the next upload merges again
                            else if (!res.has("merged")) m.serverMtime = res.getDouble("mtime")
                        }
                    }
                    store.save()
                } catch (e: Api.HttpError) {
                    if (e.code != 400) throw e   // 400 = server refuses this note (bad name): skip it
                }
            }
            // ---- push folder deletions, deepest first
            for ((path, m) in synchronized(store) { store.folders.toMap() }.entries.sortedByDescending { it.key.count { c -> c == '/' } }) {
                if (!m.dirty || !m.deleted) continue
                try { api.json("POST", "api/rmdir", JSONObject().put("name", path)) } catch (e: Api.HttpError) { if (e.code != 400) throw e }
                synchronized(store) { store.folders.remove(path) }
                store.save()
            }
            // ---- pull
            val tree = JSONArray(api.json("GET", "api/tree"))
            // folders the laptop no longer has (deleted there, or a delete of ours it refused earlier) leave here too,
            // unless they hold notes or a change of ours that hasn't gone up yet
            val serverFolders = (0 until tree.length()).map { tree.getJSONObject(it).getString("folder") }.toSet()
            synchronized(store) {
                val busy = store.liveNotes().map { it.folder }.toSet()
                store.folders.entries.removeIf { (path, m) -> !m.dirty && path !in serverFolders && busy.none { it == path || it.startsWith("$path/") } }
            }
            val onServer = HashSet<String>()
            for (i in 0 until tree.length()) {
                val fo = tree.getJSONObject(i); val f = fo.getString("folder")
                synchronized(store) { if (f.isNotEmpty() && f !in store.folders) store.folders[f] = FolderMeta() }   // "" = home page
                val ns = fo.getJSONArray("notes")
                for (j in 0 until ns.length()) {
                    val no = ns.getJSONObject(j); val r = NoteRef(f, no.getString("name")); val mtime = no.getDouble("mtime")
                    onServer += r.id
                    val m = store.meta(r)
                    if (m != null && (m.dirty || m.deleted || mtime <= m.serverMtime + 1e-3)) continue
                    progress.value = "Downloading ${r.name}"
                    val json = api.json("GET", "api/note?" + api.q(r.folder, r.name))
                    val pulled = Doc.from(json)
                    for (name in pulled.elements.flatMap { listOfNotNull(it.file, if (it.type == "video") it.file?.let { f -> Video.poster(f) } else null) } + listOfNotNull(pulled.web?.optString("file")?.ifEmpty { null }, pulled.web?.optString("thumb")?.ifEmpty { null })) name.let { name ->
                        val f = java.io.File(store.assets(r), name)
                        if (!f.exists()) try { f.parentFile?.mkdirs(); api.getFile("api/asset?" + api.q(r.folder, r.name) + "&file=" + URLEncoder.encode(name, "UTF-8"), f) } catch (_: Exception) {}
                    }
                    // "pdfRev" changes when the laptop re-renders the PDF (lecture notes): fetch it again, else only once
                    val rev = try { org.json.JSONObject(json).optString("pdfRev") } catch (_: Exception) { "" }
                    val revF = java.io.File(store.pdfFile(r).path + ".rev")
                    if (Doc.from(json).pdf && (!store.pdfFile(r).exists() || (rev.isNotEmpty() && (!revF.exists() || revF.readText() != rev)))) {
                        store.pdfFile(r).parentFile?.mkdirs()
                        try { api.getFile("api/pdf?" + api.q(r.folder, r.name), store.pdfFile(r)); if (rev.isNotEmpty()) revF.writeText(rev) } catch (_: Exception) {}
                    }
                    store.writeFromServer(r, json, mtime)
                    Editing.remoteUpdate(r)
                }
            }
            synchronized(store) {   // synced before, gone from the laptop now = deleted elsewhere
                for ((id, m) in store.notes.toMap()) if (!m.dirty && m.serverMtime > 0 && id !in onServer) {
                    val r = store.ref(id); store.file(r).delete(); store.pdfFile(r).delete(); store.notes.remove(id)
                }
            }
            store.save()
            online = true
            runCatching { Todos.sync(ctx) }   // the to-do list rides along with every note sync
        } catch (e: Exception) {
            online = false
            authFailed = e is Api.HttpError && e.code == 401   // Auth.needed flow owns this case; don't retry into it
        } finally {
            running = false; progress.value = null
            store.changed()
        }
        if (online) { attempt = 0; retryJob?.cancel(); retryJob = null }
        else if (!force && !authFailed) scheduleRetry(ctx.applicationContext, store)
        return online
    }

    /** Automatic sync failed: retry sooner than the next periodic/debounced trigger, backing off exponentially. */
    private fun scheduleRetry(ctx: Context, store: Store) {
        if (attempt >= MAX_RETRY_ATTEMPTS) return
        val base = (BACKOFF_BASE_MS * Math.pow(BACKOFF_FACTOR, attempt.toDouble())).toLong().coerceAtMost(BACKOFF_MAX_MS)
        val delayMs = (base + (base * (Math.random() - 0.5)).toLong()).coerceAtLeast(0)
        attempt++
        retryJob?.cancel()
        retryJob = retryScope.launch { delay(delayMs); run(ctx, store) }
    }

    /** Commands the laptop queued for this tablet (`ink open ...`). */
    fun commands(ctx: Context): List<JSONObject> = try {
        val a = JSONArray(Api(base(ctx)).json("GET", "api/command")); List(a.length()) { a.getJSONObject(it) }
    } catch (_: Exception) { emptyList() }

    fun postJson(ctx: Context, path: String, o: JSONObject) = try { Api(base(ctx)).json("POST", path, o); true } catch (_: Exception) { false }
}

/** The note open in the editor, so sync can refresh it and the tablet link can report it. */
object Editing {
    @Volatile var current: NoteRef? = null
    @Volatile var lastStrokeAt = 0L
    @Volatile var lastEditAt = 0L
    /** serverMtime of the copy the open canvas actually holds. A pull can land on disk before the canvas reloads
     *  (or the reload is skipped while dirty); a save in that window must merge against this, not the pulled mtime. */
    @Volatile var loadedBase = 0.0
    fun busy(r: NoteRef) = r == current && System.currentTimeMillis() - maxOf(lastStrokeAt, lastEditAt) < 3000
    var onRemote: ((NoteRef) -> Unit)? = null
    fun remoteUpdate(r: NoteRef) { if (r == current) onRemote?.invoke(r) }
}

class Prefs(ctx: Context) {
    val p: android.content.SharedPreferences = ctx.getSharedPreferences("ink", Context.MODE_PRIVATE)
    var server: String
        get() = p.getString("server", "http://localhost:7790")!!
        set(v) = p.edit().putString("server", v).apply()
    /** Second address for the same server, tried when `server` cannot be reached. Empty = none. See [Net]. */
    var serverFallback: String
        get() = p.getString("serverFallback", "")!!
        set(v) { p.edit().putString("serverFallback", v).apply(); Net.fallback = v.trim() }
    init { Net.fallback = p.getString("serverFallback", "")!!.trim() }
    /** Handwriting language hint for the laptop's transcription: auto | en | hi | mr | hinglish. */
    var hwLang: String get() = p.getString("hwLang", "auto")!!; set(v) = p.edit().putString("hwLang", v).apply()
    /** Notewise auto_name_notes_and_sources: auto | never. */
    var autoName: String get() = p.getString("autoName", "auto")!!; set(v) = p.edit().putString("autoName", v).apply()
    var penKind: String get() = p.getString("penKind", "natural")!!; set(v) = p.edit().putString("penKind", v).apply()
    var penSize: Int get() = p.getInt("penSize", 4); set(v) = p.edit().putInt("penSize", v).apply()
    var penColour: String get() = p.getString("penColour", "#f2f2f2")!!; set(v) = p.edit().putString("penColour", v).apply()
    /** User colour palette (pen/highlighter panel): "#rrggbb" strings, max 1000, stored as a JSON array. */
    var palette: List<String>
        get() = try { JSONArray(p.getString("palette", "[]")).let { a -> List(a.length()) { a.getString(it) } } } catch (_: Exception) { emptyList() }
        set(v) = p.edit().putString("palette", JSONArray(v.take(1000)).toString()).apply()
    /** Favourite shape-menu ids (Wave23.kt). */
    var favShapes: List<String>
        get() = try { JSONArray(p.getString("favShapes", "[]")).let { a -> List(a.length()) { a.getString(it) } } } catch (_: Exception) { emptyList() }
        set(v) = p.edit().putString("favShapes", JSONArray(v).toString()).apply()
    /** Ordered visible tool ids of the editor tool row (Wave23.TOOLS); null = default order. */
    var toolOrder: List<String>?
        get() = p.getString("toolOrder", null)?.let { s -> try { JSONArray(s).let { a -> List(a.length()) { a.getString(it) } } } catch (_: Exception) { null } }
        set(v) = p.edit().apply { if (v == null) remove("toolOrder") else putString("toolOrder", JSONArray(v).toString()) }.apply()
    var hlSize: Int get() = p.getInt("hlSize", 20); set(v) = p.edit().putInt("hlSize", v).apply()
    var deviceKey: String get() = p.getString("deviceKey", "")!!; set(v) = p.edit().putString("deviceKey", v).apply()
    var lassoRect: Boolean get() = p.getBoolean("lassoRect", false); set(v) = p.edit().putBoolean("lassoRect", v).apply()
    var gestureDelay: Boolean get() = p.getBoolean("gestureDelay", true); set(v) = p.edit().putBoolean("gestureDelay", v).apply()   // Wave24: ignore touches 150 ms after pinch/scroll/fling
    var uiSounds: Boolean get() = p.getBoolean("uiSounds", false); set(v) = p.edit().putBoolean("uiSounds", v).apply()
    var lassoTargets: String get() = p.getString("lassoTargets", "both")!!; set(v) = p.edit().putString("lassoTargets", v).apply()   // both | strokes | objects
    var lassoEnclosed: Boolean get() = p.getBoolean("lassoEnclosed", false); set(v) = p.edit().putBoolean("lassoEnclosed", v).apply()   // true: strokes and objects must be entirely inside the loop
    var circleToLasso: Boolean get() = p.getBoolean("circleToLasso", true); set(v) = p.edit().putBoolean("circleToLasso", v).apply()
    var buttonErase: Boolean get() = p.getBoolean("buttonErase", true); set(v) = p.edit().putBoolean("buttonErase", v).apply()
    /** What holding the pen button does (Notewise STYLUS_ACTION_*): eraser | lasso | hl | pen | laser | last | off. */
    var buttonAction: String get() = p.getString("buttonAction", if (buttonErase) "eraser" else "off")!!; set(v) = p.edit().putString("buttonAction", v).apply()
    /** One finger: draw | scroll | ignore (two fingers always pan and zoom). */
    var fingerMode: String get() = p.getString("fingerMode", if (fingerDraw) "draw" else "scroll")!!; set(v) { p.edit().putString("fingerMode", v).apply(); fingerDraw = v == "draw" }
    var hlSnap: String get() = p.getString("hlSnap", "highlight")!!; set(v) = p.edit().putString("hlSnap", v).apply()   // off | highlight | underline | strike
    var hlColour: String get() = p.getString("hlColour", "#f6ca45")!!; set(v) = p.edit().putString("hlColour", v).apply()
    /** Notewise zv.r (qv.j.a range 10-100): the pixel eraser's radius, in page units — used directly by eraseAt. */
    // stored as a 0-2 chip index before 1.3 — those small values read as the default radius
    var eraserSize: Int get() = p.getInt("eraserSize", 14).let { if (it < 3) 14 else it }; set(v) = p.edit().putInt("eraserSize", v.coerceIn(3, 60)).apply()
    /** Highlighter opacity, 1-100%, baked into new strokes' colour (withHlAlpha) — never retro-applied to old ones. */
    var hlOpacity: Int get() = p.getInt("hlOpacity", 44); set(v) = p.edit().putInt("hlOpacity", v.coerceIn(5, 100)).apply()
    /** Natural-pen pressure curve: 0 soft (p^0.5), 1 linear, 2 firm (p^2) — remapped into new strokes' stored pressure (curvedEvent). */
    var pressCurve: Int get() = p.getInt("pressCurve", 1); set(v) = p.edit().putInt("pressCurve", v).apply()
    /** Soft pen-scratch sound while drawing, volume follows pen speed (PenSound.kt). */
    var penSound: Boolean get() = p.getBoolean("penSound", false); set(v) = p.edit().putBoolean("penSound", v).apply()
    var sens: Int get() = p.getInt("sens", 2); set(v) = p.edit().putInt("sens", v).apply()
    /** Xiaomi's on-device pen-engine latency predictor (Prediction.kt); no-ops itself on non-Xiaomi hardware. */
    var xiaomiPrediction: Boolean get() = p.getBoolean("xiaomiPrediction", true); set(v) = p.edit().putBoolean("xiaomiPrediction", v).apply()
    /** Pen stabilisation, 0 (off) .. 10 (heavy lag) — post-stroke smoothing, see Stabilize.kt / NOTEWISE_MAP.md F7. */
    var stabLevel: Int get() = p.getInt("stabLevel", 0); set(v) = p.edit().putInt("stabLevel", v).apply()
    var penStyle: String get() = p.getString("penStyle", "solid")!!; set(v) = p.edit().putString("penStyle", v).apply()   // solid | dash | dot
    var angleSnap: Int get() = p.getInt("angleSnap", 0); set(v) = p.edit().putInt("angleSnap", v).apply()   // 0 off, else step in degrees
    var hoverCursor: Boolean get() = p.getBoolean("hoverCursor", true); set(v) = p.edit().putBoolean("hoverCursor", v).apply()
    var rulerImperial: Boolean get() = p.getBoolean("rulerImperial", false); set(v) = p.edit().putBoolean("rulerImperial", v).apply()
    var protractor360: Boolean get() = p.getBoolean("protractor360", false); set(v) = p.edit().putBoolean("protractor360", v).apply()
    var playSpeed: Float get() = p.getFloat("playSpeed", 1f); set(v) = p.edit().putFloat("playSpeed", v).apply()
    /** App lock (AppLock.kt): UI gate only. PIN is a salted SHA-256; empty = no PIN set. */
    var appLock: Boolean get() = p.getBoolean("appLock", false); set(v) = p.edit().putBoolean("appLock", v).apply()
    var pinSalt: String get() = p.getString("pinSalt", "")!!; set(v) = p.edit().putString("pinSalt", v).apply()
    var pinHash: String get() = p.getString("pinHash", "")!!; set(v) = p.edit().putString("pinHash", v).apply()
    var twoPage: Boolean get() = p.getBoolean("twoPage", false); set(v) = p.edit().putBoolean("twoPage", v).apply()
    var scrollDir: String get() = p.getString("scrollDir", "vertical")!!; set(v) = p.edit().putString("scrollDir", v).apply()   // PageDialogs.kt; horizontal is stored only
    var scrollbarPos: String get() = p.getString("scrollbarPos", "auto")!!; set(v) = p.edit().putString("scrollbarPos", v).apply()   // auto | left | right, stored only
    var zoomLocked: Boolean get() = p.getBoolean("zoomLocked", false); set(v) = p.edit().putBoolean("zoomLocked", v).apply()
    var viewLocked: Boolean get() = p.getBoolean("viewLocked", false); set(v) = p.edit().putBoolean("viewLocked", v).apply()   // ViewLock.kt
    var doubleTapZoom: Boolean get() = p.getBoolean("doubleTapZoom", true); set(v) = p.edit().putBoolean("doubleTapZoom", v).apply()
    var holdShape: Boolean get() = p.getBoolean("holdShape", true); set(v) = p.edit().putBoolean("holdShape", v).apply()
    var haptics: Boolean get() = p.getBoolean("haptics", true); set(v) = p.edit().putBoolean("haptics", v).apply()
    /** F9: while moving a selection, snap it to other objects' edges/centres and the page centre lines. */
    var snapToObjects: Boolean get() = p.getBoolean("snapToObjects", true); set(v) = p.edit().putBoolean("snapToObjects", v).apply()
    /** Wave20: pen parked before writing swaps to this for the stroke: off | erase | lasso. */
    var stylusHold: String get() = p.getString("stylusHold", "off")!!; set(v) = p.edit().putString("stylusHold", v).apply()
    /** Wave20: a line/arrow being drawn snaps its end to other objects' edges and centres. */
    var snapShapes: Boolean get() = p.getBoolean("snapShapes", true); set(v) = p.edit().putBoolean("snapShapes", v).apply()
    /** Wave20: off = the selection survives switching to another tool. */
    var deselectOnSwitch: Boolean get() = p.getBoolean("deselectOnSwitch", true); set(v) = p.edit().putBoolean("deselectOnSwitch", v).apply()
    var volumeKeysTurnPages: Boolean get() = p.getBoolean("volumeKeysTurnPages", true); set(v) = p.edit().putBoolean("volumeKeysTurnPages", v).apply()
    var scribbleErase: Boolean get() = p.getBoolean("scribbleErase", false); set(v) = p.edit().putBoolean("scribbleErase", v).apply()
    var eraserBack: Boolean get() = p.getBoolean("eraserBack", false); set(v) = p.edit().putBoolean("eraserBack", v).apply()
    /** On (default): eraser removes whole strokes/objects. Off: it cuts strokes at the touched points. */
    var eraseWhole: Boolean get() = p.getBoolean("eraseWhole", true); set(v) = p.edit().putBoolean("eraseWhole", v).apply()
    /** Kinds the eraser may touch: pen | hl | shape | image | text (covers text + sticky elements). */
    var eraseKinds: Set<String> get() = p.getStringSet("eraseKinds", setOf("pen", "hl", "shape", "tape"))!!; set(v) = p.edit().putStringSet("eraseKinds", v).apply()
    var tapeW: Float get() = p.getFloat("tapeW", 44f); set(v) = p.edit().putFloat("tapeW", v).apply()
    var toolbarBottom: Boolean get() = p.getBoolean("toolbarBottom", false); set(v) = p.edit().putBoolean("toolbarBottom", v).apply()
    /** 0 top, 1 bottom, 2 left, 3 right (falls back to the old bottom flag). */
    var toolbarPos: Int get() = p.getInt("toolbarPos", if (toolbarBottom) 1 else 0); set(v) = p.edit().putInt("toolbarPos", v).apply()
    var hideBars: Boolean get() = p.getBoolean("hideBars", true); set(v) = p.edit().putBoolean("hideBars", v).apply()
    var listView: Boolean get() = p.getBoolean("listView", true); set(v) = p.edit().putBoolean("listView", v).apply()
    var sort: String get() = p.getString("sort", "modified")!!; set(v) = p.edit().putString("sort", v).apply()
    var foldersTop: Boolean get() = p.getBoolean("foldersTop", false); set(v) = p.edit().putBoolean("foldersTop", v).apply()
    var minimal: Boolean get() = p.getBoolean("minimal", false); set(v) = p.edit().putBoolean("minimal", v).apply()
    var optsOpen: Boolean get() = p.getBoolean("optsOpen", true); set(v) = p.edit().putBoolean("optsOpen", v).apply()
    var fingerTapSwap: Boolean get() = p.getBoolean("fingerTapSwap", false); set(v) = p.edit().putBoolean("fingerTapSwap", v).apply()
    var fingerDraw: Boolean get() = p.getBoolean("fingerDraw", false); set(v) = p.edit().putBoolean("fingerDraw", v).apply()
    /** Wave26: reopen the last note on launch / keep the screen awake in the editor. */
    var restoreLast: Boolean get() = p.getBoolean("restoreLast", true); set(v) = p.edit().putBoolean("restoreLast", v).apply()
    var keepScreenOn: Boolean get() = p.getBoolean("keepScreenOn", true); set(v) = p.edit().putBoolean("keepScreenOn", v).apply()
    var lastOpen: String? get() = p.getString("lastOpen", null); set(v) = p.edit().putString("lastOpen", v).apply()
    /** Quick switch panel: pinned note ids, "\n"-joined (ids never contain newlines). */
    var pinned: String get() = p.getString("pinned", "")!!; set(v) = p.edit().putString("pinned", v).apply()
    /** Theme override: system | light | dark. Default "dark" matches the app's old hardcoded-dark behaviour. */
    /** Wave31: adapt ink colours to the paper's brightness at display time (stored colours untouched). */
    var adaptInk: Boolean get() = p.getBoolean("adaptInk", true); set(v) { adaptInkOn = v; p.edit().putBoolean("adaptInk", v).apply() }
    init { adaptInkOn = p.getBoolean("adaptInk", true) }
    var theme: String get() = p.getString("theme", "dark")!!; set(v) = p.edit().putString("theme", v).apply()
    /** Automatic syncs (WorkManager, the debounce on local edits, the foreground 8s loop) wait for Wi-Fi; "Sync now" always runs. */
    var wifiOnlySync: Boolean get() = p.getBoolean("wifiOnlySync", false); set(v) = p.edit().putBoolean("wifiOnlySync", v).apply()
    /** Recent search queries, most recent first, newline-joined — Notewise (ay.g) keeps the last 5. */
    var searchHistory: List<String>
        get() = p.getString("searchHistory", "")!!.split("\n").filter { it.isNotEmpty() }
        set(v) = p.edit().putString("searchHistory", v.joinToString("\n")).apply()
    fun addSearchQuery(q: String) { val t = q.trim(); if (t.isNotEmpty()) searchHistory = (listOf(t) + searchHistory.filter { it != t }).take(5) }
    fun removeSearchQuery(q: String) { searchHistory = searchHistory.filter { it != q } }
    fun pos(id: String) = p.getFloat("pos:$id", 0f)
    fun setPos(id: String, y: Float) = p.edit().putFloat("pos:$id", y).apply()
    var tpl: Tpl
        get() = Tpl(p.getString("tplKind", "rule")!!, p.getString("tplBg", "#000000")!!, p.getInt("tplDensity", 6), p.getInt("tplLw", 4), layer = p.getString("tplLayer", "")!!)
        set(v) = p.edit().putString("tplKind", v.kind).putString("tplBg", v.bg).putInt("tplDensity", v.density).putInt("tplLw", v.lw).putString("tplLayer", v.layer).apply()
}
