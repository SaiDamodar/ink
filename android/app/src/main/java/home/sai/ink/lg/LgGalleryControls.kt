package home.sai.ink.lg

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * Phase 2A gallery section: Switch, Checkbox, RangeSlider, GlassInput (+ GlassInputError), GlassSearch. Put inside the
 * gallery's [LiquidGlassRoot] (the field glass bends the root's capture; the controls paint their own track).
 */
@Composable
fun LgGalleryControlsSection() {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Lbl("GlassSwitch: sm 22 / md 28 / lg 36 dp (tap, or hold and drag; colours; label left)")
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
            GlassSwitch(checked = true, label = "", size = LgSwitchSize.Sm)
            GlassSwitch(checked = false, label = "", size = LgSwitchSize.Md)
            GlassSwitch(checked = true, label = "", size = LgSwitchSize.Lg, color = Color(0xFF34C759))
            GlassSwitch(checked = true, label = "", color = Color(0xFFFF9500))
            GlassSwitch(checked = false, label = "", enabled = false)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            GlassSwitch(label = "Notifications", description = "Banners and sounds", checked = true)
            GlassSwitch(label = "Label left", checked = false, labelSide = LgLabelSide.Left)
        }
        Lbl("GlassCheckbox: sm 18 / md 22 / lg 28, rounded + circle, colours")
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.Top) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                GlassCheckbox(label = "Remember this device", checked = true)
                GlassCheckbox(label = "Circle", shape = LgCheckboxShape.Circle, checked = false)
                GlassCheckbox(label = "Large green", size = LgCheckboxSize.Lg, color = Color(0xFF34C759), description = "A second line")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                GlassCheckbox(label = "", size = LgCheckboxSize.Sm, checked = true)
                GlassCheckbox(label = "", size = LgCheckboxSize.Md, checked = false)
                GlassCheckbox(label = "", size = LgCheckboxSize.Lg, checked = true, enabled = false)
            }
        }
        Lbl("GlassRangeSlider: sm 8 / md 12 / lg 18 / xl 26 dp; hold the thumb, press the track")
        var brightness by remember { mutableStateOf(40f) }
        GlassRangeSlider(label = "Brightness", value = brightness, onChange = { brightness = it }, startIcon = LgCtlGlyphName.Moon, endIcon = LgCtlGlyphName.Sun)
        GlassRangeSlider(label = "Small", value = 30f, size = LgSliderSize.Sm, color = Color(0xFF34C759))
        GlassRangeSlider(label = "Large", value = 60f, size = LgSliderSize.Lg, color = Color(0xFFFF9500))
        GlassRangeSlider(label = "Extra large, clear at rest", value = 75f, size = LgSliderSize.Xl, color = Color(0xFFFF2D55), restFrost = 0f, startIcon = LgCtlGlyphName.Volume)

        Lbl("GlassInput: type, the clear button pinches off as a droplet; empty + Validate shakes")
        var text by remember { mutableStateOf("") }
        var tried by remember { mutableStateOf(0) }
        var shownMsg by remember { mutableStateOf(false) }
        val controller = rememberLgInputController()
        GlassInput(text, { text = it }, size = LgInputSize.Lg, placeholder = "you@example.com", label = "Email", controller = controller, width = androidx.compose.ui.unit.Dp.Unspecified, modifier = Modifier.fillMaxWidth(),
            start = { LgCtlGlyph(LgCtlGlyphName.Search, size = 18.dp) })
        GlassInputError("Enter your email address.", show = tried > 0 && text.isEmpty(), trigger = tried, onShownChange = { shownMsg = it })
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = if (shownMsg) 40.dp else 0.dp)) {
            GlassButton("Validate", { tried++; if (text.isEmpty()) controller.shake() }, size = LgButtonSize.Sm)
            GlassInput(defaultValue = "example.com", start = { Text("https://", fontSize = 14.sp) }, size = LgInputSize.Md, label = "Website")
            GlassInput(defaultValue = "", placeholder = "Small", size = LgInputSize.Sm, label = "Small")
        }

        Lbl("GlassSearch: click and wait 2 s (layers bud off), type 'n' (they melt back, the best match completes, results grow; Files answers 0.5 s later)")
        val files = listOf("Friday khutbah notes.md", "Hajj checklist.pdf", "Nawawi forty hadith.pdf", "Ramadan plan.md", "Sirah reading list.md", "Zakat sheet.xlsx")
        var opened by remember { mutableStateOf<String?>(null) }
        val layers = remember {
            listOf(
                LgSearchLayer("apps", "Apps", { LgCtlGlyph(LgCtlGlyphName.Settings, size = 20.dp) }, items = listOf(
                    LgSearchItem("calendar", "Calendar", keywords = listOf("hijri")), LgSearchItem("maps", "Maps"), LgSearchItem("notes", "Notes"),
                    LgSearchItem("prayer", "Prayer times", keywords = listOf("salah", "adhan")), LgSearchItem("qibla", "Qibla", keywords = listOf("compass")), LgSearchItem("quran", "Quran", keywords = listOf("mushaf")),
                )),
                LgSearchLayer("files", "Files", { LgCtlGlyph(LgCtlGlyphName.ArrowRight, size = 20.dp) }, search = { q, _ ->
                    delay(500)
                    files.filter { it.lowercase().contains(q.lowercase()) }.map { LgSearchItem(it, it, description = "Documents") }
                }),
                LgSearchLayer("people", "People", { LgCtlGlyph(LgCtlGlyphName.Sparkle, size = 20.dp) }, items = listOf(
                    LgSearchItem("bilal", "Bilal ibn Rabah", description = "The first muezzin"), LgSearchItem("muadh", "Muadh ibn Jabal", description = "Teacher of Yemen"),
                    LgSearchItem("umar", "Umar ibn al-Khattab", description = "Al-Faruq"),
                )),
                LgSearchLayer("actions", "Actions", { LgCtlGlyph(LgCtlGlyphName.Bell, size = 20.dp) }, items = listOf(
                    LgSearchItem("new", "New note", keywords = listOf("create", "write")), LgSearchItem("night", "Night mode", keywords = listOf("dark")),
                )),
            )
        }
        GlassSearch(layers, "Search", placeholder = if (opened != null) "Opened $opened. Search again" else "Search", limit = 3, onAction = { item, _ -> opened = item.label })
        Lbl("GlassSearch, quick tempo, tinted")
        GlassSearch(layers, "Search", placeholder = "Quick, tinted", material = LgMaterial.Tinted, fill = Color(0xFF1D4ED8), tempo = LgTempo.Quick, limit = 3)
    }
}

@Composable
private fun Lbl(text: String) {
    Text(text, color = Color.White, fontSize = 12.sp, modifier = Modifier.background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 3.dp))
}
