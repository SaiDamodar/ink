package home.sai.ink

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * User templates: filesDir/templates/<name>.json = {"tpl": {kind,bg,density,lw,date}, "strokes": [...], "elements": [...]}
 * (page 0 of the source note, plain note JSON). Applying one yields a Tpl whose `layer` holds strokes+elements,
 * drawn by NoteCanvas.drawPaper as a fixed background on every page.
 */
object CustomTemplates {
    private fun dir(ctx: Context) = File(ctx.filesDir, "templates").apply { mkdirs() }
    private fun file(ctx: Context, name: String) = File(dir(ctx), "$name.json")

    fun names(ctx: Context): List<String> = dir(ctx).listFiles { f -> f.extension == "json" }?.map { it.nameWithoutExtension }?.sorted() ?: emptyList()

    fun save(ctx: Context, name: String, tpl: Tpl, layer: JSONObject) {
        val o = JSONObject().put("tpl", tpl.copy(layer = "").toJson())
            .put("strokes", layer.optJSONArray("strokes") ?: JSONArray()).put("elements", layer.optJSONArray("elements") ?: JSONArray())
        file(ctx, name).writeText(o.toString())
    }

    fun load(ctx: Context, name: String): Tpl? = runCatching {
        val o = JSONObject(file(ctx, name).readText())
        val layer = JSONObject().put("strokes", o.optJSONArray("strokes") ?: JSONArray()).put("elements", o.optJSONArray("elements") ?: JSONArray())
        Tpl.from(o.optJSONObject("tpl")).copy(layer = layer.toString())
    }.getOrNull()

    fun rename(ctx: Context, old: String, new: String) { file(ctx, old).renameTo(file(ctx, new)) }
    fun delete(ctx: Context, name: String) { file(ctx, name).delete() }
}
