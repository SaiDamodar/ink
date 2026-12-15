package home.sai.ink

import android.content.Context
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** Highlighter blend mode against whatever is underneath (a PDF page, typically). Stamped on each new hl stroke as StrokeData.bm. */
object HlBlend {
    val modes = listOf<Pair<String?, String>>(null to "Normal", "multiply" to "Multiply", "darken" to "Darken", "lighten" to "Lighten")
    private fun sp(c: Context) = c.getSharedPreferences("ink", Context.MODE_PRIVATE)
    fun get(c: Context): String? = sp(c).getString("hlBlend", null)
    fun set(c: Context, v: String?) = sp(c).edit().putString("hlBlend", v).apply()

    private val cache = HashMap<String, PorterDuffXfermode>()
    /** Layer paint for a highlight tier: opacity [alpha] plus the blend mode [bm] (null = plain source-over, same as saveLayerAlpha). */
    fun layerPaint(alpha: Int, bm: String?) = Paint().apply {
        this.alpha = alpha
        val m = when (bm) { "multiply" -> PorterDuff.Mode.MULTIPLY; "darken" -> PorterDuff.Mode.DARKEN; "lighten" -> PorterDuff.Mode.LIGHTEN; else -> null }
        if (m != null) xfermode = cache.getOrPut(bm!!) { PorterDuffXfermode(m) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HlBlendPicker(onChange: () -> Unit) {
    val ctx = LocalContext.current
    var cur by remember { mutableStateOf(HlBlend.get(ctx)) }
    Text("Blend with page", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
    GlassTabs(HlBlend.modes.map { (k, l) -> GlassTab(k ?: "", l) }, cur ?: "", { v -> val k = v.ifEmpty { null }; cur = k; HlBlend.set(ctx, k); onChange() }, Modifier.padding(top = 8.dp), fill = true)
}
