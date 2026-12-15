package home.sai.ink

import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** OCR dialog state: null = closed, "" = scanning, else the recognised text. */
var ocrDialog by mutableStateOf<String?>(null)

/** "Copy text" result: a scan line sweeps while recognising, then the text with a Copy action. */
@Composable
fun OcrResultDialog() {
    val t = ocrDialog ?: return
    val ctx = LocalContext.current
    if (t.isEmpty()) {
        val y by rememberInfiniteTransition(label = "scan").animateFloat(0f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse), label = "y")
        val c = MaterialTheme.colorScheme.primary
        AlertDialog(onDismissRequest = { ocrDialog = null }, confirmButton = { TextButton({ ocrDialog = null }) { Text("Cancel") } },
            title = { Text("Reading handwriting…") },
            text = { Box(Modifier.fillMaxWidth().height(72.dp).clipToBounds().drawWithContent {
                drawContent(); drawLine(c, Offset(0f, size.height * y), Offset(size.width, size.height * y), 4.dp.toPx()) }) })
        return
    }
    AlertDialog(onDismissRequest = { ocrDialog = null }, title = { Text("Recognised text") },
        text = { Text(t, Modifier.heightIn(max = 300.dp), style = MaterialTheme.typography.bodyLarge) },
        confirmButton = { TextButton({
            ctx.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(android.content.ClipData.newPlainText("handwriting", t))
            GlassToast.makeText(ctx, "Copied", android.widget.Toast.LENGTH_SHORT).show(); ocrDialog = null }) { Text("Copy") } },
        dismissButton = { TextButton({ ocrDialog = null }) { Text("Close") } })
}

/** Outline filter: 0 all · 1 PDF-native only · 2 user only. */
var outlineFilter by mutableIntStateOf(0)

@Composable
fun OutlineFilterRow() = Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    listOf("All", "PDF", "Mine").forEachIndexed { i, l -> FilterChip(outlineFilter == i, { outlineFilter = i }, { Text(l) }) }
}
