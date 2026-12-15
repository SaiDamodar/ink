package home.sai.ink

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Offline-first store: the tablet's own files are the truth, the laptop is a sync target.
 *   files/notes/<folder path>/<name>.json   note (same format as the web app / server)
 *   files/notes/<folder path>/<name>.pdf    background PDF, for imported PDFs
 *   files/thumbs/<hash>.jpg                 grid thumbnails
 *   files/meta.json                         sync bookkeeping for notes and folders
 * Conflict rule, same as the web app: an unsynced local edit wins.
 */
class NoteMeta(
    var dirty: Boolean = false,
    var deleted: Boolean = false,
    var serverMtime: Double = 0.0,
    var t: Long = System.currentTimeMillis(),
    var created: Long = System.currentTimeMillis(),
    var pdfDirty: Boolean = false,
    var rev: Int = 0,
    var assetsDirty: Boolean = false,   // images added on the tablet, not yet uploaded
    var fav: Boolean = false,           // mirrored from the note so the home screen needn't open every file
    var tags: Set<String> = emptySet(), // mirrored from the note's Doc.tags, same reason
    var locked: Boolean = false,        // mirrored from the note's optional "locked":true (UI gate only, see AppLock.kt)
)

class FolderMeta(var dirty: Boolean = false, var deleted: Boolean = false)

private val TAGS_RE = Regex(""""tags":\[(.*?)\]""")
private val STR_RE = Regex("\"([^\"]*)\"")

data class NoteRef(val folder: String, val name: String) {
    val id get() = "$folder/$name"          // "/name" for a note on the home page (folder "")
    val path get() = if (folder.isEmpty()) name else "$folder/$name"
}

class Store(private val ctx: Context) {
    val root = File(ctx.filesDir, "notes").apply { mkdirs() }
    private val thumbs = File(ctx.filesDir, "thumbs").apply { mkdirs() }
    private val metaFile = File(ctx.filesDir, "meta.json")
    val notes = LinkedHashMap<String, NoteMeta>()
    val folders = LinkedHashMap<String, FolderMeta>()
    private val listeners = mutableListOf<() -> Unit>()

    init { load() }

    fun onChange(l: () -> Unit) { listeners += l }
    fun changed() = listeners.toList().forEach { it() }

    @Synchronized private fun load() {
        // no starter folders: a reinstall used to push Quant/LRDI/VARC/Personal back after he'd deleted them
        if (!metaFile.exists()) { save(); return }
        val o = JSONObject(metaFile.readText())
        o.optJSONObject("notes")?.let { n ->
            n.keys().forEach { k ->
                val m = n.getJSONObject(k)
                notes[k] = NoteMeta(m.optBoolean("dirty"), m.optBoolean("deleted"), m.optDouble("serverMtime", 0.0),
                    m.optLong("t"), m.optLong("created"), m.optBoolean("pdfDirty"), m.optInt("rev"), m.optBoolean("assetsDirty"), m.optBoolean("fav"),
                    m.optJSONArray("tags")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet(), m.optBoolean("locked"))
            }
        }
        o.optJSONObject("folders")?.let { f ->
            f.keys().forEach { k -> val m = f.getJSONObject(k); folders[k] = FolderMeta(m.optBoolean("dirty"), m.optBoolean("deleted")) }
        }
        folders.remove("")   // 0.9.0 took the laptop's home-page entry for a folder with no name
    }

    @Synchronized fun save() {
        val n = JSONObject(); notes.forEach { (k, m) ->
            n.put(k, JSONObject().put("dirty", m.dirty).put("deleted", m.deleted).put("serverMtime", m.serverMtime)
                .put("t", m.t).put("created", m.created).put("pdfDirty", m.pdfDirty).put("rev", m.rev).put("assetsDirty", m.assetsDirty).put("fav", m.fav)
                .put("tags", JSONArray(m.tags.toList())).put("locked", m.locked))
        }
        val f = JSONObject(); folders.forEach { (k, m) -> f.put(k, JSONObject().put("dirty", m.dirty).put("deleted", m.deleted)) }
        atomicWrite(metaFile, JSONObject().put("notes", n).put("folders", f).toString())
    }

    fun file(r: NoteRef) = File(root, "${r.path}.json")
    fun pdfFile(r: NoteRef) = File(root, "${r.path}.pdf")
    fun assets(r: NoteRef) = File(root, "${r.path}.assets")
    fun thumbFile(r: NoteRef) = File(thumbs, "${r.id.hashCode().toUInt()}.jpg")

    fun ref(id: String) = NoteRef(id.substringBeforeLast('/', ""), id.substringAfterLast('/'))   // no '/' = Home note

    /** Pulls "tags":["a","b"] out of a note's raw JSON without a full parse — mirrors the `fav` contains()
     *  check below; safe because tag names are restricted to TAG_NAME_RE (no quotes/commas to escape). */
    private fun extractTags(json: String) = TAGS_RE.find(json)?.groupValues?.get(1)
        ?.let { body -> STR_RE.findAll(body).map { it.groupValues[1] }.toSet() } ?: emptySet()

    fun isWeb(r: NoteRef) = file(r).takeIf { it.exists() }?.readText()?.contains("\"web\":{") == true
    @Synchronized fun load(r: NoteRef): Doc = file(r).takeIf { it.exists() }?.let { Doc.from(it.readText()) } ?: Doc()

    /** Local edit: write the note, mark it for sync. */
    fun write(r: NoteRef, d: Doc) = write(r, d.toJson().toString())

    /** Takes the note already serialised: the editor snapshots on the UI thread, where the
     *  stroke list is mutated, and hands only the string to the IO thread. */
    @Synchronized fun write(r: NoteRef, json: String) {
        file(r).parentFile?.mkdirs()
        atomicWrite(file(r), json)
        val m = notes.getOrPut(r.id) { NoteMeta() }
        // the canvas saved a copy older than the one last pulled: upload it as based on what it held so the laptop merges
        if (r == Editing.current && Editing.loadedBase > 0 && Editing.loadedBase < m.serverMtime) m.serverMtime = Editing.loadedBase
        m.dirty = true; m.deleted = false; m.t = System.currentTimeMillis(); m.rev++
        m.fav = json.contains("\"fav\":true")
        m.tags = extractTags(json)
        m.locked = json.contains("\"locked\":true")
        save()
    }

    /** A copy pulled from the laptop: not dirty. */
    @Synchronized fun writeFromServer(r: NoteRef, json: String, mtime: Double) {
        file(r).parentFile?.mkdirs()
        atomicWrite(file(r), json)
        val m = notes.getOrPut(r.id) { NoteMeta(created = (mtime * 1000).toLong()) }
        m.dirty = false; m.deleted = false; m.serverMtime = mtime; m.t = (mtime * 1000).toLong()
        m.fav = json.contains("\"fav\":true")
        m.tags = extractTags(json)
        m.locked = json.contains("\"locked\":true")
        thumbFile(r).delete()
        save()
    }

    @Synchronized fun delete(r: NoteRef) {
        val m = notes[r.id] ?: return
        file(r).delete(); pdfFile(r).delete(); pdfPwFile(pdfFile(r)).delete(); thumbFile(r).delete(); assets(r).deleteRecursively()
        if (m.serverMtime > 0) { m.deleted = true; m.dirty = true } else notes.remove(r.id)
        save(); changed()
    }

    /** Rename and/or move to another folder. Syncs as a new note plus a delete of the old one. */
    @Synchronized fun rename(r: NoteRef, to: String, folder: String = r.folder): NoteRef {
        val nr = NoteRef(folder, to)
        if (nr.id == r.id) return r
        val d = load(r)
        val hadPdf = pdfFile(r).exists()
        if (hadPdf) pdfFile(r).copyTo(pdfFile(nr), overwrite = true)
        if (pdfPwFile(pdfFile(r)).exists()) pdfPwFile(pdfFile(r)).copyTo(pdfPwFile(pdfFile(nr)), overwrite = true)
        if (assets(r).exists()) assets(r).copyRecursively(assets(nr), overwrite = true)
        write(nr, d)
        notes[nr.id]?.let { it.pdfDirty = hadPdf; it.assetsDirty = assets(nr).exists(); it.created = notes[r.id]?.created ?: it.created }
        delete(r)
        save(); changed()
        return nr
    }

    /** Move a folder (with everything under it) into `parent` ("" = top level). Null if the name is taken. */
    @Synchronized fun moveFolder(from: String, parent: String): String? {
        val to = (if (parent.isEmpty()) "" else "$parent/") + from.substringAfterLast('/')
        if (to == from || to.startsWith("$from/") || to in allFolders()) return null
        for (r in liveNotes().filter { it.folder == from || it.folder.startsWith("$from/") })
            rename(r, r.name, to + r.folder.removePrefix(from))
        for (f in allFolders().filter { it == from || it.startsWith("$from/") }) {
            val nf = to + f.removePrefix(from)
            folders[nf] = FolderMeta(dirty = true); File(root, nf).mkdirs()
            folders[f] = FolderMeta(dirty = true, deleted = true)
        }
        save(); changed()
        return to
    }

    @Synchronized fun addFolder(path: String) { folders[path] = FolderMeta(dirty = true); File(root, path).mkdirs(); save(); changed() }
    @Synchronized fun removeFolder(path: String) { folders[path] = FolderMeta(dirty = true, deleted = true); File(root, path).delete(); save(); changed() }

    /** Every live folder path, including parents implied by nested folders and notes. */
    @Synchronized fun allFolders(): List<String> {
        val all = folders.filter { !it.value.deleted && !it.key.split('/').any { p -> p.endsWith(".assets") } }.keys.toMutableSet()
        liveNotes().forEach { if (it.folder.isNotEmpty()) all += it.folder }   // "" is the home page, not a folder
        for (f in all.toList()) { var p = f.substringBeforeLast('/', ""); while (p.isNotEmpty()) { all += p; p = p.substringBeforeLast('/', "") } }
        return all.sorted()
    }

    @Synchronized fun liveNotes(): List<NoteRef> = notes.filter { !it.value.deleted }.keys.map { ref(it) }

    fun meta(r: NoteRef) = notes[r.id]

    fun dirtyCount() = synchronized(this) { notes.count { it.value.dirty } + folders.count { it.value.dirty } }

    private fun atomicWrite(f: File, s: String) {
        val tmp = File(f.path + ".tmp"); tmp.writeText(s); tmp.renameTo(f)
    }
}
