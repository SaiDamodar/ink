package home.sai.ink

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Note-activity beat: which note is open and when the last stroke/edit landed, posted to api/presence
 * every 5 s while Ink is on screen so FocusGuard's ink_live keeps seeing handwriting. Nothing about the
 * device: no foreground app, no screenshots (that is the Watchtower app). `source: "ink"` lets the laptop
 * merge this with Watchtower's device beat instead of one overwriting the other
 * (docs/server-presence.patch). screen_on:true is Ink's own state: it only beats while resumed.
 */
object NoteBeat {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    private fun body(ctx: Context, resumed: Boolean) = JSONObject()
        .put("source", "ink")
        .put("note", Editing.current?.id ?: "")
        .put("last_stroke_ms", Editing.lastStrokeAt)
        .put("last_edit_ms", Editing.lastEditAt)
        .put("sent_ms", System.currentTimeMillis())
        .put("version", BuildConfigCompat.version(ctx))
        .apply { if (resumed) put("screen_on", true) }

    fun start(ctx: Context) {
        if (job?.isActive == true) return
        val app = ctx.applicationContext
        job = scope.launch { while (isActive) { Sync.postJson(app, "api/presence", body(app, true)); delay(5_000) } }
    }

    /** Leaving the screen: one last beat so the laptop sees the final stroke time, then stop. */
    fun stop(ctx: Context) {
        job?.cancel(); job = null
        val app = ctx.applicationContext
        scope.launch { Sync.postJson(app, "api/presence", body(app, false)) }
    }
}
