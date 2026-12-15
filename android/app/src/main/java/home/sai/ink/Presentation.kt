package home.sai.ink

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** Full-screen presenting: system bars hidden, screen kept on, editor chrome hidden by the caller; the laser tool does the pointing. */
@Composable
fun PresentMode(active: Boolean, modifier: Modifier, onExit: () -> Unit) {
    if (!active) return
    val view = LocalView.current
    val win = (LocalContext.current as? android.app.Activity)?.window
    DisposableEffect(Unit) {
        val ctl = win?.let { WindowCompat.getInsetsController(it, view) }
        ctl?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctl?.hide(WindowInsetsCompat.Type.systemBars()); view.keepScreenOn = true
        onDispose { ctl?.show(WindowInsetsCompat.Type.systemBars()); view.keepScreenOn = false }
    }
    BackHandler(onBack = onExit)
    FilledTonalButton(onExit, modifier.padding(12.dp), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)) { Text("Exit presentation") }
}
