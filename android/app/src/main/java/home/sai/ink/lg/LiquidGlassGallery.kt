package home.sai.ink.lg

import android.view.Choreographer
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import home.sai.ink.R
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Debug screen: every ported component over a colourful test image and over Ink's black home grid, side by side with
 * https://liquidglass.onemorethink.dev. Reached from Settings > About > long-press the version row.
 * The frame-time readout is Choreographer's (all frames of this window, not only glass frames).
 */
@Composable
fun LiquidGlassGallery(onClose: () -> Unit) {
    var backdrop by remember { mutableIntStateOf(0) }       // 0 = colourful test image, 1 = black home grid
    var animate by remember { mutableStateOf(false) }       // a moving backdrop: the live-glass cost
    var fallback by remember { mutableStateOf(false) }      // the CSS-equivalent look
    var nonce by remember { mutableIntStateOf(0) }
    var pulseN by remember { mutableIntStateOf(0) }
    var label by remember { mutableStateOf("Save") }
    LaunchedEffect(fallback) { LgShaderRepo.forceFallback = fallback }
    DisposableEffect(Unit) { onDispose { LgShaderRepo.forceFallback = false } }
    val frames = remember { FrameStats() }
    DisposableEffect(Unit) {
        val cb = object : Choreographer.FrameCallback {
            var last = 0L
            override fun doFrame(t: Long) { if (last != 0L) frames.add((t - last) / 1e6f); last = t; Choreographer.getInstance().postFrameCallback(this) }
        }
        Choreographer.getInstance().postFrameCallback(cb)
        onDispose { Choreographer.getInstance().removeFrameCallback(cb) }
    }
    var readout by remember { mutableStateOf("frames: -") }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(500); readout = frames.summary() } }

    LiquidGlassRoot(Modifier.fillMaxSize().background(Color.Black), surface = Color.Black) {
        LiquidGlassSource(Modifier.fillMaxSize()) { if (backdrop == 0) TestImage(animate) else HomeGrid(animate) }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassButton("Close", onClose, size = LgButtonSize.Sm)
                GlassButtonGroup(size = LgGroupSize.Md) {
                    GlassButtonGroupItem({ backdrop = 0 }) { Text("Image") }
                    GlassButtonGroupSeparator()
                    GlassButtonGroupItem({ backdrop = 1 }) { Text("Home grid") }
                    GlassButtonGroupSeparator()
                    GlassButtonGroupItem({ animate = !animate }) { Text(if (animate) "Still" else "Animate") }
                    GlassButtonGroupSeparator()
                    GlassButtonGroupItem({ fallback = !fallback }) { Text(if (fallback) "Glass" else "CSS look") }
                }
            }
            Label(readout + "   |   source: ${if (LgShaderRepo.supported) "AGSL" else "fallback"}")
            Label("self-check: " + (LgSelfCheck.report.ifEmpty { listOf("running...") }.joinToString("  ")))
            if (LgShaderRepo.problems.isNotEmpty()) Label("PROBLEMS: " + LgShaderRepo.problems.joinToString(" / "))

            Label("GlassButton: clear, sm 32 / md 40 / lg 48 / xl 64 dp")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassButton("Small", {}, size = LgButtonSize.Sm)
                GlassButton("Medium", {}, size = LgButtonSize.Md)
                GlassButton("Large", {}, size = LgButtonSize.Lg)
                GlassButton("Extra large", {}, size = LgButtonSize.Xl, tint = 0f)
            }
            Label("with icon, tint 0 / 0.25 / 0.5 / 1, disabled, no pull")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassButton("Info", {}, icon = { Icon(painterResource(R.drawable.nw_info_circle), null, Modifier.size(16.dp)) })
                GlassButton("0", {}, tint = 0f); GlassButton("0.25", {}, tint = 0.25f); GlassButton("0.5", {}, tint = 0.5f); GlassButton("1", {}, tint = 1f)
                GlassButton("Disabled", {}, enabled = false)
                GlassButton("Still", {}, pull = false)
            }
            Label("tinted + label swap (tap Save) + pulse")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassButton("Blue", {}, material = LgMaterial.Tinted, fill = Color(0xFF2563EB))
                GlassButton("Rose", {}, material = LgMaterial.Tinted, fill = Color(0xFFE11D48), size = LgButtonSize.Lg)
                GlassButton(label, { label = if (label == "Save") "Saved" else "Save"; pulseN++ }, pulse = pulseN, material = LgMaterial.Tinted, fill = Color(0xFF0EA5E9))
            }
            Label("Two buttons 4 dp apart melt into one body (COHESION)")
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { GlassButton("Left", {}); GlassButton("Right", {}) }

            Label("GlassButtonGroup: one glass body (tinted white), clear, stacked, nested")
            GlassButtonGroup { GlassButtonGroupItem({}) { Text("Archive") }; GlassButtonGroupItem({}) { Text("Report") }; GlassButtonGroupSeparator(); GlassButtonGroupText("3"); GlassButtonGroupItem({}) { Text("More") } }
            GlassButtonGroup(material = LgMaterial.Clear, size = LgGroupSize.Lg) { GlassButtonGroupItem({}) { Text("One") }; GlassButtonGroupItem({}) { Text("Two") }; GlassButtonGroupItem({}) { Text("Three") } }
            GlassButtonGroup(vertical = true, size = LgGroupSize.Sm) { GlassButtonGroupItem({}) { Text("Top") }; GlassButtonGroupSeparator(); GlassButtonGroupItem({}) { Text("Bottom") } }
            GlassButtonGroup(nested = true) {
                GlassButtonGroup(size = LgGroupSize.Sm) { GlassButtonGroupItem({}) { Text("Back") } }
                GlassButtonGroup(size = LgGroupSize.Sm) { GlassButtonGroupItem({}) { Text("Archive") }; GlassButtonGroupItem({}) { Text("Report") } }
            }

            Label("GlassCard: blur 3, tint 0.85 light / 0.62 dark, 28 dp corners, still under the pointer")
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                GlassCard(Modifier.size(width = 220.dp, height = 150.dp)) { Column(Modifier.padding(20.dp)) { Text("Frosted glass", fontWeight = FontWeight.SemiBold, fontSize = 18.sp); Text("The rim pulls the picture towards the centre.", fontSize = 13.sp) } }
                GlassCard(Modifier.size(width = 180.dp, height = 150.dp), blur = 0.dp, tint = 0.3f, live = animate) { Column(Modifier.padding(20.dp)) { Text("Clearer", fontWeight = FontWeight.SemiBold); Text("blur 0, tint 0.3", fontSize = 13.sp) } }
            }

            Label("GlassBadge 22 x 64 dp: text flows beneath the glass")
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassBadge("New"); GlassBadge("Beta", paint = Color(0xFFE11D48)); GlassBadge("Pro", speed = 0.8f, tint = 0.5f)
            }
            Label("controls shader (runtime.ts): a thumb over a track")
            ControlDemo()
            LgGalleryControlsSection()
            LgGalleryPopupsSection() // phase 2B: popover, menus, select, dialog, toast
            LgGalleryMotionSection()
            Box(Modifier.height(80.dp))
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(text, color = Color.White, fontSize = 12.sp, modifier = Modifier.background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 3.dp))
}

private class FrameStats {
    private val ring = FloatArray(120)
    private var n = 0
    fun add(ms: Float) { ring[n % ring.size] = ms; n++ }
    fun summary(): String {
        val c = min(n, ring.size)
        if (c == 0) return "frames: -"
        var sum = 0f; var worst = 0f
        for (i in 0 until c) { sum += ring[i]; worst = max(worst, ring[i]) }
        val avg = sum / c
        return "frame %.1f ms avg (%.0f fps), worst %.1f ms over %d".format(avg, 1000f / avg, worst, c)
    }
}

/** A colourful test image: gradient bands, discs, stripes, a checker and text, drawn once (optionally drifting). */
@Composable
fun TestImage(animate: Boolean) {
    val t by rememberInfiniteTransition(label = "lg-img").animateFloat(0f, 1f, infiniteRepeatable(tween(8000, easing = LinearEasing), RepeatMode.Restart), label = "t")
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width; val h = size.height
        val shift = if (animate) t else 0f
        drawRect(Brush.linearGradient(listOf(Color(0xFF0EA5E9), Color(0xFF8B5CF6), Color(0xFFEC4899), Color(0xFFF59E0B)), Offset(0f, 0f), Offset(w, h)))
        val cols = listOf(Color(0xFFEF4444), Color(0xFFF59E0B), Color(0xFF22C55E), Color(0xFF06B6D4), Color(0xFF3B82F6), Color(0xFFA855F7))
        val bw = w / 12f
        for (i in 0 until 12) drawRect(cols[i % cols.size].copy(alpha = 0.85f), Offset(((i * bw + shift * w * 0.5f) % (w + bw)) - bw, h * 0.08f), Size(bw * 0.55f, h * 0.9f))
        for (i in 0 until 9) {
            val cx = (w * ((i * 0.137f + 0.07f + shift * 0.3f) % 1f)); val cy = h * (0.15f + 0.1f * i % 0.8f + 0.04f * sin((shift * 6.28f + i)))
            drawCircle(cols[(i + 2) % cols.size], radius = 60f + 18f * i, center = Offset(cx, cy), alpha = 0.9f)
        }
        val cell = 36f
        var y = h * 0.55f
        var r = 0
        while (y < h) { var x = 0f; var c = r; while (x < w) { if (c % 2 == 0) drawRect(Color.White.copy(alpha = 0.9f), Offset(x, y), Size(cell, cell)) else drawRect(Color.Black.copy(alpha = 0.85f), Offset(x, y), Size(cell, cell)); x += cell; c++ }; y += cell; r++ }
        drawIntoText(this, "Liquid Glass 0123456789 ABCDEFGH", h * 0.5f)
    }
}

private fun drawIntoText(s: DrawScope, text: String, y: Float) {
    val p = android.graphics.Paint().apply { isAntiAlias = true; color = android.graphics.Color.WHITE; textSize = s.density * 28f; typeface = android.graphics.Typeface.DEFAULT_BOLD }
    s.drawContext.canvas.nativeCanvas.drawText(text, 24f, y, p)
    p.color = android.graphics.Color.BLACK; p.textSize = s.density * 16f
    s.drawContext.canvas.nativeCanvas.drawText(text.lowercase(), 24f, y + s.density * 30f, p)
}

/** Ink's pitch-black home grid, approximated: dark tiles with a label on black (the real Home is not reachable from here). */
@Composable
fun HomeGrid(animate: Boolean) {
    val t by rememberInfiniteTransition(label = "lg-grid").animateFloat(0f, 1f, infiniteRepeatable(tween(6000, easing = LinearEasing), RepeatMode.Restart), label = "t")
    Canvas(Modifier.fillMaxSize()) {
        drawRect(Color.Black)
        val cols = 4
        val gap = 14.dp.toPx()
        val tw = (size.width - gap * (cols + 1)) / cols
        val th = tw * 1.25f
        val off = if (animate) -t * (th + gap) else 0f
        var row = 0
        while (row * (th + gap) + off < size.height + th) {
            for (c in 0 until cols) {
                val x = gap + c * (tw + gap); val y = gap + row * (th + gap) + off
                drawRoundRect(Color.White.copy(alpha = 0.07f), Offset(x, y), Size(tw, th), androidx.compose.ui.geometry.CornerRadius(20.dp.toPx()))
                drawRoundRect(Color.White.copy(alpha = 0.18f), Offset(x + 14.dp.toPx(), y + 16.dp.toPx()), Size(tw * 0.6f, 10.dp.toPx()), androidx.compose.ui.geometry.CornerRadius(5.dp.toPx()))
                drawRoundRect(Color.White.copy(alpha = 0.10f), Offset(x + 14.dp.toPx(), y + 36.dp.toPx()), Size(tw * 0.8f, 8.dp.toPx()), androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()))
            }
            row++
        }
    }
}

/** controls/glass/runtime.ts shader on its own bitmaps: a slider track (back layer) with the pressed lens over it. */
@Composable
private fun ControlDemo() {
    var press by remember { mutableStateOf(false) }
    val tokens = LgTokens.dark
    val spring = remember { LgSpring() }
    val lens = remember { LgControlPhysics.LensState() }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(press) {
        var last = 0L
        var moving = true
        while (moving) {
            androidx.compose.runtime.withFrameNanos { now ->
                val dt = if (last == 0L) 1f / 60f else min((now - last) / 1e9f, 1f / 30f); last = now
                moving = lgStepSpring(spring, if (press) 1f else 0f, LgControlPhysics.PRESS.omega, LgControlPhysics.PRESS.zeta, dt); tick++
            }
        }
    }
    val g = LgShaderRepo.guard
    val shader = remember { LgShaderRepo.programControl() }
    Canvas(
        Modifier.fillMaxWidth().height(120.dp).background(Color(0xFF17181C), RoundedCornerShape(20.dp))
            .androidx_pointer { press = it },
    ) {
        tick // read: redraw as the spring moves
        val sh = shader ?: return@Canvas
        val d = density
        val unit = size.height / d / LG_DESIGN_HEIGHT * 0.9f
        // back layer: a flat track and its accent fill (draw.ts drawTrack)
        val bmp = android.graphics.Bitmap.createBitmap(size.width.toInt(), size.height.toInt(), android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        val ty = size.height / 2f; val th = 14f * d
        p.color = tokens.track; c.drawRoundRect(24f * d, ty - th / 2, size.width - 24f * d, ty + th / 2, th / 2, th / 2, p)
        p.color = tokens.accent; c.drawRoundRect(24f * d, ty - th / 2, size.width * 0.55f, ty + th / 2, th / 2, th / 2, p)
        val empty = android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888)
        sh.setInputShader("uBack", android.graphics.BitmapShader(bmp, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP))
        sh.setInputShader("uFront", android.graphics.BitmapShader(empty, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP))
        LgControlPhysics.pressedLens(spring.x, 56f, 36f, 96f, 64f, 0f, lens)
        lens.x = size.width * 0.55f / d / unit; lens.y = size.height / d / unit / 2f
        lens.stretchX = 1f; lens.stretchY = 1f; lens.shiftX = 0f
        val scaled = LgControlPhysics.scaleOptics(LgControlPhysics.sliderOptics, 1f)
        LgControlUniforms.apply(sh, g, lens, size.width, size.height, unit, d, tokens = LgTokens.dark)
        drawRect(androidx.compose.ui.graphics.ShaderBrush(sh))
    }
}

private fun Modifier.androidx_pointer(onPress: (Boolean) -> Unit): Modifier = this.then(
    Modifier.pointerInputPress(onPress),
)

private fun Modifier.pointerInputPress(onPress: (Boolean) -> Unit): Modifier =
    pointerInput(Unit) {
        detectTapGestures(onPress = { onPress(true); tryAwaitRelease(); onPress(false) })
    }
