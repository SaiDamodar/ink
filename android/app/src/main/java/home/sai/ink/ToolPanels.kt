package home.sai.ink

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Wave 33: one Notewise-style details panel per toolbar tool (docs/notewise-ui, fragment_<tool>_details / _tool_details).
 * The editor shows this when a tool is re-tapped (insert tools: on first tap). Each tool's panel lives in its own file:
 * ToolPanelsInk.kt (pen, hl, eraser, lasso, laser), ToolPanelsText.kt (text, sticky), ToolPanelsInsert.kt (sticker, image,
 * table, tape), ToolPanelsShape.kt (shape, ruler, zoom). Shared look: PanelKit.kt.
 */
@Composable
fun NwToolPanel(tool: String, prefs: Prefs, canvas: NoteCanvas, modifier: Modifier, onClose: () -> Unit, onChanged: () -> Unit,
                actions: Map<String, () -> Unit> = emptyMap()): Boolean {
    val p = ToolPanelArgs(prefs, canvas, modifier, onClose, onChanged, actions)
    when (tool) {
        "pen" -> PenToolPanel(p); "hl" -> HighlighterToolPanel(p); "eraser" -> EraserToolPanel(p); "lasso" -> LassoToolPanel(p); "laser" -> LaserToolPanel(p)
        "text" -> TextToolPanel(p); "sticky" -> StickyToolPanel(p)
        "sticker" -> StickerToolPanel(p); "image" -> ImageToolPanel(p); "table" -> TableToolPanel(p); "tape" -> TapeToolPanel(p)
        "shape" -> ShapeToolPanel(p); "ruler" -> RulerToolPanel(p); "zoom" -> ZoomToolPanel(p)
        else -> return false
    }
    return true
}

/** Everything a panel needs. onChanged = prefs changed (redraw toolbar/preview); onClose = dismiss. */
/** actions: editor-owned operations a panel can trigger (pickers, inserts…), keyed by name — filled at the NwToolPanel call in MainActivity. */
class ToolPanelArgs(val prefs: Prefs, val canvas: NoteCanvas, val modifier: Modifier, val onClose: () -> Unit, val onChanged: () -> Unit,
                    val actions: Map<String, () -> Unit> = emptyMap())
