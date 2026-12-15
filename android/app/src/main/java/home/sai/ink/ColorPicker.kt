package home.sai.ink

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties

/** Recent colours (most recent first, max 12) shown under the picker. */
var Prefs.recentColours: List<String>
    get() = p.getString("recentColours", "")!!.split(',').filter { it.isNotEmpty() }
    set(v) = p.edit().putString("recentColours", v.take(12).joinToString(",")).apply()
fun Prefs.noteRecent(hex: String) { recentColours = listOf(hex) + recentColours.filter { !it.equals(hex, true) } }

private val GRID_SV = listOf(0.25f to 1f, 0.5f to 1f, 1f to 1f, 1f to 0.75f, 1f to 0.5f)
private val GRID: List<Int> = (0 until 12).map { android.graphics.Color.HSVToColor(floatArrayOf(0f, 0f, 1f - it / 11f)) } +
    GRID_SV.flatMap { (s, v) -> (0 until 12).map { android.graphics.Color.HSVToColor(floatArrayOf(it * 30f, s, v)) } }

/** fragment_color_picker_dialog: eyedropper, Grid | Spectrum chips, hue slider, hex + R/G/B, recent, Cancel / OK.
 *  [canvas] enables the eyedropper button; [opacity]/[onOpacity] show an opacity slider (highlighter). onPick gets "#rrggbb". */
@Composable
fun ColourPicker(initial: String, onDismiss: () -> Unit, canvas: NoteCanvas? = null, opacity: Int? = null, onOpacity: ((Int) -> Unit)? = null,
                 recent: List<String> = emptyList(), onPick: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val hsv0 = FloatArray(3).also { android.graphics.Color.colorToHSV(parseColour(initial), it) }
    var h by remember { mutableFloatStateOf(hsv0[0]) }; var s by remember { mutableFloatStateOf(hsv0[1]) }; var v by remember { mutableFloatStateOf(hsv0[2]) }
    var spectrum by remember { mutableStateOf(false) }; var eye by remember { mutableStateOf(false) }
    var o by remember { mutableStateOf(opacity) }
    val c = android.graphics.Color.HSVToColor(floatArrayOf(h, s, v))
    val r = android.graphics.Color.red(c); val g = android.graphics.Color.green(c); val b = android.graphics.Color.blue(c)
    fun set(argb: Int) { val a = FloatArray(3); android.graphics.Color.colorToHSV(argb, a); h = a[0]; s = a[1]; v = a[2] }
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        NwPanel("Colors", onDismiss) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                if (canvas != null) Row(Modifier.fillMaxWidth()) { IconButton({ eye = true }) { Ic(R.drawable.nw_color_picker, 24.dp) } }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!spectrum, { spectrum = false }, label = { Text("Grid") })
                    FilterChip(spectrum, { spectrum = true }, label = { Text("Spectrum") })
                }
                Spacer(Modifier.height(8.dp))
                if (!spectrum) Column(Modifier.width(240.dp)) {
                    GRID.chunked(12).forEach { row -> Row { row.forEach { gc ->
                        Box(Modifier.weight(1f).aspectRatio(1f).background(Color(gc)).border(if (gc == c) 2.dp else 0.dp, cs.primary).clickable { set(gc) }) } } }
                } else {
                    val base = Color(android.graphics.Color.HSVToColor(floatArrayOf(h, 1f, 1f)))
                    Box(Modifier.size(240.dp, 180.dp).clip(RoundedCornerShape(8.dp)).pointerInput(Unit) {
                        detectTapGestures { p -> s = (p.x / size.width).coerceIn(0f, 1f); v = 1f - (p.y / size.height).coerceIn(0f, 1f) }
                    }.pointerInput(Unit) {
                        detectDragGestures { ch, _ -> ch.consume(); s = (ch.position.x / size.width).coerceIn(0f, 1f); v = 1f - (ch.position.y / size.height).coerceIn(0f, 1f) }
                    }) {
                        Canvas(Modifier.matchParentSize()) {
                            drawRect(Brush.horizontalGradient(listOf(Color.White, base)))
                            drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
                            val p = Offset(s * size.width, (1f - v) * size.height)
                            drawCircle(Color.White, 10.dp.toPx(), p, style = Stroke(2.dp.toPx()))
                            drawCircle(Color(c), 8.dp.toPx(), p)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Box(Modifier.width(300.dp), contentAlignment = Alignment.Center) {
                        Box(Modifier.fillMaxWidth().height(16.dp).clip(RoundedCornerShape(8.dp)).background(Brush.horizontalGradient((0..6).map { Color(android.graphics.Color.HSVToColor(floatArrayOf(it * 60f, 1f, 1f))) })))
                        Slider(h, { h = it }, valueRange = 0f..359.9f, colors = SliderDefaults.colors(activeTrackColor = Color.Transparent, inactiveTrackColor = Color.Transparent))
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(40.dp).clip(CircleShape).background(Color(c)).border(1.dp, cs.outline, CircleShape))
                    Spacer(Modifier.width(16.dp))
                    Row(verticalAlignment = Alignment.Bottom) {
                        Fld("Hex", colourHex(c).uppercase(), 80, c, KeyboardType.Ascii) { t -> val x = if (t.startsWith("#")) t else "#$t"; if (Regex("#[0-9a-fA-F]{6}").matches(x)) set(parseColour(x) or (0xff shl 24)) }
                        Fld("R", "$r", 35, c, KeyboardType.Number) { t -> t.toIntOrNull()?.let { set(android.graphics.Color.rgb(it.coerceIn(0, 255), g, b)) } }
                        Fld("G", "$g", 35, c, KeyboardType.Number) { t -> t.toIntOrNull()?.let { set(android.graphics.Color.rgb(r, it.coerceIn(0, 255), b)) } }
                        Fld("B", "$b", 35, c, KeyboardType.Number) { t -> t.toIntOrNull()?.let { set(android.graphics.Color.rgb(r, g, it.coerceIn(0, 255))) } }
                    }
                }
                o?.let { NwSlider("Opacity", it.toFloat(), 5f..100f, format = { x -> "${x.toInt()}%" }) { x -> o = x.toInt() } }
                if (recent.isNotEmpty()) {
                    Text("Recent", Modifier.fillMaxWidth().padding(top = 8.dp), style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp)) { recent.take(8).forEach { rc -> NwSwatch(rc, false, 26.dp) { set(parseColour(rc) or (0xff shl 24)) } } }
                }
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(onDismiss) { Text("Cancel") }
                    TextButton({ o?.let { x -> onOpacity?.invoke(x) }; onPick(colourHex(c)) }) { Text("Select") }
                }
            }
        }
    }
    if (eye && canvas != null) EyedropperDialog(canvas, { eye = false }) { set(parseColour(it) or (0xff shl 24)); eye = false }
}

/** Boxed label + input; [key] resets the text whenever the picked colour changes, so half-typed values aren't clobbered. */
@Composable
private fun Fld(label: String, value: String, w: Int, key: Int, kb: KeyboardType, onChange: (String) -> Unit) {
    val cs = MaterialTheme.colorScheme
    var t by remember(key) { mutableStateOf(value) }
    Column(Modifier.padding(horizontal = 3.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, fontSize = 12.sp, color = cs.onSurfaceVariant)
        BasicTextField(t, { t = it; onChange(it) }, Modifier.width(w.dp).border(1.dp, cs.outline, RoundedCornerShape(6.dp)).padding(horizontal = 4.dp, vertical = 6.dp),
            singleLine = true, textStyle = TextStyle(color = cs.onSurface, fontSize = 14.sp), keyboardOptions = KeyboardOptions(keyboardType = kb))
    }
}
