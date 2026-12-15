package home.sai.ink.lg

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * glass-search.tsx. A search field that looks in several layers at once and opens into its results, one body of liquid glass
 * throughout. Left empty and waited on, the layers bud off its end as droplets (the engine's BUD, [LgDropletDriver]); typed
 * in, they melt back in, the best match completes the text and the field grows down into its results; a layer that takes a
 * while joins the list when it answers. The behaviour the kit takes from UI SDK's Command (the list, the highlight and arrow
 * keys, Enter, the announcements, ARIA) is written here: BasicTextField + IME action, arrow keys on a hardware keyboard,
 * Compose semantics and a polite live region for the result counts.
 *
 * Differences (Compose has no overflow):
 *  - The field grows IN FLOW by default (its layout height is the animated height: what is below moves down). The kit's host
 *    is absolute (the list lies over what is below); `overlay = true` reports a fixed 48 dp height instead, but Compose only
 *    delivers touches inside the parent's bounds, so use it only inside a parent that is tall enough.
 *  - `search(query, signal)` is a suspend function; the AbortSignal is [LgAbortSignal] (and the coroutine is cancelled).
 *  - `onAction` is a suspend lambda: "pending" until it returns, then the field empties (a thrown error keeps the text).
 *  - Layer icons are composables sized by the field (20 dp in rows, 14 dp in chips, 20 dp in droplets).
 */

data class LgSearchItem(
    /** Identifies the result inside its layer. */
    val value: String,
    /** The text shown, and what typing is matched against. */
    val label: String,
    /** A second, quieter line under the label. */
    val description: String? = null,
    /** Default: its layer's icon. */
    val icon: (@Composable () -> Unit)? = null,
    /** More words typing matches. */
    val keywords: List<String> = emptyList(),
    val disabled: Boolean = false,
)

/** An AbortSignal: [search] is aborted when the text changes. */
class LgAbortSignal {
    @Volatile var aborted = false
        private set
    private val listeners = ArrayList<() -> Unit>()
    fun onAbort(l: () -> Unit) { synchronized(listeners) { if (aborted) l() else listeners.add(l) } }
    internal fun abort() { synchronized(listeners) { if (aborted) return; aborted = true; listeners.forEach { it() }; listeners.clear() } }
}

class LgSearchLayer(
    val value: String,
    /** Names the layer: its droplet's and its chip's accessible name, and the chip's text. */
    val label: String,
    val icon: @Composable () -> Unit,
    /** Results known up front. Typing ranks them. */
    val items: List<LgSearchItem>? = null,
    /** Results that take a while: called with what was typed, aborted when it changes; what it returns is ranked, not filtered again. */
    val search: (suspend (query: String, signal: LgAbortSignal) -> List<LgSearchItem>)? = null,
)

/** glass-search.tsx `SEARCH` and `SEARCH_QUICK`: the field's own timing and measures. These values are the look. */
object LgSearch {
    const val HEIGHT = 48f
    const val DROPLETS = 4
    class Spring3(val mass: Float, val stiffness: Float, val damping: Float)
    /** The gap between droplets, and between the field and the first one (dp). */
    const val GAP = 8f
    /** The field keeps at least this much of itself (dp) when its droplets are out: fewer come out of a narrow one. */
    const val BODY_MIN = 120f
    val opening = Spring3(7f, 586f, 132f)
    val closing = Spring3(4f, 307f, 132f)
    /** Typed in while its droplets are out, the field takes them back in first: it opens this much later (ms). */
    const val MELT_MS = 91L
    const val ROW_MS = 500
    const val ROW_BACK_MS = 248
    const val ICON_FROM = 0.7f
    const val ICON_TO = 0.99f
    const val ICON_SCALE = 0.4f
    const val ICON_BLUR = 7f
    const val FLOW_SPEED = 44f
    const val FLOW_GAP = 40f
    const val ARRIVE_MS = 149
    const val ARRIVE_SCALE = 1.1f
    // SEARCH_QUICK (Emil Kowalski's time for a list that opens)
    val quickOpening = Spring3(1f, 545f, 47f)
    val quickClosing = Spring3(1f, 841f, 58f)
    const val QUICK_ROW_MS = 250
    const val QUICK_ROW_BACK_MS = 200
}

private val MARKS = Regex("[\\u0300-\\u036f]")
private val WORDS = Regex("[\\s\\-_./]+")

/** Letters compare without case or accents (c with cedilla = c, dotted I = i), so "sik" finds "Sikayet". */
private fun fold(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKD).replace(MARKS, "").replace('ı', 'i').lowercase(Locale.ROOT)

/** How well a result answers what was typed: 0 = not at all. The start of the label counts most, then the start of a word, then anywhere, then a keyword. */
private fun rank(item: LgSearchItem, typed: String): Int {
    if (typed.isEmpty()) return 1
    val text = fold(item.label)
    if (text.startsWith(typed)) return 5
    if (text.split(WORDS).any { it.startsWith(typed) }) return 4
    if (text.contains(typed)) return 3
    if (item.keywords.any { fold(it).contains(typed) }) return 2
    return 0
}

private class SRow(val key: String, val item: LgSearchItem, val layer: LgSearchLayer, val score: Int)
private class Shown(val rows: List<SRow>, val chips: List<LgSearchLayer>, val root: Boolean)

private val Ease = androidx.compose.animation.core.CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)

@Composable
fun GlassSearch(
    layers: List<LgSearchLayer>,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    /** Runs when a result is chosen (Enter on the highlighted one, or a press). Stays pending until it returns; then the field empties. */
    onAction: (suspend (LgSearchItem, LgSearchLayer) -> Unit)? = null,
    onQueryChange: ((String) -> Unit)? = null,
    /** The layer the field looks in alone at first (its `value`). Default: every layer. */
    defaultLayer: String? = null,
    onLayerChange: ((String?) -> Unit)? = null,
    /** How long the empty field waits, under focus or the pointer, before its layers bud off, in ms. */
    layersAfter: Int = 2000,
    /** Play the field's arrival when it mounts: it comes in a little large, out of a blur. For a field that is summoned. */
    arrive: Boolean = false,
    /** Shown when nothing matches. */
    empty: String = "No results",
    /** The most results listed at once. */
    limit: Int = 50,
    material: LgMaterial = LgMaterial.Clear,
    tint: Float = 0.74f,
    blur: Dp = 3.5.dp,
    optics: LgOptics? = null,
    /** Tinted glass: the host's `bg-*` colour. */
    fill: Color = Color.White,
    /** `quick`: the field grows into its results in 250 ms and shuts in 200, not about 640 ms and 1.6 s. */
    tempo: LgTempo = LgTempo.Default,
    /** Its width (w-80 = 320 dp); [Dp.Unspecified] leaves the width to [modifier]. */
    width: Dp = 320.dp,
    overlay: Boolean = false,
) {
    val root = LocalLgRoot.current
    val d = LocalDensity.current.density
    val still = root?.still ?: false
    val quick = tempo == LgTempo.Quick
    val glass = remember(optics) { LgFieldGlass.merge(optics) }
    val g = remember { LgGlass() }
    if (root != null) g.surface = root.surface
    g.material = material
    val darkPage = (0.2126f * g.surface.red + 0.7152f * g.surface.green + 0.0722f * g.surface.blue) <= 0.5f
    val tone = if (material == LgMaterial.Tinted) Color.White else if (root != null) g.toneColor() else if (darkPage) Color.White else LgNeutral900
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()

    var query by remember { mutableStateOf("") }
    var layer by remember { mutableStateOf(defaultLayer) }
    val chosen = layers.firstOrNull { it.value == layer }
    // Looking: something is typed, or one layer is chosen (it lists what it has).
    val active = query != "" || chosen != null

    fun focusField() { try { focus.requestFocus() } catch (_: IllegalStateException) { } }
    fun pick(next: String?) { layer = next; onLayerChange?.invoke(next); focusField() }
    fun type(next: String) { query = next; onQueryChange?.invoke(next) }

    // Layers that answer later. What one sent last stays listed until its next answer arrives.
    var remote by remember { mutableStateOf<Map<String, List<LgSearchItem>>>(emptyMap()) }
    var waiting by remember { mutableIntStateOf(0) }
    val generation = remember { intArrayOf(0) }
    val layersNow by rememberUpdatedState(layers)
    LaunchedEffect(query, layer, active) {
        if (!active) { remote = emptyMap(); return@LaunchedEffect }
        val asked = layersNow.filter { it.search != null && (layer == null || it.value == layer) }
        if (asked.isEmpty()) return@LaunchedEffect
        val mine = ++generation[0]
        val signal = LgAbortSignal()
        waiting = asked.size
        try {
            coroutineScope {
                for (l in asked) launch {
                    try {
                        val items = l.search!!(query, signal)
                        if (generation[0] == mine && !signal.aborted) remote = remote + (l.value to items)
                    } catch (e: CancellationException) { throw e } catch (_: Throwable) { } finally {
                        if (generation[0] == mine) waiting -= 1
                    }
                }
            }
        } finally {
            signal.abort()
            if (generation[0] == mine) waiting = 0
        }
    }

    val computed = remember(active, query, layers, chosen, remote, limit) {
        if (!active) Pair(emptyList<SRow>(), emptySet<LgSearchLayer>())
        else {
            val typed = fold(query.trim())
            val seen = HashSet<String>()
            val found = ArrayList<SRow>()
            for (l in layers) {
                if (chosen != null && l !== chosen) continue
                val own = (l.items ?: emptyList()).map { Pair(it, rank(it, typed)) }
                // A layer that searched for itself has matched already: its results are only ranked.
                val sent = (remote[l.value] ?: emptyList()).map { Pair(it, max(1, rank(it, typed))) }
                for ((item, score) in own + sent) {
                    val key = "${l.value}:${item.value}"
                    if (score <= 0 || !seen.add(key)) continue
                    found.add(SRow(key, item, l, score))
                }
            }
            // The best first; equals keep the layers' order. Every layer that answered is named, also one whose results the limit left out.
            Pair(found.sortedByDescending { it.score }.take(max(1, limit)), found.map { it.layer }.toSet())
        }
    }
    val rows = computed.first
    val answered = computed.second
    // The layers that answered, as chips: a press narrows the search to one.
    val chips = if (chosen != null) emptyList() else layers.filter { it in answered }
    val top = rows.firstOrNull()
    // The best match completes what is typed, when it begins with it.
    val completion = if (top != null && query.isNotEmpty() && query.length < 32 && top.item.label.length > query.length && fold(top.item.label.substring(0, query.length)) == fold(query)) top.item.label.substring(query.length) else ""

    val loading = waiting > 0
    val open = active && (rows.isNotEmpty() || !loading)
    // Closing, the results stay in the glass until it has shut over them: the edge cuts them, they do not fade.
    val track = remember { booleanArrayOf(open) }
    var leaving by remember { mutableStateOf(false) }
    if (track[0] != open) { track[0] = open; leaving = !open }
    val last = remember { arrayOfNulls<Shown>(1) }
    if (open) last[0] = Shown(rows, chips, chosen == null)
    val shown = if (open) Shown(rows, chips, chosen == null) else (last[0] ?: Shown(rows, chips, chosen == null))

    // The results' own height: the field grows by it. And the field's width: it decides how many droplets fit.
    var bodyH by remember { mutableFloatStateOf(0f) }
    var hostWidth by remember { mutableFloatStateOf(0f) }

    // The layers bud off once the empty field has been waited on, under focus or the pointer.
    var focused by remember { mutableStateOf(false) }
    var hovered by remember { mutableStateOf(false) }
    var rested by remember { mutableStateOf(false) }
    // As many droplets as leave the field room to type in; fewer than two are none (the chips still name every layer).
    val fit = min(LgSearch.DROPLETS, floor((hostWidth - LgSearch.BODY_MIN) / (LgSearch.HEIGHT + LgSearch.GAP)).toInt())
    val droplets = if (layers.size > 1 && fit > 1) layers.take(fit) else emptyList()
    val waitable = (focused || hovered) && !active && droplets.isNotEmpty()
    LaunchedEffect(waitable, layersAfter) {
        if (!waitable) { rested = false; return@LaunchedEffect }
        delay(max(0, layersAfter).toLong())
        rested = true
    }
    val apart = waitable && rested
    val room = droplets.size * (LgSearch.HEIGHT + LgSearch.GAP)
    // The droplets on their way back in: the body is still short of its end, so the field waits for it before it opens.
    val wasApart = remember { booleanArrayOf(apart) }
    var melting by remember { mutableStateOf(false) }
    if (wasApart[0] != apart) { wasApart[0] = apart; melting = !apart }
    LaunchedEffect(melting) { if (melting) { delay(LgSearch.MELT_MS); melting = false } }

    // The field's height rides a spring: it grows into its results once the droplets are back in, and shuts over them.
    var hostH by remember { mutableFloatStateOf(LgSearch.HEIGHT) }
    var clipH by remember { mutableFloatStateOf(LgSearch.HEIGHT) }
    val tall = remember { LgSpring(LgSearch.HEIGHT) }
    val goal = LgSearch.HEIGHT + (if (open && !melting) bodyH else 0f)
    LaunchedEffect(goal, open, quick) {
        fun land() { tall.x = goal; tall.v = 0f; hostH = goal; clipH = goal; if (!open) leaving = false }
        if (still) { land(); return@LaunchedEffect }
        // Already open and at rest, or open and the results are gone: the new height at once (a key is pressed many times).
        val growing = abs(tall.v) > 0.5f
        if (open && !growing && tall.x > LgSearch.HEIGHT + 0.5f) { land(); return@LaunchedEffect }
        val p = if (quick) (if (open) LgSearch.quickOpening else LgSearch.quickClosing) else (if (open) LgSearch.opening else LgSearch.closing)
        val m = max(0.05f, p.mass); val k = max(1f, p.stiffness)
        val omega = sqrt(k / m); val zeta = max(0.05f, p.damping) / (2f * sqrt(k * m))
        var lastNs = 0L
        while (true) {
            var moving = false
            androidx.compose.runtime.withFrameNanos { now ->
                val dt = if (lastNs == 0L) 1f / 60f else (now - lastNs) / 1e9f
                lastNs = now
                moving = lgStepSpring(tall, goal, omega, zeta, min(dt, 1f / 30f))
                // What cuts the results stays a frame behind the host, so they never show past the glass on a frame the glass is late for.
                clipH = hostH
                // A swing past the shut field is held just short of it: the field never thins to a line.
                hostH = max(LgSearch.HEIGHT * 0.85f, tall.x)
            }
            if (!moving) { land(); break }
        }
    }

    // The droplets: the engine's droplet driver, on the glass's own frame.
    val driver = remember { LgDropletDriver() }
    driver.count = droplets.size
    driver.apart = apart
    driver.element = LgSearch.HEIGHT; driver.pitch = LgSearch.HEIGHT + LgSearch.GAP
    driver.hostW = hostWidth
    SideEffect {
        g.lensOverride = { gg, m -> driver.fill(gg, m) }
        g.extraStep = { dt, st -> driver.step(dt, st) }
    }
    LaunchedEffect(apart, droplets.size) { g.wake?.invoke(); g.invalidate() }

    // Keyboard
    var tfv by remember { mutableStateOf(TextFieldValue("")) }
    val field = if (tfv.text == query) tfv else TextFieldValue(query, TextRange(query.length))
    var highlighted by remember { mutableStateOf<String?>(null) }
    val hiKey = highlighted?.takeIf { k -> rows.any { it.key == k } } ?: rows.firstOrNull { !it.item.disabled }?.key
    var pending by remember { mutableStateOf<String?>(null) }
    fun run(row: SRow) {
        if (row.item.disabled || pending != null) return
        scope.launch {
            pending = row.key
            try {
                onAction?.invoke(row.item, row.layer)
                // The result is found: the field empties once its action has settled (a failed one keeps the text).
                type("")
            } catch (e: CancellationException) { throw e } catch (_: Throwable) { } finally { pending = null }
        }
    }
    fun move(by: Int) {
        val ok = rows.filter { !it.item.disabled }
        if (ok.isEmpty()) return
        val at = ok.indexOfFirst { it.key == hiKey }
        highlighted = ok[(if (at < 0) (if (by > 0) 0 else ok.size - 1) else (at + by + ok.size) % ok.size)].key
    }

    // Placeholder: the field's own text, so one too long for the field can flow through it.
    val measurer = rememberTextMeasurer()
    val fieldStyle = TextStyle(color = tone, fontSize = 16.sp, fontWeight = FontWeight.Medium)
    val phStyle = fieldStyle.copy(fontWeight = FontWeight.Normal, color = tone.copy(alpha = 0.5f))
    var roomW by remember { mutableFloatStateOf(0f) }
    val phW = remember(placeholder, d) { if (placeholder == null) 0f else measurer.measure(placeholder, phStyle.copy(color = Color.Unspecified)).size.width / d }
    val flow = if (placeholder != null && phW > roomW + 0.5f && roomW > 0f) phW else 0f

    // The row's end padding follows the field's end: over this long as the droplets come out, and this long as they go back in.
    val rowMs = if (quick) (if (apart) LgSearch.QUICK_ROW_MS else LgSearch.QUICK_ROW_BACK_MS) else (if (apart) LgSearch.ROW_MS else LgSearch.ROW_BACK_MS)
    val endPad by animateDpAsState(if (apart) (room + 8f).dp else 14.dp, tween(if (still) 0 else rowMs, easing = Ease), label = "lg-search-row")

    // Result counts, announced after typing pauses.
    var announce by remember { mutableStateOf("") }
    LaunchedEffect(rows.size, loading, open, query) {
        delay(450)
        announce = if (!active) "" else if (rows.isEmpty() && !loading) empty else "${rows.size} results"
    }
    val bring = remember { BringIntoViewRequester() }
    LaunchedEffect(open, bodyH) { if (open) bring.bringIntoView() }

    // arrive: it comes in a little large, out of a blur (glass-search-in, 149 ms cubic-bezier(.2,.9,.3,1.12)).
    val arrival = remember { androidx.compose.animation.core.Animatable(if (arrive) 0f else 1f) }
    LaunchedEffect(arrive) { if (arrive) arrival.animateTo(1f, tween(if (still) 150 else LgSearch.ARRIVE_MS, easing = if (still) Ease else androidx.compose.animation.core.CubicBezierEasing(0.2f, 0.9f, 0.3f, 1.12f))) }

    val glassOn = LgShaderRepo.supported && root != null
    val fallbackLook = if (material == LgMaterial.Tinted) LgFallback.tinted(fill) else LgFieldGlass.fallback(darkPage)
    val interaction = remember { MutableInteractionSource() }

    CompositionLocalProvider(LocalContentColor provides tone) {
        Box(
            modifier
                .then(if (width != Dp.Unspecified) Modifier.width(width) else Modifier)
                .zIndex(if (open || leaving) 20f else 0f)
                .graphicsLayer {
                    val a = arrival.value
                    if (a < 1f) {
                        val sc = LgSearch.ARRIVE_SCALE + (1f - LgSearch.ARRIVE_SCALE) * a
                        scaleX = sc; scaleY = sc
                        alpha = a.coerceIn(0f, 1f)
                        val b = if (still) 0f else 4f * (1f - a.coerceIn(0f, 1f)) * density
                        if (b > 0.3f) renderEffect = BlurEffect(b, b, TileMode.Decal)
                        compositingStrategy = CompositingStrategy.Offscreen
                    }
                }
                .onFocusChanged { focused = it.hasFocus }
                .layout { measurable, constraints ->
                    val p = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
                    val h = if (overlay) (LgSearch.HEIGHT * density).roundToInt() else p.height
                    layout(p.width, h) { p.place(0, 0) }
                },
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .layout { measurable, constraints ->
                        val hpx = (hostH * density).roundToInt()
                        val p = measurable.measure(constraints.copy(minHeight = hpx, maxHeight = hpx))
                        layout(p.width, hpx) { p.place(0, 0) }
                    }
                    .onSizeChanged { hostWidth = it.width / d }
                    .bringIntoViewRequester(bring)
                    .liquidGlass(
                        shape = RoundedCornerShape(24.dp), material = material, tint = tint, blur = blur, optics = glass, fill = fill,
                        swell = false, pull = false, restHeight = LgSearch.HEIGHT.dp, fallback = fallbackLook, state = g,
                    )
                    // A press on the field's own glass (not on a button or a result) goes to the text.
                    .pointerInput(Unit) { detectTapGestures(onPress = { focusField(); keyboard?.show() }) }
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val e = awaitPointerEvent()
                                val c = e.changes.firstOrNull() ?: continue
                                if (c.type != PointerType.Mouse) continue
                                if (e.type == PointerEventType.Enter || e.type == PointerEventType.Move) hovered = true
                                else if (e.type == PointerEventType.Exit) hovered = false
                            }
                        }
                    },
            ) {
                // The clip: it cuts the results at the field's edge (overflow-hidden, rounded-inherit).
                Box(
                    Modifier
                        .fillMaxWidth()
                        .layout { measurable, constraints ->
                            val hpx = (clipH * density).roundToInt()
                            val p = measurable.measure(constraints.copy(minHeight = hpx, maxHeight = hpx))
                            layout(p.width, hpx) { p.place(0, 0) }
                        }
                        .clip(RoundedCornerShape(24.dp)),
                ) {
                    Column(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true)) {
                        Row(
                            Modifier.fillMaxWidth().height(LgSearch.HEIGHT.dp).padding(start = 16.dp, end = endPad),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            SearchLens(Modifier.size(18.dp), tone.copy(alpha = 0.6f))
                            if (chosen != null) {
                                Chip(chosen, tone, selected = true, onClick = { pick(null) })
                            }
                            Box(Modifier.weight(1f).fillMaxSize().onSizeChanged { roomW = it.width / d }) {
                                BasicTextField(
                                    value = field,
                                    onValueChange = { tfv = it; if (it.text != query) type(it.text) },
                                    textStyle = fieldStyle, cursorBrush = SolidColor(tone), singleLine = true,
                                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Text, imeAction = ImeAction.Search),
                                    keyboardActions = KeyboardActions(onSearch = { rows.firstOrNull { it.key == hiKey }?.let { run(it) } }),
                                    modifier = Modifier.fillMaxSize().focusRequester(focus)
                                        .semantics {
                                            contentDescription = label
                                            role = Role.DropdownList
                                            stateDescription = if (open) "expanded" else "collapsed"
                                        }
                                        .onPreviewKeyEvent { e ->
                                            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                            val atEnd = field.selection.start == query.length && field.selection.end == query.length
                                            if (completion.isNotEmpty() && top != null && ((e.key == Key.Tab && !e.isShiftPressed) || (e.key == Key.DirectionRight && atEnd))) { type(top.item.label); true }
                                            else if (e.key == Key.Backspace && query.isEmpty() && chosen != null) { pick(null); true }
                                            else if (e.key == Key.Escape && (query.isNotEmpty() || chosen != null)) { if (query.isNotEmpty()) type("") else pick(null); true }
                                            else if (e.key == Key.DirectionDown && rows.isNotEmpty()) { move(1); true }
                                            else if (e.key == Key.DirectionUp && rows.isNotEmpty()) { move(-1); true }
                                            else false
                                        },
                                )
                                // The placeholder, drawn here: still while it fits, flowing without end while it does not.
                                if (placeholder != null && query.isEmpty()) {
                                    Box(Modifier.fillMaxSize().clearAndSetSemantics { }, contentAlignment = Alignment.CenterStart) {
                                        if (flow > 0f) Marquee(placeholder, phStyle, flow)
                                        else Text(placeholder, style = phStyle, maxLines = 1, softWrap = false)
                                    }
                                }
                                if (completion.isNotEmpty() && top != null) {
                                    Row(Modifier.fillMaxSize().clearAndSetSemantics { }, verticalAlignment = Alignment.CenterVertically) {
                                        Text(query, style = fieldStyle.copy(color = Color.Transparent), maxLines = 1, softWrap = false)
                                        Text(completion, style = fieldStyle, maxLines = 1, softWrap = false, modifier = Modifier.background(tone.copy(alpha = 0.15f), RoundedCornerShape(5.dp)))
                                        Text(" — ${top.layer.label}", style = fieldStyle.copy(fontWeight = FontWeight.Normal, color = tone.copy(alpha = 0.5f)), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                            // The best match's icon, at the field's end once the field has it back.
                            if (open && top != null && !melting) {
                                androidx.compose.runtime.key(top.key) { Box(Modifier.size(24.dp).clearAndSetSemantics { }, contentAlignment = Alignment.Center) { Box(Modifier.size(20.dp)) { (top.item.icon ?: top.layer.icon)() } } }
                            }
                        }
                        Column(Modifier.fillMaxWidth().onSizeChanged { bodyH = it.height / d }) {
                            if (open || leaving) Box(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(1.dp).background(tone.copy(alpha = 0.10f)).clearAndSetSemantics { })
                            if ((open || leaving) && shown.chips.size > 1) {
                                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    for (l in shown.chips) Chip(l, tone, selected = false, enabled = open, onClick = { pick(l.value) })
                                }
                            }
                            val listMax = min(320f, LocalConfiguration.current.screenHeightDp * 0.6f).dp
                            Column(
                                Modifier.fillMaxWidth().heightIn(max = listMax).verticalScroll(rememberScrollState())
                                    .padding(if (open && rows.isNotEmpty()) 6.dp else 0.dp),
                            ) {
                                if (open) for (row in rows) {
                                    SearchRow(row, shown.root, tone, highlighted = row.key == hiKey, pending = row.key == pending, interaction = interaction,
                                        onHover = { highlighted = row.key }, onClick = { run(row) })
                                }
                            }
                            // Shut over: the same rows as a picture, out of the keyboard's and the reader's way.
                            if (leaving && shown.rows.isNotEmpty()) {
                                Column(Modifier.fillMaxWidth().heightIn(max = listMax).padding(6.dp).clearAndSetSemantics { }) {
                                    for ((i, row) in shown.rows.withIndex()) SearchRow(row, shown.root, tone, highlighted = i == 0, pending = false, interaction = null, onHover = null, onClick = null)
                                }
                            }
                            if (open && !loading && rows.isEmpty()) {
                                Text(empty, fontSize = 14.sp, color = tone.copy(alpha = 0.6f), textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp))
                            }
                        }
                    }
                }
                // The layers, as droplets at the field's end. The glass draws them; each button rides with its droplet, and its
                // icon fades up, grows from its centre and clears as the droplet lands.
                for ((i, l) in droplets.withIndex()) {
                    val ride = driver.ride[i]
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = (-(droplets.size - 1 - i) * (LgSearch.HEIGHT + LgSearch.GAP)).dp)
                            .size(LgSearch.HEIGHT.dp)
                            .graphicsLayer { translationX = ride.dx * density; scaleX = ride.size; scaleY = ride.size }
                            .then(if (!glassOn && apart) Modifier.clip(CircleShape).background(fallbackLook.fill).border(1.dp, fallbackLook.border ?: Color.Transparent, CircleShape) else Modifier)
                            .then(
                                if (apart) Modifier.clickable(interaction, null, role = Role.Button, onClickLabel = l.label) { pick(l.value) }.semantics { contentDescription = l.label; selected = false }
                                else Modifier.clearAndSetSemantics { },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.size(20.dp).graphicsLayer {
                                val f = lgClamp((ride.out - LgSearch.ICON_FROM) / max(0.01f, LgSearch.ICON_TO - LgSearch.ICON_FROM))
                                alpha = f
                                val sc = LgSearch.ICON_SCALE + (1f - LgSearch.ICON_SCALE) * f
                                scaleX = sc; scaleY = sc
                                val b = (1f - f) * LgSearch.ICON_BLUR * density
                                renderEffect = if (b > 0.3f) BlurEffect(b, b, TileMode.Decal) else null
                            },
                            contentAlignment = Alignment.Center,
                        ) { l.icon() }
                    }
                }
            }
            // The field's announcement of its result counts (a polite live region).
            Box(Modifier.size(0.dp).semantics { liveRegion = LiveRegionMode.Polite; contentDescription = announce })
        }
    }
}

/** glass-search.tsx `Lens` (the magnifier at the field's start): circle (11, 11, 7) and a stroke to the corner, 24-unit box. */
@Composable
private fun SearchLens(modifier: Modifier, color: Color) {
    Canvas(modifier) {
        withTransform({ scale(this.size.width / 24f, this.size.height / 24f, Offset.Zero) }) {
            val stroke = Stroke(width = 2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawCircle(color, 7f, Offset(11f, 11f), style = stroke)
            drawPath(Path().apply { moveTo(20f, 20f); relativeLineTo(-3.5f, -3.5f) }, color, style = stroke)
        }
    }
}

/** The layer chip (h-7, rounded-full, bg-current/10, pr-2.5 pl-2, 13 px medium, icon 14). `selected`: the chosen layer shown in the field. */
@Composable
private fun Chip(l: LgSearchLayer, tone: Color, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier
            .height(28.dp)
            .background(tone.copy(alpha = 0.10f), RoundedCornerShape(percent = 50))
            .clickable(interaction, null, enabled = enabled, role = Role.Button, onClickLabel = l.label, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = l.label; this.selected = selected }
            .padding(start = 8.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(14.dp), contentAlignment = Alignment.Center) { l.icon() }
        Text(l.label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = tone, maxLines = 1, softWrap = false)
    }
}

/** One result: icon, label (+ description), the layer's name in the root list. min-h-11, rounded-2xl, px 10 py 6; highlighted = bg-current/10. */
@Composable
private fun SearchRow(
    row: SRow, rootList: Boolean, tone: Color, highlighted: Boolean, pending: Boolean, interaction: MutableInteractionSource?,
    onHover: (() -> Unit)?, onClick: (() -> Unit)?,
) {
    val disabled = row.item.disabled
    var m = Modifier
        .fillMaxWidth()
        .heightIn(min = 44.dp)
        .background(if (highlighted) tone.copy(alpha = 0.10f) else Color.Transparent, RoundedCornerShape(16.dp))
        .graphicsLayer { alpha = if (disabled) 0.4f else if (pending) 0.6f else 1f }
    if (onClick != null && interaction != null) {
        m = m.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val e = awaitPointerEvent()
                    val c = e.changes.firstOrNull() ?: continue
                    if (c.type == PointerType.Mouse && (e.type == PointerEventType.Enter || e.type == PointerEventType.Move)) onHover?.invoke()
                }
            }
        }.clickable(interaction, null, enabled = !disabled, role = Role.Button, onClickLabel = row.item.label, onClick = onClick)
            .semantics(mergeDescendants = true) { selected = highlighted }
    }
    Row(m.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(28.dp).clearAndSetSemantics { }, contentAlignment = Alignment.Center) { Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) { (row.item.icon ?: row.layer.icon)() } }
        Column(Modifier.weight(1f)) {
            Text(row.item.label, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, color = tone, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (row.item.description != null) Text(row.item.description, fontSize = 12.sp, lineHeight = 16.sp, color = tone.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (rootList) Text(row.layer.label, fontSize = 12.sp, color = tone.copy(alpha = 0.5f), maxLines = 1, modifier = Modifier.padding(end = 4.dp))
    }
}

/** A placeholder too long for the field flows through it at FLOW_SPEED dp/s, its two copies FLOW_GAP apart, fading out at both ends. */
@Composable
private fun Marquee(text: String, style: TextStyle, textW: Float) {
    val travel = textW + LgSearch.FLOW_GAP
    val t = rememberInfiniteTransition(label = "lg-search-flow")
    val off by t.animateFloat(0f, travel, infiniteRepeatable(tween(((travel / max(1f, LgSearch.FLOW_SPEED)) * 1000f).roundToInt(), easing = LinearEasing)), label = "off")
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val f = (14.dp.toPx() / size.width).coerceIn(0f, 0.5f)
                drawRect(
                    Brush.horizontalGradient(0f to Color.Transparent, f to Color.Black, (1f - f) to Color.Black, 1f to Color.Transparent),
                    blendMode = BlendMode.DstIn,
                )
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(Modifier.wrapContentWidth(Alignment.Start, unbounded = true).offset { IntOffset2(-off * density) }) {
            for (half in 0..1) Text(text, style = style, maxLines = 1, softWrap = false, modifier = Modifier.padding(end = LgSearch.FLOW_GAP.dp))
        }
    }
}

private fun IntOffset2(x: Float) = androidx.compose.ui.unit.IntOffset(x.roundToInt(), 0)
