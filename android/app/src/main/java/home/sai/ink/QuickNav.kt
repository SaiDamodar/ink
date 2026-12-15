package home.sai.ink

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Wave 29: bottom page strip. Thumbnails render at 120 px and are cached while the strip is open (rebuilt each open, so edits show next time). */
@Composable
fun QuickNav(canvas: NoteCanvas, current: Int, total: Int, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val cache = remember { HashMap<Int, Bitmap>() }
    val st = rememberLazyListState(current)
    Box(modifier.fillMaxSize().background(Color(0x55000000)).clickable(remember { MutableInteractionSource() }, null) { onDismiss() }) {
        GlassSurface(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().pointerInput(Unit) {
            var dy = 0f
            detectVerticalDragGestures(onDragStart = { dy = 0f }, onDragEnd = { if (dy > 40f) onDismiss() }) { _, d -> dy += d }
        }.clickable(remember { MutableInteractionSource() }, null) {}, RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp), cs.surfaceContainer) {
            LazyRow(Modifier.padding(vertical = 10.dp), st, contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                itemsIndexed(List(total) { it }) { _, p ->
                    var bmp by remember(p) { mutableStateOf(cache[p]) }
                    LaunchedEffect(p) { if (bmp == null) bmp = withContext(Dispatchers.Default) { canvas.renderPage(p, 120) }.also { cache[p] = it } }
                    val on = p == current
                    Column(Modifier.clickable { canvas.goPage(p); onDismiss() }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.width(72.dp).aspectRatio(1 / 1.414f).clip(RoundedCornerShape(6.dp)).border(if (on) 3.dp else 1.dp, if (on) cs.primary else cs.outlineVariant, RoundedCornerShape(6.dp))) {
                            bmp?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                        }
                        Text("${p + 1}", style = MaterialTheme.typography.labelMedium, color = if (on) cs.primary else cs.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
        }
    }
}

/** Finger tap swaps pen <-> eraser: eraser goes back to the tool used before it. */
fun fingerTapTool(tool: String): String? = when (tool) {
    "eraser" -> Wave28.prevTool.takeIf { it != "eraser" } ?: "pen"
    "pen", "hl" -> "eraser"
    else -> null
}

/**
 * Notewise popup_canvas_navigation_menu (200 dp wide): Insert / Search / Quick switch. The nav bar itself
 * (view_canvas_navigation_bar: back, sources, overview, new page, search, quick switch, menu) is MainActivity's
 * top bar; this is the overflow popup for it.
 * The editor's menu sheet already carries these entries (Quick switch, Search, Add page); this popup is the compact form for the bar's menu button.
 */
@Composable
fun NavMenuPopup(expanded: Boolean, onDismiss: () -> Unit, onInsert: () -> Unit, onSearch: () -> Unit, onQuickSwitch: () -> Unit) {
    DropdownMenu(expanded, onDismiss, Modifier.width(200.dp)) {
        DropdownMenuItem({ Text("Insert") }, { onDismiss(); onInsert() }, leadingIcon = { Ic(R.drawable.nw_plus_square, 20.dp) })
        DropdownMenuItem({ Text("Search") }, { onDismiss(); onSearch() }, leadingIcon = { Ic(R.drawable.nw_search, 20.dp) })
        DropdownMenuItem({ Text("Quick switch") }, { onDismiss(); onQuickSwitch() }, leadingIcon = { Ic(R.drawable.nw_stack, 20.dp) })
    }
}
