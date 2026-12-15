package home.sai.ink

import androidx.compose.runtime.Composable

/** Template for page [p]: its own override, else the note's default (old files and pages the server doesn't know fall back to doc.tpl). */
fun Doc.tplFor(p: Int): Tpl = ptpl[p] ?: tpl

/** Page overrides follow their page through duplicate/insert/move (map: old page -> new pages). */
fun remapPtpl(m: Map<Int, Tpl>, map: (Int) -> List<Int>): MutableMap<Int, Tpl> {
    val out = mutableMapOf<Int, Tpl>()
    for ((p, t) in m) for (np in map(p)) out[np] = t
    return out
}

fun ptplAfterDelete(m: Map<Int, Tpl>, p: Int): MutableMap<Int, Tpl> =
    m.filterKeys { it != p }.mapKeys { (k, _) -> if (k > p) k - 1 else k }.toMutableMap()

@Composable
fun PageTplSheet(canvas: NoteCanvas, p: Int, onDone: () -> Unit) =
    PageTemplateDialog(canvas.doc.tplFor(p), onDone, canDefault = false, pageSize = pageSizeOf(canvas.doc), onSize = { setPageSize(canvas.doc, it) }) { tpl, all, _ ->
        if (all) { canvas.doc.ptpl.clear(); canvas.doc.tpl = tpl }
        else if (tpl == canvas.doc.tpl) canvas.doc.ptpl.remove(p) else canvas.doc.ptpl[p] = tpl
        canvas.onChanged?.invoke(); canvas.refreshPaper(); onDone()
    }
