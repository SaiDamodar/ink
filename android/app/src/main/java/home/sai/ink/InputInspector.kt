package home.sai.ink

import android.content.Context
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Debug overlay: every key, pen hover/touch button state and focus change the activity sees, live on screen
 *  and mirrored to the laptop (api/diag) — to find out how a pen's side button reports itself, if at all. */
object InputInspector {
    var on by mutableStateOf(false)
    val lines = mutableStateListOf<String>()
    private var lastButtons = -1
    private val t0 = System.currentTimeMillis()

    private fun add(ctx: Context, s: String) {
        val line = "%6.1fs  %s".format((System.currentTimeMillis() - t0) / 1000f, s)
        lines.add(0, line); while (lines.size > 40) lines.removeAt(lines.size - 1)
        Diag.post(ctx, org.json.JSONObject().put("inspector", s))
    }
    private fun tool(t: Int) = when (t) { MotionEvent.TOOL_TYPE_STYLUS -> "stylus"; MotionEvent.TOOL_TYPE_ERASER -> "eraser"; MotionEvent.TOOL_TYPE_FINGER -> "finger"; MotionEvent.TOOL_TYPE_MOUSE -> "mouse"; else -> "tool$t" }
    private fun dev(d: InputDevice?) = d?.let { "${it.name} (src 0x${Integer.toHexString(it.sources)})" } ?: "no device"

    fun key(ctx: Context, e: KeyEvent) {
        if (!on || e.repeatCount > 0) return
        add(ctx, "KEY ${if (e.action == KeyEvent.ACTION_DOWN) "down" else "up"} ${KeyEvent.keyCodeToString(e.keyCode)} (${e.keyCode}) scan=${e.scanCode} · ${dev(e.device)}")
    }
    fun motion(ctx: Context, e: MotionEvent, via: String) {
        if (!on) return
        val tt = e.getToolType(0); if (tt == MotionEvent.TOOL_TYPE_FINGER) return
        val a = e.actionMasked
        val notable = a != MotionEvent.ACTION_MOVE && a != MotionEvent.ACTION_HOVER_MOVE
        if (!notable && e.buttonState == lastButtons) return
        lastButtons = e.buttonState
        add(ctx, "$via ${MotionEvent.actionToString(a)} ${tool(tt)} buttons=0x${Integer.toHexString(e.buttonState)} · ${dev(e.device)}")
    }
    fun note(ctx: Context, s: String) { if (on) add(ctx, s) }
}

@Composable
fun InputInspectorPanel() {
    if (!InputInspector.on) return
    Box(Modifier.padding(top = 120.dp, start = 12.dp)) {   // not fillMaxSize: the canvas around it must keep taking touches
        Column(Modifier.widthIn(max = 560.dp).background(Color(0xE6000000)).padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Input inspector — press the pen button (hovering, touching, and away from the screen)", color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
                TextButton({ InputInspector.lines.clear() }) { Text("Clear") }
                TextButton({ InputInspector.on = false }) { Text("Close") }
            }
            if (InputInspector.lines.isEmpty()) Text("nothing yet", color = Color.Gray, fontSize = 12.sp)
            InputInspector.lines.take(18).forEach { Text(it, color = Color(0xFF9EE493), fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
        }
    }
}
