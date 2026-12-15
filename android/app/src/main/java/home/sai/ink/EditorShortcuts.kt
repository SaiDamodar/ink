package home.sai.ink

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type

/**
 * Physical-keyboard shortcuts for the editor (BACKLOG "Keyboard shortcuts", Notewise ref
 * `com.yygg.note.app.canvas.CanvasActivity.onKeyDown`, decompiled findings): Notewise maps Ctrl+F / Ctrl+Q to
 * open search, Ctrl+E to export, PageUp/PageDown + arrow keys + Alt+Left/Right to page navigation, and
 * Ctrl+1..9 to switch to the Nth toolbar tool (undo/redo has no plain-keyboard combo there — only per-OEM pen
 * buttons: Xiaomi KEYCODE_BUTTON_L1/R1, Lenovo 600/601, Samsung Ctrl+Shift+A/B). Ink keeps the combos it can
 * attribute one-to-one (Ctrl+F search, PageUp/PageDown nav, Ctrl +/- zoom) and adds the two everyone expects
 * on a physical keyboard that Notewise's decompile has no evidence for either way — Ctrl+Z undo, Ctrl+Shift+Z
 * / Ctrl+Y redo — instead of Notewise's per-OEM pen-button-only scheme. Tool switching swaps Notewise's
 * Ctrl+1..9 (toolbar index, fragile the moment the toolbar order changes) for plain letter mnemonics
 * (P/E/H/L/T), gated off while the search bar is open so its own typing isn't eaten.
 *
 * Ctrl+C/X/V (Notewise clipboard) are deliberately NOT wired here: NoteCanvas has no copy/cut/paste API yet.
 * See the report for the two-line hookup once `canvas.copySelection/cutSelection/paste` exists.
 */
fun handleEditorShortcut(
    event: KeyEvent,
    searchOpen: Boolean,
    onOpenSearch: () -> Unit,
    onEscape: () -> Unit,
    onTool: (String) -> Unit,
    canvas: NoteCanvas,
    zoom: Float,
): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    val ctrl = event.isCtrlPressed
    return when {
        ctrl && event.key == Key.C -> { canvas.copySelection(); true }
        ctrl && event.key == Key.X -> { canvas.cutSelection(); true }
        ctrl && event.key == Key.V -> { canvas.pasteClipboard(); true }
        ctrl && event.key == Key.Z && !event.isShiftPressed -> { canvas.undo(); true }
        ctrl && (event.key == Key.Y || (event.key == Key.Z && event.isShiftPressed)) -> { canvas.redo(); true }
        ctrl && event.key == Key.F -> { onOpenSearch(); true }
        ctrl && (event.key == Key.Plus || event.key == Key.Equals || event.key == Key.NumPadAdd) -> { canvas.setZoom((zoom + 0.25f).coerceAtMost(4f)); true }
        ctrl && (event.key == Key.Minus || event.key == Key.NumPadSubtract) -> { canvas.setZoom((zoom - 0.25f).coerceAtLeast(0.5f)); true }
        event.key == Key.PageUp -> { canvas.goPage(canvas.currentPage() - 1); true }
        event.key == Key.PageDown -> { canvas.goPage(canvas.currentPage() + 1); true }
        event.key == Key.Escape -> { onEscape(); true }
        !ctrl && !searchOpen && event.key == Key.P -> { onTool("pen"); true }
        !ctrl && !searchOpen && event.key == Key.E -> { onTool("eraser"); true }
        !ctrl && !searchOpen && event.key == Key.H -> { onTool("hl"); true }
        !ctrl && !searchOpen && event.key == Key.L -> { onTool("lasso"); true }
        !ctrl && !searchOpen && event.key == Key.T -> { onTool("text"); true }
        else -> false
    }
}
