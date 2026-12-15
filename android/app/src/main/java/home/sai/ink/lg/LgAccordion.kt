package home.sai.ink.lg

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * glass-accordion.tsx: a list of glass pills that each open into a card (`Pills`), or a block of glass tiles that part to let
 * one open (`Tiles`).
 *
 *   Pills: press a pill and it grows, width and height together, into a card that holds its content (450 ms on
 *          cubic-bezier(0.645, 0.045, 0.355, 1); quick: 300 open / 250 close), while the other pills make room. Its label
 *          leaves at once (150 ms, a tenth smaller) and comes back 200 ms into the shrink over 300 ms; the content leaves in
 *          150 ms and arrives over 400 ms, rising 16 dp, 150 ms in. Turned back half way, the way back is as much shorter as
 *          the way it came (a reversed CSS transition). Previous / Next step from card to card without closing; Close or
 *          Escape hands the card back.
 *   Tiles: the panel height, the 10 dp space around the open tile and the 18 dp corners run on one spring (k 300, c 20,
 *          mass 1: 11% past at ~240 ms, settled by 650; flat: c 35; quick: k 545, c 35 / 47), integrated in 0.25 ms slices.
 *          Closed neighbours overlap by 1 dp; a closing panel that sinks under nothing pulls its tile's end up instead.
 *
 * Both wear Dialog's pane glass: tint 0.6, blur 10.25, radial bend 0.7 / 12, frost 0.89 / 1.15, saturation 1.5, 0.3 dp line
 * (black 8% light, white 79% dark), no light of its own; an opening item is lit softly once (`lightGlass` = [LgGlass.light]).
 * As in the kit, the motion runs on the frame before the glass is drawn (Compose frame clock -> layout -> the glass's draw),
 * so the glass always has the host's size of that frame.
 */

// ===================================================================================================== constants (the kit's)

private val MORPH_EASE = CubicBezierEasing(0.645f, 0.045f, 0.355f, 1f)
private class MorphTime(val open: Float, val close: Float)
private val MORPH = MorphTime(0.45f, 0.45f)
private val MORPH_QUICK = MorphTime(0.3f, 0.25f)

private const val STIFFNESS = 300f
private const val DAMP_BOUNCE = 20f
private const val DAMP_FLAT = 35f
private const val Q_STIFFNESS = 545f
private const val Q_BOUNCE = 35f
private const val Q_FLAT = 47f
private const val GAP = 10f
private const val CORNER = 18f

private const val TINT = 0.6f
private const val BLUR = 10.25f

private val EASE_OUT: Easing = CubicBezierEasing(0f, 0f, 0.58f, 1f)
private val EASE_QUICK: Easing = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
private val EASE_ANSWER: Easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

/** The accordion's own glass (Dialog's pane): OPTICS + DARK of glass-accordion.tsx; yours merged over it. */
private fun accordionOptics(tint: Float, extra: LgOptics?): LgOptics {
    val e = extra
    return LgOptics(
        tintColor = e?.tintColor,
        bendMode = e?.bendMode ?: LgBendMode.Radial,
        borderColor = e?.borderColor ?: Color.Black, borderAlpha = e?.borderAlpha ?: 0.08f, borderWidth = e?.borderWidth ?: 0.3f,
        frostMix = e?.frostMix ?: 0.89f, frostEdge = e?.frostEdge ?: 1.15f, saturation = e?.saturation ?: 1.5f,
        refraction = e?.refraction ?: 1f, bendDepth = e?.bendDepth ?: 0.7f, bendCurve = e?.bendCurve ?: 12f,
        dispersion = e?.dispersion ?: 0f, magnify = e?.magnify ?: 0f, light = e?.light ?: 0f, cursorLight = e?.cursorLight ?: false,
        shadow = e?.shadow ?: 0f,
        // A line colour or opacity of yours applies to dark glass too.
        dark = LgDark(
            tintColor = e?.dark?.tintColor ?: Color.Black, tint = e?.dark?.tint ?: tint,
            borderColor = e?.dark?.borderColor ?: e?.borderColor ?: Color.White, borderAlpha = e?.dark?.borderAlpha ?: e?.borderAlpha ?: 0.79f,
        ),
    )
}

/** FALLBACK / FROST: bg-white/tint ring-black/8 (dark: bg-black/tint ring-white/8). */
private fun accordionFallback(tint: Float, dark: Boolean) =
    if (dark) LgFallback(Color.Black.copy(alpha = lgClamp(tint)), Color.White.copy(alpha = 0.08f))
    else LgFallback(Color.White.copy(alpha = lgClamp(tint)), Color.Black.copy(alpha = 0.08f))

// ===================================================================================================== state

enum class LgAccordionVariant { Pills, Tiles }

/** One item: its [value], the trigger's [label] and the [content] it opens. */
class LgAccordionItem(val value: String, val label: String, val disabled: Boolean = false, val content: @Composable () -> Unit)

/**
 * Which items are open (UI SDK's accordion controller). One at a time unless [multiple]; [collapsible] = false keeps one open.
 * Read [value] to show something beside the list that goes with the open card.
 */
@Stable
class LgAccordionState(initial: List<String>, val multiple: Boolean, val collapsible: Boolean) {
    var value by mutableStateOf(initial)
        private set
    var onValueChange: ((List<String>) -> Unit)? = null
    internal var entries: List<LgAccordionItem> = emptyList()
    val open: Boolean get() = value.isNotEmpty()

    fun select(v: List<String>) { if (v != value) { value = v; onValueChange?.invoke(v) } }
    fun toggle(v: String) {
        if (v in value) { if (!collapsible && value.size == 1) return; select(value - v) }
        else select(if (multiple) value + v else listOf(v))
    }
    fun closeAll(): Boolean { if (value.isEmpty() || !collapsible) return false; select(emptyList()); return true }
    /** The item [offset] away from the open one that can open, if there is one. */
    fun next(offset: Int): LgAccordionItem? {
        var i = entries.indexOfFirst { it.value in value }
        if (i == -1) return null
        do { i += offset } while (i in entries.indices && entries[i].disabled)
        return entries.getOrNull(i)
    }
    fun step(offset: Int) { next(offset)?.let { select(listOf(it.value)) } }
}

@Composable
fun rememberLgAccordionState(initial: List<String> = emptyList(), multiple: Boolean = false, collapsible: Boolean = true) =
    remember { LgAccordionState(initial, multiple, collapsible) }

// ===================================================================================================== the accordion

/**
 * glass-accordion.tsx `GlassAccordion`. [Pills] (default): pills that each open into a card; place [GlassAccordionPrevious],
 * [GlassAccordionNext] and [GlassAccordionClose] wherever you like (they show only while a card is open). [Tiles]: a block of
 * tiles that part to let one open; pressing an open tile closes it. [bounce] (tiles): overshoot before settling. [tempo]:
 * `Quick` = the 300/250 ms morph and the stiffer tile spring. Put it over something: it frosts and bends the page.
 */
@Composable
fun GlassAccordion(
    items: List<LgAccordionItem>,
    modifier: Modifier = Modifier,
    state: LgAccordionState = rememberLgAccordionState(),
    variant: LgAccordionVariant = LgAccordionVariant.Pills,
    bounce: Boolean = true,
    tempo: LgTempo = LgTempo.Default,
    tint: Float = TINT,
    blur: Dp = BLUR.dp,
    optics: LgOptics? = null,
) {
    state.entries = items
    val glassOptics = remember(tint, optics) { accordionOptics(tint, optics) }
    val root = LocalLgRoot.current
    val dark = (root?.surface ?: Color.Black).let { 0.2126f * it.red + 0.7152f * it.green + 0.0722f * it.blue <= 0.5f }
    val keys = Modifier.onPreviewKeyEvent { e ->
        // Escape hands the open card back to its pill.
        if (variant == LgAccordionVariant.Pills && e.key == Key.Escape && e.type == KeyEventType.KeyDown && state.open) state.closeAll() else false
    }
    if (variant == LgAccordionVariant.Tiles) Tiles(items, modifier.then(keys), state, bounce, tempo == LgTempo.Quick, tint, blur, glassOptics, dark)
    else Pills(items, modifier.then(keys), state, tempo == LgTempo.Quick, tint, blur, glassOptics, dark)
}

// ===================================================================================================== the pills

/** One side of a pill on its way: where it is ([x]), [t] s into [d]; [k]: how much shorter than MORPH this way is. */
private class Tween { var from = 0f; var to = 0f; var x = 0f; var t = 0f; var d = 0f; var k = 1f }

/** Heads a side for a new size, from where it is; turned back before it arrived, the way back is as much shorter. */
private fun head(s: Tween, from: Float, to: Float, time: MorphTime) {
    val back = s.t < s.d && abs(to - s.from) < 0.5f
    val come = if (s.d > 0f) MORPH_EASE.transform(min(1f, s.t / s.d)) else 1f
    s.k = if (back) lgClamp(come * s.k + (1f - s.k)) else 1f
    s.from = from; s.x = from; s.to = to; s.t = 0f
    s.d = (if (to >= from) time.open else time.close) * s.k
}

private fun walk(s: Tween, dt: Float): Boolean {
    s.t += dt
    if (s.t >= s.d) { s.x = s.to; return false }
    s.x = s.from + (s.to - s.from) * MORPH_EASE.transform(s.t / s.d)
    return true
}

private class PillMotion(var open: Boolean) {
    val width = Tween(); val height = Tween()
    var moving = false
    var labelW = 0; var labelH = 0; var cardW = 0; var cardH = 0
    var shownW = 0; var shownH = 0
}

@Composable
private fun Pills(items: List<LgAccordionItem>, modifier: Modifier, state: LgAccordionState, quick: Boolean, tint: Float, blur: Dp, optics: LgOptics, dark: Boolean) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.Start) {
        for (item in items) androidx.compose.runtime.key(item.value) { Pill(item, state, quick, tint, blur, optics, dark) }
    }
}

@Composable
private fun Pill(item: LgAccordionItem, state: LgAccordionState, quick: Boolean, tint: Float, blur: Dp, optics: LgOptics, dark: Boolean) {
    val open = item.value in state.value
    val root = LocalLgRoot.current
    val density = LocalDensity.current
    val m = remember { PillMotion(open) }
    val tick = remember { mutableIntStateOf(0) }
    val g = remember { LgGlass() }
    val still = root?.still == true
    val time = if (quick) MORPH_QUICK else MORPH
    // The card stays to be seen until it has shrunk back (CARD: transition-[visibility] 450 ms, 250 quick).
    var keepCard by remember { mutableStateOf(open) }
    LaunchedEffect(open) {
        if (open) keepCard = true
        else { delay((time.close * 1000).toLong()); keepCard = false }
    }
    // The frames: walk both sides until the pill is where it is going (the kit's engine.drive).
    val lit = remember { booleanArrayOf(false) }
    LaunchedEffect(open) {
        // A pill that opens is lit softly as it grows (not on the first composition).
        if (open && lit[0] && !still) g.light()
        lit[0] = true
        var last = -1L
        while (true) {
            val go = withFrameNanos { now ->
                val dt = if (last < 0) 0f else min(0.064f, (now - last) / 1e9f)
                last = now
                if (m.moving) {
                    // (Both sides are stepped: `||` alone would leave the height where it is.)
                    val wide = walk(m.width, dt); val tall = walk(m.height, dt)
                    m.moving = wide || tall
                    tick.intValue++
                    true
                } else m.open != open
            }
            if (!go) break
        }
    }
    val labelFade = remember { Animatable(if (open) 0f else 1f) }
    val content = remember { Animatable(if (open) 1f else 0f) }
    val first = remember { booleanArrayOf(true) }
    LaunchedEffect(open, quick) {
        if (first[0]) { first[0] = false; return@LaunchedEffect }
        if (still) { labelFade.snapTo(if (open) 0f else 1f); content.snapTo(if (open) 1f else 0f); return@LaunchedEffect }
        kotlinx.coroutines.coroutineScope {
            launch {
                // LABEL: gone in 150 ms at once; back over 300 ms, 200 ms into the shrink (quick: 150 / 150).
                if (open) labelFade.animateTo(0f, tween(150, easing = if (quick) EASE_QUICK else EASE_OUT))
                else labelFade.animateTo(1f, if (quick) tween(150, 150, EASE_QUICK) else tween(300, 200, EASE_OUT))
            }
            launch {
                // CONTENT: arrives over 400 ms, 150 ms in, rising 16 dp; leaves in 150 (quick: 200 / 100 in / leaves in 120).
                if (open) content.animateTo(1f, if (quick) tween(200, 100, EASE_QUICK) else tween(400, 150, EASE_OUT))
                else content.animateTo(0f, if (quick) tween(120, easing = EASE_QUICK) else tween(150, easing = EASE_OUT))
            }
        }
    }
    val shape = RoundedCornerShape(28.dp)
    val tone = if (root != null) g.toneColor() else if (dark) Color.White else LgNeutral900
    val interaction = remember { MutableInteractionSource() }
    CompositionLocalProvider(LocalContentColor provides tone, LocalLgGlass provides g) {
        Layout(
            content = {
                // The label: a plus and the text, 56 dp tall.
                Row(
                    Modifier
                        .graphicsLayer {
                            val f = labelFade.value
                            alpha = f * (if (item.disabled) 0.4f else 1f)
                            val s = 0.9f + 0.1f * f
                            scaleX = s; scaleY = s
                            transformOrigin = TransformOrigin(0f, 0.5f)
                        }
                        .semantics { heading(); stateDescription = if (open) "expanded" else "collapsed" }
                        .clickable(interaction, null, enabled = !open && !item.disabled, role = Role.Button) { state.toggle(item.value) }
                        .padding(start = 14.dp, end = 32.dp)
                        .size(width = Dp.Unspecified, height = 56.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LgAccIcon(LgAccIcons.PLUS, tone, 28.dp, 1.5f)
                    Text(item.label, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
                }
                if (open || keepCard) {
                    // The card: sized by its own text, up to min(400 dp, the accordion less 80 dp).
                    Column(
                        Modifier.padding(28.dp).graphicsLayer {
                            val p = content.value
                            alpha = p
                            translationY = 16f * (1f - p) * density.density
                        },
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) { ProvideTextStyle(TextStyle(fontSize = 16.sp, color = tone)) { item.content() } }
                }
            },
            modifier = Modifier
                .lgHairShadow(shape)
                .liquidGlass(
                    shape = shape, material = LgMaterial.Clear, tint = tint, blur = blur, optics = optics,
                    swell = false, pull = false, fallback = accordionFallback(tint, dark), state = g,
                )
                // What the pill shows is cut to its shape while it grows.
                .clip(shape),
        ) { measurables, cs ->
            tick.intValue // a frame of the morph re-measures
            val label = measurables[0].measure(Constraints(maxHeight = cs.maxHeight))
            m.labelW = label.width; m.labelH = label.height
            val card = measurables.getOrNull(1)?.let {
                val cap = min((400.dp).roundToPx(), max(0, cs.maxWidth - (80.dp).roundToPx()))
                it.measure(Constraints(maxWidth = if (cs.hasBoundedWidth) cap else (400.dp).roundToPx()))
            }
            if (card != null) { m.cardW = card.width; m.cardH = card.height }
            if (open != m.open) {
                // From what it showed to what it shows now: its label, or its content. A pill caught half way turns where it is.
                m.open = open
                val toW = if (open) m.cardW else m.labelW
                val toH = if (open) m.cardH else m.labelH
                val fromW = if (m.moving) m.width.x else m.shownW.toFloat()
                val fromH = if (m.moving) m.height.x else m.shownH.toFloat()
                if (!still && (card != null || !open)) {
                    head(m.width, fromW, toW.toFloat(), time); head(m.height, fromH, toH.toFloat(), time)
                    m.moving = true
                } else m.moving = false
            }
            val w = if (m.moving) ceil(m.width.x).toInt() else if (open && card != null) card.width else label.width
            val h = if (m.moving) ceil(m.height.x).toInt() else if (open && card != null) card.height else label.height
            m.shownW = w; m.shownH = h
            layout(w, h) {
                label.place(0, 0)
                card?.place(0, 0)
            }
        }
    }
}

// ===================================================================================================== the tiles

private class Spr(var x: Float) { var v = 0f; var to = x }

/** One step of a spring on a mass of 1, in slices of a quarter of a millisecond at most. Returns whether it still moves. */
private fun stepSpr(s: Spr, k: Float, c: Float, dt: Float): Boolean {
    if (s.x == s.to && s.v == 0f) return false
    val slices = max(1, ceil(dt / 0.00025f).toInt())
    val h = dt / slices
    for (i in 0 until slices) { s.v += (-k * (s.x - s.to) - c * s.v) * h; s.x += s.v * h }
    if (abs(s.x - s.to) < 0.05f && abs(s.v) < 0.5f) { s.x = s.to; s.v = 0f; return false }
    return true
}

private class TileMotion(open: Boolean, rest: FloatArray) {
    /** The panel's height (dp): under 0 it is the space the tile gives up below. */
    val height = Spr(0f)
    /** Open and settled: the height is the content's own. */
    var settled = open
    var open = open
    val marginTop = Spr(rest[0]); val marginBottom = Spr(rest[1]); val top = Spr(rest[2]); val bottom = Spr(rest[3])
    var contentH = 0f
    val g = LgGlass()
    val springs get() = arrayOf(height, marginTop, marginBottom, top, bottom)
}

/** A tile's corners as its springs have them (never under 0). */
private class TileShape(val t: TileMotion) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val tp = max(0f, t.top.x) * density.density
        val bt = max(0f, t.bottom.x) * density.density
        return Outline.Rounded(RoundRect(0f, 0f, size.width, size.height, CornerRadius(tp), CornerRadius(tp), CornerRadius(bt), CornerRadius(bt)))
    }
}

private fun tileRest(open: List<Boolean>, i: Int): FloatArray {
    val above = i > 0 && open[i - 1]
    val below = i < open.size - 1 && open[i + 1]
    return floatArrayOf(
        if (open[i]) GAP else if (i == 0 || above) 0f else -1f,
        if (open[i]) GAP else 0f,
        if (open[i] || i == 0 || above) CORNER else 0f,
        if (open[i] || i == open.size - 1 || below) CORNER else 0f,
    )
}

@Composable
private fun Tiles(items: List<LgAccordionItem>, modifier: Modifier, state: LgAccordionState, bounce: Boolean, quick: Boolean, tint: Float, blur: Dp, optics: LgOptics, dark: Boolean) {
    val root = LocalLgRoot.current
    val density = LocalDensity.current
    val tiles = remember { HashMap<String, TileMotion>() }
    val tick = remember { mutableIntStateOf(0) }
    val wake = remember { mutableIntStateOf(0) }
    val still = root?.still == true
    val openList = items.map { it.value in state.value }
    // Tiles met for the first time are where they rest: nothing plays as the page loads.
    items.forEachIndexed { i, it -> if (it.value !in tiles) tiles[it.value] = TileMotion(openList[i], tileRest(openList, i)) }
    // (Read on every frame: a change of tempo or bounce takes effect at once.)
    val feel = remember { floatArrayOf(STIFFNESS, DAMP_BOUNCE) }
    feel[0] = if (quick) Q_STIFFNESS else STIFFNESS
    feel[1] = if (quick) (if (bounce) Q_BOUNCE else Q_FLAT) else (if (bounce) DAMP_BOUNCE else DAMP_FLAT)

    fun refreshOutline(t: TileMotion) {
        val d = density.density
        if (t.g.w <= 0f) return
        val o = TileShape(t).createOutline(Size(t.g.w * d, t.g.h * d), LayoutDirection.Ltr, density)
        t.g.outline = o; resolveCorners(t.g, o, d); t.g.invalidate()
    }

    // Aims every tile at its rest for what is open now.
    LaunchedEffect(state.value) {
        var moving = false
        items.forEachIndexed { i, item ->
            val t = tiles[item.value] ?: return@forEachIndexed
            val rest = tileRest(openList, i)
            // A tile that opens is lit softly as it parts from the others.
            if (openList[i] && !t.open && !still) t.g.light()
            t.open = openList[i]
            t.marginTop.to = rest[0]; t.marginBottom.to = rest[1]; t.top.to = rest[2]; t.bottom.to = rest[3]
            if (t.open) { if (!t.settled) t.height.to = t.contentH }
            else {
                // A tile at rest comes down from the height it has; one caught half way turns where it is.
                if (t.settled) { t.height.x = t.contentH; t.height.v = 0f; t.settled = false }
                t.height.to = 0f
            }
            if (still) { for (s in t.springs) { s.x = s.to; s.v = 0f }; if (t.open) t.settled = true }
            if (t.springs.any { it.x != it.to || it.v != 0f }) moving = true
            refreshOutline(t)
        }
        tick.intValue++
        if (moving) wake.intValue++
    }
    // One frame of the springs: every tile is stepped, written and its glass told, until all rest.
    LaunchedEffect(wake.intValue) {
        if (wake.intValue == 0) return@LaunchedEffect
        var last = -1L
        while (true) {
            val go = withFrameNanos { now ->
                val dt = if (last < 0) 0.016f else min(0.064f, max(0f, (now - last) / 1e9f))
                last = now
                var moving = false
                for (item in items) {
                    val t = tiles[item.value] ?: continue
                    if (t.open && !t.settled) t.height.to = t.contentH
                    val h = stepSpr(t.height, feel[0], feel[1], dt)
                    var edges = false
                    for (s in arrayOf(t.marginTop, t.marginBottom, t.top, t.bottom)) if (stepSpr(s, feel[0], feel[1], dt)) edges = true
                    // Open and at rest: the content keeps its own height from here (it may wrap, or grow).
                    if (!h && t.height.to > 0f && !t.settled && t.open) t.settled = true
                    if (edges) refreshOutline(t)
                    if (h || edges) moving = true
                }
                tick.intValue++
                moving
            }
            if (!go) break
        }
    }

    Layout(
        content = {
            items.forEachIndexed { i, item ->
                androidx.compose.runtime.key(item.value) { Tile(item, tiles[item.value]!!, openList[i], state, quick, tint, blur, optics, dark, tick) }
            }
        },
        modifier = modifier,
    ) { measurables, cs ->
        tick.intValue
        val d = density.density
        val placeables = measurables.map { it.measure(cs.copy(minHeight = 0, maxHeight = Constraints.Infinity)) }
        var y = 0f
        val ys = FloatArray(placeables.size)
        items.forEachIndexed { i, item ->
            val t = tiles[item.value]!!
            y += t.marginTop.x * d; ys[i] = y; y += placeables[i].height + t.marginBottom.x * d
        }
        val w = placeables.maxOfOrNull { it.width } ?: 0
        layout(w, max(0, y.roundToInt())) { placeables.forEachIndexed { i, p -> p.place(0, ys[i].roundToInt()) } }
    }
}

@Composable
private fun Tile(item: LgAccordionItem, t: TileMotion, open: Boolean, state: LgAccordionState, quick: Boolean, tint: Float, blur: Dp, optics: LgOptics, dark: Boolean, tick: androidx.compose.runtime.MutableIntState) {
    val root = LocalLgRoot.current
    val density = LocalDensity.current
    val shape = remember(t) { TileShape(t) }
    val tone = if (root != null) t.g.toneColor() else if (dark) Color.White else LgNeutral900
    // The panel stays to be seen until the spring has closed it: 0.7 s covers the bounce, 0.4 s when quick.
    var keep by remember { mutableStateOf(open) }
    LaunchedEffect(open) { if (open) keep = true else { delay(if (quick) 400 else 700); keep = false } }
    // ANSWER: the answer clears as it comes (0.3 s, from a 2 dp blur and nothing), and back as it goes.
    val answer = remember { Animatable(if (open) 1f else 0f) }
    LaunchedEffect(open) { if (root?.still == true) answer.snapTo(if (open) 1f else 0f) else answer.animateTo(if (open) 1f else 0f, tween(300, easing = EASE_ANSWER)) }
    val turn = remember { Animatable(if (open) 1f else 0f) }
    LaunchedEffect(open) { turn.animateTo(if (open) 1f else 0f, tween(200)) }
    val interaction = remember { MutableInteractionSource() }
    CompositionLocalProvider(LocalContentColor provides tone, LocalLgGlass provides t.g) {
        Layout(
            content = {
                Row(
                    Modifier
                        .semantics { heading(); stateDescription = if (open) "expanded" else "collapsed" }
                        .clickable(interaction, null, enabled = !item.disabled, role = Role.Button) { state.toggle(item.value) }
                        .graphicsLayer { alpha = if (item.disabled) 0.4f else 1f }
                        .padding(horizontal = 24.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(item.label, Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = tone)
                    Canvas(Modifier.padding(top = 4.dp).size(16.dp).graphicsLayer { alpha = 0.6f }) {
                        rotate(180f * turn.value) { drawAccIcon(LgAccIcons.CHEVRON_DOWN, tone, 2f) }
                    }
                }
                if (open || keep) {
                    Box(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 10.dp).graphicsLayer {
                        val p = answer.value
                        alpha = p
                        val b = 2f * (1f - p) * density.density
                        renderEffect = if (b > 0.3f) BlurEffect(b, b, TileMode.Decal) else null
                    }) { ProvideTextStyle(TextStyle(fontSize = 16.sp, lineHeight = 26.sp, color = tone.copy(alpha = 0.7f))) { item.content() } }
                }
            },
            modifier = Modifier
                .lgHairShadow(shape)
                .liquidGlass(
                    shape = shape, material = LgMaterial.Clear, tint = tint, blur = blur, optics = optics,
                    swell = false, pull = false, fallback = accordionFallback(tint, dark), state = t.g,
                )
                .clipToBounds(),
        ) { measurables, cs ->
            tick.intValue
            val d = density.density
            val trig = measurables[0].measure(cs.copy(minHeight = 0, maxHeight = Constraints.Infinity))
            val panel = measurables.getOrNull(1)?.measure(cs.copy(minHeight = 0, maxHeight = Constraints.Infinity))
            if (panel != null) t.contentH = panel.height / d
            // A height cannot go under nothing: what is left over pulls the tile's own end up instead.
            val panelH = if (t.settled && open) (panel?.height ?: 0) else (max(0f, t.height.x) * d).roundToInt()
            val under = if (t.settled && open) 0 else (min(0f, t.height.x) * d).roundToInt()
            val h = max(0, trig.height + panelH + under)
            layout(cs.maxWidth.takeIf { cs.hasBoundedWidth } ?: trig.width, h) {
                trig.place(0, 0)
                // The panel is cut to its own height (overflow-hidden).
                panel?.placeWithLayer(0, trig.height) { clip = true; this.shape = PanelClip(panelH.toFloat()) }
            }
        }
    }
}

/** The panel's overflow-hidden: a rectangle as tall as the spring has the panel. */
private class PanelClip(val h: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) = Outline.Rectangle(androidx.compose.ui.geometry.Rect(0f, 0f, size.width, min(size.height, h)))
}

// ===================================================================================================== the buttons

/** The span around an up, down or close button: shown only while a card is open (scale .9 -> 1, 250/150 ms in, 150 out). */
@Composable
private fun AccControl(shown: Boolean, enabled: Boolean, label: String, icon: (@Composable (Color) -> Unit)?, path: FloatArray, modifier: Modifier, onClick: () -> Unit) {
    val g = remember { LgGlass() }
    val root = LocalLgRoot.current
    val a = remember { Animatable(if (shown) 1f else 0f) }
    val s = remember { Animatable(if (shown) 1f else 0f) }
    LaunchedEffect(shown) {
        kotlinx.coroutines.coroutineScope {
            launch { a.animateTo(if (shown) 1f else 0f, tween(if (shown) 250 else 150, easing = EASE_OUT)) }
            launch { s.animateTo(if (shown) 1f else 0f, tween(150, easing = EASE_OUT)) }
        }
    }
    val tone = if (root != null) g.toneColor() else Color.White
    val dark = (root?.surface ?: Color.Black).let { 0.2126f * it.red + 0.7152f * it.green + 0.0722f * it.blue <= 0.5f }
    val live = shown && enabled
    Box(
        modifier
            .graphicsLayer { alpha = a.value * (if (enabled) 1f else 0.4f); val k = 0.9f + 0.1f * s.value; scaleX = k; scaleY = k }
            .size(36.dp)
            .liquidGlass(shape = CircleShape, material = LgMaterial.Clear, pull = false, enabled = live, fallback = LgFallback.clearButton(dark), state = g)
            .semantics { contentDescription = label }
            .clickable(remember { MutableInteractionSource() }, null, enabled = live, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) icon(tone) else LgAccIcon(path, tone, 20.dp, 2.5f)
    }
}

/** Opens the item above the open one, without closing the card. Dimmed when there is none. */
@Composable
fun GlassAccordionPrevious(state: LgAccordionState, modifier: Modifier = Modifier, icon: (@Composable (Color) -> Unit)? = null) =
    AccControl(state.open, state.next(-1) != null, "Previous", icon, LgAccIcons.CHEVRON_UP, modifier) { state.step(-1) }

/** Opens the item below the open one, without closing the card. Dimmed when there is none. */
@Composable
fun GlassAccordionNext(state: LgAccordionState, modifier: Modifier = Modifier, icon: (@Composable (Color) -> Unit)? = null) =
    AccControl(state.open, state.next(1) != null, "Next", icon, LgAccIcons.CHEVRON_DOWN, modifier) { state.step(1) }

/** Closes the open card. */
@Composable
fun GlassAccordionClose(state: LgAccordionState, modifier: Modifier = Modifier, icon: (@Composable (Color) -> Unit)? = null) =
    AccControl(state.open, true, "Close", icon, LgAccIcons.CLOSE, modifier) { state.closeAll() }

// ===================================================================================================== icons and the shadow

/** The kit's SVG icons on a 24 box: polylines (x,y pairs; NaN starts a new line), and a circle for the plus. */
private object LgAccIcons {
    private const val N = Float.NaN
    val CHEVRON_UP = floatArrayOf(18f, 15f, 12f, 9f, 6f, 15f)          // m18 15-6-6-6 6
    val CHEVRON_DOWN = floatArrayOf(6f, 9f, 12f, 15f, 18f, 9f)          // m6 9 6 6 6-6
    val CLOSE = floatArrayOf(18f, 6f, 6f, 18f, N, N, 6f, 6f, 18f, 18f)  // M18 6 6 18M6 6l12 12
    /** circle r10 + M8 12h8M12 8v8 (the circle is drawn for this one). */
    val PLUS = floatArrayOf(8f, 12f, 16f, 12f, N, N, 12f, 8f, 12f, 16f)
}

private fun DrawScope.drawAccIcon(path: FloatArray, color: Color, stroke: Float) {
    val k = size.width / 24f
    val p = Path()
    var startNew = true
    var i = 0
    while (i + 1 < path.size) {
        val x = path[i]; val y = path[i + 1]
        if (x.isNaN()) startNew = true
        else if (startNew) { p.moveTo(x * k, y * k); startNew = false }
        else p.lineTo(x * k, y * k)
        i += 2
    }
    if (path === LgAccIcons.PLUS) drawCircle(color, 10f * k, Offset(12f * k, 12f * k), style = Stroke(stroke * k))
    drawPath(p, color, style = Stroke(stroke * k, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

@Composable
private fun LgAccIcon(path: FloatArray, color: Color, size: Dp, stroke: Float) {
    Canvas(Modifier.size(size)) { drawAccIcon(path, color, stroke) }
}

/** `shadow-[0_1px_2px_rgb(0_0_0/0.05)]` under the glass: outside the shape only (an outer box-shadow never paints inside). */
private fun Modifier.lgHairShadow(shape: Shape): Modifier = this.drawBehind {
    val o = shape.createOutline(size, layoutDirection, this)
    val path = lgOutlinePath(o)
    val paint = android.graphics.Paint().apply {
        isAntiAlias = true; color = android.graphics.Color.argb(13, 0, 0, 0)
        maskFilter = android.graphics.BlurMaskFilter(1f * density, android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    clipPath(path, ClipOp.Difference) {
        drawIntoCanvas { c ->
            c.nativeCanvas.save(); c.nativeCanvas.translate(0f, 1f * density); c.nativeCanvas.drawPath(path.asAndroidPath(), paint); c.nativeCanvas.restore()
        }
    }
}
