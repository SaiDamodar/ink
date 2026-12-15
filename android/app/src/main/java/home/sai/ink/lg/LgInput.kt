package home.sai.ink.lg

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * glass-input.tsx. A text field of frosted glass; typed in, its clear button pinches off the field's end as a droplet and
 * melts back in when the text is gone. The field's glass is Search's (so the two are one material), `swell = false` (a
 * field is a surface: it holds still under the pointer, a press lights it where it lands). A value that fails its check
 * shakes the field and GlassInputError's pill rises in under it.
 *
 * Mapping of what the kit takes from UI SDK: the native input = BasicTextField (IME, selection, autofill come from the
 * platform); `controller` = [LgInputController]; a Field's `invalid` = [invalid]; a failed submit = [LgInputController.shake].
 * Not ported: `defaultValue`/form `name`/native validity flags (a Compose field has no form); inside a Field the *whole* Field
 * shakes in the kit (label and message too): here the glass shakes, wrap label + field in your own offset if you need more.
 */

enum class LgInputSize(val height: Float, val pad: Float, val text: TextUnit, val icon: Float) {
    Sm(32f, 12f, 13.sp, 14f), Md(40f, 16f, 14.sp, 16f), Lg(48f, 18f, 16.sp, 18f),
}

/** Apart, the body ends this far from the host's end (x its height): the droplet, as tall as the field, and the engine's gap. */
private const val APART = 1.25f

/** glass-input.tsx / glass-search.tsx `OPTICS`: Search's field glass, one material for both. */
object LgFieldGlass {
    val OPTICS = LgOptics(
        outlineColor = Color.Black, outlineAlpha = 0.13f, outlineWidth = 0.85f, inner = 0.25f, reflection = 0.25f, caustic = 0.25f, rim = 0.75f,
        mirror = 0.25f, saturation = 2f, shadow = 1.74f, shadowSoftness = 4.17f, shadowOffset = 1.82f, shadowFlush = true,
    )

    /** `{ ...OPTICS, ...optics, dark: { ...OPTICS.dark, ...optics?.dark } }`. */
    fun merge(o: LgOptics?): LgOptics {
        if (o == null) return OPTICS
        val b = OPTICS
        val dk = o.dark
        return LgOptics(
            tintColor = o.tintColor ?: b.tintColor, borderColor = o.borderColor ?: b.borderColor, borderAlpha = o.borderAlpha ?: b.borderAlpha, borderWidth = o.borderWidth ?: b.borderWidth,
            outlineColor = o.outlineColor ?: b.outlineColor, outlineAlpha = o.outlineAlpha ?: b.outlineAlpha, outlineWidth = o.outlineWidth ?: b.outlineWidth,
            frostMix = o.frostMix ?: b.frostMix, frostEdge = o.frostEdge ?: b.frostEdge, saturation = o.saturation ?: b.saturation,
            clearBlur = o.clearBlur ?: b.clearBlur, clearBlurEdge = o.clearBlurEdge ?: b.clearBlurEdge, refraction = o.refraction ?: b.refraction,
            bendMode = o.bendMode ?: b.bendMode, bendDepth = o.bendDepth ?: b.bendDepth, bendCurve = o.bendCurve ?: b.bendCurve,
            dispersion = o.dispersion ?: b.dispersion, magnify = o.magnify ?: b.magnify, zoom = o.zoom ?: b.zoom, rimShine = o.rimShine ?: b.rimShine,
            light = o.light ?: b.light, rim = o.rim ?: b.rim, rimWidth = o.rimWidth ?: b.rimWidth, bevel = o.bevel ?: b.bevel,
            fresnel = o.fresnel ?: b.fresnel, inner = o.inner ?: b.inner, reflection = o.reflection ?: b.reflection, caustic = o.caustic ?: b.caustic, mirror = o.mirror ?: b.mirror,
            cursorLight = o.cursorLight ?: b.cursorLight, shadow = o.shadow ?: b.shadow, shadowSoftness = o.shadowSoftness ?: b.shadowSoftness,
            shadowOffset = o.shadowOffset ?: b.shadowOffset, shadowFlush = o.shadowFlush ?: b.shadowFlush,
            dark = if (dk == null) b.dark else LgDark(dk.tint ?: b.dark?.tint, dk.tintColor ?: b.dark?.tintColor, dk.borderColor ?: b.dark?.borderColor, dk.borderAlpha ?: b.dark?.borderAlpha, dk.outlineColor ?: b.dark?.outlineColor, dk.outlineAlpha ?: b.dark?.outlineAlpha),
        )
    }

    /** `fallback.clear`: border border-black/10 bg-white/70 (dark: border-white/15 bg-neutral-900/70). */
    fun fallback(darkPage: Boolean) = if (darkPage) LgFallback(LgNeutral900.copy(alpha = 0.70f), Color.White.copy(alpha = 0.15f)) else LgFallback(Color.White.copy(alpha = 0.70f), Color.Black.copy(alpha = 0.10f))
}

/** `createInputController()`: focuses the field from anywhere, and shakes it (a failed submit). */
class LgInputController {
    internal val focusRequester = FocusRequester()
    var shakes by mutableIntStateOf(0)
        private set
    private var lastShake = -1000L

    fun focus() { try { focusRequester.requestFocus() } catch (_: IllegalStateException) { } }

    /** The field shakes (INPUT_SHAKE). Two asks within 60 ms are one: a first submit sends `invalid` twice. */
    fun shake() {
        val now = SystemClock.uptimeMillis()
        if (now - lastShake < 60) return
        lastShake = now
        shakes++
    }
}

@Composable
fun rememberLgInputController() = remember { LgInputController() }

/** glass-input.tsx `INPUT_SHAKE`: these steps of translateX (dp) in this long (ms), each step on this curve (motion's easeIn). Lue Studio's numbers. */
object LgInputShake {
    val x = floatArrayOf(0f, -2f, 2f, -2f, 2f, 0f)
    const val MS = 200
    val ease = CubicBezierEasing(0.42f, 0f, 1f, 1f)
}

/** glass-input.tsx `INPUT_ERROR`. */
object LgInputError {
    const val FROM_Y = 20f
    const val FROM_SCALE = 0.9f
    const val FROM_BLUR = 4f
    const val BOUNCE = 0.2f
    const val VISUAL_DURATION = 0.2f
    const val HIDE_AFTER = 2000
    const val LEAVE_Y = -20f
    const val LEAVE_SCALE = 1.4f
    const val LEAVE_BLUR = 12f
    const val LEAVE_MS = 300
    val leaveEase = CubicBezierEasing(0f, 0f, 0.58f, 1f)
}

private val FieldEase = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)

@Composable
fun GlassInput(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    size: LgInputSize = LgInputSize.Md,
    /** Inside the glass, before the text: an icon, or text such as `https://`. Not part of the value. */
    start: (@Composable () -> Unit)? = null,
    /** Inside the glass, after the text (before the droplet). */
    end: (@Composable () -> Unit)? = null,
    clearable: Boolean = true,
    clearLabel: String = "Clear",
    shake: Boolean = true,
    material: LgMaterial = LgMaterial.Clear,
    tint: Float = 0.74f,
    blur: Dp = 3.5.dp,
    optics: LgOptics? = null,
    /** Tinted glass: the host's `bg-*` colour. */
    fill: Color = Color.White,
    placeholder: String? = null,
    /** The field's accessible name (a Field's label or `aria-label`). */
    label: String? = null,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    /** A Field's `invalid`: going true shakes the field. */
    invalid: Boolean = false,
    controller: LgInputController = rememberLgInputController(),
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    singleLine: Boolean = true,
    /** Its width (w-72 = 288 dp by default); [Dp.Unspecified] leaves the width to [modifier]. */
    width: Dp = 288.dp,
) {
    val s = size
    val root = LocalLgRoot.current
    val g = remember { LgGlass() }
    if (root != null) g.surface = root.surface
    val glass = remember(optics) { LgFieldGlass.merge(optics) }
    val darkPage = (0.2126f * g.surface.red + 0.7152f * g.surface.green + 0.0722f * g.surface.blue) <= 0.5f
    g.material = material
    val out = clearable && value.isNotEmpty() && enabled && !readOnly
    val driver = remember { LgDropletDriver() }
    driver.count = if (clearable) 1 else 0
    driver.apart = out
    SideEffect {
        g.lensOverride = { gg, m -> driver.fill(gg, m) }
        g.extraStep = { dt, still -> driver.step(dt, still) }
    }
    val textColor = if (material == LgMaterial.Tinted) Color.White else if (root != null) g.toneColor() else if (darkPage) Color.White else LgNeutral900
    val still = root?.still ?: false

    // INPUT_SHAKE: the field shakes from side to side when its value fails its check.
    val shakeX = remember { Animatable(0f) }
    LaunchedEffect(controller.shakes) {
        if (controller.shakes == 0 || !shake || still) return@LaunchedEffect
        shakeX.snapTo(0f)
        for (i in 1 until LgInputShake.x.size) shakeX.animateTo(LgInputShake.x[i], tween(LgInputShake.MS / (LgInputShake.x.size - 1), easing = LgInputShake.ease))
    }
    LaunchedEffect(invalid) { if (invalid) controller.shake() }

    val d = LocalDensity.current.density
    val room by animateDpAsState(if (out) (s.height * APART - s.pad / 2f).dp else 0.dp, tween(if (still) 0 else 300, easing = FieldEase), label = "lg-input-room")
    val keyboard = LocalSoftwareKeyboardController.current
    val style = TextStyle(color = textColor, fontSize = s.text, fontWeight = FontWeight.Medium)
    val interaction = remember { MutableInteractionSource() }

    Box(
        modifier
            .then(if (width != Dp.Unspecified) Modifier.width(width) else Modifier)
            .offset { IntOffset((shakeX.value * d).roundToInt(), 0) }
            .alpha(if (enabled) 1f else 0.4f)
            .height(s.height.dp)
            .liquidGlass(
                shape = RoundedCornerShape(percent = 50), material = material, tint = tint, blur = blur, optics = glass, fill = fill,
                swell = false, pull = false, enabled = enabled, fallback = if (material == LgMaterial.Tinted) LgFallback.tinted(fill) else LgFieldGlass.fallback(darkPage), state = g,
            )
            // InputGroup: pressing the glass, `start` or `end` focuses the field.
            .pointerInput(enabled) { detectTapGestures(onPress = { if (enabled) { controller.focus(); keyboard?.show() } }) },
    ) {
        CompositionLocalProvider(LocalContentColor provides textColor) {
            Row(
                Modifier.fillMaxSize().padding(start = s.pad.dp, end = s.pad.dp + room),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (start != null) Box(Modifier.alpha(0.6f)) { start() }
                BasicTextField(
                    value = value, onValueChange = onValueChange, enabled = enabled, readOnly = readOnly, textStyle = style,
                    cursorBrush = SolidColor(textColor), singleLine = singleLine, keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
                    visualTransformation = visualTransformation,
                    modifier = Modifier.weight(1f).fillMaxHeight().focusRequester(controller.focusRequester)
                        .then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier),
                    decorationBox = { inner ->
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) {
                            if (value.isEmpty() && placeholder != null) Text(placeholder, style = style.copy(fontWeight = FontWeight.Normal), color = textColor.copy(alpha = 0.5f), maxLines = 1)
                            inner()
                        }
                    },
                )
                if (end != null) Box(Modifier.alpha(0.6f)) { end() }
            }
            if (clearable) {
                // The droplet: the glass draws it at the host's end while there is text. The button rides in it, and its cross
                // comes in out of a blur once the droplet has pinched off (opacity 70, scale, blur; delay 150, 300 ms).
                val p by animateFloatAsState(if (out) 1f else 0f, if (out) tween(if (still) 150 else 300, if (still) 0 else 150, FieldEase) else tween(150, 0, FieldEase), label = "lg-input-cross")
                val crossColor = textColor
                Box(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .size(s.height.dp)
                        .then(if (out) Modifier.clickable(interaction, null, role = Role.Button, onClickLabel = clearLabel) { onValueChange(""); controller.focus() } else Modifier.clearAndSetSemantics { })
                        .semantics { contentDescription = clearLabel },
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(
                        Modifier.size(s.icon.dp).graphicsLayer {
                            val sc = if (still) 1f else 0.4f + 0.6f * p
                            scaleX = sc; scaleY = sc
                            alpha = 0.7f * p
                            val b = if (still) 0f else (1f - p) * 6f * density
                            renderEffect = if (b > 0.3f) BlurEffect(b, b, TileMode.Decal) else null
                        },
                    ) {
                        withTransform({ scale(this.size.width / 24f, this.size.height / 24f, Offset.Zero) }) {
                            val path = Path().apply { moveTo(7f, 7f); lineTo(17f, 17f); moveTo(17f, 7f); lineTo(7f, 17f) }
                            drawPath(path, crossColor, style = Stroke(width = 2.25f, cap = StrokeCap.Round))
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(out) { g.wake?.invoke(); g.invalidate() }
}

/** An uncontrolled GlassInput (glass-input.tsx `defaultValue`). */
@Composable
fun GlassInput(
    modifier: Modifier = Modifier, defaultValue: String = "", onValueChange: ((String) -> Unit)? = null,
    size: LgInputSize = LgInputSize.Md, start: (@Composable () -> Unit)? = null, end: (@Composable () -> Unit)? = null, clearable: Boolean = true,
    clearLabel: String = "Clear", placeholder: String? = null, label: String? = null, enabled: Boolean = true, controller: LgInputController = rememberLgInputController(),
) {
    var v by remember { mutableStateOf(defaultValue) }
    GlassInput(v, { v = it; onValueChange?.invoke(it) }, modifier, size, start, end, clearable, clearLabel, placeholder = placeholder, label = label, enabled = enabled, controller = controller)
}

// ============================================================================================================ GlassInputError

private class ErrorPill(val key: Int, val message: String) {
    var leaving by mutableStateOf(false)
}

/**
 * glass-input.tsx `GlassInputError`: the message of a GlassInput that failed its check, as a pill under the field. Put it right
 * after the GlassInput: it takes no room (the pill floats over what is below, as a tooltip does). [show] is the Field showing
 * its error (a pill comes in when it turns true and goes when it turns false); [trigger] changing while it is true brings a new
 * pill in at once (a failed submit, also when the pill showed already). The pill goes up and out of a blur [hideAfter] ms after
 * it came (0 keeps it while [show]); the message stays for screen readers either way. [onShownChange]: true as a pill comes in,
 * false as the last one starts to go, on the same frame: this is how what is below makes room.
 */
@Composable
fun GlassInputError(
    message: String,
    show: Boolean,
    modifier: Modifier = Modifier,
    trigger: Any? = null,
    hideAfter: Int = LgInputError.HIDE_AFTER,
    onShownChange: ((Boolean) -> Unit)? = null,
    theme: LgCtlTheme? = null,
) {
    val th = lgCtlTheme(theme)
    val pills = remember { mutableStateListOf<ErrorPill>() }
    val counter = remember { intArrayOf(0) }
    val msg by rememberUpdatedState(message)
    LaunchedEffect(show, trigger) {
        for (p in pills) p.leaving = true
        if (show) pills.add(ErrorPill(++counter[0], msg))
    }
    val newest = pills.lastOrNull { !it.leaving }
    LaunchedEffect(newest?.key, hideAfter) {
        if (newest != null && hideAfter > 0) { delay(hideAfter.toLong()); newest.leaving = true }
    }
    val shown = pills.any { !it.leaving }
    val told = remember { booleanArrayOf(false) }
    val tell by rememberUpdatedState(onShownChange)
    LaunchedEffect(shown) { if (shown != told[0]) { told[0] = shown; tell?.invoke(shown) } }
    Box(modifier.fillMaxWidth().height(0.dp)) {
        // The Field's own error, out of sight: it is what describes the input to a screen reader; the pill is a picture of it.
        if (show) Box(Modifier.size(0.dp).semantics { liveRegion = LiveRegionMode.Polite; contentDescription = message })
        Box(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true).padding(top = 4.dp).zIndex(10f), contentAlignment = Alignment.TopCenter) {
            for (p in pills) key(p.key) { LgErrorPill(p, th) { pills.remove(p) } }
        }
    }
}

@Composable
private fun LgErrorPill(p: ErrorPill, th: LgCtlTheme, onGone: () -> Unit) {
    val root = LocalLgRoot.current
    val still = root?.still ?: false
    val arrive = remember { Animatable(0f) }
    val leave = remember { Animatable(0f) }
    // The state the pill was in when it began to leave (it can leave halfway in): opacity, y, scale, blur.
    val from = remember { floatArrayOf(0f, 0f, 1f, 0f) }
    val gone by rememberUpdatedState(onGone)
    val spring = remember {
        // motion's spring for bounce and visualDuration: stiffness (2pi / (1.2 x visualDuration))^2, damping ratio 1 - bounce, mass 1.
        val omega = (2.0 * Math.PI / (LgInputError.VISUAL_DURATION * 1.2)).toFloat()
        spring<Float>(dampingRatio = (1f - LgInputError.BOUNCE).coerceIn(0.05f, 1f), stiffness = omega * omega, visibilityThreshold = 0.0005f)
    }
    LaunchedEffect(Unit) { if (still) arrive.animateTo(1f, tween(150, easing = LgInputError.leaveEase)) else arrive.animateTo(1f, spring) }
    LaunchedEffect(p.leaving) {
        if (!p.leaving) return@LaunchedEffect
        val a = arrive.value
        from[0] = a.coerceIn(0f, 1f)
        from[1] = LgInputError.FROM_Y * (1f - a); from[2] = LgInputError.FROM_SCALE + (1f - LgInputError.FROM_SCALE) * a; from[3] = max(0f, LgInputError.FROM_BLUR * (1f - a))
        arrive.stop()
        leave.animateTo(1f, tween(if (still) 150 else LgInputError.LEAVE_MS, easing = LgInputError.leaveEase))
        gone()
    }
    val dark = th == LgCtlTheme.Dark
    Box(
        Modifier
            .clearAndSetSemantics { }
            .graphicsLayer {
                val a = arrive.value; val q = leave.value
                val op: Float; val y: Float; val sc: Float; val bl: Float
                if (!p.leaving) {
                    op = a.coerceIn(0f, 1f)
                    y = if (still) 0f else LgInputError.FROM_Y * (1f - a); sc = if (still) 1f else LgInputError.FROM_SCALE + (1f - LgInputError.FROM_SCALE) * a; bl = if (still) 0f else max(0f, LgInputError.FROM_BLUR * (1f - a))
                } else {
                    op = from[0] * (1f - q)
                    y = if (still) 0f else from[1] + (LgInputError.LEAVE_Y - from[1]) * q; sc = if (still) 1f else from[2] + (LgInputError.LEAVE_SCALE - from[2]) * q; bl = if (still) 0f else from[3] + (LgInputError.LEAVE_BLUR - from[3]) * q
                }
                alpha = op; translationY = y * density; scaleX = sc; scaleY = sc
                val b = bl * density
                renderEffect = if (b > 0.3f) BlurEffect(b, b, TileMode.Decal) else null
            }
            .background2(if (dark) Color(0x29FF5C6C) else Color(0x1FCE2C3C))
            .padding(horizontal = 14.dp, vertical = 6.dp),
    ) {
        Text(
            p.message, maxLines = 1, softWrap = false,
            style = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.28.sp, color = if (dark) Color(0xFFFFA3AC) else Color(0xFFA12D39)),
        )
    }
}

private fun Modifier.background2(c: Color): Modifier = this.then(Modifier.background(c, RoundedCornerShape(percent = 50)))
