package home.sai.ink.lg

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import kotlin.math.max
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * glass-popover.tsx: a small surface its button unfolds into, right where the button is (GlassPopup with `opening: 'morph'`).
 * Also the soft pill button shared by the popover's Close, the dialog's answers and the toast's action.
 */

private val PopoverSpec = LgPopupSpec(
    triggerHeight = 48.dp, triggerPadStart = 20.dp, triggerPadEnd = 20.dp, triggerGap = 8.dp, triggerTextSize = 15.sp, triggerWeight = FontWeight.Medium,
    surfaceRadius = 26.dp, surfacePadding = 16.dp, surfaceWidth = 288.dp, surfaceTextSize = 15.sp,
)

/**
 * The popover: its control unfolds into it. [from]: `Bottom` (default) the control is thrown up and the popover comes up from
 * below; `Top` it is thrown down and it comes down from above. [over] `Center` (default) lies around the control, `Edge` grows
 * away from its edge ([side]); a given [sideOffset] places it yourself. Closing is a calmer motion: the content fades first,
 * the surface slides back into the control, slowing as it lands, and the control's label returns letter by letter.
 * Open it yourself with [open] / [onOpenChange], or leave them: it keeps its own state.
 */
@Composable
fun LgPopover(
    label: @Composable RowScope.() -> Unit,
    modifier: Modifier = Modifier,
    open: Boolean? = null,
    onOpenChange: ((Boolean) -> Unit)? = null,
    from: LgPopupFrom = LgPopupFrom.Bottom,
    tempo: LgTempo? = null,
    over: LgOver = LgOver.Center,
    side: LgSide = LgSide.Bottom,
    align: LgAlign = LgAlign.Center,
    sideOffset: Dp? = null,
    spec: LgPopupSpec = PopoverSpec,
    enabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    var inner by remember { mutableStateOf(false) }
    val isOpen = open ?: inner
    LgPopup(
        open = isOpen, onOpenChange = { inner = it; onOpenChange?.invoke(it) }, label = label, modifier = modifier,
        opening = LgPopupOpening.Morph, from = from, tempo = tempo, spec = spec,
        side = if (over == LgOver.Center) LgSide.Bottom else side, align = align, sideOffset = sideOffset ?: 0.dp, over = if (sideOffset == null) over else null,
        enabled = enabled,
    ) {
        // The content: a column of its own, 12 px apart (`flex flex-col gap-3`).
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
    }
}

/** A popover whose control is plain text that comes back letter by letter. */
@Composable
fun LgPopover(
    text: String, modifier: Modifier = Modifier, open: Boolean? = null, onOpenChange: ((Boolean) -> Unit)? = null, from: LgPopupFrom = LgPopupFrom.Bottom,
    tempo: LgTempo? = null, over: LgOver = LgOver.Center, side: LgSide = LgSide.Bottom, align: LgAlign = LgAlign.Center, sideOffset: Dp? = null,
    enabled: Boolean = true, content: @Composable ColumnScope.() -> Unit,
) = LgPopover({ LgPopupText(text) }, modifier, open, onOpenChange, from, tempo, over, side, align, sideOffset, PopoverSpec, enabled, content)

/** Names the popover (`px-1 text-base font-semibold tracking-tight`). */
@Composable
fun LgPopoverTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(horizontal = 4.dp), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.025 * 16).sp)
}

/** Says what the popover is for (`-mt-2 px-1 text-sm leading-relaxed opacity-70`). */
@Composable
fun LgPopoverDescription(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(horizontal = 4.dp).negativeTop(8.dp).alpha(0.7f), fontSize = 14.sp, lineHeight = 22.75.sp)
}

/** A button that closes the popover; [onClick] runs as it does. `quiet`: a soft button in the popover's own tone; `solid`: the main action. */
@Composable
fun LgPopoverClose(onClick: () -> Unit = {}, modifier: Modifier = Modifier, solid: Boolean = false, content: @Composable RowScope.() -> Unit) {
    val close = LocalLgPopupClose.current
    val light = LocalLgPopupLight.current
    val ink = LocalContentColor.current
    val bg: Color; val hover: Color; val fg: Color
    if (solid) {
        // bg-neutral-900 text-white hover:bg-neutral-800; on dark glass bg-white text-neutral-900 hover:bg-neutral-200
        if (light) { bg = LgInk; hover = Color(0xFF262626); fg = Color.White } else { bg = Color.White; hover = Color(0xFFE5E5E5); fg = LgInk }
    } else { bg = ink.copy(alpha = 0.10f); hover = ink.copy(alpha = 0.15f); fg = ink }
    LgPill(onClick = { onClick(); close() }, modifier = modifier.lgPopupPick(), height = 40.dp, padH = 20.dp, textSize = 14.sp, bg = bg, bgHover = hover, fg = fg, content = content)
}

/** A negative top margin (CSS `-mt-2`): the box moves up and the space it takes shrinks with it. */
internal fun Modifier.negativeTop(by: Dp): Modifier = this.layout { m, c ->
    val p = m.measure(c)
    val up = by.roundToPx()
    layout(p.width, max(0, p.height - up)) { p.place(0, -up) }
}

// ===================================================================================================== the soft pill

/**
 * The capsule of the popover's Close, the dialog's answers and the toast's action: a fill (and a hover fill), 150 ms colour,
 * and a press that sinks it to 97% (`active:scale-[0.97]`, off with reduced motion).
 */
@Composable
internal fun LgPill(
    onClick: () -> Unit, modifier: Modifier = Modifier, height: Dp, padH: Dp, textSize: TextUnit, bg: Color, bgHover: Color, fg: Color,
    enabled: Boolean = true, weight: FontWeight = FontWeight.SemiBold, content: @Composable RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, tween(150), label = "pill")
    Row(
        modifier
            .alpha(if (enabled) 1f else 0.4f)
            .height(height)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(percent = 50))
            .background(if (hovered) bgHover else bg)
            .hoverable(interaction)
            .clickable(interaction, null, enabled = enabled, role = Role.Button, onClick = onClick)
            .defaultMinSize(minHeight = height)
            .padding(horizontal = padH),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(LocalContentColor provides fg) {
            ProvideTextStyle(TextStyle(fontSize = textSize, fontWeight = weight)) { content() }
        }
    }
}
