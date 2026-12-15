package home.sai.ink

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp

/**
 * The editor's toolbar for a web-page note: same three glass bars in the same places (home / quick switch / undo / redo on the
 * left; hand + the drawing tools in the user's saved order + options chevron in the middle, with the pen / highlighter / eraser
 * quick strip beneath; page-dark, ⋯ and minimise on the right), built from the editor's own Bar / ToolBtn / QuickBar.
 * Only tools that work over a page are shown (hand, pen, highlighter, eraser); web-only actions (reader, reload) live in ⋯.
 * [topInset] reports how many px the bars cover so the page can start below them (0 when minimised).
 */
@Composable
fun BoxScope.WebBars(
    prefs: Prefs, tool: String, onTool: (String) -> Unit, canUndo: Boolean, canRedo: Boolean, onUndo: () -> Unit, onRedo: () -> Unit,
    onHome: () -> Unit, quickSwitch: Boolean, onQuickSwitch: () -> Unit, dark: Boolean, onDark: () -> Unit,
    reader: Boolean, onReader: () -> Unit, onReload: () -> Unit, minimal: Boolean, onMinimal: (Boolean) -> Unit,
    optsOpen: Boolean, onOpts: (Boolean) -> Unit, optTick: Int, onOptChange: () -> Unit, topInset: (Float) -> Unit,
) {
    val density = androidx.compose.ui.platform.LocalContext.current.resources.displayMetrics.density
    val top = Modifier.statusBarsPadding().padding(12.dp)
    val barsIn = fadeIn(tween(200)) + scaleIn(tween(220), initialScale = 0.92f)
    val barsOut = fadeOut(tween(160)) + scaleOut(tween(180), targetScale = 0.92f)
    val enter = fadeIn(tween(180)) + expandVertically(tween(220), expandFrom = Alignment.Top)
    val exit = fadeOut(tween(150)) + shrinkVertically(tween(200), shrinkTowards = Alignment.Top)
    SideEffect { if (minimal) topInset(0f) }
    var menu by remember { mutableStateOf(false) }

    AnimatedVisibility(minimal, top.align(Alignment.TopStart), enter = barsIn, exit = barsOut) {
        Bar {
            ToolBtn(R.drawable.nw_expand_up_down) { onMinimal(false) }
            ToolBtn(R.drawable.nw_stack, quickSwitch) { onQuickSwitch() }
            ToolBtn(R.drawable.nw_dark_mode, dark) { onDark() }
        }
    }
    AnimatedVisibility(!minimal, top.align(Alignment.TopStart), enter = barsIn, exit = barsOut) {
        Bar {
            ToolBtn(R.drawable.nw_home) { onHome() }
            ToolBtn(R.drawable.nw_stack, quickSwitch) { onQuickSwitch() }
            ToolBtn(R.drawable.nw_undo, enabled = canUndo) { onUndo() }
            ToolBtn(R.drawable.nw_redo, enabled = canRedo) { onRedo() }
        }
    }
    AnimatedVisibility(!minimal, top.align(Alignment.TopCenter), enter = barsIn, exit = barsOut) {
        Column(Modifier.padding(start = 190.dp, end = 180.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.onGloballyPositioned { topInset(it.positionInRoot().y + it.size.height + 8 * density) }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Bar {
                    Row(Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                        ToolBtn(R.drawable.nw_hand, tool == "hand") { onTool("hand") }   // stylus taps the page instead of drawing
                        val icons = mapOf("pen" to R.drawable.nw_tool_pen, "hl" to R.drawable.nw_tool_highlighter, "eraser" to R.drawable.nw_tool_eraser)
                        Wave23.order(prefs).filter { it in icons }.forEach { k -> ToolBtn(icons.getValue(k), tool == k) { onTool(k) } }
                    }
                    ToolBtn(if (optsOpen) R.drawable.nw_chevron_up else R.drawable.nw_chevron_down) { onOpts(!optsOpen) }
                }
                AnimatedVisibility(optsOpen && tool in setOf("pen", "hl", "eraser"), enter = enter, exit = exit) {
                    key(tool) { QuickBar(tool, prefs, onChange = onOptChange, onSettings = null, onClear = null, onClose = { onOpts(false) }, tick = optTick) }
                }
            }
        }
    }
    AnimatedVisibility(!minimal, top.align(Alignment.TopEnd), enter = barsIn, exit = barsOut) {
        Bar {
            ToolBtn(R.drawable.nw_dark_mode, dark) { onDark() }
            Box {
                ToolBtn(R.drawable.nw_three_dot_more, menu || reader) { menu = true }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Reader view") }, { menu = false; onReader() }, leadingIcon = { Ic(R.drawable.nw_text_format) },
                        trailingIcon = { if (reader) Ic(R.drawable.nw_check, 18.dp) })
                    DropdownMenuItem({ Text("Reload page") }, { menu = false; onReload() }, leadingIcon = { Ic(R.drawable.nw_refresh) })
                }
            }
            ToolBtn(R.drawable.nw_expand_up_down) { onMinimal(true) }
        }
    }
}
