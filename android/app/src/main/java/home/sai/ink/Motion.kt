package home.sai.ink

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer

/** Notewise's timings (SegmentControlView 260 ms, QuickCreateRadialMenuView 120 ms) and Material's emphasized curve. */
object Motion {
    const val SHORT = 120
    const val STANDARD = 260
    val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    fun <T> std() = tween<T>(STANDARD, easing = Emphasized)
    fun <T> short() = tween<T>(SHORT, easing = Emphasized)
    fun <T> bouncy() = spring<T>(dampingRatio = 0.6f, stiffness = Spring.StiffnessMediumLow)
}

/** Light haptics, off with Settings → Haptic feedback. CONFIRM/REJECT need API 30; older devices get the nearest constant. */
object Haptics {
    private fun on(v: View) = v.context.getSharedPreferences("ink", android.content.Context.MODE_PRIVATE).getBoolean("haptics", true)
    fun tick(v: View) { if (on(v)) v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    fun confirm(v: View) { if (on(v)) v.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY) }
    fun heavy(v: View) { if (on(v)) v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
}

/** Press-down shrink with a springy release, the feel of Notewise's buttons. Pass the same source the clickable uses. */
@Composable
fun Modifier.pressScale(src: MutableInteractionSource, to: Float = 0.92f): Modifier {
    val pressed by src.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed) to else 1f, if (pressed) Motion.short() else Motion.bouncy(), label = "press")
    return graphicsLayer { scaleX = s; scaleY = s }
}

/** Soft breathing placeholder while something loads (Notewise ShimmerView, without the gradient sweep). */
@Composable
fun Modifier.loadingPulse(loading: Boolean): Modifier {
    if (!loading) return this
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "pulse")
    val a by t.animateFloat(0.55f, 1f, androidx.compose.animation.core.infiniteRepeatable(tween(700), androidx.compose.animation.core.RepeatMode.Reverse), label = "pulseA")
    return graphicsLayer { alpha = a }
}
