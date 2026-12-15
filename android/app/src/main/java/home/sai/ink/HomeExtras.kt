package home.sai.ink

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Calendar
import kotlin.math.cos
import kotlin.math.sin

/** Camera -> one-page PDF note (same import path as "Images to PDF"). Returns the launcher trigger. */
@Composable
fun rememberCameraNote(store: Store, folder: String, onOpen: (NoteRef) -> Unit): () -> Unit {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var shot by remember { mutableStateOf<File?>(null) }
    val cam = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val f = shot; shot = null
        if (f == null) return@rememberLauncherForActivityResult
        if (!ok) { f.delete(); return@rememberLauncherForActivityResult }
        scope.launch {
            val pdf = File(ctx.cacheDir, "scan-${System.currentTimeMillis()}.pdf")
            try {
                val good = withContext(Dispatchers.IO) { imagesToPdf(ctx, listOf(Uri.fromFile(f)), pdf) }
                if (good) withContext(Dispatchers.IO) { importPdf(ctx, store, Uri.fromFile(pdf), folder) }?.let(onOpen)
                else GlassToast.makeText(ctx, "Couldn't read that photo", android.widget.Toast.LENGTH_LONG).show()
            } catch (e: Exception) { GlassToast.makeText(ctx, "Scan failed: ${e.message}", android.widget.Toast.LENGTH_LONG).show() }
            finally { f.delete(); pdf.delete() }
        }
    }
    return {
        val f = File(File(ctx.cacheDir, "share").apply { mkdirs() }, "cam-${System.currentTimeMillis()}.jpg")
        shot = f
        cam.launch(androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f))
    }
}

/** FAB that behaves as before on tap; a long press fans [items] (icon, label, action) out in an arc above it. */
@Composable
fun QuickCreateFab(onClick: () -> Unit, items: List<Triple<Int, String, () -> Unit>>, icon: @Composable () -> Unit, text: @Composable () -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val src = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    var longFired by remember { mutableStateOf(false) }
    LaunchedEffect(src) {
        var job: kotlinx.coroutines.Job? = null
        src.interactions.collect { i ->
            when (i) {
                is PressInteraction.Press -> { longFired = false; job = launch { delay(450); longFired = true; open = true } }
                is PressInteraction.Release, is PressInteraction.Cancel -> job?.cancel()
                else -> {}
            }
        }
    }
    Box {
        ExtendedFloatingActionButton(onClick = { if (!longFired) onClick() }, icon = icon, text = text, interactionSource = src, modifier = modifier, shape = RoundedCornerShape(28.dp),
            containerColor = androidx.compose.ui.graphics.Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurface,
            elevation = FloatingActionButtonDefaults.elevation(0.dp, 0.dp, 0.dp, 0.dp))
        if (open) Popup(alignment = Alignment.BottomEnd, onDismissRequest = { open = false }, properties = PopupProperties(focusable = true)) {
            Box(Modifier.size(300.dp)) {
                items.forEachIndexed { i, (res, label, act) ->
                    val a = Math.toRadians(100.0 + 70.0 * i / (items.size - 1).coerceAtLeast(1))
                    Column(Modifier.align(Alignment.BottomEnd).offset((150 * cos(a) - 30).dp, (-150 * sin(a) - 10).dp).clickable { open = false; act() },
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(48.dp).glass(CircleShape, tint = MaterialTheme.colorScheme.surfaceContainerHigh, alpha = GlassStyle.POPUP_ALPHA), contentAlignment = Alignment.Center) { Ic(res, 22.dp, MaterialTheme.colorScheme.onSurface) }
                        Box(Modifier.padding(top = 4.dp).glass(RoundedCornerShape(50), tint = MaterialTheme.colorScheme.surfaceContainerHigh, alpha = GlassStyle.POPUP_ALPHA)) {
                            Text(label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                        }
                    }
                }
            }
        }
    }
}

private fun bucket(t: Long): String {
    val c = Calendar.getInstance()
    c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
    val day0 = c.timeInMillis; val d = 86_400_000L
    val yr = c.get(Calendar.YEAR)
    return when {
        t >= day0 -> "Today"; t >= day0 - d -> "Yesterday"; t >= day0 - 6 * d -> "Last 7 days"; t >= day0 - 29 * d -> "Last 30 days"
        else -> Calendar.getInstance().apply { timeInMillis = t }.get(Calendar.YEAR).let { y ->
            java.text.SimpleDateFormat(if (y == yr) "MMMM" else "MMMM yyyy", java.util.Locale.US).format(java.util.Date(t)) }
    }
}

/** Like items(list), but with full-width date headings when the order is by date ([sort] "modified"/"created"). */
fun LazyGridScope.dateItems(list: List<NoteRef>, store: Store, sort: String, content: @Composable LazyGridItemScope.(NoteRef) -> Unit) {
    if (sort == "name") { items(list, key = { "n:${it.id}" }, contentType = { "note" }, itemContent = content); return }
    list.groupBy { r -> store.meta(r).let { bucket(if (sort == "created") it?.created ?: 0 else it?.t ?: 0) } }.forEach { (h, rs) ->
        item(key = "h:$h", span = { GridItemSpan(maxLineSpan) }, contentType = "dateHead") { Text(h, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp)) }
        items(rs, key = { "n:${it.id}" }, contentType = { "note" }, itemContent = content)
    }
}

/** Small looping demo (loop drawn round a scribble) shown the first few times the lasso tool is picked. */
@Composable
fun LassoHint(tool: String) {
    val ctx = LocalContext.current
    val sp = remember { ctx.getSharedPreferences("lasso_hint", 0) }
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(tool) {
        if (tool == "lasso" && sp.getInt("n", 0) < 3) { sp.edit().putInt("n", sp.getInt("n", 0) + 1).apply(); show = true; delay(4000); show = false } else show = false
    }
    if (!show) return
    val p by rememberInfiniteTransition(label = "lasso").animateFloat(0f, 1f, infiniteRepeatable(tween(1800, easing = LinearEasing)), label = "p")
    val ink = MaterialTheme.colorScheme.onSurface; val acc = MaterialTheme.colorScheme.primary
    Popup(alignment = Alignment.TopCenter, offset = androidx.compose.ui.unit.IntOffset(0, 300)) {
        Box(Modifier.glass(RoundedCornerShape(20.dp), tint = MaterialTheme.colorScheme.surfaceContainerHigh, alpha = GlassStyle.POPUP_ALPHA)) {
            Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Canvas(Modifier.size(120.dp, 70.dp)) {
                    val w = size.width; val h = size.height
                    val s = listOf(.3f to .6f, .4f to .3f, .5f to .65f, .6f to .3f, .7f to .6f)
                    for (i in 0 until s.size - 1) drawLine(ink, Offset(s[i].first * w, s[i].second * h), Offset(s[i + 1].first * w, s[i + 1].second * h), 4f, StrokeCap.Round)
                    val steps = 40; val n = (steps * (if (p < .7f) p / .7f else 1f)).toInt()
                    val pt = { k: Int -> val a = 2 * Math.PI * k / steps; Offset((w / 2 + .42f * w * cos(a)).toFloat(), (h / 2 + .45f * h * sin(a)).toFloat()) }
                    for (k in 0 until n) drawLine(acc, pt(k), pt(k + 1), 3f, StrokeCap.Round, if (p > .7f) PathEffect.dashPathEffect(floatArrayOf(8f, 6f)) else null)
                }
                Text("Circle strokes to select, then drag or resize", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
