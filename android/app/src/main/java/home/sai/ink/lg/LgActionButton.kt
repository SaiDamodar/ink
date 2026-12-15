package home.sai.ink.lg

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.max

/*
 * glass-action-button.tsx: a button for one async action, whose arrow is a separate glass droplet. Press it and the droplet melts
 * into the body (the kit's one gooey effect) and stays merged while the action runs and after it succeeds.
 *
 *   idle      [ Deploy ]  ( -> )     the arrow floats apart as a droplet
 *   pending   [ Deploying     o ]    merged; a spinner turns where the arrow was
 *   success   [ Deployed      v ]    still merged; a check draws itself in, and the glass swells (pulse), stretching the label
 *                                    with it. It stays swollen until the label is in, waits, then lets go.
 *
 * The droplet is LgDroplet (LgLayerExtras.kt) through `Modifier.liquidGlass(droplet = ...)`; the sweep (`sweep = LgSweepSpec(...)`)
 * is `sweepPage` of LgSweep.kt called from the button, which stays live while the page leans in.
 */

enum class LgActionState { Idle, Pending, Success }
enum class LgActionSize(val height: Dp, val padStart: Dp, val text: TextUnit, val drop: Dp, val apart: Dp, val merged: Dp, val cap: Dp, val icon: Dp) {
    Sm(32.dp, 16.dp, 13.sp, 32.dp, 52.dp, 30.dp, 32.dp, 14.dp),
    Md(40.dp, 20.dp, 14.sp, 40.dp, 65.dp, 36.dp, 40.dp, 16.dp),
    Lg(48.dp, 24.dp, 15.sp, 48.dp, 78.dp, 42.dp, 48.dp, 18.dp),
}

/** The page's turn on a success: `sweepPage`'s own options, with the action as its work (GlassActionSweep). */
class LgSweepSpec(
    /** Turns the page as the band leaves; runs behind the band (the new page has to be there when it returns). */
    val change: (() -> Unit)? = null,
    /** Where the band comes from; default `LgSweepConfig.from`. */
    val from: LgSweepFrom? = null,
    /** Four colours of your own (deep, vivid, light, pale); null = the kit's palette. */
    val colors: List<Color>? = null,
    /** Numbers of `SWEEP` for this button's turn alone. */
    val tune: LgSweepTune? = null,
)

// The droplet is as tall as the button. Apart, the body keeps 1.625 x that free at its end (droplet + gap); merged, just the icon's slot.
/** Merged, the icon is no longer a droplet of its own: it moves this far in from the droplet's centre (px). */
private const val MERGED_SHIFT = 3f
/** Letter by letter: each letter takes 0.25 s on a strong ease-out and starts 0.01 s after the one before it. */
private const val LETTER_SEC = 0.25f
private const val LETTER_GAP = 0.01f
/** A label in one piece takes 0.25 s (glass-in at the quick tempo); the check has drawn itself 0.54 s in (glass-draw). */
private const val RISE = 0.25f
private const val CHECK_SEC = 0.54f
/** On a success the glass stays swollen until the label and the check are in, and this much longer (seconds). */
private const val SUCCESS_WAIT = 0.6f
private val EaseStrong = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
/** `ease` of the width/translate transitions: duration-300 ease-[cubic-bezier(.2,.8,.2,1)]. */
private val Ease300 = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)

// ---- icons (24-unit viewBox, round caps and joins), drawn as the kit's SVGs ----
private val ARROW_A = PathParser().parsePathString("M4 12h14").toPath()
private val ARROW_B = PathParser().parsePathString("m11 5 7 7-7 7").toPath()
private val SPIN = PathParser().parsePathString("M21 12a9 9 0 1 1-6.22-8.56").toPath()
private val CHECK = PathParser().parsePathString("M4.5 12.75l6 6 9-13.5").toPath()

@Composable
fun LgIconArrow(color: Color, size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val k = this.size.width / 24f
        scale(k, k, Offset.Zero) {
            val st = Stroke(2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawPath(ARROW_A, color, style = st); drawPath(ARROW_B, color, style = st)
        }
    }
}

/** The spinner: stroke 2.5, `glass-spin` .8 s linear infinite; reduced motion: it breathes (`glass-breathe` 1.6 s) instead of turning. */
@Composable
fun LgIconSpinner(color: Color, size: Dp, modifier: Modifier = Modifier, still: Boolean = false) {
    val turn = remember { Animatable(0f) }
    LaunchedEffect(still) {
        while (true) { turn.snapTo(0f); turn.animateTo(1f, tween(if (still) 1600 else 800, easing = LinearEasing)) }
    }
    Canvas(modifier.size(size)) {
        val k = this.size.width / 24f
        val a = if (still) 1f - 0.65f * kotlin.math.abs(kotlin.math.sin(turn.value * Math.PI.toFloat())) else 1f
        rotate(if (still) 0f else turn.value * 360f, Offset(this.size.width / 2f, this.size.height / 2f)) {
            scale(k, k, Offset.Zero) { drawPath(SPIN, color.copy(alpha = color.alpha * a), style = Stroke(2.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
        }
    }
}

/** The check, drawing itself in (`glass-draw`: dash 25, .42 s cubic-bezier(.65,0,.35,1) after .12 s). */
@Composable
fun LgIconCheck(color: Color, size: Dp, modifier: Modifier = Modifier, animate: Boolean = true, strokeWidth: Float = 2.5f) {
    val p = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(animate) { if (animate) { p.snapTo(0f); delay(120); p.animateTo(1f, tween(420, easing = CubicBezierEasing(0.65f, 0f, 0.35f, 1f))) } else p.snapTo(1f) }
    val measure = remember { PathMeasure().also { it.setPath(CHECK, false) } }
    val part = remember { Path() }
    Canvas(modifier.size(size)) {
        val k = this.size.width / 24f
        part.reset()
        // dasharray 25 on a path 24.5 long: offset 25 -> 0 draws it from its start.
        measure.getSegment(0f, measure.length * p.value, part, true)
        scale(k, k, Offset.Zero) { drawPath(part, color, style = Stroke(strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
    }
}

/**
 * The label's letters, each out of a blur and the dark (`glass-letter`), replayed whenever [replay] changes (the kit re-keys the
 * span on every state, so a label that stays the same still plays). Nothing plays until [animate] (`touched`).
 */
@Composable
private fun LgLetters(text: String, style: TextStyle, color: Color, replay: Any?, animate: Boolean) {
    val d = LocalDensity.current.density
    val total = LETTER_SEC + LETTER_GAP * max(0, text.length - 1)
    val progress = remember { Animatable(1f) }
    val first = remember { booleanArrayOf(true) }
    LaunchedEffect(replay) {
        if (first[0]) { first[0] = false; if (!animate) return@LaunchedEffect }
        if (animate) { progress.snapTo(0f); progress.animateTo(1f, tween((total * 1000).toInt(), easing = LinearEasing)) }
    }
    Row {
        text.forEachIndexed { i, ch ->
            Text(
                ch.toString(), style = style, color = color, maxLines = 1,
                modifier = Modifier.graphicsLayer {
                    val t = ((progress.value * total - i * LETTER_GAP) / LETTER_SEC).coerceIn(0f, 1f)
                    val e = EaseStrong.transform(t)
                    alpha = e
                    val blurPx = 10f * (1f - e) * d
                    renderEffect = if (blurPx > 0.3f) BlurEffect(blurPx, blurPx, TileMode.Decal) else null
                    compositingStrategy = CompositingStrategy.Offscreen
                },
            )
        }
    }
}

/**
 * glass-action-button.tsx `GlassActionButton`. [onAction] is the work (suspend: pending lasts until it returns; throw to fail: the
 * droplet splits off again, [errorLabel] takes the label's place until the next press and [onActionError] is called).
 * [resetAfter] (ms) splits it off again after a success; 0 stays merged. Change [resetKey] to split it off yourself.
 */
@Composable
fun GlassActionButton(
    label: String,
    onAction: suspend () -> Unit,
    modifier: Modifier = Modifier,
    onActionError: ((Throwable) -> Unit)? = null,
    pendingLabel: String? = null,
    successLabel: String? = null,
    errorLabel: String? = null,
    resetAfter: Long = 0L,
    resetKey: Any? = null,
    icon: (@Composable (Color, Dp) -> Unit)? = null,
    sweep: LgSweepSpec? = null,
    material: LgMaterial = LgMaterial.Clear,
    size: LgActionSize = LgActionSize.Md,
    tint: Float? = null,
    fill: Color = LgNeutral900,
    contentColor: Color? = null,
    enabled: Boolean = true,
) {
    val root = LocalLgRoot.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val g = remember { LgGlass() }
    if (root != null) g.surface = root.surface
    var state by remember { mutableStateOf(LgActionState.Idle) }
    var failed by remember { mutableStateOf(false) }
    var touched by remember { mutableStateOf(false) }
    var landed by remember { mutableIntStateOf(0) }
    val runId = remember { intArrayOf(0) }
    val shown = when (state) {
        LgActionState.Pending -> pendingLabel ?: label
        LgActionState.Success -> successLabel ?: label
        else -> if (failed) (errorLabel ?: label) else label
    }
    val style = TextStyle(fontSize = size.text, fontWeight = FontWeight.SemiBold)
    val measurer = rememberTextMeasurer()
    val labelW = with(density) { measurer.measure(shown, style, maxLines = 1).size.width.toDp() }
    val labelBox by animateDpAsState(labelW, tween(300, easing = Ease300), label = "label")
    val gap by animateDpAsState(if (state == LgActionState.Idle) size.apart - size.merged else 0.dp, tween(300, easing = Ease300), label = "gap")
    val shift by animateDpAsState(if (state == LgActionState.Idle) 0.dp else -MERGED_SHIFT.dp, tween(300, easing = Ease300), label = "shift")
    val entrance = if (!touched) 0f else LETTER_SEC + LETTER_GAP * max(0, shown.length - 1)
    val swollen = max(entrance, if (touched) CHECK_SEC else 0f) + SUCCESS_WAIT

    LaunchedEffect(state, resetAfter) { if (state == LgActionState.Success && resetAfter > 0) { delay(resetAfter); state = LgActionState.Idle } }
    val lastKey = remember { arrayOf(resetKey) }
    LaunchedEffect(resetKey) { if (lastKey[0] != resetKey) { lastKey[0] = resetKey; runId[0]++; state = LgActionState.Idle; failed = false } }

    val dark = g.surface.run { 0.2126f * red + 0.7152f * green + 0.0722f * blue } <= 0.5f
    val color = contentColor ?: if (material == LgMaterial.Clear) (if (root != null) g.toneColor() else if (dark) Color.White else LgNeutral900) else Color.White
    val look = if (material == LgMaterial.Clear) LgFallback.clearButton(dark) else LgFallback.tinted(fill)
    val capPx = with(density) { size.cap.toPx() }
    val fallback = LgFallback(look.fill, look.border, look.borderDp) {
        // A divider for the plain CSS look; hidden once the glass draws the droplet itself.
        if (state == LgActionState.Idle) drawRect(color.copy(alpha = 0.2f), Offset(this.size.width - capPx, 8.dp.toPx()), Size(1.dp.toPx(), this.size.height - 16.dp.toPx()))
    }

    fun run() {
        if (state != LgActionState.Idle || !enabled) return
        val id = ++runId[0]
        val current = { id == runId[0] }
        touched = true; failed = false; state = LgActionState.Pending
        // (An action that throws at once fails as one that fails later does.)
        val work = kotlinx.coroutines.CompletableDeferred<Unit>()
        scope.launch { try { onAction(); work.complete(Unit) } catch (e: Throwable) { work.completeExceptionally(e) } }
        fun land() { if (!current()) return; state = LgActionState.Success; landed++ }
        fun fail(e: Throwable) { if (current()) { state = LgActionState.Idle; failed = true }; onActionError?.invoke(e) }
        val turn = sweep
        if (turn == null) { scope.launch { try { work.await(); land() } catch (e: Throwable) { fail(e) } }; return }
        // The page turns on the success: it lands inside the sweep's change, with the caller's own, so that it is behind the band.
        val change = { land(); turn.change?.invoke(); Unit }
        val boxPx = androidx.compose.ui.geometry.Rect(g.winX, g.winY, g.winX + g.w * density.density, g.winY + g.h * density.density)
        var target = lgSweepFrom(boxPx, turn.from ?: LgSweepConfig.from, density.density, root)
        // Clear glass shows the page, so the ring crosses it as it crosses the page: kept clear of the ring, as a filled button is, it would be a hole.
        if (material == LgMaterial.Clear) target = target.copy(under = null)
        val played = root?.sweep?.sweepPage(target, work, change, turn.colors, turn.tune) == true
        if (played) scope.launch { try { work.await() } catch (e: Throwable) { fail(e) } }
        else scope.launch { try { work.await(); change() } catch (e: Throwable) { fail(e) } }
    }

    val interaction = remember { MutableInteractionSource() }
    val idleIcon: @Composable (Color, Dp) -> Unit = icon ?: { c, s -> LgIconArrow(c, s) }
    CompositionLocalProvider(LocalContentColor provides color) {
        Box(
            modifier
                .alpha(if (enabled) 1f else 0.4f)
                .height(size.height)
                .liquidGlass(
                    material = material, tint = tint ?: 0.6f, fill = fill, enabled = enabled,
                    pulse = landed, pulseHold = swollen, droplet = if (state == LgActionState.Idle) LgDropletMode.Apart else LgDropletMode.Merged,
                    fallback = fallback, state = g,
                )
                .semantics { contentDescription = label }
                .clickable(interaction, null, enabled = enabled && state == LgActionState.Idle, role = Role.Button) { run() },
        ) {
            Row(Modifier.height(size.height).padding(start = size.padStart, end = size.merged), verticalAlignment = Alignment.CenterVertically) {
                // The label's box springs to fit the new text; its letters come in one by one.
                Box(Modifier.width(labelBox).clipToBounds(), contentAlignment = Alignment.CenterStart) {
                    LgLetters(shown, style, color, replay = state, animate = touched)
                }
                Spacer(Modifier.width(gap))
            }
            // The droplet's own element: where the glass puts the droplet, at the end, as tall as the button.
            Box(Modifier.align(Alignment.TopEnd).size(size.drop).graphicsLayer { translationX = shift.toPx() }, contentAlignment = Alignment.Center) {
                GlassSwap(key = state, tempo = LgTempo.Quick) {
                    when (state) {
                        LgActionState.Pending -> LgIconSpinner(color, size.icon, still = root?.still == true)
                        LgActionState.Success -> LgIconCheck(color, size.icon, animate = touched && root?.still != true)
                        else -> idleIcon(color, size.icon)
                    }
                }
            }
        }
    }
}
