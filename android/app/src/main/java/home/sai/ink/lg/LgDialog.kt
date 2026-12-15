package home.sai.ink.lg

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * glass-dialog.tsx: a pane of glass that rises over the whole page. The page dims and waits behind it; the pane comes up in the
 * middle of the screen, a little past its size, then settled, in the glass of every surface that opens over the page; closing
 * lets it sink back, faster than it came. Laid out as Apple's alerts are (HIG, Alerts). It is an in-window overlay of the
 * root (so the glass refracts the real page), takes Back and a press on the dim (not for `alert`), and lifts above the
 * keyboard (imePadding) with focus on its first field or button.
 */

// ===================================================================================================== the glass of a surface

/** A CSS box-shadow list: (offset y, blur, alpha) of black, outside the shape only. */
class LgShadow(val layers: List<Triple<Float, Float, Float>>) {
    companion object {
        /** glass-card.tsx: 0 16.5px 36px and 0 26.4px 55.9px, 8% black. */
        val Card = LgShadow(listOf(Triple(16.5f, 36f, 0.08f), Triple(26.4f, 55.9f, 0.08f)))
        /** glass-dialog.tsx: the card's, and a deeper one under it: 0 28px 70px 16%. */
        val Dialog = LgShadow(listOf(Triple(16.5f, 36f, 0.08f), Triple(26.4f, 55.9f, 0.08f), Triple(28f, 70f, 0.16f)))
        /** glass-toast.tsx: 0 10px 30px 10%. */
        val Toast = LgShadow(listOf(Triple(10f, 30f, 0.10f)))
        val None = LgShadow(emptyList())
    }
}

/** The shadows under a shape: a CSS blur radius B is a gaussian of B / 2; they paint outside the shape only. */
fun Modifier.lgShadows(shape: Shape, shadow: LgShadow): Modifier = if (shadow.layers.isEmpty()) this else this.drawWithCache {
    val d = density
    val path = lgOutlinePath(shape.createOutline(size, layoutDirection, this)).asAndroidPath()
    val clipP = lgOutlinePath(shape.createOutline(size, layoutDirection, this))
    val paints = shadow.layers.map { (_, blur, a) ->
        android.graphics.Paint().apply { isAntiAlias = true; color = android.graphics.Color.argb((a * 255f).roundToInt(), 0, 0, 0); maskFilter = android.graphics.BlurMaskFilter(max(blur / 2f * d, 0.5f), android.graphics.BlurMaskFilter.Blur.NORMAL) }
    }
    onDrawBehind {
        clipPath(clipP, ClipOp.Difference) {
            drawIntoCanvas { c ->
                shadow.layers.forEachIndexed { i, l ->
                    c.nativeCanvas.save(); c.nativeCanvas.translate(0f, l.first * d); c.nativeCanvas.drawPath(path, paints[i]); c.nativeCanvas.restore()
                }
            }
        }
    }
}

/**
 * The glass of everything that opens over the page: Card's saturation under a 60% tint (white, or black on a dark page), a
 * 10.25 px frost that lets 11% of the sharp page through, a bend that stays close to the edge, a 0.3 px line (black at 8% on
 * light glass, white at 79% on dark), no light of its own; and its shadows. Read the tone from [state] ([LgGlass.isDark]).
 */
@Composable
fun Modifier.lgSurfaceGlass(
    shape: Shape, tint: Float = LgSurface.TINT, blur: androidx.compose.ui.unit.Dp = LgSurface.BLUR.dp, optics: LgOptics = LgSurface.OPTICS,
    shadow: LgShadow = LgShadow.Card, live: Boolean = false, state: LgGlass = remember { LgGlass() },
): Modifier {
    val root = LocalLgRoot.current
    if (root != null) state.surface = root.surface
    val dark = state.surface.luminance() <= 0.5f
    return this.lgShadows(shape, shadow)
        .liquidGlass(shape = shape, material = LgMaterial.Clear, tint = tint, blur = blur, optics = optics, live = live, swell = false, pull = false, fallback = LgFallback.card(tint, dark), state = state)
}

// ===================================================================================================== motion

/** The pane's way in: a spring (omega 16, zeta 0.6) sampled over 0.6 s as a CSS linear() easing. */
private val DIALOG_SPRING = floatArrayOf(0f, 0.094f, 0.303f, 0.54f, 0.752f, 0.914f, 1.02f, 1.076f, 1.094f, 1.089f, 1.07f, 1.048f, 1.027f, 1.011f, 1f, 0.993f, 0.991f, 0.991f, 0.993f, 0.995f, 1f)

/** CSS `linear(...)`: piecewise linear through evenly spaced points. */
internal class LgLinearEasing(private val pts: FloatArray) : Easing {
    override fun transform(fraction: Float): Float {
        val f = fraction.coerceIn(0f, 1f) * (pts.size - 1)
        val i = min(f.toInt(), pts.size - 2)
        return pts[i] + (pts[i + 1] - pts[i]) * (f - i)
    }
}
private val OutEase = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
private val EaseOutCss = CubicBezierEasing(0f, 0f, 0.58f, 1f)

// ===================================================================================================== controllers

/** `createDialogController()` / `createAlertDialogController()`: open it from anywhere; [returnValue] is the `value` of the Close part that closed it. */
@Stable
class LgDialogController {
    var isOpen by mutableStateOf(false)
        internal set
    var returnValue: String? = null
        internal set
    internal var onClosed: ((String?) -> Unit)? = null
    fun show() { isOpen = true }
    fun close(value: String? = null) { if (!isOpen) return; returnValue = value; isOpen = false; onClosed?.invoke(value) }
}

@Composable
fun rememberLgDialogController() = remember { LgDialogController() }

/**
 * `createConfirm()`: asks a yes/no question from code. `if (ask()) remove()`, with `controller = ask.controller` on the dialog
 * and `value = "confirm"` on the Close part that agrees.
 */
class LgConfirm {
    val controller = LgDialogController()
    suspend fun ask(): Boolean = suspendCancellableCoroutine { cont: CancellableContinuation<Boolean> ->
        controller.onClosed = { v -> controller.onClosed = null; if (cont.isActive) cont.resume(v == "confirm") }
        cont.invokeOnCancellation { controller.onClosed = null; controller.close(null) }
        controller.show()
    }
    suspend operator fun invoke() = ask()
}
fun lgConfirm() = LgConfirm()

/** What the parts inside a dialog can do: close it with a value, and whether it is an alert. */
val LocalLgDialogClose = compositionLocalOf<(String?) -> Unit> { {} }

// ===================================================================================================== the dialog

private const val DIM = 0.3f

/**
 * The dialog: a pane in the middle of the page (of its frame with [inline]), and the dim behind it. 28 rem (448 dp) wide at most
 * (320 dp for an [alert]); it is never a scroll box itself (the glass is drawn a little past its edge), so long content scrolls in
 * an element of its own inside. [alert]: for a question that must be answered: a press outside does not close it and the pane
 * is narrower. [dim] (0..1): how dark the page goes (default 0.3); [modal] false leaves the page as it is.
 * [onOpenChange]'s second argument is the `value` of the Close part that closed it.
 */
@Composable
fun LgDialog(
    open: Boolean,
    onOpenChange: (Boolean, String?) -> Unit,
    modifier: Modifier = Modifier,
    alert: Boolean = false,
    modal: Boolean = true,
    dim: Float = DIM,
    tint: Float = LgSurface.TINT,
    blur: androidx.compose.ui.unit.Dp = LgSurface.BLUR.dp,
    optics: LgOptics = LgSurface.OPTICS,
    inline: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val update by rememberUpdatedState(onOpenChange)
    // The pane's motion: opacity (0.2 s ease-out in, 0.15 s out) and scale (the spring from 92%, or down to 97%).
    val scale = remember { Animatable(0.92f) }
    val fade = remember { Animatable(0f) }
    var showing by remember { mutableStateOf(open) }
    LaunchedEffect(open) {
        if (open) {
            showing = true
            launch { fade.animateTo(1f, tween(200, easing = EaseOutCss)) }
            scale.snapTo(0.92f)
            scale.animateTo(1f, tween(600, easing = LgLinearEasing(DIALOG_SPRING)))
        } else if (showing) {
            launch { fade.animateTo(0f, tween(150, easing = OutEase)) }
            scale.animateTo(0.97f, tween(150, easing = OutEase))
            showing = false
        }
    }
    val body: @Composable BoxScope.() -> Unit = {
        LgDialogBody(open, showing, scale.value, fade.value, alert, modal, dim, tint, blur, optics, inline, { v -> update(false, v) }, content)
    }
    if (inline) { if (showing) Box(modifier.fillMaxSize(), content = body) }
    else LgOverlay(visible = showing, onBack = if (open) ({ update(false, null) }) else null, content = body)
}

/** Controller overload: the dialog is open while the controller says so. */
@Composable
fun LgDialog(controller: LgDialogController, modifier: Modifier = Modifier, alert: Boolean = false, modal: Boolean = true, dim: Float = DIM,
             tint: Float = LgSurface.TINT, blur: androidx.compose.ui.unit.Dp = LgSurface.BLUR.dp, optics: LgOptics = LgSurface.OPTICS, inline: Boolean = false,
             onOpenChange: (Boolean, String?) -> Unit = { _, _ -> }, content: @Composable ColumnScope.() -> Unit) =
    LgDialog(controller.isOpen, { o, v -> if (!o) controller.close(v) else controller.show(); onOpenChange(o, v) }, modifier, alert, modal, dim, tint, blur, optics, inline, content)

@Composable
private fun BoxScope.LgDialogBody(
    open: Boolean, showing: Boolean, scale: Float, alpha: Float, alert: Boolean, modal: Boolean, dim: Float, tint: Float,
    blur: androidx.compose.ui.unit.Dp, optics: LgOptics, inline: Boolean, close: (String?) -> Unit, content: @Composable ColumnScope.() -> Unit,
) {
    val root = LocalLgRoot.current
    val g = remember { LgGlass() }
    if (root != null) g.surface = root.surface
    val ink = if (g.surface.luminance() > 0.5f) LgInk else Color.White
    val focus = remember { FocusRequester() }
    // The page dims and waits: the dim fades with the pane, a press on it closes the dialog (not an alert's). Nothing under it answers.
    if (modal) Box(
        Modifier.fillMaxSize()
            .graphicsLayer { this.alpha = alpha }
            .background(Color.Black.copy(alpha = min(1f, dim)))
            .pointerInput(alert, open) { detectTapGestures(onTap = { if (!alert && open) close(null) }) },
    )
    val widthMax = if (alert) 320.dp else 448.dp
    Box(Modifier.fillMaxSize().imePadding().padding(16.dp), contentAlignment = Alignment.Center) {
        val shape = RoundedCornerShape(38.dp)
        // (The 38 dp corners are the buttons' 24 plus the 14 around them: the two curves run together.)
        CompositionLocalProvider(LocalContentColor provides ink, LocalLgDialogClose provides close, LocalLgPopupLight provides (g.surface.luminance() > 0.5f)) {
            ProvideTextStyle(TextStyle(fontSize = 15.sp)) {
                Column(
                    Modifier
                        .widthIn(max = widthMax).fillMaxWidth()
                        .graphicsLayer { scaleX = scale; scaleY = scale; this.alpha = alpha }
                        .lgSurfaceGlass(shape, tint, blur, optics, LgShadow.Dialog, state = g)
                        .focusRequester(focus).focusGroup()
                        .pointerInput(Unit) { detectTapGestures { } }
                        .padding(start = 22.dp, end = 22.dp, top = 23.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) { content() }
            }
        }
    }
    LaunchedEffect(open) { if (open) { kotlinx.coroutines.delay(60); runCatching { focus.requestFocus() } } }
}

// ===================================================================================================== parts

/** An icon over the title, at its leading edge, as a Mac shows the app's icon in an alert (48 dp round, the ink at 8%). */
@Composable
fun LgDialogIcon(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val ink = LocalContentColor.current
    Box(modifier.negativeBottom(4).size(48.dp).clip(RoundedCornerShape(percent = 50)).background(ink.copy(alpha = 0.08f)), contentAlignment = Alignment.Center) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { content() }
    }
}

internal fun Modifier.negativeBottom(dp: Int): Modifier = this.layout { m, c ->
    val p = m.measure(c)
    val by = dp.dp.roundToPx()
    layout(p.width, max(0, p.height - by)) { p.place(0, 0) }
}

/** Names the dialog: 17 sp, 22 line, semibold. What happened, in two lines at most. */
@Composable
fun LgDialogTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
}

/** Says what the title cannot (15 sp, 20 line, 70%), 10 dp closer to the title than the gap. */
@Composable
fun LgDialogDescription(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.negativeTop(10.dp).alpha(0.7f), fontSize = 15.sp, lineHeight = 20.sp)
}

/**
 * The answers, at the end of the pane, no more than three. Write them in the order of a row: Cancel first, the main action
 * last. One or two sit side by side, one width each, the main one trailing; two that do not fit, or three, stack, the main
 * one on top and Cancel at the bottom. [stack] stacks them always, `stack = false` keeps three in a row.
 * (The row extends 8 dp past the pane's padding: the buttons stand 14 dp from its edge; 10 dp apart.)
 */
@Composable
fun LgDialogFooter(modifier: Modifier = Modifier, stack: Boolean? = null, content: @Composable () -> Unit) {
    Layout(content, modifier.padding(top = 10.dp)) { ms, c ->
        val gap = 10.dp.roundToPx()
        val bleed = 8.dp.roundToPx()
        val full = c.maxWidth + 2 * bleed
        val n = ms.size
        val stacked = stack ?: (n > 2)
        fun place(rows: List<List<Int>>, widths: IntArray): androidx.compose.ui.layout.MeasureResult {
            // rows are laid from the bottom: the first row of `rows` is the bottom line (flex-wrap-reverse / col-reverse).
            val ps = arrayOfNulls<androidx.compose.ui.layout.Placeable>(n)
            var h = 0
            val rowH = IntArray(rows.size)
            rows.forEachIndexed { r, idx ->
                var mh = 0
                idx.forEach { i -> val p = ms[i].measure(Constraints.fixed(widths[i], ms[i].minIntrinsicHeight(widths[i]).coerceAtLeast(0))); ps[i] = p; mh = max(mh, p.height) }
                rowH[r] = mh; h += mh
            }
            h += gap * (rows.size - 1)
            return layout(c.maxWidth, max(h, 0)) {
                var y = h
                rows.forEachIndexed { r, idx ->
                    y -= rowH[r]
                    var x = -bleed
                    idx.forEach { i -> ps[i]!!.place(x, y); x += widths[i] + gap }
                    y -= gap
                }
            }
        }
        val widths = IntArray(n)
        if (stacked || n == 1) {
            for (i in 0 until n) widths[i] = full
            place((0 until n).map { listOf(it) }, widths)
        } else {
            val each = (full - gap * (n - 1)) / n
            val fits = (0 until n).all { ms[it].minIntrinsicWidth(Int.MAX_VALUE) <= each }
            if (fits) { for (i in 0 until n) widths[i] = each; place(listOf((0 until n).toList()), widths) }
            else { for (i in 0 until n) widths[i] = full; place((0 until n).map { listOf(it) }, widths) }
        }
    }
}

enum class LgDialogVariant { Quiet, Solid, Destructive }

/**
 * A button that closes the dialog; [onClick] runs as it does. Its [value] is what [LgDialog]'s `onOpenChange` reports. An
 * [action] (a suspend lambda) keeps the dialog open until it settles, the button pending (60%). `closes = false`: runs
 * [onClick] only (a form's submit: close it yourself with the value when it is valid).
 * `Quiet`: a soft button in the pane's tone; `Solid`: the main action, Apple's blue; `Destructive`: Apple's red words on the soft button.
 */
@Composable
fun LgDialogClose(
    text: String, modifier: Modifier = Modifier, variant: LgDialogVariant = LgDialogVariant.Quiet, value: String? = null,
    enabled: Boolean = true, closes: Boolean = true, action: (suspend () -> Unit)? = null, onClick: () -> Unit = {},
) {
    val close = LocalLgDialogClose.current
    val light = LocalLgPopupLight.current
    val ink = LocalContentColor.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf(false) }
    val bg: Color; val hover: Color; val fg: Color
    when (variant) {
        LgDialogVariant.Quiet -> { bg = ink.copy(alpha = 0.10f); hover = ink.copy(alpha = 0.15f); fg = ink }
        // bg-[#0088ff] text-white (dark glass: #0091ff), hover: brightness 95% (dark 110%)
        LgDialogVariant.Solid -> { bg = if (light) Color(0xFF0088FF) else Color(0xFF0091FF); hover = if (light) Color(0xFF0081F2) else Color(0xFF00A1FF); fg = Color.White }
        LgDialogVariant.Destructive -> {
            // bg-neutral-900/10 text-[#ff383c], dark: bg-white/10 text-[#ff4245]
            bg = if (light) LgInk.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.10f); hover = if (light) LgInk.copy(alpha = 0.15f) else Color.White.copy(alpha = 0.15f)
            fg = if (light) Color(0xFFFF383C) else Color(0xFFFF4245)
        }
    }
    LgPill(
        onClick = {
            if (pending) return@LgPill
            onClick()
            if (action != null) { pending = true; scope.launch { try { action() } finally { pending = false } ; if (closes) close(value) } }
            else if (closes) close(value)
        },
        modifier = modifier.alpha(if (pending) 0.6f else 1f).lgPopupPick(), height = 48.dp, padH = 20.dp, textSize = 15.sp, bg = bg, bgHover = hover, fg = fg, enabled = enabled,
    ) { Text(text, maxLines = 1) }
}

/** The trigger of a dialog: a GlassButton that opens it (outside the dialog, connect it with a controller). */
@Composable
fun LgDialogTrigger(controller: LgDialogController, modifier: Modifier = Modifier, size: LgButtonSize = LgButtonSize.Md, content: @Composable RowScope.() -> Unit) =
    GlassButton(onClick = { controller.show() }, modifier = modifier, size = size, content = content)
