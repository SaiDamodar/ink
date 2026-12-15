package home.sai.ink

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * Notewise fragment_go_to_page_dialog: title + close; [-] 150 dp number field (max 4 digits) [+]; then a
 * joined group previous | Go | next. Previous/next jump the live view ([onJump]) without touching the typed number.
 */
@Composable
fun GoToPageDialog(current: Int, total: Int, onDismiss: () -> Unit, onJump: (Int) -> Unit = {}, onGo: (Int) -> Unit) {
    var v by remember { mutableStateOf((current + 1).toString()) }
    var live by remember { mutableIntStateOf(current) }
    val n = v.toIntOrNull()
    val valid = n != null && n in 1..total
    Dialog(onDismiss) {
        NwPanel("Go to page", onDismiss, width = 320.dp) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalIconButton({ v = ((n ?: 2) - 1).coerceIn(1, total).toString() }) { Ic(R.drawable.nw_remove, 20.dp) }
                    OutlinedTextField(v, { s -> v = s.filter(Char::isDigit).take(4) }, Modifier.width(150.dp), singleLine = true,
                        isError = v.isNotEmpty() && !valid, textStyle = androidx.compose.material3.LocalTextStyle.current.copy(textAlign = TextAlign.Center),
                        supportingText = { Text(if (v.isNotEmpty() && !valid) "Invalid page number" else "of $total") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    FilledTonalIconButton({ v = ((n ?: 0) + 1).coerceIn(1, total).toString() }) { Ic(R.drawable.nw_plus, 20.dp) }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    OutlinedButton({ live = (live - 1).coerceAtLeast(0); onJump(live) }) { Ic(R.drawable.nw_previous, 18.dp) }
                    Button({ onGo(n!! - 1) }, enabled = valid) { Text("Go") }
                    OutlinedButton({ live = (live + 1).coerceAtMost(total - 1); onJump(live) }) { Ic(R.drawable.nw_next, 18.dp) }
                }
            }
        }
    }
}
