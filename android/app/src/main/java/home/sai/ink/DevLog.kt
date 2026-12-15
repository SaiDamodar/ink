package home.sai.ink

import android.content.Context
import android.view.MotionEvent
import org.json.JSONArray
import org.json.JSONObject

/** Development-phase event log (Sai 2026-10-22: "log everything"). Events buffer here and go to the laptop's api/diag
 *  as one batch every 4 s, so logging never costs a network round trip on the pen path. Lines land in
 *  ~/.cache/ink/diag.jsonl as {"dev": [...]}. Turn off by setting ENABLED = false when Ink leaves development. */
object DevLog {
    const val ENABLED = true
    private val buf = ArrayList<JSONObject>()
    private var ctx: Context? = null
    private var flusher: Thread? = null
    private val fmt = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US)

    fun start(c: Context) {
        if (!ENABLED || flusher != null) return
        ctx = c.applicationContext
        flusher = Thread {
            while (true) {
                try { Thread.sleep(4000); flush() } catch (_: InterruptedException) { return@Thread } catch (_: Exception) {}
            }
        }.apply { isDaemon = true; start() }
    }

    fun ev(kind: String, vararg kv: Pair<String, Any?>) {
        if (!ENABLED) return
        val o = JSONObject().put("t", fmt.format(java.util.Date())).put("ev", kind)
        for ((k, v) in kv) o.put(k, v ?: JSONObject.NULL)
        synchronized(buf) { if (buf.size < 5000) buf += o }
    }

    private fun flush() {
        val c = ctx ?: return
        val batch = synchronized(buf) { if (buf.isEmpty()) return; ArrayList(buf).also { buf.clear() } }
        if (!Sync.postJson(c, "api/diag", JSONObject().put("dev", JSONArray(batch as Collection<*>))))
            synchronized(buf) { if (buf.size < 5000) buf.addAll(0, batch) }   // laptop unreachable: keep for next round
    }

    // ---- touch: one line per gesture boundary, plus the net page movement over the gesture
    private var gTy = 0f; private var gTx = 0f
    fun touch(e: MotionEvent, phase: String, handled: Boolean, tool: String, locked: Boolean, finger: String, tx: Float, ty: Float, branch: String) {
        val a = e.actionMasked
        if (a == MotionEvent.ACTION_MOVE) return
        if (a == MotionEvent.ACTION_DOWN && phase == "in") { gTx = tx; gTy = ty }
        if (phase == "in") return
        val name = when (a) { MotionEvent.ACTION_DOWN -> "down"; MotionEvent.ACTION_UP -> "up"; MotionEvent.ACTION_CANCEL -> "cancel"
            MotionEvent.ACTION_POINTER_DOWN -> "pdown"; MotionEvent.ACTION_POINTER_UP -> "pup"; else -> "a$a" }
        val kind = when (e.getToolType(0)) { MotionEvent.TOOL_TYPE_STYLUS -> "pen"; MotionEvent.TOOL_TYPE_FINGER -> "finger"
            MotionEvent.TOOL_TYPE_ERASER -> "eraser-end"; else -> "other" }
        ev("touch", "a" to name, "who" to kind, "n" to e.pointerCount, "branch" to branch, "handled" to handled, "tool" to tool,
            "locked" to locked, "finger" to finger, "btn" to e.buttonState,
            "moved" to if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) "%.0f,%.0f".format(tx - gTx, ty - gTy) else null)
    }
}

/** Every api/diag post goes through one bounded queue on one thread. They used to start a Thread each; with the laptop
 *  slow or away those piled up until Ink crashed ("pthread_create failed", 2026-10-22). Past 500 queued, new ones drop. */
object Diag {
    private val pool = java.util.concurrent.ThreadPoolExecutor(1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
        java.util.concurrent.LinkedBlockingQueue(500), java.util.concurrent.ThreadPoolExecutor.DiscardPolicy())
    fun post(ctx: Context, o: JSONObject) { pool.execute { Sync.postJson(ctx, "api/diag", o) } }
}

/** Shared by every NoteCanvas.PageLayer (see there). */
/** Image/poster decode for the live editor (NoteCanvas.bitmap) - kept off the main thread and off the PDF thread. */
val IMG_POOL: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor()
val PDF_POOL: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor()
