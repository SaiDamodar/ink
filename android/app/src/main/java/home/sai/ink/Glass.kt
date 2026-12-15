package home.sai.ink

import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.PopupProperties
import home.sai.ink.lg.LgAlign
import home.sai.ink.lg.LgButtonSize
import home.sai.ink.lg.LgFallback
import home.sai.ink.lg.LgMaterial
import home.sai.ink.lg.LgOverlay
import home.sai.ink.lg.LgShadow
import home.sai.ink.lg.LgSide
import home.sai.ink.lg.LgTabOption
import home.sai.ink.lg.LgTabsSize
import home.sai.ink.lg.LgToast
import home.sai.ink.lg.LgToastAction
import home.sai.ink.lg.LgToaster
import home.sai.ink.lg.LgActionSize
import home.sai.ink.lg.LgSlideSize
import home.sai.ink.lg.LgSelectOption
import home.sai.ink.lg.LgSelect
import home.sai.ink.lg.LiquidGlassRoot
import home.sai.ink.lg.LocalLgInSource
import home.sai.ink.lg.LocalLgOverlay
import home.sai.ink.lg.LocalLgRoot
import home.sai.ink.lg.lgSurfaceGlass
import home.sai.ink.lg.liquidGlass
import home.sai.ink.lg.GlassButton as LgGlassButton
import home.sai.ink.lg.GlassSwitch as LgGlassSwitch
import home.sai.ink.lg.GlassCheckbox as LgGlassCheckbox
import home.sai.ink.lg.GlassRangeSlider as LgGlassRangeSlider
import home.sai.ink.lg.GlassTabs as LgGlassTabs
import home.sai.ink.lg.GlassActionButton as LgGlassActionButton
import home.sai.ink.lg.GlassSlideToConfirm as LgGlassSlideToConfirm

/**
 * Ink's glass language, re-pointed (2.0.4) at the native Liquid Glass port in `lg/` (docs/LIQUID_GLASS_PORT*.md).
 *
 * Every screen with Compose content to bend is one [InkGlassScreen] (= one `LiquidGlassRoot`, one capture): its scrolling
 * content goes in a `LiquidGlassSource`, chrome drawn after it is real lg glass (`liquidGlass` / `lgSurfaceGlass` / lg
 * components). The whole app also sits in one [InkGlassApp] root that has no source: it only hosts the in-window overlays
 * (`LgOverlayHost`) of the editor, whose canvas is an AndroidView with nothing to capture; glass there draws the kit's
 * fallback (tint + rim + highlight). Glass inside a source (grid tiles, settings rows) is the static fallback too, so a
 * hundred tiles never run a shader.
 *
 * AlertDialog / Dialog / DropdownMenu / ModalBottomSheet / Switch / Checkbox / Slider / buttons / chips below SHADOW the
 * Material3 / ui.window ones (same package beats a star import), so every call site gets the lg version; the dialogs,
 * menus and sheets are LgOverlay entries (in-window, they refract the screen) wherever an overlay host exists, and fall
 * back to the platform window only where none does.
 */
object GlassStyle {
    const val BLUR_ALPHA = 0.60f      // tint over a blurred backdrop
    const val TINT_ALPHA = 0.86f      // tint with nothing blurred behind (over the canvas, popups): keeps text >= 4.5:1
    const val POPUP_ALPHA = 0.94f     // dialogs / menus / sheets sit over a scrim or a popup window
    val Blur = 22.dp
    val Dialog = 28.dp
    val Menu = 16.dp
    val Tile = 20.dp          // GlassCard: home note / folder tiles, settings panels
}

// Rim brushes are built once (Offset.Infinite resolves against each shape's size at draw time), so grid tiles never allocate while scrolling.
private val RimWeak = Brush.linearGradient(listOf(Color.White.copy(alpha = 0.22f), Color.White.copy(alpha = 0.10f), Color.White.copy(alpha = 0.04f)), start = Offset.Zero, end = Offset.Infinite)
private val RimStrong = Brush.linearGradient(listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.10f), Color.White.copy(alpha = 0.04f)), start = Offset.Zero, end = Offset.Infinite)
private fun rimBrush(strong: Boolean) = if (strong) RimStrong else RimWeak

/** The 1 dp gradient rim shared by every fallback glass surface (white 22% top-left to 4% bottom-right). */
fun Modifier.glassRim(shape: Shape, strong: Boolean = false): Modifier = border(1.dp, rimBrush(strong), shape)

/** Haze is gone (2.0.4): this token only keeps the old `haze` parameters compiling. The lg capture replaces it. */
@Stable class HazeState
@Composable fun rememberHazeState(): HazeState = remember { HazeState() }

/** True inside an [InkGlassScreen] (its chrome and its overlays): there is a capture to bend. */
val LocalGlassLive = compositionLocalOf { false }
/** True inside a glass body that already refracts (bar children): they stay plain tint + rim so lenses never stack. */
val LocalGlassNested = compositionLocalOf { false }

/** Real lg glass can run here: a screen root with a source, not inside that source, RuntimeShader available. */
@Composable
fun glassLive(): Boolean = LocalGlassLive.current && !LocalLgInSource.current && LocalLgRoot.current != null && Build.VERSION.SDK_INT >= 33

/** One screen = one LiquidGlassRoot (one capture per frame). Put the content in a `LiquidGlassSource`, the chrome after it. */
@Composable
fun InkGlassScreen(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val surface = MaterialTheme.colorScheme.surface
    CompositionLocalProvider(LocalGlassLive provides true, LocalGlassNested provides false) { LiquidGlassRoot(modifier, surface = surface, content = content) }
}

/**
 * The app-wide root: no source of its own, only the overlay host for every dialog/menu/sheet/toast outside a screen root.
 * Those overlays bend the [InkGlassScreen] showing (home, folder, search, settings: its capture, `lendScreens`); with none
 * (editor canvas, lock screen: nothing to capture) they draw the tinted fallback.
 */
@Composable
fun InkGlassApp(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val surface = MaterialTheme.colorScheme.surface
    CompositionLocalProvider(LocalGlassLive provides false) {
        LiquidGlassRoot(modifier, surface = surface, lendScreens = true, overlayLocals = AppOverlayLocals, content = content)
    }
}

private val AppOverlayLocals: @Composable (Boolean, @Composable () -> Unit) -> Unit = { lent, c ->
    CompositionLocalProvider(LocalGlassLive provides lent, LocalGlassNested provides false, content = c)
}

private val FallbackLine = Color.White.copy(alpha = 0.15f)

/**
 * Glass surface. In a live screen it is the kit's clear glass (`liquidGlass`, still: no swell/pull) bending the capture; elsewhere
 * (editor, inside a source, API < 33) the fallback: translucent [tint] + rim + highlight. [haze]/[blur] are kept for call sites.
 */
@Composable
fun Modifier.glass(shape: Shape, haze: HazeState? = null, tint: Color = MaterialTheme.colorScheme.surface, alpha: Float? = null, blur: Dp = GlassStyle.Blur): Modifier {
    val a = alpha ?: if (haze != null) GlassStyle.BLUR_ALPHA else GlassStyle.TINT_ALPHA
    if (glassLive() && !LocalGlassNested.current)
        return liquidGlass(shape, LgMaterial.Clear, tint = a.coerceIn(0.12f, 0.9f), swell = false, pull = false, fallback = LgFallback(tint.copy(alpha = a), FallbackLine))
    return clip(shape).background(tint.copy(alpha = a)).glassHighlight().glassRim(shape)
}

/** A glass control (button, lens pill): lg button glass (swell, press glow) in a live screen, else [fill] + rim. */
@Composable
fun Modifier.glassControl(shape: Shape, fill: Color, strong: Boolean = false, allowLens: Boolean = true): Modifier {
    if (glassLive() && !LocalGlassNested.current) return if (allowLens) liquidGlass(shape, LgMaterial.Clear, tint = if (strong) 0.75f else 0.6f, pull = false)
        else liquidGlass(shape, LgMaterial.Tinted, fill = fill, pull = false)
    return clip(shape).background(fill).glassRim(shape, strong)
}

/** The kit's surface glass (dialogs, menus, sheets, popovers: frost 10.25, tint .6, surface optics, layered shadow); fallback = tinted pane. */
@Composable
fun Modifier.glassSurface(shape: Shape, shadow: LgShadow = LgShadow.Dialog): Modifier {
    if (glassLive()) return lgSurfaceGlass(shape, shadow = shadow)
    return shadow(12.dp, shape, clip = false).glass(shape, tint = MaterialTheme.colorScheme.surfaceContainerHigh, alpha = GlassStyle.POPUP_ALPHA)
}

/** Soft inner top highlight: a white wash on the upper ~45%. The brush is cached per size (drawWithCache), not rebuilt per frame. */
fun Modifier.glassHighlight(a: Float = 0.10f): Modifier = drawWithCache {
    val b = Brush.verticalGradient(listOf(Color.White.copy(alpha = a), Color.Transparent), startY = 0f, endY = size.height * 0.45f)
    onDrawBehind { drawRect(b) }
}

/** Grid-tile glass: the lg card's static fallback (glass-card.tsx dark: #282828 at .85, white/45 line). No shader, no allocation per tile. */
fun Modifier.glassTile(shape: Shape, selected: Boolean = false): Modifier =
    clip(shape).background(if (selected) TileSelected else TileFill).border(if (selected) 1.5.dp else 0.95.dp, if (selected) TileLineOn else TileLine, shape)

private val TileFill = Color(0xFF282828).copy(alpha = 0.85f)
private val TileSelected = Color(0xFF3A3A3A).copy(alpha = 0.92f)
private val TileLine = Color.White.copy(alpha = 0.20f)
private val TileLineOn = Color.White.copy(alpha = 0.70f)


// ---------------------------------------------------------------------------------------------------- dialogs

/** Shadows ui.window.Dialog: an LgOverlay entry (dim + content rising 0.94 -> 1) in the nearest root; a platform window only without one. */
@Composable
fun Dialog(onDismissRequest: () -> Unit, properties: DialogProperties = DialogProperties(), content: @Composable () -> Unit) {
    if (LocalLgOverlay.current == null) {
        androidx.compose.ui.window.Dialog(onDismissRequest, properties) {
            var shown by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { shown = true }
            val p by animateFloatAsState(if (shown) 1f else 0f, Motion.std(), label = "dlg")
            Box(Modifier.graphicsLayer { val s = 0.94f + 0.06f * p; scaleX = s; scaleY = s; alpha = p }) { content() }
        }
        return
    }
    val dismiss by rememberUpdatedState(onDismissRequest)
    val back: () -> Unit = if (properties.dismissOnBackPress) ({ dismiss() }) else ({})
    LgOverlay(true, onBack = back) {
        var shown by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { shown = true }
        val p by animateFloatAsState(if (shown) 1f else 0f, Motion.std(), label = "dlg")
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = p }.background(Color.Black.copy(alpha = 0.32f))
            .pointerInput(properties.dismissOnClickOutside) { detectTapGestures { if (properties.dismissOnClickOutside) dismiss() } })
        Box(Modifier.fillMaxSize().systemBarsPadding().imePadding(), Alignment.Center) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                Box(Modifier.then(if (properties.usePlatformDefaultWidth) Modifier.padding(horizontal = 24.dp).widthIn(max = 560.dp) else Modifier)
                    .graphicsLayer { val s = 0.94f + 0.06f * p; scaleX = s; scaleY = s; alpha = p }
                    .pointerInput(Unit) { detectTapGestures { } }) { content() }
            }
        }
    }
}

/** Dialog whose card enters 0.94 -> 1 with a fade (Motion.STANDARD): an in-window LgOverlay (see [Dialog]). */
@Composable
fun GlassDialog(onDismissRequest: () -> Unit, properties: DialogProperties = DialogProperties(usePlatformDefaultWidth = false), content: @Composable () -> Unit) =
    Dialog(onDismissRequest, properties, content)

/** The pane every dialog shares: 28 dp, the kit's surface glass (lgSurfaceGlass) in a live screen, else the tinted pane. */
@Composable
fun GlassPane(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(GlassStyle.Dialog)
    CompositionLocalProvider(LocalContentColor provides cs.onSurface) {
        Box(modifier.glassSurface(shape)) { content() }
    }
}

/** Shadows material3.AlertDialog (same parameters the app uses): one glass dialog look everywhere. */
@Composable
fun AlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    properties: DialogProperties = DialogProperties(usePlatformDefaultWidth = false),
) {
    val cs = MaterialTheme.colorScheme
    GlassDialog(onDismissRequest, properties) {
        GlassPane(modifier.widthIn(min = 280.dp, max = 560.dp)) {
            Column(Modifier.padding(24.dp)) {
                if (icon != null) Box(Modifier.align(Alignment.CenterHorizontally).padding(bottom = 12.dp)) { CompositionLocalProvider(LocalContentColor provides cs.secondary, content = icon) }
                if (title != null) Box(Modifier.padding(bottom = 16.dp)) { ProvideTextStyle(MaterialTheme.typography.titleLarge) { title() } }
                if (text != null) Box(Modifier.weight(1f, fill = false)) {
                    CompositionLocalProvider(LocalContentColor provides cs.onSurfaceVariant) { ProvideTextStyle(MaterialTheme.typography.bodyMedium) { text() } }
                }
                Row(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                    dismissButton?.invoke(); CompositionLocalProvider(LocalGlassMain provides true) { confirmButton() }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------------- menus

/**
 * An overlay surface anchored to the layout its caller sits in (like Material's DropdownMenu: the parent of this call). Opens with
 * the kit menu's grow (scale from the anchor edge + fade, spring), closes on a press outside or Back. Lives in the nearest LgOverlayHost.
 */
@Composable
private fun AnchoredOverlay(expanded: Boolean, onDismissRequest: () -> Unit, offset: DpOffset, shape: Shape, content: @Composable () -> Unit) {
    val anchor = remember { FloatArray(4) }
    val p = remember { androidx.compose.animation.core.Animatable(0f) }
    var shown by remember { mutableStateOf(false) }
    val dismiss by rememberUpdatedState(onDismissRequest)
    LaunchedEffect(expanded) {
        if (expanded) { shown = true; p.animateTo(1f, androidx.compose.animation.core.spring(0.78f, 600f)) }
        else { p.animateTo(0f, androidx.compose.animation.core.tween(140)); shown = false }
    }
    if (expanded || shown) Layout({}, Modifier.onGloballyPositioned { c ->
        val b = (c.parentLayoutCoordinates ?: c).boundsInWindow(); anchor[0] = b.left; anchor[1] = b.top; anchor[2] = b.right; anchor[3] = b.bottom
    }) { _, _ -> layout(0, 0) {} }
    val ctl = LocalLgOverlay.current
    val above = remember { booleanArrayOf(false) }
    LgOverlay(shown, onBack = { dismiss() }) {
        Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onPress = { dismiss() }) })
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            Layout({
                Box(Modifier.graphicsLayer {
                    val v = p.value; alpha = v.coerceIn(0f, 1f); val s = 0.85f + 0.15f * v; scaleX = s; scaleY = s
                    transformOrigin = TransformOrigin(0.5f, if (above[0]) 1f else 0f)
                }.glassSurface(shape, LgShadow.Card).pointerInput(Unit) { detectTapGestures { } }) { content() }
            }, Modifier.fillMaxSize()) { ms, c ->
                val m = 8.dp.roundToPx()
                val pl = ms[0].measure(Constraints(maxWidth = (c.maxWidth - 2 * m).coerceAtLeast(0), maxHeight = (c.maxHeight - 2 * m).coerceAtLeast(0)))
                layout(c.maxWidth, c.maxHeight) {
                    val ox = ctl?.winX ?: 0f; val oy = ctl?.winY ?: 0f
                    // the host may be padded (systemBarsPadding): place in this layout's own space, clamped on screen
                    val dx = offset.x.roundToPx(); val dy = offset.y.roundToPx()
                    var x = (anchor[0] - ox).toInt() + dx
                    if (x + pl.width > c.maxWidth - m) x = (anchor[2] - ox).toInt() - pl.width - dx
                    x = x.coerceIn(m, (c.maxWidth - pl.width - m).coerceAtLeast(m))
                    val below = (anchor[3] - oy).toInt() + dy
                    val fitsBelow = below + pl.height <= c.maxHeight - m
                    above[0] = !fitsBelow && (anchor[1] - oy) - pl.height - dy >= m
                    val y = if (above[0]) (anchor[1] - oy).toInt() - pl.height - dy else below.coerceAtMost((c.maxHeight - pl.height - m).coerceAtLeast(m))
                    pl.place(x, y)
                }
            }
        }
    }
}

/** Shadows material3.DropdownMenu: an in-window lg surface menu (16 dp) anchored to its parent; Material's popup window only without an overlay host. */
@Composable
fun DropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    scrollState: androidx.compose.foundation.ScrollState = rememberScrollState(),
    properties: PopupProperties = PopupProperties(focusable = true),
    content: @Composable ColumnScope.() -> Unit,
) {
    if (LocalLgOverlay.current == null) {
        val cs = MaterialTheme.colorScheme
        androidx.compose.material3.DropdownMenu(expanded, onDismissRequest, modifier, offset, scrollState, properties,
            shape = RoundedCornerShape(GlassStyle.Menu), containerColor = cs.surfaceContainerHigh.copy(alpha = GlassStyle.POPUP_ALPHA),
            tonalElevation = 0.dp, shadowElevation = 10.dp, border = BorderStroke(1.dp, rimBrush(false))) { Column(Modifier.padding(horizontal = 6.dp).widthIn(min = 200.dp), content = content) }
        return
    }
    AnchoredOverlay(expanded, onDismissRequest, offset, RoundedCornerShape(GlassStyle.Menu)) {
        Column(modifier.widthIn(min = 200.dp, max = 360.dp).verticalScroll(scrollState).padding(6.dp), content = content)
    }
}

// ---------------------------------------------------------------------------------------------------- sheets

/** Shadows material3.ModalBottomSheet: an in-window lg surface sheet (top-rounded 28 dp) that rises from the bottom; drag the handle down or tap outside to close. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModalBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    if (LocalLgOverlay.current == null) {
        androidx.compose.material3.ModalBottomSheet(onDismissRequest, modifier, sheetState ?: rememberModalBottomSheetState(), shape = shape, containerColor = Color.Transparent,
            tonalElevation = 0.dp, scrimColor = Color.Black.copy(alpha = 0.40f), dragHandle = null, contentWindowInsets = { WindowInsets(0) }) {
            Column(Modifier.fillMaxWidth().glass(shape, tint = cs.surfaceContainerHigh, alpha = GlassStyle.POPUP_ALPHA).navigationBarsPadding()) {
                Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp, bottom = 8.dp).size(36.dp, 4.dp).clip(CircleShape).background(cs.onSurfaceVariant.copy(alpha = 0.45f)))
                content()
            }
        }
        return
    }
    val dismiss by rememberUpdatedState(onDismissRequest)
    LgOverlay(true, onBack = { dismiss() }) {
        val y = remember { androidx.compose.animation.core.Animatable(1f) }   // 1 = off screen, 0 = up
        val drag = remember { androidx.compose.animation.core.Animatable(0f) }
        val scope = rememberCoroutineScope()
        LaunchedEffect(Unit) { y.animateTo(0f, androidx.compose.animation.core.spring(0.86f, 380f)) }
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - y.value }.background(Color.Black.copy(alpha = 0.40f)).pointerInput(Unit) { detectTapGestures { dismiss() } })
        CompositionLocalProvider(LocalContentColor provides cs.onSurface) {
            Column(modifier.align(Alignment.BottomCenter).widthIn(max = 640.dp).fillMaxWidth().statusBarsPadding().padding(top = 48.dp)
                .graphicsLayer { translationY = y.value * size.height + drag.value }
                .glassSurface(shape).pointerInput(Unit) { detectTapGestures { } }.navigationBarsPadding().imePadding()) {
                Box(Modifier.fillMaxWidth().height(28.dp).pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onDragEnd = { scope.launch { if (drag.value > 120.dp.toPx()) dismiss() else drag.animateTo(0f, androidx.compose.animation.core.spring(0.8f, 500f)) } },
                        onDragCancel = { scope.launch { drag.animateTo(0f) } },
                        onVerticalDrag = { c, d -> c.consume(); scope.launch { drag.snapTo((drag.value + d).coerceAtLeast(0f)) } })
                }, Alignment.Center) {
                    Box(Modifier.size(36.dp, 4.dp).clip(CircleShape).background(cs.onSurfaceVariant.copy(alpha = 0.45f)))
                }
                content()
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------------- controls
// Switch / Checkbox / Slider shadow the Material3 ones like AlertDialog does, so every call site gets the lg controls
// (GlassSwitch / GlassCheckbox / GlassRangeSlider, LgShaders.CONTROL). Pref keys are untouched: these only draw state.

private val GlassOn = Color.White.copy(alpha = 0.88f)
private val GlassOff = Color.White.copy(alpha = 0.10f)

/** lg GlassSwitch (Md, 28 dp). A display-only switch (null callback, the row toggles) keeps the old passive pill so taps reach the row. */
@Composable
fun Switch(
    checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, thumbContent: (@Composable () -> Unit)? = null,
    enabled: Boolean = true, colors: SwitchColors = SwitchDefaults.colors(), interactionSource: androidx.compose.foundation.interaction.MutableInteractionSource? = null,
) {
    val view = androidx.compose.ui.platform.LocalView.current
    if (onCheckedChange != null) { LgGlassSwitch(modifier, checked, { Haptics.tick(view); onCheckedChange(it) }, label = "", enabled = enabled); return }
    val p by animateFloatAsState(if (checked) 1f else 0f, Motion.std(), label = "gsw")
    val track = RoundedCornerShape(50)
    Box(modifier.size(44.dp, 26.dp).graphicsLayer { alpha = if (enabled) 1f else 0.4f }.clip(track).background(androidx.compose.ui.graphics.lerp(GlassOff, GlassOn, p)).glassRim(track)) {
        Box(Modifier.align(Alignment.CenterStart).graphicsLayer { translationX = (4.dp + 18.dp * p).toPx() }.size(18.dp).clip(CircleShape)
            .background(Brush.verticalGradient(listOf(Color.White, Color(0xFFBDBDBD)).let { if (checked) listOf(Color(0xFF2A2A2A), Color.Black) else it })))
    }
}

/** lg GlassCheckbox (Md, 22 dp). A display-only checkbox (null callback) keeps the old passive box. */
@Composable
fun Checkbox(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true,
             colors: CheckboxColors = CheckboxDefaults.colors(), interactionSource: androidx.compose.foundation.interaction.MutableInteractionSource? = null) {
    val view = androidx.compose.ui.platform.LocalView.current
    if (onCheckedChange != null) { Box(modifier.minimumInteractiveComponentSize(), Alignment.Center) { LgGlassCheckbox(Modifier, checked, { Haptics.tick(view); onCheckedChange(it) }, label = "", enabled = enabled) }; return }
    val p by animateFloatAsState(if (checked) 1f else 0f, Motion.short(), label = "gcb")
    val shape = RoundedCornerShape(6.dp)
    Box(modifier.minimumInteractiveComponentSize(), Alignment.Center) {
        Box(Modifier.size(20.dp).graphicsLayer { alpha = if (enabled) 1f else 0.4f }.clip(shape).background(androidx.compose.ui.graphics.lerp(GlassOff, GlassOn, p)).glassRim(shape), Alignment.Center) {
            if (p > 0.01f) Icon(painterResource(R.drawable.nw_check), null, Modifier.size(14.dp).graphicsLayer { alpha = p }, tint = Color.Black)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
/** lg GlassRangeSlider (Md). steps -> step size; onValueChangeFinished fires when the finger lifts. The hue bar (transparent track colours) keeps Material's slider. */
@Composable
fun Slider(
    value: Float, onValueChange: (Float) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f, steps: Int = 0, onValueChangeFinished: (() -> Unit)? = null, colors: SliderColors = SliderDefaults.colors(),
) {
    val view = androidx.compose.ui.platform.LocalView.current
    val lo = valueRange.start; val hi = valueRange.endInclusive
    if (colors.activeTrackColor == Color.Transparent) {
        androidx.compose.material3.Slider(value, onValueChange, modifier = modifier, enabled = enabled, valueRange = valueRange, steps = steps, onValueChangeFinished = onValueChangeFinished, colors = colors,
            thumb = { Box(Modifier.size(22.dp).clip(CircleShape).background(Brush.verticalGradient(listOf(Color.White, Color(0xFFBDBDBD)))).border(0.5.dp, Color.Black.copy(alpha = 0.3f), CircleShape)) },
            track = { Spacer(Modifier.fillMaxWidth().height(6.dp)) })
        return
    }
    val step = if (steps > 0) (hi - lo) / (steps + 1) else ((hi - lo) / 1000f).coerceAtLeast(1e-4f)
    var last by remember { mutableIntStateOf(Int.MIN_VALUE) }
    val finished by rememberUpdatedState(onValueChangeFinished)
    Box(modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            var down = false
            while (true) {
                val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Final)
                val pressed = e.changes.any { it.pressed }
                if (down && !pressed) finished?.invoke()
                down = pressed
            }
        }
    }) {
        LgGlassRangeSlider(Modifier.fillMaxWidth(), value.coerceIn(lo, hi), { v ->
            if (steps > 0) { val i = Math.round((v - lo) / step); if (i != last) { last = i; Haptics.tick(view) } }
            onValueChange(v.coerceIn(lo, hi))
        }, min = lo, max = hi, step = step, label = "", showValue = false)
    }
}

/** Compact single-line glass text field (48 dp): frosted fill + hairline rim, error turns the rim red. */
@Composable
fun GlassField(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, error: Boolean = false, placeholder: String = "", onDone: (() -> Unit)? = null, focus: Boolean = false) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    val fr = remember { androidx.compose.ui.focus.FocusRequester() }
    if (focus) LaunchedEffect(Unit) { fr.requestFocus() }
    androidx.compose.foundation.text.BasicTextField(value, onChange, modifier.focusRequester(fr).heightIn(min = 48.dp).glass(shape, tint = Color.White, alpha = 0.07f)
        .border(1.dp, if (error) cs.error else Color.White.copy(alpha = 0.16f), shape),
        singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = cs.onSurface), cursorBrush = androidx.compose.ui.graphics.SolidColor(cs.onSurface),
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { onDone?.invoke() }),
        decorationBox = { inner -> Box(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), Alignment.CenterStart) {
            if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, color = cs.onSurfaceVariant); inner() } })
}

/** Small input dialog (rename / new note / new folder / password): <= 400 dp, wraps content, buttons right under the field. */
@Composable
fun CompactDialog(title: String, onDismiss: () -> Unit, confirm: @Composable () -> Unit, dismiss: @Composable () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    GlassDialog(onDismiss) {
        GlassPane(Modifier.widthIn(max = 400.dp).fillMaxWidth(0.92f)) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2)
                Spacer(Modifier.height(12.dp))
                body()
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) { dismiss(); CompositionLocalProvider(LocalGlassMain provides true) { confirm() } }
            }
        }
    }
}

/** One row of a glass popup menu: 20 dp icon, title, optional muted one-line subtitle. */
@Composable
fun GlassMenuRow(icon: Int, title: String, subtitle: String? = null, checked: Boolean = false, onClick: () -> Unit) {
    val view = androidx.compose.ui.platform.LocalView.current
    val src = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Row(Modifier.fillMaxWidth().heightIn(min = if (subtitle != null) 48.dp else 40.dp).pressScale(src, 0.97f).clip(RoundedCornerShape(12.dp))
        .clickable(src, androidx.compose.material3.ripple()) { Haptics.tick(view); onClick() }.padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != 0) { Icon(painterResource(icon), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurface); Spacer(Modifier.width(12.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        if (checked) Icon(painterResource(R.drawable.nw_check), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurface)
    }
}

/** Popup anchored to a corner of the screen root (an LgOverlay entry: lg surface glass over the real content). Scales + fades from [origin];
 *  a press outside closes it; back closes it. Without an overlay host it draws in place in the enclosing Box. */
@Composable
fun BoxScope.GlassPopupOverlay(visible: Boolean, onDismiss: () -> Unit, haze: HazeState?, align: Alignment, padding: PaddingValues, origin: TransformOrigin,
                               width: Dp = 264.dp, content: @Composable ColumnScope.() -> Unit) {
    val dismiss by rememberUpdatedState(onDismiss)
    val body: @Composable BoxScope.() -> Unit = {
        androidx.compose.animation.AnimatedVisibility(visible, Modifier.fillMaxSize(), enter = androidx.compose.animation.fadeIn(Motion.short()), exit = androidx.compose.animation.fadeOut(Motion.short())) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onPress = { dismiss() }) })
        }
        androidx.compose.animation.AnimatedVisibility(visible, Modifier.align(align).padding(padding),
            enter = androidx.compose.animation.scaleIn(Motion.std(), 0.6f, origin) + androidx.compose.animation.fadeIn(Motion.short()),
            exit = androidx.compose.animation.scaleOut(Motion.short(), 0.6f, origin) + androidx.compose.animation.fadeOut(Motion.short())) {
            val shape = RoundedCornerShape(GlassStyle.Dialog - 8.dp)
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                Column(Modifier.width(width).glassSurface(shape, LgShadow.Card).pointerInput(Unit) { detectTapGestures { } }.padding(6.dp), content = content)
            }
        }
    }
    if (LocalLgOverlay.current == null) { androidx.activity.compose.BackHandler(visible) { dismiss() }; body(); return }
    // kept in the host a little after closing so the exit animation plays
    var keep by remember { mutableStateOf(false) }
    LaunchedEffect(visible) { if (visible) keep = true else { delay(220); keep = false } }
    LgOverlay(visible || keep, onBack = if (visible) ({ dismiss() }) else null) { body() }
}

// ================================================================================================ the kit, natively
// The Liquid Glass UI kit (React/WebGL) can't run in a native app, so each of its components is reproduced here: same sizes (row heights
// 32 / 40 / 48 dp, one size per row), same spacing (>= 8 dp between separate glass controls; closer = one GlassButtonGroup), same verbs.
// Glass = tint + hairline rim + top highlight (+ Haze blur where a HazeState is given). No gradients, glows or wallpaper colour: pitch black.

enum class GlassSize(val h: Dp, val padH: Dp, val icon: Dp) { Sm(32.dp, 12.dp, 18.dp), Md(40.dp, 16.dp, 20.dp), Lg(48.dp, 20.dp, 22.dp) }

private val FillSoft = Color.White.copy(alpha = 0.10f)
private val FillOn = Color.White.copy(alpha = 0.20f)
private val FillMain = Color.White.copy(alpha = 0.92f)
val LocalGlassSize = compositionLocalOf { GlassSize.Md }
/** True inside the confirming slot of a dialog: a TextButton there is drawn as the solid main action. */
val LocalGlassMain = compositionLocalOf { false }

// ---------------------------------------------------------------------------------------------------- GlassButton / icon button

/** Press: one glass pill. [primary] = solid white main action; [destructive] = red words (only for a destruction the user did not choose). Disabled is disabled, not faded. */
@Composable
fun GlassButton(onClick: () -> Unit, modifier: Modifier = Modifier, primary: Boolean = false, enabled: Boolean = true, size: GlassSize = GlassSize.Md,
                destructive: Boolean = false, contentPadding: PaddingValues? = null, content: @Composable RowScope.() -> Unit) {
    val view = androidx.compose.ui.platform.LocalView.current
    val src = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(50)
    val fg = when { !enabled -> cs.onSurface.copy(alpha = 0.38f); primary -> Color.Black; destructive -> cs.error; else -> cs.onSurface }
    if (glassLive() && !LocalGlassNested.current) {
        LgGlassButton({ Haptics.tick(view); onClick() }, modifier, material = if (primary) LgMaterial.Tinted else LgMaterial.Clear,
            size = when (size) { GlassSize.Sm -> LgButtonSize.Sm; GlassSize.Md -> LgButtonSize.Md; GlassSize.Lg -> LgButtonSize.Lg },
            enabled = enabled, fill = Color.White, contentColor = if (primary) Color.Black else if (destructive) cs.error else cs.onSurface, content = content)
        return
    }
    CompositionLocalProvider(LocalContentColor provides fg) {
        Row(modifier.heightIn(min = size.h).pressScale(src, 0.95f)
            .glassControl(shape, if (primary && enabled) FillMain else if (primary) Color.White.copy(alpha = 0.25f) else FillSoft, allowLens = !primary)
            .clickable(src, androidx.compose.material3.ripple(), enabled = enabled) { Haptics.tick(view); onClick() }.padding(contentPadding ?: PaddingValues(horizontal = size.padH)),
            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) { ProvideTextStyle(MaterialTheme.typography.labelLarge) { content() } }
    }
}

/** Icon-only glass button for toolbars: a round [size].h button; [desc] is its accessibility name. [on] = lit (a mode that is active). */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun GlassIconButton(icon: Int, desc: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: GlassSize = GlassSize.Md, enabled: Boolean = true,
                    primary: Boolean = false, on: Boolean = false, tint: Color? = null, onLongClick: (() -> Unit)? = null) {
    val view = androidx.compose.ui.platform.LocalView.current
    val src = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val cs = MaterialTheme.colorScheme
    Box(modifier.size(size.h).then(if (glassLive()) Modifier else Modifier.pressScale(src, 0.92f)).glassControl(CircleShape, if (primary) FillMain else if (on) FillOn else FillSoft, strong = on, allowLens = !primary)
        .semantics { contentDescription = desc }
        .combinedClickable(src, androidx.compose.material3.ripple(), enabled = enabled, onLongClick = onLongClick?.let { l -> { Haptics.heavy(view); l() } }) { Haptics.tick(view); onClick() },
        Alignment.Center) {
        Icon(painterResource(icon), null, Modifier.size(size.icon), tint = tint ?: if (!enabled) cs.onSurface.copy(alpha = 0.38f) else if (primary) Color.Black else cs.onSurface)
    }
}

// Same-package shadows of the Material buttons: every existing call site gets the glass family. In a dialog's confirming slot a TextButton is the solid main action.
@Composable
fun TextButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape? = null, colors: ButtonColors? = null, elevation: ButtonElevation? = null,
               border: BorderStroke? = null, contentPadding: PaddingValues? = null, interactionSource: androidx.compose.foundation.interaction.MutableInteractionSource? = null,
               content: @Composable RowScope.() -> Unit) = GlassButton(onClick, modifier, primary = LocalGlassMain.current, enabled = enabled, contentPadding = contentPadding?.takeIf { it != ButtonDefaults.TextButtonContentPadding }, content = content)

@Composable
fun Button(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape? = null, colors: ButtonColors? = null, elevation: ButtonElevation? = null,
           border: BorderStroke? = null, contentPadding: PaddingValues? = null, interactionSource: androidx.compose.foundation.interaction.MutableInteractionSource? = null,
           content: @Composable RowScope.() -> Unit) = GlassButton(onClick, modifier, primary = true, enabled = enabled, contentPadding = contentPadding?.takeIf { it != ButtonDefaults.ContentPadding }, content = content)

@Composable
fun FilledTonalButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape? = null, colors: ButtonColors? = null, elevation: ButtonElevation? = null,
                      border: BorderStroke? = null, contentPadding: PaddingValues? = null, interactionSource: androidx.compose.foundation.interaction.MutableInteractionSource? = null,
                      content: @Composable RowScope.() -> Unit) = GlassButton(onClick, modifier, enabled = enabled, contentPadding = contentPadding?.takeIf { it != ButtonDefaults.ContentPadding }, content = content)

@Composable
fun OutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape? = null, colors: ButtonColors? = null, elevation: ButtonElevation? = null,
                   border: BorderStroke? = null, contentPadding: PaddingValues? = null, interactionSource: androidx.compose.foundation.interaction.MutableInteractionSource? = null,
                   content: @Composable RowScope.() -> Unit) = GlassButton(onClick, modifier, enabled = enabled, contentPadding = contentPadding?.takeIf { it != ButtonDefaults.ContentPadding }, content = content)

// ---------------------------------------------------------------------------------------------------- GlassButtonGroup (Share)

/** One body of glass holding 2-5 related actions; its items are plain (never a GlassButton inside). [desc] names the toolbar. */
@Composable
fun GlassButtonGroup(desc: String, modifier: Modifier = Modifier, size: GlassSize = GlassSize.Md, haze: HazeState? = null, tint: Color = Color.Black, alpha: Float? = null,
                     content: @Composable RowScope.() -> Unit) {
    val shape = RoundedCornerShape(50)
    CompositionLocalProvider(LocalGlassSize provides size) {
        Row(modifier.height(size.h).glass(shape, haze, tint = tint, alpha = alpha ?: if (haze != null) 0.55f else 0.92f).semantics { contentDescription = desc }.padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

/** A plain icon action inside a group; [on] lights a lens behind it (an active mode). */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun GlassGroupItem(icon: Int, desc: String, onClick: () -> Unit, modifier: Modifier = Modifier, on: Boolean = false, enabled: Boolean = true, tint: Color? = null, onLongClick: (() -> Unit)? = null) {
    val view = androidx.compose.ui.platform.LocalView.current
    val src = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val size = LocalGlassSize.current
    val cs = MaterialTheme.colorScheme
    val lens by androidx.compose.animation.animateColorAsState(if (on) FillOn else Color.Transparent, Motion.short(), label = "grpLens")
    Box(modifier.size(size.h - 4.dp).pressScale(src, 0.92f).clip(CircleShape).background(lens).semantics { contentDescription = desc }
        .combinedClickable(src, androidx.compose.material3.ripple(), enabled = enabled, onLongClick = onLongClick?.let { l -> { Haptics.heavy(view); l() } }) { Haptics.tick(view); onClick() }, Alignment.Center) {
        Icon(painterResource(icon), null, Modifier.size(size.icon), tint = tint ?: if (enabled) cs.onSurface else cs.onSurface.copy(alpha = 0.38f))
    }
}

/** A word item inside a group (a choice, e.g. "Move"). */
@Composable
fun GlassGroupText(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: Int? = null, enabled: Boolean = true, destructive: Boolean = false) {
    val view = androidx.compose.ui.platform.LocalView.current
    val src = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val size = LocalGlassSize.current
    val cs = MaterialTheme.colorScheme
    val c = if (!enabled) cs.onSurface.copy(alpha = 0.38f) else if (destructive) cs.error else cs.onSurface
    Row(modifier.height(size.h - 4.dp).pressScale(src, 0.95f).clip(RoundedCornerShape(50)).clickable(src, androidx.compose.material3.ripple(), enabled = enabled) { Haptics.tick(view); onClick() }.padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) { Icon(painterResource(icon), null, Modifier.size(size.icon), tint = c); Spacer(Modifier.width(6.dp)) }
        Text(label, style = MaterialTheme.typography.labelLarge, color = c, maxLines = 1)
    }
}

@Composable
fun GlassGroupSeparator() { Box(Modifier.padding(horizontal = 4.dp).width(1.dp).height(LocalGlassSize.current.h * 0.5f).background(Color.White.copy(alpha = 0.14f))) }

// ---------------------------------------------------------------------------------------------------- GlassTabs (Travel)

class GlassTab(val value: String, val label: String, val icon: Int? = null)

/** Tabs / segmented control: a glass track with a sliding lens (Motion.STANDARD). 36 / 40 / 48 dp. [fill] spreads the tabs across the width, else each is [itemWidth]. */
/** Tabs / segmented control: the lg GlassTabs (travelling lens, GlassLens). Sm 28 / Md 32 / Lg 40 dp; [fill] centres it on the full width. [itemWidth]/[haze] are kept for call sites. */
@Composable
fun GlassTabs(options: List<GlassTab>, value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier, size: GlassSize = GlassSize.Md, labels: Boolean = true,
              itemWidth: Dp? = null, fill: Boolean = false, haze: HazeState? = null) {
    val view = androidx.compose.ui.platform.LocalView.current
    val opts = remember(options, labels) { options.map { t -> LgTabOption(t.value, if (labels || t.icon == null) t.label else null, t.icon?.let { ic -> @Composable { Icon(painterResource(ic), null, Modifier.fillMaxSize()) } }, t.label) } }
    val lgSize = when (size) { GlassSize.Sm -> LgTabsSize.Sm; GlassSize.Md -> LgTabsSize.Md; GlassSize.Lg -> LgTabsSize.Lg }
    val dark = MaterialTheme.colorScheme.surface.let { 0.299f * it.red + 0.587f * it.green + 0.114f * it.blue } < 0.5f
    Box(if (fill) modifier.fillMaxWidth() else modifier, Alignment.Center) {
        LgGlassTabs(opts, value, { if (it != value) Haptics.tick(view); onValueChange(it) }, size = lgSize, dark = dark)
    }
}

// ---------------------------------------------------------------------------------------------------- GlassBadge (Flow) / GlassChip

/** One word in a glass pill ("New", "PDF", "Web", "Pinned"). 22 dp tall. */
@Composable
fun GlassBadge(text: String, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(50)
    Box(modifier.height(22.dp).widthIn(min = 40.dp).clip(shape).background(Color.White.copy(alpha = 0.16f)).glassRim(shape), Alignment.Center) {
        Text(text, Modifier.padding(horizontal = 9.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
    }
}

/** Glass chip (tags, filters): 32 dp pill; selected = lit lens + strong rim. */
@Composable
fun GlassChip(onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, selected: Boolean = false, enabled: Boolean = true,
              leadingIcon: (@Composable () -> Unit)? = null, trailingIcon: (@Composable () -> Unit)? = null) {
    val view = androidx.compose.ui.platform.LocalView.current
    val src = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val shape = RoundedCornerShape(50)
    val bg by androidx.compose.animation.animateColorAsState(if (selected) FillOn else Color.White.copy(alpha = 0.07f), Motion.short(), label = "chipBg")
    val c = MaterialTheme.colorScheme.onSurface.let { if (enabled) it else it.copy(alpha = 0.38f) }
    CompositionLocalProvider(LocalContentColor provides c) {
        Row(modifier.heightIn(min = 32.dp).pressScale(src, 0.95f).clip(shape).background(bg).glassRim(shape, strong = selected)
            .clickable(src, androidx.compose.material3.ripple(), enabled = enabled) { Haptics.tick(view); onClick() }.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (leadingIcon != null) { leadingIcon(); Spacer(Modifier.width(6.dp)) }
            ProvideTextStyle(MaterialTheme.typography.labelLarge) { label() }
            if (trailingIcon != null) { Spacer(Modifier.width(6.dp)); trailingIcon() }
        }
    }
}
@Composable fun FilterChip(selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
                           leadingIcon: (@Composable () -> Unit)? = null, trailingIcon: (@Composable () -> Unit)? = null) = GlassChip(onClick, label, modifier, selected, enabled, leadingIcon, trailingIcon)
@Composable fun AssistChip(onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
                           leadingIcon: (@Composable () -> Unit)? = null, trailingIcon: (@Composable () -> Unit)? = null) = GlassChip(onClick, label, modifier, false, enabled, leadingIcon, trailingIcon)
@Composable fun SuggestionChip(onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
                               icon: (@Composable () -> Unit)? = null) = GlassChip(onClick, label, modifier, false, enabled, icon, null)
@Composable fun InputChip(selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
                          leadingIcon: (@Composable () -> Unit)? = null, trailingIcon: (@Composable () -> Unit)? = null) = GlassChip(onClick, label, modifier, selected, enabled, leadingIcon, trailingIcon)

// ---------------------------------------------------------------------------------------------------- GlassCard (Hold)

/** A card of content in glass: tinted variant with the same rim + highlight as every glass body. Tap = press scale + tick. For grid tiles and panels the kit calls cards. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun GlassCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, onLongClick: (() -> Unit)? = null, selected: Boolean = false,
              shape: Shape = RoundedCornerShape(GlassStyle.Tile), content: @Composable ColumnScope.() -> Unit) {
    val view = androidx.compose.ui.platform.LocalView.current
    val src = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val m = if (onClick != null || onLongClick != null) modifier.pressScale(src, 0.97f).glassTile(shape, selected)
        .combinedClickable(src, androidx.compose.material3.ripple(), onLongClick = onLongClick?.let { l -> { Haptics.heavy(view); l() } }) { Haptics.tick(view); onClick?.invoke() }
        else modifier.glassTile(shape, selected)
    Column(m, content = content)
}

// ---------------------------------------------------------------------------------------------------- GlassActionButton (Merge)

private enum class ActionPhase { Idle, Pending, Done, Failed }

/** One async action whose outcome shows on the button (Sync now -> Syncing... -> Synced). [onAction] must do the real work; throwing marks it failed. One per screen. */
/** One async action whose outcome shows on the button (Sync now -> Syncing... -> Synced): the lg GlassActionButton (droplet, spinner, check). [onAction] does the real work; throwing marks it failed. One per screen. */
@Composable
fun GlassActionButton(label: String, pendingLabel: String, successLabel: String, onAction: suspend () -> Unit, modifier: Modifier = Modifier, size: GlassSize = GlassSize.Md,
                      errorLabel: String = "Try again", resetAfterMs: Long = 2600, enabled: Boolean = true) {
    val view = androidx.compose.ui.platform.LocalView.current
    LgGlassActionButton(label, { onAction(); Haptics.confirm(view) }, modifier, pendingLabel = pendingLabel, successLabel = successLabel, errorLabel = errorLabel, resetAfter = resetAfterMs,
        size = when (size) { GlassSize.Sm -> LgActionSize.Sm; GlassSize.Md -> LgActionSize.Md; GlassSize.Lg -> LgActionSize.Lg }, enabled = enabled)
}

// ---------------------------------------------------------------------------------------------------- GlassSlideToConfirm (Drag)

/** For the irreversible: drag the glass thumb all the way across. [onConfirm] is the real work; throwing springs the thumb back and shows [errorLabel]. */
/** For the irreversible: the lg GlassSlideToConfirm. [onConfirm] is the real work; throwing springs the thumb back and shows [errorLabel]. */
@Composable
fun GlassSlideToConfirm(label: String, onConfirm: suspend () -> Unit, modifier: Modifier = Modifier, size: GlassSize = GlassSize.Md, pendingLabel: String = "Working…",
                        successLabel: String = "Done", errorLabel: String = "Couldn't finish") {
    val view = androidx.compose.ui.platform.LocalView.current
    LgGlassSlideToConfirm(label, { onConfirm(); Haptics.confirm(view) }, modifier.fillMaxWidth(), pendingLabel = pendingLabel, successLabel = successLabel, errorLabel = errorLabel,
        size = if (size == GlassSize.Sm) LgSlideSize.Sm else LgSlideSize.Md)
}

// ---------------------------------------------------------------------------------------------------- GlassSelect (Stretch) / menus / popover

/** One option among several, in a 48 dp glass field whose list opens out of it. [label] sits above the value when given. */
/** One option among several: the lg LgSelect (the list stretches out of the field). [label] names it; without one it is "Choose". */
@Composable
fun GlassSelect(options: List<Pair<String, String>>, value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier, label: String? = null, placeholder: String = "Select") {
    val view = androidx.compose.ui.platform.LocalView.current
    val opts = remember(options) { options.map { (k, l) -> LgSelectOption(k, l) } }
    BoxWithConstraints(modifier) {
        LgSelect(label ?: "Choose", opts, value = value.takeIf { v -> options.any { it.first == v } }, onValueChange = { v -> if (v != null) { Haptics.tick(view); onValueChange(v) } },
            placeholder = placeholder, width = if (maxWidth < 2000.dp) maxWidth else 256.dp)
    }
}

/** Shadows material3.DropdownMenuItem: a 40 dp glass row (12 dp corners), icon 20 dp, press scale + tick. */
@Composable
fun DropdownMenuItem(text: @Composable () -> Unit, onClick: () -> Unit, modifier: Modifier = Modifier, leadingIcon: (@Composable () -> Unit)? = null,
                     trailingIcon: (@Composable () -> Unit)? = null, enabled: Boolean = true, colors: MenuItemColors? = null, contentPadding: PaddingValues? = null,
                     interactionSource: androidx.compose.foundation.interaction.MutableInteractionSource? = null) {
    val view = androidx.compose.ui.platform.LocalView.current
    val src = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val c = MaterialTheme.colorScheme.onSurface.let { if (enabled) it else it.copy(alpha = 0.38f) }
    CompositionLocalProvider(LocalContentColor provides c) {
        Row(modifier.fillMaxWidth().heightIn(min = 40.dp).pressScale(src, 0.97f).clip(RoundedCornerShape(12.dp)).clickable(src, androidx.compose.material3.ripple(), enabled = enabled) { Haptics.tick(view); onClick() }
            .padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (leadingIcon != null) { Box(Modifier.size(22.dp), Alignment.Center) { leadingIcon() }; Spacer(Modifier.width(12.dp)) }
            Box(Modifier.weight(1f, fill = false)) { ProvideTextStyle(MaterialTheme.typography.bodyMedium) { text() } }
            if (trailingIcon != null) { Spacer(Modifier.width(12.dp)); trailingIcon() }
        }
    }
}

/** Grow: the full menu (glass, 16 dp). Same body as DropdownMenu; items are DropdownMenuItem / GlassMenuCheckItem / GlassMenuLabel. */
@Composable
fun GlassMenu(expanded: Boolean, onDismiss: () -> Unit, modifier: Modifier = Modifier, offset: DpOffset = DpOffset(0.dp, 0.dp), content: @Composable ColumnScope.() -> Unit) =
    DropdownMenu(expanded, onDismiss, modifier, offset, content = content)

@Composable
fun GlassMenuLabel(text: String) = Text(text, Modifier.padding(start = 12.dp, top = 8.dp, bottom = 2.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun GlassMenuCheckItem(text: String, checked: Boolean, onToggle: () -> Unit, icon: Int? = null) =
    DropdownMenuItem({ Text(text) }, onToggle, leadingIcon = icon?.let { { Icon(painterResource(it), null, Modifier.size(20.dp)) } },
        trailingIcon = { if (checked) Icon(painterResource(R.drawable.nw_check), null, Modifier.size(18.dp)) })

/** Unfold: a little more about one control, out of its button; a press outside closes it. [content] is padded 12 dp. */
@Composable
fun GlassPopover(expanded: Boolean, onDismiss: () -> Unit, modifier: Modifier = Modifier, width: Dp = 280.dp, content: @Composable ColumnScope.() -> Unit) {
    if (LocalLgOverlay.current == null) {
        androidx.compose.material3.DropdownMenu(expanded, onDismiss, modifier, shape = RoundedCornerShape(GlassStyle.Menu + 4.dp), containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = GlassStyle.POPUP_ALPHA),
            tonalElevation = 0.dp, shadowElevation = 10.dp, border = BorderStroke(1.dp, rimBrush(false))) { Column(Modifier.width(width).padding(12.dp), content = content) }
        return
    }
    AnchoredOverlay(expanded, onDismiss, DpOffset(0.dp, 8.dp), RoundedCornerShape(GlassStyle.Menu + 4.dp)) { Column(modifier.width(width).padding(12.dp), content = content) }
}

// ---------------------------------------------------------------------------------------------------- GlassSearch (Find)

/** One 48 dp search field that grows into its own result list ([results], shown once there is a query). [trailing] sits at the end of the field row. */
@Composable
fun GlassSearch(query: String, onQueryChange: (String) -> Unit, modifier: Modifier = Modifier, placeholder: String = "Search", haze: HazeState? = null, autofocus: Boolean = false,
                onDone: (() -> Unit)? = null, resultsWhenEmpty: Boolean = false, trailing: (@Composable RowScope.() -> Unit)? = null, results: (@Composable ColumnScope.() -> Unit)? = null) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(24.dp)
    val fr = remember { androidx.compose.ui.focus.FocusRequester() }
    if (autofocus) LaunchedEffect(Unit) { fr.requestFocus() }
    Column(modifier.animateContentSize(Motion.std()).glass(shape, haze, tint = Color.Black, alpha = if (haze != null) 0.55f else 0.92f)) {
        Row(Modifier.fillMaxWidth().height(48.dp).padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.nw_search), null, Modifier.size(20.dp), tint = cs.onSurfaceVariant)
            Box(Modifier.weight(1f).padding(horizontal = 10.dp), Alignment.CenterStart) {
                androidx.compose.foundation.text.BasicTextField(query, onQueryChange, Modifier.fillMaxWidth().focusRequester(fr), singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = cs.onSurface), cursorBrush = androidx.compose.ui.graphics.SolidColor(cs.onSurface),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { onDone?.invoke() }),
                    decorationBox = { inner -> if (query.isEmpty()) Text(placeholder, color = cs.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge); inner() })
            }
            if (query.isNotEmpty()) Box(Modifier.size(40.dp).clip(CircleShape).clickable { onQueryChange("") }.semantics { contentDescription = "Clear search" }, Alignment.Center) { Icon(painterResource(R.drawable.nw_cross_small), null, Modifier.size(18.dp)) }
            trailing?.invoke(this)
        }
        if (results != null && (query.isNotEmpty() || resultsWhenEmpty)) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.10f)))
            Column(Modifier.fillMaxWidth().heightIn(max = 460.dp).verticalScroll(rememberScrollState()).padding(6.dp), content = results)
        }
    }
}

// ---------------------------------------------------------------------------------------------------- GlassAccordion (Expand)

/** A pill that opens into a card: header row + animated body. */
@Composable
fun GlassAccordionItem(title: String, expanded: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier, icon: Int? = null, content: @Composable ColumnScope.() -> Unit) {
    val view = androidx.compose.ui.platform.LocalView.current
    val cs = MaterialTheme.colorScheme
    val rot by animateFloatAsState(if (expanded) 180f else 0f, Motion.std(), label = "accChev")
    GlassCard(modifier.animateContentSize(Motion.std())) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { Haptics.tick(view); onToggle() }.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) { Icon(painterResource(icon), null, Modifier.size(20.dp), tint = cs.onSurfaceVariant); Spacer(Modifier.width(12.dp)) }
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Icon(painterResource(R.drawable.nw_chevron_down), null, Modifier.size(18.dp).graphicsLayer { rotationZ = rot }, tint = cs.onSurfaceVariant)
        }
        if (expanded) Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 12.dp), content = content)
    }
}

// ---------------------------------------------------------------------------------------------------- GlassToaster (Arrive)

/** Toasts: news that asks nothing, or offers one way back (Undo). Replaces android Toast everywhere the Compose UI is up (GlassToast.makeText falls back to the platform one when it is not). */
object GlassToasts {
    @Volatile var hosts = 0
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    /** Queues an lg toast (LgToast.queue): Undo-style [action] stays six seconds. */
    fun show(text: String, action: String? = null, onAction: (() -> Unit)? = null, long: Boolean = false) {
        val ms = if (action != null) 6000L else if (long) 4200L else 2600L
        main.post { LgToast(text, action = action?.let { LgToastAction(it) { onAction?.invoke() } }, durationMs = ms) }
    }
    fun dismiss(id: Long) { LgToast.dismiss(id) }
}

/** Drop-in for android.widget.Toast.makeText(...).show(). */
object GlassToast {
    class Pending(val ctx: android.content.Context, val text: String, val duration: Int) {
        fun show() { if (GlassToasts.hosts > 0) GlassToasts.show(text, long = duration == android.widget.Toast.LENGTH_LONG) else android.widget.Toast.makeText(ctx, text, duration).show() }
    }
    fun makeText(ctx: android.content.Context, text: CharSequence?, duration: Int) = Pending(ctx, text?.toString() ?: "", duration)
    fun makeText(ctx: android.content.Context, res: Int, duration: Int) = Pending(ctx, ctx.getString(res), duration)
    /** "Did it, tap Undo to take it back." */
    fun undoable(text: String, onUndo: () -> Unit) = GlassToasts.show(text, "Undo", onUndo)
}

/** Place once inside the app root: the lg toaster (LgToaster), bottom-centred, stack of three. */
@Composable
fun BoxScope.GlassToaster() {
    DisposableEffect(Unit) { GlassToasts.hosts++; onDispose { GlassToasts.hosts-- } }
    LgToaster(Modifier.navigationBarsPadding(), side = LgSide.Bottom, align = LgAlign.Center, maxVisible = 3)
}

// ---------------------------------------------------------------------------------------------------- text fields

/** Shadows material3.OutlinedTextField (String + TextFieldValue): a glass-filled, hairline-rimmed field with 14 dp corners. */
@Composable
private fun glassFieldColors() = MaterialTheme.colorScheme.let { cs ->
    OutlinedTextFieldDefaults.colors(focusedContainerColor = Color.White.copy(alpha = 0.08f), unfocusedContainerColor = Color.White.copy(alpha = 0.06f), errorContainerColor = Color.White.copy(alpha = 0.06f),
        focusedBorderColor = Color.White.copy(alpha = 0.55f), unfocusedBorderColor = Color.White.copy(alpha = 0.16f), errorBorderColor = cs.error, cursorColor = cs.onSurface)
}

@Composable
fun OutlinedTextField(value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, readOnly: Boolean = false, textStyle: androidx.compose.ui.text.TextStyle = LocalTextStyle.current,
    label: (@Composable () -> Unit)? = null, placeholder: (@Composable () -> Unit)? = null, leadingIcon: (@Composable () -> Unit)? = null, trailingIcon: (@Composable () -> Unit)? = null,
    prefix: (@Composable () -> Unit)? = null, suffix: (@Composable () -> Unit)? = null, supportingText: (@Composable () -> Unit)? = null, isError: Boolean = false,
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
    keyboardOptions: androidx.compose.foundation.text.KeyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default,
    keyboardActions: androidx.compose.foundation.text.KeyboardActions = androidx.compose.foundation.text.KeyboardActions.Default, singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE, minLines: Int = 1) =
    androidx.compose.material3.OutlinedTextField(value, onValueChange, modifier, enabled, readOnly, textStyle, label, placeholder, leadingIcon, trailingIcon, prefix, suffix, supportingText, isError,
        visualTransformation, keyboardOptions, keyboardActions, singleLine, maxLines, minLines, shape = RoundedCornerShape(14.dp), colors = glassFieldColors())

@Composable
fun OutlinedTextField(value: androidx.compose.ui.text.input.TextFieldValue, onValueChange: (androidx.compose.ui.text.input.TextFieldValue) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    readOnly: Boolean = false, textStyle: androidx.compose.ui.text.TextStyle = LocalTextStyle.current, label: (@Composable () -> Unit)? = null, placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null, trailingIcon: (@Composable () -> Unit)? = null, prefix: (@Composable () -> Unit)? = null, suffix: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null, isError: Boolean = false,
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
    keyboardOptions: androidx.compose.foundation.text.KeyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default,
    keyboardActions: androidx.compose.foundation.text.KeyboardActions = androidx.compose.foundation.text.KeyboardActions.Default, singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE, minLines: Int = 1) =
    androidx.compose.material3.OutlinedTextField(value, onValueChange, modifier, enabled, readOnly, textStyle, label, placeholder, leadingIcon, trailingIcon, prefix, suffix, supportingText, isError,
        visualTransformation, keyboardOptions, keyboardActions, singleLine, maxLines, minLines, shape = RoundedCornerShape(14.dp), colors = glassFieldColors())

/** In-window glass menu anchored under a point (root coordinates), clamped on screen; a transparent scrim catches taps outside. Real Haze blur when [haze] is given.
 *  Used where a PopupWindow could not blur the Compose content below it (home tile ⋯ menus). */
@Composable
fun BoxScope.GlassAnchoredMenu(visible: Boolean, anchor: Offset, haze: HazeState?, onDismiss: () -> Unit, width: Dp = 240.dp, content: @Composable ColumnScope.() -> Unit) {
    val dismiss by rememberUpdatedState(onDismiss)
    val body: @Composable BoxScope.() -> Unit = {
        androidx.compose.animation.AnimatedVisibility(visible, Modifier.fillMaxSize(), enter = androidx.compose.animation.fadeIn(Motion.short()), exit = androidx.compose.animation.fadeOut(Motion.short())) {
            BoxWithConstraints(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onPress = { dismiss() }) }) {
                val d = androidx.compose.ui.platform.LocalDensity.current
                val wPx = with(d) { width.toPx() }; val m = with(d) { 8.dp.toPx() }
                val x = (anchor.x - wPx + with(d) { 36.dp.toPx() }).coerceIn(m, (with(d) { maxWidth.toPx() } - wPx - m).coerceAtLeast(m))
                val y = anchor.y.coerceIn(m, (with(d) { maxHeight.toPx() } - with(d) { 120.dp.toPx() }).coerceAtLeast(m))
                val shape = RoundedCornerShape(GlassStyle.Menu + 4.dp)
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                    Column(Modifier.offset { IntOffset(x.toInt(), y.toInt()) }.width(width).glassSurface(shape, LgShadow.Card)
                        .pointerInput(Unit) { detectTapGestures { } }.padding(6.dp), content = content)
                }
            }
        }
    }
    if (LocalLgOverlay.current == null) { androidx.activity.compose.BackHandler(visible) { dismiss() }; body(); return }
    var keep by remember { mutableStateOf(false) }
    LaunchedEffect(visible) { if (visible) keep = true else { delay(220); keep = false } }
    LgOverlay(visible || keep, onBack = if (visible) ({ dismiss() }) else null) { body() }
}

/** A glass panel for floating chrome (pills, cards in dialogs, drawers): soft shadow + tinted-or-lens glass + rim; replaces Surface(...) for user-visible containers. */
@Composable
fun GlassSurface(modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(GlassStyle.Tile), tint: Color = MaterialTheme.colorScheme.surfaceContainerHigh, alpha: Float = GlassStyle.POPUP_ALPHA,
                 shadow: Dp = 8.dp, content: @Composable BoxScope.() -> Unit) {
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        if (glassLive()) Box(modifier.glassSurface(shape, if (shadow > 0.dp) LgShadow.Card else LgShadow(emptyList())), content = content)
        else Box(modifier.then(if (shadow > 0.dp) Modifier.shadow(shadow, shape, clip = false) else Modifier).glass(shape, tint = tint, alpha = alpha), content = content)
    }
}

/**
 * Shadows ui.window.Popup: an LgOverlay entry placed like the platform popup (aligned inside its parent's bounds by [alignment], then
 * [offset] px), so glass in it bends the screen. A press outside calls [onDismissRequest] when there is one; without it the popup
 * takes no touches outside itself (a hint). Falls back to the platform window without an overlay host.
 */
@Composable
fun Popup(alignment: Alignment = Alignment.TopStart, offset: IntOffset = IntOffset(0, 0), onDismissRequest: (() -> Unit)? = null,
          properties: PopupProperties = PopupProperties(), content: @Composable () -> Unit) {
    val ctl = LocalLgOverlay.current
    if (ctl == null) { androidx.compose.ui.window.Popup(alignment, offset, onDismissRequest, properties, content); return }
    val anchor = remember { FloatArray(4) }
    Layout({}, Modifier.onGloballyPositioned { c ->
        val b = (c.parentLayoutCoordinates ?: c).boundsInWindow(); anchor[0] = b.left; anchor[1] = b.top; anchor[2] = b.right; anchor[3] = b.bottom
    }) { _, _ -> layout(0, 0) {} }
    val dismiss by rememberUpdatedState(onDismissRequest)
    LgOverlay(true, onBack = if (onDismissRequest != null && properties.dismissOnBackPress) ({ dismiss?.invoke() }) else null) {
        if (onDismissRequest != null && properties.dismissOnClickOutside) Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures(onPress = { dismiss?.invoke() }) })
        Layout({ Box(Modifier.pointerInput(Unit) { detectTapGestures { } }) { content() } }, Modifier.fillMaxSize()) { ms, c ->
            val pl = ms[0].measure(Constraints(maxWidth = c.maxWidth, maxHeight = c.maxHeight))
            layout(c.maxWidth, c.maxHeight) {
                val l = (anchor[0] - ctl.winX).toInt(); val t = (anchor[1] - ctl.winY).toInt()
                val w = (anchor[2] - anchor[0]).toInt(); val h = (anchor[3] - anchor[1]).toInt()
                val p = alignment.align(androidx.compose.ui.unit.IntSize(pl.width, pl.height), androidx.compose.ui.unit.IntSize(w, h), layoutDirection)
                pl.place(l + p.x + offset.x, t + p.y + offset.y)
            }
        }
    }
}
