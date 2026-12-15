package home.sai.ink.lg

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * glass-popup.tsx `createMorph`: the shared physics and shape of one popup. A surface (a select's list, a menu, a popover)
 * and the control that opens it are one body of glass: it swells out of the control ([LgPopupOpening.Stretch]: a neck gathers,
 * thins and snaps), the control itself becomes it ([Morph]) or its outline grows into it ([Grow]); closing is the same motion
 * backwards. Everything is in window dp. The springs, the opening's recording and its rewind, the glow and the shape are the
 * source's, line for line; the DOM reads (getBoundingClientRect, styles written on the content) become fields the composables
 * read: [bCx].. the body, [hasBlob].. the surface, [listAlpha].. what the list does.
 *
 * Android differences: the control is a GlassButton-like glass inline while shut (its own swell and pull) and hidden while the
 * popup is out; the popup draws the control's glass itself then (see [lgDrawPopupGlass]), starting from the swell and the
 * pull the inline glass had ([begin]).
 */
class LgPopupMotion(val opening: LgPopupOpening, val from: LgPopupFrom, val matchWidth: Boolean = false) {
    val morphs = opening == LgPopupOpening.Morph
    val grows = opening == LgPopupOpening.Grow
    private val way = if (from == LgPopupFrom.Bottom) -1f else 1f

    /** `tempo = Quick`: the same motion played faster (QUICK in engine.ts). */
    @JvmField var quick = false
    /** Open or shut, as the composition says. */
    @JvmField var isOpen = false
    @JvmField var wasOpen = false

    // ---- geometry in (window dp)
    @JvmField var aL = 0f; @JvmField var aT = 0f; @JvmField var aW = 0f; @JvmField var aH = 0f
    @JvmField var hasPanel = false
    @JvmField var cL = 0f; @JvmField var cT = 0f; @JvmField var cW = 0f; @JvmField var cH = 0f
    /** The list's inset inside the surface (its padding). */
    @JvmField var listPad = 0f
    @JvmField var panelRadius = 24f
    /** The glass reads as light (dark text on it) or dark. */
    @JvmField var lightTone = true
    @JvmField val surface = floatArrayOf(0f, 0f, 0f)
    /** The tint colour of the control's glass and the surface's own, and how much of it covers (cover, cardCover). */
    @JvmField val tintC = floatArrayOf(0f, 0f, 0f)
    @JvmField val cardTintC = floatArrayOf(0f, 0f, 0f)
    @JvmField var cover = LgSurface.TINT
    @JvmField var cardCover = LgSurface.TINT
    /** The overlay host's density-independent size (dp), for placing. */

    // ---- state read by composition
    /** Bumped on every frame the popup moves: draw blocks and graphicsLayer blocks that read it redraw. */
    @JvmField val tick = LgTick()
    /** False from the moment it opens until the closing has finished and the glass is back in the control (the kit's `release()`). */
    var released by mutableStateOf(true)
    /** A morphing control's label comes back letter by letter: this counts the times (GlassPopupText replays on a change). */
    var labelTurn by mutableIntStateOf(0)
    /** Called once when the popup has landed back in its control (the control swells as if hovered, and a morph lights). */
    @JvmField var onLanded: (() -> Unit)? = null

    // ---- springs
    private val open = LgSpring()
    private val bridge = LgSpring()
    private val recoil = LgSpring()
    private val cross = LgSpring()
    private val calm = LgSpring()
    private val drop = LgSpring()
    private var waited = 0f
    private var lingered = 0f
    private var landed = false
    private val swScale = LgSpring(1f)
    private val swStrX = LgSpring(1f)
    private val swStrY = LgSpring(1f)
    private val pullSx = LgSpring()
    private val pullSy = LgSpring()
    private val glow = LgSpring()
    private val glowSpread = LgSpring()
    private var glowAtX = 0f
    private var glowAtY = 0f
    private var glowHold = 0f
    private var glowWide = false
    private var glowList = false
    private var glowSmall = 0f
    private var glowLevel = 0f
    private var moving = false
    private var joined = false
    private var wasJoined = false
    private var pushed = false
    private var snapped = false
    private var rebounding = false
    private var dir = 1f

    private class Rec(val t: Float, val open: Float, val bridge: Float, val rc: Float, val reveal: Float, val snapped: Boolean, val cross: Float, val calm: Float, val drop: Float)
    private val rec = ArrayList<Rec>()
    private var recT = 0f
    private var rewind: Float? = null

    // ---- the list (items)
    private var reveal = 0f
    /** The list's visibility (`--glass-out`): 0..1. */
    @JvmField var listOut = 0f
    /** `--glass-items`: seconds of the queue shown so far. */
    @JvmField var items = 0f
    @JvmField var itemCount = 0
    private var maxIndex = -1
    fun noteItem(i: Int) { if (i > maxIndex) maxIndex = i; if (i + 1 > itemCount) itemCount = i + 1 }

    // ---- outputs of measure() (window dp)
    @JvmField var sc = 1f
    @JvmField var bCx = 0f; @JvmField var bCy = 0f; @JvmField var bHx = 0f; @JvmField var bHy = 0f
    @JvmField var hasBlob = false
    @JvmField var blobX = 0f; @JvmField var blobY = 0f; @JvmField var blobHx = 0f; @JvmField var blobHy = 0f; @JvmField var blobR = 0f; @JvmField var blobK = 0f
    @JvmField var neckW = 0f; @JvmField var fadeAmount = 0f; @JvmField var fadeReach = 0.5f
    @JvmField var tOpen = 0f
    @JvmField var card = 0f
    /** How far the surface sticks out of the control (0..1): its shadow comes with it. */
    @JvmField var sticks = 0f
    @JvmField var swayY = 0f; @JvmField var swaySx = 1f; @JvmField var swaySy = 1f
    @JvmField var ride = 0f
    @JvmField var parted = false
    @JvmField var hasMorph = false
    @JvmField var mCx = 0f; @JvmField var mCy = 0f; @JvmField var mHx = 0f; @JvmField var mHy = 0f; @JvmField var mR = 0f; @JvmField var zoomX = 1f; @JvmField var zoomY = 1f
    @JvmField var hasGrow = false
    @JvmField var gCx = 0f; @JvmField var gCy = 0f; @JvmField var gHx = 0f; @JvmField var gHy = 0f; @JvmField var gR = 0f
    @JvmField var litOn = false
    @JvmField var litX = 0f; @JvmField var litY = 0f; @JvmField var litR = 0f; @JvmField var litAmount = 0f; @JvmField var litBlob = 0f; @JvmField var litSpill = 0f
    /** The control's carried swell and pull (what its label does). */
    @JvmField var labelScaleX = 1f; @JvmField var labelScaleY = 1f; @JvmField var labelDx = 0f; @JvmField var labelDy = 0f
    @JvmField var labelAlpha = 1f
    @JvmField var labelBlurDp = 0f
    // ---- what the list does (carry())
    @JvmField var listTx = 0f; @JvmField var listTy = 0f; @JvmField var listSx = 1f; @JvmField var listSy = 1f
    @JvmField var clipOn = false
    @JvmField var clipT = 0f; @JvmField var clipR = 0f; @JvmField var clipB = 0f; @JvmField var clipL = 0f; @JvmField var clipRx = 0f; @JvmField var clipRy = 0f
    @JvmField var listSoftDp = 0f

    /** [measure] has produced a shape this frame. */
    @JvmField var measured = false

    /**
     * Where the surface lies: the placement UI SDK's positioner does (side, align, offsets, flipping when there is no room),
     * and the two OVER layouts (glass-popup.tsx OVER_CENTER / OVER_EDGE). Window dp; [sl].. is the screen (the host's) box.
     */
    fun place(w: Float, h: Float, sl: Float, st: Float, sr: Float, sb: Float, side: LgSide, align: LgAlign, sideOffset: Float, alignOffset: Float, over: LgOver?) {
        val aR = aL + aW; val aB = aT + aH
        val m = 8f
        fun alongX() = when (align) { LgAlign.Start -> aL + alignOffset; LgAlign.Center -> aL + aW / 2f - w / 2f + alignOffset; LgAlign.End -> aR - w - alignOffset }
        fun alongY() = when (align) { LgAlign.Start -> aT + alignOffset; LgAlign.Center -> aT + aH / 2f - h / 2f + alignOffset; LgAlign.End -> aB - h - alignOffset }
        var x: Float; var y: Float
        if (over == LgOver.Center) {
            // Around the control, whatever its height: the control in its middle.
            x = alongX(); y = aT + aH / 2f - h / 2f
        } else if (over == LgOver.Edge) {
            // From the control's own edge, growing away from it (down, or up with side = Top).
            x = alongX(); y = if (side == LgSide.Top) aB - h else aT
        } else when (side) {
            LgSide.Bottom -> { x = alongX(); y = aB + sideOffset; if (y + h > sb - m && aT - sideOffset - h >= st + m) y = aT - sideOffset - h }
            LgSide.Top -> { x = alongX(); y = aT - sideOffset - h; if (y < st + m && aB + sideOffset + h <= sb - m) y = aB + sideOffset }
            LgSide.End -> { y = alongY(); x = aR + sideOffset; if (x + w > sr - m && aL - sideOffset - w >= sl + m) x = aL - sideOffset - w }
            LgSide.Start -> { y = alongY(); x = aL - sideOffset - w; if (x < sl + m && aR + sideOffset + w <= sr - m) x = aR + sideOffset }
        }
        x = x.coerceIn(sl + m, max(sl + m, sr - m - w))
        if (over == null) y = y.coerceIn(st + m, max(st + m, sb - m - h))
        cL = x; cT = y; cW = w; cH = h; hasPanel = true
    }

    /** The popup is out, or still on its way in or out. */
    val active get() = !released

    // ------------------------------------------------------------------------------------------- start
    /**
     * The popup opens: carry on from the control's state (the swell and pull of its inline glass, the flash of the press).
     * [pressX], [pressY]: where the press landed (window dp), or NaN for the keyboard.
     */
    fun begin(g: LgGlass?, pressX: Float, pressY: Float) {
        if (!released) return
        released = false
        landed = false
        if (g != null) {
            val s = max(g.contentScale, 0.01f)
            swScale.x = s; swScale.v = 0f
            swStrX.x = lgClamp(g.contentScaleX / s, 0.5f, 2f); swStrY.x = lgClamp(g.contentScaleY / s, 0.5f, 2f); swStrX.v = 0f; swStrY.v = 0f
            pullSx.x = g.pullX; pullSy.x = g.pullY; pullSx.v = 0f; pullSy.v = 0f
            glow.x = g.glowNow; glow.v = 0f
        }
        wasOpen = false
        if (pressX.isNaN()) light(null, null, 1f, false, true) else light(pressX, pressY, 1f, false, true)
    }

    // ------------------------------------------------------------------------------------------- items
    private fun stepItems(goal: Float, dt: Float, still: Boolean, fixed: Float? = null): Boolean {
        if (grows) {
            // The whole list is in its place from the start: it shows as the glass opens over it, and goes as the glass closes.
            val follows = if (still) goal else lgSmooth(LgMenuTune.contentFrom, max(LgMenuTune.contentTo, LgMenuTune.contentFrom + 0.01f), lgClamp(open.x))
            listOut = if (!still && goal == 0f) min(follows, max(0f, listOut - dt / max(LgMenuTune.closeFade, 0.01f))) else follows
            reveal = if (listOut > 0f) 99f else 0f
        } else if (morphs) {
            val follows = if (still) goal else lgSmooth(0f, max(LgMorphTune.contentFade, 0.01f), lgClamp(calm.x))
            listOut = if (!still && goal == 0f && LgMorphTune.closeSoft > 0.5f) min(follows, max(0f, listOut - dt / max(LgMorphTune.closeFade, 0.01f))) else follows
            reveal = if (listOut > 0f) 99f else 0f
        } else if (fixed != null) {
            reveal = fixed
            listOut = max(0f, listOut - dt / LIST_OUT)
        } else if (still) {
            reveal = if (goal > 0f) 99f else 0f
            listOut = goal
        } else if (goal > 0f) {
            listOut = 1f
            if (open.x > LgGooey.itemsAt) reveal = min(reveal + dt, 99f)
        } else {
            listOut = max(0f, listOut - dt / LIST_OUT)
            if (listOut == 0f) reveal = 0f
        }
        val fade = max(LgGooey.itemsFade, 0.01f)
        items = if (reveal == 0f) 0f else min(reveal, max(maxIndex, itemCount) * LgGooey.itemsGap + fade)
        val arriving = !morphs && !grows && (goal > 0f || fixed != null) && reveal < itemCount * LgGooey.itemsGap + LgGooey.itemsFade
        return if (morphs || grows) false else if (goal > 0f) arriving else listOut > 0f
    }

    private fun release() {
        if (isOpen) return
        if (!released) {
            released = true
            onLanded?.invoke()
            if (morphs) labelTurn += 1
        }
    }

    private fun rebound() {
        // (A soft close ends quietly: the control is not thrown.)
        if (!morphs || LgMorphTune.closeSoft > 0.5f) return
        val from = if (hasPanel) cT + cH / 2f - (aT + aH / 2f) else 0f
        recoil.x = 0f
        recoil.v = ((if (from < -4f) 1f else -1f) * LgMorphTune.kick * LgMorphTune.closeKick) / max(LgMorphTune.weight, 0.1f)
        rebounding = recoil.v != 0f
    }

    // ------------------------------------------------------------------------------------------- glow
    private class GlowTune {
        var amount = 0f; var stack = 0f; var select = 0f; var selectReach = 0f; var selectSpread = 0f; var selectLeave = 0f
        var reach = 0f; var spread = 0f; var hold = 0f; var riseSpeed = 0f; var fadeSpeed = 0f; var spreadSpeed = 0f
        var cover = 0f; var coverUntil = 0f; var coverFadeSpeed = 0f; var halo = 0f
    }
    private val tuneNow = GlowTune()
    private fun smallness(w: Float, h: Float) = 1f - lgSmooth(2f, 2.4f, w / max(h, 1f))
    /** The light's values for this control: the wide set, the small set on a small one, a blend in between. A morphing control has its own pair. */
    private fun glowTune(): GlowTune {
        val w = if (morphs) LgGlow.MORPH else LgGlow.GLOW
        val sm = if (morphs) LgGlow.MORPH_SMALL else LgGlow.SMALL
        val k = lgClamp(glowSmall)
        fun m(a: Float, b: Float) = if (k <= 0f) a else if (k >= 1f) b else lgLerp(a, b, k)
        val t = tuneNow
        t.amount = m(w.amount, sm.amount); t.stack = m(w.stack, sm.stack); t.select = m(w.select, sm.select)
        t.selectReach = m(w.selectReach, sm.selectReach); t.selectSpread = m(w.selectSpread, sm.selectSpread); t.selectLeave = m(w.selectLeave, sm.selectLeave)
        t.reach = m(w.reach, sm.reach); t.spread = m(w.spread, sm.spread); t.hold = m(w.hold, sm.hold)
        t.riseSpeed = m(w.riseSpeed, sm.riseSpeed); t.fadeSpeed = m(w.fadeSpeed, sm.fadeSpeed); t.spreadSpeed = m(w.spreadSpeed, sm.spreadSpeed)
        t.cover = m(w.cover, sm.cover); t.coverUntil = m(w.coverUntil, sm.coverUntil); t.coverFadeSpeed = m(w.coverFadeSpeed, sm.coverFadeSpeed); t.halo = m(w.halo, sm.halo)
        return t
    }

    /**
     * Light at this point (window dp), or at the control's centre. `gain` dims it; a point in the list is not held to the
     * control's box, and its light stays around it. `wide`: the press that opens the surface, whose light grows with the
     * surface until it covers it. (The rule: see GLOW in engine.ts.)
     */
    fun light(x: Float?, y: Float?, gain: Float = 1f, inList: Boolean = false, wide0: Boolean = !inList && !isOpen) {
        if (grows && inList) return
        val wide = if (grows) false else wide0
        if (glow.x < 0.08f) { glowSpread.x = 0f; glowSpread.v = 0f }
        val reach = if (inList) Float.POSITIVE_INFINITY else 0.5f
        glowAtX = if (x == null) 0f else (x - (aL + aW / 2f)).coerceIn(-aW * reach, aW * reach)
        glowAtY = if (y == null) 0f else (y - (aT + aH / 2f)).coerceIn(-aH * reach, aH * reach)
        glowSmall = smallness(aW, aH)
        val tune = glowTune()
        glowLevel = min(max(glow.x, 0f) + gain * (if (inList) tune.select else 1f), tune.stack)
        glowWide = wide
        glowList = inList
        glowHold = tune.hold
        tick.bump()
    }

    private fun stepGlow(dt: Float): Boolean {
        // The light that opens the surface is a flash: it lets go once the surface is part of the way out.
        val opening = glowWide && isOpen
        val tune = glowTune()
        val on = if (opening) open.x < tune.coverUntil else glowHold > 0f
        glowHold = max(0f, glowHold - dt)
        val a = lgStepSpring(glow, if (on) glowLevel else 0f, if (on) tune.riseSpeed else if (opening) tune.coverFadeSpeed else tune.fadeSpeed, 1f, dt)
        val b = lgStepSpring(glowSpread, if (on || glow.x > 0.004f) 1f else 0f, tune.spreadSpeed, 1f, dt)
        // A press held still changes nothing: the loop rests until the hold runs out.
        return glowHold > 0f || a || (b && glow.x > 0.004f)
    }

    /** The control's swell and pull the inline glass handed over, letting go: it holds still once the popup is out. */
    private fun stepSwell(dt: Float, still: Boolean): Boolean {
        if (still) {
            swScale.x = 1f; swScale.v = 0f; swStrX.x = 1f; swStrX.v = 0f; swStrY.x = 1f; swStrY.v = 0f
            pullSx.x = 0f; pullSx.v = 0f; pullSy.x = 0f; pullSy.v = 0f
            glow.x = 0f; glow.v = 0f; glowSpread.x = 0f; glowSpread.v = 0f; glowHold = 0f
            return false
        }
        val omega = (2f * PI.toFloat()) / LgPull.release
        val zeta = 1f - LgPull.releaseBounce
        val a = lgStepSpring(swScale, 1f, LgSprings.press, dt)
        val b = lgStepSpring(swStrX, 1f, LgSprings.press, dt)
        val c = lgStepSpring(swStrY, 1f, LgSprings.press, dt)
        val d = lgStepSpring(pullSx, 0f, omega, zeta, dt)
        val e = lgStepSpring(pullSy, 0f, omega, zeta, dt)
        return a || b || c || d || e || stepGlow(dt)
    }

    // ------------------------------------------------------------------------------------------- the springs
    /** One frame: the popup first, then the control's swell. Returns true while anything moves. */
    fun step(dt: Float, still: Boolean): Boolean {
        wasOpen = isOpen
        val m = advance(dt, still)
        val s = stepSwell(dt, still)
        return s || m
    }

    private fun advance(dt0: Float, still: Boolean): Boolean {
        var dt = dt0
        val goal = if (isOpen) 1f else 0f
        val live = hasPanel
        if (still) {
            open.x = goal; cross.x = goal; calm.x = goal; drop.x = goal
            open.v = 0f; cross.v = 0f; calm.v = 0f; drop.v = 0f; bridge.x = 0f; bridge.v = 0f; recoil.x = 0f; recoil.v = 0f
            rebounding = false
            stepItems(goal, dt, true)
            rec.clear(); rewind = null
            if (goal == 0f) release()
            moving = false
            return false
        }
        if (goal > 0f && open.x == 0f && !pushed) {
            rec.clear(); recT = 0f
        }
        if (grows) {
            pushed = goal > 0f
            // The surface has no box yet (it is still being placed): the glass waits for it.
            if (goal > 0f && !live) { moving = true; return true }
            // One spring, both ways: turned round half way, it carries on from where it is at the speed it has.
            val omega: Float; val zeta: Float
            if (goal > 0f) { omega = (2f * PI.toFloat()) / max(if (quick) LgQuick.menuOpen else LgMenuTune.open, 0.05f); zeta = 1f - lgClamp(LgMenuTune.openBounce, 0f, 0.95f) }
            else { omega = (2f * PI.toFloat()) / max(if (quick) LgQuick.menuClose else LgMenuTune.close, 0.05f); zeta = 1f - lgClamp(LgMenuTune.closeBounce, 0f, 0.95f) }
            moving = lgStepSpring(open, goal, omega, zeta, dt)
            stepItems(goal, dt, false)
            // Back on the control, as good as still: the popup leaves.
            if (goal == 0f && open.x <= 0.012f && abs(open.v) <= 0.15f) {
                open.x = 0f; open.v = 0f
                if (!landed) { landed = true; stepItems(0f, dt, true); release(); tick.bump() }
                moving = false
            } else landed = false
            return moving
        }
        // Quick (QUICK in engine.ts): the same motion played faster.
        if (quick) {
            val pace = if (morphs) (if (goal > 0f) LgQuick.morphOpen else LgQuick.morphClose) else (if (goal > 0f) LgQuick.stretchOpen else LgQuick.stretchClose)
            dt *= pace
        }
        // A morphing surface may stay as it is for a moment before it goes back in (MORPH.closeDelay).
        if (goal > 0f) { lingered = 0f; rebounding = false }
        else if (morphs && rewind == null && open.x > 0.004f && lingered < LgMorphTune.closeDelay) { lingered += dt; moving = true; return true }
        // Closing is the opening played backwards: the same frames, in reverse (a soft morph goes back in on a spring instead).
        val soft = morphs && LgMorphTune.closeSoft > 0.5f
        if (goal == 0f && rewind == null && rec.size > 1 && open.x > 0.004f && !soft) {
            // Skip the settled tail, where nothing visible is left to undo.
            val shown = itemCount * LgGooey.itemsGap + LgGooey.itemsFade
            var i = rec.size - 1
            fun rested(f: Rec) = if (morphs) abs(f.open - 1f) < 0.012f && abs(f.cross - 1f) < 0.012f && f.calm > 0.95f && abs(f.rc) < 0.01f && f.drop > 0.995f
                                 else f.open >= 0.995f && f.bridge <= 0.02f && f.reveal >= shown
            while (i > 0 && rested(rec[i])) i--
            rewind = rec[min(i + 1, rec.size - 1)].t
        }
        if (goal > 0f && rewind != null) {
            // Reopened on the way back: the opening carries on from this very frame.
            val at = rewind!!
            val keep = rec.filter { it.t <= at }
            rec.clear(); rec.addAll(keep)
            recT = at
            rewind = null
            open.v = 0f; cross.v = 0f; calm.v = 0f; bridge.v = 0f; recoil.v = 0f
            pushed = open.x > 0.02f
        }
        if (rewind != null) {
            var rw = rewind!!
            rw -= dt * (if (morphs) LgMorphTune.closePace else LgGooey.closeSpeed / max(LgGooey.openSpeed, 0.1f))
            rewind = rw
            if (rw <= 0f) {
                rewind = null
                rec.clear()
                open.x = 0f; open.v = 0f; cross.x = 0f; cross.v = 0f; calm.x = 0f; calm.v = 0f; drop.x = 0f; drop.v = 0f; bridge.x = 0f; bridge.v = 0f; recoil.x = 0f; recoil.v = 0f
                pushed = false; snapped = false; wasJoined = false
                stepItems(0f, dt, true)
                rebound()
                release()
                tick.bump()
                moving = rebounding
                return moving
            }
            var j = rec.size - 2
            while (j > 0 && rec[j].t > rw) j--
            val f0 = rec[j]; val f1 = rec[j + 1]
            val u = lgClamp((rw - f0.t) / max(f1.t - f0.t, 1e-4f))
            open.x = lgLerp(f0.open, f1.open, u)
            bridge.x = lgLerp(f0.bridge, f1.bridge, u)
            recoil.x = lgLerp(f0.rc, f1.rc, u)
            cross.x = lgLerp(f0.cross, f1.cross, u)
            calm.x = lgLerp(f0.calm, f1.calm, u)
            drop.x = lgLerp(f0.drop, f1.drop, u)
            drop.v = 0f
            open.v = 0f; cross.v = 0f; calm.v = 0f; bridge.v = 0f; recoil.v = 0f
            snapped = f0.snapped
            wasJoined = joined
            stepItems(0f, dt, false, lgLerp(f0.reveal, f1.reveal, u))
            moving = true
            return true
        }
        if (morphs) {
            // The control becomes the surface: two sides on two springs, and what follows calmly.
            val backOmega = if (soft) LgMorphTune.closeSpeed else LgMorphTune.openSpeed * 1.5f
            val heavy = max(LgMorphTune.weight, 0.1f)
            if (goal > 0f && !pushed) {
                pushed = true
                // (Reopened on its way back in: it carries on from where it is, with no throw and no wait.)
                if (open.x > 0.02f) waited = max(LgMorphTune.openDelay, LgMorphTune.dropDelay)
                else { waited = 0f; recoil.v += LgMorphTune.kick / heavy }
            }
            if (goal == 0f) pushed = false
            // The surface waits for the throw (MORPH.openDelay), then opens out of the control.
            val held = goal == 1f && waited < LgMorphTune.openDelay
            if (goal > 0f) waited += dt
            val m1 = held || lgStepSpring(open, goal, if (goal > 0f) LgMorphTune.openSpeed else backOmega, if (goal > 0f) LgMorphTune.openDamping else 1f, dt)
            val m2 = held || lgStepSpring(cross, goal, if (goal > 0f) LgMorphTune.crossSpeed else backOmega, if (goal > 0f) LgMorphTune.crossDamping else 1f, dt)
            val m3 = held || lgStepSpring(calm, goal, if (goal > 0f) LgMorphTune.calmSpeed else backOmega, 1f, dt)
            // The surface comes down into place on a soft spring of its own, MORPH.dropDelay after the press.
            val falls = goal == 1f && waited >= LgMorphTune.dropDelay
            val m5 = (goal == 1f && !falls) || lgStepSpring(drop, if (falls) 1f else goal, if (goal > 0f) LgMorphTune.dropSpeed else backOmega, if (goal > 0f) min(LgMorphTune.dropDamping, 1f) else 1f, dt)
            var m4 = lgStepSpring(recoil, 0f, if (goal > 0f || rebounding) LgMorphTune.swingSpeed / sqrt(heavy) else backOmega, if (goal > 0f || rebounding) min(LgMorphTune.swingDamping, 0.999f) else 1f, dt)
            if (m4 && abs(recoil.x) < 0.006f && abs(recoil.v) < 0.02f) { recoil.x = 0f; recoil.v = 0f; m4 = false }
            stepItems(goal, dt, false)
            if (goal == 0f && max(open.x, max(cross.x, calm.x)) < 0.004f) {
                // Gone in on its spring, with no opening to play back: the same reaction.
                if (open.x != 0f || cross.x != 0f || calm.x != 0f) { rebound(); m4 = rebounding }
                open.x = 0f; open.v = 0f; cross.x = 0f; cross.v = 0f; calm.x = 0f; calm.v = 0f; drop.x = 0f; drop.v = 0f
                if (!m4) { recoil.x = 0f; recoil.v = 0f; rebounding = false }
                // On every frame of the reaction, and once more as it comes to rest.
                if (rebounding || !landed) { release(); tick.bump() }
                landed = !rebounding
                moving = rebounding
                return moving
            }
            landed = false
            moving = m1 || m2 || m3 || m4 || m5
            if (goal > 0f && moving && rec.size < 1500) {
                recT += dt
                rec.add(Rec(recT, open.x, 0f, recoil.x, reveal, false, cross.x, calm.x, drop.x))
            }
            return moving
        }
        val weight = max(LgGooey.weight, 0.1f)
        val kick = LgGooey.kick / weight
        val m1 = lgStepSpring(open, goal, if (goal > 0f) LgGooey.openSpeed else LgGooey.closeSpeed, if (goal > 0f) LgGooey.openDamping else 0.7f, dt)
        val attached = live && (if (goal > 0f) open.x < LgGooey.detachAt else true)
        val bo: Float; val bz: Float
        if (attached || goal == 0f) { bo = ATTACH_OMEGA; bz = 1f } else if (snapped) { bo = LET_GO_OMEGA; bz = 1f } else { bo = LgGooey.snapSpeed; bz = 1f }
        val m2 = lgStepSpring(bridge, if (attached) 1f else 0f, bo, bz, dt)
        // Jolts: the panel pushing out, the neck snapping, the panel bumping back in.
        if (goal > 0f && !pushed && open.x > 0.02f) { pushed = true; recoil.v += kick * 0.5f }
        if (goal == 0f) { pushed = false; snapped = false }
        if (wasJoined && !joined && goal > 0f && !snapped) { snapped = true; recoil.v += kick }
        if (!wasJoined && joined && goal == 0f) recoil.v += kick * 0.5f
        wasJoined = joined
        var m3 = lgStepSpring(recoil, 0f, LgGooey.recoilSpeed / sqrt(weight), min(LgGooey.recoilDamping, 0.999f), dt)
        // The jolt dies out slowly: for its last seconds it moves the glass by less than a fiftieth of a pixel. That is rest.
        if (m3 && abs(recoil.x) < 0.006f && abs(recoil.v) < 0.02f) { recoil.x = 0f; recoil.v = 0f; m3 = false }
        val m4 = stepItems(goal, dt, false)
        // Only once nothing of the panel shows outside the trigger.
        if (goal == 0f && open.x < 0.004f) release()
        moving = m1 || m2 || m3 || m4
        if (goal > 0f && moving && rec.size < 1500) {
            recT += dt
            rec.add(Rec(recT, open.x, bridge.x, recoil.x, reveal, snapped, 0f, 0f, 0f))
        }
        return moving
    }

    // ------------------------------------------------------------------------------------------- shape
    /** How much (0-1) a box `ox, oy` off the glass's middle, `w x h` half its size, must shrink to lie inside the rounded glass. */
    private fun fitIn(hx: Float, hy: Float, rr: Float, ox: Float, oy: Float, w: Float, h: Float): Float {
        val r = min(rr, min(hx, hy))
        fun inside(k: Float): Boolean {
            val dx = abs(ox * k) + w * k
            val dy = abs(oy * k) + h * k
            if (dx > hx + 0.5f || dy > hy + 0.5f) return false
            val qx = dx - (hx - r)
            val qy = dy - (hy - r)
            return qx <= 0f || qy <= 0f || qx * qx + qy * qy <= (r + 0.5f) * (r + 0.5f)
        }
        if (inside(1f)) return 1f
        var lo = 0.2f; var hi = 1f
        for (i in 0 until 12) { val mid = (lo + hi) / 2f; if (inside(mid)) lo = mid else hi = mid }
        return lo
    }

    /** glass-popup.tsx `measure()` + `carry()`: everything the canvas and the content need this frame. False when there is no anchor. */
    fun measure(): Boolean {
        measured = false
        hasBlob = false; hasMorph = false; hasGrow = false; joined = false
        if (aW < 2f || aH < 2f) return false
        sc = max(0.5f, swScale.x)
        glowSmall = smallness(aW, aH)
        val aR = aL + aW; val aB = aT + aH
        val hasC = hasPanel && cW > 2f && cH > 2f
        val cR = cL + cW; val cB = cT + cH
        val b = lgClamp(bridge.x, 0f, 1.1f)
        // The jolt in steps of 1/128: its long, slow tail gives the same frame many times over.
        val thrown = (recoil.x * 128f).roundToInt() / 128f
        val rc = if (morphs) 0f else thrown
        if (hasC) dir = if (cT < aT) -1f else 1f
        val hold = if (hasC) b * lgSmooth(0f, 0.6f, lgClamp(open.x)) else 0f
        bCx = aL + aW / 2f + pullSx.x
        // (A morphing control is thrown down by its own weight at the press, before its surface comes out.)
        bCy = aT + aH / 2f + pullSy.x + dir * (LgGooey.triggerSag * hold - LgGooey.triggerJolt * rc) + (if (morphs) way * LgMorphTune.throwPx * thrown else 0f)
        bHx = (aW / 2f) * sc * swStrX.x - 1.5f * hold + 3.2f * rc
        bHy = (aH / 2f) * sc * swStrY.x + hold - 2f * rc
        sticks = 0f
        if (hasC && !morphs && !grows) {
            val y = lgClamp(open.x, -0.04f, 1.08f)
            val t = lgClamp(open.x)
            val edge = if (dir < 0f) aT else aB
            val panelNear = if (dir < 0f) cB else cT
            val panelFar = if (dir < 0f) cT else cB
            // The panel starts inside the trigger. Its near edge crosses the gap first and leans back towards the trigger while the bridge holds.
            val jolt = dir * LgGooey.panelJolt * rc * lgSmooth(0f, 0.35f, t)
            val near = lgLerp(edge - dir * 6f, panelNear - dir * LgGooey.neckPull * b, lgSmooth(0f, NEAR_EDGE, t)) + jolt
            val far = lgLerp(edge - dir, panelFar, y) + jolt * 0.5f
            val hx = lgLerp(aW * 0.3f, cW / 2f, y) * (1f - 0.012f * rc)
            val hy = max(abs(far - near) / 2f, 0.5f)
            sticks = lgSmooth(0f, 48f, dir * (far - edge))
            // How small the control is: 1 for a single icon or about five letters, 0 from 2.4 times as wide.
            val small = 1f - lgSmooth(2f, 2.4f, aW / aH)
            val k = max(lgLerp(LgGooey.neckSoftness, LgGooey.smallNeckSoftness, small) * b * lgSmooth(0f, 90f, dir * (far - edge)), 0.05f)
            // Two facing edges stay bridged while the softness is over twice the gap between them.
            joined = k > 2f * max(dir * (near - (bCy + dir * bHy)), 0f)
            hasBlob = true
            blobX = lgLerp(bCx, cL + cW / 2f, t) - bCx
            blobY = (near + far) / 2f - bCy
            blobHx = hx; blobHy = hy
            // Still attached, the panel is rounder: surface tension lets go as the neck does.
            blobR = min(lgLerp(panelRadius, panelRadius * 1.8f, b), min(hx, hy))
            blobK = k
            // The bridge spans the whole trigger at first and gathers into a neck at its middle.
            neckW = max(aW * lgLerp(0.2f, 0.6f, lgClamp(b)), small * aH * lgLerp(LgGooey.smallNeck, LgGooey.smallNeckWide, lgClamp(b)))
            fadeAmount = lgClamp(LgGooey.smallEdgeFade) * small
            fadeReach = LgGooey.smallEdgeReach
        } else { neckW = 0f; fadeAmount = 0f }
        // `opening: 'morph'`: the same two glasses, the surface coming out over the control itself.
        if (hasC && morphs) {
            val tall = abs(cH - aH) >= abs(cW - aW)
            val lead = open.x
            val follow = cross.x
            val lean = lgClamp(1f - LgMorphTune.pinch * (lead - follow), 0.5f, 1.3f)
            val hx = max(lgLerp(lgLerp(min(bHx, bHy), bHx, lgClamp(LgMorphTune.seed)), cW / 2f, if (tall) follow else lead) * (if (tall) lean else 1f), 1f)
            val hy = max(lgLerp(bHy, cH / 2f, if (tall) lead else follow) * (if (tall) 1f else lean), 1f)
            val cx = lgLerp(bCx, cL + cW / 2f, if (tall) follow else lead)
            // It comes out of the control where the throw has taken it; carried MORPH.drop px above its place, it comes into it on a soft spring.
            val cy = lgLerp(bCy, cT + cH / 2f, if (tall) lead else follow) - way * LgMorphTune.drop * (lgClamp(lead) - min(drop.x, lgClamp(lead)))
            // Round all the way while it grows; the surface's own corners as it settles.
            val r = min(lgLerp(min(hx, hy), panelRadius, lgSmooth(min(LgMorphTune.cornersFrom, 0.99f), 1f, lgClamp(calm.x))), min(hx, hy))
            sticks = lgSmooth(0f, 48f, 2f * max(hx - bHx, hy - bHy))
            hasBlob = true
            blobX = cx - bCx; blobY = cy - bCy; blobHx = hx; blobHy = hy; blobR = r
            blobK = if (LgMorphTune.gooey > 0.5f) max(LgMorphTune.softness, 0.05f) else 0.05f
            val fx = hx / (cW / 2f); val fy = hy / (cH / 2f)
            val even = sqrt(fx * fy)
            hasMorph = true
            mCx = cx; mCy = cy; mHx = hx; mHy = hy; mR = r
            zoomX = lgLerp(1f, lgClamp(even * lgClamp(fx / even, 1f / MAX_STRETCH, MAX_STRETCH), 0.1f, 1.5f), lgClamp(LgMorphTune.zoom))
            zoomY = lgLerp(1f, lgClamp(even * lgClamp(fy / even, 1f / MAX_STRETCH, MAX_STRETCH), 0.1f, 1.5f), lgClamp(LgMorphTune.zoom))
        }
        // `opening: 'grow'`: one shape. The control's outline grows into the surface's box, the side the surface lies on ahead of the other.
        if (hasC && grows) {
            val p = open.x
            val apartY = cT >= aB - 0.5f || cB <= aT + 0.5f
            val apartX = cL >= aR - 0.5f || cR <= aL + 0.5f
            val offX = abs(cL + cW / 2f - bCx) / max(cW, 1f)
            val offY = abs(cT + cH / 2f - bCy) / max(cH, 1f)
            val alongY = if (apartY == apartX) offY >= offX else apartY
            // (Past the end the spring is followed as it is: the shape lands a little past its box and comes back.)
            fun ease(leads: Boolean) = if (p >= 1f) p else if (leads) 1f - (1f - max(p, 0f)).pow(LgMenuTune.lead) else max(p, 0f).pow(LgMenuTune.follow)
            val px = ease(!alongY)
            val py = ease(alongY)
            val hx = max(lgLerp(bHx, cW / 2f, px), 0.5f)
            val hy = max(lgLerp(bHy, cH / 2f, py), 0.5f)
            val cx = lgLerp(bCx, cL + cW / 2f, px)
            val cy = lgLerp(bCy, cT + cH / 2f, py)
            // Corners: from the control's (a pill) to the surface's own, and no tighter than MENU.round of the shorter side on the way.
            val half = min(hx, hy)
            val far = lgClamp(p)
            val own = lgLerp(min(bHx, bHy), min(panelRadius, half), far)
            val round = min(half, max(own, 2f * LgMenuTune.round * half))
            val r = min(half, lgLerp(own, round, 1f - lgSmooth(LgMenuTune.roundFrom, max(LgMenuTune.roundUntil, LgMenuTune.roundFrom + 0.01f), far)))
            sticks = lgSmooth(0f, 48f, 2f * max(hx - bHx, hy - bHy))
            hasBlob = true
            blobX = cx - bCx; blobY = cy - bCy; blobHx = hx; blobHy = hy; blobR = r; blobK = 0.05f
            hasGrow = true
            gCx = cx; gCy = cy; gHx = hx; gHy = hy; gR = r
        }
        tOpen = lgClamp(open.x)
        // The surface turns into the card as the neck lets go, and back before it forms again.
        card = if (!hasC) 0f
        else if (grows) lgSmooth(LgMenuTune.frostFrom, max(LgMenuTune.frostTo, LgMenuTune.frostFrom + 0.01f), tOpen)
        else if (morphs) lgSmooth(LgMorphTune.frostFrom, max(LgMorphTune.frostTo, LgMorphTune.frostFrom + 0.01f), lgClamp(calm.x))
        else (1f - lgSmooth(0f, 0.35f, lgClamp(b))) * lgSmooth(0.35f, 0.8f, tOpen)
        swayY = bCy - (aT + aH / 2f)
        swaySx = 1f + (3.2f * rc - 1.5f * hold) / (aW / 2f)
        swaySy = 1f + (hold - 2f * rc) / (aH / 2f)
        ride = if (hasC) 0.75f * dir * LgGooey.panelJolt * rc * lgSmooth(0f, 0.35f, lgClamp(open.x)) else 0f
        // The light: around where the press landed, a little wider as it fades. The light that opens the surface moves to the
        // surface's middle and widens with it, until it covers it whole.
        val tune = glowTune()
        val wide = if (glowWide && hasBlob && tune.cover > 0f) lgSmooth(0f, 1f, tOpen) else 0f
        val spreading = lgClamp(glowSpread.x)
        val carried = morphs && glowList && LgMorphTune.closeSoft > 0.5f && !isOpen
        val home = if (carried) 1f - lgSmooth(0f, 1f, tOpen) else 0f
        val reach = aH * sc * (if (glowList) tune.selectReach + tune.selectSpread * spreading else tune.reach + tune.spread * spreading)
        litOn = glow.x > 0.004f
        if (litOn) {
            val bx = if (hasBlob) blobX else 0f; val by = if (hasBlob) blobY else 0f
            litX = lgLerp(lgLerp(glowAtX, 0f, home), bx, wide)
            litY = lgLerp(lgLerp(glowAtY - swayY, 0f, home), by, wide)
            litR = lgLerp(lgLerp(reach, min(reach, aH * sc * LgMorphTune.closeGlowReach), home), max(reach, 2f * tune.cover * hypot(if (hasBlob) blobHx else 0f, if (hasBlob) blobHy else 0f)), wide)
            litAmount = max(0f, glow.x) * tune.amount * (if (glowList && !carried) lgSmooth(min(tune.selectLeave, 0.99f), 1f, tOpen) else 1f)
            litBlob = if (glowWide || glowList) 1f else 0f
            litSpill = tune.halo
        }
        // Parted: the control draws itself alone, with its own shadow, whatever the card does.
        val whole = hasGrow && card >= 0.999f && tOpen >= LgMenuTune.labelTo
        parted = if (grows) whole else if (morphs) hasBlob && card >= 0.999f else card > 0f && !joined
        carry(hasC)
        measured = true
        return true
    }

    /** `carry()`: the content moves with its glass: the control's label and the list take the sag, the throw and the squash. */
    private fun carry(hasC: Boolean) {
        labelScaleX = sc * swStrX.x * swaySx; labelScaleY = sc * swStrY.x * swaySy
        labelDx = pullSx.x; labelDy = pullSy.x + swayY
        labelAlpha = 1f; labelBlurDp = 0f
        clipOn = false; listSoftDp = 0f; listTx = 0f; listTy = if (!morphs && !grows) ride else 0f; listSx = 1f; listSy = 1f
        val lL = cL + listPad; val lT = cT + listPad; val lW = cW - 2f * listPad; val lH = cH - 2f * listPad
        if (grows) {
            // The control's label goes as the glass leaves it, and is back as the glass lands on it.
            val away = if (hasGrow) lgSmooth(LgMenuTune.labelFrom, max(LgMenuTune.labelTo, LgMenuTune.labelFrom + 0.01f), tOpen) else 0f
            labelAlpha = 1f - away
            labelBlurDp = LgMenuTune.labelBlur * away
            // The content stays in its place: the glass opens over it. It is cut to the glass only while it shows and the glass is
            // still smaller than it on some side, and softened only while it fades.
            if (hasGrow) {
                val inT = gCy - gHy - lT; val inR = lL + lW - (gCx + gHx); val inB = lT + lH - (gCy + gHy); val inL = gCx - gHx - lL
                if (listOut > 0f && (inT > 0.5f || inR > 0.5f || inB > 0.5f || inL > 0.5f)) {
                    clipOn = true; clipT = inT; clipR = inR; clipB = inB; clipL = inL; clipRx = gR; clipRy = gR
                }
            }
            listSoftDp = if (listOut > 0f && listOut < 1f) LgMenuTune.contentBlur * (1f - listOut) else 0f
            return
        }
        if (!morphs) return
        // The control's label leaves as its glass does: softer, then gone.
        val gone = lgSmooth(0f, LgMorphTune.labelOut, tOpen)
        labelAlpha = 1f - gone
        labelBlurDp = LgMorphTune.labelBlur * gone
        // The list rides the glass: as large as the glass is far along, cut to its shape, coming into focus.
        if (!hasMorph || !hasC || (abs(open.x - 1f) < 1e-3f && abs(cross.x - 1f) < 1e-3f && calm.x > 0.999f && drop.x > 0.9995f)) return
        // While the glass is still round, the list's corners would stick out of it and be cut: the list shrinks a little more.
        val fit = fitIn(mHx, mHy, mR, (lL + lW / 2f - (cL + cW / 2f)) * zoomX, (lT + lH / 2f - (cT + cH / 2f)) * zoomY, (lW / 2f) * zoomX, (lH / 2f) * zoomY)
        val kx = zoomX * fit
        val ky = zoomY * fit
        val lx = lL + lW / 2f
        val ly = lT + lH / 2f
        // Where the list's middle is on the glass, and from there the glass's box in the list's own space (before its zoom).
        val x = mCx + (lx - (cL + cW / 2f)) * kx
        val y = mCy + (ly - (cT + cH / 2f)) * ky
        clipOn = true
        clipT = lH / 2f + (mCy - mHy - y) / ky
        clipR = lW / 2f - (mCx + mHx - x) / kx
        clipB = lH / 2f - (mCy + mHy - y) / ky
        clipL = lW / 2f + (mCx - mHx - x) / kx
        clipRx = mR / kx; clipRy = mR / ky
        listTx = x - lx; listTy = y - ly; listSx = kx; listSy = ky
        listSoftDp = LgMorphTune.contentBlur * (1f - lgSmooth(0f, 1f, lgClamp(calm.x)))
    }

    /** The first canvas of the morph's `onPanel`... n/a: one canvas draws everything here. The recorded colours: see [readColours]. */
    fun readColours(surfaceR: Float, surfaceG: Float, surfaceB: Float) {
        surface[0] = surfaceR; surface[1] = surfaceG; surface[2] = surfaceB
        val light = 0.2126f * surfaceR + 0.7152f * surfaceG + 0.0722f * surfaceB > 0.5f
        lightTone = light
        val t = if (light) 1f else 0f
        tintC[0] = t; tintC[1] = t; tintC[2] = t
        cover = LgSurface.TINT
        cardCover = LgSurface.TINT
        // (The surface's own tint: Card's, white on a light page and black on a dark one.)
        cardTintC[0] = t; cardTintC[1] = t; cardTintC[2] = t
    }

    companion object {
        private const val LIST_OUT = 0.07f
        private const val NEAR_EDGE = 0.3f
        private const val MAX_STRETCH = 1.06f
        /** The bridge forms fast; once the thread has broken, what is left of the tension lets go at once. */
        private const val ATTACH_OMEGA = 28f
        private const val LET_GO_OMEGA = 16f
    }
}
