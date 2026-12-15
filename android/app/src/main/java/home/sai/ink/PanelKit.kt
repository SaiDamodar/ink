package home.sai.ink

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Notewise's tool-details building blocks, rebuilt from its own layouts (docs/notewise-ui: view_property_slider,
 * view_segment_control, fragment_tool_details_color, fragment_tool_preview, fragment_*_tool_details). Every tool panel
 * is NwPanel { NwPreview; NwSlider; NwDivider; NwRow(...) { NwToggleGroup / NwSegment / Switch }; NwColorRow }.
 * Measures come from those layouts: rows 48 dp, slider block 80 dp, preview 92 dp, segment 44/36 dp, colour row 72 dp.
 */

/** Floating card: centred title, round close button, scrolling body. */
@Composable
fun NwPanel(title: String, onClose: () -> Unit, modifier: Modifier = Modifier, width: Dp = 380.dp, content: @Composable ColumnScope.() -> Unit) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(28.dp)
    Surface(modifier.width(width), shape = shape, color = Color.Transparent, contentColor = cs.onSurface, shadowElevation = 8.dp) {   // glass, tinted variant: it floats over the canvas
        Column(Modifier.glass(shape, tint = cs.surfaceContainerHigh, alpha = GlassStyle.POPUP_ALPHA).padding(bottom = 16.dp)) {
            Box(Modifier.fillMaxWidth().height(56.dp)) {
                Text(title, Modifier.align(Alignment.Center), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                val src = remember { MutableInteractionSource() }
                Box(Modifier.align(Alignment.CenterEnd).padding(end = 12.dp).size(32.dp).pressScale(src, 0.88f).clip(CircleShape).background(cs.surfaceContainerHighest)
                    .clickable(src, ripple(), onClick = onClose), contentAlignment = Alignment.Center) { Ic(R.drawable.nw_cross, 18.dp) }
            }
            Column(Modifier.heightIn(max = 620.dp).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), content = content)
        }
    }
}

/** 92 dp preview strip on a faint dot grid (ToolPreviewBackgroundView). */
@Composable
fun NwPreview(height: Dp = 92.dp, content: @Composable BoxScope.() -> Unit) {
    val dot = MaterialTheme.colorScheme.outlineVariant
    Box(Modifier.fillMaxWidth().height(height).padding(bottom = 8.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val step = 32.dp.toPx(); var y = step / 2
            while (y < size.height) { var x = step / 2; while (x < size.width) { drawCircle(dot, 1.5f, Offset(x, y)); x += step }; y += step }
        }
        content()
    }
}

/** view_property_slider: title + value pill, then − slider +. */
@Composable
fun NwSlider(title: String, value: Float, range: ClosedFloatingPointRange<Float>, step: Float = 1f, format: (Float) -> String = { "${it.toInt()}" },
             onChange: (Float) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val view = LocalView.current
    fun snap(v: Float) = (Math.round(v / step) * step).coerceIn(range.start, range.endInclusive)
    Column(Modifier.fillMaxWidth().height(80.dp)) {
        Row(Modifier.fillMaxWidth().height(32.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Box(Modifier.widthIn(min = 64.dp).height(32.dp).clip(RoundedCornerShape(16.dp)).background(cs.surfaceContainerHighest).padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center) { Text(format(value), style = MaterialTheme.typography.labelLarge) }
        }
        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ Haptics.tick(view); onChange(snap(value - step)) }, Modifier.size(40.dp)) { Ic(R.drawable.nw_minus_small, 20.dp) }
            Slider(value, { onChange(snap(it)) }, Modifier.weight(1f), valueRange = range)
            IconButton({ Haptics.tick(view); onChange(snap(value + step)) }, Modifier.size(40.dp)) { Ic(R.drawable.nw_plus_small, 20.dp) }
        }
    }
}

@Composable
fun NwDivider() = HorizontalDivider(Modifier.padding(vertical = 10.dp), color = MaterialTheme.colorScheme.outlineVariant)

/** 48 dp labelled row with a trailing control. */
@Composable
fun NwRow(label: String, height: Dp = 48.dp, sub: String? = null, trailing: @Composable RowScope.() -> Unit) =
    Row(Modifier.fillMaxWidth().heightIn(min = height), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing()
    }

@Composable
fun NwSwitchRow(label: String, checked: Boolean, sub: String? = null, onChange: (Boolean) -> Unit) =
    NwRow(label, sub = sub) { Switch(checked, onChange) }

/** MaterialButtonToggleGroup: joined outline pill; each item is an icon (or short text); multi = independent toggles (B/I/U/S). */
@Composable
fun NwToggleGroup(items: List<Pair<Int?, String>>, isOn: (Int) -> Boolean, onTap: (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val view = LocalView.current
    Row(Modifier.height(40.dp).clip(RoundedCornerShape(20.dp)).border(1.dp, cs.outline, RoundedCornerShape(20.dp))) {
        items.forEachIndexed { i, (icon, text) ->
            if (i > 0) VerticalDivider(color = cs.outline)
            val bg by animateColorAsState(if (isOn(i)) cs.secondaryContainer else Color.Transparent, Motion.std(), label = "tgBg")
            val fg by animateColorAsState(if (isOn(i)) cs.onSecondaryContainer else cs.onSurface, Motion.std(), label = "tgFg")
            Box(Modifier.fillMaxHeight().widthIn(min = 48.dp).background(bg).clickable { Haptics.tick(view); onTap(i) }
                .padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                if (icon != null) Ic(icon, 20.dp, tint = fg) else Text(text, style = MaterialTheme.typography.labelLarge, color = fg)
            }
        }
    }
}

/** view_segment_control: 44 dp track, 36 dp sliding pill under the selected item. */
@Composable
fun NwSegment(items: List<Pair<Int?, String>>, selected: Int, modifier: Modifier = Modifier, onSelect: (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val view = LocalView.current
    BoxWithConstraints(modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(22.dp)).background(cs.surfaceContainerHighest).padding(4.dp)) {
        val itemW = maxWidth / items.size.coerceAtLeast(1)
        val off by animateDpAsState(itemW * selected, Motion.std(), label = "seg")
        Box(Modifier.offset(x = off).width(itemW).height(36.dp).clip(RoundedCornerShape(18.dp)).background(cs.surface))
        Row(Modifier.fillMaxSize()) {
            items.forEachIndexed { i, (icon, text) ->
                Row(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(18.dp)).clickable { if (i != selected) Haptics.tick(view); onSelect(i) }, horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically) {
                    val fg by animateColorAsState(if (i == selected) cs.onSurface else cs.onSurfaceVariant, Motion.std(), label = "segFg")
                    if (icon != null) Ic(icon, 20.dp, tint = fg)
                    if (text.isNotEmpty()) Text(text, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center,
                        modifier = Modifier.padding(start = if (icon != null) 6.dp else 0.dp), color = fg)
                }
            }
        }
    }
}

private fun contrast(a: Color, b: Color): Float { val l1 = a.luminance() + 0.05f; val l2 = b.luminance() + 0.05f; return maxOf(l1, l2) / minOf(l1, l2) }

/** One swatch: selected scales 1.2×; outlined only when it would vanish against the panel (contrast < 2.5, Notewise zv.m2). */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun NwSwatch(hex: String?, selected: Boolean, size: Dp = 30.dp, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val view = LocalView.current
    val s by animateFloatAsState(if (selected) 1.2f else 1f, Motion.bouncy(), label = "sw")
    val col = hex?.let { Color(parseColour(it)) }
    Box(Modifier.padding(horizontal = 5.dp).size(size).scale(s).clip(CircleShape)
        .then(if (col == null || contrast(col, cs.surfaceContainerHigh) < 2.5f) Modifier.border(1.dp, cs.outline, CircleShape) else Modifier)
        .then(if (selected) Modifier.border(2.dp, cs.surfaceContainerHigh, CircleShape) else Modifier)
        .background(col ?: Color.Transparent).combinedClickable(onLongClick = onLongClick, onClick = { Haptics.tick(view); onClick() }), contentAlignment = Alignment.Center) {
        if (col == null) Ic(R.drawable.nw_cross, 16.dp, tint = cs.onSurfaceVariant)   // "no colour"
    }
}

/** fragment_tool_details_color: "Color" + add / reorder, swatch strip, divider, colour wheel. Pass null in [colors] for a "no colour" swatch. */
@Composable
fun NwColorRow(title: String, colors: List<String?>, selected: String?, onPick: (String?) -> Unit, onWheel: (() -> Unit)? = null, onAdd: (() -> Unit)? = null,
               onLong: ((String) -> Unit)? = null, onManage: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            if (onManage != null) IconButton(onManage, Modifier.size(40.dp)) { Ic(R.drawable.nw_reorder_list, 20.dp) }
            if (onAdd != null) IconButton(onAdd, Modifier.size(40.dp)) { Ic(R.drawable.nw_plus, 20.dp) }
        }
        Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                colors.forEach { c -> NwSwatch(c, c.equals(selected, ignoreCase = true), onLongClick = if (c != null && onLong != null) ({ onLong(c) }) else null) { onPick(c) } }
            }
            if (onWheel != null) {
                VerticalDivider(Modifier.height(24.dp).padding(horizontal = 6.dp))
                Box(Modifier.size(30.dp).clip(CircleShape).background(Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)))
                    .clickable(onClick = onWheel))
            }
        }
    }
}
