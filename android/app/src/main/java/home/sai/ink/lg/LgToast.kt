package home.sai.ink.lg

import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * glass-toast.tsx: news that arrives on the page. Toasts pile up behind the newest one; press the pile and it opens into a list
 * under a header of two glass buttons (show less / clear). Each toast is swiped away, closed from its corner, or leaves by
 * itself. UI SDK's queue (timers, limit, update, promise, dismiss) is [LgToastQueue] / [LgToast]; the stack's measures it
 * writes as CSS variables (`--toast-index/-offset/-height/-front-height/-count/-stack-height`) are computed here in one layout.
 * The glass is the surface glass (LgSurface), in the overlay, so it refracts the real page. glass-gather.ts (the page leaning in
 * towards the toast) belongs to the gather port: [LgToaster]'s `onArrive` is its hook.
 */

// ===================================================================================================== queue

enum class LgToastType { Default, Success, Info, Warning, Error, Loading }

class LgToastAction(val label: String, val onAction: () -> Unit = {})
class LgToastCancel(val label: String, val onCancel: () -> Unit = {})

/** One toast of a queue. Fields are state: [LgToastQueue.update] changes them in place (a loading toast turns into a success). */
@Stable
class LgToastItem internal constructor(val id: Long) {
    var title by mutableStateOf<String?>(null)
    var description by mutableStateOf<String?>(null)
    var type by mutableStateOf(LgToastType.Default)
    var action by mutableStateOf<LgToastAction?>(null)
    var cancel by mutableStateOf<LgToastCancel?>(null)
    /** Milliseconds it stays; 0 = until dismissed (a loading toast stays until it is updated). */
    var durationMs by mutableLongStateOf(5000L)
    var data: Any? = null
    var ending by mutableStateOf(false)
    internal var endAt = 0L
    internal var swipeDir = 0   // 1 right, -1 left, 2 up, -2 down
    // animation state (see LgTw)
    internal val y = LgTw(0f); internal val scale = LgTw(1f); internal val h = LgTw(0f)
    internal val arriveA = LgTw(0f); internal val arriveS = LgTw(1f); internal val leave = LgTw(0f)
    internal val swipeX = LgTw(0f); internal val swipeY = LgTw(0f)
    internal val inner = LgTw(1f)
    internal var shown = false
    internal var front = false
    internal var natural = 0f
    internal var remaining = 0L
    internal var restartTimer by mutableLongStateOf(0L)
}

/**
 * A toast queue (`createToaster()`): the page has one ([LgToast]); make another for a second [LgToaster]. A toast that arrives in
 * one place clears the stacks standing elsewhere (one place on the screen has news at a time).
 */
class LgToastQueue {
    internal val items = mutableStateListOf<LgToastItem>()
    private var next = 1L
    internal var place = ""

    fun show(title: String? = null, description: String? = null, type: LgToastType = LgToastType.Default, action: LgToastAction? = null, cancel: LgToastCancel? = null, durationMs: Long = 5000L, data: Any? = null): Long {
        val it = LgToastItem(next++)
        it.title = title; it.description = description; it.type = type; it.action = action; it.cancel = cancel
        it.durationMs = if (type == LgToastType.Loading && durationMs == 5000L) 0L else durationMs
        it.data = data; it.remaining = it.durationMs
        items.add(it)
        // One place on the screen has news at a time.
        for (o in LgToast.queues) if (o !== this && o.place != place && o.items.isNotEmpty()) o.dismiss()
        return it.id
    }

    /** Changes a toast in place (the arguments left null stay); its timer starts again. */
    fun update(id: Long, title: String? = null, description: String? = null, type: LgToastType? = null, action: LgToastAction? = null, cancel: LgToastCancel? = null, durationMs: Long? = null) {
        val it = items.firstOrNull { x -> x.id == id } ?: return
        if (title != null) it.title = title
        if (description != null) it.description = description
        if (type != null) { it.type = type; if (it.durationMs == 0L && durationMs == null) it.durationMs = 5000L }
        if (action != null) it.action = action
        if (cancel != null) it.cancel = cancel
        if (durationMs != null) it.durationMs = durationMs
        it.remaining = it.durationMs
        it.restartTimer += 1
    }

    /** Dismisses one toast, or all of them (the list's Clear). They leave as they always do. */
    fun dismiss(id: Long? = null) {
        for (it in items) if (id == null || it.id == id) if (!it.ending) { it.ending = true; it.endAt = 0L }
    }
    internal fun remove(it: LgToastItem) { items.remove(it) }
    fun count() = items.count { !it.ending }
}

/** `toast(...)` of the kit: from anywhere. `LgToast("Event created")`, `LgToast.success("Saved", description = "Friday at 10:00")`, `LgToast.promise(...)`. */
object LgToast {
    /** The page's queue, the one [LgToaster] shows unless given another. */
    val queue = LgToastQueue()
    internal val queues = java.util.Collections.newSetFromMap(java.util.WeakHashMap<LgToastQueue, Boolean>())
    init { queues.add(queue) }

    operator fun invoke(title: String, description: String? = null, action: LgToastAction? = null, cancel: LgToastCancel? = null, durationMs: Long = 5000L, queue: LgToastQueue = this.queue) =
        queue.show(title, description, LgToastType.Default, action, cancel, durationMs)
    fun success(title: String, description: String? = null, action: LgToastAction? = null, durationMs: Long = 5000L, queue: LgToastQueue = this.queue) = queue.show(title, description, LgToastType.Success, action, null, durationMs)
    fun info(title: String, description: String? = null, action: LgToastAction? = null, durationMs: Long = 5000L, queue: LgToastQueue = this.queue) = queue.show(title, description, LgToastType.Info, action, null, durationMs)
    fun warning(title: String, description: String? = null, action: LgToastAction? = null, durationMs: Long = 5000L, queue: LgToastQueue = this.queue) = queue.show(title, description, LgToastType.Warning, action, null, durationMs)
    fun error(title: String, description: String? = null, action: LgToastAction? = null, durationMs: Long = 5000L, queue: LgToastQueue = this.queue) = queue.show(title, description, LgToastType.Error, action, null, durationMs)
    /** Stays until it is updated or dismissed. */
    fun loading(title: String, description: String? = null, queue: LgToastQueue = this.queue) = queue.show(title, description, LgToastType.Loading, null, null, 0L)
    fun update(id: Long, title: String? = null, description: String? = null, type: LgToastType? = null, action: LgToastAction? = null, queue: LgToastQueue = this.queue) = queue.update(id, title, description, type, action)
    fun dismiss(id: Long? = null, queue: LgToastQueue = this.queue) = queue.dismiss(id)

    /**
     * `toast.promise(save(), { loading, success, error })`: a loading toast that turns into a success or an error toast when
     * [block] ends. Returns the result (or throws what [block] threw, after the toast says so).
     */
    suspend fun <T> promise(loading: String, success: (T) -> String, error: (Throwable) -> String, queue: LgToastQueue = this.queue, block: suspend () -> T): T {
        val id = queue.show(loading, null, LgToastType.Loading, null, null, 0L)
        try {
            val r = block()
            queue.update(id, title = success(r), type = LgToastType.Success)
            return r
        } catch (e: kotlinx.coroutines.CancellationException) {
            queue.dismiss(id); throw e
        } catch (e: Throwable) {
            queue.update(id, title = error(e), type = LgToastType.Error); throw e
        }
    }
}

/** `createToaster()`. */
fun createLgToaster(): LgToastQueue = LgToastQueue().also { LgToast.queues.add(it) }

// ===================================================================================================== tween helper

/** A value that moves to a new target on a CSS-like transition: [dur] ms on [ease]; retargeted, it goes on from where it is. */
internal class LgTw(var v: Float, var ease: Easing = StackEase) {
    var from = v; var to = v; var t0 = 0L; var dur = 450L; private var firstSet = true
    fun set(target: Float, now: Long, dur: Long = 450L, ease: Easing = StackEase) {
        if (target == to) return
        from = value(now); to = target; t0 = now; this.dur = dur; this.ease = ease
    }
    fun jump(target: Float) { from = target; to = target; v = target }
    fun value(now: Long): Float {
        if (from == to) return to
        val f = ((now - t0).toFloat() / dur).coerceIn(0f, 1f)
        return from + (to - from) * ease.transform(f)
    }
    fun running(now: Long) = from != to && now - t0 < dur
}

internal val StackEase: Easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
private val SwipeEase: Easing = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)
private val EaseOut: Easing = CubicBezierEasing(0f, 0f, 0.58f, 1f)
private val LeaveBlurEase: Easing = LgLinearEasing(floatArrayOf(0.2f, 0.55f, 0.8f, 0.93f, 1f))

// ===================================================================================================== tunes

/** The gap between the toasts of an open stack (px). (Closed, each toast behind the newest shows 10 px past the one before it and is 5% smaller.) */
private const val GAP = 10f
private const val ROW = 44f
private const val HEAD = ROW + 10f

/**
 * The header's frost: no tint, no line, no edge; it only frosts the page behind it, `layers` layers each more blurred than the
 * one before it and begun a step further in, so the blur grows instead of a blurred page fading in over a sharp one.
 */
object LgHaze { var x = 40f; var top = 50f; var bottom = 40f; var rampX = 143f; var rampTop = 120f; var rampBottom = 0f; var layers = 4; var peak = 2f }

/**
 * A toast comes up once the page has leant in half way (`wait` of the lean's time): it grows from [from] of its size on a spring
 * (mass 1, stiffness 256, damping 19.2: omega 16, zeta 0.6), a little past its size and settled, while it fades up.
 */
object LgArrive { var wait = 0.5f; var from = 0.8f; var mass = 1f; var stiffness = 256f; var damping = 19.2f; var haze = 40f }

/** A toast goes where it stands: within [time] s what it says blurs away (to [blur] px), the glass fades as it grows to [scale]. */
object LgLeave { var time = 0.15f; var blur = 10f; var scale = 1.03f }

/** springEasing(): a spring from 0 to 1 as an easing and the time it is sampled over (s), until it is within a five-hundredth of rest, in 24 steps. */
internal fun lgSpringEasing(mass: Float, stiffness: Float, damping: Float): Pair<Float, Easing> {
    val omega = sqrt(max(1f, stiffness) / max(0.05f, mass))
    val zeta = max(0.05f, damping / (2f * sqrt(max(1f, stiffness) * max(0.05f, mass))))
    val time = min(3f, max(0.15f, ln(500f) / (min(zeta, 1f) * omega)))
    fun at(t: Float): Float = if (zeta < 1f) {
        val wd = omega * sqrt(1f - zeta * zeta)
        1f - exp(-zeta * omega * t) * (cos(wd * t) + ((zeta * omega) / wd) * sin(wd * t))
    } else 1f - exp(-omega * t) * (1f + omega * t)
    val steps = 24
    val pts = FloatArray(steps + 1) { i -> if (i == steps) 1f else at(time * i / steps) }
    return time to LgLinearEasing(pts)
}

data class LgToastLabels(val less: String = "Show less", val clear: String = "Clear")

// ===================================================================================================== the toaster

/** Where this toaster stands: the toasts' glass tint/blur, the toast's content renderer. */
private val ToastShape = RoundedCornerShape(22.dp)

/**
 * The stack of toasts. Place it once, near the root of your app (inside the [LiquidGlassRoot]); `LgToast(...)` then shows a toast
 * from anywhere. It stands 16 dp from the edges of the screen: at the end of the top edge (top right) or where [side] ([LgSide.Top]
 * / [LgSide.Bottom]) and [align] say. [maxVisible]: how many show at once (the rest wait their turn); [expanded] keeps it a list;
 * [title] names the open list; [labels] are its buttons' words; [onArrive] (x, y: the middle of where the newest toast will
 * stand, window dp) is the hook for the page's lean-in (glass-gather); [gather] false switches it off.
 */
@Composable
fun LgToaster(
    modifier: Modifier = Modifier,
    toaster: LgToastQueue = LgToast.queue,
    side: LgSide = LgSide.Top,
    align: LgAlign = LgAlign.End,
    maxVisible: Int = 3,
    expanded: Boolean = false,
    gather: Boolean = true,
    onArrive: ((Float, Float) -> Unit)? = null,
    offset: Dp = 16.dp,
    title: String? = null,
    labels: LgToastLabels = LgToastLabels(),
    tint: Float = LgSurface.TINT,
    blur: Dp = LgSurface.BLUR.dp,
    optics: LgOptics = LgSurface.TOAST_OPTICS,
    width: Dp = 360.dp,
    content: (@Composable RowScope.(LgToastItem) -> Unit)? = null,
) {
    val place = "$side $align"
    toaster.place = place
    androidx.compose.runtime.DisposableEffect(toaster) { LgToast.queues.add(toaster); onDispose { } }
    LgOverlay(visible = true) {
        LgToasterLayer(modifier, toaster, side, align, maxVisible, expanded, gather, onArrive, offset, title, labels, tint, blur, optics, width, content)
    }
}

@Composable
private fun LgToasterLayer(
    modifier: Modifier, toaster: LgToastQueue, side: LgSide, align: LgAlign, maxVisible: Int, expanded: Boolean, gather: Boolean, onArrive: ((Float, Float) -> Unit)?,
    offset: Dp, title: String?, labels: LgToastLabels, tint: Float, blur: Dp, optics: LgOptics, width: Dp, content: (@Composable RowScope.(LgToastItem) -> Unit)?,
) {
    val d = LocalDensity.current.density
    val root = LocalLgRoot.current
    val clock = remember { mutableLongStateOf(0L) }
    var listed by remember { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }
    val items = toaster.items
    val staying = items.filter { !it.ending }
    val active = staying.take(max(1, maxVisible))
    val open = expanded || (listed && active.size > 1)
    // A list of one is a toast: it closes by itself.
    LaunchedEffect(active.size) { if (active.size < 2) listed = false }
    // The frame clock: runs only while something is on a transition.
    val kick = remember { kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED) }
    LaunchedEffect(Unit) {
        while (true) {
            kick.receive()
            var go = true
            while (go) {
                withFrameMillis { now ->
                    clock.longValue = now
                    go = items.any { anyRunning(it, now) } || kick.tryReceive().isSuccess
                }
            }
        }
    }
    // Anything that changes the stack (a toast comes, goes, the list opens) starts the clock.
    LaunchedEffect(items.size, active.size, open, items.count { it.ending }) { kick.trySend(Unit) }

    val align2 = when (align) { LgAlign.Start -> Alignment.TopStart; LgAlign.Center -> Alignment.TopCenter; LgAlign.End -> Alignment.TopEnd }
    val boxAlign = when (side) {
        LgSide.Bottom -> when (align) { LgAlign.Start -> Alignment.BottomStart; LgAlign.Center -> Alignment.BottomCenter; LgAlign.End -> Alignment.BottomEnd }
        else -> align2
    }
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(offset), contentAlignment = boxAlign) {
        val ink = if ((root?.surface ?: Color.Black).luminance() > 0.5f) LgInk else Color.White
        ToastRegion(
            modifier, toaster, active, items, side, open, expanded, clock, kick, width, title, labels, tint, blur, optics, content, gather, onArrive,
            onList = { listed = it }, onPause = { paused = it }, paused = paused, ink = ink,
        )
    }
}

private fun anyRunning(it: LgToastItem, now: Long) =
    it.y.running(now) || it.scale.running(now) || it.h.running(now) || it.arriveA.running(now) || it.arriveS.running(now) || it.leave.running(now) ||
        it.swipeX.running(now) || it.swipeY.running(now) || it.inner.running(now) || it.ending

@Composable
private fun ToastRegion(
    modifier: Modifier, toaster: LgToastQueue, active: List<LgToastItem>, all: List<LgToastItem>, side: LgSide, open: Boolean, expanded: Boolean, clock: State<Long>,
    kick: kotlinx.coroutines.channels.Channel<Unit>, widthDp: Dp, title: String?, labels: LgToastLabels, tint: Float, blur: Dp, optics: LgOptics,
    content: (@Composable RowScope.(LgToastItem) -> Unit)?, gather: Boolean, onArrive: ((Float, Float) -> Unit)?,
    onList: (Boolean) -> Unit, onPause: (Boolean) -> Unit, paused: Boolean, ink: Color,
) {
    val d = LocalDensity.current.density
    val head = open && active.size > 1
    val regionH = remember { LgTw(0f) }
    val overlay = LocalLgOverlay.current
    val headerAlpha = remember { LgTw(0f) }
    // Order for display: the newest first (index 0 = the front toast); the ones on their way out keep the place they had.
    val display = active.reversed()
    val ending = all.filter { it.ending }
    val everyone = display + ending.filter { it !in display }
    val screenW by rememberUpdatedState((overlay?.wDp ?: 360f))
    val w = min(widthDp.value, screenW - 32f)

    Layout(
        content = {
            for (it in everyone) key(it.id) {
                Box(Modifier.layoutId(it.id)) { ToastView(it, toaster, kick, clock, content, tint, blur, optics, side, open, ink, paused) }
            }
            if (head || regionHeadKept(all, head)) Box(Modifier.layoutId(-1L)) {
                ToastHead(shown = head, side = side, title = title, labels = labels, expanded = expanded, ink = ink, blur = blur, onLess = { onList(false) }, onClear = { toaster.dismiss() })
            }
        },
        modifier = modifier
            .pointerInput(open, display.size) {
                // A press on the pile opens it (on a toast, not on one of its buttons, and not at the end of a swipe).
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent(PointerEventPass.Initial)
                        val c = e.changes.firstOrNull() ?: continue
                        if (c.type == PointerType.Mouse) when (e.type) { PointerEventType.Enter, PointerEventType.Move -> onPause(true); PointerEventType.Exit -> onPause(false) }
                        else { if (e.type == PointerEventType.Press) onPause(true) else if (e.type == PointerEventType.Release) onPause(false) }
                    }
                }
            }
            .pointerInput(open, display.size) { detectTapGestures(onTap = { if (!open && display.size >= 2) onList(true) }) },
    ) { ms, c ->
        val now = clock.value
        val wPx = (w * d).roundToInt()
        val gap = (GAP * d)
        val headPx = (if (head) HEAD else 0f) * d
        val byId = ms.associateBy { it.layoutId }
        // natural heights
        var stack = 0f
        val heights = FloatArray(display.size)
        display.forEachIndexed { i, it ->
            val m = byId[it.id]
            val nat = m?.maxIntrinsicHeight(wPx)?.toFloat() ?: it.natural
            it.natural = nat; heights[i] = nat; stack += nat
        }
        val n = display.size
        val front = if (n > 0) heights[0] else 0f
        val oT = if (open) 1f else 0f
        val regionTarget = if (n == 0) 0f else if (open) stack + (n - 1) * gap + headPx else front
        regionH.set(regionTarget, now); if (regionH.to == regionTarget && regionH.from == 0f && regionH.t0 == 0L) regionH.jump(regionTarget)
        val rh = regionH.value(now)
        var offsetSum = 0f
        val placed = ArrayList<Triple<androidx.compose.ui.layout.Placeable, Float, Float>>()
        display.forEachIndexed { i, it ->
            val hi = heights[i]
            val hT = if (i == 0) hi else lgLerp(front, hi, oT)
            val scT = 1f - (1f - oT) * i * 0.05f
            val yT = if (side == LgSide.Bottom) {
                val after = max(0, n - 1 - i)
                -(oT * (stack - offsetSum - hi + after * gap) + (1f - oT) * after * 10f * d)
            } else oT * (offsetSum + i * gap + headPx) + (1f - oT) * i * 10f * d
            offsetSum += hi
            if (!it.shown) {
                it.shown = true
                it.y.jump(yT); it.scale.jump(scT); it.h.jump(hT)
                val (time, easing) = lgSpringEasing(LgArrive.mass, LgArrive.stiffness, LgArrive.damping)
                it.arriveA.jump(0f); it.arriveA.set(1f, now, 200, EaseOut)
                it.arriveS.jump(LgArrive.from); it.arriveS.set(1f, now, (time * 1000).roundToInt().toLong(), easing)
                if (gather && i == 0 && onArrive != null && overlay != null) {
                    // The middle of where the toast will stand, in the window (dp).
                    onArrive((overlay.winX / d) + 0f, 0f)
                }
            } else { it.y.set(yT, now); it.scale.set(scT, now); it.h.set(hT, now) }
            it.front = i == 0
            // Remembered: the place it will keep while it leaves.
            it.restartTimer = it.restartTimer
            val hv = it.h.value(now).roundToInt().coerceAtLeast(1)
            val m = byId[it.id]!!
            val p = m.measure(Constraints.fixed(wPx, hv))
            val base = if (side == LgSide.Bottom) rh.roundToInt() - hv + it.y.value(now).roundToInt() else it.y.value(now).roundToInt()
            placed.add(Triple(p, it.swipeX.value(now) + 0f, base.toFloat() + it.swipeY.value(now)))
        }
        // the ones leaving stay where they were
        val leaving = ArrayList<Triple<androidx.compose.ui.layout.Placeable, Float, Float>>()
        ending.filter { it !in display }.forEach { it ->
            val m = byId[it.id] ?: return@forEach
            val hv = it.h.value(now).roundToInt().coerceAtLeast(1)
            val p = m.measure(Constraints.fixed(wPx, hv))
            val base = if (side == LgSide.Bottom) rh.roundToInt() - hv + it.y.value(now).roundToInt() else it.y.value(now).roundToInt()
            leaving.add(Triple(p, it.swipeX.value(now) + 0f, base.toFloat() + it.swipeY.value(now)))
        }
        val headM = byId[-1L]?.measure(Constraints.fixed(wPx, (ROW * d).roundToInt()))
        val total = max(rh.roundToInt(), 0)
        layout(wPx, total) {
            // z: the newest on top (placed last), then the header over them all.
            leaving.forEach { (p, x, y) -> p.place(x.roundToInt(), y.roundToInt(), 1f) }
            for (i in placed.indices.reversed()) { val (p, x, y) = placed[i]; p.place(x.roundToInt(), y.roundToInt(), (100 - i).toFloat()) }
            headM?.let { p ->
                val y = if (side == LgSide.Bottom) (total - (headPx - ROW * d + stack + (n - 1).coerceAtLeast(0) * gap)).roundToInt().coerceAtLeast(0).let { 0 } else 0
                p.place(0, if (side == LgSide.Bottom) 0 else y, 200f)
            }
        }
    }
}

private fun regionHeadKept(all: List<LgToastItem>, head: Boolean) = false

// ===================================================================================================== a toast

@Composable
private fun ToastView(
    item: LgToastItem, toaster: LgToastQueue, kick: kotlinx.coroutines.channels.Channel<Unit>, clock: State<Long>, renderer: (@Composable RowScope.(LgToastItem) -> Unit)?,
    tint: Float, blur: Dp, optics: LgOptics, side: LgSide, open: Boolean, ink: Color, paused: Boolean,
) {
    val d = LocalDensity.current.density
    val root = LocalLgRoot.current
    val g = remember { LgGlass() }
    if (root != null) g.surface = root.surface
    val dark = g.surface.luminance() <= 0.5f
    val toneInk = if (dark) Color.White else LgInk
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var hovered by remember { mutableStateOf(false) }

    // Timer: it leaves by itself (waiting while the pointer is on the stack).
    LaunchedEffect(item.restartTimer, item.durationMs, item.ending) {
        if (item.ending || item.durationMs <= 0L) return@LaunchedEffect
        var left = item.remaining.takeIf { it > 0 } ?: item.durationMs
        while (left > 0 && !item.ending) {
            if (paused || open) { delay(100); continue }
            delay(100); left -= 100; item.remaining = left
        }
        if (!item.ending) toaster.dismiss(item.id)
    }
    // Leaving: it goes where it stands (or off to the side it was swiped to), then is gone.
    LaunchedEffect(item.ending) {
        if (!item.ending) return@LaunchedEffect
        val now = clock.value
        item.leave.set(1f, now, (LgLeave.time * 1000).roundToInt().toLong(), EaseOut)
        kick.trySend(Unit)
        delay(if (item.swipeDir != 0) 300L else (LgLeave.time * 1000).toLong() + 20L)
        toaster.remove(item)
    }

    // Swipe (UI SDK): along the side it stands on (and towards the nearest edge), by finger or pen; a short one springs back.
    val towardsX = if (side == LgSide.Top || side == LgSide.Bottom) 1 else 1
    Box(
        Modifier
            .graphicsLayer {
                val now = clock.value
                val lv = item.leave.value(now)
                alpha = (item.arriveA.value(now) * (1f - lv)).coerceIn(0f, 1f)
                val s = item.scale.value(now) * item.arriveS.value(now) * (1f + (LgLeave.scale - 1f) * lv)
                scaleX = s; scaleY = s
                transformOrigin = TransformOrigin(0.5f, 1f)
            }
            .lgSurfaceGlass(ToastShape, tint, blur, optics, LgShadow.Toast, state = g)
            .pointerInput(item) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = true)
                    var dx = 0f; var dy = 0f
                    var drag = false
                    val slop = 8f * density
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) {
                            if (drag) {
                                val lim = 56f * density
                                val now = clock.value
                                val away = when { dx > lim -> 1; dx < -lim && false -> -1; dy < -lim && side == LgSide.Top -> 2; dy > lim && side == LgSide.Bottom -> -2; else -> 0 }
                                if (away != 0) {
                                    item.swipeDir = away
                                    val wpx = size.width.toFloat(); val hpx = size.height.toFloat()
                                    when (away) { 1 -> item.swipeX.set(wpx * 1.1f, now, 300, SwipeEase); 2 -> item.swipeY.set(-hpx, now, 300, SwipeEase); -2 -> item.swipeY.set(hpx, now, 300, SwipeEase) }
                                    toaster.dismiss(item.id)
                                } else { item.swipeX.set(0f, now, 300, SwipeEase); item.swipeY.set(0f, now, 300, SwipeEase) }
                                kick.trySend(Unit)
                            }
                            break
                        }
                        dx += ch.position.x - ch.previousPosition.x; dy += ch.position.y - ch.previousPosition.y
                        if (!drag && (abs(dx) > slop || abs(dy) > slop)) drag = true
                        if (drag) {
                            ch.consume()
                            val now = clock.value
                            // (A drag: no transition.)
                            item.swipeX.jump(max(0f, dx)); item.swipeY.jump(if (side == LgSide.Top) min(0f, dy) else max(0f, dy))
                            kick.trySend(Unit)
                        }
                    }
                }
            }
            .onGloballyPositioned { }
    ) {
        // What the toast says: cut to its height; a toast behind the newest says nothing until the pile is opened into a list.
        val showAlpha = if (item.front || open) 1f else 0f
        Row(
            Modifier
                .fillMaxSize()
                .clip(ToastShape)
                .graphicsLayer {
                    val now = clock.value
                    alpha = if (item.front) 1f else showAlpha
                    val lv = item.leave.value(now)
                    val b = LgLeave.blur * d * LeaveBlurEase.transform(lv) * (if (lv > 0f) 1f else 0f)
                    renderEffect = if (b > 0.3f) BlurEffect(b, b, TileMode.Decal) else null
                }
                .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CompositionLocalProvider(LocalContentColor provides toneInk) {
                ProvideTextStyle(TextStyle(fontSize = 14.sp)) {
                    if (renderer != null) renderer(item) else DefaultToast(item, toneInk, dark, toaster)
                }
            }
        }
        // The close button in the toast's corner (a notification's cross): on a touch screen it is always there.
        if (item.front || open) ToastCorner(dark) { toaster.dismiss(item.id) }
    }
}

@Composable
private fun RowScope.DefaultToast(item: LgToastItem, ink: Color, dark: Boolean, toaster: LgToastQueue) {
    if (item.type != LgToastType.Default) LgToastIcon(item.type, ink)
    Column(Modifier.weight(1f).padding(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        item.title?.let { Text(it, fontWeight = FontWeight.SemiBold, lineHeight = 19.25.sp, overflow = TextOverflow.Ellipsis) }
        item.description?.let { Text(it, modifier = Modifier.alpha(0.7f), lineHeight = 19.25.sp) }
    }
    item.cancel?.let { c ->
        // plain text beside the action (-mx-1.5 px-2.5, 70%)
        LgPill(onClick = { c.onCancel(); toaster.dismiss(item.id) }, modifier = Modifier.padding(horizontal = (-6).dp).alpha(0.7f).lgPopupPick(), height = 32.dp, padH = 10.dp, textSize = 13.sp, bg = Color.Transparent, bgHover = Color.Transparent, fg = ink) { Text(c.label, maxLines = 1) }
    }
    item.action?.let { a ->
        LgPill(onClick = { a.onAction(); toaster.dismiss(item.id) }, modifier = Modifier.lgPopupPick(), height = 32.dp, padH = 14.dp, textSize = 13.sp, bg = ink.copy(alpha = 0.10f), bgHover = ink.copy(alpha = 0.15f), fg = ink) { Text(a.label, maxLines = 1) }
    }
}

/** The close button in a toast's corner: 22 dp, white (dark glass: neutral-800), a hairline and a soft shadow, -6 dp out of the corner. */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.ToastCorner(dark: Boolean, onClose: () -> Unit) {
    val bg = if (dark) Color(0xFF262626) else Color.White
    val fg = if (dark) Color(0xFFD4D4D4) else Color(0xFF525252)
    Box(
        Modifier
            .align(Alignment.TopStart)
            .padding(top = 0.dp)
            .graphicsLayer { translationX = -6f * density; translationY = -6f * density }
            .size(22.dp)
            .background(bg, RoundedCornerShape(percent = 50))
            .clickable(onClick = onClose),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(10.dp)) {
            val s = size.width / 24f
            val p = Path().apply { moveTo(6f * s, 6f * s); lineTo(18f * s, 18f * s); moveTo(18f * s, 6f * s); lineTo(6f * s, 18f * s) }
            drawPath(p, fg, style = Stroke(2.75f * s, cap = StrokeCap.Round))
        }
    }
}

// ===================================================================================================== icons

/** The icon of the toast's type (20 dp, 2 wide, round): a check, an i, a caution sign, a cross, a spinner. */
@Composable
fun LgToastIcon(type: LgToastType, color: Color, modifier: Modifier = Modifier) {
    val spin = rememberInfiniteTransition(label = "toast-spin").animateFloat(0f, 360f, infiniteRepeatable(tween(1000, easing = LinearEasing), RepeatMode.Restart), label = "spin")
    Canvas(modifier.size(20.dp)) {
        val s = size.width / 24f
        val st = Stroke(2f * s, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun p(f: Path.() -> Unit) = Path().apply(f)
        fun scaled(path: Path) = path
        when (type) {
            LgToastType.Success -> {
                drawCircle(color.copy(alpha = 0.35f), 9f * s, Offset(12f * s, 12f * s), style = st)
                drawPath(p { moveTo(8f * s, 12.5f * s); lineTo(10.75f * s, 15.25f * s); lineTo(16f * s, 9.5f * s) }, color, style = st)
            }
            LgToastType.Info -> {
                drawCircle(color.copy(alpha = 0.35f), 9f * s, Offset(12f * s, 12f * s), style = st)
                drawPath(p { moveTo(12f * s, 11f * s); lineTo(12f * s, 16.5f * s); moveTo(12f * s, 7.75f * s); lineTo(12f * s, 7.76f * s) }, color, style = st)
            }
            LgToastType.Warning -> {
                drawPath(p { moveTo(12f * s, 4.5f * s); lineTo(20.5f * s, 19f * s); lineTo(3.5f * s, 19f * s); close() }, color.copy(alpha = 0.35f), style = st)
                drawPath(p { moveTo(12f * s, 10.5f * s); lineTo(12f * s, 14.25f * s); moveTo(12f * s, 16.9f * s); lineTo(12f * s, 16.91f * s) }, color, style = st)
            }
            LgToastType.Error -> {
                drawCircle(color.copy(alpha = 0.35f), 9f * s, Offset(12f * s, 12f * s), style = st)
                drawPath(p { moveTo(9f * s, 9f * s); lineTo(15f * s, 15f * s); moveTo(15f * s, 9f * s); lineTo(9f * s, 15f * s) }, color, style = st)
            }
            LgToastType.Loading -> rotate(spin.value, Offset(12f * s, 12f * s)) {
                drawCircle(color.copy(alpha = 0.2f), 9f * s, Offset(12f * s, 12f * s), style = st)
                drawArc(color, 180f, 90f, false, Offset(3f * s, 3f * s), androidx.compose.ui.geometry.Size(18f * s, 18f * s), style = st)
            }
            LgToastType.Default -> {}
        }
    }
}

// ===================================================================================================== the header of an open list

/**
 * The header of an open list, as a notification centre has it: the list's name, a button that folds the list back into a pile,
 * and one that clears it. The clear button is a cross until the pointer or focus is on it; then it opens into its word, and the
 * other folds into an arrow. Both are small solid GlassButtons (tint 1). The row frosts the page behind it ([LgHaze]).
 */
@Composable
private fun ToastHead(shown: Boolean, side: LgSide, title: String?, labels: LgToastLabels, expanded: Boolean, ink: Color, blur: Dp, onLess: () -> Unit, onClear: () -> Unit) {
    var clearing by remember { mutableStateOf(false) }
    val fade = androidx.compose.animation.core.animateFloatAsState(if (shown) 1f else 0f, tween(300, easing = EaseOut), label = "head")
    val root = LocalLgRoot.current
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = fade.value }) {
        if (root != null) LgHazeLayer(root, blur)
        Row(Modifier.fillMaxSize().padding(start = 16.dp, end = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            CompositionLocalProvider(LocalContentColor provides ink) {
                Text(title ?: "", Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!expanded) {
                GlassButton(onClick = onLess, size = LgButtonSize.Sm, tint = 1f, pull = false, modifier = Modifier.padding(horizontal = 0.dp)) {
                    LgReveal(word = labels.less, wordShown = !clearing) { Canvas(Modifier.size(12.dp)) { arrow(this, side == LgSide.Top) } }
                }
            }
            GlassButton(
                onClick = onClear, size = LgButtonSize.Sm, tint = 1f, pull = false,
                modifier = Modifier.pointerInput(Unit) {
                    awaitPointerEventScope { while (true) { val e = awaitPointerEvent(PointerEventPass.Initial); if (e.type == PointerEventType.Enter) clearing = true; if (e.type == PointerEventType.Exit) clearing = false } }
                },
            ) {
                LgReveal(word = labels.clear, wordShown = clearing) {
                    Canvas(Modifier.size(12.dp)) {
                        val s = size.width / 24f
                        drawPath(Path().apply { moveTo(6f * s, 6f * s); lineTo(18f * s, 18f * s); moveTo(18f * s, 6f * s); lineTo(6f * s, 18f * s) }, Color.Unspecified.takeIf { false } ?: ink, style = Stroke(2.5f * s, cap = StrokeCap.Round))
                    }
                }
            }
        }
    }
}

private fun arrow(s: DrawScope, up: Boolean) {
    val k = s.size.width / 24f
    val path = Path().apply { if (up) { moveTo(6f * k, 15f * k); lineTo(12f * k, 9f * k); lineTo(18f * k, 15f * k) } else { moveTo(6f * k, 9f * k); lineTo(12f * k, 15f * k); lineTo(18f * k, 9f * k) } }
    s.drawPath(path, Color.White, style = Stroke(2.5f * k, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** glass-layer.tsx GlassReveal, reduced to what the header needs: a word or its icon, one folding into the other (300 ms). */
@Composable
private fun LgReveal(word: String, wordShown: Boolean, icon: @Composable () -> Unit) {
    androidx.compose.animation.AnimatedContent(
        targetState = wordShown,
        transitionSpec = { (androidx.compose.animation.fadeIn(tween(200)) togetherWith androidx.compose.animation.fadeOut(tween(150))) using androidx.compose.animation.SizeTransform(clip = false) { _, _ -> tween(300, easing = EaseOut) } },
        label = "reveal",
    ) { w -> if (w) Text(word, maxLines = 1) else icon() }
}

/**
 * HAZE: the page behind the header's row, frosted with no edge where the frost begins: [LgHaze.layers] layers of backdrop blur,
 * each more blurred than the one before it and begun a step further in (masked by two gradients), so the blur grows instead of
 * a blurred page fading in over a sharp one. Reaches [LgHaze.x] past the row's sides, [LgHaze.top] above it and [LgHaze.bottom] below.
 */
@Composable
private fun LgHazeLayer(root: LgRoot, blur: Dp) {
    val d = LocalDensity.current.density
    val n = max(1, LgHaze.layers)
    val layers = List(n) { rememberGraphicsLayer() }
    val origin = remember { floatArrayOf(0f, 0f) }
    val squares = (n * (n + 1) * (2 * n + 1)) / 6f
    val most = max(0f, blur.value * LgHaze.peak)
    Box(
        Modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .padding(0.dp)
            .onGloballyPositioned { val p = it.positionInWindow(); origin[0] = p.x; origin[1] = p.y }
            .drawWithContent {
                val x = LgHaze.x * d; val top = LgHaze.top * d; val bottom = LgHaze.bottom * d
                val w = size.width + 2 * x; val h = size.height + top + bottom
                translate(-x, -top) {
                    for (i in 0 until n) {
                        val sigma = (most * (i + 1) / sqrt(squares)) * d
                        val lw = w.roundToInt().coerceAtLeast(1); val lh = h.roundToInt().coerceAtLeast(1)
                        layers[i].record(size = IntSize(lw, lh)) { translate(root.sourceX - (origin[0] - x), root.sourceY - (origin[1] - top)) { drawLayer(root.layer) } }
                        layers[i].renderEffect = if (sigma > 0.3f) BlurEffect(sigma, sigma, TileMode.Clamp) else null
                        // the two masks, intersected: across (from nothing at the sides) and down (from nothing at the top)
                        drawIntoLayerMasked(layers[i], w, h, i, n, d)
                    }
                }
            },
    ) {}
}

private fun DrawScope.drawIntoLayerMasked(layer: androidx.compose.ui.graphics.layer.GraphicsLayer, w: Float, h: Float, i: Int, n: Int, d: Float) {
    fun at(length: Float, step: Int) = length * d * step / n
    val across = Brush.horizontalGradient(
        0f to Color.Transparent, (at(LgHaze.rampX, i) / w).coerceIn(0f, 1f) to Color.Transparent, (at(LgHaze.rampX, i + 1) / w).coerceIn(0f, 1f) to Color.Black,
        (1f - at(LgHaze.rampX, i + 1) / w).coerceIn(0f, 1f) to Color.Black, (1f - at(LgHaze.rampX, i) / w).coerceIn(0f, 1f) to Color.Transparent, 1f to Color.Transparent,
    )
    val down = Brush.verticalGradient(
        0f to Color.Transparent, (at(LgHaze.rampTop, i) / h).coerceIn(0f, 1f) to Color.Transparent, (at(LgHaze.rampTop, i + 1) / h).coerceIn(0f, 1f) to Color.Black, 1f to Color.Black,
    )
    // Each layer is drawn on its own offscreen buffer and masked, so the masks do not eat the layers below.
    drawContext.canvas.saveLayer(androidx.compose.ui.geometry.Rect(0f, 0f, w, h), androidx.compose.ui.graphics.Paint())
    drawLayer(layer)
    drawRect(across, blendMode = BlendMode.DstIn, size = androidx.compose.ui.geometry.Size(w, h))
    drawRect(down, blendMode = BlendMode.DstIn, size = androidx.compose.ui.geometry.Size(w, h))
    drawContext.canvas.restore()
}
