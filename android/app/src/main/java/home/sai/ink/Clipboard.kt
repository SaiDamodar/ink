package home.sai.ink

/** In-app clipboard for lasso-selection copy/cut/paste (Notewise qx.y): lives independently of any open note,
 *  so a selection copied in one note can be pasted into another. Holds deep copies via the existing StrokeData/
 *  Element JSON round-trip so nothing here aliases the source note's mutable point arrays. */
object Clipboard {
    private var strokes: List<StrokeData> = emptyList()
    private var elements: List<Element> = emptyList()
    val isEmpty get() = strokes.isEmpty() && elements.isEmpty()
    fun set(s: List<StrokeData>, e: List<Element>) {
        strokes = s.map { StrokeData.from(it.toJson()) }
        elements = e.map { Element.from(it.toJson()) }
    }
    fun strokesCopy() = strokes.map { StrokeData.from(it.toJson()) }
    fun elementsCopy() = elements.map { Element.from(it.toJson()) }
}
