package home.sai.ink

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioManager
import android.view.MotionEvent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.io.File

/** Post-gesture input delay, UI click sounds, show-once feature intros and lasso screenshot. */
object Wave24 {
    private const val DELAY_MS = 150L
    @JvmField var gestureEnd = 0L
    private var eating = false

    /** True while a touch that began within [DELAY_MS] of a pinch/scroll/fling ending is being ignored. Costs nothing mid-stroke. */
    fun swallow(e: MotionEvent, prefs: Prefs): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> eating = prefs.gestureDelay && e.eventTime - gestureEnd < DELAY_MS
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { val r = eating; eating = false; return r }
        }
        return eating
    }

    fun click(ctx: Context, prefs: Prefs) {
        if (prefs.uiSounds) ctx.getSystemService(AudioManager::class.java)?.playSoundEffect(AudioManager.FX_KEY_CLICK)
    }

    /** Lasso "Screenshot": the page under the selection (paper, ink, objects) cropped to its bounds, into the share sheet. */
    fun lassoShot(ctx: Context, canvas: NoteCanvas, name: String) {
        val r = canvas.selectionWorldBounds() ?: return
        val p = (r.centerY() / PAGE_H).toInt().coerceIn(0, canvas.doc.pages - 1)
        val full = canvas.renderPage(p, 2000); val k = 2000f / PAGE_W
        val l = ((r.left - 16f) * k).toInt().coerceIn(0, full.width - 1); val t = ((r.top - p * PAGE_H - 16f) * k).toInt().coerceIn(0, full.height - 1)
        val rt = ((r.right + 16f) * k).toInt().coerceIn(l + 1, full.width); val b = ((r.bottom - p * PAGE_H + 16f) * k).toInt().coerceIn(t + 1, full.height)
        val f = File(ctx.cacheDir, "share/$name (screenshot).png").apply { parentFile?.mkdirs() }
        f.outputStream().use { Bitmap.createBitmap(full, l, t, rt - l, b - t).compress(Bitmap.CompressFormat.PNG, 100, it) }
        shareFile(ctx, f, "image/png", name)
    }
}

/** Shows [msg] once ever per [key], the first time [show] turns true. */
@Composable
fun FeatureIntro(show: Boolean, key: String, title: String, msg: String) {
    val sp = LocalContext.current.getSharedPreferences("feature_intro", 0)
    var seen by remember { mutableStateOf(sp.getBoolean(key, false)) }
    if (!show || seen) return
    val done = { seen = true; sp.edit().putBoolean(key, true).apply() }
    AlertDialog(onDismissRequest = done, title = { Text(title) }, text = { Text(msg) }, confirmButton = { TextButton(done) { Text("Got it") } })
}
