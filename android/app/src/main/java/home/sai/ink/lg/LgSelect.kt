package home.sai.ink.lg

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * glass-select.tsx: a select whose list is one body of liquid glass with its trigger: it swells out of the whole button, holds
 * on by a neck that thins and snaps, and closes by the same motion played backwards (GlassPopup, `opening: 'stretch'`,
 * `matchWidth`). The options come in one after another.
 */

class LgSelectOption(val value: String, val label: String, val disabled: Boolean = false)

private val SelectSpec = LgPopupSpec(
    triggerHeight = 48.dp, triggerPadStart = 20.dp, triggerPadEnd = 16.dp, triggerTextSize = 15.sp, triggerWeight = FontWeight.Medium,
    triggerFill = true, triggerSpread = true, surfaceRadius = 24.dp, surfacePadding = 6.dp, surfaceTextSize = 15.sp,
)

/** `LgSelect(label = "Role", placeholder = "Pick a role", options = ..., value = v, onValueChange = { v = it })`. */
@Composable
fun LgSelect(
    label: String,
    options: List<LgSelectOption>,
    modifier: Modifier = Modifier,
    value: String? = null,
    onValueChange: (String?) -> Unit = {},
    placeholder: String? = null,
    enabled: Boolean = true,
    tempo: LgTempo? = null,
    width: Dp = 256.dp,
) {
    var open by remember { mutableStateOf(false) }
    val ink = LocalContentColor.current
    Column(modifier.width(width), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // `text-sm font-medium` in the page's ink
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        LgPopup(
            open = open, onOpenChange = { open = it },
            label = {
                val shown = options.firstOrNull { it.value == value }?.label
                Text(shown ?: placeholder ?: "", maxLines = 1, modifier = Modifier.alpha(if (shown == null) 0.6f else 1f))
                Chevron()
            },
            opening = LgPopupOpening.Stretch, tempo = tempo, matchWidth = true, spec = SelectSpec, sideOffset = 12.dp, align = LgAlign.Start, enabled = enabled,
        ) {
            val seq = remember { LgItemSeq() }
            androidx.compose.runtime.CompositionLocalProvider(LocalLgItemSeq provides seq) {
                // `max-h-72 overflow-y-auto rounded-[18px]`
                Column(Modifier.heightIn(max = 288.dp).clip(RoundedCornerShape(18.dp)).verticalScroll(rememberScrollState())) {
                    options.forEach { o -> SelectItem(o, selected = o.value == value) { onValueChange(o.value); open = false } }
                }
            }
        }
    }
}

/** The select's arrow: `m6 9 6 6 6-6`, 16 dp, 60% opacity. */
@Composable
private fun Chevron() {
    val c = LocalContentColor.current
    Canvas(Modifier.size(16.dp).alpha(0.6f)) {
        val s = size.width / 24f
        val p = Path().apply { moveTo(6f * s, 9f * s); lineTo(12f * s, 15f * s); lineTo(18f * s, 9f * s) }
        drawPath(p, c, style = Stroke(2f * s, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** One option: h-10 rounded-2xl px-3.5, medium (semibold when chosen), highlighted black/8 (white/12 on dark glass), disabled 40%. */
@Composable
private fun SelectItem(o: LgSelectOption, selected: Boolean, onPick: () -> Unit) {
    val index = rememberLgItemIndex()
    val light = LocalLgPopupLight.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val on = !o.disabled && (hovered || pressed)
    Row(
        Modifier
            .lgPopupItem(index, if (o.disabled) 0.4f else 1f)
            .fillMaxWidth().height(40.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (on) (if (light) Color.Black.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.12f)) else Color.Transparent)
            .hoverable(interaction)
            .lgPopupPick(!o.disabled)
            .clickable(interaction, null, enabled = !o.disabled, role = Role.Button, onClick = onPick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(o.label, maxLines = 1, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium)
    }
}
