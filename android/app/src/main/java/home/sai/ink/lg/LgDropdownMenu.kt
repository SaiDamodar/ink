package home.sai.ink.lg

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * glass-dropdown-menu.tsx: a menu of actions that is one body of liquid glass with the control that opens it: the list swells
 * out of the control, holds on by a neck that thins and snaps, and closes by the same motion played backwards (GlassPopup,
 * `opening: 'stretch'`). With [over] the control itself unfolds into the menu (the popover's morph). Its items are LgMenuItem /
 * LgMenuSeparator: each takes the next place in the queue, so they arrive one after another (with `over`, together).
 */

private val DropdownSpec = LgPopupSpec(
    triggerHeight = 40.dp, triggerPadStart = 20.dp, triggerPadEnd = 20.dp, triggerGap = 8.dp, triggerTextSize = 14.sp, triggerWeight = FontWeight.SemiBold,
    surfaceRadius = 24.dp, surfacePadding = 6.dp, surfaceMinWidth = 176.dp, surfaceTextSize = 15.sp,
)

/**
 * The control and its list. [over]: the control itself unfolds into the menu (`Center`: around it; `Edge`: from its own edge,
 * growing away from it), thrown [from] the top (default) or the bottom. Left out, the list swells out of the control on a neck.
 */
@Composable
fun LgDropdownMenu(
    label: @Composable RowScope.() -> Unit,
    modifier: Modifier = Modifier,
    open: Boolean? = null,
    onOpenChange: ((Boolean) -> Unit)? = null,
    over: LgOver? = null,
    from: LgPopupFrom = LgPopupFrom.Top,
    tempo: LgTempo? = null,
    side: LgSide = LgSide.Bottom,
    align: LgAlign = LgAlign.Center,
    sideOffset: Dp? = null,
    spec: LgPopupSpec = DropdownSpec,
    enabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    var inner by remember { mutableStateOf(false) }
    val isOpen = open ?: inner
    LgPopup(
        open = isOpen, onOpenChange = { inner = it; onOpenChange?.invoke(it) }, label = label, modifier = modifier,
        opening = if (over != null) LgPopupOpening.Morph else LgPopupOpening.Stretch, from = from, tempo = tempo, spec = spec,
        side = if (over == LgOver.Center) LgSide.Bottom else side, align = align,
        sideOffset = sideOffset ?: (if (over != null) 0.dp else 12.dp), over = if (sideOffset == null) over else null, enabled = enabled,
    ) {
        // Each child's place in the queue (`--glass-i`), in the order they are composed.
        val seq = remember { LgItemSeq() }
        CompositionLocalProvider(LocalLgItemSeq provides seq) { Column { content() } }
    }
}

/** An action. Pressing it runs [onSelect] and closes the menu. [destructive] paints it red. */
@Composable
fun LgDropdownMenuItem(onSelect: () -> Unit, modifier: Modifier = Modifier, destructive: Boolean = false, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    LgMenuItem(onSelect, modifier, destructive, enabled, true, content)

/** A hairline between items. */
@Composable
fun LgDropdownMenuSeparator(modifier: Modifier = Modifier) = LgMenuSeparator(modifier)
