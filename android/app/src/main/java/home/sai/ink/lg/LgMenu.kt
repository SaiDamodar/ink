package home.sai.ink.lg

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.focusable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * glass-menu.tsx: a menu its button grows into (GlassPopup with `opening: 'grow'`): items, checkbox and radio items, groups,
 * labels, shortcuts, separators and submenus. The behaviour UI SDK owns in the kit (open/close, outside press, Escape = Back,
 * focus) is the overlay host's here: a press outside closes it, Back closes it. Not ported: arrow keys / typeahead (hardware
 * keyboard on a tablet), the `asChild` trigger on a button group's item (the group's glass growing into the menu).
 */

private val MenuSpec = LgPopupSpec(
    triggerHeight = 48.dp, triggerPadStart = 20.dp, triggerPadEnd = 20.dp, triggerGap = 8.dp, triggerTextSize = 15.sp, triggerWeight = FontWeight.Medium,
    surfaceRadius = 24.dp, surfacePadding = 6.dp, surfaceMinWidth = 176.dp, surfaceTextSize = 15.sp,
)

/** A control (default: a pill 48 dp tall) whose glass becomes the menu: it pours towards where the menu lies, the label goes, the items show as the glass opens over them. */
@Composable
fun LgMenu(
    label: @Composable RowScope.() -> Unit,
    modifier: Modifier = Modifier,
    open: Boolean? = null,
    onOpenChange: ((Boolean) -> Unit)? = null,
    tempo: LgTempo? = null,
    side: LgSide = LgSide.Bottom,
    align: LgAlign = LgAlign.Start,
    sideOffset: Dp = 8.dp,
    /** Round it for a single icon: `LgPopupSpec` with no horizontal padding and a [modifier] of `Modifier.width(48.dp)`. */
    spec: LgPopupSpec = MenuSpec,
    enabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    var inner by remember { mutableStateOf(false) }
    val isOpen = open ?: inner
    LgPopup(
        open = isOpen, onOpenChange = { inner = it; onOpenChange?.invoke(it) }, label = label, modifier = modifier,
        opening = LgPopupOpening.Grow, tempo = tempo, spec = spec, side = side, align = align, sideOffset = sideOffset, enabled = enabled,
    ) { content() }
}

/** A single-icon menu control: a 48 dp round glass (`w-12 px-0`). */
val LgMenuIconSpec = MenuSpec.copy(triggerPadStart = 0.dp, triggerPadEnd = 0.dp)

// ===================================================================================================== the rows

/** Each item's place in the queue (`--glass-i`): a stretching list's items come in one after another; a menu's all at once. */
@Stable
class LgItemSeq { var n = 0; fun next() = n++ }
val LocalLgItemSeq = compositionLocalOf<LgItemSeq?> { null }

@Composable
fun rememberLgItemIndex(): Int {
    val s = LocalLgItemSeq.current
    return remember { s?.next() ?: 0 }
}

private val RED_LIGHT = Color(0xFFDC2626)
private val RED_DARK = Color(0xFFF87171)

/** One row of the menu: h-10, rounded-2xl, px-3.5, gap-2.5, medium; highlighted (hover, press, focus): the ink at 10%. */
@Composable
internal fun LgMenuRow(
    onClick: (() -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true, destructive: Boolean = false, bold: Boolean = false,
    highlight: Float = 0.10f, content: @Composable RowScope.() -> Unit,
) {
    val index = rememberLgItemIndex()
    val light = LocalLgPopupLight.current
    val ink = LocalContentColor.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val lit = enabled && (hovered || pressed || focused)
    val color = if (destructive) (if (light) RED_LIGHT else RED_DARK) else ink
    Row(
        modifier
            .lgPopupItem(index, if (enabled) 1f else 0.4f)
            .fillMaxWidth()
            .height(40.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (lit) ink.copy(alpha = highlight) else Color.Transparent)
            .hoverable(interaction)
            .then(if (onClick != null) Modifier.lgPopupPick(enabled).clickable(interaction, null, enabled = enabled, role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(LocalContentColor provides color) {
            ProvideTextStyle(TextStyle(fontSize = 15.sp, fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Medium)) { content() }
        }
    }
}

/** An action. Pressing it runs [onSelect] and closes the menu. [destructive] paints it red. */
@Composable
fun LgMenuItem(onSelect: () -> Unit, modifier: Modifier = Modifier, destructive: Boolean = false, enabled: Boolean = true, closeOnSelect: Boolean = true, content: @Composable RowScope.() -> Unit) {
    val close = LocalLgPopupClose.current
    LgMenuRow({ onSelect(); if (closeOnSelect) close() }, modifier, enabled, destructive, content = content)
}

/** A text-only [LgMenuItem]. */
@Composable
fun LgMenuItem(text: String, onSelect: () -> Unit, modifier: Modifier = Modifier, destructive: Boolean = false, enabled: Boolean = true, closeOnSelect: Boolean = true) =
    LgMenuItem(onSelect, modifier, destructive, enabled, closeOnSelect) { Text(text, maxLines = 1) }

/** The check of a checkbox item (`M5 12.5l4.5 4.5L19 7.5`, 2.4 wide) in a 16 dp box. */
@Composable
private fun CheckMark(color: Color) {
    Canvas(Modifier.size(16.dp)) {
        val s = size.width / 24f
        val p = Path().apply { moveTo(5f * s, 12.5f * s); lineTo(9.5f * s, 17f * s); lineTo(19f * s, 7.5f * s) }
        drawPath(p, color, style = Stroke(2.4f * s, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** An option that is on or off. The menu stays open unless [closeOnSelect]. */
@Composable
fun LgMenuCheckboxItem(checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, closeOnSelect: Boolean = false, content: @Composable RowScope.() -> Unit) {
    val close = LocalLgPopupClose.current
    val ink = LocalContentColor.current
    LgMenuRow({ onCheckedChange(!checked); if (closeOnSelect) close() }, modifier, enabled) {
        content()
        Spacer(Modifier.weight(1f))
        // `ml-auto pl-4`
        Box(Modifier.padding(start = 16.dp).size(16.dp)) { if (checked) CheckMark(ink) }
    }
}

@Stable
class LgRadioState(val value: String?, val onValueChange: (String) -> Unit)
val LocalLgRadio = compositionLocalOf<LgRadioState?> { null }

/** Radio items that share one value. */
@Composable
fun LgMenuRadioGroup(value: String?, onValueChange: (String) -> Unit, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    CompositionLocalProvider(LocalLgRadio provides LgRadioState(value, onValueChange)) { Column(modifier) { content() } }
}

/** One choice in a [LgMenuRadioGroup]: a dot at its end marks the chosen one. */
@Composable
fun LgMenuRadioItem(value: String, modifier: Modifier = Modifier, enabled: Boolean = true, closeOnSelect: Boolean = false, content: @Composable RowScope.() -> Unit) {
    val close = LocalLgPopupClose.current
    val radio = LocalLgRadio.current
    val ink = LocalContentColor.current
    LgMenuRow({ radio?.onValueChange?.invoke(value); if (closeOnSelect) close() }, modifier, enabled) {
        content()
        Spacer(Modifier.weight(1f))
        Box(Modifier.padding(start = 16.dp).size(16.dp), contentAlignment = Alignment.Center) {
            if (radio?.value == value) Box(Modifier.size(8.dp).clip(RoundedCornerShape(percent = 50)).background(ink))
        }
    }
}

/** Items that belong together, named by an [LgMenuLabel] inside. */
@Composable
fun LgMenuGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Column(modifier) { content() }

/** The quiet heading of a group: px-3.5 pt-2 pb-1 text-xs font-medium opacity-55. */
@Composable
fun LgMenuLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 4.dp).alpha(0.55f), fontSize = 12.sp, fontWeight = FontWeight.Medium)
}

/** The keys of an item's shortcut, at its end: `⌘S` (ml-auto pl-6 text-[13px] tracking-wide opacity-50). */
@Composable
fun RowScope.LgMenuShortcut(text: String, modifier: Modifier = Modifier) {
    Spacer(Modifier.weight(1f))
    Text(text, modifier.padding(start = 24.dp).alpha(0.5f), fontSize = 13.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.325.sp, maxLines = 1)
}

/** A hairline between items (mx-3.5 my-1 h-px, the ink at 15%). It takes a place in a stretching list's queue. */
@Composable
fun LgMenuSeparator(modifier: Modifier = Modifier) {
    val index = rememberLgItemIndex()
    val ink = LocalContentColor.current
    Box(modifier.lgPopupItem(index).fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp).height(1.dp).background(ink.copy(alpha = 0.15f)))
}

// ===================================================================================================== submenus

@Stable
class LgSubState {
    var open by mutableStateOf(false)
    @JvmField var rowL = 0f; @JvmField var rowT = 0f; @JvmField var rowR = 0f; @JvmField var rowB = 0f
}
val LocalLgSub = compositionLocalOf<LgSubState?> { null }

/** A submenu: an [LgMenuSubTrigger] and an [LgMenuSubContent], inside a menu's content. */
@Composable
fun LgMenuSub(content: @Composable () -> Unit) {
    val st = remember { LgSubState() }
    CompositionLocalProvider(LocalLgSub provides st) { content() }
}

/** The row that opens its submenu: on hover or a press. */
@Composable
fun LgMenuSubTrigger(text: String, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val st = LocalLgSub.current
    val d = LocalDensity.current.density
    val ink = LocalContentColor.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    LaunchedEffect(hovered) { if (hovered && st != null) st.open = true }
    Box(Modifier.onGloballyPositioned { c ->
        val p = c.positionInWindow()
        st?.let { it.rowL = p.x / d; it.rowT = p.y / d; it.rowR = (p.x + c.size.width) / d; it.rowB = (p.y + c.size.height) / d }
    }) {
        // `data-[open]:bg-current/10`
        LgMenuRow({ st?.open = true }, modifier.background(if (st?.open == true) ink.copy(alpha = 0.10f) else Color.Transparent, RoundedCornerShape(16.dp)).hoverable(interaction), enabled) {
            Text(text, maxLines = 1)
            Spacer(Modifier.weight(1f))
            Canvas(Modifier.size(16.dp).alpha(0.5f)) {
                val s = size.width / 24f
                val p = Path().apply { moveTo(9f * s, 6f * s); lineTo(15f * s, 12f * s); lineTo(9f * s, 18f * s) }
                drawPath(p, ink, style = Stroke(2f * s, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

private val SubEase = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)

/**
 * The submenu: a card of the menu's own glass beside its row (14 px clear of it, its first rows level with the row's). It
 * fades in where it lies, from 97%, in 150 ms, and out again in 100 ms. It is an overlay of its own, over the menu.
 */
@Composable
fun LgMenuSubContent(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val st = LocalLgSub.current ?: return
    val close = LocalLgPopupClose.current
    val light = LocalLgPopupLight.current
    val ink = LocalContentColor.current
    val prog = remember { Animatable(0f) }
    LaunchedEffect(st.open) { prog.animateTo(if (st.open) 1f else 0f, tween(if (st.open) 150 else 100, easing = SubEase)) }
    LgOverlay(visible = st.open || prog.value > 0.001f) {
        val ctl = LocalLgOverlay.current
        val d = LocalDensity.current.density
        // (Outside the menu's own queue: a submenu's rows are not its items.)
        CompositionLocalProvider(LocalLgPopupMotion provides null, LocalLgPopupClose provides close, LocalLgPopupLight provides light, LocalContentColor provides ink, LocalLgItemSeq provides null) {
            Layout(
                content = {
                    ProvideTextStyle(TextStyle(fontSize = 15.sp)) {
                        Column(
                            modifier
                                .graphicsLayer {
                                    alpha = prog.value
                                    val s = 0.97f + 0.03f * prog.value
                                    scaleX = s; scaleY = s
                                    transformOrigin = TransformOrigin(0f, 0.1f)
                                }
                                .lgSurfaceGlass(RoundedCornerShape(24.dp), shadow = LgShadow.Card)
                                .padding(6.dp),
                        ) { content() }
                    }
                },
                modifier = Modifier.androidx_fillMax(),
            ) { ms, c ->
                val maxW = max(1, c.maxWidth - (16f * d).roundToInt())
                val w0 = try { ms[0].maxIntrinsicWidth(c.maxHeight) } catch (_: Throwable) { maxW }
                val w = min(max(w0, (176f * d).roundToInt()), maxW)
                val p = ms[0].measure(Constraints(minWidth = w, maxWidth = w, minHeight = 0, maxHeight = max(1, c.maxHeight - (16f * d).roundToInt())))
                val ox = (ctl?.winX ?: 0f); val oy = (ctl?.winY ?: 0f)
                // sideOffset 14, alignOffset -6; to the other side when there is no room.
                var x = (st.rowR + 14f) * d
                if (x + p.width > ox + c.maxWidth - 8f * d) x = (st.rowL - 14f) * d - p.width
                var y = (st.rowT - 6f) * d
                y = y.coerceIn(oy + 8f * d, max(oy + 8f * d, oy + c.maxHeight - 8f * d - p.height))
                layout(c.maxWidth, c.maxHeight) { p.place((x - ox).roundToInt(), (y - oy).roundToInt()) }
            }
        }
    }
}

private fun Modifier.androidx_fillMax(): Modifier = this.then(Modifier.fillMaxSize())
