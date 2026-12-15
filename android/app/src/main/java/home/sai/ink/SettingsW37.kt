package home.sai.ink

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.*

/** Wave 37 prefs, kept out of Prefs (Sync.kt) so parallel edits don't collide. */
object W37 {
    private fun sp(c: Context) = c.getSharedPreferences("ink", Context.MODE_PRIVATE)
    val NAME_FORMATS = listOf("yyyy-MM-dd HHmm" to "Date and time", "yyyy-MM-dd" to "Date", "dd MMM yyyy" to "Day Month Year", "'Untitled'" to "Untitled")
    fun nameFormat(c: Context) = sp(c).getString("newNoteFmt", NAME_FORMATS[0].first)!!
    fun noteName(c: Context) = SimpleDateFormat(nameFormat(c), Locale.US).format(Date())
    fun flag(c: Context, k: String, d: Boolean) = sp(c).getBoolean(k, d)
    fun setFlag(c: Context, k: String, v: Boolean) = sp(c).edit().putBoolean(k, v).apply()
    fun set(c: Context, k: String, v: String) = sp(c).edit().putString(k, v).apply()
}

/** Notes / Snap to align / Manage storage / Debug groups of app.md + snap.md. Every snap switch is read by NoteCanvas (snapFlag). */
@Composable
fun SettingsW37(prefs: Prefs, store: Store) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    key(tick) {
        Group("Notes") {
            ChoiceRow("New note name", W37.NAME_FORMATS, W37.nameFormat(ctx)) { W37.set(ctx, "newNoteFmt", it); tick++ }
            Text("Preview: ${W37.noteName(ctx)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
        }
        Group("Snap to align") {
            SwitchRow("Snap to page guideline", null, W37.flag(ctx, "snapGuide", true)) { W37.setFlag(ctx, "snapGuide", it); tick++ }
            SwitchRow("Snap to object", null, prefs.snapToObjects) { prefs.snapToObjects = it; tick++ }
            SwitchRow("Snap to angle", null, W37.flag(ctx, "snapAngle", true)) { W37.setFlag(ctx, "snapAngle", it); tick++ }
            SwitchRow("Snap to aspect ratio", "For shape, image, textbox, sticky note and table, snap to 1:1 or keep the original ratio", W37.flag(ctx, "snapAspect", true)) { W37.setFlag(ctx, "snapAspect", it); tick++ }
            SwitchRow("Snap to ruler graduation", null, W37.flag(ctx, "snapRuler", true)) { W37.setFlag(ctx, "snapRuler", it); tick++ }
            SwitchRow("Snap to shape frame", "Use both the shape frame and its default constraint when snapping", W37.flag(ctx, "snapFrame", false)) { W37.setFlag(ctx, "snapFrame", it); tick++ }
        }
        Group("Toolbox") { ToolboxSettingsRow(prefs) }
        Group("Manage storage") {
            Wave27.StorageRow(ctx, store)
            ListItem({ Text("Clear cache") }, supportingContent = { Text("Cache helps improve app performance. Notes are not touched") },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent), modifier = Modifier.clickable {
                    ctx.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
                    GlassToast.makeText(ctx, "Cache cleared", android.widget.Toast.LENGTH_SHORT).show(); tick++
                })
        }
        Group("Debug") {
            ListItem({ Text("Version: ${BuildConfigCompat.version(ctx)} (${BuildConfigCompat.code(ctx)})") }, supportingContent = { Text("Tap to copy debug info") },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent), modifier = Modifier.clickable {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("Ink debug", "Ink ${BuildConfigCompat.version(ctx)} (${BuildConfigCompat.code(ctx)}) · ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE} · ${store.liveNotes().size} notes"))
                })
        }
    }
}
