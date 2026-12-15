package home.sai.ink

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** One 56 dp glass bar for Home: logo + Ink + sync dot + tabs (or breadcrumbs inside a folder, or the active tag) + Search / Mind / Tags / View / Settings, all icon-only.
 *  There is no sidebar: Tags (list + manage) and View (grid/list, sort) open glass popups from this bar; Folders/Recent/Favourites/Bin are the tabs; Settings is the gear.
 *  While notes are picked it turns into the multi-select bar (same slot, cross-faded). */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun HomeBar(
    haze: HazeState, modifier: Modifier = Modifier,
    picked: Int, folder: String?, tab: String, tagFilter: String?,
    syncLabel: String, syncOk: Boolean,
    onTab: (String) -> Unit, onFolder: (String?) -> Unit, onClearTag: () -> Unit, onSync: () -> Unit, onSearch: () -> Unit, onMind: () -> Unit, onTags: () -> Unit, onView: () -> Unit, onSettings: () -> Unit, onTodo: () -> Unit = {},
    onClearPick: () -> Unit, onMove: () -> Unit, onExport: () -> Unit, onDelete: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    BoxWithConstraints(modifier.fillMaxWidth().height(56.dp).glass(RoundedCornerShape(28.dp), haze)) {
        val wide = maxWidth >= 900.dp
        val mid = maxWidth >= 560.dp
        CompositionLocalProvider(LocalGlassNested provides true) { Crossfade(picked > 0, Modifier.fillMaxSize(), animationSpec = Motion.short(), label = "homeBar") { selecting ->
            if (selecting) Row(Modifier.fillMaxSize().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassIconButton(R.drawable.nw_cross, "Clear selection", onClearPick)
                Text("$picked selected", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).padding(start = 12.dp))
                GlassButtonGroup("Selected notes", haze = null, tint = Color.White, alpha = 0.08f) {
                    GlassGroupItem(R.drawable.nw_folder_outline, "Move", onMove)
                    GlassGroupItem(R.drawable.nw_share, "Export", onExport)
                    GlassGroupSeparator()
                    GlassGroupItem(R.drawable.nw_trash, "Delete", onDelete)
                }
            } else Row(Modifier.fillMaxSize().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                // The logo is the sync indicator: white when connected, frosty light red on a red-tinted glass pill when not (260 ms cross-fade, no blinking).
                // Tap = sync now; long-press says the state in words (also its contentDescription).
                val bad = !syncOk
                val logoTint by androidx.compose.animation.animateColorAsState(if (bad) Color(0xFFFF8A8A).copy(alpha = 0.85f) else Color.White, Motion.std(), label = "logoTint")
                val pillBg by androidx.compose.animation.animateColorAsState(if (bad) Color(0xFFFF8A8A).copy(alpha = 0.16f) else Color.Transparent, Motion.std(), label = "logoPill")
                val pillRim by androidx.compose.animation.animateColorAsState(if (bad) Color(0xFFFFB0B0).copy(alpha = 0.40f) else Color.Transparent, Motion.std(), label = "logoRim")
                val state = if (bad) "Not connected to the laptop" else "Synced"
                val lv = androidx.compose.ui.platform.LocalView.current
                val lctx = androidx.compose.ui.platform.LocalContext.current
                Box(Modifier.size(40.dp).clip(CircleShape).background(pillBg).border(1.dp, pillRim, CircleShape)
                    .semantics { contentDescription = "Ink, $state. $syncLabel. Tap to sync now" }
                    .combinedClickable(onLongClick = { Haptics.heavy(lv); GlassToast.makeText(lctx, "$state · $syncLabel", android.widget.Toast.LENGTH_SHORT).show() }, onClick = { Haptics.tick(lv); onSync() }),
                    contentAlignment = Alignment.Center) {
                    // the stroke sits inside the adaptive-icon safe zone, so draw the 108-unit canvas at 60 dp inside the box (~24 dp on screen)
                    Image(painterResource(R.drawable.ic_logo_fg), null, Modifier.requiredSize(60.dp), colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(logoTint))
                }
                if (mid) Text("Ink", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 6.dp))
                Box(Modifier.weight(1f).padding(horizontal = 4.dp), contentAlignment = Alignment.CenterStart) {
                    if (tagFilter != null) GlassChip(onClearTag, { Text("# $tagFilter", maxLines = 1) }, selected = true, trailingIcon = { Ic(R.drawable.nw_cross_small, 16.dp) })
                    else if (folder == null) GlassTabs(
                        listOf(GlassTab("folders", "Folders", R.drawable.nw_folder_outline), GlassTab("recent", "Recent", R.drawable.nw_history),
                            GlassTab("fav", "Favourites", R.drawable.nw_star_outline), GlassTab("bin", "Bin", R.drawable.nw_trash)), tab, onTab, labels = wide)
                    else Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                        GlassIconButton(R.drawable.nw_home, "Home", { onFolder(null) }, size = GlassSize.Sm)
                        val segs = folder.split('/')
                        segs.forEachIndexed { i, s ->
                            Ic(R.drawable.nw_chevron_right, 16.dp, cs.onSurfaceVariant)
                            Text(s, Modifier.clip(RoundedCornerShape(50)).clickable { onFolder(segs.take(i + 1).joinToString("/")) }.padding(horizontal = 8.dp, vertical = 6.dp), maxLines = 1,
                                style = MaterialTheme.typography.labelLarge, color = if (i == segs.lastIndex) cs.onSurface else cs.onSurfaceVariant)
                        }
                    }
                }
                GlassButtonGroup("Home actions", tint = Color.White, alpha = 0.08f) {
                    GlassGroupItem(R.drawable.nw_search, "Search", onSearch)
                    GlassGroupItem(R.drawable.nw_checkbox_checked, "To-do", onTodo)
                    GlassGroupItem(R.drawable.nw_edit, "New Mind note", onMind)   // one tap from anywhere on Home: a fresh canvas in Personal/Mind
                    GlassGroupItem(R.drawable.nw_tag_outline, "Tags", onTags, on = tagFilter != null)
                    GlassGroupItem(R.drawable.nw_three_line_filter, "View and sort", onView)
                    GlassGroupSeparator()
                    GlassGroupItem(R.drawable.nw_gear, "Settings", onSettings)
                }
            }
        } }
    }
}
