package home.sai.ink.lg

import android.graphics.RuntimeShader
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import home.sai.ink.DevLog
import kotlinx.coroutines.channels.Channel
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The compiled AGSL programs, one [RuntimeShader] per variant, shared by every glass: the RenderEffect made from it
 * right after the uniforms are set takes a snapshot, so a single instance (one compile) serves all of them.
 * A program that fails to build is remembered as null and reported once through DevLog + [problems]; the glass then
 * draws its CSS-equivalent fallback (the kit's no-WebGL2 path).
 */
object LgShaderRepo {
    private val programs = HashMap<String, RuntimeShader?>()
    /** Human-readable compile/uniform problems, newest last (the gallery shows them). */
    val problems = ArrayList<String>()
    val guard = LgShaderGuard { report("lg-uniform", it) }

    fun report(kind: String, msg: String) {
        if (problems.size < 50) problems += "$kind: $msg"
        DevLog.ev(kind, "msg" to msg)
        android.util.Log.w("LiquidGlass", "$kind: $msg")
    }

    /** Debug (the gallery): behave as if RuntimeShader were missing, to look at the CSS-equivalent fallback. */
    @Volatile var forceFallback = false

    val supported get() = Build.VERSION.SDK_INT >= 33 && !forceFallback

    /** The controls' shader (runtime.ts), compiled once. */
    fun programControl(): RuntimeShader? {
        if (!supported) return null
        if (programs.containsKey("control")) return programs["control"]
        val p = try { RuntimeShader(LgShaders.CONTROL) } catch (e: Throwable) { report("lg-shader-compile", "control: ${e.message}"); null }
        programs["control"] = p
        return p
    }

    fun get(v: LgShaders.Variant): RuntimeShader? {
        if (!supported) return null
        val key = v.key
        if (programs.containsKey(key)) return programs[key]
        val p = try { RuntimeShader(LgShaders.source(v)) } catch (e: Throwable) { report("lg-shader-compile", "$key: ${e.message}"); null }
        programs[key] = p
        return p
    }
}

/**
 * One capture per screen root (the kit's single DOM snapshot, replaced): the content marked
 * [liquidGlassSource] is recorded into [layer]; every glass of the root draws that layer through its own shader pass.
 */
@Stable
class LgRoot(@JvmField val layer: GraphicsLayer) {
    /** The source's top-left in the window (px), set by [liquidGlassSource]. */
    @JvmField var sourceX = 0f
    @JvmField var sourceY = 0f
    @JvmField var hasSource = false
    var surface: Color = Color.Black
    @JvmField var windowW = 1f
    @JvmField var windowH = 1f
    @JvmField var density = 1f
    /** Reduced motion: Settings.Global.ANIMATOR_DURATION_SCALE == 0 freezes glass. */
    @JvmField var still = false
    /** Every glass of this root that is a button (COHESION candidates), in registration order = paint order. */
    @JvmField val buttons = ArrayList<LgGlass>()
    private val awake = ArrayList<LgGlass>()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    /** Scratch frame description reused by every glass draw (single threaded). */
    @JvmField val frame = LgFrame()
    /** Phase 2C: the page turn (glass-sweep.ts / glass-gather.ts): the overlay over this root's content. */
    @JvmField val sweep = LgSweep(this)
    /** Frame-time log hook (the gallery sets it): called once per driven frame with the frame's duration in ms. */
    @JvmField var frameLog: ((Float) -> Unit)? = null

    fun wake(g: LgGlass) {
        if (!awake.contains(g)) awake.add(g)
        signal.trySend(Unit)
    }

    /** One loop for the whole root: runs only while some glass moves, stops completely at rest. */
    suspend fun drive() {
        var last = 0L
        while (true) {
            if (awake.isEmpty()) { last = 0L; signal.receive() }
            withFrameNanos { now ->
                val dt = if (last == 0L) 1f / 60f else min((now - last) / 1e9f, 1f / 30f)
                if (last != 0L) frameLog?.invoke((now - last) / 1e6f)
                last = now
                var i = 0
                while (i < awake.size) {
                    val g = awake[i]
                    val moving = g.step(dt, still)
                    g.invalidate()
                    if (moving) { touchNear(g); i++ } else awake.removeAt(i)
                }
            }
        }
    }

    /** A glass that moves redraws its neighbours too: they may melt into it (COHESION). */
    private fun touchNear(g: LgGlass) {
        if (!g.swell || !LgCohesion.on) return
        for (b in buttons) {
            if (b === g) continue
            if (abs(b.screenX - g.screenX) < (b.w + g.w) / 2f + 24f && abs(b.screenY - g.screenY) < (b.h + g.h) / 2f + 24f) b.invalidate()
        }
    }
}

val LocalLgRoot = compositionLocalOf<LgRoot?> { null }

/**
 * The screen roots alive in a window, in the order they appeared: the last one is the screen showing. A root made with
 * `lendScreens = true` (the app-wide root) provides it to everything inside, and every other [LiquidGlassRoot] in there
 * registers itself; the outer root's overlay host then draws its overlays (dialogs, menus, toasts) against the active
 * screen's capture instead of its own empty one. Still one capture per screen root, none added.
 */
@Stable
class LgScreens {
    val roots = androidx.compose.runtime.mutableStateListOf<LgRoot>()
    /** The screen showing (the newest root alive), or null (nothing with a capture: editor canvas, lock screen). */
    val active: LgRoot? get() = roots.lastOrNull()
}

val LocalLgScreens = compositionLocalOf<LgScreens?> { null }

/** True inside a [LiquidGlassSource]: glass there would sample the capture it is part of, so [liquidGlass] draws its fallback. */
val LocalLgInSource = compositionLocalOf { false }

/** Settings.Global.ANIMATOR_DURATION_SCALE == 0: the kit's `prefers-reduced-motion`. */
fun lgReducedMotion(ctx: android.content.Context): Boolean =
    Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

/**
 * Provides the backdrop capture to every glass inside. Put what the glass must bend in a [liquidGlassSource] (or
 * [LiquidGlassSource]) and the glass elements after it, so they draw on top of it:
 *
 *     LiquidGlassRoot(Modifier.fillMaxSize()) {
 *         LiquidGlassSource(Modifier.fillMaxSize()) { Grid() }
 *         GlassButton(onClick = ...) { Text("Save") }
 *     }
 */
@Composable
fun LiquidGlassRoot(
    modifier: Modifier = Modifier,
    surface: Color = Color.Black,
    /** The window's outer root: no source of its own; its overlay host bends whichever registered screen root is showing ([LgScreens]). */
    lendScreens: Boolean = false,
    /** Wraps the overlay host (locals for the overlays): `lent` = true while they bend a screen root's capture. */
    overlayLocals: @Composable (lent: Boolean, content: @Composable () -> Unit) -> Unit = { _, c -> c() },
    content: @Composable BoxScope.() -> Unit,
) {
    val layer = rememberGraphicsLayer()
    val ctx = LocalContext.current
    val density = LocalDensity.current.density
    val root = remember(layer) { LgRoot(layer) }
    val overlay = remember(layer) { LgOverlayController() }
    // Phase 2C: the sweep records the content into its own page layer while a turn is on, and draws its overlay over everything.
    val pageLayer = rememberGraphicsLayer()
    val gc = androidx.compose.ui.platform.LocalGraphicsContext.current
    val sweepScope = androidx.compose.runtime.rememberCoroutineScope()
    root.sweep.attach(pageLayer, gc, sweepScope)
    root.surface = surface
    root.density = density
    root.still = lgReducedMotion(ctx)
    LaunchedEffect(root) { root.drive() }
    val outer = LocalLgScreens.current
    val screens = if (lendScreens) remember { LgScreens() } else outer
    if (!lendScreens && outer != null) androidx.compose.runtime.DisposableEffect(outer, root) {
        outer.roots.add(root)
        onDispose { outer.roots.remove(root) }
    }
    CompositionLocalProvider(LocalLgRoot provides root, LocalLgOverlay provides overlay, LocalLgScreens provides screens) {
        Box(
            modifier
                .onGloballyPositioned { root.windowW = it.size.width / density; root.windowH = it.size.height / density }
                .pointerInput(root) {
                    // The cursor light (engine.ts pointer): a mouse or a hovering stylus, never a finger.
                    awaitPointerEventScope {
                        while (true) {
                            val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                            val c = e.changes.firstOrNull() ?: continue
                            if (c.type != PointerType.Mouse && c.type != PointerType.Stylus) continue
                            val w = root.density
                            if (e.type == PointerEventType.Exit) LgPointer.active = false
                            else { LgPointer.active = true; LgPointer.x = c.position.x / w; LgPointer.y = c.position.y / w }
                            LgPointer.moved = true
                            LgPointer.mix = if (LgPointer.active) min(1f, LgPointer.mix + 0.2f) else max(0f, LgPointer.mix - 0.2f)
                        }
                    }
                }
                .lgSweepLayer(root),
        ) {
            content()
            // Phase 2B hook: the in-window overlay host (popups, menus, dialogs, toasts), above everything else of the root.
            // The window's outer root lends its overlays the showing screen's root (its capture), else its own (no source: fallback).
            val lent = if (lendScreens) screens?.active else null
            CompositionLocalProvider(LocalLgRoot provides (lent ?: root)) {
                overlayLocals(lent != null) { LgOverlayHost(overlay) }
            }
        }
    }
}

/** Marks [content] as what the glass bends; recorded once per frame into the root's layer. One source per root. */
@Composable
fun LiquidGlassSource(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    CompositionLocalProvider(LocalLgInSource provides true) { Box(modifier.liquidGlassSource(), content = content) }
}

/** Records the content under this modifier into the root's capture layer (and draws it as usual). */
@Composable
fun Modifier.liquidGlassSource(): Modifier {
    val root = LocalLgRoot.current ?: return this
    return this
        .onGloballyPositioned { val p = it.positionInWindow(); root.sourceX = p.x; root.sourceY = p.y; root.hasSource = true }
        .drawWithContent {
            root.layer.record { this@drawWithContent.drawContent() }
            drawLayer(root.layer)
        }
}

/** Reads a glass's draw invalidation tick: drawWithContent blocks that read it redraw when it changes. */
@Stable
class LgTick {
    var value by mutableIntStateOf(0)
    fun bump() { value = value + 1 }
}
