package home.sai.ink.lg

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Native ports of glass-button.tsx, glass-button-group.tsx, glass-card.tsx, glass-badge.tsx and the label swap of
 * glass-layer.tsx (GlassSwap). The engine (shader, springs, light, glow, pull, cohesion) is shared: these only choose sizes,
 * fills and optics, exactly as the TSX does.
 */

// ===================================================================================================== GlassSwap

/** glass-layer.tsx TEMPO_CSS: `default` = .38s / cubic-bezier(.2,.8,.2,1) swap and .4s / ease-out letters; `quick` = .25s / (0.23,1,0.32,1). */
enum class LgTempo(val swapSec: Float, val letterSec: Float) { Default(0.38f, 0.4f), Quick(0.25f, 0.25f) }

private val SwapEase = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)
private val QuickEase = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
private val EaseOut = CubicBezierEasing(0f, 0f, 0.58f, 1f)

/**
 * glass-layer.tsx `GlassSwap` for text: when the text changes it comes in letter by letter, each letter out of a blur and the
 * dark (`glass-letter`: from opacity 0, blur(10px) brightness(0); delay = index * 10 ms; tempo's time and easing). Nothing
 * plays for what was there from the start.
 */
@Composable
fun GlassSwapText(text: String, style: TextStyle = TextStyle.Default, color: Color = LocalContentColor.current, tempo: LgTempo = LgTempo.Default, modifier: Modifier = Modifier) {
    var turn by remember { mutableIntStateOf(0) }
    var shown by remember { mutableStateOf(text) }
    if (shown != text) { shown = text; turn += 1 }
    val d = LocalDensity.current.density
    val progress = remember { Animatable(1f) }
    val total = tempo.letterSec + shown.length * 0.01f
    LaunchedEffect(turn) {
        if (turn > 0) { progress.snapTo(0f); progress.animateTo(1f, tween((total * 1000).toInt(), easing = LinearEasing)) }
    }
    if (turn == 0) { Text(shown, modifier, color, style = style, maxLines = 1); return }
    Row(modifier.semantics { contentDescription = shown }) {
        shown.forEachIndexed { i, ch ->
            Text(
                ch.toString(), style = style, color = color, maxLines = 1,
                modifier = Modifier.graphicsLayer {
                    // CSS `animation-delay: calc(var(--glass-c) * .01s)`, `from { opacity:0; filter: blur(10px) brightness(0) }`, ease-out / tempo ease.
                    val t = ((progress.value * total - i * 0.01f) / tempo.letterSec).coerceIn(0f, 1f)
                    val e = if (tempo == LgTempo.Quick) QuickEase.transform(t) else EaseOut.transform(t)
                    alpha = e
                    val blurPx = 10f * (1f - e) * d
                    renderEffect = if (blurPx > 0.3f) BlurEffect(blurPx, blurPx, TileMode.Decal) else null
                    compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen
                },
            )
        }
    }
}

/**
 * `GlassSwap` for anything else (an icon): one piece, out of a soft blur (`glass-in`: from opacity 0, blur(3px), translateY(4px)),
 * keyed by [key]; a new key plays it.
 */
@Composable
fun GlassSwap(key: Any?, modifier: Modifier = Modifier, tempo: LgTempo = LgTempo.Default, content: @Composable () -> Unit) {
    val d = LocalDensity.current.density
    val first = remember { booleanArrayOf(true) }
    val progress = remember { Animatable(1f) }
    LaunchedEffect(key) {
        if (first[0]) first[0] = false
        else { progress.snapTo(0f); progress.animateTo(1f, tween((tempo.swapSec * 1000).toInt(), easing = if (tempo == LgTempo.Quick) QuickEase else SwapEase)) }
    }
    Box(modifier.graphicsLayer {
        val e = progress.value
        alpha = e
        translationY = 4f * (1f - e) * d
        val b = 3f * (1f - e) * d
        renderEffect = if (b > 0.3f) BlurEffect(b, b, TileMode.Decal) else null
    }) { content() }
}

// ===================================================================================================== GlassButton

/** glass-button.tsx `sizes`: h-8/10/12/16, gap, px, text size, icon size. */
enum class LgButtonSize(val height: Dp, val gap: Dp, val padH: Dp, val text: TextUnit, val icon: Dp) {
    Sm(32.dp, 6.dp, 16.dp, 13.sp, 14.dp),
    Md(40.dp, 8.dp, 20.dp, 14.sp, 16.dp),
    Lg(48.dp, 8.dp, 24.dp, 15.sp, 18.dp),
    Xl(64.dp, 10.dp, 32.dp, 18.sp, 20.dp),
}

enum class LgIconPosition { Start, End }

/** `text-neutral-900` and `text-white`: the text colours of the clear fallback and of `data-glass-tone`. */
val LgNeutral900 = Color(0xFF171717)

/** The text colour a clear glass takes (data-[glass-tone=dark]:text-white data-[glass-tone=light]:text-neutral-900). */
fun LgGlass.toneColor(): Color = if (isDark()) Color.White else LgNeutral900

/** Provided by components so nested content (icons) takes the glass's text colour. */
val LocalLgGlass = compositionLocalOf<LgGlass?> { null }

/**
 * glass-button.tsx GlassButton: a button made of liquid glass. Clear glass bends what is behind it; tinted glass is [fill].
 * It swells under a pointer, grows when pressed (press physics: SPRINGS.press 16/0.6, hover 17/0.42 and 12/0.34), is lit where
 * it is pressed (GLOW + LIGHT) and a held pointer pulls it after itself like gel (PULL).
 */
@Composable
fun GlassButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    material: LgMaterial = LgMaterial.Clear,
    size: LgButtonSize = LgButtonSize.Md,
    icon: (@Composable () -> Unit)? = null,
    iconPosition: LgIconPosition = LgIconPosition.End,
    tint: Float? = null,
    pull: Boolean = true,
    enabled: Boolean = true,
    /** Tinted glass: the host's `bg-*` colour. */
    fill: Color = Color(0xFF3291FF),
    /** Text colour; default: the clear glass's tone, or white on tinted. */
    contentColor: Color? = null,
    optics: LgOptics? = null,
    pulse: Any? = null,
    tempo: LgTempo = LgTempo.Default,
    content: @Composable RowScope.() -> Unit,
) {
    val g = remember { LgGlass() }
    val root = LocalLgRoot.current
    if (root != null) g.surface = root.surface
    g.material = material; g.optics = optics; g.tint = tint ?: 0.6f
    val color = contentColor ?: if (material == LgMaterial.Clear) (if (root != null) g.toneColor() else if (g.surface.luminance3() <= 0.5f) Color.White else LgNeutral900) else Color.White
    val interaction = remember { MutableInteractionSource() }
    CompositionLocalProvider(LocalContentColor provides color, LocalLgGlass provides g) {
        Row(
            modifier
                .alpha(if (enabled) 1f else 0.4f)
                .height(size.height)
                .liquidGlass(material = material, tint = tint ?: 0.6f, fill = fill, optics = optics, pull = pull, enabled = enabled, pulse = pulse, state = g)
                .clickable(interaction, null, enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = size.padH),
            horizontalArrangement = Arrangement.spacedBy(size.gap, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null && iconPosition == LgIconPosition.Start) Box(Modifier.size(size.icon)) { icon() }
            ProvideLgText(size.text) { content() }
            if (icon != null && iconPosition == LgIconPosition.End) Box(Modifier.size(size.icon)) { icon() }
        }
    }
}

/** A text-only GlassButton whose label changes letter by letter (GlassSwap). */
@Composable
fun GlassButton(
    label: String, onClick: () -> Unit, modifier: Modifier = Modifier, material: LgMaterial = LgMaterial.Clear, size: LgButtonSize = LgButtonSize.Md,
    icon: (@Composable () -> Unit)? = null, iconPosition: LgIconPosition = LgIconPosition.End, tint: Float? = null, pull: Boolean = true,
    enabled: Boolean = true, fill: Color = Color(0xFF3291FF), contentColor: Color? = null, optics: LgOptics? = null, pulse: Any? = null, tempo: LgTempo = LgTempo.Default,
) = GlassButton(onClick, modifier, material, size, icon, iconPosition, tint, pull, enabled, fill, contentColor, optics, pulse, tempo) {
    GlassSwapText(label, TextStyle(fontSize = size.text, fontWeight = FontWeight.SemiBold), tempo = tempo)
}

@Composable
private fun ProvideLgText(size: TextUnit, content: @Composable () -> Unit) {
    androidx.compose.material3.ProvideTextStyle(TextStyle(fontSize = size, fontWeight = FontWeight.SemiBold), content)
}

private fun Color.luminance3() = 0.2126f * red + 0.7152f * green + 0.0722f * blue

// ===================================================================================================== GlassButtonGroup

enum class LgGroupSize(val item: Dp, val pad: Dp, val corner: Dp, val rule: Dp, val itemPadH: Dp, val gap: Dp, val text: TextUnit, val icon: Dp) {
    Sm(28.dp, 2.dp, 16.dp, 14.dp, 12.dp, 6.dp, 13.sp, 14.dp),
    Md(32.dp, 4.dp, 20.dp, 16.dp, 14.dp, 8.dp, 14.sp, 16.dp),
    Lg(40.dp, 4.dp, 24.dp, 20.dp, 18.dp, 8.dp, 15.sp, 18.dp),
}

@Stable
internal class GroupCtx(val size: LgGroupSize, val vertical: Boolean)
internal val LocalGroup = compositionLocalOf { GroupCtx(LgGroupSize.Md, false) }

/** glass-button-group.tsx STACKED: a stack is several items tall, its shadow comes back to about one item's. */
private val STACKED = LgOptics(shadowOffset = 0.35f, shadowSoftness = 0.35f)

/**
 * glass-button-group.tsx GlassButtonGroup: related actions in ONE body of glass; point at any of them and the whole body
 * swells, press one and it grows. Default material is tinted white (or [fill]); `Clear` bends the page. A group of groups
 * ([nested] = true) is only a row with 8 dp between the bodies: each inner group is its own glass, and bodies that come within
 * the bridge's reach melt into each other (COHESION).
 */
@Composable
fun GlassButtonGroup(
    modifier: Modifier = Modifier,
    vertical: Boolean = false,
    size: LgGroupSize = LgGroupSize.Md,
    material: LgMaterial = LgMaterial.Tinted,
    tint: Float? = null,
    fill: Color = Color.White,
    contentColor: Color? = null,
    nested: Boolean = false,
    content: @Composable () -> Unit,
) {
    if (nested) {
        if (vertical) Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.Start) { content() }
        else Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { content() }
        return
    }
    val g = remember { LgGlass() }
    val root = LocalLgRoot.current
    if (root != null) g.surface = root.surface
    g.material = material; g.tint = tint ?: 0.6f
    val shape = if (vertical) RoundedCornerShape(size.corner) else RoundedCornerShape(percent = 50)
    val color = contentColor ?: if (material == LgMaterial.Clear) g.toneColor() else LgNeutral900
    val body = Modifier
        .liquidGlass(shape = shape, material = material, tint = tint ?: 0.6f, fill = fill, optics = if (vertical) STACKED else null, state = g)
        .padding(size.pad)
    CompositionLocalProvider(LocalContentColor provides color, LocalGroup provides GroupCtx(size, vertical), LocalLgGlass provides g) {
        if (vertical) Column(modifier.then(body).width(IntrinsicSize.Max), horizontalAlignment = Alignment.CenterHorizontally) { content() }
        else Row(modifier.then(body), verticalAlignment = Alignment.CenterVertically) { content() }
    }
}

/** One action of the group: a plain button that lies in the group's glass (no fill of its own: the glass answers for all). */
@Composable
fun GlassButtonGroupItem(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) {
    val grp = LocalGroup.current
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier
            .alpha(if (enabled) 1f else 0.4f)
            .height(grp.size.item)
            .defaultMinSize(minWidth = grp.size.item)
            .clickable(interaction, null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = grp.size.itemPadH),
        horizontalArrangement = Arrangement.spacedBy(grp.size.gap, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) { ProvideLgText(grp.size.text, content) }
}

/** A hairline between two items: `bg-current opacity-20`, turning with the group. */
@Composable
fun GlassButtonGroupSeparator(modifier: Modifier = Modifier) {
    val grp = LocalGroup.current
    val c = LocalContentColor.current.copy(alpha = 0.2f)
    if (grp.vertical) Box(modifier.padding(horizontal = 10.dp, vertical = 2.dp).fillMaxWidth().height(1.dp).drawBehind { drawRect(c) })
    else Box(modifier.padding(horizontal = 2.dp).height(grp.size.rule).width(1.dp).drawBehind { drawRect(c) })
}

private fun Modifier.fillMaxWidth(): Modifier = this.then(Modifier.fillMaxWidth())

/** Text that is not a button: a unit, a count, a label for the items next to it (font-medium opacity-70). */
@Composable
fun GlassButtonGroupText(text: String, modifier: Modifier = Modifier) {
    val grp = LocalGroup.current
    Row(modifier.height(grp.size.item).defaultMinSize(minWidth = grp.size.item).padding(horizontal = grp.size.itemPadH).alpha(0.7f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        Text(text, fontSize = grp.size.text, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

// ===================================================================================================== GlassCard

/** glass-card.tsx CARD_OPTICS / DARK / TINT / BLUR / SHADOW. */
object LgCard {
    const val TINT = 0.85f
    const val BLUR = 3f
    val DARK_TINT_COLOR = Color(0xFF282828)
    const val DARK_TINT = 0.62f
    /** The card's own glass: radial rim 6.5% of the viewport (bendDepth 0.7, bendCurve 12), 3 px frost, saturation 1.5, no colour split, no light. */
    val OPTICS = LgOptics(
        bendMode = LgBendMode.Radial,
        borderColor = Color.Black, borderAlpha = 0f, borderWidth = 0.95f,
        outlineColor = Color.Black, outlineAlpha = 0f, outlineWidth = 0.1f,
        frostMix = 1f, frostEdge = 1f, saturation = 1.5f, refraction = 1f, bendDepth = 0.7f, bendCurve = 12f,
        dispersion = 0f, magnify = 0f, light = 0f, cursorLight = false, shadow = 0f,
    )
    fun optics(tint: Float?, extra: LgOptics?): LgOptics {
        val e = extra
        // Yours over the card's own; dark glass has its own tint, line and outline (a tint, line or outline of yours applies to it too).
        val base = OPTICS
        return base.copy(
            tintColor = e?.tintColor, borderColor = e?.borderColor ?: base.borderColor, borderAlpha = e?.borderAlpha ?: base.borderAlpha, borderWidth = e?.borderWidth ?: base.borderWidth,
            outlineColor = e?.outlineColor ?: base.outlineColor, outlineAlpha = e?.outlineAlpha ?: base.outlineAlpha, outlineWidth = e?.outlineWidth ?: base.outlineWidth,
            frostMix = e?.frostMix ?: base.frostMix, saturation = e?.saturation ?: base.saturation, refraction = e?.refraction ?: base.refraction,
            dark = LgDark(
                tintColor = DARK_TINT_COLOR, tint = tint ?: DARK_TINT,
                borderColor = e?.borderColor ?: Color.White, borderAlpha = e?.borderAlpha ?: 0.45f,
                outlineColor = e?.outlineColor ?: Color.Black, outlineAlpha = e?.outlineAlpha ?: 0.17f,
            ),
        )
    }
}

/**
 * glass-card.tsx GlassCard: your content sits on a face that frosts and tints whatever lies behind the card (blur 3 px,
 * tint 0.85 of white on a light page, 0.62 of #282828 on a dark one), its rim pulls the picture towards the centre by 6.5% of
 * the viewport. It stays still under the pointer. The drop shadow is two soft layers under the card (CSS SHADOW).
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    material: LgMaterial = LgMaterial.Clear,
    tint: Float? = null,
    blur: Dp = LgCard.BLUR.dp,
    live: Boolean = false,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(28.dp),
    fill: Color = Color.White,
    contentColor: Color? = null,
    optics: LgOptics? = null,
    content: @Composable () -> Unit,
) {
    val g = remember { LgGlass() }
    val root = LocalLgRoot.current
    if (root != null) g.surface = root.surface
    val darkPage = g.surface.luminance3() <= 0.5f
    g.material = material
    val glassOptics = LgCard.optics(tint, optics)
    g.optics = glassOptics; g.tint = tint ?: if (darkPage) LgCard.DARK_TINT else LgCard.TINT
    val color = contentColor ?: if (material == LgMaterial.Clear) g.toneColor() else Color.White
    val fb = if (material == LgMaterial.Clear) LgFallback.card(tint ?: if (darkPage) LgCard.DARK_TINT else LgCard.TINT, darkPage) else LgFallback.tinted(fill)
    // The drop shadow, under the glass: an outer box-shadow never paints inside its own box.
    val shadow = Modifier.drawWithCache {
        val d = density
        val outline = shape.createOutline(size, layoutDirection, this)
        val path = lgOutlinePath(outline)
        val paint1 = android.graphics.Paint().apply { isAntiAlias = true; setColor(android.graphics.Color.argb(20, 0, 0, 0)); maskFilter = android.graphics.BlurMaskFilter(18f * d, android.graphics.BlurMaskFilter.Blur.NORMAL) }
        val paint2 = android.graphics.Paint().apply { isAntiAlias = true; setColor(android.graphics.Color.argb(20, 0, 0, 0)); maskFilter = android.graphics.BlurMaskFilter(27.95f * d, android.graphics.BlurMaskFilter.Blur.NORMAL) }
        onDrawBehind {
            // 0 16.5px 36px rgba(0,0,0,.08), 0 26.4px 55.9px rgba(0,0,0,.08); a CSS blur radius B is a gaussian of B/2.
            clipPath(path, ClipOp.Difference) {
                drawIntoCanvas { c ->
                    c.nativeCanvas.save(); c.nativeCanvas.translate(0f, 16.5f * d); c.nativeCanvas.drawPath(path.asAndroidPath(), paint1); c.nativeCanvas.restore()
                    c.nativeCanvas.save(); c.nativeCanvas.translate(0f, 26.4f * d); c.nativeCanvas.drawPath(path.asAndroidPath(), paint2); c.nativeCanvas.restore()
                }
            }
        }
    }
    CompositionLocalProvider(LocalContentColor provides color, LocalLgGlass provides g) {
        Box(modifier.then(shadow).liquidGlass(shape = shape, material = material, tint = tint ?: g.tint, blur = blur, optics = glassOptics, fill = fill, live = live, swell = false, pull = false, fallback = fb, state = g)) { content() }
    }
}

// ===================================================================================================== GlassBadge

/**
 * glass-badge.tsx GlassBadge: a small tinted glass drop (22 x 64 dp) with text flowing through it ("New ▪ New ▪ ...").
 * The text is drawn beneath the glass (the `underlay`), so the rim bends the letters as they pass; what sits behind the
 * badge shows through, softly blurred. [boosted] (the kit's "hover the positioned parent") speeds the flow up. Reduced
 * motion: still, centred text. Without the glass: a flowing marquee over the blue pill (the CSS fallback).
 */
@Composable
fun GlassBadge(
    text: String,
    modifier: Modifier = Modifier,
    dotColor: Color? = null,
    /** Loops per second at rest. */
    speed: Float = 0.4f,
    /** Opacity of the tint over the backdrop (0-1). */
    tint: Float = 0.82f,
    paint: Color = Color(0xFF3291FF),
    ink: Color = Color.White,
    boosted: Boolean = false,
) {
    val g = remember { LgGlass() }
    val root = LocalLgRoot.current
    if (root != null) g.surface = root.surface
    val d = LocalDensity.current.density
    val state = remember { BadgeState() }
    state.boosted = boosted
    val dot = dotColor ?: ink
    val textPaint = remember { android.graphics.Paint().apply { isAntiAlias = true; typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, 600, false); textAlign = android.graphics.Paint.Align.LEFT; letterSpacing = -0.01f } }
    textPaint.textSize = 12f * d
    g.lensOverride = { gl, m -> badgeLens(gl, m, tint) }
    g.extraStep = { dt, still ->
        state.still = still
        if (still || !state.visible) false
        else { state.rate += ((if (state.boosted) HOVER_SPEED else 1f) - state.rate) * min(1f, dt * HOVER_ACCEL); state.offset += dt * speed * state.rate; true }
    }
    g.material = LgMaterial.Clear
    // glass-badge.tsx: "what sits behind the badge, painted at a quarter resolution: a cheap blur" -> a 3 dp gaussian on the backdrop.
    val underlay: androidx.compose.ui.graphics.drawscope.DrawScope.(LgGlass) -> Unit = { gl ->
        // Origin = the host's top-left (px). The canvas is the host plus padX 6, padTop 8, padBottom round(h * .9 + 6) dp.
        val h = gl.h; val w = gl.w
        val padBottom = (h * 0.9f + 6f).roundToInt().toFloat()
        drawRect(paint.copy(alpha = tint), androidx.compose.ui.geometry.Offset(-BADGE_PAD_X * d, -BADGE_PAD_TOP * d), androidx.compose.ui.geometry.Size((w + 2 * BADGE_PAD_X) * d, (h + BADGE_PAD_TOP + padBottom) * d))
        drawIntoCanvas { c -> drawBadgeText(c.nativeCanvas, text, textPaint, ink, dot, state, w, h, d) }
    }
    // The CSS fallback: a marquee over the blue pill under a mask that fades both ends (18%); reduced motion: centred text.
    val fallback = LgFallback(paint, null) { gl ->
        val h = gl.h; val w = gl.w
        val o = gl.outline
        val flow = {
            drawIntoCanvas { c -> drawBadgeText(c.nativeCanvas, text, textPaint, ink, dot, state, w, h, d) }
            val fade = w * 0.18f * d
            drawRect(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(paint, paint.copy(alpha = 0f)), 0f, fade), size = androidx.compose.ui.geometry.Size(fade, h * d))
            drawRect(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(paint.copy(alpha = 0f), paint), w * d - fade, w * d), androidx.compose.ui.geometry.Offset(w * d - fade, 0f), androidx.compose.ui.geometry.Size(fade, h * d))
        }
        if (o != null) { val path = lgOutlinePath(o); clipPath(path) { flow() } } else flow()
    }
    Box(
        modifier.size(width = 64.dp, height = 22.dp).semantics { contentDescription = text }
            .liquidGlass(
                material = LgMaterial.Clear, tint = 0f, backdropBlur = 3.dp, swell = false, pull = false, fallback = fallback, underlay = underlay, state = g,
            ),
    )
}

private const val OPTION_UNITS = 80f
private const val OPTICS_K = (OPTION_UNITS * 1.35f) / 120f
private const val HOVER_SPEED = 3.5f
private const val HOVER_ACCEL = 1.6f
private const val BADGE_PAD_X = 6f
private const val BADGE_PAD_TOP = 8f

private class BadgeState { var offset = 0f; var rate = 1f; var boosted = false; var still = false; var visible = true }

/** glass-badge.tsx lens(): its own lens, unit = h / 80. */
private fun badgeLens(g: LgGlass, m: LgLens, tint: Float): Boolean {
    val w = g.w; val h = g.h
    val padBottom = (h * 0.9f + 6f).roundToInt().toFloat()
    m.left = -BADGE_PAD_X; m.top = -BADGE_PAD_TOP; m.width = w + 2f * BADGE_PAD_X; m.height = h + BADGE_PAD_TOP + padBottom
    m.unit = h / OPTION_UNITS
    m.cx = BADGE_PAD_X + w / 2f; m.cy = BADGE_PAD_TOP + h / 2f
    m.hx = w / 2f; m.hy = h / 2f; m.radius = 999f; m.bodyX = 0f
    m.bevel = OPTION_UNITS * 0.42f
    m.shadow = 0.1f; m.shadowSoftness = 30f * OPTICS_K; m.shadowOffset = 12f * OPTICS_K
    m.strength = 1f
    // color: surface (the tinted look is painted beneath, in the underlay)
    for (i in 0 until 3) { m.surface[i] = when (i) { 0 -> g.surface.red; 1 -> g.surface.green; else -> g.surface.blue }; m.color[i] = m.surface[i] }
    m.edgeClear = 0f
    m.refractionOn = true
    m.refract = 22f * OPTICS_K; m.magnify = 0.1f; m.dispersion = 0.12f; m.blurCenter = 0f; m.blurEdge = 2.2f; m.frost = 0f
    m.cursorLight = true
    // What the rim of a clear badge mirrors: the page around it. A badge in its own colour (tint above a clear button's 0.6) mirrors nothing.
    if (tint <= 0.6f) { m.reflectionOn = true; m.reflectionHeight = h }
    return g.finishLens(m, h)
}

private fun drawBadgeText(c: android.graphics.Canvas, text: String, p: android.graphics.Paint, ink: Color, dot: Color, st: BadgeState, w: Float, h: Float, d: Float) {
    val mid = (h / 2f + 0.5f) * d
    p.color = ink.toArgb()
    if (st.still) {
        p.textAlign = android.graphics.Paint.Align.CENTER
        c.drawText(text, w / 2f * d, mid - (p.ascent() + p.descent()) / 2f, p)
        p.textAlign = android.graphics.Paint.Align.LEFT
        return
    }
    val tw = p.measureText(text) / d + 12f
    var x = -((st.offset % 1f) * tw) - tw
    val dotPaint = android.graphics.Paint().apply { color = dot.toArgb() }
    while (x < w + tw) {
        c.drawText(text, (x + 6f) * d, mid - (p.ascent() + p.descent()) / 2f, p)
        c.drawRect((x - 2f) * d, (h / 2f - 1.5f) * d, (x + 2f) * d, (h / 2f + 2.5f) * d, dotPaint)
        x += tw
    }
}


/** An Outline as a Path (Outline.Rounded / Rectangle / Generic). */
internal fun lgOutlinePath(o: Outline): Path = when (o) {
    is Outline.Rounded -> Path().apply { addRoundRect(o.roundRect) }
    is Outline.Rectangle -> Path().apply { addRect(o.rect) }
    is Outline.Generic -> o.path
}
