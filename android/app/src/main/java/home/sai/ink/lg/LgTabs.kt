package home.sai.ink.lg

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * glass-tabs.tsx: a segmented control whose selection slides as a liquid glass lens (the lens is LgLensTravel.kt).
 * The kit's UI SDK behaviour (radiogroup, arrow keys, hidden form radio) is left to Compose semantics; the Android port keeps the
 * look and the press / drag / travel behaviour of the lens.
 */

/** glass-tabs.tsx `sizes`: h-7 px-3 text-xs gap-1.5 icon 14 / h-8 px-3.5 text-[13px] gap-1.5 icon 16 / h-10 px-4 text-sm gap-2 icon 16. */
enum class LgTabsSize(val height: Dp, val padH: Dp, val text: TextUnit, val gap: Dp, val icon: Dp) {
    Sm(28.dp, 12.dp, 12.sp, 6.dp, 14.dp),
    Md(32.dp, 14.dp, 13.sp, 6.dp, 16.dp),
    Lg(40.dp, 16.dp, 14.sp, 8.dp, 16.dp),
}

class LgTabOption<T : Any>(val value: T, val label: String? = null, val icon: (@Composable () -> Unit)? = null, val description: String? = null)

private val Neutral400 = Color(0xFFA3A3A3)
private val Neutral500 = Color(0xFF737373)
private val Neutral700 = Color(0xFF404040)

/**
 * glass-tabs.tsx `GlassTabs`. [dark] picks the kit's `dark:` classes (Ink is a black page): track white 8 % (light: black 5 %),
 * highlight neutral-700 (light: white), the selected label white (light: neutral-900) and dim neutral-400 (light neutral-500)
 * while the lens travels, unselected labels neutral-400 (light neutral-500). [highlightColor] = `highlightClassName`'s colour.
 */
@Composable
fun <T : Any> GlassTabs(
    options: List<LgTabOption<T>>,
    value: T?,
    onValueChange: (T) -> Unit,
    modifier: Modifier = Modifier,
    size: LgTabsSize = LgTabsSize.Md,
    dark: Boolean = true,
    highlightColor: Color? = null,
    enabled: Boolean = true,
) {
    val track = if (dark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.05f)
    val highlight = highlightColor ?: if (dark) Neutral700 else Color.White
    val selectedText = if (dark) Color.White else LgNeutral900
    val travelText = if (dark) Neutral400 else Neutral500
    val idleText = if (dark) Neutral400 else Neutral500
    GlassLens(
        selected = value, onSelect = { k -> @Suppress("UNCHECKED_CAST") onValueChange(k as T) },
        lensColor = highlight, selectedColor = selectedText, trackColor = track, modifier = modifier, enabled = enabled,
    ) {
        val live = mode == LgLensMode.Live
        Row(Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            for (o in options) {
                val isSelected = o.value == value
                // [data-glass-traveling]: the selected label is painted as unselected, so it reads under clear glass.
                val own = if (isSelected) (if (traveling) travelText else selectedText) else idleText
                val target = when (mode) {
                    LgLensMode.Live -> own
                    LgLensMode.Back -> through(own)
                    LgLensMode.Front -> selectedText
                }
                // transition-colors 200 ms; none while the lens moves.
                val color by animateColorAsState(target, tween(if (moving || mode != LgLensMode.Live) 0 else 200), label = "tab")
                val interaction = remember { MutableInteractionSource() }
                var m: Modifier = Modifier.height(size.height)
                if (live) {
                    m = m.lensOption(o.value, enabled)
                        .semantics { role = Role.RadioButton; this.selected = isSelected; o.description?.let { contentDescription = it } }
                        .clickable(interaction, null, enabled = enabled, role = Role.RadioButton) { onValueChange(o.value) }
                }
                Row(
                    m.padding(horizontal = size.padH),
                    horizontalArrangement = Arrangement.spacedBy(size.gap, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CompositionLocalProvider(LocalContentColor provides color) {
                        o.icon?.let { Box(Modifier.size(size.icon)) { it() } }
                        if (!o.label.isNullOrEmpty()) Text(o.label, fontSize = size.text, fontWeight = FontWeight.SemiBold, maxLines = 1, color = color)
                    }
                }
            }
        }
    }
}
