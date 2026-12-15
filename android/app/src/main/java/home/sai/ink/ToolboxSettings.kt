package home.sai.ink

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

/**
 * Toolbox settings page (fragment_toolbox_settings_dialog + view_toolbox_manage_*): "Toolbox position" row, the tools in the
 * toolbox (hide button + reorder), the hidden tools ("No tools added" when empty), "Reset to default". Reads and writes the same
 * prefs the in-editor toolbar customiser uses (Prefs.toolOrder / toolbarPos). Reorder is up/down, not drag.
 */
private val POSITIONS = listOf("Top", "Bottom", "Left", "Right")

@Composable
fun ToolboxSettingsRow(prefs: Prefs) {
    var open by remember { mutableStateOf(false) }
    ListItem({ Text("Toolbox") }, supportingContent = { Text("Show, hide and reorder tools; toolbox position") },
        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent), modifier = Modifier.clickable { open = true })
    if (open) Dialog({ open = false }, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { ToolboxSettingsPage(prefs) { open = false } }
    }
}

@Composable
fun ToolboxSettingsPage(prefs: Prefs, onBack: () -> Unit) {
    val all = Wave23.TOOLS.map { it.first }; val names = Wave23.TOOLS.toMap()
    var shown by remember { mutableStateOf((prefs.toolOrder ?: all).filter { it in all }) }
    var posMenu by remember { mutableStateOf(false) }; var pos by remember { mutableIntStateOf(prefs.toolbarPos) }
    fun save(l: List<String>) { shown = l; prefs.toolOrder = l; Wave23.toolVer++ }
    fun move(i: Int, d: Int) { val j = i + d; if (j in shown.indices) save(shown.toMutableList().also { val t = it[i]; it[i] = it[j]; it[j] = t }) }
    val hidden = all.filter { it !in shown }
    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onBack) { Ic(R.drawable.nw_back) }
            Text("Toolbox", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton({ prefs.toolOrder = null; shown = all; Wave23.toolVer++ }) { Ic(R.drawable.nw_reset, 18.dp); Spacer(Modifier.width(6.dp)); Text("Reset to default") }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Box {
                ListItem({ Text("Toolbox position") }, trailingContent = { Row(verticalAlignment = Alignment.CenterVertically) { Text(POSITIONS[pos]); Ic(R.drawable.nw_expand_up_down, 18.dp) } },
                    modifier = Modifier.clickable { posMenu = true })
                DropdownMenu(posMenu, { posMenu = false }, Modifier.widthIn(min = 200.dp)) {
                    POSITIONS.forEachIndexed { i, s -> DropdownMenuItem({ Text(s) }, { pos = i; prefs.toolbarPos = i; posMenu = false }, trailingIcon = { if (i == pos) Ic(R.drawable.nw_check, 18.dp) }) }
                }
            }
            HorizontalDivider()
            Text("Tools in toolbox", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall)
            Text(if (shown.isEmpty()) "No tools added" else "Tap the eye to hide a tool; use the arrows to reorder.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            shown.forEachIndexed { i, id ->
                Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(names[id] ?: id, Modifier.weight(1f))
                    IconButton({ save(shown - id) }) { Ic(R.drawable.nw_eye_slash, 20.dp) }
                    IconButton({ move(i, -1) }, enabled = i > 0) { Ic(R.drawable.nw_chevron_up, 20.dp) }
                    IconButton({ move(i, 1) }, enabled = i < shown.size - 1) { Ic(R.drawable.nw_chevron_down, 20.dp) }
                }
            }
            Text("Hidden tools", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleSmall)
            if (hidden.isEmpty()) Text("No tools added", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            hidden.forEach { id ->
                Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(names[id] ?: id, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton({ save(shown + id) }) { Text("Add") }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
