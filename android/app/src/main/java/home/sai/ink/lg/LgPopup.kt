package home.sai.ink.lg

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.exp

/*
 * Phase 2B, part 1: the in-window overlay host and the tunes of glass-popup.tsx / engine.ts (GOOEY, MORPH, MENU).
 *
 * The glass samples a capture of ITS OWN window, so popups, menus, selects, dialogs and toasts are not android Popup/Dialog
 * windows: they are composed by [LgOverlayHost] (placed once, by LiquidGlassRoot, above the content) and so refract the real
 * content behind them, as the kit's top-layer elements refract the page. Components publish their overlay with [LgOverlay]
 * (a portal): the call site stays where the trigger is, the surface is composed at the root.
 */

// ===================================================================================================== overlay host

/** One thing shown in the overlay host: its content and, if it can be dismissed with Back, what Back does. */
@Stable
class LgOverlayEntry {
    var content by mutableStateOf<(@Composable BoxScope.() -> Unit)?>(null)
    var onBack by mutableStateOf<(() -> Unit)?>(null)
}

/**
 * The overlay host's state: the entries in z-order (the last shown is on top) and where the host lies in the window.
 * Every [LiquidGlassRoot] owns one ([LocalLgOverlay]).
 */
@Stable
class LgOverlayController {
    val entries = mutableStateListOf<LgOverlayEntry>()
    /** The host's top-left in the window (px) and its size (dp). */
    @JvmField var winX = 0f
    @JvmField var winY = 0f
    @JvmField var wDp = 1f
    @JvmField var hDp = 1f
    @JvmField var density = 1f
}

val LocalLgOverlay = compositionLocalOf<LgOverlayController?> { null }

/**
 * The overlay host: a layer over the whole root. It lays out nothing of its own (no entry = no node that takes a touch), so the
 * content below stays usable; each entry is a full-size box, Back goes to the topmost entry that has a handler.
 */
@Composable
fun BoxScope.LgOverlayHost(controller: LgOverlayController) {
    Box(
        Modifier.matchParentSize().onGloballyPositioned { c ->
            val p = c.positionInWindow()
            controller.winX = p.x; controller.winY = p.y
            val d = controller.density
            controller.wDp = c.size.width / d; controller.hDp = c.size.height / d
        },
    ) {
        for (e in controller.entries) key(e) {
            Box(Modifier.fillMaxSize()) { e.content?.invoke(this) }
        }
    }
    val top = controller.entries.lastOrNull { it.onBack != null }
    BackHandler(enabled = top != null) { top?.onBack?.invoke() }
}

/**
 * Shows [content] in the overlay host (over everything of the root) while [visible]; [onBack] (if any) is what the Back press
 * does while this is the topmost dismissable overlay. Without a [LiquidGlassRoot] nothing is shown (there is no capture to
 * refract either).
 */
@Composable
fun LgOverlay(visible: Boolean = true, onBack: (() -> Unit)? = null, content: @Composable BoxScope.() -> Unit) {
    val ctl = LocalLgOverlay.current ?: return
    val entry = remember(ctl) { LgOverlayEntry() }
    SideEffect { entry.content = content; entry.onBack = onBack }
    DisposableEffect(ctl, visible) {
        if (visible) ctl.entries.add(entry)
        onDispose { ctl.entries.remove(entry) }
    }
}

// ===================================================================================================== tunes

/** engine.ts GOOEY: the stretching popup (Select, Dropdown Menu). The look: not to be tuned casually. */
object LgGooey {
    const val weight = 6f
    const val openSpeed = 11f
    const val openDamping = 1f
    const val closeSpeed = 26f
    const val detachAt = 0.1f
    const val snapSpeed = 5.6f
    const val neckSoftness = 50f
    const val neckPull = 11f
    const val kick = 6f
    const val recoilSpeed = 4f
    const val recoilDamping = 1f
    const val triggerJolt = 0f
    const val panelJolt = 0f
    const val triggerSag = 6f
    const val itemsAt = 0.85f
    const val itemsGap = 0.06f
    const val itemsFade = 0.22f
    const val smallNeckSoftness = 14f
    const val smallEdgeFade = 1f
    const val smallEdgeReach = 0.5f
    const val smallNeck = 0.6f
    const val smallNeckWide = 1.2f
}

/** engine.ts MORPH: the control that becomes its surface (Popover, Dropdown Menu `over`). */
object LgMorphTune {
    const val openSpeed = 30f
    const val openDamping = 1f
    const val crossSpeed = 16f
    const val crossDamping = 0.58f
    const val pinch = 0f
    const val calmSpeed = 12f
    const val closePace = 1.7f
    const val labelOut = 0.02f
    const val contentFade = 0.75f
    const val labelBlur = 0f
    const val contentBlur = 5.5f
    const val zoom = 1f
    const val gooey = 0f
    const val softness = 40f
    const val seed = 1f
    const val cornersFrom = 0.3f
    const val weight = 8f
    const val kick = 8f
    const val swingSpeed = 17.5f
    const val swingDamping = 0.6f
    const val throwPx = 80f
    const val openDelay = 0.1f
    const val drop = 60f
    const val dropDelay = 0.2f
    const val dropSpeed = 9f
    const val dropDamping = 1f
    const val closeDelay = 0f
    const val closeSoft = 1f
    const val closeSpeed = 14f
    const val closeFade = 0.12f
    const val closeGlowReach = 1f
    const val closeKick = 1f
    const val frostFrom = 0f
    const val frostTo = 0.05f
}

/** engine.ts MENU: the growing popup (Menu): Glass HQ liquid-glass 0.0.2's motion. */
object LgMenuTune {
    const val open = 0.94f
    const val openBounce = 0.18f
    const val close = 0.56f
    const val closeBounce = 0.1f
    const val lead = 1.6f
    const val follow = 1.4f
    const val round = 0.34f
    const val roundFrom = 0.35f
    const val roundUntil = 0.8f
    const val labelFrom = 0.02f
    const val labelTo = 0.3f
    const val labelBlur = 3f
    const val contentFrom = 0.4f
    const val contentTo = 0.9f
    const val closeFade = 0.12f
    const val contentBlur = 6f
    const val frostFrom = 0f
    const val frostTo = 0.3f
}

/** glass-popup.tsx constants and the surface's glass (CARD, LINE, SURFACE_CARD). */
object LgSurface {
    const val TINT = 0.6f
    /** frost (CSS px = dp), the share of the sharp page that shows through (1 - frostMix), the rim's frost, vividness, bend. */
    const val BLUR = 10.25f
    const val FROST_MIX = 0.89f
    const val FROST_EDGE = 1.15f
    const val SATURATION = 1.5f
    const val BEND_CURVE = 12f
    const val BEND_DEPTH = 0.7f
    /** Under a control painted in its own colour, the surface's tint covers this much. */
    const val FILLED = 0.92f
    /** The 0.3 px line that draws the surface's edge: black at 8% on light glass, white at 79% on dark. */
    const val LINE_ALPHA = 0.08f
    const val LINE_DARK = 0.79f
    const val LINE_WIDTH = 0.3f

    /** glass-popup.tsx SURFACE_CARD / glass-dialog.tsx PANE: the glass of everything that opens over the page. */
    val OPTICS = LgOptics(
        bendMode = LgBendMode.Radial,
        borderColor = androidx.compose.ui.graphics.Color.Black, borderAlpha = LINE_ALPHA, borderWidth = LINE_WIDTH,
        outlineColor = androidx.compose.ui.graphics.Color.Black, outlineAlpha = 0f, outlineWidth = 0.1f,
        frostMix = FROST_MIX, frostEdge = FROST_EDGE, saturation = SATURATION, refraction = 1f, bendDepth = BEND_DEPTH, bendCurve = BEND_CURVE,
        dispersion = 0f, magnify = 0f, light = 0f, cursorLight = false, shadow = 0f,
        dark = LgDark(tintColor = androidx.compose.ui.graphics.Color.Black, borderColor = androidx.compose.ui.graphics.Color.White, borderAlpha = LINE_DARK,
            outlineColor = androidx.compose.ui.graphics.Color.Black, outlineAlpha = 0.17f),
    )
    /** glass-toast.tsx OPTICS: no card outline (the toast is a GlassLayer, not a GlassCard). */
    val TOAST_OPTICS = OPTICS.copy(outlineAlpha = null, outlineColor = null, outlineWidth = null, dark = LgDark(tintColor = androidx.compose.ui.graphics.Color.Black, borderColor = androidx.compose.ui.graphics.Color.White, borderAlpha = LINE_DARK))
}

enum class LgPopupOpening { Stretch, Morph, Grow }
enum class LgPopupFrom { Top, Bottom }
enum class LgSide { Top, Bottom, Start, End }
enum class LgAlign { Start, Center, End }
/** glass-popup.tsx OVER_CENTER / OVER_EDGE: the surface lies over its control (centred on it, or from its edge). */
enum class LgOver { Center, Edge }

// ===================================================================================================== the motion
