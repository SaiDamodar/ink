package home.sai.ink

import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognition
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModel
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModelIdentifier
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognizer
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognizerOptions
import com.google.mlkit.vision.digitalink.recognition.Ink
import com.google.mlkit.vision.digitalink.recognition.RecognitionContext
import com.google.mlkit.vision.digitalink.recognition.WritingArea
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Selectable/searchable handwriting (Notewise's OCR feature, ocr.md): ML Kit Digital Ink Recognition,
 * on-device, one "en-US" model downloaded once (RemoteModelManager, Wi-Fi not required — plain
 * DownloadConditions). Notewise groups strokes into lines before recognising (specs/ocr.md, F-trace of
 * `libdigitalink.so` callers); here that grouping is by vertical overlap of consecutive strokes plus a
 * time-gap cutoff (`groupLines`), since Ink's own StrokeData already carries wall-clock `ts`/`dur`.
 */
object Handwriting {
    private const val LANGUAGE_TAG = "en-US"
    private const val IDLE_MS = 3000L
    // ponytail: naive height-overlap + fixed time cutoff, not a real line-detector. Upgrade to slope-aware
    // grouping (baseline fit) if recognition on slanted handwriting turns out to need it.
    private const val MAX_GAP_MS = 30_000L

    @Volatile private var recognizer: DigitalInkRecognizer? = null
    /** Why the last recognition produced nothing — shown in the "Copy text" toast so failures aren't silent. */
    @Volatile var lastError: String? = null
    val ready get() = recognizer != null

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { cont.resume(it) }
        addOnFailureListener { e -> cont.resumeWithException(e) }
    }

    /** Downloads the en-US model on first use and builds the recognizer. Cheap to call repeatedly —
     *  short-circuits once `recognizer` is set. Returns null if ML Kit/Play Services isn't available. */
    private suspend fun ensureRecognizer(): DigitalInkRecognizer? {
        recognizer?.let { return it }
        return try {
            val id = DigitalInkRecognitionModelIdentifier.fromLanguageTag(LANGUAGE_TAG) ?: return null
            val model = DigitalInkRecognitionModel.builder(id).build()
            val mgr = RemoteModelManager.getInstance()
            if (mgr.isModelDownloaded(model).await() != true) {
                mgr.download(model, DownloadConditions.Builder().build()).await()
            }
            DigitalInkRecognition.getClient(DigitalInkRecognizerOptions.builder(model).build()).also { recognizer = it }
        } catch (e: Exception) {
            lastError = "model: ${e.javaClass.simpleName}: ${e.message}"; null
        }
    }

    private fun yRange(s: StrokeData): Pair<Float, Float> {
        val ys = s.pts.map { it[1] }
        return ys.min() to ys.max()
    }

    /** Strokes (already sorted or not) clustered into lines: oldest-first by `ts`, a stroke joins the
     *  previous group when its vertical span overlaps that group's span by at least 30% of the shorter
     *  height AND it was drawn within [MAX_GAP_MS] of the group's last stroke ending; otherwise it starts
     *  a new group. Strokes with no `ts` (older/synced notes) can't be ordered or gapped, so each gets its
     *  own singleton group. */
    fun groupLines(strokes: List<StrokeData>): List<List<StrokeData>> {
        val timed = strokes.filter { it.ts != null && it.pts.isNotEmpty() }.sortedBy { it.ts }
        val groups = mutableListOf<MutableList<StrokeData>>()
        for (s in timed) {
            val (top, bot) = yRange(s)
            val g = groups.lastOrNull()
            val joins = g != null && run {
                val gTop = g.minOf { yRange(it).first }; val gBot = g.maxOf { yRange(it).second }
                val overlap = minOf(bot, gBot) - maxOf(top, gTop)
                val shorter = minOf(bot - top, gBot - gTop).coerceAtLeast(1f)
                val lastEnd = (g.last().ts ?: 0L) + (g.last().dur ?: 0)
                overlap > 0.3f * shorter && (s.ts!! - lastEnd) <= MAX_GAP_MS
            }
            if (joins) g!!.add(s) else groups += mutableListOf(s)
        }
        strokes.filter { it.ts == null && it.pts.isNotEmpty() }.forEach { groups += mutableListOf(it) }
        return groups
    }

    /** One stroke's points as an Ink.Stroke, per-point time linearly interpolated across [ts, ts+dur] —
     *  the app only records start time + total duration per stroke, not a timestamp per point. */
    private fun toInkStroke(s: StrokeData): Ink.Stroke {
        val b = Ink.Stroke.builder()
        val t0 = s.ts ?: 0L; val dur = (s.dur ?: 0).toLong(); val n = s.pts.size
        s.pts.forEachIndexed { i, p ->
            val t = if (n <= 1) t0 else t0 + dur * i / (n - 1)
            b.addPoint(Ink.Point.create(p[0], p[1], t))
        }
        return b.build()
    }

    private fun bbox(group: List<StrokeData>): FloatArray {
        val xs = group.flatMap { s -> s.pts.map { it[0] } }
        val ys = group.flatMap { s -> s.pts.map { it[1] } }
        return floatArrayOf(xs.min(), ys.min(), xs.max(), ys.max())
    }

    /** Recognises one line group; null on failure, empty result, or no recognizer available. */
    private suspend fun recognizeGroup(group: List<StrokeData>, writingArea: WritingArea, preContext: String): String? {
        val r = ensureRecognizer() ?: return null
        val ink = Ink.builder().apply { group.forEach { addStroke(toInkStroke(it)) } }.build()
        val ctx = RecognitionContext.builder().setPreContext(preContext).setWritingArea(writingArea).build()
        return try {
            r.recognize(ink, ctx).await().candidates.firstOrNull()?.text?.takeIf { it.isNotBlank() }
                .also { if (it == null) lastError = "no candidates for ${group.size} strokes" }
        } catch (e: Exception) {
            lastError = "recognize: ${e.javaClass.simpleName}: ${e.message}"; null
        }
    }

    /** Recognises every line of ink on one page. `pageStrokes` must already be filtered to that page and
     *  in page-relative y (matching how boxes are stored in Doc.ocr). Lines are recognised top-to-bottom,
     *  each feeding the previous line's text as preContext (mirrors reading order). */
    suspend fun recognizePage(pageStrokes: List<StrokeData>, page: Int): List<OcrEntry> = withContext(Dispatchers.Default) {
        val area = WritingArea(PAGE_W, PAGE_H)
        val groups = groupLines(pageStrokes).sortedBy { g -> g.minOf { yRange(it).first } }
        val out = mutableListOf<OcrEntry>()
        var pre = ""
        for (g in groups) {
            val text = recognizeGroup(g, area, pre) ?: continue
            out += OcrEntry(page, text, bbox(g))
            pre = text
        }
        out
    }

    /** Recognises a lassoed selection (possibly several lines) as one block of text, newline-separated. */
    suspend fun recognizeSelection(strokes: List<StrokeData>): String = withContext(Dispatchers.Default) {
        lastError = null
        val area = WritingArea(PAGE_W, PAGE_H)
        // selection may sit on any page: shift to page-relative y so the WritingArea matches
        val top = strokes.filter { it.pts.isNotEmpty() }.minOfOrNull { s -> s.pts.minOf { it[1] } } ?: 0f; val dy = (top / PAGE_H).toInt() * PAGE_H
        val groups = groupLines(strokes.filter { it.pts.isNotEmpty() }.map { s -> s.copy(pts = s.pts.map { floatArrayOf(it[0], it[1] - dy, it[2]) }) })
            .sortedBy { g -> g.minOf { yRange(it).first } }
        var pre = ""
        val lines = mutableListOf<String>()
        for (g in groups) {
            val text = recognizeGroup(g, area, pre) ?: continue
            lines += text; pre = text
        }
        lines.joinToString("\n")
    }

    // ---------------------------------------------------------------- idle scheduling
    // ponytail: keyed by NoteCanvas identity in a WeakHashMap rather than a field on NoteCanvas itself,
    // so this file owns all its own state and NoteCanvas.kt/MainActivity.kt stay untouched.
    private val debounceJob = java.util.WeakHashMap<NoteCanvas, Job>()
    private val dirtyPages = java.util.WeakHashMap<NoteCanvas, MutableSet<Int>>()

    /** Call after every doc change (same trigger as the autosave debounce). Waits ~3s of no further calls
     *  for this canvas, then re-recognises only the pages that changed since the last run, off the main
     *  thread, and hands the result back via [onDone] (on the scope's own dispatcher, e.g. Main) so the
     *  caller can merge it into `doc.ocr` and save — Handwriting.kt never touches Doc/Store directly. */
    fun scheduleOcr(scope: CoroutineScope, canvas: NoteCanvas, onDone: (page: Int, entries: List<OcrEntry>) -> Unit) {
        dirtyPages.getOrPut(canvas) { mutableSetOf() }.add(canvas.currentPage())
        debounceJob[canvas]?.cancel()
        debounceJob[canvas] = scope.launch {
            delay(IDLE_MS)
            val pages = dirtyPages[canvas]?.toSet().orEmpty()
            dirtyPages[canvas]?.clear()
            for (p in pages) {
                // snapshot on the caller's dispatcher (same care as the autosave path: strokes must not be
                // read concurrently with the pen adding one)
                val onPage = canvas.doc.strokes.filter { s -> s.pts.firstOrNull()?.let { (it[1] / PAGE_H).toInt() == p } == true }
                    .map { s -> if (p == 0) s else s.copy(pts = s.pts.map { floatArrayOf(it[0], it[1] - p * PAGE_H, it[2]) }) }
                val entries = recognizePage(onPage, p)
                onDone(p, entries)
            }
        }
    }
}
