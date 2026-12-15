package home.sai.ink.lg

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.offset
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Phase 2C: the parts of glass-layer.tsx that phase 1 left undone.
 *   - the gooey droplet (`droplet = apart | merged`) and the row of buds (BUD in engine.ts): LgDroplet + lgDropletSync,
 *     hooked into LgGlass.step / fillLens and the `droplet` parameter of Modifier.liquidGlass;
 *   - engine.ts `innermost`: a press belongs to the innermost glass under it: LgInnermost (used by LgGlass.pointerDown);
 *   - GlassReveal (an icon that opens into its word) and the Button Group item `reveal`;
 *   - `followGlass` needs no port: glass re-measures on every layout pass here (onGloballyPositioned).
 */

enum class LgDropletMode { None, Apart, Merged }

/** A droplet's place in a row (dp from the host's centre): its centre and radius. */
class LgBudSpot(val x: Float, val y: Float, val r: Float)

/**
 * glass-layer.tsx's droplet state: `drop` spring (0 = merged, 1 = apart), the row's bud springs, `closing`, the nod. Read by
 * LgGlass.fillLens (geometry) and stepped by LgGlass.step. For a row (more than one `data-glass-drop`) set [spots].
 */
class LgDroplet {
    @JvmField var mode = LgDropletMode.None
    @JvmField val drop = LgSpring()
    /** The row's droplets, nearest first, up to 4: where each rests (dp from the host's centre) and its radius. Empty = single droplet. */
    @JvmField var spots: List<LgBudSpot> = emptyList()
    @JvmField var budPull = 0f
    @JvmField var closing = 0f
    private val bud = Array(4) { LgSpring() }
    private var budClock = 0f
    private var nodDue = false
    /** What each droplet's element is told (`--glass-drop-x`, `--glass-drop-size`, `--glass-drop-out`): read them in the draw block of the droplet's content. */
    @JvmField val rideX = FloatArray(4)
    @JvmField val rideSize = FloatArray(4) { 1f }
    @JvmField val rideOut = FloatArray(4)

    val active get() = mode != LgDropletMode.None
    val row get() = spots.size > 1

    /** The body ends as far before the first droplet as the droplets are from each other. */
    fun measure(w: Float, h: Float) {
        budPull = if (row) max(0f, w / 2f - (spots[0].x - spots[0].r - max(0f, spots[1].x - spots[1].r - spots[0].x - spots[0].r))) else 0f
    }

    fun requestNod(g: LgGlass) {
        if (!g.swell || g.disabled) return
        if (active && mode == LgDropletMode.Merged && drop.x >= LgLayerConst.NOD_AT) nodDue = true else g.nod()
        g.wake?.invoke()
    }

    fun still(g: LgGlass) {
        val out = mode == LgDropletMode.Apart
        drop.x = if (out) 1f else 0f; drop.v = 0f
        for (b in bud) { b.x = drop.x; b.v = 0f }
        closing = if (drop.x != 0f) 0f else 1f
        nodDue = false
    }

    /** glass-layer.tsx view.step (the droplet part). Returns true while it moves. */
    fun step(g: LgGlass, dt: Float, pressed: Boolean): Boolean {
        if (!active) return false
        val apart = mode == LgDropletMode.Apart && g.ready && !pressed
        val rowNow = row
        var e = lgStepSpring(drop, if (apart) 1f else 0f, if (rowNow) (if (apart) LgSprings.budBody else LgSprings.budIn) else if (apart) LgSprings.dropletOut else LgSprings.dropletIn, dt)
        budClock = if (rowNow && apart) budClock + dt else 0f
        if (rowNow) for (i in 0 until min(4, spots.size)) {
            val out = apart && budClock >= LgBud.wait + (if (i > 0) LgBud.lead + (i - 1) * LgBud.stagger else 0f)
            if (lgStepSpring(bud[i], if (out) 1f else 0f, if (out) LgSprings.budOut else LgSprings.budIn, dt) || (apart && !out)) e = true
        }
        closing = lgClamp(closing + (if (apart) -1f else 1f) * dt * 12f)
        if (nodDue && (apart || drop.x < LgLayerConst.NOD_AT)) { nodDue = false; g.nod() }
        return e || nodDue
    }

    /** The droplet's part of the lens (glass-layer.tsx `lens()`: `droplet`, `droplets`). */
    fun fillLens(m: LgLens, g: LgGlass, t: Float, k: Float, grow: Float, hy: Float, dropX: Float, pull: Float, px: Float, py: Float, sh: Float) {
        val h = g.h
        if (!row) {
            if (t > 0.001f) {
                // The gooey bridge opens as the droplet leaves and closes once it has snapped.
                val bridge = h * 0.34f * py * lgSmooth(0f, 0.15f, t) * (1f - lgSmooth(0.8f, 1f, t))
                // On its way in, the droplet ends up inside the body's end, and a bridge that soft would swell that end past the body.
                val dip = hypot(hy * py, (pull * k * px) / 2f) - hy * py
                m.dropOn = true; m.dropX = dropX * px; m.dropR = hy * py
                m.dropK = lgLerp(bridge, min(bridge, 4f * dip), closing)
            }
            return
        }
        // A row: the first droplet swells where it belongs, as the body's end passes it; the others leave its far side, small,
        // and grow on the way to their own places.
        var n = 0
        for (i in 0 until min(4, spots.size)) {
            val b = spots[i]
            val d = min(bud[i].x, 1f + LgBud.overshoot)
            val size = lgLerp(LgBud.seed, 1f, lgSmooth(0f, min(1f, LgBud.grown + i * LgBud.grownStep), d))
            val x = lgLerp(lgLerp(spots[0].x, b.x, lgClamp(LgBud.from)), b.x, d)
            rideX[i] = x - b.x; rideSize[i] = size; rideOut[i] = lgClamp(d)
            if (d <= 0.001f) continue
            val soft = sh * LgBud.softness * lgSmooth(0f, 0.15f, d) * (1f - lgSmooth(0.8f, 1f, d))
            m.drops[n * 4] = x; m.drops[n * 4 + 1] = b.y; m.drops[n * 4 + 2] = b.r * size; m.drops[n * 4 + 3] = soft * (1f - 0.6f * closing)
            n++
        }
        m.dropCount = n
    }
}

/** Keeps `g.droplet` in step with the composable's `droplet` parameter, and plays the nod when it changes apart <-> merged. */
@Composable
internal fun lgDropletSync(g: LgGlass, mode: LgDropletMode) {
    var dr = g.droplet
    if (mode != LgDropletMode.None && dr == null) { dr = LgDroplet(); g.droplet = dr }
    dr?.mode = mode
    val prev = remember { arrayOf(mode) }
    LaunchedEffect(mode) {
        val from = prev[0]; prev[0] = mode
        if (from != mode && from != LgDropletMode.None && mode != LgDropletMode.None) g.droplet?.requestNod(g)
        g.wake?.invoke(); g.invalidate()
    }
}

/**
 * engine.ts `innermost`, as geometry: a press belongs to the innermost glass under it. Glass B lies inside glass A (a button on
 * a card) when B's box is inside A's and smaller; if the press is also inside B, A gets no light, flash or pull from it.
 * (The kit uses DOM containment; Compose offers no cheap equivalent, so the registered glasses of the root are compared by box.)
 */
object LgInnermost {
    fun under(root: LgRoot, g: LgGlass, x: Float, y: Float): Boolean {
        for (o in root.buttons) {
            if (o === g || o.disabled || o.w < 2f || o.h < 2f) continue
            val inside = o.w <= g.w + 0.5f && o.h <= g.h + 0.5f && o.w * o.h < g.w * g.h - 1f &&
                abs(o.screenX - g.screenX) <= (g.w - o.w) / 2f + 0.5f && abs(o.screenY - g.screenY) <= (g.h - o.h) / 2f + 0.5f
            if (inside && abs(x - o.screenX) <= o.w / 2f && abs(y - o.screenY) <= o.h / 2f) return true
        }
        return false
    }
}

// ============================================================================================ GlassReveal

/** glass-layer.tsx GLASS_REVEAL: 320 ms, cubic-bezier(0.4, 0, 0.6, 1): as gentle as it ends (an ease-out reads as a snap). */
val LgRevealEase = CubicBezierEasing(0.4f, 0f, 0.6f, 1f)
const val LG_REVEAL_MS = 320

/** The reveal's 0..1 openness for [shown], on the kit's 320 ms curve (and instant under reduced motion). */
@Composable
fun rememberLgReveal(shown: Boolean): () -> Float {
    val a = remember { Animatable(if (shown) 1f else 0f) }
    val root = LocalLgRoot.current
    val still = root?.still == true
    LaunchedEffect(shown) { if (still) a.snapTo(if (shown) 1f else 0f) else a.animateTo(if (shown) 1f else 0f, tween(LG_REVEAL_MS, easing = LgRevealEase)) }
    return { a.value }
}

/**
 * glass-layer.tsx `GlassReveal`: an icon that opens into its word, and back. The box grows or shrinks to what it shows (the
 * word is measured) and its far edge cuts the word; nothing slides.
 *  - [keep]: the icon stays where it is and the word comes in beside it, out of nothing ([gap] is the word's own leading space).
 *  - otherwise the word takes the icon's place: the two lie one over the other at the leading edge and fade through each other.
 * [open] is the 0..1 openness (see [rememberLgReveal]); the Button Group item shares it with its padding.
 */
@Composable
fun GlassReveal(open: () -> Float, modifier: Modifier = Modifier, keep: Boolean = false, gap: Dp = 6.dp, word: @Composable () -> Unit, icon: @Composable () -> Unit) {
    Layout(
        content = {
            Box(Modifier.layoutId("icon").graphicsLayer { if (!keep) alpha = 1f - open() }, contentAlignment = Alignment.CenterStart) { icon() }
            Box(Modifier.layoutId("word").padding(start = if (keep) gap else 0.dp).graphicsLayer { alpha = open() }, contentAlignment = Alignment.CenterStart) { word() }
        },
        modifier = modifier.clipToBounds(),
    ) { measurables, constraints ->
        val loose = Constraints(0, Constraints.Infinity, 0, constraints.maxHeight)
        val ip = measurables.first { it.layoutId == "icon" }.measure(loose)
        val wp = measurables.first { it.layoutId == "word" }.measure(loose)
        val o = lgClamp(open())
        val wide = if (keep) ip.width + (wp.width * o).roundToInt() else lgLerp(ip.width.toFloat(), wp.width.toFloat(), o).roundToInt()
        val tall = max(ip.height, wp.height)
        layout(constraints.constrainWidth(wide), constraints.constrainHeight(tall)) {
            ip.placeRelative(0, (tall - ip.height) / 2)
            wp.placeRelative(if (keep) ip.width else 0, (tall - wp.height) / 2)
        }
    }
}

/** [GlassReveal] driven by [shown] (its own 320 ms animation). */
@Composable
fun GlassReveal(shown: Boolean, modifier: Modifier = Modifier, keep: Boolean = false, gap: Dp = 6.dp, word: @Composable () -> Unit, icon: @Composable () -> Unit) {
    val open = rememberLgReveal(shown)
    GlassReveal(open, modifier, keep, gap, word, icon)
}

/** How long a word a finger brought stays after the finger has lifted (button-group TOUCH_HOLD, ms). */
const val LG_TOUCH_HOLD = 1200L

/**
 * glass-button-group.tsx `GlassButtonGroupItem reveal="Back"`: an icon item that shows its word under the pointer (mouse or
 * stylus hover) or after a touch (the word stays 1.2 s once the finger has lifted). Square at rest, its padding once open
 * (the group's `pads`: 12 / 14 / 18 dp); the group body grows with it and the bodies beside it are pushed along.
 */
@Composable
fun GlassButtonGroupRevealItem(reveal: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, icon: @Composable () -> Unit) {
    val grp = LocalGroup.current
    var shown by remember { mutableStateOf(false) }
    val open = rememberLgReveal(shown)
    val scope = rememberCoroutineScope()
    val closing = remember { arrayOfNulls<Job>(1) }
    val interaction = remember { MutableInteractionSource() }
    val pad = grp.size.itemPadH
    Row(
        modifier
            .alpha(if (enabled) 1f else 0.4f)
            .height(grp.size.item)
            .defaultMinSize(minWidth = grp.size.item)
            .semantics { contentDescription = reveal }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent(PointerEventPass.Initial)
                        val c = e.changes.firstOrNull() ?: continue
                        val touch = c.type == PointerType.Touch
                        when (e.type) {
                            PointerEventType.Enter, PointerEventType.Press -> { closing[0]?.cancel(); shown = true }
                            PointerEventType.Exit -> { closing[0]?.cancel(); if (touch) closing[0] = scope.launch { delay(LG_TOUCH_HOLD); shown = false } else shown = false }
                            PointerEventType.Release -> if (touch) { closing[0]?.cancel(); closing[0] = scope.launch { delay(LG_TOUCH_HOLD); shown = false } }
                        }
                    }
                }
            }
            .clickable(interaction, null, enabled = enabled, role = Role.Button, onClick = onClick)
            .layoutPadding(open) { pad },
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassReveal(open, keep = true, gap = grp.size.gap, word = { androidx.compose.material3.Text(reveal, fontSize = grp.size.text, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, maxLines = 1) }, icon = icon)
    }
}

/** `paddingInline: pad * open` (padding that follows an animated value without recomposing). */
private fun Modifier.layoutPadding(open: () -> Float, pad: () -> Dp): Modifier = this.then(
    Modifier.layout { measurable, constraints ->
        val p = (pad().roundToPx() * lgClamp(open())).roundToInt()
        val inner = measurable.measure(constraints.offset(horizontal = -2 * p))
        layout(inner.width + 2 * p, inner.height) { inner.placeRelative(p, 0) }
    },
)
