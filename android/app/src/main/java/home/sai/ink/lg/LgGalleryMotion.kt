package home.sai.ink.lg

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay

/**
 * Phase 2C gallery: tabs, the travelling lens, the accordion (pills + tiles), slide to confirm, the action button (droplet,
 * pending/success, sweep), the page turn (sweep / gather) and GlassReveal / droplets. Called once from LiquidGlassGallery.
 */
@Composable
fun LgGalleryMotionSection() {
    val root = LocalLgRoot.current
    val density = LocalDensity.current.density
    var page by remember { mutableIntStateOf(1) }

    MLabel("2C · GlassTabs (press, drag, the lens travels) · page $page")
    var tab by remember { mutableStateOf("week") }
    GlassTabs(
        listOf(LgTabOption("day", "Day"), LgTabOption("week", "Week"), LgTabOption("month", "Month"), LgTabOption("year", "Year")),
        tab, { tab = it },
    )
    var tabL by remember { mutableStateOf(1) }
    GlassTabs(listOf(LgTabOption(0, "Sm"), LgTabOption(1, "Lg tabs"), LgTabOption(2, "Third")), tabL, { tabL = it }, size = LgTabsSize.Lg)

    MLabel("GlassLens as a building block: a custom segmented row")
    var seg by remember { mutableIntStateOf(0) }
    GlassLens(seg, { seg = it as Int }, lensColor = Color(0xFF404040), selectedColor = Color.White, trackColor = Color.White.copy(alpha = 0.08f)) {
        Row(Modifier.padding(4.dp)) {
            for (i in 0 until 3) {
                Box(Modifier.lensOption(i).width(88.dp).padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                    Text(listOf("Pen", "Marker", "Eraser")[i], fontSize = 13.sp, fontWeight = FontWeight.Medium, color = if (i == selected) selectedColor else Color(0xFFA3A3A3))
                }
            }
        }
    }

    MLabel("GlassAccordion · pills (press a pill; up / down / close step and close)")
    val acc = rememberLgAccordionState()
    val items = remember {
        listOf(
            LgAccordionItem("ink", "Ink") { Text("Pressure-sensitive strokes, drawn on the GPU.") },
            LgAccordionItem("glass", "Liquid glass") { Text("A lens that bends the page behind it: refraction, frost, a rim of light.") },
            LgAccordionItem("sync", "Sync") { Text("Notes travel to the laptop and back over your own network.") },
            LgAccordionItem("off", "Disabled", disabled = true) { Text("-") },
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        GlassAccordionPrevious(acc); GlassAccordionNext(acc); GlassAccordionClose(acc)
    }
    GlassAccordion(items, Modifier.fillMaxWidth(), acc)
    MLabel("GlassAccordion · tiles (bounce) and tiles quick / flat")
    val faq = remember {
        listOf(
            LgAccordionItem("a", "When does the glass draw?") { Text("Once the root has a picture of the page; until then the frosted fallback shows.") },
            LgAccordionItem("b", "Why does it bounce?") { Text("The height runs on a spring of stiffness 300 and damping 20: 11% past, settled by 650 ms.") },
            LgAccordionItem("c", "Can several open?") { Text("Set multiple = true on the state.") },
        )
    }
    GlassAccordion(faq, Modifier.width(420.dp), rememberLgAccordionState(listOf("a")), variant = LgAccordionVariant.Tiles)
    GlassAccordion(faq, Modifier.width(420.dp), rememberLgAccordionState(multiple = true), variant = LgAccordionVariant.Tiles, bounce = false, tempo = LgTempo.Quick)

    MLabel("GlassSlideToConfirm · succeeds after 1.2 s · fails · page turn")
    GlassSlideToConfirm("Slide to send", onConfirm = { delay(1200) }, Modifier.width(360.dp), pendingLabel = "Sending", successLabel = "Sent", resetAfter = 2000)
    GlassSlideToConfirm("Slide to fail", onConfirm = { delay(800); error("nope") }, Modifier.width(360.dp), pendingLabel = "Trying", errorLabel = "Failed, slide again", fillColor = Color(0xFFE11D48))
    GlassSlideToConfirm("Slide to turn the page", onConfirm = { delay(600) }, Modifier.width(360.dp), successLabel = "Turned", resetAfter = 2500, pageTurn = LgSweepSpec(change = { page++ }))

    MLabel("GlassActionButton · droplet merge, pending / success, resetAfter · with a sweep")
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        GlassActionButton("Save", onAction = { delay(1000) }, pendingLabel = "Saving", successLabel = "Saved", resetAfter = 1800)
        GlassActionButton("Publish", onAction = { delay(900) }, pendingLabel = "Publishing", successLabel = "Live", resetAfter = 2500, material = LgMaterial.Tinted, fill = Color(0xFF2563EB), sweep = LgSweepSpec(change = { page++ }))
    }

    MLabel("Sweep / gather straight from the root (LgSweep): from the top, from this button, a gather")
    var at by remember { mutableStateOf(Rect.Zero) }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.onGloballyPositioned { c -> val p = c.positionInWindow(); at = Rect(p, androidx.compose.ui.geometry.Size(c.size.width.toFloat(), c.size.height.toFloat())) }) {
        GlassButton("sweepPage", {
            val r = root ?: return@GlassButton
            val done = CompletableDeferred<Unit>().also { it.complete(Unit) }
            if (!r.sweep.sweepPage(lgSweepFrom(at, LgSweepFrom.Top, density, r), done, { page++ })) page++
        })
        GlassButton("sweepFrom here", {
            val r = root ?: return@GlassButton
            val done = CompletableDeferred<Unit>().also { it.complete(Unit) }
            if (!r.sweep.sweepPage(lgSweepFrom(at, LgSweepFrom.Center, density, r, ended = true), done, { page++ })) page++
        })
        GlassButton("gather", { root?.sweep?.gather(Offset(at.center.x / density, at.center.y / density)) })
    }

    MLabel("GlassReveal (icon opens into its word) · droplets")
    var rev by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        GlassButton(onClick = { rev = !rev }) {
            GlassReveal(rev, word = { Text("Back", fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }, icon = { Text("‹", fontSize = 18.sp) })
        }
        GlassButtonGroup {
            GlassButtonGroupRevealItem("Archive", {}) { Text("▣", fontSize = 14.sp) }
            GlassButtonGroupRevealItem("Report", {}) { Text("!", fontSize = 14.sp) }
        }
    }
}

@Composable
private fun MLabel(text: String) {
    Text(text, color = Color.White, fontSize = 12.sp, modifier = Modifier.background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 3.dp))
}
