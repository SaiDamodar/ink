@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package home.sai.ink

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

/** What the selection control needs from the editor screen: the canvas plus the dialogs/state that live in MainActivity. */
class SelEnv(
    val ctx: Context, val canvas: NoteCanvas, val store: Store, val ref: NoteRef, val prefs: Prefs, val scope: CoroutineScope,
    val angle: Float?, val onAngle: () -> Unit, val onLayers: () -> Unit, val onFormula: (Element) -> Unit, val onCrop: (Element) -> Unit,
    val onEditText: (Element) -> Unit, val tableCell: Triple<String, Int, Int>?, val tableRange: Pair<String, IntArray>?, val clearRange: () -> Unit,
    val onSticker: () -> Unit, val onLink: () -> Unit, val linkVer: Int, val bumpLink: () -> Unit, val onMagic: (RectF?) -> Unit,
    val onOcr: (String?) -> Unit, val onConvert: (String) -> Unit,
)

private val STROKES = listOf("#f2f2f2", "#000000", "#e5332a", "#5ecaf9", "#5ece3c", "#f6ca45")
private val FILLS = listOf("#fde68a", "#bbf7d0", "#bfdbfe", "#fbcfe8")
private val TAPES = listOf("#6e8cc8", "#e5a64a", "#7cb87c", "#c77dba")
private val BORDERS = listOf("#141414", "#f2f2f2", "#e5332a", "#5ecaf9", "#5ece3c", "#f6ca45")
private val LINE_TYPES = listOf("solid" to R.drawable.nw_line_solid, "dot" to R.drawable.nw_line_dotted, "dash" to R.drawable.nw_line_dashed_long, "dashdot" to R.drawable.nw_line_dotted_dashed)
private val HEAD_ICON = mapOf("none" to R.drawable.nw_line_head_none, "arrow" to R.drawable.nw_line_head_arrow, "tri" to R.drawable.nw_line_head_triangle,
    "circle" to R.drawable.nw_line_head_circle, "rect" to R.drawable.nw_line_head_rectangle)
private val SHAPE_CLOSED = setOf("rect", "ellipse", "tri", "poly")

/** One Notewise-style selection control for every selection kind: [el] = a single element, null = the lasso's strokes (and [count] of them). */
@Composable
fun SelectionControl(env: SelEnv, el: Element?, count: Int, scroll: Boolean) {
    var details by remember { mutableStateOf(false) }
    Bar(scroll) {
        if (el == null) { Text("$count", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 10.dp)); LassoOps(env) }
        else ElementOps(env, el) { details = true }
    }
    if (details && el != null && el.type in setOf("text", "sticky")) DetailsDialog(env, el) { details = false }
}

// ---------------------------------------------------------------- building blocks

@Composable
private fun Btn(on: Boolean = false, enabled: Boolean = true, onClick: () -> Unit, glyph: @Composable () -> Unit) =
    Box(Modifier.padding(horizontal = 1.dp).size(36.dp).clip(CircleShape).background(if (on) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
        .clickable(enabled, onClick = onClick), Alignment.Center) { CompositionLocalProvider(LocalContentColor provides LocalContentColor.current.copy(alpha = if (enabled) 1f else .38f), glyph) }

@Composable
private fun SB(icon: Int, on: Boolean = false, enabled: Boolean = true, tint: Color? = null, onClick: () -> Unit) =
    Btn(on, enabled, onClick) { if (tint != null) Ic(icon, 18.dp, tint) else Ic(icon, 18.dp) }

/** Button that opens a small popover (Notewise popup_*): [content] gets a `close` callback. */
@Composable
private fun Pop(glyph: @Composable () -> Unit, width: androidx.compose.ui.unit.Dp = 280.dp, content: @Composable ColumnScope.(close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Btn(open, onClick = { open = true }, glyph = glyph)
        DropdownMenu(open, { open = false }) { Column(Modifier.width(width).padding(horizontal = 12.dp)) { content { open = false } } }
    }
}

@Composable
private fun Sep() = Box(Modifier.padding(horizontal = 3.dp).width(2.dp).height(24.dp).background(MaterialTheme.colorScheme.outlineVariant))

/** Colour dot: filled (fill/text colour) or ring (border colour); null = "no colour". */
@Composable
private fun Dot(hex: String?, ring: Boolean = false) {
    val cs = MaterialTheme.colorScheme; val col = hex?.let { Color(parseColour(it)) }
    Box(Modifier.size(20.dp).clip(CircleShape).then(if (ring) Modifier.border(3.dp, col ?: cs.outline, CircleShape) else Modifier.background(col ?: Color.Transparent))
        .border(1.dp, cs.outline, CircleShape), Alignment.Center) { if (col == null) Ic(R.drawable.nw_cross, 12.dp) }
}

@Composable
private fun <T> Chips(opts: List<Pair<T, String>>, sel: T, onPick: (T) -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { opts.forEach { (v, l) -> FilterChip(v == sel, { onPick(v) }, { Text(l) }) } }

@Composable
private fun Item(icon: Int?, text: String, onClick: () -> Unit) = DropdownMenuItem({ Text(text) }, onClick, leadingIcon = icon?.let { { Ic(it, 18.dp) } })

@Composable
private fun LineTypePop(cur: String?, onPick: (String) -> Unit) = Pop({ Ic(LINE_TYPES.firstOrNull { it.first == (cur ?: "solid") }?.second ?: R.drawable.nw_line_solid, 18.dp) }, 80.dp) { close ->
    LINE_TYPES.forEach { (k, ic) -> Box(Modifier.fillMaxWidth().height(42.dp).background(if ((cur ?: "solid") == k) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
        .clickable { onPick(k); close() }, Alignment.Center) { Ic(ic, 24.dp) } }
}

@Composable
private fun WidthPop(w: Float, onPick: (Float) -> Unit) = Pop({ Ic(R.drawable.nw_stroke_width, 18.dp) }) { NwSlider("Thickness", w.coerceIn(1f, 16f), 1f..16f, 0.5f, { "%.1f".format(it) }, onPick) }

private fun alphaOf(h: String?) = if (h != null && h.length == 9) android.graphics.Color.alpha(parseColour(h)) / 255f else 1f
private fun base(h: String?) = h?.let { "#" + it.takeLast(6) }
private fun withAlpha(h: String, a: Float) = if (a >= 1f) "#" + h.takeLast(6) else "#%02x%s".format((a * 255).toInt(), h.takeLast(6))

// ---------------------------------------------------------------- element selections

@Composable
private fun ElementOps(env: SelEnv, el: Element, openDetails: () -> Unit) {
    val c = env.canvas
    fun upd(e: Element) = c.updateElement(e)
    fun updH(e: Element) = c.updateElement(e.copy(h = c.measuredHeight(e)))
    when (el.type) {
        "shape" -> {
            val closed = el.kind in SHAPE_CLOSED
            Pop({ Dot(el.c ?: "#f2f2f2", ring = true) }) { NwColorRow("Border color", STROKES, el.c, onPick = { if (it != null) c.recolourSelection(it) }) }
            if (closed) Pop({ Dot(el.bg) }) {
                NwColorRow("Fill color", listOf<String?>(null) + FILLS, el.bg, onPick = { upd(el.copy(bg = it)) })
                FlowRow { Wave21.ShapeGradient(el) { upd(it) } }
            }
            Sep(); LineTypePop(el.lt) { upd(el.copy(lt = it)) }; WidthPop(el.size) { upd(el.copy(size = it)) }
            if (el.kind in setOf("line", "arrow", "curve")) {
                val h = el.heads ?: if (el.kind == "arrow") "end" else "none"
                Pop({ Ic(R.drawable.nw_line_head_arrow, 18.dp) }) { close -> Chips(listOf("none" to "None", "end" to "End", "both" to "Both"), h) { upd(el.copy(heads = it)); close() } }
            }
            if (closed) Pop({ Ic(R.drawable.nw_shape_constraint, 18.dp) }) { FlowRow { Wave20.ShapeParams(el) { upd(it) } } }
        }
        "text", "sticky" -> {
            SB(R.drawable.nw_edit) { env.onEditText(el) }
            Sep()
            Pop({ Text(el.size.toInt().toString(), style = MaterialTheme.typography.labelLarge) }) { NwSlider("Font size", el.size.coerceIn(10f, 96f), 10f..96f) { updH(el.copy(size = it)) } }
            Pop({ Ic(R.drawable.nw_text_format, 18.dp) }) {
                val fl = RichText.flagsFrom(el.text, el.spans); val bits = listOf(RichText.B, RichText.I, RichText.U, RichText.S)
                fun whole(bit: Int) = updH(el.copy(spans = RichText.toSpans(RichText.toggle(RichText.flagsFrom(el.text, el.spans), 0, el.text.length, bit))))
                NwRow("Style") { NwToggleGroup(listOf(R.drawable.nw_text_bold to "", R.drawable.nw_text_italic to "", R.drawable.nw_text_underlined to "", R.drawable.nw_text_strikethrough to ""),
                    { fl.isNotEmpty() && fl.all { f -> f and bits[it] != 0 } }) { whole(bits[it]) } }
                FlowRow { Wave22.FontPicker(el) { updH(it) } }
            }
            Pop({ Dot(el.c ?: "#f2f2f2") }) { NwColorRow("Color", STROKES, el.c, onPick = { if (it != null) upd(el.copy(c = it)) }) }
            Pop({ Dot(el.bg) }) { NwColorRow(if (el.type == "sticky") "Sticky color" else "Text background", (if (el.type == "sticky") emptyList() else listOf<String?>(null)) + FILLS, base(el.bg), onPick = { upd(el.copy(bg = it?.let { h -> withAlpha(h, alphaOf(el.bg)) })) }) }
            SB(R.drawable.nw_alignment_left, onClick = openDetails)
        }
        "image" -> {
            SB(R.drawable.nw_crop_rect) { env.onCrop(el) }
            SB(R.drawable.nw_crop_circle, el.clip?.optString("shape") == "oval") { upd(el.copy(clip = JSONObject().put("shape", "oval"))) }
            SB(R.drawable.nw_lasso_freeform) { env.onCrop(el) }
            SB(R.drawable.nw_image_segmentation, el.orig != null) { if (el.orig != null) BgRemove.restore(c, el) else BgRemove.remove(env.ctx, c, env.store, env.ref, el) }
            SB(R.drawable.nw_reset, enabled = el.clip != null) { upd(el.copy(clip = null)) }
            Sep()
            Pop({ Dot(el.bc ?: "#141414", ring = true) }) {
                NwColorRow("Border color", BORDERS, el.bc ?: "#141414", onPick = { if (it != null) upd(el.copy(bc = it, bw = if (el.bw == 0f) 3f else el.bw)) })
                NwSlider("Border width", el.bw, 0f..24f) { upd(el.copy(bw = it)) }
            }
            Pop({ Ic(R.drawable.nw_opacity, 18.dp) }) { NwSlider("Opacity", (el.op ?: 100).toFloat(), 10f..100f, format = { "${it.toInt()}%" }) { upd(el.copy(op = if (it >= 100f) null else it.toInt())) } }
            Pop({ Ic(R.drawable.nw_corner_radius, 18.dp) }) { NwSlider("Corner radius", el.rad, 0f..48f) { upd(el.copy(rad = it)) } }
        }
        "table" -> TableOps(env, el)
        "connector" -> {
            Pop({ Dot(el.c ?: "#f2f2f2", ring = true) }) { NwColorRow("Color", STROKES, el.c, onPick = { if (it != null) upd(el.copy(c = it)) }) }
            Sep()
            val hsA = Wave17.headStyle(el, false); val hsB = Wave17.headStyle(el, true); val hl = Wave17.HEAD_STYLES.map { it to it.replaceFirstChar { c -> c.uppercase() } }
            Pop({ Ic(HEAD_ICON[hsA] ?: R.drawable.nw_line_head_arrow, 18.dp) }) { close -> Text("Start head"); Chips(hl, hsA) { upd(Wave17.withHeads(el, it, hsB)); close() } }
            Pop({ Ic(HEAD_ICON[hsB] ?: R.drawable.nw_line_head_arrow, 18.dp) }) { close -> Text("End head"); Chips(hl, hsB) { upd(Wave17.withHeads(el, hsA, it)); close() } }
            LineTypePop(el.lt) { upd(el.copy(lt = it)) }; WidthPop(el.size) { upd(el.copy(size = it)) }
            val rt = el.route ?: "straight"
            Pop({ Ic(R.drawable.nw_connector_type_straight_line, 18.dp) }) { close -> Chips(listOf("straight" to "Straight", "elbow" to "Elbow", "curved" to "Curved"), rt) { upd(el.copy(route = it.takeIf { r -> r != "straight" })); close() } }
            if (el.pts.isNotEmpty()) SB(R.drawable.nw_cut) { upd(Connectors.rebox(el.copy(pts = emptyList()), c.doc.elements)) }
        }
        "tape" -> {
            Pop({ Dot(el.c) }) { NwColorRow("Color", TAPES, el.c, onPick = { if (it != null) upd(el.copy(c = it)) }) }
            Pop({ Ic(R.drawable.nw_stroke_width, 18.dp) }) { Text("Width"); Wave28.TapeWidth(el, env.prefs) { upd(it) } }
            Pop({ Ic(R.drawable.nw_three_line_filter, 18.dp) }) { close -> Text("Pattern"); Chips(listOf<Pair<String?, String>>(null to "None", "dots" to "Dots", "lines" to "Lines", "grid" to "Grid"), el.pat) { upd(el.copy(pat = it)); close() } }
        }
    }
    Sep()
    Btn(onClick = env.onAngle) { Text("${Math.round(env.angle ?: el.rot)}°", style = MaterialTheme.typography.labelMedium) }
    SB(R.drawable.nw_lock_closed) { c.lockSelectedElement() }
    SB(R.drawable.nw_duplicate) { c.duplicateSelectedElement() }
    SB(R.drawable.nw_trash, tint = MaterialTheme.colorScheme.error) { c.deleteSelectedElement() }
    MoreMenu(env, el) { close ->
        @Composable fun row(icon: Int?, text: String, f: () -> Unit) = Item(icon, text) { close(); f() }
        if (el.tex != null) row(R.drawable.nw_edit, "Edit formula") { env.onFormula(el) }
        if (el.type == "image") row(R.drawable.nw_share, "Export image") { if (!Wave17.shareEmbeddedImage(env.ctx, env.store.assets(env.ref), el)) GlassToast.makeText(env.ctx, "Image file missing", Toast.LENGTH_SHORT).show() }
        if (el.type in setOf("text", "sticky") && el.text.isNotBlank()) row(R.drawable.nw_translate, "Translate") { Wave28.translate(env.ctx, el.text) }
        if (el.type == "sticky") row(null, if (Wave20.minimized(el)) "Expand" else "Minimize") { c.updateElement(Wave20.toggleMin(el)) }
        row(null, "Bring forward") { c.reorderSelectedElement(1) }
        row(null, "Send backward") { c.reorderSelectedElement(-1) }
    }
    SB(R.drawable.nw_cross) { c.deselectElement() }
}

/** The ⋯ popup (popup_block_selection_more_menu): flip / order icon row, then labelled rows. [extra] adds kind-specific rows. */
@Composable
private fun MoreMenu(env: SelEnv, el: Element?, extra: @Composable (close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val c = env.canvas
    Box {
        SB(R.drawable.nw_ellipsis) { open = true }
        DropdownMenu(open, { open = false }) {
            Row(Modifier.fillMaxWidth().height(42.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                SB(R.drawable.nw_flip_horizontal) { open = false; c.flipSelection(true) }
                SB(R.drawable.nw_flip_vertical) { open = false; c.flipSelection(false) }
                if (el != null) { SB(R.drawable.nw_bring_to_front) { open = false; c.reorderSelectedElement(100000) }; SB(R.drawable.nw_send_to_back) { open = false; c.reorderSelectedElement(-100000) } }
            }
            if (el != null) Item(null, "Layers") { open = false; env.onLayers() }
            extra { open = false }
        }
    }
}

// ---------------------------------------------------------------- table

@Composable
private fun TableOps(env: SelEnv, el: Element) {
    val tbl = el.tbl ?: return
    val c = env.canvas
    fun u(t: JSONObject) = c.updateElement(el.copy(tbl = t))
    val (tr, tc) = (env.tableCell?.takeIf { it.first == el.id }?.let { it.second to it.third } ?: (0 to 0))
        .let { (r, cc) -> r.coerceIn(0, Table.rows(tbl).size - 1) to cc.coerceIn(0, Table.cols(tbl).size - 1) }
    val rng = env.tableRange?.takeIf { it.first == el.id }?.let { Table.clampRange(tbl, it.second) }
    val r0 = rng?.get(0) ?: tr; val c0 = rng?.get(1) ?: tc; val r1 = rng?.get(2) ?: tr; val c1 = rng?.get(3) ?: tc
    fun styled(isRow: Boolean, bg: String?, hdr: Boolean) = (if (isRow) r0..r1 else c0..c1).fold(tbl) { t, i -> Table.setLineStyle(t, isRow, i, bg, hdr) }
    val (rBg, rHdr) = Table.lineStyle(tbl, true, r0); val (cBg, cHdr) = Table.lineStyle(tbl, false, c0)
    SB(R.drawable.nw_table_row_header, rHdr) { u(styled(true, rBg, !rHdr)) }
    SB(R.drawable.nw_table_column_header, cHdr) { u(styled(false, cBg, !cHdr)) }
    SB(R.drawable.nw_table_merge_cell, enabled = rng != null && (r1 > r0 || c1 > c0)) { u(Table.mergeRange(tbl, rng!!)) }
    SB(R.drawable.nw_table_replicate_cell_width) { u(if (c1 > c0) Table.distribute(tbl, false, c0, c1) else Table.distribute(tbl, false, 0, Int.MAX_VALUE)) }
    SB(R.drawable.nw_table_replicate_cell_height) { u(if (r1 > r0) Table.distribute(tbl, true, r0, r1) else Table.distribute(tbl, true, 0, Int.MAX_VALUE)) }
    SB(R.drawable.nw_table_add_row_above) { u(Table.addRowAbove(tbl, r0)) }
    SB(R.drawable.nw_table_add_row_below) { u(Table.addRowBelow(tbl, r1)) }
    SB(R.drawable.nw_table_add_column_left) { u(Table.addColLeft(tbl, c0)) }
    SB(R.drawable.nw_table_add_column_right) { u(Table.addColRight(tbl, c1)) }
    Sep()
    // the rest of the old table menu: delete, merge/split, cell alignment, row/column colours, table look
    Pop({ Ic(R.drawable.nw_grid_view, 18.dp) }, 300.dp) { close ->
        Item(null, if (r1 > r0) "Delete ${r1 - r0 + 1} rows" else "Delete row") { u(Table.deleteRows(tbl, r0, r1)); env.clearRange(); close() }
        Item(null, if (c1 > c0) "Delete ${c1 - c0 + 1} columns" else "Delete column") { u(Table.deleteCols(tbl, c0, c1)); env.clearRange(); close() }
        Item(null, "Merge right") { u(Table.mergeRight(tbl, tr, tc)); close() }
        Item(null, "Merge down") { u(Table.mergeDown(tbl, tr, tc)); close() }
        Item(null, "Split cells") { u(Table.unmerge(tbl, tr, tc)); close() }
        NwRow("Cell alignment") { NwToggleGroup(listOf(R.drawable.nw_alignment_left to "", R.drawable.nw_alignment_center to "", R.drawable.nw_alignment_right to ""), { false }) { u(Table.setCellAlign(tbl, tr, tc, listOf("l", "c", "r")[it])); close() } }
        for (isRow in listOf(true, false)) {
            val (curBg, curHdr) = if (isRow) rBg to rHdr else cBg to cHdr
            NwColorRow(if (isRow) "Row color" else "Column color", FILLS, curBg, onPick = { col -> u(styled(isRow, if (curBg == col) null else col, curHdr)); close() })
        }
        NwDivider()
        FlowRow { Wave21.TableQuick(el) { c.updateElement(it) }; Wave22.TableAlt(el) { c.updateElement(it) }; Wave27.TableLook(el) { c.updateElement(it) } }
    }
}

// ---------------------------------------------------------------- lasso strokes

@Composable
private fun LassoOps(env: SelEnv) {
    val c = env.canvas; val ctx = env.ctx
    val st = c.selectionStyle(); var rev by remember { mutableStateOf(0) }
    key(rev) {
        Pop({ Dot(st?.c?.let { base(it) } ?: "#f2f2f2", ring = true) }) { NwColorRow("Color", STROKES, null, onPick = { if (it != null) { c.recolourSelection(it); rev++ } }) }
        if (st?.t == "hl") Pop({ Ic(R.drawable.nw_opacity, 18.dp) }) {
            NwSlider("Opacity", (strokeAlpha(st.c) * 100f / 255f).coerceIn(5f, 100f), 5f..100f, format = { "${it.toInt()}%" }) { c.restyleSelection(opacity = it.toInt()) } }
        LineTypePop(st?.ls) { c.restyleSelection(ls = it); rev++ }
        WidthPop(st?.w ?: 2.4f) { c.restyleSelection(w = it) }
    }
    Sep()
    SB(R.drawable.nw_crop) { c.zoomToSelection() }
    SB(R.drawable.nw_magic_wand) { env.onMagic(c.selectionRect()) }
    Btn(onClick = env.onAngle) { Text("${Math.round(env.angle ?: 0f)}°", style = MaterialTheme.typography.labelMedium) }
    SB(R.drawable.nw_duplicate) { c.duplicateSelection() }
    SB(R.drawable.nw_trash, tint = MaterialTheme.colorScheme.error) { c.deleteSelection() }
    MoreMenu(env, null) { close ->
        @Composable fun row(icon: Int?, text: String, f: () -> Unit) = Item(icon, text) { close(); f() }
        row(R.drawable.nw_copy, "Copy") { c.copySelection() }
        row(R.drawable.nw_cut, "Cut") { c.cutSelection() }
        row(null, "Paste") { c.pasteClipboard() }
        row(R.drawable.nw_group, "Group") { c.groupSelection() }
        row(R.drawable.nw_ungroup, "Ungroup") { c.ungroupSelection() }
        row(R.drawable.nw_link, "Link") { env.onLink() }
        if (remember(env.linkVer) { c.selectionLink() != null }) row(null, "Remove link") { c.setSelectionLink(null); env.bumpLink() }
        HorizontalDivider()
        row(R.drawable.nw_lasso_screenshot, "Screenshot") { Wave24.lassoShot(ctx, c, env.ref.name) }
        row(R.drawable.nw_share, "Share image") { c.renderSelection()?.let { b -> val f = png(ctx, b, "${env.ref.name} (selection)"); shareFile(ctx, f, "image/png", env.ref.name) } }
        row(R.drawable.nw_copy, "Copy as image") { c.renderSelection()?.let { b ->
            copyImageToClipboard(ctx, png(ctx, b, "${env.ref.name} (clipboard)"), "${env.ref.name} selection")
            GlassToast.makeText(ctx, "Copied image to clipboard", Toast.LENGTH_SHORT).show() } }
        row(R.drawable.nw_plus, "Save as sticker") { env.onSticker() }
        Box(Modifier.padding(horizontal = 8.dp)) { PerspectiveButton(c) }
        HorizontalDivider()
        row(R.drawable.nw_ocr, "Copy text") { recognise(env, convert = false) }
        row(R.drawable.nw_text_format, "To text") { recognise(env, convert = true) }
        row(R.drawable.nw_translate, "Translate") { Wave28.translateStrokes(ctx, env.scope, c.selectedStrokeData()) }
        row(R.drawable.nw_shape_edit, "To shape") { val n = c.selectionToShapes(); GlassToast.makeText(ctx, if (n > 0) "$n to shape" else "No shapes recognised", Toast.LENGTH_SHORT).show() }
        row(null, "Straighten") { val n = c.straightenSelection(); GlassToast.makeText(ctx, if (n > 0) "$n straightened" else "Nothing near-straight", Toast.LENGTH_SHORT).show() }
        HorizontalDivider()
        row(R.drawable.nw_cross, "Done") { c.clearSelection() }
    }
}

private fun png(ctx: Context, b: Bitmap, name: String) = File(ctx.cacheDir, "share/$name.png").apply { parentFile?.mkdirs() }.also { f -> f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }

/** Handwriting recognition of the lassoed strokes: [convert] = confirm-and-replace with a text element, else copy to the OCR dialog. */
private fun recognise(env: SelEnv, convert: Boolean) {
    val ctx = env.ctx; val strokes = env.canvas.selectedStrokeData()
    if (strokes.isEmpty()) { GlassToast.makeText(ctx, "No handwriting in the selection", Toast.LENGTH_SHORT).show(); return }
    env.scope.launch {
        if (!Handwriting.ready) GlassToast.makeText(ctx, "Getting the handwriting model (first time only)…", Toast.LENGTH_SHORT).show()
        if (!convert) env.onOcr("")
        val text = Handwriting.recognizeSelection(strokes)
        if (text.isBlank()) {
            if (!convert) env.onOcr(null)
            GlassToast.makeText(ctx, "Couldn't recognise: ${Handwriting.lastError ?: "empty result"}", Toast.LENGTH_LONG).show()
            if (!convert) launch(Dispatchers.IO) { Sync.postJson(ctx, "api/diag", JSONObject().put("ocr", Handwriting.lastError ?: "empty result")
                .put("strokes", strokes.size).put("timed", strokes.count { it.ts != null }).put("pts", strokes.sumOf { it.pts.size })
                .put("version", BuildConfigCompat.version(ctx))) }
        } else if (convert) env.onConvert(text) else env.onOcr(text)
    }
}

// ---------------------------------------------------------------- details dialog (CanvasSelectionControlDetailsDialogFragment)

@Composable
private fun DetailsDialog(env: SelEnv, el: Element, onClose: () -> Unit) {
    val c = env.canvas
    fun updH(e: Element) = c.updateElement(e.copy(h = c.measuredHeight(e)))
    Dialog(onClose) {
        NwPanel(if (el.type == "sticky") "Sticky note" else "Text", onClose) {
            NwRow("Horizontal alignment") { NwToggleGroup(listOf(R.drawable.nw_alignment_left to "", R.drawable.nw_alignment_center to "", R.drawable.nw_alignment_right to ""),
                { listOf(null, "c", "r")[it] == el.al }) { updH(el.copy(al = listOf(null, "c", "r")[it])) } }
            NwRow("Vertical alignment") { NwToggleGroup(listOf(R.drawable.nw_alignment_top to "", R.drawable.nw_alignment_middle to "", R.drawable.nw_alignment_bottom to ""),
                { listOf(null, "m", "b")[it] == el.va }) { updH(el.copy(va = listOf(null, "m", "b")[it])) } }
            NwDivider()
            NwColorRow(if (el.type == "sticky") "Sticky color" else "Text background", (if (el.type == "sticky") emptyList() else listOf<String?>(null)) + FILLS, base(el.bg), onPick = {
                updH(el.copy(bg = it?.let { h -> withAlpha(h, alphaOf(el.bg)) })) })
            if (el.bg != null) NwSlider("Background opacity", alphaOf(el.bg) * 100f, 10f..100f, format = { "${it.toInt()}%" }) { updH(el.copy(bg = withAlpha(el.bg, it / 100f))) }
            NwSlider("Padding", el.pd, 0f..100f) { updH(el.copy(pd = it)) }
            if (el.type == "sticky") {
                NwSwitchRow("Dog-ear corner", el.fold) { updH(el.copy(fold = it)) }
                FlowRow { Wave26.StickyExtras(el) { updH(it) }; Wave20.StickyMin(el) { c.updateElement(it) } }
            }
        }
    }
}
